package com.dash.client.client;

import static com.dash.client.client.LanCompanion.label;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Pair explicitly, then use the unmodified Multiplayer menu to join the chosen server. */
final class LanPairScreen extends Screen {
    private final Screen parent;
    private final List<Inet4Address> addresses = new ArrayList<>();
    private int index, left, top, span;
    private String draft;
    private EditBox server;
    private Button network, action, copy, view;
    private Component message;

    LanPairScreen(Screen parent, String address) {
        super(Component.literal("LAN Companion  ·  PC 2"));
        this.parent = parent;
        draft = address;
        try {
            List<Inet4Address> other = new ArrayList<>();
            for (var nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp()) continue;
                String name = String.valueOf(nic.getDisplayName()).toLowerCase(Locale.ROOT);
                boolean tunnel = nic.isPointToPoint() || nic.isVirtual() || name.contains("virtual")
                        || name.contains("vpn") || name.contains("hyper-v") || name.contains("tunnel");
                for (var a : Collections.list(nic.getInetAddresses()))
                    if (a instanceof Inet4Address local && local.isSiteLocalAddress())
                        (tunnel ? other : addresses).add(local);
            }
            addresses.addAll(other);
            addresses.add((Inet4Address)InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        } catch (IOException | SecurityException inaccessible) {
            message = label("network");
        }
    }

    @Override protected void init() {
        span = Math.min(width - 24, 344);
        left = (width - span) / 2;
        top = Math.max(4, (height - 212) / 2);
        server = new EditBox(font, left, top + 30, span, 20, label("server"));
        server.setMaxLength(261);
        server.setHint(Component.literal("example.org:25565"));
        server.setValue(draft);
        server.setResponder(next -> {
            draft = next;
            message = null;
        });
        addRenderableWidget(server);
        if (!LanCompanion.active()) setInitialFocus(server);
        network = addRenderableWidget(Button.builder(Component.empty(), b -> {
            if (!addresses.isEmpty()) index = (index + 1) % addresses.size();
            refresh();
        }).bounds(left, top + 55, span, 20).build());
        action = addRenderableWidget(Button.builder(Component.empty(), b -> {
            message = null;
            if (LanCompanion.active()) LanCompanion.stop();
            else if (index < addresses.size()) {
                try {
                    if (draft.isBlank()) throw new IllegalArgumentException();
                    LanCompanion.start(minecraft, addresses.get(index), draft.strip());
                } catch (IllegalArgumentException invalid) {
                    message = label("invalid");
                    setFocused(server);
                } catch (IOException | SecurityException unavailable) {
                    message = label("network");
                }
            }
            refresh();
        }).bounds(left, top + 80, span, 20).build());
        int backWidth = Math.min((span - 6) / 2, font.width(label("back")) + 20);
        int primaryWidth = span - backWidth - 6;
        view = addRenderableWidget(Button.builder(label("viewer_open"), b -> {
            if (!LanCompanion.active()) minecraft.setScreen(new LanCompanionJoinScreen(this));
        }).bounds(left, top + 190, primaryWidth, 20).build());
        copy = addRenderableWidget(Button.builder(label("copy"), b -> {
            String code = LanCompanion.invitation();
            if (code != null) minecraft.keyboardHandler.setClipboard(code);
        }).bounds(left, top + 190, primaryWidth, 20).build());
        addRenderableWidget(Button.builder(label("back"), b -> onClose())
                .bounds(left + primaryWidth + 6, top + 190, backWidth, 20).build());
        refresh();
    }

    @Override public void tick() { refresh(); }
    @Override public void onClose() { minecraft.setScreen(parent); }

    private void refresh() {
        boolean active = LanCompanion.active();
        server.setEditable(!active);
        network.active = !active && addresses.size() > 1;
        var address = addresses.isEmpty() ? null : addresses.get(index);
        if (active) network.setMessage(label(LanCompanion.paired() ? "ready" : "waiting"));
        else if (address == null) network.setMessage(label("network"));
        else network.setMessage(Component.literal((address.isLoopbackAddress() ? "Local" : "LAN")
                + "  ·  " + address.getHostAddress() + "   ›"));
        action.setMessage(label(active ? "stop" : "start"));
        action.active = active || address != null;
        view.visible = view.active = !active;
        copy.visible = active;
        copy.active = LanCompanion.invitation() != null;
    }

    @Override public void render(GuiGraphics gui, int x, int y, float partial) {
        super.render(gui, x, y, partial);
        gui.drawCenteredString(font, title, width / 2, top, 0xFFFFFFFF);
        gui.fill(left, top + 13, left + span, top + 14, 0xFF82CFAB);
        gui.drawString(font, label("server"), left, top + 18, 0xFFE7EDF6);
        String code = LanCompanion.invitation();
        String key = LanCompanion.paired() ? "join" : LanCompanion.active() ? "invite" : "help";
        int at = top + 108;
        for (var line : font.split(label(key), span - 8)) {
            gui.drawCenteredString(font, line, width / 2, at, 0xFFDDE8F4);
            at += font.lineHeight + 1;
        }
        if (code != null) {
            for (var row : font.split(Component.literal(code), span - 8)) {
                gui.drawCenteredString(font, row, width / 2, at + 5, 0xFFFFD58A);
                at += font.lineHeight + 1;
            }
        } else if (!LanCompanion.active()) {
            Component error = message;
            if (error == null && LanCompanion.failure() != null) {
                error = label(switch (LanCompanion.failure()) {
                    case "DENIED" -> "denied";
                    case "EXPIRED" -> "expired";
                    case "SERVER" -> "wrong_server";
                    case "BIND" -> "network";
                    default -> "ended";
                });
            }
            if (error != null) gui.drawCenteredString(font, error, width / 2, top + 173, 0xFFFFA088);
        }
    }
}
