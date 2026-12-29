package dashmodulesmoke.mixin;

import com.dash.client.client.RwSmoke;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Count damage on the isolated integrated server, independently of local animations. */
@Mixin(Player.class)
abstract class RwDamageProbe {
    @Unique private float dashTest$before;

    @Inject(method = "attack", at = @At("HEAD"))
    private void dashTest$beforeHit(Entity victim, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer && victim instanceof ServerPlayer target) {
            dashTest$before = target.getHealth();
        }
    }

    @Inject(method = "attack", at = @At("RETURN"))
    private void dashTest$afterHit(Entity victim, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer actor && victim instanceof ServerPlayer target) {
            RwSmoke.observeDamage(actor, target, dashTest$before);
        }
    }
}
