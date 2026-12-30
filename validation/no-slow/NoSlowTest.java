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

    private static void checkItem(Item item) {
        var stack = new ItemStack(item);
        float factor = stack.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).speedMultiplier();
        require(factor >= 0 && factor < 1, "expected a slowdown for " + item);
        for (int mask = 0; mask < 4; mask++) {
            var options = new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0);
            for (int tick = 0; tick < 32; tick++) {
                float result = options.multiplier(true, item == Items.CROSSBOW, factor, true);
                float expected = (mask & 2) == 0 || item == Items.CROSSBOW ? 1.0F : factor;
                require(result == expected, item + " / " + mask + " / tick " + tick);
            }
        }
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var defaults = NoSlow.settings();
        require(defaults.equals(new NoSlow.Settings(false, false, false)), "defaults");
        for (int mask = 0; mask < 4; mask++) {
            var settings = new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0);
            for (int held = 0; held < 4; held++) {
                boolean ground = (held & 1) != 0;
                boolean bow = (held & 2) != 0;
                boolean fast = (held & mask) == mask;
                for (float original : new float[] {0F, .2F, .63F, 1F, 1.25F, -.1F}) {
                    float expected = fast && original >= 0F && original < 1F ? 1F : original;
                    require(settings.multiplier(ground, bow, original, true) == expected, mask + " / " + held);
                    require(settings.multiplier(ground, bow, original, false) == original, "no server grant");
                    require(defaults.multiplier(ground, bow, original, true) == original, "disabled module");
                    require(settings.multiplier(ground, bow, expected, true) == expected, "idempotent");
                }
            }
            var profile = new Properties();
            profile.setProperty("noSlow.eating", "true");
            profile.setProperty("noSlow.drinking", "false");
            profile.setProperty("noSlow.usingItems", "true");
            require(settings.equals(settings.read(profile, "noSlow.", "module.No Slow")), "legacy profile");
            settings.writeOptions(profile, "noSlow.");
            profile.setProperty("module.No Slow", "true");
            require(settings.equals(defaults.read(profile, "noSlow.", "module.No Slow")), "profile round trip");
        }
        var invalid = new Properties();
        invalid.setProperty("noSlow.onlyGround", "invalid");
        try {
            defaults.read(invalid, "noSlow.", "module.No Slow");
            throw new AssertionError("accepted bad profile");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("noSlow.onlyGround"), "malformed setting");
        }
        require(decode(1), "explicit allowance");
        require(!decode(0) && !decode(2) && !decode() && !decode(1, 0), "revocation and malformed payloads");
        require(!NoSlowPermission.access(null).allowed(), "outside a world");
        require(NoSlowPermission.sessionAccess(true, false, false).allowed(), "integrated world");
        require(NoSlowPermission.sessionAccess(true, true, false).allowed(), "LAN with or without guests");
        require(NoSlowPermission.sessionAccess(false, false, false) == NoSlowPermission.Access.MULTIPLAYER,
                "ordinary remote connection without an extension");
        for (boolean local : new boolean[] {false, true}) {
            for (boolean published : new boolean[] {false, true}) {
                require(!NoSlowPermission.sessionAccess(local, published, true).allowed(), "explicit server denial");
                require(NoSlowPermission.sessionAccess(local, published, false).allowed(), "ordinary session");
            }
        }
        for (var state : NoSlowPermission.Access.values()) {
            boolean permitted = state == NoSlowPermission.Access.PRIVATE_WORLD
                    || state == NoSlowPermission.Access.LAN
                    || state == NoSlowPermission.Access.MULTIPLAYER;
            require(state.allowed() == permitted, "session gate " + state);
            var active = new NoSlow.Settings(true, true, true);
            require(active.multiplier(true, true, 0.2F, state.allowed()) == (permitted ? 1.0F : 0.2F), "session multiplier " + state);
        }
        checkItem(Items.GOLDEN_APPLE);
        checkItem(Items.ENCHANTED_GOLDEN_APPLE);
        checkItem(Items.POTION);
        checkItem(Items.MILK_BUCKET);
        checkItem(Items.HONEY_BOTTLE);
        checkItem(Items.BOW);
        checkItem(Items.CROSSBOW);
        checkItem(Items.SHIELD);
        checkItem(Items.TRIDENT);
        int food = 0;
        for (var item : BuiltInRegistries.ITEM) {
            var stack = new ItemStack(item);
            if (stack.has(DataComponents.FOOD) && stack.has(DataComponents.CONSUMABLE)) {
                checkItem(item);
                food++;
            }
        }
        require(food > 0, "empty registry");
        System.out.println("PASS NoSlow: 32 continuous ticks, 4 masks x 4 combinations of ground and crossbow, profiles, LAN, multiplayer without handshake, server opt-out codec, "
                + food + " edible stacks, both golden apples, potion, milk, honey, bow/crossbow, shield, trident");
    }
}
