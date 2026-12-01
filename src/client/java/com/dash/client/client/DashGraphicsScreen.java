package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.DashGraphicsSettings.Flag;
import com.dash.client.client.render.DashGraphicsSettings.Formation;
import com.dash.client.client.render.DashGraphicsSettings.Preset;
import com.dash.client.client.render.DashGraphicsSettings.Quality;
import com.dash.client.client.render.DashGraphicsSettings.Tuning;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class DashGraphicsScreen extends Screen {
    private static final int GAP = 5;
    private static final int TEXT = 0xFFF1F4F8;
    private static final int MUTED = 0xFFA8B2C0;
    private static final int BORDER = DashAppearance.MENU_BORDER;
    private static final int CONTROL = DashAppearance.MENU_CONTROL;
    private static final Page[] PAGES = Page.values();
    private static final Preset[] PRESETS = Preset.values();
    private static final Quality[] QUALITIES = Quality.values();
    private static final Formation[] FORMATIONS = Formation.values();

    private final Screen parent;
    private Font uiFont;
    private Page page = Page.SKY;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int bodyY;
    private int step;
    private int controlHeight;
    private int columnWidth;

    DashGraphicsScreen(Screen parent) {
        super(Component.literal(text("Налаштування графіки", "Настройки графики", "Graphics Settings")));
        this.parent = parent;
    }

    @Override
    protected void init() {
        uiFont = DashTypography.font(font);
        panelWidth = Math.max(1, Math.min(330, width - 12));
        panelHeight = Math.max(1, Math.min(177, height - 12));
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;
        bodyY = panelY + 55;
        step = Math.min(28, Math.max(13, (panelHeight - 77) / 3));
        controlHeight = Math.min(22, step - 2);
        columnWidth = Math.max(1, (panelWidth - 20 - GAP) / 2);
        int tabWidth = Math.max(1, (panelWidth - 20 - GAP * (PAGES.length - 1)) / PAGES.length);
        for (Page tab : PAGES) {
            Component tabLabel = Component.literal((tab == page ? "> " : "") + tab.label());
            addRenderableWidget(DashButton.create(tabLabel, ignored -> {
                if (page != tab) {
                    page = tab;
                    rebuildWidgets();
                }
            }).bounds(panelX + 10 + tab.ordinal() * (tabWidth + GAP), panelY + 32, tabWidth, 17).build());
        }

        switch (page) {
            case SKY -> {
                toggle(0, 0, Flag.SKY, text("Власне небо", "Своё небо", "Custom sky"));
                toggle(1, 0, Flag.STARS, text("Зірки", "Звёзды", "Night stars"));
                quality(0, 1, text("Атмосфера", "Атмосфера", "Scattering"),
                        () -> DashGraphicsSettings.current().scattering(), DashGraphicsSettings::setScattering);
                slider(1, 1, Tuning.HAZE, text("Імла", "Дымка", "Haze"));
                toggle(0, 2, Flag.CLOUD_SHADOWS, text("Тіні хмар", "Тени облаков", "Cloud shadows"));
            }
            case CLOUDS -> {
                toggle(0, 0, Flag.CLOUDS, text("Об’ємні хмари", "Объёмные облака", "Volumetric clouds"));
                quality(1, 0, text("Якість хмар", "Качество облаков", "Cloud quality"),
                        () -> DashGraphicsSettings.current().cloudQuality(), DashGraphicsSettings::setCloudQuality);
                button(0, 1, () -> name(DashGraphicsSettings.current().formation()), () ->
                        DashGraphicsSettings.setFormation(next(FORMATIONS, DashGraphicsSettings.current().formation())),
                        text("Форма хмар", "Форма облаков", "Cloud formation"));
                slider(1, 1, Tuning.RESOLUTION, text("Роздільність", "Разрешение", "Cloud resolution"));
                slider(0, 2, Tuning.DENSITY, text("Щільність", "Плотность", "Density"));
                slider(1, 2, Tuning.COVERAGE, text("Покриття", "Покрытие", "Coverage"));
            }
            case MOTION -> {
                slider(0, 0, Tuning.ALTITUDE, text("Висота хмар", "Высота облаков", "Cloud altitude"));
                slider(1, 0, Tuning.SCALE, text("Масштаб хмар", "Масштаб облаков", "Cloud scale"));
                slider(0, 1, Tuning.SPEED, text("Швидкість", "Скорость", "Cloud speed"));
            }
            case EFFECTS -> {
                String presetLabel = text("Пресет", "Пресет", "Preset");
                button(0, 0, () -> presetLabel + " · " + name(DashGraphicsSettings.current().preset()), () ->
                        DashGraphicsSettings.applyPreset(next(PRESETS, DashGraphicsSettings.current().preset())),
                        text("Налаштовує якість неба, 3D та ефекти", "Настраивает качество неба, 3D и эффекты",
                                "Configures sky and 3D quality and effects"));
                quality(1, 0, text("Якість 3D", "Качество 3D", "3D quality"),
                        () -> DashGraphicsSettings.current().geometryQuality(), DashGraphicsSettings::setGeometryQuality);
                toggle(0, 1, Flag.POST_PROCESSING, text("Постобробка", "Постобработка", "Post-processing"));
                toggle(1, 1, Flag.BLOOM, text("Світіння", "Свечение", "Bloom"));
            }
        }

        addRenderableWidget(DashButton.create(Component.literal(text("Готово", "Готово", "Done")), ignored -> onClose())
                .bounds(x(1), panelY + panelHeight - 24, columnWidth, 17).build());
    }

    private void toggle(int column, int row, Flag flag, String label) {
        button(column, row, () -> label + " · " + (flag.enabled(DashGraphicsSettings.current())
                        ? text("так", "да", "on") : text("ні", "нет", "off")), () -> DashGraphicsSettings.toggle(flag), null);
    }

    private void quality(int column, int row, String label, Supplier<Quality> getter, Consumer<Quality> update) {
        button(column, row, () -> label + " · " + name(getter.get()), () -> update.accept(next(QUALITIES, getter.get())),
                null);
    }

    private void button(int column, int row, Supplier<String> label, Runnable action, String tooltip) {
        DashButton control = DashButton.create(Component.literal(label.get()), ignored -> {
            action.run();
            rebuildWidgets();
        }).bounds(x(column), y(row), columnWidth, controlHeight).build();
        if (tooltip != null) {
            control.setTooltip(Tooltip.create(Component.literal(tooltip)));
        }
        addRenderableWidget(control);
    }

    private void slider(int column, int row, Tuning field, String label) {
        addRenderableWidget(new GraphicsSlider(x(column), y(row), columnWidth, controlHeight, field, label));
    }

    private int x(int column) {
        return panelX + 10 + column * (columnWidth + GAP);
    }

    private int y(int row) {
        return bodyY + row * step;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0xB9080913);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        renderBackground(graphics, mouseX, mouseY, delta);
        int accent = DashAppearance.menuAccent();
        Dash2DRenderer.shadow(graphics, panelX, panelY, panelWidth, panelHeight, 9, 9, 0xAD000000);
        DashShape.frame(graphics, panelX, panelY, panelX + panelWidth, panelY + panelHeight, 9, BORDER,
                DashAppearance.MENU_SURFACE);
        DashDashboardIcons.draw(graphics, DashDashboardScreen.Icon.RENDER, x(0), panelY + 10, accent);
        DashUIRenderer.drawHeading(graphics, uiFont, title.getString(), x(0) + 15, panelY + 9, TEXT, 1);
        DashUIRenderer.drawString(graphics, uiFont, "Glintwein / MSDF   +   Dash OpenGL 3D", x(0), panelY + 21,
                MUTED, false);
        String preset = text("Пресет", "Пресет", "Preset") + " · " + name(DashGraphicsSettings.current().preset());
        DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, preset, columnWidth), x(0),
                panelY + panelHeight - 19, accent, false);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        DashGraphicsSettings.save();
        super.removed();
    }

    private static <T extends Enum<T>> T next(T[] values, T value) {
        return values[(value.ordinal() + 1) % values.length];
    }

    private static String name(Preset preset) {
        return preset == Preset.CUSTOM ? text("Власний", "Свой", "Custom") : name(Quality.valueOf(preset.name()));
    }

    private static String name(Quality quality) {
        return switch (quality) {
            case LOW -> text("Низька", "Низкое", "Low");
            case MEDIUM -> text("Середня", "Среднее", "Medium");
            case HIGH -> text("Висока", "Высокое", "High");
            case ULTRA -> text("Ультра", "Ультра", "Ultra");
        };
    }

    private static String name(Formation formation) {
        return switch (formation) {
            case CUMULUS -> text("Купчасті", "Кучевые", "Cumulus");
            case LAYERED -> text("Шаруваті", "Слоистые", "Stratus");
            case STORM -> text("Грозові", "Грозовые", "Storm");
        };
    }

    private enum Page {
        SKY, CLOUDS, MOTION, EFFECTS;

        private String label() {
            return switch (this) {
                case SKY -> text("Небо", "Небо", "Sky");
                case CLOUDS -> text("Хмари", "Облака", "Clouds");
                case MOTION -> text("Рух", "Движение", "Motion");
                case EFFECTS -> text("Ефекти", "Эффекты", "Effects");
            };
        }
    }

    private final class GraphicsSlider extends AbstractSliderButton {
        private final Tuning field;
        private final String title;
        private String readout;

        private GraphicsSlider(int x, int y, int w, int h, Tuning field, String title) {
            super(x, y, w, h, Component.empty(), field.position(DashGraphicsSettings.current()));
            this.field = field;
            this.title = title;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            float setting = field.value(DashGraphicsSettings.current());
            readout = switch (field) {
                case ALTITUDE -> "Y " + Math.round(setting);
                case SPEED, SCALE -> String.format(Locale.ROOT, "%.2fx", setting);
                default -> Math.round(setting * 100) + "%";
            };
            setMessage(Component.literal(title + " · " + readout));
        }

        @Override
        protected void applyValue() {
            DashGraphicsSettings.adjust(field, value);
        }

        @Override
        public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            int x = getX(), y = getY(), right = getRight(), bottom = getBottom();
            int accent = DashAppearance.menuAccent();
            DashShape.frame(graphics, x, y, right, bottom, 5, isHoveredOrFocused() ? accent : BORDER, CONTROL);
            int rightText = right - 6 - DashUIRenderer.width(uiFont, readout);
            DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, title, rightText - x - 9),
                    x + 6, y + 2, TEXT, false);
            DashUIRenderer.drawString(graphics, uiFont, readout, rightText, y + 2, MUTED, false);
            int start = x + 6, end = right - 6, track = bottom - 4;
            int knob = start + (int) Math.round(Math.max(0, end - start - 1) * value);
            DashShape.fill(graphics, start, track, end, track + 2, 1, BORDER);
            DashShape.fill(graphics, start, track, knob, track + 2, 1, accent);
            DashShape.fill(graphics, knob - 2, track - 2, knob + 3, track + 3, 2, accent);
        }
    }
}
