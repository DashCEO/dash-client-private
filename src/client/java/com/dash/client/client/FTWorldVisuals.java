package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoProperties;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** A measured placement preview, not a claim about a server's hidden placement rules. */
final class FTWorldVisuals {
    private static final int SEGMENTS = 48;
    private static final double[] COS = new double[SEGMENTS];
    private static final double[] SIN = new double[SEGMENTS];
    private static Preview preview;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            double phase = Math.TAU * i / SEGMENTS;
            COS[i] = Math.cos(phase);
            SIN[i] = Math.sin(phase);
        }
    }

    private FTWorldVisuals() {}

    static void update(Minecraft client) {
        ClientLevel level = client.level;
        if (SaveMode.isPaused() || client.player == null || level == null) {
            clear();
            return;
        }
        FTItemInfo item = chooseItem();
        if (item == null) {
            clear();
            return;
        }
        double visualRange = FTSettings.visualRange();
        BlockHitResult hit = target(client, visualRange);
        // A trap with supplied measurements still has a useful preview while the crosshair misses.
        if (hit == null && !isTrap(item)) {
            clear();
            return;
        }
        BlockPos anchor = hit == null ? client.player.blockPosition() : hit.getBlockPos();
        if (!loaded(level, anchor)) {
            clear();
            return;
        }
        Direction face = hit == null ? null : hit.getDirection();
        int color = ((int) Math.round(255 * FTSettings.opacity()) << 24) | (FTSettings.color(item.kind()) & 0xFFFFFF);
        BlockState blockState = hit == null ? null : level.getBlockState(anchor);
        if (preview != null && preview.level() == level && preview.item() == item && preview.anchor().equals(anchor)
                && preview.face() == face && preview.color() == color
                && preview.blockState() == blockState && preview.visualRange() == visualRange) return;

        AABB targetBounds = null;
        if (blockState != null) {
            var shape = blockState.getShape(level, anchor);
            if (!shape.isEmpty()) targetBounds = shape.bounds().move(anchor).inflate(.004);
        }
        BlockPos placement = face == null ? anchor : anchor.relative(face);
        Vec3 origin = new Vec3(placement.getX() + .5, placement.getY() + .025, placement.getZ() + .5);
        Vec3[] ring = null;
        double radius = item.radius();
        if (Double.isFinite(radius) && radius > 0 && radius <= visualRange) {
            ring = new Vec3[SEGMENTS];
            for (int i = 0; i < SEGMENTS; i++) ring[i] = origin.add(COS[i] * radius, 0, SIN[i] * radius);
        }
        AABB bounds = null;
        Vec3[] footprint = null;
        Dimensions dimensions = dimensions(item);
        if (dimensions != null && dimensions.maxSize() <= visualRange * 2) {
            double halfWidth = dimensions.width() / 2;
            double halfDepth = dimensions.depth() / 2;
            if (dimensions.hasHeight()) {
                bounds = new AABB(origin.x - halfWidth, placement.getY(), origin.z - halfDepth,
                        origin.x + halfWidth, placement.getY() + dimensions.height(), origin.z + halfDepth);
            } else {
                footprint = new Vec3[]{origin.add(-halfWidth, 0, -halfDepth), origin.add(halfWidth, 0, -halfDepth),
                        origin.add(halfWidth, 0, halfDepth), origin.add(-halfWidth, 0, halfDepth)};
            }
        }
        preview = new Preview(level, item, anchor.immutable(), face, color,
                blockState, visualRange, targetBounds, bounds, footprint, ring, dimensions, GizmoStyle.stroke(color, 2.0F));
    }

    private static BlockHitResult target(Minecraft client, double visualRange) {
        if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && client.player.position().distanceToSqr(hit.getLocation()) <= visualRange * visualRange
                && loaded(client.level, hit.getBlockPos())) return hit;
        return null;
    }

    private static boolean loaded(ClientLevel level, BlockPos block) {
        return level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4) != null;
    }

    static void render(WorldRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        Preview active = preview;
        if (SaveMode.isPaused() || active == null || !visualizationEnabled(active.item())
                || client.level != active.level() || client.player == null || client.options.hideGui
                || !client.gameRenderer.getMainCamera().isInitialized()
                || !loaded(active.level(), active.anchor())
                || (active.targetBounds() == null && !active.hasGeometry())) return;
        // Gizmos are collected by Minecraft's render lifecycle; no GL state or terrain is changed.
        try (var ignored = client.levelRenderer.collectPerFrameGizmos()) {
            if (active.targetBounds() != null) depth(Gizmos.cuboid(active.targetBounds(), active.style()));
            if (active.bounds() != null) depth(Gizmos.cuboid(active.bounds(), active.style()));
            drawLoop(active.footprint(), active.color());
            drawLoop(active.ring(), active.color());
        }
    }

    private static void drawLoop(Vec3[] points, int color) {
        if (points == null) return;
        for (int i = 0; i < points.length; i++) depth(Gizmos.line(points[i], points[(i + 1) % points.length], color, 2.0F));
    }

    private static void depth(GizmoProperties gizmo) {
        if (FTSettings.throughWalls()) gizmo.setAlwaysOnTop();
    }

    static boolean hasGeometry() { return preview != null && preview.hasGeometry(); }
    static boolean hasBlockHighlight() { return preview != null && preview.targetBounds() != null; }
    static void clear() { preview = null; }

    static List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add(text("Серверне розміщення / орієнтація: Unknown", "Серверное размещение / ориентация: Unknown", "Server placement / orientation: Unknown"));
        Preview active = preview;
        if (active == null) {
            lines.add(text("Увімкніть візуалізацію та візьміть розпізнаний предмет", "Включите визуализацию и возьмите распознанный предмет", "Enable visualization and hold a recognized item"));
            return List.copyOf(lines);
        }
        lines.add(active.item().name());
        lines.add(active.face() == null
                ? text("Прев’ю навколо гравця", "Предпросмотр вокруг игрока", "Preview around the player")
                : text("Прев’ю біля блока під прицілом", "Предпросмотр у блока под прицелом", "Preview at the targeted block"));
        if (hasBlockHighlight()) lines.add(text("Контур блока показано", "Контур блока показан", "Block outline shown"));
        else if (!hasGeometry()) lines.add(text("Наведіться на блок, щоб показати його контур", "Наведитесь на блок, чтобы показать его контур", "Aim at a block to see its outline"));
        double radius = active.item().radius();
        String radiusLabel = Double.isFinite(radius) ? radius + text(" бл.", " бл.", " blocks") : "Unknown";
        if (Double.isFinite(radius) && active.ring() == null) radiusLabel += text(" · поза лімітом", " · вне предела", " · outside render limit");
        lines.add(text("Радіус", "Радиус", "Radius") + ": " + radiusLabel);
        Dimensions dimensions = active.dimensions();
        if (dimensions == null) {
            lines.add(text("Розміри", "Размеры", "Dimensions") + ": Unknown");
        } else if (!dimensions.hasHeight()) {
            lines.add(text("Горизонтальна область", "Горизонтальная область", "Footprint") + ": "
                    + dimensions.width() + " × " + dimensions.depth() + text(" · висота Unknown", " · высота Unknown", " · height Unknown"));
        } else {
            lines.add(text("Розміри", "Размеры", "Dimensions") + ": "
                    + dimensions.width() + " × " + dimensions.height() + " × " + dimensions.depth());
        }
        if (dimensions != null && active.bounds() == null && active.footprint() == null) {
            lines.add(text("Область поза лімітом рендерингу", "Область вне предела отрисовки", "Area outside render limit"));
        }
        lines.add(text("Прозорість перешкод: лише контури поверх блоків", "Прозрачность препятствий: только контуры поверх блоков", "Wall transparency: geometry outlines over blocks only"));
        return List.copyOf(lines);
    }

    private static FTItemInfo chooseItem() {
        FTItemInfo main = visibleItem(FTHelper.mainHand()), off = visibleItem(FTHelper.offHand());
        if (FTSettings.enabled(FTSettings.Feature.TRAPS) && (isTrap(main) || isTrap(off))) {
            if (!isTrap(main)) main = null;
            if (!isTrap(off)) off = null;
        }
        if (main == null) return off;
        if (off == null) return main;
        if (hasMeasurements(main)) return main;
        if (hasMeasurements(off)) return off;
        return main;
    }

    private static FTItemInfo visibleItem(FTItemInfo item) {
        return item.recognized() && visualizationEnabled(item) && !explicitlyDisabled(item) ? item : null;
    }

    private static boolean visualizationEnabled(FTItemInfo item) {
        return FTSettings.enabled(FTSettings.Feature.WORLD_VISUALS) ||
                FTSettings.enabled(FTSettings.Feature.TRAPS) && isTrap(item);
    }

    private static boolean isTrap(FTItemInfo item) {
        return item != null && (item.kind() == FTItemRegistry.Kind.TRAP || item.kind() == FTItemRegistry.Kind.SLAB);
    }
    private static boolean hasMeasurements(FTItemInfo item) {
        return Double.isFinite(item.radius()) || dimensions(item) != null;
    }
    private static boolean explicitlyDisabled(FTItemInfo item) {
        String availability = item.availability().toLowerCase(Locale.ROOT);
        return availability.startsWith("disabled") || availability.startsWith("отключ") || availability.startsWith("вимкн");
    }
    private static Dimensions dimensions(FTItemInfo item) {
        LinkedHashMap<String, DimensionGroup> groups = null;
        for (var property : item.properties()) {
            String source = property.source();
            if (!source.equals(FTItemRecognizer.AXES_SOURCE) && !source.equals(FTItemRecognizer.FOOTPRINT_SOURCE)
                    && !source.startsWith("Local registry: ")) continue;
            String label = property.label().toLowerCase(Locale.ROOT);
            if (!label.equals("width") && !label.equals("height") && !label.equals("depth")) continue;
            if (groups == null) groups = new LinkedHashMap<>();
            DimensionGroup group = groups.computeIfAbsent(source, ignored -> new DimensionGroup());
            group.add(label, property.value());
        }
        if (groups == null) return null;

        Dimensions result = null;
        for (var entry : groups.entrySet()) {
            DimensionGroup group = entry.getValue();
            if (group.conflict) return null;
            if (!Double.isFinite(group.width) || !Double.isFinite(group.depth)) continue;
            boolean explicitFootprint = entry.getKey().equals(FTItemRecognizer.FOOTPRINT_SOURCE);
            double height = explicitFootprint ? Double.NaN : group.height;
            if (entry.getKey().equals(FTItemRecognizer.AXES_SOURCE) && !Double.isFinite(height)) continue;
            Dimensions next = new Dimensions(group.width, height, group.depth);
            if (result != null && !result.agreesWith(next)) return null;
            if (result == null || next.hasHeight()) result = next;
        }
        return result;
    }

    private static final class DimensionGroup {
        private double width = Double.NaN;
        private double height = Double.NaN;
        private double depth = Double.NaN;
        private boolean conflict;

        private void add(String axis, String raw) {
            double value;
            try {
                value = Double.parseDouble(raw.strip().replace(',', '.'));
            } catch (NumberFormatException invalid) {
                conflict = true;
                return;
            }
            if (!Double.isFinite(value) || value <= 0) {
                conflict = true;
                return;
            }
            switch (axis) {
                case "width" -> width = checked(width, value);
                case "height" -> height = checked(height, value);
                case "depth" -> depth = checked(depth, value);
            }
        }

        private double checked(double previous, double value) {
            if (Double.isFinite(previous) && previous != value) conflict = true;
            return value;
        }
    }

    private record Dimensions(double width, double height, double depth) {
        boolean hasHeight() { return Double.isFinite(height); }
        double maxSize() { return Math.max(Math.max(width, depth), hasHeight() ? height : 0); }
        boolean agreesWith(Dimensions other) {
            return width == other.width && depth == other.depth
                    && (!hasHeight() || !other.hasHeight() || height == other.height);
        }
    }

    private record Preview(ClientLevel level, FTItemInfo item, BlockPos anchor, Direction face, int color, BlockState blockState,
                           double visualRange, AABB targetBounds, AABB bounds, Vec3[] footprint, Vec3[] ring,
                           Dimensions dimensions, GizmoStyle style) {
        boolean hasGeometry() { return bounds != null || footprint != null || ring != null; }
    }
}
