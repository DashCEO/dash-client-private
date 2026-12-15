package com.dash.client.client.core;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashShape;
import com.dash.client.client.NoSlow;
import com.dash.client.client.SaveMode;
import com.dash.client.client.Velocity;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Client thread only. No entity references, absolute positions or persistent logs in the trace. */
public final class RotationDebug {
    public record Sample(
            float yaw, float pitch, float previousYaw, float previousPitch,
            float cameraYaw, float cameraPitch, boolean detached, DashRotationController.Owner owner,
            int requests, int applied, long rotationNanos, long tickNanos,
            String physical, String bindings, float rawX, float rawZ, float inputX, float inputZ,
            double deltaX, double deltaZ, boolean horizontalCollision, boolean verticalCollision,
            boolean sprint, boolean jump, boolean sneak, boolean grounded,
            int corrections, String resetReason, String conflicts, boolean usingItem, String itemType,
            NoSlow.Settings settings, boolean permitted, float originalFactor, float factor,
            long tickIntervalNanos, long frameIntervalNanos, DashRotationController.RotationStyle style,
            boolean attackReady, boolean attacked, boolean velocityActive, boolean serverKnockback) {}

    private static final int LIMIT = 200;
    private static final int PANEL_WIDTH = 230;
    private static final int STOP_ROW = 4, CONFLICT_ROW = 10, ITEM_ROW = 11;
    private static final ArrayDeque<Sample> history = new ArrayDeque<>(LIMIT);
    private static boolean enabled;
    private static int playerId, worldId, requests, applied, corrections, stoppedTicks;
    private static long started, rotationNanos;
    private static long previousStart, lastFrame, tickInterval, frameInterval;
    private static DashRotationController.RotationStyle style;
    private static boolean attackReady, attacked;
    private static double startX, startZ;
    private static float startYaw, startPitch;
    private static String resetReason = "-", conflict = "-";
    private static String[] rows;
    private static boolean recentConflict;
    private static int rowWidth;

    private RotationDebug() {}

    public static boolean available() { return FabricLoader.getInstance().isDevelopmentEnvironment(); }

    public static boolean enabled() { return enabled; }

    public static boolean setEnabled(boolean value) {
        if (value && !available()) return false;
        if (enabled != value) {
            clear();
            enabled = value;
        }
        return true;
    }

    public static List<Sample> snapshot() { return List.copyOf(history); }

    public static void clear() {
        history.clear();
        rows = null;
        recentConflict = false;
        started = 0;
        previousStart = lastFrame = tickInterval = frameInterval = 0;
        playerId = worldId = stoppedTicks = 0;
        startX = startZ = 0;
        startYaw = startPitch = 0;
        resetReason = "-";
        clearTick();
    }

    private static void clearTick() {
        requests = applied = corrections = 0;
        style = null;
        attackReady = attacked = false;
        frameInterval = 0;
        rotationNanos = 0;
        conflict = "-";
    }

    public static void correction() { if (enabled) corrections++; }
    public static void style(DashRotationController.RotationStyle current, boolean ready) {
        if (!enabled) return;
        style = current;
        attackReady = ready;
    }
    public static void attack() { if (enabled) attacked = true; }
    public static void request() { if (enabled) requests++; }
    public static void applied() { if (enabled) applied++; }
    public static void timing(long elapsedNanos) { if (enabled && elapsedNanos > 0) rotationNanos += elapsedNanos; }
    public static void reset(String reason) { if (enabled && reason != null) resetReason = reason; }
    public static void conflict(String reason) { if (enabled && reason != null) conflict = reason; }

    private static boolean inWorld(Minecraft client) {
        return client != null && client.player != null && client.level != null && !SaveMode.isPaused()
                && client.player.level() == client.level;
    }

    public static void beginTick(Minecraft client) {
        if (!enabled) return;
        if (!inWorld(client)) {
            clear();
            return;
        }
        var player = client.player;
        int id = System.identityHashCode(player);
        int world = System.identityHashCode(client.level);
        if (started != 0 || playerId != id || worldId != world) clear();
        playerId = id;
        worldId = world;
        started = System.nanoTime();
        tickInterval = previousStart == 0 ? 0 : started - previousStart;
        previousStart = started;
        startX = player.getX();
        startZ = player.getZ();
        startYaw = player.getYRot();
        startPitch = player.getXRot();
    }

    public static void endTick(Minecraft client) {
        if (!enabled || started == 0) return;
        long tickNanos = System.nanoTime() - started;
        started = 0;
        if (!inWorld(client) || playerId != System.identityHashCode(client.player)
                || worldId != System.identityHashCode(client.level)) {
            clear();
            return;
        }
        var player = client.player;
        var input = player.input;
        var raw = input.getMoveVector();
        var camera = client.gameRenderer.getMainCamera();
        var previous = history.peekLast();
        String physical = directions(client, true);
        String bindings = directions(client, false);
        if (applied > 1) conflict("multiple rotations");
        else if (client.screen == null && client.isWindowActive() && physical.indexOf('?') < 0
                && !physical.equals(bindings) && conflict.equals("-")) conflict("keys / mapping");
        var sample = new Sample(player.getYRot(), player.getXRot(),
                previous == null ? startYaw : previous.yaw(), previous == null ? startPitch : previous.pitch(),
                camera.yRot(), camera.xRot(), camera.isDetached(), DashRotationController.owner(),
                requests, applied, rotationNanos, tickNanos, physical, bindings, raw.x, raw.y,
                player.xxa, player.zza, player.getX() - startX, player.getZ() - startZ,
                player.horizontalCollision, player.verticalCollision, player.isSprinting(),
                input.keyPresses.jump(), input.keyPresses.shift(), player.onGround(), corrections,
                resetReason, conflict, player.isUsingItem(), NoSlow.itemType(), NoSlow.settings(),
                NoSlow.allowed(client), NoSlow.lastOriginalMultiplier(), NoSlow.lastMultiplier(),
                tickInterval, frameInterval, style, attackReady, attacked,
                Velocity.isActive(), Velocity.isServerKnockback());
        if (history.size() == LIMIT) history.removeFirst();
        history.addLast(sample);
        clearTick();
        // Report a symptom only. Facing a wall is a legitimate reason for zero displacement.
        boolean moving = raw.lengthSquared() > 0 || (physical.indexOf('?') < 0 && !physical.equals("----"));
        stoppedTicks = moving && client.screen == null && client.isWindowActive() && !client.isPaused()
                && Math.hypot(sample.deltaX(), sample.deltaZ()) < 1.0e-5 ? stoppedTicks + 1 : 0;
        rows = describe(sample);
        rowWidth = 0;
    }

    private static String directions(Minecraft client, boolean physical) {
        var keys = client.options;
        return new String(new char[] {
                key(client, keys.keyUp, 'W', physical), key(client, keys.keyLeft, 'A', physical),
                key(client, keys.keyDown, 'S', physical), key(client, keys.keyRight, 'D', physical)
        });
    }

    private static char key(Minecraft client, KeyMapping mapping, char label, boolean physical) {
        if (!physical) return mapping.isDown() ? label : '-';
        if (!client.isWindowActive()) return '?';
        var key = KeyBindingHelper.getBoundKeyOf(mapping);
        if (key.getValue() < 0) return '?';
        if (key.getType() == InputConstants.Type.KEYSYM) {
            return InputConstants.isKeyDown(client.getWindow(), key.getValue()) ? label : '-';
        }
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(client.getWindow().handle(), key.getValue()) == GLFW.GLFW_PRESS ? label : '-';
        }
        return '?';
    }

    private static String[] describe(Sample s) {
        long peak = 0;
        long longestTickGap = 0, longestFrameGap = 0;
        int recentCorrections = 0;
        String lastConflict = "-";
        int age = -1;
        for (Sample tick : history) {
            peak = Math.max(peak, tick.tickNanos());
            longestTickGap = Math.max(longestTickGap, tick.tickIntervalNanos());
            longestFrameGap = Math.max(longestFrameGap, tick.frameIntervalNanos());
            recentCorrections += tick.corrections();
            if (!tick.conflicts().equals("-")) {
                lastConflict = tick.conflicts();
                age = 0;
            } else if (age >= 0) age++;
        }
        recentConflict = age >= 0;
        if (age > 0) lastConflict += " (-" + age + "t)";
        var options = s.settings();
        String slow = !options.enabled() ? "OFF" : s.permitted() ? "ON" : "vanilla";
        return new String[] {
                "Rotation  /  " + (s.owner() == null ? "Idle" : s.owner().name()) + "   " + s.requests()
                        + text(" запитів  ", " запросов  ", " requests  ") + s.applied() + " / tick",
                String.format(Locale.ROOT, "Yaw %.1f  Pitch %.1f   prev %.1f / %.1f",
                        s.yaw(), s.pitch(), s.previousYaw(), s.previousPitch()),
                String.format(Locale.ROOT, "Camera %.1f / %.1f   %s", s.cameraYaw(), s.cameraPitch(),
                        s.detached() ? "3P" : "1P"),
                String.format(Locale.ROOT, "Rot %.3f ms   Tick %.1f ms   max %.1f", s.rotationNanos() / 1e6,
                        s.tickNanos() / 1e6, peak / 1e6),
                "Keys " + s.physical() + "   Mapping " + s.bindings() + "   Stop " + stoppedTicks + "t",
                String.format(Locale.ROOT, "Input %.2f / %.2f   >   %.2f / %.2f", s.rawX(), s.rawZ(),
                        s.inputX(), s.inputZ()),
                String.format(Locale.ROOT, "dXZ %.3f / %.3f   Wall %d   Y %d", s.deltaX(), s.deltaZ(),
                        s.horizontalCollision() ? 1 : 0, s.verticalCollision() ? 1 : 0),
                "Sprint " + bit(s.sprint()) + "   Jump " + bit(s.jump()) + "   Sneak " + bit(s.sneak())
                        + "   Ground " + bit(s.grounded()),
                text("Корекції ", "Коррекции ", "Corrections ") + s.corrections() + "   /   "
                        + recentCorrections + " (" + history.size() + "t)",
                text("Скидання  ", "Сброс  ", "Reset  ") + s.resetReason(),
                text("Конфлікт  ", "Конфликт  ", "Conflict  ") + lastConflict,
                "No Slow " + slow + "   " + s.itemType() + "   Use " + bit(s.usingItem()),
                String.format(Locale.ROOT, "Eat %d  Drink %d  Other %d   x%.2f > %.2f", bit(options.eating()),
                        bit(options.drinking()), bit(options.usingItems()), s.originalFactor(), s.factor()),
                String.format(Locale.ROOT, "Max gap: tick %.1f / HUD %.1f ms", longestTickGap / 1e6,
                        longestFrameGap / 1e6),
                (s.style() == null ? "-" : s.style().display) + "   Ready " + bit(s.attackReady())
                        + "   Attack " + bit(s.attacked()) + "   Velocity "
                        + (!s.velocityActive() ? "off" : s.serverKnockback() ? "vanilla" : "on")
        };
    }

    private static int bit(boolean value) { return value ? 1 : 0; }

    public static void render(GuiGraphics graphics, Minecraft client) {
        if (!enabled) return;
        if (rows == null || !inWorld(client) || client.isPaused() || client.options.hideGui
                || client.screen != null || graphics.guiWidth() < 64 || graphics.guiHeight() < 64) {
            lastFrame = 0;
            return;
        }
        long now = System.nanoTime();
        if (lastFrame != 0) frameInterval = Math.max(frameInterval, now - lastFrame);
        lastFrame = now;
        var font = client.font;
        int line = font.lineHeight + 1;
        int width = Math.min(graphics.guiWidth() - 12, PANEL_WIDTH);
        int height = line * rows.length + 11;
        if (width != rowWidth) {
            if (rowWidth != 0) rows = describe(history.getLast());
            for (int i = 0; i < rows.length; i++) {
                rows[i] = font.plainSubstrByWidth(rows[i], width - 12);
            }
            rowWidth = width;
        }
        int x = 6;
        int y = Math.max(4, graphics.guiHeight() - height - 46);
        DashShape.frame(graphics, x, y, x + width, y + height, 5, 0x935975A5, 0xE0101420);
        for (int row = 0; row < rows.length; row++) {
            int color = row == 0 || row == ITEM_ROW ? 0xFF91CAFF : 0xFFE5EAF3;
            if ((row == CONFLICT_ROW && recentConflict) || (row == STOP_ROW && stoppedTicks >= 20)) {
                color = 0xFFFFB47C;
            }
            graphics.drawString(font, rows[row], x + 6, y + 6 + row * line, color, false);
        }
    }
}
