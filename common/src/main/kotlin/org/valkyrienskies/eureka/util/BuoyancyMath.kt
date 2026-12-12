package org.valkyrienskies.eureka.util

import org.valkyrienskies.eureka.EurekaConfig
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How many floaters and balloons a hull of a given mass actually wants.
 *
 * Three places ask this question and they must never disagree: the Auto-Shipwright, which fits the hull at
 * assembly; `/vs get-ship-weight`, which reports what a ship needs; and the helm's "now +N%" readout, which
 * says how far the assembled ship already sits over the recommendation. The first two carried duplicate
 * copies of these constants and formulas, so a change to one silently made the command lie about what the
 * fill would do. They share this now.
 *
 * The physics asks it too, since the floater and balloon boosts (12-08 request): every few floaters or balloons
 * aboard add a share to what all of them lift. [floaterFactor] is what EurekaShipControl floats a hull on, on a
 * healthy tick and in a hold's reloadFloat alike, and [balloonBoost] steps up her balloons' lift; the counts below
 * are the fewest that reach their targets against those same numbers, so none of the three can promise a count
 * the physics would not float.
 *
 * Everything here reads [EurekaConfig.SERVER], never a ship-category preset. Buoyancy and lift are global on
 * purpose -- a hybrid changes category in mid-air the moment its keel touches water, and lift that moved with
 * it would sink or launch the ship at the waterline. The numbers are also needed at ASSEMBLY time, before any
 * ship (and so any category) exists.
 */
object BuoyancyMath {

    // Calibration for the floater targets. "Afloat" is the keel at the waterline; "dry" additionally keeps
    // the interior above it, which is the target worth having and always the larger of the two.
    private const val AFLOAT_ADDED_FACTOR = 1.0
    private const val DRY_ADDED_FACTOR = 7.5
    private const val SAFETY_MARGIN = 1

    // |EurekaShipControl.GRAVITY| (10.0). Balloon lift only cancels weight at the neutral-hover count; a ship
    // sized to exactly hover holds itself up but never climbs, because physTick caps the vertical force at the
    // balloons' lift, so the usable CLIMB force is the SURPLUS over weight. Terminal climb velocity when
    // balloon-limited is balloonForce/mass - g, so the count for a target climb speed V is the neutral-hover
    // count times (1 + V/g). Sizing by this factor rather than a flat margin makes the surplus scale WITH
    // mass, so light and heavy ships alike ascend at about the configured rate. Keep in step with
    // EurekaShipControl.GRAVITY.
    private const val GRAVITY_MAGNITUDE = 10.0

    /** Buoyant factor one full-strength floater contributes to a hull of [mass] kg, before any floater boost. */
    fun perFloater(mass: Double): Double {
        val cfg = EurekaConfig.SERVER
        if (mass <= 0.0) return 0.0
        return min(cfg.floaterBuoyantFactorPerKg / mass, 15.0 * cfg.maxFloaterBuoyantFactor)
    }

    /**
     * What the floater boost multiplies her floaters' lift by (12-08 request): 1.0, plus floaterBoostPerStep for each
     * floatersPerBoostStep whole floaters in [fifteenths] (the unit EurekaShipControl.floaters counts in). Counted
     * in full-strength floaters, as their lift is: one dimmed by redstone counts for the share it still lifts and one
     * switched fully off for nothing, so 20 floaters with 5 of them switched off are 15, one step at the defaults.
     * Rounded to the nearest floater rather than down (12-08 request), so a light trim does not cost a step: 20 with
     * one of them at redstone power 1 are 299 fifteenths, still 20 and two steps, where rounding down made them 19
     * and took a step of her lift (5% at the 0.05 default of the time, (N42) 1% at today's 0.01) for a 0.3% dimming.
     * A whole number of floaters (the counts below) is unaffected.
     */
    fun floaterBoost(fifteenths: Int): Double =
        boost((fifteenths + 7) / 15, EurekaConfig.SERVER.floatersPerBoostStep, EurekaConfig.SERVER.floaterBoostPerStep)

    /**
     * The buoyant factor [fifteenths] of floater add to a hull of [mass] kg, the floater boost included: the physics
     * floats her on 1.0 plus this, on a healthy tick and in a hold alike, and every floater count below is solved
     * against it. maxFloaterBuoyantFactor still caps what one fifteenth adds, boost and all, so a hull light enough
     * to sit at the cap gains nothing from the boost. Short of the first step it is exactly the old per-fifteenth sum.
     */
    fun floaterFactor(fifteenths: Int, mass: Double): Double {
        val cfg = EurekaConfig.SERVER
        val perFifteenth = cfg.floaterBuoyantFactorPerKg / 15.0 / mass * floaterBoost(fifteenths)
        return fifteenths * min(perFifteenth, cfg.maxFloaterBuoyantFactor)
    }

    /** Floaters that put a hull of [mass] kg at the waterline, keel wet and interior dry, floater boost included. */
    fun recommendedFloaters(mass: Double): Int {
        if (perFloater(mass) <= 0.0) return 0
        return max(floatersFor(DRY_ADDED_FACTOR, mass), floatersFor(AFLOAT_ADDED_FACTOR, mass) + SAFETY_MARGIN)
    }

    /** Floaters that merely keep a hull of [mass] kg afloat, without the dry interior, floater boost included. */
    fun afloatFloaters(mass: Double): Int {
        if (perFloater(mass) <= 0.0) return 0
        return floatersFor(AFLOAT_ADDED_FACTOR, mass) + SAFETY_MARGIN
    }

    /**
     * The fewest whole floaters that add [target] to the buoyant factor of a hull of [mass] kg, the floater boost
     * included (12-08 request). Without the boost that is target / [perFloater] rounded up, as it always was; the
     * boost only ever lowers it, so the search runs below that count, and leaves it as it was while the count under
     * it is short of the boost's first step.
     */
    private fun floatersFor(target: Double, mass: Double): Int {
        val plain = ceil(target / perFloater(mass)).toInt()
        if (floaterBoost((plain - 1) * 15) <= 1.0) return plain
        return fewest(plain) { floaterFactor(it * 15, mass) >= target }
    }

    /** Kilograms of ship one balloon can lift, at the configured lift multiplier, before any balloon boost. */
    fun liftPerBalloon(): Double = EurekaConfig.SERVER.massPerBalloon * EurekaConfig.SERVER.balloonLiftMultiplier

    /**
     * What the balloon boost multiplies her balloons' lift by (12-08 request): 1.0, plus balloonBoostPerStep for each
     * balloonsPerBoostStep of [balloons]. Exactly 1.0 at the defaults, which leaves balloons as they always were.
     * EurekaShipControl multiplies her balloons' lift by it, flying or (flight off) floating her.
     */
    fun balloonBoost(balloons: Int): Double =
        boost(balloons, EurekaConfig.SERVER.balloonsPerBoostStep, EurekaConfig.SERVER.balloonBoostPerStep)

    /** Kilograms of ship [balloons] balloons lift together, the balloon boost included. */
    fun balloonLift(balloons: Int): Double = balloons * liftPerBalloon() * balloonBoost(balloons)

    /**
     * Buoyant factor a hybrid's balloons add while her flight is off (EurekaShipControl.flightOff), from their
     * [lift] against her [weight], both in newtons, the balloon boost and any engine cap included. They only make up
     * what her floaters fall short of the recommended float (D06): [floaterAdded] is what her floaters already add,
     * floater boost and all ([floaterFactor]), so with the recommended floaters aboard they add nothing and she sits
     * at her boat draft, and with fewer they top her up toward it -- all the way when they could carry the whole
     * ship, in proportion when they could not. They used to add their whole share on top, so a hybrid with the
     * recommended floaters floated on about twice their factor and rode about half as deep as the same hull as a boat.
     */
    fun balloonFloat(lift: Double, weight: Double, floaterAdded: Double): Double {
        if (lift <= 0.0 || weight <= 0.0) return 0.0
        return max(0.0, DRY_ADDED_FACTOR - floaterAdded) * min(1.0, lift / weight)
    }

    /**
     * Balloons that let a hull of [mass] kg climb at the configured ascend rate, not merely hover: the fewest whose
     * lift, balloon boost included, reaches it (12-08 request). Without a boost, mass x ascend factor over one
     * balloon's lift, rounded up, as it always was.
     */
    fun recommendedBalloons(mass: Double): Int {
        val lift = liftPerBalloon()
        if (lift <= 0.0 || mass <= 0.0) return 0
        val needed = mass * ascendFactor()
        val plain = ceil(needed / lift).toInt()
        if (balloonBoost(plain - 1) <= 1.0) return plain
        return fewest(plain) { balloonLift(it) >= needed }
    }

    /** The climb-headroom multiplier over a neutral hover. 1.0 = hover only. */
    fun ascendFactor(): Double =
        1.0 + max(0.0, EurekaConfig.SERVER.assemblerBalloonAscendRate) / GRAVITY_MAGNITUDE

    /**
     * How far [placed] sits over [recommended], as a percentage: 0 is exactly the recommendation, +30 is
     * thirty percent more than the hull needed, and a negative figure is a hull that is under-fitted.
     *
     * This is the number the helm shows beside each Fit row, and it is the whole point of showing it: a ship
     * that flies well at +30% tells you what to type into the box the next time you build one like it.
     *
     * Returns null when there is nothing meaningful to compare -- no ship, or a recommendation of zero.
     */
    fun fitPercent(placed: Int, recommended: Int): Int? {
        if (recommended <= 0) return null
        return ((placed.toDouble() / recommended - 1.0) * 100.0).roundToInt()
    }

    /**
     * A boost's [share] as the percentage players read, to a tenth where it needs one: 0.05 -> "5%", 0.025 -> "2.5%".
     * `/vs get-ship-weight` and the Auto-Shipwright's summary both print a boost through this, so they can never read
     * the same one differently (12-08 review): the summary rounded to a whole percent, saying +7% where the command
     * said +7.5%, and +0% for a real boost of 0.5%. Moved here from ShipWeightCommand unchanged.
     */
    fun fmtPct(share: Double): String {
        val tenths = Math.round(share * 1000.0)
        return if (tenths % 10 == 0L) String.format("%d%%", tenths / 10) else String.format("%.1f%%", tenths / 10.0)
    }

    // The shape both boosts share (12-08 request): one step for every [perStep] of [count], each adding [gain].
    // Exactly 1.0 with either setting at 0 or below, or short of the first step.
    private fun boost(count: Int, perStep: Int, gain: Double): Double {
        if (perStep <= 0 || gain <= 0.0 || count < perStep) return 1.0
        return 1.0 + (count / perStep) * gain
    }

    // The fewest count in 0..[plain] that is [enough], [plain] being enough by construction. A boost never falls as
    // more are added, so lift only grows with the count and a binary search finds it.
    private inline fun fewest(plain: Int, enough: (Int) -> Boolean): Int {
        var lo = 0
        var hi = plain
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (enough(mid)) hi = mid else lo = mid + 1
        }
        return hi
    }
}
