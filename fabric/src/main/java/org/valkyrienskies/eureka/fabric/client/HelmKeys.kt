package org.valkyrienskies.eureka.fabric.client

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.joml.Vector3d
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.fabric.PathNetworkingFabric
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.ship.HelmKeyInput
import org.valkyrienskies.mod.client.ShipGamepad
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import kotlin.math.abs

/**
 * (N03)(halt) The helm keys, under their own Controls category, Eureka Ship Helm: Sway left and Sway right (the arrow
 * keys by default), which slide her sideways while she is under her sway gate, and Halt (H), which brings her gradually
 * to a stop along her course while it is held, cruise or not, leaving turning, climbing, diving and take-off free.
 *
 * Read only while the player sits at a helm with no screen up, and sent to the server as one byte of bits
 * (PathNetworkingFabric.ACTION_HELM_KEYS, HelmKeyInput) when they change, and again every [RESEND_TICKS] while any is
 * held, inside the server's one-second lease. Leaving the world lets the lease run out, so she is never left halted
 * or swaying. Standing up sends a 0 on the next tick, and the server has her finish the halt and stay stopped
 * (EurekaShipControl.haltStands) rather than take up a cruise again with nobody aboard. A screen opened under a halt --
 * the chat, the helm's own -- keeps the halt while it is up; once it closes with H up, that is a letting go of H.
 *
 * ## H and SHIFT+H
 * SHIFT+H stays the route lines (PathKeybinds), and H alone at a helm halts. H arms the halt only as it goes down with
 * SHIFT up (the key itself, or being let go of at a helm, HelmShift.lettingGo) and F3 up (F3+H is vanilla's advanced
 * tooltips); then the halt holds while H is down, even if SHIFT goes down after. So SHIFT then H is always the route
 * lines, and H then SHIFT is a halt and then, on letting SHIFT go, an ordinary dismount. Both bindings sit on H, so the
 * Controls screen shows them red. On 1.21.1 and 1.20.1 vanilla gives a key to one binding only, so every key here is
 * read from the window through its binding ([held]), as PathKeybinds reads its own there.
 *
 * ## Q and E (Q/E sway)
 * Seated at a helm, the keys bound to Drop and Inventory (Q and E by default) sway her too, to port and to starboard,
 * exactly as Sway left and Sway right do: they set the same bits, so the gate, C's latch and its cancel are the same.
 * Their clicks are drained at the head of every client tick while the player sits at a helm ([drainHelmClicks]), so
 * there Q drops nothing and E opens no inventory: stand up for those. Off a helm, and in any other seat, both are
 * vanilla's. They are read through the player's bindings, as the other keys are ([held]), so a rebound Inventory key
 * is the one taken. With F3 held neither sways her (F3+Q is vanilla's debug help on 1.21.1 and 1.20.1). Inventory
 * also closes a container screen, the helm's own among them, and the press that closed one does not sway her
 * ([inventoryHeldBack]).
 *
 * ## Controllers
 * A controller's D-pad up and down still sway her under the gate, as Space and V did before N03, until the controller
 * pass (O1): HelmKeyInput.PAD_VERTICAL tells the server the vertical the pad sends is a sway. Halt has no pad button
 * yet; a controller mod can bind the KeyMapping.
 *
 * ## The halt line
 * While the halt is held, PathHud shows a small, faint "Halting", and "Halted" once the ship under the seat makes less
 * than EurekaShipControl.SPEED_STOP_HEADWAY along her course, ahead or astern ([wayOf]) -- not across the water, so a
 * sway, which the halt leaves free, never reads as way on -- and "Halting" again only over [HALTED_LEAVE_MPS], so a
 * light current cannot flip it. Switched in Messages (helmHalt). It is the client's own, so it shows at an armada
 * child's helm too, where H does nothing: the lead's halts the formation.
 */
@Environment(EnvType.CLIENT)
object HelmKeys {
    private val CATEGORY_ID: Identifier = Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "helm")

    /** 1.21.11: KeyMapping's 3rd arg is a Category keyed by Identifier, registered once (lang: key.category.*). */
    private val category: KeyMapping.Category by lazy { KeyMapping.Category.register(CATEGORY_ID) }

    private lateinit var swayLeft: KeyMapping
    private lateinit var swayRight: KeyMapping
    private lateinit var halt: KeyMapping

    /** While any key is held the bits go again this often, in client ticks: four times inside the server's lease. */
    private const val RESEND_TICKS = 5

    /** The bits last sent, and client ticks since. */
    private var sent = 0
    private var sinceSent = 0

    /** The halt is armed (see the class note), and whether H was down last tick, for its down edge. */
    private var halting = false
    private var haltKeyWas = false

    /**
     * (Q/E sway) A screen was up at the end of the last tick; and the Inventory key, down as a screen went (it is the
     * key that closes a container screen), kept from swaying her until it is let go of ([tick]).
     */
    private var screenWasUp = false
    private var inventoryHeldBack = false

    /** The halt line reads "Halted"; it goes back to "Halting" only over [HALTED_LEAVE_MPS]. */
    private var halted = false

    /** Her way along her course, m/s, over which a "Halted" line reads "Halting" again. */
    private const val HALTED_LEAVE_MPS = 0.5

    private val HALTING_TEXT: Component = Component.translatable("hud.vs_eureka.halting")
    private val HALTED_TEXT: Component = Component.translatable("hud.vs_eureka.halted")

    fun register() {
        swayLeft = bind("helm_sway_left", GLFW.GLFW_KEY_LEFT)
        swayRight = bind("helm_sway_right", GLFW.GLFW_KEY_RIGHT)
        halt = bind("helm_halt", GLFW.GLFW_KEY_H)
        // (Q/E sway) At the head of the tick, ahead of vanilla's handleKeybinds: END_CLIENT_TICK is too late for it.
        ClientTickEvents.START_CLIENT_TICK.register { client -> drainHelmClicks(client) }
        ClientTickEvents.END_CLIENT_TICK.register { client -> tick(client) }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> forget() }
    }

    private fun bind(name: String, key: Int): KeyMapping =
        KeyBindingHelper.registerKeyBinding(KeyMapping("key.vs_eureka.$name", key, category))

    private fun tick(client: Minecraft) {
        val player = client.player
        if (player == null) {
            forget()
            return
        }
        val seat = player.vehicle as? ShipMountingEntity
        // Ahead for the helm she sits at, in the ship's frame; null off a helm (HelmShift.helmAhead).
        val ahead = seat?.let { HelmShift.helmAhead(it) }
        // The keys count at a helm with no screen up. A halt armed as a screen opens holds while it is up, so typing
        // in the chat or the helm's own screen never lets her go; with H up once it closes, the halt ends then.
        val free = ahead != null && client.screen == null
        val haltKey = held(client, halt)
        // (Q/E sway) Inventory closes a container screen (the helm's own, a chest's) and is still down as it goes, so
        // an Inventory key down on the first tick after a screen was up is that close, not a sway: it does not sway
        // her until it is let go of, or a tap would slide her and trim a latched sway set toward starboard. Drop
        // closes nothing, so a Q held through a chat resumes as the arrows do. HelmShift.guardCruise holds C so.
        val inventoryKey = held(client, client.options.keyInventory)
        if (client.screen != null) {
            screenWasUp = true
        } else {
            if (screenWasUp && inventoryKey) inventoryHeldBack = true
            screenWasUp = false
        }
        if (!inventoryKey) inventoryHeldBack = false
        var bits = 0
        if (free) {
            // (Q/E sway) Inventory and Drop (E and Q by default) sway her as Sway right and Sway left do, through the
            // player's bindings; their clicks are drained at the tick's head ([drainHelmClicks]). Not with F3 held
            // (F3+Q is vanilla's debug help on 1.21.1 and 1.20.1).
            val noF3 = !keyDown(client, GLFW.GLFW_KEY_F3)
            val starboard = held(client, swayRight) || (noF3 && inventoryKey && !inventoryHeldBack)
            val port = held(client, swayLeft) || (noF3 && held(client, client.options.keyDrop))
            if (starboard) bits = bits or HelmKeyInput.SWAY_STARBOARD
            if (port) bits = bits or HelmKeyInput.SWAY_PORT
            if (haltKey && !haltKeyWas && !shiftHeld(client) && !keyDown(client, GLFW.GLFW_KEY_F3)) halting = true
            if (ShipGamepad.dpadUp() || ShipGamepad.dpadDown()) bits = bits or HelmKeyInput.PAD_VERTICAL
        }
        if (ahead == null || (free && !haltKey)) halting = false
        if (halting) bits = bits or HelmKeyInput.HALT
        haltKeyWas = haltKey

        sinceSent++
        if (bits != sent || (bits != 0 && sinceSent >= RESEND_TICKS)) {
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_HELM_KEYS, bits.toByte())
            sent = bits
            sinceSent = 0
        }

        if (halting && seat != null && ahead != null) {
            val way = wayOf(seat, ahead)
            halted = if (halted) way < HALTED_LEAVE_MPS else way < EurekaShipControl.SPEED_STOP_HEADWAY
            PathHud.halt(if (halted) HALTED_TEXT else HALTING_TEXT)
        } else {
            halted = false
        }
    }

    /**
     * Her way along her course, m/s, ahead or astern: the velocity of the ship under [seat], on the level, along the
     * helm's [ahead] turned into the world. A sway and a climb or dive, which the halt leaves free, are no way on.
     */
    private fun wayOf(seat: ShipMountingEntity, ahead: Direction): Double {
        // Through common: this module cannot reach VS2's top-level helpers from Kotlin on 1.21.x (speed build).
        val ship = HelmKeyInput.shipAt(seat.level(), seat.blockPosition()) ?: return 0.0
        val fwd = Vector3d(ahead.stepX.toDouble(), 0.0, ahead.stepZ.toDouble())
        ship.transform.shipToWorldRotation.transform(fwd)
        fwd.y = 0.0
        if (fwd.lengthSquared() < 1.0e-9) return 0.0
        fwd.normalize()
        return abs(ship.velocity.dot(fwd))
    }

    /**
     * Whether [mapping]'s key is down: the binding's own state, or for a keyboard key the key itself, read from the
     * window, because a key two bindings share reaches only one of them on 1.21.1 and 1.20.1.
     */
    private fun held(client: Minecraft, mapping: KeyMapping): Boolean {
        if (mapping.isDown) return true
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        if (key.type != InputConstants.Type.KEYSYM || key.value < 0) return false
        return keyDown(client, key.value)
    }

    private fun keyDown(client: Minecraft, key: Int): Boolean = InputConstants.isKeyDown(client.window, key)

    /**
     * (Q/E sway) At a helm, Drop and Inventory sway her ([tick]), so their clicks are drained here, at the head of
     * every client tick, before vanilla's handleKeybinds reads them: seated at a helm, Q drops nothing and E opens no
     * inventory (stand up for it). Off a helm, and in any other seat, both are vanilla's. Only the clicks go; the held
     * state is left for [tick] to read. On 1.21.11 every binding on a key takes the click, so another mod's binding on
     * Q or E still fires; on 1.21.1 and 1.20.1 a key has one binding, and vanilla's has no click to drain if another
     * mod's holds the key.
     */
    private fun drainHelmClicks(client: Minecraft) {
        val seat = client.player?.vehicle as? ShipMountingEntity ?: return
        if (!HelmShift.atHelm(seat)) return
        while (client.options.keyInventory.consumeClick()) Unit
        while (client.options.keyDrop.consumeClick()) Unit
    }

    /** SHIFT held, or let go of at a helm last tick (a rolled SHIFT+H is still the route lines). */
    private fun shiftHeld(client: Minecraft): Boolean = HelmShift.lettingGo() || held(client, client.options.keyShift)

    private fun forget() {
        sent = 0
        sinceSent = 0
        halting = false
        haltKeyWas = false
        halted = false
        screenWasUp = false // (Q/E sway)
        inventoryHeldBack = false
    }
}
