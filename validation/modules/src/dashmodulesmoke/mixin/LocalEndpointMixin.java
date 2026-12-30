package dashmodulesmoke.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** An integrated memory connection has no address. Supply one to the QA client only. */
@Mixin(ClientPacketListener.class)
abstract class LocalEndpointMixin {
    @Inject(method = "getServerData", at = @At("RETURN"), cancellable = true)
    private void modules$localAddress(CallbackInfoReturnable<ServerData> cir) {
        if ("transport".equals(System.getProperty("dash.module.run")) && cir.getReturnValue() == null
                && ((ClientPacketListener)(Object)this).getConnection().isMemoryConnection()) {
            cir.setReturnValue(new ServerData("Local fixture", "test.invalid", ServerData.Type.OTHER));
        }
    }
}
