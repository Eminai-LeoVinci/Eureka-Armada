package org.valkyrienskies.eureka.ship

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewStations
import org.valkyrienskies.eureka.crew.HelmNames
import org.valkyrienskies.eureka.pirate.PirateHelm

/**
 * A ship's own turn handling, set from the helm's Turn pop-up.
 *
 * Four numbers, each a value or [UNSET]. Unset means the ship's category default from the config, so a ship
 * nobody has tuned handles exactly as the config says and still follows a config change. The units are the
 * ones the pop-up shows:
 *  - [topSpeed], degrees a second: the fastest a held turn gets. Its default is the old fixed ceiling,
 *    24 / r rad/s, which was never a config value (r is the hull's turn radius, EurekaShipControl.turnRadius).
 *  - [holdTime], seconds: how long a turn key is held before the turn starts to speed up (turnHoldTime).
 *  - [rampTime], seconds: how long the turn then takes to climb from the base rate to the top speed, 0 = at
 *    once. Its default is the time the config's turnAcceleration takes to make that climb.
 *  - [cutoff], seconds: how long a turn takes to stop once the key is let go (turnReleaseCutoff).
 */
data class TurnTuning(val topSpeed: Double, val holdTime: Double, val rampTime: Double, val cutoff: Double) {

    fun get(field: Int): Double = when (field) {
        TOP -> topSpeed
        HOLD -> holdTime
        RAMP -> rampTime
        else -> cutoff
    }

    fun isSet(field: Int): Boolean = get(field) >= 0.0

    val isDefault: Boolean get() = (0 until FIELDS).none { isSet(it) }

    /** This set with [field] changed: a negative value puts it back to the default, anything else is clamped. */
    fun with(field: Int, value: Double): TurnTuning {
        val v = if (value < 0.0) UNSET else clamp(field, value)
        return when (field) {
            TOP -> copy(topSpeed = v)
            HOLD -> copy(holdTime = v)
            RAMP -> copy(rampTime = v)
            CUTOFF -> copy(cutoff = v)
            else -> this
        }
    }

    fun toList(): List<Double> = listOf(topSpeed, holdTime, rampTime, cutoff)

    companion object {
        const val UNSET = -1.0

        const val TOP = 0
        const val HOLD = 1
        const val RAMP = 2
        const val CUTOFF = 3
        const val FIELDS = 4

        /** Sent as the field by the pop-up's Defaults button: all four back to the default. */
        const val RESET_ALL = 4

        /** The helm menu's synced value for a ramp that never ends (a category with no turnAcceleration). */
        const val SLOT_NEVER = 32767

        @JvmField
        val DEFAULT = TurnTuning(UNSET, UNSET, UNSET, UNSET)

        // A typed top speed must leave the ship able to turn, and nothing gets near the ceiling except the
        // size-scaled default of a hull a block or two across. The times stop at twenty seconds, which is
        // already a turn that never really speeds up or stops.
        const val TOP_MIN = 1.0
        const val TOP_MAX = 1000.0
        const val TIME_MAX = 20.0

        fun clamp(field: Int, value: Double): Double =
            if (field == TOP) value.coerceIn(TOP_MIN, TOP_MAX) else value.coerceIn(0.0, TIME_MAX)

        /** Read back from a wheel's saved copy. Anything malformed is the default rather than an error. */
        fun fromList(values: List<Double>): TurnTuning {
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

/** The Turn pop-up's server half, and the seam its client half sends through. */
object TurnTunings {

    /**
     * Client: set one value on the ship the wheel at the given position belongs to. A negative value puts that
     * field back to the default; the field [TurnTuning.RESET_ALL] puts all four back.
     *
     * The helm menu lives in :common and cannot reach the networking package, so it sends through this, which
     * the Fabric client installs -- the same seam the Rename button uses (HelmNames.clientShipSender).
     */
    @Volatile
    @JvmField
    var clientSender: (BlockPos, Int, Double) -> Unit = { _, _, _ -> }

    /**
     * Server: apply a value a player typed at the wheel at [pos].
     *
     * Its own payload rather than the menu's button channel, which carries the cruise boxes: on 1.20.1 that
     * channel sends the button id as a single byte, so a number encoded into it never reaches a dedicated
     * server intact. The same refusals as the rest of the helm: out of reach, a pirate wheel, an armada child.
     */
    fun apply(level: ServerLevel, player: ServerPlayer, pos: BlockPos, field: Int, value: Double): Boolean {
        if (value.isNaN() || field !in 0..TurnTuning.RESET_ALL) return false
        val helm = level.getBlockEntity(pos) as? ShipHelmBlockEntity ?: return false
        if (!HelmNames.withinReach(level, player, helm)) return false
        if (PirateHelm.gated(helm.blockState)) return false
        if (helm.isArmadaChild) return false
        val ship = CrewStations.shipOf(level, helm) ?: return false
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return false

        control.turnTuning =
            if (field == TurnTuning.RESET_ALL) TurnTuning.DEFAULT else control.turnTuning.with(field, value)
        // (0.1.4) A value typed on Default or Dynamic is asking for her own handling: she goes to Manual.
        if (field != TurnTuning.RESET_ALL) HandlingModes.typed(level, ship, control)

        // Onto every wheel aboard now rather than at their next tick, so a disassembly ordered in the same
        // breath still carries the new values off with the wheels.
        val tuning = control.turnTuning
        CrewStations.helmsAboard(level, ship)?.forEach { it.noteTurnTuning(tuning) }
        return true
    }
}
