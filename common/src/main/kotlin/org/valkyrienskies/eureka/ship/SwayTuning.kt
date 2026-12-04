package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewStations
import kotlin.math.roundToInt

/**
 * A ship's own sway handling, set from the helm's Sway Handling pop-up on the Boats & Ships tab.
 *
 * Four numbers, each a value or [UNSET], which means the server's default from the config -- the same scheme
 * as TurnTuning. The units are the ones the pop-up shows:
 *  - [gate], m/s: Space and V sway only while the ship makes less headway than this (swayGateSpeed). Above it
 *    they climb and dive again, so a hybrid has to get under way past it before she can take off. 0 means
 *    she never sways.
 *  - [topSpeed], m/s: the fastest she sways (swayMaxSpeed).
 *  - [turnCut], percent: how much of her turning a swaying ship gives up (swayTurnReduction).
 *  - [speedCut], percent: how much of her speed ahead and astern a swaying ship gives up (swaySpeedReduction).
 * Both speeds stop at the boat speed cap, the same cap the helm's Speed box has.
 */
data class SwayTuning(val gate: Double, val topSpeed: Double, val turnCut: Double, val speedCut: Double) {

    fun get(field: Int): Double = when (field) {
        GATE -> gate
        TOP -> topSpeed
        TURN_CUT -> turnCut
        else -> speedCut
    }

    fun isSet(field: Int): Boolean = get(field) >= 0.0

    val isDefault: Boolean get() = (0 until FIELDS).none { isSet(it) }

    /** This set with [field] changed: a negative value puts it back to the default, anything else is clamped. */
    fun with(field: Int, value: Double): SwayTuning {
        val v = if (value < 0.0) UNSET else clamp(field, value)
        return when (field) {
            GATE -> copy(gate = v)
            TOP -> copy(topSpeed = v)
            TURN_CUT -> copy(turnCut = v)
            SPEED_CUT -> copy(speedCut = v)
            else -> this
        }
    }

    fun toList(): List<Double> = listOf(gate, topSpeed, turnCut, speedCut)

    companion object {
        const val UNSET = -1.0

        const val GATE = 0
        const val TOP = 1
        const val TURN_CUT = 2
        const val SPEED_CUT = 3
        const val FIELDS = 4

        /** Sent as the field by the pop-up's Defaults button: all four back to the default. */
        const val RESET_ALL = 4

        @JvmField
        val DEFAULT = SwayTuning(UNSET, UNSET, UNSET, UNSET)

        /** The most either speed can be: the Boats & Ships speed cap, as the helm's Speed box has it. */
        fun speedCap(): Double =
            (EurekaConfig.BOAT.baseSpeed + EurekaConfig.BOAT.maxSpeedFromEngines).coerceAtLeast(0.0)

        // Speeds to the hundredth of a m/s and percentages to the whole one, which is what the pop-up shows, so a
        // typed value reads back exactly as it was typed.
        fun clamp(field: Int, value: Double): Double = when (field) {
            GATE, TOP -> (value.coerceIn(0.0, speedCap()) * 100.0).roundToInt() / 100.0
            else -> value.coerceIn(0.0, 100.0).roundToInt().toDouble()
        }

        /** Read back from a wheel's saved copy. Anything malformed is the default rather than an error. */
        fun fromList(values: List<Double>): SwayTuning {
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
 * The Sway Handling pop-up's server half. The pop-up sends through the helm menu's value payload
 * (ShipHelmScreenMenu.VALUE_SWAY), which has already turned away a spectator, a pirate wheel and an armada
 * child by the time a value lands here.
 */
object SwayTunings {

    /** Set [field] of the ship [helm] belongs to; the field [SwayTuning.RESET_ALL] puts all four back. */
    fun apply(level: ServerLevel, helm: ShipHelmBlockEntity, field: Int, value: Double): Boolean {
        if (value.isNaN() || field !in 0..SwayTuning.RESET_ALL) return false
        val ship = CrewStations.shipOf(level, helm) ?: return false
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return false

        control.swayTuning =
            if (field == SwayTuning.RESET_ALL) SwayTuning.DEFAULT else control.swayTuning.with(field, value)

        // Onto every wheel aboard now, for the same reason as the turn tuning (TurnTunings.apply).
        val tuning = control.swayTuning
        CrewStations.helmsAboard(level, ship)?.forEach { it.noteSwayTuning(tuning) }
        return true
    }
}
