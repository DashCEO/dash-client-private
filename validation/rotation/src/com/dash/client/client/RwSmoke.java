package com.dash.client.client;

import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.DashRotationController.Owner;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.mojang.authlib.GameProfile;
import dashmodulesmoke.mixin.RwMouseAccessor;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

/** Test-only client fixture, loaded by rw.init.gradle exclusively in a new, private flat world. */
public final class RwSmoke implements ClientModInitializer {
    private static final String PREFIX = "RW_SMOKE ";
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(12);
    private static final boolean HUD_ONLY = Boolean.getBoolean("dash.rw.hudOnly");
    private static final boolean FOCUS_ONLY = Boolean.getBoolean("dash.rw.focus");
    private static final boolean HUD = HUD_ONLY || Boolean.getBoolean("dash.rw.hud");
    private java.lang.reflect.Method hud;
    private RwSprintSmoke sprint;
    private final List<EmbeddedChannel> channels = new ArrayList<>();
    private ServerPlayer target, next;
    private Vec3 anchor;
    private boolean requested, finished;
    private int phase, ticks, hits, badHits, lastHit, movingTicks;
    private float lastYaw, lastPitch, previousHp;
    private double peak;
    private int oldMode;
    private Vec3 walkStart;
    private double strafeDistance;
    private static boolean watching;
    private int wrongUpdate, missedPriorRay, audited;
    private static volatile int resolved, damaged, serverRayOutside, outsidePose;
    private static volatile float largestLoss;

    public static void observeDamage(ServerPlayer actor, ServerPlayer target, float before) {
        if (!actor.level().getServer().isSingleplayer()) return;
        RwSprintSmoke.observeDamage(actor, target, before);
        resolved++;
        Vec3 from = actor.getEyePosition();
        if (!target.getBoundingBox().contains(from) && target.getBoundingBox().clip(from,
                from.add(actor.getViewVector(1).scale(3))).isEmpty()) serverRayOutside++;
        // ServerPlayer.getViewVector uses the model head. Check the actual movement
        // yaw separately since the head may update on a different simulation tick.
        Vec3 pose = Vec3.directionFromRotation(actor.getXRot(), actor.getYRot());
        if (!target.getBoundingBox().contains(from)
                && target.getBoundingBox().clip(from, from.add(pose.scale(3))).isEmpty()) outsidePose++;
        if (before > target.getHealth()) damaged++;
        largestLoss = Math.max(largestLoss, before - target.getHealth());
    }

    private void audit(String stage) {
        System.out.println(PREFIX + "AUDIT " + stage + " rw=" + audited + " unsynced=" + wrongUpdate
                + " priorRayOutside=" + missedPriorRay + " serverCalls=" + resolved + " hpDrops=" + damaged
                + " outsideHead=" + serverRayOutside + " outsidePose=" + outsidePose + " maxLoss=" + largestLoss);
        require(wrongUpdate == 0 && missedPriorRay == 0, "attack before vanilla movement");
    }
    private static int frames;
    private static float expectedYaw, expectedPitch;
    private static double frameDrift;
    private final float[] referenceYaw = new float[15], referencePitch = new float[15];

    public static void observeFrame(net.minecraft.client.Camera camera) {
        RwSprintSmoke.observeFrame(camera);
        if (!watching || camera.entity() != Minecraft.getInstance().player) return;
        frames++;
        frameDrift = Math.max(frameDrift, Math.hypot(Mth.wrapDegrees(camera.yRot() - expectedYaw),
                camera.xRot() - expectedPitch));
    }

    static void mouse(Minecraft mc, double x, double y) {
        var m = (RwMouseAccessor) mc.mouseHandler;
        m.dashRw$dx(x);
        m.dashRw$dy(y);
        m.dashRw$turn(.01);
        m.dashRw$dx(0);
        m.dashRw$dy(0);
    }

    private void trace(Minecraft mc, int i, boolean record) {
        mouse(mc, (i % 4 - 1) * 6, (i % 5 - 2) * 3);
        if (record) {
            referenceYaw[i] = mc.player.getYRot();
            referencePitch[i] = mc.player.getXRot();
        } else {
            expectedYaw = referenceYaw[i];
            expectedPitch = referencePitch[i];
            require(Math.abs(Mth.wrapDegrees(DashRotationController.cameraYaw() - expectedYaw)) < .001
                    && Math.abs(DashRotationController.cameraPitch() - expectedPitch) < .001, "mouse trace " + i);
        }
    }

    @Override public void onInitializeClient() {
        require(System.getProperty("dash.rw.test") != null, "isolated QA directory required");
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (phase >= 17) {
                if (phase == 17 && sprint != null && level.isClientSide() && player == Minecraft.getInstance().player)
                    sprint.observeAttack(Minecraft.getInstance().player, entity);
                return InteractionResult.PASS;
            }
            if (level.isClientSide() && player == Minecraft.getInstance().player && blocked && next != null
                    && entity.getId() == next.getId()) interveningHits++;
            if (level.isClientSide() && player == Minecraft.getInstance().player && target != null
                    && entity.getId() == target.getId()) {
                if (cancelNext) {
                    cancelNext = false;
                    cancelled = true;
                    return InteractionResult.FAIL;
                }
                hits++;
                if (TriggerBot.settings().rotationStyle() == RotationStyle.RW) {
                    Vec3 eye = player.getEyePosition(1.0F);
                    var probe = (dashmodulesmoke.mixin.RwLocalProbe) player;
                    audited++;
                    if (Math.abs(Mth.wrapDegrees(probe.dashTest$sentYaw() - player.getYRot())) > .0001
                            || Math.abs(probe.dashTest$sentPitch() - player.getXRot()) > .0001) wrongUpdate++;
                    Vec3 last = Vec3.directionFromRotation(probe.dashTest$sentPitch(), probe.dashTest$sentYaw());
                    if (!entity.getBoundingBox().contains(eye) && entity.getBoundingBox().clip(eye,
                            eye.add(last.scale(3))).isEmpty()) missedPriorRay++;
                    if (!DashRotationController.rwReady(Minecraft.getInstance().player, (LivingEntity) entity)
                            || entity.getBoundingBox().clip(eye, eye.add(player.getViewVector(1).scale(3))).isEmpty()
                            || !CombatAttackFilters.DEFAULTS.hasClearPath(player, eye, entity.getEyePosition())) badHits++;
                }
            }
            return InteractionResult.PASS;
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft mc) {
        if (finished) return;
        try {
            require(System.nanoTime() < deadline, "timeout phase=" + phase + " ticks=" + ticks);
            if (!requested && mc.screen instanceof AccessibilityOnboardingScreen) {
                mc.options.onboardingAccessibilityFinished();
                mc.setScreen(new TitleScreen());
            }
            if (!requested && mc.screen instanceof TitleScreen && mc.getOverlay() == null) {
                require(mc.gameDirectory.getCanonicalFile().equals(
                        new File(System.getProperty("dash.rw.test")).getCanonicalFile()), "wrong game directory");
                requested = true;
                mc.options.pauseOnLostFocus = false;
                // Peaceful still allows wandering animals to bump the player off the
                // control line. Limit these rules to this newly created QA level.
                var rules = new GameRules(FeatureFlags.DEFAULT_FLAGS);
                rules.set(GameRules.SPAWN_MOBS, false, null);
                rules.set(GameRules.SPAWN_WANDERING_TRADERS, false, null);
                mc.createWorldOpenFlows().createFreshLevel("rw-" + System.nanoTime(),
                        new LevelSettings("RW Test", GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                                true, rules, WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1810L, false, false), WorldPresets::createFlatWorldDimensions, mc.screen);
                return;
            }
            if (mc.player == null || mc.level == null || mc.getOverlay() != null || mc.screen != null) return;
            require(requested && mc.getSingleplayerServer() != null && mc.getConnection() != null
                    && mc.getConnection().getConnection().isMemoryConnection(), "local integrated server only");
            ((RwMouseAccessor) mc.mouseHandler).dashRw$setGrabbed(true);
            ticks++;
            switch (phase) {
                case 0 -> prepare(mc);
                case 1 -> start(mc);
                case 2 -> stationary(mc);
                case 3 -> moving(mc);
                case 4 -> retreat(mc);
                case 5 -> occlusion(mc);
                case 6 -> disable(mc);
                case 7 -> switchTarget(mc);
                case 8 -> existingModes(mc);
                case 9 -> strafe(mc);
                case 10 -> lookAway(mc);
                case 11 -> forward(mc);
                case 12 -> jumpWalk(mc);
                case 13 -> hurdle(mc);
                case 14 -> cancellation(mc);
                case 15 -> quota(mc);
                case 16 -> piercing(mc);
                case 17 -> sprint(mc);
                case 18 -> hud(mc);
                default -> throw new AssertionError("invalid stage");
            }
        } catch (Exception | LinkageError | AssertionError error) {
            System.err.println(PREFIX + "FAIL stage=" + phase + " tick=" + ticks + " " + error);
            error.printStackTrace();
            finish(mc);
        }
    }

    private void prepare(Minecraft mc) throws Exception {
        if (ticks < 25) return;
        TriggerBot.disable();
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        var trigger = DashClientClient.dashboardModules().stream()
                .filter(m -> m.id().equals("Trigger Bot")).findFirst().orElseThrow();
        var aura = DashClientClient.dashboardModules().stream()
                .filter(m -> m.id().equals("KillAura (Crits)")).findFirst().orElseThrow();
        var choice = DashModuleSettings.controls(trigger).stream().filter(c -> c.id().equals("trigger.style")).findFirst().orElseThrow();
        require(choice.options().size() == 7 && choice.options().get(6).equals("RW") && choice.setValue(6), "Trigger style");
        require(DashModuleSettings.controls(trigger).stream().noneMatch(c -> c.id().equals("trigger.silent")), "silent RW UI");
        var slider = DashModuleSettings.controls(trigger).stream().filter(c -> c.id().equals("trigger.hitChance")).findFirst().orElseThrow();
        require(TriggerBot.settings().hitChance() == 100 && slider.setValue(90), "slider default or update");
        TriggerBot.loadSettings();
        require(TriggerBot.settings().hitChance() == 90, "persist hit chance");
        var combat = DashModuleSettings.controls(aura).stream().filter(c -> c.id().equals("combat.style")).findFirst().orElseThrow();
        require(combat.options().equals(java.util.List.of("Advanced", "Vulcan")), "RW in KillAura");
        require(choice.setValue(2) && DashModuleSettings.controls(trigger).stream()
                .anyMatch(c -> c.id().equals("trigger.silent")), "silent setting did not return");
        require(TriggerBot.settings().hitChance() == 90 && DashModuleSettings.controls(trigger).stream()
                .noneMatch(c -> c.id().equals("trigger.hitChance")), "slider isolation");
        configure(RotationStyle.RW);
        TriggerBot.loadSettings();
        require(TriggerBot.settings().rotationStyle() == RotationStyle.RW, "config round trip");
        var server = mc.getSingleplayerServer();
        server.submit(() -> {
            var player = server.getPlayerList().getPlayer(mc.player.getUUID());
            anchor = player.position();
            target = spawn(mc, "RwLocalTarget", anchor.add(0, 0, 2.42));
            next = spawn(mc, "RwLocalSecond", anchor.add(-6, 0, 0));
            player.getInventory().setItem(player.getInventory().getSelectedSlot(), new ItemStack(Items.STONE_SWORD));
            player.inventoryMenu.broadcastFullState();
        }).get(10, TimeUnit.SECONDS);
        pass("ClickGUI 7/6 styles, silent toggle, persisted RW");
        advance();
    }

    private ServerPlayer spawn(Minecraft mc, String name, Vec3 position) {
        var server = mc.getSingleplayerServer();
        var profile = new GameProfile(UUID.randomUUID(), name);
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var connection = new Connection(PacketFlow.SERVERBOUND);
        channels.add(new EmbeddedChannel(connection));
        var entity = new ServerPlayer(server, server.overworld(), profile, cookie.clientInformation());
        server.getPlayerList().placeNewPlayer(connection, entity, cookie);
        entity.setPos(position);
        entity.setNoGravity(true);
        entity.getAttribute(Attributes.MAX_HEALTH).setBaseValue(600);
        entity.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
        entity.setHealth(600);
        return entity;
    }

    private void start(Minecraft mc) throws Exception {
        if (ticks == 39) pose(mc, -19, 6);
        if (ticks >= 40 && ticks < 55) trace(mc, ticks - 40, true);
        if (ticks < 70) return; // Let normal spawn protection expire.
        require(mc.level.getEntity(target.getId()) != null, "target missing");
        if (HUD_ONLY || FOCUS_ONLY) {
            phase = HUD_ONLY ? 18 : 17;
            ticks = 0;
            return;
        }
        previousHp = health(mc);
        pose(mc, -19, 6);
        expectedYaw = -19;
        expectedPitch = 6;
        watching = true;
        TriggerBot.toggle();
        require(TriggerBot.isEnabled(), "disabled");
        advance();
    }

    private void measure(Minecraft mc) {
        float y = mc.player.getYRot(), p = mc.player.getXRot();
        double delta = Math.hypot(Mth.wrapDegrees(y - lastYaw), p - lastPitch);
        peak = Math.max(peak, delta);
        require(delta <= 38.001 && Float.isFinite(p) && Math.abs(p) <= 90, "unbounded or double step " + delta);
        if (DashRotationController.owns(Owner.TRIGGER_BOT)) {
            require(DashRotationController.isActive(), "manual camera lost");
            LivingEntity clientTarget = (LivingEntity) mc.level.getEntity(target.getId());
            DashRotationController.updateTarget(mc, Owner.TRIGGER_BOT, clientTarget, RotationStyle.RW,
                    true, true, 3, hits);
            DashRotationController.tick(mc, Owner.TRIGGER_BOT);
            require(y == mc.player.getYRot() && p == mc.player.getXRot(), "rotation replayed in one tick");
        }
        lastYaw = y;
        lastPitch = p;
    }

    private void stationary(Minecraft mc) throws Exception {
        measure(mc);
        if (ticks >= 20 && ticks < 35) trace(mc, ticks - 20, false);
        if (ticks < 65) return;
        float hp = health(mc);
        require(hits >= 2 && hp < previousHp && badHits == 0, "stationary hits=" + hits + " hp=" + hp + " bad=" + badHits);
        audit("stationary");
        pass("stationary hits=" + hits + " hp=" + previousHp + "->" + hp + " peak=" + peak);
        peak = 0;
        lastHit = hits;
        previousHp = hp;
        advance();
    }

    private void moving(Minecraft mc) throws Exception {
        measure(mc);
        if (ticks <= 130) {
            var clientTarget = mc.level.getEntity(target.getId());
            if (Math.abs(clientTarget.getX() - anchor.x) > .38) ++movingTicks;
            move(mc, .95 * (Math.abs((ticks % 28) - 14) / 7. - 1), 2.4);
            return;
        }
        float hp = health(mc);
        require(movingTicks > 30 && hits - lastHit >= 3 && hp < previousHp && badHits == 0,
                "moving hit=" + (hits - lastHit) + " hp=" + hp + " bad=" + badHits + " lateral=" + movingTicks);
        audit("moving");
        require(damaged == resolved && resolved == hits, "sword attacks without HP loss");
        pass("moving hits=" + (hits - lastHit) + " hp=" + previousHp + "->" + hp
                + " peak=" + peak + " lateralTicks=" + movingTicks + " invalid=" + badHits);
        watching = false;
        require(frames > 10 && frameDrift < .002, "first person frames=" + frames + " drift=" + frameDrift);
        pass("manual mouse vs vanilla, rendered frames=" + frames + " maxDrift=" + frameDrift);
        move(mc, 0, 3.37);
        advance();
    }

    private void retreat(Minecraft mc) throws Exception {
        if (ticks == 10) {
            var entity = (LivingEntity) mc.level.getEntity(target.getId());
            require(entity.getBoundingBox().distanceToSqr(mc.player.getEyePosition()) > 9, "still within reach");
            require(DashRotationController.rwFocus(entity) >= .1 && DashRotationController.owns(Owner.TRIGGER_BOT),
                    "lost nearby retreating target");
            lastHit = hits;
            previousHp = health(mc);
        }
        if (ticks < 32) return;
        require(hits == lastHit && health(mc) == previousHp, "hit outside reach");
        pass("retained target without extending melee range");
        wall(mc, true);
        move(mc, 0, 2.42);
        advance();
    }

    private void occlusion(Minecraft mc) throws Exception {
        if (ticks < 32) return;
        require(hits == lastHit && !DashRotationController.owns(Owner.TRIGGER_BOT), "wall");
        wall(mc, false);
        pass("blocked target released, no hits through wall");
        advance();
    }

    private void disable(Minecraft mc) {
        if (ticks == 30) {
            require(hits > lastHit && badHits == 0, "failed to recover when target visible");
            TriggerBot.disable();
            require(!DashRotationController.owns(Owner.TRIGGER_BOT), "owner not released");
            pose(mc, 74, 18);
            lastHit = hits;
        }
        if (ticks < 46) return;
        require(mc.player.getYRot() == 74 && mc.player.getXRot() == 18 && lastHit == hits, "manual camera");
        pass("re-acquisition, disable, manual camera");
        advance();
    }

    private void switchTarget(Minecraft mc) throws Exception {
        if (ticks == 1) {
            pose(mc, 28, 8);
            TriggerBot.toggle();
        }
        if (ticks == 24) {
            require(hits > lastHit && DashRotationController.owns(Owner.TRIGGER_BOT), "first target lost");
            mc.getSingleplayerServer().submit(() -> {
                target.setPos(anchor.add(0, 0, 5));
                next.setPos(anchor.add(-1.9, 0, 1.2));
            }).get(10, TimeUnit.SECONDS);
            var swap = target;
            target = next;
            next = swap;
            lastHit = hits;
            previousHp = health(mc);
        }
        if (ticks < 66) return;
        require(hits > lastHit && badHits == 0 && health(mc) < previousHp, "second target");
        require(DashRotationController.rwFocus((LivingEntity) mc.level.getEntity(next.getId())) == 0,
                "stale focus");
        pass("target switch hp=" + previousHp + "->" + health(mc));
        TriggerBot.disable();
        move(mc, 0, 2.42);
        advance();
    }

    private void existingModes(Minecraft mc) throws Exception {
        var style = RotationStyle.AURA_STYLES.get(oldMode);
        if (ticks == 1) {
            configure(style);
            pose(mc, 5, 12);
            lastHit = hits;
            previousHp = health(mc);
            TriggerBot.toggle();
        }
        if (ticks < 28) return;
        if (hits <= lastHit || health(mc) >= previousHp) {
            require(ticks < 95, "regression " + style);
            return;
        }
        TriggerBot.disable();
        require(!DashRotationController.owns(Owner.TRIGGER_BOT), "stale owner " + style);
        pass("existing " + style);
        ticks = 0;
        if (++oldMode == RotationStyle.AURA_STYLES.size()) advance();
    }

    private void strafe(Minecraft mc) {
        if (ticks == 1) {
            configure(RotationStyle.RW);
            pose(mc, 0, 10);
            TriggerBot.toggle();
            lastHit = hits;
        }
        if (ticks == 9) {
            walkStart = mc.player.position();
            mc.options.keyRight.setDown(true);
        }
        if (ticks > 9 && ticks <= 15) {
            require(mc.options.keyRight.isDown() && DashRotationController.owns(Owner.TRIGGER_BOT), "right input lost");
            strafeDistance = mc.player.position().subtract(walkStart).horizontalDistance();
        }
        if (ticks == 15) {
            require(strafeDistance > .38, "no strafe movement");
            mc.options.keyRight.setDown(false);
            mc.options.keyLeft.setDown(true);
        }
        if (ticks > 15 && ticks <= 21) require(mc.options.keyLeft.isDown(), "left input lost");
        if (ticks == 21) mc.options.keyLeft.setDown(false);
        if (ticks == 32) {
            double end = mc.player.position().subtract(walkStart).horizontalDistance();
            require(end < strafeDistance && hits > lastHit && badHits == 0, "reversal during RW");
            pass("moving player D/A distance=" + strafeDistance + " finalOffset=" + end);
            advance();
        }
    }

    private void lookAway(Minecraft mc) throws Exception {
        if (ticks == 1) {
            require(DashRotationController.isActive(), "no RW prior to turn");
            mouse(mc, 960, 0);
            lastHit = hits;
        }
        if (ticks >= 5 && ticks <= 27) {
            var field = TriggerBot.class.getDeclaredField("rotationTarget");
            field.setAccessible(true);
            require(hits == lastHit && !DashRotationController.owns(Owner.TRIGGER_BOT)
                    && field.get(null) == mc.level.getEntity(target.getId()), "offscreen attack or forgotten target");
        }
        if (ticks == 14) pose(mc, 0, -84);
        if (ticks == 27) pose(mc, 24, 4);
        var alt = com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM.getOrCreate(org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_ALT);
        if (ticks == 55) {
            require(hits > lastHit && DashRotationController.isActive(), "reacquisition");
            lastHit = hits;
            net.minecraft.client.KeyMapping.set(alt, true);
            net.minecraft.client.KeyMapping.click(alt);
            require(Freelook.isActive(mc), "ALT key");
        }
        if (ticks == 73) {
            require(hits == lastHit && !DashRotationController.isActive() && Freelook.isActive(mc), "ALT pause");
            net.minecraft.client.KeyMapping.set(alt, false);
        }
        if (ticks == 97) {
            require(hits > lastHit && DashRotationController.isActive(), "ALT resume");
            pass("horizontal/vertical out of frame, retained entity, resume, ALT");
            mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
            lastHit = hits;
        }
        if (ticks == 116) {
            require(hits == lastHit && !DashRotationController.isActive(), "mirrored F5");
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
        if (ticks == 140) {
            require(hits > lastHit && DashRotationController.isActive(), "manual F5 return");
            pass("F5 front pause and return");
            advance();
        }
    }

    private void verifyCollisionAngles(Minecraft mc) {
        var player = mc.player;
        var probe = (dashmodulesmoke.mixin.RwLocalProbe) player;
        float yaw = DashRotationController.viewYaw(player, player.getYRot()) * (float) (Math.PI / 180);
        double sin = Mth.sin(yaw), cos = Mth.cos(yaw);
        double dx = player.xxa * cos - player.zza * sin, dz = player.zza * cos + player.xxa * sin;
        Vec3 heading = new Vec3(dx, 0, dz);
        require(!probe.dashTest$minor(Vec3.ZERO) && !probe.dashTest$minor(heading.scale(-1))
                && probe.dashTest$minor(heading.yRot((float) Math.toRadians(7)))
                && !probe.dashTest$minor(heading.yRot((float) Math.toRadians(9))), "collision threshold");
        int overflow = 0;
        for (int i = 1; i <= 512; ++i) {
            Vec3 actual = heading.scale(.04 + i * .001);
            double normalized = heading.dot(actual) / Math.sqrt(heading.lengthSqr() * actual.lengthSqr());
            if (normalized > 1) overflow++;
            require(probe.dashTest$minor(actual), "collinear step " + normalized);
        }
        require(overflow > 0, "roundoff case not exercised");
        pass("512 collinear steps, rounded above one=" + overflow + ", 7 and 9 degrees, reverse, zero");
    }

    private void forward(Minecraft mc) throws Exception {
        if (ticks == 1) {
            walkStart = mc.player.position();
            mc.options.keyUp.setDown(true);
        }
        if (ticks == 6) {
            mc.options.keyUp.setDown(false);
            Vec3 step = mc.player.position().subtract(walkStart);
            double angle = Math.toDegrees(Math.atan2(-step.x, step.z));
            require(step.horizontalDistance() > .2 && Math.abs(angle - 24) < 1 && DashRotationController.isActive(),
                    "W direction=" + angle + " displacement=" + step);
            boolean aligned = ((dashmodulesmoke.mixin.RwLocalProbe) mc.player).dashTest$minor(step);
            System.out.println(PREFIX + "AUDIT W heading=" + angle + " player=" + mc.player.getYRot()
                    + " alignedCollision=" + aligned);
            require(aligned, "W and collision directions differ");
            verifyCollisionAngles(mc);
            pass("W follows manual yaw 24, actual=" + angle);
            TriggerBot.disable();
        }
        if (ticks == 20) advance();
    }

    private final String[] compatible = {"Sprint", "KillAura (Crits)", "Aim Assist", "PvP 1.8", "No Slow", "Critical Assist", "Packet Fly"};
    private int jumps, movingWithRw, groundedSprint, startCalls, startDamaged;
    private boolean wasGrounded;
    private int startOutsidePose;
    private double normalSpeed;
    private int runs;
    private void companions(boolean on) {
        for (var id : compatible) {
            var module = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
            if (module.enabled().getAsBoolean() != on) module.toggle().run();
            require(module.enabled().getAsBoolean() == on, id);
        }
    }

    private void jumpWalk(Minecraft mc) throws Exception {
        var meLocal = mc.player;
        if (ticks == 1) {
            pose(mc, 0, 9);
            mc.options.autoJump().set(false);
            anchor = meLocal.position();
            var server = mc.getSingleplayerServer();
            server.submit(() -> {
                var me = server.getPlayerList().getPlayer(meLocal.getUUID());
                if (runs == 0) normalSpeed = me.getAttribute(Attributes.ATTACK_SPEED).getBaseValue();
                // Reproduce a 1.76 attack-speed netherite sword only on the isolated fixture.
                me.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(4.16);
                me.getInventory().setItem(me.getInventory().getSelectedSlot(), new ItemStack(Items.NETHERITE_SWORD));
                me.inventoryMenu.broadcastFullState();
                next.setPos(anchor.add(-8, 0, 0));
            }).get(10, TimeUnit.SECONDS);
            move(mc, 1.08, 2.35);
            require(TriggerBot.update(new TriggerBot.Settings(true, RotationStyle.RW, true,
                    DashCombat.SortMode.NEAREST, 3, 90, true, false, false, false, true,
                    true, true, false, CombatAttackFilters.DEFAULTS, true, 0, false, 100)), "SMART settings");
            TriggerBot.toggle();
            companions(true);
        }
        if (ticks == 12) {
            require(meLocal.getMainHandItem().is(Items.NETHERITE_SWORD)
                    && Math.abs(meLocal.getAttributeValue(Attributes.ATTACK_SPEED) - 1.76) < .0001, "weapon speed");
            walkStart = meLocal.position();
            startOutsidePose = outsidePose;
            wasGrounded = meLocal.onGround();
            mc.options.keyUp.setDown(true);
            mc.options.keyJump.setDown(true);
            lastHit = hits;
            startCalls = resolved;
            startDamaged = damaged;
        }
        if (ticks > 12 && ticks <= 83) {
            Vec3 step = meLocal.position().subtract(walkStart);
            require(mc.options.keyUp.isDown() && mc.options.keyJump.isDown()
                    && meLocal.input.keyPresses.forward() && meLocal.input.keyPresses.jump(), "jump or W released");
            if (wasGrounded && !meLocal.onGround() && meLocal.getDeltaMovement().y > 0) jumps++;
            wasGrounded = meLocal.onGround();
            if (meLocal.onGround() && meLocal.isSprinting()) groundedSprint++;
            if (DashRotationController.owns(Owner.TRIGGER_BOT)) movingWithRw++;
            require(!DashRotationController.owns(Owner.KILL_AURA), "two owners");
            require(Math.abs(step.x) < .05, "sideways drift " + step.x);
            move(mc, 1.08, step.z + 2.55);
            if (ticks == 83) {
                mc.options.keyUp.setDown(false);
                mc.options.keyJump.setDown(false);
                companions(false);
                TriggerBot.disable();
                System.out.println(PREFIX + "AUDIT jumpWalk blocks=" + step.z + " jumps=" + jumps
                        + " rwTicks=" + movingWithRw + " onGroundSprint=" + groundedSprint + " hits=" + (hits - lastHit));
                require(jumps >= 5 && movingWithRw >= 50 && step.z > 15 && groundedSprint > 0 && hits > lastHit,
                        "jumpWalk");
            }
        }
        if (ticks == 104) {
            audit("jumpWalk");
            System.out.println(PREFIX + "AUDIT netherite 1.76 serverCalls=" + (resolved - startCalls)
                    + " hpDrops=" + (damaged - startDamaged) + " outsidePose=" + (outsidePose - startOutsidePose));
            require(resolved - startCalls >= 2 && damaged - startDamaged == resolved - startCalls
                    && !DashRotationController.isActive(), "jump damage or release");
            pass("W + Space, auto sprint, SMART, No Slow, Aim Assist, KillAura, PvP 1.8, Critical Assist, Packet Fly");
            if (++runs < 3) {
                // Shift the second and third starts relative to the entity interpolation cycle.
                ticks = -runs;
                jumps = movingWithRw = groundedSprint = 0;
                mc.getSingleplayerServer().submit(() -> {
                    var me = mc.getSingleplayerServer().getPlayerList().getPlayer(meLocal.getUUID());
                    me.connection.teleport(anchor.x, anchor.y, anchor.z, 0, 9);
                }).get(10, TimeUnit.SECONDS);
                return;
            }
            configure(RotationStyle.RW);
            var server = mc.getSingleplayerServer();
            server.submit(() -> {
                var me = server.getPlayerList().getPlayer(mc.player.getUUID());
                me.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(normalSpeed);
                me.getInventory().setItem(me.getInventory().getSelectedSlot(), ItemStack.EMPTY);
                me.inventoryMenu.broadcastFullState();
                anchor = me.position();
                target.setHealth(600);
                target.setPos(anchor.add(0, 0, 2.4));
                next.setPos(anchor.add(5, 0, 5));
            }).get(10, TimeUnit.SECONDS);
            pose(mc, -14, 4);
        }
        if (ticks == 123) advance();
    }

    private boolean autoJump, touchedWall, cancelNext, cancelled;
    private double apex;
    private int obstacleOwnerTicks;

    private void hurdle(Minecraft mc) throws Exception {
        var server = mc.getSingleplayerServer();
        var player = mc.player;
        if (ticks == 1) {
            mc.options.autoJump().set(autoJump);
            apex = 0;
            obstacleOwnerTicks = 0;
            anchor = new Vec3(Math.floor(player.getX()) + .5, player.getY(), Math.floor(player.getZ()) + 2.5);
            server.submit(() -> {
                var me = server.getPlayerList().getPlayer(player.getUUID());
                me.connection.teleport(anchor.x, anchor.y, anchor.z, -18, 6);
                for (int x = -1; x <= 1; ++x) for (int z = 2; z <= 3; ++z) {
                    server.overworld().setBlockAndUpdate(BlockPos.containing(anchor).offset(x, 0, z),
                            Blocks.STONE.defaultBlockState());
                }
                target.setPos(anchor.add(1.15, 1, 2.45));
                next.setPos(anchor.add(-7, 0, 0));
            }).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 10) TriggerBot.toggle();
        if (ticks == 20) {
            require(DashRotationController.isActive(), "RW before server correction");
            server.submit(() -> server.getPlayerList().getPlayer(player.getUUID()).connection
                    .teleport(anchor.x + .12, anchor.y, anchor.z, 0, 5)).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 28) {
            require(Math.abs(DashRotationController.viewYaw(player, player.getYRot())) < .001
                    && Math.abs(DashRotationController.viewPitch(player, player.getXRot()) - 5) < .001
                    && Math.abs(player.getX() - anchor.x - .12) < .002, "server correction overwritten");
            walkStart = player.position();
            mc.options.keyUp.setDown(true);
        }
        if (ticks > 28 && ticks <= 66) {
            Vec3 step = player.position().subtract(walkStart);
            if (DashRotationController.owns(Owner.TRIGGER_BOT)) obstacleOwnerTicks++;
            if (player.horizontalCollision) touchedWall = true;
            require(player.input.keyPresses.forward() && Math.abs(step.x) < .025, "W drift or loss at wall " + step);
            if (!autoJump && ticks == 39) {
                require(touchedWall && step.z < 1.3 && player.onGround(), "second control required at step " + step);
                mc.options.keyJump.setDown(true);
            }
            if (!autoJump && ticks == 42) mc.options.keyJump.setDown(false);
            apex = Math.max(apex, step.y);
            moveToSide(mc, step.z);
            if (ticks == 66) {
                mc.options.keyUp.setDown(false);
                TriggerBot.disable();
                // Two blocks end 3.5 blocks from the initial center. Require the entire player to clear them.
                require(apex >= 1 && step.z > 3.5 + player.getBbWidth() / 2 && obstacleOwnerTicks >= 14,
                        "hurdle auto=" + autoJump + " apex=" + apex + " dz=" + step.z + " ticks=" + obstacleOwnerTicks);
                pass("server correction, " + (autoJump ? "auto-jump" : "Space at wall")
                        + " apex=" + apex + " dz=" + step.z + " RW=" + obstacleOwnerTicks);
            }
        }
        if (ticks == 80) {
            require(player.onGround() && Math.abs(player.getY() - walkStart.y) < .001, "landing after hurdle");
            if (!autoJump) { autoJump = true; ticks = 0; return; }
            mc.options.autoJump().set(false);
            anchor = new Vec3(Math.floor(player.getX()) + .5, player.getY(), Math.floor(player.getZ()) + 1.5);
            server.submit(() -> server.getPlayerList().getPlayer(player.getUUID()).connection
                    .teleport(anchor.x, anchor.y, anchor.z, -14, 4)).get(10, TimeUnit.SECONDS);
            move(mc, 0, 2.4);
            advance();
        }
    }

    private void moveToSide(Minecraft mc, double offset) throws Exception {
        mc.getSingleplayerServer().submit(() -> {
            target.setPos(anchor.add(1.15, 1, offset + 2.45));
            target.setDeltaMovement(Vec3.ZERO);
        }).get(10, TimeUnit.SECONDS);
    }

    private void cancellation(Minecraft mc) throws Exception {
        if (ticks == 15) {
            previousHp = health(mc);
            startCalls = resolved;
            lastHit = hits;
            cancelNext = true;
            TriggerBot.toggle();
        }
        require(ticks < 70, "test cancellation not observed");
        if (!cancelled) return;
        require(hits == lastHit && !mc.player.swinging && mc.player.getAttackStrengthScale(0) == 1
                && resolved == startCalls && health(mc) == previousHp, "cancelled attack counted or swung");
        TriggerBot.disable();
        pass("Fabric veto kept cooldown, hand animation, HP and server calls unchanged");
        advance();
    }

    private int batch, attempts, air, quiet;
    private boolean blocked, expectAir;
    private int interveningHits;
    private float blockerHealth;
    private static final int[] CHANCES = {100, 90, 50};
    private void quota(Minecraft mc) throws Exception {
        int chance = CHANCES[batch];
        if (ticks == 1) {
            require(mc.player.getMainHandItem().isEmpty(), "empty hand");
            require(TriggerBot.update(TriggerBot.settings().withHitChance(chance)), "change chance");
            if (chance == 50) {
                backstop(mc, true);
                blocked = true;
            }
            lastHit = hits;
            attempts = air = quiet = 0;
            startCalls = resolved;
            startDamaged = damaged;
            TriggerBot.toggle();
            return;
        }
        if (attempts == 100) {
            if (++quiet < 6) return;
            audit("chance-" + chance);
            int calls = resolved - startCalls, losses = damaged - startDamaged;
            System.out.println(PREFIX + "AUDIT chance=" + chance + " serverCalls=" + calls + " hpDrops=" + losses);
            require(calls == chance && losses == chance, "server damage consistency");
            pass("chance " + chance + "% attacks=" + (hits - lastHit) + " air=" + air + " damaged=" + losses);
            if (++batch < CHANCES.length) { ticks = 0; return; }
            advance();
            return;
        }
        quiet++;
        if (mc.player.getAttackStrengthScale(0) == 0) {
            require(mc.player.swinging && badHits == 0 && hits - lastHit == attempts - air
                    + (mc.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.ENTITY ? 1 : 0),
                    "attack callback, swing or ray mismatch");
            if (hits - lastHit == attempts - air) {
                require(!blocked && mc.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.MISS
                        && mc.player.raycastHitResult(1, mc.player).getType() == net.minecraft.world.phys.HitResult.Type.MISS,
                        "unsafe air swing blocked=" + blocked + " quiet=" + quiet + " actual=" + mc.hitResult.getType()
                                + " next=" + mc.level.getEntity(next.getId()).position().subtract(mc.player.position())
                                + " target=" + mc.level.getEntity(target.getId()).position().subtract(mc.player.position()));
                air++;
                if (expectAir) pass("blocked air swing postponed and retried");
                expectAir = false;
            } else require(!expectAir, "pending miss replaced by hit");
            attempts++;
            quiet = 0;
        }
        if (blocked && quiet == 45) {
            blockerHealth = mc.getSingleplayerServer().submit(() -> {
                next.setPos(anchor.add(0, 0, 1.22));
                return next.getHealth();
            }).get(10, TimeUnit.SECONDS);
        }
        if (blocked && quiet == 55) backstop(mc, false);
        if (blocked && quiet == 72) {
            require(mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult ray
                    && ray.getEntity().getId() == next.getId(), "intervening player did not cover the ray");
            float current = mc.getSingleplayerServer().submit(next::getHealth).get(10, TimeUnit.SECONDS);
            require(interveningHits == 0 && current >= blockerHealth, "struck intervening player");
            pass("pending miss stayed blocked by a second player after wall removal, attacks=" + interveningHits
                    + " hp=" + blockerHealth + "->" + current);
            mc.getSingleplayerServer().submit(() -> next.setPos(anchor.add(5, 0, 5))).get(10, TimeUnit.SECONDS);
            blocked = false;
            expectAir = true;
            quiet = 0;
        }
        if (quiet > 100) throw new AssertionError("stalled chance=" + chance + " attempts=" + attempts
                + " hitResult=" + mc.hitResult.getType() + " active=" + DashRotationController.isActive());
        if (attempts < 100) return;
        require(!blocked && !expectAir && hits - lastHit == chance && air == 100 - chance, "quota mismatch");
        TriggerBot.disable();
    }

    private void piercing(Minecraft mc) throws Exception {
        if (ticks == 1) {
            var server = mc.getSingleplayerServer();
            server.submit(() -> {
                var me = server.getPlayerList().getPlayer(mc.player.getUUID());
                me.getInventory().setItem(me.getInventory().getSelectedSlot(), new ItemStack(Items.IRON_SPEAR));
                me.inventoryMenu.broadcastFullState();
            }).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 20) {
            require(mc.player.getMainHandItem().is(Items.IRON_SPEAR), "spear");
            require(TriggerBot.update(TriggerBot.settings().withHitChance(50)), "spear settings");
            TriggerBot.toggle();
        }
        if (ticks <= 20) return;
        require(ticks < 440, "stalled spear, result=" + mc.hitResult.getType() + " active=" + DashRotationController.isActive()
                + " strength=" + mc.player.getAttackStrengthScale(0) + " yaw=" + mc.player.getYRot() + " pitch=" + mc.player.getXRot()
                + " distance=" + mc.player.distanceTo(mc.level.getEntity(target.getId())));
        if (mc.player.getAttackStrengthScale(0) == 0 && mc.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.MISS) {
            require(mc.player.swinging && badHits == 0 && mc.player.raycastHitResult(1, mc.player).getType()
                    == net.minecraft.world.phys.HitResult.Type.MISS, "spear miss");
            pass("air swing with a piercing weapon");
            TriggerBot.disable();
            advance();
        }
    }

    private void sprint(Minecraft mc) throws Exception {
        if (ticks == 1) sprint = new RwSprintSmoke(mc, target, next);
        if (sprint.tick(mc)) {
            sprint = null;
            advance();
        }
    }

    private void hud(Minecraft mc) throws Exception {
        if (HUD) {
            // Keep the baseline fixture compatible with historical JARs lacking the new HUD API.
            if (ticks == 1) hud = Class.forName("com.dash.client.client.RwHudSmoke")
                    .getDeclaredMethod("tick", Minecraft.class, int.class, ServerPlayer.class, ServerPlayer.class);
            if (!Boolean.TRUE.equals(hud.invoke(null, mc, ticks, target, next))) return;
        }
        pass("ALL" + (Boolean.getBoolean("dash.rw.baseline") ? " baseline capture only"
                : HUD_ONLY ? " HUD only" : FOCUS_ONLY ? " focused movement" : " full suite"));
        finish(mc);
    }

    private void backstop(Minecraft mc, boolean build) throws Exception {
        mc.getSingleplayerServer().submit(() -> {
            for (int x = -2; x <= 2; x++) for (int y = 0; y <= 3; y++)
                mc.getSingleplayerServer().overworld().setBlockAndUpdate(BlockPos.containing(anchor).offset(x, y, 3),
                        (build ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }).get(10, TimeUnit.SECONDS);
    }

    private void wall(Minecraft mc, boolean build) throws Exception {
        mc.getSingleplayerServer().submit(() -> {
            for (int x = -1; x <= 1; x++) for (int y = 0; y <= 2; y++)
                mc.getSingleplayerServer().overworld().setBlockAndUpdate(BlockPos.containing(anchor).offset(x, y, 1),
                        (build ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }).get(10, TimeUnit.SECONDS);
    }

    private void move(Minecraft mc, double x, double z) throws Exception {
        mc.getSingleplayerServer().submit(() -> {
            target.setPos(anchor.add(x, 0, z));
            target.setDeltaMovement(Vec3.ZERO);
        }).get(10, TimeUnit.SECONDS);
    }

    private float health(Minecraft mc) throws Exception {
        return mc.getSingleplayerServer().submit(target::getHealth).get(10, TimeUnit.SECONDS);
    }

    private static void configure(RotationStyle style) {
        require(TriggerBot.update(new TriggerBot.Settings(true, style, true, DashCombat.SortMode.NEAREST, 3, 360,
                true, false, false, false, true, false, false, false, CombatAttackFilters.DEFAULTS,
                false, 0, false)), "settings update");
    }

    private void pose(Minecraft mc, float yaw, float pitch) {
        mc.player.setYRot(yaw); mc.player.yRotO = lastYaw = yaw;
        mc.player.setXRot(pitch); mc.player.xRotO = lastPitch = pitch;
    }

    private void advance() { phase++; ticks = 0; }
    private static void require(boolean pass, String message) { if (!pass) throw new AssertionError(message); }
    private static void pass(String message) { System.out.println(PREFIX + "PASS " + message); }

    private void finish(Minecraft mc) {
        finished = true;
        if (sprint != null) sprint.close(mc);
        mc.options.keyJump.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        TriggerBot.disable();
        for (var channel : channels) channel.finishAndReleaseAll();
        mc.stop();
    }
}
