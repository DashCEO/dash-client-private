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
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;

final class CombatEquipment {
    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final long ARMOR_INTERVAL_NANOS = 100_000_000L;
    private static final long TOTEM_INTERVAL_NANOS = 100_000_000L;
    private static final int CRYSTAL_HAZARD = 1;
    private static final int TNT_HAZARD = 2;
    private static final int TRIDENT_HAZARD = 4;

    private static long nextArmorAt;
    private static LocalPlayer totemPlayer;
    private static long nextTotemAt;
    private static TotemRestore totemRestore;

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
            if (equipment == EquipmentSlot.CHEST && ElytraSwap.isEnabled() && player.getItemBySlot(equipment).is(Items.ELYTRA)) continue;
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

    static boolean equipArmor(Minecraft client, LocalPlayer player, int source, int destination) {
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
        if (totemPausedForFood(player)) return false;
        boolean falling = on(Option.TOTEM_FALL) && !player.isFallFlying()
                && player.getDeltaMovement().y < -0.8 && player.fallDistance > 5.0;
        if (falling) return true;
        if (!on(Option.TOTEM_HAND) && on(Option.TOTEM_KEEP_FIREWORK)
                && player.getOffhandItem().is(Items.FIREWORK_ROCKET)) return false;
        float health = player.getHealth() + (on(Option.TOTEM_ABSORPTION) ? player.getAbsorptionAmount() : 0.0F);
        Option threshold = on(Option.TOTEM_ELYTRA) && player.isFallFlying()
                ? Option.TOTEM_ELYTRA_HEALTH_HALVES : Option.TOTEM_HEALTH_HALVES;
        return health <= get(threshold) / 2.0F || nearbyTotemHazard(player);
    }

    static boolean reserveOffhand(Player player) {
        return !on(Option.TOTEM_HAND) && wantsTotem(player);
    }

    static boolean canEquipTotem(LocalPlayer player) {
        Minecraft client = Minecraft.getInstance();
        int destination = totemDestination(player);
        return client.player == player && !SwapBind.reservesSlot(client, destination)
                && chooseTotem(player, destination) >= 0;
    }

    private static boolean nearbyTotemHazard(Player player) {
        int hazards = get(Option.TOTEM_HAZARDS);
        if (hazards == 0) return false;
        double tntRange = get(Option.TOTEM_TNT_RANGE_HALVES) / 2.0;
        double range = 0.0;
        if ((hazards & CRYSTAL_HAZARD) != 0) range = 6.0;
        if ((hazards & TNT_HAZARD) != 0) range = Math.max(range, tntRange);
        if ((hazards & TRIDENT_HAZARD) != 0) range = Math.max(range, 15.0);

        return !player.level().getEntities(player, player.getBoundingBox().inflate(range), entity -> {
            if (!entity.isAlive()) return false;
            double distanceSquared = player.distanceToSqr(entity);
            if (entity instanceof EndCrystal) return (hazards & CRYSTAL_HAZARD) != 0 && distanceSquared <= 36.0;
            if (entity instanceof PrimedTnt tnt) {
                return (hazards & TNT_HAZARD) != 0 && tnt.getFuse() > 0 && distanceSquared <= tntRange * tntRange;
            }
            return entity instanceof ThrownTrident trident && (hazards & TRIDENT_HAZARD) != 0
                    && distanceSquared <= 225.0 && isApproaching(player, trident);
        }).isEmpty();
    }

    private static boolean isApproaching(Player player, ThrownTrident trident) {
        if (trident.getOwner() == player) return false;
        Vec3 velocity = trident.getDeltaMovement();
        double speedSquared = velocity.lengthSqr();
        if (speedSquared < 0.01) return false;
        Vec3 target = player.getBoundingBox().getCenter().subtract(trident.position());
        double ticks = target.dot(velocity) / speedSquared;
        return ticks > 0.0 && ticks <= 20.0 && target.subtract(velocity.scale(ticks)).lengthSqr() <= 2.25;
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
        int destination = totemDestination(player);
        boolean restoreEnabled = on(Option.TOTEM_RESTORE);
        if (!restoreEnabled || totemRestore != null && !totemRestore.stillOwned(player, destination)) totemRestore = null;
        if (!InventoryBindSupport.canInteract(client) || InventoryBindSupport.busy(client)
                || SwapBind.reservesSlot(client, destination)) return;

        long now = System.nanoTime();
        if (now < nextTotemAt) return;
        InteractionHand hand = destination == Inventory.SLOT_OFFHAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        if (totemPausedForFood(player) || player.isUsingItem() && player.getUsedItemHand() == hand) return;
        if (!wantsTotem(player)) {
            if (totemRestore != null) {
                nextTotemAt = now + TOTEM_INTERVAL_NANOS;
                restoreTotemSlot(client, player);
            }
            return;
        }

        int slot = chooseTotem(player, destination);
        if (slot < 0) return;
        nextTotemAt = now + TOTEM_INTERVAL_NANOS;
        Inventory inventory = player.getInventory();
        ItemStack displaced = inventory.getItem(destination).copy();
        ItemStack replacement = inventory.getItem(slot).copy();
        if (!InventoryBindSupport.swap(client, slot, destination)) return;
        if (!ItemStack.matches(inventory.getItem(destination), replacement)
                || !ItemStack.matches(inventory.getItem(slot), displaced)) return;
        if (!restoreEnabled) return;

        if (totemRestore != null) {
            totemRestore = slot == totemRestore.source() ? null
                    : new TotemRestore(totemRestore.source(), destination, totemRestore.displaced(), replacement);
        } else if (!displaced.isEmpty()) {
            totemRestore = new TotemRestore(slot, destination, displaced, replacement);
        }
    }

    private static void restoreTotemSlot(Minecraft client, LocalPlayer player) {
        TotemRestore restore = totemRestore;
        if (!SwapBind.reservesSlot(client, restore.source())
                && InventoryBindSupport.swap(client, restore.source(), restore.destination())
                && ItemStack.matches(player.getInventory().getItem(restore.destination()), restore.displaced())) {
            totemRestore = null;
        }
    }

    private static int totemDestination(Player player) {
        return on(Option.TOTEM_HAND) ? player.getInventory().getSelectedSlot() : Inventory.SLOT_OFFHAND;
    }

    private static int chooseTotem(LocalPlayer player, int destination) {
        Inventory inventory = player.getInventory();
        ItemStack current = inventory.getItem(destination);
        int otherHand = destination == Inventory.SLOT_OFFHAND ? inventory.getSelectedSlot() : Inventory.SLOT_OFFHAND;
        if (isUsableTotem(player, inventory.getItem(otherHand))) return -1;
        boolean currentUsable = isUsableTotem(player, current);
        boolean preferPlain = on(Option.TOTEM_PREFER_PLAIN);
        if (currentUsable && (!preferPlain || isPlainTotem(current))) return -1;
        return findTotem(inventory, preferPlain, currentUsable);
    }

    static int findTotem(Inventory inventory, boolean preferPlain, boolean plainOnly) {
        Player player = inventory.player;
        int destination = totemDestination(player);
        Minecraft client = Minecraft.getInstance();
        int first = -1;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (slot == destination || !isUsableTotem(player, stack)
                    || player instanceof LocalPlayer local && (!InventoryBindSupport.canSwap(local, slot, destination)
                        || local == client.player && SwapBind.reservesSlot(client, slot))) continue;
            if (isPlainTotem(stack) || !preferPlain && !plainOnly) return slot;
            if (first < 0) first = slot;
        }
        return plainOnly ? -1 : first;
    }

    private static boolean isUsableTotem(Player player, ItemStack stack) {
        return stack.is(Items.TOTEM_OF_UNDYING)
                && (!on(Option.TOTEM_SKIP_COOLDOWN) || !player.getCooldowns().isOnCooldown(stack));
    }

    private static boolean isPlainTotem(ItemStack stack) {
        return ItemStack.isSameItemSameComponents(stack, Items.TOTEM_OF_UNDYING.getDefaultInstance());
    }

    static void resetTotem() {
        totemPlayer = null;
        nextTotemAt = 0;
        totemRestore = null;
    }

    private record TotemRestore(int source, int destination, ItemStack displaced, ItemStack replacement) {
        boolean stillOwned(LocalPlayer player, int activeDestination) {
            Inventory inventory = player.getInventory();
            ItemStack held = inventory.getItem(destination);
            return activeDestination == destination && ItemStack.matches(inventory.getItem(source), displaced)
                    && (held.isEmpty() || ItemStack.matches(held, replacement));
        }
    }
}
