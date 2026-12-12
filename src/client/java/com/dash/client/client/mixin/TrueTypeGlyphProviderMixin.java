package com.dash.client.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import org.lwjgl.util.freetype.FT_Face;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(TrueTypeGlyphProvider.class)
abstract class TrueTypeGlyphProviderMixin {
    @Shadow private FT_Face face;

    @WrapMethod(method = "getGlyph")
    private UnbakedGlyph dash$keepFaceOpenWhileReading(int codePoint, Operation<UnbakedGlyph> original) {
        synchronized (this) {
            return face == null ? null : original.call(codePoint);
        }
    }

    @WrapMethod(method = "close")
    private void dash$waitForGlyphUse(Operation<Void> original) {
        // Vanilla's library lock coordinates face creation/destruction but does not guard glyph readers.
        synchronized (this) {
            original.call();
        }
    }
}
