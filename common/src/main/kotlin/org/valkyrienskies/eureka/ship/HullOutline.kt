package org.valkyrienskies.eureka.ship

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.joml.primitives.AABBic
import java.util.BitSet
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * (0.1.4, test fix 12-18) A ship's hull outline at her waterline, in her own (shipyard) frame. Owner: "the lingering
 * cloud matches the ship's cubic dimensions, it makes an obvious rectangle shape. The cloud needs to surround the ship's
 * hull", and "melting ice only melts from the influence border, not the actual hull ... lingering clouds and the ice
 * melting range need to go off the ship's hull shape".
 *
 * Her HULL is the set of her columns (x, z) holding any block of hers from her keel up to one block above the waterline
 * ([bandY]), with any hole the hull walls close in filled (a flood fill from outside her box finds what is open water).
 * Her RING is the cells just outside it, touching it on a side or a corner: the 1-block band her lingering cloud lies on
 * (MarineClouds, MarineCloudsClient). [near] answers the melt (ShipMarine.melt): a column within a disc of the thaw reach
 * of her hull.
 *
 * Built from her blocks as they are, so a hull that loses its bow or gains a bowsprit at the waterline changes shape;
 * [HullOutlines] keeps one per ship and builds it again when her box or block count changes, or every
 * [HullOutlines.REFRESH_TICKS]. The grid is her box grown by one each way ([originX], [originZ], [width], [depth]).
 */
class HullOutline private constructor(
    val originX: Int,
    val originZ: Int,
    val width: Int,
    val depth: Int,
    private val hull: BitSet,
    /** Her ring, as grid indices (x - originX) + (z - originZ) * width. */
    val ring: IntArray,
    /** The height in her frame her band lies at: her waterline, or her keel with no water under her. */
    val bandY: Double
) {
    /** True when none of her blocks was found (her chunks not there yet, client side): nothing is drawn or melted. */
    val empty: Boolean get() = ring.isEmpty()

    fun ringX(cell: Int): Int = originX + cell % width
    fun ringZ(cell: Int): Int = originZ + cell / width

    private var nearReach = -1.0
    private var nearGrid: BitSet? = null
    private var nearPad = 0

    /** Whether her column ([x], [z]) is hull. */
    fun hull(x: Int, z: Int): Boolean {
        val i = x - originX
        val k = z - originZ
        return i in 0 until width && k in 0 until depth && hull.get(i + k * width)
    }

    /**
     * Whether her column ([x], [z]) lies within [reach] blocks (her frame) of her hull, the hull itself included. The disc
     * mask is built once per outline and reach.
     */
    fun near(x: Int, z: Int, reach: Double): Boolean {
        if (reach != nearReach || nearGrid == null) buildNear(reach)
        val pad = nearPad
        val w = width + 2 * pad
        val i = x - originX + pad
        val k = z - originZ + pad
        return i in 0 until w && k in 0 until depth + 2 * pad && nearGrid!!.get(i + k * w)
    }

    private fun buildNear(reach: Double) {
        val r = ceil(reach).toInt().coerceAtLeast(0)
        val w = width + 2 * r
        val d = depth + 2 * r
        val grid = BitSet(w * d)
        val r2 = reach * reach
        val offsets = ArrayList<Int>()
        for (dz in -r..r) for (dx in -r..r) if (dx * dx + dz * dz <= r2) offsets.add(dx + dz * w)
        for (k in 0 until depth) {
            for (i in 0 until width) {
                if (!hull.get(i + k * width)) continue
                val at = (i + r) + (k + r) * w
                grid.set(at)
                // Only an edge cell's disc reaches past the hull itself.
                val edge = i == 0 || k == 0 || i == width - 1 || k == depth - 1 ||
                    !hull.get(i - 1 + k * width) || !hull.get(i + 1 + k * width) ||
                    !hull.get(i + (k - 1) * width) || !hull.get(i + (k + 1) * width)
                if (!edge) continue
                for (o in offsets) grid.set(at + o)
            }
        }
        nearGrid = grid
        nearReach = reach
        nearPad = r
    }

    companion object {
        /**
         * Her outline from her voxel [box] and the blocks of [level] in it, with her band at [bandY] (her frame). Reads
         * only loaded chunks and never loads one.
         */
        fun build(level: Level, box: AABBic, bandY: Double): HullOutline {
            val ox = box.minX() - 1
            val oz = box.minZ() - 1
            val w = box.maxX() - box.minX() + 3
            val d = box.maxZ() - box.minZ() + 3
            val solid = BitSet(w * d)
            val y0 = box.minY()
            val y1 = min(box.maxY(), max(y0, floor(bandY).toInt() + 1))
            val pos = BlockPos.MutableBlockPos()
            for (cx in (box.minX() shr 4)..(box.maxX() shr 4)) {
                for (cz in (box.minZ() shr 4)..(box.maxZ() shr 4)) {
                    val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                    val x0 = max(box.minX(), cx shl 4)
                    val x1 = min(box.maxX(), (cx shl 4) + 15)
                    val z0 = max(box.minZ(), cz shl 4)
                    val z1 = min(box.maxZ(), (cz shl 4) + 15)
                    for (z in z0..z1) {
                        for (x in x0..x1) {
                            for (y in y0..y1) {
                                if (chunk.getBlockState(pos.set(x, y, z)).isAir) continue
                                solid.set((x - ox) + (z - oz) * w)
                                break
                            }
                        }
                    }
                }
            }
            // Open water: everything a 4-way flood from the grid's rim reaches without crossing her. The rim is outside
            // her box, so it is always open.
            val open = BitSet(w * d)
            val queue = IntArray(w * d)
            var head = 0
            var tail = 0
            fun push(i: Int) {
                if (solid.get(i) || open.get(i)) return
                open.set(i)
                queue[tail++] = i
            }
            for (i in 0 until w) { push(i); push(i + (d - 1) * w) }
            for (k in 0 until d) { push(k * w); push(w - 1 + k * w) }
            while (head < tail) {
                val c = queue[head++]
                val i = c % w
                val k = c / w
                if (i > 0) push(c - 1)
                if (i < w - 1) push(c + 1)
                if (k > 0) push(c - w)
                if (k < d - 1) push(c + w)
            }
            val hull = BitSet(w * d)
            if (solid.isEmpty) return HullOutline(ox, oz, w, d, hull, IntArray(0), bandY)
            for (c in 0 until w * d) if (!open.get(c)) hull.set(c)
            val ring = ArrayList<Int>()
            for (k in 0 until d) {
                for (i in 0 until w) {
                    val c = i + k * w
                    if (hull.get(c)) continue
                    var touches = false
                    for (dk in -1..1) {
                        for (di in -1..1) {
                            val ni = i + di
                            val nk = k + dk
                            if (ni in 0 until w && nk in 0 until d && hull.get(ni + nk * w)) touches = true
                        }
                    }
                    if (touches) ring.add(c)
                }
            }
            return HullOutline(ox, oz, w, d, hull, ring.toIntArray(), bandY)
        }
    }
}

/**
 * (0.1.4) One side's cache of [HullOutline]s by ship id: the server's ([SERVER], for the clouds' touching and the melt)
 * and the client's own (MarineCloudsClient). An outline is built again when her box or [stamp] (her block count on the
 * server) changes, or after [REFRESH_TICKS]; one not asked for in a while is dropped. One thread per instance.
 */
class HullOutlines {
    private class Entry(val outline: HullOutline, val box: IntArray, val stamp: Int, val builtAt: Long) {
        var usedAt = builtAt
    }

    private val entries = Long2ObjectOpenHashMap<Entry>()
    private var sweptAt = 0L
    private val scratch = Vector3d()

    /**
     * Her outline. [toWorld] / [toShip] place her; [surfaceY] finds the water's surface for a world column near an
     * anchor height (MarineClouds.surfaceY), so her band sits at her waterline, and at her keel off the water.
     */
    fun get(
        level: Level, id: Long, box: AABBic, toWorld: Matrix4dc, toShip: Matrix4dc, now: Long, stamp: Int,
        surfaceY: (Double, Double, Double) -> Double
    ): HullOutline {
        if (now - sweptAt >= SWEEP_TICKS) {
            sweptAt = now
            entries.values.removeIf { now - it.usedAt >= SWEEP_TICKS }
        }
        val seen = entries.get(id)
        if (seen != null && seen.stamp == stamp && now - seen.builtAt < REFRESH_TICKS && now >= seen.builtAt &&
            seen.box[0] == box.minX() && seen.box[1] == box.minY() && seen.box[2] == box.minZ() &&
            seen.box[3] == box.maxX() && seen.box[4] == box.maxY() && seen.box[5] == box.maxZ()
        ) {
            seen.usedAt = now
            return seen.outline
        }
        val mx = (box.minX() + box.maxX() + 1) * 0.5
        val mz = (box.minZ() + box.maxZ() + 1) * 0.5
        toWorld.transformPosition(scratch.set(mx, box.minY().toDouble(), mz))
        val surface = surfaceY(scratch.x, scratch.z, scratch.y)
        toShip.transformPosition(scratch.set(scratch.x, surface, scratch.z))
        val outline = HullOutline.build(level, box, scratch.y)
        entries.put(
            id, Entry(outline, intArrayOf(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()), stamp, now)
        )
        return outline
    }

    fun clear() {
        entries.clear()
        sweptAt = 0L
    }

    companion object {
        /** The server's cache: the clouds (MarineClouds) and the melt (ShipMarine) share it. Server thread only. */
        @JvmField
        val SERVER = HullOutlines()

        /** How long an outline stands before it is built again from her blocks, in ticks. */
        const val REFRESH_TICKS = 100L

        /** An outline not asked for in this long is dropped. */
        private const val SWEEP_TICKS = 400L
    }
}
