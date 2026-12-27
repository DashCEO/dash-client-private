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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Manually started, tick-driven container workflow. World access always stays on the client thread. */
public final class WardenModule {
    public enum State { Idle, Searching, Exploring, Moving, Looting, WaitingSpawn, Completed, Error }

    public static final int SEARCH_RADIUS = 128;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SEARCH_GRACE_NANOS = 8_000_000_000L;
    private static final long RESCAN_INTERVAL_NANOS = 500_000_000L;
    private static final long OPEN_ALIGNMENT_TIMEOUT_NANOS = 5_000_000_000L;
    private static final long SPAWN_DELAY_NANOS = 31_000_000_000L;
    static final double SAFE_CHEST_REACH = 3.5;
    private static volatile State state = State.Idle;
    private static volatile String detail = "Ready for a manual start";
    private static boolean registered;
    private static ClientLevel runLevel;
    private static LocalPlayer runPlayer;
    private static Vec3 origin;
    private static WardenNavigator navigator;
    private static WardenContainerOps containers;
    private static WardenChestScanner scanner;
    private static WardenPatrol patrol;
    private static int rounds;
    private static int retries;
    // Failed approaches may become reachable on a later tour. Empty containers cannot
    // be inferred from a failed route, a missing chunk or an unconfirmed transaction.
    private static final Set<BlockPos> deferred = new HashSet<>();
    private static final Set<BlockPos> emptiedHalves = new HashSet<>();
    private static final Set<BlockPos> processed = new HashSet<>();
    private static final Set<BlockPos> discovered = new HashSet<>();
    private record Candidate(BlockPos key, BlockPos other) {
        double distanceSquared(Vec3 from) {
            return Math.min(key.distToCenterSqr(from), other.distToCenterSqr(from));
        }
    }
    private static final List<Candidate> candidates = new ArrayList<>();
    private static final Set<BlockPos> approaches = new HashSet<>();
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
    private static Vec3 aimPoint;
    private static boolean opening;
    private static boolean preparingOpen;
    private static long openAlignmentDeadline;
    private static int alignedTicks;
    private static boolean transferring;
    private static WardenSettings runSettings;
    private static List<BlockPos> requested = List.of();
    private static BlockPos targetKey;
    private static BlockPos targetPartner;
    private static boolean retriedApproach;
    private static long lastOpenNanos;
    private static String spawnReason;
    private static int remainingSeconds;

    private WardenModule() {}

    public static void register() {
        if (registered) return;
        registered = true;
        ClientTickEvents.END_CLIENT_TICK.register(WardenModule::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            WardenTeach.interrupt();
            stop(client);
        });
        WardenTeach.register();
        WardenSettings.load();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            WardenTeach.shutdown();
            stop(client);
            WardenSettings.flush();
        });
        ClientSendMessageEvents.ALLOW_COMMAND.register(WardenModule::allowCommand);
    }

    public static State state() { return state; }
    public static String detail() { return detail; }
    public static int processedCount() { return processed.size(); }
    public static int skippedCount() { return skipped; }
    public static int lootedCount() { return looted; }
    public static int completedRounds() { return rounds; }
    public static int foundCount() { return seen.size(); }
    static int retryCount() { return retries; }
    static boolean isDeferred(BlockPos pos) { return deferred.contains(pos); }
    static WardenNavigator.Status navigationStatus() {
        return navigator == null ? WardenNavigator.Status.IDLE : navigator.status();
    }
    static BlockPos nextWaypoint() { return navigator == null ? null : navigator.nextWaypoint(); }

    public static float cameraOffset(Entity entity, float partialTick, boolean yaw) {
        return navigator != null && entity == runPlayer && !entity.isPassenger()
                ? navigator.cameraOffset(entity.tickCount, partialTick, yaw) : 0;
    }

    public static boolean isRunning() {
        return switch (state) {
            case Searching, Exploring, Moving, Looting, WaitingSpawn -> true;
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
        start(client, SEARCH_RADIUS);
    }

    static void start(Minecraft client, int explorationRadius) {
        if (explorationRadius < 4 || explorationRadius > SEARCH_RADIUS) throw new IllegalArgumentException("Invalid patrol radius");
        if (!client.isSameThread()) { client.execute(() -> start(client, explorationRadius)); return; }
        if (isRunning()) return;
        if (WardenTeach.active() || WardenTeach.saving()) {
            message(client, WardenTeach.status() + (WardenTeach.active() ? " · /ai stop" : ""));
            return;
        }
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
        skipped = looted = rounds = retries = 0;
        loadedChunks = unavailableChunks = scanPasses = 0;
        runLevel = client.level;
        runPlayer = client.player;
        origin = runPlayer.position();
        navigator = new WardenNavigator();
        containers = new WardenContainerOps();
        scanner = new WardenChestScanner();
        target = null;
        preparingOpen = opening = transferring = false;
        runSettings = WardenSettings.current();
        requested = runSettings.targets();
        if (requested.isEmpty()) patrol = new WardenPatrol(origin, explorationRadius);
        DashClientClient.cancelAimInput();
        beginSearch(client);
        LOGGER.info("Warden started at {} in {} with radius {}", origin, runLevel.dimension().identifier(), SEARCH_RADIUS);
        message(client, "Warden · " + WardenSettings.styleName(runSettings.styleId()) + " · /warden stop");
    }

    public static void stop(Minecraft client) {
        if (!client.isSameThread()) { client.execute(() -> stop(client)); return; }
        if (SaveMode.isPaused()) WardenTeach.interrupt();
        boolean active = isRunning();
        cleanup(client);
        if (active) {
            transition(State.Idle, "Stopped manually; inventory preserved");
            message(client, "Warden stopped");
        }
    }

    private static void tick(Minecraft client) {
        WardenTeach.tick(client);
        if (!isRunning()) return;
        try {
            if (SaveMode.isPaused()) { stop(client); return; }
            if (client.player == null || client.getConnection() == null || client.level == null
                    || client.player != runPlayer || !client.player.isAlive()) {
                fail(client, "World/player unavailable; Warden stopped");
                return;
            }
            if (client.level != runLevel) { fail(client, "World changed during chest collection"); return; }
            if (client.screen != null && !(state == State.Looting && client.screen instanceof ContainerScreen)) {
                stop(client);
                return;
            }
            if (client.isPaused() || !client.isWindowActive()) {
                stop(client);
                return;
            }
            if (state == State.WaitingSpawn) {
                tickSpawn(client);
                return;
            }
            if (state != State.Looting && !WardenContainerOps.hasFreeSlot(client.player)) {
                returnToSpawn(client, "Inventory full");
                return;
            }
            switch (state) {
                case Searching -> tickSearch(client);
                case Exploring -> tickExploring(client);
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
        if (requested.isEmpty()) scanner.begin(client, origin, SEARCH_RADIUS);
        transition(State.Searching, "Scanning chest blocks within 128 blocks");
    }

    private static void tickSearch(Minecraft client) {
        if (nextScanAt != 0) {
            if (System.nanoTime() < nextScanAt) return;
            nextScanAt = 0;
            scanResultsConsumed = false;
            if (requested.isEmpty()) scanner.begin(client, origin, SEARCH_RADIUS);
        }
        if (scanResultsConsumed) {
            chooseNext(client);
            return;
        }
        if (!collectCandidates(client)) {
            detail = "Scanning chest blocks: " + scanner.discoveredCount() + " found, "
                    + loadedChunks + " loaded chunks";
            return;
        }
        chooseNext(client);
    }

    private static boolean collectCandidates(Minecraft client) {
        boolean complete = !requested.isEmpty() || scanner.tick(client);
        loadedChunks = scanner.loadedChunkCount();
        unavailableChunks = scanner.pendingChunkCount();
        if (!complete) return false;
        for (BlockPos pos : requested.isEmpty() ? scanner.positions() : requested) {
            if (pos.distToCenterSqr(origin) > SEARCH_RADIUS * SEARCH_RADIUS || client.level.isOutsideBuildHeight(pos)
                    || !client.level.hasChunkAt(pos) || !(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)) continue;
            BlockPos key = chestKey(client, pos);
            seen.add(key);
            BlockPos other = pairedHalf(client, key);
            if (!processed.contains(key) && !emptiedHalves.contains(key) && !emptiedHalves.contains(other)
                    && !deferred.contains(key) && !deferred.contains(other) && discovered.add(key))
                candidates.add(new Candidate(key, other));
        }
        scanPasses++;
        scanResultsConsumed = true;
        if (scanPasses == 1 || !candidates.isEmpty()) {
            LOGGER.info("Warden scan pass {}: {} new target(s), {} loaded chunks, {} unavailable chunks",
                    scanPasses, candidates.size(), loadedChunks, unavailableChunks);
        }
        return true;
    }

    private static void tickExploring(Minecraft client) {
        // Reuse the same scanner across ticks, including while a walking route is in progress.
        if (scanResultsConsumed && System.nanoTime() >= nextScanAt) {
            discovered.clear();
            scanner.begin(client, origin, SEARCH_RADIUS);
            scanResultsConsumed = false;
        }
        if (!scanResultsConsumed && collectCandidates(client)) {
            nextScanAt = System.nanoTime() + RESCAN_INTERVAL_NANOS;
            if (!candidates.isEmpty()) {
                navigator.stop(client);
                patrol.interrupt();
                chooseNext(client);
                return;
            }
        }
        if (patrol.tick(client, navigator)) {
            rounds++;
            deferred.clear();
            nextScanAt = 0;
        }
        detail = "Patrol " + (rounds + 1) + " · " + looted
                + (runSettings.mode() == WardenSettings.Mode.COUNT ? "/" + runSettings.limit() : "")
                + " emptied · " + loadedChunks + " chunks loaded · " + unavailableChunks + " unavailable";
    }

    private static void chooseNext(Minecraft client) {
        Vec3 here = client.player.position();
        // Do not inspect every inaccessible chest in a single frame.
        int examined = 0;
        while (!candidates.isEmpty() && examined++ < 4) {
            // Select again relative to where the last walk ended. No world reads in the distance loop.
            int nearest = 0;
            double best = candidates.getFirst().distanceSquared(here);
            for (int i = 1; i < candidates.size(); i++) {
                double distance = candidates.get(i).distanceSquared(here);
                if (distance < best) { nearest = i; best = distance; }
            }
            BlockPos pos = candidates.get(nearest).key();
            Candidate last = candidates.removeLast();
            if (nearest < candidates.size()) candidates.set(nearest, last);
            if (!client.level.hasChunkAt(pos) || !(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)) continue;
            BlockPos key = chestKey(client, pos);
            BlockPos other = pairedHalf(client, key);
            if (processed.contains(key) || deferred.contains(key) || deferred.contains(other)
                    || emptiedHalves.contains(key) || emptiedHalves.contains(other)) continue;
            targetKey = target = key;
            targetPartner = other;
            retriedApproach = false;
            approaches.clear();
            if (ChestBlock.isChestBlockedAt(client.level, key) || ChestBlock.isChestBlockedAt(client.level, other)) {
                skip(client, "Chest lid is blocked");
                continue;
            }
            if (selectVisibleHalf(client)) {
                beginLoot(client);
                return;
            }
            if (planApproach(client, null)) return;
            skip(client, "No safe standing position with line of sight");
        }
        if (!candidates.isEmpty()) {
            transition(State.Searching, "Checking the next loaded chests");
            return;
        }
        if (patrol != null) {
            targetPartner = targetKey = target = null;
            nextScanAt = System.nanoTime() + RESCAN_INTERVAL_NANOS;
            transition(State.Exploring, "Searching the starting area for new chests");
        } else if (!processed.isEmpty()) {
            finish(client, "No more reachable chests · emptied " + looted + " · skipped " + skipped);
        } else if (!seen.isEmpty()) {
            fail(client, "Found " + seen.size() + " chest(s), but none could be opened/reached; skipped "
                    + skipped + ". Check the Warden log for each chest");
        } else if (System.nanoTime() < searchDeadline) {
            nextScanAt = System.nanoTime() + RESCAN_INTERVAL_NANOS;
            transition(State.Searching, "Waiting for chunk updates: " + loadedChunks + " loaded, "
                    + unavailableChunks + " unavailable; retrying chest scan");
        } else {
            fail(client, requested.isEmpty() ? "No chest blocks received within 128 blocks after " + scanPasses + " scans ("
                    + loadedChunks + " loaded chunks, " + unavailableChunks + " unavailable)"
                    : "No loaded chest at the specified coordinates within 128 blocks");
        }
    }

    private static void findApproaches(Minecraft client, BlockPos chest) {
        for (int y = -3; y <= 2; y++) for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) {
            if (x * x + z * z > SAFE_CHEST_REACH * SAFE_CHEST_REACH) continue;
            BlockPos pos = chest.offset(x, y, z);
            if (pos.distToCenterSqr(origin) > SEARCH_RADIUS * SEARCH_RADIUS || approaches.contains(pos)) continue;
            double standingY = WardenNavigator.standingY(client, pos);
            if (!Double.isFinite(standingY)) continue;
            Vec3 eye = new Vec3(pos.getX() + .5, standingY + client.player.getEyeHeight(), pos.getZ() + .5);
            if (WardenContainerOps.visibleHit(client, eye, chest) != null) approaches.add(pos);
        }
    }

    private static boolean planApproach(Minecraft client, BlockPos failed) {
        findApproaches(client, targetKey);
        BlockPos other = pairedHalf(client, targetKey);
        if (!targetKey.equals(other)) findApproaches(client, other);
        if (failed != null) approaches.remove(failed);
        if (approaches.isEmpty()) return false;
        var goals = new ArrayList<>(approaches);
        goals.sort(Comparator.comparingDouble(pos -> pos.distToCenterSqr(client.player.position())));
        navigator.startAny(client, goals, origin, SEARCH_RADIUS, retriedApproach, targetKey, other);
        approaches.clear();
        transition(State.Moving, "Moving to chest " + coordinates(target));
        return true;
    }

    // A moving obstruction and a lost opening ray share one retry for this chest.
    // Keep it out of the pending queue until this attempt has actually finished.
    private static boolean retryApproach(Minecraft client, BlockPos failedGoal) {
        if (retriedApproach || !client.level.hasChunkAt(targetKey)
                || !(client.level.getBlockState(targetKey).getBlock() instanceof ChestBlock)
                || ChestBlock.isChestBlockedAt(client.level, targetKey)
                || ChestBlock.isChestBlockedAt(client.level, pairedHalf(client, targetKey))) return false;
        retriedApproach = true;
        if (!planApproach(client, failedGoal)) return false;
        retries++;
        LOGGER.info("Warden planned one alternative approach to chest {}", targetKey);
        return true;
    }

    private static boolean selectVisibleHalf(Minecraft client) {
        Vec3 eye = client.player.getEyePosition();
        var hit = WardenContainerOps.visibleHit(client, eye, targetKey);
        if (hit == null) {
            BlockPos other = pairedHalf(client, targetKey);
            if (!targetKey.equals(other)) hit = WardenContainerOps.visibleHit(client, eye, other);
        }
        if (hit == null) return false;
        target = hit.getBlockPos();
        if (navigator.style() != null) {
            var preferred = WardenContainerOps.preview(client, eye, target, navigator.style().aimHeight());
            if (preferred != null) hit = preferred;
        }
        aimPoint = hit.getLocation();
        return true;
    }

    private static void tickMoving(Minecraft client) {
        if (!client.level.hasChunkAt(targetKey) || !(client.level.getBlockState(targetKey).getBlock() instanceof ChestBlock)) {
            skip(client, "Chest no longer available");
            chooseNext(client);
            return;
        }
        switch (navigator.tick(client)) {
            case ARRIVED -> {
                if (selectVisibleHalf(client)) beginLoot(client);
                else if (!retryApproach(client, navigator.destination())) {
                    skip(client, "No reachable line of sight to chest");
                    chooseNext(client);
                }
            }
            case UNREACHABLE -> {
                if (navigator.canRetry() && retryApproach(client, null)) return;
                skip(client, navigator.failureReason());
                chooseNext(client);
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
        if (!selectVisibleHalf(client)) {
            preparingOpen = false;
            if (!retryApproach(client, null)) {
                skip(client, "No safe opening position within 3.5 blocks");
                chooseNext(client);
            }
            return;
        }
        Vec3 direction = aimPoint.subtract(client.player.getEyePosition());
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
        float desiredPitch = (float) -Math.toDegrees(Math.atan2(direction.y,
                Math.sqrt(direction.x * direction.x + direction.z * direction.z)));
        navigator.turn(client.player, desiredYaw, desiredPitch, true);
        WardenStyle style = navigator.style();
        boolean aligned = style == null ? Math.abs(Mth.wrapDegrees(desiredYaw - client.player.getYRot())) < .2
                && Math.abs(desiredPitch - client.player.getXRot()) < .2
                : WardenContainerOps.facingHit(client, target) != null;
        boolean settled = client.player.onGround() && client.player.getDeltaMovement().horizontalDistanceSqr() < .0004;
        alignedTicks = aligned && settled ? alignedTicks + 1 : 0;
        // END_CLIENT_TICK changes the visible rotation; the next ordinary player tick sends it.
        if (alignedTicks < (style == null ? 2 : 1 + style.dwellTicks())) return;
        preparingOpen = false;
        opening = true;
        if (!containers.beginOpen(client, target, WardenContainerOps.Kind.CHEST, style != null)) {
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
            // Use the actual menu opening, even if its contents arrived several ticks later.
            lastOpenNanos = containers.openedAtNanos();
            opening = false;
            transferring = containers.beginTransfer(client, WardenContainerOps.Direction.TAKE);
            if (!transferring) { skip(client, containers.error()); chooseNext(client); }
            else transition(State.Looting, "Taking items from " + coordinates(target));
        } else if (transferring && result == WardenContainerOps.Result.EMPTY) {
            processed.add(targetKey);
            emptiedHalves.add(targetKey);
            emptiedHalves.add(pairedHalf(client, targetKey));
            if (containers.tookItems()) looted++;
            containers.close(client);
            opening = transferring = false;
            LOGGER.info("Warden chest completed: {}", target);
            if (runSettings.reached(looted)) returnToSpawn(client, "Chest limit reached");
            else if (!WardenContainerOps.hasFreeSlot(client.player)) returnToSpawn(client, "Inventory full");
            else chooseNext(client);
        } else if (transferring && result == WardenContainerOps.Result.FULL) {
            returnToSpawn(client, "Inventory full");
        }
    }

    private static void skip(Minecraft client, String reason) {
        if (targetKey != null) deferred.add(targetKey);
        if (targetPartner != null) deferred.add(targetPartner);
        skipped++;
        preparingOpen = opening = transferring = false;
        if (navigator != null) navigator.stop(client);
        if (containers != null) containers.reset(client);
        LOGGER.warn("Warden skipped chest {}: {}", target, reason);
    }

    private static BlockPos chestKey(Minecraft client, BlockPos pos) {
        BlockPos other = pairedHalf(client, pos);
        return other.asLong() < pos.asLong() ? other : pos.immutable();
    }

    private static BlockPos pairedHalf(Minecraft client, BlockPos pos) {
        BlockState block = client.level.getBlockState(pos);
        if (block.getBlock() instanceof ChestBlock && block.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            Direction direction = ChestBlock.getConnectedDirection(block);
            BlockPos other = pos.relative(direction);
            if (client.level.hasChunkAt(other)) {
                BlockState pair = client.level.getBlockState(other);
                if (pair.getBlock() == block.getBlock() && pair.getValue(ChestBlock.TYPE) != ChestType.SINGLE
                        && ChestBlock.getConnectedDirection(pair) == direction.getOpposite()) return other.immutable();
            }
        }
        return pos.immutable();
    }

    private static void returnToSpawn(Minecraft client, String reason) {
        if (!isRunning() || state == State.WaitingSpawn) return;
        // Stop collecting immediately. Keep the session identity so a disconnect, world
        // change, Pause or manual stop cancels the pending command on the client thread.
        releaseCollection(client);
        spawnReason = reason;
        tickSpawn(client);
    }

    private static void tickSpawn(Minecraft client) {
        long remaining = lastOpenNanos == 0 ? 0 : SPAWN_DELAY_NANOS - (System.nanoTime() - lastOpenNanos);
        if (remaining > 0) {
            int seconds = (int) ((remaining + 999_999_999L) / 1_000_000_000L);
            if (seconds != remainingSeconds) {
                remainingSeconds = seconds;
                String status = spawnReason + " · /spawn in " + seconds + " s";
                if (state != State.WaitingSpawn) {
                    transition(State.WaitingSpawn, status);
                    message(client, status);
                } else detail = status;
            }
            return;
        }
        String reason = spawnReason;
        var connection = client.getConnection();
        // Clear the pending action before dispatch, including if sendCommand fails.
        cleanup(client);
        if (connection == null || connection != client.getConnection() || !connection.getConnection().isConnected()) {
            reject(client, "Disconnected before /spawn");
            return;
        }
        transition(State.Completed, reason + " · /spawn · " + looted + " chest(s) emptied");
        connection.sendCommand("spawn");
        message(client, detail);
    }

    private static void finish(Minecraft client, String reason) {
        cleanup(client);
        transition(State.Completed, reason);
        message(client, reason);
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
        releaseCollection(client);
        runPlayer = null;
        runLevel = null;
        lastOpenNanos = 0;
        spawnReason = null;
        remainingSeconds = 0;
    }

    private static void releaseCollection(Minecraft client) {
        if (navigator != null) { navigator.stop(client); navigator.close(); navigator = null; }
        if (containers != null) { containers.reset(client); containers = null; }
        if (scanner != null) { scanner.reset(); scanner = null; }
        patrol = null;
        deferred.clear();
        emptiedHalves.clear();
        runSettings = null;
        origin = null;
        requested = List.of();
        targetPartner = targetKey = target = null;
        retriedApproach = false;
        aimPoint = null;
        candidates.clear();
        discovered.clear();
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
        if (WardenTeach.handle(parts)) return false;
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

    public static void onPositionCorrection() {
        WardenTeach.correction();
        if (state == State.Moving && navigator != null) navigator.positionCorrected();
    }
}
