package com.dash.client.client.core;

import com.dash.client.client.SaveMode;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Single tick owner. Combat animations affect only our local avatar render state. */
public final class DashRotationController {
    public enum Owner { KILL_AURA, TRIGGER_BOT, AIM_ASSIST }

    public enum RotationStyle {
        SPOOKY_TIME("SpookyTime"),
        FUN_TIME("FunTime"),
        ARENA_SPOOKY("ArenaSpooky"),
        FAST("Fast"),
        LEGIT("Legit"),
        SNAP("Snap");

        public final String display;

        RotationStyle(String display) {
            this.display = display;
        }
    }

    private static final RotationState STATE = new RotationState();
    private static Owner activeOwner;
    private static LocalPlayer controlledPlayer;
    private static Entity currentTarget;
    private static RotationStyle currentStyle;
    private static float remainderYaw, remainderPitch;
    private static float poseYaw, posePitch, previousPoseYaw, previousPosePitch;

    // SpookyTime state (Ornstein-Uhlenbeck micro-drift + fractional GCD accumulator + multipoint phase)
    private static double ouYaw;
    private static double ouPitch;
    private static float spookyYawVel;
    private static float spookyPitchVel;
    private static float ftYawVel, ftPitchVel;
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
    private static long legitLastMs;

    private DashRotationController() {}

    public static boolean isActive() { return activeOwner != null; }
    public static Owner owner() { return activeOwner; }
    public static int applicationsThisTick() { return STATE.applications(); }
    public static boolean manualOverride() { return STATE.manual(); }

    public static void beginTick(Minecraft client) {
        STATE.begin();
        if (controlledPlayer != null && (controlledPlayer != client.player || controlledPlayer.level() != client.level
                || !controlledPlayer.isAlive() || controlledPlayer.isRemoved())) {
            release("player/world changed");
        } else if (currentTarget != null && (currentTarget.isRemoved() || !currentTarget.isAlive()
                || currentTarget.level() != client.level)) {
            release("target lost");
        }
        if (SaveMode.isPaused()) release("pause");
    }

    public static void select(boolean trigger, boolean aura, boolean assist) {
        STATE.select(trigger, aura, assist);
        if (activeOwner != null && !STATE.accepts(activeOwner)) release("control changed");
        if (trigger && aura) RotationDebug.conflict("Trigger > Aura");
        else if (assist && (trigger || aura)) RotationDebug.conflict("Combat > Aim");
    }

    public static void endTick() {
        if (STATE.applications() == 0) release("no request");
        STATE.end();
    }

    public static void manualInput() {
        // A cosmetic pose never controls the mouse. Keep animating it while looking around.
        if (activeOwner == Owner.KILL_AURA || activeOwner == Owner.TRIGGER_BOT) return;
        STATE.manualInput();
        release("mouse");
    }

    public static void corrected() {
        STATE.manualInput();
        release("server correction");
        RotationDebug.correction();
    }

    public static void disconnect() {
        release("disconnect");
        STATE.disconnect();
        RotationDebug.clear();
    }

    public static void reset(Minecraft client) { release("reset"); }

    public static void reset(Minecraft client, Owner owner) {
        if (owner != null && activeOwner == owner) release("module inactive");
    }

    private static void release(String reason) {
        if (activeOwner == null) return;
        RotationDebug.reset(reason);
        activeOwner = null;
        poseYaw = posePitch = previousPoseYaw = previousPosePitch = 0F;
        controlledPlayer = null;
        currentTarget = null;
        currentStyle = null;
        remainderYaw = remainderPitch = 0F;
        ouYaw = ouPitch = 0.0;
        spookyYawVel = spookyPitchVel = ftYawVel = ftPitchVel = 0.0F;
        fastImpulse = fastYawVel = fastPitchVel = 0.0F;
        fastStartMs = fastLastRandMs = fastRandInterval = 0L;
        legitYawVel = legitPitchVel = 0.0F;
        legitLastMs = 0L;
    }

    private static boolean acquire(Minecraft client, Owner owner, Entity target, RotationStyle style) {
        RotationDebug.request();
        if (!STATE.accepts(owner)) {
            RotationDebug.conflict(STATE.manual() ? "manual input" : "duplicate or lower priority");
            return false;
        }
        LocalPlayer player = client.player;
        if (SaveMode.isPaused() || player == null || client.level == null || !player.isAlive()
                || player.isRemoved() || player.isSleeping() || player.isSpectator()
                || client.getCameraEntity() != player || target == null || !target.isAlive()
                || target.isRemoved() || target.level() != client.level || player.level() != client.level
                || !Float.isFinite(player.getYRot()) || !Float.isFinite(player.getXRot())) {
            release("invalid view");
            return false;
        }
        if (controlledPlayer != player || activeOwner != owner || currentTarget != target || currentStyle != style) {
            release("target/style changed");
            activeOwner = owner;
            controlledPlayer = player;
            currentTarget = target;
            currentStyle = style;
            previousPoseYaw = poseYaw = player.getYRot();
            previousPosePitch = posePitch = player.getXRot();
        }
        return true;
    }

    public static void updateTarget(Minecraft client, Owner owner, LivingEntity target,
                                    RotationStyle style, boolean attackReady, float attackRange) {
        if (owner == null || owner == Owner.AIM_ASSIST || style == null || !Float.isFinite(attackRange)) {
            reset(client, owner);
            return;
        }
        if (!acquire(client, owner, target, style)) return;
        RotationDebug.style(style, attackReady);
        long started = System.nanoTime();
        try {
            LocalPlayer player = client.player;
            RotationRequest step = switch (style) {
                case SPOOKY_TIME -> updateSpookyTime(player, target);
                case FUN_TIME -> updateFunTime(player, target, attackRange);
                case ARENA_SPOOKY -> updateArenaSpooky(player, target, attackReady, attackRange);
                case FAST -> updateFast(player, target, attackReady, attackRange);
                case LEGIT -> updateLegit(player, target);
                case SNAP -> updateSnap(player, target, attackReady);
            };
            apply(client, step);
        } finally {
            if (STATE.applications() == 0) release("no valid step");
            RotationDebug.timing(System.nanoTime() - started);
        }
    }

    public static void aim(Minecraft client, Entity target, float yaw, float pitch) {
        if (!acquire(client, Owner.AIM_ASSIST, target, null)) return;
        try {
            apply(client, new RotationRequest(yaw, pitch, 180F, 180F));
        } finally {
            if (STATE.applications() == 0) release("no valid aim step");
        }
    }

    private static void apply(Minecraft client, RotationRequest request) {
        LocalPlayer player = client.player;
        boolean viewAssist = activeOwner == Owner.AIM_ASSIST;
        RotationMath.Step step = RotationMath.step(viewAssist ? player.getYRot() : poseYaw,
                viewAssist ? player.getXRot() : posePitch, request,
                client.options.sensitivity().get(), remainderYaw, remainderPitch);
        if (step == null || !STATE.commit(activeOwner)) return;
        // Absolute targets already include last tick's rounding error in their new delta.
        boolean absolute = currentStyle == RotationStyle.FAST || currentStyle == RotationStyle.SNAP;
        remainderYaw = absolute ? 0F : step.remainderYaw();
        remainderPitch = absolute ? 0F : step.remainderPitch();
        if (viewAssist) {
            // Explicit standalone Aim Assist keeps its original visible-view semantics.
            player.setYRot(step.yaw());
            player.yHeadRot = step.yaw();
            player.setXRot(step.pitch());
        } else {
            previousPoseYaw = poseYaw;
            previousPosePitch = posePitch;
            poseYaw += Mth.clamp(RotationMath.difference(poseYaw, step.yaw()), -22F, 22F);
            posePitch += Mth.clamp(step.pitch() - posePitch, -14F, 14F);
        }
        RotationDebug.applied();
    }

    /** Frame interpolation is read-only with respect to the player, camera, input and hit tests. */
    public static void poseAvatar(LocalPlayer player, AvatarRenderState state, float partialTick) {
        if (player == null || player != controlledPlayer || currentStyle == null || SaveMode.isPaused()
                || player.isSleeping() || player.isPassenger() || player.isFallFlying()
                || !Float.isFinite(partialTick) || !Float.isFinite(state.bodyRot)) return;
        float t = Mth.clamp(partialTick, 0F, 1F);
        float head = previousPoseYaw + t * RotationMath.difference(previousPoseYaw, poseYaw);
        state.yRot = Mth.clamp(RotationMath.difference(state.bodyRot, head), -75F, 75F);
        state.xRot = Mth.lerp(t, previousPosePitch, posePitch);
    }

    private static RotationRequest updateSpookyTime(LocalPlayer player, LivingEntity entity) {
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
        float yawErr = Mth.wrapDegrees(goal[0] - poseYaw);
        float pitchErr = goal[1] - posePitch;

        // Smooth bell-shaped turn velocity without attack-tick impulses
        float desiredYawVel = Mth.clamp(yawErr * 0.42F, -36.0F, 36.0F);
        float desiredPitchVel = Mth.clamp(pitchErr * 0.34F, -22.0F, 22.0F);
        spookyYawVel += (desiredYawVel - spookyYawVel) * 0.55F;
        spookyPitchVel += (desiredPitchVel - spookyPitchVel) * 0.50F;

        return new RotationRequest(poseYaw + spookyYawVel + (float) ouYaw,
                posePitch + spookyPitchVel + (float) ouPitch, 37F, 23F);
    }

    private static RotationRequest updateFunTime(LocalPlayer player, LivingEntity entity, float attackRange) {
        boolean moving = player.input.getMoveVector().lengthSquared() > 0;
        float yaw = poseYaw, pitch = posePitch;
        float heading = STATE.movementHeading(yaw, moving);
        AABB box = entity.getBoundingBox();
        float clearance = RotationMath.clearance(player.getBoundingBox(), box);
        if (!(clearance > 0)) {
            release("overlapping footprints");
            return null;
        }
        Vec3 pos = player.getEyePosition(1.0F);
        Vec3 motion = new Vec3(entity.getX() - entity.xo, entity.getY() - entity.yo, entity.getZ() - entity.zo);
        Vec3 clampedMotion = motion.lengthSqr() > 0.36 ? motion.normalize().scale(0.6) : motion;
        AABB pred = box.move(clampedMotion.scale(clearance)).deflate(0.08);

        Vec3 nearest = new Vec3(
                Mth.clamp(pos.x, pred.minX, pred.maxX),
                Mth.clamp(pos.y, pred.minY + 0.15, Math.max(pred.minY + 0.15, pred.minY + (pred.maxY - pred.minY) * 0.7)),
                Mth.clamp(pos.z, pred.minZ, pred.maxZ)
        );
        Vec3 horizCenterOff = new Vec3((pred.minX + pred.maxX) * 0.5 - nearest.x, 0.0, (pred.minZ + pred.maxZ) * 0.5 - nearest.z);
        Vec3 adj = nearest.add(horizCenterOff.scale(Mth.clamp((attackRange - 0.15 - pos.distanceTo(nearest)) / Math.max(0.05, horizCenterOff.length()), 0.0, 0.8)));
        AABB contracted = box.deflate(0.10);
        Vec3 aimPoint = new Vec3(
                Mth.clamp(adj.x, contracted.minX, contracted.maxX),
                Mth.clamp(adj.y, contracted.minY, contracted.maxY),
                Mth.clamp(adj.z, contracted.minZ, contracted.maxZ)
        );
        float[] aim = anglesTo(pos, aimPoint);
        RotationRequest next = RotationMath.funTime(yaw, pitch, aim[0], aim[1], moving, heading,
                clearance, ftYawVel, ftPitchVel);
        if (next == null) {
            release("movement priority");
            return null;
        }
        ftYawVel = next.yaw() - yaw;
        ftPitchVel = next.pitch() - pitch;
        // A rounding remainder may not push the player back towards a point already passed.
        if (ftYawVel * remainderYaw <= 0) remainderYaw = 0;
        if (ftPitchVel * remainderPitch <= 0) remainderPitch = 0;
        return next;
    }

    private static RotationRequest updateArenaSpooky(LocalPlayer player, LivingEntity entity,
                                                       boolean attackReady, float attackRange) {
        float curYaw = poseYaw;
        float curPitch = posePitch;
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

        return new RotationRequest(curYaw + yawStep, Mth.clamp(curPitch + pitchStep, -89.0F, 89.0F),
                nearlyVert ? 8.0F : 35.0F, 22.0F);
    }

    private static RotationRequest updateFast(LocalPlayer player, LivingEntity entity,
                                               boolean attackReady, float attackRange) {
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

        float yawErr = Mth.wrapDegrees(goal[0] - poseYaw);
        float pitchErr = goal[1] - posePitch;
        float angDist = (float) Math.hypot(yawErr, pitchErr);
        float ramp = Mth.lerp(Mth.clamp((now - fastStartMs) / 160.0F, 0.0F, 1.0F), 0.78F, 1.0F);
        float effSpeed = fastMaxSpeed * Mth.clamp(angDist / fastEasingAngle, 0.0F, 1.0F) * ramp * (impulse ? 1.25F : 1.0F) * 3.6F;
        float effAccel = fastAccel * (impulse ? 4.0F : 1.0F) * 3.0F;

        fastYawVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : yawErr / angDist) * 1.25F - fastYawVel, -effAccel * 1.2F, effAccel * 1.2F);
        fastPitchVel += Mth.clamp(effSpeed * (angDist < 0.001F ? 0.0F : pitchErr / angDist) + fastYawVel * fastCoupling - fastPitchVel, -effAccel * 0.68F, effAccel * 0.68F);
        fastYawVel = Mth.clamp(fastYawVel, -Math.abs(yawErr), Math.abs(yawErr));
        fastPitchVel = Mth.clamp(fastPitchVel, -Math.abs(pitchErr) - Math.abs(fastYawVel * fastCoupling), Math.abs(pitchErr) + Math.abs(fastYawVel * fastCoupling));

        return new RotationRequest(goal[0], goal[1], Math.abs(fastYawVel) * 1.2F + 2.0F,
                Math.abs(fastPitchVel) * 1.2F + 2.0F);
    }

    private static RotationRequest updateLegit(LocalPlayer player, LivingEntity entity) {
        long now = System.currentTimeMillis();
        float elapsedTicks = Math.max(1.0F, Math.min(legitLastMs == 0L ? 50.0F : (float) (now - legitLastMs), 100.0F)) / 50.0F;
        legitLastMs = now;

        Vec3 pos = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox().deflate(entity.getBbWidth() * 0.25, entity.getBbHeight() * 0.20, entity.getBbWidth() * 0.25);
        Vec3 proj = pos.add(directionVec(poseYaw, posePitch).scale(pos.distanceTo(box.getCenter())));
        Vec3 clamped = new Vec3(Mth.clamp(proj.x, box.minX, box.maxX), Mth.clamp(proj.y, box.minY, box.maxY), Mth.clamp(proj.z, box.minZ, box.maxZ));

        float[] goal = anglesTo(pos, clamped);
        float yawErr = Mth.wrapDegrees(goal[0] - poseYaw);
        float pitchErr = goal[1] - posePitch;
        float angleFactor = Mth.clamp((100.0F - (float) Math.hypot(yawErr, pitchErr)) / 25.0F, 0.0F, 1.0F);
        if (angleFactor <= 0.0F) return null;

        float desYaw = Mth.clamp(yawErr * 0.15F, -15.0F, 15.0F) * angleFactor;
        float desPitch = Mth.clamp(pitchErr * 0.15F, -5.0F, 5.0F) * angleFactor;
        legitYawVel += (desYaw - legitYawVel) * Mth.clamp(0.4F * elapsedTicks, 0.0F, 1.0F);
        legitPitchVel += (desPitch - legitPitchVel) * Mth.clamp(0.4F * elapsedTicks, 0.0F, 1.0F);

        float sy = Mth.clamp(legitYawVel * elapsedTicks, -Math.abs(yawErr), Math.abs(yawErr));
        float sp = Mth.clamp(legitPitchVel * elapsedTicks, -Math.abs(pitchErr), Math.abs(pitchErr));
        return new RotationRequest(poseYaw + sy, posePitch + sp, 30F, 10F);
    }

    private static RotationRequest updateSnap(LocalPlayer player, LivingEntity entity, boolean attackReady) {
        if (!attackReady) return null;
        Vec3 eye = player.getEyePosition(1.0F);
        AABB box = entity.getBoundingBox();
        Vec3 pt = new Vec3(box.getCenter().x, Mth.clamp(eye.y, box.minY + 0.15, box.maxY - 0.15), box.getCenter().z);
        float[] goal = anglesTo(eye, pt);
        return new RotationRequest(goal[0], goal[1], 180F, 90F);
    }

    private static float[] anglesTo(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.hypot(dx, dz);
        // Directly above/below the player there is no well-defined horizontal direction.
        float yaw = horiz < 1.0E-7 ? poseYaw : (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = horiz < 1.0E-7 && Math.abs(dy) < 1.0E-7
                ? posePitch : (float) -Math.toDegrees(Math.atan2(dy, horiz));
        return new float[]{yaw, pitch};
    }

    private static Vec3 directionVec(float yawDeg, float pitchDeg) {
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
        Vec3 eye = player.getEyePosition(1.0F);
        double dx = target.getX() - eye.x;
        double dz = target.getZ() - eye.z;
        if (dx * dx + dz * dz < 1.0E-14) return 0.0;
        float yawTo = (float) Math.toDegrees(Math.atan2(-dx, dz));
        return Math.abs(RotationMath.difference(player.getYRot(), yawTo));
    }
}
