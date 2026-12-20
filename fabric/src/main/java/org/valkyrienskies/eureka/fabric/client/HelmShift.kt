package org.valkyrienskies.eureka.fabric.client

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.fabric.mixin.client.MixinLocalPlayerShiftAccess
import org.valkyrienskies.mod.common.config.VSKeyBindings
import org.valkyrienskies.mod.common.entity.ShipMountingEntity

/**
 * SHIFT at a helm dismounts when it is LET GO, not when it goes down, unless a wheel or one of its chords was used
 * while it was held (backlog N21, the user's design of 12-07).
 *
 * The helm dismounts any seated player whose SHIFT the server sees as down (ShipHelmBlockEntity's tick), so every
 * SHIFT chord -- the Follow, Guns and Crew wheels, the route keys -- used to dismount the pilot before its second key
 * landed, and could only be used standing on deck. Now, while a player sits at a helm, the SHIFT they hold is kept
 * from the server ([filter], called from KeyboardInput) and only letting go of it sends it on: one short pulse, held
 * until the helm has let them off.
 *
 * What keeps a pilot seated is narrow on purpose. A wheel opening, or a route or crew chord firing, while SHIFT is
 * held marks the hold as spent ([chord]), and letting go then keeps them in the seat. Any OTHER key pressed with
 * SHIFT -- W still held, a fat-fingered key -- changes nothing, so letting go of SHIFT always gets a player off a helm
 * unless they were using a wheel, and nobody is left stuck at one.
 *
 * Letting go is decided a tick late, so a wheel key pressed with the release (a rolled chord) still counts, and the
 * pulse is never read as a chord's SHIFT (PathKeybinds.sneakHeld). VS2's cruise key shares C with the crew wheel and
 * toggles cruise from a helm's seat, so a C that belongs to a wheel is kept from it ([guardCruise]). All three from
 * the 12-08 review.
 */
@Environment(EnvType.CLIENT)
object HelmShift {

    /** Longest the release pulse lasts, in client ticks; the helm lets the rider off on its next tick anyway. */
    private const val PULSE_TICKS = 20

    /** How long the chord mask outlasts a pulse the dismount cut short, in client ticks; see [pulsing]. */
    private const val PULSE_TAIL_TICKS = 2

    /** SHIFT was down the last time it was read at a helm. */
    private var held = false

    /** A wheel or chord was used during this hold, so letting go keeps the pilot seated. */
    private var chorded = false

    /** Ticks left to tell the server SHIFT is down, so the helm dismounts. */
    private var pulse = 0

    /** SHIFT was let go of at a helm last tick, and whether that stands the pilot up is decided this one. */
    private var letGo = false

    /** VS2's cruise key went down for a wheel, not for cruise: kept up from VS2 until it is let go of. */
    private var cruiseHeldBack = false

    /** A screen was up at the head of the last tick. */
    private var screenWasUp = false

    /** Ticks the chord mask has left after a pulse the dismount cut short. */
    private var pulseTail = 0

    /** A wheel opened, or a SHIFT chord fired: the current hold at a helm no longer dismounts when let go of. */
    @JvmStatic
    fun chord() {
        if (held || letGo) chorded = true
    }

    /**
     * Forget everything, on leaving a world (12-08 review). Only [filter] reset it, and only for a ticking player off
     * a helm: a world left with SHIFT held at one (Esc, then Disconnect, or a dropped connection) kept the hold, and a
     * player who rejoined seated was stood up a tick or two in without touching SHIFT.
     */
    @JvmStatic
    fun reset() {
        held = false
        chorded = false
        pulse = 0
        letGo = false
        cruiseHeldBack = false
        screenWasUp = false
        pulseTail = 0
    }

    /**
     * The SHIFT to report this tick, given the [physical] one. Off a helm it passes straight through. At a helm it is
     * held back while down, and turned into a dismount pulse a tick after it is let go of, unless [chord] marked the
     * hold. While a screen is up (a wheel, say) nothing is read at all: opening one releases every key, which is not
     * the player letting go of SHIFT.
     */
    @JvmStatic
    fun filter(physical: Boolean): Boolean {
        val client = Minecraft.getInstance()
        if (pulseTail > 0) pulseTail--
        val seat = client.player?.vehicle as? ShipMountingEntity
        // (0.1.4) A manned cannon stands up on SHIFT's release too, the way a helm does (CannonClient). On 1.20.1 the
        // gunner rides Armada's DeckSeat, not a VS2 seat, so the cannon is asked of whatever the player rides.
        if (!(seat != null && atHelm(seat)) && !CannonClient.manning(client)) {
            if (pulse > 0) {
                // A pulse cut short by the dismount still shows in the player's crouch, which is worked out from
                // last tick's SHIFT, so the chord mask outlasts it by a tick or two (12-08 review).
                pulseTail = PULSE_TAIL_TICKS
                // Off a seat, SHIFT reaches the server only as a change from what this client last sent from off
                // one, which was before they sat down. An attack or an entity click made during the pulse carried
                // its SHIFT to the server after the helm had cleared it, and with nothing changed here no release
                // followed: the server kept them crouched. So the client sends its SHIFT afresh, whichever way it
                // is (12-08 review).
                val player = client.player
                if (player != null && !player.isPassenger) {
                    (player as MixinLocalPlayerShiftAccess).vs_eureka_setWasShiftKeyDown(!physical)
                }
            }
            held = false
            chorded = false
            letGo = false
            pulse = 0
            return physical
        }
        if (pulse > 0) {
            pulse--
            return true
        }
        // Let go of last tick: decided now, after a wheel key pressed with the release has had its tick to mark the
        // hold. Ahead of the screen test, so the wheel that key opens does not leave the decision waiting on it.
        if (letGo) {
            letGo = false
            // Pressed again since: still held.
            if (physical && client.screen == null) {
                held = true
                return false
            }
            val dismount = !chorded
            chorded = false
            if (dismount) {
                pulse = PULSE_TICKS
                return true
            }
            return false
        }
        if (client.screen != null) return false
        if (physical) {
            held = true
            return false
        }
        if (held) {
            held = false
            letGo = true
        }
        return false
    }

    /**
     * Whether the SHIFT reported for this player is the dismount pulse rather than a key they hold, or was a moment
     * ago: off the seat, the crouch it left lingers for a tick or two (12-08 review).
     */
    @JvmStatic
    fun pulsing(): Boolean = pulse > 0 || pulseTail > 0

    /** Whether SHIFT was let go of at a helm last tick, so a key pressed with it is still a SHIFT chord. */
    @JvmStatic
    fun lettingGo(): Boolean = letGo

    /**
     * Run at the head of every client tick, before VS2's seat reads its keys. VS2 toggles cruise on each press of its
     * cruise key (C by default) at a helm, and C is the crew wheel's key too: SHIFT+C for the wheel toggled cruise
     * once SHIFT stopped standing the pilot up, and so did the C that closed the wheel, still down as it closed. At a
     * helm, a cruise-key press made with SHIFT held or being let go of, or still down as a screen closes, is kept from
     * VS2 until it is let go of (12-08 review). C alone still toggles cruise.
     */
    @JvmStatic
    fun guardCruise(client: Minecraft) {
        val cruise = runCatching { VSKeyBindings.shipCruise.get() }.getOrNull() ?: return
        if (client.screen != null) {
            screenWasUp = true
            return
        }
        val closed = screenWasUp
        screenWasUp = false
        val seat = client.player?.vehicle as? ShipMountingEntity
        if (seat == null || !atHelm(seat) || !down(client, cruise)) {
            cruiseHeldBack = false
            return
        }
        if (held || letGo || closed || client.options.keyShift.isDown) cruiseHeldBack = true
        if (cruiseHeldBack) cruise.setDown(false)
    }

    /**
     * A wheel that closed itself in the middle of a tick (a hold-to-pick, from RadialScreen.tick). [guardCruise] ran
     * at the tick's head with the wheel still up, and closing it set every key from the keyboard again, VS2's cruise
     * key among them, which the seat then read later in the same tick: a C held through the chord and the pick
     * toggled cruise. At a helm, a cruise key still down is held back at once (12-08 review).
     */
    @JvmStatic
    fun wheelClosedMidTick(client: Minecraft) {
        val cruise = runCatching { VSKeyBindings.shipCruise.get() }.getOrNull() ?: return
        val seat = client.player?.vehicle as? ShipMountingEntity ?: return
        if (!atHelm(seat) || !down(client, cruise)) return
        cruiseHeldBack = true
        cruise.setDown(false)
    }

    /** Whether [mapping] is down: its own state, or for a keyboard key the key itself, as one held back reads up. */
    private fun down(client: Minecraft, mapping: KeyMapping): Boolean {
        if (mapping.isDown) return true
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        if (key.type != InputConstants.Type.KEYSYM || key.value < 0) return false
        return InputConstants.isKeyDown(client.window.window, key.value)
    }

    /**
     * Whether [seat] is a helm's: a ship helm stands beside it, facing it, which is where
     * ShipHelmBlockEntity.spawnSeat puts a helm's seat (in front of the wheel, a little below or above the cell
     * depending on the floor). Asked of the world, because the seat's own isController is set on the server and
     * never synced: read here it was always false, so this filter never held SHIFT back (12-07 D05 review).
     */
    internal fun atHelm(seat: ShipMountingEntity): Boolean = helmAhead(seat) != null // (halt) HelmKeys asks it too

    /**
     * (halt) Ahead for the helm whose seat [seat] is, in the ship's frame -- the side its wheel stands on, which is the
     * seat's facing (ShipHelmBlockEntity.helmSeatDirection) -- or null if it is no helm's seat (see [atHelm]). The
     * client's HelmKeys reads her way along it for the halt line.
     */
    internal fun helmAhead(seat: ShipMountingEntity): Direction? {
        val level = seat.level()
        val cell = BlockPos.containing(seat.x, seat.y + 0.5, seat.z)
        for (dy in -1..1) {
            val at = cell.offset(0, dy, 0)
            for (side in Direction.Plane.HORIZONTAL) {
                val state = level.getBlockState(at.relative(side))
                if (state.block is ShipHelmBlock &&
                    state.getValue(HorizontalDirectionalBlock.FACING) == side.opposite
                ) return side
            }
        }
        return null
    }
}
