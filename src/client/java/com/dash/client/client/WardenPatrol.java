package com.dash.client.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** One bounded tour of the loaded ground. A new tour never resets the looting session. */
final class WardenPatrol {
    private static final int[][] OFFSETS = {{0, 0}, {3, 0}, {-3, 0}, {0, 3}, {0, -3}};
    private static final int MAX_PROBES = 96;
    private static final int MAX_HEIGHT_DELTA = 12;
    private static final long PROBE_BUDGET = 1_000_000L;
    private static final int ROWS = 2 * MAX_HEIGHT_DELTA + 1;

    private final Vec3 origin;
    private final int radius;
    private final List<BlockPos> sectors = new ArrayList<>();
    private final List<BlockPos> remaining = new ArrayList<>();
    private final List<BlockPos> approaches = new ArrayList<>(OFFSETS.length);
    private BlockPos current;
    private int probe;
    private int feetY;
    private int resumeTick;
    private int arrivals;

    WardenPatrol(Vec3 origin, int radius) {
        this.origin = origin;
        this.radius = radius;
        // Sample from the original centre. Leave room to decelerate at the edge.
        int spacing = Math.min(14, radius - 2);
        int reach = (radius - 1) / spacing;
        BlockPos start = BlockPos.containing(origin);
        for (int i = -reach; i <= reach; i++) {
            for (int j = -reach; j <= reach; j++) {
                int dx = i * spacing, dz = j * spacing;
                if (dx == 0 && dz == 0 || dx * dx + dz * dz > (radius - 1) * (radius - 1)) continue;
                sectors.add(start.offset(dx, 0, dz));
            }
        }
        remaining.addAll(sectors);
    }

    /** An interrupted sector stays on the list while a newly discovered chest takes priority. */
    void interrupt() {
        current = null;
        approaches.clear();
        probe = 0;
    }

    private void finishSector() {
        remaining.remove(current);
        interrupt();
    }

    /** Returns true once, when the next tour can actually begin. */
    boolean tick(Minecraft client, WardenNavigator navigator) {
        int tick = client.player.tickCount;
        if (tick < resumeTick) return false;
        if (navigator.status() != WardenNavigator.Status.IDLE) {
            var status = navigator.tick(client);
            if (status == WardenNavigator.Status.ARRIVED || status == WardenNavigator.Status.UNREACHABLE) {
                if (status == WardenNavigator.Status.ARRIVED) arrivals++;
                navigator.stop(client);
                finishSector();
            }
            return false;
        }
        if (remaining.isEmpty()) {
            // Keep failed chests deferred during the existing rest between tours.
            // Scanning for other chests continues even if no sector was reachable.
            if (resumeTick == 0) {
                resumeTick = tick + (arrivals == 0 ? 40 : 10);
                return false;
            }
            resumeTick = 0;
            remaining.addAll(sectors);
            arrivals = 0;
            return true;
        }

        long deadline = System.nanoTime() + PROBE_BUDGET;
        for (int i = 0; i < MAX_PROBES && !remaining.isEmpty(); i++) {
            if (i > 0 && (i & 7) == 0 && System.nanoTime() >= deadline) break;
            if (current == null) {
                Vec3 here = client.player.position();
                current = remaining.getFirst();
                for (BlockPos pos : remaining) {
                    if (pos.distToCenterSqr(here) < current.distToCenterSqr(here)) current = pos;
                }
                feetY = client.player.getBlockY();
                if (!client.level.hasChunkAt(current)) {
                    finishSector();
                    continue;
                }
            }
            int[] offset = OFFSETS[probe / ROWS];
            int row = probe % ROWS;
            int dy = (row & 1) == 0 ? -(row / 2) : (row + 1) / 2;
            BlockPos sample = new BlockPos(current.getX() + offset[0], feetY + dy, current.getZ() + offset[1]);
            double standing = WardenNavigator.standingY(client, sample);
            if (Double.isFinite(standing) && origin.distanceToSqr(sample.getX() + .5, standing, sample.getZ() + .5)
                    <= (radius - 1) * (radius - 1)) {
                approaches.add(sample);
                probe += ROWS - row;
            } else {
                probe++;
            }
            if (probe == OFFSETS.length * ROWS) {
                if (!approaches.isEmpty()) {
                    navigator.startAny(client, approaches, origin, radius);
                    return false;
                }
                finishSector();
            }
        }
        return false;
    }
}
