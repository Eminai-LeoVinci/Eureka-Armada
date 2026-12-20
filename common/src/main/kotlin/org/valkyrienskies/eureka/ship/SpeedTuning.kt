package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewStations
import kotlin.math.roundToInt

/**
 * (speed) A ship's own speed handling, set from the helm's Speed Handling pop-up: the ▼ on the Speed row, on every tab.
 *
 * Six times, in seconds, each a value or [UNSET], which means her default -- the same scheme as TurnTuning and
 * SwayTuning. Her defaults are worked out from the old throttle law for her weight, engines and category
 * (EurekaShipControl.resolveSpeedLaw), and a Ramp, Brake or Release cut-off left at its default runs on that old law
 * itself, so a ship nobody has tuned runs up, taps and brakes as she did, and coasts as she did unless that took
 * longer than the config's throttleCoastMaxSeconds. A time of her own is timed in m/s against her top speed:
 *  - [hold]: how long W or S is held before she speeds up past a crawl (her base speed). A shorter tap only nudges her.
 *  - [ramp]: how long a held W or S then takes to bring her from a stop to her top speed.
 *  - [cutoff]: the release cut-off, how long she takes to coast to a stop from her top speed once W and S are let go
 *    with no cruise holding her speed. Slower speeds stop sooner.
 *  - [brake]: how long S takes to stop her from her top speed while she is going ahead (W while she is going astern).
 *  - [astern]: once S has braked her to a stop and is still held, how long she waits before going astern.
 *  - [halt]: how long H, held at the helm, takes to stop her from her top speed, cruise or not.
 */
data class SpeedTuning(
    val hold: Double,
    val ramp: Double,
    val cutoff: Double,
    val brake: Double,
    val astern: Double,
    val halt: Double
) {

    fun get(field: Int): Double = when (field) {
        HOLD -> hold
        RAMP -> ramp
        CUTOFF -> cutoff
        BRAKE -> brake
        ASTERN -> astern
        else -> halt
    }

    fun isSet(field: Int): Boolean = get(field) >= 0.0

    val isDefault: Boolean get() = (0 until FIELDS).none { isSet(it) }

    /** This set with [field] changed: a negative value puts it back to the default, anything else is clamped. */
    fun with(field: Int, value: Double): SpeedTuning {
        val v = if (value < 0.0) UNSET else clamp(field, value)
        return when (field) {
            HOLD -> copy(hold = v)
            RAMP -> copy(ramp = v)
            CUTOFF -> copy(cutoff = v)
            BRAKE -> copy(brake = v)
            ASTERN -> copy(astern = v)
            HALT -> copy(halt = v)
            else -> this
        }
    }

    fun toList(): List<Double> = listOf(hold, ramp, cutoff, brake, astern, halt)

    companion object {
        const val UNSET = -1.0

        const val HOLD = 0
        const val RAMP = 1
        const val CUTOFF = 2
        const val BRAKE = 3
        const val ASTERN = 4
        const val HALT = 5
        const val FIELDS = 6

        /** Sent as the field by the pop-up's Defaults button: all six back to the default. */
        const val RESET_ALL = 6

        @JvmField
        val DEFAULT = SpeedTuning(UNSET, UNSET, UNSET, UNSET, UNSET, UNSET)

        /** The most each can be, in seconds. 300 s is 30,000 hundredths, inside the helm's 16-bit data slot. */
        fun maxSeconds(field: Int): Double = when (field) {
            HOLD -> 5.0
            RAMP, BRAKE -> 60.0
            ASTERN -> 10.0
            else -> 300.0
        }

        // To the hundredth of a second, which is what the pop-up shows, so a typed value reads back as it was typed.
        fun clamp(field: Int, value: Double): Double =
            (value.coerceIn(0.0, maxSeconds(field)) * 100.0).roundToInt() / 100.0

        /** Read back from a wheel's saved copy. Anything malformed is the default rather than an error. */
        fun fromList(values: List<Double>): SpeedTuning {
            if (values.size != FIELDS) return DEFAULT
            var t = DEFAULT
            for (field in 0 until FIELDS) {
                val v = values[field]
                if (!v.isNaN()) t = t.with(field, v)
            }
            return t
        }
    }
}

/**
 * (speed) The six Speed Handling times a ship runs on, in seconds -- her own, else her defaults
 * (EurekaShipControl.resolveSpeedLaw) -- with the speeds they are timed against. Immutable: worked out whole on the
 * game thread every server tick and read whole by the physics (getPlayerForwardVel) and the helm (its pop-up's slots).
 */
class SpeedLaw(
    val hold: Double,
    val ramp: Double,
    val cutoff: Double,
    val brake: Double,
    val astern: Double,
    val halt: Double,
    /** Her steady top speed, m/s, the helm's Top Speed: every rate in the law is a share of it a second. */
    val top: Double,
    /** The most a press shorter than [hold] can reach, m/s: her engine-less base speed, never above [top]. */
    val creep: Double,
    /**
     * The old throttle law's time constant for a held W or S, seconds, while her Ramp time is her default: the
     * throttle then opens as it always did (EurekaShipControl.pressSpeed). 0 when the Ramp time is her own.
     */
    val rampTau: Double,
    /** The same for W or S held against her way, while her Brake time is her default; 0 when it is her own. */
    val brakeTau: Double,
    /**
     * The old let-go's time constant, her mass's, seconds, while her Release cut-off is her default and within
     * throttleCoastMaxSeconds: the throttle then closes as it always did (EurekaShipControl.releaseSpeed). 0 when the
     * cut-off is her own or the cap's, which are timed in m/s.
     */
    val coastTau: Double,
    /** The throttle that makes 5% of her top speed: the old let-go's tail, which lands it on 0 at her cut-off. */
    val coastTail: Double,
    /** A Ramp, Release cut-off or Brake of her own: the closed loops (Follow, a typed speed) then keep to her law. */
    val limited: Boolean
) {

    /** The time for a SpeedTuning field, in seconds. */
    fun get(field: Int): Double = when (field) {
        SpeedTuning.HOLD -> hold
        SpeedTuning.RAMP -> ramp
        SpeedTuning.CUTOFF -> cutoff
        SpeedTuning.BRAKE -> brake
        SpeedTuning.ASTERN -> astern
        else -> halt
    }
}

/**
 * (speed) The Speed Handling pop-up's server half. The pop-up sends through the helm menu's value payload
 * (ShipHelmScreenMenu.VALUE_SPEED), which has already turned away a spectator, a pirate wheel and an armada child by
 * the time a value lands here, as for the Sway Handling pop-up (SwayTunings).
 */
object SpeedTunings {

    /** Set [field] of the ship [helm] belongs to; the field [SpeedTuning.RESET_ALL] puts all six back. */
    fun apply(level: ServerLevel, helm: ShipHelmBlockEntity, field: Int, value: Double): Boolean {
        if (value.isNaN() || field !in 0..SpeedTuning.RESET_ALL) return false
        val ship = CrewStations.shipOf(level, helm) ?: return false
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return false

        control.speedTuning =
            if (field == SpeedTuning.RESET_ALL) SpeedTuning.DEFAULT else control.speedTuning.with(field, value)
        // (0.1.4) A value typed on Default or Dynamic is asking for her own handling: she goes to Manual.
        if (field != SpeedTuning.RESET_ALL) HandlingModes.typed(level, ship, control)
        // Her law at once, so the pop-up reads the value back without waiting for her next server tick.
        control.refreshSpeedLaw()

        // Onto every wheel aboard now, for the same reason as the turn and sway tuning (TurnTunings.apply).
        val tuning = control.speedTuning
        CrewStations.helmsAboard(level, ship)?.forEach { it.noteSpeedTuning(tuning) }
        return true
    }
}
