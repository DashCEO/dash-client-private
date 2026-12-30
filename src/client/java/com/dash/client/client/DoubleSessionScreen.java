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
    private final Component fieldLabel = Component.literal(text("Адреса сервера", "Адрес сервера", "Server IP"));

    public DoubleSessionScreen(Screen parent) {
        super(Component.literal("Double Session"));
        this.parent = parent;
    }

    @Override protected void init() {
        span = Math.min(318, width - 32);
        left = (width - span) / 2;
        top = (height - 180) / 2;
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
                button -> save()).bounds(left, top + 156, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal(text("Скасувати", "Отмена", "Cancel")),
                button -> onClose()).bounds(left + half + 6, top + 156, span - half - 6, 20).build());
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
        String status = enabled ? support.label() : text("Стандартний вхід", "Стандартный вход", "Standard login");
        g.drawCenteredString(font, status, width / 2, top + 95, switch (support) {
            case SUPPORTED -> 0xFF8BE4BC;
            case UNSUPPORTED -> 0xFFFF9292;
            case UNKNOWN -> enabled ? 0xFFFFCE83 : 0xFFA6B8CE;
        });
        String info = !enabled
                ? text("Налаштування діє лише для введеної адреси.", "Настройка действует только для указанного адреса.",
                    "This setting applies only to the specified address.")
                : support == DoubleSession.Support.UNKNOWN
                ? text("Очікуємо відповідь під час звичайного входу. Повторний вхід може від’єднати перший пристрій.",
                       "Ожидаем ответ при обычном входе. Повторный вход может отключить первое устройство.",
                       "Waiting for a declaration during a normal login. A second login may disconnect the first device.")
                : text("Остання відповідь сервера. Паралельними сеансами керує сам сервер.",
                       "Последний ответ сервера. Параллельными сеансами управляет сам сервер.",
                       "Last server response. The server controls parallel sessions.");
        int y = top + 111;
        for (var line : font.split(Component.literal(info), span - 4)) {
            g.drawCenteredString(font, line, width / 2, y, 0xFFB9BBD2);
            y += font.lineHeight + 1;
        }
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
}
