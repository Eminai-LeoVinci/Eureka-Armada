package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.player.Input;
import net.minecraft.client.player.KeyboardInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.HelmShift;

/**
 * Hands the SHIFT this tick read to {@link HelmShift}, which keeps a seated pilot's SHIFT from the server until it is
 * let go of, and not even then if a wheel was used meanwhile. Everything else the keyboard read passes through.
 */
@Mixin(KeyboardInput.class)
public abstract class MixinKeyboardInputHelmShift {

    @Inject(method = "tick", at = @At("TAIL"))
    private void vs_eureka$helmShift(final boolean slowDown, final float slowDownFactor, final CallbackInfo ci) {
        final Input self = (Input) (Object) this;
        self.shiftKeyDown = HelmShift.filter(self.shiftKeyDown);
    }
}
