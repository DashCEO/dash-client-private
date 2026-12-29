package com.dash.client.client;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/** The actual rendered viewport, independent of the wider renderer culling and search angles. */
public final class RwView {
    private static final Matrix4f clip = new Matrix4f();
    private static final FrustumIntersection frustum = new FrustumIntersection();
    private static Vec3 origin;
    private static int frameTick, playerId, levelId;

    private RwView() {}

    public static void capture(ClientLevel level, Camera camera, Matrix4f view, Matrix4f projection) {
        origin = null;
        if (!TriggerBot.usesRw()) return;
        Minecraft client = Minecraft.getInstance();
        if (level == null || !camera.isInitialized() || client.isPaused() || client.screen != null
                || client.getOverlay() != null || Freelook.isActive(client) || client.options.getCameraType().isMirrored()
                || !(camera.entity() instanceof LocalPlayer player) || player.level() != level
                || player != client.player || !clip.set(projection).mul(view).isFinite()) return;
        frustum.set(clip);
        origin = camera.position();
        frameTick = player.tickCount;
        playerId = player.getId();
        levelId = System.identityHashCode(level);
    }

    static boolean inFrame(LocalPlayer player, AABB box) {
        if (origin == null || player.getId() != playerId || System.identityHashCode(player.level()) != levelId
                || player.tickCount < frameTick || player.tickCount - frameTick > 2) return false;
        return frustum.testAab((float)(box.minX - origin.x), (float)(box.minY - origin.y), (float)(box.minZ - origin.z),
                (float)(box.maxX - origin.x), (float)(box.maxY - origin.y), (float)(box.maxZ - origin.z));
    }
}
