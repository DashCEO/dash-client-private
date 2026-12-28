package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.custom.CustomUniforms", remap = false)
abstract class IrisUniformProbe {
    @Inject(method = "push(Ljava/lang/Object;)V", at = @At("RETURN"))
    private void recordShaderValues(Object pass, CallbackInfo ci) {
        NoRenderSmoke.sampleShader();
    }
}
