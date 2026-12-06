package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Read-only inspector for the data actually available to FT Helper. */
final class FTHelperScreen extends Screen {
    private final Screen parent;
    private FTSettings.Feature feature;
    private Font uiFont;
    private List<String> lines = List.of();
    private int x, y, panelWidth, panelHeight, offset, refreshTick;
    private String notice = "";

    FTHelperScreen(Screen parent, FTSettings.Feature feature) {
        super(Component.literal("FT Helper"));
        this.parent = parent;
        this.feature = feature;
    }

    @Override protected void init() {
        uiFont = DashTypography.font(font);
        panelWidth = Math.max(160, Math.min(540, width - 20));
        panelHeight = Math.max(140, Math.min(380, height - 20));
        x = (width - panelWidth) / 2;
        y = (height - panelHeight) / 2;
        int third = (panelWidth - 28) / 3;
        addRenderableWidget(Button.builder(Component.literal(text("Розділ ◀", "Раздел ◀", "Section ◀")), b -> change(-1))
                .bounds(x + 10, y + 31, third, 18).build());
        addRenderableWidget(Button.builder(Component.literal(text("Увімк./вимк.", "Вкл./выкл.", "Toggle")), b -> {
            FTSettings.setEnabled(feature, !FTSettings.enabled(feature));
            refresh();
        }).bounds(x + 14 + third, y + 31, third, 18).build());
        addRenderableWidget(Button.builder(Component.literal(text("Розділ ▶", "Раздел ▶", "Section ▶")), b -> change(1))
                .bounds(x + 18 + third * 2, y + 31, third, 18).build());
        addRenderableWidget(Button.builder(Component.literal(text("Оновити реєстр", "Обновить реестр", "Reload registry")), b -> {
            try {
                FTItemRegistry.reload();
                notice = FTItemRegistry.loadStatus();
            } catch (RuntimeException error) {
                notice = text("Помилка реєстру; попередні правила збережено", "Ошибка реестра; прежние правила сохранены", "Registry error; previous rules retained");
            }
            refresh();
        }).bounds(x + 10, y + panelHeight - 28, panelWidth / 2 - 14, 18).build());
        addRenderableWidget(Button.builder(Component.literal(text("Готово", "Готово", "Done")), b -> onClose())
                .bounds(x + panelWidth / 2 + 4, y + panelHeight - 28, panelWidth / 2 - 14, 18).build());
        refresh();
    }

    private void change(int delta) {
        var features = FTSettings.Feature.values();
        feature = features[Math.floorMod(feature.ordinal() + delta, features.length)];
        offset = 0;
        refresh();
    }

    private void refresh() {
        List<String> wrapped = new ArrayList<>();
        List<String> source = new ArrayList<>();
        source.add(FTSettings.description(feature));
        if (feature == FTSettings.Feature.ITEM_RECOGNITION) {
            source.add("Registry: " + FTItemRegistry.loadStatus());
            source.add("Mode: " + (FTSettings.serverMode().isBlank() ? "Unknown" : FTSettings.serverMode()));
        }
        source.addAll(FTHelper.statusLines(feature));
        for (String line : source) {
            // Inspector lines are cached between ticks; wrapping never occurs in world rendering.
            for (var part : uiFont.split(Component.literal(line), Math.max(70, panelWidth - 30))) {
                StringBuilder plain = new StringBuilder();
                part.accept((index, style, codepoint) -> { plain.appendCodePoint(codepoint); return true; });
                wrapped.add(plain.toString());
            }
        }
        lines = List.copyOf(wrapped);
        offset = Mth.clamp(offset, 0, Math.max(0, lines.size() - visibleLines()));
    }

    private int visibleLines() { return Math.max(1, (panelHeight - 118) / 12); }

    @Override public void tick() {
        if (SaveMode.isPaused()) { minecraft.setScreen(null); return; }
        if (++refreshTick % 10 == 0) refresh();
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        offset = Mth.clamp(offset - (int) Math.signum(vertical) * 3, 0, Math.max(0, lines.size() - visibleLines()));
        return true;
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0x8006080D);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (SaveMode.isPaused()) return;
        DashAppearance.drawPanel(graphics, x, y, x + panelWidth, y + panelHeight, DashAppearance.menuBackground(), false);
        int accent = DashAppearance.menuAccent();
        DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, "FT Helper · " + FTSettings.label(feature), panelWidth - 24),
                x + 12, y + 12, accent, false);
        String state = FTSettings.enabled(feature) ? text("Увімкнено", "Включено", "Enabled") : text("Вимкнено", "Выключено", "Disabled");
        DashUIRenderer.drawString(graphics, uiFont, state, x + 12, y + 55, 0xFFA9B0BC, false);
        for (int i = 0; i < visibleLines() && offset + i < lines.size(); i++) {
            DashUIRenderer.drawString(graphics, uiFont, lines.get(offset + i), x + 12, y + 70 + i * 12, 0xFFE0E4EB, false);
        }
        if (lines.size() > visibleLines()) {
            int track = Math.max(1, visibleLines() * 12);
            int thumb = Math.max(8, track * visibleLines() / lines.size());
            int top = y + 70 + (track - thumb) * offset / Math.max(1, lines.size() - visibleLines());
            graphics.fill(x + panelWidth - 9, top, x + panelWidth - 7, top + thumb, accent);
        }
        if (!notice.isEmpty()) DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, notice, panelWidth - 24),
                x + 12, y + panelHeight - 42, 0xFF9AA7B9, false);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
