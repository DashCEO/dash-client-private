package com.dash.client.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "com.mojang.blaze3d.font.TrueTypeGlyphProvider$Glyph")
abstract class TrueTypeGlyphBakeMixin {
    @Shadow @Final private TrueTypeGlyphProvider field_2336;
    @Shadow @Final private GlyphInfo info;

    @WrapMethod(method = "bake")
    private BakedGlyph dash$keepFaceOpenWhileBaking(UnbakedGlyph.Stitcher stitcher, Operation<BakedGlyph> original) {
        synchronized (field_2336) {
            // A retained glyph can reach the atlas after its resource pack has already been removed.
            if (((TrueTypeFaceAccessor) field_2336).dash$getFace() == null) {
                return new EmptyGlyph(info.getAdvance()).bake(stitcher);
            }
            return original.call(stitcher);
        }
    }
}
