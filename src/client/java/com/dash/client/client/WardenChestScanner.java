package com.dash.client.client;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/**
 * Reads chest block states from loaded section palettes instead of block-entity bookkeeping.
 * Servers may omit/delay block-entity tags while still sending the chest's visible block state.
 * One scan pass is incremental; callers decide whether and when to repeat a pass for late chunks.
 */
public final class WardenChestScanner {
    private static final Predicate<BlockState> CHEST = state -> state.getBlock() instanceof ChestBlock;
    private static final int WORK_PER_TICK = 4096;
    private static final long BUDGET_NANOS = 2_000_000L;

    private final List<ChunkPos> chunks = new ArrayList<>();
    private final Set<BlockPos> found = new LinkedHashSet<>();
    private ClientLevel level;
    private Vec3 origin;
    private double radiusSquared;
    private int minY, maxY;
    private int chunkIndex;
    private int loadedChunks;
    private int unavailableChunks;
    private int inspectedSections;
    private LevelChunk activeChunk;
    private int sectionIndex;
    private int finalSectionIndex;
    private int blockIndex = -1;
    private boolean complete = true;
    private long generation;

    /** Must be invoked on the Minecraft client thread. Does not request or generate chunks. */
    public void begin(Minecraft client, Vec3 center, int radius) {
        requireClientThread(client);
        if (center == null || radius < 1 || radius > 128) throw new IllegalArgumentException("Invalid scan bounds");
        reset();
        level = client.level;
        origin = center;
        radiusSquared = (double) radius * radius;
        if (level == null) return;
        minY = Math.max(level.getMinY(), (int) Math.floor(center.y - radius));
        // LevelHeightAccessor.getMaxY() is inclusive in 1.21.11.
        maxY = Math.min(level.getMaxY(), (int) Math.floor(center.y + radius));
        int minChunkX = SectionPos.blockToSectionCoord(center.x - radius);
        int maxChunkX = SectionPos.blockToSectionCoord(center.x + radius);
        int minChunkZ = SectionPos.blockToSectionCoord(center.z - radius);
        int maxChunkZ = SectionPos.blockToSectionCoord(center.z + radius);
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                double dx = axisDistance(center.x, x * 16.0, x * 16.0 + 16);
                double dz = axisDistance(center.z, z * 16.0, z * 16.0 + 16);
                if (dx * dx + dz * dz <= radiusSquared) chunks.add(new ChunkPos(x, z));
            }
        }
        complete = chunks.isEmpty() || minY > maxY;
    }

    /** Returns true only when every currently scheduled chunk has been considered once. */
    public boolean tick(Minecraft client) {
        requireClientThread(client);
        if (complete) return true;
        if (client.level != level) {
            reset();
            return true;
        }
        long deadline = System.nanoTime() + BUDGET_NANOS;
        // A chunk replaced or discarded between ticks must not keep stale sections alive.
        if (activeChunk != null) {
            ChunkPos pos = chunks.get(chunkIndex);
            LevelChunk current = loadedChunk(pos);
            if (current != activeChunk) {
                activeChunk = null;
                blockIndex = -1;
                if (current == null) { unavailableChunks++; chunkIndex++; }
            }
        }
        for (int work = 0; work < WORK_PER_TICK && !complete; work++) {
            if (work != 0 && (work & 31) == 0 && System.nanoTime() >= deadline) break;
            if (activeChunk == null) {
                if (chunkIndex >= chunks.size()) { complete = true; break; }
                activeChunk = loadedChunk(chunks.get(chunkIndex));
                if (activeChunk == null) { unavailableChunks++; chunkIndex++; continue; }
                loadedChunks++;
                sectionIndex = Math.max(0, activeChunk.getSectionIndex(minY));
                finalSectionIndex = Math.min(activeChunk.getSections().length - 1,
                        activeChunk.getSectionIndex(maxY));
                blockIndex = -1;
            }
            if (sectionIndex > finalSectionIndex) {
                activeChunk = null;
                chunkIndex++;
                continue;
            }
            LevelChunkSection section = activeChunk.getSection(sectionIndex);
            if (section == null) {
                sectionIndex++;
                blockIndex = -1;
                continue;
            }
            if (blockIndex < 0) {
                inspectedSections++;
                if (section.hasOnlyAir() || !section.maybeHas(CHEST)) {
                    sectionIndex++;
                    continue;
                }
                blockIndex = 0;
            }
            int x = blockIndex & 15;
            int z = blockIndex >> 4 & 15;
            int y = blockIndex >> 8 & 15;
            int worldY = (activeChunk.getSectionYFromSectionIndex(sectionIndex) << 4) + y;
            if (worldY >= minY && worldY <= maxY && CHEST.test(section.getBlockState(x, y, z))) {
                ChunkPos pos = activeChunk.getPos();
                BlockPos chest = new BlockPos((pos.x << 4) + x, worldY, (pos.z << 4) + z);
                if (chest.distToCenterSqr(origin) <= radiusSquared) found.add(chest);
            }
            if (++blockIndex == 4096) { blockIndex = -1; sectionIndex++; }
        }
        if (chunkIndex >= chunks.size() && activeChunk == null) complete = true;
        return complete;
    }

    public List<BlockPos> positions() { return List.copyOf(found); }
    public int discoveredCount() { return found.size(); }
    public int loadedChunkCount() { return loadedChunks; }
    /** Number of scheduled chunks that were unavailable when visited in this pass. */
    public int pendingChunkCount() { return unavailableChunks; }
    public int remainingChunkCount() { return Math.max(0, chunks.size() - chunkIndex); }
    public int sectionCount() { return inspectedSections; }
    public boolean complete() { return complete; }
    public long generation() { return generation; }

    public void reset() {
        generation++;
        complete = true;
        level = null;
        origin = null;
        activeChunk = null;
        chunks.clear();
        found.clear();
        chunkIndex = loadedChunks = unavailableChunks = inspectedSections = 0;
        sectionIndex = finalSectionIndex = 0;
        blockIndex = -1;
    }

    private LevelChunk loadedChunk(ChunkPos pos) {
        return level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.FULL, false);
    }

    private static double axisDistance(double point, double min, double max) {
        if (point < min) return min - point;
        return Math.max(0, point - max);
    }

    private static void requireClientThread(Minecraft client) {
        if (client == null || !client.isSameThread()) {
            throw new IllegalStateException("Chest scanning must run on the Minecraft client thread");
        }
    }
}
