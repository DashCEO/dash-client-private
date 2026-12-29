package dashmodulesmoke.mixin;

import com.dash.client.client.RwSmoke;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class RwFrameMixin {
    @Inject(method = "setup", at = @At("RETURN"))
    private void dashRw$frame(CallbackInfo ci) {
        RwSmoke.observeFrame((Camera)(Object)this);
    }
}
