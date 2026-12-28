package com.dash.client.client;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** End-of-tick probe in WardenUseSmoke's disposable integrated world. Only the
 * fixture is teleported. Every measured step and the entire meal use vanilla input. */
public final class UseWalkingChecks {
    public static volatile boolean simulateShared;
    private static final boolean ORIGINAL = "1.0.45".equals(System.getProperty("dash.walk.version"));
    private static final boolean LEGACY = System.getProperty("dash.walk.version", "").matches("1\\.0\\.(4[5-9]|5[0-4])");
    private record Pass(Item item, InteractionHand hand, boolean enabled, boolean sprint) {
        ItemStack stack() {
            return item == Items.POTION ? PotionContents.createItemStack(Items.POTION, Potions.HEALING)
                    : new ItemStack(item);
        }
    }
    private static final Pass[] PASSES = {
            new Pass(Items.GOLDEN_APPLE, InteractionHand.MAIN_HAND, false, false),
            new Pass(Items.GOLDEN_APPLE, InteractionHand.MAIN_HAND, true, false),
            new Pass(Items.GOLDEN_APPLE, InteractionHand.OFF_HAND, false, false),
            new Pass(Items.GOLDEN_APPLE, InteractionHand.OFF_HAND, true, false),
            new Pass(Items.ENCHANTED_GOLDEN_APPLE, InteractionHand.OFF_HAND, false, false),
            new Pass(Items.ENCHANTED_GOLDEN_APPLE, InteractionHand.OFF_HAND, true, false),
            new Pass(Items.POTION, InteractionHand.MAIN_HAND, false, false),
            new Pass(Items.POTION, InteractionHand.MAIN_HAND, true, false),
            new Pass(Items.GOLDEN_APPLE, InteractionHand.MAIN_HAND, true, true),
            new Pass(Items.GOLDEN_APPLE, InteractionHand.MAIN_HAND, true, false)
    };

    private enum Phase { SETUP, SETTLE, BEFORE, EAT, AFTER, RETURN, DONE }
    private Phase phase = Phase.SETUP;
    private BlockPos lane;
    private Vec3 home, previous;
    private NoSlow.Settings saved;
    private int trial, ticks, activeTicks;
    private Sample before, during, after;

    boolean tick(Minecraft client) throws Exception {
        if (phase == Phase.DONE) return true;
        var server = client.getSingleplayerServer();
        check(server != null && server.getPort() == -1 && client.getConnection() != null
                && client.getConnection().getConnection().isMemoryConnection(), "private integrated world required");
        try {
            step(client, client.player);
            return phase == Phase.DONE;
        } catch (Exception | AssertionError error) {
            simulateShared = false;
            release(client);
            restore();
            throw error;
        }
    }

    private void step(Minecraft client, LocalPlayer player) throws Exception {
        ticks++;
        if (phase == Phase.RETURN) {
            if (ticks >= 12 && player.onGround() && player.position().distanceTo(home) < 1.0) {
                System.out.println("NO_SLOW WALK PASS both hands, OFF/ON, golden and enchanted apples, healing potion,"
                        + " sprint, dashboard callbacks, settings and lane restored");
                phase = Phase.DONE;
            }
            check(ticks < 90, "return to initial position");
            return;
        }
        var pass = PASSES[trial];
        if (phase == Phase.SETUP) {
            release(client);
            simulateShared = trial == PASSES.length - 1;
            if (trial == 0) {
                saved = NoSlow.settings();
                home = player.position();
                lane = player.blockPosition().above(3);
            }
            boolean drink = pass.item == Items.POTION;
            configure(new NoSlow.Settings(pass.enabled, !drink, drink, false));
            prepare(client, pass);
            enter(Phase.SETTLE);
            return;
        }
        if (phase == Phase.SETTLE) {
            check(ticks < 80, "fixture not ready " + pass);
            if (ticks < 14 || !player.onGround() || !player.getItemInHand(pass.hand).is(pass.item)
                    || player.position().distanceTo(Vec3.atBottomCenterOf(lane)) > 0.75) return;
            check(client.getSingleplayerServer().isPublished() == simulateShared, "unexpected shared world state");
            if (!simulateShared) check(NoSlow.allowed(client), "private world permission");
            check(!player.isUsingItem(), "unexpected use state");
            before = new Sample();
            during = new Sample();
            after = new Sample();
            previous = player.position();
            activeTicks = 0;
            client.options.keyUp.setDown(true);
            client.options.keySprint.setDown(pass.sprint);
            enter(Phase.BEFORE);
            return;
        }

        Vec3 position = player.position();
        double step = Math.hypot(position.x - previous.x, position.z - previous.z);
        if (ticks > 10 && step < 0.01) {
            System.out.println("NO_SLOW WALK stalled " + pass + " phase=" + phase + " tick=" + ticks
                    + " xyz=" + position + " input=" + client.options.keyUp.isDown()
                    + " collision=" + player.horizontalCollision + " ground=" + player.onGround()
                    + " at=" + player.level().getBlockState(player.blockPosition())
                    + " ahead=" + player.level().getBlockState(player.blockPosition().south())
                    + " above=" + player.level().getBlockState(player.blockPosition().above())
                    + " screen=" + (client.screen == null ? "game" : client.screen.getClass().getSimpleName()));
        }
        previous = position;
        check(player.onGround() && !player.isMovingSlowly() && !player.horizontalCollision
                && player.input.getMoveVector().y > 0.9F, "expected W on flat ground " + pass + " " + phase);
        switch (phase) {
            case BEFORE -> {
                if (ticks > 10) before.add(player, step);
                if (ticks == 20) {
                    // Let Minecraft start and finish use via the normal held-key path.
                    client.options.keyUse.setDown(true);
                    enter(Phase.EAT);
                }
            }
            case EAT -> {
                check(ticks < 90, "item was not consumed " + pass + " active=" + activeTicks);
                if (player.isUsingItem()) {
                    check(player.getUsedItemHand() == pass.hand && player.getUseItem().is(pass.item),
                            "wrong hand or item " + pass);
                    activeTicks++;
                    // Skip acceleration and the last few ticks of server acknowledgement.
                    if (activeTicks > 10 && activeTicks <= 26) {
                        if (pass.enabled && !LEGACY) {
                            double factor = player.zza / before.forward();
                            boolean fast = Math.abs(factor - 1.0) < 0.02;
                            check(fast || Math.abs(factor - 0.2) < 0.02, "unexpected input " + factor + " " + pass);
                            check(during.count == 0 || fast != during.lastFast, "repeated phase at " + activeTicks + " " + pass);
                            during.lastFast = fast;
                        }
                        during.add(player, step);
                    }
                } else if (activeTicks > 0) {
                    client.options.keyUse.setDown(false);
                    check(activeTicks >= 26, "use interrupted at " + activeTicks + " ticks " + pass);
                    enter(Phase.AFTER);
                }
            }
            case AFTER -> {
                if (ticks > 10) after.add(player, step);
                if (ticks < 20) return;
                release(client);
                ItemStack remaining = player.getItemInHand(pass.hand);
                check(!player.isUsingItem() && (pass.item == Items.POTION
                        ? remaining.is(Items.GLASS_BOTTLE) : remaining.isEmpty()), "item not consumed " + pass);
                verify(pass);
                simulateShared = false;
                if (++trial < PASSES.length) {
                    enter(Phase.SETUP);
                } else {
                    restore();
                    prepare(client, null);
                    enter(Phase.RETURN);
                }
            }
            default -> throw new AssertionError(phase);
        }
    }

    private void prepare(Minecraft client, Pass pass) throws Exception {
        var server = client.getSingleplayerServer();
        var id = client.player.getUUID();
        server.submit(() -> {
            var player = server.getPlayerList().getPlayer(id);
            check(player != null && !server.isPublished(), "local test player");
            // A pass travels < 22 blocks even at sprint speed. The same runway
            // serves each pass and must leave the original flat Warden scene intact.
            if (trial == 0) changeLane(player.level(), true);
            player.getInventory().clearContent();
            if (pass != null) player.setItemInHand(pass.hand, pass.stack());
            else player.removeAllEffects();
            player.inventoryMenu.broadcastFullState();
            Vec3 start = pass == null ? home : Vec3.atBottomCenterOf(lane);
            player.teleportTo(player.level(), start.x, start.y, start.z, Set.of(), 0, 0, false);
            if (pass == null) changeLane(player.level(), false);
        }).get(10, TimeUnit.SECONDS);
    }

    private void changeLane(net.minecraft.world.level.Level level, boolean create) {
        var from = create ? Blocks.AIR : Blocks.STONE;
        var to = create ? Blocks.STONE : Blocks.AIR;
        for (int x = -1; x <= 1; x++) for (int z = -2; z <= 32; z++) {
            BlockPos pos = lane.offset(x, -1, z);
            check(level.getBlockState(pos).is(from), "unexpected runway block " + pos);
            level.setBlock(pos, to.defaultBlockState(), 3);
            check(level.getBlockState(pos).is(to), "runway update failed " + pos);
        }
    }

    /** Use the same callbacks as DashDashboardScreen, including actual state readback. */
    private static void configure(NoSlow.Settings requested) {
        var module = DashClientClient.dashboardModules().stream()
                .filter(m -> m.id().equals("No Slow")).findFirst().orElseThrow();
        if (module.enabled().getAsBoolean() != requested.enabled()) module.toggle().run();
        check(module.enabled().getAsBoolean() == requested.enabled(), "dashboard master toggle");
        var controls = DashModuleSettings.controls(module);
        for (String id : new String[] {"noSlow.eating", "noSlow.drinking", "noSlow.usingItems"}) {
            var control = controls.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
            boolean selected = switch (id) {
                case "noSlow.eating" -> requested.eating();
                case "noSlow.drinking" -> requested.drinking();
                default -> requested.usingItems();
            };
            if (control.bool() != selected) check(control.setValue(!control.bool()), "dashboard toggle " + id);
            check(control.bool() == selected, "dashboard readback " + id);
        }
        check(NoSlow.settings().equals(requested), "independent settings " + requested);
    }

    private void verify(Pass pass) {
        System.out.println("NO_SLOW WALK " + pass + " activeTicks=" + activeTicks
                + " before=" + before + " during=" + during + " after=" + after);
        check(before.speed() > 0.15 && before.forward() > 0.9, "missing baseline " + pass);
        check(before.sprints == (pass.sprint ? before.count : 0), "unexpected baseline sprint " + pass);
        double ratio = during.speed() / before.speed();
        double input = during.forward() / before.forward();
        if (simulateShared) {
            boolean granted = NoSlow.allowed(Minecraft.getInstance());
            System.out.println("NO_SLOW SIMULATED_LAN_HOST allowed=" + granted + " speedRatio=" + ratio);
            check(granted == !ORIGINAL, "integrated host eligibility");
        }
        if (pass.enabled && !LEGACY) {
            check(during.count == 16 && Math.abs(input - 0.6) < 0.02, "alternating input " + pass);
            check(Math.abs(ratio - 0.6) < 0.04, "alternating distance " + pass);
        } else if (pass.enabled && !(simulateShared && ORIGINAL)) {
            check(Math.abs(input - 1) < 0.02, "input still reduced " + pass);
            check(ratio > (pass.sprint ? 0.72 : 0.95) && ratio < 1.05, "distance still reduced " + pass);
        } else {
            check(Math.abs(input - 0.2) < 0.02 && Math.abs(ratio - 0.2) < 0.04, "vanilla control " + pass);
        }
        check(Math.abs(after.speed() / before.speed() - 1) < 0.05
                && Math.abs(after.forward() / before.forward() - 1) < 0.02, "movement not restored " + pass);
    }

    private static final class Sample {
        double distance, input;
        int count, sprints;
        boolean lastFast;
        void add(LocalPlayer player, double step) {
            count++;
            distance += step;
            input += player.zza;
            if (player.isSprinting()) sprints++;
        }
        double speed() { return distance / count; }
        double forward() { return input / count; }
        @Override public String toString() {
            return String.format(Locale.ROOT, "[%d ticks, %.4f blocks, %.4f/tick, input=%.4f, sprint=%d]",
                    count, distance, speed(), forward(), sprints);
        }
    }

    private static void release(Minecraft client) {
        client.options.keyUse.setDown(false);
        client.options.keyUp.setDown(false);
        client.options.keySprint.setDown(false);
    }

    private void restore() {
        if (saved != null) {
            configure(saved);
            saved = null;
        }
    }

    private void enter(Phase next) { phase = next; ticks = 0; }
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError("No Slow walk: " + reason);
    }
}
