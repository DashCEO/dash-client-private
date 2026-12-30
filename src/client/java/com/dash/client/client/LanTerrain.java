package com.dash.client.client;

import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.zip.CRC32C;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;

/** Display-only snapshots of the host's already loaded terrain. No packets or block entity tags. */
final class LanTerrain {
    private static final int TYPE = 42, RADIUS = 5, MAX_FRAME = 1 << 20;
    private static final int MAX_SECTIONS = 24, MAX_PALETTE = 4096, MAX_PATH = 64;
    private static final ChunkPos[] OFFSETS = offsets();
    private static final Set<Heightmap.Types> HEIGHTS = Set.of(Heightmap.Types.WORLD_SURFACE,
            Heightmap.Types.MOTION_BLOCKING);
    private final Map<ChunkPos, Long> sent = new HashMap<>();
    private final Set<ChunkPos> displayed = new HashSet<>();
    private final IdentityHashMap<BlockState, Integer> palette = new IdentityHashMap<>();
    private ByteBuffer scratch;
    private ChunkPos center;
    private int sweep, near;
    private final java.util.function.BiConsumer<ChunkPos, Boolean> lighting;

    LanTerrain() { this(null); }

    LanTerrain(java.util.function.BiConsumer<ChunkPos, Boolean> lighting) {
        this.lighting = lighting;
    }

    private static ChunkPos[] offsets() {
        var offsets = new ArrayList<ChunkPos>();
        for (int z = -RADIUS; z <= RADIUS; z++)
            for (int x = -RADIUS; x <= RADIUS; x++) offsets.add(new ChunkPos(x, z));
        offsets.sort(Comparator.comparingInt(p -> p.x * p.x + p.z * p.z));
        return offsets.toArray(ChunkPos[]::new);
    }

    // Game thread only. Never load chunks, never block on I/O, and retry rejected offers.
    void send(Minecraft mc, LanPose.Layout layout, Predicate<byte[]> offer) {
        var level = mc.level;
        if (level == null || mc.player == null) return;
        var here = mc.player.chunkPosition();
        if (!here.equals(center)) {
            center = here;
            sent.keySet().removeIf(pos -> pos.getChessboardDistance(here) > RADIUS);
            sweep = near = 0;
        }
        if (scratch == null) scratch = ByteBuffer.allocate(MAX_FRAME);
        long start = System.nanoTime();
        for (int i = 0; i < 3; i++) {
            // Sweep the complete neighborhood while revisiting the nearest nine more frequently.
            boolean nearby = i == 1 && sent.size() >= 9;
            var delta = OFFSETS[nearby ? near : sweep];
            int x = here.x + delta.x, z = here.z + delta.z;
            LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
            ChunkPos pos = chunk == null ? new ChunkPos(x, z) : chunk.getPos();
            if (chunk != null || sent.containsKey(pos)) {
                scratch.clear().put((byte) TYPE).putInt(x).putInt(z).put((byte) layout.viewMin());
                if (chunk == null) scratch.put((byte) 0);
                else {
                    writeSections(scratch, chunk.getSections(), layout.sourceMin() - level.getMinSectionY(), layout.sections());
                    var light = level.getLightEngine();
                    for (int y = layout.sourceMin() - 1; y <= layout.sourceMin() + layout.sections(); y++) {
                        if (y < light.getMinLightSection() || y >= light.getMaxLightSection()) {
                            writeLight(scratch, null);
                            writeLight(scratch, null);
                            continue;
                        }
                        var layer = SectionPos.of(pos, y);
                        writeLight(scratch, light.getLayerListener(LightLayer.BLOCK).getDataLayerData(layer));
                        writeLight(scratch, light.getLayerListener(LightLayer.SKY).getDataLayerData(layer));
                    }
                }
                int length = scratch.position();
                var crc = new CRC32C();
                crc.update(scratch.array(), 0, length);
                long stamp = ((long) length << 32) | crc.getValue();
                if (sent.getOrDefault(pos, -1L) != stamp) {
                    if (!offer.test(Arrays.copyOf(scratch.array(), length))) return;
                    if (chunk == null) sent.remove(pos);
                    else sent.put(pos, stamp);
                }
            }
            if (nearby) near = (near + 1) % 9;
            else sweep = (sweep + 1) % OFFSETS.length;
            if (System.nanoTime() - start > 2_500_000L) break;
        }
    }

    // The palette is per column. Paths and per-block state indices survive global registry remaps.
    void writeSections(ByteBuffer out, LevelChunkSection[] sections) {
        writeSections(out, sections, 0, sections.length);
    }

    void writeSections(ByteBuffer out, LevelChunkSection[] sections, int first, int count) {
        if (count < 1 || count > MAX_SECTIONS) throw new IllegalArgumentException("LAN section count");
        palette.clear();
        palette.put(Blocks.AIR.defaultBlockState(), 0);
        out.put((byte) count);
        for (int n = first; n < first + count; n++) {
            if (n < 0 || n >= sections.length) {
                out.putShort((short) 4096).putShort((short) 0).put((byte) 64);
                writePath(out, "plains");
                continue;
            }
            var section = sections[n];
            if (section.hasOnlyAir()) out.putShort((short) 4096).putShort((short) 0);
            else {
                BlockState last = section.getBlockState(0, 0, 0);
                int start = 0;
                for (int i = 1; i < 4096; i++) {
                    var state = section.getBlockState(i & 15, i >>> 8, i >>> 4 & 15);
                    if (state == last) continue;
                    writeRun(out, last, i - start);
                    last = state;
                    start = i;
                }
                writeRun(out, last, 4096 - start);
            }
            for (int i = 0; i < 64;) {
                Holder<Biome> biome = section.getNoiseBiome(i & 3, i >>> 4, i >>> 2 & 3);
                int start = i++;
                while (i < 64 && biome == section.getNoiseBiome(i & 3, i >>> 4, i >>> 2 & 3)) i++;
                var key = biome.unwrapKey().orElse(null);
                out.put((byte) (i - start));
                writePath(out, key != null && vanilla(key.identifier()) ? key.identifier().getPath() : "plains");
            }
        }
    }

    private static boolean vanilla(Identifier id) {
        return id != null && id.getNamespace().equals("minecraft") && id.getPath().length() <= MAX_PATH;
    }

    private static void writePath(ByteBuffer out, String path) {
        out.put((byte) path.length()).put(path.getBytes(StandardCharsets.US_ASCII));
    }

    private void writeRun(ByteBuffer out, BlockState state, int length) {
        out.putShort((short) length);
        Integer index = palette.get(state);
        if (index != null) { out.putShort(index.shortValue()); return; }
        var block = state.getBlock();
        var id = BuiltInRegistries.BLOCK.getKey(block);
        var states = block.getStateDefinition().getPossibleStates();
        if (!vanilla(id) || palette.size() >= MAX_PALETTE || states.size() > 65535) {
            out.putShort((short) 0);
            return;
        }
        int next = palette.size();
        palette.put(state, next);
        out.putShort((short) next);
        writePath(out, id.getPath());
        out.putShort((short) states.size()).putShort((short) states.indexOf(state));
    }

    static void writeLight(ByteBuffer out, DataLayer layer) {
        if (layer == null) out.put((byte) 16);
        else if (layer.isDefinitelyHomogenous()) out.put((byte) layer.get(0, 0, 0));
        else out.put((byte) 17).put(layer.getData());
    }

    private static IOException malformed() { return new IOException("Invalid LAN terrain"); }

    private static Identifier readPath(ByteBuffer in) throws IOException {
        int length = Byte.toUnsignedInt(in.get());
        if (length == 0 || length > MAX_PATH || length > in.remaining()) throw malformed();
        String path = new String(in.array(), in.position(), length, StandardCharsets.US_ASCII);
        in.position(in.position() + length);
        if (!Identifier.isValidPath(path)) throw malformed();
        return Identifier.withDefaultNamespace(path);
    }

    private static BlockState readState(ByteBuffer in, ArrayList<BlockState> palette) throws IOException {
        int id = Short.toUnsignedInt(in.getShort());
        if (id < palette.size()) return palette.get(id);
        if (id != palette.size() || id >= MAX_PALETTE) throw malformed();
        Block block = BuiltInRegistries.BLOCK.getOptional(readPath(in)).orElse(Blocks.AIR);
        var states = block.getStateDefinition().getPossibleStates();
        int count = Short.toUnsignedInt(in.getShort()), index = Short.toUnsignedInt(in.getShort());
        if (index >= count) throw malformed();
        BlockState result = count == states.size() ? states.get(index) : block.defaultBlockState();
        palette.add(result);
        return result;
    }

    static DataLayer readLight(ByteBuffer in) throws IOException {
        int tag = Byte.toUnsignedInt(in.get());
        if (tag < 16) return new DataLayer(tag);
        if (tag == 16) return null;
        if (tag != 17) throw malformed();
        byte[] values = new byte[DataLayer.SIZE];
        in.get(values);
        return new DataLayer(values);
    }

    static LevelChunkSection readSection(PalettedContainerFactory factory, Registry<Biome> registry,
                                         ByteBuffer in, ArrayList<BlockState> palette,
                                         BlockPos origin, ArrayList<BlockPos> containers) throws IOException {
        var blocks = factory.createForBlockStates();
        for (int i = 0; i < 4096;) {
            int length = Short.toUnsignedInt(in.getShort());
            if (length < 1 || length > 4096 - i) throw malformed();
            BlockState state = readState(in, palette);
            if (state.isAir()) { i += length; continue; }
            boolean container = state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)
                    || state.is(Blocks.ENDER_CHEST) || state.getBlock() instanceof ShulkerBoxBlock;
            for (int end = i + length; i < end; i++) {
                int x = i & 15, y = i >>> 8, z = i >>> 4 & 15;
                blocks.getAndSetUnchecked(x, y, z, state);
                if (container && containers.size() < 128) containers.add(origin.offset(x, y, z));
            }
        }
        var biomes = factory.createForBiomes();
        for (int i = 0; i < 64;) {
            int length = Byte.toUnsignedInt(in.get());
            if (length < 1 || length > 64 - i) throw malformed();
            Holder<Biome> biome = registry.get(readPath(in)).orElse(null);
            if (biome == null) biome = factory.defaultBiome();
            for (int end = i + length; i < end; i++)
                biomes.getAndSetUnchecked(i & 3, i >>> 4, i >>> 2 & 3, biome);
        }
        return new LevelChunkSection(blocks, biomes);
    }

    void receive(ClientLevel level, byte[] data) throws IOException {
        if (data == null || data.length < 11 || data.length > MAX_FRAME || data[0] != TYPE) throw malformed();
        ByteBuffer in = ByteBuffer.wrap(data, 1, data.length - 1);
        var pos = new ChunkPos(in.getInt(), in.getInt());
        int min = in.get(), count = Byte.toUnsignedInt(in.get());
        if (Math.abs((long) pos.x) > 1_875_000 || Math.abs((long) pos.z) > 1_875_000
                || min != level.getMinSectionY() || count > MAX_SECTIONS
                || (count != 0 && count != level.getSectionsCount())) throw malformed();
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level != level) throw malformed();
        var here = mc.player.chunkPosition();
        if (!here.equals(center)) {
            center = here;
            displayed.removeIf(old -> {
                if (old.getChessboardDistance(here) <= RADIUS) return false;
                drop(level, old);
                return true;
            });
        }
        if (pos.getChessboardDistance(here) > RADIUS) return;
        if (count == 0) {
            if (in.hasRemaining()) throw malformed();
            if (displayed.remove(pos)) drop(level, pos);
            return;
        }
        var local = new FriendlyByteBuf(Unpooled.buffer(8192, MAX_FRAME));
        try {
            var states = new ArrayList<BlockState>();
            states.add(Blocks.AIR.defaultBlockState());
            var containers = new ArrayList<BlockPos>();
            var registry = level.registryAccess().lookupOrThrow(Registries.BIOME);
            for (int i = 0; i < count; i++) {
                var origin = SectionPos.of(pos, min + i).origin();
                // Only locally constructed, validated palettes enter Minecraft's chunk cache.
                readSection(level.palettedContainerFactory(), registry, in, states, origin, containers).write(local);
            }
            var light = level.getLightEngine();
            DataLayer[] layers = new DataLayer[light.getLightSectionCount() * 2];
            for (int i = 0; i < layers.length; i++) layers[i] = readLight(in);
            if (in.hasRemaining()) throw malformed();
            var chunk = level.getChunkSource().replaceWithPacketData(pos.x, pos.z, local, Map.of(), ignored -> {});
            if (chunk == null) return;
            displayed.add(pos);
            Heightmap.primeHeightmaps(chunk, HEIGHTS);
            for (var block : containers) chunk.getBlockEntity(block, LevelChunk.EntityCreationType.IMMEDIATE);
            for (int i = 0; i < layers.length; i += 2) {
                var where = SectionPos.of(pos, light.getMinLightSection() + i / 2);
                light.queueSectionData(LightLayer.BLOCK, where, layers[i]);
                light.queueSectionData(LightLayer.SKY, where, layers[i + 1]);
            }
            light.setLightEnabled(pos, true);
            for (int i = 0; i < count; i++)
                light.updateSectionStatus(SectionPos.of(pos, min + i), chunk.getSection(i).hasOnlyAir());
            if (lighting != null) lighting.accept(pos, true);
            level.setSectionRangeDirty(pos.x - 1, min, pos.z - 1, pos.x + 1, level.getMaxSectionY(), pos.z + 1);
            mc.levelRenderer.onChunkReadyToRender(pos);
        } catch (BufferUnderflowException invalid) {
            throw malformed();
        } finally {
            local.release();
        }
    }

    private void drop(ClientLevel level, ChunkPos pos) {
        level.getChunkSource().drop(pos);
        if (lighting != null) lighting.accept(pos, false);
        var light = level.getLightEngine();
        light.setLightEnabled(pos, false);
        for (int y = light.getMinLightSection(); y < light.getMaxLightSection(); y++) {
            var section = SectionPos.of(pos, y);
            light.queueSectionData(LightLayer.BLOCK, section, null);
            light.queueSectionData(LightLayer.SKY, section, null);
            if (y >= level.getMinSectionY() && y <= level.getMaxSectionY()) light.updateSectionStatus(section, true);
        }
    }
}
