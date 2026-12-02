package com.dash.client.client.mixin;

import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import org.lwjgl.util.freetype.FT_Face;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TrueTypeGlyphProvider.class)
public interface TrueTypeFaceAccessor {
    @Accessor("face")
    FT_Face dash$getFace();
}
