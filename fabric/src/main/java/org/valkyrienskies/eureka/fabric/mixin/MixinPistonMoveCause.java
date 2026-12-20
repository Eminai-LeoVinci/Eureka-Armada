package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.valkyrienskies.eureka.ship.BreakCause;

/**
 * (0.1.4) A piston extending or retracting moves blocks rather than losing them, so hull damage ignores what happens
 * inside the move -- the head appearing and going, the cells pushed out of and into. Without this a piston door aboard
 * read as a hit every time it opened, and kept the ship in a fight. See {@link BreakCause}.
 */
@Mixin(PistonBaseBlock.class)
public class MixinPistonMoveCause {

    @WrapMethod(method = "triggerEvent")
    private boolean vs_eureka$markPistonMove(final BlockState state, final Level level, final BlockPos pos,
        final int id, final int param, final Operation<Boolean> original) {
        BreakCause.enterMove();
        try {
            return original.call(state, level, pos, id, param);
        } finally {
            BreakCause.exitMove();
        }
    }
}
