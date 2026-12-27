package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** No recording begins until the user chooses a specific slot. */
final class WardenTeachScreen extends Screen {
    private final Screen parent;
    private final boolean training;
    private int page, left, top, panelWidth, panelHeight;
    private String pageLabel;

    WardenTeachScreen(Screen parent) {
        this(parent, true);
    }

    private WardenTeachScreen(Screen parent, boolean training) {
        super(Component.literal(training
                ? text("Вибери стиль для навчання", "Выбери стиль для обучения", "Choose a style to train")
                : WardenSettings.styleLabel()));
        this.parent = parent;
        this.training = training;
    }

    static WardenTeachScreen chooseStyle(Screen parent) {
        return new WardenTeachScreen(parent, false);
    }

    @Override protected void init() {
        List<Integer> drafts = training ? WardenTeach.draftIds() : List.of();
        List<Integer> ids = new ArrayList<>(drafts);
        // Each style has one draft slot. Offer recovery instead of overwriting that slot.
        for (int id : WardenTeach.styleIds()) if (!drafts.contains(id)) ids.add(id);
        int perPage = Math.clamp((height - 106) / 24, 1, 7);
        int pages = Math.max(1, (ids.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        panelWidth = Math.min(324, width - 16);
        panelHeight = 94 + 24 * Math.min(perPage, ids.size());
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        int next = training ? WardenTeach.nextId() : 0;
        String first = training
                ? text("Створити ", "Создать ", "Create ") + WardenSettings.styleName(next)
                : WardenSettings.styleName(0);
        addRenderableWidget(DashButton.create(Component.literal(first), b -> choose(next, false))
                .bounds(left + 12, top + 34, panelWidth - 24, 20).build());
        int start = page * perPage;
        for (int i = start; i < Math.min(start + perPage, ids.size()); i++) {
            int id = ids.get(i);
            boolean resume = drafts.contains(id);
            String label = WardenSettings.styleName(id);
            if (resume) label += text(" · Продовжити чернетку", " · Продолжить черновик", " · Resume draft");
            else if (training) label += text(" · Доповнити", " · Дополнить", " · Add examples");
            addRenderableWidget(DashButton.create(Component.literal(label), b -> choose(id, resume))
                    .bounds(left + 12, top + 58 + 24 * (i - start), panelWidth - 24, 20).build());
        }
        int y = top + panelHeight - 30;
        if (pages > 1) {
            addRenderableWidget(DashButton.create(Component.literal("←"), b -> {
                page--;
                rebuildWidgets();
            }).bounds(left + 12, y, 30, 20).build()).active = page > 0;
            addRenderableWidget(DashButton.create(Component.literal("→"), b -> {
                page++;
                rebuildWidgets();
            }).bounds(left + panelWidth - 42, y, 30, 20).build()).active = page + 1 < pages;
        }
        int inset = pages > 1 ? 48 : 12;
        addRenderableWidget(DashButton.create(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(left + inset, y, panelWidth - inset * 2, 20).build());
        pageLabel = pages > 1 ? (page + 1) + " / " + pages : "";
    }

    private void choose(int id, boolean resume) {
        if (training) WardenTeach.begin(id, resume);
        else if (WardenSettings.setStyleId(id)) onClose();
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        graphics.fill(0, 0, width, height, 0x99080B14);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tickDelta) {
        renderBackground(graphics, mouseX, mouseY, tickDelta);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 10, 0x70567BC9, 0xF0101522);
        var uiFont = DashTypography.font(font);
        DashUIRenderer.drawString(graphics, uiFont, title, left + 12, top + 13, 0xFFF0F4FF, false);
        if (!pageLabel.isEmpty()) DashUIRenderer.drawString(graphics, uiFont, pageLabel,
                left + panelWidth - 12 - uiFont.width(pageLabel), top + 13, 0xFFB6C0D7, false);
        super.render(graphics, mouseX, mouseY, tickDelta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
