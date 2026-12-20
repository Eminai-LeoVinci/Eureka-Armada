package org.valkyrienskies.eureka.ship

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.block.BalloonBlock
import org.valkyrienskies.eureka.shipwright.ShipRepair
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import kotlin.math.floor

/**
 * What is left of a ship, and what that costs her.
 *
 * ## Integrity is damage against the block count, not an assessment
 * A ship's integrity is 100 minus the damage she carries, as a percentage of her block count at assembly
 * ([EurekaShipControl.assembledBlocks]). Nothing here walks the hull: the damage is maintained live by
 * [onSetBlock], one entry per block lost and one repair per block put back. That is what lets the repercussions
 * answer every physics tick without ever paying for a survey, and it is why they respond the instant a
 * broadside lands rather than the next time somebody opens a menu.
 *
 * ## Where a block was decides what losing it costs (0.1.4)
 * Shooting away a ship's sails and masts used to cost as much as holing her below the waterline, and the masts
 * are most of a tall ship -- a hull open to the sea all round, deck gone and keel holed, could still read 56%.
 * So each lost block counts by where it stood ([weight]): the keel layers 3x, the rest of the bottom half of her
 * height 2x, the top half 0.5x, and wool and balloons 0.5x wherever they are. The count is deliberately NOT
 * normalised against a weighted total: losing every block of the bottom half can sink her before a sail is
 * touched, which is the point -- the hull is where she is meant to be hurt. A submarine (box ticked, with an air
 * pocket) counts every block the same, as before.
 *
 * ## A player's own hands are not damage
 * A captain rebuilding her deck is not shooting her. A block a player breaks ([BreakCause]) counts only while the
 * ship is in a fight ([ShipCombat], for `damageCombatSeconds` after she last lost a block to anything else).
 *
 * ## Repairs are by position
 * Every counted loss is recorded where it happened, and a block put back THERE repairs exactly that loss. Built
 * anywhere else, a block repairs nothing -- otherwise mining a plank out of peacetime reach and putting it back
 * would heal a wound for free, now that the mining costs nothing. The shipwright's repair lays blocks back where
 * they were, so it heals through the same door.
 *
 * The shipwright's plans-match percentage is deliberately NOT this number. That one needs filed plans and a
 * template walk, exists only for ships somebody blueprinted, and refreshes only when asked. Every assembled
 * ship has a block count.
 *
 * ## The three repercussions
 * All thresholds are INTEGRITY percentages -- 100 is pristine -- and all of them read config live, so a
 * `/reload` lands on the next physics tick:
 *
 *  - **Speed** ([speedMultiplier]): full speed at or above `damageSpeedLossStart`, ramping linearly down to
 *    `1 - damageSpeedLossMaxPercent` at `damageSpeedLossFull`, flat below. A mauled ship limps; it never
 *    quite stops.
 *  - **Settling** ([sinkRate]): none at or above `damageSinkStart`, ramping to
 *    `damageSinkMaxMetersPerSecond` at `damageSinkFull`. Airships bleed altitude; boats bleed buoyancy, but only while
 *    the keel is actually in water. Ascend still applies its whole force against this, which is the design:
 *    a captain with power to spare can hold a wounded ship up, at the price of their attention, until
 *    repairs are made.
 *  - **Ungoverned** ([freefall]): below `damageFreefallBelow` the control law stands down entirely and the
 *    hull ragdolls exactly as if every helm aboard were broken. Repair her back over the line and the gyro
 *    rights her and the wheel answers again.
 *
 * ## Two sets of thresholds, chosen by the wheel
 * Every number above comes in a player set and a pirate set ([band]). A pirate ship is a prize rather than
 * an opponent: she is meant to be shot until a boarding party can take her, not until she is scrap, so she
 * goes ungoverned far earlier and starts losing speed from her first lost plank. A hull is a pirate exactly
 * while a pirate-marked helm stands aboard it, which means the act of conquering one -- breaking that wheel
 * -- is the same act that puts the prize on the player numbers for the rest of her life.
 *
 * ## Ships from before this existed
 * An attachment that has never had its count established ([EurekaShipControl.blocksCounted] false) reads
 * 100% -- "unknown" must never mean "everything is gone", or a world of old ships would fall out of the sky
 * on first load. The helm's next game tick then takes a one-time [census]: a real count of the hull as it
 * stands, so a ship damaged before the update owns its damage rather than being presumed healthy. Every
 * assembly stamps the count exactly and nothing pays for the walk twice.
 */
object ShipIntegrity {

    /**
     * This ship's integrity, 0..100. A ship whose count has never been established reads 100 -- see the
     * class note.
     *
     * A pure read, deliberately: the physics thread calls this every tick, and the writes -- the census, the
     * per-block deltas -- all happen on the game thread, where they cannot race each other.
     */
    fun integrityPercent(control: EurekaShipControl): Int {
        if (!control.blocksCounted) return 100
        val baseline = control.assembledBlocks
        if (baseline <= 0) return 100
        if (control.damageModel < DAMAGE_MODEL) {
            // Not carried over yet (the helm's next tick does it, see [carryOver]): the plain ratio it always was.
            val current = control.currentBlocks
            if (current <= 0) return 100
            return (100L * current / baseline).toInt().coerceIn(0, 100)
        }
        val lost = if (weighted(control)) control.damageLost else control.damageLostCount.toDouble()
        return floor(100.0 * (baseline - lost) / baseline).toInt().coerceIn(0, 100)
    }

    /** Whether this hull's damage counts by where it is: not with weighting off, and never for a submarine. */
    private fun weighted(control: EurekaShipControl): Boolean =
        EurekaConfig.SERVER.damageHullWeighting && !control.diveCapable

    /**
     * Establish the live count of a ship that predates it, by actually counting.
     *
     * The first version of this "seeded" an old ship at its baseline -- assumed healthy -- and that
     * assumption was wrong precisely for the ships this feature is about: a hull shot half to pieces before
     * the update loaded at 100% and then only ever counted its NEW wounds, reading 81% while the shipwright,
     * which counts fresh every time, could see 41% of it standing. So the one-time bridge counts too --
     * [ShipRepair.bounds] is the same walk the shipwright takes, and its answer is the same truth.
     *
     * Called from the helm's own game-thread tick (the same thread the per-block deltas arrive on), once
     * ever per ship: assembly stamps [EurekaShipControl.blocksCounted] alongside its exact count, so the
     * only hulls that ever pay for this walk are the ones carried over from before the count existed. A
     * null bounds (shipyard chunks not readable yet) just tries again next tick.
     */
    fun census(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl) {
        if (control.blocksCounted || control.assembledBlocks <= 0) return
        val hull = ShipRepair.bounds(level, ship) ?: return
        control.currentBlocks = hull.blocks
        control.blocksCounted = true
    }

    /** The damage model every assembly stamps. 0 is the plain block ratio from before 0.1.4. */
    const val DAMAGE_MODEL = 1

    /**
     * Bring a counted hull from before the weighted model onto it, once: whatever she had lost by then is carried
     * over as plain losses at weight 1, with no positions known ([EurekaShipControl.legacyLost]), so her integrity
     * reads the same the moment after as the moment before. Game thread (the helm's tick), after [census].
     */
    fun carryOver(ship: LoadedServerShip, control: EurekaShipControl) {
        if (control.damageModel >= DAMAGE_MODEL) return
        if (!control.blocksCounted || control.assembledBlocks <= 0) return
        val lost = (control.assembledBlocks - control.currentBlocks).coerceAtLeast(0)
        control.clearHullDamage()
        control.legacyLost = lost
        control.damageLost = lost.toDouble()
        control.damageLostCount = lost
        ensureBands(ship, control)
        control.damageModel = DAMAGE_MODEL
    }

    /**
     * Stamp a freshly assembled hull: no damage, the current model, and her height bands in shipyard Y -- the
     * bottom layer [minY] and the [height] she was built to. Every later loss is measured against these.
     */
    fun stampAssembly(control: EurekaShipControl, minY: Int, height: Int) {
        control.clearHullDamage()
        control.damageBandMinY = minY
        control.damageBandHeight = height.coerceAtLeast(1)
        control.damageModel = DAMAGE_MODEL
    }

    /** Bands for a hull that has none (one from before they existed): the voxel box as it stands. */
    private fun ensureBands(ship: LoadedServerShip, control: EurekaShipControl) {
        if (control.damageBandHeight > 0) return
        val box = ship.shipAABB ?: return
        control.damageBandMinY = box.minY()
        control.damageBandHeight = (box.maxY() + 1 - box.minY()).coerceAtLeast(1)
    }

    /**
     * What losing [state] at shipyard Y [y] costs this hull, against a plain block's 1. See the class note.
     * Wool and balloons are soft wherever they are; otherwise the keel layers, then the bottom half, then the top.
     * A block built above or below the hull she was assembled as counts as the top, or the keel, respectively.
     */
    fun weight(ship: LoadedServerShip, control: EurekaShipControl, y: Int, state: BlockState): Double {
        val cfg = EurekaConfig.SERVER
        if (!cfg.damageHullWeighting) return 1.0
        if (state.`is`(BlockTags.WOOL) || state.block is BalloonBlock) return cfg.damageWeightSoft.coerceAtLeast(0.0)
        ensureBands(ship, control)
        val height = control.damageBandHeight.coerceAtLeast(1)
        val layer = (y - control.damageBandMinY).coerceIn(0, height - 1)
        val step = cfg.damageKeelLayerStep.coerceAtLeast(1)
        val keelLayers = (height + step - 1) / step
        return when {
            layer < keelLayers -> cfg.damageWeightKeel
            layer * 2 < height -> cfg.damageWeightBottomHalf
            else -> cfg.damageWeightTopHalf
        }.coerceAtLeast(0.0)
    }

    /**
     * Whether a block counts for damage at all: something standing, not something a block placed there would just
     * replace (fire, snow, grass) and not a plain fluid. Shot-up flames and spreading water are not wounds, and snow
     * settling into a hole is not a repair.
     */
    private fun structural(state: BlockState): Boolean =
        !state.isAir && !state.canBeReplaced() && state.block !is LiquidBlock

    /**
     * The five numbers one hull answers to. Two sets exist and a ship reads exactly one of them.
     *
     * A pirate ship is a PRIZE -- the reason to shoot one is to take it -- so she is beaten well before a
     * player's ship would be, and pays for her damage from the first plank. Which set applies is decided
     * by the WHEEL: [EurekaShipControl.pirateHelms] counts the pirate-marked helms aboard, so conquering
     * a raider (breaking her wheel) is the same gesture that hands her the player numbers, repairs and all.
     */
    private class Band(
        val speedStart: Int,
        val speedFull: Int,
        val speedMaxLoss: Int,
        val sinkStart: Int,
        val sinkFull: Int,
        val sinkMax: Double,
        val freefallBelow: Int
    )

    private fun band(pirate: Boolean): Band {
        val cfg = EurekaConfig.SERVER
        return if (pirate && cfg.pirateDamageOwnThresholds) {
            Band(
                cfg.pirateDamageSpeedLossStart, cfg.pirateDamageSpeedLossFull,
                cfg.pirateDamageSpeedLossMaxPercent, cfg.pirateDamageSinkStart, cfg.pirateDamageSinkFull,
                cfg.pirateDamageSinkMaxMetersPerSecond, cfg.pirateDamageFreefallBelow
            )
        } else {
            Band(
                cfg.damageSpeedLossStart, cfg.damageSpeedLossFull,
                cfg.damageSpeedLossMaxPercent, cfg.damageSinkStart, cfg.damageSinkFull,
                cfg.damageSinkMaxMetersPerSecond, cfg.damageFreefallBelow
            )
        }
    }

    /** What is left of the ship's speed, 0.5..1.0 at the default config. */
    fun speedMultiplier(integrity: Int, pirate: Boolean = false): Double {
        val cfg = EurekaConfig.SERVER
        if (!cfg.shipDamageRepercussions) return 1.0
        val band = band(pirate)
        val start = band.speedStart.coerceIn(1, 100)
        val full = band.speedFull.coerceIn(0, start - 1)
        val maxLoss = band.speedMaxLoss.coerceIn(0, 99) / 100.0
        if (integrity >= start) return 1.0
        if (integrity <= full) return 1.0 - maxLoss
        return 1.0 - maxLoss * (start - integrity).toDouble() / (start - full).toDouble()
    }

    /**
     * How fast the ship settles, in m/s downward. Zero for a sound hull.
     *
     * The same shape as [speedMultiplier] -- nothing at `damageSinkStart`, ramping linearly to the full rate
     * at `damageSinkFull`, flat below. It used to be a fixed 1 m/s per 10 integrity, which tied the rate at
     * which a ship fell to how far apart two config numbers happened to be; a captain setting the start and
     * the cap should get exactly those, with the ramp fitted between them.
     */
    fun sinkRate(integrity: Int, pirate: Boolean = false): Double {
        val cfg = EurekaConfig.SERVER
        if (!cfg.shipDamageRepercussions) return 0.0
        val band = band(pirate)
        val start = band.sinkStart.coerceIn(1, 100)
        val full = band.sinkFull.coerceIn(0, start - 1)
        val maxRate = band.sinkMax.coerceAtLeast(0.0)
        if (integrity >= start) return 0.0
        if (integrity <= full) return maxRate
        return maxRate * (start - integrity).toDouble() / (start - full).toDouble()
    }

    /** Whether the hull is too far gone to answer its helm at all. */
    fun freefall(integrity: Int, pirate: Boolean = false): Boolean {
        val cfg = EurekaConfig.SERVER
        if (!cfg.shipDamageRepercussions) return false
        return integrity < band(pirate).freefallBelow.coerceIn(0, 100)
    }

    /** The same question asked of a whole ship: is this hull ungoverned right now? */
    fun freefall(control: EurekaShipControl): Boolean =
        freefall(integrityPercent(control), control.pirateHelms > 0)

    /**
     * One block changed somewhere in the world; if it was aboard a ship, keep her count honest.
     *
     * Called from the same chunk-write choke point VS2 uses to keep mass honest (its `MixinLevelChunk`), so
     * everything that changes a block goes through here -- a cannonball's punch, fire burning through a deck,
     * a shipwright's repair, a player's own hands. Only air<->solid transitions move the count; a door
     * opening or a stair being swapped for another is the same block still standing.
     *
     * Deltas only apply to a SEEDED count. Before the first seed the count reads "unknown" and adjusting
     * unknown by one would invent a number; [integrityPercent] seeds it on first read instead, and the next
     * assembly re-captures both numbers exactly. Any drift the deltas ever accumulate dies the same way.
     */
    fun onSetBlock(level: Level, pos: BlockPos, prev: BlockState, new: BlockState) {
        if (level !is ServerLevel) return
        val wasAir = prev.isAir
        val isAir = new.isAir
        // (0.1.4) Damage follows blocks that stand, not air: planks burning to fire, or a hole filled through the flames
        // or the water in it, are a loss and a repair even though neither side of the write is air.
        val stoodBefore = structural(prev)
        val standsNow = structural(new)
        if (wasAir == isAir && stoodBefore == standsNow) return

        val ship = level.getLoadedShipManagingPos(pos) ?: return
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return
        // Deltas only move a count that has actually been established -- adjusting "unknown" by one would
        // invent a number. The census or the next assembly establishes it; until then integrity reads 100.
        if (!control.blocksCounted || control.assembledBlocks <= 0) return

        // A counted hull from before the weighted model -- with or without a wheel -- comes onto it now, carrying what
        // she had lost as plain losses BEFORE this write, which is then weighed like any other.
        if (control.damageModel < DAMAGE_MODEL) carryOver(ship, control)
        // The plain count carries on as it always has, on air transitions: the helm shows it, and it is what old
        // losses are carried over from.
        if (wasAir != isAir) control.currentBlocks += if (isAir) -1 else 1
        if (control.damageModel < DAMAGE_MODEL) return
        // A piston moves blocks; it does not lose or mend any.
        if (BreakCause.pistonMoving()) return

        if (stoodBefore && !standsNow) lost(level, ship, control, pos, prev)
        else if (!stoodBefore && standsNow) placed(control, pos)
    }

    /** How long after a player's own break a block falling from it still counts as theirs, in game ticks. */
    private const val PLAYER_FOLLOW_ON_TICKS = 60L

    private fun lost(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl, pos: BlockPos, was: BlockState) {
        val now = level.gameTime
        val weight = weight(ship, control, pos.y, was)
        // Something hostile -- a cannonball, an explosion, fire burning through, a balloon shot -- is a hit: it counts,
        // and starts (or keeps up) the fight, whoever broke a block nearby a moment ago.
        // A counted loss where an old loss was repaired keeps that mark: put back, the block repairs the counted loss, and
        // mined out for free afterwards it still takes the old repair with it.
        if (BreakCause.hostileNow()) {
            ShipCombat.markHit(ship.id, now)
            ShipCombat.markHostileLoss(ship.id, now)
            control.recordHullDamage(pos.asLong(), weight)
            return
        }
        // A player's own hands -- or what they bring down a moment later: the sand that falls, the scaffolding that
        // folds, the cane on top -- is not damage, unless she is in a fight. A pirate is never spared: boarders taking
        // her apart are hurting her as surely as her enemy's guns.
        val byPlayer = BreakCause.player() != null
        if (byPlayer) ShipCombat.markPlayerBreak(ship.id, now)
        if (byPlayer || ShipCombat.playerBrokeWithin(ship.id, now, PLAYER_FOLLOW_ON_TICKS)) {
            if (control.pirateHelms <= 0) {
                val fight = EurekaConfig.SERVER.damageCombatSeconds.coerceAtLeast(0).toLong() * 20L
                if (!ShipCombat.inCombat(ship.id, now, fight)) {
                    // Free -- but a block that repaired an old loss takes that repair with it, and any other block taken
                    // off for free is owed back by the next placement (legacyCredit), so building and unbuilding never
                    // heals what she carried over.
                    if (control.forgetLegacyHealed(pos.asLong())) {
                        control.legacyLost += 1
                        control.damageLost += 1.0
                        control.damageLostCount += 1
                    } else if (control.legacyLost > 0 || control.hasLegacyHealed()) {
                        control.legacyCredit += 1
                    }
                    return
                }
            }
            control.recordHullDamage(pos.asLong(), weight)
            return
        }
        // Anything else -- ice melting, a cactus breaking itself, a crop trampled loose -- still costs her the block, as
        // every lost block always has, but is nobody's attack: it does not start a fight.
        control.recordHullDamage(pos.asLong(), weight)
    }

    private fun placed(control: EurekaShipControl, pos: BlockPos) {
        if (control.repairHullDamage(pos.asLong())) return
        // Nothing was lost here. A block a player took off for free goes back first: breaking and replacing comes out
        // even.
        if (control.legacyCredit > 0) {
            control.legacyCredit -= 1
            return
        }
        // A loss from before the weighted model has no position, so any other block repairs one of those -- the way
        // every repair worked when they were made.
        if (control.legacyLost > 0) {
            control.noteLegacyHealed(pos.asLong())
            control.legacyLost -= 1
            control.damageLost = (control.damageLost - 1.0).coerceAtLeast(0.0)
            control.damageLostCount = (control.damageLostCount - 1).coerceAtLeast(0)
        }
    }
}
