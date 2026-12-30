package com.dash.client.client;

import java.lang.reflect.Method;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.UseEffects;
import net.minecraft.world.phys.Vec2;

/**
 * Runs on the client tick of a disposable, unpublished integrated world. Each
 * item is started and stopped within the same tick so it is never consumed.
 * The measured value comes from the transformed game method, not NoSlow itself.
 */
final class UseMovementChecks {
    private static final Item[] CASES = {
            Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE,
            Items.BREAD, Items.COOKED_BEEF,
            Items.POTION, Items.HONEY_BOTTLE, Items.MILK_BUCKET,
            Items.BOW, Items.CROSSBOW, Items.TRIDENT,
            Items.SHIELD, Items.SPYGLASS
    };
    private static final int RESERVE = 9;
    private boolean done;

    boolean tick(Minecraft client) {
        if (done) return true;
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.getConnection() == null) return false;
        var server = client.getSingleplayerServer();
        check(client.isSameThread() && server != null && !server.isPublished()
                && client.getConnection().getConnection().isMemoryConnection(), "isolated world required");
        check(NoSlow.allowed(client) && !NoSlow.allowed(null), "permission");
        check(!player.isUsingItem() && !player.isPassenger() && player.isAlive()
                && player.containerMenu == player.inventoryMenu, "unexpected player state");
        var prior = NoSlow.settings();
        var profile = new Properties();
        profile.setProperty("module.No Slow", Boolean.toString(prior.enabled()));
        NoSlow.capture(profile);
        var inventory = player.getInventory();
        int slot = inventory.getSelectedSlot();
        var main = player.getMainHandItem();
        var off = player.getOffhandItem();
        var spare = inventory.getItem(RESERVE);
        var velocity = player.getDeltaMovement();
        boolean sprinting = player.isSprinting();
        try {
            // Reflection literals do not get remapped when testing a published Fabric JAR.
            String name = FabricLoader.getInstance().getMappingResolver().mapMethodName("intermediary",
                    "net.minecraft.class_746", "method_67270", "(Lnet/minecraft/class_241;)Lnet/minecraft/class_241;");
            Method modify = LocalPlayer.class.getDeclaredMethod(name, Vec2.class);
            modify.setAccessible(true);
            float free = forward(modify, player);
            check(free > 0F, "baseline movement");
            for (int mask = 0; mask < 4; mask++) {
                Properties selected = new Properties();
                selected.setProperty("module.No Slow", "true");
                selected.setProperty("noSlow.onlyGround", Boolean.toString((mask & 1) != 0));
                selected.setProperty("noSlow.onlyCrossbow", Boolean.toString((mask & 2) != 0));
                check(NoSlow.apply(selected) && NoSlow.isEnabled(), "select mask " + mask);
                for (Item use : CASES) {
                    for (var hand : InteractionHand.values()) {
                        ItemStack active = new ItemStack(use);
                        float vanilla = active.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).speedMultiplier();
                        check(vanilla < 1F, "expected item-use slowdown " + active);
                        boolean grounded = (mask & 1) == 0 || player.onGround();
                        boolean bow = (mask & 2) == 0 || use == Items.CROSSBOW;
                        float expected = grounded && bow ? 1F : vanilla;
                        measure(modify, player, hand, active, free, expected, false, false);
                        measure(modify, player, hand, active, free, grounded ? 1F : vanilla, true, false);
                    }
                }
            }
            Properties all = new Properties();
            all.setProperty("noSlow.onlyGround", "false");
            all.setProperty("noSlow.onlyCrossbow", "false");
            check(NoSlow.apply(all), "reset filters");
            for (float custom : new float[] {0F, 0.63F, 1F}) {
                var stack = new ItemStack(Items.GOLDEN_APPLE);
                stack.set(DataComponents.USE_EFFECTS, new UseEffects(false, false, custom));
                measure(modify, player, InteractionHand.OFF_HAND, stack, free, 1F, false, true);
            }
            check(player.getDeltaMovement().equals(velocity) && player.isSprinting() == sprinting,
                    "velocity/sprint changed by input calculation");
            check(inventory.getSelectedSlot() == slot, "hotbar selection changed");
            check(!NoSlow.apply(invalidProfile()) && NoSlow.isEnabled(), "invalid setting accepted");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("No Slow movement probe", error);
        } finally {
            player.stopUsingItem();
            inventory.setSelectedSlot(slot);
            player.setItemInHand(InteractionHand.MAIN_HAND, main);
            player.setItemInHand(InteractionHand.OFF_HAND, off);
            inventory.setItem(RESERVE, spare);
            check(NoSlow.apply(profile) && NoSlow.settings().equals(prior), "profile restoration");
        }
        check(player.getMainHandItem() == main && player.getOffhandItem() == off
                && inventory.getItem(RESERVE) == spare && !player.isUsingItem(), "inventory restoration");
        System.out.println("NO_SLOW PASS LocalPlayer.modifyInput: " + CASES.length
                + " items x 2 hands x 4 masks x 2 opposite hands, 3 custom factors, in-use toggle, stale stack, profile and inventory restore");
        done = true;
        return true;
    }

    private static Properties invalidProfile() {
        Properties invalid = new Properties();
        invalid.setProperty("noSlow.onlyCrossbow", "not-a-boolean");
        return invalid;
    }

    private static void measure(Method modify, LocalPlayer player, InteractionHand hand, ItemStack stack,
                                float free, float factor, boolean otherBow, boolean toggle)
            throws ReflectiveOperationException {
        var other = hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        ItemStack guard = new ItemStack(otherBow ? Items.CROSSBOW : Items.TOTEM_OF_UNDYING);
        ItemStack reserve = new ItemStack(Items.CROSSBOW);
        player.getInventory().setItem(RESERVE, reserve);
        player.setItemInHand(other, guard);
        player.setItemInHand(hand, stack);
        player.startUsingItem(hand);
        try {
            check(player.isUsingItem() && player.getUsedItemHand() == hand && player.getUseItem() == stack,
                    "failed to start " + stack + " " + hand);
            check(player.getTicksUsingItem() == 0, "use phase did not reset " + stack + " " + hand);
            float measured = forward(modify, player);
            near(free * factor, measured, stack + " " + hand);
            near(measured, forward(modify, player), "accumulated movement");
            if (toggle) {
                float vanilla = stack.get(DataComponents.USE_EFFECTS).speedMultiplier();
                check(NoSlow.setEnabled(false), "master off");
                near(free * vanilla, forward(modify, player), "disabled while using");
                check(NoSlow.setEnabled(true), "master on");
                near(free, forward(modify, player), "enabled while using");
                player.setItemInHand(hand, new ItemStack(Items.STONE));
                near(free * vanilla, forward(modify, player), "stale active stack");
                player.setItemInHand(hand, stack);
            }
            check(player.getItemInHand(other) == guard && player.getItemInHand(hand) == stack
                    && player.getInventory().getItem(RESERVE) == reserve, "unexpected inventory swap");
        } finally {
            player.stopUsingItem();
        }
        near(free, forward(modify, player), "movement after release");
    }

    private static float forward(Method modify, LocalPlayer player) throws ReflectiveOperationException {
        Vec2 output = (Vec2) modify.invoke(player, Vec2.UNIT_Y);
        near(0F, output.x, "unexpected strafe");
        return output.y;
    }

    private static void near(float expected, float actual, String reason) {
        check(Math.abs(actual - expected) < 0.00001F, reason + " expected " + expected + " got " + actual);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError("No Slow: " + reason);
    }
}
