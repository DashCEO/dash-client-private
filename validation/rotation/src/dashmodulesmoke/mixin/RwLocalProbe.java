package dashmodulesmoke.mixin;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Read-only comparison with vanilla's last completed player update. QA JAR only. */
@Mixin(LocalPlayer.class)
public interface RwLocalProbe {
    @Accessor("yRotLast") float dashTest$sentYaw();
    @Accessor("xRotLast") float dashTest$sentPitch();
    @Invoker("isHorizontalCollisionMinor") boolean dashTest$minor(Vec3 displacement);
}
