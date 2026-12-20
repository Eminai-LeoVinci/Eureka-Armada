package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.core.internal.world.VsiShipWorld;
import org.valkyrienskies.core.internal.world.chunks.VsiBlockType;
import org.valkyrienskies.eureka.EurekaWeights;

/**
 * (0.1.4 review) Foliage built into a ship keeps VS2's own block type, so it stays part of her; world foliage stays air
 * to ships (shipsPhaseThroughFoliage). See {@link EurekaWeights#typeAt}.
 *
 * <p>Armada's type answer for foliage ({@code EurekaWeights.getBlockStateType}) is cached per block state and cannot
 * tell where a block stands, so on its own it also took a ship's own leaves, vines and flowers out of her voxel box
 * (shipAABB) and her active chunks: vs-core counts a block toward both only when the type it is handed is not air.
 * Every block change reaches vs-core through one call in VS2's {@code BlockStateInfo.onSetBlock(Level, int, int, int,
 * BlockState, BlockState)}: {@code VsiShipWorld.onSetBlock(x, y, z, dimension, prevType, newType, prevMass, newMass)}
 * (javap -c on the td.20 jars, fc1e262e26 and 539941e906, and on 1.20.1's official VS2 2.4.11+9a09dd2609 with vs-core
 * 1.1.0: the only call of it in that method, same owner and descriptor). That call is wrapped,
 * and at a shipyard position each side's type is swapped for VS2's own when its state is foliage.
 *
 * <p>{@code onSetBlock*}: both overloads, by name only, since their descriptors hold Minecraft types and the class is
 * not remapped; the BlockPos one only forwards to the other and has no such call, so it takes no injection.
 * {@code remap = false}: a VS2 class, and the call's descriptor holds no Minecraft type. {@code require = 0}: a VS2
 * build without this call leaves a ship's foliage as air, as before this fix, rather than stopping the game from
 * starting. EurekaWeights logs one line the first time it swaps a type. Runs on both sides.
 */
@Mixin(targets = "org.valkyrienskies.mod.common.BlockStateInfo", remap = false)
public abstract class MixinShipyardFoliageSetBlock {

    @WrapOperation(
        method = "onSetBlock*",
        at = @At(
            value = "INVOKE",
            target = "Lorg/valkyrienskies/core/internal/world/VsiShipWorld;onSetBlock(IIILjava/lang/String;"
                + "Lorg/valkyrienskies/core/internal/world/chunks/VsiBlockType;"
                + "Lorg/valkyrienskies/core/internal/world/chunks/VsiBlockType;DD)V"
        ),
        require = 0
    )
    private void vs_eureka$shipyardFoliage(final VsiShipWorld world, final int x, final int y, final int z,
        final String dimension, final VsiBlockType prevType, final VsiBlockType newType, final double prevMass,
        final double newMass, final Operation<Void> original,
        @Local(argsOnly = true, ordinal = 0) final BlockState prevState,
        @Local(argsOnly = true, ordinal = 1) final BlockState newState) {
        original.call(
            world, x, y, z, dimension,
            EurekaWeights.typeAt(x >> 4, z >> 4, prevState, prevType),
            EurekaWeights.typeAt(x >> 4, z >> 4, newState, newType),
            prevMass, newMass
        );
    }
}
