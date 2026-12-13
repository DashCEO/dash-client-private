package com.dash.client.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import org.slf4j.Logger;

final class TargetEsp {
    enum Style {
        CRYSTAL("Кристал", "Кристалл", "Crystal"),
        CUBE("Куб", "Куб", "Cube"),
        CIRCLE("Коло", "Круг", "Circle"),
        RING("Кільце", "Кольцо", "Ring"),
        TRIANGLE("Трикутник", "Треугольник", "Triangle"),
        LIGHTNING("Блискавки", "Молнии", "Lightning"),
        HELIX("Спіраль", "Спираль", "Helix"),
        ORBIT("Орбіти", "Орбиты", "Orbit"),
        EMBERS("Іскри", "Искры", "Embers"),
        RUNES("Руни", "Руны", "Runes"),
        PULSE("Імпульс", "Импульс", "Pulse");

        private final String ukrainian;
        private final String russian;
        private final String english;

        Style(String ukrainian, String russian, String english) {
            this.ukrainian = ukrainian;
            this.russian = russian;
            this.english = english;
        }

        String label() { return DashLanguage.text(ukrainian, russian, english); }

        boolean isClassic() { return this == CRYSTAL || this == CUBE || this == CIRCLE; }
    }

    enum Trigger {
        ATTACK_ONLY, AIM_OR_ATTACK;

        String label() {
            return switch (this) {
                case ATTACK_ONLY -> DashLanguage.text("Після удару", "После удара", "On attack");
                case AIM_OR_ATTACK -> DashLanguage.text("Наведення або удар", "Наведение или удар", "Aim or attack");
            };
        }
    }

    record Settings(Style style, Trigger trigger, int size, int opacity, int color, double speed,
                    double holdSeconds, double thickness, double radius, int density, int tail, double glow) {
        Settings {
            size = Mth.clamp(size, 70, 145);
            opacity = Mth.clamp(opacity, 20, 100);
            color |= 0xFF000000;
            speed = bounded(speed, .1, 2, .7);
            holdSeconds = bounded(holdSeconds, .3, 10, 2.3);
            thickness = bounded(thickness, .04, .4, .17);
            radius = bounded(radius, .4, 1.6, .7);
            density = Mth.clamp(density, 30, 220);
            tail = Mth.clamp(tail, 0, 12);
            glow = bounded(glow, .2, 3, 1);
        }

        private static double bounded(double value, double min, double max, double fallback) {
            return Double.isFinite(value) ? Mth.clamp(value, min, max) : fallback;
        }

        static Settings defaults() {
            return new Settings(Style.RING, Trigger.ATTACK_ONLY, 100, 90, 0xFFEF4444, .7, 2.3, .17, .7, 220, 6, 1);
        }

        static Settings read(Properties values, boolean existing) {
            Settings defaults = defaults();
            return new Settings(enumValue(values, "style", existing ? Style.CIRCLE : defaults.style),
                    enumValue(values, "trigger", existing ? Trigger.AIM_OR_ATTACK : defaults.trigger),
                    integer(values, "size", defaults.size), integer(values, "opacity", defaults.opacity),
                    integer(values, "color", defaults.color), decimal(values, "speed", defaults.speed),
                    decimal(values, "holdSeconds", defaults.holdSeconds), decimal(values, "thickness", defaults.thickness),
                    decimal(values, "radius", defaults.radius), integer(values, "density", defaults.density),
                    integer(values, "tail", defaults.tail), decimal(values, "glow", defaults.glow));
        }

        void write(Properties values) {
            values.setProperty("style", style.name());
            values.setProperty("trigger", trigger.name());
            values.setProperty("size", Integer.toString(size));
            values.setProperty("opacity", Integer.toString(opacity));
            values.setProperty("color", Integer.toString(color));
            values.setProperty("speed", Double.toString(speed));
            values.setProperty("holdSeconds", Double.toString(holdSeconds));
            values.setProperty("thickness", Double.toString(thickness));
            values.setProperty("radius", Double.toString(radius));
            values.setProperty("density", Integer.toString(density));
            values.setProperty("tail", Integer.toString(tail));
            values.setProperty("glow", Double.toString(glow));
        }

        private static int integer(Properties values, String key, int fallback) {
            String value = values.getProperty(key);
            if (value == null) return fallback;
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException error) {
                return fallback;
            }
        }

        private static double decimal(Properties values, String key, double fallback) {
            String value = values.getProperty(key);
            if (value == null) return fallback;
            try {
                return Double.parseDouble(value);
            } catch (NumberFormatException error) {
                return fallback;
            }
        }

        private static <T extends Enum<T>> T enumValue(Properties values, String key, T fallback) {
            String value = values.getProperty(key);
            if (value == null) return fallback;
            try {
                return Enum.valueOf(fallback.getDeclaringClass(), value);
            } catch (IllegalArgumentException error) {
                return fallback;
            }
        }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long REVOLUTION = 2_500_000_000L;
    private static final float VANISH_THRESHOLD = .03F;
    private static final int SEGMENTS = 48;
    private static final float[] COS = new float[SEGMENTS];
    private static final float[] SIN = new float[SEGMENTS];
    private static final int[] CUBE_EDGES = {
            0, 1, 1, 2, 2, 3, 3, 0, 4, 5, 5, 6, 6, 7, 7, 4, 0, 4, 1, 5, 2, 6, 3, 7
    };
    private static final int[] CUBE_X = {-1, 1, 1, -1, -1, 1, 1, -1};
    private static final int[] CUBE_Y = {-1, -1, -1, -1, 1, 1, 1, 1};
    private static final int[] CUBE_Z = {-1, -1, 1, 1, -1, -1, 1, 1};
    private static final float[] GEM_X = {1, 0, -1, 0};
    private static final float[] GEM_Z = {0, 1, 0, -1};
    private static final Track current = new Track();
    private static final Track outgoing = new Track();

    private static boolean enabled;
    private static Settings settings = Settings.defaults();
    private static boolean dirty;
    private static LivingEntity attacked;
    private static long attackedAt;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            double angle = i * Math.TAU / SEGMENTS;
            COS[i] = (float) Math.cos(angle);
            SIN[i] = (float) Math.sin(angle);
        }
    }

    private TargetEsp() {}

    static void capture(Properties profile) {
        var values = new Properties();
        settings.write(values);
        for (String key : values.stringPropertyNames()) profile.setProperty("targetEsp." + key, values.getProperty(key));
    }

    static boolean apply(Properties profile) {
        if (!profile.containsKey("targetEsp.style")) return true;
        var values = new Properties();
        for (String key : profile.stringPropertyNames()) {
            if (key.startsWith("targetEsp.")) values.setProperty(key.substring("targetEsp.".length()), profile.getProperty(key));
        }
        return update(Settings.read(values, true));
    }

    static boolean isEnabled() { return enabled; }

    static Settings settings() { return settings; }

    static boolean aimTrackingEnabled() { return enabled && settings.trigger == Trigger.AIM_OR_ATTACK; }

    static void toggle() {
        enabled = !enabled;
        dirty = true;
        if (!enabled) clear();
        save();
    }

    static boolean update(Settings next) {
        if (SaveMode.isPaused()) return false;
        if (settings.equals(next)) return true;
        Settings old = settings;
        boolean alreadyDirty = dirty;
        settings = next;
        dirty = true;
        save();
        if (!dirty) {
            if (old.trigger != next.trigger) clear();
            return true;
        }
        settings = old;
        dirty = alreadyDirty;
        return false;
    }

    static void load() {
        Path file = config();
        try {
            Properties values = InventoryBindSupport.load(file);
            enabled = Boolean.parseBoolean(values.getProperty("enabled", "false"));
            settings = Settings.read(values, Files.isRegularFile(file));
            dirty = false;
        } catch (IOException | IllegalArgumentException error) {
            LOGGER.warn("Could not read Dash Target ESP settings", error);
        }
    }

    static void save() {
        if (!dirty) return;
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(enabled));
        settings.write(values);
        try {
            Path target = DashConfigSession.fileForSave(FILE_NAME);
            if (target == null) return;
            InventoryBindSupport.save(target, values, "Dash Client Target ESP");
            dirty = false;
        } catch (IOException error) {
            LOGGER.warn("Could not save Dash Target ESP settings", error);
        }
    }

    private static final String FILE_NAME = "dash-target-esp.properties";
    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    static void recordAttack(LivingEntity target) {
        if (enabled && !SaveMode.isPaused() && target.isAlive()) {
            attacked = target;
            attackedAt = System.nanoTime();
        }
    }

    static void clear() {
        attacked = null;
        current.reset(null);
        outgoing.reset(null);
    }

    static void tick(Minecraft client, LivingEntity aimed) {
        if (!enabled || SaveMode.isPaused() || client.player == null || client.level == null) {
            clear();
            return;
        }

        if (!eligible(client, attacked) || System.nanoTime() - attackedAt >= settings.holdSeconds * 1_000_000_000) {
            attacked = null;
        }
        LivingEntity target = eligible(client, aimed) ? aimed : attacked;
        if (target != null && target != current.entity) {
            if (current.entity != null && current.opacity > VANISH_THRESHOLD) {
                outgoing.copy(current);
            }
            if (outgoing.entity == target) outgoing.reset(null);
            current.reset(target);
        }
        current.tick(client, target != null, .25F);
        outgoing.tick(client, false, .30F);
    }

    private static boolean eligible(Minecraft client, LivingEntity target) {
        return target != null && target != client.player && target.isAlive() && !target.isRemoved()
                && target.level() == client.level;
    }

    private static final class Track {
        private LivingEntity entity;
        private float opacity;
        private float previousOpacity;
        private float phase;
        private float previousPhase;
        private boolean appearing;
        private boolean visible;

        void reset(LivingEntity next) {
            entity = next;
            opacity = previousOpacity = phase = previousPhase = 0;
            appearing = visible = false;
        }

        void copy(Track other) {
            entity = other.entity;
            opacity = previousOpacity = other.opacity;
            phase = previousPhase = other.phase;
            appearing = false;
            visible = other.visible;
        }

        void tick(Minecraft client, boolean active, float fade) {
            if (entity == null) return;
            if (entity.level() != client.level || entity.isRemoved()) {
                reset(null);
                return;
            }
            appearing = active;
            visible = client.player.hasLineOfSight(entity);
            previousOpacity = opacity;
            previousPhase = phase;
            opacity = active ? Mth.lerp(.15F, opacity, 1F) : Mth.lerp(fade, opacity, 0F);
            if (opacity > VANISH_THRESHOLD) phase += (float) settings.speed;
            if (!active && opacity <= VANISH_THRESHOLD) reset(null);
        }
    }

    static void render(WorldRenderContext context, Minecraft client) {
        if (SaveMode.isPaused() || !enabled || client.player == null || client.level == null
                || client.options.hideGui || context.consumers() == null
                || (!current.visible && !outgoing.visible)) {
            return;
        }
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;

        var glow = settings.style.isClassic() ? null : new TargetEspGlow(context, camera);
        long now = System.nanoTime();
        renderTrack(context, client, glow, outgoing, now);
        renderTrack(context, client, glow, current, now);
    }

    private static void renderTrack(WorldRenderContext context, Minecraft client, TargetEspGlow glow, Track track, long now) {
        LivingEntity entity = track.entity;
        if (!track.visible || entity == null || entity.isRemoved() || entity.level() != client.level) return;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(
                !client.level.tickRateManager().isEntityFrozen(entity));
        float opacity = Mth.lerp(partial, track.previousOpacity, track.opacity);
        if (opacity <= VANISH_THRESHOLD) return;
        float smooth = opacity * opacity * (3 - 2 * opacity);
        float alpha = smooth * settings.opacity * .01F;
        var camera = client.gameRenderer.getMainCamera().position();
        var box = entity.getBoundingBox();
        float x = (float) ((box.minX + box.maxX) * .5 + Mth.lerp(partial, entity.xOld, entity.getX()) - entity.getX() - camera.x);
        float y = (float) (box.minY + Mth.lerp(partial, entity.yOld, entity.getY()) - entity.getY() - camera.y);
        float z = (float) ((box.minZ + box.maxZ) * .5 + Mth.lerp(partial, entity.zOld, entity.getZ()) - entity.getZ() - camera.z);
        float width = (float) Math.max(box.getXsize(), box.getZsize());
        float height = (float) box.getYsize();
        float scale = settings.size * .01F;
        float centerY = y + height * .48F;
        if (x * x + centerY * centerY + z * z < .04F) return;

        if (glow != null) {
            glow.anchor(x, y, z, settings.color, alpha, (float) settings.glow);
            glow.reveal(smooth, track.appearing);
            float t = Mth.lerp(partial, track.previousPhase, track.phase) * .04F;
            TargetEspEffects.render(settings.style, glow, t, width * (float) settings.radius * scale, height,
                    (float) settings.thickness * scale, settings.density, settings.tail);
            return;
        }

        float phase = (float) (Math.floorMod(now, REVOLUTION) * (Math.TAU / REVOLUTION));
        float radius = (width * .5F + .23F) * scale;
        float legacyHeight = Math.max(.24F, height * .42F) * scale;
        boolean electric = Atmosphere.isLighting(client.level);
        float surge = electric ? Atmosphere.flash(now) : 0;
        int pulse = electric ? (int) Atmosphere.pulseIndex(now) : 0;
        var mesh = new Mesh(context.consumers().getBuffer(RenderTypes.debugQuads()), x, centerY, z,
                phase, alpha, electric, surge, pulse, now);
        switch (settings.style) {
            case CRYSTAL -> crystals(mesh, radius, legacyHeight, phase);
            case CUBE -> cube(mesh, radius, legacyHeight);
            case CIRCLE -> circle(mesh, radius, legacyHeight, phase);
            default -> throw new IllegalStateException("Unexpected classic Target ESP style");
        }
    }

    private static void crystals(Mesh mesh, float radius, float height, float phase) {
        for (int gem = 0; gem < 5; gem++) {
            float angle = gem * (float) (Math.TAU / 5);
            float x = (float) Math.cos(angle) * radius;
            float z = (float) Math.sin(angle) * radius;
            float y = (float) Math.sin(phase * 2 + angle) * height * .31F;
            float scale = radius * (.23F + .045F * (gem % 2));
            float up = height * .43F;
            float slant = scale * .48F;
            for (int i = 0; i < 4; i++) {
                int next = (i + 1) % 4;
                float ax = x + GEM_X[i] * scale;
                float az = z + GEM_Z[i] * scale;
                float bx = x + GEM_X[next] * scale;
                float bz = z + GEM_Z[next] * scale;
                int edge = 48 * gem + 3 * i;
                if (!mesh.electric) {
                    mesh.facet(x + slant, y + up, z, ax, y, az, bx, y, bz, i);
                    mesh.facet(x - slant, y - up * .62F, z, bx, y, bz, ax, y, az, i + 1);
                }
                mesh.edge(x + slant, y + up, z, ax, y, az, edge, i % 2 == 0);
                mesh.edge(x - slant, y - up * .62F, z, ax, y, az, edge + 1, false);
                mesh.edge(ax, y, az, bx, y, bz, edge + 2, false);
            }
        }
    }

    private static void cube(Mesh mesh, float radius, float height) {
        float half = radius * .91F;
        for (int i = 0; i < CUBE_EDGES.length; i += 2) {
            int a = CUBE_EDGES[i];
            int b = CUBE_EDGES[i + 1];
            float ax = CUBE_X[a] * half, ay = CUBE_Y[a] * height, az = CUBE_Z[a] * half;
            float bx = CUBE_X[b] * half, by = CUBE_Y[b] * height, bz = CUBE_Z[b] * half;
            mesh.edge(ax, ay, az, bx, by, bz, i, true);
            if (!mesh.electric) {
                mesh.glow(Mth.lerp(.32F, ax, bx), Mth.lerp(.32F, ay, by), Mth.lerp(.32F, az, bz),
                        Mth.lerp(.68F, ax, bx), Mth.lerp(.68F, ay, by), Mth.lerp(.68F, az, bz), .42F);
            }
        }
    }

    private static void circle(Mesh mesh, float radius, float height, float phase) {
        float width = radius * 1.09F;
        float tilt = height * .29F;
        for (int i = 0; i < SEGMENTS; i++) {
            int next = (i + 1) % SEGMENTS;
            float ax = COS[i] * width, az = SIN[i] * width;
            float bx = COS[next] * width, bz = SIN[next] * width;
            float ay = COS[i] * tilt, by = COS[next] * tilt;
            if (mesh.electric) {
                mesh.edge(ax, ay, az, bx, by, bz, i, false);
                if (i % 6 == 0) mesh.branch(ax, ay, az, COS[i] * .22F, .15F, SIN[i] * .22F, i);
            } else {
                float sweep = .66F + .34F * (float) Math.sin(i * Math.TAU / SEGMENTS - phase);
                mesh.glow(ax, ay, az, bx, by, bz, sweep);
                mesh.glow(ax * .98F, ay - .064F, az * .98F,
                        bx * .98F, by - .064F, bz * .98F, sweep * .39F);
            }
        }
    }

    // Camera-facing ribbons stay legible at steep angles while using the normal depth-tested world buffer.
    private static final class Mesh {
        private final VertexConsumer out;
        private final Matrix4f pose;
        private final float viewX;
        private final float viewY;
        private final float viewZ;
        private final float alpha;
        private final boolean electric;
        private final float surge;
        private final int pulse;
        private final int beat;
        private final float blend;

        Mesh(VertexConsumer out, float x, float y, float z, float phase, float alpha,
             boolean electric, float surge, int pulse, long now) {
            this.out = out;
            this.pose = new Matrix4f().translation(x, y, z).rotateY(phase);
            float cos = (float) Math.cos(phase);
            float sin = (float) Math.sin(phase);
            viewX = -x * cos + z * sin;
            viewY = -y;
            viewZ = -x * sin - z * cos;
            this.alpha = alpha;
            this.electric = electric;
            this.surge = surge;
            this.pulse = pulse;
            beat = (int) Math.floorDiv(now, 84_000_000L);
            float fraction = Math.floorMod(now, 84_000_000L) / 84_000_000F;
            blend = fraction * fraction * (3 - 2 * fraction);
        }

        void facet(float ax, float ay, float az, float bx, float by, float bz,
                   float cx, float cy, float cz, int face) {
            int tip = color(0xCAF6FF, .39F);
            int base = color((face & 1) == 0 ? 0x6A6BC8 : 0x63B1F0, .26F);
            vertex(ax, ay, az, tip);
            vertex(bx, by, bz, base);
            vertex(cx, cy, cz, base);
            vertex(cx, cy, cz, base);
        }

        void edge(float ax, float ay, float az, float bx, float by, float bz, int seed, boolean fork) {
            if (!electric) {
                glow(ax, ay, az, bx, by, bz, 1);
                return;
            }
            float length = Mth.sqrt(Mth.square(bx - ax) + Mth.square(by - ay) + Mth.square(bz - az));
            int segments = Mth.clamp((int) (length * 10), 2, 12);
            float jitter = Math.min(.105F, length * .24F) * (.72F + surge * .6F);
            float x = ax, y = ay, z = az;
            for (int i = 1; i <= segments; i++) {
                float t = i / (float) segments;
                float amplitude = i == segments ? 0 : jitter * (float) Math.sin(Math.PI * t);
                int node = seed * 97 + i * 3;
                float nx = Mth.lerp(t, ax, bx) + amplitude * noise(node);
                float ny = Mth.lerp(t, ay, by) + amplitude * noise(node + 1);
                float nz = Mth.lerp(t, az, bz) + amplitude * noise(node + 2);
                glow(x, y, z, nx, ny, nz, .85F + surge * .32F);
                if (fork && i == (segments + 1) / 2) {
                    branch(nx, ny, nz, noise(seed + 251) * .21F,
                            .045F + noise(seed + 277) * .16F, noise(seed + 293) * .21F, seed);
                }
                x = nx;
                y = ny;
                z = nz;
            }
        }

        void branch(float x, float y, float z, float dx, float dy, float dz, int seed) {
            float flicker = .60F + .25F * noise(seed * 17 + 201);
            float kx = x + dx * .41F + noise(seed + 31) * .06F;
            float ky = y + dy * .60F + noise(seed + 71) * .045F;
            float kz = z + dz * .47F + noise(seed + 45) * .06F;
            glow(x, y, z, kx, ky, kz, flicker);
            glow(kx, ky, kz, x + dx, y + dy, z + dz, flicker * .58F);
            if ((seed & 3) == 0) {
                glow(kx, ky, kz, kx - dz * .42F, ky + .077F, kz + dx * .42F, flicker * .45F);
            }
        }

        private float noise(int seed) {
            int shared = seed + 271 * pulse;
            return Mth.lerp(blend, sample(shared, beat), sample(shared, beat + 1));
        }

        private static float sample(int seed, int beat) {
            int hash = (seed ^ (beat * 0x9E3779B9)) * 0x85EBCA6B;
            hash ^= hash >>> 15;
            hash *= 0xC2B2AE35;
            hash ^= hash >>> 16;
            return (hash & 1023) / 511.5F - 1F;
        }

        void glow(float ax, float ay, float az, float bx, float by, float bz, float strength) {
            float dx = bx - ax, dy = by - ay, dz = bz - az;
            float sx = dy * viewZ - dz * viewY;
            float sy = dz * viewX - dx * viewZ;
            float sz = dx * viewY - dy * viewX;
            float normal = sx * sx + sy * sy + sz * sz;
            if (normal < 1.0E-9F) return;
            float width = (electric ? .043F : .031F) * (.68F + strength * .45F);
            float inv = width / Mth.sqrt(normal);
            sx *= inv; sy *= inv; sz *= inv;
            int tint = electric ? 0x5CBDFF : 0x8ABEF5;
            int halo = color(tint, (electric ? .55F : .46F) * strength);
            int clear = tint;
            strip(ax, ay, az, bx, by, bz, sx, sy, sz, halo, clear);
            strip(ax, ay, az, bx, by, bz, -sx, -sy, -sz, halo, clear);
            float coreWidth = electric ? .24F : .31F;
            int core = color(electric ? 0xEDFCFF : 0xCEE8FF, strength * .96F);
            strip(ax, ay, az, bx, by, bz, sx * coreWidth, sy * coreWidth, sz * coreWidth, core, core);
            strip(ax, ay, az, bx, by, bz, -sx * coreWidth, -sy * coreWidth, -sz * coreWidth, core, core);
        }

        private void strip(float ax, float ay, float az, float bx, float by, float bz,
                           float sx, float sy, float sz, int inner, int outer) {
            vertex(ax, ay, az, inner);
            vertex(bx, by, bz, inner);
            vertex(bx + sx, by + sy, bz + sz, outer);
            vertex(ax + sx, ay + sy, az + sz, outer);
        }

        private int color(int rgb, float coverage) {
            return (Mth.clamp(Math.round(coverage * alpha * 255), 0, 255) << 24) | rgb;
        }

        private void vertex(float x, float y, float z, int color) {
            out.addVertex(pose, x, y, z).setColor(color);
        }
    }
}
