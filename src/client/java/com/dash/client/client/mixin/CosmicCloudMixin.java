package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import com.dash.client.client.CosmicSky;
import com.dash.client.client.render.sky.DashSkyRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
abstract class CosmicCloudMixin {
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;addCloudsPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/CloudStatus;Lnet/minecraft/world/phys/Vec3;JFIF)V"))
    private void dash$atmosphericClouds(LevelRenderer renderer, FrameGraphBuilder graph,
                                        CloudStatus cloudStatus, Vec3 cameraPosition,
                                        long gameTime, float partialTick, int color, float height,
                                        Operation<Void> original) {
        var level = Minecraft.getInstance().level;
        if (DashSkyRenderer.shaderPackActive()) {
            original.call(renderer, graph, cloudStatus, cameraPosition, gameTime, partialTick, color, height);
        } else if (!CosmicSky.isActive(level)) {
            original.call(renderer, graph, cloudStatus, cameraPosition, gameTime, partialTick,
                    Atmosphere.cloudColor(level, color), height);
        }
    }
}
