package com.dash.client.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Protocol checks independent of a running client or network. */
public final class LanHudChecks {
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    private static void reject(byte[] bytes) {
        try {
            LanHud.decode(bytes);
            throw new AssertionError("Malformed HUD accepted");
        } catch (IOException expected) { }
    }

    public static void main(String[] args) throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var request = LanHud.request();
        check(request.length == 12 && ByteBuffer.wrap(request).getInt() < 0 && LanHud.requested(request), "HUD request");
        var controls = new MirrorControls();
        controls.grant(true, 1L);
        controls.advance(2L);
        check(!controls.apply(null, request, 3L), "old companion ignored request");
        request[11] ^= 1;
        check(!LanHud.requested(request) && !LanHud.requested(null) && LanHud.requested(LanHud.request()), "protocol version");

        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.setDamageValue(85);
        sword.set(DataComponents.CUSTOM_NAME, Component.literal("keep-local"));
        var packet = ByteBuffer.allocate(105);
        packet.put((byte)LanHud.KIND).put((byte)3).put((byte)8).putFloat(19.5f).putFloat(3)
                .putShort((short)100).putInt(36).putFloat(0.25f);
        for (int i = 0; i < 14; i++) LanHud.writeItem(packet, switch (i) {
            case 0 -> new ItemStack(Items.GOLDEN_APPLE, 180);
            case 8 -> sword;
            case 9 -> new ItemStack(Items.SHIELD);
            case 10 -> new ItemStack(Items.GOLDEN_HELMET);
            case 13 -> new ItemStack(Items.IRON_BOOTS);
            default -> ItemStack.EMPTY;
        });
        packet.put((byte)14).putFloat(26.5f);
        int speed = BuiltInRegistries.MOB_EFFECT.getId(MobEffects.SPEED.value());
        packet.put((byte)1).putShort((short)speed).putInt(-1).put((byte)2).put((byte)1);
        byte[] frame = packet.array();
        var hud = LanHud.decode(frame);
        check(hud.flags() == 3 && hud.selected() == 8 && hud.health() == 19.5f && hud.absorption() == 3
                && hud.air() == 100 && hud.level() == 36 && hud.progress() == 0.25f
                && hud.armor() == 14 && hud.maxHealth() == 26.5f, "HUD fields");
        var items = hud.items();
        check(items.length == 14 && items[0].getCount() == 99 && items[1].isEmpty()
                && items[8].is(Items.DIAMOND_SWORD) && items[8].getDamageValue() == 85
                && items[9].is(Items.SHIELD) && items[10].is(Items.GOLDEN_HELMET)
                && items[13].is(Items.IRON_BOOTS), "HUD items");
        check(items[8].get(DataComponents.CUSTOM_NAME) == null && sword.get(DataComponents.CUSTOM_NAME) != null
                && sword.getDamageValue() == 85, "no custom name or source mutation");
        var effect = hud.icons().get(MobEffects.SPEED);
        check(effect != null && effect.showIcon() && effect.isInfiniteDuration() && effect.getAmplifier() == 2
                && effect.isAmbient() && !effect.isVisible(), "effect icon without particles");
        for (int i = 0; i < frame.length; i++) reject(Arrays.copyOf(frame, i));
        reject(null);
        reject(Arrays.copyOf(frame, 106));
        reject(Arrays.copyOf(frame, 418));
        for (int offset : new int[]{0, 1, 2, 11, 13, 21, 23, 24, 28, 91, 96, 97, 104}) {
            byte[] bad = frame.clone();
            bad[offset] = (byte)255;
            reject(bad);
        }
        for (int offset : new int[]{3, 7, 17, 92}) {
            reject(ByteBuffer.wrap(frame.clone()).putFloat(offset, Float.NaN).array());
            reject(ByteBuffer.wrap(frame.clone()).putFloat(offset, Float.POSITIVE_INFINITY).array());
        }
        reject(ByteBuffer.wrap(frame.clone()).put(91, (byte)21).array());
        reject(ByteBuffer.wrap(frame.clone()).putFloat(92, 0f).array());
        reject(ByteBuffer.wrap(frame.clone()).putInt(99, 0).array());
        byte[] duplicate = Arrays.copyOf(frame, 113);
        duplicate[96] = 2;
        System.arraycopy(frame, 97, duplicate, 105, 8);
        reject(duplicate);
        System.out.println("PASS LAN HUD request compatibility, display items, wear, privacy, icons and malformed frames");
    }
}
