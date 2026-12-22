package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.cannon.CannonSeat;

/**
 * (0.1.5) A gunner who leaves a gun ashore stays standing where they stood at it. Vanilla would put them on top of the
 * seat, most of a block up (its rider hangs below it: CannonMounts.shoreSeat), to drop back to the ground.
 *
 * <p>On {@link Entity}, which VS2's seat hands the question on to.
 */
@Mixin(Entity.class)
public class MixinEntityShoreGunDismount {

    @Inject(method = "getDismountLocationForPassenger", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$stayStanding(final LivingEntity passenger, final CallbackInfoReturnable<Vec3> cir) {
        if (CannonSeat.isShoreSeat((Entity) (Object) this)) cir.setReturnValue(passenger.position());
    }
}
