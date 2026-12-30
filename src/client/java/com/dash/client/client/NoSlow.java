package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;

/** Local equivalent of the supplied NoSlowState. Only the item-use factor is changed. */
public final class NoSlow {
    public record Settings(boolean enabled, boolean onlyNaZemle, boolean onlyArbalet) {
        boolean matches(boolean onGround, boolean crossbowHeld) {
            return (!onlyNaZemle || onGround) && (!onlyArbalet || crossbowHeld);
        }

        float multiplier(boolean onGround, boolean crossbowHeld, float original, boolean allowed) {
            return enabled && allowed && original >= 0.0F && original < 1.0F
                    && matches(onGround, crossbowHeld) ? 1.0F : original;
        }

        Settings read(Properties values, String prefix, String enabledKey) {
            return new Settings(flag(values, enabledKey, enabled),
                    flag(values, prefix + "onlyGround", onlyNaZemle),
                    flag(values, prefix + "onlyCrossbow", onlyArbalet));
        }

        void writeOptions(Properties values, String prefix) {
            values.setProperty(prefix + "onlyGround", Boolean.toString(onlyNaZemle));
            values.setProperty(prefix + "onlyCrossbow", Boolean.toString(onlyArbalet));
        }

        private static boolean flag(Properties values, String key, boolean fallback) {
            String value = values.getProperty(key);
            if (value == null) return fallback;
            if ("true".equalsIgnoreCase(value)) return true;
            if ("false".equalsIgnoreCase(value)) return false;
            throw new IllegalArgumentException("Invalid No Slow setting: " + key);
        }
    }

    private static Settings settings = new Settings(false, false, false);
    private static boolean registered;
    private enum Feedback { READY, APPLIED, CROUCH, FILTERED, HAND_CHANGED, NO_PENALTY }
    private static Feedback last = Feedback.READY;
    private static int lastTick;
    private static int useTicks;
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
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!isEnabled() || client.player == null || !client.player.isUsingItem()) useTicks = 0;
            else if (useTicks < 2) useTicks++;
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> writes.join());
        registered = true;
    }

    private static Path config() {
        return InventoryBindSupport.configFile("dash-no-slow.properties");
    }

    public static boolean isEnabled() { return settings.enabled() && !SaveMode.isPaused(); }
    public static Settings settings() { return settings; }
    public static void toggle() { setEnabled(!isEnabled()); }
    static void disable() { resetFeedback(); if (!SaveMode.isPaused()) setEnabled(false); }
    public static boolean setEnabled(boolean value) {
        return update(new Settings(value, settings.onlyNaZemle(), settings.onlyArbalet()));
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(DashModuleSettings.toggle("noSlow.onlyGround", text("Лише на землі", "Только на земле", "Only on ground"),
                text("Зберігати уповільнення в повітрі", "Сохранять замедление в воздухе", "Keep slowdown while airborne"),
                () -> settings.onlyNaZemle(), value -> update(new Settings(settings.enabled(), value, settings.onlyArbalet()))));
        out.add(DashModuleSettings.toggle("noSlow.onlyCrossbow", text("Лише арбалет", "Только арбалет", "Only crossbow"),
                text("Арбалет у будь-якій руці", "Арбалет в любой руке", "Crossbow in either hand"),
                () -> settings.onlyArbalet(), value -> update(new Settings(settings.enabled(), settings.onlyNaZemle(), value))));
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
        resetFeedback();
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
        return !SaveMode.isPaused() && NoSlowPermission.access(client).allowed();
    }

    static void resetFeedback() { last = Feedback.READY; useTicks = 0; }

    static String description() {
        if (!settings.enabled()) return text("Знімає уповільнення під час використання предмета",
                "Снимает замедление при использовании предмета", "Remove item-use slowdown");
        if (SaveMode.isPaused()) return text("Dash на паузі", "Dash на паузе", "Dash is paused");
        Minecraft client = Minecraft.getInstance();
        var access = NoSlowPermission.access(client);
        if (access == NoSlowPermission.Access.NO_WORLD) return text("Поза грою", "Вне игры", "Not in a world");
        if (access == NoSlowPermission.Access.LAN) return text("LAN. Активно лише для власника без гостей.",
                "LAN. Работает только у хозяина без гостей.", "LAN. Only active for a host playing alone.");
        if (access == NoSlowPermission.Access.REMOTE_DENIED) return text("Неактивно. Немає дозволу сервера.",
                "Неактивно. Нет разрешения сервера.", "Inactive. Server permission not received.");
        int age = client.player.tickCount - lastTick;
        return switch (age >= 0 && age < 200 ? last : Feedback.READY) {
            case READY -> text("Готово", "Готово", "Ready");
            case APPLIED -> text("Уповільнення від предмета знято", "Замедление от предмета снято", "Item slowdown removed");
            case CROUCH -> text("Діє присідання або повзання", "Активно приседание или ползание", "Crouching or crawling");
            case FILTERED -> text("Не виконано умови фільтрів", "Не выполнены условия фильтров", "Filtered by settings");
            case HAND_CHANGED -> text("Предмет у руці змінився", "Предмет в руке изменился", "Held item changed");
            case NO_PENALTY -> text("Предмет не сповільнює рух", "Предмет не замедляет движение", "Item has no slowdown");
        };
    }

    private static boolean crossbowHeld(LocalPlayer player) {
        // CritChecks.isClass in the supplied archive checks both hands, not only the active hand.
        return player.getMainHandItem().getItem() instanceof CrossbowItem
                || player.getOffhandItem().getItem() instanceof CrossbowItem;
    }

    /** Gate a redundant local use attempt before a second action starts. No network event is cancelled. */
    public static boolean blocksDuplicateUse(Minecraft client) {
        LocalPlayer player = client.player;
        if (useTicks <= 1 || player == null || !isEnabled() || !player.isUsingItem() || player.getTicksUsingItem() <= 1
                || !allowed(client) || !settings.matches(player.onGround(), crossbowHeld(player))) return false;
        useTicks = 0;
        return true;
    }

    public static float itemUseFactor(LocalPlayer player, float original) {
        if (!settings.enabled() || player == null || !player.isUsingItem() || player.isPassenger()
                || !player.isAlive() || player.isSpectator()) return original;
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player != player || player.level() != client.level || !allowed(client)) return original;
        lastTick = player.tickCount;
        var active = player.getUseItem();
        if (active.isEmpty() || !ItemStack.isSameItemSameComponents(active,
                player.getItemInHand(player.getUsedItemHand()))) {
            last = Feedback.HAND_CHANGED;
            return original;
        }
        boolean crossbow = crossbowHeld(player);
        float applied = settings.multiplier(player.onGround(), crossbow, original, true);
        if (!(original >= 0F && original < 1F)) last = Feedback.NO_PENALTY;
        else if (!settings.matches(player.onGround(), crossbow)) last = Feedback.FILTERED;
        else last = player.isMovingSlowly() ? Feedback.CROUCH : Feedback.APPLIED;
        return applied;
    }
}
