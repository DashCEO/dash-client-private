package com.dash.client.client;

import com.dash.client.client.helper.FTHelper;
import com.dash.client.client.helper.HelperConfig;
import com.dash.client.client.helper.ItemRegistry;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import org.lwjgl.glfw.GLFW;

final class VisualsControlsProbe {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void press(String id, int code) {
        var key = InputConstants.Type.KEYSYM.getOrCreate(code);
        var mapping = DashModuleBindings.bindingFor(id);
        check(mapping != null && mapping.saveString().equals(key.getName()), "Wrong default for " + id);
        KeyMapping.set(key, true);
        KeyMapping.click(key);
        check(mapping.isDown(), "Key not delivered to " + id);
    }

    static void controls(Minecraft c) {
        check(c.getSingleplayerServer() != null && !c.getSingleplayerServer().isPublished() &&
                c.getConnection().getConnection().isMemoryConnection(), "Local test only");
        c.setScreen(null);
        c.mouseHandler.grabMouse();
        check(c.isWindowActive() && c.mouseHandler.isMouseGrabbed(), "Test window focus");
        press("Zoom", GLFW.GLFW_KEY_C);
        float zoom = Zoom.applyFov(c, 70);
        check(zoom > 0 && zoom < 35 && Zoom.scroll(c, 1) && Zoom.applyFov(c, 70) < zoom, "Zoom + wheel");
        KeyMapping.set(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_C), false);
        check(Zoom.applyFov(c, 70) == 70, "Zoom release");
        press("Freelook", GLFW.GLFW_KEY_LEFT_ALT);
        float yaw = c.player.getYRot(), pitch = c.player.getXRot();
        check(Freelook.turn(c, 90, -40) && Freelook.yaw() != yaw && Freelook.pitch() != pitch, "Freelook turn");
        check(c.player.getYRot() == yaw && c.player.getXRot() == pitch, "Freelook modified player rotation");
        KeyMapping.set(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_ALT), false);
        check(!Freelook.isActive(c), "Alt release");
        System.out.println("VISUALS PASS C zoom, wheel, Left Alt camera and release");

        var module = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("FTHelper")).findFirst().orElseThrow();
        var controls = DashModuleSettings.controls(module);
        check(controls.size() >= 30, "Missing FT controls");
        HelperConfig.apply(HelperConfig.defaults(true));
        var hud = controls.stream().filter(v -> v.id().equals("helper.hud")).findFirst().orElseThrow();
        check(hud.setValue(false) && !HelperConfig.get().hud() && hud.setValue(true) && HelperConfig.get().hud(), "FT HUD control");
        check(RadiusVisualizer.setEnabled(true) && RadiusVisualizer.setMeasuring(true), "Radius enable");
        if (!TntTimer.isEnabled()) TntTimer.toggle();
        check(TntTimer.setScale(.6), "TNT scale");
        check(DashProfiles.manage(c, "save", "FT Test").startsWith("Збережено"), "Cannot save FT settings");
        FTHelper.toggle();
        RadiusVisualizer.toggle();
        TntTimer.toggle();
        check(DashProfiles.manage(c, "load", "FT Test").startsWith("Завантажено"), "Cannot load FT settings");
        check(FTHelper.isEnabled() && RadiusVisualizer.isEnabled() && TntTimer.isEnabled(), "FT profile");
        ItemRegistry.register(new ItemRegistry.Rule("qa-trap", ItemRegistry.Kind.TRAP, "minecraft:tripwire_hook",
                List.of("QA Trap"), List.of("Local fixture"), "", "", Double.NaN, Double.NaN,
                "Local test fixture", List.of(), Set.of()));
        check(HelperConfig.set("trap.radius", 3.0) && HelperConfig.set("trap.height", 1.5)
                && HelperConfig.set("trap.anchor", "PLAYER") && HelperConfig.set("trap.source", "Local QA fixture"),
                "Local zone configuration");
        ItemStack trap = new ItemStack(Items.TRIPWIRE_HOOK);
        trap.set(DataComponents.CUSTOM_NAME, Component.literal("QA Trap"));
        trap.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Local fixture"))));
        c.player.setItemInHand(InteractionHand.MAIN_HAND, trap);
        c.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.ENDER_EYE));
        var server = c.getSingleplayerServer();
        var id = c.player.getUUID();
        var group = c.player.getCooldowns().getCooldownGroup(trap);
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) player.getCooldowns().addCooldown(group, 120);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                    "summon minecraft:tnt 5 -60 0 {fuse:300s,NoGravity:1b}");
        });
    }

    private static void ring() {
        var m = RadiusVisualizer.measurement();
        check(m != null && m.vertices() == 360 && Math.abs(m.minimum() - 10) < .00001
                && Math.abs(m.maximum() - 10) < .00001, "World-space radius " + m);
        System.out.println("VISUALS PASS " + m.kind() + " vertices=" + m.vertices() + " min=" + m.minimum() + " max=" + m.maximum());
    }

    static void checkItems(Minecraft c) {
        check(FTHelper.mainHand().kind() == ItemRegistry.Kind.TRAP, "Missing active detector");
        check(c.player.getCooldowns().isOnCooldown(c.player.getMainHandItem()) &&
                FTHelper.lines().stream().anyMatch(x -> x.contains(" s")), "Missing server cooldown " + FTHelper.lines());
        ring();
        try {
            var field = FTHelper.class.getDeclaredField("RADII");
            field.setAccessible(true);
            check(((com.dash.client.client.helper.RadiusVisualizer)field.get(null)).visible(), "Local FT zone");
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        Screenshot.grab(c.gameDirectory, "HELPER.png", c.getMainRenderTarget(), 1, message -> {});
        System.out.println("VISUALS PASS real stack and local server cooldown " + FTHelper.lines());
        c.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SUGAR));
        c.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
    }

    static void checkGeometry(Minecraft c) {
        ring();
        try {
            var field = TntTimer.class.getDeclaredField("visibleIds");
            field.setAccessible(true);
            check(!((Set<?>) field.get(null)).isEmpty(), "No rendered TNT timer");
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        System.out.println("VISUALS PASS TNT timer in view");
    }

    static void reset(Minecraft c) {
        c.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        RadiusVisualizer.setMeasuring(false);
        FTHelper.toggle();
        check(FTHelper.lines().isEmpty(), "Stale FT data");
        FTHelper.toggle();
    }

    static void verifyRestore() {
        check(FTHelper.isEnabled() && TntTimer.isEnabled() && Math.abs(TntTimer.scale() - .6) < .001
                && RadiusVisualizer.isEnabled() && !RadiusVisualizer.isMeasuring(), "FT settings lost after restart");
        check(Freelook.isEnabled() && Zoom.isEnabled(), "Held bindings disabled");
        System.out.println("VISUALS RESTART PASS independent FT Helper settings");
    }
}
