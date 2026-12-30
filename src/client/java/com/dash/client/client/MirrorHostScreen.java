package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class MirrorHostScreen extends Screen {
    private final List<Inet4Address> addresses = new ArrayList<>();
    private int index, left, top, w;
    private Button network, mode, action, copy;
    private boolean scene = !MirrorSession.hosting() || MirrorSession.sendingScene();
    private String error;

    MirrorHostScreen() {
        super(Component.literal("Double Session · LAN"));
        try {
            List<Inet4Address> virtual = new ArrayList<>();
            for (var nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp()) continue;
                // Prefer physical Wi-Fi / Ethernet, leaving VM and VPN adapters selectable.
                String name = String.valueOf(nic.getDisplayName()).toLowerCase(java.util.Locale.ROOT);
                boolean tunnel = nic.isVirtual() || nic.isPointToPoint() || name.contains("virtual")
                        || name.contains("hyper-v") || name.contains("vpn") || name.contains("tunnel");
                for (var a : Collections.list(nic.getInetAddresses()))
                    if (a instanceof Inet4Address v4 && v4.isSiteLocalAddress())
                        (tunnel ? virtual : addresses).add(v4);
            }
            addresses.addAll(virtual);
            addresses.add((Inet4Address)java.net.InetAddress.getByAddress(new byte[] {127,0,0,1}));
        } catch (IOException | SecurityException ignored) { }
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        w = Math.min(324, width - 24);
        left = (width - w) / 2;
        top = (height - 190) / 2;
        network = addRenderableWidget(Button.builder(Component.empty(), b -> {
            index = (index + 1) % addresses.size();
            refresh();
        }).bounds(left, top + 23, w - 84, 20).build());
        mode = addRenderableWidget(Button.builder(Component.empty(), b -> {
            scene = !scene;
            refresh();
        }).bounds(left + w - 78, top + 23, 78, 20).build());
        action = addRenderableWidget(Button.builder(Component.empty(), b -> {
            error = null;
            if (MirrorSession.hosting()) MirrorSession.stop();
            else if (index < addresses.size()) {
                try {
                    if (scene) MirrorSession.hostScene(minecraft, addresses.get(index));
                    else MirrorSession.host(minecraft, addresses.get(index));
                }
                catch (IOException | SecurityException problem) { error = MirrorSession.message("BIND"); }
            }
            refresh();
        }).bounds(left, top + 49, w, 20).build());
        copy = addRenderableWidget(Button.builder(Component.literal(text("Копіювати код", "Копировать код", "Copy code")), b -> {
            String code = MirrorSession.invitation();
            if (code != null) minecraft.keyboardHandler.setClipboard(code);
        }).bounds(left, top + 168, w / 2 - 3, 20).build());
        addRenderableWidget(Button.builder(Component.literal(text("До гри", "К игре", "Back to game")), b -> onClose())
                .bounds(left + w / 2 + 3, top + 168, w / 2 - 3, 20).build());
        refresh();
    }

    @Override public void tick() { refresh(); }

    private void refresh() {
        boolean active = MirrorSession.hosting();
        mode.active = !active;
        mode.setMessage(Component.literal((scene ? "3D" : text("Відео", "Видео", "Video")) + "   ›"));
        network.active = !active && addresses.size() > 1;
        var a = addresses.isEmpty() ? null : addresses.get(index);
        if (active) network.setMessage(Component.literal(MirrorSession.connected()
                ? text("Другий ПК підключено", "Второй ПК подключён", "PC 2 connected")
                : text("Очікуємо другий ПК", "Ожидаем второй ПК", "Waiting for PC 2")));
        else network.setMessage(Component.literal(a == null ? "LAN —"
                : (a.isLoopbackAddress() ? text("Цей ПК", "Этот ПК", "This PC") : "LAN") + "  ·  " + a.getHostAddress() + "   ›"));
        action.active = active || a != null && MirrorSession.eligible(minecraft);
        action.setMessage(Component.literal(active ? text("Зупинити показ", "Остановить показ", "Stop sharing")
                : scene ? text("Створити 3D-код для ПК 2", "Создать 3D-код для ПК 2", "Create 3D code for PC 2")
                : text("Створити відеокод", "Создать видеокод", "Create video code")));
        copy.active = MirrorSession.invitation() != null;
    }

    @Override public void render(GuiGraphics g, int x, int y, float dt) {
        super.render(g, x, y, dt);
        g.drawCenteredString(font, title, width / 2, top + 3, 0xFFFFFFFF);
        g.fill(left, top + 17, left + w, top + 18, DashAppearance.menuAccent() | 0xFF000000);
        String code = MirrorSession.invitation();
        String info = scene ? text("Введи код у LAN Companion на ПК 2. У грі на ПК 1 натисни F8, щоб передати або повернути керування. F9 зупиняє показ.",
                "Введи код в LAN Companion на ПК 2. В игре на ПК 1 нажми F8, чтобы передать или вернуть управление. F9 завершает показ.",
                "Enter the code in LAN Companion on PC 2. In game on PC 1, press F8 to give or take back control. F9 stops sharing.")
                : text("Інший ПК бачить гру. F8 передає й повертає керування. Меню та чат не транслюються.",
                "Второй ПК видит игру. F8 передаёт и возвращает управление. Меню и чат не транслируются.",
                "PC 2 sees gameplay. F8 grants or reclaims control. Menus and chat are excluded.");
        if (!action.active) info = text("У Multiplayer увімкни Double Session для цієї адреси. Перевір дозвіл сервера.",
                "В Multiplayer включи Double Session для этого адреса. Проверь разрешение сервера.",
                "Enable Double Session for this server in Multiplayer. Check the server permission.");
        int ry = top + 78;
        for (var line : font.split(Component.literal(info), w - 8)) {
            g.drawCenteredString(font, line, width / 2, ry, 0xFFE0E1F7);
            ry += font.lineHeight + 1;
        }
        if (code != null) {
            g.drawCenteredString(font, text("Одноразовий код · 5 хв · тримай у секреті", "Разовый код · 5 мин · храни в тайне",
                    "Private single-use code · 5 min"), width / 2, top + 118, 0xFFFFD898);
            int pos = top + 132;
            while (!code.isEmpty()) {
                String part = font.plainSubstrByWidth(code, w - 8);
                if (part.isEmpty()) break;
                g.drawCenteredString(font, part, width / 2, pos, 0xFFFFFFFF);
                code = code.substring(part.length());
                pos += font.lineHeight + 1;
            }
        } else if (!MirrorSession.hosting() && (error != null || MirrorSession.failure() != null))
            g.drawCenteredString(font, error != null ? error : MirrorSession.message(MirrorSession.failure()),
                    width / 2, top + 135, 0xFFFFA88B);
    }
}
