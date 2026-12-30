package com.dash.client.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** A display-only LAN snapshot. Never serialize a stack, arbitrary component, player ID or packet. */
final class LanHud {
    static final int KIND = 43;
    // Negative echo and out-of-range key mask make this invalid input on pre-HUD companions.
    private static final byte[] REQUEST = ByteBuffer.allocate(12).putInt(-1).putLong(0x4441534848554401L).array();
    private static final EquipmentSlot[] EQUIPMENT = {
        EquipmentSlot.OFFHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final int HOTBAR = 9, SLOTS = HOTBAR + EQUIPMENT.length;
    private static final int ICON_LIMIT = 40, ICON_BYTES = 8, BASE_BYTES = 27 + SLOTS * 5;
    private static final int MAX_LEVEL = 1_000_000, MAX_HEART_POINTS = 1024;

    private LanHud() {}
    static byte[] request() { return REQUEST.clone(); }
    static boolean requested(byte[] frame) { return Arrays.equals(frame, REQUEST); }

    private static ItemStack stack(LocalPlayer p, int index) {
        return index < HOTBAR ? p.getInventory().getItem(index) : p.getItemBySlot(EQUIPMENT[index - HOTBAR]);
    }

    static void writeItem(ByteBuffer b, ItemStack stack) {
        Item item = stack.getItem();
        int id = Item.getId(item);
        if (stack.isEmpty() || id <= 0 || id > 65535
                || !BuiltInRegistries.ITEM.getKey(item).getNamespace().equals("minecraft")) {
            b.putInt(0).put((byte)0);
            return;
        }
        // Bound wear by the display item's vanilla durability, excluding all custom components.
        int max = item.components().getOrDefault(DataComponents.MAX_DAMAGE, 0);
        int damage = Math.clamp(stack.getDamageValue(), 0, Math.min(max, 65535));
        b.putShort((short)id).put((byte)Math.min(99, stack.getCount())).putShort((short)damage);
    }

    private static ItemStack readItem(ByteBuffer b) throws IOException {
        int id = Short.toUnsignedInt(b.getShort()), count = Byte.toUnsignedInt(b.get()), wear = Short.toUnsignedInt(b.getShort());
        if (id == 0 && count == 0 && wear == 0) return ItemStack.EMPTY;
        if (id == 0 || id >= BuiltInRegistries.ITEM.size() || count == 0 || count > 99) throw invalid();
        ItemStack display = LanPose.display(id);
        if (display.isEmpty() || Item.getId(display.getItem()) != id || wear > display.getMaxDamage()) throw invalid();
        display.setCount(count);
        if (wear != 0) display.setDamageValue(wear);
        return display;
    }

    private static float clipped(float x, int max) {
        return Float.isFinite(x) ? Math.clamp(x, 0f, (float)max) : 0;
    }

    static byte[] capture(Minecraft mc) {
        LocalPlayer p = mc.player;
        var icons = p.getActiveEffects();
        var b = ByteBuffer.allocate(BASE_BYTES + ICON_BYTES * Math.min(icons.size(), ICON_LIMIT));
        b.put((byte)KIND).put((byte)((p.onGround() ? 1 : 0) | (p.isSprinting() ? 2 : 0)));
        b.put((byte)p.getInventory().getSelectedSlot()).putFloat(clipped(p.getHealth(), MAX_HEART_POINTS))
                .putFloat(clipped(p.getAbsorptionAmount(), MAX_HEART_POINTS))
                .putShort((short)Math.clamp(p.getAirSupply(), -20, 300))
                .putInt(Math.clamp(p.experienceLevel, 0, MAX_LEVEL)).putFloat(clipped(p.experienceProgress, 1));
        for (int i = 0; i < SLOTS; i++) writeItem(b, stack(p, i));
        // Only the two visible gauges, no equipment modifiers or arbitrary attributes.
        b.put((byte)Math.clamp(p.getArmorValue(), 0, 20)).putFloat(Math.max(1f, clipped(p.getMaxHealth(), MAX_HEART_POINTS)));
        int offset = b.position(), count = 0;
        b.put((byte)0);
        for (var icon : icons) {
            if (count == ICON_LIMIT) break;
            if (!icon.showIcon() || !icon.isInfiniteDuration() && icon.getDuration() <= 0) continue;
            var effect = icon.getEffect().value();
            int id = BuiltInRegistries.MOB_EFFECT.getId(effect);
            if (id < 0 || id > 65535 || !BuiltInRegistries.MOB_EFFECT.getKey(effect).getNamespace().equals("minecraft")) continue;
            b.putShort((short)id).putInt(icon.getDuration()).put((byte)icon.getAmplifier()).put((byte)(icon.isAmbient() ? 1 : 0));
            count++;
        }
        b.put(offset, (byte)count);
        return b.hasRemaining() ? Arrays.copyOf(b.array(), b.position()) : b.array();
    }

    record Snapshot(int flags, int selected, float health, float absorption, int air, int level, float progress,
                    ItemStack[] items, int armor, float maxHealth, Map<Holder<MobEffect>, MobEffectInstance> icons) {}

    private static IOException invalid() { return new IOException("Invalid LAN HUD"); }

    static Snapshot decode(byte[] frame) throws IOException {
        if (frame == null || frame.length < BASE_BYTES || frame.length > BASE_BYTES + ICON_LIMIT * ICON_BYTES) throw invalid();
        var b = ByteBuffer.wrap(frame);
        if (b.get() != KIND) throw invalid();
        int flags = b.get(), selected = b.get();
        float health = b.getFloat(), absorption = b.getFloat();
        int air = b.getShort(), level = b.getInt();
        float progress = b.getFloat();
        if ((flags & ~3) != 0 || selected < 0 || selected >= HOTBAR || air < -20 || air > 300
                || level < 0 || level > MAX_LEVEL || !(progress >= 0 && progress <= 1)
                || !(health >= 0 && health <= MAX_HEART_POINTS && absorption >= 0 && absorption <= MAX_HEART_POINTS)) throw invalid();
        ItemStack[] items = new ItemStack[SLOTS];
        for (int i = 0; i < SLOTS; i++) items[i] = readItem(b);
        int armor = b.get();
        float maxHealth = b.getFloat();
        if (armor < 0 || armor > 20 || !(maxHealth >= 1 && maxHealth <= MAX_HEART_POINTS)) throw invalid();
        int count = Byte.toUnsignedInt(b.get());
        if (b.remaining() != count * ICON_BYTES) throw invalid();
        Map<Holder<MobEffect>, MobEffectInstance> icons = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            int id = Short.toUnsignedInt(b.getShort()), ticks = b.getInt(), strength = Byte.toUnsignedInt(b.get()), ambient = b.get();
            if (id >= BuiltInRegistries.MOB_EFFECT.size() || ticks < -1 || ticks == 0 || (ambient & ~1) != 0) throw invalid();
            var effect = BuiltInRegistries.MOB_EFFECT.get(id).orElseThrow(LanHud::invalid);
            if (!effect.key().identifier().getNamespace().equals("minecraft") || icons.containsKey(effect)) throw invalid();
            icons.put(effect, new MobEffectInstance(effect, ticks, strength, ambient == 1, false, true));
        }
        return new Snapshot(flags, selected, health, absorption, air, level, progress, items, armor, maxHealth, icons);
    }

    static void apply(LocalPlayer p, byte[] frame) throws IOException {
        // Only LanScene's disconnected display player can receive a snapshot. Parse completely first.
        if (p == null || !p.noPhysics || p.connection.getConnection().isConnected()) throw invalid();
        var s = decode(frame);
        var inventory = p.getInventory();
        inventory.setSelectedSlot(s.selected);
        for (int i = 0; i < SLOTS; i++) {
            if (ItemStack.matches(stack(p, i), s.items[i])) continue;
            if (i < HOTBAR) inventory.setItem(i, s.items[i]);
            else p.setItemSlot(EQUIPMENT[i - HOTBAR], s.items[i]);
        }
        p.setExperienceValues(s.progress, 0, s.level);
        p.setAirSupply(s.air);
        p.setOnGround((s.flags & 1) != 0);
        if (p.isSprinting() != ((s.flags & 2) != 0)) p.setSprinting((s.flags & 2) != 0);
        // Vanilla clamps both setters. The replica has no server attributes or effect modifiers.
        if (p.getMaxAbsorption() < s.absorption) p.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(MAX_HEART_POINTS);
        if (p.getMaxHealth() != s.maxHealth) p.getAttribute(Attributes.MAX_HEALTH).setBaseValue(s.maxHealth);
        if (p.getArmorValue() != s.armor) p.getAttribute(Attributes.ARMOR).setBaseValue(s.armor);
        p.setHealth(Math.max(1, s.health));
        p.setAbsorptionAmount(s.absorption);
        // Do not run effect callbacks on the replica.
        var effects = p.getActiveEffectsMap();
        effects.clear();
        effects.putAll(s.icons);
    }
}
