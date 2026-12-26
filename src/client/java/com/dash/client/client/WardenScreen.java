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
    private Button start, mode, less, more;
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
        }).bounds(left + 12, top + 62, panelWidth - 76, 20).build());
        less = addRenderableWidget(DashButton.create(Component.literal("−"), b -> {
            WardenSettings.setLimit(WardenSettings.current().limit() - 1);
            tick();
        }).bounds(left + panelWidth - 59, top + 62, 21, 20).build());
        more = addRenderableWidget(DashButton.create(Component.literal("+"), b -> {
            WardenSettings.setLimit(WardenSettings.current().limit() + 1);
            tick();
        }).bounds(left + panelWidth - 33, top + 62, 21, 20).build());
        movement = addRenderableWidget(new SmoothSlider(left + 12, top + 86, panelWidth - 24, true));
        camera = addRenderableWidget(new SmoothSlider(left + 12, top + 110, panelWidth - 24, false));
        tick();
    }

    @Override public void tick() {
        start.setMessage(Component.literal(WardenModule.isRunning()
                ? text("Зупинити", "Остановить", "Stop") : text("Запустити", "Запустить", "Start")));
        start.active = !SaveMode.isPaused() && minecraft.player != null;
        var settings = WardenSettings.current();
        boolean count = settings.mode() == WardenSettings.Mode.COUNT;
        mode.setMessage(Component.literal("/spawn · " + settings.mode().label() + (count ? " · " + settings.limit() : "")));
        mode.active = !WardenModule.isRunning() && !SaveMode.isPaused();
        less.active = mode.active && count && settings.limit() > 1;
        more.active = mode.active && count && settings.limit() < WardenSettings.MAX_CHESTS;
        movement.active = camera.active = mode.active;
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        graphics.fill(0, 0, width, height, 0x99080B14);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        renderBackground(graphics, mouseX, mouseY, tickDelta);
        DashShape.frame(graphics, left, top, left + panelWidth, top + PANEL_HEIGHT, 10, 0x70567BC9, 0xF0101522);
        var uiFont = DashTypography.font(font);
        DashUIRenderer.drawString(graphics, uiFont, title, left + 12, top + 12, 0xFFF0F4FF, false);
        String[] lines = {
                text("Скрині в завантажених чанках · 128 блоків", "Сундуки в загруженных чанках · 128 блоков", "Loaded chests · 128-block radius"),
                WardenSettings.current().coordinates().isEmpty()
                        ? text("Автопошук · найближчі першими", "Автопоиск · ближайшие первыми", "Auto-scan · nearest first")
                        : uiFont.plainSubstrByWidth("XYZ  " + WardenSettings.current().coordinates(), panelWidth - 24),
                text("Стан: ", "Состояние: ", "State: ") + WardenModule.state(),
                text("Знайдено: ", "Найдено: ", "Found: ") + WardenModule.foundCount()
                        + text(" · зібрано: ", " · собрано: ", " · looted: ") + WardenModule.lootedCount()
                        + text(" · пропущено: ", " · пропущено: ", " · skipped: ") + WardenModule.skippedCount()
        };
        for (int i = 0; i < lines.length; i++) {
            int y = top + (i < 2 ? 30 : 110) + i * 15;
            DashUIRenderer.drawString(graphics, uiFont, lines[i], left + 12, y, 0xFFB6C0D7, false);
        }
        String description = uiFont.plainSubstrByWidth(WardenModule.detail(), panelWidth - 24);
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
