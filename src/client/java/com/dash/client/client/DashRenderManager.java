package com.dash.client.client;

import com.dash.client.DashClient;
import com.dash.client.client.render.DashFontManager;
import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.sky.DashSkyRenderer;
import com.dash.client.client.render.threed.Dash3DRenderer;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashGlState;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.glintwein.Glintwein;
import net.glintwein.ui.GlobalUIState;
import net.glintwein.ui.render.command.Context;
import net.glintwein.ui.render.texture.AtlasPacker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL33C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class DashRenderManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("Dash/Glintwein");
    private static final int GUTTER = 1;
    private static final int MAX_PAGES = 4;
    static final DashFontManager FONTS = new DashFontManager();
    private static final List<Page> pages = new ArrayList<>();
    private static volatile boolean refreshAssets = true;
    private static volatile boolean stopping;
    private static boolean initialized;
    private static int frameWidth;
    private static int frameHeight;
    private static int activePages;
    private static Dash3DRenderer renderer3D;

    private DashRenderManager() {}

    static void register() {
        DashGraphicsSettings.load();
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloader(DashClient.id("glintwein_ui"),
                (ResourceManagerReloadListener) resources -> refreshAssets = true);
        ClientLifecycleEvents.CLIENT_STOPPING.register(DashRenderManager::close);
    }

    static Dash3DRenderer renderer3D() {
        if (stopping || SaveMode.isPaused() || !Dash3DRenderer.available()) {
            return null;
        }
        if (renderer3D == null) {
            renderer3D = new Dash3DRenderer();
        }
        return renderer3D;
    }

    static void release3D() {
        if (renderer3D != null) {
            renderer3D.close();
            renderer3D = null;
        }
    }

    static boolean ready() {
        if (stopping || SaveMode.isPaused() || Glintwein.instance == null || !RenderSystem.isOnRenderThread()
                || !(RenderSystem.getDevice() instanceof GlDevice)) {
            return false;
        }
        if (refreshAssets && activePages == 0) {
            refreshAssets = false;
            reloadAssets();
            if (!initialized) {
                initialized = true;
                LOGGER.info("Dash UI connected to the Glintwein OpenGL renderer");
            }
        }
        return true;
    }

    private static void reloadAssets() {
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int unpackBuffer = GL11.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        try {
            // Glintwein uploads from CPU buffers, not offsets into Minecraft's unpack buffer.
            GlStateManager._glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            var resources = Minecraft.getInstance().getResourceManager();
            FONTS.reload(resources);
            DashIconManager.load(resources);
        } catch (IOException | RuntimeException error) {
            LOGGER.error("Could not load the Lucide icon atlas", error);
        } finally {
            GlStateManager._glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
            GlStateManager._bindTexture(texture != 0 && GL11.glIsTexture(texture) ? texture : 0);
            GlStateManager._activeTexture(activeTexture);
        }
    }

    /**
     * Reserve a tile and submit its premultiplied image to the normal Minecraft GUI render list.
     * Minecraft applies the current transform, clip, and order to that image at submission.
     */
    static boolean submit(GuiGraphics graphics, int x, int y, int width, int height,
                          Consumer<Context> command) {
        if (width <= 0 || height <= 0 || !ready()) {
            return false;
        }

        var window = Minecraft.getInstance().getWindow();
        int screenWidth = window.getWidth();
        int screenHeight = window.getHeight();
        if (screenWidth <= 0 || screenHeight <= 0) {
            return false;
        }
        if (activePages == 0 && (screenWidth != frameWidth || screenHeight != frameHeight)) {
            releasePages();
            frameWidth = screenWidth;
            frameHeight = screenHeight;
        }

        var pose = graphics.pose();
        float guiScale = window.getGuiScale();
        int pixelWidth = Math.max(1, (int) Math.ceil(width * guiScale * Math.hypot(pose.m00(), pose.m01())));
        int pixelHeight = Math.max(1, (int) Math.ceil(height * guiScale * Math.hypot(pose.m10(), pose.m11())));
        int tileWidth = pixelWidth + GUTTER * 2;
        int tileHeight = pixelHeight + GUTTER * 2;
        if (tileWidth > frameWidth || tileHeight > frameHeight) {
            return false;
        }

        for (int i = 0; i < MAX_PAGES; i++) {
            if (i == pages.size()) {
                pages.add(new Page(frameWidth, frameHeight));
            }
            Page page = pages.get(i);
            AtlasPacker.Rect tile = page.packer.insert(tileWidth, tileHeight);
            if (tile == null) {
                continue;
            }
            activePages = Math.max(activePages, i + 1);
            int left = tile.left + GUTTER;
            int top = tile.top + GUTTER;
            Context context = page.context;
            context.pose().translation(left, top)
                    .scale((float) pixelWidth / width, (float) pixelHeight / height).translate(-x, -y);
            command.accept(context);
            page.target.blitRegion(graphics, x, y, width, height, left, top, pixelWidth, pixelHeight);
            return true;
        }
        return false;
    }

    /** Flush recorded tiles before Minecraft starts preparing and drawing the GUI. */
    public static void flush() {
        if (stopping || activePages == 0) {
            return;
        }
        try (DashGlState state = DashGlState.capture()) {
            GlobalUIState.updateUIScale();
            for (int i = 0; i < activePages; i++) {
                Page page = pages.get(i);
                page.target.clear(0, 0, 0, 0);
                page.context.execute();
            }
        } finally {
            for (int i = 0; i < activePages; i++) {
                Page page = pages.get(i);
                page.context.reset();
                page.packer.reset();
            }
            activePages = 0;
        }
    }

    private static void releasePages() {
        for (Page page : pages) {
            page.context.reset();
            page.target.close();
        }
        pages.clear();
        activePages = 0;
    }

    static boolean ownsCurrentContext(Minecraft client) {
        return RenderSystem.isOnRenderThread() && client.getWindow() != null
                && client.getWindow().handle() != 0L
                && GLFW.glfwGetCurrentContext() == client.getWindow().handle();
    }

    private static void close(Minecraft client) {
        if (stopping) return;
        stopping = true;
        DashConfigSession.saveOnExit("graphics", DashGraphicsSettings::save);
        // A shutdown callback can outlive the window. Never delete GL objects on a foreign context.
        if (!ownsCurrentContext(client)) {
            LOGGER.warn("Skipping Dash GL teardown without the Minecraft OpenGL context");
            return;
        }
        if (client.screen instanceof DashFourDimensionalScreen lab) {
            lab.releaseGeometry();
        }
        DashSkyRenderer.shutdown();
        release3D();
        releasePages();
        DashIconManager.close();
        FONTS.close();
    }

    private static final class Page {
        final AtlasPacker packer;
        final DashFramebuffer target = new DashFramebuffer("Dash Glintwein UI", false);
        final Context context = new Context();

        Page(int width, int height) {
            packer = new AtlasPacker(width, height);
            target.resize(width, height);
        }
    }
}
