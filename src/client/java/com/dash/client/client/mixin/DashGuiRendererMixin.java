package com.dash.client.client.mixin;

import com.dash.client.client.DashRenderManager;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiRenderer.class)
abstract class DashGuiRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void dash$flushGlintwein(GpuBufferSlice fog, CallbackInfo info) {
        DashRenderManager.flush();
    }
}
