package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Matrix3f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

import java.util.function.Consumer;

/** OpenGL mesh renderer for Dash's private scenes and render-to-texture views. */
public final class Dash3DRenderer implements AutoCloseable {
    private final DashRenderPipeline pipeline = new DashRenderPipeline();
    private final DashShaderManager shaders = new DashShaderManager();
    private final DashMaterialManager materials = new DashMaterialManager();
    private final DashLightingManager lighting = new DashLightingManager();
    private final Matrix3f normals = new Matrix3f();

    public static boolean available() {
        return RenderSystem.isOnRenderThread() && RenderSystem.getDevice() instanceof GlDevice;
    }

    /** Link shaders and prepare the built-in material before drawing the first screen frame. */
    public void prepare() {
        if (!available()) {
            throw new IllegalStateException("Dash 3D requires an OpenGL render context");
        }
        pipeline.prepare();
        shaders.material();
        materials.rippled();
    }

    public DashFramebuffer render(int width, int height, Consumer<Dash3DRenderer> commands) {
        return render(width, height, DashPostProcessing.Settings.NONE, commands);
    }

    public DashFramebuffer render(int width, int height, DashPostProcessing.Settings settings,
                                  Consumer<Dash3DRenderer> commands) {
        if (!available()) {
            throw new IllegalStateException("Dash 3D requires an OpenGL render context");
        }
        return pipeline.render(width, height, settings, () -> commands.accept(this));
    }

    public DashMaterialManager materials() {
        return materials;
    }

    public DashLightingManager lighting() {
        return lighting;
    }

    /** Draw opaque meshes before translucent meshes. Translucent meshes are composited in submission order. */
    public void draw(DashMesh mesh, DashMesh.Mode mode, DashCamera camera, Matrix4fc model, DashMaterial material) {
        if (!pipeline.rendering()) {
            throw new IllegalStateException("Meshes must be drawn inside a Dash 3D render pass");
        }
        if ((material.argb() >>> 24) == 0) {
            return;
        }
        DashShader shader = shaders.material();
        shader.bind();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var matrix = stack.mallocFloat(16);
            GL33C.glUniformMatrix4fv(shader.uniform("ViewProjection"), false, camera.viewProjection().get(matrix));
            GL33C.glUniformMatrix4fv(shader.uniform("Model"), false, model.get(matrix));
            GL33C.glUniformMatrix3fv(shader.uniform("NormalModel"), false, model.normal(normals).get(stack.mallocFloat(9)));
        }
        var cameraPosition = camera.position();
        GL33C.glUniform3f(shader.uniform("Eye"), cameraPosition.x(), cameraPosition.y(), cameraPosition.z());
        DashLightingManager.color(shader.uniform("Albedo"), material.argb(), 1);
        GL33C.glUniform1f(shader.uniform("Opacity"), (material.argb() >>> 24) / 255F);
        GL33C.glUniform1f(shader.uniform("Reflectivity"), material.reflectivity());
        GL33C.glUniform1f(shader.uniform("Gloss"), material.gloss());
        GL33C.glUniform1f(shader.uniform("Emission"), material.emission());
        GL33C.glUniform1i(shader.uniform("Unlit"), material.unlit() ? 1 : 0);
        boolean wire = mode == DashMesh.Mode.LINES;
        GL33C.glUniform1f(shader.uniform("DepthBias"), wire ? -0.0004F : 0);
        GlStateManager._depthMask(!wire && !material.translucent());
        lighting.bind(shader);

        boolean useNormalMap = material.normalTexture() > 0 && !material.unlit() && !wire;
        GL33C.glUniform1f(shader.uniform("NormalStrength"), useNormalMap ? material.normalStrength() : 0);
        GL33C.glUniform1i(shader.uniform("NormalMap"), 1);
        if (useNormalMap) {
            GlStateManager._activeTexture(GL33C.GL_TEXTURE1);
            GL33C.glBindSampler(1, 0);
            GlStateManager._bindTexture(material.normalTexture());
        }
        mesh.draw(mode);
    }

    @Override
    public void close() {
        pipeline.close();
        shaders.close();
        materials.close();
    }
}
