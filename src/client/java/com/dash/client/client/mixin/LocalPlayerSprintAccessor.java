package com.dash.client.client.mixin;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LocalPlayer.class)
public interface LocalPlayerSprintAccessor {
    @Accessor("yRotLast") float dash$lastMovementYaw();
    @Accessor("xRotLast") float dash$lastMovementPitch();

    @Invoker("sendIsSprintingIfNeeded")
    void dash$syncSprinting();
}
