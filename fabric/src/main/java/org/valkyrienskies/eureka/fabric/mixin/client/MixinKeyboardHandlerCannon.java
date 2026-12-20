package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.CannonClient;

/**
 * (0.1.4) Straight after every key event, a player manning a cannon has the vanilla keys silenced again
 * (CannonClient.silenceVanilla). The head-of-tick pass alone left a key held between events for a frame or two --
 * enough for the player list to flicker up while TAB was down. A press that reaches the game (not a screen) is also
 * noted for the gun, so a tap made and let go between two ticks still works it.
 *
 * <p>1.21.11: keyPress is {@code (long window, int action, KeyEvent event)}; the key code is the event's.
 */
@Mixin(KeyboardHandler.class)
public class MixinKeyboardHandlerCannon {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "keyPress(JILnet/minecraft/client/input/KeyEvent;)V", at = @At("TAIL"))
    private void vs_eureka$silenceAtGun(final long window, final int action, final KeyEvent event,
        final CallbackInfo ci) {
        // A press is noted as it happens, for a tap too quick for the next tick to see (CannonClient.pressed).
        if (action == 1) CannonClient.INSTANCE.noteKeyPress(event.key());
        CannonClient.INSTANCE.silenceVanilla(minecraft);
    }
}
