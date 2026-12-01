package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.function.Supplier;
import com.dash.client.DashClient;
import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.fourd.Dash4DRenderer;
import com.dash.client.client.render.fourd.Dash4DRenderer.Plane;
import com.dash.client.client.render.fourd.Dash4DRenderer.Shape;
import com.dash.client.client.render.threed.Dash3DRenderer;
import com.dash.client.client.render.threed.DashCamera;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashMaterial;
import com.dash.client.client.render.threed.DashMesh;
import com.dash.client.client.render.threed.DashPostProcessing;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;

/** Interactive perspective projection of regular four-dimensional polytopes. */
final class DashFourDimensionalScreen extends Screen {
    private static final Shape[] SHAPES = Shape.values();
    private static final Plane[] PLANES = Plane.values();
    private static final float[] INITIAL_ANGLES = {0.13F, 0.48F, 0.55F, 0.12F, 0.30F, -0.34F};
    private static final int PREVIEW_LIMIT = 1536;
    private static final int TEXT = 0xFFEDE9F6;
    private static final int MUTED = 0xFFB4A9C5;
    private static final int EDGE = 0xFF423953;
    private static final DashPostProcessing.Settings SOFT = new DashPostProcessing.Settings(2.2F, 0, 1);
    private static final DashPostProcessing.Settings GLOW = new DashPostProcessing.Settings(0, 0.8F, 1);

    private final Screen parent;
    private final Dash4DRenderer projection = new Dash4DRenderer();
    private final float[] angles = INITIAL_ANGLES.clone();
    private final Matrix4f model = new Matrix4f();
    private final DashMaterial wireMaterial = DashMaterial.wireframe();
    private Shape shape = Shape.TESSERACT;
    private Plane plane = Plane.XW;
    private boolean solid;
    private boolean animated = true;
    private boolean perspective = true;
    private boolean dragging;
    private boolean dirty = true;
    private boolean topologyDirty = true;
    private boolean failed;
    private int effect = 1;
    private float yaw;
    private float pitch;
    private float zoom = 1.65F;
    private float distance4D = 3.2F;
    private long renderedAt;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int viewX;
    private int viewY;
    private int viewWidth;
    private int viewHeight;
    private int atlasWidth;
    private int atlasHeight;
    private DashCamera camera;
    private DashPostProcessing.Settings renderedEffect;
    private DashMesh mesh;
    private DashFramebuffer output;
    private float[] vertices;
    private int[] edges;
    private float[] solidPositions;
    private float[] solidNormals;
    private float[] solidUvs;
    private int[] triangles;

    DashFourDimensionalScreen(Screen parent) {
        super(Component.literal(text("Лабораторія 4D", "Лаборатория 4D", "4D Lab")));
        this.parent = parent;
        allocateGeometry();
    }

    @Override
    protected void init() {
        panelWidth = Math.min(472, width - 12);
        panelHeight = Math.min(302, height - 12);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        viewX = left + 10;
        viewY = top + 36;
        viewWidth = panelWidth - 20;
        viewHeight = panelHeight - 115;
        int controlsY = viewY + viewHeight + 20;
        int columnWidth = (viewWidth - 8) / 3;
        button(0, 0, controlsY, columnWidth, () -> shape.label(), () -> {
            shape = SHAPES[(shape.ordinal() + 1) % SHAPES.length];
            allocateGeometry();
        });
        button(1, 0, controlsY, columnWidth, () -> plane.name(), () ->
                plane = PLANES[(plane.ordinal() + 1) % PLANES.length]);
        button(2, 0, controlsY, columnWidth, () -> solid ? text("Грані", "Грани", "Solid")
                : text("Каркас", "Каркас", "Wireframe"), () -> {
                    solid = !solid;
                    topologyDirty = true;
                });
        button(0, 1, controlsY, columnWidth, () -> perspective ? text("Перспектива", "Перспектива", "Perspective")
                : text("Ортографія", "Ортография", "Orthographic"), () -> perspective = !perspective);
        button(1, 1, controlsY, columnWidth, () -> switch (effect) {
            case 1 -> text("Світіння", "Свечение", "Glow");
            case 2 -> text("Розмиття", "Размытие", "Blur");
            default -> text("Без ефекту", "Без эффекта", "No effect");
        }, () -> effect = (effect + 1) % 3);
        button(2, 1, controlsY, columnWidth, () -> animated ? text("Пауза", "Пауза", "Pause")
                : text("Відтворити", "Продолжить", "Play"), () -> animated = !animated);
        addRenderableWidget(DashButton.create(Component.literal(text("Назад", "Назад", "Back")), button -> onClose())
                .bounds(left + panelWidth - 68, top + 8, 58, 19).build());
        Dash3DRenderer renderer = DashRenderManager.renderer3D();
        if (renderer != null && !failed) {
            try {
                renderer.prepare();
            } catch (RuntimeException error) {
                failPreview(error);
            }
        }
        dirty = true;
    }

    private void button(int column, int row, int y, int width, Supplier<String> name, Runnable action) {
        addRenderableWidget(DashButton.create(Component.literal(name.get()), clicked -> {
            action.run();
            dirty = true;
            clicked.setMessage(Component.literal(name.get()));
        }).bounds(viewX + column * (width + 4), y + row * 22, width, 19).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (Dash2DRenderer.backdropBlur(DashAppearance.blur()) && minecraft.level != null) {
            renderBlurredBackground(graphics);
        }
        graphics.fill(0, 0, width, height, 0xBD080A13);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int accent = DashAppearance.menuAccent();
        Dash2DRenderer.shadow(graphics, left, top, panelWidth, panelHeight, 10, 9, 0xC4000000);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 10, EDGE, 0xFF12101A);
        DashDashboardIcons.draw(graphics, DashDashboardScreen.Icon.GRID, left + 11, top + 12, accent);
        DashUIRenderer.drawHeading(graphics, font, title.getString(), left + 26, top + 12, TEXT, 1);
        String cameraPath = "4D " + plane.name() + "  >  3D  >  2D";
        DashUIRenderer.drawString(graphics, font, cameraPath, left + 11, top + 25, MUTED, false);

        Dash2DRenderer.gradient(graphics, viewX, viewY, viewWidth, viewHeight, 8,
                0xFF242244, 0xFF152039, 0xFF130E24, 0xFF1D1831);
        if (viewWidth > 3 && viewHeight > 3) {
            int glowColor = (accent & 0xFFFFFF) | 0x4B000000;
            Dash2DRenderer.glow(graphics, viewX + 3, viewY + 1, viewWidth - 6, 1, 1, 5, glowColor);
            renderProjection(graphics);
        }
        String topology = shape.label() + "   V " + shape.vertexCount() + "   E " + shape.edgeCount()
                + "   F " + shape.faceCount();
        DashUIRenderer.drawString(graphics, font, topology, viewX, viewY + viewHeight + 5, MUTED, false);
        String controls = text("Перетягування · огляд   Колесо · масштаб   Shift + колесо · W",
                "Перетаскивание · обзор   Колесо · масштаб   Shift + колесо · W",
                "Drag · orbit   Wheel · zoom   Shift + wheel · W");
        DashUIRenderer.drawString(graphics, font, DashHud.fit(font, controls, viewWidth),
                viewX, top + panelHeight - 12, MUTED, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderProjection(GuiGraphics graphics) {
        Dash3DRenderer renderer = failed ? null : DashRenderManager.renderer3D();
        if (renderer == null) {
            DashUIRenderer.drawCenteredString(graphics, font,
                    text("3D-перегляд недоступний", "3D-просмотр недоступен", "3D preview unavailable"),
                    viewX + viewWidth / 2, viewY + viewHeight / 2 - 4, TEXT);
            return;
        }
        int width = viewWidth - 2;
        int height = viewHeight - 2;
        var settings = DashGraphicsSettings.current();
        var quality = settings.geometryQuality();
        long frameInterval = 1_000_000_000L / quality.frameRate();
        float density = Math.min(minecraft.getWindow().getGuiScale() * quality.resolutionScale(),
                PREVIEW_LIMIT / (float) Math.max(width, height));
        int renderWidth = Math.max(1, Math.round(width * density));
        int renderHeight = Math.max(1, Math.round(height * density));
        boolean resized = renderWidth != atlasWidth || renderHeight != atlasHeight;
        DashPostProcessing.Settings post = postSettings(settings);
        long now = System.nanoTime();
        if (dirty || resized || output == null || renderedEffect != post
                || animated && now - renderedAt >= frameInterval) {
            float elapsed = renderedAt == 0 ? 0 : Math.min((now - renderedAt) * 1e-9F, 0.10F);
            if (animated) {
                int axis = plane.ordinal();
                angles[axis] = (angles[axis] + elapsed * 0.78F) % ((float) Math.PI * 2F);
            }
            projection.project(shape, angles, distance4D, vertices);
            if (solid) {
                Dash4DRenderer.writeSolid(shape, vertices, solidPositions, solidNormals, solidUvs, triangles);
            }
            if (resized || dirty || camera == null) {
                float aspect = width / (float) height;
                camera = perspective ? DashCamera.perspective(aspect) : DashCamera.orthographic(aspect);
            }
            model.rotationX(pitch).rotateY(yaw).scale(zoom);
            try {
                output = renderer.render(renderWidth, renderHeight, post, this::drawScene);
            } catch (RuntimeException error) {
                failPreview(error);
                return;
            }
            atlasWidth = renderWidth;
            atlasHeight = renderHeight;
            renderedAt = now;
            renderedEffect = post;
            dirty = false;
        }
        graphics.enableScissor(viewX + 1, viewY + 1, viewX + viewWidth - 1, viewY + viewHeight - 1);
        try {
            output.blit(graphics, viewX + 1, viewY + 1, width, height);
        } finally {
            graphics.disableScissor();
        }
    }

    private DashPostProcessing.Settings postSettings(DashGraphicsSettings.Values settings) {
        if (settings.postProcessing()) {
            if (effect == 2) return SOFT;
            if (effect == 1 && settings.bloom()) return GLOW;
        }
        return DashPostProcessing.Settings.NONE;
    }

    private void failPreview(RuntimeException error) {
        failed = true;
        DashClient.LOGGER.error("Could not render the Dash 4D preview", error);
    }

    private void drawScene(Dash3DRenderer renderer) {
        if (mesh == null) {
            mesh = new DashMesh();
            topologyDirty = true;
        }
        if (topologyDirty) {
            mesh.updateIndices(solid ? triangles : edges);
            topologyDirty = false;
        }
        if (solid) {
            mesh.updateVertices(solidPositions, solidNormals, solidUvs);
            renderer.draw(mesh, DashMesh.Mode.TRIANGLES, camera, model, renderer.materials().rippled());
        } else {
            mesh.updateVertices(vertices, null, null);
            renderer.draw(mesh, DashMesh.Mode.LINES, camera, model, wireMaterial);
        }
    }

    private void allocateGeometry() {
        int count = shape.vertexCount();
        int corners = shape.triangleCount() * 3;
        vertices = new float[count * 3];
        edges = shape.edgeIndices();
        solidPositions = new float[corners * 3];
        solidNormals = new float[corners * 3];
        solidUvs = new float[corners * 2];
        triangles = new int[corners];
        topologyDirty = true;
    }

    private boolean inPreview(double x, double y) {
        return x >= viewX && x < viewX + viewWidth && y >= viewY && y < viewY + viewHeight;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0 && inPreview(event.x(), event.y())) {
            dragging = true;
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging && event.button() == 0) {
            yaw = (yaw + (float) dx * 0.017F) % ((float) Math.PI * 2F);
            pitch = Math.clamp(pitch + (float) dy * 0.017F, -1.52F, 1.52F);
            dirty = true;
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging && event.button() == 0) {
            dragging = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (inPreview(x, y)) {
            if (minecraft.hasShiftDown()) {
                distance4D = Math.clamp(distance4D + (float) vertical * 0.20F, 1.35F, 8.0F);
            } else {
                zoom = Math.clamp(zoom * (float) Math.exp(vertical * 0.12), 0.55F, 3.8F);
            }
            dirty = true;
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        releaseGeometry();
        DashRenderManager.release3D();
        super.removed();
    }

    void releaseGeometry() {
        if (mesh != null) {
            mesh.close();
            mesh = null;
        }
        output = null;
    }
}
