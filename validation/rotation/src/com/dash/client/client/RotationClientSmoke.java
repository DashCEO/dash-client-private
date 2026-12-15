package com.dash.client.client;

import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.DashRotationController.Owner;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.dash.client.client.core.RotationDebug;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.UseEffects;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/** Runs only from the QA init script in a new unpublished integrated-server world. */
public final class RotationClientSmoke implements ClientModInitializer {
    private enum Step { BOOT, SPAWN, TRIGGER, MANUAL, STYLES, NO_TARGET, AURA, AIMED_HIT, SWITCH, CORRECTION, AIM_FREE,
                        AIM_LEGIT, UNOWNED, WALL, FORWARD, BACK, LEFT, RIGHT, JUMP, LAND, WALK,
                        CROSS_SETUP, CROSS_START, CROSS, PAUSE, DISCONNECT, REOPEN }
    private static final boolean RESTART = Boolean.getBoolean("dash.rotation.verifyRestart");
    private static final Path FIXTURE = Path.of(System.getProperty("dash.rotation.fixture.dir"));
    private static final NoSlow.Settings SAVED = new NoSlow.Settings(true, true, false, true);
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4);
    private final String worldName = "rotation-" + System.nanoTime();
    private final List<String> checks = new ArrayList<>();
    private Step step = Step.BOOT;
    private int ticks, assertions, contacts, style, sprintTicks;
    private boolean requested, finished;
    private volatile Throwable serverError;
    private volatile int pigId = -1;
    private volatile boolean wallReady;
    private BlockPos wall;
    private Vec3 start;
    private float manualYaw, manualPitch;
    private int pass, trackingTicks, behindTicks;
    private float maximumDrift, maximumStep, lastYaw;
    private Method modify;

    @Override public void onInitializeClient() {
        check(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize()
                .equals(FIXTURE.resolve("run").toAbsolutePath().normalize()), "Wrong test directory");
        // Client initializers can run in either order. Observe the finished Dash tick in both cases.
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> ClientTickEvents.END_CLIENT_TICK.register(this::tick));
    }

    private void tick(Minecraft client) {
        if (finished) return;
        try {
            check(System.nanoTime() < deadline, "Fixture timeout");
            if (serverError != null) throw new IllegalStateException("Integrated server setup", serverError);
            if (!requested && client.screen instanceof AccessibilityOnboardingScreen) {
                client.options.onboardingAccessibilityFinished();
                client.setScreen(new TitleScreen());
            }
            if (!requested && client.screen instanceof TitleScreen && client.getOverlay() == null) {
                requested = true;
                if (RESTART) {
                    check(NoSlow.settings().equals(SAVED), "Restart settings: " + NoSlow.settings());
                    check(!RotationDebug.enabled() && !SaveMode.isPaused(), "Transient state survived restart");
                    checks.add("Second JVM restored No Slow and cleared debug/Pause");
                    finish(client, null);
                    return;
                }
                client.options.pauseOnLostFocus = false;
                client.getTutorial().setStep(TutorialSteps.NONE);
                client.createWorldOpenFlows().createFreshLevel(worldName,
                        new LevelSettings("Dash rotation isolated test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(20261215L, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
                return;
            }
            if (step == Step.DISCONNECT) {
                if (client.level == null && client.getOverlay() == null) {
                    check(!DashRotationController.isActive(), "Owner retained across disconnect");
                    next(Step.REOPEN);
                    client.setScreen(new TitleScreen());
                    client.createWorldOpenFlows().openWorld(worldName,
                            () -> finish(client, new AssertionError("Reopen failed")));
                }
                return;
            }
            if (client.player == null || client.level == null || client.getOverlay() != null || client.screen != null) return;
            check(client.getSingleplayerServer() != null && !client.getSingleplayerServer().isPublished()
                    && client.getConnection() != null && client.getConnection().getConnection().isMemoryConnection(),
                    "Unpublished local test world required");
            if (++ticks >= 240) {
                var history = RotationDebug.snapshot();
                throw new AssertionError("Stage timeout, owner=" + DashRotationController.owner()
                        + " grabbed=" + client.mouseHandler.isMouseGrabbed() + " target=" + (client.level.getEntity(pigId) != null)
                        + " last=" + (history.isEmpty() ? "none" : history.getLast()));
            }
            var player = client.player;
            check(Float.isFinite(player.getXRot()) && Float.isFinite(player.getYRot()), "Nonfinite view");
            check(DashRotationController.applicationsThisTick() <= 1, "Two rotations in one tick");
            switch (step) {
                case BOOT -> {
                    if (!player.onGround() || ticks < 30) return;
                    check(!RotationDebug.enabled() && RotationDebug.setEnabled(true), "Debug default or activation");
                    check(NoSlow.allowed(client), "Unpublished singleplayer not recognized");
                    exerciseNoSlow(client);
                    RotationDebug.setEnabled(true);
                    Vec3 pos = player.position();
                    var server = client.getSingleplayerServer();
                    server.execute(() -> {
                        try {
                            var level = server.overworld();
                            var pig = new Pig(EntityType.PIG, level);
                            pig.snapTo(pos.x + 1.15, pos.y, pos.z + 1.65);
                            pig.setNoAi(true);
                            pig.setInvulnerable(true);
                            if (!level.addFreshEntity(pig)) throw new AssertionError("Cannot spawn test pig");
                            pigId = pig.getId();
                        } catch (Throwable problem) { serverError = problem; }
                    });
                    next(Step.SPAWN);
                }
                case SPAWN -> {
                    if (pigId < 0 || client.level.getEntity(pigId) == null || !client.mouseHandler.isMouseGrabbed()) return;
                    lookForward(player);
                    DashCombat.auraPassiveMobs = true;
                    DashCombat.auraFov = 360;
                    DashCombat.auraRange = 3;
                    DashCombat.auraOnlyCrits = false;
                    DashCombat.auraRequireAim = true;
                    DashCombat.rotationStyle = RotationStyle.FUN_TIME;
                    control("Trigger Bot", "trigger.rotation", true);
                    control("Trigger Bot", "trigger.fov", 360.0);
                    control("Trigger Bot", "trigger.targets", 8);
                    control("Trigger Bot", "trigger.attackMode", TriggerBot.AttackMode.NORMAL.ordinal());
                    check(TriggerBot.settings().passive() && TriggerBot.settings().rotationEnabled(), "Trigger controls");
                    // The same unarmored mob must qualify for all three contenders.
                    control("Aim Assist", "aim.targets", AimAssist.UNARMORED);
                    control("Aim Assist", "aim.conditions", AimAssist.CHECK_WALLS);
                    control("Aim Assist", "aim.rotation", AimAssist.Rotation.FREE.ordinal());
                    enable("Aim Assist", true);
                    enable("KillAura (Crits)", true);
                    enable("Trigger Bot", true);
                    next(Step.TRIGGER);
                }
                case TRIGGER -> {
                    check(DashRotationController.owner() != Owner.KILL_AURA && DashRotationController.owner() != Owner.AIM_ASSIST,
                            "Lower-priority rotation while Trigger Bot enabled");
                    if (DashRotationController.owner() != Owner.TRIGGER_BOT || DashRotationController.applicationsThisTick() != 1) return;
                    checks.add("All three modules enabled, Trigger Bot ownership");
                    DashRotationController.manualInput();
                    player.turn(33.0, -20.0);
                    manualYaw = player.getYRot();
                    manualPitch = player.getXRot();
                    next(Step.MANUAL);
                }
                case MANUAL -> {
                    check(close(player.getYRot(), manualYaw)
                            && close(player.getXRot(), manualPitch), "Manual turn overwritten by a module");
                    checks.add("Manual input has priority over all three");
                    control("Trigger Bot", "trigger.style", style);
                    next(Step.STYLES);
                }
                case STYLES -> {
                    check(close(player.getYRot(), manualYaw) && close(player.getXRot(), manualPitch),
                            "Combat style changed the manual view");
                    check(TriggerBot.settings().rotationStyle() == RotationStyle.values()[style], "Wrong rotation style");
                    check(DashRotationController.owner() != Owner.KILL_AURA && DashRotationController.owner() != Owner.AIM_ASSIST,
                            "Another module stole rotation under " + RotationStyle.values()[style]);
                    if (DashRotationController.applicationsThisTick() != 1) return;
                    check(DashRotationController.owner() == Owner.TRIGGER_BOT, "Invalid style ownership");
                    checks.add("One Trigger Bot update for " + RotationStyle.values()[style]);
                    if (++style < RotationStyle.values().length) {
                        control("Trigger Bot", "trigger.style", style);
                        return;
                    }
                    control("Trigger Bot", "trigger.targets", 1);
                    next(Step.NO_TARGET);
                }
                case NO_TARGET -> {
                    check(!DashRotationController.isActive() && DashRotationController.applicationsThisTick() == 0,
                            "Rotation with no eligible Trigger Bot target");
                    if (ticks < 4) return;
                    checks.add("No stale owner or fallback to KillAura on target loss");
                    enable("Trigger Bot", false);
                    next(Step.AURA);
                }
                case AURA -> {
                    check(DashRotationController.owner() != Owner.AIM_ASSIST, "Aim Assist stole KillAura ownership");
                    if (ticks < 6 || DashRotationController.owner() != Owner.KILL_AURA
                            || DashRotationController.applicationsThisTick() != 1) return;
                    checks.add("KillAura active with Aim Assist enabled");
                    var mob = client.level.getEntity(pigId);
                    var vector = mob.getBoundingBox().getCenter().subtract(player.getEyePosition());
                    manualYaw = (float)Math.toDegrees(Math.atan2(-vector.x, vector.z));
                    manualPitch = (float)-Math.toDegrees(Math.atan2(vector.y, Math.hypot(vector.x, vector.z)));
                    player.setYRot(manualYaw); player.yRotO = manualYaw;
                    player.setXRot(manualPitch); player.xRotO = manualPitch;
                    client.gameRenderer.pick(1F);
                    next(Step.AIMED_HIT);
                }
                case AIMED_HIT -> {
                    check(close(player.getYRot(), manualYaw) && close(player.getXRot(), manualPitch), "Camera changed during hit");
                    if (!RotationDebug.snapshot().getLast().attacked()) return;
                    checks.add("Attack with the real crosshair, unchanged view yaw and pitch");
                    int oldId = pigId;
                    check(DashCombat.currentTarget() != null && DashCombat.currentTarget().getId() == oldId,
                            "Expected the initial test entity");
                    var server = client.getSingleplayerServer();
                    Vec3 pos = player.position();
                    pigId = -1;
                    server.execute(() -> {
                        try {
                            var level = server.overworld();
                            var old = level.getEntity(oldId);
                            if (old != null) old.discard();
                            var pig = new Pig(EntityType.PIG, level);
                            pig.snapTo(pos.x - 1.9, pos.y, pos.z + 1.25);
                            pig.setNoAi(true);
                            pig.setInvulnerable(true);
                            if (!level.addFreshEntity(pig)) throw new AssertionError("Cannot replace test entity");
                            pigId = pig.getId();
                        } catch (Throwable problem) { serverError = problem; }
                    });
                    next(Step.SWITCH);
                }
                case SWITCH -> {
                    if (pigId < 0 || DashCombat.currentTarget() == null || DashCombat.currentTarget().getId() != pigId) return;
                    check(DashRotationController.owner() == Owner.KILL_AURA && DashRotationController.applicationsThisTick() == 1,
                            "No unique rotation on target replacement");
                    checks.add("KillAura switched to the new entity and applied just one step");
                    var server = client.getSingleplayerServer();
                    var uuid = player.getUUID();
                    server.execute(() -> {
                        try {
                            var local = server.getPlayerList().getPlayer(uuid);
                            if (local == null) throw new AssertionError("Server player unavailable");
                            local.connection.teleport(local.getX(), local.getY(), local.getZ(), 27, 11);
                        } catch (Throwable problem) { serverError = problem; }
                    });
                    next(Step.CORRECTION);
                }
                case CORRECTION -> {
                    var history = RotationDebug.snapshot();
                    if (history.isEmpty() || history.getLast().corrections() == 0) return;
                    check(!DashRotationController.isActive() && history.getLast().applied() == 0,
                            "Stale rotation immediately after server correction");
                    check(close(player.getYRot(), 27) && close(player.getXRot(), 11), "Server view overwritten");
                    checks.add("Integrated-server position correction preserved yaw/pitch and cleared owner");
                    enable("KillAura (Crits)", false);
                    next(Step.AIM_FREE);
                }
                case AIM_FREE, AIM_LEGIT -> {
                    var expected = step == Step.AIM_FREE ? AimAssist.Rotation.FREE : AimAssist.Rotation.LEGIT;
                    check(DashClientClient.aimOptions().rotation() == expected, "Wrong Aim Assist mode");
                    check(!DashRotationController.isActive() || DashRotationController.owner() == Owner.AIM_ASSIST,
                            "Stale combat owner while Aim Assist is alone");
                    if (DashRotationController.applicationsThisTick() != 1 || close(player.getYRot(), 27)) return;
                    check(DashRotationController.owner() == Owner.AIM_ASSIST, "Aim Assist did not own view change");
                    checks.add("Aim Assist alone moved the visible view with " + expected);
                    if (step == Step.AIM_FREE) {
                        control("Aim Assist", "aim.rotation", AimAssist.Rotation.LEGIT.ordinal());
                        player.setYRot(27); player.yRotO = 27;
                        player.setXRot(11); player.xRotO = 11;
                        next(Step.AIM_LEGIT);
                        return;
                    }
                    manualYaw = player.getYRot();
                    manualPitch = player.getXRot();
                    enable("Aim Assist", false);
                    next(Step.UNOWNED);
                }
                case UNOWNED -> {
                    check(!DashRotationController.isActive() && DashRotationController.applicationsThisTick() == 0,
                            "Stale rotation after disable");
                    check(close(player.getYRot(), manualYaw) && close(player.getXRot(), manualPitch),
                            "Camera moved after disabling Aim Assist");
                    if (ticks < 3) return;
                    lookForward(player);
                    wall = player.blockPosition().offset(0, 0, 5);
                    var server = client.getSingleplayerServer();
                    server.execute(() -> {
                        try {
                            var level = server.overworld();
                            var pig = level.getEntity(pigId);
                            if (pig != null) pig.discard();
                            for (int x = -2; x <= 2; x++) for (int y = 0; y < 3; y++)
                                level.setBlockAndUpdate(wall.offset(x, y, 0), Blocks.STONE.defaultBlockState());
                            wallReady = true;
                        } catch (Throwable problem) { serverError = problem; }
                    });
                    next(Step.WALL);
                }
                case WALL -> {
                    if (!wallReady || !client.level.getBlockState(wall).is(Blocks.STONE) || client.level.getEntity(pigId) != null) return;
                    start = player.position();
                    check(!player.isSprinting() && !client.options.keySprint.isDown(), "Unexpected initial sprint input");
                    enable("Sprint", true);
                    client.options.keyUp.setDown(true);
                    next(Step.FORWARD);
                }
                case FORWARD -> {
                    check(player.input.keyPresses.forward(), "Forward key lost");
                    check(!client.options.keySprint.isDown(), "Sprint key changed by module");
                    if (!player.horizontalCollision) {
                        if (player.isSprinting() && player.getZ() > start.z && ++sprintTicks == 3) {
                            enable("Sprint", false);
                            check(!player.isSprinting(), "Dash sprint persisted after disabling Sprint");
                            enable("Sprint", true);
                        }
                        return;
                    }
                    check(sprintTicks >= 5, "No sustained sprint before collision");
                    // shouldStopRunSprinting reads the PREVIOUS tick's collision. On first contact
                    // movement may still be forward, which vanilla calls a minor collision.
                    if (contacts < 2) checks.add("Wall sample: minor=" + player.minorHorizontalCollision
                            + " sprinting=" + player.isSprinting() + " zDelta=" + (player.getZ() - player.zo));
                    if (player.minorHorizontalCollision) {
                        contacts = 0;
                        return;
                    }
                    if (++contacts > 1) check(!player.isSprinting(), "Dash restarted sprint against a wall");
                    if (contacts < 8) return;
                    check(player.getZ() > start.z + 2.8 && player.getZ() < wall.getZ(), "Forward collision failure");
                    checks.add("Sprint active for " + sprintTicks + " moving ticks, released on disable and stopped at wall with W held");
                    enable("Sprint", false);
                    client.options.keyUp.setDown(false);
                    client.options.keyDown.setDown(true);
                    start = player.position();
                    next(Step.BACK);
                }
                case BACK -> {
                    check(player.input.keyPresses.backward(), "Back key lost");
                    if (ticks < 7) return;
                    check(start.z - player.getZ() > .4 && !player.horizontalCollision, "Could not back away from wall in seven ticks");
                    client.options.keyDown.setDown(false);
                    client.options.keyLeft.setDown(true);
                    start = player.position();
                    next(Step.LEFT);
                }
                case LEFT -> {
                    check(player.input.keyPresses.left(), "Left key lost");
                    if (ticks < 7) return;
                    check(player.getX() - start.x > .4, "Left movement stalled");
                    client.options.keyLeft.setDown(false);
                    client.options.keyRight.setDown(true);
                    start = player.position();
                    next(Step.RIGHT);
                }
                case RIGHT -> {
                    check(player.input.keyPresses.right(), "Right key lost");
                    if (ticks < 8) return;
                    check(start.x - player.getX() > .4, "Right movement stalled");
                    client.options.keyRight.setDown(false);
                    checks.add("S/A/D movement regained after collision");
                    start = player.position();
                    client.options.keyJump.setDown(true);
                    next(Step.JUMP);
                }
                case JUMP -> {
                    client.options.keyJump.setDown(false);
                    if (player.onGround() || player.getY() < start.y + .15) return;
                    next(Step.LAND);
                }
                case LAND -> {
                    if (!player.onGround()) return;
                    check(Math.abs(player.getY() - start.y) < .01, "Jump did not land on original floor");
                    checks.add("Jump and landing");
                    lookForward(player);
                    start = player.position();
                    // All contenders are intentionally left without an eligible target.
                    DashCombat.auraPassiveMobs = false;
                    control("Aim Assist", "aim.targets", AimAssist.PLAYERS_ONLY | AimAssist.UNARMORED);
                    enable("Aim Assist", true);
                    enable("KillAura (Crits)", true);
                    enable("Trigger Bot", true);
                    client.options.keyDown.setDown(true);
                    next(Step.WALK);
                }
                case WALK -> {
                    check(player.input.keyPresses.backward() && player.input.getMoveVector().y < 0, "Held S disappeared");
                    check(!DashRotationController.isActive() && DashRotationController.applicationsThisTick() == 0,
                            "Stale steering without a target");
                    check(player.getZ() < start.z - .01 && !player.horizontalCollision, "Open movement stalled at tick " + ticks);
                    start = player.position();
                    if (ticks == 10) probe(player, Items.SHIELD, InteractionHand.OFF_HAND, true);
                    if (ticks == 30) enable("Trigger Bot", false);
                    if (ticks == 60) enable("KillAura (Crits)", false);
                    if (ticks == 90) enable("Aim Assist", false);
                    if (ticks < 120) return;
                    client.options.keyDown.setDown(false);
                    checks.add("120 consecutive moving ticks while disabling Trigger Bot, KillAura and Aim Assist; No Slow offhand check");
                    next(Step.CROSS_SETUP);
                }
                case CROSS_SETUP -> {
                    // Walk past an offset mob with a clear path. No wall or entity impulse
                    // should be confused with a change to the movement direction.
                    if (ticks < 12) return;
                    lookForward(player);
                    Vec3 origin = player.position();
                    var server = client.getSingleplayerServer();
                    int previousId = pigId;
                    pigId = -1;
                    double offset = pass == 0 ? 1.45 : -1.45;
                    server.execute(() -> {
                        try {
                            var level = server.overworld();
                            var old = level.getEntity(previousId);
                            if (old != null) old.discard();
                            var target = new Pig(EntityType.PIG, level);
                            target.snapTo(origin.x + offset, origin.y, origin.z + 2.15);
                            target.setNoAi(true);
                            target.setInvulnerable(true);
                            if (!level.addFreshEntity(target)) throw new AssertionError("Cannot spawn crossing target");
                            pigId = target.getId();
                        } catch (Throwable problem) { serverError = problem; }
                    });
                    next(Step.CROSS_START);
                }
                case CROSS_START -> {
                    if (pigId < 0 || client.level.getEntity(pigId) == null) return;
                    DashCombat.auraPassiveMobs = true;
                    DashCombat.rotationStyle = RotationStyle.FUN_TIME;
                    control("Trigger Bot", "trigger.targets", 8);
                    control("Trigger Bot", "trigger.style", RotationStyle.FUN_TIME.ordinal());
                    enable("KillAura (Crits)", true);
                    if (pass == 1) enable("Trigger Bot", true);
                    lookForward(player);
                    start = player.position();
                    lastYaw = maximumDrift = maximumStep = 0;
                    trackingTicks = behindTicks = 0;
                    client.options.keyUp.setDown(true);
                    next(Step.CROSS);
                }
                case CROSS -> {
                    var target = client.level.getEntity(pigId);
                    check(target != null && player.input.keyPresses.forward(), "Lost target or forward input");
                    check(player.getZ() > start.z + .01 && !player.horizontalCollision, "Open path stalled or reversed");
                    check(Math.abs(player.getX() - start.x) < .00001, "Unexpected lateral displacement");
                    check(close(player.getYRot(), 0) && close(player.getXRot(), 0), "FunTime turned the user camera");
                    check(!RotationDebug.snapshot().getLast().attacked(), "Off-axis attack during crossing");
                    var rendered = new net.minecraft.client.renderer.entity.state.AvatarRenderState();
                    DashRotationController.poseAvatar(player, rendered, 1F);
                    float yaw = rendered.yRot;
                    if (DashRotationController.applicationsThisTick() == 1) {
                        maximumDrift = Math.max(maximumDrift, Math.abs(yaw));
                        maximumStep = Math.max(maximumStep, Math.abs(yaw - lastYaw));
                        check(maximumDrift <= 12.001F && maximumStep <= 4.001F, "Excessive avatar turn in FunTime");
                        DashRotationController.poseAvatar(player, rendered, .5F);
                        check(close(rendered.yRot, .5F * (lastYaw + yaw)), "Avatar interpolation wrote a second step");
                        check(DashRotationController.owner() == (pass == 0 ? Owner.KILL_AURA : Owner.TRIGGER_BOT),
                                "Wrong owner during crossing");
                        trackingTicks++;
                    }
                    if (player.getZ() > target.getZ() + .65) {
                        check(close(0, yaw), "Turned back toward a passed target");
                        behindTicks++;
                    }
                    start = player.position();
                    lastYaw = yaw;
                    if (behindTicks < 5) return;
                    check(trackingTicks > 0 && maximumDrift > 0, "Tracking was disabled throughout movement");
                    client.options.keyUp.setDown(false);
                    if (pass == 1) enable("Trigger Bot", false);
                    enable("KillAura (Crits)", false);
                    checks.add("FunTime " + (pass == 0 ? "KillAura" : "Trigger Bot + KillAura")
                            + " crossing with W: " + ticks + " ticks, view drift=0, avatar turn=" + maximumDrift
                            + ", peak step=" + maximumStep + ", rear hold=" + behindTicks);
                    if (++pass == 1) { next(Step.CROSS_SETUP); return; }
                    next(Step.PAUSE);
                }
                case PAUSE -> {
                    var samples = RotationDebug.snapshot();
                    check(!samples.isEmpty() && samples.size() <= 200 && samples.stream().allMatch(s -> s.applied() <= 1),
                            "Invalid per-tick history");
                    if (samples.size() < 200 || ticks < 8) return;
                    checks.add("Debug ring 200 samples, no double application");
                    PauseManager.pause(client);
                    check(SaveMode.isPaused() && !DashRotationController.isActive(), "Pause cleanup");
                    probe(player, Items.APPLE, InteractionHand.MAIN_HAND, false);
                    client.setScreen(null);
                    next(Step.DISCONNECT);
                    client.disconnectFromWorld(Component.literal("Isolated rotation reconnect"));
                }
                case REOPEN -> {
                    if (ticks < 10) return;
                    check(SaveMode.isPaused() && !DashRotationController.isActive(), "Unexpected resume or stale owner");
                    checks.add("Pause suppresses No Slow, disconnect/reconnect cleared rotation");
                    finish(client, null);
                }
                default -> throw new AssertionError("Unexpected state " + step);
            }
        } catch (Throwable problem) {
            finish(client, problem);
        }
    }

    private void exerciseNoSlow(Minecraft client) throws Exception {
        // Dev runtime uses Mojang names. Call the transformed vanilla method, not the production helper in isolation.
        modify = LocalPlayer.class.getDeclaredMethod("modifyInput", Vec2.class);
        modify.setAccessible(true);
        check(NoSlow.settings().equals(new NoSlow.Settings(false, true, true, true)), "Incorrect defaults");
        var noSlow = module("No Slow");
        check(noSlow.category().equals("Utility") && DashModuleBindings.bindingFor(noSlow.id()) != null, "Utility or binding");
        var controls = DashModuleSettings.controls(noSlow);
        check(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.TOGGLE).count() >= 3, "No Slow controls missing");
        for (var control : controls) {
            if (control.kind() != DashModuleSettings.Kind.TOGGLE) continue;
            boolean old = control.bool();
            check(control.setValue(!old) && control.bool() != old && control.setValue(old), "Broken setting " + control.id());
        }
        var player = client.player;
        ItemStack main = player.getMainHandItem(), off = player.getOffhandItem();
        try {
            probe(player, Items.APPLE, InteractionHand.MAIN_HAND, false);
            enable("No Slow", true);
            for (int mask = 0; mask < 8; mask++) {
                check(NoSlow.update(new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0)),
                        "Cannot apply No Slow mask " + mask);
                for (var hand : InteractionHand.values()) {
                    probe(player, Items.APPLE, hand, (mask & 1) != 0);
                    probe(player, Items.POTION, hand, (mask & 2) != 0);
                    probe(player, Items.SHIELD, hand, (mask & 4) != 0);
                }
            }
        } finally {
            player.stopUsingItem();
            player.setItemInHand(InteractionHand.MAIN_HAND, main);
            player.setItemInHand(InteractionHand.OFF_HAND, off);
        }
        checks.add("LocalPlayer.modifyInput: all 8 options x 2 hands x 3 classes, release and no stacking");
        check(NoSlow.update(SAVED), "Prepare settings");
        DashProfiles.manage(client, "save", "RotationQA");
        check(NoSlow.update(new NoSlow.Settings(false, false, true, false)), "Disturb settings");
        DashProfiles.manage(client, "load", "RotationQA");
        check(NoSlow.settings().equals(SAVED), "No Slow profile failed to restore");
        checks.add("No Slow dashboard, keybind and profile roundtrip");
    }

    private void probe(LocalPlayer player, Item item, InteractionHand hand, boolean enabled) throws Exception {
        ItemStack stack = new ItemStack(item);
        player.setItemInHand(hand, stack);
        player.startUsingItem(hand);
        check(player.isUsingItem() && player.getUsedItemHand() == hand && player.getUseItem().is(item), "No active " + item);
        float original = stack.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).speedMultiplier();
        check(original > 0 && original < 1, "Item needs real slowdown: " + item);
        float expected = .98F * (enabled ? 1 : original);
        for (int i = 0; i < 2; i++) {
            Vec2 actual = (Vec2) modify.invoke(player, new Vec2(0, 1));
            check(close(actual.x, 0) && close(actual.y, expected),
                    item + " " + hand + " expected " + expected + " got " + actual.y);
        }
        check(((Vec2) modify.invoke(player, Vec2.ZERO)).lengthSquared() == 0, "Movement created from rest");
        player.stopUsingItem();
        check(!player.isUsingItem() && close(((Vec2) modify.invoke(player, new Vec2(0, 1))).y, .98F),
                "Residual slowdown or boost");
        player.setItemInHand(hand, ItemStack.EMPTY);
    }

    private DashClientClient.DashboardModule module(String id) {
        var modules = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals(id)).toList();
        check(modules.size() == 1, "Missing or duplicate module: " + id);
        return modules.getFirst();
    }

    private void enable(String id, boolean value) {
        var module = module(id);
        if (module.enabled().getAsBoolean() != value) module.toggle().run();
        check(module.enabled().getAsBoolean() == value, "Could not toggle " + id);
    }

    private void control(String module, String id, Object value) {
        var control = DashModuleSettings.controls(module(module)).stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
        check(control.setValue(value), "Rejected " + id);
    }

    private static boolean close(float a, float b) { return Math.abs(a - b) < .00001F; }
    private static void lookForward(LocalPlayer p) {
        p.setYRot(0); p.yRotO = 0;
        p.setXRot(0); p.xRotO = 0;
    }

    private void check(boolean success, String message) {
        assertions++;
        if (!success) throw new AssertionError(message);
    }

    private void next(Step value) {
        LogUtils.getLogger().info("DASH_ROTATION_QA {} -> {} after {} ticks", step, value, ticks);
        step = value;
        ticks = 0;
    }

    private void finish(Minecraft client, Throwable failure) {
        if (finished) return;
        finished = true;
        if (failure != null) LogUtils.getLogger().error("DASH_ROTATION_QA failed at {}", step, failure);
        try {
            Files.writeString(FIXTURE.resolve(RESTART ? "restart-result.txt" : "result.txt"), "success=" + (failure == null)
                    + "\nstep=" + step + "\nassertions=" + assertions + "\n" + String.join("\n", checks)
                    + "\nfailure=" + failure + "\n");
        } catch (Exception reportFailure) {
            reportFailure.printStackTrace();
        }
        client.stop();
    }
}
