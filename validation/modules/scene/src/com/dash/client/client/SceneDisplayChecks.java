package com.dash.client.client;

import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;

/** Shared assertions for an integrated world and an isolated loopback server. */
final class SceneDisplayChecks {
    // The server JVM loads this nested class independently, with neither client mod installed.
    static final class Hotbar {
        private static final Item[] ITEMS = { Items.STONE, Items.APPLE, Items.OAK_PLANKS, Items.DIRT,
                Items.GOLDEN_CARROT, Items.DIAMOND, Items.BREAD, Items.SAND, Items.CARROT };

        static void seed(Player player) {
            for (int i = 0; i < ITEMS.length; ++i) {
                var stack = new ItemStack(ITEMS[i], i + 1);
                stack.set(DataComponents.CUSTOM_NAME, Component.literal("fixture-private-" + i));
                player.getInventory().setItem(i, stack);
            }
            var helmet = new ItemStack(Items.IRON_HELMET);
            helmet.setDamageValue(17);
            player.setItemSlot(EquipmentSlot.HEAD, helmet);
            player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TORCH, 23));
            player.inventoryMenu.broadcastChanges();
        }

        static boolean ready(Player player) {
            for (int i = 0; i < ITEMS.length; ++i) {
                var stack = player.getInventory().getItem(i);
                if (!stack.is(ITEMS[i]) || stack.getCount() != i + 1) return false;
                if (stack.has(DataComponents.CUSTOM_NAME)) throw new AssertionError("custom component leaked to viewer");
            }
            var helmet = player.getItemBySlot(EquipmentSlot.HEAD);
            return helmet.is(Items.IRON_HELMET) && helmet.getDamageValue() == 17
                    && player.getOffhandItem().is(Items.TORCH) && player.getOffhandItem().getCount() == 23;
        }
    }

    private ClientLevel level;
    private MirrorViewer viewer;
    private final Properties before = new Properties();
    private int ticks;
    private boolean closing;
    private double startX, startZ;
    private int controlTicks;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    boolean finished(Minecraft mc) {
        check(MirrorSession.connected() && MirrorSession.viewingScene(), "display session ended");
        check(!mc.hasSingleplayerServer() && mc.getCurrentServer() == null, "viewer connected to a server");
        if (viewer == null) {
            if (!Hotbar.ready(mc.player)) {
                check(++ticks < 100, "timed out waiting for nine item types and counts");
                return false;
            }
            ticks = 0;
            level = mc.level;
            viewer = (MirrorViewer)mc.screen;
            check(!viewer.hasControl(), "need a read-only viewer");
            check(mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof ArmorStand,
                    "local crosshair should pick the replicated stand: " + mc.hitResult);
            float fov = Zoom.applyFov(mc, 80);
            var zoom = new KeyEvent(GLFW.GLFW_KEY_C, 0, 0);
            viewer.keyPressed(zoom);
            check(Zoom.applyFov(mc, 80) < fov, "viewer C zoom");
            viewer.keyReleased(zoom);
            check(Zoom.applyFov(mc, 80) == fov, "viewer C release");
            var look = new KeyEvent(GLFW.GLFW_KEY_LEFT_ALT, 0, GLFW.GLFW_MOD_ALT);
            float originalYaw = mc.player.getYRot();
            viewer.keyPressed(look);
            check(Freelook.isActive(mc) && viewer.localTurn(30, 5)
                    && Freelook.yaw() != originalYaw && mc.player.getYRot() == originalYaw,
                    "left Alt should turn only the local camera");
            viewer.keyReleased(look);
            check(!Freelook.isActive(mc), "left Alt release");
            Atmosphere.captureProfile(before);
            viewer.keyPressed(new KeyEvent(GLFW.GLFW_KEY_RIGHT_SHIFT, 0, GLFW.GLFW_MOD_SHIFT));
            return false;
        }
        check(mc.level == level && mc.player != null && !viewer.hasControl(), "viewer world or grant changed");
        check(++ticks < 220, "display UI did not return to viewer");
        if (!closing) {
            check(mc.screen instanceof DashDashboardScreen dashboard && dashboard.visibleModules() > 0,
                    "Right Shift should open the dashboard");
            if (ticks == 10) {
                long expected = DashClientClient.dashboardModules().stream().filter(DashClientClient::localModule).count();
                check(((DashDashboardScreen)mc.screen).visibleModules() == expected
                        && expected < DashClientClient.dashboardModules().size(), "viewer filter");
                System.out.println("LAN view verified " + expected + " local modules listed, Alt local, armor and offhand");
                Screenshot.grab(mc.gameDirectory, "viewer-dashboard.png", mc.getMainRenderTarget(), 1, ignored -> {});
                var module = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("Atmosphere"))
                        .findFirst().orElseThrow();
                var mode = DashModuleSettings.controls(module).stream().filter(c -> c.id().equals("atmosphere.mode"))
                        .findFirst().orElseThrow();
                check(mode.setValue(5) && mode.index() == 5, "set Midnight via ClickGUI setting");
                mc.screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                closing = true;
            }
            return false;
        }
        if (mc.screen != viewer || Atmosphere.midnightWeight() < .99F) return false;
        check(Atmosphere.activeMode(level) == Atmosphere.Mode.MIDNIGHT, "Midnight not active on viewer");
        Screenshot.grab(mc.gameDirectory, "viewer-midnight.png", mc.getMainRenderTarget(), 1, ignored -> {});
        Atmosphere.applyProfile(before);
        var after = new Properties();
        Atmosphere.captureProfile(after);
        check(after.equals(before), "Atmosphere profile not restored");
        return true;
    }

    void afterTravel(Minecraft mc) {
        check(mc.screen == viewer && mc.level != null && MirrorSession.connected(), "viewer lost during travel");
        level = mc.level;
    }

    boolean controlMenuClosed(Minecraft mc) {
        check(mc.level == level && MirrorSession.connected(), "lost scene during control handoff");
        if (controlTicks == 0) {
            if (!viewer.hasControl()) return false;
            startX = mc.player.getX();
            startZ = mc.player.getZ();
            viewer.keyPressed(new KeyEvent(GLFW.GLFW_KEY_W, 0, 0));
            viewer.keyPressed(new KeyEvent(GLFW.GLFW_KEY_RIGHT_SHIFT, 0, GLFW.GLFW_MOD_SHIFT));
            controlTicks++;
            return false;
        }
        check(++controlTicks < 130, "viewer did not resume control after closing menu");
        check(Math.hypot(mc.player.getX() - startX, mc.player.getZ() - startZ) < .05,
                "movement leaked through the dashboard");
        // Keep the menu open longer than the host's input timeout. Only neutral input may be sent.
        if (controlTicks <= 42) {
            check(mc.screen instanceof DashDashboardScreen, "menu failed during handoff");
            if (controlTicks == 42) mc.screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            return false;
        }
        return mc.screen == viewer && viewer.hasControl();
    }
}
