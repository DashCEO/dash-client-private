package com.dash.client.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/** In-memory game framebuffer transport. Only the render thread touches the texture. */
final class MirrorVideo implements AutoCloseable {
    private static final int WIDTH = 960, HEIGHT = 540;
    private static final long INTERVAL = 1_000_000_000L / 24;
    private static final byte VIDEO = 2;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Dash mirror JPEG").factory());
    private final AtomicBoolean capturing = new AtomicBoolean();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private final AtomicReference<byte[]> pending = new AtomicReference<>();
    private final AtomicReference<Frame> ready = new AtomicReference<>();
    private final Identifier id = Identifier.fromNamespaceAndPath("dash-client", "mirror/" + UUID.randomUUID());
    private volatile String failure;
    private volatile boolean closed;
    private volatile long lastSent;
    private long nextCapture, lastUpload;
    private BufferedImage encoderImage;
    private volatile DynamicTexture texture;
    private int textureWidth, textureHeight;

    private record Frame(int width, int height, int[] abgr) {}

    String failure() { return failure; }
    long lastSent() { return lastSent; }

    void capture(Minecraft mc, Predicate<byte[]> send) {
        long now = System.nanoTime();
        if (closed || failure != null || (nextCapture != 0 && now - nextCapture < 0)) return;
        var target = mc.getMainRenderTarget();
        if (target.width < 1 || target.height < 1 || target.getColorTexture() == null
                || !capturing.compareAndSet(false, true)) return;
        nextCapture = now + INTERVAL;
        // Minecraft requires the downscale factor to divide both axes exactly.
        int factor = Math.max(1, Math.max(target.width / WIDTH, target.height / HEIGHT));
        while (target.width % factor != 0 || target.height % factor != 0) factor--;
        try {
            Screenshot.takeScreenshot(target, factor, image -> {
                try {
                    worker.execute(() -> {
                        try (image) {
                            if (closed) return;
                            byte[] frame = encode(image);
                            // A full transport queue drops this frame instead of blocking the game.
                            if (!closed && frame.length <= MirrorLink.MAX_FRAME && send.test(frame)) {
                                lastSent = System.nanoTime();
                            }
                        } catch (IOException | RuntimeException e) {
                            if (!closed) failure = "encode";
                        } finally {
                            capturing.set(false);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    image.close();
                    capturing.set(false);
                }
            });
        } catch (RuntimeException e) {
            capturing.set(false);
            failure = "capture";
        }
    }

    private byte[] encode(NativeImage source) throws IOException {
        int sw = source.getWidth(), sh = source.getHeight();
        double scale = Math.min(1.0, Math.min((double) WIDTH / sw, (double) HEIGHT / sh));
        int w = Math.max(1, (int) Math.round(sw * scale)), h = Math.max(1, (int) Math.round(sh * scale));
        BufferedImage rgb = encoderImage;
        if (rgb == null || rgb.getWidth() != w || rgb.getHeight() != h) {
            encoderImage = rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_BGR);
        }
        // The low 24 bits of a native ABGR pixel are already in the order TYPE_INT_BGR expects.
        int[] pixels = ((DataBufferInt) rgb.getRaster().getDataBuffer()).getData();
        try (var resized = sw == w && sh == h ? null : new NativeImage(w, h, false)) {
            if (resized != null) source.resizeSubRectTo(0, 0, sw, sh, resized);
            MemoryUtil.memIntBuffer((resized == null ? source : resized).getPointer(), w * h).get(pixels);
        }
        var bytes = new ByteArrayOutputStream(65_536);
        bytes.write(VIDEO);
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            var params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(0.80f);
            writer.write(null, new IIOImage(rgb, null, null), params);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /** Takes ownership of a frame already authenticated by MirrorLink. Only keep the newest. */
    void accept(byte[] frame) {
        if (closed || failure != null) return;
        if (frame == null || frame.length < 5 || frame.length > MirrorLink.MAX_FRAME || frame[0] != VIDEO
                || frame[1] != (byte) 0xff || frame[2] != (byte) 0xd8
                || frame[frame.length - 2] != (byte) 0xff || frame[frame.length - 1] != (byte) 0xd9) {
            failure = "decode";
            return;
        }
        pending.set(frame);
        if (!decoding.compareAndSet(false, true)) return;
        try {
            worker.execute(this::drain);
        } catch (RejectedExecutionException e) {
            pending.set(null);
            decoding.set(false);
        }
    }

    private void drain() {
        do {
            try {
                byte[] bytes;
                while (!closed && failure == null && (bytes = pending.getAndSet(null)) != null) {
                    Frame frame = decode(bytes);
                    if (!closed) ready.set(frame);
                }
            } catch (IOException | RuntimeException e) {
                if (!closed) failure = "decode";
            } finally {
                decoding.set(false);
            }
            // A new frame may have arrived between the final poll and releasing the worker.
        } while (!closed && failure == null && pending.get() != null && decoding.compareAndSet(false, true));
    }

    private static Frame decode(byte[] bytes) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes, 1, bytes.length - 1))) {
            reader.setInput(in, true, true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            if (w < 1 || h < 1 || w > WIDTH || h > HEIGHT) throw new IOException("Invalid mirror image size");
            var image = reader.read(0);
            int[] pixels = image.getRGB(0, 0, w, h, null, 0, w);
            for (int i = 0; i < pixels.length; i++) {
                pixels[i] = Integer.reverseBytes((pixels[i] << 8) | 0xff);
            }
            return new Frame(w, h, pixels);
        } finally {
            reader.dispose();
        }
    }

    boolean recent() {
        return lastUpload != 0 && System.nanoTime() - lastUpload < 500_000_000L;
    }

    boolean draw(GuiGraphics g, int width, int height) {
        if (closed || failure != null || width < 1 || height < 1) return false;
        try {
            Frame frame = ready.getAndSet(null);
            if (frame != null) {
                if (texture == null || textureWidth != frame.width || textureHeight != frame.height) {
                    releaseTexture();
                    textureWidth = frame.width;
                    textureHeight = frame.height;
                    texture = new DynamicTexture("dash_mirror", textureWidth, textureHeight, false);
                    Minecraft.getInstance().getTextureManager().register(id, texture);
                }
                MemoryUtil.memIntBuffer(texture.getPixels().getPointer(), frame.abgr.length).put(frame.abgr);
                texture.upload();
                lastUpload = System.nanoTime();
            }
            if (texture == null || !recent()) return false;
            double scale = Math.min((double) width / textureWidth, (double) height / textureHeight);
            int w = Math.max(1, (int) Math.round(textureWidth * scale));
            int h = Math.max(1, (int) Math.round(textureHeight * scale));
            int x = (width - w) / 2, y = (height - h) / 2;
            g.fill(0, 0, width, height, 0xff000000);
            g.nextStratum();
            g.blit(id, x, y, x + w, y + h, 0.0f, 1.0f, 0.0f, 1.0f);
            return true;
        } catch (RuntimeException e) {
            failure = "display";
            return false;
        }
    }

    private void releaseTexture() {
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(id);
            texture = null;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        // Allow previously submitted capture tasks to close their NativeImage even on cancellation.
        pending.set(null);
        ready.set(null);
        worker.shutdown();
        if (texture != null) Minecraft.getInstance().execute(this::releaseTexture);
    }
}
