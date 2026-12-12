package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import com.dash.client.client.mixin.JumpCooldownAccessor;

final class NoJumpDelay {
    private static boolean enabled;

    private NoJumpDelay() {}

    static void register() {
        try {
            enabled = Boolean.parseBoolean(InventoryBindSupport.load(config()).getProperty("enabled", "false"));
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read No Jump Delay settings", error);
        }
        ClientTickEvents.END_CLIENT_TICK.register(NoJumpDelay::tick);
    }

    static boolean isEnabled() { return enabled; }

    static void toggle() {
        if (SaveMode.isPaused()) return;
        var values = new java.util.Properties();
        values.setProperty("enabled", Boolean.toString(!enabled));
        try {
            InventoryBindSupport.save(config(), values, "Dash Client No Jump Delay");
            enabled = !enabled;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save No Jump Delay settings", error);
        }
    }

    private static java.nio.file.Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-no-jump-delay.properties");
    }

    static void tick(Minecraft client) {
        if (enabled && !SaveMode.isPaused() && client.player != null && client.level != null) {
            ((JumpCooldownAccessor) client.player).dash$setJumpCooldown(0);
        }
    }
}