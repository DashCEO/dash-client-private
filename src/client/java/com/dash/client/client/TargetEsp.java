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

final class TargetEsp {
    enum Style { CRYSTAL, CUBE, CIRCLE }

    private static final long REVOLUTION = 2_500_000_000L;
    private static final long ATTACK_HOLD = 1_750_000_000L;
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

    private static boolean enabled;
    private static Style style = Style.CIRCLE;
    private static int size = 100;
    private static int opacity = 90;
    private static boolean dirty;
    private static LivingEntity attacked;
    private static LivingEntity displayed;
    private static long attackedAt;
    private static long lastFrame;
    private static float visibility;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            double angle = i * Math.TAU / SEGMENTS;
            COS[i] = (float) Math.cos(angle);
            SIN[i] = (float) Math.sin(angle);
        }
    }

    private TargetEsp() {}

    static boolean isEnabled() { return enabled; }
    static Style style() { return style; }
    static int size() { return size; }
    static int opacity() { return opacity; }

    static void toggle() {
        enabled = !enabled;
        dirty = true;
        if (!enabled) clear();
        save();
    }

    static void configure(Style next, int sizePercent, int opacityPercent) {
        style = next;
        size = Mth.clamp(sizePercent, 70, 145);
        opacity = Mth.clamp(opacityPercent, 20, 100);
        dirty = true;
    }

    static void load() {
        Path config = config();
        if (!Files.isRegularFile(config)) return;
        try (var input = Files.newBufferedReader(config)) {
            var properties = new Properties();
            properties.load(input);
            enabled = Boolean.parseBoolean(properties.getProperty("enabled", "false"));
            style = Style.valueOf(properties.getProperty("style", Style.CIRCLE.name()));
            size = Mth.clamp(Integer.parseInt(properties.getProperty("size", "100")), 70, 145);
            opacity = Mth.clamp(Integer.parseInt(properties.getProperty("opacity", "90")), 20, 100);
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
            var properties = new Properties();
            properties.setProperty("style", style.name());
            properties.setProperty("enabled", Boolean.toString(enabled));
            properties.setProperty("size", Integer.toString(size));
            properties.setProperty("opacity", Integer.toString(opacity));
            try (var output = Files.newBufferedWriter(temporary)) {
                properties.store(output, "Dash Client TargetESP");
            }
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
        if (now - attackedAt > ATTACK_HOLD || !eligible(client, attacked)) attacked = null;
        LivingEntity active = eligible(client, aimed) ? aimed : attacked;
        if (!eligible(client, displayed)) {
            displayed = null;
            visibility = 0;
        }
        if (active != null && displayed != active) displayed = active;
        if (displayed == null) return;
        float delta = lastFrame == 0 ? .016F : Mth.clamp((now - lastFrame) * 1.0E-9F, 0, .12F);
        lastFrame = now;
        visibility = Mth.clamp(visibility + delta * (active == null ? -4.8F : 7.5F), 0, 1);
        if (visibility <= 0) {
            displayed = null;
            return;
        }
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;

        var position = camera.position();
        var box = displayed.getBoundingBox();
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(
                !client.level.tickRateManager().isEntityFrozen(displayed));
        float x = (float) ((box.minX + box.maxX) * .5 + Mth.lerp(partial, displayed.xOld, displayed.getX())
                - displayed.getX() - position.x);
        float y = (float) (box.minY + box.getYsize() * .48 + Mth.lerp(partial, displayed.yOld, displayed.getY())
                - displayed.getY() - position.y);
        float z = (float) ((box.minZ + box.maxZ) * .5 + Mth.lerp(partial, displayed.zOld, displayed.getZ())
                - displayed.getZ() - position.z);
        if (x * x + y * y + z * z < .04F) return;

        float phase = (float) (Math.floorMod(now, REVOLUTION) * (Math.TAU / REVOLUTION));
        float radius = (float) (Math.max(box.getXsize(), box.getZsize()) * .5 + .23) * size / 100F;
        float height = Math.max(.24F, (float) box.getYsize() * .42F) * size / 100F;
        float smooth = visibility * visibility * (3 - 2 * visibility);
        boolean electric = Atmosphere.isLighting(client.level);
        float surge = electric ? Atmosphere.flash(now) : 0;
        int pulse = electric ? (int) Atmosphere.pulseIndex(now) : 0;
        var mesh = new Mesh(context.consumers().getBuffer(RenderTypes.debugQuads()), x, y, z,
                phase, smooth * opacity * .01F, electric, surge, pulse, now);
        switch (style) {
            case CRYSTAL -> crystals(mesh, radius, height, phase);
            case CUBE -> cube(mesh, radius, height);
            case CIRCLE -> circle(mesh, radius, height, phase);
        }
    }

    private static boolean eligible(Minecraft client, LivingEntity target) {
        return target != null && target != client.player && target.isAlive() && !target.isRemoved()
                && target.level() == client.level && client.player.distanceToSqr(target) <= 36;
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
