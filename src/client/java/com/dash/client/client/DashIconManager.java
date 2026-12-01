package com.dash.client.client;

import com.dash.client.client.DashDashboardScreen.Icon;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.glintwein.Glintwein;
import net.glintwein.ui.render.command.Context;
import net.glintwein.ui.render.texture.Sprite;
import net.glintwein.ui.render.texture.Texture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

final class DashIconManager {
    private static final Identifier ATLAS = Identifier.fromNamespaceAndPath(
            "dash-client", "textures/gui/lucide_icons.png");
    private static final Identifier LAYOUT = Identifier.fromNamespaceAndPath(
            "dash-client", "icons/lucide/atlas-layout.txt");
    private static final int[] RESOLUTIONS = {16, 32, 64};
    private static final int COLUMNS = 5;
    private static final int GUTTER = 2;

    private static Texture atlas;
    private static Map<Icon, Sprite[]> icons = Map.of();

    private DashIconManager() {}

    static void load(ResourceManager resources) throws IOException {
        List<Icon> order = readLayout(resources);
        int rows = (order.size() + COLUMNS - 1) / COLUMNS;
        int width = COLUMNS * tileSize(RESOLUTIONS[RESOLUTIONS.length - 1]);
        int height = 0;
        for (int resolution : RESOLUTIONS) {
            height += rows * tileSize(resolution);
        }
        Texture loaded;
        try (var input = resources.open(ATLAS)) {
            loaded = Glintwein.loadTexture(input);
        }
        if (loaded.getWidth() != width || loaded.getHeight() != height) {
            loaded.close();
            throw new IOException("Invalid size for Dash Lucide icon atlas");
        }

        Map<Icon, Sprite[]> loadedIcons = new EnumMap<>(Icon.class);
        int textureId = loaded.getSprite().textureId;
        for (int index = 0; index < order.size(); index++) {
            int top = 0;
            Sprite[] sprites = new Sprite[RESOLUTIONS.length];
            for (int level = 0; level < RESOLUTIONS.length; level++) {
                int size = RESOLUTIONS[level];
                int tile = tileSize(size);
                int x = index % COLUMNS * tile + GUTTER;
                int y = top + index / COLUMNS * tile + GUTTER;
                sprites[level] = new Sprite(textureId, x / (float) width, y / (float) height,
                        (x + size) / (float) width, (y + size) / (float) height);
                top += rows * tile;
            }
            loadedIcons.put(order.get(index), sprites);
        }
        close();
        atlas = loaded;
        icons = loadedIcons;
    }

    private static List<Icon> readLayout(ResourceManager resources) throws IOException {
        List<Icon> order = new ArrayList<>();
        try (var reader = resources.openAsReader(LAYOUT)) {
            String line;
            while ((line = reader.readLine()) != null) {
                int separator = line.indexOf(' ');
                if (separator < 1) {
                    throw new IOException("Invalid entry in Dash Lucide icon layout");
                }
                try {
                    order.add(Icon.valueOf(line.substring(0, separator)));
                } catch (IllegalArgumentException error) {
                    throw new IOException("Unknown icon in Dash Lucide icon layout", error);
                }
            }
        }
        int expectedIcons = Icon.values().length;
        if (order.size() != expectedIcons || new HashSet<>(order).size() != expectedIcons) {
            throw new IOException("Dash Lucide layout must contain each icon exactly once");
        }
        return order;
    }

    private static int tileSize(int resolution) {
        return resolution + 2 * GUTTER;
    }

    static boolean has(Icon icon) {
        return icons.containsKey(icon);
    }

    static boolean draw(Context context, Icon icon, float x, float y, float size, int argb) {
        Sprite[] sprites = icons.get(icon);
        if (sprites == null) {
            return false;
        }
        float pixelSize = size / context.getPixelSize();
        int level = pixelSize <= 24 ? 0 : pixelSize <= 48 ? 1 : 2;
        context.drawTexture(sprites[level], x, y, size, size, argb);
        return true;
    }

    static void close() {
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
        icons = Map.of();
    }
}
