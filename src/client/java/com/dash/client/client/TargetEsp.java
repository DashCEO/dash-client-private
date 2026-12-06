package com.dash.client.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;

/** Target marker adapted from the eight-effect System TargetESP for Dash Client's 1.21.11 renderer. */
final class TargetEsp {
    enum Effect {
        RING("Ring"), TRIANGLE("Triangle"), LIGHTNING("Lightning"), HELIX("Helix"),
        ORBIT("Orbit"), EMBERS("Embers"), RUNES("Runes"), PULSE("Pulse");

        private final String label;
        Effect(String label) { this.label = label; }
        String label() { return label; }
    }

    private static final int SEGMENTS = 96;
    private static final long ATTACK_HOLD_DEFAULT = 2_300_000_000L;
    private static boolean enabled;
    private static Effect effect = Effect.RING;
    private static int color = 0xFFEF4444;
    private static float speed = .7F;
    private static float duration = 2.3F;
    private static float thickness = .17F;
    private static float radiusScale = .7F;
    private static int density = 220;
    private static int tail = 6;
    private static float glowStrength = 1.0F;
    private static boolean dirty;
    private static LivingEntity attacked;
    private static LivingEntity displayed;
    private static long attackedAt;
    private static long lastFrame;
    private static float visibility;

    private TargetEsp() {}

    static boolean isEnabled() { return enabled; }
    static Effect effect() { return effect; }
    static int color() { return color; }
    static float speed() { return speed; }
    static float duration() { return duration; }
    static float thickness() { return thickness; }
    static float radius() { return radiusScale; }
    static int density() { return density; }
    static int tail() { return tail; }
    static float glowStrength() { return glowStrength; }

    static void toggle() {
        enabled = !enabled;
        dirty = true;
        if (!enabled) clear();
        save();
    }

    static void setEffect(Effect value) { effect = value == null ? Effect.RING : value; changed(); }
    static void setColor(int value) { color = value | 0xFF000000; changed(); }
    static void setSpeed(float value) { speed = clamp(value, .1F, 2F); changed(); }
    static void setDuration(float value) { duration = clamp(value, .3F, 10F); changed(); }
    static void setThickness(float value) { thickness = clamp(value, .04F, .4F); changed(); }
    static void setRadius(float value) { radiusScale = clamp(value, .4F, 1.6F); changed(); }
    static void setDensity(int value) { density = Mth.clamp(value, 30, 220); changed(); }
    static void setTail(int value) { tail = Mth.clamp(value, 0, 12); changed(); }
    static void setGlowStrength(float value) { glowStrength = clamp(value, .2F, 3F); changed(); }

    private static float clamp(float value, float min, float max) {
        return Mth.clamp(Float.isFinite(value) ? value : min, min, max);
    }

    private static void changed() { dirty = true; }

    static void load() {
        Path file = config();
        if (!Files.isRegularFile(file)) return;
        try (var input = Files.newBufferedReader(file)) {
            Properties p = new Properties();
            p.load(input);
            enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
            effect = Effect.valueOf(p.getProperty("effect", Effect.RING.name()));
            color = (int) Long.parseLong(p.getProperty("color", Integer.toUnsignedString(color)));
            speed = clamp(Float.parseFloat(p.getProperty("speed", "0.7")), .1F, 2F);
            duration = clamp(Float.parseFloat(p.getProperty("duration", "2.3")), .3F, 10F);
            thickness = clamp(Float.parseFloat(p.getProperty("thickness", "0.17")), .04F, .4F);
            radiusScale = clamp(Float.parseFloat(p.getProperty("radius", "0.7")), .4F, 1.6F);
            density = Mth.clamp(Integer.parseInt(p.getProperty("density", "220")), 30, 220);
            tail = Mth.clamp(Integer.parseInt(p.getProperty("tail", "6")), 0, 12);
            glowStrength = clamp(Float.parseFloat(p.getProperty("glowStrength", "1.0")), .2F, 3F);
            color |= 0xFF000000;
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read Dash TargetESP settings", error);
        }
    }

    static void save() {
        if (!dirty) return;
        Path file = config();
        Path temporary = null;
        try {
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), "dash-target-esp-", ".tmp");
            Properties p = new Properties();
            p.setProperty("enabled", Boolean.toString(enabled));
            p.setProperty("effect", effect.name());
            p.setProperty("color", Integer.toUnsignedString(color));
            p.setProperty("speed", Float.toString(speed));
            p.setProperty("duration", Float.toString(duration));
            p.setProperty("thickness", Float.toString(thickness));
            p.setProperty("radius", Float.toString(radiusScale));
            p.setProperty("density", Integer.toString(density));
            p.setProperty("tail", Integer.toString(tail));
            p.setProperty("glowStrength", Float.toString(glowStrength));
            try (var output = Files.newBufferedWriter(temporary)) { p.store(output, "Dash Client TargetESP"); }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Dash TargetESP settings", error);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException error) { LogUtils.getLogger().debug("Could not remove TargetESP staging file", error); }
            }
        }
    }

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-target-esp.properties");
    }

    static void recordAttack(LivingEntity target) {
        if (enabled && !SaveMode.isPaused() && target.isAlive()) {
            attacked = target;
            attackedAt = System.nanoTime();
        }
    }

    static void clear() {
        attacked = displayed = null;
        visibility = 0;
        lastFrame = 0;
    }

    static void render(WorldRenderContext context, Minecraft client, LivingEntity aimed) {
        if (SaveMode.isPaused() || !enabled || client.player == null || client.level == null
                || client.options.hideGui || context.consumers() == null) {
            if (displayed != null || attacked != null) clear();
            return;
        }

        long now = System.nanoTime();
        if (now - attackedAt > (long) (duration * 1_000_000_000L) || !eligible(client, attacked)) attacked = null;
        LivingEntity active = eligible(client, aimed) ? aimed : attacked;
        if (!eligible(client, displayed)) { displayed = null; visibility = 0; }
        if (active != null && displayed != active) displayed = active;
        if (displayed == null) return;

        float delta = lastFrame == 0 ? .016F : Mth.clamp((now - lastFrame) * 1.0E-9F, 0, .12F);
        lastFrame = now;
        visibility = Mth.clamp(visibility + delta * (active == null ? -4.8F : 7.5F), 0, 1);
        if (visibility <= 0) { displayed = null; return; }

        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        var cameraPosition = camera.position();
        var box = displayed.getBoundingBox();
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(
                !client.level.tickRateManager().isEntityFrozen(displayed));
        float x = (float) ((box.minX + box.maxX) * .5 + Mth.lerp(partial, displayed.xOld, displayed.getX())
                - displayed.getX() - cameraPosition.x);
        float y = (float) (box.minY + box.getYsize() * .48 + Mth.lerp(partial, displayed.yOld, displayed.getY())
                - displayed.getY() - cameraPosition.y);
        float z = (float) ((box.minZ + box.maxZ) * .5 + Mth.lerp(partial, displayed.zOld, displayed.getZ())
                - displayed.getZ() - cameraPosition.z);
        if (x * x + y * y + z * z < .04F) return;

        float phase = (float) (now * 1.0E-9 * speed * 1.35);
        float radius = (float) (Math.max(box.getXsize(), box.getZsize()) * .5 + .23) * radiusScale;
        float height = Math.max(.24F, (float) box.getYsize() * .42F) * radiusScale;
        float smooth = visibility * visibility * (3 - 2 * visibility);
        boolean electric = Atmosphere.isLighting(client.level);
        float surge = electric ? Atmosphere.flash(now) : 0;
        Mesh mesh = new Mesh(context.consumers().getBuffer(RenderTypes.debugQuads()), x, y, z,
                phase, smooth, electric, surge, now, color, thickness, glowStrength);
        switch (effect) {
            case RING -> ring(mesh, radius, height, phase);
            case TRIANGLE -> triangle(mesh, radius, height, phase);
            case LIGHTNING -> lightning(mesh, radius, height, phase);
            case HELIX -> helix(mesh, radius, height, phase);
            case ORBIT -> orbit(mesh, radius, height, phase);
            case EMBERS -> embers(mesh, radius, height, phase, now);
            case RUNES -> runes(mesh, radius, height, phase);
            case PULSE -> pulse(mesh, radius, height, phase);
        }
    }

    private static boolean eligible(Minecraft client, LivingEntity target) {
        return target != null && target != client.player && target.isAlive() && !target.isRemoved()
                && target.level() == client.level && client.player.distanceToSqr(target) <= 36;
    }

    private static int points() { return Mth.clamp(density / 2, 24, 110); }

    private static void ring(Mesh m, float r, float h, float phase) {
        int count = points();
        for (int i = 0; i < count; i++) {
            float a = (float) (Math.TAU * i / count) + phase;
            float b = (float) (Math.TAU * (i + 1) / count) + phase;
            float y1 = (float) Math.sin(a * 2) * h * .13F;
            float y2 = (float) Math.sin(b * 2) * h * .13F;
            float fade = tail <= 0 ? 1F : .42F + .58F * (1F - tailFade(i, count));
            m.glow((float) Math.cos(a) * r, y1, (float) Math.sin(a) * r,
                    (float) Math.cos(b) * r, y2, (float) Math.sin(b) * r, fade);
            if (i % Math.max(1, count / 12) == 0) m.dot((float) Math.cos(a) * r, y1, (float) Math.sin(a) * r, .045F, fade);
        }
    }

    private static void triangle(Mesh m, float r, float h, float phase) {
        float[][] p = new float[3][3];
        for (int i = 0; i < 3; i++) {
            float a = phase + (float) (Math.TAU * i / 3) - (float) Math.PI / 2;
            p[i][0] = (float) Math.cos(a) * r * 1.2F;
            p[i][1] = (i == 0 ? h * .55F : -h * .35F) + (float) Math.sin(a * 2 + phase) * h * .08F;
            p[i][2] = (float) Math.sin(a) * r * 1.2F;
        }
        for (int i = 0; i < 3; i++) {
            int n = (i + 1) % 3;
            m.edge(p[i][0], p[i][1], p[i][2], p[n][0], p[n][1], p[n][2], i * 17, true);
            for (int t = 1; t <= tail; t++) {
                float f = t / (float) (tail + 1);
                float x = Mth.lerp(f, p[i][0], p[n][0]);
                float y = Mth.lerp(f, p[i][1], p[n][1]);
                float z = Mth.lerp(f, p[i][2], p[n][2]);
                m.dot(x, y, z, .025F * (1 - f), 1 - f);
            }
        }
    }

    private static void lightning(Mesh m, float r, float h, float phase) {
        for (int branch = 0; branch < 6; branch++) {
            float a = phase * .45F + branch * (float) (Math.TAU / 6);
            float x = (float) Math.cos(a) * r * .72F;
            float z = (float) Math.sin(a) * r * .72F;
            float px = x, py = -h * .62F, pz = z;
            int segments = 8 + tail / 2;
            for (int i = 1; i <= segments; i++) {
                float t = i / (float) segments;
                float nx = x + (float) Math.sin(phase * 3 + i * 1.7F + branch) * r * .18F;
                float ny = Mth.lerp(t, -h * .62F, h * .72F);
                float nz = z + (float) Math.cos(phase * 2.7F + i * 1.9F + branch) * r * .18F;
                m.edge(px, py, pz, nx, ny, nz, branch * 91 + i, i % 3 == 0);
                px = nx; py = ny; pz = nz;
            }
        }
    }

    private static void helix(Mesh m, float r, float h, float phase) {
        int count = Math.max(48, points());
        for (int side = 0; side < 2; side++) {
            float px = 0, py = 0, pz = 0;
            for (int i = 0; i < count; i++) {
                float t = i / (float) (count - 1);
                float a = phase * (side == 0 ? 1 : -1) + t * (float) Math.TAU * 2.2F + side * (float) Math.PI;
                float rr = r * (.82F + .1F * (float) Math.sin(phase + t * 5));
                float x = (float) Math.cos(a) * rr;
                float y = Mth.lerp(t, -h, h) + (float) Math.sin(a * .5F) * h * .06F;
                float z = (float) Math.sin(a) * rr;
                if (i > 0) m.glow(px, py, pz, x, y, z, .35F + .65F * t);
                if (tail > 0 && i % Math.max(1, count / tail) == 0) m.dot(x, y, z, .035F, .7F);
                px = x; py = y; pz = z;
            }
        }
    }

    private static void orbit(Mesh m, float r, float h, float phase) {
        for (int orbit = 0; orbit < 3; orbit++) {
            float tilt = orbit * (float) Math.PI / 3F;
            float previousX = 0, previousY = 0, previousZ = 0;
            for (int i = 0; i <= 64; i++) {
                float a = (float) (Math.TAU * i / 64) + phase * (orbit % 2 == 0 ? 1 : -1) + orbit * 1.9F;
                float ox = (float) Math.cos(a) * r * 1.12F;
                float oz = (float) Math.sin(a) * r * 1.12F;
                float y = (float) Math.sin(a) * h * .48F;
                float x = ox * (float) Math.cos(tilt) - y * (float) Math.sin(tilt);
                float yy = ox * (float) Math.sin(tilt) + y * (float) Math.cos(tilt);
                if (i > 0) m.glow(previousX, previousY, previousZ, x, yy, oz, .62F);
                if (i == 16 || i == 40) m.dot(x, yy, oz, .055F, 1F);
                previousX = x; previousY = yy; previousZ = oz;
            }
        }
    }

    private static void embers(Mesh m, float r, float h, float phase, long now) {
        int count = Math.max(20, density / 2);
        for (int i = 0; i < count; i++) {
            float seed = hash(i * 7919 + (int) (now / 90_000_000L));
            float a = hash(i * 104729) * (float) Math.TAU + phase * (.25F + hash(i * 17) * .35F);
            float rise = hash(i * 15486) * 1.6F;
            float x = (float) Math.cos(a) * r * (.45F + hash(i * 29) * .7F);
            float z = (float) Math.sin(a) * r * (.45F + hash(i * 29) * .7F);
            float y = -h * .7F + (rise + seed * .18F) % 1.4F * h;
            float flicker = .35F + .65F * hash(i * 32452 + (int) (now / 130_000_000L));
            m.dot(x, y, z, .025F + flicker * .035F, flicker);
            if (tail > 0) m.glow(x, y - h * .12F * tail / 12F, z,
                    x * .94F, y, z * .94F, flicker * .65F);
        }
    }

    private static void runes(Mesh m, float r, float h, float phase) {
        ring(m, r * .88F, h * .55F, -phase * .45F);
        int count = 6;
        for (int rune = 0; rune < count; rune++) {
            float a = phase * .22F + rune * (float) (Math.TAU / count);
            float cx = (float) Math.cos(a) * r;
            float cz = (float) Math.sin(a) * r;
            float s = r * .22F;
            float y = (float) Math.sin(a * 2 + phase) * h * .42F;
            float[][] points = {{-s, -h * .20F}, {s, -h * .20F}, {s * .65F, h * .20F}, {-s * .65F, h * .20F}, {0, 0}};
            int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {0, 4}, {4, 2}};
            for (int[] edge : edges) {
                float x1 = cx + points[edge[0]][0], y1 = y + points[edge[0]][1];
                float x2 = cx + points[edge[1]][0], y2 = y + points[edge[1]][1];
                m.glow(x1, y1, cz, x2, y2, cz, .78F);
            }
        }
    }

    private static void pulse(Mesh m, float r, float h, float phase) {
        for (int pulse = 0; pulse < 3; pulse++) {
            float t = (phase * .28F + pulse / 3F) % 1F;
            float scale = .35F + t * 1.15F;
            float alpha = (1F - t) * (1F - t);
            int count = Math.max(32, points() / 2);
            for (int i = 0; i < count; i++) {
                float a = (float) (Math.TAU * i / count);
                float b = (float) (Math.TAU * (i + 1) / count);
                float y1 = (float) Math.cos(a) * h * .22F;
                float y2 = (float) Math.cos(b) * h * .22F;
                m.glow((float) Math.cos(a) * r * scale, y1, (float) Math.sin(a) * r * scale,
                        (float) Math.cos(b) * r * scale, y2, (float) Math.sin(b) * r * scale, alpha);
            }
        }
    }

    private static float tailFade(int index, int count) {
        int tailPoints = Math.max(1, Math.min(count - 1, tail * 2));
        return Math.max(0F, 1F - (count - 1 - index) / (float) tailPoints);
    }

    private static float hash(int seed) {
        int value = seed ^ 61 ^ seed >>> 16;
        value *= 9; value ^= value >>> 4; value *= 0x27d4eb2d; value ^= value >>> 15;
        return (value & 0xFFFFFF) / 16777215F;
    }

    private static final class Mesh {
        private final VertexConsumer out;
        private final Matrix4f pose;
        private final float viewX, viewY, viewZ, alpha;
        private final boolean electric;
        private final float surge, lineWidth, glowStrength;
        private final int rgb;
        private final long now;

        Mesh(VertexConsumer out, float x, float y, float z, float phase, float alpha,
             boolean electric, float surge, long now, int color, float thickness, float glowStrength) {
            this.out = out;
            this.pose = new Matrix4f().translation(x, y, z).rotateY(phase);
            float cos = (float) Math.cos(phase), sin = (float) Math.sin(phase);
            viewX = -x * cos + z * sin; viewY = -y; viewZ = -x * sin - z * cos;
            this.alpha = alpha; this.electric = electric; this.surge = surge;
            this.rgb = color & 0xFFFFFF; this.lineWidth = thickness; this.glowStrength = glowStrength; this.now = now;
        }

        void edge(float ax, float ay, float az, float bx, float by, float bz, int seed, boolean fork) {
            if (!electric) { glow(ax, ay, az, bx, by, bz, 1F); return; }
            float length = Mth.sqrt(Mth.square(bx - ax) + Mth.square(by - ay) + Mth.square(bz - az));
            int segments = Mth.clamp((int) (length * 18), 2, 14);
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
                if (fork && i == (segments + 1) / 2) branch(nx, ny, nz, noise(seed + 251) * .21F,
                        .045F + noise(seed + 277) * .16F, noise(seed + 293) * .21F, seed);
                x = nx; y = ny; z = nz;
            }
        }

        void branch(float x, float y, float z, float dx, float dy, float dz, int seed) {
            float flicker = .60F + .25F * noise(seed * 17 + 201);
            float kx = x + dx * .41F + noise(seed + 31) * .06F;
            float ky = y + dy * .60F + noise(seed + 71) * .045F;
            float kz = z + dz * .47F + noise(seed + 45) * .06F;
            glow(x, y, z, kx, ky, kz, flicker);
            glow(kx, ky, kz, x + dx, y + dy, z + dz, flicker * .58F);
        }

        private float noise(int seed) {
            long tick = now / 84_000_000L;
            float fraction = (now % 84_000_000L) / 84_000_000F;
            float blend = fraction * fraction * (3 - 2 * fraction);
            return Mth.lerp(blend, sample(seed, tick), sample(seed, tick + 1));
        }
        private static float sample(int seed, long tick) {
            int hash = (seed ^ ((int) tick * 0x9E3779B9)) * 0x85EBCA6B;
            hash ^= hash >>> 15; hash *= 0xC2B2AE35; hash ^= hash >>> 16;
            return (hash & 1023) / 511.5F - 1F;
        }

        void dot(float x, float y, float z, float size, float strength) {
            float s = Math.max(.006F, size * (1F + glowStrength * .12F));
            glow(x - s, y, z, x + s, y, z, strength);
            glow(x, y - s, z, x, y + s, z, strength);
        }

        void glow(float ax, float ay, float az, float bx, float by, float bz, float strength) {
            float dx = bx - ax, dy = by - ay, dz = bz - az;
            float sx = dy * viewZ - dz * viewY;
            float sy = dz * viewX - dx * viewZ;
            float sz = dx * viewY - dy * viewX;
            float normal = sx * sx + sy * sy + sz * sz;
            if (normal < 1.0E-9F) return;
            float width = lineWidth * .25F * (.68F + strength * .45F) * (electric ? 1.18F : 1F);
            float inv = width / Mth.sqrt(normal);
            sx *= inv; sy *= inv; sz *= inv;
            int halo = color(rgb, (electric ? .55F : .46F) * strength * glowStrength);
            int clear = color(rgb, .02F);
            strip(ax, ay, az, bx, by, bz, sx, sy, sz, halo, clear);
            strip(ax, ay, az, bx, by, bz, -sx, -sy, -sz, halo, clear);
            float coreWidth = electric ? .24F : .31F;
            int coreRgb = brighten(rgb, .58F);
            int core = color(coreRgb, strength * glowStrength * .96F);
            strip(ax, ay, az, bx, by, bz, sx * coreWidth, sy * coreWidth, sz * coreWidth, core, core);
            strip(ax, ay, az, bx, by, bz, -sx * coreWidth, -sy * coreWidth, -sz * coreWidth, core, core);
        }

        private int brighten(int rgb, float amount) {
            int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
            r += Math.round((255 - r) * amount); g += Math.round((255 - g) * amount); b += Math.round((255 - b) * amount);
            return (r << 16) | (g << 8) | b;
        }
        private void strip(float ax, float ay, float az, float bx, float by, float bz,
                           float sx, float sy, float sz, int inner, int outer) {
            vertex(ax, ay, az, inner); vertex(bx, by, bz, inner);
            vertex(bx + sx, by + sy, bz + sz, outer); vertex(ax + sx, ay + sy, az + sz, outer);
        }
        private int color(int rgb, float coverage) {
            return (Mth.clamp(Math.round(coverage * alpha * 255), 0, 255) << 24) | (rgb & 0xFFFFFF);
        }
        private void vertex(float x, float y, float z, int color) {
            out.addVertex(pose, x, y, z).setColor(color);
        }
    }
}
