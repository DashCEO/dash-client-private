package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LightTexture.class)
abstract class AtmosphereLightmapMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private boolean updateLightTexture;
    @Unique private final Vector3f dash$skyTint = new Vector3f();

    @Inject(method = "updateLightTexture", at = @At("HEAD"))
    private void dash$sampleAtmosphere(float partialTick, CallbackInfo ci) {
        if (Atmosphere.beginFrame()) updateLightTexture = true;
    }

    @ModifyArg(method = "updateLightTexture", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lcom/mojang/blaze3d/buffers/Std140Builder;putFloat(F)Lcom/mojang/blaze3d/buffers/Std140Builder;"),
            index = 0)
    private float dash$atmosphericSkyFactor(float original) {
        return Atmosphere.skyLight(minecraft.level, original);
    }

    @ModifyArg(method = "updateLightTexture", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/mojang/blaze3d/buffers/Std140Builder;putVec3(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/buffers/Std140Builder;"),
            index = 0)
    private Vector3fc dash$atmosphericSkyTint(Vector3fc original) {
        return Atmosphere.skyLightColor(minecraft.level, original, dash$skyTint);
    }
}
