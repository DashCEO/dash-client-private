package com.dash.client.client;

import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;

import static com.dash.client.client.WardenUseSmoke.*;

/** Identical three-chest course for comparing two retail JARs with the same saved style. */
final class WardenPlaybackChecks {
    private int ticks, active, stationary, stops, reversals, lateral, sprint, pitchTicks, direction;
    private boolean moving;
    private float yaw, pitch;
    private double rotation, peak, length;
    private Vec3 previous;
    private BlockPos origin;
    private List<BlockPos> chests;

    boolean tick(Minecraft mc, List<BlockPos> opens) throws Exception {
        if (++ticks > 1100) throw new AssertionError("Course timeout " + WardenModule.detail());
        var p = mc.player;
        if (ticks == 1) {
            check(WardenSettings.current().styleId() > 0, "Need a preselected saved lesson");
            server(mc, () -> {
                var sp = player(mc);
                var level = sp.level();
                origin = sp.blockPosition().above(12);
                for (int x = -5; x <= 21; x++) for (int z = -14; z <= 15; z++) {
                    level.setBlock(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
                    if (x == 12 && z >= 6 && z <= 11)
                        for (int i = 0; i < 3; i++)
                            level.setBlock(origin.offset(x, i, z), Blocks.STONE.defaultBlockState(), 2);
                }
                chests = List.of(origin.offset(7, 0, 10), origin.offset(17, 0, 6), origin.offset(12, 0, -10));
                for (BlockPos pos : chests) {
                    level.setBlock(pos, Blocks.CHEST.defaultBlockState(), 3);
                    ((ChestBlockEntity) level.getBlockEntity(pos)).setItem(0, new ItemStack(Items.DIAMOND));
                }
                sp.teleportTo(level, origin.getX() + .7, origin.getY(), origin.getZ() + .26,
                        Set.of(), 58, 6, false);
            });
        }
        if (ticks < 20) return false;
        if (ticks == 20) {
            check(p.onGround() && p.blockPosition().equals(origin), "Course start");
            check(WardenSettings.setCoordinates(String.join(";", chests.stream().map(BlockPos::toShortString).toList()))
                    && WardenSettings.setMode(0), "Course targets");
            WardenModule.start(mc);
            check(WardenModule.isRunning(), "Course start failed");
            previous = p.position();
            yaw = p.getYRot();
            pitch = p.getXRot();
            return false;
        }
        float dy = Mth.wrapDegrees(p.getYRot() - yaw);
        if (Boolean.getBoolean("dash.playbackTrace")) {
            var waypoint = WardenModule.nextWaypoint();
            System.out.printf(java.util.Locale.ROOT, "TEACH_TRACE %d %s %.3f %.3f %.2f %.2f %.2f %d %d %d %d%n",
                    ticks - 20, WardenModule.navigationStatus(), p.getX() - origin.getX(), p.getZ() - origin.getZ(),
                    p.getYRot(), p.getXRot(), dy, p.input.keyPresses.forward() ? 1 : 0, p.isSprinting() ? 1 : 0,
                    waypoint == null ? -99 : waypoint.getX()-origin.getX(),
                    waypoint == null ? -99 : waypoint.getZ()-origin.getZ());
        }
        double advance = p.position().distanceTo(previous);
        check(Float.isFinite(dy) && Float.isFinite(p.getXRot()) && advance < .65, "Invalid step");
        if (WardenModule.navigationStatus() == WardenNavigator.Status.MOVING) {
            active++;
            if (advance < .035) {
                stationary++;
                if (moving) stops++;
                moving = false;
            } else moving = true;
            if (p.input.keyPresses.left() || p.input.keyPresses.right()) lateral++;
            if (p.isSprinting()) sprint++;
            if (Math.abs(p.getXRot() - pitch) > .05) pitchTicks++;
        } else moving = false;
        if (Math.abs(dy) > 1) {
            if (direction * dy < 0) reversals++;
            direction = dy < 0 ? -1 : 1;
        }
        length += advance;
        rotation += Math.abs(dy);
        peak = Math.max(peak, Math.abs(dy));
        previous = p.position();
        yaw = p.getYRot();
        pitch = p.getXRot();
        if (WardenModule.isRunning() && WardenModule.lootedCount() < 3) return false;
        System.out.printf(java.util.Locale.ROOT,
                "COURSE Teach%d collected=%d opened=%d ticks=%d movingPhase=%d slowTicks=%d stops=%d yaw=%.1f reversals=%d peak=%.1f pitchTicks=%d sprint=%d side=%d blocks=%.2f%n",
                WardenSettings.current().styleId(), WardenModule.lootedCount(), opens.size(), ticks-20,
                active, stationary, stops, rotation, reversals, peak, pitchTicks, sprint, lateral, length);
        check(WardenModule.lootedCount() == 3 && opens.size() == 3 && opens.containsAll(chests),
                "Expected three unique opens and collections " + WardenModule.detail());
        check(p.getInventory().countItem(Items.DIAMOND) == 3, "Did not keep the loot");
        if (Boolean.getBoolean("dash.playbackVerify")) {
            check(pitchTicks > 0, "Pitch changed only after stopping");
            check(peak < 23 && length < 53 && stationary < 110, "Unstable steering or stalls");
        }
        WardenModule.stop(mc);
        check(!mc.options.keyUp.isDown() && !mc.options.keyLeft.isDown() && !mc.options.keyRight.isDown()
                && !mc.options.keyJump.isDown() && !mc.options.keySprint.isDown(), "Unreleased keys");
        return true;
    }
}
