package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Persisted FT preferences; feature state is independent from the global Pause gate. */
final class FTSettings {
    enum Feature {
        ITEM_RECOGNITION, SPECIAL_ITEMS, TRAPS, TALISMANS, ENCHANTMENTS,
        EFFECTS, WORLD_VISUALS, EVENTS, MINES_DUNGEONS, HUD
    }

    private static final EnumMap<Feature, Boolean> FEATURES = new EnumMap<>(Feature.class);
    private static final EnumMap<FTItemRegistry.Kind, Integer> COLORS = new EnumMap<>(FTItemRegistry.Kind.class);
    private static double opacity = .85;
    private static double hudScale = 1;
    private static int maxLines = 12;
    private static int scanTicks = 10;
    private static double hudX = 2;
    private static double hudY = 30;
    private static double visualRange = 32;
    private static boolean throughWalls;
    private static String serverMode = "";

    static {
        for (var feature : Feature.values()) FEATURES.put(feature, false);
        for (var kind : FTItemRegistry.Kind.values()) COLORS.put(kind, switch (kind) {
            case TRAP, SLAB -> 0xFFFFB45A;
            case REVEALING_DUST, DISORIENTATION, GODS_AURA -> 0xFFC399FF;
            case FREEZE_SNOWBALL -> 0xFF85E0FF;
            case FIREBALL -> 0xFFFF795F;
            case TALISMAN, SPHERE -> 0xFF69D7B6;
            case EVENT, KEY, CHEST -> 0xFFFFD577;
            case MINE, DUNGEON -> 0xFFAAB8FF;
            default -> 0xFF8EBBFF;
        });
    }

    private FTSettings() {}

    static boolean enabled(Feature feature) { return Boolean.TRUE.equals(FEATURES.get(feature)); }
    static boolean anyEnabled() { return FEATURES.values().stream().anyMatch(Boolean.TRUE::equals); }
    static double opacity() { return opacity; }
    static double hudScale() { return hudScale; }
    static int maxLines() { return maxLines; }
    static int scanTicks() { return scanTicks; }
    static double hudX() { return hudX; }
    static double hudY() { return hudY; }
    static double visualRange() { return visualRange; }
    static boolean throughWalls() { return throughWalls; }
    static String serverMode() { return serverMode; }
    static int color(FTItemRegistry.Kind kind) { return COLORS.getOrDefault(kind, 0xFF8EBBFF); }

    static boolean setEnabled(Feature feature, boolean value) {
        if (SaveMode.isPaused()) return false;
        FEATURES.put(feature, value);
        FTHelper.invalidate();
        return save();
    }

    static boolean setOpacity(double value) {
        if (!valid(value)) return false;
        opacity = Math.clamp(value, .10, 1); return save();
    }
    static boolean setHudScale(double value) {
        if (!valid(value)) return false;
        hudScale = Math.clamp(value, .65, 1.6); return save();
    }
    static boolean setMaxLines(double value) {
        if (!valid(value)) return false;
        maxLines = (int) Math.clamp(Math.round(value), 4, 18); FTHelper.invalidate(); return save();
    }
    static boolean setScanTicks(double value) {
        if (!valid(value)) return false;
        scanTicks = (int) Math.clamp(Math.round(value), 2, 40); FTHelper.invalidate(); return save();
    }
    static boolean setHudX(double value) {
        if (!valid(value)) return false;
        hudX = Math.clamp(value, 0, 100); return save();
    }
    static boolean setHudY(double value) {
        if (!valid(value)) return false;
        hudY = Math.clamp(value, 0, 100); return save();
    }
    static boolean setVisualRange(double value) {
        if (!valid(value)) return false;
        visualRange = Math.clamp(value, 4, 128); FTHelper.invalidate(); return save();
    }
    static boolean setThroughWalls(boolean value) {
        if (SaveMode.isPaused()) return false;
        throughWalls = value; return save();
    }
    static boolean setColor(FTItemRegistry.Kind kind, int value) {
        if (SaveMode.isPaused()) return false;
        COLORS.put(kind, value | 0xFF000000); return save();
    }
    static boolean setServerMode(String value) {
        if (SaveMode.isPaused() || value == null || value.length() > 64
                || value.codePoints().anyMatch(Character::isISOControl)) return false;
        serverMode = value.strip();
        FTItemRegistry.setMode(serverMode);
        FTHelper.invalidate();
        return save();
    }
    private static boolean valid(double value) { return Double.isFinite(value) && !SaveMode.isPaused(); }

    static String label(Feature feature) {
        return switch (feature) {
            case ITEM_RECOGNITION -> text("Розпізнавання предметів", "Распознавание предметов", "Item Recognition");
            case SPECIAL_ITEMS -> text("Особливі предмети", "Особые предметы", "Special Items");
            case TRAPS -> text("Пастки та пласти", "Трапки и пласты", "Traps");
            case TALISMANS -> text("Талісмани та сфери", "Талисманы и сферы", "Talismans");
            case ENCHANTMENTS -> text("Зачарування", "Зачарования", "Enchantments");
            case EFFECTS -> text("Ефекти", "Эффекты", "Effects");
            case WORLD_VISUALS -> text("Візуалізація світу", "Визуализация мира", "World Visuals");
            case EVENTS -> text("Події та ключі", "События и ключи", "Events");
            case MINES_DUNGEONS -> text("Шахти та данжі", "Шахты и данжи", "Mines & Dungeons");
            case HUD -> "FT Helper HUD";
        };
    }

    static String description(Feature feature) {
        return switch (feature) {
            case ITEM_RECOGNITION -> text("Назва, Lore, компоненти та докази розпізнавання обох рук", "Название, Lore, компоненты и доказательства распознавания обеих рук", "Both hands: names, lore, components and recognition evidence");
            case SPECIAL_ITEMS -> text("Інформація про PvP-предмети; без автоматичного використання", "Информация о PvP-предметах; без автоматического использования", "PvP item information; never uses items automatically");
            case TRAPS -> text("Трапки в руках: контур блока та прев’ю відомої області", "Трапки в руках: контур блока и предпросмотр известной области", "Held traps and slabs: block outline and preview of the known area");
            case TALISMANS -> text("Реальні атрибути та опис бонусів/штрафів предмета", "Реальные атрибуты и описание бонусов/штрафов предмета", "Actual item attributes and supplied bonuses or penalties");
            case ENCHANTMENTS -> text("Зачарування з компонентів та серверного Lore", "Зачарования из компонентов и серверного Lore", "Enchantments from components and server-supplied lore");
            case EFFECTS -> text("Рівень і тривалість активних ефектів; невідоме джерело позначено Unknown", "Уровень и длительность активных эффектов; неизвестный источник обозначен Unknown", "Active effect levels and duration; unavailable sources remain Unknown");
            case WORLD_VISUALS -> text("Попередній перегляд відомої геометрії біля прицілу; блоки не змінюються", "Предпросмотр известной геометрии у прицела; блоки не меняются", "Known geometry preview at the crosshair; never changes world blocks");
            case EVENTS -> text("Лише отримані від сервера рядки подій, ключів та модифікаторів", "Только полученные от сервера строки событий, ключей и модификаторов", "Only server-delivered event, key and modifier information");
            case MINES_DUNGEONS -> text("Дані шахт і данжів з видимої таблиці та серверних повідомлень", "Данные шахт и данжей из видимой таблицы и серверных сообщений", "Mine and dungeon information from the visible scoreboard and server messages");
            case HUD -> text("Компактна панель фактично доступної інформації FT Helper", "Компактная панель фактически доступной информации FT Helper", "Compact panel of information actually available to FT Helper");
        };
    }

    static void capture(Properties properties) {
        for (var feature : Feature.values()) properties.setProperty("ft.feature." + feature.name(), Boolean.toString(enabled(feature)));
        for (var kind : FTItemRegistry.Kind.values()) properties.setProperty("ft.color." + kind.name(), Integer.toUnsignedString(color(kind), 16));
        properties.setProperty("ft.opacity", Double.toString(opacity));
        properties.setProperty("ft.hudScale", Double.toString(hudScale));
        properties.setProperty("ft.maxLines", Integer.toString(maxLines));
        properties.setProperty("ft.scanTicks", Integer.toString(scanTicks));
        properties.setProperty("ft.hudX", Double.toString(hudX));
        properties.setProperty("ft.hudY", Double.toString(hudY));
        properties.setProperty("ft.visualRange", Double.toString(visualRange));
        properties.setProperty("ft.throughWalls", Boolean.toString(throughWalls));
        properties.setProperty("ft.serverMode", serverMode);
    }

    static void apply(Properties properties) {
        for (var feature : Feature.values()) FEATURES.put(feature,
                readBoolean(properties, "ft.feature." + feature.name(), enabled(feature)));
        for (var kind : FTItemRegistry.Kind.values()) {
            try {
                String value = properties.getProperty("ft.color." + kind.name());
                if (value != null) COLORS.put(kind, (int) Long.parseLong(value, 16) | 0xFF000000);
            } catch (NumberFormatException ignored) { }
        }
        opacity = number(properties, "ft.opacity", opacity, .1, 1);
        hudScale = number(properties, "ft.hudScale", hudScale, .65, 1.6);
        maxLines = (int) Math.round(number(properties, "ft.maxLines", maxLines, 4, 18));
        scanTicks = (int) Math.round(number(properties, "ft.scanTicks", scanTicks, 2, 40));
        hudX = number(properties, "ft.hudX", hudX, 0, 100);
        hudY = number(properties, "ft.hudY", hudY, 0, 100);
        visualRange = number(properties, "ft.visualRange", visualRange, 4, 128);
        throughWalls = readBoolean(properties, "ft.throughWalls", throughWalls);
        String mode = properties.getProperty("ft.serverMode", serverMode);
        if (mode.length() <= 64 && mode.codePoints().noneMatch(Character::isISOControl)) serverMode = mode.strip();
        FTItemRegistry.setMode(serverMode);
        FTHelper.invalidate();
    }

    static void load() {
        Path file = config();
        if (!Files.isRegularFile(file)) return;
        try {
            if (Files.size(file) > 65_536) throw new IOException("FT settings exceed size limit");
            apply(InventoryBindSupport.load(file));
        } catch (IOException | IllegalArgumentException failure) {
            LogUtils.getLogger().warn("Could not read FT Helper settings", failure);
        }
    }

    static boolean save() {
        Properties properties = new Properties();
        capture(properties);
        try {
            InventoryBindSupport.save(config(), properties, "Dash Client FT Helper");
            return true;
        } catch (IOException failure) {
            LogUtils.getLogger().warn("Could not save FT Helper settings", failure);
            return false;
        }
    }

    private static Path config() { return FabricLoader.getInstance().getConfigDir().resolve("dash-ft-helper.properties"); }
    private static boolean readBoolean(Properties properties, String key, boolean fallback) {
        String value = properties.getProperty(key);
        return "true".equals(value) || (!"false".equals(value) && fallback);
    }
    private static double number(Properties properties, String key, double fallback, double min, double max) {
        try {
            double value = Double.parseDouble(properties.getProperty(key));
            return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
        } catch (NullPointerException | NumberFormatException invalid) { return fallback; }
    }
}
