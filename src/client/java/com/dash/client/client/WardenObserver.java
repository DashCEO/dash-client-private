package com.dash.client.client;

import com.dash.client.client.WardenStyle.Scene;
import com.dash.client.client.core.DashRotationController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.BlockHitResult;

/** Client thread only. The observer never presses a key or performs a container action. */
final class WardenObserver {
    private final LocalPlayer owner;
    private final WardenLesson lesson;
    private int lastTick;
    private double x, y, z;
    private float yaw, pitch;
    private boolean primed, onGround;
    private Scene ground = Scene.OPEN;
    private BlockPos pending;
    private int clickedAt;
    private float clickYaw, clickPitch;

    WardenObserver(LocalPlayer owner, WardenStyle style) {
        this.owner = owner;
        this.lesson = new WardenLesson(style);
    }

    void reset() {
        pending = null;
        primed = false;
        lesson.clear();
    }

    private boolean manual(Minecraft client) {
        return client.player == owner && client.level == owner.level() && client.isWindowActive()
                && !client.isPaused() && client.getOverlay() == null && client.getCameraEntity() == owner
                && owner.isAlive() && !owner.isPassenger() && !owner.isSpectator() && !owner.getAbilities().flying
                && !owner.isFallFlying() && !owner.isInWater() && !owner.isInLava() && !owner.onClimbable()
                && owner.hurtTime == 0 && !Freelook.isActive(client) && !WardenModule.isRunning()
                && !DashClientClient.wardenInputAssisted()
                && !DashRotationController.owns(DashRotationController.Owner.KILL_AURA)
                && !DashRotationController.owns(DashRotationController.Owner.TRIGGER_BOT);
    }

    void clicked(Minecraft client, BlockHitResult hit) {
        if (!primed || client.screen != null || !manual(client)) return;
        BlockPos pos = hit.getBlockPos();
        if (!client.level.hasChunkAt(pos) || !(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)
                || ChestBlock.isChestBlockedAt(client.level, pos)
                || !owner.isWithinBlockInteractionRange(pos, 0)
                || owner.getEyePosition().distanceTo(hit.getLocation()) > owner.blockInteractionRange() + .01) {
            reset();
            return;
        }
        if (pending != null && !pending.equals(pos)) {
            reset();
            return;
        }
        if (pending != null) return;
        pending = pos.immutable();
        clickYaw = Math.abs(Mth.wrapDegrees(owner.getYRot() - yaw));
        clickPitch = Math.abs(owner.getXRot() - pitch);
        clickedAt = owner.tickCount;
    }

    void opened(Minecraft client, int containerId) {
        if (pending == null) return;
        if (manual(client) && owner.tickCount - clickedAt <= 40
                && owner.containerMenu instanceof ChestMenu menu && menu.containerId == containerId
                && (menu.getRowCount() == 3 || menu.getRowCount() == 6)
                && client.screen instanceof ContainerScreen screen && screen.getMenu() == menu
                && client.level.hasChunkAt(pending) && client.level.getBlockState(pending).getBlock() instanceof ChestBlock
                && owner.isWithinBlockInteractionRange(pending, 0)) lesson.confirmChest(clickYaw, clickPitch);
        reset();
    }

    void tick(Minecraft client) {
        if (!manual(client) || client.screen != null || owner.containerMenu != owner.inventoryMenu) {
            reset();
            return;
        }
        if (pending != null) {
            // Freeze the pre-click window. A delayed menu must not add extra braking.
            if (owner.tickCount - clickedAt > 40 || owner.position().distanceToSqr(x, y, z) > 1) reset();
            return;
        }
        if (primed && lastTick == owner.tickCount) return;
        double dx = owner.getX() - x, dz = owner.getZ() - z;
        double speed = Math.hypot(dx, dz);
        float turn = Mth.wrapDegrees(owner.getYRot() - yaw);
        float tilt = owner.getXRot() - pitch;
        if (primed && lastTick + 1 == owner.tickCount && speed < .8 && Math.abs(owner.getY() - y) < .85
                && Float.isFinite(turn) && Float.isFinite(tilt)) {
            var keys = owner.input.keyPresses;
            int forward = Boolean.compare(keys.forward(), keys.backward());
            int left = Boolean.compare(keys.left(), keys.right());
            boolean walking = forward != 0 || left != 0;
            boolean takeoff = onGround && !owner.onGround() && keys.jump() && owner.getY() - y > .15;
            if (walking && (speed < .01 || takeoff)) {
                double angle = Math.toRadians(owner.getYRot());
                dx = -Math.sin(angle) * forward + Math.cos(angle) * left;
                dz = Math.cos(angle) * forward + Math.sin(angle) * left;
            }
            if (!walking && speed < .01) {
                double angle = Math.toRadians(owner.getYRot());
                dx = -Math.sin(angle);
                dz = Math.cos(angle);
            }
            if (onGround && walking) {
                var terrain = WardenTerrain.ahead(client, x, y, z, dx, dz);
                ground = terrain == null ? null : terrain.scene();
                if (takeoff && terrain != null) lesson.jump(terrain.ledgeDistance());
            } else if (owner.onGround() && (speed < .01 || !onGround)) {
                ground = WardenTerrain.passage(owner, dx, dz);
            }
            if (!owner.horizontalCollision || takeoff)
                lesson.record(ground, walking, owner.onGround(), speed, turn, tilt);
            else lesson.clear();
        } else lesson.clear();
        x = owner.getX();
        y = owner.getY();
        z = owner.getZ();
        yaw = owner.getYRot();
        pitch = owner.getXRot();
        onGround = owner.onGround();
        lastTick = owner.tickCount;
        primed = true;
    }
}
