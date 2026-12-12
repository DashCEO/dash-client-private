package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Controls for the manually started Warden job; does not alter the existing HUD. */
final class WardenScreen extends Screen {
    private final Screen parent;
    private int left, top, panelWidth;
    private Button start;

    WardenScreen(Screen parent) {
        super(Component.literal("Auto Warden"));
        this.parent = parent;
    }

    @Override protected void init() {
        panelWidth = Math.min(340, width - 16);
        left = (width - panelWidth) / 2;
        top = Math.max(4, (height - 184) / 2);
        int buttonWidth = (panelWidth - 30) / 2;
        start = addRenderableWidget(DashButton.create(Component.empty(), button -> {
            if (WardenModule.isRunning()) WardenModule.stop(minecraft);
            else {
                minecraft.setScreen(null);
                WardenModule.start(minecraft);
            }
        }).bounds(left + 12, top + 151, buttonWidth, 20).build());
        addRenderableWidget(DashButton.create(Component.translatable("gui.back"), button -> onClose())
                .bounds(left + 18 + buttonWidth, top + 151, buttonWidth, 20).build());
        tick();
    }

    @Override public void tick() {
        start.setMessage(Component.literal(WardenModule.isRunning()
                ? text("Зупинити", "Остановить", "Stop") : text("Запустити", "Запустить", "Start")));
        start.active = !SaveMode.isPaused() && minecraft.player != null;
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        graphics.fill(0, 0, width, height, 0x99080B14);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        renderBackground(graphics, mouseX, mouseY, tickDelta);
        DashShape.frame(graphics, left, top, left + panelWidth, top + 184, 10, 0x70567BC9, 0xF0101522);
        var uiFont = DashTypography.font(font);
        DashUIRenderer.drawString(graphics, uiFont, title, left + 12, top + 12, 0xFFF0F4FF, false);
        String[] lines = {
                text("Скрині в завантажених чанках · 128 блоків", "Сундуки в загруженных чанках · 128 блоков", "Loaded chests · 128-block radius"),
                text("Без викидання речей та руйнування блоків", "Без выбрасывания вещей и ломания блоков", "No item dropping or block breaking"),
                text("Повний інвентар: /spawn → 7,5 с → стоп", "Полный инвентарь: /spawn → 7,5 с → стоп", "Full inventory: /spawn → 7.5 s → stop"),
                text("Речі залишаються у твоєму інвентарі", "Вещи остаются в твоём инвентаре", "Items remain in your inventory"),
                text("Стан: ", "Состояние: ", "State: ") + WardenModule.state(),
                text("Знайдено: ", "Найдено: ", "Found: ") + WardenModule.foundCount()
                        + text(" · зібрано: ", " · собрано: ", " · looted: ") + WardenModule.lootedCount()
                        + text(" · пропущено: ", " · пропущено: ", " · skipped: ") + WardenModule.skippedCount()
        };
        int y = top + 34;
        for (String line : lines) {
            DashUIRenderer.drawString(graphics, uiFont, line, left + 12, y, 0xFFB6C0D7, false);
            y += 15;
        }
        String description = uiFont.plainSubstrByWidth(WardenModule.detail(), panelWidth - 24);
        DashUIRenderer.drawString(graphics, uiFont, description, left + 12, top + 131, 0xFF93A4C6, false);
        super.render(graphics, mouseX, mouseY, tickDelta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
