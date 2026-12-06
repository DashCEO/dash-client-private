package com.dash.client.client.mixin;

import com.dash.client.client.DashKeybindSettings;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(KeyBindsScreen.class)
abstract class DashKeyBindsScreenMixin {
    // The reset button's enabled state and callback must operate on the same visible bindings.
    @ModifyExpressionValue(method = "*", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/Options;keyMappings:[Lnet/minecraft/client/KeyMapping;"))
    private KeyMapping[] dash$visibleBindingsForReset(KeyMapping[] bindings) {
        return DashKeybindSettings.visibleBindings(bindings);
    }
}
