package com.dash.client.client.mixin;

import java.util.List;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Level.class)
public interface WardenLevelAccessor {
    @Accessor("blockEntityTickers")
    List<TickingBlockEntity> dash$wardenTickers();
}
