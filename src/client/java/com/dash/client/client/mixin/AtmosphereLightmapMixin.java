package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(LightTexture.class)
abstract class AtmosphereLightmapMixin {
    @Shadow @Final private Minecraft minecraft;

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
        int tint = Atmosphere.skyLightTint(minecraft.level);
        if ((tint & 0xFFFFFF) == 0xFFFFFF) return original;
        return new Vector3f(original).mul((tint >> 16 & 255) / 255F, (tint >> 8 & 255) / 255F, (tint & 255) / 255F);
    }
}
