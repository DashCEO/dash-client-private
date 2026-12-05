package com.dash.client.client;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * One-at-a-time chest operations. All methods and packet notifications run on Minecraft's thread.
 * No inventory prediction is used: each quick move is accepted only after authoritative slot updates.
 */
public final class WardenContainerOps {
    public enum Kind { CHEST }
    public enum Direction { TAKE }
    public enum Result { IDLE, WAITING, OPENED, TRANSFERRED, EMPTY, FULL, ERROR }

    private enum Operation { NONE, OPEN, TRANSFER }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long TIMEOUT_NANOS = 5_000_000_000L;
    private static WardenContainerOps observer;

    private LocalPlayer owner;
    private ClientLevel level;
    private BlockPos position;
    private ChestMenu menu;
    private Operation operation = Operation.NONE;
    private Result result = Result.IDLE;
    private String error = "";
    private long deadline;
    private int openContainerId = -1;
    private boolean contentsReceived;
    private boolean reserved;
    private boolean draining;
    private boolean clickPending;
    private int sourceIndex = -1;
    private int initialRevision;
    private boolean revisionAdvanced;
    private final BitSet acknowledgedSlots = new BitSet();
    private List<ItemStack> before = List.of();
    private ItemStack movingStack = ItemStack.EMPTY;
    private int inventoryCountBefore;

    public boolean beginOpen(Minecraft client, BlockPos pos, Kind kind) {
        if (!onClientThread(client)) return false;
        if (operation != Operation.NONE || draining || menu != null) {
            return fail("A container operation is already active");
        }
        if (kind != Kind.CHEST || !ready(client) || pos == null) {
            return fail("Player or world is unavailable");
        }
        if (observer != null && observer != this || ConsumableBind.busy(client) || SwapBind.serializing(client)) {
            return fail("Another inventory operation is active");
        }
        if (client.screen != null || client.player.containerMenu != client.player.inventoryMenu
                || !client.player.inventoryMenu.getCarried().isEmpty() || client.player.isUsingItem()
                || client.player.isShiftKeyDown()
                || AutoBuy.isEnabled() || AutoSell.isEnabled()) {
            return fail("Close other inventory screens, release sneak and finish the current item operation");
        }
        if (!client.level.hasChunkAt(pos)
                || !(client.level.getBlockState(pos).getBlock() instanceof ChestBlock)
                || ChestBlock.isChestBlockedAt(client.level, pos)) {
            return fail("The chest is unavailable or blocked");
        }
        Vec3 eye = client.player.getEyePosition();
        BlockHitResult hit = client.level.clip(new ClipContext(eye, Vec3.atCenterOf(pos),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
        double range = client.player.blockInteractionRange();
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)
                || eye.distanceToSqr(hit.getLocation()) > range * range) {
            return fail("The chest is out of reach or obstructed");
        }

        owner = client.player;
        level = client.level;
        position = pos.immutable();
        openContainerId = -1;
        contentsReceived = false;
        error = "";
        operation = Operation.OPEN;
        result = Result.WAITING;
        deadline = System.nanoTime() + TIMEOUT_NANOS;
        observer = this;
        reserve(client);
        try {
            client.gameMode.useItemOn(owner, InteractionHand.MAIN_HAND, hit);
            return true;
        } catch (RuntimeException exception) {
            LOGGER.warn("Warden could not open chest {}", pos, exception);
            return fail("Chest interaction failed: " + exception.getClass().getSimpleName());
        }
    }

    /** Starts draining the currently owned chest, never issuing more than one outstanding click. */
    public boolean beginTransfer(Minecraft client, Direction direction) {
        if (!onClientThread(client)) return false;
        if (direction != Direction.TAKE || operation != Operation.NONE || draining
                || result != Result.OPENED || !validMenu(client)) {
            return fail("No confirmed chest is open");
        }
        draining = true;
        result = Result.WAITING;
        return sendNext(client);
    }

    public Result tick(Minecraft client) {
        if (!onClientThread(client)) return Result.ERROR;
        if (result == Result.ERROR || result == Result.IDLE) return result;
        if (!ready(client) || client.player != owner || client.level != level) {
            fail("Player, connection or world changed");
            return result;
        }
        reserve(client);
        if (operation == Operation.OPEN) {
            if (contentsReceived && menu != null && validMenu(client)) {
                operation = Operation.NONE;
                result = Result.OPENED;
            } else if (owner.containerMenu != owner.inventoryMenu
                    && (!(owner.containerMenu instanceof ChestMenu)
                    || openContainerId >= 0 && owner.containerMenu.containerId != openContainerId)) {
                fail("A different container opened");
            } else if (System.nanoTime() >= deadline) {
                fail("The server did not open and synchronize the chest");
            }
            return result;
        }
        if (menu != null && !validMenu(client)) {
            fail("The chest closed or a different screen took control");
            return result;
        }
        if (!draining) return result;
        if (!clickPending) {
            sendNext(client);
            return result;
        }
        if (transferConfirmed()) {
            clickPending = false;
            operation = Operation.NONE;
            before = List.of();
            movingStack = ItemStack.EMPTY;
            result = Result.TRANSFERRED;
        } else if (System.nanoTime() >= deadline) {
            fail("The server did not confirm the item transfer; no retry was sent");
        } else {
            result = Result.WAITING;
        }
        return result;
    }

    private boolean sendNext(Minecraft client) {
        if (!validMenu(client) || !menu.getCarried().isEmpty()) {
            return fail("The chest or carried item changed");
        }
        if (ConsumableBind.busy(client) || SwapBind.serializing(client)) {
            return fail("Another item operation took control of the inventory");
        }
        boolean nonempty = false;
        int eligible = -1;
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            if (isPlayerSlot(slot, owner) || !slot.hasItem()) continue;
            nonempty = true;
            if (slot.mayPickup(owner) && hasSpaceInMenu(slot.getItem())) {
                eligible = i;
                break;
            }
        }
        if (eligible < 0) {
            operation = Operation.NONE;
            draining = false;
            result = nonempty ? Result.FULL : Result.EMPTY;
            return true;
        }

        sourceIndex = eligible;
        before = snapshot(menu);
        movingStack = before.get(sourceIndex).copy();
        inventoryCountBefore = countPlayer(menu, owner, movingStack);
        initialRevision = menu.getStateId();
        revisionAdvanced = false;
        acknowledgedSlots.clear();
        clickPending = true;
        operation = Operation.TRANSFER;
        result = Result.WAITING;
        deadline = System.nanoTime() + TIMEOUT_NANOS;
        try {
            // The empty prediction map truthfully reports that no local slots were mutated. Unlike
            // handleInventoryMouseClick, this lets vanilla return its authoritative slot changes.
            // The real container/revision is retained; no forced resync or optimistic write occurs.
            client.getConnection().send(new ServerboundContainerClickPacket(menu.containerId,
                    initialRevision, (short) sourceIndex, (byte) 0, ClickType.QUICK_MOVE,
                    Int2ObjectMaps.emptyMap(), HashedStack.EMPTY));
            return true;
        } catch (RuntimeException exception) {
            LOGGER.warn("Warden could not transfer slot {} in chest {}", sourceIndex, position, exception);
            return fail("Item transfer failed: " + exception.getClass().getSimpleName());
        }
    }

    private boolean transferConfirmed() {
        if (!revisionAdvanced || !acknowledgedSlots.get(sourceIndex)
                || menu.slots.size() != before.size()) return false;
        ItemStack source = menu.slots.get(sourceIndex).getItem();
        if (!source.isEmpty() && !ItemStack.isSameItemSameComponents(source, movingStack)) return false;
        int removed = movingStack.getCount() - source.getCount();
        if (removed <= 0 || countPlayer(menu, owner, movingStack) - inventoryCountBefore != removed) return false;

        boolean destinationConfirmed = false;
        for (int i = 0; i < before.size(); i++) {
            ItemStack prior = before.get(i);
            ItemStack current = menu.slots.get(i).getItem();
            if (ItemStack.matches(prior, current)) continue;
            if (!acknowledgedSlots.get(i)) return false;
            if (isPlayerSlot(menu.slots.get(i), owner)) {
                if (!current.isEmpty() && !ItemStack.isSameItemSameComponents(current, movingStack)) return false;
                if (!prior.isEmpty() && !ItemStack.isSameItemSameComponents(prior, movingStack)) return false;
                destinationConfirmed = true;
            } else if (i != sourceIndex) {
                // Another player or plugin changed this chest concurrently. Do not guess or resend.
                return false;
            }
        }
        return destinationConfirmed;
    }

    private boolean hasSpaceInMenu(ItemStack stack) {
        for (Slot slot : menu.slots) {
            if (!isPlayerSlot(slot, owner) || !slot.mayPlace(stack)) continue;
            ItemStack present = slot.getItem();
            int maximum = Math.min(stack.getMaxStackSize(), slot.getMaxStackSize(stack));
            if (present.isEmpty() && maximum > 0
                    || ItemStack.isSameItemSameComponents(present, stack) && present.getCount() < maximum) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasFreeSlot(LocalPlayer player) {
        if (player == null) return false;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            if (player.getInventory().getItem(i).isEmpty()) return true;
        }
        return false;
    }

    /** An inventory with no empty slot can still receive a matching stack from the next chest. */
    public static boolean hasInventoryCapacity(LocalPlayer player) {
        if (player == null) return false;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty() || stack.getCount()
                    < Math.min(stack.getMaxStackSize(), player.getInventory().getMaxStackSize())) return true;
        }
        return false;
    }

    /** Unlike hasFreeSlot, this also recognizes room in matching partially filled stacks. */
    public static boolean hasSpaceFor(LocalPlayer player, ItemStack stack) {
        if (player == null || stack.isEmpty()) return false;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack present = player.getInventory().getItem(i);
            if (present.isEmpty() || ItemStack.isSameItemSameComponents(present, stack)
                    && present.getCount() < Math.min(stack.getMaxStackSize(), player.getInventory().getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    public String error() { return error; }
    public BlockPos containerPos() { return position; }
    public boolean busy() { return operation != Operation.NONE || draining; }

    /** Closes only a menu this helper opened, never an unrelated screen. */
    public void close(Minecraft client) {
        if (!onClientThread(client)) return;
        if (owner != null && client.player == owner && menu != null && owner.containerMenu == menu) {
            owner.closeContainer();
        }
        clear();
    }

    public void reset(Minecraft client) { close(client); }

    private void clear() {
        if (observer == this) observer = null;
        if (reserved) InventoryBindSupport.clearReservation();
        reserved = false;
        owner = null;
        level = null;
        menu = null;
        position = null;
        before = List.of();
        movingStack = ItemStack.EMPTY;
        acknowledgedSlots.clear();
        operation = Operation.NONE;
        result = Result.IDLE;
        draining = false;
        clickPending = false;
        openContainerId = -1;
        contentsReceived = false;
    }

    private boolean fail(String message) {
        error = message;
        result = Result.ERROR;
        operation = Operation.NONE;
        draining = false;
        clickPending = false;
        if (observer == this) observer = null;
        if (reserved) InventoryBindSupport.clearReservation();
        reserved = false;
        return false;
    }

    private boolean onClientThread(Minecraft client) {
        if (client != null && client.isSameThread()) return true;
        error = "Container operations must run on the Minecraft client thread";
        return false;
    }

    private boolean validMenu(Minecraft client) {
        return ready(client) && client.player == owner && client.level == level && menu != null
                && owner.containerMenu == menu && menu.containerId == openContainerId
                && menu.getCarried().isEmpty()
                && client.screen instanceof AbstractContainerScreen<?> screen && screen.getMenu() == menu
                && position != null && owner.isWithinBlockInteractionRange(position, 1.0);
    }

    private static boolean ready(Minecraft client) {
        return client.player != null && client.level != null && client.gameMode != null
                && client.getConnection() != null && client.player.isAlive() && !client.player.isSpectator()
                && !SaveMode.isPaused();
    }

    private void reserve(Minecraft client) {
        InventoryBindSupport.reserve(client, TIMEOUT_NANOS);
        reserved = true;
    }

    private static boolean isPlayerSlot(Slot slot, LocalPlayer player) {
        return slot.container == player.getInventory() && slot.getContainerSlot() >= 0
                && slot.getContainerSlot() < Inventory.INVENTORY_SIZE;
    }

    private static List<ItemStack> snapshot(AbstractContainerMenu menu) {
        List<ItemStack> stacks = new ArrayList<>(menu.slots.size());
        for (Slot slot : menu.slots) stacks.add(slot.getItem().copy());
        return stacks;
    }

    private static int countPlayer(AbstractContainerMenu menu, LocalPlayer player, ItemStack stack) {
        int count = 0;
        for (Slot slot : menu.slots) {
            if (isPlayerSlot(slot, player) && ItemStack.isSameItemSameComponents(slot.getItem(), stack)) {
                count += slot.getItem().getCount();
            }
        }
        return count;
    }

    public static void onOpenScreen(Minecraft client, ClientboundOpenScreenPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || current.operation != Operation.OPEN) return;
        if (client.player.containerMenu instanceof ChestMenu chest && chest.containerId == packet.getContainerId()
                && (chest.getRowCount() == 3 || chest.getRowCount() == 6)) {
            current.menu = chest;
            current.openContainerId = packet.getContainerId();
        } else {
            current.fail("The server opened a different kind of container");
        }
    }

    public static void onContainerContent(Minecraft client, ClientboundContainerSetContentPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || packet.containerId() != current.openContainerId
                || current.menu == null || packet.items().size() != current.menu.slots.size()) return;
        if (current.operation == Operation.OPEN) {
            current.contentsReceived = packet.carriedItem().isEmpty();
        } else if (current.clickPending) {
            current.acknowledgedSlots.set(0, current.menu.slots.size());
            current.observeRevision(packet.stateId());
        }
    }

    public static void onContainerSlot(Minecraft client, ClientboundContainerSetSlotPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || !current.clickPending
                || packet.getContainerId() != current.openContainerId || current.menu == null
                || packet.getSlot() < 0 || packet.getSlot() >= current.menu.slots.size()) return;
        current.acknowledgedSlots.set(packet.getSlot());
        current.observeRevision(packet.getStateId());
    }

    public static void onPlayerInventory(Minecraft client, ClientboundSetPlayerInventoryPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || !current.clickPending || current.menu == null) return;
        for (int i = 0; i < current.menu.slots.size(); i++) {
            Slot slot = current.menu.slots.get(i);
            if (isPlayerSlot(slot, current.owner) && slot.getContainerSlot() == packet.slot()) {
                current.acknowledgedSlots.set(i);
            }
        }
    }

    private void observeRevision(int revision) {
        int delta = (revision - initialRevision) & 32767;
        if (delta > 0 && delta < 16384) revisionAdvanced = true;
    }

    private static boolean observing(Minecraft client, WardenContainerOps current) {
        return current != null && client.isSameThread() && client.player == current.owner
                && client.level == current.level && !SaveMode.isPaused();
    }
}
