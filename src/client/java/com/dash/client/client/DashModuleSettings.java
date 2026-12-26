package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.Atmosphere.Mode;
import com.dash.client.client.Atmosphere.Parameter;
import com.dash.client.client.TargetEsp.Settings;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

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
            case "Jump Circles" -> jumpCircles(result);
            case "No Render" -> noRender(result);
            case "Motion Blur" -> motionBlur(result);
            case "Atmosphere" -> atmosphere(result);
            case "Target ESP" -> result.addAll(targetEspControls());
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

    private static Control targetSlider(String id, String label, Function<Settings, Number> read,
                                        BiFunction<Settings, Number, Settings> change, double min, double max, double step) {
        return slider(id, label, "", () -> read.apply(TargetEsp.settings()),
                v -> TargetEsp.update(change.apply(TargetEsp.settings(), v)), min, max, step);
    }

    static String description(DashClientClient.DashboardModule module) {
        return switch (module.id()) {
            case "Atmosphere" -> text("Небо, хмари, імла й освітлення", "Небо, облака, дымка и освещение", "Sky, clouds, haze and lighting");
            case "No Render" -> text("Приховує лише візуальні ознаки вибраних ефектів.",
                    "Скрывает только визуальные признаки выбранных эффектов.",
                    "Hide selected visuals while status effects stay active.");
            case "Target ESP" -> text("Анімована позначка поточної цілі", "Анимированная метка текущей цели", "Animated indicator around the current target");
            case "Wings" -> text("Анімовані косметичні крила", "Анимированные косметические крылья", "Animated cosmetic wings");
            case "Goth Skin" -> text("Локальний косметичний образ", "Локальный косметический образ", "Local cosmetic appearance");
            case "China Hat" -> text("Косметичний конусний капелюх", "Косметическая коническая шляпа", "Cosmetic conical hat");
            case "Watermark" -> text("Ім'я, аватар та статистика гри", "Имя, аватар и статистика игры", "Player identity and live game statistics");
            default -> text("Налаштування модуля · ", "Настройки модуля · ", "Module settings · ") + module.category();
        };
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
}
