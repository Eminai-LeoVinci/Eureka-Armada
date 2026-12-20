package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.crew.CrewStations
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow

/** (0.1.4) Changing a ship's handling mode, from the helm or by typing into a pop-up. Game thread. */
object HandlingModes {

    /**
     * Put [ship] on [mode]: onto her control, onto every wheel aboard now (so a disassembly in the same breath carries
     * it off with them), and into her handling at once, so the helm reads the new values back without waiting a tick.
     */
    fun set(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl, mode: HandlingMode) {
        control.handlingModeRaw = mode.ordinal
        control.refreshHandling()
        CrewStations.helmsAboard(level, ship)?.forEach { it.noteHandlingMode(mode.ordinal) }
    }

    /**
     * A value was typed into one of her pop-ups. On Default or Dynamic her own values are not used, so typing one is
     * asking for them: she goes to Manual. Clearing a pop-up back to its defaults changes no mode.
     */
    fun typed(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl) {
        if (control.handlingMode == HandlingMode.MANUAL) return
        if (control.pirateHelms > 0 && EurekaConfig.SERVER.pirateDynamicHandling) return
        set(level, ship, control, HandlingMode.MANUAL)
    }
}

/**
 * A ship's handling mode (0.1.4), chosen per ship at the helm.
 *
 *  - [DEFAULT]: her category's config defaults. Her own pop-up values are kept, but not used.
 *  - [MANUAL]: her own pop-up values where she has them, the defaults elsewhere -- how every ship handled before.
 *  - [DYNAMIC]: handling worked out from the ship herself ([DynamicHandling]). Her own values are kept, but not used.
 *
 * The ordinal is what is saved and what goes over the wire: append only.
 */
enum class HandlingMode {
    DEFAULT, MANUAL, DYNAMIC;

    companion object {
        fun of(ordinal: Int): HandlingMode? = entries.getOrNull(ordinal)
    }
}

/**
 * Handling worked out from what a ship is, for the [HandlingMode.DYNAMIC] mode: one immutable snapshot, made on the
 * game thread once a server tick and read by the physics as a whole.
 *
 * A ship's [heft] runs from 0 (small) to 1 (massive), from the larger of two log-scaled readings -- her mass and her
 * block count, each between the "small" and "massive" config points -- nudged by her lift: a hull carrying more
 * floaters or balloons than she needs rides lighter, one short of them heavier. Every multiplier then runs from 1 at
 * heft 0 (exactly today's handling, which is what small ships keep) to its "massive" config value at heft 1, so no
 * two ships of different build handle quite alike. Engines change only how quickly she gets under way: power to
 * spare against her category's speed cap shortens her speed ramp, too little lengthens it.
 *
 * Turning slows with heft on every axis -- top rate, how long the turn takes to wind up, how quickly it picks up, how
 * long it keeps swinging after the key is let go -- and so does getting under way (ramp), stopping (brake) and coasting.
 * Top speed is not touched: engines and mass already decide that.
 */
class DynamicHandling private constructor(
    /** 0 small .. 1 massive. */
    val heft: Double,
    val turnTopMul: Double,
    val turnRampMul: Double,
    val turnCutoffMul: Double,
    val speedRampMul: Double,
    val brakeMul: Double,
    val coastMul: Double
) {
    /** 0 Small, 1 Medium, 2 Large, 3 Massive -- for the helm's label. */
    val sizeClass: Int get() = when {
        heft < 0.25 -> 0
        heft < 0.55 -> 1
        heft < 0.8 -> 2
        else -> 3
    }

    companion object {
        /** Nothing changed: what a ship not on Dynamic carries. */
        val NONE = DynamicHandling(0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0)

        /**
         * Work it out. [mass] in kg, [blocks] her block count, [engineSurplus] her engines' top speed over her speed
         * cap (1 = just enough; NaN when unknown), [liftFitPercent] how far her floaters or balloons sit over what she
         * needs (0 = exactly; null when there is nothing to compare).
         */
        fun of(mass: Double, blocks: Int, engineSurplus: Double, liftFitPercent: Int?): DynamicHandling {
            val cfg = EurekaConfig.SERVER
            var heft = maxOf(
                score(mass, cfg.dynamicSmallMassKg, cfg.dynamicMassiveMassKg),
                score(blocks.toDouble(), cfg.dynamicSmallBlocks.toDouble(), cfg.dynamicMassiveBlocks.toDouble())
            )
            // Lift nudges a ship that has some heft already, fading in over the first [influence] of it, so a small ship
            // stays exactly as her category handles and one block past small changes her by next to nothing.
            val influence = cfg.dynamicLiftInfluence.coerceIn(0.0, 1.0)
            if (liftFitPercent != null && heft > 0.0 && influence > 0.0) {
                heft -= (liftFitPercent / 100.0).coerceIn(-1.0, 1.0) * influence * min(1.0, heft / influence)
            }
            heft = heft.coerceIn(0.0, 1.0)

            var speedRamp = toward(cfg.dynamicMassiveSpeedRamp, heft)
            if (!engineSurplus.isNaN() && engineSurplus > 0.0) {
                val influence = cfg.dynamicEngineInfluence.coerceIn(0.0, 2.0)
                // Weighed by heft, so a small ship (heft 0) keeps her category's ramp exactly.
                speedRamp *= engineSurplus.coerceIn(0.5, 2.0).pow(-influence * heft)
            }
            return DynamicHandling(
                heft = heft,
                turnTopMul = toward(cfg.dynamicMassiveTurnTop, heft),
                turnRampMul = toward(cfg.dynamicMassiveTurnRamp, heft),
                turnCutoffMul = toward(cfg.dynamicMassiveTurnCutoff, heft),
                speedRampMul = speedRamp.coerceAtLeast(0.05),
                brakeMul = toward(cfg.dynamicMassiveBrake, heft),
                coastMul = toward(cfg.dynamicMassiveCoast, heft)
            )
        }

        /** 0 at or under [small], 1 at or over [massive], log-scaled between. */
        private fun score(value: Double, small: Double, massive: Double): Double {
            if (value.isNaN() || small <= 0.0 || massive <= small || value <= small) return 0.0
            return (ln(value / small) / ln(massive / small)).coerceIn(0.0, 1.0)
        }

        /** 1 at heft 0, [massive] at heft 1, straight between; never zero or negative. */
        private fun toward(massive: Double, heft: Double): Double =
            (1.0 + (massive.coerceAtLeast(0.01) - 1.0) * heft).coerceAtLeast(0.01)
    }
}
