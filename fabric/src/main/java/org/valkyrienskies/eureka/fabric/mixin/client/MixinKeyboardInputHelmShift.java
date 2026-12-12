package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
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
    private void vs_eureka$helmShift(final CallbackInfo ci) {
        final ClientInput self = (ClientInput) (Object) this;
        final Input keys = self.keyPresses;
        final boolean shift = HelmShift.filter(keys.shift());
        if (shift != keys.shift()) {
            self.keyPresses = new Input(
                keys.forward(), keys.backward(), keys.left(), keys.right(), keys.jump(), shift, keys.sprint()
            );
        }
    }
}
