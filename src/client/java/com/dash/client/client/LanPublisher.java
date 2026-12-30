package com.dash.client.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/** Both hosts publish exactly the same bounded view. The actual server connection stays on the host. */
final class LanPublisher {
    private ClientLevel level;
    private LanTerrain terrain;
    private boolean shareHud;
    private int hudTicks;

    boolean changeLevel(Minecraft mc) {
        if (level == mc.level) return false;
        level = mc.level;
        terrain = new LanTerrain();
        hudTicks = 0;
        return true;
    }

    void publish(Minecraft mc, MirrorLink link, MirrorControls controls, long now, boolean visible) {
        controls.advance(now);
        for (byte[] input; (input = link.pollInput()) != null;) {
            if (LanHud.requested(input)) shareHud = true;
            else controls.apply(mc, input, now);
        }
        if (!link.send(LanPose.capture(mc, controls.serial(), visible))) {
            controls.grant(false, now);
            return;
        }
        if (!visible) {
            hudTicks = 0;
            return;
        }
        // A 1.0.62 viewer doesn't request or understand extended HUD frames.
        if (shareHud && hudTicks-- <= 0 && link.send(LanHud.capture(mc))) hudTicks = 1;
        terrain.send(mc, link::send);
    }

    static boolean localInput(Minecraft mc) {
        var o = mc.options;
        for (var key : o.keyHotbarSlots) if (key.isDown()) return true;
        return o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown()
                || o.keyJump.isDown() || o.keyShift.isDown() || o.keySprint.isDown()
                || o.keyUse.isDown() || o.keyAttack.isDown();
    }
}
