package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Util;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;

/** Changes only vanilla's item-use factor. There are no velocity or input overrides. */
public final class NoSlow {
    public record Settings(boolean enabled, boolean eating, boolean drinking, boolean usingItems) {
        private boolean matches(ItemUseAnimation animation, boolean food) {
            if (animation == null) return false;
            // A honey bottle is both food and a drink. The drinking action takes precedence.
            return switch (animation) {
                case EAT -> eating;
                case DRINK -> drinking;
                default -> food ? eating : usingItems;
            };
        }

        float multiplier(ItemUseAnimation animation, boolean food, float original, boolean allowed) {
            return enabled && allowed && original >= 0.0F && original < 1.0F && matches(animation, food)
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
    private static CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

    private NoSlow() {}

    public static void register() {
        if (registered) return;
        try {
            settings = settings.read(InventoryBindSupport.load(config()), "", "enabled");
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read No Slow settings", error);
        }
        NoSlowPermission.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> writes.join());
        registered = true;
    }

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-no-slow.properties");
    }

    public static boolean isEnabled() { return settings.enabled() && !SaveMode.isPaused(); }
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

    static boolean apply(Properties profile) {
        try {
            return update(settings.read(profile, "noSlow.", "module.No Slow"));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean update(Settings next) {
        if (next.equals(settings)) return true;
        if (SaveMode.isPaused()) return false;
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(next.enabled()));
        next.writeOptions(values, "");
        var path = config();
        settings = next;
        writes = writes.thenRunAsync(() -> {
            try {
                InventoryBindSupport.save(path, values, "Dash Client No Slow");
            } catch (IOException error) {
                LogUtils.getLogger().warn("Could not save No Slow settings", error);
            }
        }, Util.ioPool()).exceptionally(error -> {
            LogUtils.getLogger().warn("Could not save No Slow settings", error);
            return null;
        });
        return true;
    }

    public static boolean allowed(Minecraft client) {
        return client != null && !SaveMode.isPaused() && NoSlowPermission.allowed(client);
    }

    public static float itemUseFactor(LocalPlayer player, float original) {
        if (!settings.enabled() || player == null || !player.isUsingItem() || player.isPassenger()
                || !player.isAlive() || player.isSpectator()) return original;
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player != player || player.level() != client.level) return original;
        var active = player.getUseItem();
        if (active.isEmpty() || !ItemStack.isSameItemSameComponents(active,
                player.getItemInHand(player.getUsedItemHand()))) return original;
        return settings.multiplier(active.getUseAnimation(), active.has(DataComponents.FOOD), original, allowed(client));
    }
}
