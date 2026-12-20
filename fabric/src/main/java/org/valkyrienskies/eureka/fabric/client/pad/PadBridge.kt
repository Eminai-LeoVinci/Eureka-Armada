package org.valkyrienskies.eureka.fabric.client.pad

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWGamepadState
import org.valkyrienskies.eureka.client.ShipGamepad

/**
 * (0.1.4) Armada's one door to the game controller.
 *
 * On 1.21.x, with Controlify installed, its entrypoint swaps in a backend that reads Armada's own Controlify bindings.
 * This 1.20.1 build has no Controlify support: Controlify 2.1.1, the last for 1.20.1, crashes the game at launch on
 * its own (its MerchantScreen mixin wants the four-argument mouseScrolled of 1.20.2), so it was dropped here in 0.1.4.
 * Only the raw backend below runs: it reads ShipGamepad (the D-pad, the bumpers and, for a wheel, the sticks and face
 * buttons GLFW reports), as before. [backend] and PadMenus.controlifyLoaded stay as unused seams, so the shared
 * screens keep matching 1.21.x.
 */
@Environment(EnvType.CLIENT)
object PadBridge {

    /** Who reads the pad: Controlify's bindings once its entrypoint has run, else Armada's raw GLFW read (ShipGamepad). */
    @JvmStatic
    @Volatile
    var backend: PadBackend = RawPadBackend
}

/** One way of reading the pad. Read at the end of a client tick, after Controlify's own tick has polled it. */
interface PadBackend {

    /** This tick's gun controls, for a player manning a cannon with nothing on screen; null when there is no pad. */
    fun gun(): GunPad?

    /**
     * This tick's ammo-menu buttons, with the ammo menu up; null when there is no pad. Moving the highlight and
     * Controlify's own select and back need nothing here: Controlify drives the menu's focus stops itself.
     */
    fun ammoMenu(): AmmoMenuPad? = null

    /** The player is playing on the pad right now (Controlify's input mode). The raw read cannot tell: false. */
    fun isController(): Boolean = false

    /**
     * (0.1.4) The ship's orders button went down this tick: crouch + D-pad Right, crouching on foot on a ship. False
     * when there is no pad. The raw read answers false: PathKeybinds reads VS2's D-pad for it itself.
     */
    fun shipOrders(): Boolean = false

    /** (0.1.4) This tick's pad for an open wheel (RadialScreen); null when there is no pad. */
    fun wheel(): WheelPad? = null

    /** (0.1.4) The glyphs of the select and back buttons, for a wheel's hint line; null when they have none. */
    fun selectGlyph(): Component? = null

    fun backGlyph(): Component? = null
}

/**
 * (0.1.4) One tick of the pad in an open wheel. [x] / [y] point with whichever stick is pushed further (screen
 * directions: y grows downward, each -1..1); the rest are this tick's down edges.
 */
class WheelPad(
    val x: Float,
    val y: Float,
    /** A D-pad direction went down: [DPAD_UP], [DPAD_RIGHT], [DPAD_DOWN], [DPAD_LEFT], or 0 for none. */
    val dpad: Int,
    /** A stick was clicked (L3 / R3): the wheel's middle button. */
    val centre: Boolean,
    /** Choose, for the raw read only: Controlify's own select reaches the wheel as Enter. */
    val select: Boolean,
    /** Close, for the raw read only: Controlify's own back closes the wheel itself. */
    val back: Boolean
) {
    companion object {
        const val DPAD_UP = 1
        const val DPAD_RIGHT = 2
        const val DPAD_DOWN = 3
        const val DPAD_LEFT = 4
    }
}

/**
 * (0.1.4) One tick of the gun's pad controls (CannonClient acts on it). Presses are this tick's down edges; [layHeld]
 * and [stick] are what is held now, for the repeat and the stick's rate.
 */
class GunPad(
    /** Fire went down (RT / ZR). */
    val fire: Boolean,
    /** A swing went down: -1 left (LB / L, D-pad Left), +1 right (RB / R, D-pad Right), 0 none. */
    val swing: Int,
    /** A lay step went down: +1 up (D-pad Up), -1 down (D-pad Down), 0 none. */
    val layPress: Int,
    /** Which lay direction is held now: +1, -1 or 0. */
    val layHeld: Int,
    /** The left stick's lay, -1 (pulled down) to +1 (pushed up), deadzone applied. */
    val stick: Float,
    /** The Ammo button went down (LT / ZL). */
    val ammo: Boolean,
    /** Restock went down (unbound by default). */
    val restock: Boolean,
    /** Next charge went down (unbound by default). */
    val chargeNext: Boolean
)

/** (0.1.4) One tick of the ammo menu's pad buttons (CannonAmmoScreen acts on them); each is this tick's down edge. */
class AmmoMenuPad(
    /** Pick the highlighted cell (RT / ZR), as Controlify's select does. */
    val select: Boolean,
    /** The Ammo button again (LT / ZL): close the menu. */
    val close: Boolean,
    /** Restock went down (unbound by default). */
    val restock: Boolean,
    /** Next charge went down (unbound by default). */
    val chargeNext: Boolean
)

/**
 * (0.1.4) No Controlify: Armada's raw GLFW read (ShipGamepad), for a pad GLFW can see. The bumpers and the D-pad swing and lay the gun
 * as they do through Controlify; the triggers and the sticks are not read, so Fire and the ammo menu stay on the keys.
 */
@Environment(EnvType.CLIENT)
object RawPadBackend : PadBackend {

    override fun gun(): GunPad {
        val right = ShipGamepad.bumperRightPressed() || ShipGamepad.dpadRightPressed()
        val left = ShipGamepad.bumperLeftPressed() || ShipGamepad.dpadLeftPressed()
        return GunPad(
            fire = false,
            swing = (if (right) 1 else 0) - (if (left) 1 else 0),
            layPress = (if (ShipGamepad.dpadUpPressed()) 1 else 0) - (if (ShipGamepad.dpadDownPressed()) 1 else 0),
            layHeld = (if (ShipGamepad.dpadUp()) 1 else 0) - (if (ShipGamepad.dpadDown()) 1 else 0),
            stick = 0f,
            ammo = false,
            restock = false,
            chargeNext = false
        )
    }

    /**
     * (0.1.4) A wheel without Controlify: ShipGamepad's D-pad edges, and the sticks, the face buttons and the stick clicks off
     * the first pad GLFW knows as a gamepad (south chooses, east closes). Nothing at all when GLFW sees no gamepad.
     */
    override fun wheel(): WheelPad {
        val dpad = when {
            ShipGamepad.dpadUpPressed() -> WheelPad.DPAD_UP
            ShipGamepad.dpadRightPressed() -> WheelPad.DPAD_RIGHT
            ShipGamepad.dpadDownPressed() -> WheelPad.DPAD_DOWN
            ShipGamepad.dpadLeftPressed() -> WheelPad.DPAD_LEFT
            else -> 0
        }
        return RawWheelButtons.read(dpad)
    }
}

/**
 * (0.1.4) The parts of a GLFW gamepad Armada's ShipGamepad does not read (both sticks, the south and east buttons, the
 * stick clicks), for a wheel without Controlify. Read only while a wheel is up, once a tick; main thread only.
 */
@Environment(EnvType.CLIENT)
private object RawWheelButtons {

    /** Kept for the session, as ShipGamepad keeps its own. */
    private val state: GLFWGamepadState = GLFWGamepadState.create()

    private var previous = 0

    private const val SOUTH = 1
    private const val EAST = 2
    private const val THUMB = 4

    fun read(dpad: Int): WheelPad {
        var held = 0
        var x = 0f
        var y = 0f
        val pad = (GLFW.GLFW_JOYSTICK_1..GLFW.GLFW_JOYSTICK_LAST).firstOrNull { GLFW.glfwJoystickIsGamepad(it) }
        if (pad != null && GLFW.glfwGetGamepadState(pad, state)) {
            fun down(button: Int) = state.buttons(button).toInt() == GLFW.GLFW_PRESS
            if (down(GLFW.GLFW_GAMEPAD_BUTTON_A)) held = held or SOUTH
            if (down(GLFW.GLFW_GAMEPAD_BUTTON_B)) held = held or EAST
            if (down(GLFW.GLFW_GAMEPAD_BUTTON_LEFT_THUMB) || down(GLFW.GLFW_GAMEPAD_BUTTON_RIGHT_THUMB)) held = held or THUMB
            val lx = state.axes(GLFW.GLFW_GAMEPAD_AXIS_LEFT_X)
            val ly = state.axes(GLFW.GLFW_GAMEPAD_AXIS_LEFT_Y)
            val rx = state.axes(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_X)
            val ry = state.axes(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_Y)
            // GLFW's sticks already run downward on y, as the screen does.
            if (lx * lx + ly * ly >= rx * rx + ry * ry) {
                x = lx
                y = ly
            } else {
                x = rx
                y = ry
            }
        }
        val edges = held and previous.inv()
        previous = held
        return WheelPad(x, y, dpad, edges and THUMB != 0, edges and SOUTH != 0, edges and EAST != 0)
    }
}
