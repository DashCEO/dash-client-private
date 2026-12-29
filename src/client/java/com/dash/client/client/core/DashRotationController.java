package com.dash.client.client.core;

import com.dash.client.client.SaveMode;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Single owner of rotation writes and mouse sensitivity quantization.
 * RW keeps the manual view separate while the physical player rotation drives the attack ray.
 */
public final class DashRotationController {
    public enum Owner {
        KILL_AURA,
        TRIGGER_BOT
    }

    public enum RotationStyle {
        SPOOKY_TIME("SpookyTime"),
        FUN_TIME("FunTime"),
        ARENA_SPOOKY("ArenaSpooky"),
        FAST("Fast"),
        LEGIT("Legit"),
        SNAP("Snap"),
        RW("RW");

        public static final List<RotationStyle> AURA_STYLES =
                List.of(SPOOKY_TIME, FUN_TIME, ARENA_SPOOKY, FAST, LEGIT, SNAP);
        public final String display;

        RotationStyle(String display) {
            this.display = display;
        }
    }

    public enum ReturnMode {
        SMOOTH,
        FAST,
        NONE
    }

    private static boolean active;
    private static Owner activeOwner;
    private static Owner dispatchOwner;
    private static LocalPlayer controlledPlayer;
    private static boolean silentMode = true;
    private static ReturnMode returnMode = ReturnMode.SMOOTH;
    private static float cameraYaw;
    private static float cameraPitch;
    private static float targetYaw;
    private static float targetPitch;
    private static float maxYawStep = 45.0F;
    private static float maxPitchStep = 28.0F;
    private static float returnYawStep = 24.0F;
    private static float returnPitchStep = 20.0F;
    private static long lastRequestTick = -100L;
    private static long tickCounter = 0L;
    private static long holdUntilMs = 0L;

    // SpookyTime state (Ornstein-Uhlenbeck micro-drift + fractional GCD accumulator + multipoint phase)
    private static double ouYaw;
    private static double ouPitch;
    private static float spookyYawVel;
    private static float spookyPitchVel;
    private static float spookyYawRem;
    private static float spookyPitchRem;
    private static int spookyTargetId = Integer.MIN_VALUE;

    // FunTime state (post-attack hold + alternating cooldown sweep + velocity)
    private static float ftYawVel;
    private static float ftPitchVel;
    private static float ftHeldYaw;
    private static float ftHeldPitch;
    private static long ftLastReadyMs;
    private static long ftHoldMs;

    // Fast state (attack impulse + yaw-pitch coupling)
    private static float fastImpulse;
    private static float fastYawVel;
    private static float fastPitchVel;
    private static float fastMaxSpeed = 290.0F;
    private static float fastEasingAngle = 42.0F;
    private static float fastAccel = 12.0F;
    private static float fastCoupling = 0.08F;
    private static long fastLastRandMs;
    private static long fastRandInterval;
    private static long fastStartMs;

    // Legit state
    private static float legitYawVel;
    private static float legitPitchVel;
    private static float legitYawRem;
    private static float legitPitchRem;
    private static long legitLastMs;

    private static RwRotation rw;
    private static LivingEntity rwTarget;
    private static int rwTick = Integer.MIN_VALUE;
    private static float rwLimit;

    private DashRotationController() {
    }

    public static boolean isActive() {
        cleanupIfInactive(Minecraft.getInstance());
        return active && silentMode;
    }

    /** Includes pending non-silent/Legit state, not just a detached visible camera. */
    public static boolean owns(Owner owner) {
        cleanupIfInactive(Minecraft.getInstance());
        return owner != null && activeOwner == owner;
    }

    // Called only at vanilla movement and hand-rendering reads. Combat uses the actual player ray.
    public static boolean manualRwView(Entity entity) {
        return rw != null && active && silentMode && activeOwner == Owner.TRIGGER_BOT && controlledPlayer == entity;
    }

    public static float viewYaw(Entity entity, float vanilla) {
        return manualRwView(entity) ? cameraYaw : vanilla;
    }

    public static float viewPitch(Entity entity, float vanilla) {
        return manualRwView(entity) ? cameraPitch : vanilla;
    }

    public static Vec3 viewForward(Entity entity, Vec3 vanilla) {
        return manualRwView(entity) ? Vec3.directionFromRotation(cameraPitch, cameraYaw) : vanilla;
    }

    /** Called after vanilla has applied and acknowledged a correction, immediately before reset().
     * Resolve relative axes against the mouse view, not the temporary tracking direction.
     * Absolute axes still follow the server. Never reapply the position or velocity. */
    public static void reconcileRwView(Minecraft client, ClientboundPlayerPositionPacket packet) {
        LocalPlayer player = client.player;
        if (player == null || !manualRwView(player) || player.level() != client.level) return;
        var view = PositionMoveRotation.of(player).withRotation(cameraYaw, cameraPitch);
        var resolved = PositionMoveRotation.calculateAbsolute(view, packet.change(), packet.relatives());
        cameraYaw = Float.isFinite(resolved.yRot()) ? resolved.yRot() : player.getYRot();
        cameraPitch = Float.isFinite(resolved.xRot()) ? Mth.clamp(resolved.xRot(), -90F, 90F) : player.getXRot();
    }

    public static float cameraYaw() {
        return cameraYaw;
    }

    public static float cameraPitch() {
        return cameraPitch;
    }

    public static void reset() {
        reset(Minecraft.getInstance());
    }

    /** Restore only the player whose view was captured; never carry rotation across worlds. */
    public static void reset(Minecraft client) {
        if (active && silentMode && controlledPlayer != null && controlledPlayer == client.player
                && controlledPlayer.level() == client.level) {
            controlledPlayer.setYRot(cameraYaw);
            controlledPlayer.yHeadRot = cameraYaw;
            controlledPlayer.setXRot(cameraPitch);
            if (rw != null) {
                controlledPlayer.xRotO = cameraPitch;
                controlledPlayer.yRotO = cameraYaw;
                controlledPlayer.yHeadRotO = cameraYaw;
            }
        }
        active = false;
        activeOwner = null;
        dispatchOwner = null;
        controlledPlayer = null;
        holdUntilMs = 0L;
        lastRequestTick = -100L;
        tickCounter = 0L;
        ouYaw = ouPitch = 0.0;
        spookyYawVel = spookyPitchVel = spookyYawRem = spookyPitchRem = 0.0F;
        spookyTargetId = Integer.MIN_VALUE;
        ftYawVel = ftPitchVel = ftHeldYaw = ftHeldPitch = 0.0F;
        ftLastReadyMs = ftHoldMs = 0L;
        fastImpulse = fastYawVel = fastPitchVel = 0.0F;
        fastStartMs = fastLastRandMs = fastRandInterval = 0L;
        legitYawVel = legitPitchVel = legitYawRem = legitPitchRem = 0.0F;
        legitLastMs = 0L;
        rw = null;
        rwTarget = null;
        rwTick = Integer.MIN_VALUE;
        rwLimit = 0;
    }

    /** An inactive module must not release another module's rotation state. */
    public static void reset(Minecraft client, Owner owner) {
        if (owner != null && activeOwner == owner) reset(client);
    }

    private static void claim(Minecraft client, Owner owner) {
        if (activeOwner != owner) {
            reset(client);
            activeOwner = owner;
        }
        if (controlledPlayer == null) controlledPlayer = client.player;
    }

    public static void cleanupIfInactive(Minecraft client) {
        if (SaveMode.isPaused() || client.player == null || client.level == null
                || (controlledPlayer != null && (controlledPlayer != client.player
                || controlledPlayer.level() != client.level))) {
            reset(client);
        }
    }

    public static boolean applyMouseInput(double yawDelta, double pitchDelta) {
        if (!isActive()) {
            return false;
        }
        if (!Double.isFinite(yawDelta) || !Double.isFinite(pitchDelta)) return true;
        cameraYaw += (float) yawDelta * 0.15F;
        cameraPitch = Mth.clamp(cameraPitch + (float) pitchDelta * 0.15F, -90.0F, 90.0F);
        return true;
    }

    public static void updateTarget(
            Minecraft client, LivingEntity target, RotationStyle style,
            boolean silent, boolean attackReady, float attackRange, int successfulAttacks) {
        updateTarget(client, Owner.KILL_AURA, target, style, silent, attackReady, attackRange, successfulAttacks);
    }

    public static void updateTarget(
            Minecraft client, Owner owner, LivingEntity target, RotationStyle style,
            boolean silent, boolean attackReady, float attackRange, int successfulAttacks) {
        updateTarget(client, owner, target, style, silent, attackReady, attackRange,
                successfulAttacks, CombatAttackFilters.DEFAULTS);
    }

    public static void updateTarget(
            Minecraft client, Owner owner, LivingEntity target, RotationStyle style,
            boolean silent, boolean attackReady, float attackRange, int successfulAttacks, CombatAttackFilters filters) {
        updateTarget(client, owner, target, style, silent, attackReady, attackRange, successfulAttacks, filters, false);
    }

    public static void updateTarget(
            Minecraft client, Owner owner, LivingEntity target, RotationStyle style,
            boolean silent, boolean attackReady, float attackRange, int successfulAttacks, CombatAttackFilters filters,
            boolean airSwing) {
        LocalPlayer player = client.player;
        cleanupIfInactive(client);
        if (owner == null || SaveMode.isPaused() || player == null || client.level == null || target == null
                || target.level() != client.level || style == null || (style == RotationStyle.RW && owner != Owner.TRIGGER_BOT)) {
            reset(client, owner);
            return;
        }
        if (owner == activeOwner && (rw != null) != (style == RotationStyle.RW)) reset(client);
        claim(client, owner);
        dispatchOwner = owner;
        try {
            switch (style) {
                case SPOOKY_TIME -> updateSpookyTime(client, player, target, silent);
                case FUN_TIME -> updateFunTime(client, player, target, silent, attackReady, attackRange, successfulAttacks);
                case ARENA_SPOOKY -> updateArenaSpooky(client, player, target, silent, attackReady, attackRange);
                case FAST -> updateFast(client, player, target, silent, attackReady, attackRange);
                case LEGIT -> updateLegit(client, player, target);
                case SNAP -> updateSnap(client, player, target, silent, attackReady);
                case RW -> updateRw(client, player, target, attackReady, attackRange, filters, airSwing);
            }
        } finally {
            dispatchOwner = null;
        }
    }

    private static void updateRw(Minecraft client, LocalPlayer player, LivingEntity target, boolean ready,
                                 float range, CombatAttackFilters filters, boolean airSwing) {
        if (rwTick == player.tickCount) return;
        var weapon = player.entityAttackRange();
        AABB box = target.getBoundingBox();
        // Only move a planned miss FARTHER out for a wide weapon. An actual hit
        // must still intersect the original box and obey the configured range.
        if (airSwing && weapon.hitboxMargin() > 0) box = box.inflate(weapon.hitboxMargin());
        Vec3 eye = player.getEyePosition(1.0F);
        double reach = Math.min(range, Math.min(player.entityInteractionRange(),
                weapon.effectiveMaxRange(player)));
        long now = System.nanoTime() / 1_000_000L;
        if (!target.isAlive() || target.isRemoved() || filters == null
                || !RwRotation.valid(box, eye, player.getYRot(), player.getXRot(), reach)) {
            reset(client, Owner.TRIGGER_BOT);
            return;
        }
        if (rwTarget != target || rw == null || player.tickCount - rwTick != 1 || rw.stale(now, box, eye)) {
            rw = new RwRotation(ThreadLocalRandom.current().nextLong());
            rwTarget = target;
        }
        rwTick = player.tickCount;
        RwRotation.Visibility visible = (from, to) -> filters.hasClearPath(player, from, to);
        Vec3 interpolation = target.isInterpolating()
                ? target.getInterpolation().position().subtract(target.position()) : Vec3.ZERO;
        RwRotation.Step step = rw.plan(box, eye, player.getYRot(), player.getXRot(), ready, reach, now,
                visible, airSwing, interpolation);
        if (step == null) return;
        rwLimit = step.limit();
        request(client, player.getYRot() + step.yawDelta(), player.getXRot() + step.pitchDelta(),
                rwLimit, rwLimit, 1, 1, true, 0L, ReturnMode.NONE);
        rw.applied(box, eye, player.getYRot(), player.getXRot(), player.getViewVector(1.0F), ready, reach, visible);
    }

    public static boolean rwReady(LocalPlayer player, LivingEntity target) {
        return rwApplied(player, target) && rw.canStrike();
    }

    public static boolean rwAirReady(LocalPlayer player, LivingEntity target) {
        return rwApplied(player, target) && rw.canSwingAtAir();
    }

    public static void rwBlockedMiss(LocalPlayer player, LivingEntity target) {
        if (!rwAirReady(player, target)) return;
        var weapon = player.entityAttackRange();
        AABB airBox = target.getBoundingBox().inflate(Math.max(0, weapon.hitboxMargin()));
        rw.blockedMiss(airBox, player.getEyePosition(1), (eye, point) -> {
            Vec3 direction = point.subtract(eye).normalize();
            Vec3 end = eye.add(direction.scale(player.blockInteractionRange()));
            if (!CombatAttackFilters.DEFAULTS.hasClearPath(player, eye, end)) return false;
            Vec3 offset = direction.scale(Math.max(player.entityInteractionRange(), weapon.effectiveMaxRange(player)));
            return ProjectileUtil.getEntityHitResult(player, eye, eye.add(offset),
                    player.getBoundingBox().expandTowards(offset).inflate(1),
                    EntitySelector.CAN_BE_PICKED, offset.lengthSqr()) == null;
        });
    }

    private static boolean rwApplied(LocalPlayer player, LivingEntity target) {
        return activeOwner == Owner.TRIGGER_BOT && player == controlledPlayer && rw != null && target == rwTarget
                && rw.rotateVector() != null
                && rwTick == player.tickCount && rw.rotateVector().yaw() == player.getYRot()
                && rw.rotateVector().pitch() == player.getXRot();
    }

    public static double rwFocus(LivingEntity target) {
        return rw != null && rwTarget == target ? rw.focusDistance() : 0;
    }

    /** 1. SpookyTime: OU micro-drift, smooth multipoint traversal, zero attack-tick spikes, GCD remainder accumulator. */
    private static void updateSpookyTime(Minecraft client, LocalPlayer player, LivingEntity entity, boolean silent) {
        if (entity.getId() != spookyTargetId) {
            spookyTargetId = entity.getId();
            spookyYawVel = spookyPitchVel = spookyYawRem = spookyPitchRem = 0.0F;
            ouYaw = ouPitch = 0.0;
        }
        Vec3 eye = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox();
        Vec3 center = box.getCenter();
        double horizDist = Math.hypot(center.x - eye.x, center.z - eye.z);

        // Smooth multipoint traversal inside visible hitbox (non-robotic drifting point)
        double t = player.tickCount * 0.09 + entity.getId() * 0.7;
        double yFrac = Mth.clamp(0.55 + Math.sin(t * 0.73) * 0.18 + Math.cos(t * 0.31) * 0.08, 0.22, 0.85);
        double latOffset = Math.sin(t * 0.52) * Math.min(box.getXsize(), box.getZsize()) * 0.18;
        Vec3 forward = new Vec3(center.x - eye.x, 0.0, center.z - eye.z);
        forward = forward.lengthSqr() < 1.0E-8 ? new Vec3(0.0, 0.0, 1.0) : forward.normalize();
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        Vec3 aimPos = new Vec3(
                center.x + right.x * latOffset,
                box.minY + box.getYsize() * yFrac,
                center.z + right.z * latOffset
        );

        // Ornstein-Uhlenbeck non-periodic micro-drift
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double closeDamp = Mth.clamp((horizDist - 0.25) / 0.85, 0.20, 1.0);
        ouYaw = Mth.clamp(ouYaw * 0.74 + (rng.nextDouble() - rng.nextDouble()) * 0.16 * closeDamp, -0.42, 0.42);
        ouPitch = Mth.clamp(ouPitch * 0.78 + (rng.nextDouble() - rng.nextDouble()) * 0.11 * closeDamp, -0.28, 0.28);

        float[] goal = anglesTo(eye, aimPos);
        float yawErr = Mth.wrapDegrees(goal[0] - player.getYRot());
        float pitchErr = goal[1] - player.getXRot();

        // Smooth bell-shaped turn velocity without attack-tick impulses
        float desiredYawVel = Mth.clamp(yawErr * 0.42F, -36.0F, 36.0F);
        float desiredPitchVel = Mth.clamp(pitchErr * 0.34F, -22.0F, 22.0F);
        spookyYawVel += (desiredYawVel - spookyYawVel) * 0.55F;
        spookyPitchVel += (desiredPitchVel - spookyPitchVel) * 0.50F;

        spookyYawRem += spookyYawVel + (float) ouYaw;
        spookyPitchRem += spookyPitchVel + (float) ouPitch;
        float qYaw = quantize(client, spookyYawRem);
        float qPitch = quantize(client, spookyPitchRem);
        spookyYawRem -= qYaw;
        spookyPitchRem -= qPitch;

        float nextYaw = player.getYRot() + qYaw;
        float nextPitch = Mth.clamp(player.getXRot() + qPitch, -89.0F, 89.0F);
        request(client, nextYaw, nextPitch, Math.max(Math.abs(qYaw), 1.0F), Math.max(Math.abs(qPitch), 1.0F),
                22.0F, 18.0F, silent, 120L, ReturnMode.SMOOTH);
    }

    /** 2. FunTime: motion lead, 200-250ms post-attack hold, large alternating cooldown sweep, cubic cooldown snap-back. */
    private static void updateFunTime(
            Minecraft client, LocalPlayer player, LivingEntity entity,
            boolean silent, boolean attackReady, float attackRange, int successfulAttacks) {
        Vec3 pos = player.getEyePosition(1.0F);
        Vec3 motion = new Vec3(entity.getX() - entity.xo, entity.getY() - entity.yo, entity.getZ() - entity.zo);
        Vec3 clampedMotion = motion.lengthSqr() > 0.36 ? motion.normalize().scale(0.6) : motion;
        AABB pred = entity.getBoundingBox().move(clampedMotion).deflate(0.08);

        Vec3 nearest = new Vec3(
                Mth.clamp(pos.x, pred.minX, pred.maxX),
                Mth.clamp(pos.y, pred.minY + 0.15, Math.max(pred.minY + 0.15, pred.minY + (pred.maxY - pred.minY) * 0.7)),
                Mth.clamp(pos.z, pred.minZ, pred.maxZ)
        );
        Vec3 horizCenterOff = new Vec3((pred.minX + pred.maxX) * 0.5 - nearest.x, 0.0, (pred.minZ + pred.maxZ) * 0.5 - nearest.z);
        Vec3 adj = nearest.add(horizCenterOff.scale(Mth.clamp((attackRange - 0.15 - pos.distanceTo(nearest)) / Math.max(0.05, horizCenterOff.length()), 0.0, 0.8)));
        AABB contracted = entity.getBoundingBox().deflate(0.10);
        Vec3 aimPoint = new Vec3(
                Mth.clamp(adj.x, contracted.minX, contracted.maxX),
                Mth.clamp(adj.y, contracted.minY, contracted.maxY),
                Mth.clamp(adj.z, contracted.minZ, contracted.maxZ)
        );
        float[] aim = anglesTo(pos, aimPoint);

        long nowMs = System.currentTimeMillis();
        float goalYaw = aim[0];
        float goalPitch = aim[1];
        if (attackReady) {
            ftLastReadyMs = nowMs;
            ftHoldMs = (long) randFloat(200.0F, 250.0F);
            ftHeldYaw = goalYaw;
            ftHeldPitch = goalPitch;
        } else if (nowMs - ftLastReadyMs < ftHoldMs) {
            goalYaw = ftHeldYaw;
            goalPitch = ftHeldPitch;
        }

        float cdProg = player.getAttackStrengthScale(1.0F);
        float cdRem = 1.0F - cdProg;
        float noiseStrength = attackReady ? 0.0F : cdRem * cdRem;
        float altDir = (successfulAttacks % 2 == 0) ? 1.0F : -1.0F;
        if (!attackReady) {
            goalYaw += (float) Math.ceil(noiseStrength * (randFloat(5.0F, 15.0F) * Mth.cos(player.tickCount * 0.5F) + randFloat(310.0F, 530.0F) * altDir));
            goalPitch += (float) Math.ceil(noiseStrength * (randFloat(5.0F, 10.0F) * Mth.sin(player.tickCount * 0.5F) + randFloat(310.0F, 530.0F) * altDir));
        }

        float curYaw = player.getYRot();
        float curPitch = player.getXRot();
        float yawErr = Mth.wrapDegrees(goalYaw - curYaw);
        float pitchErr = goalPitch - curPitch;
        float angDist = (float) Math.hypot(yawErr, pitchErr);

        double atkSpeed = player.getAttributeValue(Attributes.ATTACK_SPEED);
        float adjCd = atkSpeed > 1.6 ? cdProg * (float) (1.6 / atkSpeed) : cdProg;
        float easedCd = atkSpeed < 2.0
                ? 2.70158F * adjCd * adjCd * adjCd - 1.70158F * adjCd * adjCd
                : (adjCd < 0.5F ? 8.0F * adjCd * adjCd * adjCd * adjCd : 1.0F - 8.0F * (float) Math.pow(adjCd - 1.0F, 4));
        float cdFactor = (1.0F + 29.0F * easedCd) / 50.0F;
        float cdBlend = Mth.clamp(Mth.sin((float) (cdFactor * Math.PI)), 0.15F, 0.90F);

        float effSpeed = angDist * cdBlend;
        float effAccel = 6.0F + 26.0F * cdBlend;
        ftYawVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : yawErr / angDist) - ftYawVel, -effAccel, effAccel);
        ftPitchVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : pitchErr / angDist) - ftPitchVel, -effAccel * 0.72F, effAccel * 0.72F);
        ftYawVel = Mth.clamp(ftYawVel, -Math.abs(yawErr), Math.abs(yawErr));
        ftPitchVel = Mth.clamp(ftPitchVel, -Math.abs(pitchErr), Math.abs(pitchErr));

        float reqYaw = curYaw + ftYawVel + randFloat(-0.08F, 0.08F);
        float reqPitch = Mth.clamp(curPitch + ftPitchVel + randFloat(-0.04F, 0.04F), -90.0F, 90.0F);
        request(client, reqYaw, reqPitch, Math.abs(Mth.wrapDegrees(reqYaw - curYaw)) + 0.5F,
                Math.abs(reqPitch - curPitch) + 0.5F, 23.0F, 23.0F, silent, 100L, ReturnMode.FAST);
    }

    /** 3. ArenaSpooky: 1.5x relative velocity lead, dual-frequency angular weave on cooldown, raycast-verified hit snap. */
    private static void updateArenaSpooky(
            Minecraft client, LocalPlayer player, LivingEntity entity,
            boolean silent, boolean attackReady, float attackRange) {
        float curYaw = player.getYRot();
        float curPitch = player.getXRot();
        Vec3 pos = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox();

        Vec3 relLead = new Vec3(entity.getX() - entity.xo, 0.0, entity.getZ() - entity.zo)
                .subtract(player.getDeltaMovement().x, 0.0, player.getDeltaMovement().z)
                .scale(1.5);
        Vec3 predOffset = new Vec3(box.getCenter().x, box.minY + box.getYsize() * 0.82, box.getCenter().z).add(relLead).subtract(pos);
        boolean nearlyVert = predOffset.x * predOffset.x + predOffset.z * predOffset.z < 0.03;
        double horizDist = Math.max(0.05, Math.hypot(predOffset.x, predOffset.z));
        float distFactor = (float) Mth.clamp(horizDist / 2.0, 0.7, 1.0);

        Vec3 pitchOff = new Vec3(box.getCenter().x, box.minY + box.getYsize() * 0.87, box.getCenter().z).subtract(pos);
        float yawErr = nearlyVert ? 0.0F : Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-predOffset.x, predOffset.z)) - curYaw);
        float pitchErr = (float) (-Math.toDegrees(Math.atan2(pitchOff.y, Math.max(0.7, Math.hypot(pitchOff.x, pitchOff.z))))) - curPitch;

        float angWidth = (float) Math.toDegrees(Math.atan2(box.getXsize() * 0.5, horizDist));
        float cdProg = player.getAttackStrengthScale(0.5F);
        boolean cdReady = attackReady || cdProg >= 0.88F;
        float noiseStr = cdReady ? 0.0F : 0.75F + 0.45F * cdProg;

        double t = System.currentTimeMillis() / 60.0;
        float yawNoise = ((float) (Math.cos(t * 0.7) + Math.sin(t * 1.7) * 0.5) * (angWidth * 1.8F + 7.0F) + randFloat(-4.0F, 4.0F)) * noiseStr;
        float pitchNoise = ((float) (Math.sin(t * 0.55) + Math.cos(t * 1.3) * 0.4) * 6.0F + randFloat(-2.0F, 2.0F)) * noiseStr;

        float yawBlend = Mth.clamp(
                (cdReady ? randFloat(0.85F, 1.0F) : randFloat(0.55F, 0.85F) * (1.0F - cdProg * 0.35F))
                        * (1.0F + Math.min(Math.abs(yawErr), 90.0F) / 300.0F) * distFactor,
                0.1F, 1.0F);
        float maxYaw = randFloat(55.0F, 80.0F) * distFactor;
        float yawStep = Mth.clamp((yawErr + yawNoise) * yawBlend, -maxYaw, maxYaw);
        if (attackReady && !box.contains(pos) && box.clip(pos, pos.add(directionVec(curYaw + yawStep, curPitch).scale(attackRange + 1.0))).isEmpty()) {
            yawStep = yawErr;
        }
        float pitchStep = cdReady
                ? pitchErr * randFloat(0.8F, 0.95F)
                : pitchNoise * 0.35F + pitchErr * (Math.abs(pitchErr) > 18.0F ? 0.30F : 0.15F);

        request(client, curYaw + yawStep, Mth.clamp(curPitch + pitchStep, -89.0F, 89.0F),
                nearlyVert ? 8.0F : 35.0F, 22.0F, 30.0F, 30.0F, silent, 120L, ReturnMode.NONE);
    }

    /** 4. Fast: high-speed velocity-coupled rotation with 4x attack-impulse burst and yaw-pitch coupling. */
    private static void updateFast(
            Minecraft client, LocalPlayer player, LivingEntity entity,
            boolean silent, boolean attackReady, float attackRange) {
        long now = System.currentTimeMillis();
        if (fastStartMs == 0L) fastStartMs = now;
        if (now - fastLastRandMs > fastRandInterval) {
            fastLastRandMs = now;
            fastRandInterval = (long) randFloat(25.0F, 50.0F);
            fastMaxSpeed = randFloat(248.0F, 360.0F);
            fastEasingAngle = randFloat(34.0F, 54.0F);
            fastAccel = randFloat(8.0F, 16.0F);
            fastCoupling = randFloat(0.04F, 0.12F) * (ThreadLocalRandom.current().nextBoolean() ? 1.0F : -1.0F);
        }

        Vec3 pos = player.getEyePosition(1.0F);
        Vec3 aimPt = new Vec3(entity.getX(), entity.getY() + Math.max(0.1, entity.getBbHeight() - 0.1), entity.getZ());
        float[] goal = anglesTo(pos, aimPt);

        boolean impulse = false;
        if (attackReady && player.distanceTo(entity) < attackRange) {
            fastImpulse = randFloat(1.9F, 2.3F);
        }
        if (fastImpulse > randFloat(0.43F, 0.75F)) {
            impulse = true;
            fastImpulse = randFloat(0.13F, 0.25F);
        }

        float yawErr = Mth.wrapDegrees(goal[0] - player.getYRot());
        float pitchErr = goal[1] - player.getXRot();
        float angDist = (float) Math.hypot(yawErr, pitchErr);
        float ramp = Mth.lerp(Mth.clamp((now - fastStartMs) / 160.0F, 0.0F, 1.0F), 0.78F, 1.0F);
        float effSpeed = fastMaxSpeed * Mth.clamp(angDist / fastEasingAngle, 0.0F, 1.0F) * ramp * (impulse ? 1.25F : 1.0F) * 3.6F;
        float effAccel = fastAccel * (impulse ? 4.0F : 1.0F) * 3.0F;

        fastYawVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : yawErr / angDist) * 1.25F - fastYawVel, -effAccel * 1.2F, effAccel * 1.2F);
        fastPitchVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : pitchErr / angDist) + fastYawVel * fastCoupling - fastPitchVel, -effAccel * 0.68F, effAccel * 0.68F);
        fastYawVel = Mth.clamp(fastYawVel, -Math.abs(yawErr), Math.abs(yawErr));
        fastPitchVel = Mth.clamp(fastPitchVel, -Math.abs(pitchErr) - Math.abs(fastYawVel * fastCoupling), Math.abs(pitchErr) + Math.abs(fastYawVel * fastCoupling));

        request(client, goal[0], goal[1], Math.abs(fastYawVel) * 1.2F + 2.0F, Math.abs(fastPitchVel) * 1.2F + 2.0F,
                25.0F, 25.0F, silent, 120L, ReturnMode.NONE);
    }

    /** 5. Legit: gentle real-camera tracking onto contracted hitbox with GCD remainder accumulator. */
    private static void updateLegit(Minecraft client, LocalPlayer player, LivingEntity entity) {
        long now = System.currentTimeMillis();
        float elapsedTicks = Math.max(1.0F, Math.min(legitLastMs == 0L ? 50.0F : (float) (now - legitLastMs), 100.0F)) / 50.0F;
        legitLastMs = now;

        Vec3 pos = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox().deflate(entity.getBbWidth() * 0.25, entity.getBbHeight() * 0.20, entity.getBbWidth() * 0.25);
        Vec3 proj = pos.add(directionVec(player.getYRot(), player.getXRot()).scale(pos.distanceTo(box.getCenter())));
        Vec3 clamped = new Vec3(Mth.clamp(proj.x, box.minX, box.maxX), Mth.clamp(proj.y, box.minY, box.maxY), Mth.clamp(proj.z, box.minZ, box.maxZ));

        float[] goal = anglesTo(pos, clamped);
        float yawErr = Mth.wrapDegrees(goal[0] - player.getYRot());
        float pitchErr = goal[1] - player.getXRot();
        float angleFactor = Mth.clamp((100.0F - (float) Math.hypot(yawErr, pitchErr)) / 25.0F, 0.0F, 1.0F);
        if (angleFactor <= 0.0F) return;

        float desYaw = Mth.clamp(yawErr * 0.15F, -15.0F, 15.0F) * angleFactor;
        float desPitch = Mth.clamp(pitchErr * 0.15F, -5.0F, 5.0F) * angleFactor;
        legitYawVel += (desYaw - legitYawVel) * Mth.clamp(0.4F * elapsedTicks, 0.0F, 1.0F);
        legitPitchVel += (desPitch - legitPitchVel) * Mth.clamp(0.4F * elapsedTicks, 0.0F, 1.0F);

        legitYawRem += Mth.clamp(legitYawVel * elapsedTicks, -Math.abs(yawErr), Math.abs(yawErr));
        legitPitchRem += Mth.clamp(legitPitchVel * elapsedTicks, -Math.abs(pitchErr), Math.abs(pitchErr));
        float qYaw = quantize(client, legitYawRem);
        float qPitch = quantize(client, legitPitchRem);
        legitYawRem -= qYaw;
        legitPitchRem -= qPitch;

        player.setYRot(player.getYRot() + qYaw);
        player.yHeadRot = player.getYRot();
        player.setXRot(Mth.clamp(player.getXRot() + qPitch, -90.0F, 90.0F));
        active = false;
    }

    /** 6. Snap: instant single-tick snap ONLY when attackReady, immediately returns to camera between hits. */
    private static void updateSnap(Minecraft client, LocalPlayer player, LivingEntity entity, boolean silent, boolean attackReady) {
        if (!attackReady) {
            return;
        }
        Vec3 eye = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox();
        Vec3 pt = new Vec3(box.getCenter().x, Mth.clamp(eye.y, box.minY + 0.15, box.maxY - 0.15), box.getCenter().z);
        float[] goal = anglesTo(eye, pt);
        request(client, goal[0], goal[1], 180.0F, 90.0F, 180.0F, 90.0F, silent, 40L, ReturnMode.SMOOTH);
    }

    public static void request(
            Minecraft client, float yaw, float pitch, float yawStep, float pitchStep,
            float retYaw, float retPitch, boolean silent, long holdMs, ReturnMode retMode) {
        LocalPlayer player = client.player;
        cleanupIfInactive(client);
        if (SaveMode.isPaused() || player == null || client.level == null) return;
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(yawStep)
                || !Float.isFinite(pitchStep) || !Float.isFinite(retYaw) || !Float.isFinite(retPitch)) return;
        claim(client, dispatchOwner == null ? Owner.KILL_AURA : dispatchOwner);

        if (!active) {
            controlledPlayer = player;
            cameraYaw = player.getYRot();
            cameraPitch = player.getXRot();
            active = true;
        }
        silentMode = silent;
        returnMode = retMode;
        targetYaw = yaw;
        targetPitch = Mth.clamp(pitch, -90.0F, 90.0F);
        maxYawStep = Math.max(0.5F, yawStep);
        maxPitchStep = Math.max(0.5F, pitchStep);
        returnYawStep = Math.max(1.0F, retYaw);
        returnPitchStep = Math.max(1.0F, retPitch);
        lastRequestTick = tickCounter;
        holdUntilMs = System.currentTimeMillis() + Math.max(0L, holdMs);

        applyStep(client, player, targetYaw, targetPitch, maxYawStep, maxPitchStep);
        if (!silent) {
            cameraYaw = player.getYRot();
            cameraPitch = player.getXRot();
        }
    }

    public static void tick(Minecraft client) {
        tick(client, Owner.KILL_AURA);
    }

    public static void tick(Minecraft client, Owner owner) {
        cleanupIfInactive(client);
        LocalPlayer player = client.player;
        if (owner == null || activeOwner != owner || SaveMode.isPaused() || player == null || client.level == null) {
            return;
        }
        tickCounter++;
        // request() already applied and validated this tick's RW step. Never replay a stale goal.
        if (rw != null) {
            if (rwTick != player.tickCount) reset(client, owner);
            return;
        }
        if (!active) return;

        boolean holding = (tickCounter - lastRequestTick <= 1L) || System.currentTimeMillis() < holdUntilMs;
        if (holding) {
            applyStep(client, player, targetYaw, targetPitch, maxYawStep, maxPitchStep);
            if (!silentMode) {
                cameraYaw = player.getYRot();
                cameraPitch = player.getXRot();
            }
            return;
        }

        if (!silentMode || returnMode == ReturnMode.NONE) {
            if (!silentMode) {
                active = false;
                return;
            }
        }

        float yawErr = Mth.wrapDegrees(cameraYaw - player.getYRot());
        float pitchErr = cameraPitch - player.getXRot();
        if (Math.abs(yawErr) <= returnYawStep && Math.abs(pitchErr) <= returnPitchStep) {
            player.setYRot(cameraYaw);
            player.yHeadRot = cameraYaw;
            player.setXRot(cameraPitch);
            active = false;
            return;
        }

        if (returnMode == ReturnMode.FAST) {
            float ang = (float) Math.hypot(yawErr, pitchErr);
            float spd = player.getAttackStrengthScale(1.0F) >= 1.0F ? randFloat(35.0F, 45.0F) : 24.0F;
            float ys = ang > 0.001F ? Math.abs(yawErr / ang) * spd : returnYawStep;
            float ps = ang > 0.001F ? Math.abs(pitchErr / ang) * spd : returnPitchStep;
            applyStep(client, player, cameraYaw, cameraPitch, ys, ps);
        } else {
            applyStep(client, player, cameraYaw, cameraPitch, returnYawStep, returnPitchStep);
        }
    }

    private static void applyStep(Minecraft client, LocalPlayer player, float goalYaw, float goalPitch, float yawLim, float pitchLim) {
        float yawDelta = Mth.clamp(Mth.wrapDegrees(goalYaw - player.getYRot()), -yawLim, yawLim);
        float pitchDelta = Mth.clamp(goalPitch - player.getXRot(), -pitchLim, pitchLim);

        double gcd = sensitivityStep(client.options.sensitivity().get());
        float qYaw, qPitch;
        if (rw != null) {
            var delta = boundedStep(yawDelta, pitchDelta, player.getXRot(), rwLimit, gcd);
            qYaw = delta.yaw();
            qPitch = delta.pitch();
        } else {
            qYaw = quantize(gcd, yawDelta);
            qPitch = quantize(gcd, pitchDelta);
        }

        float nextYaw = player.getYRot() + qYaw;
        float nextPitch = Mth.clamp(player.getXRot() + qPitch, -90.0F, 90.0F);
        player.setYRot(nextYaw);
        player.yHeadRot = nextYaw;
        player.setXRot(nextPitch);
    }

    public static float quantize(Minecraft client, float delta) {
        return quantize(sensitivityStep(client.options.sensitivity().get()), delta);
    }

    public static double sensitivityStep(double sens) {
        double f = sens * 0.6 + 0.2;
        return f * f * f * 1.2;
    }

    private static float quantize(double gcd, float delta) {
        if (gcd <= 1.0E-6) return delta;
        return (float) (Math.round(delta / gcd) * gcd);
    }

    /** Quantize once. If rounding crosses a limit, stay on the sensitivity lattice. */
    static RwRotation.Angles boundedStep(float yaw, float pitch, float startPitch, float limit, double gcd) {
        if (!(gcd > 1.0e-6) || !Double.isFinite(gcd) || !(limit > 0)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) return new RwRotation.Angles(0, 0);
        double scale = Math.min(1, limit / Math.max(1e-9, Math.hypot(yaw, pitch)));
        double y = quantize(gcd, (float) (yaw * scale));
        double p = quantize(gcd, (float) (pitch * scale));
        if (Math.abs(startPitch + p) > 90) {
            double available = 90 - Math.abs(startPitch);
            p = Math.copySign(Math.floor(available / gcd) * gcd, p);
        }
        if (Math.hypot(y, p) > limit) {
            y = Math.copySign(Math.floor(Math.abs(yaw * scale) / gcd) * gcd, yaw);
            p = Math.copySign(Math.floor(Math.min(Math.abs(pitch * scale),
                    90 - Math.signum(pitch) * startPitch) / gcd) * gcd, pitch);
        }
        return new RwRotation.Angles((float) y, (float) p);
    }

    static float[] anglesTo(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.hypot(dx, dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) Mth.clamp(-Math.toDegrees(Math.atan2(dy, Math.max(1.0E-4, horiz))), -90.0, 90.0);
        return new float[]{yaw, pitch};
    }

    static Vec3 directionVec(float yawDeg, float pitchDeg) {
        float f = pitchDeg * (float) (Math.PI / 180.0);
        float g = -yawDeg * (float) (Math.PI / 180.0);
        float h = Mth.cos(g);
        float i = Mth.sin(g);
        float j = Mth.cos(f);
        float k = Mth.sin(f);
        return new Vec3(i * j, -k, h * j);
    }

    private static float randFloat(float min, float max) {
        return (float) ThreadLocalRandom.current().nextDouble(min, max);
    }

    public static double fovTo(LocalPlayer player, Entity target) {
        return fovTo(player, target.position());
    }

    public static double fovTo(LocalPlayer player, Vec3 point) {
        Vec3 eye = player.getEyePosition(1.0F);
        double dx = point.x - eye.x;
        double dz = point.z - eye.z;
        float yawTo = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float refYaw = isActive() ? cameraYaw : player.getYRot();
        return Math.abs(Mth.wrapDegrees(yawTo - refYaw));
    }
}
