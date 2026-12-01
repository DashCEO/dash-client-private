package com.dash.client.client.render;

import com.dash.client.DashClient;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.Map;
import net.glintwein.ui.render.font.GigaFont;
import net.glintwein.ui.render.font.MsdfModel;
import net.glintwein.util.ResourceLoaderUtil;
import net.minecraft.server.packs.resources.ResourceManager;

/** Owns the Glintwein font textures for Dash UI rendering on the render thread. */
public final class DashFontManager implements AutoCloseable {
    private static final String ROOT = "glintwein/fonts/";
    private static final int MAX_METADATA_BYTES = 2 * 1024 * 1024;

    public enum Weight {
        MEDIUM("medium"),
        SEMIBOLD("semibold");

        private final String asset;

        Weight(String asset) {
            this.asset = asset;
        }
    }

    private Map<Weight, Face> faces = Map.of();

    /** Replaces both fonts together and retains the active fonts if the reload fails. */
    public boolean reload(ResourceManager resources) {
        RenderSystem.assertOnRenderThread();
        Map<Weight, Face> updated = new EnumMap<>(Weight.class);
        try {
            for (Weight weight : Weight.values()) {
                updated.put(weight, load(resources, weight));
            }
        } catch (IOException | RuntimeException failure) {
            updated.values().forEach(Face::dispose);
            DashClient.LOGGER.warn("Could not load the Dash MSDF font atlases", failure);
            return false;
        }

        faces.values().forEach(Face::dispose);
        faces = updated;
        return true;
    }

    public GigaFont font(Weight weight) {
        Face face = faces.get(weight);
        return face == null ? null : face.font();
    }

    /** Checks whether Glintwein can render the entire span without replacing any characters. */
    public boolean supports(GigaFont font, String text) {
        for (Face face : faces.values()) {
            if (face.font() == font) {
                return face.supports(text);
            }
        }
        return false;
    }

    @Override
    public void close() {
        if (!faces.isEmpty()) {
            RenderSystem.assertOnRenderThread();
            faces.values().forEach(Face::dispose);
            faces = Map.of();
        }
    }

    private static Face load(ResourceManager resources, Weight weight) throws IOException {
        String path = ROOT + weight.asset;
        byte[] metadata;
        try (InputStream input = resources.open(DashClient.id(path + ".json"))) {
            metadata = input.readNBytes(MAX_METADATA_BYTES + 1);
        }
        if (metadata.length > MAX_METADATA_BYTES) {
            throw new IOException("MSDF font metadata is too large: " + path);
        }

        MsdfModel model = ResourceLoaderUtil.gson.fromJson(
                new InputStreamReader(new ByteArrayInputStream(metadata), StandardCharsets.UTF_8),
                MsdfModel.class);
        if (model == null || model.atlas == null || model.metrics == null
                || model.glyphs == null || model.glyphs.length == 0 || model.kerning == null
                || !"bottom".equals(model.atlas.yOrigin) || model.atlas.distanceRange <= 0
                || model.atlas.width <= 0 || model.atlas.height <= 0) {
            throw new IOException("Invalid MSDF font metadata: " + path);
        }

        BitSet glyphs = new BitSet();
        for (MsdfModel.Glyph glyph : model.glyphs) {
            if (glyph.unicode < Character.MIN_VALUE || glyph.unicode > Character.MAX_VALUE) {
                throw new IOException("MSDF atlas contains a glyph outside Glintwein's BMP range: " + path);
            }
            glyphs.set(glyph.unicode);
        }
        try (InputStream texture = resources.open(DashClient.id(path + ".png"))) {
            GigaFont font = GigaFont.load(weight.asset, new ByteArrayInputStream(metadata), texture);
            return new Face(font, glyphs);
        }
    }

    private record Face(GigaFont font, BitSet glyphs) {
        private boolean supports(String text) {
            for (int offset = 0; offset < text.length();) {
                int codePoint = text.codePointAt(offset);
                int type = Character.getType(codePoint);
                if (!glyphs.get(codePoint) || type == Character.NON_SPACING_MARK
                        || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK
                        || type == Character.FORMAT || type == Character.CONTROL) {
                    return false;
                }
                offset += Character.charCount(codePoint);
            }
            return true;
        }

        private void dispose() {
            font.dispose();
        }
    }
}
