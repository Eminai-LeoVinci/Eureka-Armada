package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.valkyrienskies.eureka.ship.BreakCause;

/**
 * (0.1.4) Fire burning through a block of a ship is a hit on her, for hull damage: {@code checkBurnOut} is where a
 * fire consumes the block beside it (replacing it with fire, or removing it). See {@link BreakCause}. Wrapped whole,
 * so it composes with {@link MixinShipFireContainment}'s wraps on the same calls.
 */
@Mixin(FireBlock.class)
public class MixinFireBurnHostileCause {

    @WrapMethod(method = "checkBurnOut")
    private void vs_eureka$markHostile(final Level level, final BlockPos pos, final int chance, final RandomSource random,
        final int age, final Operation<Void> original) {
        BreakCause.enterHostile();
        try {
            original.call(level, pos, chance, random, age);
        } finally {
            BreakCause.exitHostile();
        }
    }
}
