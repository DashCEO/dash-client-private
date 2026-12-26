package com.dash.client.client;

import java.lang.reflect.Field;
import java.util.Properties;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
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
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4);
    private volatile int commands;
    private final List<BlockPos> opens = new java.util.concurrent.CopyOnWriteArrayList<>();
    private boolean requested, done;
    private int phase, ticks;
    private BlockPos origin, empty, near, far, spare;

    @Override public void onInitializeClient() {
        check(System.getProperty("dash.wardenUse.test") != null, "Isolated directory required");
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!level.isClientSide() && level.getBlockState(hit.getBlockPos()).getBlock() instanceof ChestBlock)
                opens.add(hit.getBlockPos());
            return InteractionResult.PASS;
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("spawn").executes(context -> { commands++; return 1; })));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (done) return;
        try {
            check(System.nanoTime() < deadline, "Test timeout");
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
            Field grabbed = MouseHandler.class.getDeclaredField("mouseGrabbed");
            grabbed.setAccessible(true);
            grabbed.setBoolean(client.mouseHandler, true);
            ticks++;
            if (ticks % 100 == 0) System.out.println(ID + phase + " " + ticks + " " + client.player.blockPosition()
                    + " " + WardenModule.state() + " " + WardenModule.detail() + " opens=" + opens + " commands=" + commands);
            check(ticks < 1000, "Stuck job");
            switch (phase) {
                case 0 -> {
                    if (ticks < 35 || client.screen != null || !movement.tick(client)) return;
                    testSettings();
                    server(client, () -> setup(client));
                    advance();
                }
                case 1 -> {
                    if (ticks == 16) client.setScreen(new WardenScreen(null));
                    if (ticks < 22) return;
                    check(client.screen instanceof WardenScreen && client.screen.children().size() == 5, "Warden screen");
                    ((net.minecraft.client.gui.components.Button) client.screen.children().getFirst()).onPress(
                            new net.minecraft.client.input.KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0));
                    check(WardenModule.isRunning(), "Start from UI");
                    advance();
                }
                case 2 -> {
                    if (!finished(1)) return;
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
                    if (!finished(2)) return;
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
        check(controls.size() == 2 && controls.getFirst().setValue(1), "Set mode");
        controls = DashModuleSettings.controls(warden);
        check(controls.size() == 3 && controls.get(1).setValue(2), "Set limit");
        check(controls.getLast().setValue("1 -10 23; 2 3 4") && WardenSettings.current().targets().size() == 2
                && !controls.getLast().setValue("1 2") && controls.getLast().setValue(""), "Coordinates");
        Properties profile = new Properties();
        WardenSettings.capture(profile);
        WardenSettings.setMode(0);
        check(WardenSettings.apply(profile), "Restore settings");
        WardenSettings.load();
        check(WardenSettings.current().reached(2) && !WardenSettings.current().reached(1)
                && !WardenModule.isRunning(), "Warden config round trip");
        pass("settings, invalid coordinates, profiles, disk reload");
    }

    private boolean finished(int count) {
        if (WardenModule.isRunning()) return false;
        check(WardenModule.state() == WardenModule.State.Completed && commands <= count, "Command or state");
        return commands == count;
    }
    private void advance() { phase++; ticks = 0; }
    private static void pass(String text) { System.out.println(ID + "PASS " + text); }
    private static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    private static void server(Minecraft client, Runnable command) throws Exception {
        client.getSingleplayerServer().submit(command).get(10, TimeUnit.SECONDS);
    }
    private static ServerPlayer player(Minecraft client) {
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
