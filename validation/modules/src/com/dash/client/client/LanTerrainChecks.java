package com.dash.client.client;

import com.mojang.serialization.Lifecycle;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

/** Real Mojang palettes, no game window or remote connection required. */
public final class LanTerrainChecks {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static Biome biome() {
        return new Biome.BiomeBuilder().temperature(0.5f).downfall(0.5f)
                .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x307FFF).build()).build();
    }

    public static void main(String[] args) throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        registry.register(Biomes.PLAINS, biome(), RegistrationInfo.BUILT_IN);
        registry.register(Biomes.FOREST, biome(), RegistrationInfo.BUILT_IN);
        registry.freeze();
        var factory = PalettedContainerFactory.create(new RegistryAccess.ImmutableRegistryAccess(List.of(registry)));
        var states = factory.createForBlockStates();
        for (int i = 0; i < 4096; i++) states.getAndSetUnchecked(i & 15, i >>> 8, i >>> 4 & 15,
                (i % 2 == 0 ? Blocks.GRASS_BLOCK : Blocks.WATER).defaultBlockState());
        states.set(2, 9, 4, Blocks.CHEST.defaultBlockState());
        states.set(6, 7, 8, Blocks.OAK_STAIRS.getStateDefinition().getPossibleStates().get(7));
        var biomes = factory.createForBiomes();
        biomes.set(3, 2, 1, registry.getOrThrow(Biomes.FOREST));
        var section = new LevelChunkSection(states, biomes);
        var column = new LevelChunkSection[24];
        Arrays.fill(column, section);
        column[23] = new LevelChunkSection(factory);
        ByteBuffer wire = ByteBuffer.allocate(1 << 20);
        var codec = new LanTerrain();
        codec.writeSections(wire, column);
        var mixed = new DataLayer();
        mixed.set(1, 2, 3, 11);
        for (var light : new DataLayer[] { null, new DataLayer(), new DataLayer(15), mixed })
            LanTerrain.writeLight(wire, light);
        wire.flip();
        check(wire.get() == 24, "section count");
        var palette = new ArrayList<BlockState>();
        palette.add(Blocks.AIR.defaultBlockState());
        var containers = new ArrayList<BlockPos>();
        var local = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int n = 0; n < 24; n++) {
                var copy = LanTerrain.readSection(factory, registry, wire, palette, new BlockPos(0, n * 16, 0), containers);
                copy.write(local);
                var cached = new LevelChunkSection(factory);
                cached.read(local);
                check(!local.isReadable(), "trailing local data");
                local.clear();
                for (int i = 0; i < 4096; i++) {
                    int x = i & 15, y = i >>> 8, z = i >>> 4 & 15;
                    check(cached.getBlockState(x, y, z) == column[n].getBlockState(x, y, z), "block identity");
                }
                check(cached.getNoiseBiome(3, 2, 1) == column[n].getNoiseBiome(3, 2, 1), "biome");
            }
        } finally { local.release(); }
        check(containers.size() == 23 && containers.get(2).equals(new BlockPos(2, 41, 4)), "container geometry");
        check(LanTerrain.readLight(wire) == null && LanTerrain.readLight(wire).isEmpty()
                && LanTerrain.readLight(wire).get(0, 0, 0) == 15
                && LanTerrain.readLight(wire).get(1, 2, 3) == 11 && !wire.hasRemaining(), "light layers");
        for (int dim = 0; dim < 3; dim++) {
            int full = dim == 0 ? 24 : 16, floor = dim == 0 ? -4 : 0;
            var normal = LanPose.Layout.fit(dim, floor, full, 60);
            check(normal.displayY(1032.75) == 1032.75 && normal.covers(floor, full, 60), "unmodified vanilla Y");
            for (int min : new int[]{-100, -8, -4, 0, 4, 8}) {
                for (int height : new int[]{8, 16, 24, 32, 64}) {
                    for (int sectionY = min; sectionY < min + height; sectionY++) {
                        var fit = LanPose.Layout.fit(dim, min, height, sectionY);
                        double y = fit.displayY(sectionY * 16 + .25);
                        check(fit.covers(min, height, sectionY) && fit.sections() == full
                                && y >= floor * 16 && y < (floor + full) * 16, "position outside view");
                        check(y == (sectionY - fit.sourceMin() + floor) * 16 + .25, "offset drift");
                    }
                }
            }
        }
        var oldWorld = LanPose.Layout.fit(0, 0, 16, 5);
        check(oldWorld.displayY(82.5) == 82.5, "short overworld Y must be preserved");
        wire.clear();
        codec.writeSections(wire, Arrays.copyOf(column, 16), oldWorld.sourceMin(), oldWorld.sections());
        wire.flip();
        palette.clear();
        palette.add(Blocks.AIR.defaultBlockState());
        containers.clear();
        check(wire.get() == 24, "padded section count");
        for (int n = -4; n < 20; n++) {
            var copy = LanTerrain.readSection(factory, registry, wire, palette, new BlockPos(0, n * 16, 0), containers);
            check(copy.getBlockState(2, 9, 4).is(n >= 0 && n < 16 ? Blocks.CHEST : Blocks.AIR), "incorrect padding");
        }
        check(!wire.hasRemaining() && containers.size() == 16, "short world column length");
        check(MirrorLink.isReset(new byte[]{44,1}) && !MirrorLink.isReset(new byte[]{44,1,0})
                && !MirrorLink.isReset(new byte[]{44,0}), "invalid scene control frame");
        System.out.println("PASS LAN projection: 3 layouts, custom heights, section padding, exact reset marker");
        for (byte[] bad : new byte[][] {{0, 0}, {16, 1}, {0, 1, 42, 42}, {16, 0, 0, 0, 0}}) {
            try {
                LanTerrain.readSection(factory, registry, ByteBuffer.wrap(bad), palette, BlockPos.ZERO, containers);
                throw new AssertionError("malformed run accepted");
            } catch (IOException expected) { }
        }
        try {
            LanTerrain.readLight(ByteBuffer.wrap(new byte[]{18}));
            throw new AssertionError("unknown light layer");
        } catch (IOException expected) { }
        System.out.println("PASS LAN terrain · 24 native sections, 98304 blocks, biomes, containers, light and malformed frames");
    }
}
