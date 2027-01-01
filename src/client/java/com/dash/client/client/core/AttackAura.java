package com.dash.client.client.core;

import static com.dash.client.client.core.DashCombat.*;

import com.dash.client.client.DashClientClient;
import com.dash.client.client.Friends;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Fabric port of the supplied Killauradash.java (AttackAura). The controller belongs to one local player. */
final class AttackAura {
    private LocalPlayer owner;
    private LivingEntity target;
    private final AimPoint targetp = new AimPoint();
    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
    private int lastUpdate = Integer.MIN_VALUE;
    private long started;
    private boolean canDown;

    LivingEntity target() {
        return target != null && target.isAlive() && !target.isRemoved() ? target : null;
    }

    void onDisable(Minecraft mc) {
        if (owner != null) DashRotationController.reset(mc, DashRotationController.Owner.KILL_AURA);
        owner = null;
        target = null;
        lastUpdate = Integer.MIN_VALUE;
        targetp.clear();
        started = 0;
        canDown = true;
    }

    boolean changedOwner(Minecraft mc) {
        return owner != null && (owner != mc.player || owner.level() != mc.level);
    }

    void onUpdate(Minecraft mc, LocalPlayer player) {
        if (player == owner && lastUpdate == player.tickCount) return;
        owner = player;
        lastUpdate = player.tickCount;
        LivingEntity next = getSortEntities(mc, player);
        if (next != target) {
            DashRotationController.reset(mc, DashRotationController.Owner.KILL_AURA);
            targetp.clear();
            target = next;
            started = System.nanoTime();
            canDown = true;
        }
        if (target == null) return;
        onRotations(mc, player);
        boolean blocking = usingShield(player);
        boolean axe = target.getMainHandItem().is(ItemTags.AXES);
        if (blocking && axe) {
            mc.gameMode.releaseUsingItem(player);
            blocking = false;
        }
        if (onPreAttack(mc, player, blocking)) {
            attackEntity(mc, player, blocking);
        } else if (blocking && shieldDesync && player.tickCount % 8 == 0) {
            mc.gameMode.releaseUsingItem(player);
            resumeShield(mc, player);
        }
    }

    // KillauraUtils was outside the supplied file. Use Dash's friend, target and line-of-sight filters.
    private LivingEntity getSortEntities(Minecraft mc, LocalPlayer player) {
        double distance = auraRange + auraTrackingExtra;
        double maxSq = distance * distance;
        Vec3 eye = player.getEyePosition();
        if (sortMode == Priority.SINGLE && target != null && eligible(player, target, maxSq)
                && DashRotationController.fovTo(player, target) <= auraFov * .5
                && attackFilters.hasClearPath(player, eye, target.getBoundingBox().getCenter())) return target;
        LivingEntity best = null;
        double bestScore = Double.POSITIVE_INFINITY, nearest = Double.POSITIVE_INFINITY;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity candidate) || !eligible(player, candidate, maxSq)) continue;
            double sq = player.distanceToSqr(candidate);
            double fov = DashRotationController.fovTo(player, candidate);
            if (fov > auraFov * .5) continue;
            double score = switch (sortMode) {
                case DISTANCE, SINGLE -> sq;
                case HEALTH -> candidate.getHealth() + candidate.getAbsorptionAmount();
                case FOV -> fov;
            };
            if ((score < bestScore || (score == bestScore && sq < nearest))
                    && attackFilters.hasClearPath(player, eye, candidate.getBoundingBox().getCenter())) {
                best = candidate;
                bestScore = score;
                nearest = sq;
            }
        }
        return best;
    }

    private static boolean eligible(LocalPlayer player, LivingEntity other, double maxSq) {
        if (other == player || !other.isAlive() || other.isRemoved() || !other.isAttackable()
                || other.level() != player.level() || player.distanceToSqr(other) > maxSq
                || !attackFilters.allowsTarget(other)) return false;
        if (other instanceof Player p) {
            if (p.isSpectator() || p.isCreative() || DashClientClient.blocksFriendlyAttack(p)
                    || (auraIgnoreFriends && Friends.isFriend(p.getGameProfile().name()))) return false;
            return player.connection.getPlayerInfo(p.getUUID()) == null ? npcBots : auraPlayers;
        }
        if (other instanceof AbstractVillager) return npcBots;
        return (other instanceof Enemy && auraMobs) || (other instanceof Animal && auraPassiveMobs);
    }

    // Same ordering as the donor's stable distance sort. A single pass avoids 80 Point objects and a list per tick.
    private static final class AimPoint {
        double x,y,z, px,py,pz, distance;
        void clear() { distance = Double.POSITIVE_INFINITY; }
        void begin(LocalPlayer p) {
            clear();
            px = p.getX(); py = p.getY() + 1.0; pz = p.getZ();
        }
        void add(double x, double y, double z) {
            double dx = x - px, dy = y - py, dz = z - pz;
            double sq = dx * dx + dy * dy + dz * dz;
            if (sq < distance) {
                distance = sq;
                this.x = x; this.y = y; this.z = z;
            }
        }
    }

    private Vec3 rot(LocalPlayer player, LivingEntity e) {
        var box = e.getBoundingBox();
        final double b = .15f, x = e.getX(), y = e.getY(), z = e.getZ();
        AimPoint p = targetp;
        p.begin(player);
        p.add(box.maxX, box.maxY, box.maxZ);
        p.add(box.maxX, box.maxY, box.minZ);
        p.add(box.minX, box.maxY, box.maxZ);
        p.add(box.minX, box.maxY, box.minZ);
        p.add(box.maxX, y, box.maxZ);
        p.add(box.maxX, y, box.minZ);
        p.add(box.minX, y, box.maxZ);
        p.add(box.minX, y, box.minZ);
        p.add(box.maxX, box.minY, box.maxZ);
        p.add(box.maxX, box.minY, box.minZ);
        p.add(box.minX, box.minY, box.maxZ);
        p.add(box.minX, box.minY, box.minZ);
        p.add(x, box.minY, box.maxZ);
        p.add(x, box.minY, box.minZ);
        p.add(box.minX, box.minY, z);
        p.add(x, box.maxY, box.maxZ);
        p.add(x, box.maxY, box.minZ);
        p.add(box.minX, box.maxY, z);
        p.add(x, y, box.maxZ);
        p.add(x, y, box.minZ);
        p.add(box.minX, y, z);
        p.add(x + b, box.minY, box.maxZ);
        p.add(x + b, box.minY, box.minZ);
        p.add(box.minX, box.minY, z + b);
        p.add(x + b, box.maxY, box.maxZ);
        p.add(x + b, box.maxY, box.minZ);
        p.add(box.minX, box.maxY, z + b);
        p.add(x + b, y, box.maxZ);
        p.add(x + b, y, box.minZ);
        p.add(box.minX, y, z + b);
        p.add(x - b, box.minY, box.maxZ);
        p.add(x - b, box.minY, box.minZ);
        p.add(x - b, box.maxY, box.maxZ);
        p.add(x - b, box.maxY, box.minZ);
        p.add(box.minX, box.maxY, z - b);
        p.add(x - b, y, box.maxZ);
        p.add(x - b, y, box.minZ);
        p.add(box.minX, y, z - b);
        p.add(box.maxX, box.maxY - b, box.maxZ);
        p.add(box.maxX, box.maxY - b, box.minZ);
        p.add(box.minX, box.maxY - b, box.maxZ);
        p.add(box.minX, box.maxY - b, box.minZ);
        p.add(box.maxX, box.minY + b, box.maxZ);
        p.add(box.maxX, box.minY + b, box.minZ);
        p.add(box.minX, box.minY + b, box.maxZ);
        p.add(box.minX, box.minY + b, box.minZ);
        p.add(x, box.minY + b, box.maxZ);
        p.add(x, box.minY + b, box.minZ);
        p.add(box.minX, box.minY + b, z);
        p.add(x, box.maxY - b, box.maxZ);
        p.add(x, box.maxY - b, box.minZ);
        p.add(box.minX, box.maxY - b, z);
        p.add(x + b, box.minY + b, box.maxZ);
        p.add(x + b, box.minY + b, box.minZ);
        p.add(box.minX, box.minY + b, z + b);
        p.add(x + b, box.maxY - b, box.maxZ);
        p.add(x + b, box.maxY - b, box.minZ);
        p.add(box.minX, box.maxY - b, z + b);
        p.add(x - b, box.minY + b, box.maxZ);
        p.add(x - b, box.minY + b, box.minZ);
        p.add(x - b, box.maxY - b, box.maxZ);
        p.add(x - b, box.maxY - b, box.minZ);
        p.add(box.minX, box.maxY - b, z - b);
        return new Vec3(p.x, p.y, p.z);
    }

    private void onRotations(Minecraft mc, LocalPlayer player) {
        // Both modes in AttackAura use rot(). Vulcan differs in the optional pre-attack ray check.
        float[] matrix = DashRotationController.anglesTo(player.getEyePosition(), rot(player, target));
        DashRotationController.request(mc, matrix[0], matrix[1], 180, 180, 180, 180, silentRotation, 0,
                DashRotationController.ReturnMode.NONE);
    }

    private boolean onPreAttack(Minecraft mc, LocalPlayer player, boolean blocking) {
        if (player.distanceToSqr(target) > auraRange * auraRange
                || !player.isWithinAttackRange(target.getBoundingBox(), 0.0)) return false;
        if (weaponOnly && !player.getMainHandItem().is(ItemTags.SWORDS)
                && !player.getMainHandItem().is(ItemTags.AXES)) return false;
        if (attackFilters.requiresSword() && !player.getMainHandItem().is(ItemTags.SWORDS)) return false;
        if (!blocking && attackFilters.blocksAttack(player)) return false;
        if (auraRequireAim && rotationStyle == RotationMode.ADVANCED) {
            var info = player.connection.getPlayerInfo(player.getUUID());
            if (info == null || info.getLatency() < 70) {
                Vec3 from = player.getEyePosition();
                Vec3 end = from.add(player.getViewVector(1).scale(auraRange + auraTrackingExtra));
                var box = target.getBoundingBox().inflate(.12);
                if (!box.contains(from) && box.clip(from, end).isEmpty()) return false;
            }
        }
        // The vanilla attack cooldown supplies the missing KillauraUtils timing guard.
        if (player.getAttackStrengthScale(.5f) <= .9f) return false;
        if (!auraOnlyCrits || (spaceOnly && !mc.options.keyJump.isDown()) || checkObsidian(player)) return true;
        if (auraSmartCriticals && smartCriticalReady(player, auraSprintReset)) return true;
        boolean exempt = player.isPassenger() || player.onClimbable() || player.isInWater() || player.isInLava()
                || player.level().getBlockState(player.blockPosition()).is(Blocks.COBWEB);
        boolean clear = player.level().noCollision(player, player.getBoundingBox().move(0, .2, 0));
        block.set(player.getX(), player.getY() - .1, player.getZ());
        boolean liquidBelow = !player.level().getFluidState(block).isEmpty();
        boolean ready = exempt || (clear ? player.fallDistance >= .08 || liquidBelow
                : player.fallDistance <= 0 || player.onGround());
        if (!ready && auraSprintReset && player.isSprinting() && !player.onGround()) player.setSprinting(false);
        return ready;
    }

    private boolean checkObsidian(LocalPlayer player) {
        if (!noCritsIfObsidian) return false;
        BlockPos pos = player.blockPosition();
        for (int x = -4; x <= 4; ++x) for (int z = -4; z <= 4; ++z) {
            int horizontal = x*x + z*z;
            if (horizontal >= 25) continue;
            for (int y = -4; y <= 4; ++y) {
                if (horizontal + y*y >= 25) continue;
                block.set(pos.getX()+x, pos.getY()+y, pos.getZ()+z);
                if (player.level().getBlockState(block).is(Blocks.OBSIDIAN)) return true;
            }
        }
        return false;
    }

    private static boolean usingShield(LocalPlayer player) {
        return player.isBlocking() && player.getUsedItemHand() == InteractionHand.OFF_HAND
                && player.getOffhandItem().is(Items.SHIELD);
    }

    private static void resumeShield(Minecraft mc, LocalPlayer player) {
        if (mc.options.keyUse.isDown() && player.getOffhandItem().is(Items.SHIELD) && !player.isUsingItem())
            mc.gameMode.useItem(player, InteractionHand.OFF_HAND);
    }

    private int breakShield(LocalPlayer player) {
        if (auraShieldBreaker && !attackFilters.requiresSword() && target instanceof Player
                && target.isUsingItem() && target.getUseItem().is(Items.SHIELD)) {
            var inv = player.getInventory();
            for (int i = 0; i < 9; i++) if (inv.getItem(i).is(ItemTags.AXES)) return i;
        }
        return -1;
    }

    private void attackEntity(Minecraft mc, LocalPlayer player, boolean blocking) {
        var inv = player.getInventory();
        int slot = inv.getSelectedSlot(), axe = breakShield(player);
        if (blocking) mc.gameMode.releaseUsingItem(player);
        try {
            if (axe >= 0 && axe != slot) inv.setSelectedSlot(axe);
            if (auraSprintReset && player.isSprinting()) player.setSprinting(false);
            mc.gameMode.attack(player, target);
            player.swing(InteractionHand.MAIN_HAND);
            recordAttack(target);
        } finally {
            if (axe >= 0 && axe != slot) inv.setSelectedSlot(slot);
            if (blocking) resumeShield(mc, player);
        }
    }

    private static final class Ring {
        static final float[] COS = new float[361], SIN = new float[361];
        static {
            for (int i = 0; i <= 360; ++i) {
                COS[i] = (float)Math.cos(Math.toRadians(i));
                SIN[i] = (float)Math.sin(Math.toRadians(i));
            }
        }
    }

    void onRender(Minecraft mc, MultiBufferSource source, int accent) {
        LivingEntity e = target();
        if (!targetEsp || e == null || e.level() != mc.level || owner == null) return;
        float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(!mc.level.tickRateManager().isEntityFrozen(e));
        var camera = mc.gameRenderer.getMainCamera().position();
        float x = (float)(Mth.lerp(partial, e.xOld, e.getX()) - camera.x);
        float y = (float)(Mth.lerp(partial, e.yOld, e.getY()) - camera.y);
        float z = (float)(Mth.lerp(partial, e.zOld, e.getZ()) - camera.z);
        double circleValue = (System.nanoTime() - started) * 1.0e-9;
        float h = (float)(.5 * (1 + Math.sin(Math.TAU * circleValue * .3)));
        if (h > .99f) canDown = false;
        else if (h < .01f) canDown = true;
        float radius = e.getBbWidth() + .1f;
        y += (e.getBbHeight() + .2f) * h;
        float fadeY = y + (canDown ? -.5f * (1 - h) : .5f * h);
        int alpha = Math.round(255 * (canDown ? h : 1-h)) << 24;
        VertexConsumer out = source.getBuffer(RenderTypes.debugQuads());
        float x0 = x + radius, z0 = z;
        for (int i = 1; i <= 360; ++i) {
            float x1 = x + Ring.COS[i] * radius, z1 = z - Ring.SIN[i] * radius;
            int rgb = MthColor.mix(accent, Ring.SIN[(i * 4) % 360]);
            out.addVertex(x0,y,z0).setColor(alpha | rgb);
            out.addVertex(x1,y,z1).setColor(alpha | rgb);
            out.addVertex(x1,fadeY,z1).setColor(rgb);
            out.addVertex(x0,fadeY,z0).setColor(rgb);
            out.addVertex(x0,y,z0).setColor(0xff000000 | rgb);
            out.addVertex(x1,y,z1).setColor(0xff000000 | rgb);
            out.addVertex(x1,y+.012f,z1).setColor(0xff000000 | rgb);
            out.addVertex(x0,y+.012f,z0).setColor(0xff000000 | rgb);
            x0=x1; z0=z1;
        }
    }

    private static final class MthColor {
        static int mix(int accent, float wave) {
            return net.minecraft.util.ARGB.srgbLerp(.19f + .18f * wave, accent, 0xffffffff) & 0xffffff;
        }
    }
}
