package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.block.BalloonBlock
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * (0.1.5) What a Homing round steers for, one per shot.
 *
 * It takes the ship nearest its line of flight, within [CONE_DEGREES] either side of it and cannonEnchantHomingRange
 * ahead, and keeps her: a round that changed its mind at every mast in a crowded fight would hit nothing. It loses her
 * only if she is gone, and then looks again. Never a hull of the vessel that fired it.
 *
 * ## Aimed flat: the hull
 * It steers for a BLOCK of hers, the one nearest the middle of her that is really there, not for the middle itself: the
 * middle of a hull is mostly hold, and a round sent at empty air in an open boat goes through it and out again.
 *
 * It curves in rather than snapping round ([turnDegrees] a tick), and at full strength it turns harder than that whenever
 * the curve would not be tight enough to reach her: only something in the way stops it.
 *
 * ## Aimed high: the deck (owner, 12-22)
 * Laid cannonEnchantHomingHighAngle up or more, it comes down on her like an airstrike, so the gunner picks between her
 * hold and her deck. It climbs as any ball does, goes over the top of her above her masts, and drops straight down on a
 * piece of open deck. See [steerOver].
 */
class HomingGuide(private val ownVessel: Set<Long>, climb: Double) {
    private var target: Long? = null
    private var spot: BlockPos? = null

    /** Laid high enough to go over the top of her. Dropped if she has no top to come down on. */
    private var high = climb >= EurekaConfig.SERVER.cannonEnchantHomingHighAngle - ANGLE_SLACK

    /** Past the turn-over and coming down. */
    private var diving = false

    /** Whether it is being steered right now. A round still climbing by itself is not. */
    var locked = false
        private set

    /** The velocity to fly this tick, from [velocity] at [from]: turned toward the target. */
    fun steer(level: ServerLevel, from: Vec3, velocity: Vec3, strength: Int): Vec3 {
        locked = false
        val speed = velocity.length()
        if (strength <= 0 || speed < 1.0e-6) return velocity
        val heading = velocity.scale(1.0 / speed)
        val ship = target?.let { level.shipObjectWorld.loadedShips.getById(it) } ?: seek(level, from, heading) ?: return velocity
        if (target != ship.id) {
            target = ship.id
            spot = null
            diving = false
        }
        if (high) {
            val flown = steerOver(level, ship, from, velocity, heading, speed, strength)
            if (flown != null) return flown
            high = false
            spot = null
        }
        return steerAt(level, ship, from, velocity, heading, speed, strength)
    }

    /** Straight for a block in the middle of her. */
    private fun steerAt(
        level: ServerLevel, ship: LoadedServerShip, from: Vec3, velocity: Vec3, heading: Vec3, speed: Double, strength: Int
    ): Vec3 {
        val aim = aimPoint(level, ship) ?: return velocity.also { target = null }
        locked = true
        val gap = aim.subtract(from)
        val distance = gap.length()
        if (distance < 1.0e-6) return velocity
        val wanted = gap.scale(1.0 / distance)
        var turn = Math.toRadians(turnDegrees(strength))
        if (strength >= 100) {
            if (distance <= speed) return wanted.scale(speed)
            // The tightest circle that still runs through her, and a third tighter than that.
            val angle = angleBetween(heading, wanted)
            turn = max(turn, 1.33 * 2.0 * speed * (if (angle < Math.PI / 2) sin(angle) else 1.0) / distance)
        }
        return turned(heading, wanted, turn).scale(speed)
    }

    /**
     * Over the top of her and down on her deck; null when she cannot be taken that way (rolled over, or nothing of hers
     * faces the sky), and once it has fallen past the deck without meeting it.
     *
     * Three parts. It flies by itself while its own arc still takes it high enough and she is not close yet. Then it is
     * held level at a height that clears her masts by the whole of the turn that follows, climbing to it first if it
     * must. Then, [reach] short of the spot, it goes over in a quarter circle and comes straight down: along HER up, not
     * the world's, so the open column over the spot is still open when she is heeled over.
     */
    private fun steerOver(
        level: ServerLevel, ship: LoadedServerShip, from: Vec3, velocity: Vec3, heading: Vec3, speed: Double, strength: Int
    ): Vec3? {
        val box = ship.shipAABB ?: return null
        val up = ship.shipToWorld.transformDirection(Vector3d(0.0, 1.0, 0.0))
        val scale = up.length()
        if (scale < 1.0e-6 || up.y / scale < UPRIGHT) return null
        up.mul(1.0 / scale)
        val deck = deckSpot(level, ship) ?: return null

        val at = ship.shipToWorld.transformPosition(Vector3d(deck.x + 0.5, deck.y + 1.0, deck.z + 0.5))
        // Where she will have carried it to by the time this step is flown.
        val drift = ship.velocity
        val gap = Vector3d(at.x + drift.x() * TICK - from.x, at.y + drift.y() * TICK - from.y, at.z + drift.z() * TICK - from.z)
        val reach = max(MIN_REACH, speed * REACH_TICKS)
        // Far off, her roll would swing the point over her about: level is the world's until it is near.
        val axis = if (hypot(gap.x, gap.z) > reach * 3.0) Vector3d(0.0, 1.0, 0.0) else up
        val height = -gap.dot(axis)
        val side = Vector3d(gap).fma(height, axis)
        val away = side.length()
        if (away > 1.0e-6) side.mul(1.0 / away) else side.set(heading.x, 0.0, heading.z)
        val clear = (box.maxY() - deck.y) * scale + reach + OVER_MASTS

        if (!diving && away <= reach && height >= clear - 1.0) diving = true
        val wanted: Vector3d
        if (diving) {
            if (height < -FALLEN_PAST) return null
            // The quarter circle: level at [reach] from the spot, straight down over it, and never past it in one step.
            val down = (1.0 - away / reach).coerceIn(0.0, 1.0)
            val along = min(sqrt(1.0 - down * down), away / speed).coerceIn(0.0, 1.0)
            wanted = side.mul(along).fma(-sqrt(1.0 - along * along), axis)
        } else {
            val short = clear - height
            val local = ship.worldToShip.transformPosition(Vector3d(from.x, from.y, from.z))
            val edge = hypot(
                local.x - local.x.coerceIn(box.minX().toDouble(), box.maxX() + 1.0),
                local.z - local.z.coerceIn(box.minZ().toDouble(), box.maxZ() + 1.0)
            ) * scale
            // How steeply it has to climb to be over her masts before it is over her.
            val climb = if (short > 0.0) atan2(short, max(edge - reach, 0.0)) else 0.0
            val pitch = asin(heading.y.coerceIn(-1.0, 1.0))
            if (velocity.y > 0.0 && pitch >= climb && away > reach * (1.0 + max(0.0, sin(pitch))) + speed) return velocity
            wanted = side.mul(cos(climb)).fma(sin(climb), axis)
        }
        locked = true
        val full = strength >= 100
        val turn = Math.toRadians(if (!full) turnDegrees(strength) else if (diving) DIVE_TURN else OVER_TURN)
        // A heavy charge's ball is reined in to make the turn, one that has run out of way is brought back up.
        val pace = if (diving) DIVE_SPEED else OVER_SPEED
        val next = if (speed > pace) max(pace, speed * 0.92) else min(pace, speed * 1.06)
        return turned(heading, Vec3(wanted.x, wanted.y, wanted.z).normalize(), turn).scale(next)
    }

    /** [heading] turned toward [wanted] by at most [turn] radians. */
    private fun turned(heading: Vec3, wanted: Vec3, turn: Double): Vec3 {
        if (angleBetween(heading, wanted) <= turn) return wanted
        // Part of the way round, in the plane of the two: the sideways part of [wanted], made a unit.
        val aside = wanted.subtract(heading.scale(heading.dot(wanted)))
        val across = aside.length()
        // Dead astern there is no plane to turn in. Climb out of it; the next tick has one.
        val side = if (across > 1.0e-6) aside.scale(1.0 / across) else Vec3(0.0, 1.0, 0.0)
        return heading.scale(cos(turn)).add(side.scale(sin(turn))).normalize()
    }

    private fun angleBetween(a: Vec3, b: Vec3): Double = acos(a.dot(b).coerceIn(-1.0, 1.0))

    private fun seek(level: ServerLevel, from: Vec3, heading: Vec3): LoadedServerShip? {
        val range = EurekaConfig.SERVER.cannonEnchantHomingRange
        var best: LoadedServerShip? = null
        var bestCos = cos(Math.toRadians(CONE_DEGREES))
        // Aimed high, only the bearing says who it was meant for: the angle up is the angle up.
        val line = if (high) Vec3(heading.x, 0.0, heading.z).normalize() else heading
        val dimension = level.dimensionId
        for (ship in level.shipObjectWorld.loadedShips) {
            if (ship.id in ownVessel || ship.chunkClaimDimension != dimension) continue
            val reach = AutoGunnery.hullDistanceSq(ship, from) ?: continue
            if (reach > range * range) continue
            val centre = AutoGunnery.shipCentre(ship) ?: continue
            val gap = if (high) Vec3(centre.x - from.x, 0.0, centre.z - from.z) else centre.subtract(from)
            val distance = gap.length()
            if (distance < 1.0e-6) return ship
            val along = line.dot(gap) / distance
            if (along > bestCos) {
                bestCos = along
                best = ship
            }
        }
        return best
    }

    /** The world point of the block of [ship]'s it steers for, picked again once that block is shot away. */
    private fun aimPoint(level: ServerLevel, ship: LoadedServerShip): Vec3? {
        val held = spot
        val block = if (held != null && !level.getBlockState(held).isAir) held else nearestToMiddle(level, ship).also { spot = it }
        block ?: return null
        val at = ship.shipToWorld.transformPosition(Vector3d(block.x + 0.5, block.y + 0.5, block.z + 0.5))
        return Vec3(at.x, at.y, at.z)
    }

    private fun nearestToMiddle(level: ServerLevel, ship: LoadedServerShip): BlockPos? {
        val box = ship.shipAABB ?: return null
        val x = floor((box.minX() + box.maxX() + 1) * 0.5).toInt()
        val y = floor((box.minY() + box.maxY() + 1) * 0.5).toInt()
        val z = floor((box.minZ() + box.maxZ() + 1) * 0.5).toInt()
        // Shell by shell outward, so the first block met is about the nearest.
        for (r in 0..SPOT_REACH) {
            for (dy in -r..r) for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dy), abs(dz)) != r) continue
                val pos = BlockPos(x + dx, y + dy, z + dz)
                if (!level.getBlockState(pos).isAir) return pos
            }
        }
        return null
    }

    /** The deck block it comes down on. Picked again if it is shot away first, but not once the round is on its way down. */
    private fun deckSpot(level: ServerLevel, ship: LoadedServerShip): BlockPos? {
        val held = spot
        if (held != null && (diving || !level.getBlockState(held).isAir)) return held
        return pickDeck(level, ship).also { spot = it }
    }

    private class Column(val top: BlockPos, val score: Double)

    /**
     * A block of [ship]'s with nothing of hers above it, that is a deck: not sail, balloon or leaves, level with what is
     * round it (a mast's top or a yard is not), and near the height most of her open decks are at (a crow's nest is not).
     * Near the middle of her, with some chance in it so a broadside does not all go down one hole. If she has no such
     * place, whatever hard block faces the sky; and if she is all sail, that.
     */
    private fun pickDeck(level: ServerLevel, ship: LoadedServerShip): BlockPos? {
        val box = ship.shipAABB ?: return null
        val long = box.maxX() - box.minX() + 1
        val wide = box.maxZ() - box.minZ() + 1
        val every = ceil(sqrt(long.toDouble() * wide / MOST_COLUMNS)).toInt().coerceAtLeast(1)
        val tops = HashMap<Long, BlockPos?>()
        val cursor = BlockPos.MutableBlockPos()
        fun top(x: Int, z: Int): BlockPos? = tops.getOrPut(BlockPos.asLong(x, 0, z)) {
            for (y in box.maxY() downTo box.minY()) {
                val state = level.getBlockState(cursor.set(x, y, z))
                if (!state.isAir && !state.getCollisionShape(level, cursor).isEmpty) return@getOrPut cursor.immutable()
            }
            null
        }

        val hard = ArrayList<BlockPos>()
        var soft: BlockPos? = null
        for (x in box.minX() + (every - 1) / 2..box.maxX() step every) {
            for (z in box.minZ() + (every - 1) / 2..box.maxZ() step every) {
                val at = top(x, z) ?: continue
                if (canvas(level.getBlockState(at))) soft = at else hard.add(at)
            }
        }
        if (hard.isEmpty()) return soft
        val usual = hard.map { it.y }.sorted()[hard.size / 2]
        val midX = (box.minX() + box.maxX()) * 0.5
        val midZ = (box.minZ() + box.maxZ()) * 0.5
        val ranked = hard.map {
            Column(it, hypot(it.x - midX, it.z - midZ) + abs(it.y - usual) * 1.5 + level.random.nextDouble() * SCATTER)
        }.sortedBy { it.score }
        val deck = ranked.firstOrNull {
            val at = it.top
            var evenly = 0
            for (dx in -1..1) for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                val beside = top(at.x + dx, at.z + dz) ?: continue
                if (abs(beside.y - at.y) <= 1 && !canvas(level.getBlockState(beside))) evenly++
            }
            evenly >= LEVEL_ROUND
        }
        return (deck ?: ranked.first()).top
    }

    private fun canvas(state: BlockState): Boolean =
        state.block is BalloonBlock || state.`is`(BlockTags.WOOL) || state.`is`(BlockTags.LEAVES)

    companion object {
        /** How far off its line of flight a round will take a ship, in degrees either side. */
        private const val CONE_DEGREES = 45.0

        /** How far from the middle of her box a block to steer for is looked for. */
        private const val SPOT_REACH = 16

        /** A gun laid at the angle still counts when a swell has her this much under it: half an elevation step. */
        private const val ANGLE_SLACK = 2.5

        /** The least a ship's own up may point up (its y) for her to have a deck to come down on: 60 degrees over. */
        private const val UPRIGHT = 0.5

        /** The turn-over's radius: this many ticks of flight, and never under this many blocks. */
        private const val REACH_TICKS = 3.0
        private const val MIN_REACH = 8.0

        /** How far over her highest block the turn ends, and how far under the deck means it missed it. */
        private const val OVER_MASTS = 2.0
        private const val FALLEN_PAST = 3.0

        /** Blocks a tick over the top of her, and coming down. */
        private const val OVER_SPEED = 3.2
        private const val DIVE_SPEED = 4.2

        /** Degrees a tick it can turn at full strength on the way over, and in the turn-over. */
        private const val OVER_TURN = 20.0
        private const val DIVE_TURN = 35.0

        /** Columns of her looked down, at most, and how many of the eight round one must be level with it. */
        private const val MOST_COLUMNS = 256.0
        private const val LEVEL_ROUND = 6
        private const val SCATTER = 4.0

        private const val TICK = 0.05

        /** Degrees a round turns in a tick at [strength]: its square, so the low end is a nudge and the high end a hook. */
        fun turnDegrees(strength: Int): Double = strength.coerceIn(0, 100).let { it * it } * 0.0012
    }
}
