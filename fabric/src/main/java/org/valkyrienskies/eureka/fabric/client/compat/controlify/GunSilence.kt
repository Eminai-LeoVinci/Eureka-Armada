package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.Controlify
import dev.isxander.controlify.api.bind.ControlifyBindApi
import dev.isxander.controlify.api.bind.InputBinding
import dev.isxander.controlify.api.bind.InputBindingSupplier
import dev.isxander.controlify.api.event.ControlifyEvents
import dev.isxander.controlify.bindings.BindContext
import dev.isxander.controlify.controller.ControllerEntity
import dev.isxander.controlify.controller.input.InputComponent
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.resources.ResourceLocation
import org.slf4j.LoggerFactory

/**
 * (0.1.4) Which of Controlify's bindings go quiet while the player mans a cannon, for MixinInputBindingImplGunSilence.
 * It mirrors CannonClient.silenceVanilla, the keyboard's rule:
 *  - Armada's own bindings, Sneak (crouch still stands you up) and Pause: never touched.
 *  - Bindings that do not act in game (menus, the virtual mouse, the radial's pointer): never touched.
 *  - Controlify's in-game actions: silent -- attack, use, the hotbar, inventory, swap hands, drop, pick block, the
 *    radial, jump, sprint, walking, the player list -- but for the few a gunner keeps: the camera, chat, change view,
 *    screenshot, hide HUD, the debug screens and gyro. Those go quiet only if the player put one on a gun button (chat
 *    does by default: D-pad Up lays the barrel).
 *  - Armada's and VS2's keys as Controlify wraps them: silent, as on the keyboard.
 *  - Any other mod's binding: silent only on a gun button.
 * "Gun buttons" are whatever the player has Armada's gun bindings on, so rebinding either side is respected.
 *
 * (0.1.4) The same at the ship's orders: crouching on foot on a ship (ArmadaPadBindings.CROUCH_ON_SHIP), any of
 * Controlify's actions and any other mod's binding on the ship orders button go quiet, Controlify's radial menu on
 * D-pad Right above all, so crouch + D-pad Right opens Armada's orders wheel alone. Only that button: walking, the
 * camera, jump and the rest of the pad are untouched while crouched.
 *
 * Sticky until let go: a binding silenced at the gun stays silent after the player stands up until its button comes up,
 * so D-pad Down held while standing does not drop the held item. Walking is exempt, so the player walks off at once.
 * (0.1.4) "Comes up" means below [stickyRelease], not exactly 0: Controlify puts no deadzone on the triggers, and a worn
 * or third-party analog trigger can rest a hair above 0, which would keep attack and use silent for good.
 *
 * If the mixin never ran (a later Controlify moved its target) or failed, [install]'s fallback undoes what it can on
 * Controlify's controller tick, before vanilla handles keys: attack, use and chat presses are dropped, an inventory or
 * Controlify radial that opened is closed, the hotbar slot is put back. Drop, pick block and swap hands go straight to
 * the server and cannot be undone. It says so in the log, once.
 */
@Environment(EnvType.CLIENT)
object GunSilence {

    private val LOGGER = LoggerFactory.getLogger("vs_eureka")

    private enum class Kind { PASS, ZERO, MOVE, COLLIDE }

    /** Controlify's in-game actions a gunner keeps, unless one sits on a gun button. */
    private val KEEP = setOf(
        "open_chat", "change_perspective", "take_screenshot", "gyro_button", "toggle_hud_visibility",
        "look_up", "look_down", "look_left", "look_right"
    )

    /** Walking: silent at the gun, never sticky. */
    private val MOVE = setOf("walk_forward", "walk_backward", "strafe_left", "strafe_right")

    private const val CONTROLIFY = "controlify"
    private const val WRAPPED_KEYS = "fabric-key-binding-api-v1"
    private const val RADIAL_SCREEN = "dev.isxander.controlify.gui.screen.RadialMenuScreen"

    /** The mixin's hook has run: Controlify's actions are silenced at the source. */
    @Volatile
    private var applied = false

    /** It threw once: it stands aside for good and the fallback takes over, rather than crash Controlify's tick. */
    @Volatile
    private var broken = false

    /** The fallback itself threw once: it stands aside for good too. */
    private var fallbackOff = false

    private var warned = false
    private val kinds = HashMap<ResourceLocation, Kind>()

    /** This tick's live contexts (Controlify builds a new set each tick) and what they say about the gun. */
    private var tickContexts: Set<BindContext>? = null
    private var manningLive = false

    /** (0.1.4) And whether the ship's orders button is live (crouching on a ship). */
    private var ordersLive = false

    /** The inputs the gun's bindings are on, per controller, rebuilt each tick. */
    private val gunClaims = Claims(ArmadaPadBindings.GUN_IDS)

    /** (0.1.4) The inputs the deck's bindings are on (the ship orders button), likewise. */
    private val orderClaims = Claims(ArmadaPadBindings.ORDER_IDS)

    /** The hotbar slot at the end of the last tick, for the fallback to put back. */
    private var hotbarSlot = -1

    private val builtIns = HashMap<String, InputBindingSupplier>()

    /**
     * Whether [binding]'s pad state this tick must read as zero. [raw] is what its input reads; [held] is whether it was
     * silenced last tick with its button still down. Called for every binding of every controller, every tick.
     */
    @JvmStatic
    fun silence(binding: InputBinding, component: InputComponent?, raw: Float, held: Boolean): Boolean {
        if (broken) return false
        return try {
            if (!applied) {
                applied = true
                LOGGER.info("[vs_eureka] Controlify compat: gun silencing is live")
            }
            decide(binding, component, raw, held)
        } catch (t: Throwable) {
            broken = true
            LOGGER.error("[vs_eureka] Controlify compat: gun silencing failed and is off; undoing Controlify's actions at the gun instead", t)
            false
        }
    }

    private fun decide(binding: InputBinding, component: InputComponent?, raw: Float, held: Boolean): Boolean {
        val kind = kinds.getOrPut(binding.id()) { classify(binding) }
        if (kind == Kind.PASS) return false
        refresh()
        if (manningLive) {
            return when (kind) {
                Kind.ZERO, Kind.MOVE -> true
                else -> component != null && collides(binding, component, gunClaims)
            }
        }
        // (0.1.4) Crouched on a ship: only what shares the ship orders button.
        if (ordersLive && component != null && collides(binding, component, orderClaims)) return true
        return held && raw > stickyRelease(component) && kind != Kind.MOVE
    }

    /**
     * (0.1.4) Below this a sticky binding counts as let go: half the player's button activation threshold in
     * Controlify (0.5 unless changed), at most 0.1. Below it the binding cannot form a press until a real new one
     * crosses that threshold, so nothing fires on standing up. The sticks read exactly 0 at rest after their deadzone
     * and the D-pad reads 0 or 1, so only the analog triggers ever sit in between.
     */
    @JvmStatic
    fun stickyRelease(component: InputComponent?): Float = try {
        minOf(0.1f, (component?.settings()?.buttonActivationThreshold ?: 0.5f) * 0.5f)
    } catch (t: Throwable) {
        0.1f
    }

    private fun classify(binding: InputBinding): Kind {
        val id = binding.id()
        val ns = id.namespace
        val path = id.path
        if (ns == ArmadaPadBindings.MANNING.id().namespace) return Kind.PASS
        if (ns == CONTROLIFY && (path == "sneak" || path == "pause")) return Kind.PASS
        if (BindContext.IN_GAME !in binding.contexts()) return Kind.PASS
        if (ns == CONTROLIFY) {
            return when {
                path in MOVE -> Kind.MOVE
                path in KEEP || path.startsWith("toggle_debug_menu") -> Kind.COLLIDE
                else -> Kind.ZERO
            }
        }
        if (ns == WRAPPED_KEYS && (path.startsWith("key.vs_eureka.") || path.startsWith("key.valkyrienskies"))) return Kind.ZERO
        return Kind.COLLIDE
    }

    private fun refresh() {
        val set = Controlify.instance().thisTickBindContexts()
        if (set === tickContexts) return
        tickContexts = set
        manningLive = ArmadaPadBindings.MANNING in set
        ordersLive = ArmadaPadBindings.CROUCH_ON_SHIP in set
        gunClaims.forget()
        orderClaims.forget()
    }

    private fun collides(binding: InputBinding, component: InputComponent, claims: Claims): Boolean {
        val inputs = claims.on(component)
        if (inputs.isEmpty()) return false
        return binding.boundInput().relevantInputs.any { it in inputs }
    }

    /** The inputs a set of Armada's bindings ([ids]) are on, for one controller at a time, until [forget]. */
    private class Claims(private val ids: List<ResourceLocation>) {
        private var claimedFor: InputComponent? = null
        private var claimed: Set<ResourceLocation> = emptySet()

        fun forget() {
            claimedFor = null
        }

        fun on(component: InputComponent): Set<ResourceLocation> {
            if (claimedFor === component) return claimed
            val set = HashSet<ResourceLocation>()
            for (id in ids) {
                component.getBinding(id)?.let { set.addAll(it.boundInput().relevantInputs) }
            }
            claimedFor = component
            claimed = set
            return set
        }
    }

    /** The fallback, on Controlify's controller tick, and the hotbar snapshot it restores. Once, at Controlify's init. */
    fun install() {
        ControlifyEvents.ACTIVE_CONTROLLER_TICKED.register { update -> undo(update.controller()) }
        ClientTickEvents.END_CLIENT_TICK.register { client -> hotbarSlot = client.player?.inventory?.selected ?: -1 }
    }

    private fun undo(controller: ControllerEntity) {
        if ((applied && !broken) || fallbackOff) return
        try {
            refresh()
            if (!manningLive) {
                // (0.1.4) Crouched on a ship: the radial menu crouch + D-pad Right opened alongside the orders wheel.
                val mc = Minecraft.getInstance()
                if (ordersLive && mc.screen?.javaClass?.name == RADIAL_SCREEN) mc.setScreen(null)
                return
            }
            if (!warned) {
                warned = true
                LOGGER.warn(
                    "[vs_eureka] Controlify compat: gun silencing is not active (the mixin into InputBindingImpl did not " +
                        "run); undoing Controlify's actions at the gun instead. Drop, pick block and swap hands cannot be undone."
                )
            }
            val mc = Minecraft.getInstance()
            val options = mc.options
            // Only what the pad pressed: a right-click with flint and steel still fires the gun (CannonClient).
            if (builtIn("attack", controller)?.digitalNow() == true) drain(options.keyAttack)
            if (builtIn("use", controller)?.digitalNow() == true) drain(options.keyUse)
            // Chat stays the gunner's on the keyboard; only the pad's chat button, when it is on a gun button, is dropped.
            val chat = builtIn("open_chat", controller)
            val component = controller.input().orElse(null)
            if (chat != null && component != null && chat.digitalNow() && collides(chat, component, gunClaims)) {
                drain(options.keyChat)
            }
            val screen = mc.screen
            if (screen is InventoryScreen || screen is CreativeModeInventoryScreen || screen?.javaClass?.name == RADIAL_SCREEN) {
                mc.setScreen(null)
            }
            val inventory = mc.player?.inventory
            if (inventory != null && hotbarSlot in 0..8 && inventory.selected != hotbarSlot) inventory.selected = hotbarSlot
        } catch (t: Throwable) {
            fallbackOff = true
            LOGGER.error("[vs_eureka] Controlify compat: the gun silencing fallback failed and is off", t)
        }
    }

    /** Controlify's own binding [path] on [controller], for the fallback. */
    private fun builtIn(path: String, controller: ControllerEntity): InputBinding? =
        builtIns.getOrPut(path) { ControlifyBindApi.get().createSupplier(ResourceLocation.fromNamespaceAndPath(CONTROLIFY, path)) }
            .onOrNull(controller)

    private fun drain(mapping: KeyMapping) {
        while (mapping.consumeClick()) Unit
        mapping.setDown(false)
    }
}
