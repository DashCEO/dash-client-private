package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.TriggerBot.AttackMode;
import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Independent Trigger Bot settings; draft changes are committed only with Save. */
final class TriggerBotScreen extends Screen {
    private final Screen parent;
    private boolean rotationEnabled;
    private RotationStyle rotationStyle;
    private boolean silentRotation;
    private int hitChance;
    private DashCombat.SortMode priority;
    private double range;
    private double fov;
    private boolean players;
    private boolean hostile;
    private boolean neutral;
    private boolean passive;
    private boolean ignoreFriends;
    private AttackMode attackMode;
    private boolean sprintReset;
    private boolean shieldBreaker;
    private boolean weaponOnly;
    private int minAttackIntervalMs;
    private CombatAttackFilters attackFilters;
    private Page page = Page.ROTATIONS;
    private String status = "";
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int controlHeight;
    private int rowStep;

    TriggerBotScreen(Screen parent) {
        super(Component.literal("Trigger Bot"));
        this.parent = parent;
        TriggerBot.Settings settings = TriggerBot.settings();
        rotationEnabled = settings.rotationEnabled();
        rotationStyle = settings.rotationStyle();
        silentRotation = settings.silentRotation();
        hitChance = settings.hitChance();
        priority = settings.priority();
        range = settings.range();
        fov = settings.fov();
        players = settings.players();
        hostile = settings.hostile();
        neutral = settings.neutral();
        passive = settings.passive();
        ignoreFriends = settings.ignoreFriends();
        attackMode = settings.attackMode();
        sprintReset = settings.sprintReset();
        shieldBreaker = settings.shieldBreaker();
        weaponOnly = settings.weaponOnly();
        minAttackIntervalMs = settings.minAttackIntervalMs();
        attackFilters = settings.attackFilters();
    }

    @Override
    protected void init() {
        panelWidth = Math.min(396, width - 12);
        panelHeight = Math.min(232, height - 12);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        rowStep = Math.min(23, Math.max(14, (panelHeight - 96) / 5));
        controlHeight = rowStep - 3;
        int innerWidth = panelWidth - 24;
        Page[] pages = Page.values();
        int tabWidth = (innerWidth - 4 * (pages.length - 1)) / pages.length;
        for (Page candidate : pages) {
            int x = left + 12 + candidate.ordinal() * (tabWidth + 4);
            int buttonWidth = candidate == Page.FILTERS ? left + panelWidth - 12 - x : tabWidth;
            addRenderableWidget(DashButton.create(Component.literal(
                    (candidate == page ? "› " : "") + candidate.label()), button -> {
                page = candidate;
                clearWidgets();
                init();
            }).bounds(x, top + 29, buttonWidth, 18).build());
        }
        switch (page) {
            case ROTATIONS -> {
                toggle(0, text("Доводка до цілі", "Доводка до цели", "Target rotation"),
                        () -> rotationEnabled, () -> rotationEnabled = !rotationEnabled);
                addRenderableWidget(DashButton.create(rotationLabel(), button -> {
                    RotationStyle[] values = RotationStyle.values();
                    rotationStyle = values[(rotationStyle.ordinal() + 1) % values.length];
                    clearWidgets();
                    init();
                }).bounds(left + 12, rowY(1), innerWidth, controlHeight).build());
                if (rotationStyle == RotationStyle.RW) {
                    addRenderableWidget(new TriggerSlider(2, DashModuleSettings.hitChanceLabel(), hitChance,
                            TriggerBot.MIN_HIT_CHANCE, TriggerBot.MAX_HIT_CHANCE, 1, false, value -> hitChance = (int) value));
                } else {
                    toggle(2, text("Приховане обертання", "Скрытое вращение", "Silent rotation"),
                            () -> silentRotation, () -> silentRotation = !silentRotation);
                }
            }
            case TARGETS -> {
                toggle(0, text("Гравці", "Игроки", "Players"), () -> players, () -> players = !players);
                toggle(1, text("Ворожі моби", "Враждебные мобы", "Hostile mobs"),
                        () -> hostile, () -> hostile = !hostile);
                toggle(2, text("Нейтральні моби", "Нейтральные мобы", "Neutral mobs"),
                        () -> neutral, () -> neutral = !neutral);
                toggle(3, text("Мирні моби", "Мирные мобы", "Passive mobs"),
                        () -> passive, () -> passive = !passive);
                toggle(4, text("Ігнорувати друзів", "Игнорировать друзей", "Ignore friends"),
                        () -> ignoreFriends, () -> ignoreFriends = !ignoreFriends);
            }
            case RANGE -> {
                addRenderableWidget(DashButton.create(priorityLabel(), button -> {
                    DashCombat.SortMode[] values = DashCombat.SortMode.values();
                    priority = values[(priority.ordinal() + 1) % values.length];
                    button.setMessage(priorityLabel());
                }).bounds(left + 12, rowY(0), innerWidth, controlHeight).build());
                addRenderableWidget(new TriggerSlider(1, text("Дистанція", "Дистанция", "Range"),
                        range, TriggerBot.MIN_RANGE, TriggerBot.MAX_RANGE, 0.1, false, value -> range = value));
                addRenderableWidget(new TriggerSlider(2, "FOV", fov, 30, 360, 5, true, value -> fov = value));
            }
            case ATTACK -> {
                addRenderableWidget(DashButton.create(attackModeLabel(), button -> {
                    AttackMode[] values = AttackMode.values();
                    attackMode = values[(attackMode.ordinal() + 1) % values.length];
                    button.setMessage(attackModeLabel());
                }).bounds(left + 12, rowY(0), innerWidth, controlHeight).build());
                toggle(1, text("Скидати спринт", "Сбрасывать спринт", "Reset sprint"),
                        () -> sprintReset, () -> sprintReset = !sprintReset);
                toggle(2, text("Ламати щит сокирою", "Ломать щит топором", "Break shield with axe"),
                        () -> shieldBreaker, () -> shieldBreaker = !shieldBreaker);
                toggle(3, text("Лише зі зброєю", "Только с оружием", "Weapon only"),
                        () -> weaponOnly, () -> weaponOnly = !weaponOnly);
                addRenderableWidget(new TriggerSlider(4, DashModuleSettings.attackIntervalLabel(),
                        minAttackIntervalMs, 0, TriggerBot.MAX_ATTACK_INTERVAL_MS,
                        TriggerBot.ATTACK_INTERVAL_STEP_MS, false, value -> minAttackIntervalMs = (int) value));
            }
            case FILTERS -> DashModuleSettings.addAttackFilterButtons(this::addRenderableWidget,
                    left + 12, rowY(1), innerWidth, controlHeight, rowStep,
                    () -> attackFilters, filters -> attackFilters = filters);
        }
        int half = (innerWidth - 6) / 2;
        addRenderableWidget(DashButton.create(Component.literal(text("Скасувати", "Отмена", "Cancel")),
                button -> onClose()).bounds(left + 12, top + panelHeight - 29, half, 20).build());
        addRenderableWidget(DashButton.create(Component.literal(text("Зберегти", "Сохранить", "Save")),
                button -> save()).bounds(left + 18 + half, top + panelHeight - 29, innerWidth - half - 6, 20).build());
    }

    private int rowY(int row) {
        return top + 52 + row * rowStep;
    }

    private void toggle(int row, String label, BooleanSupplier state, Runnable action) {
        addRenderableWidget(DashButton.create(toggleLabel(label, state.getAsBoolean()), button -> {
            action.run();
            button.setMessage(toggleLabel(label, state.getAsBoolean()));
        }).bounds(left + 12, rowY(row), panelWidth - 24, controlHeight).build());
    }

    private static Component toggleLabel(String label, boolean enabled) {
        return Component.literal(label + " · " + (enabled
                ? text("Увімкнено", "Включено", "On") : text("Вимкнено", "Выключено", "Off")));
    }

    private Component rotationLabel() {
        return Component.literal(text("Обертання · ", "Вращение · ", "Rotation · ") + rotationStyle.display);
    }

    private Component attackModeLabel() {
        return Component.literal(text("Режим удару · ", "Режим удара · ", "Attack mode · ") + attackMode.label());
    }

    private Component priorityLabel() {
        String value = switch (priority) {
            case NEAREST -> text("Найближча", "Ближайшая", "Nearest");
            case HEALTH -> text("Найменше HP", "Меньше всего HP", "Lowest HP");
            case FOV -> text("Біля прицілу", "У прицела", "Crosshair");
        };
        return Component.literal(text("Пріоритет · ", "Приоритет · ", "Priority · ") + value);
    }

    private void save() {
        TriggerBot.Settings settings = new TriggerBot.Settings(rotationEnabled, rotationStyle, silentRotation,
                priority, range, fov, players, hostile, neutral, passive, ignoreFriends, attackMode != AttackMode.NORMAL,
                sprintReset, shieldBreaker, attackFilters, attackMode == AttackMode.SMART, minAttackIntervalMs, weaponOnly,
                hitChance);
        if (TriggerBot.update(settings)) {
            onClose();
        } else {
            status = text("Не вдалося зберегти налаштування.", "Не удалось сохранить настройки.",
                    "Could not save settings.");
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x99080B14);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 8,
                HudSettings.shade(.20F), HudSettings.shade(.04F));
        DashUIRenderer.drawString(graphics, font, title, left + 12, top + 11, 0xFFF2EEFF, false);
        if (page == Page.FILTERS) {
            int columnWidth = (panelWidth - 30) / 2;
            DashUIRenderer.drawString(graphics, font, DashHud.fit(font, DashModuleSettings.skipAttackLabel(), columnWidth),
                    left + 12, rowY(0) + 2, 0xFFF2EEFF, false);
            DashUIRenderer.drawString(graphics, font, DashHud.fit(font, DashModuleSettings.attackTargetsLabel(), columnWidth),
                    left + 18 + columnWidth, rowY(0) + 2, 0xFFF2EEFF, false);
        }
        DashUIRenderer.drawString(graphics, font, DashHud.fit(font, status, panelWidth - 24),
                left + 12, top + panelHeight - 44, 0xFFFFD3A5, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }

    private enum Page {
        ROTATIONS, TARGETS, RANGE, ATTACK, FILTERS;

        String label() {
            return switch (this) {
                case ROTATIONS -> text("Обертання", "Вращение", "Rotations");
                case TARGETS -> text("Цілі", "Цели", "Targets");
                case RANGE -> text("Дальність", "Дальность", "Range");
                case ATTACK -> text("Удар", "Удар", "Attack");
                case FILTERS -> text("Фільтри", "Фильтры", "Filters");
            };
        }
    }

    private final class TriggerSlider extends AbstractSliderButton {
        private final String label;
        private final double min;
        private final double max;
        private final double step;
        private final boolean degrees;
        private final DoubleConsumer change;

        TriggerSlider(int row, String label, double amount, double min, double max, double step,
                      boolean degrees, DoubleConsumer change) {
            super(left + 12, rowY(row), panelWidth - 24, controlHeight, Component.empty(),
                    Math.clamp((amount - min) / (max - min), 0.0, 1.0));
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.degrees = degrees;
            this.change = change;
            updateMessage();
        }

        private double amount() {
            return Math.clamp(min + Math.round(value * (max - min) / step) * step, min, max);
        }

        @Override protected void updateMessage() {
            double amount = amount();
            String number = degrees ? (int) amount + "°" : step >= 1.0
                    ? Integer.toString((int) amount) : String.format(Locale.ROOT, "%.1f", amount);
            setMessage(Component.literal(label + " · " + number));
        }

        @Override protected void applyValue() { change.accept(amount()); }
    }
}
