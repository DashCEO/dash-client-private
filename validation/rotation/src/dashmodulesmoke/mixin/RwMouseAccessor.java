package dashmodulesmoke.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Simulate focused input in the isolated test window without capturing the desktop mouse. */
@Mixin(MouseHandler.class)
public interface RwMouseAccessor {
    @Accessor("accumulatedDX") void dashRw$dx(double dx);
    @Accessor("accumulatedDY") void dashRw$dy(double dy);
    @Invoker("turnPlayer") void dashRw$turn(double seconds);
    @Accessor("mouseGrabbed")
    void dashRw$setGrabbed(boolean grabbed);
}
