package com.dash.client.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.Vec3;

/** Uses the production Minecraft item, geometry, timer and tooltip paths. No world or network required. */
public final class ItemChecks {
    private static int assertions;

    private static void require(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var items = new TrackedItem[] {TrackedItem.ENDER_EYE, TrackedItem.SUGAR, TrackedItem.FIRE_CHARGE,
                TrackedItem.BOZHA_AURA, TrackedItem.NETHERITE_SCRAP, TrackedItem.DRIED_KELP};
        for (int i = 0; i < items.length; i++) {
            var type = items[i];
            ItemStack stack = new ItemStack(type.item);
            if (type.text5 != null) {
                require(ItemRadius.select(stack, ItemStack.EMPTY) == -1, "Missing lore accepted " + type);
                stack.set(DataComponents.LORE, new ItemLore(List.of(Component.literal(type.text5.toUpperCase(java.util.Locale.ROOT)))));
            }
            require(ItemRadius.select(stack, ItemStack.EMPTY) == i, "Main hand " + type);
            require(ItemRadius.select(null, stack) == i, "Off hand " + type);
            require(ItemRadius.select(stack, new ItemStack(Items.FIRE_CHARGE)) == i, "Main hand priority " + type);
            if (type.text5 != null)
                require(ItemTracker.getTrackedItemByItemStack(stack) == type, "Shared matcher " + type);
            if (i > 3) continue;
            var center = new Vec3(-17.2, 52.27, 88.12);
            Vec3[] vertices = ItemRadius.ring(center, ItemRadius.radius(i));
            require(vertices.length == 74 && vertices[1].equals(vertices[73]), "Closed 5-degree fan");
            for (int j = 1; j <= 72; j++) {
                require(Math.abs(vertices[j].distanceTo(center) - (i == 3 ? 2.0 : 10.0)) < 1E-7, "Radius");
                require(vertices[j].y == center.y, "Height");
            }
        }
        require(ItemRadius.select(null, null) == -1, "Empty hands");
        require(ItemRadius.select(new ItemStack(Items.ENDER_PEARL), null) == -1, "Pearl confused with eye");
        require(ItemRadius.bulldozerLevel("Бульдозер") == 1, "Default bulldozer level");
        require(ItemRadius.bulldozerLevel("БУЛЬДОЗЕР III") == 3, "Roman level");
        require(ItemRadius.bulldozerLevel("бульдозер 2") == 2, "Arabic level");
        require(ItemRadius.bulldozerOffset(1, BlockPos.ZERO, Direction.Axis.X, 1).equals(new BlockPos(0,1,1)), "X plane");
        require(ItemRadius.bulldozerOffset(1, BlockPos.ZERO, Direction.Axis.Y, 1).equals(new BlockPos(1,0,1)), "Y plane");
        require(ItemRadius.bulldozerOffset(1, BlockPos.ZERO, Direction.Axis.Z, 1).equals(new BlockPos(1,1,0)), "Z plane");
        for (int yaw : new int[]{45, 135, 225, 315}) {
            require(ItemRadius.diagonalWall(BlockPos.ZERO, false, yaw).size() == 50, "Default wall");
            require(ItemRadius.diagonalWall(BlockPos.ZERO, true, yaw).size() == 98, "Dragon wall");
        }
        var totem = new ItemStack(Items.TOTEM_OF_UNDYING);
        totem.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(4F), List.of(), List.of(), List.of()));
        require(ItemTracker.getTrackedItemByItemStack(totem) == TrackedItem.TALIC_RAZDORA, "Totem identity");
        var tracker = new ItemTracker();
        tracker.acceptSound("block.piston.extend", .7F, .5F, Vec3.ZERO, 10);
        require(tracker.timers.isEmpty(), "Swapped pitch and volume");
        tracker.acceptSound("block.piston.extend", .5F, .7F, Vec3.ZERO, 11);
        require(tracker.timers.size() == 1 && tracker.timers.getFirst().time2 == 15000, "Normal trap");
        tracker.acceptSound("entity.evoker_fangs.attack", 1, 1, Vec3.ZERO, 12);
        tracker.acceptSound("ui.toast.challenge_complete", 1, 1, Vec3.ZERO, 513);
        require(tracker.timers.size() == 1, "Expired pair");
        tracker.acceptSound("entity.evoker_fangs.attack", 1, 1, Vec3.ZERO, 514);
        tracker.acceptSound("ui.toast.challenge_complete", 1, 1, Vec3.ZERO, 1014);
        require(tracker.timers.size() == 2 && tracker.timers.getLast().time2 == 30000, "Dragon trap");
        tracker.acceptSound("entity.wither.break_block", 1, 1, Vec3.ZERO, 1015);
        tracker.acceptSound("entity.ender_dragon.hurt", 1, 1, Vec3.ZERO, 1115);
        require(tracker.timers.size() == 3 && tracker.timers.getLast().time2 == 15000, "Inevitable trap");
        tracker.reset();
        require(tracker.timers.isEmpty(), "Timer reset");

        var lines = new ArrayList<Component>(List.of(Component.literal("Test"), Component.literal("§aЦена: $12.350")));
        require(AuctionHelper.PriceParser.fromTooltip(lines) == 12350, "Price parsing");
        AuctionHelper.addItemStack(lines, 2);
        AuctionHelper.addItemStack(lines, 2);
        require(lines.size() == 3 && lines.getLast().getString().endsWith("$6.175"), "Unit price and deduplication");
        require(AuctionHelper.PriceParser.fromTooltip(lines) == 12350, "Unit price shadowed total");
        require(AuctionHelper.PriceParser.fromTooltip(List.of(Component.literal("Test"), Component.literal("Durability 2"))) == -1, "No price");
        System.out.println("PASS ItemRadius, ItemTracker, AuctionHelper: " + assertions + " checks");
    }
}
