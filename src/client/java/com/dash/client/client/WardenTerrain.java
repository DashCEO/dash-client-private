package com.dash.client.client;

import com.dash.client.client.WardenStyle.Scene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

/** Samples loaded blocks beside the player and the next support in the travel direction. */
final class WardenTerrain {
    private WardenTerrain() {}

    static Scene passage(LocalPlayer player, double dx, double dz) {
        boolean alongX = Math.abs(dx) > Math.abs(dz);
        double x = alongX ? 0 : .64, z = alongX ? .64 : 0;
        AABB bounds = player.getBoundingBox();
        var level = player.level();
        if (!level.hasChunkAt(BlockPos.containing(player.getX() + x, player.getY(), player.getZ() + z))
                || !level.hasChunkAt(BlockPos.containing(player.getX() - x, player.getY(), player.getZ() - z))) return null;
        // Ignore low curbs, and entities (a passing player is not a wall).
        AABB body = new AABB(bounds.minX, bounds.minY + player.maxUpStep() + .01, bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ);
        return level.getBlockCollisions(player, body.move(x, 0, z)).iterator().hasNext()
                && level.getBlockCollisions(player, body.move(-x, 0, -z)).iterator().hasNext()
                ? Scene.PASSAGE : Scene.OPEN;
    }

    record Ground(Scene scene, double ledgeDistance) {}

    static Ground ahead(Minecraft client, double x, double y, double z, double dx, double dz) {
        LocalPlayer player = client.player;
        Scene scene = passage(player, dx, dz);
        if (scene == null) return null;
        boolean alongX = Math.abs(dx) > Math.abs(dz);
        int nextX = Mth.floor(x) + (alongX ? (dx < 0 ? -1 : 1) : 0);
        int nextZ = Mth.floor(z) + (alongX ? 0 : (dz < 0 ? -1 : 1));
        BlockPos foot = new BlockPos(nextX, Mth.floor(y + .5), nextZ);
        if (!client.level.hasChunkAt(foot)) return null;
        double height = WardenNavigator.standingY(client, foot);
        if (!Double.isFinite(height)) height = WardenNavigator.standingY(client, foot.above());
        if (!Double.isFinite(height)) height = WardenNavigator.standingY(client, foot.below());
        if (!Double.isFinite(height)) return null;
        double rise = height - y;
        double ledge = rise > player.maxUpStep() && rise <= 1.01
                ? Math.hypot(nextX + .5 - x, nextZ + .5 - z) : 0;
        return new Ground(Math.abs(rise) > .05 ? Scene.STAIRS : scene, ledge);
    }
}
