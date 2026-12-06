package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.Locale;
import java.util.function.DoubleConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class TargetEspScreen extends Screen {
    private static final int PANEL_HEIGHT = 278;
    private static final int[] COLORS = {
            0xFFEF4444, 0xFFFF8A3D, 0xFFFFD54F, 0xFF69D391,
            0xFF43C6DB, 0xFF5B8CFF, 0xFFB47CFF, 0xFFFF73B8,
            0xFFFFFFFF, 0xFFB8C5D6
    };
    private final Screen parent;
    private int left, top, panelWidth;

    TargetEspScreen(Screen parent) {
        super(Component.literal("Target ESP"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(344, width - 8);
        left = (width - panelWidth) / 2;
        top = Math.max(3, (height - PANEL_HEIGHT) / 2);
        int content = panelWidth - 22;
        int gap = 5;
        int optionWidth = (content - gap * 3) / 4;
        Button[] choices = new Button[TargetEsp.Effect.values().length];
        for (TargetEsp.Effect effect : TargetEsp.Effect.values()) {
            int index = effect.ordinal();
            int row = index / 4;
            int column = index % 4;
            choices[index] = addRenderableWidget(DashButton.create(Component.literal(effect.label()), button -> {
                TargetEsp.setEffect(effect);
                TargetEsp.save();
                for (TargetEsp.Effect available : TargetEsp.Effect.values()) {
                    choices[available.ordinal()].active = available != effect;
                }
            }).bounds(left + 11 + column * (optionWidth + gap), top + 43 + row * 23, optionWidth, 19).build());
            choices[index].active = effect != TargetEsp.effect();
        }

        addRenderableWidget(DashButton.create(Component.literal(text("Колір  ·  " + colorName(), "Цвет  ·  " + colorName(), "Color  ·  " + colorName())), button -> {
            int next = 0;
            for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == TargetEsp.color()) next = (i + 1) % COLORS.length;
            if (TargetEsp.color() != COLORS[next]) TargetEsp.setColor(COLORS[next]);
            else TargetEsp.setColor(COLORS[(next + 1) % COLORS.length]);
            TargetEsp.save();
            button.setMessage(Component.literal(text("Колір  ·  " + colorName(), "Цвет  ·  " + colorName(), "Color  ·  " + colorName())));
        }).bounds(left + 11, top + 94, content, 19).build());

        int half = (content - 7) / 2;
        int x1 = left + 11;
        int x2 = x1 + half + 7;
        addSlider(x1, top + 120, half, text("Швидкість", "Скорость", "Speed"), .1, 2, TargetEsp.speed(), TargetEsp::setSpeed, 2);
        addSlider(x2, top + 120, half, text("Тривалість", "Длительность", "Duration"), .3, 10, TargetEsp.duration(), TargetEsp::setDuration, 1);
        addSlider(x1, top + 147, half, text("Товщина", "Толщина", "Thickness"), .04, .4, TargetEsp.thickness(), TargetEsp::setThickness, 2);
        addSlider(x2, top + 147, half, text("Радіус", "Радиус", "Radius"), .4, 1.6, TargetEsp.radius(), TargetEsp::setRadius, 2);
        addSlider(x1, top + 174, half, text("Щільність", "Плотность", "Density"), 30, 220, TargetEsp.density(), value -> TargetEsp.setDensity((int) Math.round(value)), 0);
        addSlider(x2, top + 174, half, text("Хвіст", "Хвост", "Tail"), 0, 12, TargetEsp.tail(), value -> TargetEsp.setTail((int) Math.round(value)), 0);
        addSlider(x1, top + 201, content, text("Сила свічення", "Сила свечения", "Glow strength"), .2, 3, TargetEsp.glowStrength(), TargetEsp::setGlowStrength, 2);

        addRenderableWidget(DashButton.create(Component.translatable("gui.done"), button -> onClose())
                .bounds(left + 11, top + 244, content, 20).build());
    }

    private void addSlider(int x, int y, int width, String label, double min, double max, double start,
                           DoubleConsumer change, int decimals) {
        addRenderableWidget(new AbstractSliderButton(x, y, width, 20,
                Component.literal(format(label, start, decimals)), (start - min) / (max - min)) {
            private double current() { return min + value * (max - min); }
            @Override protected void updateMessage() { setMessage(Component.literal(format(label, current(), decimals))); }
            @Override protected void applyValue() { change.accept(current()); TargetEsp.save(); }
        });
    }

    private static String format(String label, double value, int decimals) {
        return label + " · " + String.format(Locale.ROOT, "% ." + decimals + "f", value).trim();
    }

    private static String colorName() {
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == TargetEsp.color()) return Integer.toHexString(COLORS[i] & 0xFFFFFF).toUpperCase(Locale.ROOT);
        return Integer.toHexString(TargetEsp.color() & 0xFFFFFF).toUpperCase(Locale.ROOT);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xA2080810);
        DashShape.frame(graphics, left, top, left + panelWidth, top + PANEL_HEIGHT, 9,
                HudSettings.shade(.26F), HudSettings.shade(.055F));
        DashShape.fill(graphics, left + 11, top + 6, left + 48, top + 8, 1, HudSettings.accent());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        DashUIRenderer.drawString(graphics, font, "Target ESP", left + 11, top + 14, 0xFFF2EEFF, false);
        DashUIRenderer.drawString(graphics, font, text("Ефект  ·  " + TargetEsp.effect().label(),
                "Эффект  ·  " + TargetEsp.effect().label(), "Effect  ·  " + TargetEsp.effect().label()),
                left + 11, top + 29, 0xFFCFC6DC, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() { TargetEsp.save(); super.removed(); }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
