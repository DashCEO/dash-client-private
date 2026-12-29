package dashmodulesmoke.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Simulate focused input in the isolated test window without capturing the desktop mouse. */
@Mixin(MouseHandler.class)
public interface RwMouseAccessor {
    @Accessor("mouseGrabbed")
    void dashRw$setGrabbed(boolean grabbed);
}
