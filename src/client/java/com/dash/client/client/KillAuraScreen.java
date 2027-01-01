package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashCombatSettings;
import com.dash.client.client.core.DashCombat.RotationMode;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Settings for the imported aura; edits are committed only with Save. */
final class KillAuraScreen extends Screen {
    private final Screen parent;
    private RotationMode rotationStyle;
    private DashCombat.Priority sortMode;
    private boolean silentRotation;
    private double range;
    private double fov;
    private boolean players;
    private boolean mobs;
    private boolean ignoreFriends;
    private boolean onlyCrits;
    private boolean sprintReset;
    private boolean shieldBreaker;
    private boolean passiveMobs;
    private boolean smartCriticals;
    private boolean npcBots;
    private boolean noCritsIfObsidian;
    private boolean spaceOnly;
    private boolean shieldDesync;
    private boolean weaponOnly;
    private boolean targetHud;
    private boolean targetEsp;
    private boolean requireAim;
    private double trackingExtra;
    private CombatAttackFilters attackFilters;
    private Page page = Page.ROTATIONS;
    private String status = "";
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int controlHeight;
    private int rowStep;

    KillAuraScreen(Screen parent) {
        super(Component.literal("KillAura"));
        this.parent = parent;
        rotationStyle = DashCombat.rotationStyle;
        sortMode = DashCombat.sortMode;
        silentRotation = DashCombat.silentRotation;
        range = DashCombat.auraRange;
        fov = DashCombat.auraFov;
        players = DashCombat.auraPlayers;
        mobs = DashCombat.auraMobs;
        ignoreFriends = DashCombat.auraIgnoreFriends;
        onlyCrits = DashCombat.auraOnlyCrits;
        sprintReset = DashCombat.auraSprintReset;
        shieldBreaker = DashCombat.auraShieldBreaker;
        passiveMobs = DashCombat.auraPassiveMobs;
        smartCriticals = DashCombat.auraSmartCriticals;
        npcBots = DashCombat.npcBots;
        noCritsIfObsidian = DashCombat.noCritsIfObsidian;
        spaceOnly = DashCombat.spaceOnly;
        shieldDesync = DashCombat.shieldDesync;
        weaponOnly = DashCombat.weaponOnly;
        targetHud = DashCombat.targetHud;
        targetEsp = DashCombat.targetEsp;
        requireAim = DashCombat.auraRequireAim;
        trackingExtra = DashCombat.auraTrackingExtra;
        attackFilters = DashCombat.attackFilters;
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
                addRenderableWidget(DashButton.create(rotationLabel(), button -> {
                    var values = java.util.List.of(RotationMode.values());
                    rotationStyle = values.get((values.indexOf(rotationStyle) + 1) % values.size());
                    button.setMessage(rotationLabel());
                }).bounds(left + 12, rowY(0), innerWidth, controlHeight).build());
                toggle(1, text("Приховане обертання", "Скрытое вращение", "Silent rotation"),
                        () -> silentRotation, () -> silentRotation = !silentRotation);
                addRenderableWidget(DashButton.create(sortLabel(), button -> {
                    DashCombat.Priority[] values = DashCombat.Priority.values();
                    sortMode = values[(sortMode.ordinal() + 1) % values.length];
                    button.setMessage(sortLabel());
                }).bounds(left + 12, rowY(2), innerWidth, controlHeight).build());
                addRenderableWidget(new AuraSlider(3, text("Дистанція", "Дистанция", "Range"),
                        range, DashCombatSettings.MIN_RANGE, DashCombatSettings.MAX_RANGE, 0.1, false, value -> range = value));
                addRenderableWidget(new AuraSlider(4, "FOV", fov, 1, 360, 1, true, value -> fov = value));
            }
            case TARGETS -> {
                toggle(0, text("Гравці", "Игроки", "Players"), () -> players, () -> players = !players);
                toggle(1, text("Ворожі моби", "Враждебные мобы", "Hostile mobs"), () -> mobs, () -> mobs = !mobs);
                toggle(2, DashModuleSettings.passiveMobsLabel(), () -> passiveMobs, () -> passiveMobs = !passiveMobs);
                toggle(3, text("Ігнорувати друзів", "Игнорировать друзей", "Ignore friends"),
                        () -> ignoreFriends, () -> ignoreFriends = !ignoreFriends);
                toggle(4, "NPC / Bots", () -> npcBots, () -> npcBots = !npcBots);
            }
            case ATTACK -> {
                toggle(0, text("Тільки крити", "Только криты", "Only criticals"),
                        () -> onlyCrits, () -> onlyCrits = !onlyCrits);
                toggle(1, text("Скидати спринт", "Сбрасывать спринт", "Reset sprint"),
                        () -> sprintReset, () -> sprintReset = !sprintReset);
                toggle(2, text("Ламати щит сокирою", "Ломать щит топором", "Break shield with axe"),
                        () -> shieldBreaker, () -> shieldBreaker = !shieldBreaker);
                toggle(3, DashModuleSettings.smartCriticalsLabel(),
                        () -> smartCriticals, () -> smartCriticals = !smartCriticals);
                toggle(4, "Ray-Trace · Advanced (<70 ms)", () -> requireAim, () -> requireAim = !requireAim);
            }
            case TRACKING -> {

                addRenderableWidget(new AuraSlider(0, DashModuleSettings.trackingExtraLabel(),
                        trackingExtra, 0.0, DashCombatSettings.MAX_TRACKING_EXTRA, 0.1, false,
                        value -> trackingExtra = value));
                toggle(1, text("Без критів біля обсидіану", "Без критов у обсидиана", "No crits near obsidian"), () -> noCritsIfObsidian, () -> noCritsIfObsidian = !noCritsIfObsidian);
                toggle(2, text("Крити лише зі стрибком", "Криты только с прыжком", "Only on jump key"), () -> spaceOnly, () -> spaceOnly = !spaceOnly);
                toggle(3, "Shield Desync", () -> shieldDesync, () -> shieldDesync = !shieldDesync);
                toggle(4, text("Лише меч або сокира", "Только меч или топор", "Sword or axe only"), () -> weaponOnly, () -> weaponOnly = !weaponOnly);
            }
            case OVERLAY -> {
                toggle(0, "Target HUD", () -> targetHud, () -> targetHud = !targetHud);
                toggle(1, "Target ESP", () -> targetEsp, () -> targetEsp = !targetEsp);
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

    private Component sortLabel() {
        String value = switch (sortMode) {
            case DISTANCE -> "Distance";
            case HEALTH -> "Health";
            case FOV -> "FOV";
            case SINGLE -> "Single";
        };
        return Component.literal(text("Пріоритет · ", "Приоритет · ", "Priority · ") + value);
    }

    private void save() {
        Values previous = Values.capture();
        new Values(rotationStyle, sortMode, silentRotation, range, fov, players, mobs, ignoreFriends,
                onlyCrits, sprintReset, shieldBreaker, attackFilters,
                passiveMobs, smartCriticals, requireAim, trackingExtra,
                npcBots, noCritsIfObsidian, spaceOnly, shieldDesync, weaponOnly, targetHud, targetEsp).apply();
        if (DashCombat.save()) {
            onClose();
        } else {
            previous.apply();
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
        ROTATIONS, TARGETS, ATTACK, TRACKING, OVERLAY, FILTERS;

        String label() {
            return switch (this) {
                case ROTATIONS -> text("Обертання", "Вращение", "Rotations");
                case TARGETS -> text("Цілі", "Цели", "Targets");
                case ATTACK -> text("Удар", "Удар", "Attack");
                case TRACKING -> text("Стеження", "Слежение", "Tracking");
                case OVERLAY -> "HUD";
                case FILTERS -> text("Фільтри", "Фильтры", "Filters");
            };
        }
    }

    private record Values(RotationMode rotation, DashCombat.Priority sort, boolean silent, double range,
                          double fov, boolean players, boolean mobs, boolean friends, boolean crits,
                          boolean sprint, boolean shield, CombatAttackFilters attackFilters, boolean passiveMobs,
                          boolean smartCriticals, boolean requireAim, double trackingExtra,
                          boolean npcBots, boolean noCritsIfObsidian, boolean spaceOnly, boolean shieldDesync, boolean weaponOnly, boolean targetHud, boolean targetEsp) {
        static Values capture() {
            return new Values(DashCombat.rotationStyle, DashCombat.sortMode, DashCombat.silentRotation,
                    DashCombat.auraRange, DashCombat.auraFov, DashCombat.auraPlayers, DashCombat.auraMobs,
                    DashCombat.auraIgnoreFriends, DashCombat.auraOnlyCrits, DashCombat.auraSprintReset,
                    DashCombat.auraShieldBreaker, DashCombat.attackFilters, DashCombat.auraPassiveMobs,
                    DashCombat.auraSmartCriticals, DashCombat.auraRequireAim,
                    DashCombat.auraTrackingExtra, DashCombat.npcBots, DashCombat.noCritsIfObsidian, DashCombat.spaceOnly, DashCombat.shieldDesync, DashCombat.weaponOnly, DashCombat.targetHud, DashCombat.targetEsp);
        }

        void apply() {
            DashCombat.rotationStyle = rotation;
            DashCombat.sortMode = sort;
            DashCombat.silentRotation = silent;
            DashCombat.auraRange = range;
            DashCombat.auraFov = fov;
            DashCombat.auraPlayers = players;
            DashCombat.auraMobs = mobs;
            DashCombat.auraIgnoreFriends = friends;
            DashCombat.auraOnlyCrits = crits;
            DashCombat.auraSprintReset = sprint;
            DashCombat.auraShieldBreaker = shield;
            DashCombat.auraPassiveMobs = passiveMobs;
            DashCombat.auraSmartCriticals = smartCriticals;
            DashCombat.npcBots = npcBots;
            DashCombat.noCritsIfObsidian = noCritsIfObsidian;
            DashCombat.spaceOnly = spaceOnly;
            DashCombat.shieldDesync = shieldDesync;
            DashCombat.weaponOnly = weaponOnly;
            DashCombat.targetHud = targetHud;
            DashCombat.targetEsp = targetEsp;
            DashCombat.auraRequireAim = requireAim;
            DashCombat.auraTrackingExtra = trackingExtra;
            DashCombat.attackFilters = attackFilters;
        }
    }

    private final class AuraSlider extends AbstractSliderButton {
        private final String label;
        private final double min;
        private final double max;
        private final double step;
        private final boolean degrees;
        private final DoubleConsumer change;

        AuraSlider(int row, String label, double amount, double min, double max, double step,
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
            String number = degrees ? (int) amount() + "°" : String.format(Locale.ROOT, "%.1f", amount());
            setMessage(Component.literal(label + " · " + number));
        }

        @Override protected void applyValue() { change.accept(amount()); }
    }
}
