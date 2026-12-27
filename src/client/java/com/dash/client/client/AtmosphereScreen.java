package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.Atmosphere.Mode;
import com.dash.client.client.Atmosphere.Parameter;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class AtmosphereScreen extends Screen {
    private int panelHeight;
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
        Mode selected = Atmosphere.selected();
        var parameters = DashModuleSettings.atmosphereParameters(selected);
        int rows = parameters.isEmpty() ? 2 : (parameters.size() + 1) / 2;
        panelHeight = 136 + rows * 23;
        panelWidth = Math.min(444, width - 16);
        left = (width - panelWidth) / 2;
        top = Math.max(3, (height - panelHeight) / 2);
        int contentWidth = panelWidth - 24;
        for (Mode mode : Mode.values()) {
            int row = mode.ordinal() / 3;
            int count = row == 0 ? 3 : 2;
            int cell = (contentWidth + 4) / count;
            String indicator = Atmosphere.isModeEnabled(mode) ? "• " : mode == selected ? "› " : "";
            String label = font.plainSubstrByWidth(indicator + modeName(mode), Math.max(6, cell - 12));
            addRenderableWidget(DashButton.create(Component.literal(label), button -> {
                        Atmosphere.toggleMode(mode);
                        rebuildWidgets();
                    }).bounds(left + 12 + mode.ordinal() % 3 * cell, top + 36 + row * 23, cell - 4, 20).build());
        }
        if (parameters.isEmpty()) {
            addRenderableWidget(new AtmosphereSlider(selected, true, top + 100, contentWidth));
            addRenderableWidget(new AtmosphereSlider(selected, false, top + 123, contentWidth));
        } else {
            int half = (contentWidth + 4) / 2;
            for (int i = 0; i < parameters.size(); i++) {
                boolean full = (i % 2 == 0 && i == parameters.size() - 1);
                addRenderableWidget(new ParameterSlider(selected, parameters.get(i), left + 12 + i % 2 * half,
                        top + 100 + i / 2 * 23, full ? contentWidth : half - 4));
            }
        }
        int half = (contentWidth - 4) / 2;
        String wet = "Wet World " + (Atmosphere.wetWorld()
                ? text("• Увімк.", "• Вкл.", "• On") : text("• Вимк.", "• Выкл.", "• Off"));
        addRenderableWidget(DashButton.create(Component.literal(wet), button -> {
                    Atmosphere.setWetWorld(!Atmosphere.wetWorld());
                    rebuildWidgets();
                }).bounds(left + 12, top + panelHeight - 30, half, 20).build());
        addRenderableWidget(DashButton.create(Component.literal(text("Назад", "Назад", "Back")), button -> onClose())
                .bounds(left + 16 + half, top + panelHeight - 30, contentWidth - half - 4, 20).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x96070C14);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 8,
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
            case SUNRISE -> text("Золотий обрій, персикові хмари та ранкова імла",
                    "Золотой горизонт, персиковые облака и утренняя дымка", "Golden horizon, peach clouds and morning haze");
            case MIDNIGHT -> text("Зоряне небо й прохолодне нічне світло",
                    "Звёздное небо и прохладный ночной свет", "Starlit sky and cool midnight light");
        };
        DashUIRenderer.drawString(graphics, font, DashHud.fit(font, description, panelWidth - 24),
                left + 12, top + 85, 0xFFD6CEE5, false);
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
            case SUNRISE -> 0xFFFFD299;
            case MIDNIGHT -> 0xFF94A9F7;
        };
    }

    private static String modeName(Mode mode) {
        return switch (mode) {
            case LIGHTING -> text("Гроза", "Гроза", "Lighting");
            case COSMIC_SKY -> text("Космічне небо", "Космическое небо", "Cosmic Sky");
            case SUNSET -> text("Захід сонця", "Закат", "Sunset");
            case SUNRISE -> "Sunrise";
            case MIDNIGHT -> "Midnight";
        };
    }

    // Keep native keyboard, drag and narration handling. Draw the label above
    // the track so a slider handle never covers its current value.
    private abstract class SkySlider extends AbstractSliderButton {
        SkySlider(int x, int y, int w, int h, Component label, double value) {
            super(x, y, w, h, label, value);
        }

        @Override
        public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
            int x = getX(), y = getY(), right = getRight();
            int accent = accent(Atmosphere.selected());
            DashShape.frame(graphics, x, y, right, getBottom(), 5,
                    isHoveredOrFocused() ? accent : DashAppearance.MENU_BORDER, DashAppearance.MENU_CONTROL);
            var face = DashTypography.font(font);
            String label = DashHud.fit(face, getMessage().getString(), getWidth() - 12);
            DashUIRenderer.drawString(graphics, face, label, x + (getWidth() - DashUIRenderer.width(face, label)) / 2,
                    y + 4, 0xFFF2EEFF, false);
            int end = x + 4 + (int) Math.round(value * (getWidth() - 8));
            int baseline = getBottom() - 4;
            graphics.fill(x + 4, baseline, right - 4, baseline + 1, 0xFF44454C);
            graphics.fill(x + 4, baseline, end, baseline + 1, accent);
            DashShape.fill(graphics, end - 2, baseline - 2, end + 2, baseline + 2, 2, accent);
        }
    }

    private final class ParameterSlider extends SkySlider {
        private final Mode mode;
        private final Parameter parameter;

        ParameterSlider(Mode mode, Parameter parameter, int x, int y, int w) {
            super(x, y, w, 20, Component.empty(), parameter == Parameter.TRANSITION
                    ? Math.clamp((Atmosphere.value(mode, parameter) - .2) / 4.8, 0, 1) : Atmosphere.value(mode, parameter));
            this.mode = mode;
            this.parameter = parameter;
            updateMessage();
        }

        private float setting() {
            return parameter == Parameter.TRANSITION ? Math.round(2 + value * 48) / 10F : Math.round(value * 100) / 100F;
        }

        @Override protected void updateMessage() {
            String suffix = parameter == Parameter.TRANSITION ? String.format(Locale.ROOT, " · %.1f s", setting())
                    : " · " + Math.round(setting() * 100) + "%";
            String label = DashHud.fit(font, DashModuleSettings.atmosphereLabel(parameter), Math.max(12, getWidth() - font.width(suffix) - 12));
            setMessage(Component.literal(label + suffix));
        }

        @Override protected void applyValue() { Atmosphere.setValue(mode, parameter, setting()); }
    }

    private final class AtmosphereSlider extends SkySlider {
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
                case SUNRISE, MIDNIGHT -> throw new IllegalStateException("Use the atmosphere parameter controls");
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
