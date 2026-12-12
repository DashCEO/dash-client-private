package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class FtTrapOverlay {
    private static final int PREVIEW_COLOR = 0xDB61ABFF;
    private static final int CAPTURE_COLOR = 0xF543ECA1;
    private static final GizmoStyle PREVIEW_STYLE = GizmoStyle.stroke(PREVIEW_COLOR, 2.0F);
    private static final GizmoStyle CAPTURE_STYLE = GizmoStyle.stroke(CAPTURE_COLOR, 2.6F);
    private static final int SEGMENTS = 48;
    private static final Vec3[] CIRCLE = new Vec3[SEGMENTS];
    private static final int MAX_PROJECTILE_TICKS = 48;
    private static final double MAX_AREA = 24;
    private static final int MAX_CAGE_WIDTH = 16;
    private static final int CAPTURE_DISPLAY_TICKS = 50;
    private static final HeldTrap mainHand = new HeldTrap();
    private static final HeldTrap offHand = new HeldTrap();

    private static boolean enabled;
    private static ClientLevel trackedLevel;
    private static Preview preview;
    private static Attempt attempt;
    private static Preview capture;
    private static long captureUntil;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            double a = Math.TAU * i / SEGMENTS;
            CIRCLE[i] = new Vec3(Math.cos(a), 0, Math.sin(a));
        }
    }

    private FtTrapOverlay() {}

    static void register() {
        FTItemRegistry.reload();
        try {
            enabled = Boolean.parseBoolean(InventoryBindSupport.load(config()).getProperty("enabled", "false"));
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read FT Trap Preview settings", error);
        }
        ClientTickEvents.END_CLIENT_TICK.register(FtTrapOverlay::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        WorldRenderEvents.AFTER_ENTITIES.register(context -> render(Minecraft.getInstance()));
        UseItemCallback.EVENT.register((player, level, hand) -> {
            Minecraft client = Minecraft.getInstance();
            if (player == client.player && level == client.level) observeUse(client, hand);
            return InteractionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            Minecraft client = Minecraft.getInstance();
            if (player == client.player && level == client.level) observeUse(client, hand);
            return InteractionResult.PASS;
        });
    }

    static boolean isEnabled() { return enabled; }

    static void toggle() {
        if (SaveMode.isPaused()) return;
        enabled = !enabled;
        if (!enabled) reset();
        try {
            var values = new java.util.Properties();
            values.setProperty("enabled", Boolean.toString(enabled));
            InventoryBindSupport.save(config(), values, "Dash Client FT Helper");
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save FT Trap Preview settings", error);
        }
    }

    private static java.nio.file.Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-ft-trap-preview.properties");
    }

    static void reset() {
        trackedLevel = null;
        preview = capture = null;
        attempt = null;
        captureUntil = 0;
        mainHand.clear();
        offHand.clear();
    }

    static void tick(Minecraft client) {
        if (!ready(client)) {
            if (trackedLevel != null) reset();
            return;
        }
        track(client.level);
        long now = client.level.getGameTime();
        if (capture != null && now >= captureUntil) capture = null;
        if (attempt != null) {
            if (now >= attempt.until()) {
                attempt = null;
            } else {
                Preview confirmed = attempt.detect(client);
                if (confirmed != null) {
                    capture = confirmed;
                    captureUntil = now + CAPTURE_DISPLAY_TICKS;
                    attempt = null;
                }
            }
        }
        var held = mainHand.get(client.player.getMainHandItem());
        if (held == null) held = offHand.get(client.player.getOffhandItem());
        preview = held == null ? null : preview(client, held);
    }

    static void observeUse(Minecraft client, InteractionHand hand) {
        if (!ready(client) || client.screen != null || client.player.isSpectator()) return;
        track(client.level);
        long now = client.level.getGameTime();
        if (attempt != null && attempt.started() == now) return;
        ItemStack stack = client.player.getItemInHand(hand);
        Trap trap = (hand == InteractionHand.MAIN_HAND ? mainHand : offHand).get(stack);
        if (trap == null || trap.width() < 3 || trap.depth() < 3
                || trap.width() > MAX_CAGE_WIDTH || trap.depth() > MAX_CAGE_WIDTH) return;
        Preview area = preview(client, trap);
        if (area == null || area.footprint() == null) return;
        var samples = sampleCage(client.level, area.footprint());
        if (samples == null) return;
        var bounds = area.footprint();
        var occupants = client.level.getEntitiesOfClass(Player.class, bounds.inflate(2, 2, 2),
                player -> player != client.player && player.isAlive() && !player.isSpectator()
                        && !player.isInvisibleTo(client.player) && client.player.hasLineOfSight(player));
        if (!occupants.isEmpty()) {
            int[] ids = occupants.stream().mapToInt(Player::getId).toArray();
            attempt = new Attempt(area, samples, ids, now, now + area.flightTicks() + 24);
        }
    }

    private static boolean ready(Minecraft client) {
        return enabled && !SaveMode.isPaused() && client.player != null && client.level != null;
    }

    private static void track(ClientLevel level) {
        if (trackedLevel != level) {
            reset();
            trackedLevel = level;
        }
    }

    private static Preview preview(Minecraft client, Trap trap) {
        if (trap.projectile()) {
            Flight flight = trace(client);
            if (flight == null) return null;
            Vec3 end = flight.points().getLast();
            if (!flight.impact()) return new Preview(end, 0, null, null, flight.points(), flight.ticks());
            var shape = area(client.level, trap, BlockPos.containing(end.add(0, .035, 0)), flight.points(), flight.ticks());
            return shape != null ? shape : new Preview(end, 0, null, null, flight.points(), flight.ticks());
        }
        if (trap.aroundUser()) {
            return area(client.level, trap, client.player.blockPosition(), List.of(), 0);
        }
        if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && loaded(client.level, hit.getBlockPos())) {
            BlockPos block = hit.getBlockPos().relative(hit.getDirection());
            Preview area = area(client.level, trap, block, List.of(), 0);
            if (area == null) return null;
            if (area.radius() > 0 || area.footprint() != null) return area;
            return new Preview(area.center(), 0, null, new AABB(hit.getBlockPos()).inflate(.008), List.of(), 0);
        }
        if (trap.width() > 0 || trap.radius() > 0) {
            return area(client.level, trap, client.player.blockPosition(), List.of(), 0);
        }
        return null;
    }

    private static Preview area(ClientLevel level, Trap trap, BlockPos origin, List<Vec3> flight, int ticks) {
        if (!loaded(level, origin)) return null;
        Vec3 center = Vec3.atBottomCenterOf(origin).add(0, .038, 0);
        AABB footprint = null;
        if (trap.width() > 0 && trap.depth() > 0) {
            int x = origin.getX() - trap.width() / 2;
            int z = origin.getZ() - trap.depth() / 2;
            footprint = new AABB(x, origin.getY(), z, x + trap.width(), origin.getY() + trap.height(),
                    z + trap.depth());
        }
        return new Preview(center, trap.radius(), footprint, null, flight, ticks);
    }

    private static Flight trace(Minecraft client) {
        var player = client.player;
        Vec3 at = new Vec3(player.getX(), player.getEyeY() - .1, player.getZ());
        Vec3 inherited = player.getDeltaMovement();
        Vec3 velocity = player.getViewVector(1).scale(1.5)
                .add(inherited.x, player.onGround() ? 0 : inherited.y, inherited.z);
        List<Vec3> points = new ArrayList<>(MAX_PROJECTILE_TICKS + 1);
        points.add(at);
        for (int tick = 1; tick <= MAX_PROJECTILE_TICKS; tick++) {
            BlockPos block = BlockPos.containing(at);
            boolean water = client.level.getFluidState(block).is(FluidTags.WATER);
            velocity = velocity.add(0, -.03, 0).scale(water ? .8 : .99);
            Vec3 next = at.add(velocity);
            if (!loaded(client.level, BlockPos.containing(next))) break;
            HitResult hit = client.level.clip(new ClipContext(at, next, ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, player));
            Vec3 end = hit.getType() == HitResult.Type.BLOCK ? hit.getLocation() : next;
            var entityHit = ProjectileUtil.getEntityHitResult(client.level, player, at, end,
                    new AABB(at, end).inflate(.3), entity -> entity.canBeHitByProjectile() && !entity.isSpectator(), .3F);
            if (entityHit != null) hit = entityHit;
            if (hit.getType() != HitResult.Type.MISS) {
                points.add(hit.getLocation());
                return new Flight(points, tick, true);
            }
            points.add(next);
            at = next;
        }
        return points.size() > 1 ? new Flight(points, points.size() - 1, false) : null;
    }

    private static boolean loaded(ClientLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static List<Wall> sampleCage(ClientLevel level, AABB area) {
        int x0 = (int) area.minX, x1 = (int) area.maxX - 1;
        int z0 = (int) area.minZ, z1 = (int) area.maxZ - 1;
        int y = (int) area.minY;
        if (!loaded(level, new BlockPos(x0, y, z0)) || !loaded(level, new BlockPos(x0, y, z1))
                || !loaded(level, new BlockPos(x1, y, z0)) || !loaded(level, new BlockPos(x1, y, z1))) return null;
        List<Wall> walls = new ArrayList<>();
        for (int height = 0; height < 2; height++) {
            for (int x = x0 + 1; x < x1; x++) {
                sampleWall(walls, level, x, y + height, z0, 1);
                sampleWall(walls, level, x, y + height, z1, 2);
            }
            for (int z = z0 + 1; z < z1; z++) {
                sampleWall(walls, level, x0, y + height, z, 4);
                sampleWall(walls, level, x1, y + height, z, 8);
            }
        }
        return walls;
    }

    private static void sampleWall(List<Wall> walls, ClientLevel level, int x, int y, int z, int side) {
        var pos = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(pos);
        walls.add(new Wall(pos, side, !state.getCollisionShape(level, pos).isEmpty()));
    }

    private static void render(Minecraft client) {
        if (!ready(client) || client.options.hideGui || client.level != trackedLevel
                || !client.gameRenderer.getMainCamera().isInitialized()) return;
        if (preview == null && capture == null) return;
        try (var ignored = client.levelRenderer.collectPerFrameGizmos()) {
            if (preview != null && (capture == null || !capture.center().equals(preview.center()))) {
                draw(preview, PREVIEW_COLOR, PREVIEW_STYLE);
            }
            if (capture != null) draw(capture, CAPTURE_COLOR, CAPTURE_STYLE);
        }
    }

    private static void draw(Preview shape, int color, GizmoStyle style) {
        Vec3 previous = null;
        for (Vec3 point : shape.flight()) {
            if (previous != null) Gizmos.line(previous, point, color, 1.7F);
            previous = point;
        }
        if (shape.target() != null) Gizmos.cuboid(shape.target(), style);
        if (shape.footprint() != null) {
            AABB a = shape.footprint();
            double y = a.minY + .038;
            if (a.getYsize() > 0) {
                Gizmos.cuboid(new AABB(a.minX, y, a.minZ, a.maxX, a.maxY + .038, a.maxZ), style);
            } else {
                Vec3 northWest = new Vec3(a.minX, y, a.minZ);
                Vec3 northEast = new Vec3(a.maxX, y, a.minZ);
                Vec3 southEast = new Vec3(a.maxX, y, a.maxZ);
                Vec3 southWest = new Vec3(a.minX, y, a.maxZ);
                Gizmos.line(northWest, northEast, color, 2F);
                Gizmos.line(northEast, southEast, color, 2F);
                Gizmos.line(southEast, southWest, color, 2F);
                Gizmos.line(southWest, northWest, color, 2F);
            }
        }
        if (shape.radius() > 0) {
            Vec3 last = shape.center().add(CIRCLE[SEGMENTS - 1].scale(shape.radius()));
            for (Vec3 unit : CIRCLE) {
                Vec3 next = shape.center().add(unit.scale(shape.radius()));
                Gizmos.line(last, next, color, 2F);
                last = next;
            }
        }
    }

    private record Wall(BlockPos pos, int side, boolean existed) {}
    private record Flight(List<Vec3> points, int ticks, boolean impact) {}
    private record Preview(Vec3 center, double radius, AABB footprint, AABB target, List<Vec3> flight, int flightTicks) {}

    private record Attempt(Preview area, List<Wall> walls, int[] players, long started, long until) {
        Preview detect(Minecraft client) {
            int sides = 0;
            AABB a = area.footprint();
            double wallTop = a.minY;
            for (Wall wall : walls) {
                var pos = wall.pos();
                if (!loaded(client.level, pos)) return null;
                var shape = client.level.getBlockState(pos).getCollisionShape(client.level, pos);
                if (shape.isEmpty()) return null;
                var collision = shape.bounds();
                // A column must reach across its wall cell and leave no walkable hole.
                double span = wall.side() <= 2 ? collision.getXsize() : collision.getZsize();
                if (span < .9 || collision.minY > .1 || collision.maxY < .9) return null;
                if (!wall.existed()) sides |= wall.side();
                wallTop = Math.max(wallTop, pos.getY() + collision.maxY);
            }
            if (sides != 15) return null;
            var inside = new AABB(a.minX + 1, a.minY - .1, a.minZ + 1, a.maxX - 1,
                    a.minY + Math.max(2, a.getYsize()), a.maxZ - 1);
            for (int id : players) {
                if (client.level.getEntity(id) instanceof Player player
                        && player.isAlive() && !player.isSpectator() && !player.isInvisibleTo(client.player)
                        && inside.contains(player.position())) {
                    var cage = new AABB(a.minX, a.minY, a.minZ, a.maxX, Math.max(a.maxY, wallTop), a.maxZ);
                    return new Preview(area.center(), area.radius(), cage, null, List.of(), 0);
                }
            }
            return null;
        }
    }

    private record Trap(boolean aroundUser, boolean projectile, double radius, int width, int depth, int height) {
        static Trap recognize(ItemStack stack) {
            FTItemInfo item = FTItemRecognizer.inspect(stack);
            if (item.kind() != FTItemRegistry.Kind.TRAP || item.availability().startsWith("Disabled")) return null;
            String name = FTItemRegistry.normalize(item.name());
            if (name.contains("скин для трап") || name.contains("скін для паст") || name.contains("trap skin")) return null;
            boolean around = false;
            int width = 0, depth = 0, height = 0;
            for (var property : item.properties()) {
                String source = property.source();
                if (source.equals(FTItemRecognizer.CAGE_ANCHOR_SOURCE)) around = true;
                if (!source.equals(FTItemRecognizer.AXES_SOURCE) && !source.equals(FTItemRecognizer.FOOTPRINT_SOURCE)
                        && !source.startsWith("Local registry: ")) continue;
                switch (property.label().toLowerCase(Locale.ROOT)) {
                    case "width" -> width = merge(width, dimension(property.value()));
                    case "depth" -> depth = merge(depth, dimension(property.value()));
                    case "height" -> height = merge(height, dimension(property.value()));
                    case "anchor" -> around |= property.value().equalsIgnoreCase("user");
                }
            }
            if (width < 1 || depth < 1 || height < 0) width = depth = height = 0;
            double radius = item.radius() > 0 && item.radius() <= MAX_AREA ? item.radius() : 0;
            return new Trap(around, !around && stack.is(Items.SNOWBALL), radius, width, depth, height);
        }

        private static int dimension(String value) {
            try {
                double number = Double.parseDouble(value);
                return number >= 1 && number <= MAX_AREA && number == Math.rint(number) ? (int) number : 0;
            } catch (NumberFormatException error) {
                return 0;
            }
        }

        private static int merge(int old, int next) {
            return old == 0 ? next : next == 0 || old == next ? old : -1;
        }
    }

    private static final class HeldTrap {
        private ItemStack cached = ItemStack.EMPTY;
        private long revision = -1;
        private Trap trap;

        Trap get(ItemStack stack) {
            long current = FTItemRegistry.revision();
            if (current != revision || !ItemStack.isSameItemSameComponents(cached, stack)) {
                cached = stack.copyWithCount(1);
                revision = current;
                trap = Trap.recognize(stack);
            }
            return trap;
        }

        void clear() {
            cached = ItemStack.EMPTY;
            revision = -1;
            trap = null;
        }
    }
}