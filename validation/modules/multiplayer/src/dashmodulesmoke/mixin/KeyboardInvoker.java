package dashmodulesmoke.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Invoke the in-game key callback in the isolated QA window. Never generate OS input. */
@Mixin(KeyboardHandler.class)
public interface KeyboardInvoker {
    @Invoker("keyPress")
    void localKey(long window, int action, KeyEvent event);
}
