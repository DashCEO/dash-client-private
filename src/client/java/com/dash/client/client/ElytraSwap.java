package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.Properties;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** Adaptation of ElytraSwap using Dash's inventory swap and binding support. */
public final class ElytraSwap {
    private static final ActionOptions CONFIG = new ActionOptions("dash-elytra-swap.properties", ElytraSwap::capture);
    private static final int CHEST = InventoryMenu.ARMOR_SLOT_END - 1 - EquipmentSlot.CHEST.getIndex();
    private static boolean enabled;
    private static boolean openInventory;
    private static KeyMapping swapKey;
    private static KeyMapping fireworkKey;
    private static LocalPlayer owner;
    private static InventoryScreen screen;
    private static Runnable pending;
    private static int delay;
    private static int recovery;

    private ElytraSwap() {}

    static void register() {
        if (!CONFIG.register(ElytraSwap::apply)) return;
        swapKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.dash-client.elytra-swap",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, KeyMapping.Category.MISC));
        fireworkKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.dash-client.elytra-firework",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F, KeyMapping.Category.MISC));
        DashBindInput.register(swapKey, ElytraSwap::requestSwap);
        DashBindInput.register(fireworkKey, ElytraSwap::requestFirework);
        ClientTickEvents.END_CLIENT_TICK.register(ElytraSwap::onTick);
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> reset());
    }

    static boolean isEnabled() { return enabled && !SaveMode.isPaused(); }
    static void toggle() {
        if (SaveMode.isPaused()) return;
        reset();
        enabled = !enabled;
        CONFIG.save();
    }
    static void disable() { enabled = false; reset(); }
    public static boolean blocksMovement() { return owner != null && isEnabled(); }

    static boolean defaultShortcut(KeyMapping mapping) {
        return mapping != null && (mapping == swapKey || mapping == fireworkKey) && mapping.isDefault();
    }

    static KeyMapping keyFor(String id) {
        return switch (id) {
            case "elytra.swapKey" -> swapKey;
            case "elytra.fireworkKey" -> fireworkKey;
            default -> null;
        };
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(binding("elytra.swapKey", text("Клавіша обміну", "Клавиша свапа", "Swap key")));
        out.add(binding("elytra.fireworkKey", text("Клавіша феєрверка", "Клавиша фейерверка", "Firework key")));
        out.add(DashModuleSettings.toggle("elytra.openInventory", text("Відкрити інвентар", "Открывать инвентарь", "Open inventory"),
                text("Під час обміну спорядження", "Во время свапа", "During equipment swap"),
                () -> openInventory, value -> { openInventory = value; return CONFIG.save(); }));
    }

    private static DashModuleSettings.Control binding(String id, String label) {
        KeyMapping current = keyFor(id);
        Minecraft client = Minecraft.getInstance();
        String hint = current != null && client != null && client.options != null && InventoryBindSupport.conflicts(client, current)
                ? text("Клавіша зайнята. Вибери іншу", "Клавиша занята. Выбери другую", "Key in use. Choose another") : "";
        return new DashModuleSettings.Control(id, DashModuleSettings.Kind.TEXT, label, hint,
                () -> keyFor(id) == null ? "" : keyFor(id).getTranslatedKeyMessage().getString(), value -> {
                    String key = value.toString().strip().toLowerCase(java.util.Locale.ROOT);
                    KeyMapping binding = keyFor(id);
                    if (binding == null) return false;
                    if (key.isEmpty()) { InventoryBindSupport.unbind(Minecraft.getInstance(), binding); return true; }
                    return InventoryBindSupport.assign(Minecraft.getInstance(), binding,
                            InputConstants.getKey(key.startsWith("key.") ? key : "key.keyboard." + key));
                }, List.of(), 0, 0, 0);
    }

    static void capture(Properties p) {
        p.setProperty("module.ElytraSwap", Boolean.toString(enabled));
        p.setProperty("elytra.openInventory", Boolean.toString(openInventory));
        // Both native Dash key mappings are stored by Options and DashProfiles.
    }

    static boolean apply(Properties p) {
        try {
            boolean active = ActionOptions.flag(p, "module.ElytraSwap", enabled);
            boolean open = ActionOptions.flag(p, "elytra.openInventory", openInventory);
            reset();
            enabled = active;
            openInventory = open;
            return CONFIG.save();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static void reset() {
        owner = null;
        screen = null;
        pending = null;
        delay = 0;
        recovery = 0;
    }

    private static boolean ready(Minecraft client) {
        return isEnabled() && InventoryBindSupport.canInteract(client) && !InventoryBindSupport.busy(client)
                && client.player == client.getCameraEntity() && !client.player.isUsingItem()
                && !client.player.isHandsBusy() && !client.gameMode.isDestroying();
    }

    static boolean chestplate(ItemStack itemStack) {
        if (itemStack.isEmpty() || itemStack.is(Items.ELYTRA)) return false;
        var equippable = itemStack.get(DataComponents.EQUIPPABLE);
        return equippable != null && equippable.slot() == EquipmentSlot.CHEST;
    }

    // As in the source, search 0..8 first, then 9..35. Return the slot that actually matched.
    static int find(Inventory inventory, boolean wearingWings, boolean firework) {
        for (int i = 0; i < Inventory.INVENTORY_SIZE; ++i) {
            ItemStack stack = inventory.getItem(i);
            if (firework ? stack.is(Items.FIREWORK_ROCKET) : wearingWings ? chestplate(stack) : stack.is(Items.ELYTRA)) return i;
        }
        return -1;
    }

    private static boolean requestSwap(Minecraft client) {
        if (!ready(client)) return false;
        boolean wings = client.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA);
        int slot = find(client.player.getInventory(), wings, false);
        if (slot < 0) return false;
        ItemStack expected = client.player.getInventory().getItem(slot).copy();
        ItemStack worn = client.player.getItemBySlot(EquipmentSlot.CHEST).copy();
        var target = client.player.inventoryMenu.getSlot(CHEST);
        if ((!worn.isEmpty() && !target.mayPickup(client.player)) || !target.mayPlace(expected) || expected.getCount() != 1) return false;
        owner = client.player;
        if (openInventory) {
            screen = new InventoryScreen(owner);
            client.setScreen(screen);
        }
        owner.setSprinting(false);
        InventoryBindSupport.reserve(client, 250_000_000L);
        delay = 1;
        pending = () -> {
            if (!ItemStack.matches(owner.getInventory().getItem(slot), expected)
                    || !ItemStack.matches(owner.getItemBySlot(EquipmentSlot.CHEST), worn)
                    || (!worn.isEmpty() && !target.mayPickup(owner)) || !target.mayPlace(expected)) return;
            if (CombatEquipment.equipArmor(client, owner, slot, CHEST)) {
                client.gui.setOverlayMessage(Component.literal(wings
                        ? text("Одягнено нагрудник", "Надет нагрудник", "Chestplate equipped")
                        : text("Одягнено елітри", "Надеты элитры", "Elytra equipped")), false);
            }
        };
        return true;
    }

    private static void onTick(Minecraft client) {
        if (owner == null) return;
        if (!isEnabled() || owner != client.player || !owner.isAlive() || client.level != owner.level()
                || client.gameMode == null || client.getConnection() == null || client.screen != screen
                || !owner.inventoryMenu.getCarried().isEmpty() || owner.containerMenu != owner.inventoryMenu
                || WardenModule.isRunning() || owner.isUsingItem()) {
            reset();
            return;
        }
        if (pending != null) {
            if (delay > 0) { --delay; return; }
            Runnable action = pending;
            pending = null;
            recovery = 2;
            action.run();
        } else if (--recovery <= 0) {
            reset();
        }
    }

    private static boolean requestFirework(Minecraft client) {
        if (!isEnabled() || !client.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) return false;
        if (owner != null || InventoryBindSupport.busy(client)) return true;
        if (!ready(client)) return false;
        LocalPlayer player = client.player;
        Inventory inventory = player.getInventory();
        int source = find(inventory, true, true);
        if (source < 0) return false; // Leave vanilla F available if the rocket action cannot start.
        int selected = inventory.getSelectedSlot();
        boolean temporarySwap = !Inventory.isHotbarSlot(source);
        ItemStack displaced = inventory.getItem(selected).copy();
        ItemStack rocket = inventory.getItem(source).copy();
        if (temporarySwap) {
            if (!InventoryBindSupport.swap(client, source, selected)) return false;
        } else {
            inventory.setSelectedSlot(source);
        }
        try {
            if (ItemStack.matches(player.getMainHandItem(), rocket)) {
                InteractionResult result = client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
                if (result instanceof InteractionResult.Success success) {
                    if (success.swingSource() == InteractionResult.SwingSource.CLIENT) player.swing(InteractionHand.MAIN_HAND);
                    client.gui.setOverlayMessage(Component.literal(text("Використано феєрверк", "Использован фейерверк", "Firework used")), false);
                }
            }
        } finally {
            if (!temporarySwap) inventory.setSelectedSlot(selected);
            else if (ItemStack.matches(inventory.getItem(source), displaced)
                    && (inventory.getItem(selected).isEmpty()
                        || ItemStack.isSameItemSameComponents(inventory.getItem(selected), rocket))) {
                InventoryBindSupport.swap(client, source, selected);
            }
            InventoryBindSupport.reserve(client, 100_000_000L);
        }
        return true;
    }
}
