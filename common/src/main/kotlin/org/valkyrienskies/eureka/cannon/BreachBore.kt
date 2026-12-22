package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * (0.1.5) Where a Breach round goes off: how many walls it gets through first, and which one it stops at.
 *
 * ## What a wall is (owner's rule)
 * Blocks with air before and behind them, along the round's path; or, where the blocks run on, every two of them. So on
 * a thick hull each level is two blocks deep, and on a decked one each level is a bulkhead.
 *
 * ## It never leaves the ship
 * The path is followed through her whole box before anything breaks, so the round knows which wall is the last. It goes
 * through [level] walls or all but that last one, whichever is fewer, and explodes against the one it stops at. A hull
 * with nothing behind the wall it hit is not bored at all: it explodes where it struck. So does a path that ends in open
 * air toward the influence border -- there is no wall out there to go on to.
 *
 * A block a cannon cannot break (bedrock, a crewed pirate's wheel) is the last wall wherever it stands.
 *
 * On land the same rule runs over the next [LAND_REACH] blocks, in place of a ship's box.
 */
object BreachBore {

    /** [end] is the block the round explodes at; [through] is what it broke on the way, nearest first. */
    class Path(val end: BlockPos, val through: List<BlockPos>)

    /** The path of a round that struck [spot] at the world point [where], flying along [heading], through [level] walls. */
    fun plan(world: ServerLevel, spot: BlockPos, where: Vec3, heading: Vec3, level: Int): Path {
        val stay = Path(spot, emptyList())
        if (level <= 0) return stay
        val ship = world.getLoadedShipManagingPos(spot)
        val at = Vector3d(where.x, where.y, where.z)
        val dir = Vector3d(heading.x, heading.y, heading.z)
        if (ship != null) {
            ship.worldToShip.transformPosition(at)
            ship.worldToShip.transformDirection(dir)
        }
        if (dir.lengthSquared() < 1.0e-12) return stay
        dir.normalize()

        val box = ship?.shipAABB
        val low = if (box != null) intArrayOf(box.minX(), box.minY(), box.minZ())
        else intArrayOf(spot.x - LAND_REACH, spot.y - LAND_REACH, spot.z - LAND_REACH)
        val high = if (box != null) intArrayOf(box.maxX(), box.maxY(), box.maxZ())
        else intArrayOf(spot.x + LAND_REACH, spot.y + LAND_REACH, spot.z + LAND_REACH)

        // Start inside the struck block, whichever side of its face the hit's own rounding left the point.
        val from = doubleArrayOf(
            at.x.coerceIn(spot.x + EDGE, spot.x + 1.0 - EDGE),
            at.y.coerceIn(spot.y + EDGE, spot.y + 1.0 - EDGE),
            at.z.coerceIn(spot.z + EDGE, spot.z + 1.0 - EDGE)
        )
        val step = doubleArrayOf(dir.x, dir.y, dir.z)
        val cell = intArrayOf(spot.x, spot.y, spot.z)
        val start = cell.clone()
        // Depth is counted along the axis the round mostly flies down, so a slanted path through a two-block wall is
        // still two blocks deep and not the three or four cells it clips on the way.
        val main = (0..2).maxBy { abs(step[it]) }
        val next = DoubleArray(3)
        val every = DoubleArray(3)
        for (i in 0..2) {
            if (abs(step[i]) < 1.0e-9) {
                next[i] = Double.MAX_VALUE
                every[i] = Double.MAX_VALUE
            } else {
                val edge = if (step[i] > 0.0) floor(from[i]) + 1.0 else floor(from[i])
                next[i] = (edge - from[i]) / step[i]
                every[i] = abs(1.0 / step[i])
            }
        }

        val walls = ArrayList<ArrayList<BlockPos>>()
        // The layers the current wall already has, and the last layer anything solid was in.
        var layersInWall = 0
        var lastSolid = Int.MIN_VALUE
        var steps = 0
        while (steps++ < MAX_STEPS) {
            val pos = BlockPos(cell[0], cell[1], cell[2])
            if (!world.hasChunkAt(pos)) break
            val state = world.getBlockState(pos)
            if (!state.isAir && !state.getCollisionShape(world, pos).isEmpty) {
                val layer = abs(cell[main] - start[main])
                val gap = layer - lastSolid > 1 || walls.isEmpty()
                if (gap || (layer != lastSolid && layersInWall >= WALL_DEPTH)) {
                    walls.add(ArrayList())
                    layersInWall = 1
                } else if (layer != lastSolid) {
                    layersInWall++
                }
                lastSolid = layer
                walls.last().add(pos)
                if (state.getDestroySpeed(world, pos) < 0 || PirateHelm.inviolable(state)) break
            }
            val axis = (0..2).minBy { next[it] }
            next[axis] += every[axis]
            cell[axis] += if (step[axis] > 0.0) 1 else -1
            if (cell[axis] < low[axis] || cell[axis] > high[axis]) break
        }

        val passes = minOf(level, walls.size - 1)
        if (passes <= 0) return stay
        return Path(walls[passes].first(), walls.take(passes).flatten())
    }

    /** Blocks deep one wall is, where there is no air to end it sooner. */
    private const val WALL_DEPTH = 2

    /** How far past the hit a path on land is followed, in blocks. */
    private const val LAND_REACH = 32

    private const val MAX_STEPS = 1024
    private const val EDGE = 1.0e-4
}
