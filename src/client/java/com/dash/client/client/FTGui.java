package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** Adapts FT settings to the existing ClickGUI controls and keybind registry. */
final class FTGui {
    private static final String[] NAMES = {"Item Recognition", "Special Items", "Traps", "Talismans",
            "Enchantments", "Effects", "World Visuals", "Events", "Mines & Dungeons", "HUD"};
    private static final FTSettings.Feature[] FEATURES = FTSettings.Feature.values();

    private FTGui() {}

    static String moduleId(FTSettings.Feature feature) { return "FT: " + NAMES[feature.ordinal()]; }

    static FTSettings.Feature featureFor(String moduleId) {
        if (moduleId == null || !moduleId.startsWith("FT: ")) return null;
        for (var feature : FEATURES) if (moduleId(feature).equals(moduleId)) return feature;
        return null;
    }

    static List<DashModuleSettings.Control> controls(FTSettings.Feature feature) {
        List<DashModuleSettings.Control> controls = new ArrayList<>();
        if (feature == FTSettings.Feature.ITEM_RECOGNITION) {
            controls.add(control("ft.mode", DashModuleSettings.Kind.TEXT,
                    text("Профіль режиму", "Профиль режима", "Server mode profile"),
                    text("Точний режим для правил реєстру; порожньо — Unknown", "Точный режим для правил реестра; пусто — Unknown", "Exact registry mode; blank means Unknown"),
                    FTSettings::serverMode, v -> FTSettings.setServerMode((String) v), 0, 0, 0));
        }
        if (feature == FTSettings.Feature.ITEM_RECOGNITION || feature == FTSettings.Feature.EVENTS
                || feature == FTSettings.Feature.MINES_DUNGEONS) {
            controls.add(control("ft.scanTicks", DashModuleSettings.Kind.SLIDER,
                    text("Інтервал оновлення", "Интервал обновления", "Update interval"),
                    text("У тіках; читаються лише отримані клієнтом дані", "В тиках; читаются только полученные клиентом данные", "Ticks; reads only client-delivered data"),
                    FTSettings::scanTicks, v -> FTSettings.setScanTicks(((Number) v).doubleValue()), 2, 40, 1));
        }
        if (feature == FTSettings.Feature.WORLD_VISUALS || feature == FTSettings.Feature.TRAPS) {
            controls.add(control("ft.throughWalls", DashModuleSettings.Kind.TOGGLE,
                    text("Контури крізь перешкоди", "Контуры сквозь препятствия", "Contours through obstacles"),
                    text("Лише відома геометрія; блоки світу не змінюються", "Только известная геометрия; блоки мира не меняются", "Known geometry only; leaves terrain unchanged"),
                    FTSettings::throughWalls, v -> FTSettings.setThroughWalls((Boolean) v), 0, 0, 0));
            controls.add(control("ft.visualRange", DashModuleSettings.Kind.SLIDER,
                    text("Дальність візуалізації", "Дальность визуализации", "Overlay render distance"),
                    text("Це межа рендерингу, не радіус предмета", "Это предел рендеринга, не радиус предмета", "Rendering limit, not an item's effect radius"),
                    FTSettings::visualRange, v -> FTSettings.setVisualRange(((Number) v).doubleValue()), 4, 128, 1));
        }
        controls.add(control("ft.opacity", DashModuleSettings.Kind.SLIDER,
                text("Прозорість FT", "Прозрачность FT", "FT opacity"), "",
                FTSettings::opacity, v -> FTSettings.setOpacity(((Number) v).doubleValue()), .1, 1, .01));
        if (feature == FTSettings.Feature.HUD) {
            controls.add(control("ft.hudScale", DashModuleSettings.Kind.SLIDER,
                    text("Масштаб FT HUD", "Масштаб FT HUD", "FT HUD scale"), "",
                    FTSettings::hudScale, v -> FTSettings.setHudScale(((Number) v).doubleValue()), .65, 1.6, .01));
            controls.add(control("ft.hudX", DashModuleSettings.Kind.SLIDER, "HUD X (%)", "",
                    FTSettings::hudX, v -> FTSettings.setHudX(((Number) v).doubleValue()), 0, 100, 1));
            controls.add(control("ft.hudY", DashModuleSettings.Kind.SLIDER, "HUD Y (%)", "",
                    FTSettings::hudY, v -> FTSettings.setHudY(((Number) v).doubleValue()), 0, 100, 1));
        }
        controls.add(control("ft.maxLines", DashModuleSettings.Kind.SLIDER,
                text("Рядків у HUD", "Строк в HUD", "HUD line limit"),
                text("Повні дані доступні в деталях модуля", "Полные данные доступны в деталях модуля", "Full details are available in the module inspector"),
                FTSettings::maxLines, v -> FTSettings.setMaxLines(((Number) v).doubleValue()), 4, 18, 1));
        for (var kind : colorKinds(feature)) {
            controls.add(control("ft.color." + kind.name(), DashModuleSettings.Kind.COLOR,
                    text("Колір · ", "Цвет · ", "Color · ") + FTHelper.kindLabel(kind), "",
                    () -> FTSettings.color(kind), v -> FTSettings.setColor(kind, ((Number) v).intValue()), 0, 0, 0));
        }
        return List.copyOf(controls);
    }

    private static List<FTItemRegistry.Kind> colorKinds(FTSettings.Feature feature) {
        return switch (feature) {
            case TRAPS -> List.of(FTItemRegistry.Kind.TRAP, FTItemRegistry.Kind.SLAB);
            case TALISMANS -> List.of(FTItemRegistry.Kind.TALISMAN, FTItemRegistry.Kind.SPHERE);
            case SPECIAL_ITEMS -> List.of(FTItemRegistry.Kind.REVEALING_DUST, FTItemRegistry.Kind.DISORIENTATION,
                    FTItemRegistry.Kind.GODS_AURA, FTItemRegistry.Kind.FREEZE_SNOWBALL, FTItemRegistry.Kind.FIREBALL);
            case ENCHANTMENTS -> List.of(FTItemRegistry.Kind.ENCHANTMENT);
            case EVENTS -> List.of(FTItemRegistry.Kind.EVENT, FTItemRegistry.Kind.KEY, FTItemRegistry.Kind.MODIFIER);
            case MINES_DUNGEONS -> List.of(FTItemRegistry.Kind.MINE, FTItemRegistry.Kind.DUNGEON, FTItemRegistry.Kind.CHEST);
            case WORLD_VISUALS -> Arrays.stream(FTItemRegistry.Kind.values()).filter(k -> k != FTItemRegistry.Kind.UNKNOWN).toList();
            default -> List.of(FTItemRegistry.Kind.UNKNOWN);
        };
    }

    private static DashModuleSettings.Control control(String id, DashModuleSettings.Kind kind, String label,
            String description, Supplier<Object> value, Function<Object, Boolean> apply,
            double min, double max, double step) {
        return new DashModuleSettings.Control(id, kind, label, description, value, apply, List.of(), min, max, step);
    }
}
