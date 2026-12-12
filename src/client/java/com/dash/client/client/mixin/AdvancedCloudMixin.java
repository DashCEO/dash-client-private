package com.dash.client.client.mixin;

import com.dash.client.client.render.sky.DashSkyRenderer;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CloudRenderer.class)
abstract class AdvancedCloudMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void dash$keepOneCloudLayer(int color, CloudStatus status, float height, Vec3 camera,
                                       long ticks, float partialTick, CallbackInfo ci) {
        if (DashSkyRenderer.cloudsRenderedThisFrame()) {
            ci.cancel();
        }
    }
}
