package com.dash.client.client.mixin;

import com.dash.client.client.PlayerChams;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderDispatcher.class)
abstract class PlayerChamsMixin {
    @WrapOperation(method = "submit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/CameraRenderState;)V"))
    private void dash$playerChams(EntityRenderer<?, ?> renderer, EntityRenderState entity, PoseStack poses,
                                  SubmitNodeCollector collector, CameraRenderState camera, Operation<Void> original) {
        if (PlayerChams.applies(entity, collector)) {
            PlayerChams.draw(batch -> original.call(renderer, entity, poses, batch, camera));
        } else {
            original.call(renderer, entity, poses, collector, camera);
        }
    }
}
