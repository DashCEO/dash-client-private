package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe actual vanilla draw calls without intercepting or rewriting them. */
@Mixin(GuiGraphics.class)
abstract class GuiProbe {
    @Inject(method = "blitSprite(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIIII)V", at = @At("HEAD"))
    private void recordHud(RenderPipeline pipeline, Identifier id, int x, int y, int w, int h, int tint, CallbackInfo ci) {
        NoRenderSmoke.draw(id.getPath());
    }

    @Inject(method = "blitSprite(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V", at = @At("HEAD"))
    private void recordInventoryOrHeart(RenderPipeline pipeline, Identifier id, int x, int y, int w, int h, CallbackInfo ci) {
        NoRenderSmoke.draw(id.getPath());
    }

    @Inject(method = "blit(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V", at = @At("HEAD"))
    private void recordNausea(RenderPipeline pipeline, Identifier id, int x, int y, float u, float v,
                              int width, int height, int texWidth, int texHeight, int tint, CallbackInfo ci) {
        if (pipeline == RenderPipelines.GUI_NAUSEA_OVERLAY) NoRenderSmoke.draw("nauseaOverlay");
    }
}
