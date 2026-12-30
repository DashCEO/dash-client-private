package com.dash.client.client;

import com.dash.client.DashClient;
import com.dash.client.client.mixin.WardenLevelAccessor;
import com.dash.client.client.mixin.WardenTabAccessor;
import com.dash.client.client.render.PackWorldOverlays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Delta WardenESP uses chests in a fixed Overworld region and timers at matching X/Z. */
final class WardenESP {
    private static final RenderModuleFile CONFIG = new RenderModuleFile("warden-esp");
    private static final Identifier CHEST = DashClient.id("textures/gui/warden_chest.png");
    private static final GizmoStyle OUTLINE = GizmoStyle.stroke(0xFFFF6464, 1F);
    private static final Pattern COUNTDOWN = Pattern.compile("(\\d{2}):(\\d{2})");
    private static final Pattern ANARCHY = Pattern.compile("Анархия-\\s*(\\d{1,9})(?!\\d)");
    private static final List<ChestTimer> timers = new ArrayList<>();
    private static List<BlockPos> chests = List.of();
    private static boolean enabled;
    private static ClientLevel level;
    private static int anarchy = -1;

    private WardenESP() {}

    static void register() {
        enabled = Boolean.parseBoolean(CONFIG.load().getProperty("enabled"));
        ClientTickEvents.END_CLIENT_TICK.register(WardenESP::tick);
        WorldRenderEvents.AFTER_ENTITIES.register(context -> drawChests(Minecraft.getInstance()));
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR, DashClient.id("warden_esp"),
                WardenESP::drawHudOverlay);
    }

    static boolean isEnabled() { return enabled; }
    static void toggle() {
        if (CONFIG.save(!enabled)) {
            enabled = !enabled;
            reset();
        }
    }
    static void disable() { enabled = false; reset(); }

    private static void reset() {
        timers.clear();
        chests = List.of();
        level = null;
        anarchy = -1;
    }

    private static boolean active(Minecraft client) {
        return enabled && !SaveMode.isPaused() && client.player != null && client.level != null
                && client.level.dimension() == Level.OVERWORLD;
    }

    static int anarchyNumber(String header) {
        Matcher matcher = ANARCHY.matcher(header);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    static long countdown(String name) {
        Matcher matcher = COUNTDOWN.matcher(name);
        if (!matcher.find()) return -1;
        return (Integer.parseInt(matcher.group(1)) * 60L + Integer.parseInt(matcher.group(2))) * 1000L;
    }

    // Both render passes use the same tick's loaded chest list and timer observations.
    private static void tick(Minecraft client) {
        if (!active(client)) {
            if (level != null) reset();
            return;
        }
        if (client.level != level) {
            reset();
            level = client.level;
        }
        var header = ((WardenTabAccessor) client.gui.getTabList()).dash$wardenHeader();
        anarchy = header == null ? -1 : anarchyNumber(header.getString());
        chests = scanChests();
        if (!chests.isEmpty()) {
            for (ArmorStand stand : level.getEntitiesOfClass(ArmorStand.class, client.player.getBoundingBox().inflate(256))) {
                long ms = countdown(stand.getName().getString());
                if (ms < 0) continue;
                BlockPos nearest = findNearestChest(chests, stand.blockPosition());
                if (nearest != null) {
                    ChestTimer existing = findTrackedInfo(nearest);
                    if (existing != null) existing.updateTimer(ms);
                    else timers.add(new ChestTimer(nearest, ms, anarchy));
                }
            }
        }
        timers.removeIf(info -> info.getRemainingTime() <= 0);
    }

    static boolean inRegion(BlockPos pos) {
        return pos.getY() >= -60 && pos.getY() <= -35 && pos.getX() >= -2070 && pos.getX() <= -1921
                && pos.getZ() >= -2076 && pos.getZ() <= -1929;
    }

    static List<BlockPos> scanChests() {
        List<BlockPos> result = new ArrayList<>();
        if (level == null) return result;
        for (var ticker : ((WardenLevelAccessor) level).dash$wardenTickers()) {
            BlockPos pos = ticker.getPos();
            if (ticker.isRemoved() || !inRegion(pos)) continue;
            var chunk = level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false);
            if (chunk == null) continue;
            var entity = chunk.getBlockEntity(pos);
            if (entity != null && (entity.getType() == BlockEntityType.CHEST || entity.getType() == BlockEntityType.TRAPPED_CHEST)) {
                result.add(pos.immutable());
            }
        }
        return result;
    }

    static BlockPos findNearestChest(List<BlockPos> candidates, BlockPos standPos) {
        for (BlockPos coord : candidates) {
            if (standPos.getX() == coord.getX() && standPos.getZ() == coord.getZ()) return coord;
        }
        return null;
    }

    private static ChestTimer findTrackedInfo(BlockPos pos) {
        for (ChestTimer info : timers) {
            if (info.chest.equals(pos) && info.anarchy == anarchy) return info;
        }
        return null;
    }

    static long getRemainingTime(BlockPos pos) {
        Minecraft client = Minecraft.getInstance();
        if (!active(client) || level != client.level) return -1;
        for (ArmorStand stand : level.getEntitiesOfClass(ArmorStand.class, client.player.getBoundingBox().inflate(256))) {
            if (stand.getBlockX() == pos.getX() && stand.getBlockZ() == pos.getZ()) {
                long ms = countdown(stand.getName().getString());
                if (ms >= 0) return ms;
            }
        }
        ChestTimer info = findTrackedInfo(pos);
        return info == null ? -1 : info.getRemainingTime();
    }

    private static void drawChests(Minecraft client) {
        if (!active(client) || level != client.level || client.options.hideGui || chests.isEmpty()) return;
        try (var ignored = PackWorldOverlays.collectOnTop(client)) {
            for (BlockPos pos : chests) {
                if (findTrackedInfo(pos) == null) Gizmos.cuboid(new AABB(pos), OUTLINE).setAlwaysOnTop();
            }
        }
    }

    private static void drawHudOverlay(GuiGraphics graphics, DeltaTracker ticks) {
        Minecraft client = Minecraft.getInstance();
        if (!active(client) || level != client.level || client.options.hideGui || timers.isEmpty()) return;
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        var font = DashTypography.font(client.font);
        for (BlockPos coord : chests) {
            ChestTimer info = findTrackedInfo(coord);
            if (info == null) continue;
            Vec3 screen = DashWaypoints.projectAnchor(client, camera,
                    new Vec3(coord.getX() + .5, coord.getY() + 1, coord.getZ() + .5));
            if (screen == null) continue;
            String label = info.label();
            int width = Math.round(16.5F + font.width(label) * 6.5F / 9);
            int x = (int) Math.round((screen.x + 1) * graphics.guiWidth() * .5 - width * .5);
            int y = (int) Math.round((1 - screen.y) * graphics.guiHeight() * .5) - 6;
            DashShape.fill(graphics, x, y, x + width, y + 12, 4, 0xB30B0B0D);
            graphics.blit(CHEST, x + 3, y + 2, x + 10, y + 9, 0, 1, 0, 1);
            graphics.pose().pushMatrix();
            try {
                graphics.pose().translate(x + 13F, y + 2.5F).scale(6.5F / 9);
                graphics.drawString(font, label, 0, 0, -1, false);
            } finally {
                graphics.pose().popMatrix();
            }
        }
    }

    /** CounterUtil's elapsed timer, using a monotonic clock so wall clock changes cannot reset it. */
    static final class ChestTimer {
        final BlockPos chest;
        final int anarchy;
        private long started;
        private long duration;
        private int labelSecond = -1;
        private String text;

        ChestTimer(BlockPos pos, long ms, int server) {
            chest = pos;
            duration = ms;
            anarchy = server;
            started = System.nanoTime();
        }

        void updateTimer(long current) {
            if (Math.abs(current / 1000 - getRemainingTime() / 1000) > 5) {
                duration = current;
                started = System.nanoTime();
            }
        }

        long getRemainingTime() {
            return Math.max(0, duration - (System.nanoTime() - started) / 1_000_000L);
        }

        String label() {
            int seconds = (int) (getRemainingTime() / 1000);
            if (labelSecond != seconds) {
                labelSecond = seconds;
                text = String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
            }
            return text;
        }
    }
}
