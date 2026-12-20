package org.valkyrienskies.eureka.cannon

import net.minecraft.server.level.ServerLevel

/**
 * (0.1.4) How a ship's gunners have been doing against one enemy, so they aim where it is working (owner's design): they
 * start at her deck, and as shots miss they lay lower, at her keel, where a hit costs her three times as much -- mixing
 * the two all along, never all one or the other. Pirates and a captain's Fire at Will crews both learn this way.
 *
 * Every aimed crew shot carries a [Tag]; the shot reports once whether it struck the ship it was laid on (CannonShot).
 * A miss laid at the deck tips the next shots lower, a miss laid low tips them back up, and a hit makes the way it was
 * laid a little likelier. An enemy left alone for a minute is forgotten, so the next fight starts at her deck again.
 * Server thread only.
 */
object AimMemory {

    /**
     * An aimed shot: the firing ship, the ship it was laid on, whether it was laid low, and every hull of her vessel (her
     * welded armada), any of which a hit on counts.
     */
    class Tag(val shooter: Long, val target: Long, val low: Boolean, val vessel: Set<Long> = setOf(target))

    private class Record(var lowChance: Double, var lastAt: Long)

    private val records = HashMap<Pair<Long, Long>, Record>()

    /** The chance the next shot from [shooter] at [target] is laid low. */
    fun lowChance(shooter: Long, target: Long, now: Long): Double {
        val record = records[shooter to target] ?: return FLOOR
        return if (now - record.lastAt > FORGET_TICKS) FLOOR else record.lowChance
    }

    /** A shot carrying [tag] struck its target ([hit]) or did not. */
    fun report(level: ServerLevel, tag: Tag, hit: Boolean) {
        val now = level.gameTime
        if (records.size > PRUNE_AT) records.values.removeIf { now - it.lastAt > FORGET_TICKS }
        val record = records.getOrPut(tag.shooter to tag.target) { Record(FLOOR, now) }
        if (now - record.lastAt > FORGET_TICKS) record.lowChance = FLOOR
        record.lowChance += when {
            !tag.low && !hit -> STEP
            tag.low && !hit -> -STEP
            !tag.low -> -STEP / 2.0
            else -> STEP / 2.0
        }
        record.lowChance = record.lowChance.coerceIn(FLOOR, CEILING)
        record.lastAt = now
    }

    /** Server stopped. */
    fun reset() = records.clear()

    // Never all one way: some shots go low from the first, and some stay at the deck however low the others go.
    private const val FLOOR = 0.15
    private const val CEILING = 0.85

    /** What one miss moves the chance by; a hit moves it half as far. */
    private const val STEP = 0.15

    /** A minute without a shot at her and she is a fresh target. */
    private const val FORGET_TICKS = 1200L

    private const val PRUNE_AT = 256
}
