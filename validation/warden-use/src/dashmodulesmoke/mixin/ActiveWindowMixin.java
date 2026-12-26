package dashmodulesmoke.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
abstract class ActiveWindowMixin {
    @Inject(method = "isWindowActive", at = @At("HEAD"), cancellable = true)
    private void useFixtureFocus(CallbackInfoReturnable<Boolean> result) {
        result.setReturnValue(true);
    }
}
