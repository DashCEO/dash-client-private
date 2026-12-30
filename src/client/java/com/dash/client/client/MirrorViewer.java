package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;

final class MirrorViewer extends LanViewer {
    MirrorViewer(Screen back) { super(back); }
    @Override boolean recent() { return MirrorSession.hasRecentFrame(this); }
    @Override boolean isScene() { return MirrorSession.viewingScene(); }
    @Override void endView() { MirrorSession.stop(); }
    void disconnected(String code) { reason = MirrorSession.message(code); resetLocal(); }

    @Override boolean beginLocal(KeyEvent event) {
        if (!DashClientClient.dashboardKey(event)) return false;
        settings = true;
        resetLocal();
        minecraft.setScreen(new DashDashboardScreen(this));
        return true;
    }

    @Override boolean localAction(KeyEvent event, boolean pressed) {
        return Zoom.viewKey(minecraft, event, pressed) || Freelook.viewKey(minecraft, event, pressed)
                || pressed && DashClientClient.localShortcut(event);
    }
    @Override boolean localTurn(double x, double y) { return isScene() && Freelook.turn(minecraft, x, y); }
    @Override boolean localScroll(double amount) { return isScene() && Zoom.scroll(minecraft, amount); }
    @Override boolean looking() { return isScene() && Freelook.isActive(minecraft); }
    @Override void releaseLocal() { Zoom.reset(); Freelook.reset(); }

    @Override String waitLabel() {
        if (!MirrorSession.connected()) return text("Підключення…", "Подключение…", "Connecting…");
        return isScene() ? text("ПК 2 підключено · чекаємо на гру", "ПК 2 подключён · ждём игру", "PC 2 paired · waiting for game")
                : text("Чекаємо на гру першого ПК", "Ожидаем игру первого ПК", "Waiting for host gameplay");
    }

    @Override String barLabel(boolean control) {
        String label = control ? text("Керування", "Управление", "Control") : text("Перегляд", "Просмотр", "Viewing");
        return isScene() ? label + "  ·  " + DashClientClient.dashboardKeyLabel() : label;
    }

    @Override boolean drawVideo(GuiGraphics g) { return MirrorSession.draw(this, g, width, height); }
    @Override void drawVideoHud(GuiGraphics g) {
        int cx = width / 2, cy = height / 2;
        g.nextStratum();
        g.fill(cx - 4, cy, cx + 5, cy + 1, 0xEFFFFFFF);
        g.fill(cx, cy - 4, cx + 1, cy + 5, 0xEFFFFFFF);
        g.drawCenteredString(font, "HP " + health + "   ·   " + (slotNumber() + 1) + "/9   ·   " +
                text("Їжа ", "Еда ", "Food ") + food, cx, height - 15, 0xFFFFFFFF);
    }
}
