package com.dash.client.client.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LivingEntity.class)
public interface JumpCooldownAccessor {
    @Accessor("noJumpDelay")
    void dash$setJumpCooldown(int ticks);

}