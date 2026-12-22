package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class NauseaProbe {
    // This scale is the shared nausea/portal transform. The test world has no portals.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lorg/joml/Matrix4f;scale(FFF)Lorg/joml/Matrix4f;", remap = false))
    private void recordDistortion(CallbackInfo ci) {
        NoRenderSmoke.draw("distortion");
    }
}
