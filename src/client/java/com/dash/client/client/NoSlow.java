package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemUseAnimation;

/** Changes only vanilla's item-use factor. There are no velocity or input overrides. */
public final class NoSlow {
    public record Settings(boolean enabled, boolean eating, boolean drinking, boolean usingItems) {
        private boolean matches(ItemUseAnimation animation) {
            if (animation == null) return false;
            return switch (animation) {
                case EAT -> eating;
                case DRINK -> drinking;
                default -> usingItems;
            };
        }

        float multiplier(ItemUseAnimation animation, float original, boolean allowed) {
            return enabled && allowed && original >= 0.0F && original < 1.0F && matches(animation)
                    ? 1.0F : original;
        }

        Settings read(Properties values, String prefix, String enabledKey) {
            return new Settings(flag(values, enabledKey, enabled),
                    flag(values, prefix + "eating", eating), flag(values, prefix + "drinking", drinking),
                    flag(values, prefix + "usingItems", usingItems));
        }

        void writeOptions(Properties values, String prefix) {
            values.setProperty(prefix + "eating", Boolean.toString(eating));
            values.setProperty(prefix + "drinking", Boolean.toString(drinking));
            values.setProperty(prefix + "usingItems", Boolean.toString(usingItems));
        }

        private static boolean flag(Properties values, String key, boolean fallback) {
            String value = values.getProperty(key);
            if (value == null) return fallback;
            if ("true".equalsIgnoreCase(value)) return true;
            if ("false".equalsIgnoreCase(value)) return false;
            throw new IllegalArgumentException("Invalid No Slow setting: " + key);
        }
    }

    private static Settings settings = new Settings(false, true, true, true);
    private static boolean registered;
    // Diagnostic samples only. Neither value is ever fed back into movement.
    private static float lastMultiplier = 1.0F;
    private static float lastOriginalMultiplier = 1.0F;

    private NoSlow() {}

    public static void register() {
        if (registered) return;
        try {
            settings = settings.read(InventoryBindSupport.load(config()), "", "enabled");
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read No Slow settings", error);
        }
        NoSlowPermission.register();
        ClientTickEvents.START_CLIENT_TICK.register(client -> clearSample());
        registered = true;
    }

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-no-slow.properties");
    }

    public static boolean isEnabled() { return settings.enabled(); }
    public static Settings settings() { return settings; }
    public static void toggle() { setEnabled(!isEnabled()); }
    public static boolean setEnabled(boolean value) {
        return update(new Settings(value, settings.eating(), settings.drinking(), settings.usingItems()));
    }
    public static boolean setEating(boolean value) {
        return update(new Settings(settings.enabled(), value, settings.drinking(), settings.usingItems()));
    }
    public static boolean setDrinking(boolean value) {
        return update(new Settings(settings.enabled(), settings.eating(), value, settings.usingItems()));
    }
    public static boolean setUsingItems(boolean value) {
        return update(new Settings(settings.enabled(), settings.eating(), settings.drinking(), value));
    }

    static void capture(Properties profile) {
        settings.writeOptions(profile, "noSlow.");
    }

    static Settings fromProfile(Properties profile) {
        return settings.read(profile, "noSlow.", "module.No Slow");
    }

    static boolean update(Settings next) {
        if (next.equals(settings)) return true;
        if (SaveMode.isPaused()) return false;
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(next.enabled()));
        next.writeOptions(values, "");
        try {
            InventoryBindSupport.save(config(), values, "Dash Client No Slow");
            settings = next;
            clearSample();
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save No Slow settings", error);
            return false;
        }
    }

    public static boolean allowed(Minecraft client) {
        return client != null && !SaveMode.isPaused() && NoSlowPermission.allowed(client);
    }

    public static float itemUseFactor(LocalPlayer player, float original) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || player == null || client.player != player || player.level() != client.level
                || !player.isUsingItem() || player.getUseItem().isEmpty() || player.isPassenger()
                || !player.isAlive() || player.isSpectator() || SaveMode.isPaused()) return original;
        lastOriginalMultiplier = original;
        lastMultiplier = settings.enabled()
                ? settings.multiplier(player.getUseItem().getUseAnimation(), original, NoSlowPermission.allowed(client))
                : original;
        return lastMultiplier;
    }

    static void clearSample() {
        lastOriginalMultiplier = lastMultiplier = 1.0F;
    }

    public static float lastOriginalMultiplier() { return lastOriginalMultiplier; }
    public static float lastMultiplier() { return lastMultiplier; }

    public static String itemType() {
        var client = Minecraft.getInstance();
        var player = client == null ? null : client.player;
        if (player == null || !player.isUsingItem() || player.getUseItem().isEmpty()) return "NONE";
        return switch (player.getUseItem().getUseAnimation()) {
            case EAT -> "EAT";
            case DRINK -> "DRINK";
            default -> "OTHER";
        };
    }
}
