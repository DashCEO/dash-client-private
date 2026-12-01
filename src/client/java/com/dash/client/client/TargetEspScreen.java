package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.function.IntConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class TargetEspScreen extends Screen {
    private static final int HEIGHT = 142;
    private final Screen parent;
    private TargetEsp.Style style = TargetEsp.style();
    private int size = TargetEsp.size();
    private int opacity = TargetEsp.opacity();
    private int left;
    private int top;
    private int panelWidth;

    TargetEspScreen(Screen parent) {
        super(Component.literal("Target ESP"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(302, width - 8);
        left = (width - panelWidth) / 2;
        top = Math.max(3, (height - HEIGHT) / 2);
        int content = panelWidth - 22;
        int optionWidth = (content - 12) / 3;
        Button[] choices = new Button[TargetEsp.Style.values().length];
        for (var choice : TargetEsp.Style.values()) {
            int index = choice.ordinal();
            choices[index] = addRenderableWidget(DashButton.create(Component.literal(label(choice)), button -> {
                style = choice;
                apply();
                for (var available : TargetEsp.Style.values()) {
                    choices[available.ordinal()].active = available != style;
                }
            }).bounds(left + 11 + index * (optionWidth + 6), top + 39, optionWidth, 20).build());
            choices[index].active = choice != style;
        }

        int half = (content - 6) / 2;
        addRenderableWidget(slider(left + 11, top + 68, half, text("Розмір", "Размер", "Size"), 70, 145, size,
                value -> { size = value; apply(); }));
        addRenderableWidget(slider(left + 17 + half, top + 68, half,
                text("Прозорість", "Прозрачность", "Opacity"), 20, 100, opacity,
                value -> { opacity = value; apply(); }));
        addRenderableWidget(DashButton.create(Component.translatable("gui.done"), button -> onClose())
                .bounds(left + 11, top + 109, content, 20).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xA2080810);
        DashShape.frame(graphics, left, top, left + panelWidth, top + HEIGHT, 9,
                HudSettings.shade(.26F), HudSettings.shade(.055F));
        DashShape.fill(graphics, left + 11, top + 6, left + 48, top + 8, 1, HudSettings.accent());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        DashUIRenderer.drawString(graphics, font, "Target ESP", left + 11, top + 14, 0xFFF2EEFF, false);
        DashUIRenderer.drawString(graphics, font, text("Стиль", "Стиль", "Style") + " · " + label(style), left + 11,
                top + 27, 0xFFCFC6DC, false);
        String rule = text("Під час грози форма складається з розрядів.",
                "Во время грозы форма состоит из разрядов.", "During a storm, lightning forms the selected shape.");
        DashUIRenderer.drawString(graphics, font, DashHud.fit(font, rule, panelWidth - 22),
                left + 11, top + 94, 0xFFCFC6DC, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private static String label(TargetEsp.Style style) {
        return switch (style) {
            case CRYSTAL -> text("Кристал", "Кристалл", "Crystal");
            case CUBE -> text("Куб", "Куб", "Cube");
            case CIRCLE -> text("Коло", "Круг", "Circle");
        };
    }

    private static AbstractSliderButton slider(int x, int y, int width, String label, int minimum, int maximum,
                                               int start, IntConsumer change) {
        return new AbstractSliderButton(x, y, width, 20, Component.literal(label + " · " + start + "%"),
                (start - minimum) / (double) (maximum - minimum)) {
            private int percent() {
                return minimum + (int) Math.round(value * (maximum - minimum));
            }

            @Override protected void updateMessage() {
                setMessage(Component.literal(label + " · " + percent() + "%"));
            }

            @Override protected void applyValue() {
                change.accept(percent());
            }
        };
    }

    private void apply() {
        TargetEsp.configure(style, size, opacity);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() {
        TargetEsp.save();
        super.removed();
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
