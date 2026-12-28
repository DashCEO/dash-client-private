package com.dash.client.client;

import io.netty.buffer.Unpooled;
import java.util.Properties;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.UseEffects;

/** Uses the mapped game classes. No game, server or Fabric callbacks are started. */
public final class NoSlowTest {
    private static void require(boolean result, String operation) {
        if (!result) throw new AssertionError(operation);
    }

    private static boolean decode(int... bytes) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            for (int b : bytes) buf.writeByte(b);
            boolean result = NoSlowPermission.CODEC.decode(buf).granted();
            require(!buf.isReadable(), "decoder left unread bytes");
            return result;
        } finally {
            buf.release();
        }
    }

    private static void checkItem(Item item, int group) {
        var stack = new ItemStack(item);
        float factor = stack.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).speedMultiplier();
        require(factor >= 0 && factor < 1, "expected a slowdown for " + item);
        for (int mask = 0; mask < 8; mask++) {
            var options = new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            for (int tick = 0; tick < 4; tick++) {
                float result = options.multiplier(stack.getUseAnimation(), stack.has(DataComponents.FOOD), factor, true, tick);
                float expected = (mask & group) != 0 && tick % 2 == 0 ? 1.0F : factor;
                require(result == expected, item + " / " + mask + " / tick " + tick);
            }
        }
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var defaults = NoSlow.settings();
        require(defaults.equals(new NoSlow.Settings(false, true, true, true)), "defaults");
        for (int mask = 0; mask < 8; mask++) {
            var settings = new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            for (var animation : ItemUseAnimation.values()) {
                int bit = animation == ItemUseAnimation.EAT ? 1 : animation == ItemUseAnimation.DRINK ? 2 : 4;
                for (int tick = 0; tick < 32; tick++) {
                    boolean fast = (mask & bit) != 0 && tick % 2 == 0;
                    for (float original : new float[] {0F, 0.2F, 0.63F, 1F, 1.25F, -0.1F}) {
                        float expected = fast && original >= 0F && original < 1F ? 1F : original;
                        require(settings.multiplier(animation, false, original, true, tick) == expected,
                                mask + " / " + animation + " / tick " + tick);
                        require(settings.multiplier(animation, false, original, true, tick) == expected, "same tick");
                        require(settings.multiplier(animation, false, original, false, tick) == original, "no server grant");
                        require(defaults.multiplier(animation, false, original, true, tick) == original, "disabled module");
                        require(settings.multiplier(animation, false, expected, true, tick) == expected, "idempotent");
                    }
                }
            }
            require(settings.multiplier(null, false, 0.2F, true, 0) == 0.2F, "absent animation");
            require(settings.multiplier(ItemUseAnimation.NONE, true, 0.6F, true, 0) ==
                    ((mask & 1) != 0 ? 1F : 0.6F), "custom food with no animation");
            require(settings.multiplier(ItemUseAnimation.NONE, true, 0.6F, true, 1) == 0.6F, "custom slow tick");
            var profile = new Properties();
            require(settings.equals(settings.read(profile, "noSlow.", "module.No Slow")), "legacy profile");
            settings.writeOptions(profile, "noSlow.");
            profile.setProperty("module.No Slow", "true");
            require(settings.equals(defaults.read(profile, "noSlow.", "module.No Slow")), "profile round trip");
        }
        var invalid = new Properties();
        invalid.setProperty("noSlow.eating", "invalid");
        try {
            defaults.read(invalid, "noSlow.", "module.No Slow");
            throw new AssertionError("accepted bad profile");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("noSlow.eating"), "malformed setting");
        }
        require(decode(1), "explicit allowance");
        require(!decode(0) && !decode(2) && !decode() && !decode(1, 0), "revocation and malformed payloads");
        require(!NoSlowPermission.access(null).allowed(), "outside a world");
        require(NoSlowPermission.localAccess(false, true, 1).allowed(), "private integrated world");
        require(NoSlowPermission.localAccess(true, true, 1).allowed(), "solo LAN host");
        require(!NoSlowPermission.localAccess(true, false, 1).allowed(), "not world owner");
        require(!NoSlowPermission.localAccess(true, true, 0).allowed(), "host not joined");
        require(!NoSlowPermission.localAccess(true, true, 2).allowed(), "LAN guest present");
        for (var state : NoSlowPermission.Access.values()) {
            boolean permitted = state == NoSlowPermission.Access.PRIVATE_WORLD
                    || state == NoSlowPermission.Access.SOLO_HOST
                    || state == NoSlowPermission.Access.REMOTE_GRANTED;
            require(state.allowed() == permitted, "session gate " + state);
            var active = new NoSlow.Settings(true, true, true, true);
            require(active.multiplier(ItemUseAnimation.EAT, true, 0.2F, state.allowed(), 0)
                    == (permitted ? 1.0F : 0.2F), "session multiplier " + state);
            require(active.multiplier(ItemUseAnimation.EAT, true, 0.2F, state.allowed(), 1) == 0.2F,
                    "vanilla phase " + state);
        }
        checkItem(Items.GOLDEN_APPLE, 1);
        checkItem(Items.ENCHANTED_GOLDEN_APPLE, 1);
        checkItem(Items.POTION, 2);
        checkItem(Items.MILK_BUCKET, 2);
        checkItem(Items.HONEY_BOTTLE, 2);
        checkItem(Items.BOW, 4);
        checkItem(Items.CROSSBOW, 4);
        checkItem(Items.SHIELD, 4);
        checkItem(Items.TRIDENT, 4);
        int food = 0;
        for (var item : BuiltInRegistries.ITEM) {
            var stack = new ItemStack(item);
            if (stack.has(DataComponents.FOOD) && stack.has(DataComponents.CONSUMABLE)) {
                checkItem(item, stack.getUseAnimation() == ItemUseAnimation.DRINK ? 2 : 1);
                food++;
            }
        }
        require(food > 0, "empty registry");
        System.out.println("PASS NoSlow: 32 alternating ticks, 8 option combinations, all animations, profiles, permission codec, "
                + food + " edible stacks, both golden apples, potion, milk, honey, bow/crossbow, shield, trident");
    }
}
