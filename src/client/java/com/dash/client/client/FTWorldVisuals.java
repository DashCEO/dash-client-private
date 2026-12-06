package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.Minecraft;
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
        if (SaveMode.isPaused() || !FTSettings.enabled(FTSettings.Feature.WORLD_VISUALS)
                || client.player == null || client.level == null
                || !(client.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                || client.level.getChunkSource().getChunkNow(hit.getBlockPos().getX() >> 4, hit.getBlockPos().getZ() >> 4) == null
                || client.player.position().distanceToSqr(hit.getLocation()) > FTSettings.visualRange() * FTSettings.visualRange()) {
            clear(); return;
        }
        FTItemInfo item = chooseItem();
        if (item == null || !item.recognized() || explicitlyDisabled(item)) { clear(); return; }
        int color = ((int) Math.round(255 * FTSettings.opacity()) << 24) | (FTSettings.color(item.kind()) & 0xFFFFFF);
        BlockState blockState = client.level.getBlockState(hit.getBlockPos());
        if (preview != null && preview.item().equals(item) && preview.target().equals(hit.getBlockPos())
                && preview.face() == hit.getDirection() && preview.color() == color
                && preview.blockState() == blockState && preview.visualRange() == FTSettings.visualRange()) return;
        var shape = blockState.getShape(client.level, hit.getBlockPos());
        AABB targetBounds = shape.isEmpty() ? null : shape.bounds().move(hit.getBlockPos()).inflate(.004);
        BlockPos placement = hit.getBlockPos().relative(hit.getDirection());
        Vec3 origin = new Vec3(placement.getX() + .5, placement.getY() + .025, placement.getZ() + .5);
        Vec3[] ring = null;
        double radius = item.radius();
        if (Double.isFinite(radius) && radius > 0 && radius <= FTSettings.visualRange()) {
            ring = new Vec3[SEGMENTS];
            for (int i = 0; i < SEGMENTS; i++) ring[i] = origin.add(COS[i] * radius, 0, SIN[i] * radius);
        }
        AABB bounds = null;
        double width = dimension(item, "width");
        double height = dimension(item, "height");
        double depth = dimension(item, "depth");
        if (Double.isFinite(width) && Double.isFinite(height) && Double.isFinite(depth)
                && Math.max(width, Math.max(height, depth)) <= FTSettings.visualRange() * 2) {
            bounds = new AABB(origin.x - width / 2, placement.getY(), origin.z - depth / 2,
                    origin.x + width / 2, placement.getY() + height, origin.z + depth / 2);
        }
        preview = new Preview(item, hit.getBlockPos().immutable(), hit.getDirection(), color,
                blockState, FTSettings.visualRange(), targetBounds, bounds, ring, GizmoStyle.stroke(color, 1.5F));
    }

    static void render(WorldRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        Preview active = preview;
        if (SaveMode.isPaused() || !FTSettings.enabled(FTSettings.Feature.WORLD_VISUALS) || active == null
                || client.level == null || client.player == null || client.options.hideGui
                || !client.gameRenderer.getMainCamera().isInitialized()
                || client.level.getChunkSource().getChunkNow(active.target().getX() >> 4, active.target().getZ() >> 4) == null) return;
        // Gizmos are collected by Minecraft's render lifecycle; no GL state or terrain is changed.
        try (var ignored = client.levelRenderer.collectPerFrameGizmos()) {
            if (active.targetBounds() != null) depth(Gizmos.cuboid(active.targetBounds(), active.style()));
            if (active.bounds() != null) depth(Gizmos.cuboid(active.bounds(), active.style()));
            if (active.ring() != null) {
                for (int i = 0; i < SEGMENTS; i++) depth(Gizmos.line(active.ring()[i], active.ring()[(i + 1) % SEGMENTS], active.color(), 1.5F));
            }
        }
    }

    private static void depth(GizmoProperties gizmo) {
        if (FTSettings.throughWalls()) gizmo.setAlwaysOnTop();
    }

    static boolean hasGeometry() { return preview != null && (preview.bounds() != null || preview.ring() != null); }
    static void clear() { preview = null; }

    static List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add(text("Показано лише попередній перегляд біля прицілу", "Показан только предпросмотр у прицела", "Only a crosshair-anchored preview is shown"));
        lines.add(text("Серверне розміщення / орієнтація: Unknown", "Серверное размещение / ориентация: Unknown", "Server placement / orientation: Unknown"));
        Preview active = preview;
        if (active == null) {
            lines.add(text("Наведіться на завантажений блок з особливим предметом у руці", "Наведитесь на загруженный блок с особым предметом в руке", "Aim at a loaded block while holding a special item"));
            return List.copyOf(lines);
        }
        lines.add(active.item().name());
        lines.add(text("Радіус", "Радиус", "Radius") + ": " + (active.ring() == null ? "Unknown / outside limit" : active.item().radius() + " m"));
        lines.add(text("Розміри", "Размеры", "Dimensions") + ": " + (active.bounds() == null ? "Unknown" :
                active.bounds().getXsize() + " × " + active.bounds().getYsize() + " × " + active.bounds().getZsize()));
        lines.add(text("Прозорість перешкод: лише контури поверх блоків", "Прозрачность препятствий: только контуры поверх блоков", "Wall transparency: geometry outlines over blocks only"));
        return List.copyOf(lines);
    }

    private static FTItemInfo chooseItem() {
        FTItemInfo main = FTHelper.mainHand(), off = FTHelper.offHand();
        if (hasMeasurements(main)) return main;
        if (hasMeasurements(off)) return off;
        if (main.recognized()) return main;
        return off.recognized() ? off : null;
    }
    private static boolean hasMeasurements(FTItemInfo item) {
        return item.recognized() && (Double.isFinite(item.radius()) || Double.isFinite(dimension(item, "width")));
    }
    private static boolean explicitlyDisabled(FTItemInfo item) {
        String availability = item.availability().toLowerCase(Locale.ROOT);
        return availability.startsWith("disabled") || availability.startsWith("отключ") || availability.startsWith("вимкн");
    }
    private static double dimension(FTItemInfo item, String key) {
        for (var property : item.properties()) {
            if (!property.label().equalsIgnoreCase(key)) continue;
            if (!property.source().equals("Lore (explicit W×H×D axes)")
                    && !property.source().startsWith("Local registry: ")) continue;
            try {
                double value = Double.parseDouble(property.value().strip().replace(',', '.'));
                if (Double.isFinite(value) && value > 0) return value;
            } catch (NumberFormatException ignored) { }
        }
        return Double.NaN;
    }

    private record Preview(FTItemInfo item, BlockPos target, Direction face, int color, BlockState blockState,
                           double visualRange, AABB targetBounds, AABB bounds, Vec3[] ring, GizmoStyle style) {}
}
