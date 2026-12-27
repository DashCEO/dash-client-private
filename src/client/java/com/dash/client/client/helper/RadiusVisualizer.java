package com.dash.client.client.helper;

import com.dash.client.client.render.PackWorldOverlays;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** World-space diagnostic previews. Geometry comes from explicit item evidence or verified settings. */
public final class RadiusVisualizer {
    private record Zone(Vec3 center, double radius, double height, AABB box) {}
    private record Wall(BlockPos position, int side, boolean existed) {}
    private record Attempt(Zone area, List<Wall> walls, int[] players, long expiresAt) {}
    private List<Zone> zones = List.of();
    private Attempt attempt;
    private Zone capture;
    private long captureUntil;
    private GizmoStyle style;
    private GizmoStyle captureStyle;
    private int color;
    private double opacity = -1;
    private double thickness = -1;

    public void update(Minecraft client, ItemData main, ItemData off, long tick) {
        var config = HelperConfig.get();
        if (!config.radius() || client.level == null || client.player == null) { clear(); return; }
        List<Zone> next = new ArrayList<>(2);
        add(client, main, config, next);
        if (!main.equals(off)) add(client, off, config, next);
        zones = List.copyOf(next);
        updateCapture(client, tick);
        if (color != config.color() || opacity != config.opacity() || thickness != config.thickness() || style == null) {
            color = config.color();
            opacity = config.opacity();
            thickness = config.thickness();
            int fill = ((int) Math.round(opacity * 255) << 24) | (color & 0xffffff);
            style = GizmoStyle.strokeAndFill(color, (float) thickness, fill);
            captureStyle = GizmoStyle.strokeAndFill(0xff43eca1, (float) thickness,
                    ((int) Math.round(opacity * 255) << 24) | 0x43eca1);
        }
    }

    /** A manual use only records a baseline. Green requires later, observable new enclosing walls. */
    public void observeUse(Minecraft client, ItemData item, long tick) {
        if (!HelperConfig.get().radius() || !HelperConfig.get().showTrap() || item.kind() != ItemRegistry.Kind.TRAP) return;
        List<Zone> candidates = new ArrayList<>(1);
        add(client, item, HelperConfig.get(), candidates);
        if (candidates.isEmpty()) return;
        Zone zone = candidates.getFirst();
        AABB area = zone.box();
        if (area == null || area.getXsize() < 3 || area.getZsize() < 3
                || area.getXsize() > 16 || area.getZsize() > 16) return;
        // Block cages have integral cell boundaries. Do not reinterpret arbitrary diagnostic geometry as a cage.
        int x0 = (int) Math.floor(area.minX), x1 = (int) Math.ceil(area.maxX) - 1;
        int z0 = (int) Math.floor(area.minZ), z1 = (int) Math.ceil(area.maxZ) - 1;
        int y = (int) Math.floor(area.minY);
        var occupants = client.level.getEntitiesOfClass(Player.class, area.inflate(2, 2, 2), player ->
                player != client.player && player.isAlive() && !player.isSpectator()
                        && !player.isInvisibleTo(client.player) && client.player.hasLineOfSight(player));
        if (occupants.isEmpty()) return;
        List<Wall> walls = new ArrayList<>();
        for (int dy = 0; dy < 2; dy++) {
            for (int x = x0 + 1; x < x1; x++) {
                if (!sample(walls, client.level, new BlockPos(x, y + dy, z0), 1)
                        || !sample(walls, client.level, new BlockPos(x, y + dy, z1), 2)) return;
            }
            for (int z = z0 + 1; z < z1; z++) {
                if (!sample(walls, client.level, new BlockPos(x0, y + dy, z), 4)
                        || !sample(walls, client.level, new BlockPos(x1, y + dy, z), 8)) return;
            }
        }
        if (!walls.isEmpty()) attempt = new Attempt(zone, List.copyOf(walls), occupants.stream().mapToInt(Player::getId).toArray(), tick + 100);
    }

    private static boolean sample(List<Wall> walls, ClientLevel level, BlockPos pos, int side) {
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return false;
        walls.add(new Wall(pos, side, !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()));
        return true;
    }

    private void updateCapture(Minecraft client, long tick) {
        if (capture != null && tick >= captureUntil) capture = null;
        if (attempt == null) return;
        if (tick >= attempt.expiresAt()) { attempt = null; return; }
        int sides = 0;
        AABB area = attempt.area().box();
        double top = area.minY;
        for (Wall wall : attempt.walls()) {
            BlockPos pos = wall.position();
            if (client.level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return;
            var collisionShape = client.level.getBlockState(pos).getCollisionShape(client.level, pos);
            if (collisionShape.isEmpty()) return;
            AABB bounds = collisionShape.bounds();
            double span = wall.side() <= 2 ? bounds.getXsize() : bounds.getZsize();
            if (span < .9 || bounds.minY > .1 || bounds.maxY < .9) return;
            if (!wall.existed()) sides |= wall.side();
            top = Math.max(top, pos.getY() + bounds.maxY);
        }
        if (sides != 15) return;
        AABB inside = new AABB(area.minX + 1, area.minY - .1, area.minZ + 1,
                area.maxX - 1, Math.max(area.maxY, area.minY + 2), area.maxZ - 1);
        for (int id : attempt.players()) {
            if (client.level.getEntity(id) instanceof Player player && player.isAlive() && !player.isSpectator()
                    && !player.isInvisibleTo(client.player) && inside.contains(player.position())) {
                AABB cage = new AABB(area.minX, area.minY, area.minZ, area.maxX, Math.max(area.maxY, top), area.maxZ);
                capture = new Zone(attempt.area().center(), 0, cage.getYsize(), cage);
                captureUntil = tick + 50;
                attempt = null;
                return;
            }
        }
    }

    private static void add(Minecraft client, ItemData item, HelperConfig.Values config, List<Zone> result) {
        if (!item.recognized() || item.availability().startsWith("Disabled")) return;
        boolean trap = item.kind() == ItemRegistry.Kind.TRAP;
        boolean slab = item.kind() == ItemRegistry.Kind.SLAB;
        if (trap && !config.showTrap() || slab && !config.showSlab()) return;
        HelperConfig.Mechanic settings = trap ? config.trap() : slab ? config.slab() : null;
        double radius = item.radius();
        double height = 0, width = 0, depth = 0;
        HelperConfig.Anchor anchor = HelperConfig.Anchor.UNKNOWN;
        HelperConfig.Shape shape = HelperConfig.Shape.CIRCLE;
        for (var property : item.properties()) {
            boolean documentedAnchor = property.source().equals(ItemDetector.CAGE_ANCHOR_SOURCE)
                    || property.source().startsWith("Local registry: ");
            if (documentedAnchor && property.label().equalsIgnoreCase("Anchor")) {
                HelperConfig.Anchor next = property.value().equalsIgnoreCase("User") ? HelperConfig.Anchor.PLAYER
                        : property.value().equalsIgnoreCase("Target block") ? HelperConfig.Anchor.TARGET_BLOCK : HelperConfig.Anchor.UNKNOWN;
                if (next != HelperConfig.Anchor.UNKNOWN) {
                    anchor = anchor == HelperConfig.Anchor.UNKNOWN ? next : anchor == next ? anchor : null;
                }
            }
            boolean geometric = property.source().equals(ItemDetector.AXES_SOURCE)
                    || property.source().equals(ItemDetector.FOOTPRINT_SOURCE)
                    || property.source().startsWith("Local registry: ");
            if (!geometric) continue;
            switch (property.label().toLowerCase(java.util.Locale.ROOT)) {
                case "width" -> width = merge(width, dimension(property.value()));
                case "depth" -> depth = merge(depth, dimension(property.value()));
                case "height" -> height = merge(height, dimension(property.value()));
            }
        }
        if (width > 0 && depth > 0) shape = HelperConfig.Shape.BOX;
        if (settings != null && settings.geometryKnown()) {
            radius = settings.radius(); width = settings.width(); depth = settings.depth();
            height = settings.height(); anchor = settings.anchor(); shape = settings.shape();
        }
        if (anchor == null || anchor == HelperConfig.Anchor.UNKNOWN || height < 0 || height > 32 || width > 64 || depth > 64
                || shape == HelperConfig.Shape.CIRCLE && (!Double.isFinite(radius) || radius <= 0 || radius > 64)
                || shape == HelperConfig.Shape.BOX && (width <= 0 || depth <= 0)) return;
        Vec3 origin;
        if (anchor == HelperConfig.Anchor.PLAYER) {
            origin = Vec3.atBottomCenterOf(client.player.blockPosition()).add(0, .025, 0);
        } else if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && client.level.hasChunkAt(hit.getBlockPos())) {
            origin = Vec3.atBottomCenterOf(hit.getBlockPos().relative(hit.getDirection())).add(0, .025, 0);
        } else return;
        if (origin.distanceToSqr(client.player.position()) > config.renderDistance() * config.renderDistance()) return;
        double minX = width == Math.rint(width) ? Math.floor(origin.x) - Math.floor(width / 2) : origin.x - width / 2;
        double minZ = depth == Math.rint(depth) ? Math.floor(origin.z) - Math.floor(depth / 2) : origin.z - depth / 2;
        AABB box = shape == HelperConfig.Shape.BOX
                ? new AABB(minX, origin.y, minZ, minX + width, origin.y + Math.max(.012, height), minZ + depth) : null;
        result.add(new Zone(origin, radius, height, box));
    }

    private static double dimension(String value) {
        try {
            double number = Double.parseDouble(value);
            return Double.isFinite(number) && number > 0 && number <= 64 ? number : 0;
        } catch (NumberFormatException ignored) { return 0; }
    }

    private static double merge(double previous, double next) {
        if (previous == 0) return next;
        return next == 0 || previous == next ? previous : -1;
    }

    public void render(Minecraft client) {
        if (zones.isEmpty() && capture == null || client.level == null || client.options.hideGui
                || !client.gameRenderer.getMainCamera().isInitialized() || style == null) return;
        try (var ignored = PackWorldOverlays.collect(client)) {
            if (capture != null && captureStyle != null) Gizmos.cuboid(capture.box(), captureStyle);
            for (Zone zone : zones) {
                if (capture != null && capture.center().equals(zone.center())) continue;
                if (zone.box() != null) {
                    Gizmos.cuboid(zone.box(), style);
                } else {
                    Gizmos.circle(zone.center(), (float) zone.radius(), style);
                    if (zone.height() > 0) {
                        Gizmos.circle(zone.center().add(0, zone.height(), 0), (float) zone.radius(), style);
                        for (int side = 0; side < 4; side++) {
                            double x = side == 0 ? zone.radius() : side == 2 ? -zone.radius() : 0;
                            double z = side == 1 ? zone.radius() : side == 3 ? -zone.radius() : 0;
                            Vec3 base = zone.center().add(x, 0, z);
                            Gizmos.line(base, base.add(0, zone.height(), 0), color, (float) thickness);
                        }
                    }
                }
            }
        }
    }

    public void clear() { zones = List.of(); attempt = null; capture = null; captureUntil = 0; }
    public boolean visible() { return !zones.isEmpty() || capture != null; }
    public boolean captured() { return capture != null; }
}
