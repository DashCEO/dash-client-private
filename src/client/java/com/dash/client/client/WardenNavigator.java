package com.dash.client.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lwjgl.glfw.GLFW;

/**
 * Conservative walking navigation for Warden. Only immutable terrain samples are sent to the
 * worker: Minecraft world, player, key and collision APIs are always used on the client thread.
 * This does not load chunks, break/place blocks, teleport, or send movement packets directly.
 */
public final class WardenNavigator implements AutoCloseable {
    public enum Status { IDLE, PLANNING, MOVING, ARRIVED, UNREACHABLE }

    // Two chests can lie at opposite edges of Warden's 128-block search sphere.
    private static final int MAX_LEG_RANGE = 256;
    private static final int MARGIN = 8;
    private static final int CELLS_PER_TICK = 2048;
    private static final long CAPTURE_BUDGET_NS = 2_000_000L;
    private static final long PLAN_TIMEOUT_NS = 20_000_000_000L;
    private static final long STUCK_TIMEOUT_NS = 5_000_000_000L;
    private static final int MAX_EXPANSIONS = 250_000;
    private static final int MAX_SNAPSHOT_SURFACES = 250_000;
    private static final double BODY_WIDTH = 0.62;
    private static final double BODY_HEIGHT = 1.82;
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Dash-Warden-Pathfinder");
        thread.setDaemon(true);
        return thread;
    });
    private Status status = Status.IDLE;
    private String failureReason = "";
    private ClientLevel ownerLevel;
    private LocalPlayer ownerPlayer;
    private Capture capture;
    private Future<Route> pending;
    private List<Step> path = List.of();
    private int pathIndex;
    private long planningStarted;
    private long lastProgress;
    private double bestDistance;
    private boolean ownsKeys;
    private boolean closed;

    public Status status() { return status; }
    public String failureReason() { return failureReason; }

    /** Called on the Minecraft client thread. Goal denotes the block containing the player's feet. */
    public void start(Minecraft client, BlockPos goal) {
        stop(client);
        failureReason = "";
        if (closed || client.level == null || client.player == null || goal == null) {
            fail(client, "Navigation is unavailable outside a world.");
            return;
        }
        ownerLevel = client.level;
        ownerPlayer = client.player;
        double dx = goal.getX() + 0.5 - ownerPlayer.getX();
        double dz = goal.getZ() + 0.5 - ownerPlayer.getZ();
        if (dx * dx + dz * dz > MAX_LEG_RANGE * MAX_LEG_RANGE) {
            fail(client, "The approach position is outside the 256-block route limit.");
            return;
        }
        if (!canStandAt(client, goal)) {
            fail(client, "The approach position is blocked, hazardous, or in an unloaded chunk.");
            return;
        }
        capture = new Capture(ownerPlayer, goal, ownerLevel.getMinY(), ownerLevel.getMaxY());
        planningStarted = System.nanoTime();
        ownsKeys = true;
        holdKeys(client, false, false);
        status = Status.PLANNING;
    }

    public Status tick(Minecraft client) {
        if (status != Status.PLANNING && status != Status.MOVING) return status;
        if (client.level != ownerLevel || client.player != ownerPlayer || client.player == null
                || !client.player.isAlive()) {
            fail(client, "The player or world changed while navigating.");
            return status;
        }
        // Never walk behind an unrelated GUI. Warden itself controls when a container is opened.
        if (client.screen != null) {
            fail(client, "Navigation was interrupted by an open screen.");
            return status;
        }
        if (client.player.isInWater() || client.player.isInLava() || client.player.fallDistance > 2.6) {
            fail(client, "Navigation stopped after entering fluid or an unsafe fall.");
            return status;
        }
        if (status == Status.PLANNING) {
            holdKeys(client, false, false);
            if (System.nanoTime() - planningStarted > PLAN_TIMEOUT_NS) {
                fail(client, "No route was available within the planning time limit.");
                return status;
            }
            if (capture != null) {
                capture.captureTick(client);
                if (capture.surfaceLimitExceeded) {
                    fail(client, "The terrain snapshot exceeded its safe memory limit.");
                    return status;
                }
                if (capture.complete()) {
                    Snapshot snapshot = capture.freeze();
                    capture = null;
                    pending = executor.submit(() -> findRoute(snapshot));
                }
            }
            if (pending != null && pending.isDone()) {
                try {
                    Route result = pending.get();
                    pending = null;
                    if (result.steps.isEmpty()) {
                        fail(client, result.reason);
                    } else {
                        path = result.steps;
                        pathIndex = 0;
                        bestDistance = Double.POSITIVE_INFINITY;
                        lastProgress = System.nanoTime();
                        status = Status.MOVING;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    fail(client, "Route planning was interrupted.");
                } catch (ExecutionException | CancellationException failed) {
                    fail(client, "Route planning failed: " + failed.getClass().getSimpleName());
                }
            }
            return status;
        }
        walkTick(client);
        return status;
    }

    public void stop(Minecraft client) {
        if (pending != null) pending.cancel(true);
        pending = null;
        capture = null;
        path = List.of();
        pathIndex = 0;
        restoreKeys(client);
        ownerLevel = null;
        ownerPlayer = null;
        status = Status.IDLE;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        stop(Minecraft.getInstance());
        executor.shutdownNow();
    }

    /** Safe chest-approach filter, including half slabs and other broad collision surfaces. */
    public static boolean canStandAt(Minecraft client, BlockPos feetBlock) {
        if (client.level == null || client.player == null || feetBlock == null) return false;
        Step below = sample(client, feetBlock.getX(), feetBlock.getY() - 1, feetBlock.getZ());
        if (below != null && Math.abs(below.y - feetBlock.getY()) <= 0.55) return true;
        Step at = sample(client, feetBlock.getX(), feetBlock.getY(), feetBlock.getZ());
        return at != null && Math.abs(at.y - feetBlock.getY()) <= 0.55;
    }

    private void walkTick(Minecraft client) {
        LocalPlayer player = client.player;
        while (pathIndex < path.size()) {
            Step next = path.get(pathIndex);
            double dx = next.x + 0.5 - player.getX();
            double dz = next.z + 0.5 - player.getZ();
            if (dx * dx + dz * dz > 0.15 || Math.abs(next.y - player.getY()) > 0.65) break;
            pathIndex++;
            bestDistance = Double.POSITIVE_INFINITY;
            lastProgress = System.nanoTime();
        }
        if (pathIndex >= path.size()) {
            Step destination = path.getLast();
            Step liveDestination = sample(client, destination.x, destination.supportY, destination.z);
            if (liveDestination == null || Math.abs(liveDestination.y - destination.y) > 0.05) {
                fail(client, "The approach position changed before arrival.");
                return;
            }
            if (!player.onGround()) {
                if (System.nanoTime() - lastProgress > STUCK_TIMEOUT_NS) {
                    fail(client, "The player did not land at the approach position.");
                    return;
                }
                holdKeys(client, false, false);
                return;
            }
            restoreKeys(client);
            path = List.of();
            status = Status.ARRIVED;
            return;
        }
        Step target = path.get(pathIndex);
        // The snapshot can be stale: validate actual terrain immediately before every movement.
        Step live = sample(client, target.x, target.supportY, target.z);
        if (live == null || Math.abs(live.y - target.y) > 0.05) {
            fail(client, "The route changed or its next chunk is no longer loaded.");
            return;
        }
        double dx = target.x + 0.5 - player.getX();
        double dz = target.z + 0.5 - player.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz) + Math.abs(target.y - player.getY()) * 0.3;
        long now = System.nanoTime();
        if (distance + 0.04 < bestDistance) {
            bestDistance = distance;
            lastProgress = now;
        } else if (now - lastProgress > STUCK_TIMEOUT_NS) {
            fail(client, "Movement was blocked; this chest cannot currently be reached.");
            return;
        }
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float error = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float yaw = player.getYRot() + Mth.clamp(error, -35.0F, 35.0F);
        player.setYRot(yaw);
        player.yHeadRot = yaw;
        boolean forward = Math.abs(Mth.wrapDegrees(desiredYaw - yaw)) < 35.0F;
        boolean jump = forward && player.onGround() && target.y - player.getY() > 0.45
                && dx * dx + dz * dz < 2.7;
        // Reject newly hazardous footing and unexpected long falls rather than attempting recovery.
        if (player.getY() < target.y - 2.15 || player.getY() > target.y + 3.2) {
            fail(client, "The player left the safe walking route.");
            return;
        }
        holdKeys(client, forward, jump);
    }

    private void fail(Minecraft client, String reason) {
        stop(client);
        failureReason = reason;
        status = Status.UNREACHABLE;
    }

    private void holdKeys(Minecraft client, boolean forward, boolean jump) {
        ownsKeys = true;
        client.options.keyUp.setDown(forward);
        client.options.keyDown.setDown(false);
        client.options.keyLeft.setDown(false);
        client.options.keyRight.setDown(false);
        client.options.keyJump.setDown(jump);
        client.options.keyShift.setDown(false);
        client.options.keySprint.setDown(false);
    }

    private void restoreKeys(Minecraft client) {
        if (!ownsKeys || client == null || client.options == null) return;
        ownsKeys = false;
        KeyMapping[] keys = {client.options.keyUp, client.options.keyDown, client.options.keyLeft,
                client.options.keyRight, client.options.keyJump, client.options.keyShift,
                client.options.keySprint};
        for (KeyMapping mapping : keys) mapping.setDown(physicallyHeld(client, mapping));
    }

    private static boolean physicallyHeld(Minecraft client, KeyMapping mapping) {
        if (!client.isWindowActive()) return false;
        InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(mapping);
        if (key.getValue() < 0) return false;
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(client.getWindow().handle(), key.getValue()) == GLFW.GLFW_PRESS;
        }
        if (key.getType() == InputConstants.Type.KEYSYM) {
            return InputConstants.isKeyDown(client.getWindow(), key.getValue());
        }
        // Unknown/scancode bindings are released rather than leaving a synthetic key stuck down.
        return false;
    }

    private static Step sample(Minecraft client, int x, int supportY, int z) {
        ClientLevel level = client.level;
        BlockPos support = new BlockPos(x, supportY, z);
        if (level == null || supportY < level.getMinY() || supportY + 4 > level.getMaxY()
                || !level.hasChunkAt(support)) return null;
        BlockState floor = level.getBlockState(support);
        if (hazard(floor) || !floor.getFluidState().isEmpty()) return null;
        VoxelShape shape = floor.getCollisionShape(level, support);
        if (shape.isEmpty()) return null;
        double top = shape.max(Direction.Axis.Y);
        if (top <= 0.0 || top > 1.0 || shape.min(Direction.Axis.X) > 0.2
                || shape.max(Direction.Axis.X) < 0.8 || shape.min(Direction.Axis.Z) > 0.2
                || shape.max(Direction.Axis.Z) < 0.8) return null;
        double y = supportY + top;
        AABB body = body(x, y, z, 0);
        if (!clear(level, client.player, body)) return null;
        int extraClearance = 0;
        if (clear(level, client.player, body(x, y, z, 1))) {
            extraClearance = clear(level, client.player, body(x, y, z, 2)) ? 2 : 1;
        }
        return new Step(x, supportY, z, y, extraClearance);
    }

    private static AABB body(int x, double y, int z, int extraHeight) {
        double half = BODY_WIDTH / 2;
        return new AABB(x + 0.5 - half, y + 0.002, z + 0.5 - half,
                x + 0.5 + half, y + BODY_HEIGHT + extraHeight, z + 0.5 + half);
    }

    private static boolean clear(ClientLevel level, LocalPlayer player, AABB box) {
        int x = Mth.floor((box.minX + box.maxX) * 0.5);
        int z = Mth.floor((box.minZ + box.maxZ) * 0.5);
        for (int y = Mth.floor(box.minY); y <= Mth.floor(box.maxY - 0.001); y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (hazard(state) || !state.getFluidState().isEmpty()) return false;
        }
        return level.noCollision(player, box);
    }

    private static boolean hazard(BlockState state) {
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE) || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.POINTED_DRIPSTONE) || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.COBWEB) || state.is(Blocks.NETHER_PORTAL)
                || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY)
                || state.is(Blocks.CACTUS);
    }

    private record Step(int x, int supportY, int z, double y, int clearance) {}
    private record Snapshot(List<Step> cells, double startX, double startY, double startZ,
                            int goalX, int goalY, int goalZ) {}
    private record Route(List<Step> steps, String reason) {}
    private record QueueNode(Step step, double cost, double priority) {}

    private static final class Capture {
        final int minX, maxX, minZ, maxZ, minY, maxY;
        final double startX, startY, startZ;
        final int goalX, goalY, goalZ;
        final List<Step> cells = new ArrayList<>();
        boolean surfaceLimitExceeded;
        int x, y, z;

        Capture(LocalPlayer player, BlockPos goal, int worldMinY, int worldMaxY) {
            startX = player.getX(); startY = player.getY(); startZ = player.getZ();
            goalX = goal.getX(); goalY = goal.getY(); goalZ = goal.getZ();
            int sx = Mth.floor(startX), sy = Mth.floor(startY), sz = Mth.floor(startZ);
            minX = Math.max(sx - MAX_LEG_RANGE, Math.min(sx, goalX) - MARGIN);
            maxX = Math.min(sx + MAX_LEG_RANGE, Math.max(sx, goalX) + MARGIN);
            minZ = Math.max(sz - MAX_LEG_RANGE, Math.min(sz, goalZ) - MARGIN);
            maxZ = Math.min(sz + MAX_LEG_RANGE, Math.max(sz, goalZ) + MARGIN);
            minY = Math.max(worldMinY, Math.min(sy, goalY) - 5);
            maxY = Math.min(worldMaxY - 4, Math.max(sy, goalY) + 6);
            x = minX; y = minY; z = minZ;
        }

        void captureTick(Minecraft client) {
            long until = System.nanoTime() + CAPTURE_BUDGET_NS;
            for (int checked = 0; checked < CELLS_PER_TICK && !complete(); checked++) {
                double dx = x + 0.5 - startX, dz = z + 0.5 - startZ;
                if (dx * dx + dz * dz <= MAX_LEG_RANGE * MAX_LEG_RANGE) {
                    Step step = sample(client, x, y, z);
                    if (step != null) {
                        if (cells.size() >= MAX_SNAPSHOT_SURFACES) {
                            surfaceLimitExceeded = true;
                            return;
                        }
                        cells.add(step);
                    }
                }
                if (++y > maxY) {
                    y = minY;
                    if (++z > maxZ) { z = minZ; x++; }
                }
                if ((checked & 31) == 31 && System.nanoTime() >= until) break;
            }
        }

        boolean complete() { return x > maxX; }
        Snapshot freeze() {
            return new Snapshot(List.copyOf(cells), startX, startY, startZ, goalX, goalY, goalZ);
        }
    }

    private static long column(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    /** Pure-data A*: must never access a Minecraft world or a live entity. */
    private static Route findRoute(Snapshot snapshot) {
        Map<Long, List<Step>> columns = new HashMap<>();
        Step start = null, goal = null;
        double startScore = Double.POSITIVE_INFINITY, goalScore = Double.POSITIVE_INFINITY;
        for (Step step : snapshot.cells) {
            if (Thread.currentThread().isInterrupted()) return new Route(List.of(), "Route planning cancelled.");
            columns.computeIfAbsent(column(step.x, step.z), ignored -> new ArrayList<>()).add(step);
            double dx = step.x + 0.5 - snapshot.startX, dz = step.z + 0.5 - snapshot.startZ;
            double dy = Math.abs(step.y - snapshot.startY);
            double score = dx * dx + dz * dz + dy * dy * 3;
            if (step.x == (int) Math.floor(snapshot.startX)
                    && step.z == (int) Math.floor(snapshot.startZ) && dy <= 0.7 && score < startScore) {
                start = step; startScore = score;
            }
            if (step.x == snapshot.goalX && step.z == snapshot.goalZ
                    && Math.abs(step.y - snapshot.goalY) <= 0.55
                    && Math.abs(step.y - snapshot.goalY) < goalScore) {
                goal = step; goalScore = Math.abs(step.y - snapshot.goalY);
            }
        }
        if (start == null || goal == null) {
            return new Route(List.of(), "No safe loaded terrain connects the current position to this chest.");
        }
        PriorityQueue<QueueNode> open = new PriorityQueue<>(Comparator.comparingDouble(QueueNode::priority));
        Map<Step, Double> scores = new HashMap<>();
        Map<Step, Step> previous = new HashMap<>();
        scores.put(start, 0.0);
        open.add(new QueueNode(start, 0, heuristic(start, goal)));
        int expanded = 0;
        while (!open.isEmpty() && expanded++ < MAX_EXPANSIONS) {
            if ((expanded & 127) == 0 && Thread.currentThread().isInterrupted()) {
                return new Route(List.of(), "Route planning cancelled.");
            }
            QueueNode current = open.poll();
            if (current.cost > scores.getOrDefault(current.step, Double.POSITIVE_INFINITY) + 0.0001) continue;
            if (current.step.equals(goal)) {
                ArrayList<Step> result = new ArrayList<>();
                Step cursor = goal;
                while (cursor != null) { result.add(cursor); cursor = previous.get(cursor); }
                Collections.reverse(result);
                return new Route(List.copyOf(result), "");
            }
            for (int[] direction : DIRECTIONS) {
                List<Step> candidates = columns.get(column(current.step.x + direction[0], current.step.z + direction[1]));
                if (candidates == null) continue;
                for (Step next : candidates) {
                    double delta = next.y - current.step.y;
                    if (delta > 1.001 || delta < -2.001) continue;
                    if (delta > 0.45 && current.step.clearance < Math.ceil(delta - 0.001)) continue;
                    if (delta < -0.45 && next.clearance < Math.ceil(-delta - 0.001)) continue;
                    double cost = current.cost + 1 + Math.max(0, delta) * 0.35 + Math.max(0, -delta) * 0.2;
                    if (cost >= scores.getOrDefault(next, Double.POSITIVE_INFINITY)) continue;
                    scores.put(next, cost);
                    previous.put(next, current.step);
                    open.add(new QueueNode(next, cost, cost + heuristic(next, goal)));
                }
            }
        }
        return new Route(List.of(), "No safe walking route was found through the loaded terrain.");
    }

    private static double heuristic(Step a, Step b) {
        return Math.abs(a.x - b.x) + Math.abs(a.z - b.z);
    }
}
