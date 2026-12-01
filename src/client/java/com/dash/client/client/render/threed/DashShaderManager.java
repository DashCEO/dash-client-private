package com.dash.client.client.render.threed;

/** Lazily links the scene material program on the OpenGL render thread. */
public final class DashShaderManager implements AutoCloseable {
    private static final String ROOT = "/assets/dash-client/shaders/threed/";
    private DashShader material;

    DashShader material() {
        if (material == null) {
            material = DashShader.load(ROOT + "material.vert", ROOT + "material.frag");
        }
        return material;
    }

    @Override
    public void close() {
        if (material != null) {
            material.close();
            material = null;
        }
    }
}
