package dev.tachyoncore.mc.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces {@link StructureTemplate.Palette}'s non-thread-safe {@code HashMap} block-filter cache
 * with a lock-free {@link ConcurrentHashMap} so concurrent multi-core {@code STRUCTURE_STARTS}
 * Jigsaw placements never race on {@code computeIfAbsent}.
 */
@Mixin(StructureTemplate.Palette.class)
public abstract class StructureTemplatePaletteMixin {
    @Shadow
    @Final
    @Mutable
    private Map<Block, List<StructureTemplate.StructureBlockInfo>> cache;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$useConcurrentPaletteCache(
        List<StructureTemplate.StructureBlockInfo> blocks,
        CallbackInfo ci
    ) {
        this.cache = new ConcurrentHashMap<>();
    }
}
