package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult;
import org.slf4j.Logger;

/** Manually started, tick-driven container workflow. World access always stays on the client thread. */
public final class WardenModule {
    public enum State { Idle, Searching, Moving, Looting, Returning, Storing, Completed, Error }

    public static final int SEARCH_RADIUS = 128;
    public static final long RETURN_WAIT_NANOS = 7_500_000_000L;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SEARCH_GRACE_NANOS = 8_000_000_000L;
    private static final long RESCAN_INTERVAL_NANOS = 500_000_000L;
    private static final long OPEN_ALIGNMENT_TIMEOUT_NANOS = 5_000_000_000L;
    private static final double SAFE_CHEST_REACH = 3.5;
    private static volatile State state = State.Idle;
    private static volatile String detail = "Ready for a manual start";
    private static boolean registered;
    private static ClientLevel runLevel;
    private static LocalPlayer runPlayer;
    private static Vec3 origin;
    private static WardenNavigator navigator;
    private static WardenContainerOps containers;
    private static WardenChestScanner scanner;
    private static final Set<BlockPos> processed = new HashSet<>();
    private static final Set<BlockPos> discovered = new HashSet<>();
    private static final List<BlockPos> candidates = new ArrayList<>();
    private static final List<BlockPos> approaches = new ArrayList<>();
    private static final Set<BlockPos> seen = new HashSet<>();
    private static long searchDeadline;
    private static long nextScanAt;
    private static boolean scanResultsConsumed;
    private static int scanPasses;
    private static int loadedChunks;
    private static int unavailableChunks;
    private static int skipped;
    private static int looted;
    private static BlockPos target;
    private static boolean opening;
    private static boolean preparingOpen;
    private static long openAlignmentDeadline;
    private static int alignedTicks;
    private static boolean transferring;
    private static long returnStarted;
    private static Vec3 returnOrigin;
    private static ClientLevel returnLevel;
    private static boolean teleportObserved;

    private WardenModule() {}

    public static void register() {
        if (registered) return;
        registered = true;
        ClientTickEvents.END_CLIENT_TICK.register(WardenModule::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> stop(client));
        ClientLifecycleEvents.CLIENT_STOPPING.register(WardenModule::stop);
        ClientSendMessageEvents.ALLOW_COMMAND.register(WardenModule::allowCommand);
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> serverMessage(message.getString()));
    }

    public static State state() { return state; }
    public static String detail() { return detail; }
    public static int processedCount() { return processed.size(); }
    public static int skippedCount() { return skipped; }
    public static int lootedCount() { return looted; }
    public static int foundCount() { return seen.size(); }
    public static boolean isRunning() {
        return switch (state) {
            case Searching, Moving, Looting, Returning, Storing -> true;
            default -> false;
        };
    }

    public static void toggle() {
        Minecraft client = Minecraft.getInstance();
        if (isRunning()) stop(client);
        else {
            // The action originates in Dash's module list; release its mouse capture first.
            if (client.screen instanceof DashDashboardScreen
                    || client.screen instanceof DashClientClient.DashClickGui || client.screen instanceof WardenScreen) {
                client.setScreen(null);
            }
            start(client);
        }
    }

    public static void start(Minecraft client) {
        if (!client.isSameThread()) { client.execute(() -> start(client)); return; }
        if (isRunning()) return;
        if (SaveMode.isPaused() || client.player == null || client.level == null || client.gameMode == null
                || client.getConnection() == null || !client.player.isAlive() || client.player.isSpectator()) {
            reject(client, "Enter a world with Dash active before starting Warden");
            return;
        }
        if (client.screen != null || client.getOverlay() != null || client.player.isUsingItem()
                || client.player.containerMenu != client.player.inventoryMenu
                || !client.player.inventoryMenu.getCarried().isEmpty() || InventoryBindSupport.busy(client)
                || AutoBuy.isEnabled() || AutoSell.isEnabled()) {
            reject(client, "Close screens and finish inventory/auction operations before starting Warden");
            return;
        }
        cleanup(client);
        processed.clear();
        discovered.clear();
        candidates.clear();
        seen.clear();
        skipped = looted = 0;
        loadedChunks = unavailableChunks = scanPasses = 0;
        runLevel = client.level;
        runPlayer = client.player;
        origin = runPlayer.position();
        navigator = new WardenNavigator();
        containers = new WardenContainerOps();
        scanner = new WardenChestScanner();
        target = null;
        preparingOpen = opening = transferring = false;
        returnStarted = 0;
        DashClientClient.cancelAimInput();
        beginSearch(client);
        LOGGER.info("Warden started at {} in {} with radius {}", origin, runLevel.dimension().identifier(), SEARCH_RADIUS);
        message(client, "Warden started · /warden stop to stop");
    }

    public static void stop(Minecraft client) {
        if (!client.isSameThread()) { client.execute(() -> stop(client)); return; }
        boolean active = isRunning();
        cleanup(client);
        if (active) {
            transition(State.Idle, "Stopped manually; inventory preserved");
            message(client, "Warden stopped");
        }
    }

    private static void tick(Minecraft client) {
        if (!isRunning()) return;
        try {
            if (SaveMode.isPaused()) { stop(client); return; }
            if (client.player == null || client.getConnection() == null || client.level == null
                    || client.player != runPlayer || !client.player.isAlive()) {
                fail(client, "World/player unavailable; Warden stopped");
                return;
            }
            if (state == State.Returning) { tickReturning(client); return; }
            if (client.level != runLevel) { fail(client, "World changed during chest collection"); return; }
            if (client.screen != null && !(state == State.Looting && client.screen instanceof ContainerScreen)) {
                stop(client);
                return;
            }
            if (client.isPaused() || !client.isWindowActive()) {
                stop(client);
                return;
            }
            if (state != State.Looting && !WardenContainerOps.hasInventoryCapacity(client.player)) {
                beginReturn(client);
                return;
            }
            switch (state) {
                case Searching -> tickSearch(client);
                case Moving -> tickMoving(client);
                case Looting -> tickLooting(client);
                default -> { }
            }
        } catch (RuntimeException exception) {
            LOGGER.error("Warden failed during {} at {}", state, target, exception);
            fail(client, "Warden error: " + exception.getClass().getSimpleName());
        }
    }

    private static void beginSearch(Minecraft client) {
        candidates.clear();
        discovered.clear();
        nextScanAt = 0;
        scanResultsConsumed = false;
        searchDeadline = System.nanoTime() + SEARCH_GRACE_NANOS;
        scanner.begin(client, origin, SEARCH_RADIUS);
        transition(State.Searching, "Scanning chest blocks within 128 blocks");
    }

    private static void tickSearch(Minecraft client) {
        if (nextScanAt != 0) {
            if (System.nanoTime() < nextScanAt) return;
            nextScanAt = 0;
            scanResultsConsumed = false;
            scanner.begin(client, origin, SEARCH_RADIUS);
        }
        if (scanResultsConsumed) {
            chooseNext(client);
            return;
        }
        boolean complete = scanner.tick(client);
        loadedChunks = scanner.loadedChunkCount();
        unavailableChunks = scanner.pendingChunkCount();
        if (!complete) {
            detail = "Scanning chest blocks: " + scanner.discoveredCount() + " found, "
                    + loadedChunks + " loaded chunks";
            return;
        }
        for (BlockPos pos : scanner.positions()) {
            if (!(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)) continue;
            BlockPos key = chestKey(client, pos);
            seen.add(key);
            if (!processed.contains(key) && discovered.add(key)) candidates.add(pos);
        }
        scanPasses++;
        scanResultsConsumed = true;
        LOGGER.info("Warden scan pass {}: {} chest(s), {} loaded chunks, {} unavailable chunks",
                scanPasses, seen.size(), loadedChunks, unavailableChunks);
        chooseNext(client);
    }

    private static void chooseNext(Minecraft client) {
        candidates.sort(Comparator.comparingDouble(pos -> pos.distToCenterSqr(client.player.position())));
        // Do not inspect every inaccessible chest in a single frame.
        int examined = 0;
        while (!candidates.isEmpty() && examined++ < 4) {
            BlockPos pos = candidates.removeFirst();
            if (!(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)
                    || processed.contains(chestKey(client, pos))) continue;
            target = pos;
            approaches.clear();
            if (canOpenFrom(client, client.player.getEyePosition(), target)) {
                beginLoot(client);
                return;
            }
            findApproaches(client, pos);
            if (tryNextApproach(client)) return;
            skip(client, "No safe standing position with line of sight");
        }
        if (!candidates.isEmpty()) {
            transition(State.Searching, "Checking the next loaded chests");
            return;
        }
        if (looted > 0) {
            finish(client, "Found " + seen.size() + "; processed " + looted + "; skipped " + skipped + "; inventory preserved");
        } else if (!seen.isEmpty()) {
            fail(client, "Found " + seen.size() + " chest(s), but none could be opened/reached; skipped "
                    + skipped + ". Check the Warden log for each chest");
        } else if (System.nanoTime() < searchDeadline) {
            nextScanAt = System.nanoTime() + RESCAN_INTERVAL_NANOS;
            transition(State.Searching, "Waiting for chunk updates: " + loadedChunks + " loaded, "
                    + unavailableChunks + " unavailable; retrying chest scan");
        } else {
            fail(client, "No chest blocks received within 128 blocks after " + scanPasses + " scans ("
                    + loadedChunks + " loaded chunks, " + unavailableChunks + " unavailable)");
        }
    }

    private static void findApproaches(Minecraft client, BlockPos chest) {
        approaches.clear();
        for (int y = -2; y <= 1; y++) for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            if (x == 0 && z == 0) continue;
            BlockPos pos = chest.offset(x, y, z);
            if (pos.distToCenterSqr(origin) > SEARCH_RADIUS * SEARCH_RADIUS || !WardenNavigator.canStandAt(client, pos)) continue;
            Vec3 eye = Vec3.atBottomCenterOf(pos).add(0, client.player.getEyeHeight(), 0);
            if (canOpenFrom(client, eye, chest)) approaches.add(pos);
        }
        approaches.sort(Comparator.comparingDouble(pos -> pos.distToCenterSqr(client.player.position())));
    }

    private static boolean tryNextApproach(Minecraft client) {
        if (approaches.isEmpty()) return false;
        navigator.start(client, approaches.removeFirst());
        transition(State.Moving, "Moving to chest " + coordinates(target));
        return true;
    }

    private static boolean canOpenFrom(Minecraft client, Vec3 eye, BlockPos chest) {
        double reach = Math.min(SAFE_CHEST_REACH, client.player.blockInteractionRange());
        if (eye.distanceToSqr(Vec3.atCenterOf(chest)) > reach * reach) return false;
        var hit = client.level.clip(new ClipContext(eye, Vec3.atCenterOf(chest), ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(chest);
    }

    private static void tickMoving(Minecraft client) {
        switch (navigator.tick(client)) {
            case ARRIVED -> {
                if (canOpenFrom(client, client.player.getEyePosition(), target)) beginLoot(client);
                else if (!tryNextApproach(client)) {
                    skip(client, "No reachable line of sight to chest");
                    chooseNext(client);
                }
            }
            case UNREACHABLE -> {
                if (!tryNextApproach(client)) {
                    skip(client, navigator.failureReason());
                    chooseNext(client);
                }
            }
            default -> { }
        }
    }

    private static void beginLoot(Minecraft client) {
        navigator.stop(client);
        preparingOpen = true;
        opening = false;
        transferring = false;
        alignedTicks = 0;
        openAlignmentDeadline = System.nanoTime() + OPEN_ALIGNMENT_TIMEOUT_NANOS;
        transition(State.Looting, "Stopping and facing chest " + coordinates(target));
    }

    private static void prepareOpen(Minecraft client) {
        if (client.screen != null) { stop(client); return; }
        if (System.nanoTime() >= openAlignmentDeadline) {
            skip(client, "Could not stop and face the chest before opening");
            chooseNext(client);
            return;
        }
        if (!canOpenFrom(client, client.player.getEyePosition(), target)) {
            preparingOpen = false;
            if (approaches.isEmpty()) findApproaches(client, target);
            if (!tryNextApproach(client)) {
                skip(client, "No safe opening position within 3.5 blocks");
                chooseNext(client);
            }
            return;
        }
        Vec3 direction = Vec3.atCenterOf(target).subtract(client.player.getEyePosition());
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
        float desiredPitch = (float) -Math.toDegrees(Math.atan2(direction.y,
                Math.sqrt(direction.x * direction.x + direction.z * direction.z)));
        float yaw = client.player.getYRot() + Mth.clamp(Mth.wrapDegrees(desiredYaw - client.player.getYRot()), -30, 30);
        float pitch = client.player.getXRot() + Mth.clamp(desiredPitch - client.player.getXRot(), -25, 25);
        client.player.setYRot(yaw);
        client.player.setXRot(pitch);
        client.player.yHeadRot = yaw;
        boolean aligned = Math.abs(Mth.wrapDegrees(desiredYaw - yaw)) < .2
                && Math.abs(desiredPitch - pitch) < .2;
        boolean settled = client.player.onGround() && client.player.getDeltaMovement().horizontalDistanceSqr() < .0004;
        alignedTicks = aligned && settled ? alignedTicks + 1 : 0;
        // END_CLIENT_TICK changes the visible rotation; the next ordinary player tick sends it.
        if (alignedTicks < 2) return;
        preparingOpen = false;
        opening = true;
        if (!containers.beginOpen(client, target, WardenContainerOps.Kind.CHEST)) {
            skip(client, containers.error());
            chooseNext(client);
            return;
        }
        transition(State.Looting, "Opening chest " + coordinates(target));
    }

    private static void tickLooting(Minecraft client) {
        if (preparingOpen) { prepareOpen(client); return; }
        var result = containers.tick(client);
        if (result == WardenContainerOps.Result.ERROR) {
            skip(client, containers.error());
            chooseNext(client);
        } else if (opening && result == WardenContainerOps.Result.OPENED) {
            opening = false;
            transferring = containers.beginTransfer(client, WardenContainerOps.Direction.TAKE);
            if (!transferring) { skip(client, containers.error()); chooseNext(client); }
            else transition(State.Looting, "Taking items from " + coordinates(target));
        } else if (transferring && result == WardenContainerOps.Result.EMPTY) {
            processed.add(chestKey(client, target));
            looted++;
            containers.close(client);
            opening = transferring = false;
            LOGGER.info("Warden chest completed: {}", target);
            if (!WardenContainerOps.hasInventoryCapacity(client.player)) beginReturn(client);
            else chooseNext(client);
        } else if (transferring && result == WardenContainerOps.Result.FULL) {
            beginReturn(client);
        }
    }

    private static void skip(Minecraft client, String reason) {
        if (target != null) processed.add(chestKey(client, target));
        skipped++;
        preparingOpen = opening = transferring = false;
        if (navigator != null) navigator.stop(client);
        if (containers != null) containers.reset(client);
        LOGGER.warn("Warden skipped chest {}: {}", target, reason);
    }

    private static BlockPos chestKey(Minecraft client, BlockPos pos) {
        BlockState block = client.level.getBlockState(pos);
        if (block.getBlock() instanceof ChestBlock && block.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            Direction direction = ChestBlock.getConnectedDirection(block);
            BlockPos other = pos.relative(direction);
            if (client.level.getBlockState(other).getBlock() == block.getBlock()
                    && other.asLong() < pos.asLong()) return other.immutable();
        }
        return pos.immutable();
    }

    private static void beginReturn(Minecraft client) {
        navigator.stop(client);
        containers.reset(client);
        opening = transferring = false;
        returnStarted = System.nanoTime();
        returnOrigin = client.player.position();
        returnLevel = client.level;
        teleportObserved = false;
        transition(State.Returning, "Inventory full · /spawn · waiting 7.5 seconds");
        client.getConnection().sendCommand("spawn");
        LOGGER.info("Warden sent /spawn once; no shulker placement will follow");
    }

    private static void tickReturning(Minecraft client) {
        teleportObserved |= client.level != returnLevel;
        if (System.nanoTime() - returnStarted < RETURN_WAIT_NANOS) return;
        // A custom server's Spawn cannot be proved without coordinates. Do not label any
        // ordinary position update as confirmed arrival. Stop in both cases, preserving items.
        if (!teleportObserved) {
            fail(client, "7.5 seconds elapsed; /spawn teleport was not observed. Inventory preserved");
            return;
        }
        finish(client, "7.5 seconds elapsed after /spawn; stopped until the next manual start");
    }

    /** Invoked only after vanilla applies a server player-position packet. Walking is not evidence of teleportation. */
    public static void onServerPosition(Minecraft client) {
        if (state == State.Returning && client.isSameThread() && client.player == runPlayer
                && returnOrigin != null && (client.level != returnLevel
                || client.player.position().distanceToSqr(returnOrigin) > 64)) teleportObserved = true;
    }

    private static void serverMessage(String text) {
        if (state != State.Returning) return;
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("unknown command") || lower.contains("неизвестная команда")
                || lower.contains("невідома команда") || lower.contains("you do not have permission")
                || lower.contains("недостаточно прав") || lower.contains("недостатньо прав")) {
            fail(Minecraft.getInstance(), "/spawn rejected by server: " + text);
        }
    }

    private static void finish(Minecraft client, String reason) {
        cleanup(client);
        transition(State.Completed, reason);
        message(client, "Warden finished successfully");
    }

    private static void fail(Minecraft client, String reason) {
        cleanup(client);
        transition(State.Error, reason);
        message(client, reason);
    }

    private static void reject(Minecraft client, String reason) {
        transition(State.Error, reason);
        message(client, reason);
    }

    private static void cleanup(Minecraft client) {
        if (navigator != null) { navigator.stop(client); navigator.close(); navigator = null; }
        if (containers != null) { containers.reset(client); containers = null; }
        if (scanner != null) { scanner.reset(); scanner = null; }
        runPlayer = null;
        runLevel = null;
        returnLevel = null;
        target = null;
        preparingOpen = opening = transferring = false;
        approaches.clear();
    }

    private static void transition(State next, String reason) {
        if (state != next || !detail.equals(reason)) LOGGER.info("Warden {} -> {}: {}", state, next, reason);
        detail = reason;
        state = next;
    }

    private static void message(Minecraft client, String text) {
        if (client.gui != null) client.gui.getChat().addMessage(Component.literal("[Warden] " + text));
    }

    private static String coordinates(BlockPos pos) { return pos.getX() + " " + pos.getY() + " " + pos.getZ(); }

    private static boolean allowCommand(String command) {
        String[] parts = command.strip().split("\\s+");
        if (!parts[0].equalsIgnoreCase("warden") && !parts[0].equalsIgnoreCase("autowarden")) return true;
        Minecraft client = Minecraft.getInstance();
        String action = parts.length == 2 ? parts[1].toLowerCase(Locale.ROOT) : "status";
        switch (action) {
            case "start" -> {
                if (client.screen instanceof ChatScreen) client.setScreen(null);
                start(client);
            }
            case "stop" -> stop(client);
            case "status" -> message(client, state + " · " + detail);
            case "menu" -> client.setScreen(new WardenScreen(client.screen));
            default -> message(client, "/warden start | stop | status | menu");
        }
        return false;
    }
}
