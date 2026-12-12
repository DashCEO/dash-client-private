package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.Atmosphere.Mode;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class AtmosphereScreen extends Screen {
    private static final int PANEL_HEIGHT = 191;
    private final Screen parent;
    private int left;
    private int top;
    private int panelWidth;

    AtmosphereScreen(Screen parent) {
        super(Component.literal(text("Атмосфера", "Атмосфера", "Atmosphere")));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(360, width - 16);
        left = (width - panelWidth) / 2;
        top = Math.max(3, (height - PANEL_HEIGHT) / 2);
        int contentWidth = panelWidth - 24;
        int third = (contentWidth - 8) / 3;
        Mode selected = Atmosphere.selected();
        for (Mode mode : Mode.values()) {
            String indicator = Atmosphere.isModeEnabled(mode) ? "● " : mode == selected ? "› " : "";
            String label = font.plainSubstrByWidth(indicator + modeName(mode), Math.max(6, third - 8));
            addRenderableWidget(DashButton.create(Component.literal(label), button -> {
                        Atmosphere.toggleMode(mode);
                        rebuildWidgets();
                    }).bounds(left + 12 + mode.ordinal() * (third + 4), top + 42, third, 20).build());
        }
        addRenderableWidget(new AtmosphereSlider(selected, true, top + 95, contentWidth));
        addRenderableWidget(new AtmosphereSlider(selected, false, top + 122, contentWidth));
        addRenderableWidget(DashButton.create(Component.literal(text("Назад", "Назад", "Back")), button -> onClose())
                .bounds(left + 12, top + 157, contentWidth, 20).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x96070C14);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        DashShape.frame(graphics, left, top, left + panelWidth, top + PANEL_HEIGHT, 8,
                HudSettings.shade(.20F), HudSettings.shade(.04F));
        Mode selected = Atmosphere.selected();
        int accent = accent(selected);
        DashShape.fill(graphics, left + 12, top + 29, left + panelWidth - 12, top + 31, 1, accent);
        DashUIRenderer.drawString(graphics, font, title, left + 12, top + 12, 0xFFF2EEFF, false);
        String state = Atmosphere.isEnabled() ? text("Увімкнено", "Включено", "Enabled")
                : text("Вимкнено", "Выключено", "Disabled");
        DashUIRenderer.drawString(graphics, font, state, left + panelWidth - 12 - DashUIRenderer.width(font, state), top + 12, accent, false);
        String description = switch (selected) {
            case LIGHTING -> text("Грозове небо, дуги та спалахи освітлення",
                    "Грозовое небо, дуги и вспышки света", "Stormy sky, branching arcs and light flashes");
            case COSMIC_SKY -> text("Туманності, планети й мерехтливі зірки",
                    "Туманности, планеты и мерцающие звёзды", "Nebulae, planets and twinkling stars");
            case SUNSET -> text("Горизонт і світло в теплих вечірніх тонах",
                    "Горизонт и свет в тёплых вечерних тонах", "Horizon and light in warm evening tones");
        };
        DashUIRenderer.drawString(graphics, font, DashHud.fit(font, description, panelWidth - 24),
                left + 12, top + 75, 0xFFD6CEE5, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void removed() {
        Atmosphere.save();
        super.removed();
    }

    @Override public void onClose() { minecraft.setScreen(parent); }

    private static int accent(Mode mode) {
        return switch (mode) {
            case LIGHTING -> 0xFFA0D5FF;
            case COSMIC_SKY -> 0xFFD69EFF;
            case SUNSET -> 0xFFFFB685;
        };
    }

    private static String modeName(Mode mode) {
        return switch (mode) {
            case LIGHTING -> text("Гроза", "Гроза", "Lighting");
            case COSMIC_SKY -> text("Космічне небо", "Космическое небо", "Cosmic Sky");
            case SUNSET -> text("Захід сонця", "Закат", "Sunset");
        };
    }

    private final class AtmosphereSlider extends AbstractSliderButton {
        private final Mode mode;
        private final boolean primary;

        AtmosphereSlider(Mode mode, boolean primary, int y, int widgetWidth) {
            super(left + 12, y, widgetWidth, 20, Component.empty(),
                    primary ? Atmosphere.intensity(mode) : Atmosphere.detail(mode));
            this.mode = mode;
            this.primary = primary;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String label = switch (mode) {
                case LIGHTING -> primary ? text("Сила спалахів", "Сила вспышек", "Flash intensity")
                        : text("Інтервал між спалахами", "Интервал между вспышками", "Strike interval");
                case COSMIC_SKY -> primary ? text("Насиченість неба", "Насыщенность неба", "Sky intensity")
                        : text("Яскравість і щільність зірок", "Яркость и плотность звёзд", "Star brightness and density");
                case SUNSET -> primary ? text("Інтенсивність кольорів", "Интенсивность цветов", "Color intensity")
                        : text("Швидкість палітри", "Скорость палитры", "Palette speed");
            };
            String formatted = mode == Mode.LIGHTING && !primary
                    ? String.format(Locale.ROOT, "%.1f s", 11D - 7.5D * value) : Math.round(value * 100D) + "%";
            setMessage(Component.literal(label + " · " + formatted));
        }

        @Override
        protected void applyValue() {
            if (primary) Atmosphere.setIntensity(mode, (float) value);
            else Atmosphere.setDetail(mode, (float) value);
        }
    }
}
