package com.dash.client.client;

import com.dash.client.client.CombatSuiteSettings.Feature;
import com.dash.client.client.CombatSuiteSettings.Option;
import com.dash.client.client.mixin.MinecraftAttackInvoker;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

public final class CombatActionAssist {
    static final int MIN_CLICK_INTERVAL_MS = 200;
    private static final int CRYSTAL_WINDOW_TICKS = 15;

    private static LocalPlayer repeatingPlayer;
    private static boolean repeatingAttack;
    private static long lastClickNanos;
    private static boolean generatedUse;
    private static PendingCrystal pendingCrystal;

    private CombatActionAssist() {}

    static void register() {
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!generatedUse && level.isClientSide() && player instanceof LocalPlayer local
                    && CombatSuiteSettings.active(Feature.AUTO_EXPLOSION)) {
                var client = Minecraft.getInstance();
                if (local == client.player && level == client.level && canInteract(client) && privateWorld(client)) {
                    rememberCrystalAction(client.level, local, hand, hit);
                }
            }
            return InteractionResult.PASS;
        });
    }

    static void tick(Minecraft client) {
        if (!canInteract(client)) {
            reset();
            return;
        }
        LocalPlayer player = client.player;
        if (tickFastBow(client, player)) {
            clearRepeat();
            return;
        }
        if (!privateWorld(client)) {
            reset();
            return;
        }
        if (tickCrystal(client, player)) {
            clearRepeat();
            return;
        }
        tickRepeat(client, player);
    }

    static void reset() {
        clearRepeat();
        pendingCrystal = null;
    }

    private static boolean canInteract(Minecraft client) {
        return InventoryBindSupport.canInteract(client) && !InventoryBindSupport.busy(client)
                && client.getCameraEntity() == client.player && client.mouseHandler.isMouseGrabbed()
                && !client.player.isHandsBusy() && !Freelook.isActive(client);
    }

    private static boolean privateWorld(Minecraft client) {
        var server = client.getSingleplayerServer();
        var connection = client.getConnection();
        return server != null && !server.isPublished() && connection != null
                && connection.getConnection().isMemoryConnection();
    }

    private static boolean tickFastBow(Minecraft client, LocalPlayer player) {
        if (!CombatSuiteSettings.active(Feature.FAST_BOW) || !client.options.keyUse.isDown()
                || !player.isUsingItem() || !(player.getUseItem().getItem() instanceof BowItem)
                || player.getTicksUsingItem() < CombatSuiteSettings.get(Option.BOW_CHARGE_TICKS)) return false;
        client.gameMode.releaseUsingItem(player);
        return true;
    }

    private static void tickRepeat(Minecraft client, LocalPlayer player) {
        boolean attack = CombatSuiteSettings.get(Option.CLICK_BUTTON) == 1;
        var binding = attack ? client.options.keyAttack : client.options.keyUse;
        if (!CombatSuiteSettings.active(Feature.TAPE_MOUSE) || binding.isUnbound() || !binding.isDown()
                || client.gameMode.isDestroying()
                || attack && (TriggerBot.isEnabled() || DashClientClient.hasUntrackedAttacks())) {
            clearRepeat();
            return;
        }
        prepareRepeat(player, attack, System.nanoTime());
        // Vanilla owns held Use; the mixin only sets its minimum interval.
        if (!attack || CombatSuiteSettings.on(Option.CLICK_SKIP_WHILE_USING) && player.isUsingItem()) return;
        if (client.hitResult instanceof EntityHitResult
                && (player.getAttackStrengthScale(0.5F) < 1.0F || player.cannotAttackWithItem(player.getMainHandItem(), 0))) return;
        if (consumeRepeat(player, true)) ((MinecraftAttackInvoker) client).dash$startAttack();
    }

    public static void repeatHeldUse(Minecraft client, Runnable vanillaUse) {
        if (CombatSuiteSettings.active(Feature.TAPE_MOUSE) && CombatSuiteSettings.get(Option.CLICK_BUTTON) == 0
                && canInteract(client) && privateWorld(client) && !consumeRepeat(client.player, false)) return;
        generatedUse = true;
        try {
            vanillaUse.run();
        } finally {
            generatedUse = false;
        }
    }

    private static void prepareRepeat(LocalPlayer player, boolean attack, long now) {
        if (repeatingPlayer == player && repeatingAttack == attack) return;
        repeatingPlayer = player;
        repeatingAttack = attack;
        lastClickNanos = now;
    }

    private static boolean consumeRepeat(LocalPlayer player, boolean attack) {
        long now = System.nanoTime();
        prepareRepeat(player, attack, now);
        long interval = Math.max(MIN_CLICK_INTERVAL_MS, CombatSuiteSettings.get(Option.CLICK_INTERVAL_MS)) * 1_000_000L;
        if (now - lastClickNanos < interval) return false;
        lastClickNanos = now;
        return true;
    }

    private static void clearRepeat() {
        repeatingPlayer = null;
        lastClickNanos = 0L;
    }

    private static void rememberCrystalAction(ClientLevel level, LocalPlayer player, InteractionHand hand, BlockHitResult hit) {
        if (player.isUsingItem() || hit.getType() != HitResult.Type.BLOCK
                || !player.isWithinBlockInteractionRange(hit.getBlockPos(), 0.0)) return;
        var held = player.getItemInHand(hand);
        if (held.is(Items.END_CRYSTAL) && isCrystalBase(level.getBlockState(hit.getBlockPos()))
                && !player.getCooldowns().isOnCooldown(held) && !hasCrystal(level, hit.getBlockPos())) {
            pendingCrystal = new PendingCrystal(level, player, hit.getBlockPos(), hand, player.tickCount, false);
        } else if (held.is(Items.OBSIDIAN)) {
            InteractionHand crystalHand = hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            if (!player.getItemInHand(crystalHand).is(Items.END_CRYSTAL)) return;
            BlockPos position = new BlockPlaceContext(player, hand, held, hit).getClickedPos();
            if (!level.getBlockState(position).is(Blocks.OBSIDIAN)) {
                pendingCrystal = new PendingCrystal(level, player, position, crystalHand, player.tickCount, true);
            }
        }
    }

    private static boolean tickCrystal(Minecraft client, LocalPlayer player) {
        PendingCrystal pending = pendingCrystal;
        if (pending == null) return false;
        int elapsed = player.tickCount - pending.startTick();
        if (!CombatSuiteSettings.active(Feature.AUTO_EXPLOSION) || pending.level() != client.level
                || pending.player() != player || elapsed < 0 || elapsed > CRYSTAL_WINDOW_TICKS) {
            pendingCrystal = null;
            return false;
        }
        if (elapsed == 0 || player.isUsingItem() || client.gameMode.isDestroying()) return false;
        BlockPos position = pending.position();
        if (pending.place()) return placeCrystal(client, player, pending);
        if (!(client.hitResult instanceof EntityHitResult hit) || !(hit.getEntity() instanceof EndCrystal crystal)
                || !isAboveBase(crystal, position) || !isCrystalBase(client.level.getBlockState(position))
                || !player.isWithinAttackRange(crystal.getBoundingBox(), 0.0)
                || player.getAttackStrengthScale(0.5F) < 1.0F || player.cannotAttackWithItem(player.getMainHandItem(), 0)) return false;
        pendingCrystal = null;
        return ((MinecraftAttackInvoker) client).dash$startAttack();
    }

    private static boolean placeCrystal(Minecraft client, LocalPlayer player, PendingCrystal pending) {
        BlockPos position = pending.position();
        var crystal = player.getItemInHand(pending.hand());
        if (!crystal.is(Items.END_CRYSTAL) || player.getCooldowns().isOnCooldown(crystal)) {
            pendingCrystal = null;
            return false;
        }
        if (!(client.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                || !position.equals(hit.getBlockPos()) || hit.getDirection() != Direction.UP
                || !player.isWithinBlockInteractionRange(position, 0.0)
                || !client.level.getBlockState(position).is(Blocks.OBSIDIAN) || hasCrystal(client.level, position)) return false;

        pendingCrystal = null;
        generatedUse = true;
        try {
            InteractionResult result = client.gameMode.useItemOn(player, pending.hand(), hit);
            if (result.consumesAction()) {
                player.swing(pending.hand());
                pendingCrystal = new PendingCrystal(client.level, player, position, pending.hand(), player.tickCount, false);
            }
            return true;
        } finally {
            generatedUse = false;
        }
    }

    private static boolean isCrystalBase(BlockState state) {
        return state.is(Blocks.OBSIDIAN) || state.is(Blocks.BEDROCK);
    }

    private static boolean isAboveBase(EndCrystal crystal, BlockPos position) {
        return crystal.isAlive() && crystal.blockPosition().equals(position.above());
    }

    private static boolean hasCrystal(ClientLevel level, BlockPos position) {
        return !level.getEntitiesOfClass(EndCrystal.class, new AABB(position.above()),
                crystal -> isAboveBase(crystal, position)).isEmpty();
    }

    private record PendingCrystal(ClientLevel level, LocalPlayer player, BlockPos position, InteractionHand hand,
                                  int startTick, boolean place) {}
}
