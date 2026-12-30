package com.dash.client.client;

import static com.dash.client.client.LanCompanion.label;

import java.io.IOException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/** PC 2 views a game already hosted by PC 1. No server address or second login is needed. */
final class LanCompanionJoinScreen extends Screen {
    private final Screen parent;
    private EditBox code;
    private Button connect;
    private int left, top, span, fieldY;
    private Component error;

    LanCompanionJoinScreen(Screen parent) {
        super(label("viewer_open"));
        this.parent = parent;
    }

    @Override protected void init() {
        span = Math.min(width - 24, 344);
        left = (width - span) / 2;
        int textHeight = font.split(label("viewer_help"), span - 8).size() * (font.lineHeight + 1);
        top = Math.max(4, (height - textHeight - 128) / 2);
        fieldY = top + textHeight + 46;
        String draft = code == null ? "" : code.getValue();
        code = new EditBox(font, left, fieldY, span, 20, label("viewer_code")) {
            @Override protected MutableComponent createNarrationMessage() {
                return getMessage().copy();
            }
        };
        code.setMaxLength(100);
        code.setHint(Component.literal("lan2:…"));
        code.addFormatter((text, offset) -> FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY));
        code.setValue(draft);
        addRenderableWidget(code);
        setInitialFocus(code);
        int half = (span - 6) / 2;
        connect = addRenderableWidget(Button.builder(label("viewer_connect"), b -> join())
                .bounds(left, fieldY + 56, half, 20).build());
        addRenderableWidget(Button.builder(label("viewer_back"), b -> onClose())
                .bounds(left + half + 6, fieldY + 56, span - half - 6, 20).build());
        code.setResponder(value -> {
            error = null;
            connect.active = !value.isBlank() && !LanCompanion.active();
        });
        connect.active = !draft.isBlank() && !LanCompanion.active();
    }

    private void join() {
        if (!connect.active || LanCompanion.active()) return;
        String invitation = code.getValue().strip();
        code.setValue("");
        try {
            if (!invitation.startsWith("lan2:")) throw new IOException("INVITE");
            LanCompanionViewer.join(minecraft, invitation, this);
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            error = label("viewer_invalid");
            setFocused(code);
        }
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (code.isFocused() && (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)) {
            join();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override public void removed() { code.setValue(""); }
    @Override public void onClose() { minecraft.setScreen(parent); }

    @Override public void render(GuiGraphics gui, int x, int y, float partial) {
        super.render(gui, x, y, partial);
        gui.drawCenteredString(font, title, width / 2, top, 0xFFFFFFFF);
        gui.fill(left, top + 13, left + span, top + 14, 0xFF82CFAB);
        int at = top + 22;
        for (var line : font.split(label("viewer_help"), span - 8)) {
            gui.drawCenteredString(font, line, width / 2, at, 0xFFDDE8F4);
            at += font.lineHeight + 1;
        }
        gui.drawString(font, label("viewer_code"), left, fieldY - 12, 0xFFE7EDF6);
        at = fieldY + 28;
        for (var line : font.split(error == null ? label("viewer_private") : error, span - 8)) {
            gui.drawCenteredString(font, line, width / 2, at, error == null ? 0xFF95E7BC : 0xFFFFA088);
            at += font.lineHeight + 1;
        }
    }
}
