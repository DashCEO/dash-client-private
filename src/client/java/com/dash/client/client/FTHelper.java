package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.DashClient;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.item.ItemStack;

/** Passive, session-scoped FT information. No inventory or network operations are performed. */
final class FTHelper {
    record EffectInfo(String name, int level, String duration, String source, boolean harmful) {}
    private static boolean registered;
    private static ClientLevel level;
    private static int nextScan;
    private static long registryRevision = -1;
    private static ItemStack mainSnapshot = ItemStack.EMPTY;
    private static ItemStack offSnapshot = ItemStack.EMPTY;
    private static FTItemInfo main = FTItemInfo.empty();
    private static FTItemInfo off = FTItemInfo.empty();
    private static List<EffectInfo> effects = List.of();
    private static List<String> hudLines = List.of();

    private FTHelper() {}

    static void register() {
        if (registered) return;
        registered = true;
        FTItemRegistry.reload();
        FTSettings.load();
        ClientTickEvents.END_CLIENT_TICK.register(FTHelper::tick);
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!SaveMode.isPaused()) FTMechanics.onMessage(message.getString(), overlay);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> clear());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> clear());
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR,
                DashClient.id("ft_helper"), (graphics, delta) -> FTHud.render(graphics, Minecraft.getInstance()));
        WorldRenderEvents.AFTER_ENTITIES.register(FTWorldVisuals::render);
    }

    static FTItemInfo mainHand() { return main; }
    static FTItemInfo offHand() { return off; }
    static List<EffectInfo> effects() { return effects; }
    static List<String> hudLines() { return hudLines; }

    static void tick(Minecraft client) {
        if (SaveMode.isPaused() || client.level == null || client.player == null || !FTSettings.anyEnabled()) {
            if (level != null || !hudLines.isEmpty()) clear();
            return;
        }
        if (level != client.level) {
            clear();
            level = client.level;
        }
        // Aim previews follow the current selected block every tick; item parsing is throttled below.
        FTWorldVisuals.update(client);
        if (--nextScan > 0) return;
        nextScan = FTSettings.scanTicks();
        long revision = FTItemRegistry.revision();
        boolean definitionsChanged = revision != registryRevision;
        registryRevision = revision;
        ItemStack mainStack = client.player.getMainHandItem();
        ItemStack offStack = client.player.getOffhandItem();
        if (definitionsChanged || !ItemStack.isSameItemSameComponents(mainStack, mainSnapshot)) {
            mainSnapshot = mainStack.copy();
            main = FTItemRecognizer.inspect(mainStack);
        }
        if (definitionsChanged || !ItemStack.isSameItemSameComponents(offStack, offSnapshot)) {
            offSnapshot = offStack.copy();
            off = FTItemRecognizer.inspect(offStack);
        }
        if (FTSettings.enabled(FTSettings.Feature.EFFECTS)) {
            List<EffectInfo> observed = new ArrayList<>();
            for (var effect : client.player.getActiveEffects()) {
                if (observed.size() >= 32) break;
                var type = effect.getEffect().value();
                String duration = effect.isInfiniteDuration() ? "∞" : duration(effect.getDuration());
                observed.add(new EffectInfo(type.getDisplayName().getString(), effect.getAmplifier() + 1,
                        duration, "Unknown", type.getCategory() == MobEffectCategory.HARMFUL));
            }
            observed.sort(Comparator.comparing(EffectInfo::harmful).reversed().thenComparing(EffectInfo::name));
            effects = List.copyOf(observed);
        } else effects = List.of();
        FTMechanics.tick(client);
        FTWorldVisuals.update(client);
        rebuildHud();
    }

    static void invalidate() {
        nextScan = 0;
        registryRevision = -1;
    }

    static void clear() {
        level = null;
        nextScan = 0;
        registryRevision = -1;
        mainSnapshot = offSnapshot = ItemStack.EMPTY;
        main = off = FTItemInfo.empty();
        effects = List.of();
        hudLines = List.of();
        FTMechanics.clear();
        FTWorldVisuals.clear();
    }

    static boolean visible(FTItemInfo info) {
        if (info.name().isBlank()) return false;
        if (FTSettings.enabled(FTSettings.Feature.ITEM_RECOGNITION)) return true;
        if (FTSettings.enabled(FTSettings.Feature.ENCHANTMENTS)
                && info.properties().stream().anyMatch(FTHelper::isEnchantmentProperty)) return true;
        return switch (info.kind()) {
            case TRAP, SLAB -> FTSettings.enabled(FTSettings.Feature.TRAPS) || FTSettings.enabled(FTSettings.Feature.SPECIAL_ITEMS);
            case TALISMAN, SPHERE -> FTSettings.enabled(FTSettings.Feature.TALISMANS);
            case REVEALING_DUST, DISORIENTATION, GODS_AURA, FREEZE_SNOWBALL, FIREBALL -> FTSettings.enabled(FTSettings.Feature.SPECIAL_ITEMS);
            case ENCHANTMENT -> FTSettings.enabled(FTSettings.Feature.ENCHANTMENTS);
            case EVENT, KEY, MODIFIER, CHEST -> FTSettings.enabled(FTSettings.Feature.EVENTS);
            case MINE, DUNGEON -> FTSettings.enabled(FTSettings.Feature.MINES_DUNGEONS);
            default -> false;
        };
    }

    static List<String> statusLines(FTSettings.Feature feature) {
        List<String> lines = new ArrayList<>();
        if (feature == FTSettings.Feature.EFFECTS) {
            for (EffectInfo effect : effects) lines.add(effect.name() + " " + effect.level() + " · " + effect.duration()
                    + " · " + text("джерело", "источник", "source") + ": " + effect.source());
            if (lines.isEmpty()) lines.add(text("Немає активних ефектів", "Нет активных эффектов", "No active effects"));
        } else if (feature == FTSettings.Feature.EVENTS || feature == FTSettings.Feature.MINES_DUNGEONS) {
            lines.addAll(FTMechanics.lines(feature));
            if (lines.isEmpty()) lines.add(text("Дані сервера: Unknown", "Данные сервера: Unknown", "Server data: Unknown"));
        } else if (feature == FTSettings.Feature.WORLD_VISUALS) {
            lines.addAll(FTWorldVisuals.statusLines());
        } else if (feature == FTSettings.Feature.HUD) {
            lines.addAll(hudLines);
            if (lines.isEmpty()) lines.add(text("Увімкніть потрібні розділи FT Helper", "Включите нужные разделы FT Helper", "Enable the FT Helper sections you need"));
        } else {
            appendItem(lines, main, text("Основна рука", "Основная рука", "Main hand"), feature, true);
            appendItem(lines, off, text("Друга рука", "Вторая рука", "Off hand"), feature, true);
            if (lines.isEmpty()) lines.add(text("Предмет відповідного типу не в руці", "Предмет соответствующего типа не в руке", "No matching item held"));
        }
        return List.copyOf(lines);
    }

    private static void rebuildHud() {
        List<String> lines = new ArrayList<>();
        if (!FTSettings.enabled(FTSettings.Feature.HUD)) { hudLines = List.of(); return; }
        List<List<String>> groups = new ArrayList<>();
        List<String> effectLines = new ArrayList<>();
        if (FTSettings.enabled(FTSettings.Feature.EFFECTS)) {
            for (EffectInfo effect : effects) {
                effectLines.add(effect.name() + " " + effect.level() + " · " + effect.duration() + " · " + text("джерело", "источник", "source") + ": Unknown");
            }
        }
        groups.add(effectLines);
        // Both hands get their headline before any one item's long Lore consumes the panel.
        if (visible(main)) {
            lines.add(text("ПР", "ПР", "MH") + " · " + main.name() + " · " + kindLabel(main.kind()));
            groups.add(hudItemDetails(main));
        }
        if (visible(off)) {
            lines.add(text("ЛР", "ЛР", "OH") + " · " + off.name() + " · " + kindLabel(off.kind()));
            groups.add(hudItemDetails(off));
        }
        if (FTSettings.enabled(FTSettings.Feature.EVENTS)) groups.add(FTMechanics.lines(FTSettings.Feature.EVENTS));
        if (FTSettings.enabled(FTSettings.Feature.MINES_DUNGEONS)) groups.add(FTMechanics.lines(FTSettings.Feature.MINES_DUNGEONS));
        if (FTSettings.enabled(FTSettings.Feature.WORLD_VISUALS) && FTWorldVisuals.hasGeometry()) {
            groups.add(List.of(text("Геометрія: попередній перегляд", "Геометрия: предпросмотр", "Geometry: preview")));
        }
        int total = lines.size() + groups.stream().mapToInt(List::size).sum();
        int budget = FTSettings.maxLines() - (total > FTSettings.maxLines() ? 1 : 0);
        int round = 0;
        while (lines.size() < budget) {
            boolean added = false;
            for (List<String> group : groups) {
                if (round < group.size() && lines.size() < budget) {
                    lines.add(group.get(round));
                    added = true;
                }
            }
            if (!added) break;
            round++;
        }
        int omitted = total - lines.size();
        if (omitted > 0) lines.add("+" + omitted + text(" у деталях FT Helper", " в деталях FT Helper", " in FT Helper details"));
        hudLines = List.copyOf(lines);
    }

    private static List<String> hudItemDetails(FTItemInfo item) {
        List<String> lines = new ArrayList<>();
        String availability = item.availability().startsWith("Disabled")
                ? text("Вимкнено на режимі", "Отключено на режиме", "Disabled in mode") : item.availability();
        lines.add(shortConfidence(item.confidence()) + " · " + text("доступність", "доступность", "availability") + ": " + availability);
        List<FTItemInfo.Property> properties = item.properties().stream()
                .filter(FTHelper::showPropertyInHud).sorted(Comparator.comparingInt(FTHelper::hudPropertyPriority)).toList();
        for (var property : properties) {
            lines.add(property.label() + ": " + property.value());
        }
        if (Double.isFinite(item.radius())) lines.add(text("Радіус", "Радиус", "Radius") + ": " + number(item.radius()) + text(" бл.", " бл.", " blocks"));
        if (Double.isFinite(item.duration())) lines.add(text("Тривалість", "Длительность", "Duration") + ": " + number(item.duration()) + " s");
        return lines;
    }

    private static boolean showPropertyInHud(FTItemInfo.Property property) {
        String label = property.label().toLowerCase(java.util.Locale.ROOT);
        String source = property.source().toLowerCase(java.util.Locale.ROOT);
        return !source.startsWith("custom data") && !source.equals("component")
                && !label.equals("registry source") && !label.equals("width") && !label.equals("height") && !label.equals("depth")
                && !label.equals("radius") && !label.equals("duration");
    }

    private static int hudPropertyPriority(FTItemInfo.Property property) {
        String source = property.source().toLowerCase(java.util.Locale.ROOT);
        if (source.startsWith("attribute:")) return 0;
        if (isEnchantmentProperty(property)) return 1;
        return 2;
    }

    private static String shortConfidence(String confidence) {
        if (confidence.startsWith("Local registry:")) return text("Локальне правило", "Локальное правило", "Local rule");
        if (confidence.startsWith("Candidate:")) return text("Ймовірний тип", "Вероятный тип", "Candidate type");
        if (confidence.equals("Custom enchantment component")) return text("Компонент зачарування", "Компонент зачарования", "Enchantment component");
        return "Unknown";
    }

    private static void appendItem(List<String> lines, FTItemInfo item, String hand, FTSettings.Feature feature, boolean details) {
        if (item.name().isBlank() || !matches(item, feature)) return;
        lines.add(hand + " · " + item.name());
        lines.add(kindLabel(item.kind()) + " · " + item.confidence());
        lines.add("ID: " + item.itemId());
        lines.add(text("Доступність", "Доступность", "Availability") + ": " + item.availability());
        if (feature != FTSettings.Feature.ENCHANTMENTS) {
            lines.add(text("Радіус", "Радиус", "Radius") + ": " + (Double.isFinite(item.radius()) ? number(item.radius()) + " m" : "Unknown"));
            lines.add(text("Тривалість", "Длительность", "Duration") + ": " + (Double.isFinite(item.duration()) ? number(item.duration()) + " s" : "Unknown"));
        }
        for (var property : item.properties()) {
            if (lines.size() >= 56) break;
            if (feature == FTSettings.Feature.ENCHANTMENTS && !isEnchantmentProperty(property)) continue;
            lines.add(property.label() + ": " + property.value() + " [" + property.source() + "]");
        }
    }

    private static boolean matches(FTItemInfo info, FTSettings.Feature feature) {
        if (feature == FTSettings.Feature.ITEM_RECOGNITION) return true;
        return switch (feature) {
            case SPECIAL_ITEMS -> switch (info.kind()) {
                case TRAP, SLAB, REVEALING_DUST, DISORIENTATION, GODS_AURA, FREEZE_SNOWBALL, FIREBALL -> true;
                default -> false;
            };
            case TRAPS -> info.kind() == FTItemRegistry.Kind.TRAP || info.kind() == FTItemRegistry.Kind.SLAB;
            case TALISMANS -> info.kind() == FTItemRegistry.Kind.TALISMAN || info.kind() == FTItemRegistry.Kind.SPHERE;
            case ENCHANTMENTS -> info.kind() == FTItemRegistry.Kind.ENCHANTMENT || info.properties().stream().anyMatch(FTHelper::isEnchantmentProperty);
            default -> false;
        };
    }

    private static boolean isEnchantmentProperty(FTItemInfo.Property property) {
        String label = property.label().toLowerCase(java.util.Locale.ROOT);
        String source = property.source().toLowerCase(java.util.Locale.ROOT);
        return label.contains("enchant") || label.contains("зачар") || source.contains("enchant");
    }

    static String kindLabel(FTItemRegistry.Kind kind) {
        return switch (kind) {
            case UNKNOWN -> "Unknown";
            case TRAP -> text("Пастка", "Трапка", "Trap");
            case SLAB -> text("Пласт", "Пласт", "Slab");
            case REVEALING_DUST -> text("Явний пил", "Явная пыль", "Revealing Dust");
            case DISORIENTATION -> text("Дезорієнтація", "Дезориентация", "Disorientation");
            case GODS_AURA -> text("Божа аура", "Божья аура", "God's Aura");
            case FREEZE_SNOWBALL -> text("Крижана сніжка", "Ледяной снежок", "Freeze Snowball");
            case FIREBALL -> text("Вогняна куля", "Огненный шар", "Fireball");
            case TALISMAN -> text("Талісман", "Талисман", "Talisman");
            case SPHERE -> text("Сфера", "Сфера", "Sphere");
            case ENCHANTMENT -> text("Зачарування", "Зачарование", "Enchantment");
            case EVENT -> text("Подія", "Событие", "Event");
            case KEY -> text("Ключ", "Ключ", "Key");
            case MODIFIER -> text("Модифікатор", "Модификатор", "Modifier");
            case MINE -> text("Шахта", "Шахта", "Mine");
            case DUNGEON -> text("Данж", "Данж", "Dungeon");
            case CHEST -> text("Скриня", "Сундук", "Chest");
        };
    }

    private static String duration(int ticks) {
        int seconds = Math.max(0, (ticks + 19) / 20);
        return seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
    }
    private static String number(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }
}
