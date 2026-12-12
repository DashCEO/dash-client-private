package com.dash.client.client.render.threed;

/** Surface parameters. The optional normal texture is an OpenGL 2D texture owned by its caller. */
public record DashMaterial(
        int argb, float reflectivity, float gloss, float emission, boolean unlit,
        int normalTexture, float normalStrength
) {
    private static final DashMaterial SOLID = new DashMaterial(0xFF8F7CEC, 0.55F, 42F, 0.06F, false, 0, 0);
    private static final DashMaterial WIRE = new DashMaterial(0xFFD6CAFF, 0, 1, 0, true, 0, 0);

    public DashMaterial {
        if (!(reflectivity >= 0 && reflectivity <= 1 && gloss >= 1 && gloss <= 512
                && emission >= 0 && emission <= 4 && normalStrength >= 0 && normalStrength <= 2)
                || normalTexture < 0) {
            throw new IllegalArgumentException("Invalid material parameters");
        }
    }

    public static DashMaterial solid() {
        return SOLID;
    }

    public static DashMaterial wireframe() {
        return WIRE;
    }

    public DashMaterial withColor(int color) {
        return new DashMaterial(color, reflectivity, gloss, emission, unlit, normalTexture, normalStrength);
    }

    public DashMaterial withNormalMap(int texture, float strength) {
        return new DashMaterial(argb, reflectivity, gloss, emission, unlit, texture, strength);
    }

    public boolean translucent() {
        return (argb >>> 24) < 255;
    }
}
