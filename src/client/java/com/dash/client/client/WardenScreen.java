package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Controls for the manually started Warden job; does not alter the existing HUD. */
final class WardenScreen extends Screen {
    private static final int PANEL_HEIGHT = 226;
    private final Screen parent;
    private int left, top, panelWidth;
    private Button start, mode, less, more, style, teach;
    private SmoothSlider movement, camera;

    WardenScreen(Screen parent) {
        super(Component.literal("Auto Warden"));
        this.parent = parent;
    }

    @Override protected void init() {
        panelWidth = Math.min(340, width - 16);
        left = (width - panelWidth) / 2;
        top = Math.max(4, (height - PANEL_HEIGHT) / 2);
        int buttonWidth = (panelWidth - 30) / 2;
        start = addRenderableWidget(DashButton.create(Component.empty(), button -> {
            if (WardenModule.isRunning()) WardenModule.stop(minecraft);
            else {
                minecraft.setScreen(null);
                WardenModule.start(minecraft);
            }
        }).bounds(left + 12, top + 195, buttonWidth, 20).build());
        addRenderableWidget(DashButton.create(Component.translatable("gui.back"), button -> onClose())
                .bounds(left + 18 + buttonWidth, top + 195, buttonWidth, 20).build());
        mode = addRenderableWidget(DashButton.create(Component.empty(), b -> {
            WardenSettings.setMode(WardenSettings.current().mode() == WardenSettings.Mode.FULL ? 1 : 0);
            tick();
        }).bounds(left + 12, top + 53, panelWidth - 76, 20).build());
        less = addRenderableWidget(DashButton.create(Component.literal("−"), b -> {
            WardenSettings.setLimit(WardenSettings.current().limit() - 1);
            tick();
        }).bounds(left + panelWidth - 59, top + 53, 21, 20).build());
        more = addRenderableWidget(DashButton.create(Component.literal("+"), b -> {
            WardenSettings.setLimit(WardenSettings.current().limit() + 1);
            tick();
        }).bounds(left + panelWidth - 33, top + 53, 21, 20).build());
        style = addRenderableWidget(DashButton.create(Component.empty(),
                b -> minecraft.setScreen(WardenTeachScreen.chooseStyle(this)))
                .bounds(left + 12, top + 76, panelWidth - 132, 20).build());
        teach = addRenderableWidget(DashButton.create(Component.empty(), b -> {
            WardenTeach.setActive(!WardenTeach.active());
            if (minecraft.screen == this) tick();
        }).bounds(left + panelWidth - 115, top + 76, 103, 20).build());
        movement = addRenderableWidget(new SmoothSlider(left + 12, top + 99, panelWidth - 24, true));
        camera = addRenderableWidget(new SmoothSlider(left + 12, top + 122, panelWidth - 24, false));
        tick();
    }

    @Override public void tick() {
        start.setMessage(Component.literal(WardenModule.isRunning()
                ? text("Зупинити", "Остановить", "Stop") : text("Запустити", "Запустить", "Start")));
        boolean recording = WardenTeach.active();
        boolean saving = WardenTeach.saving();
        start.active = !SaveMode.isPaused() && minecraft.player != null && !recording && !saving;
        var settings = WardenSettings.current();
        boolean count = settings.mode() == WardenSettings.Mode.COUNT;
        mode.setMessage(Component.literal("/spawn · " + settings.mode().label() + (count ? " · " + settings.limit() : "")));
        mode.active = !WardenModule.isRunning() && !SaveMode.isPaused();
        less.active = mode.active && count && settings.limit() > 1;
        more.active = mode.active && count && settings.limit() < WardenSettings.MAX_CHESTS;
        style.setMessage(Component.literal(WardenSettings.styleLabel() + " · " + WardenSettings.styleName(settings.styleId())));
        style.active = mode.active && !saving && !recording;
        teach.setMessage(Component.literal(saving ? text("Збереження…", "Сохранение…", "Saving…")
                : recording ? text("Teach · Стоп", "Teach · Стоп", "Teach · Stop")
                : text("Teach · Почати", "Teach · Начать", "Teach · Start")));
        teach.active = !SaveMode.isPaused() && !saving && minecraft.player != null;
        movement.visible = camera.visible = settings.styleId() == 0;
        movement.active = camera.active = style.active && movement.visible;
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        graphics.fill(0, 0, width, height, 0x99080B14);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        renderBackground(graphics, mouseX, mouseY, tickDelta);
        DashShape.frame(graphics, left, top, left + panelWidth, top + PANEL_HEIGHT, 10, 0x70567BC9, 0xF0101522);
        var uiFont = DashTypography.font(font);
        DashUIRenderer.drawString(graphics, uiFont, title, left + 12, top + 9, 0xFFF0F4FF, false);
        if (!movement.visible) {
            DashUIRenderer.drawString(graphics, uiFont, text("Плавність залежить від ситуації.",
                    "Плавность зависит от ситуации.", "Movement adapts to the surroundings."),
                    left + 12, top + 107, 0xFFB6C0D7, false);
            DashUIRenderer.drawString(graphics, uiFont, text("Для повзунків вибери «Вручну».",
                    "Для ползунков выбери «Вручную».", "Choose Manual to adjust the sliders."),
                    left + 12, top + 124, 0xFF93A4C6, false);
        }
        String[] lines = {
                text("Скрині в завантажених чанках · 128 блоків", "Сундуки в загруженных чанках · 128 блоков", "Loaded chests · 128-block radius"),
                WardenSettings.current().coordinates().isEmpty()
                        ? text("Автопошук · найближчі першими", "Автопоиск · ближайшие первыми", "Auto-scan · nearest first")
                        : uiFont.plainSubstrByWidth("XYZ  " + WardenSettings.current().coordinates(), panelWidth - 24),
                WardenTeach.active() || WardenTeach.saving() ? WardenTeach.status()
                        : text("Стан: ", "Состояние: ", "State: ") + WardenModule.state(),
                text("Знайдено: ", "Найдено: ", "Found: ") + WardenModule.foundCount()
                        + text(" · зібрано: ", " · собрано: ", " · looted: ") + WardenModule.lootedCount()
                        + text(" · пропущено: ", " · пропущено: ", " · skipped: ") + WardenModule.skippedCount()
        };
        for (int i = 0; i < lines.length; i++) {
            int y = top + (i < 2 ? 23 : 123) + i * 13;
            DashUIRenderer.drawString(graphics, uiFont, uiFont.plainSubstrByWidth(lines[i], panelWidth - 24),
                    left + 12, y, 0xFFB6C0D7, false);
        }
        String description = uiFont.plainSubstrByWidth(WardenTeach.active()
                ? text("Збережи стиль через Teach або /ai stop", "Сохрани стиль через Teach или /ai stop",
                        "Save with Teach or /ai stop")
                : WardenModule.detail(), panelWidth - 24);
        DashUIRenderer.drawString(graphics, uiFont, description, left + 12, top + 176, 0xFF93A4C6, false);
        super.render(graphics, mouseX, mouseY, tickDelta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }

    private static final class SmoothSlider extends AbstractSliderButton {
        private final boolean movement;

        SmoothSlider(int x, int y, int width, boolean movement) {
            super(x, y, width, 20, Component.empty(), percent(movement) / 100.0);
            this.movement = movement;
            updateMessage();
        }

        private static int percent(boolean movement) {
            var settings = WardenSettings.current();
            return movement ? settings.movementSmoothness() : settings.cameraSmoothness();
        }

        @Override protected void updateMessage() {
            String label = movement ? WardenSettings.movementLabel() : WardenSettings.cameraLabel();
            setMessage(Component.literal(label + " · " + percent(movement) + "%"));
        }

        @Override protected void applyValue() {
            int percent = (int) Math.round(value * 100);
            if (movement) WardenSettings.setMovementSmoothness(percent);
            else WardenSettings.setCameraSmoothness(percent);
            value = percent(movement) / 100.0;
        }
    }
}
