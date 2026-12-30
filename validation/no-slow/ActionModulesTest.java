package com.dash.client.client;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashSet;
import java.util.Properties;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Offline tests with the project's mapped Minecraft classes. No real player, server or inventory. */
public final class ActionModulesTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        check(Velocity.counterInput(Input.EMPTY, 0, true, true, true).forward(), "counter forward");
        check(Velocity.counterInput(Input.EMPTY, 179, true, true, true).backward(), "counter backward");
        for (int boundary : new int[] {45, 90, 135}) {
            check(Velocity.counterInput(Input.EMPTY, boundary, true, true, false).right(), "counter right");
            check(Velocity.counterInput(Input.EMPTY, -boundary, true, true, false).left(), "counter left");
        }
        var forward = new Input(true, false, false, false, false, true, false);
        check(Velocity.counterInput(forward, 140, true, true, true) == forward, "respect forward");
        check(Velocity.counterInput(forward, 140, false, true, true).jump(), "grounded jump");
        check(!Velocity.counterInput(forward, 140, false, true, false).jump(), "no forced air jump");
        check(Velocity.counterInput(forward, 140, false, true, false).shift(), "shift preserved");
        var physical = new Input(false, false, false, false, true, false, true);
        check(Velocity.counterInput(physical, 0, true, false, true).jump(), "physical jump");
        check(Velocity.counterInput(physical, 0, true, false, true).sprint(), "sprint preserved");
        var old = new Properties();
        old.setProperty("velocity.force", "0.0");
        check(Velocity.apply(old), "migrate old velocity profile");
        Velocity.capture(old);
        check(old.getProperty("velocity.mode").equals("NORMAL"), "old velocity 0");
        old.setProperty("velocity.mode", "invalid");
        check(!Velocity.apply(old), "invalid Velocity mode");
        check(FreeCam.ease(0) == 0 && FreeCam.ease(1) == 1 && FreeCam.ease(.5F) == .875F, "cubic return");
        check(FreeCam.step(0, 0, .5F, 1, 0, 0).distanceTo(new Vec3(0, 0, .5)) < 1E-6, "forward");
        check(FreeCam.step(90, 0, 1, 1, 0, 0).distanceTo(new Vec3(-1, 0, 0)) < 1E-6, "yaw");
        check(FreeCam.step(0, 90, 1, 1, 0, 0).distanceTo(new Vec3(0, -1, 0)) < 1E-6, "pitch");
        check(FreeCam.step(0, 0, 1, 0, 1, -1).distanceTo(new Vec3(1, -1, 0)) < 1E-6, "left down");
        var options = new Properties();
        options.setProperty("freeCam.speed", "5.0");
        options.setProperty("freeCam.returnMillis", "0");
        check(FreeCam.apply(options), "instant return");
        options.setProperty("freeCam.speed", "NaN");
        check(!FreeCam.apply(options), "NaN speed");
        FreeCam.capture(options);
        check(options.getProperty("freeCam.speed").equals("5.0"), "atomic settings");
        Inventory inventory = new Inventory(null, new EntityEquipment());
        check(ElytraSwap.find(inventory, false, false) == -1, "no item");
        inventory.setItem(35, new ItemStack(Items.ELYTRA));
        inventory.setItem(9, new ItemStack(Items.DIAMOND_CHESTPLATE));
        inventory.setItem(7, new ItemStack(Items.DIAMOND_LEGGINGS));
        check(ElytraSwap.find(inventory, false, false) == 35, "inventory wings");
        check(ElytraSwap.find(inventory, true, false) == 9, "inventory armor");
        inventory.setItem(8, new ItemStack(Items.ELYTRA));
        inventory.setItem(0, new ItemStack(Items.IRON_CHESTPLATE));
        inventory.setItem(13, new ItemStack(Items.FIREWORK_ROCKET));
        check(ElytraSwap.find(inventory, false, false) == 8, "hotbar wings");
        check(ElytraSwap.find(inventory, true, false) == 0, "hotbar armor");
        check(ElytraSwap.find(inventory, true, true) == 13, "inventory rocket");
        inventory.setItem(6, new ItemStack(Items.FIREWORK_ROCKET));
        check(ElytraSwap.find(inventory, true, true) == 6, "hotbar rocket");
        var poses = new HashSet<Matrix4f>();
        for (String mode : new String[] {"SMOOTH", "PUNCH", "SLIDE", "SWAG", "SELF_BACK"}) {
            var p = new Properties();
            p.setProperty("swing.mode", mode);
            check(SwingAnimation.apply(p), "mode " + mode);
            SwingAnimation.capture(p);
            check(p.getProperty("swing.mode").equals(mode), "profile " + mode);
            for (var arm : HumanoidArm.values()) {
                var stack = new PoseStack();
                stack.pushPose();
                SwingAnimation.transform(.5F, arm, stack);
                Matrix4f matrix = new Matrix4f(stack.last().pose());
                check(matrix.isFinite() && !matrix.equals(new Matrix4f()), "nontrivial pose " + mode);
                if (arm == HumanoidArm.RIGHT) poses.add(matrix);
                stack.popPose();
                check(stack.last().pose().equals(new Matrix4f()), "balanced pose stack");
            }
        }
        check(poses.size() == 5, "five distinct swing transforms");
        System.out.println("PASS Velocity directions, boundaries, input, legacy profile. FreeCam axes, easing, settings. "
                + "ElytraSwap 7 slot cases. SwingAnimation 5 unique poses x 2 arms.");
    }
}
