package com.dash.client.client;

import static com.dash.client.client.CombatSuiteSettings.get;
import static com.dash.client.client.CombatSuiteSettings.on;

import com.dash.client.client.CombatSuiteSettings.Feature;
import com.dash.client.client.CombatSuiteSettings.Option;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

final class CombatEquipment {
    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final long ARMOR_INTERVAL_NANOS = 100_000_000L;
    private static final long TOTEM_INTERVAL_NANOS = 100_000_000L;

    private static long nextArmorAt;
    private static LocalPlayer totemPlayer;
    private static long nextTotemAt;
    private static OffhandRestore offhandRestore;

    private CombatEquipment() {}

    static void tickArmor(Minecraft client) {
        LocalPlayer player = client.player;
        if (!CombatSuiteSettings.active(Feature.AUTO_ARMOR) || player == null) {
            nextArmorAt = 0;
            return;
        }
        if (!InventoryBindSupport.canInteract(client) || InventoryBindSupport.busy(client)
                || player.isUsingItem() || player.isHandsBusy()) return;

        if (on(Option.ARMOR_STATIONARY) && (player.input.keyPresses.forward()
                || player.input.keyPresses.backward() || player.input.keyPresses.left()
                || player.input.keyPresses.right() || player.input.keyPresses.jump()
                || player.getDeltaMovement().horizontalDistanceSqr() > 0.0001 || !player.onGround())) return;
        long now = System.nanoTime();
        if (now < nextArmorAt) return;
        nextArmorAt = now + ARMOR_INTERVAL_NANOS;

        Holder<Enchantment> protection = player.registryAccess().lookup(Registries.ENCHANTMENT)
                .flatMap(registry -> registry.get(Enchantments.PROTECTION)).orElse(null);
        for (EquipmentSlot equipment : ARMOR_SLOTS) {
            int destination = InventoryMenu.ARMOR_SLOT_END - 1 - equipment.getIndex();
            int source = findArmorUpgrade(player, equipment, destination, protection);
            if (source >= 0 && equipArmor(client, player, source, destination)) return;
        }
    }

    static int findArmorUpgrade(LocalPlayer player, EquipmentSlot equipment, int destination,
                                Holder<Enchantment> protection) {
        var menu = player.inventoryMenu;
        Slot target = menu.getSlot(destination);
        ItemStack current = target.getItem();
        if (!current.isEmpty() && !target.mayPickup(player)) return -1;

        double bestArmor = armorValue(current, equipment);
        int bestProtection = protectionLevel(current, protection);
        int bestSource = -1;
        for (int index = 0; index < Inventory.INVENTORY_SIZE; index++) {
            Slot source = menu.getSlot(InventoryBindSupport.menuSlot(index));
            ItemStack stack = source.getItem();
            var equippable = stack.get(DataComponents.EQUIPPABLE);
            if (equippable == null || equippable.slot() != equipment
                    || !equippable.canBeEquippedBy(player.getType()) || stack.getCount() != 1
                    || !source.mayPickup(player) || !target.mayPlace(stack)
                    || !current.isEmpty() && !source.mayPlace(current)) continue;

            double armor = armorValue(stack, equipment);
            int level = protectionLevel(stack, protection);
            if (armor > 0.0 && (armor > bestArmor || armor == bestArmor && level > bestProtection)) {
                bestArmor = armor;
                bestProtection = level;
                bestSource = index;
            }
        }
        return bestSource;
    }

    private static double armorValue(ItemStack stack, EquipmentSlot slot) {
        return stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                .compute(Attributes.ARMOR, 0.0, slot);
    }

    private static int protectionLevel(ItemStack stack, Holder<Enchantment> protection) {
        return protection == null ? 0 : EnchantmentHelper.getItemEnchantmentLevel(protection, stack);
    }

    private static boolean equipArmor(Minecraft client, LocalPlayer player, int source, int destination) {
        var inventory = player.getInventory();
        var menu = player.inventoryMenu;
        ItemStack upgrade = inventory.getItem(source).copy();
        if (Inventory.isHotbarSlot(source)) {
            client.gameMode.handleInventoryMouseClick(menu.containerId, destination, source, ClickType.SWAP, player);
            return ItemStack.matches(menu.getSlot(destination).getItem(), upgrade);
        }

        // A normal swap uses a hotbar button. Buffer in a non-selected slot so the cursor and main hand stay usable.
        int buffer = (inventory.getSelectedSlot() + 1) % Inventory.getSelectionSize();
        ItemStack buffered = inventory.getItem(buffer).copy();
        ItemStack equipped = menu.getSlot(destination).getItem().copy();
        if (!InventoryBindSupport.swap(client, source, buffer)) return false;
        try {
            if (!ItemStack.matches(inventory.getItem(source), buffered)
                    || !ItemStack.matches(inventory.getItem(buffer), upgrade)
                    || !ItemStack.matches(menu.getSlot(destination).getItem(), equipped)) return false;
            client.gameMode.handleInventoryMouseClick(menu.containerId, destination, buffer, ClickType.SWAP, player);
            return ItemStack.matches(menu.getSlot(destination).getItem(), upgrade);
        } finally {
            if (ItemStack.matches(inventory.getItem(source), buffered)
                    && (ItemStack.matches(inventory.getItem(buffer), equipped)
                        || ItemStack.matches(inventory.getItem(buffer), upgrade))) {
                InventoryBindSupport.swap(client, source, buffer);
            }
        }
    }

    static boolean wantsTotem(Player player) {
        return !totemPausedForFood(player) && (player.getHealth() <= get(Option.TOTEM_HEALTH_HALVES) / 2.0F
                || player.getDeltaMovement().y < -0.8 && player.fallDistance > 5.0);
    }

    private static boolean totemPausedForFood(Player player) {
        return on(Option.TOTEM_SKIP_FOOD) && player.isUsingItem() && player.getUseItem().has(DataComponents.FOOD);
    }

    static void tickTotem(Minecraft client) {
        LocalPlayer player = client.player;
        if (player != totemPlayer) {
            resetTotem();
            totemPlayer = player;
        }
        if (player == null || !player.isAlive()) {
            resetTotem();
            return;
        }
        boolean restoreEnabled = on(Option.TOTEM_RESTORE);
        if (!restoreEnabled || offhandRestore != null && !offhandRestore.stillOwned(player)) offhandRestore = null;
        if (!InventoryBindSupport.canInteract(client) || InventoryBindSupport.busy(client)
                || SwapBind.reservesOffhand(client)) return;

        long now = System.nanoTime();
        if (now < nextTotemAt) return;
        ItemStack current = player.getOffhandItem();
        // Opting out of swaps while eating also leaves the item currently in the offhand alone.
        if (totemPausedForFood(player)) return;
        if (!wantsTotem(player)) {
            if (offhandRestore != null) {
                nextTotemAt = now + TOTEM_INTERVAL_NANOS;
                restoreOffhand(client, player);
            }
            return;
        }

        boolean totemEquipped = current.is(Items.TOTEM_OF_UNDYING);
        boolean preferPlain = on(Option.TOTEM_PREFER_PLAIN);
        if (totemEquipped && (!preferPlain || isPlainTotem(current))) return;
        int slot = findTotem(player.getInventory(), preferPlain, totemEquipped);
        if (slot < 0) return;
        nextTotemAt = now + TOTEM_INTERVAL_NANOS;
        ItemStack displaced = current.copy();
        ItemStack replacement = player.getInventory().getItem(slot).copy();
        if (!InventoryBindSupport.swap(client, slot, Inventory.SLOT_OFFHAND)) return;
        if (!ItemStack.matches(player.getOffhandItem(), replacement)
                || !ItemStack.matches(player.getInventory().getItem(slot), displaced)) return;
        if (!restoreEnabled) return;

        if (offhandRestore != null) {
            offhandRestore = slot == offhandRestore.slot() ? null
                    : new OffhandRestore(offhandRestore.slot(), offhandRestore.displaced(), replacement);
        } else if (!displaced.isEmpty()) {
            offhandRestore = new OffhandRestore(slot, displaced, replacement);
        }
    }

    private static void restoreOffhand(Minecraft client, LocalPlayer player) {
        OffhandRestore restore = offhandRestore;
        if (player.isUsingItem() && player.getUsedItemHand() == InteractionHand.OFF_HAND) return;
        if (InventoryBindSupport.swap(client, restore.slot(), Inventory.SLOT_OFFHAND)
                && ItemStack.matches(player.getOffhandItem(), restore.displaced())) offhandRestore = null;
    }

    static int findTotem(Inventory inventory, boolean preferPlain, boolean plainOnly) {
        int first = -1;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.is(Items.TOTEM_OF_UNDYING)) continue;
            if (isPlainTotem(stack) || !preferPlain && !plainOnly) return slot;
            if (first < 0) first = slot;
        }
        return plainOnly ? -1 : first;
    }

    private static boolean isPlainTotem(ItemStack stack) {
        return ItemStack.isSameItemSameComponents(stack, Items.TOTEM_OF_UNDYING.getDefaultInstance());
    }

    static void resetTotem() {
        totemPlayer = null;
        nextTotemAt = 0;
        offhandRestore = null;
    }

    private record OffhandRestore(int slot, ItemStack displaced, ItemStack replacement) {
        boolean stillOwned(LocalPlayer player) {
            return ItemStack.matches(player.getInventory().getItem(slot), displaced)
                    && (player.getOffhandItem().isEmpty() || ItemStack.matches(player.getOffhandItem(), replacement));
        }
    }
}
