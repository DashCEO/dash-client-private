package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.io.IOException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class MirrorJoinScreen extends Screen {
    private final Screen parent;
    private EditBox code;
    private int top, w;
    private String error;

    MirrorJoinScreen(Screen parent) {
        super(Component.literal("Double Session · LAN"));
        this.parent = parent;
    }

    @Override protected void init() {
        top = (height - 154) / 2;
        w = Math.min(326, width - 24);
        int left = (width - w) / 2;
        var hint = Component.literal(text("Встав одноразовий код", "Вставь одноразовый код", "Paste the single-use code"));
        code = new EditBox(font, left, top + 66, w, 20, hint);
        code.setMaxLength(100);
        code.addFormatter((part, offset) -> net.minecraft.util.FormattedCharSequence.forward(
                "*".repeat(part.length()), net.minecraft.network.chat.Style.EMPTY));
        code.setHint(hint);
        code.setResponder(value -> error = null);
        addRenderableWidget(code);
        setInitialFocus(code);
        addRenderableWidget(Button.builder(Component.literal(text("Підключитися", "Подключиться", "Connect")), b -> {
            try {
                String value = code.getValue().strip();
                code.setValue("");
                MirrorSession.join(minecraft, value, new MirrorViewer(this));
            } catch (IOException | SecurityException invalid) { error = MirrorSession.message("INVITE"); }
        }).bounds(left, top + 127, w / 2 - 3, 20).build());
        addRenderableWidget(Button.builder(Component.literal(text("Назад", "Назад", "Back")), b -> onClose())
                .bounds(left + w / 2 + 3, top + 127, w / 2 - 3, 20).build());
    }

    @Override public void render(GuiGraphics g, int x, int y, float dt) {
        super.render(g, x, y, dt);
        g.drawCenteredString(font, title, width / 2, top, 0xFFFFFFFF);
        String info = text("3D · Створи код у LAN Companion на ПК 2. Після з’єднання зайди на сервер тільки з ПК 2. Для відео підійде код /dashmirror.",
                "3D · Создай код в LAN Companion на ПК 2. После подключения зайди на сервер только с ПК 2. Для видео используй код /dashmirror.",
                "3D · Get the code from LAN Companion on PC 2, then join the server only from PC 2. Video accepts /dashmirror codes.");
        int lineY = top + 23;
        for (var line : font.split(Component.literal(info), w - 4)) {
            g.drawCenteredString(font, line, width / 2, lineY, 0xFFDADEFA);
            lineY += font.lineHeight + 1;
        }
        g.drawCenteredString(font, error != null ? error : text("Лише довірена локальна мережа", "Только доверенная локальная сеть",
                "Trusted local networks only"), width / 2, top + 97, error == null ? 0xFFBED0EA : 0xFFFFA88B);
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
}
