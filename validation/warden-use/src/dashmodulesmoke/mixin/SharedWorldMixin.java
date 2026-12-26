package dashmodulesmoke.mixin;

import com.dash.client.client.UseWalkingChecks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Exercise the integrated-host branch without opening a LAN socket or changing server state. */
@Mixin(IntegratedServer.class)
abstract class SharedWorldMixin {
    @Inject(method = "isPublished", at = @At("HEAD"), cancellable = true)
    private void reportSharedOnClientOnly(CallbackInfoReturnable<Boolean> result) {
        if (UseWalkingChecks.simulateShared && Minecraft.getInstance().isSameThread()) result.setReturnValue(true);
    }
}
