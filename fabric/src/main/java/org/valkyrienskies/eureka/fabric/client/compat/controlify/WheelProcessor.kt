package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.controller.ControllerEntity
import dev.isxander.controlify.screenop.ScreenProcessor
import dev.isxander.controlify.virtualmouse.VirtualMouseBehaviour
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import org.valkyrienskies.eureka.fabric.client.RadialScreen

/**
 * (0.1.4) Controlify's handling of Armada's wheels (follow, guns, crew, routes and the ship's orders).
 *
 * A wheel is a plain Screen with nothing focusable on it, so Controlify's focus walk (the left stick and the D-pad
 * stepping between widgets) has nothing to walk and is switched off here: the wheel reads the sticks and the D-pad
 * itself to point (RadialScreen, through ControlifyPadBackend.wheel). The cursor is off for good (DISABLED), so the
 * left stick never turns into a pointer and Controlify's menu bindings stay live there. Controlify's own select (B on
 * a Switch pad, A on an Xbox pad) still reaches the wheel as Enter, which chooses what is lit, and its back button
 * closes it: both come from Controlify's own handleButtons, untouched.
 *
 * Registered at Controlify's init ([ArmadaMenus.install]). Built inside Screen's own constructor, before the wheel's
 * fields exist, so it never touches the screen.
 */
@Environment(EnvType.CLIENT)
class WheelProcessor(screen: RadialScreen) : ScreenProcessor<RadialScreen>(screen) {

    override fun virtualMouseBehaviour(): VirtualMouseBehaviour = VirtualMouseBehaviour.DISABLED

    override fun handleComponentNavigation(controller: ControllerEntity) = Unit
}
