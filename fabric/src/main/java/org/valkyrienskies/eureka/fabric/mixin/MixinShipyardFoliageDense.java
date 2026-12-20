package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.level.chunk.LevelChunkSection;
import org.joml.Vector3ic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.core.internal.world.chunks.VsiTerrainUpdate;
import org.valkyrienskies.eureka.EurekaWeights;

/**
 * (0.1.4 review) The chunk-load half of {@link MixinShipyardFoliageSetBlock}: a ship's own foliage keeps VS2's type
 * when her chunks load, so it collides after a reload as it did when it was placed.
 *
 * <p>VS2 hands vs-core a whole chunk section at once through {@code VSGameUtilsKt.toDenseVoxelUpdate(LevelChunkSection,
 * Vector3ic)} (chunks loading on either side, an assembly's connectivity pass), each block typed from the same cache.
 * For a SHIPYARD section whose palette may hold foliage, {@link EurekaWeights#shipyardDenseUpdate} builds the update
 * instead, the same way but with her foliage at VS2's own type, and this returns it; any other section (every world
 * section) costs one check and goes to VS2's own code untouched. javap on the td.20 jars (fc1e262e26, 539941e906) and
 * on 1.20.1's official VS2 2.4.11+9a09dd2609: one method of that name, static, (LevelChunkSection, Vector3ic) returning
 * vs-core 1.1.0's VsiTerrainUpdate.
 *
 * <p>Name only, since the descriptor holds Minecraft types and the class is not remapped ({@code remap = false}, a VS2
 * class). {@code require = 0}: a VS2 build without it leaves the foliage air after a reload, as before this fix.
 */
@Mixin(targets = "org.valkyrienskies.mod.common.VSGameUtilsKt", remap = false)
public abstract class MixinShipyardFoliageDense {

    @Inject(method = "toDenseVoxelUpdate", at = @At("HEAD"), cancellable = true, require = 0)
    private static void vs_eureka$shipyardFoliage(final LevelChunkSection section, final Vector3ic chunkPos,
        final CallbackInfoReturnable<VsiTerrainUpdate> cir) {
        final VsiTerrainUpdate update = EurekaWeights.shipyardDenseUpdate(section, chunkPos);
        if (update != null) {
            cir.setReturnValue(update);
        }
    }
}
