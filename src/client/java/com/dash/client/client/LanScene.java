package com.dash.client.client;

import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientRegistryLayer;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.telemetry.TelemetryEventSender;
import net.minecraft.client.telemetry.WorldSessionTelemetryManager;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.stats.StatsCounter;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

/** Local 3D display. No saved world, server connection, downloaded data packs or remote Java objects. */
final class LanScene implements AutoCloseable {
    private final Minecraft mc = Minecraft.getInstance();
    private final net.minecraft.client.CameraType initialCamera = mc.options.getCameraType();
    private final CompletableFuture<RegistryAccess.Frozen> registries =
            CompletableFuture.supplyAsync(LanScene::loadRegistries);
    private ViewConnection view;
    private LanTerrain terrain;
    private ClientLevel world;
    private final Map<Integer, LivingEntity> actors = new HashMap<>();
    private long lastPose, lastHud;
    private long nextHudRequest;
    private int lastSlot = -1, lastItem = -1;
    private boolean reopen;

    // Populate render registries from the client's own vanilla resources, as for a new local world.
    private static RegistryAccess.Frozen loadRegistries() {
        var layers = ClientRegistryLayer.createRegistryAccess();
        var fixed = layers.getAccessForLoading(ClientRegistryLayer.REMOTE);
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource()))) {
            var tags = TagLoader.loadTagsForExistingRegistries(resources, fixed);
            var dynamic = RegistryDataLoader.load(resources, TagLoader.buildUpdatedLookups(fixed, tags),
                    RegistryDataLoader.WORLDGEN_REGISTRIES);
            return layers.replaceFrom(ClientRegistryLayer.REMOTE, dynamic).compositeAccess();
        }
    }

    // ClientLevel requires a listener for registry/recipe lookups. This object has no socket.
    private static final class ViewConnection extends ClientPacketListener {
        ClientLevel level;
        private final PlayerInfo self;
        ViewConnection(Minecraft mc, RegistryAccess.Frozen registry) {
            super(mc, new Connection(PacketFlow.CLIENTBOUND), new CommonListenerCookie(
                    new LevelLoadTracker(), mc.getGameProfile(),
                    new WorldSessionTelemetryManager(TelemetryEventSender.DISABLED, false, null, null),
                    registry, FeatureFlags.DEFAULT_FLAGS, null, null, null, new HashMap<>(), null,
                    new HashMap<>(), ServerLinks.EMPTY, new HashMap<>(), false));
            self = new PlayerInfo(mc.getGameProfile(), false);
        }
        @Override public ClientLevel getLevel() { return level; }
        @Override public PlayerInfo getPlayerInfo(UUID id) {
            return self.getProfile().id().equals(id) ? self : null;
        }
        @Override public void send(Packet<?> packet) { /* Display only. Never queue vanilla packets. */ }
        @Override public void tick() { /* No network, telemetry or chat key refresh. */ }
    }

    private void open(LanPose pose) throws IOException {
        if (world != null) unload();
        if (mc.level != null || mc.player != null || mc.getConnection() != null) throw new IOException("BUSY");
        var registry = registries.join();
        var type = registry.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(switch (pose.dimension()) {
            case 1 -> BuiltinDimensionTypes.NETHER;
            case 2 -> BuiltinDimensionTypes.END;
            default -> BuiltinDimensionTypes.OVERWORLD;
        });
        view = new ViewConnection(mc, registry);
        world = new ClientLevel(view, new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false),
                pose.world(), type, 5, 5, mc.levelRenderer, false, 0, 63);
        view.level = world;
        terrain = new LanTerrain(lightingListener(world));
        mc.gameMode = new MultiPlayerGameMode(mc, view);
        mc.player = new LocalPlayer(mc, world, view, new StatsCounter(), new ClientRecipeBook(), Input.EMPTY, false) {
            // Position comes exclusively from samples. Do not integrate gravity or walk twice.
            @Override public void tick() { tickCount++; }
        };
        mc.player.noPhysics = true;
        mc.player.snapTo(pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch());
        mc.gameMode.setLocalMode(GameType.SURVIVAL);
        mc.setLevel(world);
        world.addEntity(mc.player);
        mc.setCameraEntity(mc.player);
    }

    // Sodium normally receives the light flag from the network packet listener.
    // A local view installs light directly, so pair that operation with the same lifecycle notification.
    private static java.util.function.BiConsumer<net.minecraft.world.level.ChunkPos, Boolean>
            lightingListener(ClientLevel level) throws IOException {
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) return null;
        String pkg = "net.caffeinemc.mods.sodium.client.render.chunk.map.";
        try {
            var holder = Class.forName(pkg + "ChunkTrackerHolder");
            var tracker = holder.getMethod("get", ClientLevel.class).invoke(null, level);
            var type = tracker.getClass();
            var add = type.getMethod("onChunkStatusAdded", int.class, int.class, int.class);
            var remove = type.getMethod("onChunkStatusRemoved", int.class, int.class, int.class);
            int light = Class.forName(pkg + "ChunkStatus").getField("FLAG_HAS_LIGHT_DATA").getInt(null);
            return (pos, present) -> {
                try {
                    (present ? add : remove).invoke(tracker, pos.x, pos.z, light);
                } catch (ReflectiveOperationException unsupported) {
                    throw new IllegalStateException("Sodium lighting update failed", unsupported);
                }
            };
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            throw new IOException("Incompatible Sodium chunk tracker", unsupported);
        }
    }

    boolean ready() { return registries.isDone(); }
    boolean fresh() { return world != null && lastPose != 0 && System.nanoTime() - lastPose < 400_000_000L; }

    void update(MirrorLink link, LanViewer screen) throws IOException {
        if (!ready()) return;
        for (int i = 0; i < 8; i++) {
            byte[] frame = link.poll();
            if (frame == null) break;
            receive(frame, screen);
        }
        // Pairing can precede login by minutes. Input expires in 350 ms, so negotiate only
        // after a live pose, retrying if the request was lost or the host was still loading.
        long now = System.nanoTime();
        if (fresh() && lastHud == 0 && (nextHudRequest == 0 || now - nextHudRequest >= 0)) {
            if (LanPublisher.requestSnapshot(link)) nextHudRequest = now + 1_000_000_000L;
        }
        if (mc.screen == screen) screen.transmit(link);
        else screen.neutral(link);
    }

    private void receive(byte[] frame, LanViewer screen) throws IOException {
        if (world != null && (mc.level != world || mc.getConnection() != view)) throw new IOException("BUSY");
        if (MirrorLink.isReset(frame)) {
            screen.resetScene();
            lastPose = lastHud = nextHudRequest = 0;
            reopen = true;
            return;
        }
        if (!reopen && frame[0] == LanHud.KIND && world != null && mc.player != null) {
            LanHud.apply(mc.player, frame);
            lastHud = System.nanoTime();
            return;
        }
        if (!reopen && frame[0] == 42 && world != null) {
            terrain.receive(world, frame);
            return;
        }
        LanPose p = LanPose.decode(frame);
        screen.status(p);
        if (!p.visible()) { lastPose = 0; return; }
        if (reopen || world == null || !world.dimension().equals(p.world())) {
            open(p);
            reopen = false;
        }
        lastPose = System.nanoTime();
        var player = mc.player;
        move(player, p.x(), p.y(), p.z(), p.yaw(), p.pitch());
        player.setPose(switch (p.stance()) {
            case 1 -> Pose.CROUCHING;
            case 2 -> Pose.SWIMMING;
            default -> Pose.STANDING;
        });
        world.getChunkSource().updateViewCenter(player.chunkPosition().x, player.chunkPosition().z);
        world.setTimeFromServer(world.getGameTime(), p.time(), false);
        world.setRainLevel(p.rain());
        world.setThunderLevel(p.thunder());
        if (lastHud == 0 || lastPose - lastHud > 400_000_000L) player.setHealth(Math.max(1, p.health()));
        player.getFoodData().setFoodLevel(p.food());
        if (p.slot() != lastSlot || p.item() != lastItem) {
            player.getInventory().setSelectedSlot(p.slot());
            if (net.minecraft.world.item.Item.getId(player.getMainHandItem().getItem()) != p.item())
                player.getInventory().setItem(p.slot(), LanPose.display(p.item()));
            lastSlot = p.slot();
            lastItem = p.item();
        }
        var unseen = new HashSet<>(actors.keySet());
        for (var a : p.actors()) {
            var actor = actors.get(a.id());
            var type = a.type() == -1 ? EntityType.PLAYER : BuiltInRegistries.ENTITY_TYPE.byId(a.type());
            if (type == null || !BuiltInRegistries.ENTITY_TYPE.getKey(type).getNamespace().equals("minecraft")) continue;
            if (actor == null || actor.getType() != type || actor.isRemoved()) {
                if (actor != null) remove(actor);
                var entity = type == EntityType.PLAYER
                        ? new RemotePlayer(world, new GameProfile(UUID.randomUUID(), "LAN"))
                        : type.create(world, EntitySpawnReason.LOAD);
                if (!(entity instanceof LivingEntity living)) continue;
                actor = living;
                actor.setNoGravity(true);
                actor.noPhysics = true;
                actor.setSilent(true);
                actor.snapTo(p.x()+a.dx(), p.y()+a.dy(), p.z()+a.dz(), a.yaw(), a.pitch());
                world.addEntity(actor);
                actors.put(a.id(), actor);
            }
            move(actor, p.x()+a.dx(), p.y()+a.dy(), p.z()+a.dz(), a.yaw(), a.pitch());
            if (net.minecraft.world.item.Item.getId(actor.getMainHandItem().getItem()) != a.item())
                actor.setItemSlot(EquipmentSlot.MAINHAND, LanPose.display(a.item()));
            unseen.remove(a.id());
        }
        for (int id : unseen) remove(actors.remove(id));
    }

    private static void move(LivingEntity actor, double x, double y, double z, float yaw, float pitch) {
        if (actor.distanceToSqr(x, y, z) > 64) actor.snapTo(x, y, z, yaw, pitch);
        actor.setOldPosAndRot();
        actor.yHeadRotO = actor.yHeadRot;
        actor.yBodyRotO = actor.yBodyRot;
        actor.setPos(x, y, z);
        float next = actor.getYRot() + Mth.wrapDegrees(yaw - actor.getYRot());
        actor.setYRot(next);
        actor.setXRot(pitch);
        actor.setYHeadRot(next);
        actor.setYBodyRot(next);
    }

    private void remove(LivingEntity e) { world.removeEntity(e.getId(), Entity.RemovalReason.DISCARDED); }

    private void unload() {
        if (world != null && mc.level == world) {
            mc.setCameraEntity(null);
            mc.gameRenderer.resetData();
            mc.gameMode = null;
            mc.setLevel(null);
            mc.player = null;
        }
        if (view != null) {
            view.level = null;
            view.close();
        }
        lastSlot = lastItem = -1;
        nextHudRequest = lastHud = lastPose = 0;
        actors.clear();
        terrain = null;
        world = null;
        view = null;
    }
    @Override public void close() {
        mc.options.setCameraType(initialCamera);
        unload();
    }
}
