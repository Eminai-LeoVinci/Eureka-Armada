package org.valkyrienskies.eureka.mixin;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.core.api.ships.Ship;
import org.valkyrienskies.eureka.ship.ShipFooting;
import org.valkyrienskies.mod.common.util.EntityDragger;

/**
 * Vanilla's crouch feel on a 1.20.1 ship deck, in place of VS2 2.4.11's (N28).
 *
 * On the client, VS2's own MixinPlayer cancels vanilla's {@code maybeBackOffFromEdge} at its head while the centre
 * of the player's feet is over a ship block, and returns {@link EntityDragger#backOff} instead: a guard that stops
 * the player when that CENTRE reaches the rim. The user asked for vanilla's feel on every version, where you can
 * lean out over the rim, so this answers VS2's call with vanilla's own stepping, on ship-aware footing
 * ({@link ShipFooting#backOffFromEdge}). Past that point, and always on the server, vanilla's code runs with the
 * same footing (MixinPlayerCrouchOnShips), so both paths agree on where a crouching player stops.
 *
 * Hooking VS2's method rather than racing VS2's injection at the head of vanilla's is deliberate: two cancelling
 * injections at one HEAD run in an order set by mixin priority and application order, which is fragile; this target
 * is VS2's alone. It is optional ({@code require = 0}): Armada accepts later VS2 2.x releases too, and if one renames
 * or reshapes this method the hook is skipped and VS2's centre stop comes back, instead of the game failing to start.
 */
@Mixin(value = EntityDragger.class, remap = false)
public abstract class MixinVS2CrouchBackOff {

    @Inject(method = "backOff", at = @At("HEAD"), cancellable = true, require = 0)
    private static void vs_eureka$vanillaCrouchFeel(final Vec3 move, final Ship ship, final Player player,
        final Level level, final CallbackInfoReturnable<Vec3> cir) {
        cir.setReturnValue(ShipFooting.backOffFromEdge(player, move));
    }
}
