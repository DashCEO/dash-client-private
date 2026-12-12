package com.dash.client.client;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.joml.Vector3fc;

final class TargetEspGlow implements TargetEspEffects.Sink {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("dash-client", "core/target_esp_glow");
    private static final RenderType GLOW = renderType("target_esp_glow", new BlendFunction(
            SourceFactor.SRC_ALPHA, DestFactor.ONE, SourceFactor.ZERO, DestFactor.ONE));
    private static final RenderType SHADOW = renderType("target_esp_shadow", BlendFunction.TRANSLUCENT);

    private final WorldRenderContext context;
    private final Vector3fc left;
    private final Vector3fc up;
    private VertexConsumer vertices;
    private float originX;
    private float originY;
    private float originZ;
    private float alpha;
    private float transition = 1F;
    private boolean appearing;
    private int color;

    TargetEspGlow(WorldRenderContext context, Camera camera) {
        this.context = context;
        left = camera.leftVector();
        up = camera.upVector();
    }

    void anchor(float x, float y, float z, int argb, float visibility, float glowStrength) {
        originX = x;
        originY = y;
        originZ = z;
        color = saturated(argb, 1.2F) & 0xFFFFFF;
        alpha = visibility * (argb >>> 24) / 255F * glowStrength;
        vertices = null;
    }

    void reveal(float transition, boolean appearing) {
        this.transition = transition;
        this.appearing = appearing;
    }

    @Override
    public float visibility(float progress) {
        final float fadeWidth = .18F;
        float sweep = appearing ? (1F + fadeWidth) * transition - progress
                : progress - ((1F - transition) * (1F + fadeWidth) - fadeWidth);
        return Mth.clamp(sweep / fadeWidth, 0F, 1F);
    }

    @Override
    public void point(float x, float y, float z, float radius, float opacity) {
        int light = packColor(opacity);
        if ((light >>> 24) == 0 || radius <= 0) return;

        float size = radius;
        float leftX = left.x() * size;
        float leftY = left.y() * size;
        float leftZ = left.z() * size;
        float upX = up.x() * size;
        float upY = up.y() * size;
        float upZ = up.z() * size;
        VertexConsumer out = buffer();
        vertex(out, x - leftX - upX, y - leftY - upY, z - leftZ - upZ, -1, -1, light);
        vertex(out, x + leftX - upX, y + leftY - upY, z + leftZ - upZ, 1, -1, light);
        vertex(out, x + leftX + upX, y + leftY + upY, z + leftZ + upZ, 1, 1, light);
        vertex(out, x - leftX + upX, y - leftY + upY, z - leftZ + upZ, -1, 1, light);
    }

    @Override
    public void segment(float ax, float ay, float az, float bx, float by, float bz,
                        float width, float fromOpacity, float toOpacity) {
        int from = packColor(fromOpacity);
        int to = packColor(toOpacity);
        if (((from | to) >>> 24) == 0 || width <= 0) return;

        float dx = bx - ax;
        float dy = by - ay;
        float dz = bz - az;
        float midpointX = (ax + bx) * .5F;
        float midpointY = (ay + by) * .5F;
        float midpointZ = (az + bz) * .5F;
        float viewX = midpointX + originX;
        float viewY = midpointY + originY;
        float viewZ = midpointZ + originZ;
        float sideX = dy * viewZ - dz * viewY;
        float sideY = dz * viewX - dx * viewZ;
        float sideZ = dx * viewY - dy * viewX;
        float lengthSquared = sideX * sideX + sideY * sideY + sideZ * sideZ;
        if (lengthSquared < 1.0E-8F) {
            point(midpointX, midpointY, midpointZ, width, Math.max(fromOpacity, toOpacity));
            return;
        }

        float scale = width / (float) Math.sqrt(lengthSquared);
        sideX *= scale;
        sideY *= scale;
        sideZ *= scale;
        VertexConsumer out = buffer();
        // The second UV stays outside the point's UV range and selects the ribbon profile.
        vertex(out, ax - sideX, ay - sideY, az - sideZ, -1, 2, from);
        vertex(out, bx - sideX, by - sideY, bz - sideZ, -1, 2, to);
        vertex(out, bx + sideX, by + sideY, bz + sideZ, 1, 2, to);
        vertex(out, ax + sideX, ay + sideY, az + sideZ, 1, 2, from);
    }

    private VertexConsumer buffer() {
        if (vertices == null) vertices = context.consumers().getBuffer(isDark(color) ? SHADOW : GLOW);
        return vertices;
    }

    private int packColor(float opacity) {
        return ((int) (Mth.clamp(opacity * alpha, 0F, 1F) * 255F) << 24) | color;
    }

    private void vertex(VertexConsumer out, float x, float y, float z, float u, float v, int argb) {
        out.addVertex(originX + x, originY + y, originZ + z).setUv(u, v).setColor(argb);
    }

    private static boolean isDark(int color) {
        return Math.max((color >>> 16) & 255, Math.max((color >>> 8) & 255, color & 255)) < 40;
    }

    // The donor increases HSL saturation, while preserving lightness and hue.
    private static int saturated(int color, float multiplier) {
        float red = ((color >>> 16) & 255) / 255F;
        float green = ((color >>> 8) & 255) / 255F;
        float blue = (color & 255) / 255F;
        float max = Math.max(red, Math.max(green, blue));
        float min = Math.min(red, Math.min(green, blue));
        if (max == min) return color;
        float difference = max - min;
        float lightness = (max + min) * .5F;
        float saturation = lightness > .5F ? difference / (2F - max - min) : difference / (max + min);
        saturation = Mth.clamp(saturation * multiplier, 0F, 1F);
        float hue;
        if (max == red) hue = (green - blue) / difference + (green < blue ? 6F : 0F);
        else if (max == green) hue = (blue - red) / difference + 2F;
        else hue = (red - green) / difference + 4F;
        hue /= 6F;
        float upper = lightness < .5F ? lightness * (1F + saturation) : lightness + saturation - lightness * saturation;
        float lower = 2F * lightness - upper;
        return (color & 0xFF000000) | Math.round(hueChannel(lower, upper, hue + 1F / 3F) * 255F) << 16
                | Math.round(hueChannel(lower, upper, hue) * 255F) << 8
                | Math.round(hueChannel(lower, upper, hue - 1F / 3F) * 255F);
    }

    private static float hueChannel(float lower, float upper, float hue) {
        if (hue < 0) hue++;
        if (hue > 1) hue--;
        if (hue < 1F / 6F) return lower + (upper - lower) * 6F * hue;
        if (hue < .5F) return upper;
        return hue < 2F / 3F ? lower + (upper - lower) * (2F / 3F - hue) * 6F : lower;
    }
    private static RenderType renderType(String name, BlendFunction blend) {
        RenderPipeline pipeline = RenderPipelines.register(RenderPipeline.builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("dash-client", "pipeline/" + name))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
                .withCull(false)
                .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
                .withDepthWrite(false)
                .withBlend(blend)
                .build());
        return RenderType.create(name, RenderSetup.builder(pipeline).bufferSize(64 * 1024).createRenderSetup());
    }
}
