package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewStations
import kotlin.math.roundToInt

/**
 * (N36) A ship's own vertical handling. She keeps two sets of it, so her flying and her diving never share numbers:
 *  - the Climb set ([CLIMB]), from the Climb Handling pop-up (the ▼ on the Airships tab's Climb row), which she runs on
 *    whenever her balloons fly her (a balloon aboard, her flight on), whatever her category, so a take-off from the
 *    water climbs on it too;
 *  - the Dive set ([DIVE]), from the Dive Handling pop-up (the ▼ on the Submarine tab's Dive row), which she runs on
 *    whenever the depth hold is on, the first part of a dive from the surface included.
 *
 * Five values, each a value or [UNSET], which means her default -- the same scheme as SpeedTuning. The Climb set's
 * defaults are the airship's (EurekaConfig.AIRSHIP; a hybrid still on the water climbs on her boat numbers until she
 * is clear of it, as she always has: EurekaShipControl.climbPreset) and the Dive set's the submarine's
 * (EurekaConfig.SUBMARINE), so a ship nobody has tuned climbs and dives on the old law (EurekaShipControl.climbShown
 * and diveShown say what she runs on):
 *  - [topUp], m/s: the most Space asks of her, her top climb or top rise. By default the airship's climb rate plus her
 *    balloons' bonus, within her climb cap, and the submarine's 3. Her own is a ceiling: her balloons' lift and her
 *    climb cap still hold her under it, and under water her balloons add nothing.
 *  - [topDown], m/s: the most V asks of her, her top descent or top dive: the airship's 7.5 and the submarine's 6.
 *  - [rampUp], seconds: how long a climb takes to build from still to her top. At once by default.
 *  - [rampDown], seconds: the same for a descent. By default the Climb set eases V's descent in as it always has
 *    (4 m/s each second: 1.88 s to the airship's 7.5), and the Dive set dives at once.
 *  - [stop], seconds: how long she takes to come back to still from her top once Space and V are let go, or to ease
 *    down to a smaller rate. At once by default. Under the depth hold she is driven until it ends, and then holds the
 *    depth it ends at.
 * A time of her own is timed in m/s against her top, so a slower climb or descent builds and stops sooner. A route or a
 * followed ship flies her within her tops but not on her ramps or stop: they steer her height themselves, and a lag
 * put inside that loop would only make her overshoot (EurekaShipControl.easeClimb, easeDive).
 */
data class VerticalTuning(
    val topUp: Double,
    val topDown: Double,
    val rampUp: Double,
    val rampDown: Double,
    val stop: Double
) {

    fun get(field: Int): Double = when (field) {
        TOP_UP -> topUp
        TOP_DOWN -> topDown
        RAMP_UP -> rampUp
        RAMP_DOWN -> rampDown
        else -> stop
    }

    fun isSet(field: Int): Boolean = get(field) >= 0.0

    val isDefault: Boolean get() = (0 until FIELDS).none { isSet(it) }

    /** This set with [field] changed: a negative value puts it back to the default, anything else is clamped. */
    fun with(field: Int, value: Double): VerticalTuning {
        val v = if (value < 0.0) UNSET else clamp(field, value)
        return when (field) {
            TOP_UP -> copy(topUp = v)
            TOP_DOWN -> copy(topDown = v)
            RAMP_UP -> copy(rampUp = v)
            RAMP_DOWN -> copy(rampDown = v)
            STOP -> copy(stop = v)
            else -> this
        }
    }

    fun toList(): List<Double> = listOf(topUp, topDown, rampUp, rampDown, stop)

    companion object {
        const val UNSET = -1.0

        const val TOP_UP = 0
        const val TOP_DOWN = 1
        const val RAMP_UP = 2
        const val RAMP_DOWN = 3
        const val STOP = 4
        const val FIELDS = 5

        /** Sent as the field by the pop-up's Defaults button: all five back to the default. */
        const val RESET_ALL = 5

        /** The two sets a ship keeps: the Climb set, while her balloons fly her, and the Dive set, under the hold. */
        const val CLIMB = 0
        const val DIVE = 1

        /** The most a time can be, in seconds: 2,000 hundredths, well inside the helm's 16-bit data slot. */
        const val TIME_MAX = 20.0

        @JvmField
        val DEFAULT = VerticalTuning(UNSET, UNSET, UNSET, UNSET, UNSET)

        /**
         * The most each can be: a top 10 m/s, the ceilings no climb and no descent passes (EurekaShipControl's
         * CLIMB_CEILING and DESCENT_CEILING); a time [TIME_MAX].
         */
        fun maxValue(field: Int): Double = when (field) {
            TOP_UP -> EurekaShipControl.CLIMB_CEILING
            TOP_DOWN -> EurekaShipControl.DESCENT_CEILING
            else -> TIME_MAX
        }

        // To the hundredth, which is what the pop-up shows, so a typed value reads back as it was typed.
        fun clamp(field: Int, value: Double): Double =
            (value.coerceIn(0.0, maxValue(field)) * 100.0).roundToInt() / 100.0

        /** Read back from a wheel's saved copy. Anything malformed is the default rather than an error. */
        fun fromList(values: List<Double>): VerticalTuning {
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
 * (N36) The Climb Handling and Dive Handling pop-ups' server half. They send through the helm menu's value payload
 * (ShipHelmScreenMenu), which has already turned away a spectator, a pirate wheel and an armada child by the time a
 * value lands here, as for the Speed Handling pop-up (SpeedTunings).
 */
object VerticalTunings {

    /**
     * Set [field] of [set] ([VerticalTuning.CLIMB] or [VerticalTuning.DIVE]) on the ship [helm] belongs to: a negative
     * value puts that field back to her default, and the field [VerticalTuning.RESET_ALL] puts all five back.
     */
    fun apply(level: ServerLevel, helm: ShipHelmBlockEntity, set: Int, field: Int, value: Double): Boolean {
        if (value.isNaN() || field !in 0..VerticalTuning.RESET_ALL) return false
        if (set != VerticalTuning.CLIMB && set != VerticalTuning.DIVE) return false
        val ship = CrewStations.shipOf(level, helm) ?: return false
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return false

        val climb = set == VerticalTuning.CLIMB
        val old = if (climb) control.climbTuning else control.diveTuning
        val tuning = if (field == VerticalTuning.RESET_ALL) VerticalTuning.DEFAULT else old.with(field, value)
        // (0.1.4) A value typed on Default or Dynamic is asking for her own handling: she goes to Manual.
        if (field != VerticalTuning.RESET_ALL) HandlingModes.typed(level, ship, control)
        // Onto every wheel aboard now, for the same reason as the turn, sway and speed tuning (TurnTunings.apply).
        if (climb) {
            control.climbTuning = tuning
            CrewStations.helmsAboard(level, ship)?.forEach { it.noteClimbTuning(tuning) }
        } else {
            control.diveTuning = tuning
            CrewStations.helmsAboard(level, ship)?.forEach { it.noteDiveTuning(tuning) }
        }
        return true
    }
}
