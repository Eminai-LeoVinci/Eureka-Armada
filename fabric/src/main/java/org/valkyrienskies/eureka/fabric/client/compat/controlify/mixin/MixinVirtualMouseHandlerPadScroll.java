package org.valkyrienskies.eureka.fabric.client.compat.controlify.mixin;

import dev.isxander.controlify.virtualmouse.VirtualMouseHandler;
import net.minecraft.client.gui.navigation.ScreenDirection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.compat.controlify.ArmadaMenus;

/**
 * (0.1.4) Under Controlify's cursor the D-pad snaps the cursor from button to button. In an Armada screen with a list in
 * view (the crew book's roster, crews and Operations body, an open dropdown, the helm's open crew list) up and down
 * scroll that list instead, a row a press, repeating while held on Controlify's own beat; left and right still snap.
 * The screen decides (PadMenu.padScroll through ArmadaMenus): with nothing to scroll the snap goes ahead as before.
 *
 * Controlify 3.0.1+lts (the 1.21.1 and 1.21.11 builds alike): VirtualMouseHandler.snapInDirection(ScreenDirection)
 * is called only from the four D-pad snap branches of handleControllerInput, each followed by the hold-repeat's
 * onNavigate (javap). Its one argument is a Minecraft type, intermediary-named in Controlify's jar, so the method is
 * picked by name alone (there is one) and the handler's argument is remapped with Armada's own classes. remap = false.
 * Its own config, applied only with Controlify loaded (ControlifyMixinPlugin), require 0: if a later Controlify moves
 * this, the D-pad just snaps.
 */
@Mixin(value = VirtualMouseHandler.class, remap = false)
public abstract class MixinVirtualMouseHandlerPadScroll {

    @Inject(method = "snapInDirection", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$padScroll(ScreenDirection direction, CallbackInfo ci) {
        if (direction != ScreenDirection.UP && direction != ScreenDirection.DOWN) return;
        if (ArmadaMenus.dpadScroll(direction == ScreenDirection.UP)) ci.cancel();
    }
}
