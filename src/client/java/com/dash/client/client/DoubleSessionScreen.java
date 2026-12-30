package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.io.IOException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class DoubleSessionScreen extends Screen {
    private final Screen parent;
    private String draft = DoubleSession.selection().address();
    private boolean enabled = DoubleSession.selection().enabled();
    private int left, top, span;
    private EditBox server;
    private String error;
    private final Component fieldLabel = Component.literal(text("Вхід із ПК 1 · адреса сервера", "Вход с ПК 1 · адрес сервера", "PC 1 login · server address"));

    public DoubleSessionScreen(Screen parent) {
        super(Component.literal("Double Session"));
        this.parent = parent;
    }

    @Override protected void init() {
        span = Math.min(318, width - 32);
        left = (width - span) / 2;
        top = (height - 204) / 2;
        server = new EditBox(font, left, top + 38, span, 20, fieldLabel);
        server.setMaxLength(261);
        server.setHint(Component.literal("example.org:25565"));
        server.setValue(draft);
        server.setResponder(value -> {
            draft = value;
            error = null;
        });
        addRenderableWidget(server);
        setInitialFocus(server);
        addRenderableWidget(Button.builder(toggleLabel(), button -> {
            enabled = !enabled;
            error = null;
            button.setMessage(toggleLabel());
        }).bounds(left, top + 65, span, 20).build());
        int half = (span - 6) / 2;
        addRenderableWidget(Button.builder(Component.literal(text("Зберегти", "Сохранить", "Save")),
                button -> save()).bounds(left, top + 181, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal(text("Скасувати", "Отмена", "Cancel")),
                button -> onClose()).bounds(left + half + 6, top + 181, span - half - 6, 20).build());
        addRenderableWidget(Button.builder(Component.literal(text("Вхід із ПК 2 · ввести код",
                "Вход с ПК 2 · ввести код", "PC 2 login · enter code")),
                button -> minecraft.setScreen(new MirrorJoinScreen(this))).bounds(left, top + 154, span, 20).build());
    }

    private Component toggleLabel() {
        return Component.literal("Double Session  ·  " + (enabled ? text("Увімкнено", "Включено", "Enabled")
                : text("Вимкнено", "Выключено", "Disabled")));
    }

    private void save() {
        try {
            DoubleSession.save(new DoubleSession.Selection(draft, enabled));
            onClose();
        } catch (IllegalArgumentException invalid) {
            error = text("Перевір адресу та порт (1–65535).", "Проверь адрес и порт (1–65535).",
                    "Check the server address and port (1–65535).");
            setFocused(server);
        } catch (IOException | SecurityException failure) {
            error = text("Не вдалося зберегти налаштування.", "Не удалось сохранить настройки.",
                    "Could not save settings.");
        }
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        g.drawCenteredString(font, title, width / 2, top, 0xFFFFFFFF);
        g.fill(left, top + 15, left + span, top + 16, DashAppearance.menuAccent() | 0xFF000000);
        g.drawString(font, fieldLabel, left, top + 26, 0xFFD7C9EB);
        if (error != null) {
            g.drawCenteredString(font, error, width / 2, top + 96, 0xFFFF9292);
            return;
        }
        var support = enabled ? DoubleSession.status(draft, System.nanoTime()) : DoubleSession.Support.UNKNOWN;
        String status = enabled ? (support == DoubleSession.Support.UNKNOWN ? text("Один вхід · показ через LAN", "Один вход · показ через LAN", "One login · LAN sharing") : support.label()) : text("Стандартний вхід", "Стандартный вход", "Standard login");
        g.drawCenteredString(font, status, width / 2, top + 95, switch (support) {
            case SUPPORTED -> 0xFF8BE4BC;
            case UNSUPPORTED -> 0xFFFF9292;
            case UNKNOWN -> enabled ? 0xFFFFCE83 : 0xFFA6B8CE;
        });
        String info = text("Усі модулі · увімкни й збережи адресу, зайди з ПК 1 та введи /dashmirror. Для локальних ефектів на ПК 1 введи код з ПК 2.",
                "Все модули · включи и сохрани адрес, войди с ПК 1 и введи /dashmirror. Для локальных эффектов на ПК 1 введи код с ПК 2.",
                "All modules · enable and save, join on PC 1 and use /dashmirror. For local effects on PC 1, enter the code from PC 2.");
        int y = top + 111;
        for (var line : font.split(Component.literal(info), span - 4)) {
            g.drawCenteredString(font, line, width / 2, y, 0xFFB9BBD2);
            y += font.lineHeight + 1;
        }
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
}
