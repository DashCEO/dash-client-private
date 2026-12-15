package com.dash.client.client;

import io.netty.buffer.Unpooled;
import java.util.Properties;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemUseAnimation;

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

    public static void main(String[] args) {
        var defaults = NoSlow.settings();
        require(defaults.equals(new NoSlow.Settings(false, true, true, true)), "defaults");
        for (int mask = 0; mask < 8; mask++) {
            var settings = new NoSlow.Settings(true, (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            for (var animation : ItemUseAnimation.values()) {
                int bit = animation == ItemUseAnimation.EAT ? 1 : animation == ItemUseAnimation.DRINK ? 2 : 4;
                float expected = (mask & bit) == 0 ? 0.2F : 1.0F;
                require(settings.multiplier(animation, 0.2F, true) == expected, mask + " / " + animation);
                require(settings.multiplier(animation, 0.2F, false) == 0.2F, "no server grant");
                require(defaults.multiplier(animation, 0.2F, true) == 0.2F, "disabled module");
                require(settings.multiplier(animation, expected, true) == expected, "idempotent");
                require(settings.multiplier(animation, 1.25F, true) == 1.25F, "positive boost");
            }
            require(settings.multiplier(null, 0.2F, true) == 0.2F, "absent animation");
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
        System.out.println("PASS NoSlow: 8 option combinations, all use animations, profiles, permission codec");
    }
}
