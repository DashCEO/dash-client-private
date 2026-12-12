package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Items;

public final class ShieldBreaker {
    record Settings(boolean onlyPlayers, int holdMs, double range) {
        Settings {
            holdMs = Math.clamp(holdMs, 200, 1000);
            range = Double.isFinite(range) ? Math.clamp(range, 2, 6) : 3.4;
        }
    }

    private static final Settings DEFAULTS = new Settings(true, 200, 3.4);
    private static Settings settings = DEFAULTS;
    private static boolean enabled;
    private static boolean wasPressed;
    private static LocalPlayer owner;
    private static LivingEntity shieldTarget;
    private static int originalSlot = -1;
    private static int axeSlot = -1;
    private static long started;

    private ShieldBreaker() {}

    static void register() {
        try {
            Properties values = InventoryBindSupport.load(config());
            enabled = Boolean.parseBoolean(values.getProperty("enabled", "false"));
            settings = new Settings(Boolean.parseBoolean(values.getProperty("onlyPlayers", "true")),
                    Integer.parseInt(values.getProperty("holdMs", "200")),
                    Double.parseDouble(values.getProperty("range", "3.4")));
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read Shield Breaker settings", error);
        }
        ClientTickEvents.END_CLIENT_TICK.register(ShieldBreaker::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
    }

    static void capture(Properties profile) {
        profile.setProperty("shieldBreaker.onlyPlayers", Boolean.toString(settings.onlyPlayers()));
        profile.setProperty("shieldBreaker.holdMs", Integer.toString(settings.holdMs()));
        profile.setProperty("shieldBreaker.range", Double.toString(settings.range()));
    }

    static boolean apply(Properties profile) {
        if (!profile.containsKey("shieldBreaker.onlyPlayers")) return true;
        try {
            return update(new Settings(Boolean.parseBoolean(profile.getProperty("shieldBreaker.onlyPlayers")),
                    Integer.parseInt(profile.getProperty("shieldBreaker.holdMs")),
                    Double.parseDouble(profile.getProperty("shieldBreaker.range"))));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    static boolean isEnabled() { return enabled; }
    static Settings settings() { return settings; }

    static void toggle() {
        if (SaveMode.isPaused()) return;
        if (save(!enabled, settings)) {
            enabled = !enabled;
            reset();
        }
    }

    static boolean update(Settings next) {
        if (SaveMode.isPaused()) return false;
        if (next.equals(settings)) return true;
        if (!save(enabled, next)) return false;
        settings = next;
        return true;
    }

    private static boolean save(boolean nextEnabled, Settings next) {
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(nextEnabled));
        values.setProperty("onlyPlayers", Boolean.toString(next.onlyPlayers()));
        values.setProperty("holdMs", Integer.toString(next.holdMs()));
        values.setProperty("range", Double.toString(next.range()));
        try {
            InventoryBindSupport.save(config(), values, "Dash Client Shield Breaker");
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Shield Breaker settings", error);
            return false;
        }
    }

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-shield-breaker.properties");
    }

    /** Selects an axe before vanilla handles a physical attack press. It never dispatches an attack. */
    public static void onAttackInput(Minecraft client) {
        if (!enabled || !InventoryBindSupport.canInteract(client) || InventoryBindSupport.busy(client)) return;
        boolean pressed = client.options.keyAttack.isDown();
        if (pressed && !wasPressed && owner == null) {
            LivingEntity target = closestShield(client);
            int axe = findAxe(client.player);
            if (target != null && axe >= 0) {
                owner = client.player;
                originalSlot = owner.getInventory().getSelectedSlot();
                axeSlot = axe;
                shieldTarget = target;
                started = System.nanoTime();
                owner.getInventory().setSelectedSlot(axe);
            }
        }
        wasPressed = pressed;
    }

    static void tick(Minecraft client) {
        if (!enabled || !InventoryBindSupport.canInteract(client) || InventoryBindSupport.busy(client)) {
            reset();
            return;
        }
        onAttackInput(client);
        if (owner == null) return;
        if (owner != client.player || owner.level() != client.level) {
            clear();
            return;
        }
        int selected = owner.getInventory().getSelectedSlot();
        if (selected != axeSlot && selected != originalSlot) {
            // A manual slot change takes priority over the temporary selection.
            clear();
            return;
        }
        long elapsed = System.nanoTime() - started;
        if (elapsed >= settings.holdMs() * 1_000_000L
                || elapsed >= 100_000_000L && !blocking(shieldTarget)) {
            restore();
        }
    }

    private static LivingEntity closestShield(Minecraft client) {
        LocalPlayer player = client.player;
        LivingEntity best = null;
        double distance = settings.range() * settings.range();
        for (LivingEntity target : client.level.getEntitiesOfClass(LivingEntity.class,
                player.getBoundingBox().inflate(settings.range()),
                target -> target != player && target.isAlive() && !target.isRemoved() && target.isPickable()
                        && (!settings.onlyPlayers() || target instanceof Player) && blocking(target))) {
            double squared = player.distanceToSqr(target);
            if (squared <= distance) {
                best = target;
                distance = squared;
            }
        }
        return best;
    }

    private static boolean blocking(LivingEntity target) {
        return target != null && target.isAlive() && !target.isRemoved()
                && target.isBlocking() && target.getUseItem().is(Items.SHIELD);
    }

    private static int findAxe(LocalPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < 9; slot++) {
            if (inventory.getItem(slot).getItem() instanceof AxeItem) return slot;
        }
        return -1;
    }

    static void reset() {
        restore();
        wasPressed = false;
    }

    private static void restore() {
        Minecraft client = Minecraft.getInstance();
        if (owner != null && owner == client.player && owner.level() == client.level
                && originalSlot >= 0 && originalSlot < 9) {
            int selected = owner.getInventory().getSelectedSlot();
            if (selected == axeSlot || selected == originalSlot) owner.getInventory().setSelectedSlot(originalSlot);
        }
        clear();
    }

    private static void clear() {
        owner = null;
        shieldTarget = null;
        originalSlot = axeSlot = -1;
        started = 0;
    }
}