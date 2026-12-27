package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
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
 * One open per chest, with ordinary vanilla clicks on Minecraft's client thread.
 * Successful predictions rarely have individual echoes. Keep the menu open until the
 * server has had a chance to correct the batch and verify the final slot contents.
 */
public final class WardenContainerOps {
    public enum Kind { CHEST }
    public enum Direction { TAKE }
    public enum Result { IDLE, WAITING, OPENED, EMPTY, FULL, ERROR }

    private enum Operation { NONE, OPEN, VERIFY }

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
    private long openedAtNanos;
    private boolean contentsReceived;
    private boolean reserved;
    private boolean awaitingCorrections;
    private List<ItemStack> tentative = List.of();
    private int tentativeMoves;
    private int serverUpdates;
    private Result terminalResult;

    public boolean beginOpen(Minecraft client, BlockPos pos, Kind kind) {
        return beginOpen(client, pos, kind, false);
    }

    boolean beginOpen(Minecraft client, BlockPos pos, Kind kind, boolean facing) {
        if (!onClientThread(client)) return false;
        if (operation != Operation.NONE || menu != null) {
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
        return interactChest(client, facing);
    }

    /** A single bounded pass over 27 or 54 chest slots, followed by at most nine hotbar swaps. */
    public boolean beginTransfer(Minecraft client, Direction direction) {
        if (!onClientThread(client)) return false;
        if (direction != Direction.TAKE || operation != Operation.NONE
                || result != Result.OPENED || !validMenu(client)) {
            return fail("No confirmed chest is open");
        }
        if (ConsumableBind.busy(client) || SwapBind.serializing(client) || owner.isUsingItem()) {
            return fail("Another item operation took control of the inventory");
        }
        try {
            // ChestMenu quick-moves into the hotbar first. Record empty slots before looting:
            // a tool or a partially filled stack already in the hotbar must stay in its slot.
            int vacant = 0;
            for (int index = 0; index < Inventory.SELECTION_SIZE; index++) {
                if (owner.getInventory().getItem(index).isEmpty()) vacant |= 1 << index;
            }
            int chestSlots = menu.getRowCount() * 9;
            for (int index = 0; index < chestSlots; index++) {
                Slot source = menu.slots.get(index);
                if (!source.hasItem() || !source.mayPickup(owner) || !hasSpaceInMenu(source.getItem())) continue;
                if (!takeStack(client, source)) return false;
            }
            if (tentativeMoves > 0 && !storeHotbarLoot(client, vacant)) return false;

            terminalResult = Result.EMPTY;
            for (int index = 0; index < chestSlots; index++) {
                Slot source = menu.slots.get(index);
                if (!source.hasItem()) continue;
                if (hasSpaceInMenu(source.getItem())) return fail("Chest contains items that cannot be taken");
                terminalResult = Result.FULL;
            }
            if (tentativeMoves == 0) {
                result = terminalResult;
                return true;
            }
            tentative = snapshot(menu);
            operation = Operation.VERIFY;
            result = Result.WAITING;
            deadline = System.nanoTime() + TIMEOUT_NANOS;
            awaitingCorrections = true;
            // Both vanilla handleContainerClick and handleClientCommand run on the server
            // game thread. Its normal stats reply follows any corrections from the batch.
            // This is an ordering barrier, NOT a slot acknowledgement. No stats are read.
            client.getConnection().send(new ServerboundClientCommandPacket(
                    ServerboundClientCommandPacket.Action.REQUEST_STATS));
            return true;
        } catch (RuntimeException exception) {
            LOGGER.warn("Warden could not transfer items from chest {}", position, exception);
            return fail("Item transfer failed: " + exception.getClass().getSimpleName());
        }
    }

    private boolean takeStack(Minecraft client, Slot source) {
        ItemStack previous = source.getItem().copy();
        int count = countPlayer(menu, owner, previous);
        // Vanilla supplies the menu revision, changed slots and cursor hash.
        client.gameMode.handleInventoryMouseClick(menu.containerId, source.index, 0, ClickType.QUICK_MOVE, owner);
        if (!validMenu(client)) return fail("Chest changed while taking items");
        ItemStack remaining = source.getItem();
        int removed = previous.getCount() - remaining.getCount();
        if (removed <= 0 || (!remaining.isEmpty() && !ItemStack.isSameItemSameComponents(previous, remaining))
                || countPlayer(menu, owner, previous) - count != removed) {
            return fail("Minecraft did not predict a valid chest transfer");
        }
        tentativeMoves++;
        return true;
    }

    private boolean storeHotbarLoot(Minecraft client, int vacant) {
        // SWAP against an empty main-inventory slot never places anything on the cursor.
        // QUICK_MOVE here would send the loot straight back into the open chest.
        for (int index = 0; index < Inventory.SELECTION_SIZE; index++) {
            if ((vacant & (1 << index)) == 0) continue;
            ItemStack stack = owner.getInventory().getItem(index);
            if (stack.isEmpty()) continue;
            for (Slot destination : menu.slots) {
                if (!isPlayerSlot(destination, owner) || Inventory.isHotbarSlot(destination.getContainerSlot())
                        || destination.hasItem() || !destination.mayPlace(stack)
                        || destination.getMaxStackSize(stack) < stack.getCount()) continue;
                ItemStack expected = stack.copy();
                client.gameMode.handleInventoryMouseClick(menu.containerId, destination.index, index, ClickType.SWAP, owner);
                if (!validMenu(client) || !owner.getInventory().getItem(index).isEmpty()
                        || !ItemStack.matches(expected, destination.getItem())) {
                    return fail("Could not move hotbar loot safely");
                }
                break;
            }
        }
        return true;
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
        } else if (!validMenu(client)) {
            fail("The chest closed or a different screen took control");
        } else if (operation == Operation.VERIFY) {
            if (!awaitingCorrections) {
                if (!matchesMenu()) {
                    fail("The server corrected the chest transfer; no clicks repeated");
                } else {
                    LOGGER.info("Warden completed {} quick moves at {} ({} inventory updates)",
                            tentativeMoves, position, serverUpdates);
                    operation = Operation.NONE;
                    result = terminalResult;
                    tentative = List.of();
                }
            } else if (System.nanoTime() >= deadline) {
                fail("Chest transfer could not be verified; no clicks repeated");
            }
        }
        return result;
    }

    private boolean matchesMenu() {
        if (tentative.size() != menu.slots.size() || !menu.getCarried().isEmpty()) return false;
        for (int i = 0; i < tentative.size(); i++) {
            if (!ItemStack.matches(tentative.get(i), menu.slots.get(i).getItem())) return false;
        }
        return true;
    }

    private static final Vec3[] AIM_POINTS = {
            new Vec3(.5, .5, .5), new Vec3(.5, .81, .5),
            new Vec3(.15, .74, .15), new Vec3(.85, .74, .15),
            new Vec3(.15, .74, .85), new Vec3(.85, .74, .85),
            new Vec3(.5, .16, .5)
    };

    /** Use the same unobstructed point for path selection, the camera and the actual click. */
    static BlockHitResult visibleHit(Minecraft client, Vec3 eye, BlockPos chest) {
        double reach = Math.min(WardenModule.SAFE_CHEST_REACH, client.player.blockInteractionRange());
        if (chest.distToCenterSqr(eye) > reach * reach || !client.level.hasChunkAt(chest)
                || !(client.level.getBlockState(chest).getBlock() instanceof ChestBlock)) return null;
        for (Vec3 offset : AIM_POINTS) {
            Vec3 point = offset.add(chest.getX(), chest.getY(), chest.getZ());
            BlockHitResult hit = client.level.clip(new ClipContext(eye, point,
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(chest)
                    && eye.distanceToSqr(hit.getLocation()) <= reach * reach) return hit;
        }
        return null;
    }

    /** Only a camera target. A preview never authorizes a click or changes interaction range. */
    static BlockHitResult preview(Minecraft client, Vec3 eye, BlockPos chest, double height) {
        if (!client.level.hasChunkAt(chest) || !(client.level.getBlockState(chest).getBlock() instanceof ChestBlock))
            return null;
        Vec3 goal = new Vec3(chest.getX() + .5, chest.getY() + height, chest.getZ() + .5);
        BlockHitResult hit = client.level.clip(new ClipContext(eye, goal,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(chest) ? hit : null;
    }

    static BlockHitResult facingHit(Minecraft client, BlockPos chest) {
        var player = client.player;
        double range = Math.min(WardenModule.SAFE_CHEST_REACH, player.blockInteractionRange());
        if (chest.distToCenterSqr(player.getEyePosition()) > range * range) return null;
        HitResult hit = player.pick(range, 1, false);
        return hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(chest) ? block : null;
    }

    private boolean interactChest(Minecraft client, boolean facing) {
        if (!ready(client) || owner != client.player || position == null || !client.level.hasChunkAt(position)
                || !(client.level.getBlockState(position).getBlock() instanceof ChestBlock)
                || ChestBlock.isChestBlockedAt(client.level, position)) return fail("The chest is unavailable or blocked");
        BlockHitResult hit = facing ? facingHit(client, position) : visibleHit(client, owner.getEyePosition(), position);
        if (hit == null) return fail("The chest is out of reach or obstructed");
        try {
            InteractionResult interaction = client.gameMode.useItemOn(owner, InteractionHand.MAIN_HAND, hit);
            if (interaction instanceof InteractionResult.Success success
                    && success.swingSource() == InteractionResult.SwingSource.CLIENT) {
                owner.swing(InteractionHand.MAIN_HAND);
            }
            if (interaction == InteractionResult.FAIL) return fail("Minecraft rejected the chest interaction");
            return true;
        } catch (RuntimeException exception) {
            LOGGER.warn("Warden could not interact with chest {}", position, exception);
            return fail("Chest interaction failed: " + exception.getClass().getSimpleName());
        }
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
    long openedAtNanos() { return openedAtNanos; }
    public BlockPos containerPos() { return position; }
    public boolean busy() { return operation != Operation.NONE; }
    public boolean tookItems() {
        return tentativeMoves > 0 && (result == Result.EMPTY || result == Result.FULL);
    }

    /** Closes only a menu this helper opened, never an unrelated screen. */
    public void close(Minecraft client) {
        if (!onClientThread(client)) return;
        if (owner != null && client.player == owner && menu != null && owner.containerMenu == menu
                && menu.getCarried().isEmpty()) {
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
        tentative = List.of();
        tentativeMoves = serverUpdates = 0;
        terminalResult = null;
        awaitingCorrections = false;
        operation = Operation.NONE;
        result = Result.IDLE;
        openContainerId = -1;
        openedAtNanos = 0;
        contentsReceived = false;
    }

    private boolean fail(String message) {
        error = message;
        result = Result.ERROR;
        operation = Operation.NONE;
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
        WardenTeach.opened(client, packet.getContainerId());
        WardenContainerOps current = observer;
        if (!observing(client, current) || current.operation != Operation.OPEN) return;
        if (client.player.containerMenu instanceof ChestMenu chest && chest.containerId == packet.getContainerId()
                && (chest.getRowCount() == 3 || chest.getRowCount() == 6)) {
            current.menu = chest;
            current.openContainerId = packet.getContainerId();
            current.openedAtNanos = System.nanoTime();
        } else {
            current.fail("The server opened a different kind of container");
        }
    }

    public static void onContainerContent(Minecraft client, ClientboundContainerSetContentPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || packet.containerId() != current.openContainerId
                || current.menu == null || packet.items().size() != current.menu.slots.size()) return;
        current.serverUpdates++;
        if (current.operation == Operation.OPEN) {
            current.contentsReceived = packet.carriedItem().isEmpty();
        } else if (current.operation == Operation.VERIFY && packet.carriedItem().isEmpty()
                && ItemStack.listMatches(packet.items(), current.tentative)) {
            // Some servers resynchronize the entire menu instead of echoing slots.
            // This hook runs only after vanilla applied that authoritative snapshot.
            current.awaitingCorrections = false;
        }
    }

    public static void onContainerSlot(Minecraft client, ClientboundContainerSetSlotPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || current.operation != Operation.VERIFY
                || packet.getContainerId() != current.openContainerId || current.menu == null
                || packet.getSlot() < 0 || packet.getSlot() >= current.menu.slots.size()) return;
        current.serverUpdates++;
    }

    public static void onPlayerInventory(Minecraft client, ClientboundSetPlayerInventoryPacket packet) {
        WardenContainerOps current = observer;
        if (!observing(client, current) || current.operation != Operation.VERIFY || current.menu == null) return;
        current.serverUpdates++;
    }

    public static void onStatsReceived(Minecraft client) {
        WardenContainerOps current = observer;
        if (observing(client, current) && current.operation == Operation.VERIFY
                && current.menu != null && current.owner.containerMenu == current.menu) {
            current.awaitingCorrections = false;
        }
    }

    private static boolean observing(Minecraft client, WardenContainerOps current) {
        return current != null && client.isSameThread() && client.player == current.owner
                && client.level == current.level && !SaveMode.isPaused();
    }
}
