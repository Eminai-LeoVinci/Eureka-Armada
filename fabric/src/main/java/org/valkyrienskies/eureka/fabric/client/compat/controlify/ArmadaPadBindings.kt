package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.api.bind.ControlifyBindApi
import dev.isxander.controlify.api.bind.InputBindingSupplier
import dev.isxander.controlify.bindings.BindContext
import dev.isxander.controlify.bindings.input.AxisInput
import dev.isxander.controlify.bindings.input.ButtonInput
import dev.isxander.controlify.bindings.input.Input
import dev.isxander.controlify.controller.input.GamepadInputs
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.fabric.client.CannonAmmoScreen
import org.valkyrienskies.eureka.fabric.client.CannonClient
import org.valkyrienskies.eureka.fabric.client.PathKeybinds

/**
 * (0.1.4) Armada's Controlify bindings and contexts, registered in Controlify's pre-init (its registry locks after).
 *
 * The gun's buttons, each in Controlify's binding screen under "Eureka Cannon (while manning a gun)" and rebindable
 * there, with code defaults that suit every pad type (Controlify's per-pad default files would win if one named them):
 *  - Fire: RT (ZR on a Switch pad). Swing left / right: LB / RB (L / R), and D-pad Left / Right as second bindings.
 *  - Lay up / down: D-pad Up / Down, a step a press and a repeat while held; the left stick lays by how far it is pushed.
 *  - Ammo menu: LT (ZL), which closes the menu again. Restock and Next charge: unbound, for the player to place.
 *  - In the ammo menu: RT (ZR) picks the highlighted cell ([MENU_SELECT]), beside Controlify's own select.
 *
 * Each is live only in [MANNING] (Ammo, Restock and Next charge in the ammo menu too, the menu's pick only there), so
 * they act nowhere else; Controlify's own in-game actions on the same buttons are silenced at the gun by GunSilence.
 * Read through ControlifyPadBackend.
 *
 * (0.1.4) And one for the deck, under "Eureka Ship Paths" with the keyboard's ship keys: Ship orders ([SHIP_ORDERS],
 * D-pad Right), live only crouching on foot on a ship ([CROUCH_ON_SHIP]), where GunSilence also quiets whatever else
 * sits on its button (Controlify's own radial menu, by default).
 */
@Environment(EnvType.CLIENT)
object ArmadaPadBindings {

    private fun rl(path: String): Identifier = Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, path)

    /** Manning a cannon (the server's word, by seat) with nothing on screen: the gun's buttons are live. */
    @JvmField
    val MANNING = BindContext(rl("manning_cannon")) { mc -> mc.screen == null && mc.player != null && CannonClient.manning(mc) }

    /** The gunner's ammo menu is up: the Ammo button closes it. */
    @JvmField
    val AMMO_MENU = BindContext(rl("cannon_ammo_menu")) { mc -> mc.screen is CannonAmmoScreen }

    /**
     * (0.1.4) Crouching on foot on a ship's deck with nothing on screen (PathKeybinds.padOrdersLive): the ship's orders
     * button is live. Controlify asks every tick, so a throw reads as false rather than reaching its tick.
     */
    @JvmField
    val CROUCH_ON_SHIP = BindContext(rl("crouch_on_ship")) { mc ->
        try {
            PathKeybinds.padOrdersLive(mc)
        } catch (t: Throwable) {
            false
        }
    }

    /** The same category the keyboard's cannon keys have in Controls (1.21.11 names it key.category.*, 1.21.1 key.categories.*). */
    private val CATEGORY: Component = Component.translatable("key.category.vs_eureka.cannon")

    /** (0.1.4) The keyboard's ship keys' category (Routes, Follow, Crew, the guns' order). */
    private val PATHS: Component = Component.translatable("key.category.vs_eureka.paths")

    lateinit var FIRE: InputBindingSupplier
    lateinit var SWING_LEFT: InputBindingSupplier
    lateinit var SWING_RIGHT: InputBindingSupplier
    lateinit var SWING_LEFT_DPAD: InputBindingSupplier
    lateinit var SWING_RIGHT_DPAD: InputBindingSupplier
    lateinit var LAY_UP: InputBindingSupplier
    lateinit var LAY_DOWN: InputBindingSupplier
    lateinit var LAY_STICK_UP: InputBindingSupplier
    lateinit var LAY_STICK_DOWN: InputBindingSupplier
    lateinit var AMMO: InputBindingSupplier
    lateinit var RESTOCK: InputBindingSupplier
    lateinit var CHARGE_NEXT: InputBindingSupplier

    /** (0.1.4) The ammo menu's pick (RT). Live only with the menu up, so not one of [GUN_IDS]. */
    lateinit var MENU_SELECT: InputBindingSupplier

    /** (0.1.4) The ship's orders wheel (D-pad Right), crouching on a ship. */
    lateinit var SHIP_ORDERS: InputBindingSupplier

    /** (0.1.4) The deck's bindings: while [CROUCH_ON_SHIP] is live, whatever buttons these are on are theirs (GunSilence). */
    @JvmField
    val ORDER_IDS: List<Identifier> = listOf(rl("ship_orders"))

    /** Every gun binding's id. While manning, whatever buttons these are on belong to the gun (GunSilence). */
    @JvmField
    val GUN_IDS: List<Identifier> = listOf(
        "cannon_fire", "cannon_swing_left", "cannon_swing_right", "cannon_swing_left_dpad", "cannon_swing_right_dpad",
        "cannon_lay_up", "cannon_lay_down", "cannon_lay_stick_up", "cannon_lay_stick_down", "cannon_ammo",
        "cannon_restock", "cannon_charge_next"
    ).map(::rl)

    /** Set once [register] has run to the end: only then may the pad be read through these. */
    @Volatile
    var registered = false
        private set

    /** Register the contexts and bindings; the number of bindings, for the log. */
    fun register(api: ControlifyBindApi): Int {
        api.registerBindContext(MANNING)
        api.registerBindContext(AMMO_MENU)
        api.registerBindContext(CROUCH_ON_SHIP)
        FIRE = bind(api, "cannon_fire", AxisInput(GamepadInputs.RIGHT_TRIGGER_AXIS), MANNING)
        SWING_LEFT = bind(api, "cannon_swing_left", ButtonInput(GamepadInputs.LEFT_SHOULDER_BUTTON), MANNING)
        SWING_RIGHT = bind(api, "cannon_swing_right", ButtonInput(GamepadInputs.RIGHT_SHOULDER_BUTTON), MANNING)
        SWING_LEFT_DPAD = bind(api, "cannon_swing_left_dpad", ButtonInput(GamepadInputs.DPAD_LEFT_BUTTON), MANNING)
        SWING_RIGHT_DPAD = bind(api, "cannon_swing_right_dpad", ButtonInput(GamepadInputs.DPAD_RIGHT_BUTTON), MANNING)
        LAY_UP = bind(api, "cannon_lay_up", ButtonInput(GamepadInputs.DPAD_UP_BUTTON), MANNING)
        LAY_DOWN = bind(api, "cannon_lay_down", ButtonInput(GamepadInputs.DPAD_DOWN_BUTTON), MANNING)
        LAY_STICK_UP = bind(api, "cannon_lay_stick_up", AxisInput(GamepadInputs.LEFT_STICK_AXIS_UP), MANNING)
        LAY_STICK_DOWN = bind(api, "cannon_lay_stick_down", AxisInput(GamepadInputs.LEFT_STICK_AXIS_DOWN), MANNING)
        AMMO = bind(api, "cannon_ammo", AxisInput(GamepadInputs.LEFT_TRIGGER_AXIS), MANNING, AMMO_MENU)
        RESTOCK = bind(api, "cannon_restock", null, MANNING, AMMO_MENU)
        CHARGE_NEXT = bind(api, "cannon_charge_next", null, MANNING, AMMO_MENU)
        MENU_SELECT = bind(api, "cannon_menu_select", AxisInput(GamepadInputs.RIGHT_TRIGGER_AXIS), AMMO_MENU)
        SHIP_ORDERS = bind(api, "ship_orders", ButtonInput(GamepadInputs.DPAD_RIGHT_BUTTON), CROUCH_ON_SHIP, category = PATHS)
        registered = true
        return GUN_IDS.size + 1 + ORDER_IDS.size // the gun's, the menu's pick, the deck's
    }

    /** One binding: names from the lang file (controlify.binding.vs_eureka.<path>, and .desc), [input] its default. */
    private fun bind(
        api: ControlifyBindApi, path: String, input: Input?, vararg contexts: BindContext, category: Component = CATEGORY
    ): InputBindingSupplier =
        api.registerBinding(
            ControlifyBindApi.RegistryCallback { builder ->
                builder.id(EurekaMod.MOD_ID, path)
                    .name(Component.translatable("controlify.binding.${EurekaMod.MOD_ID}.$path"))
                    .description(Component.translatable("controlify.binding.${EurekaMod.MOD_ID}.$path.desc"))
                    .category(category)
                    .allowedContexts(*contexts)
                if (input != null) builder.defaultInput(input)
                builder
            }
        )
}
