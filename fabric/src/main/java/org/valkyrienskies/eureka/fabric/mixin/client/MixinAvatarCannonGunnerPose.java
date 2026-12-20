package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.cannon.CannonSeat;

/**
 * (0.1.4) A gunner manning a cannon stands too, arms left free (CannonSeat).
 *
 * <p>The 1.21.11 home of what 1.21.1 does in {@code PlayerEntityModelMixin} ({@code riding = false} for a cannon seat).
 * A player's pose is decided at extract time on this version, from {@code HumanoidRenderState.isPassenger}, which
 * {@code HumanoidModel.setupAnim} keys the leg-bend sit on. VS2's own {@code MixinAvatarRenderer} clears it for a helm
 * seat and leaves a passenger seat sitting; a cannon's seat is a VS2 passenger seat, so it is cleared here instead.
 * The ship-mount standing flag is left alone: that one also reaches the arms onto a wheel, and a gunner's arms are free.
 *
 * <p>TAIL, like VS2's and {@code MixinHumanoidGunnerPose}: the base extract is what writes {@code isPassenger}.
 */
@Mixin(AvatarRenderer.class)
public abstract class MixinAvatarCannonGunnerPose {

    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;"
            + "Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
        at = @At("TAIL")
    )
    private void vs_eureka$standAtTheGun(final Avatar avatar, final AvatarRenderState state,
        final float partialTick, final CallbackInfo ci) {
        if (CannonSeat.isCannonSeat(avatar.getVehicle())) {
            state.isPassenger = false;
        }
    }
}
