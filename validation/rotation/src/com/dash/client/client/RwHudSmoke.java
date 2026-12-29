package com.dash.client.client;

import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** Test-only fixture. Runs inside RwSmoke's disposable integrated server. */
public final class RwHudSmoke {
    private static final DashHudLayout.Widget CARD = DashHudLayout.Widget.TARGET;
    private static int width, height;
    private static float x, y;
    private static long lostAt;
    private static int startTie;
    private static Vec3 base;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Target HUD: " + what);
    }

    private static void pose(Minecraft mc, float yaw) {
        mc.player.setYRot(yaw);
        mc.player.yRotO = yaw;
        mc.player.setXRot(5);
        mc.player.xRotO = 5;
    }

    private static float read(DashHudEditor editor, String field) throws Exception {
        var f = DashHudEditor.class.getDeclaredField(field);
        f.setAccessible(true);
        return f.getFloat(editor);
    }

    private static void fixed(String stage) {
        float actualX = DashHudLayout.positionX(CARD, width, height);
        float actualY = DashHudLayout.positionY(CARD, width, height);
        check(Math.abs(x - actualX) < .1 && Math.abs(y - actualY) < .1,
                stage + " expected " + x + "/" + y + " got " + actualX + "/" + actualY);
    }

    private static void edit(Minecraft mc) throws Exception {
        width = mc.getWindow().getGuiScaledWidth();
        height = mc.getWindow().getGuiScaledHeight();
        x = Math.round(width * .075f);
        y = Math.round(height * .54f);
        if (Boolean.getBoolean("dash.rw.reload")) {
            fixed("new process");
            System.out.println("RW_SMOKE PASS HUD second game launch");
        }
        if (!DashHudLayout.enabled(CARD)) DashHudLayout.toggle(CARD);
        DashHudLayout.move(CARD, width * .4f, height * .42f, width, height);
        var editor = new DashHudEditor(null, CARD);
        editor.init(width, height);
        float scale = read(editor, "panelScale");
        float factor = read(editor, "previewScale");
        float px = read(editor, "previewX"), py = read(editor, "previewY");
        var left = new MouseButtonInfo(0, 0);
        var press = new MouseButtonEvent((px + factor * (DashHudLayout.positionX(CARD, width, height) + 16)) * scale,
                (py + factor * (DashHudLayout.positionY(CARD, width, height) + 10)) * scale, left);
        var move = new MouseButtonEvent((px + factor * (x + 16)) * scale, (py + factor * (y + 10)) * scale, left);
        check(editor.mouseClicked(press, false) && editor.mouseDragged(move, move.x()-press.x(), move.y()-press.y())
                && editor.mouseReleased(move), "editor mouse events");
        fixed("drag");
        DashHudLayout.save();
        var props = new Properties();
        DashHudLayout.capture(props);
        check(props.containsKey("hudLayout.target.x") && props.containsKey("hudLayout.target.y"), "legacy keys");
        DashHudLayout.move(CARD, 6, 8, width, height);
        DashHudLayout.load();
        fixed("disk");
        String save = DashProfiles.manage(mc, "save", "RwHud59");
        DashHudLayout.move(CARD, 30, 20, width, height);
        DashHudLayout.save();
        String load = DashProfiles.manage(mc, "load", "RwHud59");
        fixed("profile " + save + " / " + load);
        System.out.printf("RW_SMOKE PASS HUD editor drag, disk and profile %.2f %.2f at %dx%d%n", x, y, width, height);
    }

    private static void aura(boolean on) {
        var mod = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("KillAura (Crits)"))
                .findFirst().orElseThrow();
        if (mod.enabled().getAsBoolean() != on) mod.toggle().run();
        check(mod.enabled().getAsBoolean() == on, "aura toggle");
    }

    private static void priority(Minecraft mc, ServerPlayer primary, ServerPlayer secondary, String name) {
        var first = mc.level.getEntity(primary.getId());
        var second = mc.level.getEntity(secondary.getId());
        check(first != null && second != null, "both players loaded");
        var previous = mc.hitResult;
        try {
            mc.hitResult = new EntityHitResult(second);
            check(DashClientClient.hudTarget(mc) == first, name + " priority");
            check(TargetActivity.current() == first, name + " displayed");
            if (TriggerBot.isEnabled()) TriggerBot.disable(); else aura(false);
            check(DashClientClient.hudTarget(mc) == second, name + " immediate fallback");
        } finally {
            mc.hitResult = previous;
        }
    }

    private static void snap(Minecraft mc, String file) {
        Screenshot.grab(mc.gameDirectory, file + ".png", mc.getMainRenderTarget(), 1, ignored -> {});
    }

    public static boolean tick(Minecraft mc, int ticks, ServerPlayer target, ServerPlayer next) throws Exception {
        check(mc.getSingleplayerServer() != null && mc.getSingleplayerServer().isSingleplayer(), "singleplayer only");
        if (ticks == 1) {
            TriggerBot.disable();
            aura(false);
            mc.options.hideGui = false;
            edit(mc);
        }
        if (ticks == 12) {
            base = mc.player.position();
            pose(mc, 0);
            mc.getSingleplayerServer().submit(() -> {
                next.setPos(base.add(5,0,1));
                target.setPos(base.add(0,0,2.25));
                target.setDeltaMovement(Vec3.ZERO);
                next.setDeltaMovement(Vec3.ZERO);
                target.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
                target.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
                target.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
                target.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
                // EmbeddedChannel test players have no connection tick. Run vanilla's
                // normal entity update to synchronize their equipment with the viewer.
                target.doTick();
                target.setHealth(350);
                next.setHealth(175);
            }).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 32) {
            check(DashClientClient.hudTarget(mc) == mc.level.getEntity(target.getId()), "crosshair player");
            check(TargetActivity.current() == mc.level.getEntity(target.getId()) && TargetActivity.opacity() > .95f,
                    "visible player card");
            var equipped = TargetActivity.current();
            check(equipped.getMainHandItem().is(Items.DIAMOND_SWORD)
                    && equipped.getOffhandItem().is(Items.TOTEM_OF_UNDYING)
                    && equipped.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET)
                    && equipped.getItemBySlot(EquipmentSlot.CHEST).is(Items.NETHERITE_CHESTPLATE),
                    "equipment synchronized");
            snap(mc, "hud-equipment");
            check(TriggerBot.update(new TriggerBot.Settings(true, RotationStyle.RW, true,
                    DashCombat.SortMode.NEAREST, 3, 360, true, false, false, false, true, false, false, false,
                    CombatAttackFilters.DEFAULTS, false, 0, false)), "trigger setup");
            TriggerBot.toggle();
        }
        if (ticks == 45) {
            priority(mc, target, next, "TriggerBot");
            pose(mc, 0);
            aura(true);
        }
        if (ticks == 60) {
            priority(mc, target, next, "KillAura");
            pose(mc, -15);
            mc.getSingleplayerServer().submit(() -> {
                target.setPos(base.add(-6,0,1));
                next.setPos(base.add(.59,0,2.20));
            }).get(10, TimeUnit.SECONDS);
        }
        if (ticks == 80) {
            check(TargetActivity.current() == mc.level.getEntity(next.getId()), "new target");
            check(TargetActivity.health() < .4f, "new HP");
            snap(mc, "hud-second");
            pose(mc, 170);
            lostAt = System.nanoTime();
        }
        if (ticks > 80 && lostAt != 0 && System.nanoTime() - lostAt > 720_000_000L) {
            check(DashClientClient.hudTarget(mc) == null && TargetActivity.current() == null
                    && TargetActivity.opacity() == 0, "release after fade");
            snap(mc, "hud-empty");
            fixed("end");
            System.out.println("RW_SMOKE PASS HUD TriggerBot/KillAura priority, manual fallback, gear, HP, camera, fixed bounds, fade");
            lostAt = 0;
            pose(mc, -.02F);
            mc.getSingleplayerServer().submit(() -> {
                target.setPos(base.add(.75, 0, 2.1));
                next.setPos(base.add(-.75, 0, 2.1));
                target.setHealth(500);
                next.setHealth(500);
            }).get(10, TimeUnit.SECONDS);
            startTie = ticks;
        }
        if (startTie > 0) {
            int dt = ticks - startTie;
            if (dt == 12) {
                check(TriggerBot.update(new TriggerBot.Settings(true, RotationStyle.RW, true,
                        DashCombat.SortMode.FOV, 3, 90, true, false, false, false, true, false, false, false,
                        CombatAttackFilters.DEFAULTS, false, 0, false)), "tie setup");
                TriggerBot.toggle();
            }
            if (dt >= 20 && dt <= 50) {
                check(TriggerBot.activeHudTarget() == mc.level.getEntity(target.getId()), "unstable near tie " + dt);
                check(DashRotationController.applyMouseInput((dt % 2 == 0 ? .04 : -.04) / .15, 0), "mouse sample");
            }
            if (dt == 51) {
                check(mc.getSingleplayerServer().submit(target::getHealth).get(10, TimeUnit.SECONDS) < 500,
                        "no damage in near tie");
                DashRotationController.applyMouseInput(10 / .15, 0);
            }
            if (dt == 61) {
                check(TriggerBot.activeHudTarget() == mc.level.getEntity(next.getId()), "deliberate switch failed");
                TriggerBot.disable();
                System.out.println("RW_SMOKE PASS FOV two close candidates, HP drop and manual switch");
                return true;
            }
        }
        fixed("tick " + ticks);
        return false;
    }
}
