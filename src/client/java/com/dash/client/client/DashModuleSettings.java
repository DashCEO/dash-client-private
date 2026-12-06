package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.CombatSuiteSettings.Option;
import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashCombatSettings;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
            case "Trigger Bot" -> trigger(result);
            case "Aim Assist" -> aim(result);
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
            case "Target ESP" -> {
                result.add(choice("target.effect", text("Ефект", "Эффект", "Effect"), "",
                        () -> TargetEsp.effect().ordinal(), v -> { TargetEsp.setEffect(TargetEsp.Effect.values()[v]); TargetEsp.save(); return true; },
                        Arrays.stream(TargetEsp.Effect.values()).map(TargetEsp.Effect::label).toList()));
                result.add(new Control("target.color", Kind.COLOR, text("Колір", "Цвет", "Color"), "",
                        TargetEsp::color, v -> { TargetEsp.setColor(((Number) v).intValue()); TargetEsp.save(); return true; }, List.of(), 0, 0, 0));
                result.add(slider("target.speed", text("Швидкість", "Скорость", "Speed"), "",
                        TargetEsp::speed, v -> { TargetEsp.setSpeed(v.floatValue()); TargetEsp.save(); return true; }, .1, 2, .05));
                result.add(slider("target.duration", text("Тривалість", "Длительность", "Duration"), "",
                        TargetEsp::duration, v -> { TargetEsp.setDuration(v.floatValue()); TargetEsp.save(); return true; }, .3, 10, .1));
                result.add(slider("target.thickness", text("Товщина", "Толщина", "Thickness"), "",
                        TargetEsp::thickness, v -> { TargetEsp.setThickness(v.floatValue()); TargetEsp.save(); return true; }, .04, .4, .01));
                result.add(slider("target.radius", text("Радіус", "Радиус", "Radius"), "",
                        TargetEsp::radius, v -> { TargetEsp.setRadius(v.floatValue()); TargetEsp.save(); return true; }, .4, 1.6, .05));
                result.add(slider("target.density", text("Щільність", "Плотность", "Density"), "",
                        TargetEsp::density, v -> { TargetEsp.setDensity(v.intValue()); TargetEsp.save(); return true; }, 30, 220, 2));
                result.add(slider("target.tail", text("Хвіст", "Хвост", "Tail"), "",
                        TargetEsp::tail, v -> { TargetEsp.setTail(v.intValue()); TargetEsp.save(); return true; }, 0, 12, 1));
                result.add(slider("target.glow", text("Сила свічення", "Сила свечения", "Glow strength"), "",
                        TargetEsp::glowStrength, v -> { TargetEsp.setGlowStrength(v.floatValue()); TargetEsp.save(); return true; }, .2, 3, .05));
            }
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
            case "Atmosphere" -> text("Гроза, космос та захід сонця", "Гроза, космос и закат", "Storm, cosmic sky and sunset moods");
            case "Target ESP" -> text("Анімована позначка поточної цілі", "Анимированная метка текущей цели", "Animated indicator around the current target");
            case "Marks" -> text("Мітки світу з відстанню до них", "Метки мира с расстоянием до них", "World markers and distance indicators");
            case "AutoSwap" -> text("Вибір аксесуарів для лівої руки", "Выбор аксессуаров для левой руки", "Choose defensive and offensive offhand accessories");
            case "Swap Bind" -> text("Пари предметів і клавіші заміни", "Пары предметов и клавиши замены", "Item pairs and dedicated swap bindings");
            case "Consumable Bind" -> text("Використання витратників за клавішею", "Использование расходников по клавише", "Use configured consumables with a hotkey");
            case "Auto Warden" -> text("Пошук скринь та збирання речей", "Поиск сундуков и сбор предметов", "Find loaded chests and collect their contents");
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

    private static void trigger(List<Control> out) {
        out.add(toggle("trigger.rotation", text("Доводка до цілі", "Доводка до цели", "Target rotation"), "",
                () -> TriggerBot.settings().rotationEnabled(), v -> updateTrigger("rotation", v)));
        out.add(choice("trigger.style", text("Тип ротацій", "Тип ротаций", "Rotation style"), "",
                () -> TriggerBot.settings().rotationStyle().ordinal(), v -> updateTrigger("style", v), rotationNames()));
        out.add(toggle("trigger.silent", text("Приховане обертання", "Скрытое вращение", "Silent rotation"), "",
                () -> TriggerBot.settings().silentRotation(), v -> updateTrigger("silent", v)));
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
                s.weaponOnly()));
    }

    private static void aim(List<Control> out) {
        out.add(choice("aim.mode", text("Режим", "Режим", "Mode"), "", () -> DashClientClient.profileAimSettings().mode().ordinal(),
                v -> updateAim("mode", v), List.of("Smart", "Aura", text("Супровід", "Сопровождение", "Tracking"))));
        out.add(slider("aim.strength", text("Сила доводки", "Сила доводки", "Strength"), "",
                () -> DashClientClient.profileAimSettings().strength(), v -> updateAim("strength", v), 0, 1, .01));
        out.add(slider("aim.smooth", text("Плавність", "Плавность", "Smoothness"), "",
                () -> DashClientClient.profileAimSettings().smoothness(), v -> updateAim("smooth", v), 0, 1, .01));
        out.add(slider("aim.range", text("Дальність", "Дальность", "Range"), "",
                () -> DashClientClient.profileAimSettings().radius(), v -> updateAim("radius", v), AimAssist.MIN_RADIUS, AimAssist.MAX_RADIUS, .1));
        out.add(slider("aim.duration", text("Час доводки, мс", "Время доводки, мс", "Correction time, ms"), "",
                () -> DashClientClient.profileAimSettings().durationMs(), v -> updateAim("duration", v), AimAssist.MIN_DURATION_MS, AimAssist.MAX_DURATION_MS, 1));
        out.add(slider("aim.speed", text("Швидкість Aura", "Скорость Aura", "Aura turn speed"), "",
                () -> DashClientClient.profileAimSettings().auraTurnSpeed(), v -> updateAim("speed", v), AimAssist.MIN_AURA_TURN_SPEED, AimAssist.MAX_AURA_TURN_SPEED, 1));
        out.add(choice("aim.priority", text("Пріоритет цілі", "Приоритет цели", "Target priority"), "",
                () -> DashClientClient.profileAimSettings().auraPriority().ordinal(), v -> updateAim("priority", v),
                List.of(text("Найближча", "Ближайшая", "Nearest"), text("Біля прицілу", "У прицела", "Crosshair"), text("Найменше HP", "Меньше всего HP", "Lowest HP"))));
        out.add(toggle("aim.crits", text("Час критичного удару", "Время критического удара", "Critical timing"), "",
                () -> DashClientClient.profileAimSettings().auraCritTiming(), v -> updateAim("crits", v)));
        out.add(slider("aim.trackingFov", text("Кут супроводу", "Угол сопровождения", "Tracking FOV"), "",
                () -> DashClientClient.aimTrackingOptions().fovDegrees(), v -> updateTracking("fov", v), 20, 360, 1));
        out.add(slider("aim.holdAfterHit", text("Утримання після удару (с)", "Удержание после удара (с)", "Hold after a hit (s)"), "",
                () -> DashClientClient.aimTrackingOptions().holdSeconds(), v -> updateTracking("hold", v), 0, 30, 1));
        out.add(toggle("aim.onlyLastHit", text("Лише остання ціль", "Только последняя цель", "Only the last hit target"), "",
                () -> DashClientClient.aimTrackingOptions().onlyLastHit(), v -> updateTracking("last", v)));
        out.add(toggle("aim.trackingWeapon", text("Супровід зі зброєю", "Сопровождение с оружием", "Track with a weapon"), "",
                () -> DashClientClient.aimTrackingOptions().weaponOnly(), v -> updateTracking("weapon", v)));
        out.add(toggle("aim.trackingHorizontal", text("Лише горизонтально", "Только горизонтально", "Horizontal only"), "",
                () -> DashClientClient.aimTrackingOptions().horizontalOnly(), v -> updateTracking("horizontal", v)));
        out.add(new Control("aim.trackingTargets", Kind.MULTISELECT,
                text("Цілі супроводу", "Цели сопровождения", "Tracking targets"), "",
                () -> DashClientClient.aimTrackingOptions().targetsMask(), v -> updateTracking("targets", v),
                List.of(text("Гравці", "Игроки", "Players"), text("Моби", "Мобы", "Mobs"),
                        text("Невидимі", "Невидимые", "Invisible"), text("У броні", "В броне", "Armored"),
                        text("Без броні", "Без брони", "Unarmored"), text("Лише незерит", "Только незерит", "Netherite only")),
                0, 0, 0));
        out.add(toggle("aim.trackingCrossbow", text("Супровід з арбалетом", "Сопровождение с арбалетом", "Charged crossbow tracking"), "",
                () -> DashClientClient.aimTrackingOptions().crossbowAim(), v -> updateTracking("crossbow", v)));
        out.add(slider("aim.trackingCrossbowRange", text("Дальність арбалета", "Дальность арбалета", "Crossbow range"), "",
                () -> DashClientClient.aimTrackingOptions().crossbowRange(), v -> updateTracking("crossbowRange", v), 1, 100, .5));
    }

    private static boolean updateTracking(String field, Object value) {
        var options = DashClientClient.aimTrackingOptions();
        return DashClientClient.applyAimTrackingOptions(new AimAssist.TrackingOptions(
                field.equals("fov") ? ((Number) value).intValue() : options.fovDegrees(),
                field.equals("hold") ? ((Number) value).intValue() : options.holdSeconds(),
                field.equals("last") ? (Boolean) value : options.onlyLastHit(),
                field.equals("weapon") ? (Boolean) value : options.weaponOnly(),
                field.equals("horizontal") ? (Boolean) value : options.horizontalOnly(),
                field.equals("targets") ? ((Number) value).intValue() : options.targetsMask(),
                field.equals("crossbow") ? (Boolean) value : options.crossbowAim(),
                field.equals("crossbowRange") ? ((Number) value).floatValue() : options.crossbowRange()));
    }

    private static boolean updateAim(String field, Object value) {
        var s = DashClientClient.profileAimSettings();
        DashClientClient.applyProfileAim(new AimAssist.Settings(
                field.equals("strength") ? ((Number) value).floatValue() : s.strength(),
                field.equals("smooth") ? ((Number) value).floatValue() : s.smoothness(),
                field.equals("radius") ? ((Number) value).floatValue() : s.radius(),
                field.equals("duration") ? ((Number) value).intValue() : s.durationMs(),
                field.equals("mode") ? AimAssist.Mode.values()[((Number) value).intValue()] : s.mode(),
                field.equals("speed") ? ((Number) value).intValue() : s.auraTurnSpeed(),
                field.equals("priority") ? AimAssist.Priority.values()[((Number) value).intValue()] : s.auraPriority(),
                field.equals("crits") ? (Boolean) value : s.auraCritTiming()));
        return true;
    }

    private static void combat(List<Control> out) {
        out.add(choice("combat.style", text("Тип ротацій", "Тип ротаций", "Rotation style"), "",
                () -> DashCombat.rotationStyle.ordinal(), v -> combatChange(() -> DashCombat.rotationStyle = RotationStyle.values()[v]), rotationNames()));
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

    private static void atmosphere(List<Control> out) {
        out.add(choice("atmosphere.mode", text("Атмосфера", "Атмосфера", "Atmosphere mode"), "",
                () -> Atmosphere.isEnabled() ? Atmosphere.selected().ordinal() + 1 : 0, v -> {
                    Atmosphere.setCommandMode(v);
                    Atmosphere.save(); return true;
                }, List.of(text("Вимкнено", "Выключено", "Off"), "Lighting", "Cosmic Sky", "Sunset")));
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
