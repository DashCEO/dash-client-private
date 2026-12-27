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
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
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
    private static final int MARGIN = 5;
    private static final int DETOUR_MARGIN = 16;
    private static final int CELLS_PER_TICK = 2048;
    private static final long CAPTURE_BUDGET_NS = 2_000_000L;
    private static final long PLAN_TIMEOUT_NS = 20_000_000_000L;
    private static final long STUCK_TIMEOUT_NS = 5_000_000_000L;
    private static final int STALLED_WALK_TICKS = 12;
    private static final int MAX_EXPANSIONS = 250_000;
    private static final int MAX_SNAPSHOT_SURFACES = 250_000;
    private static final double BODY_WIDTH = 0.62;
    private static final double BODY_HEIGHT = 1.82;
    private static final double GOAL_HEIGHT_TOLERANCE = 0.55;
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
    private Boundary boundary;
    private Capture capture;
    private Future<Route> pending;
    private List<Goal> goals = List.of();
    private boolean widened;
    private BlockPos destination;
    private List<Step> path = List.of();
    private int pathIndex;
    private BlockedSegment blockedSegment;
    private int correctedStep = -1;
    private int correctedTick;
    private boolean repeatedReturn;
    private int stalledWalkTicks;
    private long planningStarted;
    private long lastProgress;
    private double bestDistance;
    private boolean ownsKeys;
    private boolean walking;
    private boolean closed;
    private final WardenSettings controls = WardenSettings.current();
    private final WardenStyle style = WardenTeach.style(controls.styleId());
    private BlockPos chest, partner;
    private boolean facingChest;
    private int previewIndex = -1;
    private int shortcutEnd = -1;
    private boolean sprintHeld;
    private float initialPitch = Float.NaN;
    private boolean braking;
    private int lastPreviewX, lastPreviewZ;
    private WardenStyle.Scene terrain = WardenStyle.Scene.OPEN;
    private boolean interpolateYaw, interpolatePitch;
    private final WardenMotion motion = new WardenMotion();

    public Status status() { return status; }
    public String failureReason() { return failureReason; }
    public BlockPos destination() { return destination; }
    boolean canRetry() { return status == Status.UNREACHABLE && blockedSegment != null; }
    WardenStyle style() { return style; }

    BlockPos nextWaypoint() {
        if (status != Status.MOVING || pathIndex >= path.size()) return null;
        Step step = path.get(pathIndex);
        return new BlockPos(step.x, step.supportY, step.z);
    }

    /** Called on the Minecraft client thread. Goal denotes the block containing the player's feet. */
    public void start(Minecraft client, BlockPos goal) {
        startAny(client, goal == null ? List.of() : List.of(goal));
    }

    /** One search to the cheapest reachable approach, even if the nearest one is behind a wall. */
    public void startAny(Minecraft client, List<BlockPos> approaches) {
        startAny(client, approaches, null, 0);
    }

    /** The search sphere is fixed for the entire run, including detours and later legs. */
    public void startAny(Minecraft client, List<BlockPos> approaches, Vec3 center, int radius) {
        startAny(client, approaches, center, radius, false);
    }

    void startAny(Minecraft client, List<BlockPos> approaches, Vec3 center, int radius, boolean retry) {
        startAny(client, approaches, center, radius, retry, null, null);
    }

    void startAny(Minecraft client, List<BlockPos> approaches, Vec3 center, int radius, boolean retry,
                  BlockPos chest, BlockPos partner) {
        BlockedSegment avoid = retry && canRetry() ? blockedSegment : null;
        stop(client);
        this.chest = chest;
        this.partner = partner;
        blockedSegment = avoid;
        failureReason = "";
        if (closed || client.level == null || client.player == null || approaches == null) {
            fail(client, "Navigation is unavailable outside a world.");
            return;
        }
        if (center == null ? radius != 0 : radius < 1 || radius > 128) {
            fail(client, "Invalid navigation bounds.");
            return;
        }
        if (center != null) {
            boundary = new Boundary(center, (double) radius * radius);
            if (!boundary.contains(client.player.position())) {
                fail(client, "The player is outside the search area.");
                return;
            }
        }
        ownerLevel = client.level;
        ownerPlayer = client.player;
        if (!Float.isFinite(initialPitch)) initialPitch = ownerPlayer.getXRot();
        List<Goal> valid = new ArrayList<>(approaches.size());
        for (BlockPos goal : approaches) {
            if (goal == null || !ownerLevel.isInsideBuildHeight(goal.getY())) continue;
            if (boundary != null && !boundary.possibleGoal(goal)) continue;
            double dx = goal.getX() + 0.5 - ownerPlayer.getX();
            double dz = goal.getZ() + 0.5 - ownerPlayer.getZ();
            if (dx * dx + dz * dz <= MAX_LEG_RANGE * MAX_LEG_RANGE && loaded(ownerLevel, goal.getX(), goal.getZ()))
                valid.add(new Goal(goal.getX(), goal.getY(), goal.getZ(), reachCost(goal)));
        }
        if (valid.isEmpty()) {
            fail(client, "No approach lies in loaded terrain within the route limit.");
            return;
        }
        goals = List.copyOf(valid);
        widened = false;
        capture = new Capture(ownerPlayer, goals, ownerLevel.getMinY(), ownerLevel.getMaxY(), MARGIN, boundary);
        planningStarted = System.nanoTime();
        ownsKeys = true;
        holdKeys(client, false, false);
        status = Status.PLANNING;
    }

    // A preference, never a requirement. Keep every reachable alternative in the search.
    private double reachCost(BlockPos feet) {
        if (style == null || chest == null || style.preferredReach() < 0) return 0;
        Vec3 eye = Vec3.atBottomCenterOf(feet).add(0, ownerPlayer.getEyeHeight(), 0);
        double distance = Math.sqrt(chest.distToCenterSqr(eye));
        if (partner != null) distance = Math.min(distance, Math.sqrt(partner.distToCenterSqr(eye)));
        return Math.min(3.5, 2.35 * Math.abs(distance - Math.min(WardenModule.SAFE_CHEST_REACH, style.preferredReach())));
    }

    public Status tick(Minecraft client) {
        if (status != Status.PLANNING && status != Status.MOVING) return status;
        if (client.level != ownerLevel || client.player != ownerPlayer || client.player == null
                || !client.player.isAlive()) {
            fail(client, "The player or world changed while navigating.");
            return status;
        }
        if (boundary != null && !boundary.contains(ownerPlayer.position())) {
            fail(client, "The player left the search area.");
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
                    Snapshot snapshot = capture.freeze(blockedSegment);
                    capture = null;
                    pending = executor.submit(() -> findRoute(snapshot));
                }
            }
            if (pending != null && pending.isDone()) {
                try {
                    Route result = pending.get();
                    pending = null;
                    if (result.steps.isEmpty() && result.allowDetour && !widened) {
                        // One wider search for stairs or a way around a long wall, sharing the original deadline.
                        widened = true;
                        capture = new Capture(ownerPlayer, goals, ownerLevel.getMinY(), ownerLevel.getMaxY(), DETOUR_MARGIN, boundary);
                    } else if (result.steps.isEmpty()) {
                        fail(client, result.reason);
                    } else {
                        path = result.steps;
                        destination = new BlockPos(result.goal.x, result.goal.y, result.goal.z);
                        pathIndex = startsOnRoute(ownerPlayer) ? 1 : 0;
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
        motion.reset();
        correctedStep = -1;
        repeatedReturn = false;
        chest = partner = null;
        facingChest = sprintHeld = braking = false;
        previewIndex = shortcutEnd = -1;
        if (pending != null) pending.cancel(true);
        pending = null;
        capture = null;
        boundary = null;
        goals = List.of();
        destination = null;
        blockedSegment = null;
        stalledWalkTicks = 0;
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
        return Double.isFinite(standingY(client, feetBlock));
    }

    /** Exact height for the approach raycast. A slab is not at the integer block boundary. */
    public static double standingY(Minecraft client, BlockPos feetBlock) {
        if (client.level == null || client.player == null || feetBlock == null) return Double.NaN;
        Step below = sample(client, feetBlock.getX(), feetBlock.getY() - 1, feetBlock.getZ());
        if (below != null && Math.abs(below.y - feetBlock.getY()) <= GOAL_HEIGHT_TOLERANCE) return below.y;
        Step at = sample(client, feetBlock.getX(), feetBlock.getY(), feetBlock.getZ());
        return at != null && Math.abs(at.y - feetBlock.getY()) <= GOAL_HEIGHT_TOLERANCE ? at.y : Double.NaN;
    }

    private boolean startsOnRoute(LocalPlayer player) {
        if (path.size() < 2 || !player.onGround() || player.horizontalCollision) return false;
        Step start = path.getFirst(), next = path.get(1);
        if (player.getBlockX() != start.x || player.getBlockZ() != start.z
                || Math.abs(player.getY() - start.y) > .05 || Math.abs(next.y - start.y) > .05) return false;
        // A* includes the current cell. On a flat, aligned start, steering to its
        // centre first can send the player backwards, then force a 180 degree turn.
        double sideways = start.x == next.x ? player.getX() - start.x - .5 : player.getZ() - start.z - .5;
        return Math.abs(sideways) <= .18;
    }

    /** Called after Minecraft has applied a correction. A delayed update can take us
     * behind the current waypoint, particularly when looking ahead along a straight. */
    void positionCorrected() {
        if (status != Status.MOVING || ownerPlayer == null) return;
        motion.reset();
        if (!walking || repeatedReturn) return;
        int tick = ownerPlayer.tickCount;
        int start = Math.min(pathIndex, path.size() - 2);
        for (int i = start; i >= Math.max(0, start - 12); i--) {
            Step step = path.get(i);
            if (step.x != ownerPlayer.getBlockX() || step.z != ownerPlayer.getBlockZ()
                    || Math.abs(step.y - ownerPlayer.getY()) > .1) continue;
            repeatedReturn = correctedStep == i && tick > correctedTick && tick - correctedTick <= STALLED_WALK_TICKS;
            correctedStep = i;
            correctedTick = tick;
            return;
        }
        correctedStep = -1;
    }

    private void walkTick(Minecraft client) {
        LocalPlayer player = client.player;
        if (repeatedReturn) {
            // Reuse the single ordinary detour attempt for this chest. Exclude
            // the edge at the actual return point, not a later preview target.
            BlockedSegment returned = new BlockedSegment(path.get(correctedStep), path.get(correctedStep + 1), false);
            fail(client, "Movement returned to the same crossing twice.");
            blockedSegment = returned;
            return;
        }
        while (pathIndex < path.size()) {
            if (style != null && player.onGround() && !player.horizontalCollision && (previewIndex != pathIndex
                    || lastPreviewX != player.getBlockX() || lastPreviewZ != player.getBlockZ()))
                previewLevelRun(client);
            Step next = path.get(pathIndex);
            double dx = next.x + 0.5 - player.getX();
            double dz = next.z + 0.5 - player.getZ();
            double tolerance = .15;
            if (style != null) {
                terrain = !player.onGround() || Math.abs(next.y - player.getY()) >= .1
                        ? WardenStyle.Scene.STAIRS : WardenTerrain.passage(player, dx, dz);
                WardenStyle.Scene stop = movementScene();
                if (pathIndex == path.size() - 1 && player.onGround() && stop != null) {
                    tolerance = style.stopRadiusSquared(stop);
                    if (chest != null && Math.abs(next.y - player.getY()) < .1) {
                        double coast = style.mean(stop, WardenStyle.Metric.BRAKE, .22);
                        double rolling = player.getDeltaMovement().horizontalDistance();
                        double brake = Math.clamp(Math.max(coast + .14, rolling * 2 + .15), .26, .55);
                        // Latch braking until the real player has coasted to rest. Otherwise
                        // sprint momentum can cross the waypoint, causing a turn back to it.
                        if (dx * dx + dz * dz < brake * brake && rolling > .02) braking = true;
                        if (braking && (rolling > .02 || visibleFromHere(client))) brake = .88;
                        if (rolling <= .02) braking = false;
                        tolerance = brake * brake;
                    }
                }
            }
            if (dx * dx + dz * dz > tolerance || Math.abs(next.y - player.getY()) > 0.65) break;
            if (pathIndex == path.size() - 1) {
                // Let natural momentum stop before checking the final eye position. A waypoint
                // tolerance of ~0.39 blocks is too loose for a ray past a wall or near max reach.
                if (!player.onGround() || player.getDeltaMovement().horizontalDistanceSqr() > 0.0004) {
                    if (System.nanoTime() - lastProgress > STUCK_TIMEOUT_NS) {
                        blocked(client, "Movement did not settle at the chest approach.");
                        return;
                    }
                    holdKeys(client, false, false);
                    if (style != null && chest != null) lookAtChest(client);
                    return;
                }
                // A valid opening ray is a better arrival test than re-aligning to
                // a cell centre after momentum has already carried us past it.
                if (Math.abs(next.y - player.getY()) > 0.1) break;
                if (dx * dx + dz * dz > .13 * .13 && !visibleFromHere(client)) break;
            }
            pathIndex++;
            stalledWalkTicks = 0;
            bestDistance = Double.POSITIVE_INFINITY;
            lastProgress = System.nanoTime();
        }
        if (pathIndex >= path.size()) {
            Step destination = path.getLast();
            Step liveDestination = sample(client, destination.x, destination.supportY, destination.z);
            if (liveDestination == null || Math.abs(liveDestination.y - destination.y) > 0.05
                    || (boundary != null && !boundary.contains(liveDestination))) {
                blocked(client, "The approach position changed before arrival.");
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
        if (live == null || Math.abs(live.y - target.y) > 0.05 || (boundary != null && !boundary.contains(live))) {
            blocked(client, "The route changed or its next chunk is no longer loaded.");
            return;
        }
        // Clear endpoints alone miss thin faces on a cell boundary. Check the swept
        // body along the live, level leg before commanding another forward step.
        if (shortcutEnd == pathIndex) {
            if (!levelClear(client, target)) {
                blocked(client, "The walking line changed during the approach.", false);
                return;
            }
        } else if (pathIndex > 0) {
            Step from = path.get(pathIndex - 1);
            if (Math.abs(from.y - target.y) < .001 && (!loaded(ownerLevel, from.x, from.z)
                    || !clear(ownerLevel, player, body(from.x, from.y, from.z, 0)
                            .expandTowards(target.x - from.x, 0, target.z - from.z)))) {
                blocked(client, "The crossing between walking positions is obstructed.", false);
                return;
            }
        }
        double dx = target.x + 0.5 - player.getX();
        double dz = target.z + 0.5 - player.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz) + Math.abs(target.y - player.getY()) * 0.3;
        long now = System.nanoTime();
        // Measure net gain on this leg. Oscillating back to the same position is not
        // progress. Count actual walking input only, not turning, jumping or braking.
        if (distance + 0.005 < bestDistance) {
            bestDistance = distance;
            lastProgress = now;
            stalledWalkTicks = 0;
        } else if (walking && (player.input.keyPresses.forward() || player.input.keyPresses.left() || player.input.keyPresses.right())
                && (player.onGround() || Math.abs(target.y - player.getY()) < .1)) {
            // A correction can briefly clear onGround even on a flat crossing.
            // A tick spent turning or in the air is not evidence of progress.
            stalledWalkTicks++;
        }
        if (stalledWalkTicks >= STALLED_WALK_TICKS || now - lastProgress > STUCK_TIMEOUT_NS) {
            blocked(client, "Movement was blocked on the current segment.", false);
            return;
        }
        // Reject newly hazardous footing and unexpected long falls rather than attempting recovery.
        if (player.getY() < target.y - 2.15 || player.getY() > target.y + 3.2) {
            fail(client, "The player left the safe walking route.");
            return;
        }
        double brakeDistance = Double.POSITIVE_INFINITY;
        double lookX = dx, lookZ = dz;
        boolean levelGround = player.onGround() && Math.abs(target.y - player.getY()) < .1;
        WardenStyle.Scene scene = movementScene();
        int smoothness = controls.movementSmoothness();
        if (style != null && scene != null) smoothness = style.movement(scene, smoothness);
        if (pathIndex == path.size() - 1) {
            brakeDistance = distance;
        } else if (pathIndex > 0 && shortcutEnd != pathIndex) {
            Step previous = path.get(pathIndex - 1), next = path.get(pathIndex + 1);
            if (target.x - previous.x != next.x - target.x || target.z - previous.z != next.z - target.z) {
                brakeDistance = distance;
                if (smoothness > 0 && levelGround && distance < 1.3 && !player.horizontalCollision
                        && openBend(client, previous, target, next)) {
                    // Turn slightly before the corner, keeping the aim point inside
                    // the waypoint tolerance so no intermediate step is skipped.
                    double ahead = .30 * smoothness / 100 * Math.min(1, (1.3 - distance) / .65);
                    lookX += (next.x - target.x) * ahead;
                    lookZ += (next.z - target.z) * ahead;
                }
            }
        }
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-lookX, lookZ));
        if (style != null) {
            drive(client, target, desiredYaw, smoothness, levelGround, distance, brakeDistance);
            return;
        }
        turn(player, desiredYaw, player.getXRot(), false);
        float remaining = Mth.wrapDegrees(desiredYaw - player.getYRot());
        boolean forward = Math.abs(remaining) < 35.0F
                && motion.walk(smoothness, levelGround, brakeDistance, remaining);
        boolean jump = forward && player.onGround() && target.y - player.getY() > player.maxUpStep()
                && dx * dx + dz * dz < 2.7;
        holdKeys(client, forward, jump);
    }

    private WardenStyle.Scene movementScene() {
        return chest != null && pathIndex == path.size() - 1
                && (style == null || facingChest)
                ? WardenStyle.Scene.CHEST : terrain;
    }

    // Shortcuts must stay on one level. Check the entire swept rectangle, including
    // every intervening support and headroom, and revalidate it before each stride.
    private void previewLevelRun(Minecraft client) {
        previewIndex = pathIndex;
        lastPreviewX = ownerPlayer.getBlockX();
        lastPreviewZ = ownerPlayer.getBlockZ();
        if (blockedSegment != null || pathIndex + 1 >= path.size()) return;
        int end = pathIndex;
        for (int i = pathIndex; i < path.size(); i++) {
            Step candidate = path.get(i);
            if (Math.abs(candidate.x - lastPreviewX) + Math.abs(candidate.z - lastPreviewZ) > 7) break;
            if (Math.abs(path.get(i).y - ownerPlayer.getY()) > .04) break;
            end = i;
        }
        for (int i = end; i > pathIndex; i--) {
            if (!levelClear(client, path.get(i))) continue;
            pathIndex = previewIndex = shortcutEnd = i;
            bestDistance = Double.POSITIVE_INFINITY;
            stalledWalkTicks = 0;
            break;
        }
    }

    private boolean levelClear(Minecraft client, Step end) {
        LocalPlayer player = client.player;
        int x0 = player.getBlockX(), z0 = player.getBlockZ();
        if (Math.abs(end.x - x0) + Math.abs(end.z - z0) > 9) return false;
        for (int x = Math.min(x0, end.x); x <= Math.max(x0, end.x); x++) {
            for (int z = Math.min(z0, end.z); z <= Math.max(z0, end.z); z++) {
                if (!loaded(ownerLevel, x, z)) return false;
                BlockPos support = new BlockPos(x, end.supportY, z);
                BlockState state = ownerLevel.getBlockState(support);
                if (hazard(state) || !state.getFluidState().isEmpty()) return false;
                VoxelShape floor = state.getCollisionShape(ownerLevel, support);
                if (floor.isEmpty() || Math.abs(end.supportY + floor.max(Direction.Axis.Y) - end.y) > .01
                        || !Block.isFaceFull(floor, Direction.UP)) return false;
                for (int height = 1; height <= 2; height++) {
                    BlockState air = ownerLevel.getBlockState(support.above(height));
                    if (hazard(air) || !air.getFluidState().isEmpty()) return false;
                }
            }
        }
        AABB swept = body(end.x, end.y, end.z, 0)
                .expandTowards(player.getX() - end.x - .5, 0, player.getZ() - end.z - .5);
        return ownerLevel.noCollision(player, swept);
    }

    private boolean visibleFromHere(Minecraft client) {
        if (style == null || chest == null) return false;
        Vec3 eye = client.player.getEyePosition();
        return WardenContainerOps.visibleHit(client, eye, chest) != null
                || (partner != null && !partner.equals(chest) && WardenContainerOps.visibleHit(client, eye, partner) != null);
    }

    private void lookAtChest(Minecraft client) {
        Vec3 point = chestAim(client);
        if (point == null) return;
        Vec3 v = point.subtract(client.player.getEyePosition());
        turn(client.player, (float) Math.toDegrees(Math.atan2(-v.x, v.z)),
                (float) -Math.toDegrees(Math.atan2(v.y, v.horizontalDistance())), true);
    }

    private Vec3 chestAim(Minecraft client) {
        Vec3 eye = client.player.getEyePosition();
        BlockPos half = partner != null && partner.distToCenterSqr(eye) < chest.distToCenterSqr(eye) ? partner : chest;
        var hit = WardenContainerOps.preview(client, eye, half, style.aimHeight());
        if (hit == null && partner != null && !partner.equals(chest))
            hit = WardenContainerOps.preview(client, eye, half.equals(chest) ? partner : chest, style.aimHeight());
        return hit == null ? null : hit.getLocation();
    }

    private void drive(Minecraft client, Step target, float heading, int smoothness, boolean flat,
                       double distance, double brakeDistance) {
        LocalPlayer player = client.player;
        WardenStyle.Scene ground = terrain == null ? WardenStyle.Scene.OPEN : terrain;
        boolean level = flat && ground == WardenStyle.Scene.OPEN && !player.horizontalCollision;
        boolean wide = level && shortcutEnd == pathIndex && distance > .55;
        boolean last = pathIndex == path.size() - 1;
        float lookYaw = heading;
        float lookPitch = style.cruisingPitch(ground, initialPitch);
        facingChest = false;
        if (last && chest != null && flat && distance < style.approachLead() + .45) {
            Vec3 point = chestAim(client);
            if (point != null) {
                Vec3 v = point.subtract(player.getEyePosition());
                float offset = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-v.x, v.z)) - heading);
                float blend = (float) Math.clamp(1 - (distance - .35) / style.approachLead(), 0, 1);
                // Keep a walkable bearing while closing in. Finish larger turns once stopped.
                lookYaw += WardenMotion.approachOffset(style, wide, offset, blend);
                lookPitch += ((float) -Math.toDegrees(Math.atan2(v.y, v.horizontalDistance())) - lookPitch) * blend;
                facingChest = true;
            }
        }
        WardenStyle.Scene scene = facingChest ? WardenStyle.Scene.CHEST : ground;
        turn(player, lookYaw, lookPitch, facingChest);
        float remaining = Mth.wrapDegrees(heading - player.getYRot());
        int input = motion.direction(player.tickCount, style, scene, remaining, wide, smoothness, brakeDistance);
        boolean straight = input == WardenMotion.FORWARD && Math.abs(remaining) < 9;
        boolean sprint = straight && wide && distance > (sprintHeld ? 1.35 : 2.4) && style.sprints(scene);
        double dx = target.x + .5 - player.getX(), dz = target.z + .5 - player.getZ();
        boolean jump = input == WardenMotion.FORWARD && player.onGround() && target.y - player.getY() > player.maxUpStep()
                && dx * dx + dz * dz < style.jumpDistanceSquared();
        if (!jump && straight && wide && distance > 5 && player.onGround()
                && style.count(scene, WardenStyle.Metric.JUMP_PERIOD) > 0
                && ownerLevel.noCollision(player, player.getBoundingBox().expandTowards(dx, 1.3, dz)))
            jump = motion.runningJump(style);
        holdKeys(client, input, jump, sprint);
    }

    private boolean openBend(Minecraft client, Step previous, Step target, Step next) {
        if (Math.abs(previous.y - target.y) > .05 || Math.abs(next.y - target.y) > .05) return false;
        Step corner = sample(client, previous.x + next.x - target.x, target.supportY,
                previous.z + next.z - target.z);
        if (corner == null || Math.abs(corner.y - target.y) > .05
                || (boundary != null && !boundary.contains(corner))) return false;
        Step exit = sample(client, next.x, next.supportY, next.z);
        // A clear cell at each corner does not guarantee that cutting the corner
        // is safe. Reject early turning across partial blocks or a failed crossing.
        return exit != null && Math.abs(exit.y - target.y) <= .05
                && (boundary == null || boundary.contains(exit))
                && (blockedSegment == null || (!blockedSegment.excludes(previous, corner)
                        && !blockedSegment.excludes(corner, next)))
                && loaded(ownerLevel, previous.x, previous.z)
                && clear(ownerLevel, ownerPlayer, body(previous.x, previous.y, previous.z, 0)
                        .expandTowards(next.x - previous.x, 0, next.z - previous.z));
    }

    void turn(LocalPlayer player, float yaw, float pitch, boolean chest) {
        WardenStyle.Scene scene = chest ? WardenStyle.Scene.CHEST : terrain;
        int horizontal = controls.cameraSmoothness();
        interpolateYaw = style != null || horizontal != 0;
        interpolatePitch = style != null || chest && horizontal != 0;
        float yawError = Mth.wrapDegrees(yaw - player.getYRot()), pitchError = pitch - player.getXRot();
        if (style == null) motion.turn(player.tickCount, yawError, pitchError, chest, horizontal);
        else motion.follow(player.tickCount, style, scene == null ? WardenStyle.Scene.OPEN : scene,
                yawError, pitchError, horizontal);
        player.setYRot(player.getYRot() + motion.yawStep());
        if (chest || style != null) player.setXRot(Mth.clamp(player.getXRot() + motion.pitchStep(), -90f, 90f));
        player.yHeadRot = player.getYRot();
    }

    float cameraOffset(int tick, float partialTick, boolean yaw) {
        return (yaw ? interpolateYaw : interpolatePitch) ? motion.cameraOffset(tick, partialTick, yaw) : 0;
    }

    private void fail(Minecraft client, String reason) {
        stop(client);
        failureReason = reason;
        status = Status.UNREACHABLE;
    }

    private void blocked(Minecraft client, String reason) {
        blocked(client, reason, true);
    }

    private void blocked(Minecraft client, String reason, boolean invalidFooting) {
        // An obstructed final edge can still lead to a valid destination from another side.
        int index = Math.min(pathIndex, path.size() - 1);
        BlockedSegment failed = new BlockedSegment(index > 0 ? path.get(index - 1) : null,
                path.get(index), invalidFooting && index == path.size() - 1);
        fail(client, reason);
        blockedSegment = failed;
    }

    private void holdKeys(Minecraft client, boolean forward, boolean jump) {
        holdKeys(client, forward ? WardenMotion.FORWARD : 0, jump, false);
    }

    private void holdKeys(Minecraft client, int input, boolean jump, boolean sprint) {
        ownsKeys = true;
        walking = input != 0;
        if (!walking) motion.release();
        client.options.keyUp.setDown((input & WardenMotion.FORWARD) != 0);
        client.options.keyDown.setDown(false);
        client.options.keyLeft.setDown((input & WardenMotion.LEFT) != 0);
        client.options.keyRight.setDown((input & WardenMotion.RIGHT) != 0);
        client.options.keyJump.setDown(jump);
        client.options.keyShift.setDown(false);
        client.options.keySprint.setDown(sprint);
        sprintHeld = sprint;
    }

    private void restoreKeys(Minecraft client) {
        walking = false;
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

    private static boolean loaded(ClientLevel level, int x, int z) {
        return level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
    }

    private static Step sample(Minecraft client, int x, int supportY, int z) {
        ClientLevel level = client.level;
        if (level == null || !level.isInsideBuildHeight(supportY) || !loaded(level, x, z)) return null;
        BlockPos support = new BlockPos(x, supportY, z);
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
    private record BlockedSegment(Step from, Step to, boolean finalApproach) {
        // Compare physical supports, even if their headroom changed between snapshots.
        static boolean same(Step a, Step b) {
            return a.x == b.x && a.supportY == b.supportY && a.z == b.z;
        }

        boolean excludes(Step a, Step b) {
            if (from == null) return same(b, to);
            return (same(a, from) && same(b, to)) || (same(a, to) && same(b, from));
        }
    }
    private record Goal(int x, int y, int z, double penalty) {
        Goal(int x, int y, int z) { this(x, y, z, 0); }
    }
    private record Boundary(Vec3 center, double radiusSquared) {
        boolean contains(Vec3 position) {
            return center.distanceToSqr(position) <= radiusSquared;
        }

        boolean contains(Step step) {
            return center.distanceToSqr(step.x + 0.5, step.y, step.z + 0.5) <= radiusSquared;
        }

        boolean intersectsColumn(int x, int z, double minY, double maxY) {
            double y = Mth.clamp(center.y, minY, maxY);
            return center.distanceToSqr(x + 0.5, y, z + 0.5) <= radiusSquared;
        }

        boolean possibleGoal(BlockPos goal) {
            // Match the slab tolerance in findRoute. Capture checks the exact standing height.
            return intersectsColumn(goal.getX(), goal.getZ(),
                    goal.getY() - GOAL_HEIGHT_TOLERANCE, goal.getY() + GOAL_HEIGHT_TOLERANCE);
        }
    }
    private record Snapshot(List<Step> cells, double startX, double startY, double startZ,
                            List<Goal> goals, BlockedSegment avoid) {
        Snapshot(List<Step> cells, double x, double y, double z, List<Goal> goals) {
            this(cells, x, y, z, goals, null);
        }
        Snapshot(List<Step> cells, double x, double y, double z, int goalX, int goalY, int goalZ) {
            this(cells, x, y, z, List.of(new Goal(goalX, goalY, goalZ)));
        }
    }
    private record Route(List<Step> steps, Goal goal, String reason, boolean allowDetour) {
        static Route failed(String reason) { return new Route(List.of(), null, reason, false); }
    }
    private record QueueNode(Step step, double cost, double priority) {}

    private static final class Capture {
        final int minX, maxX, minZ, maxZ, minY, maxY;
        final double startX, startY, startZ;
        final List<Goal> goals;
        final Boundary boundary;
        final List<Step> cells = new ArrayList<>();
        boolean surfaceLimitExceeded;
        int x, y, z;

        Capture(LocalPlayer player, List<Goal> goals, int worldMinY, int worldMaxY, int margin, Boundary boundary) {
            startX = player.getX(); startY = player.getY(); startZ = player.getZ();
            this.goals = goals;
            this.boundary = boundary;
            int sx = Mth.floor(startX), sy = Mth.floor(startY), sz = Mth.floor(startZ);
            int left = sx, right = sx, bottom = sy, top = sy, near = sz, far = sz;
            for (Goal goal : goals) {
                left = Math.min(left, goal.x);
                right = Math.max(right, goal.x);
                bottom = Math.min(bottom, goal.y);
                top = Math.max(top, goal.y);
                near = Math.min(near, goal.z);
                far = Math.max(far, goal.z);
            }
            minX = Math.max(sx - MAX_LEG_RANGE, left - margin);
            maxX = Math.min(sx + MAX_LEG_RANGE, right + margin);
            minZ = Math.max(sz - MAX_LEG_RANGE, near - margin);
            maxZ = Math.min(sz + MAX_LEG_RANGE, far + margin);
            minY = Math.max(worldMinY, bottom - margin / 2 - 1);
            maxY = Math.min(worldMaxY, top + margin / 2);
            x = minX; y = minY; z = minZ;
        }

        void captureTick(Minecraft client) {
            long until = System.nanoTime() + CAPTURE_BUDGET_NS;
            for (int checked = 0; checked < CELLS_PER_TICK && !complete(); checked++) {
                if (y == minY) {
                    double dx = x + 0.5 - startX, dz = z + 0.5 - startZ;
                    // A missing column must not consume the entire vertical sampling budget.
                    if (dx * dx + dz * dz > MAX_LEG_RANGE * MAX_LEG_RANGE
                            || (boundary != null && !boundary.intersectsColumn(x, z, minY, maxY + 1.0))
                            || !loaded(client.level, x, z)) y = maxY + 1;
                }
                if (y <= maxY) {
                    Step step = sample(client, x, y, z);
                    // Exclude all unsafe nodes before handing the immutable graph to the worker.
                    if (step != null && (boundary == null || boundary.contains(step))) {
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
        Snapshot freeze(BlockedSegment avoid) {
            return new Snapshot(List.copyOf(cells), startX, startY, startZ, goals, avoid);
        }
    }

    private static long column(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    /** Pure-data A*: must never access a Minecraft world or a live entity. */
    private static Route findRoute(Snapshot snapshot) {
        Map<Long, List<Step>> columns = new HashMap<>();
        Step start = null;
        double startScore = Double.POSITIVE_INFINITY;
        for (Step step : snapshot.cells) {
            if (Thread.currentThread().isInterrupted()) return Route.failed("Route planning cancelled.");
            columns.computeIfAbsent(column(step.x, step.z), ignored -> new ArrayList<>()).add(step);
            double dx = step.x + 0.5 - snapshot.startX, dz = step.z + 0.5 - snapshot.startZ;
            double dy = Math.abs(step.y - snapshot.startY);
            double score = dx * dx + dz * dz + dy * dy * 3;
            if (step.x == (int) Math.floor(snapshot.startX)
                    && step.z == (int) Math.floor(snapshot.startZ) && dy <= 0.7 && score < startScore) {
                start = step; startScore = score;
            }
        }
        Map<Step, Goal> destinations = new HashMap<>();
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (Goal goal : snapshot.goals) {
            if (Thread.currentThread().isInterrupted()) return Route.failed("Route planning cancelled.");
            List<Step> column = columns.get(column(goal.x, goal.z));
            if (column == null) continue;
            for (Step step : column) {
                if (Math.abs(step.y - goal.y) > GOAL_HEIGHT_TOLERANCE) continue;
                if (snapshot.avoid != null && snapshot.avoid.finalApproach
                        && BlockedSegment.same(step, snapshot.avoid.to)) continue;
                destinations.putIfAbsent(step, goal);
                minX = Math.min(minX, goal.x);
                maxX = Math.max(maxX, goal.x);
                minZ = Math.min(minZ, goal.z);
                maxZ = Math.max(maxZ, goal.z);
            }
        }
        if (start == null || destinations.isEmpty())
            return Route.failed("No safe loaded terrain connects the current position to this chest.");
        GoalBounds bounds = new GoalBounds(minX, maxX, minZ, maxZ);
        PriorityQueue<QueueNode> open = new PriorityQueue<>(Comparator.comparingDouble(QueueNode::priority));
        Map<Step, Double> scores = new HashMap<>();
        Map<Step, Step> previous = new HashMap<>();
        scores.put(start, 0.0);
        open.add(new QueueNode(start, 0, bounds.distance(start)));
        int expanded = 0;
        Step bestGoal = null;
        double bestCost = Double.POSITIVE_INFINITY;
        while (!open.isEmpty() && expanded++ < MAX_EXPANSIONS) {
            if ((expanded & 127) == 0 && Thread.currentThread().isInterrupted()) {
                return Route.failed("Route planning cancelled.");
            }
            QueueNode current = open.poll();
            if (current.priority >= bestCost) break;
            if (current.cost > scores.getOrDefault(current.step, Double.POSITIVE_INFINITY) + 0.0001) continue;
            Goal goal = destinations.get(current.step);
            if (goal != null && current.cost + goal.penalty < bestCost) {
                bestGoal = current.step;
                bestCost = current.cost + goal.penalty;
                if (goal.penalty == 0) break;
            }
            for (int[] direction : DIRECTIONS) {
                List<Step> candidates = columns.get(column(current.step.x + direction[0], current.step.z + direction[1]));
                if (candidates == null) continue;
                for (Step next : candidates) {
                    if (snapshot.avoid != null && snapshot.avoid.excludes(current.step, next)) continue;
                    double delta = next.y - current.step.y;
                    if (delta > 1.001 || delta < -2.001) continue;
                    if (delta > 0.45 && current.step.clearance < Math.ceil(delta - 0.001)) continue;
                    if (delta < -0.45 && next.clearance < Math.ceil(-delta - 0.001)) continue;
                    double cost = current.cost + 1 + Math.max(0, delta) * 0.35 + Math.max(0, -delta) * 0.2;
                    if (cost >= scores.getOrDefault(next, Double.POSITIVE_INFINITY)) continue;
                    scores.put(next, cost);
                    previous.put(next, current.step);
                    open.add(new QueueNode(next, cost, cost + bounds.distance(next)));
                }
            }
        }
        if (bestGoal != null) {
            ArrayList<Step> result = new ArrayList<>();
            for (Step cursor = bestGoal; cursor != null; cursor = previous.get(cursor)) result.add(cursor);
            Collections.reverse(result);
            return new Route(List.copyOf(result), destinations.get(bestGoal), "", false);
        }
        return new Route(List.of(), null, "No safe walking route was found through the loaded terrain.", open.isEmpty());
    }

    /** Lower bound to any valid approach, independent of how many approaches the chest has. */
    private record GoalBounds(int minX, int maxX, int minZ, int maxZ) {
        int distance(Step step) {
            return Math.max(0, Math.max(minX - step.x, step.x - maxX))
                    + Math.max(0, Math.max(minZ - step.z, step.z - maxZ));
        }
    }
}
