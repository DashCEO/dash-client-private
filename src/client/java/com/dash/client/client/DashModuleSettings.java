package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.Atmosphere.Mode;
import com.dash.client.client.Atmosphere.Parameter;
import com.dash.client.client.CombatSuiteSettings.Option;
import com.dash.client.client.TargetEsp.Settings;
import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashCombatSettings;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** UI-only adapters. Every control reads live module state and commits through its existing API. */
final class DashModuleSettings {
    enum Kind { TOGGLE, SLIDER, CHOICE, MULTISELECT, TEXT, COLOR }

    /** CHOICE is an index; MULTISELECT a bitmask; COLOR is an opaque ARGB integer. */
    record Control(String id, Kind kind, String label, String description, Supplier<Object> value,
                   Function<Object, Boolean> apply, List<String> options, double min, double max, double step) {
        Control { options = List.copyOf(options); }
        boolean bool() { return Boolean.TRUE.equals(value.get()); }
        double number() { return value.get() instanceof Number number ? number.doubleValue() : 0; }
        int index() { return (int) number(); }
        int selectionMask() { return (int) number(); }
        String textValue() { return String.valueOf(value.get()); }
        String text() { return textValue(); }
        int color() { return ((Number) value.get()).intValue(); }

        boolean setValue(Object requested) {
            if (SaveMode.isPaused()) return false;
            try {
                Object checked = requested;
                switch (kind) {
                    case TOGGLE -> { if (!(requested instanceof Boolean)) return false; }
                    case SLIDER -> {
                        if (!(requested instanceof Number number) || !Double.isFinite(number.doubleValue())) return false;
                        double v = Math.clamp(number.doubleValue(), min, max);
                        if (step > 0) v = min + Math.round((v - min) / step) * step;
                        checked = Math.clamp(v, min, max);
                    }
                    case CHOICE -> {
                        if (!(requested instanceof Number number)) return false;
                        int selected = number.intValue();
                        if (selected < 0 || selected >= options.size()) return false;
                        checked = selected;
                    }
                    case MULTISELECT -> {
                        if (!(requested instanceof Number number)) return false;
                        int selected = number.intValue();
                        if (selected < 0 || options.size() >= 31 || (selected >>> options.size()) != 0) return false;
                        checked = selected;
                    }
                    case COLOR -> {
                        if (!(requested instanceof Number number)) return false;
                        checked = number.intValue() | 0xFF000000;
                    }
                    case TEXT -> {
                        if (!(requested instanceof String input) || input.length() > 96
                                || input.codePoints().anyMatch(Character::isISOControl)) return false;
                        checked = input.strip();
                    }
                }
                return Boolean.TRUE.equals(apply.apply(checked));
            } catch (RuntimeException exception) {
                LogUtils.getLogger().warn("Could not update Dash GUI setting {}", id, exception);
                return false;
            }
        }
    }

    private DashModuleSettings() {}

    static List<Control> controls(DashClientClient.DashboardModule module) {
        ArrayList<Control> result = new ArrayList<>();
        switch (module.id()) {
            case "FTHelper" -> helper(result);
            case "Trigger Bot" -> trigger(result);
            case "Aim Assist" -> aim(result);
            case "Jump Circles" -> jumpCircles(result);
            case "RadiusVisualizer" -> radiusVisualizer(result);
            case "No Render" -> noRender(result);
            case "No Slow" -> {
                result.add(toggle("noSlow.eating", text("Під час їжі", "Во время еды", "While Eating"),
                        text("Також обидва золоті яблука", "Включая оба золотых яблока", "Includes both golden apples"),
                        () -> NoSlow.settings().eating(), NoSlow::setEating));
                result.add(toggle("noSlow.drinking", text("Під час пиття", "Во время питья", "While Drinking"),
                        text("Зілля, молоко, мед", "Зелья, молоко, мёд", "Potions, milk and honey"),
                        () -> NoSlow.settings().drinking(), NoSlow::setDrinking));
                result.add(toggle("noSlow.usingItems", text("Інші предмети", "Другие предметы", "While Using Items"),
                        text("Щит, лук та інші предмети", "Щит, лук и другие предметы", "Shield, bow and other items"),
                        () -> NoSlow.settings().usingItems(), NoSlow::setUsingItems));
            }
            case "Auto Warden" -> {
                result.add(choice("warden.mode", text("Коли на /spawn", "Когда на /spawn", "Return to /spawn"),
                        text("Через 31 с від відкриття останньої скрині", "Через 31 с после открытия последнего сундука",
                                "31 s after opening the last chest"),
                        () -> WardenSettings.current().mode().ordinal(), WardenSettings::setMode,
                        List.of(WardenSettings.Mode.FULL.label(), WardenSettings.Mode.COUNT.label())));
                if (WardenSettings.current().mode() == WardenSettings.Mode.COUNT) {
                    result.add(slider("warden.limit", text("Кількість скринь", "Количество сундуков", "Chest count"),
                            text("Тільки повністю зібрані", "Только полностью собранные", "Only emptied chests count"),
                            () -> WardenSettings.current().limit(), n -> WardenSettings.setLimit(n.intValue()),
                            1, WardenSettings.MAX_CHESTS, 1));
                }
                result.add(toggle("warden.teach", "Teach",
                        WardenTeach.active() || WardenTeach.saving() ? WardenTeach.status()
                                : text("Навчай на власних рухах. Вимкни, щоб зберегти.",
                                "Обучай на своих движениях. Выключи, чтобы сохранить.",
                                "Learn from your movements. Turn off to save."),
                        WardenTeach::active, WardenTeach::setActive));
                // Keep menu indices tied to this snapshot, including gaps left by unfinished drafts.
                List<Integer> styles = new ArrayList<>();
                styles.add(0);
                styles.addAll(WardenTeach.styleIds());
                result.add(choice("warden.style", WardenSettings.styleLabel(),
                        text("Вибери збережений стиль або налаштуй повзунки вручну",
                                "Выбери сохранённый стиль или настрой ползунки вручную",
                                "Choose a saved style or use the manual sliders"),
                        () -> Math.max(0, styles.indexOf(WardenSettings.current().styleId())),
                        i -> WardenSettings.setStyleId(styles.get(i)),
                        styles.stream().map(WardenSettings::styleName).toList()));
                if (WardenSettings.current().styleId() == 0) {
                    result.add(slider("warden.movementSmoothness", WardenSettings.movementLabel() + " (%)",
                            text("Розгін і гальмування біля поворотів та скринь", "Разгон и торможение у поворотов и сундуков",
                                    "Ease into motion and slow before corners and chests"),
                            () -> WardenSettings.current().movementSmoothness(),
                            n -> WardenSettings.setMovementSmoothness(n.intValue()), 0, 100, 1));
                    result.add(slider("warden.cameraSmoothness", WardenSettings.cameraLabel() + " (%)",
                            text("Повороти на маршруті й перед відкриттям скрині", "Повороты в пути и перед открытием сундука",
                                    "Smooth turns while walking and facing a chest"),
                            () -> WardenSettings.current().cameraSmoothness(),
                            n -> WardenSettings.setCameraSmoothness(n.intValue()), 0, 100, 1));
                }
                result.add(new Control("warden.targets", Kind.TEXT,
                        text("Координати скринь", "Координаты сундуков", "Chest coordinates"),
                        text("X Y Z; X Y Z або порожньо для автопошуку", "X Y Z; X Y Z или пусто для автопоиска",
                                "X Y Z; X Y Z or blank for auto-scan"), () -> WardenSettings.current().coordinates(),
                        value -> WardenSettings.setCoordinates((String) value), List.of(), 0, 0, 0));
            }
            case "Motion Blur" -> motionBlur(result);
            case "TNT Timer" -> result.add(slider("tnt.scale", text("Масштаб плашки", "Масштаб плашки", "Label scale"), "",
                    TntTimer::scale, v -> TntTimer.setScale(v.doubleValue()), .1, 1, .1));
            case "Shield Breaker" -> {
                result.add(toggle("shield.players", text("Лише гравці", "Только игроки", "Players only"), "",
                        () -> ShieldBreaker.settings().onlyPlayers(), v -> {
                            var s = ShieldBreaker.settings();
                            return ShieldBreaker.update(new ShieldBreaker.Settings(v, s.holdMs(), s.range()));
                        }));
                result.add(slider("shield.hold", text("Утримання сокири (мс)", "Удержание топора (мс)", "Axe hold (ms)"), "",
                        () -> ShieldBreaker.settings().holdMs(), v -> {
                            var s = ShieldBreaker.settings();
                            return ShieldBreaker.update(new ShieldBreaker.Settings(s.onlyPlayers(), v.intValue(), s.range()));
                        }, 200, 1000, 10));
                result.add(slider("shield.range", text("Дальність виявлення", "Дальность обнаружения", "Detection range"), "",
                        () -> ShieldBreaker.settings().range(), v -> {
                            var s = ShieldBreaker.settings();
                            return ShieldBreaker.update(new ShieldBreaker.Settings(s.onlyPlayers(), s.holdMs(), v.doubleValue()));
                        }, 2, 6, .1));
            }
            case "KillAura (Crits)" -> combat(result);
            case "Auto Armor" -> result.add(combatSuiteToggle("armor.stationary",
                    text("Лише стоячи", "Только стоя", "Only while stationary"), "", Option.ARMOR_STATIONARY));
            case "Auto GApple" -> result.add(combatSuiteSlider("gapple.health",
                    text("Поріг здоров’я (HP)", "Порог здоровья (HP)", "Health threshold (HP)"), "", Option.APPLE_HEALTH, 1));
            case "Auto Potion" -> {
                result.add(new Control("potion.effects", Kind.MULTISELECT,
                        text("Ефекти зіль", "Эффекты зелий", "Potion effects"),
                        text("Кидає вибране зілля, коли приціл біля ніг",
                                "Бросает выбранное зелье при наведении рядом с ногами",
                                "Throw a selected potion when aiming near your feet"),
                        () -> CombatSuiteSettings.get(Option.POTION_EFFECTS),
                        value -> CombatSuiteSettings.set(Option.POTION_EFFECTS, ((Number) value).intValue()),
                        List.of(text("Швидкість", "Скорость", "Speed"),
                                text("Зцілення", "Лечение", "Healing"),
                                text("Вогнестійкість", "Огнестойкость", "Fire resistance"),
                                text("Сила", "Сила", "Strength")), 0, 0, 0));
                result.add(combatSuiteSlider("potion.health", text("Зцілення за HP", "Лечение по HP", "Healing threshold (HP)"),
                        "", Option.POTION_HEALTH, 1));
            }
            case "Auto Totem" -> {
                result.add(slider("totem.health", text("Поріг здоров’я (HP)", "Порог здоровья (HP)", "Health threshold (HP)"),
                        "", () -> CombatSuiteSettings.get(Option.TOTEM_HEALTH_HALVES) / 2.0,
                        value -> CombatSuiteSettings.set(Option.TOTEM_HEALTH_HALVES, (int) Math.round(value.doubleValue() * 2)),
                        1, 20, .5));
                result.add(combatSuiteToggle("totem.restore",
                        text("Повертати предмет", "Возвращать предмет", "Restore previous held item"), "", Option.TOTEM_RESTORE));
                result.add(combatSuiteToggle("totem.plain",
                        text("Звичайні тотеми першими", "Обычные тотемы первыми", "Prefer plain totems"),
                        "", Option.TOTEM_PREFER_PLAIN));
                result.add(combatSuiteToggle("totem.skipFood",
                        text("Чекати закінчення їжі", "Дождаться окончания еды", "Wait until eating finishes"),
                        "", Option.TOTEM_SKIP_FOOD));
                result.add(choice("totem.hand", text("Рука для тотема", "Рука для тотема", "Totem hand"), "",
                        () -> CombatSuiteSettings.get(Option.TOTEM_HAND), v -> CombatSuiteSettings.set(Option.TOTEM_HAND, v),
                        List.of(text("Друга рука", "Вторая рука", "Offhand"), text("Основна рука", "Основная рука", "Main hand"))));
                result.add(combatSuiteToggle("totem.absorption",
                        text("Враховувати золоті серця", "Учитывать золотые сердца", "Count absorption hearts"),
                        "", Option.TOTEM_ABSORPTION));
                result.add(combatSuiteToggle("totem.cooldown",
                        text("Пропускати тотеми на перезарядці", "Пропускать тотемы на перезарядке", "Skip totems on cooldown"),
                        "", Option.TOTEM_SKIP_COOLDOWN));
                result.add(combatSuiteToggle("totem.firework",
                        text("Залишати феєрверк у другій руці", "Оставлять фейерверк во второй руке", "Keep offhand firework"),
                        "", Option.TOTEM_KEEP_FIREWORK));
                result.add(combatSuiteToggle("totem.fall", text("Захист при падінні", "Защита при падении", "Fall protection"),
                        "", Option.TOTEM_FALL));
                result.add(combatSuiteToggle("totem.elytra", text("Окремий поріг з елітрами", "Отдельный порог с элитрами", "Separate elytra threshold"),
                        "", Option.TOTEM_ELYTRA));
                result.add(halfUnitSlider("totem.elytraHealth", text("Здоров’я в польоті (HP)", "Здоровье в полёте (HP)", "Health while gliding (HP)"),
                        Option.TOTEM_ELYTRA_HEALTH_HALVES));
                result.add(new Control("totem.hazards", Kind.MULTISELECT, text("Реагувати на загрози", "Реагировать на угрозы", "Threats to consider"),
                        text("Враховує сутності, які клієнт бачить поруч",
                                "Учитывает сущности, видимые клиенту поблизости",
                                "Consider nearby entities loaded on the client"),
                        () -> CombatSuiteSettings.get(Option.TOTEM_HAZARDS),
                        v -> CombatSuiteSettings.set(Option.TOTEM_HAZARDS, ((Number) v).intValue()),
                        List.of(text("Кристали", "Кристаллы", "Crystals"), "TNT", text("Тризубці", "Трезубцы", "Tridents")), 0, 0, 0));
                result.add(halfUnitSlider("totem.tntRange", text("Радіус TNT", "Радиус TNT", "TNT radius"),
                        Option.TOTEM_TNT_RANGE_HALVES));
            }
            case "Fast Bow" -> result.add(combatSuiteSlider("bow.chargeTicks",
                    text("Тривалість натягу (тіки)", "Длительность натяжения (тики)", "Draw duration (ticks)"),
                    "", Option.BOW_CHARGE_TICKS, 1));
            case "Tape Mouse" -> {
                result.add(choice("mouse.button", text("Кнопка", "Кнопка", "Button"), "",
                        () -> CombatSuiteSettings.get(Option.CLICK_BUTTON), value -> CombatSuiteSettings.set(Option.CLICK_BUTTON, value),
                        List.of(text("Використання", "Использование", "Use"), text("Атака", "Атака", "Attack"))));
                result.add(combatSuiteSlider("mouse.interval", text("Інтервал (мс)", "Интервал (мс)", "Interval (ms)"),
                        "", Option.CLICK_INTERVAL_MS, 50));
                result.add(combatSuiteToggle("mouse.skipUsing",
                        text("Пропускати під час використання", "Пропускать во время использования", "Skip while using an item"),
                        "", Option.CLICK_SKIP_WHILE_USING));
            }
            case "Velocity" -> result.add(slider("velocity.force", text("Сила відкидання", "Сила отбрасывания", "Knockback strength"),
                    text("Частка отриманого відкидання", "Доля полученного отбрасывания", "Fraction of received knockback"),
                    () -> Velocity.force(), v -> { Velocity.setForce(v.floatValue()); return true; }, 0, 1, .01));
            case "Atmosphere" -> atmosphere(result);
            case "Target ESP" -> result.addAll(targetEspControls());
            case "Marks" -> {
                result.add(new Control("marks.color", Kind.COLOR, text("Колір", "Цвет", "Color"), "",
                        () -> Marks.color() | 0xFF000000,
                        v -> Marks.applyStyle(((Number) v).intValue(), Marks.size(), Marks.opacity()), List.of(), 0, 0, 0));
                result.add(slider("marks.size", text("Розмір", "Размер", "Size"), "",
                        Marks::size, v -> Marks.applyStyle(Marks.color(), v.intValue(), Marks.opacity()), Marks.MIN_SIZE, Marks.MAX_SIZE, 1));
                result.add(slider("marks.opacity", text("Прозорість", "Прозрачность", "Opacity"), "",
                        Marks::opacity, v -> Marks.applyStyle(Marks.color(), Marks.size(), v.intValue()), Marks.MIN_OPACITY, Marks.MAX_OPACITY, 1));
            }
            case "Dance" -> result.add(choice("dance.style", text("Танець", "Танец", "Dance style"), "",
                    () -> Dance.style().ordinal(), v -> { Dance.setStyle(Dance.Style.values()[v]); return true; },
                    Arrays.stream(Dance.Style.values()).map(Dance.Style::label).toList()));
            case "AutoSwap" -> autoSwap(result);
            default -> { }
        }
        return List.copyOf(result);
    }

    private static void noRender(List<Control> result) {
        for (var effect : NoRender.Effect.values()) {
            String label = switch (effect) {
                case DARKNESS -> text("Темрява", "Тьма", "Darkness");
                case SLOWNESS -> text("Сповільнення", "Замедление", "Slowness");
                case NAUSEA -> text("Нудота", "Тошнота", "Nausea");
                case BLINDNESS -> text("Сліпота", "Слепота", "Blindness");
                case MINING_FATIGUE -> text("Втомлення", "Утомление", "Mining Fatigue");
                case WEAKNESS -> text("Слабкість", "Слабость", "Weakness");
                case WITHER -> text("Іссушення", "Иссушение", "Wither");
            };
            result.add(toggle("noRender." + effect.name().toLowerCase(java.util.Locale.ROOT), label, "",
                    () -> NoRender.selected(effect), enabled -> NoRender.setSelected(effect, enabled)));
        }
    }

    private static void radiusVisualizer(List<Control> result) {
        result.add(toggle("radius.enabled", text("Увімкнути візуалізацію радіуса", "Включить визуализацию радиуса", "Enable Radius Visualizer"),
                text("Локальне коло біля гравця. Не підтверджує серверну зону або місце встановлення.",
                        "Локальный круг около игрока. Не подтверждает серверную зону или место установки.",
                        "Local player-centered display. Does not confirm server range or placement."),
                RadiusVisualizer::isEnabled, RadiusVisualizer::setEnabled));
        result.add(toggle("radius.measure", text("Виміряти радіус", "Измерить радиус", "Measure radius"),
                text("Позначити центр і виміряти всі 360 точок контуру в блоках.",
                        "Отметить центр и измерить все 360 точек контура в блоках.",
                        "Mark the center and measure all 360 rim vertices in blocks."),
                RadiusVisualizer::isMeasuring, RadiusVisualizer::setMeasuring));
        for (var kind : RadiusVisualizer.ItemKind.values()) {
            String id = "radius." + kind.id();
            String label = kind.label() + (kind.fixedRadius() ? text(" · 10 блоків", " · 10 блоков", " · 10 blocks") : "");
            result.add(toggle(id + ".show", label, text("Показувати, тримаючи предмет у будь-якій руці",
                    "Показывать при удержании предмета в любой руке", "Show while holding this item in either hand"),
                    () -> RadiusVisualizer.settings(kind).show(), v -> {
                        var s = RadiusVisualizer.settings(kind);
                        return RadiusVisualizer.update(kind, new RadiusVisualizer.ItemSettings(v, s.radiusScale(), s.fillOpacity(), s.outlineThickness(), s.color()));
                    }));
            if (!kind.fixedRadius()) {
                result.add(slider(id + ".scale", kind.label() + " · " + text("Масштаб радіуса", "Масштаб радиуса", "Radius scale"),
                        text("Базовий радіус прикладу: ", "Базовый радиус примера: ", "Source display radius: ") + kind.defaultRadius(),
                        () -> RadiusVisualizer.settings(kind).radiusScale(), v -> {
                            var s = RadiusVisualizer.settings(kind);
                            return RadiusVisualizer.update(kind, new RadiusVisualizer.ItemSettings(s.show(), v.doubleValue(), s.fillOpacity(), s.outlineThickness(), s.color()));
                        }, .1, 3, .05));
            }
            result.add(slider(id + ".opacity", kind.label() + " · " + text("Прозорість заливки", "Прозрачность заливки", "Fill opacity"), "",
                    () -> RadiusVisualizer.settings(kind).fillOpacity(), v -> {
                        var s = RadiusVisualizer.settings(kind);
                        return RadiusVisualizer.update(kind, new RadiusVisualizer.ItemSettings(s.show(), s.radiusScale(), v.doubleValue(), s.outlineThickness(), s.color()));
                    }, 0, 1, .01));
            result.add(slider(id + ".thickness", kind.label() + " · " + text("Товщина контуру", "Толщина контура", "Outline thickness"), "",
                    () -> RadiusVisualizer.settings(kind).outlineThickness(), v -> {
                        var s = RadiusVisualizer.settings(kind);
                        return RadiusVisualizer.update(kind, new RadiusVisualizer.ItemSettings(s.show(), s.radiusScale(), s.fillOpacity(), v.doubleValue(), s.color()));
                    }, .5, 6, .1));
            result.add(new Control(id + ".color", Kind.COLOR, kind.label() + " · " + text("Колір", "Цвет", "Color"), "",
                    () -> RadiusVisualizer.settings(kind).color(), value -> {
                        var s = RadiusVisualizer.settings(kind);
                        return RadiusVisualizer.update(kind, new RadiusVisualizer.ItemSettings(s.show(), s.radiusScale(), s.fillOpacity(), s.outlineThickness(), ((Number) value).intValue()));
                    }, List.of(), 0, 0, 0));
        }
    }

    private static void jumpCircles(List<Control> result) {
        result.add(choice("jump.mode", text("Режим", "Режим", "Mode"), "",
                () -> JumpCircles.settings().mode().ordinal(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(JumpCircles.Mode.values()[v], s.durationMs(),
                            s.radius(), s.waveStrength(), s.waveRadius(), s.waveDurationMs(), s.distortion(), s.color()));
                }, Arrays.stream(JumpCircles.Mode.values()).map(JumpCircles.Mode::label).toList()));
        result.add(slider("jump.duration", text("Тривалість (мс)", "Длительность (мс)", "Duration (ms)"), "",
                () -> JumpCircles.settings().durationMs(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), v.intValue(), s.radius(),
                            s.waveStrength(), s.waveRadius(), s.waveDurationMs(), s.distortion(), s.color()));
                }, 200, 3000, 10));
        result.add(slider("jump.radius", text("Радіус", "Радиус", "Radius"), "",
                () -> JumpCircles.settings().radius(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), v.doubleValue(),
                            s.waveStrength(), s.waveRadius(), s.waveDurationMs(), s.distortion(), s.color()));
                }, 0, 5, .1));
        result.add(slider("jump.waveStrength", text("Сила хвилі", "Сила волны", "Wave strength"), "",
                () -> JumpCircles.settings().waveStrength(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), s.radius(),
                            v.doubleValue(), s.waveRadius(), s.waveDurationMs(), s.distortion(), s.color()));
                }, 0, 2, .05));
        result.add(slider("jump.waveRadius", text("Радіус хвилі", "Радиус волны", "Wave radius"), "",
                () -> JumpCircles.settings().waveRadius(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), s.radius(),
                            s.waveStrength(), v.doubleValue(), s.waveDurationMs(), s.distortion(), s.color()));
                }, .5, 10, .1));
        result.add(slider("jump.waveDuration", text("Тривалість хвилі (мс)", "Длительность волны (мс)", "Wave duration (ms)"), "",
                () -> JumpCircles.settings().waveDurationMs(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), s.radius(),
                            s.waveStrength(), s.waveRadius(), v.intValue(), s.distortion(), s.color()));
                }, 150, 2500, 10));
        result.add(slider("jump.distortion", text("Спотворення", "Искажение", "Distortion"), "",
                () -> JumpCircles.settings().distortion(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), s.radius(),
                            s.waveStrength(), s.waveRadius(), s.waveDurationMs(), v.doubleValue(), s.color()));
                }, 0, 3, .05));
        result.add(new Control("jump.color", Kind.COLOR, text("Колір", "Цвет", "Color"), "",
                () -> JumpCircles.settings().color(), v -> {
                    var s = JumpCircles.settings();
                    return JumpCircles.update(new JumpCircles.Settings(s.mode(), s.durationMs(), s.radius(),
                            s.waveStrength(), s.waveRadius(), s.waveDurationMs(), s.distortion(), ((Number) v).intValue()));
                }, List.of(), 0, 0, 0));
    }

    private static void motionBlur(List<Control> result) {
        result.add(slider("motion.strength", text("Інтенсивність", "Интенсивность", "Strength"), "",
                () -> MotionBlur.settings().strength(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(v.doubleValue(), s.samples(), s.depth(),
                            s.centered(), s.thirdPerson(), s.refreshCompensation()));
                }, 0, 3, .05));
        result.add(slider("motion.samples", text("Кількість семплів", "Количество семплов", "Samples"), "",
                () -> MotionBlur.settings().samples(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(s.strength(), v.intValue(), s.depth(),
                            s.centered(), s.thirdPerson(), s.refreshCompensation()));
                }, 4, 128, 1));
        result.add(toggle("motion.depth", text("Ураховувати глибину", "Учитывать глубину", "Use depth"), "",
                () -> MotionBlur.settings().depth(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(s.strength(), s.samples(), v,
                            s.centered(), s.thirdPerson(), s.refreshCompensation()));
                }));
        result.add(toggle("motion.centered", text("Центрувати", "Центрировать", "Centered"), "",
                () -> MotionBlur.settings().centered(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(s.strength(), s.samples(), s.depth(),
                            v, s.thirdPerson(), s.refreshCompensation()));
                }));
        result.add(toggle("motion.thirdPerson", text("У третьої особі", "От третьего лица", "Third person"), "",
                () -> MotionBlur.settings().thirdPerson(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(s.strength(), s.samples(), s.depth(),
                            s.centered(), v, s.refreshCompensation()));
                }));
        result.add(toggle("motion.refresh", text("Компенсація FPS", "Компенсация FPS", "Refresh compensation"), "",
                () -> MotionBlur.settings().refreshCompensation(), v -> {
                    var s = MotionBlur.settings();
                    return MotionBlur.update(new MotionBlur.Settings(s.strength(), s.samples(), s.depth(),
                            s.centered(), s.thirdPerson(), v));
                }));
    }
    static List<Control> targetEspControls() {
        var styles = TargetEsp.Style.values();
        var triggers = TargetEsp.Trigger.values();
        return List.of(
                choice("target.style", text("Стиль", "Стиль", "Style"), "",
                        () -> TargetEsp.settings().style().ordinal(), v -> {
                            var s = TargetEsp.settings();
                            return TargetEsp.update(new Settings(styles[v], s.trigger(), s.size(), s.opacity(), s.color(),
                                    s.speed(), s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()));
                        }, Arrays.stream(styles).map(TargetEsp.Style::label).toList()),
                choice("target.trigger", text("Показувати", "Показывать", "Show on"), "",
                        () -> TargetEsp.settings().trigger().ordinal(), v -> {
                            var s = TargetEsp.settings();
                            return TargetEsp.update(new Settings(s.style(), triggers[v], s.size(), s.opacity(), s.color(),
                                    s.speed(), s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()));
                        }, Arrays.stream(triggers).map(TargetEsp.Trigger::label).toList()),
                new Control("target.color", Kind.COLOR, text("Колір", "Цвет", "Color"), "",
                        () -> TargetEsp.settings().color() | 0xFF000000, v -> {
                            var s = TargetEsp.settings();
                            return TargetEsp.update(new Settings(s.style(), s.trigger(), s.size(), s.opacity(), (int) v & 0xFFFFFF,
                                    s.speed(), s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()));
                        }, List.of(), 0, 0, 0),
                targetSlider("target.size", text("Розмір (%)", "Размер (%)", "Size (%)"), Settings::size,
                        (s, v) -> new Settings(s.style(), s.trigger(), v.intValue(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()), 70, 145, 1),
                targetSlider("target.opacity", text("Непрозорість (%)", "Непрозрачность (%)", "Opacity (%)"), Settings::opacity,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), v.intValue(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()), 20, 100, 1),
                targetSlider("target.speed", text("Швидкість", "Скорость", "Speed"), Settings::speed,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), v.doubleValue(),
                                s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()), .1, 2, .1),
                targetSlider("target.hold", text("Тривалість після удару (с)", "Длительность после удара (с)", "Hold after hit (s)"), Settings::holdSeconds,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                v.doubleValue(), s.thickness(), s.radius(), s.density(), s.tail(), s.glow()), .3, 10, .1),
                targetSlider("target.thickness", text("Товщина", "Толщина", "Thickness"), Settings::thickness,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), v.doubleValue(), s.radius(), s.density(), s.tail(), s.glow()), .04, .4, .01),
                targetSlider("target.radius", text("Радіус", "Радиус", "Radius"), Settings::radius,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), v.doubleValue(), s.density(), s.tail(), s.glow()), .4, 1.6, .05),
                targetSlider("target.density", text("Щільність", "Плотность", "Density"), Settings::density,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), s.radius(), v.intValue(), s.tail(), s.glow()), 30, 220, 2),
                targetSlider("target.tail", text("Довжина шлейфа", "Длина шлейфа", "Trail length"), Settings::tail,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), s.radius(), s.density(), v.intValue(), s.glow()), 0, 12, 1),
                targetSlider("target.glow", text("Світіння", "Свечение", "Glow"), Settings::glow,
                        (s, v) -> new Settings(s.style(), s.trigger(), s.size(), s.opacity(), s.color(), s.speed(),
                                s.holdSeconds(), s.thickness(), s.radius(), s.density(), s.tail(), v.doubleValue()), .2, 3, .05)
        );
    }

    private static void helper(List<Control> result) {
        result.add(helperText("mode", text("Режим сервера (як у реєстрі)", "Режим сервера (как в реестре)", "Server mode (registry name)")));
        result.add(helperToggle("detector", text("Розпізнавання предметів", "Распознавание предметов", "Item recognition")));
        result.add(helperToggle("cooldowns", text("Підтверджені перезарядки", "Подтверждённые перезарядки", "Confirmed cooldowns")));
        result.add(helperToggle("radius", text("3D-зони", "3D-зоны", "3D zones")));
        result.add(helperToggle("showTrap", text("Зона трапки", "Зона трапки", "Trap zone")));
        result.add(helperToggle("showSlab", text("Зона пласта", "Зона пласта", "Slab zone")));
        result.add(helperSlider("opacity", text("Прозорість заливки", "Прозрачность заливки", "Fill opacity"), 0, .8, .01));
        result.add(helperSlider("thickness", text("Товщина контуру", "Толщина контура", "Outline thickness"), .5, 5, .1));
        result.add(helperSlider("renderDistance", text("Дальність зон", "Дальность зон", "Zone render distance"), 4, 128, 1));
        result.add(new Control("helper.color", Kind.COLOR, text("Колір зони", "Цвет зоны", "Zone color"), "",
                () -> com.dash.client.client.helper.HelperConfig.value("color"),
                v -> com.dash.client.client.helper.HelperConfig.set("color", v), List.of(), 0, 0, 0));
        result.add(helperToggle("hud", "HUD"));
        result.add(helperToggle("names", text("Назви предметів", "Названия предметов", "Item names")));
        result.add(helperToggle("times", text("Час перезарядки", "Время перезарядки", "Cooldown time")));
        result.add(helperToggle("ready", text("Статус готовності", "Статус готовности", "Ready status")));
        result.add(helperSlider("hudScale", text("Масштаб HUD", "Масштаб HUD", "HUD scale"), .5, 2, .05));
        result.add(helperSlider("hudOpacity", text("Непрозорість HUD", "Непрозрачность HUD", "HUD opacity"), .2, 1, .05));
        result.add(helperToggle("diagnostics", text("Діагностика власних предметів", "Диагностика своих предметов", "Own-item diagnostics")));
        for (String item : List.of("trap", "slab")) {
            String name = item.equals("trap") ? text("Трапка", "Трапка", "Trap") : text("Пласт", "Пласт", "Slab");
            result.add(helperText(item + ".source", name + " · " + text("джерело перевірених даних", "источник проверенных данных", "verified data source")));
            result.add(choice("helper." + item + ".anchor", name + " · " + text("центр зони", "центр зоны", "zone center"),
                    text("Без перевірених параметрів зона не відображається", "Без проверенных параметров зона не отображается", "Unknown geometry is never guessed"),
                    () -> ((Number) com.dash.client.client.helper.HelperConfig.value(item + ".anchor")).intValue(),
                    v -> com.dash.client.client.helper.HelperConfig.set(item + ".anchor", com.dash.client.client.helper.HelperConfig.Anchor.values()[v].name()),
                    List.of(text("Невідомо", "Неизвестно", "Unknown"), text("Гравець", "Игрок", "Player"), text("Вибраний блок", "Выбранный блок", "Target block"))));
            result.add(choice("helper." + item + ".shape", name + " · " + text("форма", "форма", "shape"), "",
                    () -> ((Number) com.dash.client.client.helper.HelperConfig.value(item + ".shape")).intValue(),
                    v -> com.dash.client.client.helper.HelperConfig.set(item + ".shape", com.dash.client.client.helper.HelperConfig.Shape.values()[v].name()),
                    List.of(text("Коло", "Круг", "Circle"), text("Область", "Область", "Box"))));
            result.add(helperSlider(item + ".radius", name + " · " + text("радіус", "радиус", "radius"), 0, 64, .5));
            result.add(helperSlider(item + ".width", name + " · " + text("ширина", "ширина", "width"), 0, 64, .5));
            result.add(helperSlider(item + ".depth", name + " · " + text("глибина", "глубина", "depth"), 0, 64, .5));
            result.add(helperSlider(item + ".height", name + " · " + text("висота", "высота", "height"), 0, 32, .5));
            result.add(helperSlider(item + ".cooldownSeconds", name + " · " + text("перевірений cooldown (с)", "проверенный cooldown (с)", "verified cooldown (s)"), 0, 3600, .5));
            result.add(helperText(item + ".confirmationMessage", name + " · " + text("повідомлення активації", "сообщение активации", "activation confirmation")));
        }
    }

    private static Control helperToggle(String field, String label) {
        return toggle("helper." + field, label, "", () -> Boolean.TRUE.equals(com.dash.client.client.helper.HelperConfig.value(field)),
                v -> com.dash.client.client.helper.HelperConfig.set(field, v));
    }

    private static Control helperSlider(String field, String label, double min, double max, double step) {
        return slider("helper." + field, label, "", () -> (Number) com.dash.client.client.helper.HelperConfig.value(field),
                v -> com.dash.client.client.helper.HelperConfig.set(field, v), min, max, step);
    }

    private static Control helperText(String field, String label) {
        return new Control("helper." + field, Kind.TEXT, label, "", () -> com.dash.client.client.helper.HelperConfig.value(field),
                v -> com.dash.client.client.helper.HelperConfig.set(field, v), List.of(), 0, 0, 0);
    }

    private static Control targetSlider(String id, String label, Function<Settings, Number> read,
                                        BiFunction<Settings, Number, Settings> change, double min, double max, double step) {
        return slider(id, label, "", () -> read.apply(TargetEsp.settings()),
                v -> TargetEsp.update(change.apply(TargetEsp.settings(), v)), min, max, step);
    }

    static String description(DashClientClient.DashboardModule module) {
        return switch (module.id()) {
            case "Trigger Bot" -> text("Удар по цілі та керована доводка", "Удар по цели и управляемая доводка", "Target timing and configurable aim correction");
            case "Aim Assist" -> text("Плавна допомога прицілюванню", "Плавная помощь прицеливанию", "Smooth, configurable aim assistance");
            case "KillAura (Crits)" -> text("Вибір цілі, ротації та час удару", "Выбор цели, ротации и время удара", "Target selection, rotations and attack timing");
            case "Auto Armor" -> text("Одягає кращу доступну броню", "Надевает лучшую доступную броню", "Equip better available armor");
            case "Auto GApple" -> text("Їсть золоте яблуко за низького здоров’я", "Ест золотое яблоко при низком здоровье", "Eat a golden apple at low health");
            case "Auto Potion" -> text("Кидає вибрані вибухові зілля біля ніг", "Бросает выбранные взрывные зелья под ноги", "Throw selected splash potions near your feet");
            case "Auto Totem" -> text("Ставить тотем у вибрану руку за небезпеки", "Ставит тотем в выбранную руку при опасности", "Equip a totem in the selected hand when in danger");
            case "Fast Bow" -> text("Відпускає лук після заданого натягу", "Отпускает лук после заданного натяжения", "Release the bow after a configured draw");
            case "No Friend Damage" -> text("Блокує власні удари по друзях зі списку", "Блокирует свои удары по друзьям из списка", "Block your attacks against listed friends");
            case "Tape Mouse" -> text("Повторює дію утримуваної кнопки в одиночній грі", "Повторяет действие удерживаемой кнопки в одиночной игре", "Repeat a held action in an unshared solo world");
            case "Auto Explosion" -> text("Допомагає з кліком по кристалу в одиночній грі", "Помогает с кликом по кристаллу в одиночной игре", "Assist manual crystal use in an unshared solo world");
            case "Velocity" -> text("Керування отриманим відкиданням", "Управление полученным отбрасыванием", "Adjust received knockback");
            case "Atmosphere" -> text("Небо, хмари, імла й освітлення", "Небо, облака, дымка и освещение", "Sky, clouds, haze and lighting");
            case "No Render" -> text("Приховує лише візуальні ознаки вибраних ефектів.",
                    "Скрывает только визуальные признаки выбранных эффектов.",
                    "Hide selected visuals while status effects stay active.");
            case "Target ESP" -> text("Анімована позначка поточної цілі", "Анимированная метка текущей цели", "Animated indicator around the current target");
            case "RadiusVisualizer" -> text("Коло прикладу навколо гравця для предметів у руках; не серверний радіус чи прогноз встановлення.",
                    "Круг примера вокруг игрока для предметов в руках; не серверный радиус или прогноз установки.",
                    "Player-relative item display presets, not server ranges or placement predictions.");
            case "FTHelper" -> text("Розпізнавання предметів, підтверджені перезарядки та 3D-зони з перевірених даних.",
                    "Распознавание предметов, подтверждённые перезарядки и 3D-зоны по проверенным данным.",
                    "Item recognition, confirmed cooldowns and 3D zones from verified data.");
            case "Trap Preview" -> text("Показує місце трапки. Зелений контур означає, що нова клітка оточила гравця.",
                    "Показывает место ловушки. Зелёный контур означает, что новая клетка окружила игрока.",
                    "Preview the trap location. A green outline means the new cage surrounded a player.");
            case "TNT Timer" -> text("Секунди до вибуху над підпаленим TNT.",
                    "Секунды до взрыва над подожжённым TNT.",
                    "Show seconds until detonation above primed TNT.");
            case "Marks" -> text("Мітки світу з відстанню до них", "Метки мира с расстоянием до них", "World markers and distance indicators");
            case "AutoSwap" -> text("Вибір аксесуарів для лівої руки", "Выбор аксессуаров для левой руки", "Choose defensive and offensive offhand accessories");
            case "Swap Bind" -> text("Пари предметів і клавіші заміни", "Пары предметов и клавиши замены", "Item pairs and dedicated swap bindings");
            case "Consumable Bind" -> text("Використання витратників за клавішею", "Использование расходников по клавише", "Use configured consumables with a hotkey");
            case "Auto Warden" -> text("Автопошук повторює обхід у радіусі 128 блоків до ліміту або повного інвентарю.",
                    "Автопоиск повторяет обход в радиусе 128 блоков до лимита или полного инвентаря.",
                    "Patrols within 128 blocks until the chest limit or full inventory.");
            case "No Slow" -> NoSlow.description();
            case "AutoBuy" -> text("Правила купівлі аукціонних лотів", "Правила покупки аукционных лотов", "Auction item rules and price limits");
            case "AutoSell" -> text("Налаштування продажу на аукціоні", "Настройка продажи на аукционе", "Configure auction selling");
            case "Playlist" -> text("Локальна музика та плейлисти", "Локальная музыка и плейлисты", "Local music playback and playlists");
            case "Wings" -> text("Анімовані косметичні крила", "Анимированные косметические крылья", "Animated cosmetic wings");
            case "Goth Skin" -> text("Локальний косметичний образ", "Локальный косметический образ", "Local cosmetic appearance");
            case "China Hat" -> text("Косметичний конусний капелюх", "Косметическая коническая шляпа", "Cosmetic conical hat");
            case "Watermark" -> text("Ім'я, аватар та статистика гри", "Имя, аватар и статистика игры", "Player identity and live game statistics");
            case "Freelook" -> text("Вільний огляд навколо персонажа", "Свободный обзор вокруг персонажа", "Look freely around your character");
            case "Zoom" -> text("Наближення з керуванням колесом", "Приближение с управлением колесом", "Zoom with mouse-wheel adjustment");
            case "Name Protect" -> text("Приховування свого ніку в інтерфейсі", "Скрытие своего ника в интерфейсе", "Mask your name in interface text");
            case "Base Finder" -> text("Позначки видимих сховищ у чанках", "Метки видимых хранилищ в чанках", "Mark storage containers in loaded chunks");
            default -> text("Налаштування модуля · ", "Настройки модуля · ", "Module settings · ") + module.category();
        };
    }

    private static Control combatSuiteToggle(String id, String label, String description, Option option) {
        return toggle(id, label, description, () -> CombatSuiteSettings.on(option),
                value -> CombatSuiteSettings.set(option, value ? 1 : 0));
    }

    private static Control combatSuiteSlider(String id, String label, String description, Option option, int step) {
        return slider(id, label, description, () -> CombatSuiteSettings.get(option),
                value -> CombatSuiteSettings.set(option, value.intValue()), option.min, option.max, step);
    }

    private static Control halfUnitSlider(String id, String label, Option option) {
        return slider(id, label, "", () -> CombatSuiteSettings.get(option) / 2.0,
                value -> CombatSuiteSettings.set(option, (int) Math.round(value.doubleValue() * 2)),
                option.min / 2.0, option.max / 2.0, .5);
    }

    static String hitChanceLabel() {
        return text("Шанс влучання (%)", "Шанс попадания (%)", "Hit chance (%)");
    }

    private static void trigger(List<Control> out) {
        out.add(toggle("trigger.rotation", text("Доводка до цілі", "Доводка до цели", "Target rotation"), "",
                () -> TriggerBot.settings().rotationEnabled(), v -> updateTrigger("rotation", v)));
        boolean rw = TriggerBot.settings().rotationStyle() == RotationStyle.RW;
        out.add(choice("trigger.style", text("Тип ротацій", "Тип ротаций", "Rotation style"),
                rw ? text("RW · Огляд керується мишею", "RW · Обзор управляется мышью",
                        "RW · Mouse-controlled view") : "",
                () -> TriggerBot.settings().rotationStyle().ordinal(), v -> updateTrigger("style", v), rotationNames()));
        if (rw) {
            out.add(slider("trigger.hitChance", hitChanceLabel(),
                    text("100% без навмисних промахів", "100% без намеренных промахов", "100% disables deliberate misses"),
                    () -> TriggerBot.settings().hitChance(),
                    v -> TriggerBot.update(TriggerBot.settings().withHitChance(v.intValue())),
                    TriggerBot.MIN_HIT_CHANCE, TriggerBot.MAX_HIT_CHANCE, 1));
        } else {
            out.add(toggle("trigger.silent", text("Приховане обертання", "Скрытое вращение", "Silent rotation"), "",
                    () -> TriggerBot.settings().silentRotation(), v -> updateTrigger("silent", v)));
        }
        out.add(choice("trigger.priority", text("Пріоритет цілі", "Приоритет цели", "Target priority"), "",
                () -> TriggerBot.settings().priority().ordinal(), v -> updateTrigger("priority", v), priorityNames()));
        out.add(slider("trigger.range", text("Дальність", "Дальность", "Range"), "",
                () -> TriggerBot.settings().range(), v -> updateTrigger("range", v), TriggerBot.MIN_RANGE, TriggerBot.MAX_RANGE, .1));
        out.add(slider("trigger.fov", "FOV", text("Кут вибору цілі", "Угол выбора цели", "Target selection angle"),
                () -> TriggerBot.settings().fov(), v -> updateTrigger("fov", v), 1, 360, 1));
        out.add(new Control("trigger.targets", Kind.MULTISELECT, text("Типи цілей", "Типы целей", "Target types"), "",
                () -> triggerMask(TriggerBot.settings()), v -> updateTrigger("targets", v),
                List.of(text("Гравці", "Игроки", "Players"), text("Ворожі", "Враждебные", "Hostile"),
                        text("Нейтральні", "Нейтральные", "Neutral"), text("Мирні", "Мирные", "Passive")), 0, 0, 0));
        out.add(toggle("trigger.friends", text("Ігнорувати друзів", "Игнорировать друзей", "Ignore friends"), "",
                () -> TriggerBot.settings().ignoreFriends(), v -> updateTrigger("friends", v)));
        out.add(choice("trigger.attackMode", text("Режим атаки", "Режим атаки", "Attack mode"), "",
                () -> TriggerBot.settings().attackMode().ordinal(),
                v -> TriggerBot.update(TriggerBot.settings().withAttackMode(TriggerBot.AttackMode.values()[v])),
                List.of(text("Звичайний", "Обычный", "Normal"), text("Розумний", "Умный", "Smart"),
                        text("Лише крити", "Только криты", "Criticals only"))));
        out.add(toggle("trigger.weaponOnly", text("Лише зі зброєю", "Только с оружием", "Melee weapon only"), "",
                () -> TriggerBot.settings().weaponOnly(),
                v -> TriggerBot.update(TriggerBot.settings().withWeaponOnly(v))));
        out.add(slider("trigger.minAttackIntervalMs", attackIntervalLabel(),
                text("Додаткова пауза між ударами", "Дополнительная пауза между ударами", "Additional delay between attacks"),
                () -> TriggerBot.settings().minAttackIntervalMs(), v -> updateTrigger("minAttackIntervalMs", v),
                0, TriggerBot.MAX_ATTACK_INTERVAL_MS, TriggerBot.ATTACK_INTERVAL_STEP_MS));
        out.add(toggle("trigger.sprint", text("Скидати спринт", "Сбрасывать спринт", "Reset sprint"), "",
                () -> TriggerBot.settings().sprintReset(), v -> updateTrigger("sprint", v)));
        out.add(toggle("trigger.shield", text("Ламати щит", "Ломать щит", "Shield breaker"), "",
                () -> TriggerBot.settings().shieldBreaker(), v -> updateTrigger("shield", v)));
        attackFilters(out, "trigger", () -> TriggerBot.settings().attackFilters(),
                filters -> TriggerBot.update(TriggerBot.settings().withAttackFilters(filters)));
    }

    private static int triggerMask(TriggerBot.Settings s) {
        return (s.players() ? 1 : 0) | (s.hostile() ? 2 : 0) | (s.neutral() ? 4 : 0) | (s.passive() ? 8 : 0);
    }

    private static boolean updateTrigger(String field, Object value) {
        var s = TriggerBot.settings();
        int mask = field.equals("targets") ? ((Number) value).intValue() : triggerMask(s);
        return TriggerBot.update(new TriggerBot.Settings(
                field.equals("rotation") ? (Boolean) value : s.rotationEnabled(),
                field.equals("style") ? RotationStyle.values()[((Number) value).intValue()] : s.rotationStyle(),
                field.equals("silent") ? (Boolean) value : s.silentRotation(),
                field.equals("priority") ? DashCombat.SortMode.values()[((Number) value).intValue()] : s.priority(),
                field.equals("range") ? ((Number) value).doubleValue() : s.range(),
                field.equals("fov") ? ((Number) value).doubleValue() : s.fov(),
                (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0,
                field.equals("friends") ? (Boolean) value : s.ignoreFriends(),
                s.onlyCrits(),
                field.equals("sprint") ? (Boolean) value : s.sprintReset(),
                field.equals("shield") ? (Boolean) value : s.shieldBreaker(),
                s.attackFilters(),
                s.smartCriticals(),
                field.equals("minAttackIntervalMs") ? ((Number) value).intValue() : s.minAttackIntervalMs(),
                s.weaponOnly(), s.hitChance()));
    }

    static List<Control> aimControls() {
        var controls = new ArrayList<Control>();
        aim(controls);
        return List.copyOf(controls);
    }

    private static void aim(List<Control> out) {
        out.add(choice("aim.rotation", text("Ротація", "Ротация", "Rotation"), "",
                () -> DashClientClient.aimOptions().rotation().ordinal(), v -> updateAim("rotation", v), List.of("Free", "Legit")));
        out.add(choice("aim.priority", text("Пріоритет", "Приоритет", "Priority"), "",
                () -> DashClientClient.aimOptions().priority().ordinal(), v -> updateAim("priority", v),
                List.of(text("Відстань", "Дистанция", "Nearest"), text("Приціл", "Прицел", "Crosshair"), text("Здоров’я", "Здоровье", "Lowest health"))));
        out.add(slider("aim.range", text("Дальність", "Дальность", "Range"), "",
                () -> DashClientClient.aimOptions().range(), v -> updateAim("range", v), 1, 6, .1));
        out.add(slider("aim.fov", text("Кут огляду", "Угол обзора", "FOV"), "",
                () -> DashClientClient.aimOptions().fov(), v -> updateAim("fov", v), 20, 360, 1));
        out.add(slider("aim.hold", text("Утримання цілі (с)", "Удержание цели (с)", "Target hold (s)"), "",
                () -> DashClientClient.aimOptions().holdSeconds(), v -> updateAim("hold", v), 0, 30, 1));
        out.add(toggle("aim.last", text("Лише остання атакована ціль", "Только последняя атакованная цель", "Only last attacked target"), "",
                () -> DashClientClient.aimOptions().onlyLastHit(), v -> updateAim("last", v)));
        out.add(toggle("aim.crossbow", text("Прицілювання арбалетом", "Прицеливание арбалетом", "Crossbow aim"), "",
                () -> DashClientClient.aimOptions().crossbowAim(), v -> updateAim("crossbow", v)));
        out.add(slider("aim.crossbowRange", text("Дальність арбалета", "Дальность арбалета", "Crossbow range"), "",
                () -> DashClientClient.aimOptions().crossbowRange(), v -> updateAim("crossbowRange", v), 1, 100, 1));
        out.add(new Control("aim.targets", Kind.MULTISELECT, text("Цілі", "Цели", "Targets"), "",
                () -> DashClientClient.aimOptions().targets(), v -> updateAim("targets", v),
                List.of(text("Лише гравці", "Только игроки", "Players only"), text("Невидимі", "Невидимые", "Invisible"),
                        text("Лише в броні", "Только в броне", "Armored only"), text("Лише незерит", "Только незерит", "Netherite only"),
                        text("Без броні", "Без брони", "Unarmored")), 0, 0, 0));
        out.add(new Control("aim.conditions", Kind.MULTISELECT, text("Умови", "Условия", "Conditions"), "",
                () -> DashClientClient.aimOptions().conditions(), v -> updateAim("conditions", v),
                List.of(text("Лише зі зброєю", "Только с оружием", "Weapon only"),
                        text("Пауза в інвентарі", "Пауза в инвентаре", "Skip inventory"),
                        text("Пауза під час їжі", "Пауза во время еды", "Skip eating"),
                        text("Ураховувати стіни", "Учитывать стены", "Check walls"),
                        text("Лише горизонтально", "Только горизонтально", "Horizontal only"),
                        text("Вимикати при зміні світу", "Отключать при смене мира", "Disable on world change")), 0, 0, 0));
        out.add(slider("aim.free.speed", text("Free · швидкість", "Free · скорость", "Free · speed"), "",
                () -> DashClientClient.aimOptions().free().speed(), v -> updateAim("free.speed", v), 5, 20, .5));
        out.add(slider("aim.free.correction", text("Free · сила доводки", "Free · сила доводки", "Free · correction"), "",
                () -> DashClientClient.aimOptions().free().correction(), v -> updateAim("free.correction", v), .1, 1, .05));
        out.add(slider("aim.free.lowerFreedom", text("Free · свобода знизу", "Free · свобода снизу", "Free · lower freedom"), "",
                () -> DashClientClient.aimOptions().free().lowerFreedom(), v -> updateAim("free.lowerFreedom", v), -1, 1, .05));
        out.add(slider("aim.free.slowdownAngle", text("Free · кут уповільнення", "Free · угол замедления", "Free · slowdown angle"), "",
                () -> DashClientClient.aimOptions().free().slowdownAngle(), v -> updateAim("free.slowdownAngle", v), 1, 20, .5));
        out.add(new Control("aim.free.behaviors", Kind.MULTISELECT, text("Поведінка Free", "Поведение Free", "Free behavior"), "",
                () -> DashClientClient.aimOptions().free().behaviors(), v -> updateAim("free.behaviors", v),
                List.of(text("Плавний вхід", "Плавный вход", "Smooth entry"),
                        text("Чутливість миші", "Чувствительность мыши", "Mouse sensitivity"),
                        text("Уповільнення біля цілі", "Замедление у цели", "Near slowdown"),
                        text("Рух точки прицілу", "Движение точки прицела", "Aim noise")), 0, 0, 0));
        out.add(slider("aim.legit.speed", text("Legit · швидкість", "Legit · скорость", "Legit · speed"), "",
                () -> DashClientClient.aimOptions().legit().speed(), v -> updateAim("legit.speed", v), .1, 3, .05));
        out.add(slider("aim.legit.smoothing", text("Legit · плавність", "Legit · плавность", "Legit · smoothing"), "",
                () -> DashClientClient.aimOptions().legit().smoothing(), v -> updateAim("legit.smoothing", v), .2, 3, .05));
        out.add(slider("aim.legit.maxLerp", text("Legit · максимум інтерполяції", "Legit · максимум интерполяции", "Legit · maximum interpolation"), "",
                () -> DashClientClient.aimOptions().legit().maxLerp(), v -> updateAim("legit.maxLerp", v), .2, 2.5, .05));
        out.add(slider("aim.legit.minLerp", text("Legit · мінімум інтерполяції", "Legit · минимум интерполяции", "Legit · minimum interpolation"), "",
                () -> DashClientClient.aimOptions().legit().minLerp(), v -> updateAim("legit.minLerp", v), .01, .5, .01));
        out.add(toggle("aim.legit.randomize", text("Legit · випадковість", "Legit · случайность", "Legit · randomize"), "",
                () -> DashClientClient.aimOptions().legit().randomize(), v -> updateAim("legit.randomize", v)));
    }

    private static boolean updateAim(String field, Object value) {
        var s = DashClientClient.aimOptions();
        var f = s.free();
        var l = s.legit();
        var free = new AimAssist.FreeOptions(
                field.equals("free.speed") ? ((Number) value).doubleValue() : f.speed(),
                field.equals("free.correction") ? ((Number) value).doubleValue() : f.correction(),
                field.equals("free.lowerFreedom") ? ((Number) value).doubleValue() : f.lowerFreedom(),
                field.equals("free.behaviors") ? ((Number) value).intValue() : f.behaviors(),
                field.equals("free.slowdownAngle") ? ((Number) value).doubleValue() : f.slowdownAngle());
        var legit = new AimAssist.LegitOptions(
                field.equals("legit.speed") ? ((Number) value).doubleValue() : l.speed(),
                field.equals("legit.smoothing") ? ((Number) value).doubleValue() : l.smoothing(),
                field.equals("legit.maxLerp") ? ((Number) value).doubleValue() : l.maxLerp(),
                field.equals("legit.minLerp") ? ((Number) value).doubleValue() : l.minLerp(),
                field.equals("legit.randomize") ? (Boolean) value : l.randomize());
        return DashClientClient.updateAimOptions(new AimAssist.Options(
                field.equals("rotation") ? AimAssist.Rotation.values()[((Number) value).intValue()] : s.rotation(),
                field.equals("priority") ? AimAssist.Priority.values()[((Number) value).intValue()] : s.priority(),
                field.equals("range") ? ((Number) value).doubleValue() : s.range(),
                field.equals("fov") ? ((Number) value).doubleValue() : s.fov(),
                field.equals("hold") ? ((Number) value).intValue() : s.holdSeconds(),
                field.equals("last") ? (Boolean) value : s.onlyLastHit(),
                field.equals("crossbow") ? (Boolean) value : s.crossbowAim(),
                field.equals("crossbowRange") ? ((Number) value).doubleValue() : s.crossbowRange(),
                field.equals("targets") ? ((Number) value).intValue() : s.targets(),
                field.equals("conditions") ? ((Number) value).intValue() : s.conditions(), free, legit));
    }

    private static void combat(List<Control> out) {
        out.add(choice("combat.style", text("Тип ротацій", "Тип ротаций", "Rotation style"), "",
                () -> RotationStyle.AURA_STYLES.indexOf(DashCombat.rotationStyle),
                v -> combatChange(() -> DashCombat.rotationStyle = RotationStyle.AURA_STYLES.get(v)),
                RotationStyle.AURA_STYLES.stream().map(value -> value.display).toList()));
        out.add(choice("combat.priority", text("Пріоритет цілі", "Приоритет цели", "Target priority"), "",
                () -> DashCombat.sortMode.ordinal(), v -> combatChange(() -> DashCombat.sortMode = DashCombat.SortMode.values()[v]), priorityNames()));
        out.add(slider("combat.range", text("Дальність", "Дальность", "Range"), "",
                () -> DashCombat.auraRange, v -> combatChange(() -> DashCombat.auraRange = v.doubleValue()), DashCombatSettings.MIN_RANGE, DashCombatSettings.MAX_RANGE, .1));
        out.add(slider("combat.fov", "FOV", "", () -> DashCombat.auraFov,
                v -> combatChange(() -> DashCombat.auraFov = v.doubleValue()), 1, 360, 1));
        out.add(toggle("combat.silent", text("Приховане обертання", "Скрытое вращение", "Silent rotation"), "",
                () -> DashCombat.silentRotation, v -> combatChange(() -> DashCombat.silentRotation = v)));
        out.add(new Control("combat.targets", Kind.MULTISELECT, text("Типи цілей", "Типы целей", "Target types"), "",
                () -> (DashCombat.auraPlayers ? 1 : 0) | (DashCombat.auraMobs ? 2 : 0)
                        | (DashCombat.auraPassiveMobs ? 4 : 0), v -> combatChange(() -> {
                    int mask = ((Number) v).intValue();
                    DashCombat.auraPlayers = (mask & 1) != 0;
                    DashCombat.auraMobs = (mask & 2) != 0;
                    DashCombat.auraPassiveMobs = (mask & 4) != 0;
                }), List.of(text("Гравці", "Игроки", "Players"),
                        text("Ворожі моби", "Враждебные мобы", "Hostile mobs"), passiveMobsLabel()), 0, 0, 0));
        out.add(toggle("combat.friends", text("Ігнорувати друзів", "Игнорировать друзей", "Ignore friends"), "",
                () -> DashCombat.auraIgnoreFriends, v -> combatChange(() -> DashCombat.auraIgnoreFriends = v)));
        out.add(toggle("combat.lockTarget", lockTargetLabel(),
                text("Утримує поточну ціль, поки вона відповідає фільтрам",
                        "Удерживает текущую цель, пока она соответствует фильтрам",
                        "Keeps the current target while it matches the filters"),
                () -> DashCombat.auraLockTarget, v -> combatChange(() -> DashCombat.auraLockTarget = v)));
        out.add(slider("combat.trackingExtra", trackingExtraLabel(),
                text("Додаткова дистанція для стеження за ціллю", "Дополнительная дистанция для отслеживания цели",
                        "Additional distance for tracking a target"),
                () -> DashCombat.auraTrackingExtra, v -> combatChange(() -> DashCombat.auraTrackingExtra = v.doubleValue()),
                0, DashCombatSettings.MAX_TRACKING_EXTRA, .1));
        out.add(toggle("combat.crits", text("Тільки крити", "Только криты", "Only criticals"), "",
                () -> DashCombat.auraOnlyCrits, v -> combatChange(() -> DashCombat.auraOnlyCrits = v)));
        out.add(toggle("combat.smartCriticals", smartCriticalsLabel(), smartCriticalsDescription(),
                () -> DashCombat.auraSmartCriticals, v -> combatChange(() -> DashCombat.auraSmartCriticals = v)));
        out.add(toggle("combat.requireAim", requireAimLabel(), "",
                () -> DashCombat.auraRequireAim, v -> combatChange(() -> DashCombat.auraRequireAim = v)));
        out.add(toggle("combat.sprint", text("Скидати спринт", "Сбрасывать спринт", "Reset sprint"), "",
                () -> DashCombat.auraSprintReset, v -> combatChange(() -> DashCombat.auraSprintReset = v)));
        out.add(toggle("combat.shield", text("Ламати щит", "Ломать щит", "Shield breaker"), "",
                () -> DashCombat.auraShieldBreaker, v -> combatChange(() -> DashCombat.auraShieldBreaker = v)));
        attackFilters(out, "combat", () -> DashCombat.attackFilters,
                filters -> combatChange(() -> DashCombat.attackFilters = filters));
    }

    static String smartCriticalsLabel() {
        return text("Розумні крити", "Умные криты", "Smart criticals");
    }

    private static String smartCriticalsDescription() {
        return text("Дозволяє звичайний удар на землі, коли стрибок не натиснуто",
                "Разрешает обычный удар на земле, когда прыжок не нажат",
                "Allows a normal ground attack when jump is released");
    }

    static String attackIntervalLabel() {
        return text("Мін. інтервал, мс", "Мин. интервал, мс", "Min. interval, ms");
    }

    static String passiveMobsLabel() {
        return text("Мирні моби", "Мирные мобы", "Passive mobs");
    }

    static String lockTargetLabel() {
        return text("Утримувати ціль", "Удерживать цель", "Keep target");
    }

    static String trackingExtraLabel() {
        return text("Додаткова дальність стеження", "Дополнительная дальность отслеживания", "Extra tracking range");
    }

    static String requireAimLabel() {
        return text("Удар лише при наведенні", "Удар только при наведении", "Require aim on target");
    }

    private static void attackFilters(List<Control> out, String prefix, Supplier<CombatAttackFilters> current,
                                      Function<CombatAttackFilters, Boolean> save) {
        out.add(new Control(prefix + ".skipAttack", Kind.MULTISELECT, skipAttackLabel(), "",
                () -> current.get().skipMask(),
                mask -> save.apply(new CombatAttackFilters(((Number) mask).intValue(), current.get().targetMask())),
                skipAttackOptions(), 0, 0, 0));
        out.add(new Control(prefix + ".attackTargets", Kind.MULTISELECT, attackTargetsLabel(), "",
                () -> current.get().targetMask(),
                mask -> save.apply(new CombatAttackFilters(current.get().skipMask(), ((Number) mask).intValue())),
                attackTargetOptions(), 0, 0, 0));
    }

    static String skipAttackLabel() {
        return text("Не бити якщо", "Не бить, если", "Do not attack when");
    }

    static String attackTargetsLabel() {
        return text("Бити", "Бить", "Attack");
    }

    private static List<String> skipAttackOptions() {
        return List.of(
                text("Використовуються зілля", "Используются зелья", "Using a potion"),
                text("Використовується їжа", "Используется еда", "Eating"),
                text("Меч не в руці", "Меч не в руке", "Sword is not held"));
    }

    private static List<String> attackTargetOptions() {
        return List.of(
                text("Невидимих", "Невидимых", "Invisible targets"),
                text("Гравців у броні", "Игроков в броне", "Armored players"),
                text("Гравців без броні", "Игроков без брони", "Unarmored players"),
                text("Через траву", "Сквозь траву", "Through grass"));
    }

    static void addAttackFilterButtons(Consumer<DashButton> add, int x, int y, int width, int height, int step,
                                       Supplier<CombatAttackFilters> current, Consumer<CombatAttackFilters> change) {
        int columnWidth = (width - 6) / 2;
        filterButtons(add, x, y, columnWidth, height, step, skipAttackOptions(),
                () -> current.get().skipMask(),
                mask -> change.accept(new CombatAttackFilters(mask, current.get().targetMask())));
        filterButtons(add, x + columnWidth + 6, y, width - columnWidth - 6, height, step, attackTargetOptions(),
                () -> current.get().targetMask(),
                mask -> change.accept(new CombatAttackFilters(current.get().skipMask(), mask)));
    }

    private static void filterButtons(Consumer<DashButton> add, int x, int y, int width, int height, int step,
                                      List<String> options, Supplier<Integer> mask, Consumer<Integer> change) {
        for (int row = 0; row < options.size(); row++) {
            int option = 1 << row;
            String label = options.get(row);
            add.accept(DashButton.create(filterButtonLabel(label, mask.get(), option), button -> {
                int selection = mask.get() ^ option;
                change.accept(selection);
                button.setMessage(filterButtonLabel(label, selection, option));
            }).bounds(x, y + row * step, width, height).build());
        }
    }

    private static Component filterButtonLabel(String label, int mask, int option) {
        return Component.literal(((mask & option) != 0 ? "✓  " : "○  ") + label);
    }

    private static boolean combatChange(Runnable change) {
        var rotation = DashCombat.rotationStyle;
        var priority = DashCombat.sortMode;
        double range = DashCombat.auraRange, fov = DashCombat.auraFov, trackingExtra = DashCombat.auraTrackingExtra;
        boolean silent = DashCombat.silentRotation, players = DashCombat.auraPlayers, mobs = DashCombat.auraMobs,
                friends = DashCombat.auraIgnoreFriends, crits = DashCombat.auraOnlyCrits,
                sprint = DashCombat.auraSprintReset, shield = DashCombat.auraShieldBreaker,
                passiveMobs = DashCombat.auraPassiveMobs, smartCriticals = DashCombat.auraSmartCriticals,
                lockTarget = DashCombat.auraLockTarget, requireAim = DashCombat.auraRequireAim;
        var filters = DashCombat.attackFilters;
        change.run();
        if (DashCombat.save()) return true;
        DashCombat.rotationStyle = rotation; DashCombat.sortMode = priority;
        DashCombat.auraRange = range; DashCombat.auraFov = fov; DashCombat.silentRotation = silent;
        DashCombat.auraPlayers = players; DashCombat.auraMobs = mobs; DashCombat.auraIgnoreFriends = friends;
        DashCombat.auraOnlyCrits = crits; DashCombat.auraSprintReset = sprint; DashCombat.auraShieldBreaker = shield;
        DashCombat.auraPassiveMobs = passiveMobs;
        DashCombat.auraSmartCriticals = smartCriticals;
        DashCombat.auraLockTarget = lockTarget;
        DashCombat.auraRequireAim = requireAim;
        DashCombat.auraTrackingExtra = trackingExtra;
        DashCombat.attackFilters = filters;
        return false;
    }

    static List<Parameter> atmosphereParameters(Mode mode) {
        return Arrays.stream(Parameter.values()).filter(p -> p.available(mode)).toList();
    }

    static String atmosphereLabel(Parameter parameter) {
        return switch (parameter) {
            case SKY -> text("Інтенсивність неба", "Интенсивность неба", "Sky Intensity");
            case CLOUD -> text("Інтенсивність хмар", "Интенсивность облаков", "Cloud Intensity");
            case FOG -> text("Інтенсивність імли", "Интенсивность дымки", "Fog Intensity");
            case COLOR -> text("Насиченість кольорів", "Насыщенность цветов", "Color Intensity");
            case TRANSITION -> text("Час переходу", "Время перехода", "Transition Speed");
            case STARS -> text("Яскравість зірок", "Яркость звёзд", "Star Intensity");
            case CLOUD_WARMTH -> text("Теплота хмар", "Теплота облаков", "Cloud Warmth");
            case LIGHTING_WARMTH -> text("Теплота світла", "Теплота света", "Lighting Warmth");
        };
    }

    static void atmosphere(List<Control> out) {
        out.add(choice("atmosphere.mode", text("Атмосфера", "Атмосфера", "Atmosphere mode"), "",
                () -> Atmosphere.isEnabled() ? Atmosphere.selected().ordinal() + 1 : 0, v -> {
                    Atmosphere.setCommandMode(v);
                    Atmosphere.save(); return true;
                }, List.of(text("Вимкнено", "Выключено", "Off"), "Lighting", "Cosmic Sky", "Sunset", "Sunrise", "Midnight")));
        out.add(toggle("atmosphere.wetWorld", "Wet World",
                text("Вологі поверхні, відбиття та брижі під дощем",
                        "Влажные поверхности, отражения и рябь под дождём",
                        "Wet surfaces, reflections and rain ripples"),
                Atmosphere::wetWorld, Atmosphere::setWetWorld));
        Mode mode = Atmosphere.selected();
        if (mode == Mode.SUNRISE || mode == Mode.MIDNIGHT) {
            if (!Atmosphere.isEnabled()) return;
            for (Parameter parameter : atmosphereParameters(mode)) {
                boolean duration = parameter == Parameter.TRANSITION;
                out.add(slider("atmosphere." + parameter.name().toLowerCase(java.util.Locale.ROOT),
                        atmosphereLabel(parameter), duration ? text("Тривалість у секундах", "Длительность в секундах", "Duration in seconds") : "",
                        () -> Atmosphere.value(mode, parameter) * (duration ? 1D : 100D), value -> {
                            Atmosphere.setValue(mode, parameter, value.floatValue() / (duration ? 1F : 100F));
                            Atmosphere.save();
                            return true;
                        }, duration ? .2 : 0, duration ? 5 : 100, duration ? .1 : 1));
            }
            return;
        }
        out.add(slider("atmosphere.intensity", text("Інтенсивність", "Интенсивность", "Intensity"), "",
                () -> Atmosphere.intensity(Atmosphere.selected()), v -> { Atmosphere.setIntensity(Atmosphere.selected(), v.floatValue()); Atmosphere.save(); return true; }, 0, 1, .01));
        out.add(slider("atmosphere.detail", text("Деталізація", "Детализация", "Detail"), "",
                () -> Atmosphere.detail(Atmosphere.selected()), v -> { Atmosphere.setDetail(Atmosphere.selected(), v.floatValue()); Atmosphere.save(); return true; }, 0, 1, .01));
    }

    private static void autoSwap(List<Control> out) {
        for (boolean defense : new boolean[] {false, true}) {
            String id = defense ? "autoswap.defense" : "autoswap.attack";
            String label = defense ? text("Захисний аксесуар", "Защитный аксессуар", "Defensive accessory")
                    : text("Атакувальний аксесуар", "Атакующий аксессуар", "Offensive accessory");
            out.add(new Control(id, Kind.TEXT, label,
                    text("Точна назва з інвентарю; порожньо — автоматично", "Точное имя из инвентаря; пусто — автоматически", "Exact inventory name; blank selects automatically"),
                    () -> accessoryLabel(defense), value -> selectAccessory(defense, (String) value), List.of(), 0, 0, 0));
        }
    }

    private static String accessoryLabel(boolean defense) {
        String key = AutoSwap.preference(defense);
        return key.isEmpty() ? "" : key.substring(key.indexOf('|') + 1);
    }

    private static boolean selectAccessory(boolean defense, String value) {
        if (value.isBlank()) { AutoSwap.select(defense, ""); return AutoSwap.preference(defense).isEmpty(); }
        var matches = AutoSwap.choices(Minecraft.getInstance()).stream()
                .filter(choice -> !choice.key().isEmpty() && choice.label().equalsIgnoreCase(value)).toList();
        if (matches.size() != 1) return false;
        AutoSwap.select(defense, matches.getFirst().key());
        return AutoSwap.preference(defense).equals(matches.getFirst().key());
    }

    private static Control toggle(String id, String label, String description, BooleanSupplier read, Function<Boolean, Boolean> write) {
        return new Control(id, Kind.TOGGLE, label, description, () -> read.getAsBoolean(), v -> write.apply((Boolean) v), List.of(), 0, 0, 0);
    }
    private static Control slider(String id, String label, String description, Supplier<Number> read,
                                  Function<Number, Boolean> write, double min, double max, double step) {
        return new Control(id, Kind.SLIDER, label, description, () -> read.get(), v -> write.apply((Number) v), List.of(), min, max, step);
    }
    private static Control choice(String id, String label, String description, Supplier<Integer> read,
                                  Function<Integer, Boolean> write, List<String> options) {
        return new Control(id, Kind.CHOICE, label, description, () -> read.get(), v -> write.apply(((Number) v).intValue()), options, 0, options.size() - 1, 1);
    }
    private static List<String> rotationNames() { return Arrays.stream(RotationStyle.values()).map(value -> value.display).toList(); }
    private static List<String> priorityNames() {
        return List.of(text("Найближча", "Ближайшая", "Nearest"), text("Найменше HP", "Меньше всего HP", "Lowest HP"),
                text("Біля прицілу", "У прицела", "Crosshair"));
    }
}
