package com.dash.client.client;

import java.util.List;
import java.util.Properties;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import static com.dash.client.client.WardenUseSmoke.*;

/** Exercises the public UI and normal input in WardenUseSmoke's new integrated world. */
final class WardenTeachChecks {
    private enum Phase {
        CREATE, SETTLE, START, WALK, BLOCKED, APPROACH, BRAKE, OPEN, CLOSE, SAVE,
        CHOOSE, RETRAIN, INTERRUPT, RESUME, FINISH, RELOAD, PREPARE_ROUTE, ROUTE,
        BUILD_LANE, CORRIDOR, NEW_STYLE, WALK_UP, LAND, VERIFY_JUMP, PREPARE_STEPS, STEPS,
        SIDE_TRAIN, INTERRUPTED, CHECK_CHOICE, SAVE_CHOICE, REOPEN, DRAFT, LEAVE, RESTORE, COMMIT
    }

    private static final KeyEvent ENTER = new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0);
    private Phase phase = Phase.CREATE;
    private int ticks, firstTurns, route;
    private BlockPos start, blocked, chest, lane;
    private boolean sawWalk, jumped, autoJump;
    private float initialTurn;
    private final float[] turn = new float[2];
    private boolean climbed;
    private long beforeSamples;
    private final boolean restoredRun = Boolean.getBoolean("dash.teachRestore");
    private final boolean recovery = Boolean.getBoolean("dash.teachRecovery");
    private final boolean immediateExit = Boolean.getBoolean("dash.teachExit");

    boolean tick(Minecraft mc) throws Exception {
        check(++ticks < 350, "Teach timeout " + phase + " / " + WardenTeach.status() + " / " + WardenModule.detail());
        var p = mc.player;
        switch (phase) {
            case CREATE -> {
                if (mc.screen != null || WardenTeach.saving()) return false;
                if (recovery) {
                    verifyRecovery(mc);
                } else if (restoredRun) {
                    check(!WardenTeach.active() && !WardenModule.isRunning()
                            && WardenTeach.styleIds().equals(List.of(1, 2)) && WardenTeach.draftIds().equals(List.of(1))
                            && WardenSettings.current().styleId() == 1, "Unexpected restored state");
                    if (immediateExit) {
                        check(control("warden.style").setValue(0), "Could not select Manual before shutdown test");
                        verifySelection(mc, 0);
                    }
                    beforeSamples = WardenTeach.style(1).samples();
                    send(mc, "/ai teach Warden");
                    next(Phase.RESTORE);
                    return false;
                } else {
                    check(WardenTeach.styleIds().isEmpty() && WardenTeach.draftIds().isEmpty(), "Expected fresh styles");
                }
                server(mc, () -> {
                    var sp = player(mc);
                    var level = sp.level();
                    start = sp.blockPosition().above(8);
                    for (int x = -5; x <= 5; x++) for (int z = -4; z <= 13; z++)
                        level.setBlock(start.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                    if (!recovery) {
                        level.setBlock(start.south(3).east(2), Blocks.CHEST.defaultBlockState(), 3);
                        blocked = start.south(7).east(2);
                        level.setBlock(blocked, Blocks.CHEST.defaultBlockState(), 3);
                        level.setBlock(blocked.above(), Blocks.STONE.defaultBlockState(), 3);
                    }
                    chest = start.south(10);
                    var type = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
                    level.setBlock(chest.west(), type.setValue(ChestBlock.TYPE, ChestType.LEFT), 3);
                    level.setBlock(chest, type.setValue(ChestBlock.TYPE, ChestType.RIGHT), 3);
                    putLoot(mc);
                    sp.teleportTo(level, start.getX() + .5, start.getY(), start.getZ() + .5, Set.of(), 0, 0, false);
                });
                next(Phase.SETTLE);
            }
            case SETTLE -> {
                if (ticks < 15 || !p.onGround() || !mc.level.getBlockState(chest).is(Blocks.CHEST)) return false;
                if (recovery) {
                    route = 1;
                    next(Phase.PREPARE_ROUTE);
                    return false;
                }
                send(mc, "/ai teach Warden");
                next(Phase.START);
            }
            case START -> {
                if (!WardenTeach.active() || mc.screen != null) return false;
                check(control("warden.teach").bool(), "ClickGUI is inconsistent with Teach");
                mc.options.keyUp.setDown(true);
                next(Phase.WALK);
            }
            case WALK -> {
                check(!WardenModule.isRunning() && WardenTeach.active(), "Automated input during Teach");
                // Small alternating mouse turns, with the camera returning to the same heading.
                p.turn((ticks % 4 < 2 ? 1 : -1) * 14, 0);
                if (p.getZ() - start.getZ() - .5 < 5.45) return false;
                mc.options.keyUp.setDown(false);
                next(Phase.BLOCKED);
            }
            case BLOCKED -> {
                if (ticks == 3) mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, aim(mc, blocked));
                check(mc.screen == null, "Blocked chest opened");
                if (ticks < 9) return false;
                p.turn(-p.getYRot() / .15, -p.getXRot() / .15);
                mc.options.keyUp.setDown(true);
                next(Phase.APPROACH);
            }
            case APPROACH -> {
                if (p.getZ() - start.getZ() - .5 < 7.45) return false;
                mc.options.keyUp.setDown(false);
                next(Phase.BRAKE);
            }
            case BRAKE -> {
                if (ticks == 1) aim(mc, chest);
                if (ticks < 4) return false;
                mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, aim(mc, chest));
                next(Phase.OPEN);
            }
            case OPEN -> {
                if (!(mc.screen instanceof ContainerScreen)) return false;
                check(p.containerMenu.slots.size() == 90, "Expected a double chest");
                next(Phase.CLOSE);
            }
            case CLOSE -> {
                if (ticks < 3) return false;
                p.closeContainer();
                check(!p.getInventory().contains(s -> s.is(Items.DIAMOND)), "Teach took an item");
                send(mc, "/ai stop");
                next(Phase.SAVE);
            }
            case SAVE -> {
                if (WardenTeach.active() || WardenTeach.saving()) return false;
                check(WardenTeach.styleIds().equals(List.of(1)), "First profile missing");
                verifySelection(mc, 1);
                check(WardenSettings.apply(new Properties()) && WardenSettings.current().styleId() == 1,
                        "Profile without a style reset Teach1");
                var style = WardenTeach.style(1);
                firstTurns = style.count(WardenStyle.Scene.OPEN, WardenStyle.Metric.YAW);
                check(firstTurns > 0 && brakes(style) == 1 && style.count(WardenStyle.Scene.CHEST, WardenStyle.Metric.PITCH) > 0,
                        "Expected open turns and just one confirmed approach, got " + firstTurns + "/" + brakes(style));
                System.out.println("TEACH PASS walked, passed one chest, blocked another, opened double chest once");
                // A later stop via the switch must actively select Teach1 again.
                check(control("warden.style").setValue(0), "Could not select Manual before retraining");
                verifySelection(mc, 0);
                send(mc, "/ai teach Auto warden");
                next(Phase.CHOOSE);
            }
            case CHOOSE -> {
                if (ticks < 3) return false;
                choose(mc, 1);
                next(Phase.RETRAIN);
            }
            case RETRAIN -> {
                if (!WardenTeach.active() || mc.screen != null) return false;
                mc.options.keyDown.setDown(true);
                p.turn(12, 0);
                if (ticks < 20) return false;
                mc.options.keyDown.setDown(false);
                WardenTeach.interrupt();
                next(Phase.INTERRUPT);
            }
            case INTERRUPT -> {
                if (WardenTeach.saving() || ticks < 4) return false;
                check(!WardenTeach.active() && WardenTeach.draftIds().equals(List.of(1)), "Draft missing");
                check(WardenTeach.style(1).count(WardenStyle.Scene.OPEN, WardenStyle.Metric.YAW) == firstTurns,
                        "Unfinished edits changed original profile");
                send(mc, "/ai teach AutoWarden");
                next(Phase.RESUME);
            }
            case RESUME -> {
                if (ticks < 3) return false;
                choose(mc, 1);
                next(Phase.FINISH);
            }
            case FINISH -> {
                if (!WardenTeach.active() || mc.screen != null || ticks < 3) return false;
                check(control("warden.teach").setValue(false), "Teach switch rejected stop");
                next(Phase.RELOAD);
            }
            case RELOAD -> {
                if (WardenTeach.saving() || WardenTeach.active()) return false;
                var disk = new WardenTeachStore(FabricLoader.getInstance().getConfigDir().resolve("dash-warden-teach"),
                        Runnable::run);
                disk.load();
                var restored = disk.style(1);
                check(restored != null && disk.draftIds().isEmpty() && brakes(restored) == 1
                        && restored.count(WardenStyle.Scene.OPEN, WardenStyle.Metric.YAW) > firstTurns,
                        "Draft did not merge into the profile on disk");
                verifySelection(mc, 1);
                System.out.println("TEACH PASS all chat aliases, stop and switch auto-select, draft, resume, reload");
                check(restored.turns(WardenStyle.Scene.OPEN) != null && restored.preferredReach() > 0
                        && restored.count(WardenStyle.Scene.CHEST, WardenStyle.Metric.DWELL) == 1,
                        "Missing turn shape or confirmed chest timing");
                WardenTeach.begin(1, false);
                next(Phase.SIDE_TRAIN);
            }
            case SIDE_TRAIN -> {
                if (ticks <= 16) {
                    mc.options.keyUp.setDown(true);
                    mc.options.keyRight.setDown(true);
                    mc.options.keySprint.setDown(true);
                    p.turn(8, ticks < 8 ? 2 : -2);
                    return false;
                }
                mc.options.keyUp.setDown(false);
                mc.options.keyRight.setDown(false);
                mc.options.keySprint.setDown(false);
                WardenTeach.interrupt();
                next(Phase.INTERRUPTED);
            }
            case INTERRUPTED -> {
                if (ticks < 4 || WardenTeach.saving()) return false;
                check(WardenTeach.draftIds().equals(List.of(1)) && WardenSettings.setStyleId(0), "Interruption");
                send(mc, "/ai stop");
                next(Phase.CHECK_CHOICE);
            }
            case CHECK_CHOICE -> {
                if (ticks < 3) return false;
                check(mc.screen instanceof WardenTeachScreen && !WardenTeach.active(), "Missing draft confirmation");
                mc.screen.onClose();
                check(WardenSettings.current().styleId() == 0 && WardenTeach.draftIds().equals(List.of(1)),
                        "Cancelling altered the draft");
                send(mc, "/ai stop");
                next(Phase.SAVE_CHOICE);
            }
            case SAVE_CHOICE -> {
                if (ticks < 3) return false;
                check(mc.screen instanceof WardenTeachScreen, "Missing draft list");
                mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(b -> b.getMessage().getString().contains("Teach1")).findFirst().orElseThrow().onPress(ENTER);
                next(Phase.REOPEN);
            }
            case REOPEN -> {
                if (WardenTeach.saving() || ticks < 3) return false;
                var completed = WardenTeach.style(1);
                check(!WardenTeach.active() && WardenTeach.draftIds().isEmpty()
                        && completed.mean(WardenStyle.Scene.OPEN, WardenStyle.Metric.STRAFE, 0) > .06
                        && completed.mean(WardenStyle.Scene.OPEN, WardenStyle.Metric.SPRINT, 0) > 0,
                        "Interrupted examples were not retained");
                verifySelection(mc, 1);
                System.out.println("TEACH PASS turn curve, sprint, strafe, confirmed timing, cancel and finish draft via /ai stop");
                check(WardenSettings.setCoordinates(chest.toShortString()) && WardenSettings.setMode(0), "Set target");
                route = 1;
                next(Phase.PREPARE_ROUTE);
            }
            case BUILD_LANE -> {
                autoJump = mc.options.autoJump().get();
                mc.options.autoJump().set(false);
                server(mc, () -> {
                    var sp = player(mc);
                    var level = sp.level();
                    lane = start.east(9);
                    for (int z = -2; z <= 12; z++) {
                        var pos = lane.south(z);
                        level.setBlock(z < 6 ? pos.below() : pos, Blocks.STONE.defaultBlockState(), 3);
                        for (int h = 0; h <= 3; h++) {
                            level.setBlock(pos.above(h).east(), Blocks.STONE.defaultBlockState(), 3);
                            level.setBlock(pos.above(h).west(), Blocks.STONE.defaultBlockState(), 3);
                        }
                    }
                    sp.teleportTo(level, lane.getX() + .5, lane.getY(), lane.getZ() + .5, Set.of(), 0, 0, false);
                });
                next(Phase.CORRIDOR);
            }
            case CORRIDOR -> {
                if (ticks < 15 || !p.onGround() || p.position().distanceTo(Vec3.atBottomCenterOf(lane)) > .1) return false;
                check(control("warden.teach").setValue(true), "Teach switch rejected start");
                next(Phase.NEW_STYLE);
            }
            case NEW_STYLE -> {
                if (ticks < 3) return false;
                choose(mc, 2);
                next(Phase.WALK_UP);
            }
            case WALK_UP -> {
                if (!WardenTeach.active() || mc.screen != null) return false;
                mc.options.keyUp.setDown(true);
                if (p.getZ() < lane.getZ() + 5) {
                    p.turn((ticks % 4 < 2 ? 1 : -1) * 7, 0);
                    return false;
                }
                check(p.onGround() && p.getZ() < lane.getZ() + 5.5, "Missed ledge approach");
                mc.options.keyJump.setDown(true);
                next(Phase.LAND);
            }
            case LAND -> {
                mc.options.keyJump.setDown(false);
                jumped |= !p.onGround() && p.getY() > lane.getY() + .1;
                if (p.getZ() < lane.getZ() + 8 || !p.onGround()) return false;
                mc.options.keyUp.setDown(false);
                mc.options.autoJump().set(autoJump);
                check(jumped && Math.abs(p.getY() - lane.getY() - 1) < .01, "Did not jump onto raised floor");
                send(mc, "/ai stop");
                next(Phase.VERIFY_JUMP);
            }
            case VERIFY_JUMP -> {
                if (WardenTeach.active() || WardenTeach.saving()) return false;
                verifySelection(mc, 2);
                var second = WardenTeach.style(2);
                check(second != null && second.count(WardenStyle.Scene.PASSAGE, WardenStyle.Metric.WALK) > 0
                        && second.count(WardenStyle.Scene.PASSAGE, WardenStyle.Metric.YAW) > 0
                        && second.count(WardenStyle.Scene.STAIRS, WardenStyle.Metric.JUMP) == 1
                        && brakes(second) == 0 && brakes(WardenTeach.style(1)) == 1,
                        "Walk, turn or jump missing, or profiles mixed");
                System.out.println("TEACH PASS Teach2 recorded walking and turning in corridor and a single ledge jump");
                next(Phase.PREPARE_STEPS);
            }
            case PREPARE_ROUTE -> {
                if (ticks == 1) {
                    check(WardenSettings.current().styleId() == route, "Wrong style before route " + route);
                    server(mc, () -> {
                        var sp = player(mc);
                        putLoot(mc);
                        sp.teleportTo(sp.level(), start.getX() + .5, start.getY(), start.getZ() + .5,
                                Set.of(), 80, 0, false);
                    });
                }
                if (ticks < 15 || !p.onGround() || p.position().distanceTo(Vec3.atBottomCenterOf(start)) > .1) return false;
                initialTurn = p.getYRot();
                WardenModule.start(mc);
                check(WardenModule.isRunning(), "Could not start route");
                next(Phase.ROUTE);
            }
            case ROUTE -> {
                float delta = Math.abs(Mth.wrapDegrees(p.getYRot() - initialTurn));
                if (turn[route] == 0 && delta > .01f) turn[route] = delta;
                sawWalk |= p.input.keyPresses.forward() && p.zza > .9f;
                if (WardenModule.lootedCount() == 0 && WardenModule.isRunning()) return false;
                check(WardenModule.lootedCount() == 1 && sawWalk && turn[route] > 0, "Did not collect on route " + route);
                WardenModule.stop(mc);
                check(!mc.options.keyUp.isDown() && !mc.options.keyJump.isDown(), "Stuck navigation input");
                check(WardenSettings.current().styleId() == route, "Style changed on module stop");
                if (recovery) {
                    System.out.println("TEACH PASS recovered Teach1 collected on first run without manual selection");
                    return true;
                }
                if (route == 0) {
                    check(Math.abs(turn[0] - turn[1]) > .01f, "Teach1 never changed the initial turn");
                    System.out.println("TEACH PASS same route collected with Manual and Teach1, initial turns "
                            + turn[0] + " and " + turn[1]);
                    next(Phase.BUILD_LANE);
                    return false;
                }
                check(control("warden.style").setValue(0) && control("warden.movementSmoothness").number() == 60
                        && control("warden.cameraSmoothness").number() == 75, "Manual sliders were lost");
                verifySelection(mc, 0);
                route = 0;
                sawWalk = false;
                next(Phase.PREPARE_ROUTE);
            }
            case PREPARE_STEPS -> {
                if (ticks == 1) {
                    chest = lane.south(11).above();
                    check(WardenSettings.current().styleId() == 2 && WardenSettings.setCoordinates(chest.toShortString()),
                            "Expected automatically selected Teach2 on the raised route");
                    server(mc, () -> {
                        var sp = player(mc);
                        sp.level().setBlock(chest, Blocks.CHEST.defaultBlockState(), 3);
                        putLoot(mc);
                        sp.teleportTo(sp.level(), lane.getX() + .5, lane.getY(), lane.getZ() + .5,
                                Set.of(), 0, 0, false);
                    });
                }
                if (ticks < 15 || !p.onGround() || p.position().distanceTo(Vec3.atBottomCenterOf(lane)) > .1) return false;
                WardenModule.start(mc);
                next(Phase.STEPS);
            }
            case STEPS -> {
                climbed |= !p.onGround() && p.getY() > lane.getY() + .3;
                if (WardenModule.lootedCount() == 0 && WardenModule.isRunning()) return false;
                check(climbed && WardenModule.lootedCount() == 1, "Teach2 failed to jump and collect");
                WardenModule.stop(mc);
                check(WardenSettings.setStyleId(1), "Reselect Teach1");
                System.out.println("TEACH PASS Teach2 climbed corridor and collected on a different route");
                next(Phase.DRAFT);
            }
            case DRAFT -> {
                if (ticks == 1) {
                    check(control("warden.teach").setValue(true), "ClickGUI failed to offer training");
                    choose(mc, 1);
                }
                if (ticks < 12) {
                    p.turn(18, 0);
                    return false;
                }
                check(WardenTeach.active(), "No active lesson before disconnect");
                next(Phase.LEAVE);
                return true;
            }
            case RESTORE -> {
                if (ticks < 4) return false;
                choose(mc, 1);
                check(WardenTeach.active(), "No recovery after restart");
                send(mc, "/ai stop");
                if (immediateExit) {
                    check(!WardenTeach.active(), "Stop did not finish the session");
                    // Stop this client on the same tick. Gradle verifies both files after the JVM exits.
                    System.out.println("TEACH requesting shutdown immediately after /ai stop");
                    return true;
                }
                next(Phase.COMMIT);
            }
            case COMMIT -> {
                if (WardenTeach.saving()) return false;
                check(!WardenTeach.active() && WardenTeach.draftIds().isEmpty()
                        && WardenTeach.style(1).samples() > beforeSamples && brakes(WardenTeach.style(1)) == 1,
                        "Restart did not merge the disconnected session");
                verifySelection(mc, 1);
                System.out.println("TEACH PASS cold startup, manual resume, commit and preserved examples");
                return true;
            }
            case LEAVE -> throw new AssertionError("Expected world exit");
        }
        return false;
    }

    private static void verifySelection(Minecraft mc, int id) throws Exception {
        String name = WardenSettings.styleName(id);
        var choice = control("warden.style");
        check(WardenSettings.current().styleId() == id && choice.options().get(choice.index()).equals(name)
                && choice.options().stream().filter(name::equals).count() == 1, "Wrong ClickGUI selection " + name);
        check(controls().stream().anyMatch(c -> c.id().endsWith("Smoothness")) == (id == 0),
                "Slider visibility inconsistent with " + name);
        mc.setScreen(new WardenScreen(null));
        try {
            String label = WardenSettings.styleLabel() + " · " + name;
            var button = mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(b -> b.active && b.visible && label.equals(b.getMessage().getString())).findFirst();
            check(button.isPresent(), "Details screen did not select " + name);
            button.orElseThrow().onPress(ENTER);
            check(mc.screen instanceof WardenTeachScreen && mc.screen.children().stream()
                    .filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(b -> b.visible && b.active && b.getMessage().getString().equals(name)).count() == 1,
                    "Missing or duplicate entry in details chooser " + name);
        } finally {
            mc.setScreen(null);
        }
        WardenSettings.load();
        var prefs = InventoryBindSupport.load(FabricLoader.getInstance().getConfigDir().resolve("dash-warden.properties"));
        check(Integer.toString(id).equals(prefs.getProperty("warden.styleId")) && WardenSettings.current().styleId() == id,
                "Selection not persisted " + name);
    }

    private static void verifyRecovery(Minecraft mc) throws Exception {
        var loader = FabricLoader.getInstance();
        var initial = new WardenTeachStore(loader.getGameDir().resolve("expected"), Runnable::run);
        initial.load();
        var draft = initial.draft(1);
        var baseline = draft == null ? initial.style(1) : draft;
        check(baseline != null && (draft == null || initial.style(1) == null), "Expected a single Teach1 snapshot");
        check(!WardenTeach.active() && !WardenModule.isRunning() && WardenTeach.styleIds().equals(List.of(1))
                && WardenTeach.draftIds().isEmpty(), "Unexpected state after Teach1 recovery");
        verifySelection(mc, 1);
        var disk = new WardenTeachStore(loader.getConfigDir().resolve("dash-warden-teach"), Runnable::run);
        disk.load();
        check(disk.styleIds().equals(List.of(1)) && disk.draftIds().isEmpty(), "Recovery missing on disk");
        var before = new Properties();
        var after = new Properties();
        var live = new Properties();
        baseline.write(before);
        disk.style(1).write(after);
        WardenTeach.style(1).write(live);
        check(before.equals(after) && before.equals(live), "Teach1 measurements changed on recovery");
        System.out.println("TEACH PASS " + (draft == null ? "cold restart" : "draft recovery")
                + ", both selectors, Teach1 unchanged: " + before.size() + " metrics, " + baseline.samples() + " samples");
    }

    private void next(Phase target) {
        phase = target;
        ticks = 0;
    }

    private void putLoot(Minecraft mc) {
        var sp = player(mc);
        ((ChestBlockEntity) sp.level().getBlockEntity(chest)).setItem(0, new ItemStack(Items.DIAMOND));
    }

    private static int brakes(WardenStyle style) {
        return style.count(WardenStyle.Scene.CHEST, WardenStyle.Metric.BRAKE);
    }

    private static net.minecraft.world.phys.BlockHitResult aim(Minecraft mc, BlockPos pos) {
        var p = mc.player;
        var hit = WardenContainerOps.visibleHit(mc, p.getEyePosition(), pos);
        check(hit != null, "Fixture chest out of reach " + pos + " from " + p.position());
        var ray = hit.getLocation().subtract(p.getEyePosition());
        double yaw = Math.toDegrees(Math.atan2(-ray.x, ray.z));
        double pitch = -Math.toDegrees(Math.atan2(ray.y, ray.horizontalDistance()));
        p.turn(Mth.wrapDegrees(yaw - p.getYRot()) / .15, (pitch - p.getXRot()) / .15);
        return hit;
    }

    private static void send(Minecraft mc, String command) {
        var chat = new ChatScreen(command, false);
        mc.setScreen(chat);
        check(chat.keyPressed(ENTER), "Chat did not accept " + command);
    }

    private static void choose(Minecraft mc, int id) {
        check(mc.screen instanceof WardenTeachScreen && !WardenTeach.active(), "Expected chooser before recording");
        var buttons = mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.visible && b.active).toList();
        check(buttons.stream().anyMatch(b -> b.getMessage().getString().contains("Teach2")), "No new profile option");
        buttons.stream().filter(b -> b.getMessage().getString().contains("Teach" + id)).findFirst().orElseThrow().onPress(ENTER);
    }

    private static List<DashModuleSettings.Control> controls() {
        return DashModuleSettings.controls(DashClientClient.dashboardModules().stream()
                .filter(m -> m.id().equals("Auto Warden")).findFirst().orElseThrow());
    }

    private static DashModuleSettings.Control control(String id) {
        return controls().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }
}
