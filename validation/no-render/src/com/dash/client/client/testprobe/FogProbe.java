package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FogRenderer.class)
abstract class FogProbe {
    @Inject(method = "updateBuffer", at = @At("HEAD"))
    private void recordFog(ByteBuffer buffer, int offset, Vector4f color, float near, float far,
                           float terrainNear, float terrainFar, float sky, float clouds, CallbackInfo ci) {
        NoRenderSmoke.fogEnd = far;
    }
}
