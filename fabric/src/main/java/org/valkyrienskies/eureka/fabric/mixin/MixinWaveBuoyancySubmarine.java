package org.valkyrienskies.eureka.fabric.mixin;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.eureka.ship.SubWaves;

/**
 * (N37) Lets a dived submarine feel only a share of VS2's ocean swell, the share {@link SubWaves} holds for her hull.
 *
 * <p>VS2's {@code WaveBuoyancyAttachment.physTick} bobs every hull touching the sea on the ocean waves the shader
 * draws: it pushes a grid of points on the hull, one {@code PhysShip.applyWorldForceToModelPos} call each, with the
 * wave's push plus a damper on the point's vertical speed. Nothing in it reads depth, so a submarine thirty blocks down
 * heaved and rocked as a boat does, and its damping took two thirds of any rise or dive her depth hold asked of her.
 * Redirecting that one call (the only one in the method, {@code javap}-checked in the VS2 builds for 1.21.11 and
 * 1.21.1) scales the whole force, push and damping both, by the share her lead set for the hull this physics tick: at
 * a full share the call goes through untouched, at none it is dropped, and between it gets a fresh vector, since
 * vs-core queues the force by reference.
 *
 * <p>No VS2 class is named in code: the target is a string, {@code @Pseudo} lets it be missing (a VS2 without the
 * wave bob), and {@code remap = false} because VS2's own classes are not obfuscated. {@code require = 0}: a VS2 build
 * that applies the bob differently leaves a dived submarine on the full swell, as before, where a required injection
 * would stop the game from starting.
 */
@Pseudo
@Mixin(targets = "org.valkyrienskies.mod.common.util.WaveBuoyancyAttachment", remap = false)
public abstract class MixinWaveBuoyancySubmarine {

    @Redirect(
        method = "physTick(Lorg/valkyrienskies/core/api/ships/PhysShip;"
            + "Lorg/valkyrienskies/core/api/world/PhysLevel;)V",
        require = 0,
        at = @At(
            value = "INVOKE",
            target = "Lorg/valkyrienskies/core/api/ships/PhysShip;"
                + "applyWorldForceToModelPos(Lorg/joml/Vector3dc;Lorg/joml/Vector3dc;)V"
        )
    )
    private void vs_eureka$shareOfSwell(final PhysShip ship, final Vector3dc force, final Vector3dc pos) {
        final double share = SubWaves.scale(ship.getId());
        if (share >= 1.0) {
            ship.applyWorldForceToModelPos(force, pos);
        } else if (share > 0.0) {
            ship.applyWorldForceToModelPos(new Vector3d(force).mul(share), pos);
        }
    }
}
