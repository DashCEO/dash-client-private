package com.dash.client.client;

import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/** PC 2 can also view a game hosted by PC 1. No Dash initializer or second server login. */
final class LanCompanionViewer extends LanViewer {
    private final MirrorLink link;
    private final LanScene scene;
    private boolean ended;

    static void join(Minecraft mc, String invitation, Screen back) throws IOException {
        if (mc.level != null || mc.getConnection() != null || mc.player != null
                || LanCompanion.active() || mc.screen instanceof LanCompanionViewer) throw new IOException("BUSY");
        MirrorLink link = MirrorLink.joinScene(invitation);
        try {
            mc.setScreen(new LanCompanionViewer(back, link));
        } catch (RuntimeException failure) {
            link.close();
            throw new IOException("SCENE", failure);
        }
    }

    private LanCompanionViewer(Screen back, MirrorLink link) {
        super(back);
        this.link = link;
        this.scene = new LanScene();
    }

    @Override public void tick() {
        if (ended) return;
        try {
            if (link.failure() != null) { endView(); return; }
            if (link.connected()) scene.update(link, this);
        } catch (IOException | RuntimeException failure) {
            com.mojang.logging.LogUtils.getLogger().warn("LAN display stopped", failure);
            endView();
        }
    }

    @Override boolean recent() { return !ended && scene.fresh(); }
    @Override boolean isScene() { return true; }
    @Override void endView() {
        if (ended) return;
        ended = true;
        reason = LanCompanion.label("viewer_failed").getString();
        reset();
        link.close();
        scene.close();
    }
    @Override String waitLabel() {
        return LanCompanion.label(link.connected() ? "viewer_waiting" : "viewer_pairing").getString();
    }
    @Override String barLabel(boolean control) {
        return LanCompanion.label(control ? "viewer_control" : "viewer_watch").getString();
    }
}
