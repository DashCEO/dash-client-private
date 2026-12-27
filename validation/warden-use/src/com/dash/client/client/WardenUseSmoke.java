package com.dash.client.client;

import java.lang.reflect.Field;
import java.util.Properties;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

/** Never registered in the production JAR. Operates on a newly generated flat world only. */
public final class WardenUseSmoke implements ClientModInitializer {
    private static final String ID = "WARDEN_USE ";
    private final UseMovementChecks movement = new UseMovementChecks();
    private final UseWalkingChecks walking = new UseWalkingChecks();
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(11);
    // Independent observations of the menu opening on the client and command receipt on the server.
    private static final long EXPECTED_DELAY = TimeUnit.SECONDS.toNanos(31);
    private long openedAt;
    private volatile long receivedAt;
    private boolean sawWaiting;
    private volatile int commands;
    private final List<BlockPos> opens = new java.util.concurrent.CopyOnWriteArrayList<>();
    private boolean requested, done;
    private int phase = Boolean.getBoolean("dash.cancelOnly") ? 24 : -1, ticks;
    private int previousCommands;
    private BlockPos origin, empty, near, far, spare;
    private final WardenChestScanner boundaryScan = new WardenChestScanner();
    private BlockPos scanCenter;
    private static final List<Integer> DISTANCES = List.of(12, 34, 127, 128, 129);
    private static final int PATROL_RADIUS = 12;
    private Vec3 stoppedAt, forward;
    private List<BlockPos> early, late;
    private BlockPos dry;
    private int rounds, visitedSectors;
    private boolean sawWalk, sawCameraTurn;
    public static int corrections;
    private final WardenDetourChecks detours = new WardenDetourChecks();
    private final WardenRouteChecks routes = new WardenRouteChecks();
    private final WardenTeachChecks teach = new WardenTeachChecks();
    private final WardenPlaybackChecks playback = new WardenPlaybackChecks();
    private boolean checkingDisconnect;

    @Override public void onInitializeClient() {
        check(System.getProperty("dash.wardenUse.test") != null, "Isolated directory required");
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!level.isClientSide() && level.getBlockState(hit.getBlockPos()).getBlock() instanceof ChestBlock)
                opens.add(hit.getBlockPos());
            return InteractionResult.PASS;
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof ContainerScreen) openedAt = System.nanoTime();
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("spawn").executes(context -> {
                    receivedAt = System.nanoTime();
                    commands++;
                    return 1;
                })));
        if (Boolean.getBoolean("dash.teachOnly")) {
            // A leaked local command would be accepted here rather than silently
            // rejected as unknown. The smoke run must finish with zero receipts.
            CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                    dispatcher.register(Commands.literal("ai").then(Commands.argument("args",
                            com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(context -> {
                        commands++;
                        return 1;
                    }))));
        }
        // A test END_CLIENT_TICK listener may run before the production listener.
        // Observe the interpolation in the render pass after both have completed.
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            if (phase != 2 || done || sawCameraTurn) return;
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            sawCameraTurn = Math.abs(WardenModule.cameraOffset(player, .5f, true)) > .1f
                    || Math.abs(WardenModule.cameraOffset(player, .5f, false)) > .1f;
            if (sawCameraTurn) pass("camera interpolation during world rendering");
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (done) return;
        try {
            check(System.nanoTime() < deadline, "Test timeout");
            if (checkingDisconnect) {
                if (client.level != null || WardenTeach.saving()) return;
                check(!WardenTeach.active() && WardenTeach.draftIds().equals(List.of(1)),
                        "World exit didn't checkpoint Teach1");
                var disk = new WardenTeachStore(FabricLoader.getInstance().getConfigDir().resolve("dash-warden-teach"),
                        Runnable::run);
                disk.load();
                check(disk.draft(1) != null && disk.draft(1).samples() > disk.style(1).samples(),
                        "Incomplete draft on disk");
                System.out.println("TEACH PASS real world exit preserved both original and draft");
                System.out.println(ID + "TEACH SUCCESS");
                done = true;
                client.execute(client::stop);
                return;
            }
            if (!requested && client.screen instanceof AccessibilityOnboardingScreen) {
                client.options.onboardingAccessibilityFinished();
                client.setScreen(new TitleScreen());
            }
            if (!requested && client.screen instanceof TitleScreen && client.getOverlay() == null) {
                check(client.gameDirectory.getCanonicalFile().equals(
                        new java.io.File(System.getProperty("dash.wardenUse.test")).getCanonicalFile()), "Wrong game directory");
                requested = true;
                client.options.pauseOnLostFocus = false;
                client.createWorldOpenFlows().createFreshLevel("warden-use-" + System.nanoTime(),
                        new LevelSettings("Dash QA", GameType.SURVIVAL, false, Difficulty.PEACEFUL, true,
                                new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(20261205L, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
                return;
            }
            if (!requested || client.player == null || client.level == null || client.getOverlay() != null) return;
            check(client.getSingleplayerServer() != null && client.getConnection().getConnection().isMemoryConnection(),
                    "Only the integrated server is permitted");
            String field = FabricLoader.getInstance().getMappingResolver().getCurrentRuntimeNamespace().equals("intermediary")
                    ? "field_1783" : "mouseGrabbed";
            Field grabbed = MouseHandler.class.getDeclaredField(field);
            grabbed.setAccessible(true);
            grabbed.setBoolean(client.mouseHandler, true);
            ticks++;
            if (Boolean.getBoolean("dash.playbackOnly")) {
                if (ticks >= 35 && playback.tick(client, opens)) {
                    check(commands == 0 && !WardenModule.isRunning(), "Unexpected command or session");
                    System.out.println(ID + "PLAYBACK SUCCESS");
                    done = true;
                    client.execute(client::stop);
                }
                return;
            }
            if (Boolean.getBoolean("dash.teachOnly")) {
                if (ticks < 35) return;
                if (ticks == 35 && !Boolean.getBoolean("dash.teachRestore")) testSettings();
                if (teach.tick(client)) {
                    check(commands == 0 && !WardenModule.isRunning(), "Unexpected command or active route");
                    if (!Boolean.getBoolean("dash.teachRestore")) {
                        checkingDisconnect = true;
                        client.disconnectFromWorld(Component.literal("Teach QA"));
                        return;
                    }
                    System.out.println(ID + "TEACH SUCCESS");
                    done = true;
                    client.execute(client::stop);
                }
                return;
            }
            if (Boolean.getBoolean("dash.routeOnly")) {
                if (ticks >= 35 && (Boolean.getBoolean("dash.detours") ? detours.tick(client) : routes.tick(client))) {
                    check(commands == 0 && !WardenModule.isRunning(), "Unexpected command or active route");
                    System.out.println(ID + "ROUTE SUCCESS");
                    done = true;
                    client.execute(client::stop);
                }
                return;
            }
            if (ticks % 100 == 0) System.out.println(ID + phase + " " + ticks + " " + client.player.blockPosition()
                    + " " + WardenModule.state() + " " + WardenModule.detail() + " opens=" + opens + " commands=" + commands);
            check(ticks < (phase == 18 ? 4500 : 1800), "Stuck job");
            switch (phase) {
                case -1 -> {
                    if (ticks < 35 || client.screen != null || !movement.tick(client)) return;
                    advance();
                }
                case 0 -> {
                    if (!walking.tick(client)) return;
                    if (Boolean.getBoolean("dash.walkOnly")) {
                        System.out.println("NO_SLOW WALK_ONLY SUCCESS");
                        done = true;
                        client.execute(client::stop);
                        return;
                    }
                    testSettings();
                    server(client, () -> setup(client));
                    advance();
                }
                case 1 -> {
                    if (ticks == 16) client.setScreen(new WardenScreen(null));
                    if (ticks < 22) return;
                    check(client.screen instanceof WardenScreen && client.screen.children().stream()
                            .filter(net.minecraft.client.gui.components.AbstractSliderButton.class::isInstance).count() == 2,
                            "Warden screen with movement and camera sliders");
                    ((net.minecraft.client.gui.components.Button) client.screen.children().getFirst()).onPress(
                            new net.minecraft.client.input.KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0));
                    check(WardenModule.isRunning(), "Start from UI");
                    advance();
                }
                case 2 -> {
                    sawWalk |= client.player.input.keyPresses.forward() && client.player.zza > .9f;
                    if (!finishedAfterWait(client, 1, 2)) return;
                    check(sawWalk && sawCameraTurn && !client.options.keyUp.isDown()
                            && WardenModule.cameraOffset(client.player, 0, true) == 0, "Motion and camera easing or reset: movement=" + sawWalk
                            + ", interpolation=" + sawCameraTurn + ", W=" + client.options.keyUp.isDown());
                    pass("walking, camera interpolation, release after collection");
                    check(WardenModule.lootedCount() == 2 && WardenModule.skippedCount() == 1
                            && opens.size() == 3 && opens.get(0).equals(empty)
                            && (opens.get(1).equals(near) || opens.get(1).equals(near.east()))
                            && opens.get(2).equals(far), "Chest order or repeat " + opens);
                    server(client, () -> {
                        var p = player(client);
                        check(chest(p, near).isEmpty() && chest(p, near.east()).isEmpty() && chest(p, far).isEmpty(),
                                "Contents left behind");
                        check(!chest(p, spare).isEmpty(), "Exceeded quota");
                        check(p.getInventory().getItem(0).is(Items.DIAMOND_SWORD), "Original gear moved");
                        for (int i=1; i<9; i++) check(p.getInventory().getItem(i).isEmpty(), "Hotbar loot not stored");
                        check(count(p, Items.DIAMOND) == 54 && count(p, Items.EMERALD) == 27, "Incorrect count");
                    });
                    pass("nearest, blocked skipped, empty ignored, double chest 54 + single 27 slots, wall, lower floor, hotbar, count 2");
                    advance();
                }
                case 3 -> {
                    if (ticks < 20) return;
                    check(commands == 1 && !WardenModule.isRunning() && client.screen == null, "Repeated spawn or restart");
                    server(client, () -> {
                        var p = player(client);
                        p.getInventory().clearContent();
                        for (int i = 0; i < 35; i++) p.getInventory().setItem(i, new ItemStack(Items.STONE, 64));
                        chest(p, spare).setItem(1, new ItemStack(Items.IRON_INGOT, 2));
                        chest(p, empty).setItem(0, new ItemStack(Items.NETHER_STAR));
                        p.inventoryMenu.broadcastFullState();
                        teleport(p);
                    });
                    check(WardenSettings.setCoordinates(spare.toShortString()) && WardenSettings.setMode(0), "Coordinate setup");
                    advance();
                }
                case 4 -> {
                    if (ticks < 20) return;
                    WardenModule.start(client);
                    check(WardenModule.isRunning(), "Full mode start");
                    advance();
                }
                case 5 -> {
                    if (!finishedAfterWait(client, 2, 0)) return;
                    check(WardenModule.lootedCount() == 0 && opens.size() == 4 && opens.getLast().equals(spare),
                            "Partial chest counted or wrong target");
                    server(client, () -> {
                        var p = player(client);
                        check(count(p, Items.GOLD_INGOT) == 17 && count(p, Items.STONE) == 35 * 64, "Lost gear");
                        check(chest(p, spare).getItem(1).getCount() == 2 && !chest(p, empty).isEmpty(), "Overflow or coordinate filter");
                        p.getInventory().clearContent();
                        p.inventoryMenu.broadcastFullState();
                        teleport(p);
                    });
                    pass("coordinates, full inventory, partial chest excluded, overflow preserved");
                    advance();
                }
                case 6 -> {
                    if (ticks < 22) return;
                    check(commands == 2 && !WardenModule.isRunning(), "Automatic restart");
                    WardenModule.start(client);
                    advance();
                }
                case 7 -> {
                    if (WardenModule.state() != WardenModule.State.Moving) return;
                    WardenModule.stop(client);
                    check(!WardenModule.isRunning() && !client.options.keyUp.isDown() && !client.options.keyJump.isDown(),
                            "Manual stop left movement active");
                    check(WardenSettings.setCoordinates(empty.toShortString()), "Set target");
                    advance();
                }
                case 8 -> {
                    if (ticks < 12) return;
                    WardenModule.start(client);
                    advance();
                }
                case 9 -> {
                    if (WardenModule.isRunning() || ticks < 22) return;
                    check(WardenModule.state() == WardenModule.State.Completed && WardenModule.lootedCount() == 1
                            && commands == 2 && opens.size() == 5, "Unexpected spawn on exhausted list");
                    pass("manual stop, restart, exhausted list does not send /spawn");
                    server(client, () -> {
                        var p = player(client);
                        for (int i=0; i<36; i++) p.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
                        p.inventoryMenu.broadcastFullState();
                    });
                    advance();
                }
                case 10 -> {
                    if (ticks < 15) return;
                    check(WardenSettings.setMode(1) && WardenSettings.setLimit(100), "Max quota");
                    WardenModule.start(client);
                    advance();
                }
                case 11 -> {
                    if (ticks < 25 || !finished(3)) return;
                    check(WardenModule.lootedCount() == 0 && opens.size() == 5 && client.screen == null,
                            "Started a new chest when already full");
                    pass("full before start overrides quota, exactly one /spawn, no automatic retry");
                    // Shift the scan anchor so even the 129-block negative control is in a
                    // nearby, loaded chunk. Chest centres are exactly aligned on all axes.
                    scanCenter = origin.west(68).above(20);
                    server(client, () -> {
                        var p = player(client);
                        for (var pos : List.of(empty, near, near.east(), far, spare, origin.north(2))) {
                            chest(p, pos).clearContent();
                            p.level().setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                        }
                        for (int d : DISTANCES) {
                            p.level().setBlock(scanCenter.east(d), Blocks.CHEST.defaultBlockState(), 3);
                        }
                    });
                    advance();
                }
                case 12 -> {
                    for (int d : DISTANCES) {
                        BlockPos pos = scanCenter.east(d);
                        if (!client.level.hasChunkAt(pos) || !client.level.getBlockState(pos).is(Blocks.CHEST)) return;
                    }
                    boundaryScan.begin(client, Vec3.atCenterOf(scanCenter), WardenModule.SEARCH_RADIUS);
                    advance();
                }
                case 13 -> {
                    if (!boundaryScan.tick(client)) return;
                    var found = boundaryScan.positions();
                    for (int d : DISTANCES) {
                        check(found.contains(scanCenter.east(d)) == (d <= 128), "Wrong result at " + d + " blocks");
                    }
                    boundaryScan.reset();
                    pass("loaded chest centres at 12, 34, 127 and 128 blocks included, 129 excluded");
                    check(WardenSettings.setCoordinates("") && WardenSettings.setLimit(5)
                            && WardenSettings.current().reached(5) && !WardenSettings.current().reached(4),
                            "Automatic patrol quota");
                    origin = origin.above(20);
                    dry = origin.north(2);
                    early = List.of(origin.offset(3,0,-2), origin.offset(-4,0,3), origin.offset(2,0,5));
                    // Only the patrol is shortened. Both late chests must still be
                    // discovered and looted outside the test's 12-block waypoint range.
                    late = List.of(origin.offset(-14,0,-4), origin.offset(14,0,4));
                    server(client, () -> {
                        var p = player(client);
                        for (int d : DISTANCES) {
                            p.level().setBlock(scanCenter.east(d), Blocks.AIR.defaultBlockState(), 3);
                        }
                        for (int x=-16; x<=16; x++) for (int z=-16; z<=16; z++)
                            p.level().setBlock(origin.offset(x,-1,z), Blocks.STONE.defaultBlockState(), 3);
                        p.getInventory().clearContent();
                        p.inventoryMenu.broadcastFullState();
                        teleport(p);
                    });
                    advance();
                }
                case 14 -> {
                    if (ticks < 20 || !client.player.onGround()) return;
                    for (int d : DISTANCES) if (!client.level.isEmptyBlock(scanCenter.east(d))) return;
                    check(client.player.position().distanceToSqr(Vec3.atBottomCenterOf(origin)) < .01, "Wrong patrol anchor");
                    WardenModule.start(client);
                    advance();
                }
                case 15 -> {
                    check(WardenModule.isRunning() && commands == 3 && opens.size() == 5, "Stopped on empty search");
                    if (WardenModule.state() != WardenModule.State.Exploring || !client.options.keyUp.isDown()
                            || client.player.position().distanceToSqr(Vec3.atBottomCenterOf(origin)) < 2.25) return;
                    WardenModule.stop(client);
                    check(!WardenModule.isRunning() && !client.options.keyUp.isDown() && !client.options.keyJump.isDown(),
                            "Stopping patrol left navigation active");
                    stoppedAt = client.player.position();
                    forward = client.player.getLookAngle();
                    client.options.keyDown.setDown(true);
                    advance();
                }
                case 16 -> {
                    check(!WardenModule.isRunning() && commands == 3 && opens.size() == 5 && client.options.keyDown.isDown(),
                            "Patrol took control after manual stop");
                    if (ticks < 12) return;
                    client.options.keyDown.setDown(false);
                    check(client.player.position().subtract(stoppedAt).dot(forward) < -.4, "Manual backward movement failed");
                    pass("empty search at radius 128 starts exploration, stop releases input, manual movement works");
                    opens.clear();
                    server(client, () -> {
                        var p = player(client);
                        p.level().setBlock(dry, Blocks.CHEST.defaultBlockState(), 3);
                        placeLoot(p, early);
                        teleport(p);
                    });
                    advance();
                }
                case 17 -> {
                    if (ticks < 20 || !client.player.onGround()) return;
                    check(client.level.getBlockState(dry).is(Blocks.CHEST)
                            && early.stream().allMatch(pos -> client.level.getBlockState(pos).is(Blocks.CHEST)),
                            "Initial chests did not reach client");
                    WardenModule.start(client, PATROL_RADIUS);
                    advance();
                }
                case 18 -> {
                    check(WardenModule.isRunning() && commands == 3, "Stopped or sent /spawn below quota");
                    check(opens.size() <= 4, "Reopened chest during patrol " + opens);
                    if (WardenModule.state() == WardenModule.State.Exploring) {
                        double dx = client.player.getX() - origin.getX() - .5;
                        double dz = client.player.getZ() - origin.getZ() - .5;
                        if (dx <= -6) visitedSectors |= 1;
                        if (dx >= 6) visitedSectors |= 2;
                        if (dz <= -6) visitedSectors |= 4;
                        if (dz >= 6) visitedSectors |= 8;
                    }
                    if (WardenModule.completedRounds() == rounds) return;
                    check(WardenModule.completedRounds() == rounds + 1 && Integer.bitCount(visitedSectors) >= 3,
                            "Round did not visit distinct areas, mask=" + visitedSectors);
                    check(WardenModule.lootedCount() == 3 && opens.size() == 4 && opens.contains(dry)
                            && opens.containsAll(early), "Patrol lost progress or reopened a chest " + opens);
                    visitedSectors = 0;
                    pass("patrol round " + (++rounds) + " at 3/5 with no repeat or /spawn");
                    if (rounds < 3) return;
                    server(client, () -> placeLoot(player(client), late));
                    advance();
                }
                case 19 -> {
                    if (!finishedAfterWait(client, 4, 5)) return;
                    check(WardenModule.lootedCount() == 5 && opens.size() == 6 && opens.containsAll(late),
                            "Late chest missed or opened more than once " + opens);
                    server(client, () -> {
                        var p = player(client);
                        for (var pos : opens) check(chest(p, pos).isEmpty(), "Patrol loot left behind");
                        check(count(p, Items.DIAMOND) == 5, "Missing patrol loot");
                    });
                    advance();
                }
                case 20 -> {
                    if (ticks < 25) return;
                    check(commands == 4 && !WardenModule.isRunning() && opens.size() == 6
                            && client.screen == null && !client.options.keyUp.isDown() && !client.options.keyJump.isDown(),
                            "Repeated patrol or /spawn after quota");
                    pass("late chests after three rounds, exactly 5/5, one /spawn, no restart");
                    server(client, () -> {
                        var p = player(client);
                        chest(p, dry).setItem(0, new ItemStack(Items.EMERALD));
                        teleport(p);
                    });
                    check(WardenSettings.setCoordinates(dry.toShortString()) && WardenSettings.setLimit(1),
                            "Configure cancellation check");
                    advance();
                }
                case 21 -> {
                    if (ticks < 20 || !client.player.onGround()) return;
                    openedAt = 0;
                    WardenModule.start(client);
                    advance();
                }
                case 22 -> {
                    check(WardenModule.isRunning() && commands == 4, "Did not wait before cancellation");
                    if (WardenModule.state() != WardenModule.State.WaitingSpawn) return;
                    check(openedAt != 0 && client.screen == null && WardenModule.lootedCount() == 1
                            && opens.size() == 7 && opens.getLast().equals(dry), "Unexpected cancellation target");
                    if (System.nanoTime() - openedAt < TimeUnit.SECONDS.toNanos(1)) return;
                    WardenModule.stop(client);
                    advance();
                }
                case 23 -> {
                    check(!WardenModule.isRunning() && WardenModule.state() == WardenModule.State.Idle
                            && commands == 4 && opens.size() == 7, "Cancelled /spawn fired or job restarted");
                    if (System.nanoTime() - openedAt < EXPECTED_DELAY + TimeUnit.SECONDS.toNanos(2)) return;
                    pass("manual stop during countdown cancels /spawn beyond the original deadline");
                    advance();
                }
                case 24 -> {
                    if (ticks < 35 || client.screen != null) return;
                    previousCommands = commands;
                    opens.clear();
                    check(WardenSettings.setCoordinates("") && WardenSettings.setMode(1)
                            && WardenSettings.setLimit(1), "Stop test settings");
                    WardenModule.start(client);
                    check(WardenModule.state() == WardenModule.State.Searching, "No scan to cancel");
                    WardenModule.stop(client);
                    check(WardenModule.state() == WardenModule.State.Idle && opens.isEmpty(), "Scan was not cancelled");
                    pass("stop during search before interaction");
                    server(client, () -> {
                        setup(client);
                        var p = player(client);
                        chest(p, empty).setItem(0, new ItemStack(Items.EMERALD, 13));
                    });
                    advance();
                }
                case 25 -> {
                    if (ticks < 22 || !client.player.onGround() || !client.level.getBlockState(empty).is(Blocks.CHEST)) return;
                    check(WardenSettings.setCoordinates(empty.toShortString()), "Cancellation chest XYZ");
                    WardenModule.start(client);
                    advance();
                }
                case 26 -> {
                    check(WardenModule.isRunning() && commands == previousCommands, "Unexpected return during transfer");
                    if (!(client.screen instanceof ContainerScreen)
                            || !client.player.getInventory().contains(item -> item.is(Items.EMERALD))) return;
                    check(WardenModule.state() == WardenModule.State.Looting, "Transfer already finished");
                    WardenModule.stop(client);
                    advance();
                }
                case 27 -> {
                    check(WardenModule.state() == WardenModule.State.Idle && client.screen == null
                            && client.player.containerMenu == client.player.inventoryMenu && opens.size() == 1
                            && !client.options.keyUp.isDown() && !client.options.keyJump.isDown()
                            && commands == previousCommands, "Stop during chest transfer");
                    if (ticks < 35) return;
                    server(client, () -> {
                        var p = player(client);
                        check(count(p, Items.EMERALD) == 13 && chest(p, empty).isEmpty()
                                && p.getInventory().getItem(0).is(Items.DIAMOND_SWORD), "Items lost or duplicated on stop");
                    });
                    pass("stop during transfer, menu closed, movement released and server inventory preserved");
                    System.out.println(ID + "SUCCESS");
                    done = true;
                    client.execute(client::stop);
                }
                default -> throw new AssertionError("Invalid phase");
            }
        } catch (Throwable problem) {
            System.err.println(ID + "FAIL phase=" + phase + " tick=" + ticks + " " + WardenModule.detail() + " " + problem);
            problem.printStackTrace();
            done = true;
            WardenModule.stop(client);
            client.execute(client::stop);
        }
    }

    static void placeLoot(ServerPlayer p, List<BlockPos> positions) {
        for (BlockPos pos : positions) {
            p.level().setBlock(pos, Blocks.CHEST.defaultBlockState(), 3);
            chest(p, pos).setItem(0, new ItemStack(Items.DIAMOND));
        }
    }

    private void setup(Minecraft client) {
        var p = player(client);
        origin = p.blockPosition().above(7);
        empty = origin.offset(2, 0, 0); near = origin.offset(8, 0, 0);
        far = origin.offset(16, -3, 0); spare = origin.offset(21, 0, 0);
        for (int x=-4; x<=24; x++) for (int z=-8; z<=8; z++) {
            boolean stair = x>=11 && x<=13 && z>=4 && z<=6;
            int ground = stair ? 9-x : -1;
            p.level().setBlock(origin.offset(x,ground,z), Blocks.STONE.defaultBlockState(), 3);
            if (x>=13 && x<=18 && z>=-2 && z<=6)
                p.level().setBlock(origin.offset(x,-4,z), Blocks.STONE.defaultBlockState(), 3);
        }
        for (int z=-3; z<=3; z++) for (int y=0; y<=3; y++)
            p.level().setBlock(origin.offset(4,y,z), Blocks.STONE.defaultBlockState(), 3);
        var blocked = origin.north(2);
        for (BlockPos pos : List.of(empty, far, spare, blocked)) p.level().setBlock(pos, Blocks.CHEST.defaultBlockState(), 3);
        p.level().setBlock(blocked.above(), Blocks.STONE.defaultBlockState(), 3);
        chest(p, blocked).setItem(0, new ItemStack(Items.IRON_BLOCK));
        var block = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        p.level().setBlock(near, block.setValue(ChestBlock.TYPE, ChestType.LEFT), 3);
        p.level().setBlock(near.east(), block.setValue(ChestBlock.TYPE, ChestType.RIGHT), 3);
        for (int i=0;i<27;i++) {
            chest(p, near).setItem(i, new ItemStack(Items.DIAMOND));
            chest(p, near.east()).setItem(i, new ItemStack(Items.DIAMOND));
            chest(p, far).setItem(i, new ItemStack(Items.EMERALD));
        }
        chest(p, spare).setItem(0, new ItemStack(Items.GOLD_INGOT, 17));
        p.getInventory().clearContent();
        p.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        p.inventoryMenu.broadcastFullState();
        teleport(p);
    }

    private void testSettings() {
        var list = DashClientClient.dashboardModules();
        var slow = list.stream().filter(m -> m.id().equals("No Slow")).findFirst().orElseThrow();
        var warden = list.stream().filter(m -> m.id().equals("Auto Warden")).findFirst().orElseThrow();
        check(slow.category().equals("Utility") && DashModuleSettings.controls(slow).size() == 3, "No Slow settings");
        var controls = DashModuleSettings.controls(warden);
        check(controls.size() == 6 && controls.getFirst().setValue(1), "Set mode");
        controls = DashModuleSettings.controls(warden);
        check(controls.size() == 7 && controls.get(1).setValue(2), "Set limit");
        check(controls.get(2).id().equals("warden.teach") && !controls.get(2).bool()
                && controls.get(3).id().equals("warden.style") && controls.get(3).index() == 0, "Manual defaults");
        check(controls.get(4).id().equals("warden.movementSmoothness") && controls.get(4).setValue(60)
                && controls.get(5).id().equals("warden.cameraSmoothness") && controls.get(5).setValue(75)
                && WardenSettings.current().movementSmoothness() == 60 && WardenSettings.current().cameraSmoothness() == 75,
                "Independent smoothness sliders");
        check(controls.getLast().setValue("1 -10 23; 2 3 4") && WardenSettings.current().targets().size() == 2
                && !controls.getLast().setValue("1 2") && controls.getLast().setValue(""), "Coordinates");
        Properties profile = new Properties();
        WardenSettings.capture(profile);
        WardenSettings.setMovementSmoothness(0);
        WardenSettings.setCameraSmoothness(0);
        WardenSettings.setMode(0);
        check(WardenSettings.apply(profile), "Restore settings");
        WardenSettings.load();
        check(WardenSettings.current().reached(2) && !WardenSettings.current().reached(1)
                && WardenSettings.current().movementSmoothness() == 60 && WardenSettings.current().cameraSmoothness() == 75
                && !WardenModule.isRunning(), "Warden config round trip");
        pass("settings, invalid coordinates, profiles, disk reload");
    }

    private boolean finishedAfterWait(Minecraft client, int expected, int loot) {
        if (WardenModule.state() == WardenModule.State.WaitingSpawn) {
            sawWaiting = true;
            check(openedAt != 0 && WardenModule.isRunning() && commands == expected - 1
                    && WardenModule.lootedCount() == loot && client.screen == null
                    && client.player.containerMenu == client.player.inventoryMenu
                    && !client.options.keyUp.isDown() && !client.options.keyJump.isDown(),
                    "Countdown invalid: open=" + (openedAt != 0) + ", running=" + WardenModule.isRunning()
                            + ", commands=" + commands + "/" + (expected - 1) + ", loot=" + WardenModule.lootedCount()
                            + "/" + loot + ", screen=" + (client.screen == null ? "-" : client.screen.getClass().getSimpleName())
                            + ", menu=" + client.player.containerMenu.getClass().getSimpleName()
                            + ", W=" + client.options.keyUp.isDown() + ", jump=" + client.options.keyJump.isDown());
        }
        if (!finished(expected)) return false;
        long elapsed = receivedAt - openedAt;
        check(sawWaiting && elapsed >= EXPECTED_DELAY && elapsed < EXPECTED_DELAY + TimeUnit.SECONDS.toNanos(2),
                "Wrong /spawn timing after last chest: " + elapsed + " ns");
        pass("server received /spawn " + TimeUnit.NANOSECONDS.toMillis(elapsed)
                + " ms after last menu opened, loot=" + loot);
        sawWaiting = false;
        openedAt = 0;
        return true;
    }

    private boolean finished(int count) {
        if (WardenModule.isRunning()) return false;
        check(WardenModule.state() == WardenModule.State.Completed && commands <= count, "Command or state");
        return commands == count;
    }
    private void advance() { phase++; ticks = 0; }
    private static void pass(String text) { System.out.println(ID + "PASS " + text); }
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    static void server(Minecraft client, Runnable command) throws Exception {
        client.getSingleplayerServer().submit(command).get(10, TimeUnit.SECONDS);
    }
    static ServerPlayer player(Minecraft client) {
        return client.getSingleplayerServer().getPlayerList().getPlayer(client.player.getUUID());
    }
    private void teleport(ServerPlayer p) {
        var v = Vec3.atBottomCenterOf(origin);
        p.teleportTo(p.level(), v.x, v.y, v.z, Set.of(), 0, 0, false);
    }
    private static ChestBlockEntity chest(ServerPlayer p, BlockPos pos) {
        return (ChestBlockEntity) p.level().getBlockEntity(pos);
    }
    private static int count(ServerPlayer player, net.minecraft.world.item.Item item) {
        int count = 0;
        for (int slot=0; slot<36; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }
}
