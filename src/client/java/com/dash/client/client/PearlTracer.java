package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.DashClient;
import com.dash.client.client.render.PackWorldOverlays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.BiPredicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

final class PearlTracer {
    private static final RenderModuleFile CONFIG = new RenderModuleFile("pearl-tracer");
    private static final String PREFIX = "pearlTracer.";
    private static final String[] SWITCHES = {"trajectory", "landing", "hitbox", "label", "ignoreOwn", "trackFriends"};
    private static final String[] COLORS = {"pathColor", "landingColor", "friendPathColor", "friendLandingColor"};
    private static ItemStack pearlIcon;
    private static final Map<Integer, PearlPath> paths = new HashMap<>();
    private static final Set<Integer> live = new HashSet<>();
    private static ClientLevel level;
    private static long time;
    private static boolean enabled;
    private static boolean[] switches = {true, true, true, true, true, true};
    private static int[] colors = {-1, -1, -10046721, -10046721};
    private static double scale = .3;

    private PearlTracer() {}

    static void register() {
        pearlIcon = new ItemStack(Items.ENDER_PEARL);
        Properties values = CONFIG.load();
        if (read(values, false)) enabled = Boolean.parseBoolean(values.getProperty("enabled"));
        ClientTickEvents.END_CLIENT_TICK.register(PearlTracer::tick);
        WorldRenderEvents.AFTER_ENTITIES.register(context -> render(Minecraft.getInstance()));
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR, DashClient.id("pearl_tracer"),
                PearlTracer::renderLabels);
    }

    static boolean isEnabled() { return enabled; }
    static void toggle() {
        if (CONFIG.save(!enabled, settings())) {
            enabled = !enabled;
            reset();
        }
    }
    static void disable() { enabled = false; reset(); }

    static void capture(Properties p) {
        for (int i = 0; i < switches.length; i++) p.setProperty(PREFIX + SWITCHES[i], Boolean.toString(switches[i]));
        for (int i = 0; i < colors.length; i++) p.setProperty(PREFIX + COLORS[i], Integer.toString(colors[i]));
        p.setProperty(PREFIX + "scale", Double.toString(scale));
    }

    private static Properties settings() {
        Properties p = new Properties();
        capture(p);
        return p;
    }

    static boolean apply(Properties profile) { return read(profile, true); }

    private static boolean read(Properties input, boolean save) {
        Properties p = settings();
        boolean found = false;
        for (String key : p.stringPropertyNames()) {
            if (input.containsKey(key)) {
                p.setProperty(key, input.getProperty(key));
                found = true;
            }
        }
        if (!found) return true;
        try {
            boolean[] flags = new boolean[switches.length];
            int[] argb = new int[colors.length];
            for (int i = 0; i < flags.length; i++) flags[i] = RenderModuleFile.flag(p, PREFIX + SWITCHES[i]);
            for (int i = 0; i < argb.length; i++) argb[i] = Integer.parseInt(p.getProperty(PREFIX + COLORS[i]));
            double nextScale = RenderModuleFile.number(p, PREFIX + "scale", .1, 1);
            if (save && !CONFIG.save(enabled, p)) return false;
            switches = flags;
            colors = argb;
            scale = nextScale;
            return true;
        } catch (IllegalArgumentException error) {
            DashClient.LOGGER.warn("Invalid PearlTracer settings", error);
            return false;
        }
    }

    private static boolean set(String key, Object value) {
        Properties p = new Properties();
        p.setProperty(PREFIX + key, value.toString());
        return apply(p);
    }

    private static void addColor(List<DashModuleSettings.Control> out, int index, String label) {
        String key = COLORS[index];
        out.add(new DashModuleSettings.Control(PREFIX + key, DashModuleSettings.Kind.COLOR, label, "",
                () -> colors[index] | 0xFF000000,
                value -> set(key, colors[index] & 0xFF000000 | ((Number) value).intValue() & 0xFFFFFF),
                List.of(), 0, 0, 0));
        // The original ColorSetting carries alpha. Dash's color picker edits only RGB.
        out.add(DashModuleSettings.slider(PREFIX + key + "Alpha",
                label + text(" · непрозорість", " · непрозрачность", " · opacity"), "",
                () -> colors[index] >>> 24, v -> set(key, v.intValue() << 24 | colors[index] & 0xFFFFFF),
                0, 255, 1));
    }

    static void controls(List<DashModuleSettings.Control> out) {
        String[] labels = {
                text("Траєкторія", "Траектория", "Trajectory"),
                text("Точка приземлення", "Точка приземления", "Landing point"),
                text("Хітбокс", "Хитбокс", "Hitbox"),
                text("Час приземлення", "Время приземления", "Landing label"),
                text("Ігнорувати власні перлини", "Игнорировать свои жемчуга", "Ignore own pearls"),
                text("Виділяти друзів", "Выделять друзей", "Track friends")
        };
        for (int i = 0; i < SWITCHES.length; i++) {
            int index = i;
            out.add(DashModuleSettings.toggle(PREFIX + SWITCHES[index], labels[i], "",
                    () -> switches[index], value -> set(SWITCHES[index], value)));
        }
        if (switches[3]) out.add(DashModuleSettings.slider(PREFIX + "scale",
                text("Масштаб плашки", "Масштаб плашки", "Label scale"), "",
                () -> scale, value -> set("scale", value), .1, 1, .1));
        if (switches[0]) addColor(out, 0, text("Колір шляху", "Цвет пути", "Path color"));
        if (switches[1]) addColor(out, 1, text("Колір приземлення", "Цвет приземления", "Landing color"));
        if (switches[5] && switches[0]) addColor(out, 2, text("Шлях друга", "Путь друга", "Friend path color"));
        if (switches[5] && switches[1]) addColor(out, 3, text("Приземлення друга", "Приземление друга", "Friend landing color"));
    }

    private static void reset() {
        paths.clear();
        live.clear();
        level = null;
        time = 0;
    }

    private static void tick(Minecraft client) {
        if (!enabled || SaveMode.isPaused() || client.level == null || client.player == null) {
            if (level != null) reset();
            return;
        }
        if (client.level != level) {
            reset();
            level = client.level;
        }
        live.clear();
        long now = System.nanoTime();
        for (var entity : level.entitiesForRendering()) {
            if (!(entity instanceof ThrownEnderpearl pearl)) continue;
            var owner = pearl.getOwner();
            if (switches[4] && owner == client.player) continue;
            int id = pearl.getId();
            live.add(id);
            PearlPath path = paths.computeIfAbsent(id, key -> new PearlPath());
            path.friend = owner != client.player && Friends.isFriendPlayer(owner);
            path.time = now;
            if (path.landing == null) predict(path, pearl.position(), pearl.getDeltaMovement(), PearlTracer::collides);
            if (!path.list.isEmpty()) path.progress = progress(path.progress, pearl.position(), path.list);
        }
        paths.keySet().retainAll(live);
        paths.values().removeIf(path -> now - path.time > 5_000_000_000L);
    }

    private static boolean collides(Vec3 motion, Vec3 start) {
        ClipContext ray = new ClipContext(start, start.add(motion), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty());
        return level.clip(ray).getType() == HitResult.Type.BLOCK;
    }

    static final class PearlPath {
        final List<Vec3> list = new ArrayList<>(100);
        Vec3 landing;
        int ticks;
        long time;
        boolean friend;
        float progress;
        float labelScale;
        int previousTenth = -1;
        String text;

        String timeLabel() {
            double seconds = Math.max(0, (ticks - progress * 2F) / 20.0);
            int tenth = (int) Math.round(seconds * 10);
            if (text == null || previousTenth != tenth || (seconds < 10) != text.contains(".")) {
                previousTenth = tenth;
                text = seconds < 10 ? String.format(Locale.ROOT, "%.1fc", seconds) : (int) seconds + "c";
            }
            return text;
        }
    }

    static void predict(PearlPath pearlPath, Vec3 origin, Vec3 motion, BiPredicate<Vec3, Vec3> collision) {
        pearlPath.list.clear();
        pearlPath.landing = null;
        pearlPath.ticks = 0;
        Vec3 vec3d = origin;
        Vec3 vec3d1 = motion;
        double drag = 0.99;
        double gravity = 0.03;
        int maxTicks = 200;
        int maxPoints = 100;
        int i = maxTicks / maxPoints;

        for (int j = 0; j < maxTicks; j++) {
            if (j % i == 0) {
                pearlPath.list.add(vec3d);
            }

            if (collision.test(vec3d1, vec3d)) {
                pearlPath.landing = vec3d;
                pearlPath.ticks = j;
                break;
            }

            vec3d = vec3d.add(vec3d1);
            Vec3 vec3d2 = vec3d1.scale(drag);
            vec3d1 = vec3d2.add(0.0, -gravity, 0.0);
            if (vec3d.y < -64.0 || vec3d.distanceToSqr(origin) > 250000.0) {
                pearlPath.ticks = j;
                break;
            }
        }

        if (pearlPath.landing == null && !pearlPath.list.isEmpty()) {
            pearlPath.landing = pearlPath.list.getLast();
            pearlPath.ticks = maxTicks;
        }
    }

    static float progress(float value, Vec3 vec3d5, List<Vec3> list) {
        if (list.size() < 2) {
            return 0.0F;
        } else {
            int i = Math.max(0, (int)value);
            double d0 = Double.MAX_VALUE;
            float f = value;
            int j = Math.max(0, i - 1);
            int k = Math.min(list.size() - 1, i + 10);

            for (int l = j; l < k; l++) {
                Vec3 vec3d = list.get(l);
                Vec3 vec3d1 = list.get(l + 1);
                Vec3 vec3d2 = vec3d1.subtract(vec3d);
                double d1 = vec3d2.lengthSqr();
                if (!(d1 < 1.0E-4)) {
                    Vec3 vec3d3 = vec3d5.subtract(vec3d);
                    double d2 = vec3d3.dot(vec3d2) / d1;
                    d2 = Math.clamp(d2, 0.0, 1.0);
                    Vec3 vec3d4 = vec3d.add(vec3d2.scale(d2));
                    double d3 = vec3d5.distanceToSqr(vec3d4);
                    if (d3 < d0) {
                        d0 = d3;
                        f = l + (float)d2;
                    }
                }
            }

            return Math.max(value, f);
        }
    }


    private static boolean visible(Minecraft client) {
        return enabled && !SaveMode.isPaused() && client.level == level && level != null
                && client.player != null && !client.options.hideGui && !paths.isEmpty();
    }

    private static void render(Minecraft client) {
        if (!visible(client)) return;
        try (var ignored = PackWorldOverlays.collectOnTop(client)) {
            for (PearlPath path : paths.values()) {
                int index = switches[5] && path.friend ? 2 : 0;
                if (switches[0] && path.list.size() >= 2) {
                    int j = (int) path.progress;
                    if (j < path.list.size() - 1) {
                        Vec3 a = path.list.get(j).lerp(path.list.get(j + 1), path.progress - j);
                        for (int k = j + 1; k < path.list.size(); k++) {
                            Vec3 b = path.list.get(k);
                            Gizmos.line(a, b, colors[index], 1F).setAlwaysOnTop();
                            a = b;
                        }
                    }
                }
                Vec3 p = path.landing;
                if (p == null) continue;
                int argb = colors[index + 1];
                if (switches[1]) {
                    Gizmos.line(p.add(-.5, 0, 0), p.add(.5, 0, 0), argb, .8F).setAlwaysOnTop();
                    Gizmos.line(p.add(0, -.5, 0), p.add(0, .5, 0), argb, .8F).setAlwaysOnTop();
                    Gizmos.line(p.add(0, 0, -.5), p.add(0, 0, .5), argb, .8F).setAlwaysOnTop();
                }
                if (switches[2]) {
                    var bounds = new AABB(p.x - .3, p.y, p.z - .3, p.x + .3, p.y + 1.8, p.z + .3);
                    int halfAlpha = argb >>> 25 << 24 | argb & 0xFFFFFF;
                    Gizmos.cuboid(bounds, GizmoStyle.stroke(halfAlpha, .6F)).setAlwaysOnTop();
                }
            }
        }
    }

    private static void renderLabels(GuiGraphics graphics, DeltaTracker ticks) {
        var client = Minecraft.getInstance();
        if (!visible(client) || !switches[3]) return;
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        long now = System.nanoTime();
        float elapsed = Math.min((now - time) * 1e-9F, .1F);
        time = now;
        var up = camera.upVector();
        for (PearlPath path : paths.values()) {
            if (path.landing == null) continue;
            var anchor = path.landing.add(0, 1, 0);
            double distance = path.landing.distanceTo(camera.position());
            float desired = (float) Math.clamp(distance * .0025F, .02F, .1F) * (float) scale;
            float previous = path.labelScale == 0 ? desired : path.labelScale;
            path.labelScale = previous + (desired - previous) * Math.min(1F, elapsed * 10F);
            var screen = DashWaypoints.projectAnchor(client, camera, anchor);
            if (screen == null) continue;
            var unitUp = client.gameRenderer.projectPointToScreen(anchor.add(up.x(), up.y(), up.z()));
            float size = (float) (Math.abs(unitUp.y - screen.y) * graphics.guiHeight() * .5 * path.labelScale);
            if (Float.isFinite(size) && size > 0) {
                float x = (float) ((screen.x + 1) * graphics.guiWidth() * .5);
                float y = (float) ((1 - screen.y) * graphics.guiHeight() * .5);
                TntTimer.drawLabel(graphics, client, x, y, size, path.timeLabel(), pearlIcon);
            }
        }
    }
}
