package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.cannon.CannonSeat;
import org.valkyrienskies.mod.common.entity.ShipMountedToData;
import org.valkyrienskies.mod.common.entity.ShipMountingEntity;

/**
 * (0.1.4) A gunner stands at his gun: a cannon's seat ({@link CannonSeat}) takes back the half block VS2 drops a passenger
 * seat's mount point for its sitting pose. The mount point is where the rider is drawn and his eye is measured from, so
 * the gunner's feet are on the deck and his eye at standing height. Both sides, as VS2 reads it on both.
 */
@Mixin(value = ShipMountingEntity.class, remap = false)
public class MixinCannonSeatStanding {

    @ModifyReturnValue(method = "provideShipMountedToData", at = @At("RETURN"))
    private ShipMountedToData vs_eureka$standAtGun(final ShipMountedToData original) {
        if (original == null) return null;
        final ShipMountingEntity self = (ShipMountingEntity) (Object) this;
        if (!self.vs$isPassengerSeat() || !CannonSeat.isCannonSeat(self)) return original;
        final Vector3dc at = original.getMountPosInShip();
        return new ShipMountedToData(
            original.getShipMountedTo(), new Vector3d(at.x(), at.y() + CannonSeat.SITTING_DROP, at.z()));
    }
}
