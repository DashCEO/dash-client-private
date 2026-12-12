package com.dash.client.client;

import static com.dash.client.client.AimAssist.MAX_MANUAL_STEP;
import static com.dash.client.client.AimAssist.MIN_MANUAL_STEP;
import static com.dash.client.client.AimAssist.SCAN_NANOS;
import static com.dash.client.client.AimAssist.VANILLA_TURN_SCALE;
import static com.dash.client.client.AimAssist.aimPoint;
import static com.dash.client.client.AimAssist.alignment;
import static com.dash.client.client.AimAssist.hits;
import static com.dash.client.client.AimAssist.isVisible;
import static com.dash.client.client.AimAssist.scheduled;

import com.dash.client.client.AimAssist.Input;
import com.dash.client.client.AimAssist.Settings;
import com.dash.client.client.AimAssist.TrackingOptions;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Supplies only a bounded correction to a physical mouse turn. */
final class AimTracking {
    private static final EquipmentSlot[] ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private LocalPlayer owner;
    private LivingEntity tracked;
    private LivingEntity lastHit;
    private long lockUntil;
    private long nextScan;

    void reset() {
        owner = null;
        tracked = null;
        lastHit = null;
        lockUntil = 0;
        nextScan = 0;
    }

    void tick(LocalPlayer player) {
        if (owner != player || player == null || !player.isAlive()) {
            reset();
            owner = player;
        } else {
            if (tracked != null && !sameWorldTarget(player, tracked)) tracked = null;
            if (lastHit != null && !sameWorldTarget(player, lastHit)) lastHit = null;
        }
    }

    void recordAttack(LocalPlayer player, LivingEntity entity, Settings settings, TrackingOptions options) {
        if (options.holdSeconds() == 0 && !options.onlyLastHit()) return;
        tick(player);
        float range = range(player, settings, options);
        if (!eligible(player, entity, options, range)) return;
        lastHit = entity;
        lockUntil = System.nanoTime() + options.holdSeconds() * 1_000_000_000L;
    }

    Input correct(LocalPlayer player, double yawInput, double pitchInput, Settings settings, TrackingOptions options) {
        double yawStep = yawInput * VANILLA_TURN_SCALE;
        double pitch = player.getXRot();
        double nextPitch = Mth.clamp(pitch + pitchInput * VANILLA_TURN_SCALE, -90.0, 90.0);
        double pitchStep = nextPitch - pitch;
        double manualStep = Math.hypot(yawStep, pitchStep);
        if (!Double.isFinite(manualStep) || manualStep < MIN_MANUAL_STEP || manualStep > MAX_MANUAL_STEP) return null;
        double nextYaw = player.getYRot() + yawStep;
        float range = range(player, settings, options);
        if (range == 0.0F) return null;

        tick(player);
        long now = System.nanoTime();
        Vec3 eye = player.getEyePosition();
        Vec3 look = Vec3.directionFromRotation((float) nextPitch, (float) nextYaw);
        double minimumAlignment = Math.cos(Math.toRadians(options.fovDegrees() * 0.5));
        LivingEntity selected = select(player, eye, look, minimumAlignment, range, settings, options, now);
        if (selected == null || hits(selected.getBoundingBox(), eye, look, range)) return null;

        Vec3 offset = aimPoint(selected.getBoundingBox()).subtract(eye);
        double targetYaw = Math.toDegrees(Math.atan2(offset.z, offset.x)) - 90.0;
        double targetPitch = -Math.toDegrees(Math.atan2(offset.y, Math.hypot(offset.x, offset.z)));
        double gain = settings.strength() * (0.8 - settings.smoothness() * 0.55);
        double yaw = assistAxis(yawStep, Mth.wrapDegrees(targetYaw - nextYaw), gain);
        double vertical = options.horizontalOnly() ? 0.0 : assistAxis(pitchStep, targetPitch - nextPitch, gain);
        if (yaw == 0.0 && vertical == 0.0) return null;
        return new Input(yawInput + yaw / VANILLA_TURN_SCALE, pitchInput + vertical / VANILLA_TURN_SCALE);
    }

    private LivingEntity select(LocalPlayer player, Vec3 eye, Vec3 look, double minAlignment, float range,
                                Settings settings, TrackingOptions options, long now) {
        if (options.onlyLastHit() || lastHit != null && scheduled(now, lockUntil)) {
            return lastHit != null && eligible(player, lastHit, options, range)
                    && inSight(player, lastHit, eye, look, minAlignment) ? lastHit : null;
        }
        if (scheduled(now, nextScan)) {
            return tracked != null && eligible(player, tracked, options, range)
                    && inSight(player, tracked, eye, look, minAlignment) ? tracked : null;
        }
        nextScan = now + SCAN_NANOS;
        tracked = null;
        double bestScore = Double.POSITIVE_INFINITY;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (LivingEntity candidate : player.level().getEntitiesOfClass(LivingEntity.class,
                player.getBoundingBox().inflate(range), entity -> eligible(player, entity, options, range))) {
            Vec3 point = aimPoint(candidate.getBoundingBox());
            double angle = alignment(eye, point, look);
            if (angle < minAlignment) continue;
            double distance = player.distanceToSqr(candidate);
            double score = switch (settings.auraPriority()) {
                case NEAREST -> distance;
                case CROSSHAIR -> -angle;
                case LOWEST_HEALTH -> candidate.getHealth() + candidate.getAbsorptionAmount();
            };
            if (score > bestScore || score == bestScore && distance >= bestDistance || !isVisible(player, eye, point)) continue;
            tracked = candidate;
            bestScore = score;
            bestDistance = distance;
        }
        return tracked;
    }

    private static boolean eligible(LocalPlayer player, LivingEntity target, TrackingOptions options, float range) {
        if (range <= 0.0F || target == player || !sameWorldTarget(player, target) || target.isSpectator()
                || !target.isAttackable() || !target.isPickable() || target.isInvulnerable()
                || !options.targets(AimAssist.TRACK_INVISIBLE) && target.isInvisibleTo(player)
                || player.distanceToSqr(target) > range * range) return false;
        if (target instanceof Player) {
            if (!options.targets(AimAssist.TRACK_PLAYERS) || Friends.isFriendPlayer(target)) return false;
        } else if (!options.targets(AimAssist.TRACK_MOBS) || !(target instanceof Mob)
                || target instanceof TamableAnimal pet && pet.isOwnedBy(player)) {
            return false;
        }

        boolean armored = false;
        boolean netherite = false;
        for (EquipmentSlot slot : ARMOR) {
            var stack = target.getItemBySlot(slot);
            if (stack.isEmpty()) continue;
            armored = true;
            netherite |= stack.is(Items.NETHERITE_HELMET) || stack.is(Items.NETHERITE_CHESTPLATE)
                    || stack.is(Items.NETHERITE_LEGGINGS) || stack.is(Items.NETHERITE_BOOTS);
        }
        return options.targets(armored ? AimAssist.TRACK_ARMORED : AimAssist.TRACK_UNARMORED)
                && (!options.targets(AimAssist.TRACK_NETHERITE) || netherite);
    }

    private static boolean sameWorldTarget(LocalPlayer player, LivingEntity target) {
        return target.level() == player.level() && target.isAlive() && !target.isRemoved();
    }

    private static boolean inSight(LocalPlayer player, LivingEntity target, Vec3 eye, Vec3 look, double minAlignment) {
        Vec3 point = aimPoint(target.getBoundingBox());
        return alignment(eye, point, look) >= minAlignment && isVisible(player, eye, point);
    }

    private static float range(LocalPlayer player, Settings settings, TrackingOptions options) {
        var mainHand = player.getMainHandItem();
        if (options.crossbowAim() && mainHand.is(Items.CROSSBOW) && CrossbowItem.isCharged(mainHand)) {
            return options.crossbowRange();
        }
        if (options.weaponOnly() && !mainHand.is(ItemTags.SWORDS) && !mainHand.is(ItemTags.AXES)
                && !mainHand.is(Items.MACE) && !mainHand.is(Items.TRIDENT)) return 0.0F;
        return settings.radius();
    }

    private static double assistAxis(double manual, double remaining, double gain) {
        if (manual * remaining <= 0.0) return 0.0;
        return Math.copySign(Math.min(Math.abs(remaining), Math.abs(manual) * gain), remaining);
    }
}
