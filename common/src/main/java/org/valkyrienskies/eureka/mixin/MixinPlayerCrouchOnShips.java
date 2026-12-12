package org.valkyrienskies.eureka.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.ship.ShipFooting;

/**
 * Crouch-walking on a ship deck (N28): vanilla's crouch edge check, with ship blocks counted as ground.
 *
 * On 1.20.1 vanilla asks its two crouch questions -- "would this step leave me over a drop?" in
 * {@code maybeBackOffFromEdge}, and "am I standing on anything at all?" in {@code isAboveGround} -- with
 * {@code Level.noCollision} called inline, four times in all. That only sees the world's own blocks, and a deck
 * lives in the shipyard, so on a ship every step read as a cliff. Each call here only counts its box as empty when
 * no ship block reaches into it either ({@link ShipFooting#shipSupports}).
 *
 * This is the path the server runs. On the client VS2 2.4.11 usually takes the check over before vanilla's code is
 * reached; {@link MixinVS2CrouchBackOff} gives that path the same answer.
 */
@Mixin(Player.class)
public abstract class MixinPlayerCrouchOnShips {

    @WrapOperation(
        method = {"maybeBackOffFromEdge", "isAboveGround"},
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;noCollision(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Z"
        )
    )
    private boolean vs_eureka$shipDeckIsGround(final Level level, final Entity entity, final AABB box,
        final Operation<Boolean> original) {
        return original.call(level, entity, box) && !ShipFooting.shipSupports(level, entity, box);
    }
}
