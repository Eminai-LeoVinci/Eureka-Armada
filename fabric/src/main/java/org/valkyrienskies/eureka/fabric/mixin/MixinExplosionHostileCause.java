package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.Explosion;
import org.spongepowered.asm.mixin.Mixin;
import org.valkyrienskies.eureka.ship.BreakCause;

/**
 * (0.1.4) An explosion taking blocks off a ship is a hit on her, for hull damage: {@code finalizeExplosion} is where
 * the blocks an explosion chose come off. See {@link BreakCause}. Wrapped whole, with the mark taken off in a finally.
 */
@Mixin(Explosion.class)
public class MixinExplosionHostileCause {

    @WrapMethod(method = "finalizeExplosion")
    private void vs_eureka$markHostile(final boolean spawnParticles, final Operation<Void> original) {
        BreakCause.enterHostile();
        try {
            original.call(spawnParticles);
        } finally {
            BreakCause.exitHostile();
        }
    }
}
