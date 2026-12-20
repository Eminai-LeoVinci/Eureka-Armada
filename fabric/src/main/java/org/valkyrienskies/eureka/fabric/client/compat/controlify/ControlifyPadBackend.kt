package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.api.ControlifyApi
import dev.isxander.controlify.api.bind.ControlifyBindApi
import dev.isxander.controlify.api.bind.InputBinding
import dev.isxander.controlify.api.bind.InputBindingSupplier
import dev.isxander.controlify.controller.ControllerEntity
import dev.isxander.controlify.controller.input.ControllerStateView
import dev.isxander.controlify.controller.input.GamepadInputs
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import org.slf4j.LoggerFactory
import org.valkyrienskies.eureka.fabric.client.pad.AmmoMenuPad
import org.valkyrienskies.eureka.fabric.client.pad.GunPad
import org.valkyrienskies.eureka.fabric.client.pad.PadBackend
import org.valkyrienskies.eureka.fabric.client.pad.WheelPad

/**
 * (0.1.4) The pad read through Armada's Controlify bindings ([ArmadaPadBindings]) on the controller in use. Read at the
 * end of the client tick: Controlify polls the pad at its start, so a press holds for the whole tick. A binding whose
 * contexts are not live this tick reads as released, so the gun's buttons read nothing away from the gun.
 *
 * Never throws into Armada's tick: a failure is logged once and the pad then reads as absent.
 */
@Environment(EnvType.CLIENT)
object ControlifyPadBackend : PadBackend {

    private val LOGGER = LoggerFactory.getLogger("vs_eureka")

    private var failed = false

    private fun controller(): ControllerEntity? = ControlifyApi.get().currentController.orElse(null)

    override fun gun(): GunPad? = guarded {
        val c = controller() ?: return@guarded null
        val b = ArmadaPadBindings
        val right = pressed(b.SWING_RIGHT, c) || pressed(b.SWING_RIGHT_DPAD, c)
        val left = pressed(b.SWING_LEFT, c) || pressed(b.SWING_LEFT_DPAD, c)
        GunPad(
            fire = pressed(b.FIRE, c),
            swing = (if (right) 1 else 0) - (if (left) 1 else 0),
            layPress = (if (pressed(b.LAY_UP, c)) 1 else 0) - (if (pressed(b.LAY_DOWN, c)) 1 else 0),
            layHeld = (if (held(b.LAY_UP, c)) 1 else 0) - (if (held(b.LAY_DOWN, c)) 1 else 0),
            stick = amount(b.LAY_STICK_UP, c) - amount(b.LAY_STICK_DOWN, c),
            ammo = pressed(b.AMMO, c),
            restock = pressed(b.RESTOCK, c),
            chargeNext = pressed(b.CHARGE_NEXT, c)
        )
    }

    override fun ammoMenu(): AmmoMenuPad? = guarded {
        val c = controller() ?: return@guarded null
        val b = ArmadaPadBindings
        AmmoMenuPad(
            select = pressed(b.MENU_SELECT, c),
            close = pressed(b.AMMO, c),
            restock = pressed(b.RESTOCK, c),
            chargeNext = pressed(b.CHARGE_NEXT, c)
        )
    }

    override fun isController(): Boolean = guarded { ControlifyApi.get().currentInputMode().isController } ?: false

    /** (0.1.4) The ship's orders binding ([ArmadaPadBindings.SHIP_ORDERS]): its context is the crouch on a ship itself. */
    override fun shipOrders(): Boolean = guarded { controller()?.let { pressed(ArmadaPadBindings.SHIP_ORDERS, it) } } ?: false

    /**
     * (0.1.4) A wheel: the left stick through Controlify's menu navigation (gui_navi), the right stick through its
     * second one (gui_secondary_navi), both live in a plain screen and both rebindable; the D-pad and the stick clicks
     * as buttons, the way Controlify's own menu navigation reads the D-pad. Select and back are Controlify's own
     * (Enter into the wheel, and its close), so they are not read here.
     */
    override fun wheel(): WheelPad? = guarded {
        val c = controller() ?: return@guarded null
        val input = c.input().orElse(null) ?: return@guarded null
        val now = input.stateNow()
        val then = input.stateThen()
        val lx = amount(naviRight, c) - amount(naviLeft, c)
        val ly = amount(naviDown, c) - amount(naviUp, c)
        val rx = amount(secondRight, c) - amount(secondLeft, c)
        val ry = amount(secondDown, c) - amount(secondUp, c)
        val left = lx * lx + ly * ly >= rx * rx + ry * ry
        val dpad = when {
            edge(now, then, GamepadInputs.DPAD_UP_BUTTON) -> WheelPad.DPAD_UP
            edge(now, then, GamepadInputs.DPAD_RIGHT_BUTTON) -> WheelPad.DPAD_RIGHT
            edge(now, then, GamepadInputs.DPAD_DOWN_BUTTON) -> WheelPad.DPAD_DOWN
            edge(now, then, GamepadInputs.DPAD_LEFT_BUTTON) -> WheelPad.DPAD_LEFT
            else -> 0
        }
        WheelPad(
            x = if (left) lx else rx,
            y = if (left) ly else ry,
            dpad = dpad,
            centre = edge(now, then, GamepadInputs.LEFT_STICK_BUTTON) || edge(now, then, GamepadInputs.RIGHT_STICK_BUTTON),
            select = false,
            back = false
        )
    }

    /** (0.1.4) Controlify's own glyph for its select button, as the player has it bound (B on a Switch pad). */
    override fun selectGlyph(): Component? = guarded { guiPress.inputGlyph() }

    override fun backGlyph(): Component? = guarded { guiBack.inputGlyph() }

    private fun controlify(path: String): InputBindingSupplier =
        ControlifyBindApi.get().createSupplier(ResourceLocation.fromNamespaceAndPath("controlify", path))

    private val naviUp by lazy { controlify("gui_navi_up") }
    private val naviDown by lazy { controlify("gui_navi_down") }
    private val naviLeft by lazy { controlify("gui_navi_left") }
    private val naviRight by lazy { controlify("gui_navi_right") }
    private val secondUp by lazy { controlify("gui_secondary_navi_up") }
    private val secondDown by lazy { controlify("gui_secondary_navi_down") }
    private val secondLeft by lazy { controlify("gui_secondary_navi_left") }
    private val secondRight by lazy { controlify("gui_secondary_navi_right") }
    private val guiPress by lazy { controlify("gui_press") }
    private val guiBack by lazy { controlify("gui_back") }

    private fun edge(now: ControllerStateView, then: ControllerStateView, button: ResourceLocation): Boolean =
        now.isButtonDown(button) && !then.isButtonDown(button)

    private fun on(supplier: InputBindingSupplier, c: ControllerEntity): InputBinding? = supplier.onOrNull(c)

    private fun pressed(supplier: InputBindingSupplier, c: ControllerEntity): Boolean = on(supplier, c)?.justPressed() == true

    private fun held(supplier: InputBindingSupplier, c: ControllerEntity): Boolean = on(supplier, c)?.digitalNow() == true

    private fun amount(supplier: InputBindingSupplier, c: ControllerEntity): Float = on(supplier, c)?.analogueNow() ?: 0f

    private inline fun <T> guarded(read: () -> T?): T? {
        if (failed) return null
        return try {
            read()
        } catch (t: Throwable) {
            failed = true
            LOGGER.error("[vs_eureka] Controlify compat: reading the pad failed; Armada's pad controls are off", t)
            null
        }
    }
}
