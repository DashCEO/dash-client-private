package com.dash.client.client.mixin;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LocalPlayer.class)
public interface LocalPlayerSprintAccessor {
    @Invoker("sendIsSprintingIfNeeded")
    void dash$syncSprinting();

    @Invoker("canStartSprinting")
    boolean dash$canStartSprinting();
}
