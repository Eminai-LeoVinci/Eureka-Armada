package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.CannonClient;

/**
 * (0.1.4) The scroll wheel lays a manned cannon's barrel instead of turning the hotbar. See CannonClient.onScroll,
 * which leaves the wheel to VS2's ship-camera zoom while that view is up, and to any open screen. (0.1.4) Not manning
 * one, SHIFT + scroll while looking at a gun lays it too (CannonClient.layTarget / onLayScroll).
 *
 * <p>1.21.11: the button handler is {@code onButton(long window, MouseButtonInfo info, int action)}, and the window's
 * GLFW handle is {@code Window.handle()}.
 */
@Mixin(MouseHandler.class)
public class MixinMouseHandlerCannon {

    @Shadow
    @Final
    private Minecraft minecraft;

    /** (0.1.4) A button pressed with no screen up is noted for a manned gun, so a quick click still works it. */
    @Inject(method = "onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V", at = @At("HEAD"))
    private void vs_eureka$noteGunPress(final long window, final MouseButtonInfo info, final int action,
        final CallbackInfo ci) {
        if (window == minecraft.getWindow().handle() && action == 1) CannonClient.INSTANCE.noteMousePress(info.button());
    }

    @Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$layCannon(final long window, final double xOffset, final double yOffset, final CallbackInfo ci) {
        if (window != minecraft.getWindow().handle()) return;
        final double notches = minecraft.options.discreteMouseScroll().get() ? Math.signum(yOffset) : yOffset;
        if (CannonClient.INSTANCE.wheelIsOurs()) {
            // The whole wheel is the gun's while manning, a sideways scroll included; only up and down lay the barrel.
            if (notches != 0.0) CannonClient.INSTANCE.onScroll(notches);
            ci.cancel();
            return;
        }
        // (0.1.4) Not manning: SHIFT + scroll while looking at a gun lays that one, and the hotbar stays put. The server
        // has the last word (reach, pirate guns, a gun another player mans).
        final BlockPos gun = CannonClient.INSTANCE.layTarget();
        if (gun == null) return;
        if (notches != 0.0) CannonClient.INSTANCE.onLayScroll(gun, notches);
        ci.cancel();
    }
}
