package org.valkyrienskies.eureka.fabric.mixin;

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
 * Every question vanilla asks while a player crouches -- "would this step leave me over a drop?" in
 * {@code maybeBackOffFromEdge}, and "am I standing on anything at all?" in {@code isAboveGround} -- goes through
 * {@code canFallAtLeast}, which tests a thin box under the feet with {@code Level.noCollision}. That only sees the
 * world's own blocks, and a deck lives in the shipyard, so on a ship every step read as a cliff and was backed off
 * to nothing. Wrapping the one test there fixes both questions at once: the box only counts as empty when no ship
 * block reaches into it either ({@link ShipFooting#shipSupports}). Crouching then walks at vanilla's sneak speed
 * and stops where vanilla stops on land, with the edge of the hitbox over the rim, on the client and on the server
 * alike.
 */
@Mixin(Player.class)
public abstract class MixinPlayerCrouchOnShips {

    @WrapOperation(
        method = "canFallAtLeast",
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
