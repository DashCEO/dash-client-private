package com.dash.client.client;

import static com.dash.client.client.CombatSuiteSettings.Feature.AUTO_GAPPLE;
import static com.dash.client.client.CombatSuiteSettings.Feature.AUTO_POTION;
import static com.dash.client.client.CombatSuiteSettings.Option.APPLE_HEALTH;
import static com.dash.client.client.CombatSuiteSettings.Option.POTION_EFFECTS;
import static com.dash.client.client.CombatSuiteSettings.Option.POTION_HEALTH;

import com.dash.client.client.core.DashRotationController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class CombatConsumables {
    private static final long POTION_INTERVAL_NANOS = 650_000_000L;
    private static long lastPotionAt;

    private CombatConsumables() {}

    static void tick(Minecraft client) {
        boolean apples = CombatSuiteSettings.active(AUTO_GAPPLE);
        boolean potions = CombatSuiteSettings.active(AUTO_POTION);
        if ((!apples && !potions) || !InventoryBindSupport.canInteract(client)
                || InventoryBindSupport.busy(client) || client.options.keyUse.isDown()
                || client.player.isUsingItem() || client.player.isHandsBusy()
                || client.gameMode.isDestroying() || client.getCameraEntity() != client.player) return;

        LocalPlayer player = client.player;
        if (totemAwaitingEquip(player)) return;
        if (apples && player.getHealth() <= CombatSuiteSettings.get(APPLE_HEALTH)
                && consumeApple(client, player)) return;

        long now = System.nanoTime();
        int effects = CombatSuiteSettings.get(POTION_EFFECTS);
        if (!potions || effects == 0 || lastPotionAt != 0 && now - lastPotionAt < POTION_INTERVAL_NANOS
                || Freelook.isActive(client) || DashRotationController.isActive() || !aimsAtFeet(player)) return;

        int slot = bestPotionSlot(player, effects);
        if (slot >= 0 && ConsumableBind.startAutomatic(client, slot, () -> CombatSuiteSettings.active(AUTO_POTION))) {
            lastPotionAt = now;
        }
    }

    static void reset() {
        lastPotionAt = 0;
    }

    private static boolean consumeApple(Minecraft client, LocalPlayer player) {
        Inventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        if (isApple(player.getOffhandItem()) && startApple(client, Inventory.SLOT_OFFHAND)) return true;
        if (isApple(player.getMainHandItem()) && startApple(client, selected)) return true;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (slot != selected && isApple(inventory.getItem(slot)) && startApple(client, slot)) return true;
        }
        return false;
    }

    private static boolean startApple(Minecraft client, int slot) {
        return ConsumableBind.startAutomatic(client, slot, () -> {
            LocalPlayer player = client.player;
            return CombatSuiteSettings.active(AUTO_GAPPLE) && player != null
                    && player.getHealth() <= CombatSuiteSettings.get(APPLE_HEALTH) && !totemAwaitingEquip(player);
        });
    }

    private static boolean isApple(ItemStack stack) {
        return stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE);
    }

    private static boolean totemAwaitingEquip(LocalPlayer player) {
        if (!DashClientClient.reserveOffhandForTotem(player) || player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) return false;
        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (inventory.getItem(slot).is(Items.TOTEM_OF_UNDYING)
                    && InventoryBindSupport.canSwap(player, slot, Inventory.SLOT_OFFHAND)) return true;
        }
        return false;
    }

    static boolean aimsAtFeet(LocalPlayer player) {
        if (!player.onGround() || player.getXRot() < 80.0F) return false;
        Vec3 eye = player.getEyePosition(1.0F);
        Vec3 end = eye.add(player.getViewVector(1.0F).scale(4.0));
        var hit = player.level().clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK || hit.getDirection() != Direction.UP) return false;
        Vec3 offset = hit.getLocation().subtract(player.position());
        return offset.horizontalDistanceSqr() <= .64 && offset.y >= -.65 && offset.y <= .35;
    }

    private static int bestPotionSlot(LocalPlayer player, int effects) {
        Inventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        int bestSlot = selected;
        int best = potionPriority(player, inventory.getSelectedItem(), effects);
        int offhand = potionPriority(player, player.getOffhandItem(), effects);
        if (offhand > best) {
            best = offhand;
            bestSlot = Inventory.SLOT_OFFHAND;
        }
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (slot == selected) continue;
            int candidate = potionPriority(player, inventory.getItem(slot), effects);
            if (candidate <= best || !InventoryBindSupport.canSwap(player, slot, selected)) continue;
            best = candidate;
            bestSlot = slot;
        }
        return best > 0 ? bestSlot : -1;
    }

    static int potionPriority(LocalPlayer player, ItemStack stack, int selectedEffects) {
        if (!stack.is(Items.SPLASH_POTION) || !ConsumableBind.canUse(player, stack)) return 0;
        var contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) return 0;
        int score = 0;
        for (var effect : contents.getAllEffects()) {
            var type = effect.getEffect();
            if (!type.value().isBeneficial()) return 0;
            if (type.equals(MobEffects.INSTANT_HEALTH)) {
                float health = player.getHealth() + player.getAbsorptionAmount();
                if ((selectedEffects & 2) != 0 && !player.isCreative() && !player.isInvertedHealAndHarm()
                        && health < player.getMaxHealth() && health <= CombatSuiteSettings.get(POTION_HEALTH)) {
                    score = Math.max(score, 1_000 + effect.getAmplifier());
                }
                continue;
            }

            int mask = type.equals(MobEffects.SPEED) ? 1 : type.equals(MobEffects.FIRE_RESISTANCE) ? 4
                    : type.equals(MobEffects.STRENGTH) ? 8 : 0;
            if ((selectedEffects & mask) == 0 || effect.getDuration() == 0) continue;
            var current = player.getEffect(type);
            if (current == null || effect.getAmplifier() > current.getAmplifier()) {
                score = Math.max(score, 1 + effect.getAmplifier());
            }
        }
        return score;
    }
}
