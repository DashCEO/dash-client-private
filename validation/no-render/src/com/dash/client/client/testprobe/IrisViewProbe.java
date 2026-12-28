package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CapturedRenderingState", remap = false)
abstract class IrisViewProbe {
    // Iris moves the nausea scale from the vanilla projection into the model-view matrix.
    // Rotations and translations in this stationary, portal-free scene have unit determinant.
    @Inject(method = "setGbufferModelView(Lorg/joml/Matrix4fc;)V", at = @At("HEAD"))
    private void recordView(Matrix4fc view, CallbackInfo ci) {
        NoRenderSmoke.shaderViewScale = view.determinant3x3();
    }
}
