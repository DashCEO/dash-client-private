package com.dash.client.client.mixin;

import com.dash.client.client.SwingAnimation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
abstract class SwingAnimationMixin {
    // HeldItemHooks uses zero equip offset on the custom swing path.
    @ModifyArg(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;applyItemArmTransform(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/entity/HumanoidArm;F)V"), index = 2)
    private float dash$equipOffset(PoseStack poses, HumanoidArm arm, float vanilla) {
        if (!SwingAnimation.applies(arm)) return vanilla;
        var player = Minecraft.getInstance().player;
        return player.isUsingItem() || player.isAutoSpinAttack() ? vanilla : 0F;
    }

    @Inject(method = "swingArm", at = @At("HEAD"), cancellable = true)
    private void dash$swing(float swing, PoseStack poses, int side, HumanoidArm arm, CallbackInfo ci) {
        if (!SwingAnimation.applies(arm)) return;
        SwingAnimation.transform(swing, arm, poses);
        ci.cancel();
    }
}
