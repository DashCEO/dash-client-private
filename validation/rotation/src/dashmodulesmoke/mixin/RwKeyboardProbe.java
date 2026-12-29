package dashmodulesmoke.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Drive the isolated client's normal key-event path without injecting desktop input. */
@Mixin(KeyboardHandler.class)
public interface RwKeyboardProbe {
    @Invoker("keyPress") void dashTest$key(long window, int action, KeyEvent event);
}
