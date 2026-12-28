package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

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

        float multiplier(ItemUseAnimation animation, boolean food, float original, boolean allowed, int useTicks) {
            // Vanilla counts ticks per use. Repeated input calculations cannot advance the pattern.
            return enabled && allowed && (useTicks & 1) == 0 && original >= 0.0F && original < 1.0F
                    && matches(animation, food) ? 1.0F : original;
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
    private enum Feedback { READY, APPLIED, CROUCH, FILTERED, HAND_CHANGED, NO_PENALTY }
    private static Feedback last = Feedback.READY;
    private static int lastTick;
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

    static void resetFeedback() { last = Feedback.READY; }

    /** The switch stores the preference. Explain the effective state separately, in the module panel only. */
    static String description() {
        if (!settings.enabled()) return text("Вимкнено. Знімає уповільнення від предмета через тик.",
                "Выключено. Снимает замедление от предмета через тик.",
                "Off. Removes item slowdown every other tick.");
        if (SaveMode.isPaused()) return text("Dash на паузі", "Dash на паузе", "Dash is paused");
        Minecraft client = Minecraft.getInstance();
        var access = NoSlowPermission.access(client);
        if (access == NoSlowPermission.Access.NO_WORLD) return text("Поза грою", "Вне игры", "Not in a world");
        if (access == NoSlowPermission.Access.LAN) return text("LAN. Активно лише для власника без гостей.",
                "LAN. Работает только у хозяина без гостей.", "LAN. Only active for a host playing alone.");
        if (access == NoSlowPermission.Access.REMOTE_DENIED) return text("Неактивно. Немає дозволу сервера.",
                "Неактивно. Нет разрешения сервера.", "Inactive. Server permission not received.");
        if (!settings.eating() && !settings.drinking() && !settings.usingItems()) {
            return text("Вибери тип предмета", "Выбери тип предмета", "Select an item type");
        }
        int age = client.player.tickCount - lastTick;
        return switch (age >= 0 && age < 200 ? last : Feedback.READY) {
            case READY -> text("Готово. Повна швидкість через тик.", "Готово. Полная скорость через тик.",
                    "Ready. Full speed every other tick.");
            case APPLIED -> text("Уповільнення від предмета знімається через тик.",
                    "Замедление от предмета снимается через тик.", "Item slowdown removed every other tick.");
            case CROUCH -> text("Через тик. Діє присідання або повзання.",
                    "Через тик. Активно приседание или ползание.", "Every other tick. Crouching or crawling.");
            case FILTERED -> text("Цей тип предметів вимкнено", "Этот тип предметов выключен", "This item type is disabled");
            case HAND_CHANGED -> text("Предмет у руці змінився", "Предмет в руке изменился", "Held item changed");
            case NO_PENALTY -> text("Предмет не сповільнює рух", "Предмет не замедляет движение", "Item has no slowdown");
        };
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
        var animation = active.getUseAnimation();
        boolean food = active.has(DataComponents.FOOD);
        float applied = settings.multiplier(animation, food, original, true, player.getTicksUsingItem());
        // The vanilla half of an active pattern is still an enabled item type.
        if (!(original >= 0F && original < 1F)) last = Feedback.NO_PENALTY;
        else if (applied == original && !settings.matches(animation, food)) last = Feedback.FILTERED;
        else last = player.isMovingSlowly() ? Feedback.CROUCH : Feedback.APPLIED;
        return applied;
    }
}
