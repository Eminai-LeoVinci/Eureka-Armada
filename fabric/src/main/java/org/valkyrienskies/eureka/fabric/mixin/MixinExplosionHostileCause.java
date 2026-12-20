package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Mixin;
import org.valkyrienskies.eureka.ship.BreakCause;

/**
 * (0.1.4) An explosion taking blocks off a ship is a hit on her, for hull damage: {@code finalizeExplosion} is where
 * the blocks an explosion chose come off. See {@link BreakCause}. Wrapped whole, with the mark taken off in a finally.
 *
 * <p>1.21.11: {@code Explosion} is an interface and {@code finalizeExplosion} is gone. The server's
 * {@code ServerExplosion.explode} hands the blocks it chose to {@code interactWithBlocks}, which is where they come off
 * now, so that is the call wrapped.
 */
@Mixin(ServerExplosion.class)
public class MixinExplosionHostileCause {

    @WrapMethod(method = "interactWithBlocks(Ljava/util/List;)V")
    private void vs_eureka$markHostile(final List<BlockPos> blocks, final Operation<Void> original) {
        BreakCause.enterHostile();
        try {
            original.call(blocks);
        } finally {
            BreakCause.exitHostile();
        }
    }
}
