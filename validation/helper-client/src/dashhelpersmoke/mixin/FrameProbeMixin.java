package dashhelpersmoke.mixin;

import com.dash.client.client.HelperClientSmoke;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class FrameProbeMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void afterRender(DeltaTracker delta, boolean tick, CallbackInfo info) { HelperClientSmoke.frameRendered(); }
}
