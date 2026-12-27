package com.dash.client.client;

import com.dash.client.client.render.sky.DashSkyRenderer;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.lwjgl.opengl.GL33C;

public final class AtmosphereEffects {
    private static final int SEGMENTS = 32;
    private static final float[] COS = new float[SEGMENTS];
    private static final float[] SIN = new float[SEGMENTS];
    private static final float[] STORM_X = new float[11];
    private static final float[] STORM_Y = new float[11];
    // One immutable path per burst, shared by vanilla quads and the late sky composite.
    private static final int BOLT_SEGMENTS = STORM_X.length - 1 + 4 + 5 + 3;
    private static final float[] BOLT_LINES = new float[BOLT_SEGMENTS * 4];
    private static final float[] BOLT_SHAPE = new float[BOLT_SEGMENTS * 2];
    private static int boltCount;
    private static final Star[] STARS = new Star[56];
    private static final Matrix4f POSE = new Matrix4f();
    private static long lastBurst = Long.MIN_VALUE;
    private static float stormYaw;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            COS[i] = (float) Math.cos(i * Math.TAU / SEGMENTS);
            SIN[i] = (float) Math.sin(i * Math.TAU / SEGMENTS);
        }
        for (int i = 0; i < STARS.length; i++) {
            long seed = 73L + 11L * i;
            STARS[i] = new Star(angle(seed), .06F + Atmosphere.noise(seed + 1) * 1.32F,
                    .0009F + Atmosphere.noise(seed + 2) * .0013F, Atmosphere.noise(seed + 3) * 6.28F);
        }
    }

    private AtmosphereEffects() {}

    static void render(WorldRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        Atmosphere.Mode mode = Atmosphere.activeMode(client.level);
        if (mode == null || context.consumers() == null) return;
        // Sunrise and Midnight are drawn exclusively by the world sky pass.
        if (mode == Atmosphere.Mode.SUNRISE || mode == Atmosphere.Mode.MIDNIGHT) return;
        if (DashSkyRenderer.shaderPackActive() ||
                mode != Atmosphere.Mode.LIGHTING && DashSkyRenderer.skyRenderedThisFrame()) return;
        Camera camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized() || camera.getFluidInCamera() != FogType.NONE) return;

        long now = System.nanoTime();
        float fade = Atmosphere.fade(now);
        if (fade <= 0.002F) return;
        float distance = Mth.clamp(client.options.getEffectiveRenderDistance() * 13.6F, 24F, 272F);
        Vector3fc forward = camera.forwardVector();
        if (mode == Atmosphere.Mode.LIGHTING) {
            float flash = Atmosphere.flash(now);
            if (flash >= .014F) {
                renderStorm(context.consumers().getBuffer(RenderTypes.debugQuads()), forward, distance, now, flash);
            }
            return;
        }
        VertexConsumer out = context.consumers().getBuffer(RenderTypes.debugQuads());
        switch (mode) {
            case COSMIC_SKY -> renderCosmos(out, forward, distance, now, fade * Atmosphere.intensity(mode));
            case SUNSET -> renderSunset(out, forward, distance, now, fade * Atmosphere.intensity(mode));
        }
    }

    /** Iris has already composited the world here. Draw only on the sky's far-plane pixels. */
    public static void bindSkyBolt(DashShader shader) {
        int location = shader.uniform("uBolt");
        GL33C.glUniform3f(location, 0, 0, 0);
        if (!DashSkyRenderer.shaderPackActive()) return;
        Minecraft client = Minecraft.getInstance();
        if (Atmosphere.activeMode(client.level) != Atmosphere.Mode.LIGHTING) return;
        long now = System.nanoTime();
        float flash = Atmosphere.flash(now);
        if (flash < .014F) return;
        Camera camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized() || camera.getFluidInCamera() != FogType.NONE) return;
        prepareStorm(camera.forwardVector(), now);
        GL33C.glUniform4fv(shader.uniform("uBoltLines[0]"), BOLT_LINES);
        GL33C.glUniform2fv(shader.uniform("uBoltShape[0]"), BOLT_SHAPE);
        GL33C.glUniform3f(location, (float) Math.sin(stormYaw), (float) Math.cos(stormYaw), flash);
    }

    private static void prepareStorm(Vector3fc forward, long now) {
        long burst = Atmosphere.burstKey(now);
        if (burst == lastBurst) return;
        lastBurst = burst;
        long seed = burst + 601L;
        stormYaw = (float) Math.atan2(forward.x(), forward.z()) + (Atmosphere.noise(seed + 1) - .5F) * .72F;
        makeStormPath(seed);
        boltCount = 0;
        for (int i = 1; i < STORM_X.length; i++) {
            segment(STORM_X[i - 1], STORM_Y[i - 1], STORM_X[i], STORM_Y[i],
                    1F - .028F * i, .0023F - .00011F * i);
        }
        branch(seed + 23, 2, -1, 4);
        branch(seed + 43, 4, 1, 5);
        branch(seed + 71, 6, -1, 3);
    }

    private static void segment(float ax, float ay, float bx, float by, float intensity, float width) {
        int i = boltCount++;
        BOLT_LINES[i * 4] = ax;
        BOLT_LINES[i * 4 + 1] = ay;
        BOLT_LINES[i * 4 + 2] = bx;
        BOLT_LINES[i * 4 + 3] = by;
        BOLT_SHAPE[i * 2] = intensity;
        BOLT_SHAPE[i * 2 + 1] = width;
    }

    private static void renderStorm(VertexConsumer out, Vector3fc forward, float distance, long now, float flash) {
        prepareStorm(forward, now);
        if (!plane(forward, stormYaw, .47F, distance)) return;
        disc(out, 0, .07F, .05F, .36F, .17F,
                Atmosphere.alpha(flash * 42F, 0xA8C9FF), 0x00A8C9FF);

        for (int i = 0; i < boltCount; i++) {
            electricLine(out, BOLT_LINES[i * 4], BOLT_LINES[i * 4 + 1], BOLT_LINES[i * 4 + 2],
                    BOLT_LINES[i * 4 + 3], flash * BOLT_SHAPE[i * 2], BOLT_SHAPE[i * 2 + 1]);
        }
    }

    private static void makeStormPath(long seed) {
        float direction = Atmosphere.noise(seed + 4) - .5F;
        STORM_X[0] = -.20F * direction;
        STORM_Y[0] = .16F;
        for (int i = 1; i < STORM_X.length; i++) {
            STORM_X[i] = STORM_X[i - 1] + .028F * direction + signedNoise(seed + 30L * i) * .047F;
            STORM_Y[i] = STORM_Y[i - 1] - .012F - Atmosphere.noise(seed + 17L * i + 61) * .020F;
        }
    }

    private static void branch(long seed, int from, int side, int segments) {
        float x = STORM_X[from];
        float y = STORM_Y[from];
        for (int i = 1; i <= segments; i++) {
            float nextX = x + side * (.025F + Atmosphere.noise(seed + 7L * i) * .026F);
            float nextY = y - .022F + signedNoise(seed + 11L * i) * .030F;
            float taper = 1F - i / (segments + 1F);
            segment(x, y, nextX, nextY, .31F + taper * .46F, .00135F * taper + .00032F);
            x = nextX;
            y = nextY;
        }
    }

    private static void electricLine(VertexConsumer out, float ax, float ay, float bx, float by, float flash, float width) {
        line(out, ax, ay, bx, by, .015F, width * 4.8F, Atmosphere.alpha(flash * 48, 0x658FF6));
        line(out, ax, ay, bx, by, .010F, width * 2F, Atmosphere.alpha(flash * 103, 0xAACCFF));
        line(out, ax, ay, bx, by, .009F, width, Atmosphere.alpha(flash * 235, 0xF2F7FF));
    }

    private static void renderCosmos(VertexConsumer out, Vector3fc forward, float distance, long now, float fade) {
        float density = Atmosphere.detail(Atmosphere.Mode.COSMIC_SKY);
        if (fade < .01F || density < .01F) return;
        double phase = (now % 30_000_000_000L) / 30_000_000_000D * Math.TAU;
        if (plane(forward, .36F, .44F, distance)) {
            disc(out, -.13F, .035F, .08F, .43F, .20F, Atmosphere.alpha(fade * 49F, 0x9B3FD0), 0x009B3FD0);
            disc(out, .16F, .11F, .075F, .34F, .15F, Atmosphere.alpha(fade * 44F, 0x3588CE), 0x003588CE);
            disc(out, .02F, .02F, .07F, .44F, .087F, Atmosphere.alpha(fade * 47F, 0xFFB2F6), 0x00FFB2F6);
        }
        if (plane(forward, 1.18F, .50F, distance)) {
            planet(out, fade, (float) Math.sin(phase) * .002F);
        }
        if (plane(forward, 4.02F, .37F, distance)) {
            disc(out, 0, 0, .016F, .071F, .071F, Atmosphere.alpha(fade * 50F, 0x79BFFF), 0x0079BFFF);
            disc(out, 0, 0, .009F, .043F, .043F, Atmosphere.alpha(fade * 218F, 0xC2EBFD),
                    Atmosphere.alpha(fade * 186F, 0x4F6FA5));
            disc(out, -.014F, .009F, .003F, .038F, .038F, Atmosphere.alpha(fade * 220F, 0x201536), 0x001B1D32);
        }

        int count = Math.round(STARS.length * density);
        for (int i = 0; i < count; i++) {
            Star star = STARS[i];
            if (!plane(forward, star.yaw(), star.elevation(), distance)) continue;
            float shimmer = (float) (.72 + .28 * Math.sin(phase * (i % 3 + 1) + star.phase()));
            float size = star.size();
            int tint = i % 3 == 0 ? 0xBFD9FF : i % 3 == 1 ? 0xFFD2FC : 0xF8F9FF;
            int center = Atmosphere.alpha(fade * shimmer * 216F, tint);
            int edge = tint & 0xFFFFFF;
            vertex(out, 0, size, 0, edge);
            vertex(out, -size, 0, 0, edge);
            vertex(out, 0, 0, 0, center);
            vertex(out, size, 0, 0, edge);
            vertex(out, 0, -size, 0, edge);
            vertex(out, size, 0, 0, edge);
            vertex(out, 0, 0, 0, center);
            vertex(out, -size, 0, 0, edge);
        }
    }

    private static void planet(VertexConsumer out, float fade, float drift) {
        disc(out, 0, drift, .020F, .142F, .144F, Atmosphere.alpha(fade * 54F, 0x98BCFF), 0x0098BCFF);
        ring(out, drift, fade, 0, SEGMENTS / 2, .015F);
        for (int i = 0; i < SEGMENTS; i++) {
            int next = (i + 1) % SEGMENTS;
            int rim = planetRim(i, fade);
            int nextRim = planetRim(next, fade);
            vertex(out, -.033F, drift + .025F, .005F, Atmosphere.alpha(fade * 247F, 0xFFF6D4));
            vertex(out, COS[i] * .075F, drift + SIN[i] * .075F, .005F, rim);
            vertex(out, COS[next] * .075F, drift + SIN[next] * .075F, .005F, nextRim);
            vertex(out, COS[next] * .075F, drift + SIN[next] * .075F, .005F, nextRim);
        }
        for (int band = 0; band < 4; band++) {
            float y = -.033F + band * .018F;
            float x = (float) Math.sqrt(.075F * .075F - y * y) * .92F;
            int stripe = Atmosphere.alpha(fade * (band % 2 == 0 ? 54F : 34F), 0xC3A8D9);
            line(out, -x, y + drift, x, y + drift - .005F, 0F, .0017F + band * .00038F, stripe);
        }
        ring(out, drift, fade, SEGMENTS / 2, SEGMENTS, -.003F);
    }

    private static int planetRim(int i, float fade) {
        float light = Mth.clamp((-.77F * COS[i] + .62F * SIN[i]) * .5F + .5F, 0F, 1F);
        return Atmosphere.alpha(fade * 231F, ARGB.srgbLerp(light, 0xFF493B72, 0xFFEAC092));
    }

    private static void ring(VertexConsumer out, float drift, float fade, int from, int until, float depth) {
        int innerGlow = Atmosphere.alpha(fade * 68F, 0xA4A3DE);
        int outerGlow = 0x00DBADFE;
        int innerBand = Atmosphere.alpha(fade * 89F, 0xDCD1FF);
        int outerBand = Atmosphere.alpha(fade * 153F, 0xF2D2F9);
        for (int i = from; i < until; i++) {
            int next = (i + 1) % SEGMENTS;
            ringVertex(out, i, drift, depth, .088F, innerGlow);
            ringVertex(out, i, drift, depth, .136F, outerGlow);
            ringVertex(out, next, drift, depth, .136F, outerGlow);
            ringVertex(out, next, drift, depth, .088F, innerGlow);
            ringVertex(out, i, drift, depth, .100F, innerBand);
            ringVertex(out, i, drift, depth, .112F, outerBand);
            ringVertex(out, next, drift, depth, .112F, outerBand);
            ringVertex(out, next, drift, depth, .100F, innerBand);
        }
    }

    private static void ringVertex(VertexConsumer out, int i, float drift, float depth, float radius, int color) {
        float x = COS[i] * radius;
        vertex(out, x, drift + (SIN[i] * .32F - COS[i] * .21F) * radius, depth, color);
    }

    private static void renderSunset(VertexConsumer out, Vector3fc forward, float distance, long now, float fade) {
        float evening = Atmosphere.sunsetPhase(now);
        if (!plane(forward, -(float) Math.PI / 2F, .095F, distance)) return;
        int blush = ARGB.srgbLerp(evening, 0xFFFEB168, 0xFFF47B96);
        disc(out, 0, -.08F, .045F, .74F, .25F, Atmosphere.alpha(fade * 63F, blush), blush & 0xFFFFFF);
        disc(out, -.18F + evening * .13F, .12F, .042F, .58F, .016F,
                Atmosphere.alpha(fade * 96F, 0xFFC2A2), 0x00FFC2A2);
        disc(out, .20F - evening * .13F, .18F, .040F, .41F, .013F,
                Atmosphere.alpha(fade * 64F, 0xDCA5D4), 0x00DCA5D4);
        disc(out, -.016F, .07F, .040F, .45F, .009F,
                Atmosphere.alpha(fade * 65F, 0xFFDA9F), 0x00FFDA9F);
    }

    private static boolean plane(Vector3fc forward, float yaw, float elevation, float distance) {
        float horizontal = (float) Math.cos(elevation);
        float x = (float) Math.sin(yaw) * horizontal;
        float y = (float) Math.sin(elevation);
        float z = (float) Math.cos(yaw) * horizontal;
        if (forward.x() * x + forward.y() * y + forward.z() * z < .05F) return false;
        POSE.translation(distance * x, distance * y, distance * z)
                .rotateY(yaw).rotateX(-elevation).scale(distance);
        return true;
    }

    private static void disc(VertexConsumer out, float x, float y, float depth, float width, float height,
                             int center, int edge) {
        for (int i = 0; i < SEGMENTS; i++) {
            int next = (i + 1) % SEGMENTS;
            float nextX = x + COS[next] * width;
            float nextY = y + SIN[next] * height;
            vertex(out, x, y, depth, center);
            vertex(out, x + COS[i] * width, y + SIN[i] * height, depth, edge);
            vertex(out, nextX, nextY, depth, edge);
            vertex(out, nextX, nextY, depth, edge);
        }
    }

    private static void line(VertexConsumer out, float ax, float ay, float bx, float by,
                             float depth, float width, int color) {
        float x = bx - ax;
        float y = by - ay;
        float length = (float) Math.sqrt(x * x + y * y);
        if (length < .00001F) return;
        float dx = -y * width / length;
        float dy = x * width / length;
        vertex(out, ax + dx, ay + dy, depth, color);
        vertex(out, ax - dx, ay - dy, depth, color);
        vertex(out, bx - dx, by - dy, depth, color);
        vertex(out, bx + dx, by + dy, depth, color);
    }

    private static void vertex(VertexConsumer out, float x, float y, float z, int color) {
        out.addVertex(POSE, x, y, z).setColor(color);
    }

    private static float angle(long seed) { return Atmosphere.noise(seed) * (float) Math.TAU; }
    private static float signedNoise(long seed) { return Atmosphere.noise(seed) * 2F - 1F; }

    private record Star(float yaw, float elevation, float size, float phase) {}
}
