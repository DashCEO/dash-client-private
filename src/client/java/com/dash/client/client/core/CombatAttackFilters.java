package com.dash.client.client.core;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public record CombatAttackFilters(int skipMask, int targetMask) {
    public static final int SKIP_POTIONS = 1;
    public static final int SKIP_FOOD = 2;
    public static final int REQUIRE_SWORD = 4;
    public static final int TARGET_INVISIBLE = 1;
    public static final int TARGET_ARMORED = 2;
    public static final int TARGET_UNARMORED = 4;
    public static final int THROUGH_GRASS = 8;

    private static final int DEFAULT_SKIP_MASK = SKIP_POTIONS | SKIP_FOOD;
    private static final int DEFAULT_TARGET_MASK = TARGET_INVISIBLE | TARGET_ARMORED | TARGET_UNARMORED;
    public static final CombatAttackFilters DEFAULTS = new CombatAttackFilters(DEFAULT_SKIP_MASK, DEFAULT_TARGET_MASK);

    public CombatAttackFilters {
        if ((skipMask & ~(DEFAULT_SKIP_MASK | REQUIRE_SWORD)) != 0) skipMask = DEFAULT_SKIP_MASK;
        if ((targetMask & ~(DEFAULT_TARGET_MASK | THROUGH_GRASS)) != 0) targetMask = DEFAULT_TARGET_MASK;
    }

    public boolean requiresSword() {
        return (skipMask & REQUIRE_SWORD) != 0;
    }

    public boolean blocksAttack(Player player) {
        if (requiresSword() && !player.getMainHandItem().is(ItemTags.SWORDS)) return true;
        if (!player.isUsingItem()) return false;
        var active = player.getUseItem();
        if (active.has(DataComponents.POTION_CONTENTS)) return (skipMask & SKIP_POTIONS) != 0;
        if (active.has(DataComponents.FOOD)) return (skipMask & SKIP_FOOD) != 0;
        return true;
    }

    public boolean allowsTarget(LivingEntity target) {
        if (target.isInvisible() && (targetMask & TARGET_INVISIBLE) == 0) return false;
        if (!(target instanceof Player player)) return true;
        boolean armored = !player.getItemBySlot(EquipmentSlot.HEAD).isEmpty()
                || !player.getItemBySlot(EquipmentSlot.CHEST).isEmpty()
                || !player.getItemBySlot(EquipmentSlot.LEGS).isEmpty()
                || !player.getItemBySlot(EquipmentSlot.FEET).isEmpty();
        return (targetMask & (armored ? TARGET_ARMORED : TARGET_UNARMORED)) != 0;
    }

    public boolean hasClearPath(Player player, Vec3 start, Vec3 end) {
        return clip(player, start, end).getType() == HitResult.Type.MISS;
    }

    public HitResult pick(LocalPlayer player, double range) {
        var ordinary = player.raycastHitResult(1.0F, player);
        if ((targetMask & THROUGH_GRASS) == 0 || ordinary.getType() != HitResult.Type.BLOCK
                || !(ordinary instanceof BlockHitResult hit)
                || !isGrass(player.level().getBlockState(hit.getBlockPos()))) return ordinary;

        Vec3 eye = player.getEyePosition(1.0F);
        double reach = Math.min(range, Math.min(player.entityInteractionRange(),
                player.entityAttackRange().effectiveMaxRange(player)));
        Vec3 lookOffset = player.getViewVector(1.0F).scale(reach);
        Vec3 end = clip(player, eye, eye.add(lookOffset)).getLocation();
        var entityHit = ProjectileUtil.getEntityHitResult(player, eye, end,
                player.getBoundingBox().expandTowards(lookOffset).inflate(1.0),
                EntitySelector.CAN_BE_PICKED, eye.distanceToSqr(end));
        return entityHit != null ? entityHit : ordinary;
    }

    private BlockHitResult clip(Player player, Vec3 start, Vec3 end) {
        if ((targetMask & THROUGH_GRASS) == 0) {
            return player.level().clip(new ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        }
        CollisionContext collision = CollisionContext.of(player);
        return player.level().clip(new ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, collision) {
            @Override
            public VoxelShape getBlockShape(BlockState state, BlockGetter level, BlockPos pos) {
                if (isGrass(state) && state.getCollisionShape(level, pos, collision).isEmpty()) return Shapes.empty();
                return super.getBlockShape(state, level, pos);
            }
        });
    }

    private static boolean isGrass(BlockState state) {
        return state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.SHORT_DRY_GRASS) || state.is(Blocks.TALL_DRY_GRASS);
    }
}
