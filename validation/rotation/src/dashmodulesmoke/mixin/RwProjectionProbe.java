package dashmodulesmoke.mixin;

import com.dash.client.client.RwSprintSmoke;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Observe the final world FOV (first call), not the independent projection of the hand. */
@Mixin(GameRenderer.class)
abstract class RwProjectionProbe {
    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/GameRenderer;getFov(Lnet/minecraft/client/Camera;FZ)F"),
            require = 1, allow = 1)
    private float dashTest$worldFov(float degrees) {
        RwSprintSmoke.observeFov(degrees);
        return degrees;
    }
}
