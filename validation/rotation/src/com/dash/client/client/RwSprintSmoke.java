package com.dash.client.client;

import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.mojang.blaze3d.platform.InputConstants;
import dashmodulesmoke.mixin.RwKeyboardProbe;
import dashmodulesmoke.mixin.RwLocalProbe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Fresh integrated worlds only. The control and fighting runs replay identical physical
 * key edges and mouse deltas. All targets below are the two local fixture players.
 */
public final class RwSprintSmoke {
    private enum Run {
        POSITION, CONTROL, EMPTY, SWORD, BURST, CORRECTED, SPOOKY;
        boolean sword() { return this == SWORD || this == SPOOKY; }
    }

    private static final int START = 16, LENGTH = 108, END = START + LENGTH;
    private static final float YAW = 0, PITCH = 9;
    private static final String LOG = "RW_SMOKE ";
    private static final boolean BASELINE = Boolean.getBoolean("dash.rw.baseline");
    private static final Run[] RUNS = Run.values();
    private static volatile RwSprintSmoke active;
    private final ServerPlayer first, second;
    private final Vec3 start;
    private final AABB lane;
    private final InputConstants.Key shiftKey, sprintKey;
    private final boolean toggleSprint, autoJump, bobView;
    private final int fov;
    private final double fovEffect, attackSpeed;
    private final float[] yaw = new float[LENGTH + 1], pitch = new float[LENGTH + 1];
    private final List<String> differences = new ArrayList<>();
    private int index, ticks;
    private Run run;
    private final Metrics control = new Metrics();
    private Metrics m;
    private Vec3 previous;
    private boolean grounded, closed, watching;
    private float expectedYaw, expectedPitch;

    private static final class Metrics {
        int frames, projections, detached, driftFrames, wrongEntity, sprintTicks, jumpCount, inAir;
        int keyLoss, jumpLoss, sprintLoss, collisions, stopped, longestStop, missingTick, ownerTicks;
        int overlap, interpolation, switches, wrongSelection, wrongPose, attacks, firstHits, secondHits;
        int corrections, caughtCorrections, inAirCorrections;
        int lastVictim, lastTick, postAttack, postAttackSprint, nextSprint, firstJumpSprint;
        volatile int calls, drops, serverOutside, firstDrops, secondDrops;
        volatile double loss;
        double dz, dx, maxDrift, maxFovError, maxOffset, minStep = Double.POSITIVE_INFINITY;
    }

    RwSprintSmoke(Minecraft mc, ServerPlayer first, ServerPlayer second) throws Exception {
        if (mc.getSingleplayerServer() == null || !mc.getSingleplayerServer().isSingleplayer()
                || !mc.getConnection().getConnection().isMemoryConnection()) throw new AssertionError("private world required");
        this.first = first;
        this.second = second;
        start = new Vec3(Math.floor(mc.player.getX()) + .5, mc.player.getY(), Math.floor(mc.player.getZ()) + 6.5);
        lane = new AABB(start.add(-3, -1, -2), start.add(3, 4, 44));
        var opts = mc.options;
        shiftKey = KeyBindingHelper.getBoundKeyOf(opts.keyShift);
        sprintKey = KeyBindingHelper.getBoundKeyOf(opts.keySprint);
        toggleSprint = opts.toggleSprint().get();
        autoJump = opts.autoJump().get();
        fov = opts.fov().get();
        fovEffect = opts.fovEffectScale().get();
        bobView = opts.bobView().get();
        var server = mc.getSingleplayerServer();
        var uuid = mc.player.getUUID();
        attackSpeed = server.submit(() -> server.getPlayerList().getPlayer(uuid)
                .getAttribute(Attributes.ATTACK_SPEED).getBaseValue()).get(10, TimeUnit.SECONDS);
        opts.setCameraType(CameraType.FIRST_PERSON);
        opts.keyShift.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_CONTROL));
        opts.keySprint.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_SHIFT));
        opts.toggleSprint().set(true);
        opts.autoJump().set(false);
        opts.fov().set(110);
        opts.fovEffectScale().set(1.0);
        opts.bobView().set(true);
        KeyMapping.resetMapping();
        KeyMapping.resetToggleKeys();
        log("input Shift=sprint toggle=true Ctrl=sneak Space=jump autoJump=false viewFov=%d"
                + " priority=FOV targetFov=90 SMART sprintReset=true chance=100", opts.fov().get());
    }

    private static void key(Minecraft mc, int code, boolean down, boolean shift) {
        ((RwKeyboardProbe)mc.keyboardHandler).dashTest$key(mc.getWindow().handle(),
                down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE,
                new KeyEvent(code, 0, shift ? GLFW.GLFW_MOD_SHIFT : 0));
    }

    private void expect(boolean condition, String message) {
        if (!condition) {
            String detail = run + " " + message;
            differences.add(detail);
            System.out.println(LOG + "DIFFERENCE " + detail);
        }
    }

    private static void log(String fmt, Object... args) {
        System.out.println(LOG + "AUDIT " + String.format(Locale.ROOT, fmt, args));
    }

    /** Camera.setup sees the visible orientation. Read the projected FOV separately. */
    static void observeFrame(Camera camera) {
        RwSprintSmoke s = active;
        if (s == null || !s.watching) return;
        Metrics m = s.m;
        LocalPlayer player = Minecraft.getInstance().player;
        if (camera.entity() != player || player == null) { m.wrongEntity++; return; }
        m.frames++;
        double drift = Math.hypot(Mth.wrapDegrees(camera.yRot() - s.expectedYaw),
                camera.xRot() - s.expectedPitch);
        if (drift > .005) m.driftFrames++;
        m.maxDrift = Math.max(m.maxDrift, drift);
        if (camera.isDetached()) m.detached++;
        // Interpolated first-person X/Z should lie on the segment from old to current feet.
        double x = player.getX() - player.xo, z = player.getZ() - player.zo;
        double cx = camera.position().x - player.xo, cz = camera.position().z - player.zo;
        double frac = Mth.clamp((cx * x + cz * z) / Math.max(1e-12, x*x + z*z), 0, 1);
        m.maxOffset = Math.max(m.maxOffset, Math.hypot(cx - frac*x, cz - frac*z));
    }

    public static void observeFov(float worldFov) {
        RwSprintSmoke s = active;
        if (s == null || !s.watching) return;
        s.m.projections++;
        s.m.maxFovError = Math.max(s.m.maxFovError, Math.abs(worldFov - 110));
    }

    static void observeDamage(ServerPlayer actor, ServerPlayer victim, float before) {
        RwSprintSmoke s = active;
        if (s == null || s.first != victim && s.second != victim) return;
        Metrics m = s.m;
        m.calls++;
        float amount = before - victim.getHealth();
        if (amount > 0) {
            m.drops++;
            if (victim == s.first) m.firstDrops++; else m.secondDrops++;
            m.loss += amount;
        }
        Vec3 eye = actor.getEyePosition();
        Vec3 dir = Vec3.directionFromRotation(actor.getXRot(), actor.getYRot());
        if (!victim.getBoundingBox().contains(eye)
                && victim.getBoundingBox().clip(eye, eye.add(dir.scale(3))).isEmpty()) m.serverOutside++;
    }

    void observeAttack(LocalPlayer actor, Entity victim) {
        if (active != this || !watching || run == Run.POSITION) return;
        m.attacks++;
        if (victim.getId() == first.getId()) m.firstHits++;
        else if (victim.getId() == second.getId()) m.secondHits++;
        else m.wrongSelection++;
        if (m.lastVictim != 0 && m.lastVictim != victim.getId()) m.switches++;
        m.lastVictim = victim.getId();
        if (!actor.onGround() && actor.getDeltaMovement().y < 0 && actor.fallDistance > 0) m.inAir++;
        RwLocalProbe probe = (RwLocalProbe)actor;
        Vec3 eye = actor.getEyePosition();
        Vec3 dir = Vec3.directionFromRotation(probe.dashTest$sentPitch(), probe.dashTest$sentYaw());
        if (Math.abs(Mth.wrapDegrees(actor.getYRot() - probe.dashTest$sentYaw())) > .0001
                || Math.abs(actor.getXRot() - probe.dashTest$sentPitch()) > .0001
                || !victim.getBoundingBox().contains(eye)
                && victim.getBoundingBox().clip(eye, eye.add(dir.scale(3))).isEmpty()) m.wrongPose++;
        m.nextSprint = actor.tickCount + 1;
    }

    private void begin(Minecraft mc) throws Exception {
        run = RUNS[index];
        TriggerBot.disable();
        KeyMapping.resetToggleKeys();
        m = run == Run.CONTROL ? control : new Metrics();
        var server = mc.getSingleplayerServer();
        var uuid = mc.player.getUUID();
        server.submit(() -> {
            var me = server.getPlayerList().getPlayer(uuid);
            if (server.overworld().getGameRules().get(GameRules.SPAWN_MOBS)
                    || !server.overworld().getEntitiesOfClass(LivingEntity.class, lane,
                    e -> e != me && e != first && e != second).isEmpty())
                throw new AssertionError("non-isolated sprint lane before " + run);
            me.connection.teleport(start.x, start.y, start.z, YAW, PITCH);
            me.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(run.sword() ? 4.16 : attackSpeed);
            me.getInventory().setItem(me.getInventory().getSelectedSlot(), run.sword()
                    ? new ItemStack(Items.NETHERITE_SWORD) : ItemStack.EMPTY);
            me.inventoryMenu.broadcastFullState();
            for (var victim : List.of(first, second)) {
                victim.setDeltaMovement(Vec3.ZERO);
                victim.setHealth(victim.getMaxHealth());
            }
            first.setPos(start.add(run == Run.POSITION ? .99 : -.25, 0, 2.28));
            second.setPos(start.add(run == Run.POSITION ? 6 : 1.15, 0, 2.28));
        }).get(10, TimeUnit.SECONDS);
        expectedYaw = YAW;
        expectedPitch = PITCH;
        if (run != Run.CONTROL && !TriggerBot.update(new TriggerBot.Settings(true,
                run == Run.SPOOKY ? RotationStyle.SPOOKY_TIME : RotationStyle.RW, true,
                DashCombat.SortMode.FOV, 3, 90, true, false, false, false, true, true,
                true, false, CombatAttackFilters.DEFAULTS, true, 0, false, 100))) {
            throw new AssertionError("FOV settings");
        }
        active = this;
    }

    private void position(Minecraft mc) throws Exception {
        var me = mc.player;
        if (ticks == START) {
            watching = true;
            TriggerBot.toggle();
        }
        if (ticks == 34) {
            double separation = Math.abs(Mth.wrapDegrees(me.getYRot() - expectedYaw));
            expect(DashRotationController.isActive() && separation > 4, "pre-correction camera and actor too close");
            log("position before mouseYaw=%.4f mousePitch=%.4f actorYaw=%.4f actorPitch=%.4f separation=%.4f",
                    expectedYaw, expectedPitch, me.getYRot(), me.getXRot(), separation);
            var server = mc.getSingleplayerServer();
            var uuid = me.getUUID();
            server.submit(() -> server.getPlayerList().getPlayer(uuid).connection.teleport(
                    new PositionMoveRotation(start.add(.125, 0, 0), Vec3.ZERO, 0, 0),
                    Relative.ROTATION)).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 36 || ticks == 46) {
            float y = DashRotationController.viewYaw(me, me.getYRot());
            float p = DashRotationController.viewPitch(me, me.getXRot());
            log("position after tick=%d dx=%.4f viewYaw=%.4f viewPitch=%.4f owner=%s",
                    ticks, me.getX() - start.x, y, p, DashRotationController.isActive());
            if (ticks == 46) {
                watching = false;
                expect(Math.abs(me.getX() - start.x - .125) < .002, "server position not honored");
                expect(Math.abs(Mth.wrapDegrees(y - YAW)) < .005 && Math.abs(p - PITCH) < .005,
                        "position-only correction changed user view");
                cameraResult();
                var server = mc.getSingleplayerServer();
                var uuid = me.getUUID();
                server.submit(() -> server.getPlayerList().getPlayer(uuid).connection.teleport(
                        start.x - .125, start.y, start.z, -11, 4)).get(10, TimeUnit.SECONDS);
            }
        }
        if (ticks == 55) {
            float y = DashRotationController.viewYaw(me, me.getYRot());
            float p = DashRotationController.viewPitch(me, me.getXRot());
            log("absolute correction dx=%.4f yaw=%.4f pitch=%.4f", me.getX() - start.x, y, p);
            expect(Math.abs(me.getX() - start.x + .125) < .002 && Math.abs(Mth.wrapDegrees(y + 11)) < .005
                    && Math.abs(p - 4) < .005, "explicit server heading or coordinates discarded");
            expect(DashRotationController.isActive(), "inactive before mixed correction");
            var server = mc.getSingleplayerServer();
            var uuid = me.getUUID();
            server.submit(() -> server.getPlayerList().getPlayer(uuid).connection.teleport(
                    new PositionMoveRotation(start, Vec3.ZERO, 6, 8), Set.of(Relative.Y_ROT)))
                    .get(10, TimeUnit.SECONDS);
        }
        if (ticks == 64) {
            float y = DashRotationController.viewYaw(me, me.getYRot());
            float p = DashRotationController.viewPitch(me, me.getXRot());
            log("mixed correction dx=%.4f yaw=%.4f pitch=%.4f", me.getX() - start.x, y, p);
            expect(me.position().distanceTo(start) < .002 && Math.abs(Mth.wrapDegrees(y + 5)) < .005
                    && Math.abs(p - 8) < .005, "relative yaw +6 or absolute pitch 8 not honored");
            TriggerBot.disable();
        }
    }

    private void cameraResult() {
        log("view %s frames=%d projections=%d driftFrames=%d maxDrift=%.6f detached=%d otherCamera=%d"
                        + " offset=%.6f maxFovError=%.5f", run, m.frames, m.projections, m.driftFrames,
                m.maxDrift, m.detached, m.wrongEntity, m.maxOffset, m.maxFovError);
        expect(m.frames >= 4 && m.projections >= 4, "missing rendered frames or world projection");
        if (run == Run.SPOOKY) return; // Compare only, do not apply RW-specific policy to a legacy style.
        expect(m.maxDrift <= .005 && m.maxFovError < .01, "visible orientation or field of view moved");
        expect(m.detached == 0 && m.wrongEntity == 0 && m.maxOffset < .02, "first-person position changed");
    }

    private void moveTargets(Minecraft mc, int age) throws Exception {
        // The burst fixture deliberately presents sparse samples and crossing subjects.
        // Neither the client connection nor movement packets are delayed or intercepted.
        boolean burst = run == Run.BURST;
        if (burst && age % 3 != 0) return;
        double z = mc.player.getZ() + (burst ? 2.72 : 2.40);
        double x = mc.player.getX();
        double weight = .5 + .5 * Math.cos(Math.PI * age / 34);
        double a = burst ? .93 * Math.sin(Math.PI * (age - 13) / 38) : -1.21 + .96 * weight;
        double b = burst ? -a : .25 + .96 * weight;
        // Four small, alternating server displacements mid-jump, with relative zero
        // angles and no change to velocity. The net displacement is zero. This also
        // tests resumption of normal attacks after a position-only correction.
        double correction = run != Run.CORRECTED ? 0 : switch (age) {
            case 15, 62 -> .0625;
            case 41, 90 -> -.0625;
            default -> 0;
        };
        if (correction != 0) {
            m.corrections++;
            if (!mc.player.onGround()) m.inAirCorrections++;
        }
        var server = mc.getSingleplayerServer();
        var uuid = mc.player.getUUID();
        server.submit(() -> {
            first.setPos(new Vec3(x + a, start.y, z));
            second.setPos(new Vec3(x + b, start.y, z + (burst ? .19 : 0)));
            first.setDeltaMovement(Vec3.ZERO);
            second.setDeltaMovement(Vec3.ZERO);
            if (correction != 0) {
                server.getPlayerList().getPlayer(uuid).connection.teleport(new PositionMoveRotation(
                        new Vec3(correction, 0, 0), Vec3.ZERO, 0, 0), Relative.ALL);
            }
        }).get(10, TimeUnit.SECONDS);
    }

    private void movement(Minecraft mc) throws Exception {
        int age = ticks - START;
        if (age < 0) return;
        LocalPlayer player = mc.player;
        if (!mc.level.getEntitiesOfClass(LivingEntity.class, lane, e -> e != player
                && e.getId() != first.getId() && e.getId() != second.getId()).isEmpty())
            throw new AssertionError("unexpected living entity on sprint lane during " + run + " tick " + age);
        if (age == 0) {
            expect(player.onGround() && player.position().distanceTo(start) < .01, "unexpected initial position");
            expect(run.sword() ? player.getMainHandItem().is(Items.NETHERITE_SWORD)
                    && Math.abs(player.getAttributeValue(Attributes.ATTACK_SPEED) - 1.76) < .001
                    : player.getMainHandItem().isEmpty(), "fixture item not synchronized");
            previous = player.position();
            grounded = player.onGround();
            m.lastTick = player.tickCount;
            if (run != Run.CONTROL) TriggerBot.toggle();
            watching = true;
            key(mc, GLFW.GLFW_KEY_LEFT_SHIFT, true, true);
            key(mc, GLFW.GLFW_KEY_W, true, true);
            key(mc, GLFW.GLFW_KEY_SPACE, true, true);
            expect(mc.options.keySprint.isDown() && mc.options.keyUp.isDown() && mc.options.keyJump.isDown()
                    && !mc.options.keyShift.isDown(), "keyboard mapping");
            return;
        }
        if (age > LENGTH) return;
        var input = player.input.keyPresses;
        if (!mc.options.keyUp.isDown() || !input.forward()) m.keyLoss++;
        if (!mc.options.keyJump.isDown() || !input.jump()) m.jumpLoss++;
        if (!mc.options.keySprint.isDown() || !input.sprint()) m.sprintLoss++;
        if (player.tickCount != m.lastTick + 1) m.missingTick++;
        m.lastTick = player.tickCount;
        if (grounded && !player.onGround() && player.getDeltaMovement().y > 0) {
            m.jumpCount++;
            if (player.isSprinting()) m.firstJumpSprint++;
        }
        if (player.tickCount == m.nextSprint) {
            m.postAttack++;
            if (player.isSprinting()) m.postAttackSprint++;
        }
        grounded = player.onGround();
        if (player.isSprinting()) m.sprintTicks++;
        if (player.horizontalCollision) m.collisions++;
        if (DashRotationController.owns(DashRotationController.Owner.TRIGGER_BOT)) m.ownerTicks++;
        double forward = player.getZ() - previous.z;
        if (run == Run.CORRECTED && Math.abs(player.getX() - previous.x) > .04) m.caughtCorrections++;
        m.minStep = Math.min(m.minStep, forward);
        m.stopped = forward < .03 ? m.stopped + 1 : 0;
        m.longestStop = Math.max(m.longestStop, m.stopped);
        previous = player.position();
        m.dz = previous.z - start.z;
        m.dx = previous.x - start.x;
        Entity a = mc.level.getEntity(first.getId());
        Entity b = mc.level.getEntity(second.getId());
        if (a == null || b == null) throw new AssertionError("missing client target");
        if (a.getBoundingBox().intersects(b.getBoundingBox())) m.overlap++;
        if (a.isInterpolating() || b.isInterpolating()) m.interpolation++;
        // Release after holding: in toggle mode sprint must remain requested.
        if (age == LENGTH / 2) key(mc, GLFW.GLFW_KEY_LEFT_SHIFT, false, false);
        if (age == LENGTH) {
            watching = false;
            key(mc, GLFW.GLFW_KEY_SPACE, false, false);
            key(mc, GLFW.GLFW_KEY_W, false, false);
            key(mc, GLFW.GLFW_KEY_LEFT_SHIFT, true, true);
            key(mc, GLFW.GLFW_KEY_LEFT_SHIFT, false, false);
            expect(!mc.options.keySprint.isDown() && !mc.options.keyUp.isDown() && !mc.options.keyJump.isDown(),
                    "sprint toggle or movement keys stuck after release");
            TriggerBot.disable();
            return;
        }
        if (age % 6 == 1 || age % 6 == 4) {
            int direction = age % 6 == 1 ? 1 : -1;
            RwSmoke.mouse(mc, 8 * direction, -4 * direction);
        }
        if (run == Run.CONTROL) {
            yaw[age] = player.getYRot();
            pitch[age] = player.getXRot();
        }
        expectedYaw = yaw[age];
        expectedPitch = pitch[age];
        moveTargets(mc, age);
    }

    private void movementResult() {
        cameraResult();
        log("shift %s ticks=%d forward=%.5f relative=%.4f lateral=%.5f minForward=%.5f stoppedMax=%d"
                        + " jumps=%d sprintJumps=%d sprintTicks=%d afterHitSprint=%d/%d lostW=%d lostJump=%d"
                        + " lostShift=%d tickGaps=%d collision=%d owner=%d overlap=%d interpolated=%d",
                run, LENGTH, m.dz, m.dz / Math.max(.01, control.dz), m.dx, m.minStep, m.longestStop,
                m.jumpCount, m.firstJumpSprint, m.sprintTicks, m.postAttackSprint, m.postAttack, m.keyLoss, m.jumpLoss,
                m.sprintLoss, m.missingTick, m.collisions, m.ownerTicks, m.overlap, m.interpolation);
        log("combat %s attempts=%d falling=%d targets=%d/%d switches=%d unsyncedOrOutside=%d"
                        + " serverCalls=%d hpDrops=%d targetsDamaged=%d/%d outsideServerPose=%d totalLoss=%.3f",
                run, m.attacks, m.inAir, m.firstHits, m.secondHits, m.switches, m.wrongPose,
                m.calls, m.drops, m.firstDrops, m.secondDrops, m.serverOutside, m.loss);
        expect(m.keyLoss == 0 && m.jumpLoss == 0 && m.sprintLoss == 0 && m.missingTick == 0, "input not maintained");
        expect(m.wrongSelection == 0, "unexpected victim");
        if (run == Run.SPOOKY) return;
        expect(m.jumpCount >= 8 && m.jumpCount == control.jumpCount && m.longestStop == 0,
                "missing jump or horizontal stall");
        expect(m.dz > 29 && m.dz >= control.dz * .94 && Math.abs(m.dx - control.dx) < .25,
                "movement diverged from unaided control");
        expect(m.sprintTicks > LENGTH * .8 && m.firstJumpSprint >= control.firstJumpSprint - 1, "lost sprint");
        if (run == Run.CONTROL) {
            expect(m.attacks == 0 && m.calls == 0 && m.ownerTicks == 0, "unexpected automation in control");
            return;
        }
        expect(m.ownerTicks >= LENGTH * .75 && m.interpolation > 25, "insufficient active movement coverage");
        expect(m.wrongPose == 0 && m.calls == m.attacks && m.inAir == m.attacks, "invalid or unconfirmed strike");
        expect(m.drops == m.calls && m.loss > 0, "attack did not damage a local target");
        if (run == Run.CORRECTED) {
            log("relative corrections issued=%d midair=%d observedXSteps=%d", m.corrections,
                    m.inAirCorrections, m.caughtCorrections);
            expect(m.corrections == 4 && m.inAirCorrections == 4 && m.caughtCorrections == 4,
                    "relative corrections missing or lateral trajectory unstable");
            expect(m.drops >= 2, "failed to resume attacks during successive jumps");
        } else if (run == Run.BURST) {
            expect(m.overlap > 2 && m.drops >= 1, "missing crossing or recovery");
        } else {
            expect(m.firstDrops > 0 && m.secondDrops > 0 && m.switches > 0 && m.drops >= 3,
                    "did not strike both changing targets during jumps");
        }
    }

    boolean tick(Minecraft mc) throws Exception {
        ticks++;
        if (ticks == 1) begin(mc);
        if (run == Run.POSITION) position(mc);
        else movement(mc);
        if (ticks < (run == Run.POSITION ? 64 : END + 12)) return false;
        // Wait for normal server-side attack execution before collecting counters.
        mc.getSingleplayerServer().submit(() -> {}).get(10, TimeUnit.SECONDS);
        active = null;
        if (run != Run.POSITION) movementResult();
        if (++index < RUNS.length) { ticks = 0; return false; }
        close(mc);
        if (BASELINE) System.out.println(LOG + "BASELINE completed differences=" + differences.size());
        else if (!differences.isEmpty()) throw new AssertionError(String.join(" | ", differences));
        else System.out.println(LOG + "PASS projection, relative, absolute and mixed corrections, Shift toggle,"
                + " control, changing FOV targets, empty hand, sword, crossing, SpookyTime comparison");
        return true;
    }

    void close(Minecraft mc) {
        if (closed) return;
        closed = true;
        active = null;
        TriggerBot.disable();
        var opts = mc.options;
        opts.keyUp.setDown(false);
        opts.keyJump.setDown(false);
        KeyMapping.resetToggleKeys();
        opts.keyShift.setKey(shiftKey);
        opts.keySprint.setKey(sprintKey);
        opts.toggleSprint().set(toggleSprint);
        opts.autoJump().set(autoJump);
        opts.fov().set(fov);
        opts.fovEffectScale().set(fovEffect);
        opts.bobView().set(bobView);
        KeyMapping.resetMapping();
        var server = mc.getSingleplayerServer();
        if (server != null && mc.player != null && server.isSingleplayer()) {
            var uuid = mc.player.getUUID();
            server.execute(() -> {
                var me = server.getPlayerList().getPlayer(uuid);
                if (me != null) me.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(attackSpeed);
            });
        }
    }
}
