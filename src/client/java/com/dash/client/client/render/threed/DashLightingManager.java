package com.dash.client.client.render.threed;

import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.opengl.GL33C;

/** Scene-wide key light, ambient intensity and distance fog. */
public final class DashLightingManager {
    private final Vector3f lightDirection = new Vector3f(-0.38F, 0.72F, 0.58F).normalize();
    private int lightColor = 0xFFE9E3FF;
    private float brightness = 1.0F;
    private float ambient = 0.31F;
    private int fogColor = 0xFF302445;
    private float fogStart = 7.0F;
    private float fogEnd = 16.0F;

    public void setLight(Vector3fc towardLight, int color, float brightness, float ambient) {
        if (!towardLight.isFinite() || towardLight.lengthSquared() < 1.0e-8F
                || !(brightness >= 0 && brightness <= 8 && ambient >= 0 && ambient <= 1)) {
            throw new IllegalArgumentException("Invalid lighting parameters");
        }
        lightDirection.set(towardLight).normalize();
        lightColor = color;
        this.brightness = brightness;
        this.ambient = ambient;
    }

    public void setFog(float start, float end, int color) {
        if (!(start >= 0 && end > start && Float.isFinite(end))) {
            throw new IllegalArgumentException("Fog must end after it starts");
        }
        fogStart = start;
        fogEnd = end;
        fogColor = color;
    }

    void bind(DashShader shader) {
        GL33C.glUniform3f(shader.uniform("LightDirection"), lightDirection.x, lightDirection.y, lightDirection.z);
        color(shader.uniform("LightColor"), lightColor, brightness);
        GL33C.glUniform1f(shader.uniform("Ambient"), ambient);
        color(shader.uniform("FogColor"), fogColor, 1);
        GL33C.glUniform2f(shader.uniform("FogRange"), fogStart, fogEnd);
    }

    static void color(int location, int argb, float scale) {
        float intensity = scale / 255F;
        GL33C.glUniform3f(location, ((argb >>> 16) & 255) * intensity,
                ((argb >>> 8) & 255) * intensity, (argb & 255) * intensity);
    }
}
