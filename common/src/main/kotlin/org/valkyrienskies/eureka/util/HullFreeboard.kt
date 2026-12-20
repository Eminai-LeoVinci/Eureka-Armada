package org.valkyrienskies.eureka.util

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.BlockGetter
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * (N20) How high above her keel water would come aboard a hull -- her freeboard -- and so how deep V on the water may
 * lower her (EurekaShipControl's sink, [sinkCap]): the deck guard (A11: the deck never floods).
 *
 * Read off her blocks in the shipyard, layer by layer up from her keel. Each layer is flooded in 2D from a ring just
 * outside her footprint; air that flood cannot reach is inside her (a hold, a cabin, a gondola, the well of an open
 * deck behind its gunwale). Her freeboard is the lowest layer that water standing that high would come aboard at:
 * - a breach: air inside her right under air the outside reaches -- the top of a gunwale, a sill, a gunport; or
 * - an open deck: air the outside reaches lying right on her hull, over at least [DECK_SHARE] of the columns she has
 *   below it -- a flush deck over a closed hold, the deck round a closed cabin, a gondola's roof, a raft's top. A few
 *   open tops (a rudder, a lantern on her side) are no deck.
 * Failing both, the lowest open top of any size. So a closed hold, cabin or gondola never carries it up to the top of
 * her masts or balloons: the deck they stand on is open to the water first. Only a deck roofed all over (a balloon
 * laid flat on it, a cabin flush with her sides) is not, and no water reaches that one.
 *
 * Any block that is not air counts as hull, doors, trapdoors, panes and fences included, as for the submarine's seal;
 * sub air is air. A chunk that is not loaded reads as air, which can only find her freeboard lower: the safe side.
 * (N19/N20 review) Water comes aboard at the open tops' own height, not their cells': the lowest top ([topOf]: a
 * bottom slab half up, a carpet or a closed trapdoor near its floor, a block with no collision at its floor) among
 * the layer's rim, the open tops beside water a layer down, where it lies first. An open top inside the rim (a slab
 * deck behind a full-block gunwale) it reaches only over the rim, so it does not count. So a raft of bottom slabs
 * reads 0.5, not 1, and V leaves her be at the default guard. A layer with no open top on its rim reads its cells'.
 * On the pirate templates (toy check, scratchpad batch/design/n19n20/freeboard3.js, a port of this) it gives 4.5 for
 * the small ship (bottom slabs on her rim), 6 for the medium and 6.5 for the large (her waist, bottom slabs on its
 * rail), 1 for a raft, and the deck's top for a flush deck over a closed hold whatever stands on it (fix round 1;
 * the first cut read a mast's or a balloon's top there). Game thread only: it reads the world.
 */
object HullFreeboard {
    /** Layers searched above her keel. A freeboard past this changes nothing a player would see. */
    private const val MAX_LAYERS = 24

    /** Ceiling on the cells one scan reads (her footprint, one ring wider, times the layers): no answer past it. */
    private const val MAX_CELLS = 600_000L

    /**
     * The share of the columns she has below a layer that its open tops must cover to make it a deck. On the pirate
     * templates the open tops under the gunwale (a rudder, a step) stay under 2.5%; a deck is most of her (toy).
     */
    private const val DECK_SHARE = 0.05

    /** Her freeboard in blocks above the underside of her keel, or null with no blocks or too big to scan. */
    fun scan(level: ServerLevel, ship: LoadedServerShip): Double? {
        val aabb = ship.shipAABB ?: return null
        return scanBox(level, aabb.minX(), aabb.minY(), aabb.minZ(), aabb.maxX(), aabb.maxY(), aabb.maxZ()) { pos ->
            level.hasChunkAt(pos) && !level.getBlockState(pos).isAir
        }
    }

    /**
     * (0.1.4) The same for a hull not yet assembled: the world-space block set the helm is about to build her from, so
     * only her own blocks count as hull -- not the terrain or the water beside her. The Auto-Shipwright sets her
     * waterline against this (BuoyancyMath.planFor).
     */
    fun scanPositions(level: BlockGetter, positions: Set<BlockPos>): Double? {
        if (positions.isEmpty()) return null
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var z0 = Int.MAX_VALUE
        var x1 = Int.MIN_VALUE; var y1 = Int.MIN_VALUE; var z1 = Int.MIN_VALUE
        for (p in positions) {
            if (p.x < x0) x0 = p.x; if (p.y < y0) y0 = p.y; if (p.z < z0) z0 = p.z
            if (p.x > x1) x1 = p.x; if (p.y > y1) y1 = p.y; if (p.z > z1) z1 = p.z
        }
        return scanBox(level, x0, y0, z0, x1, y1, z1) { pos -> pos in positions && !level.getBlockState(pos).isAir }
    }

    private fun scanBox(
        level: BlockGetter,
        minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int,
        isHull: (BlockPos) -> Boolean
    ): Double? {
        val x0 = minX - 1
        val z0 = minZ - 1
        val sx = maxX - minX + 3
        val sz = maxZ - minZ + 3
        val y0 = minY
        val layers = min(maxY - y0 + 1, MAX_LAYERS)
        if (layers <= 0 || sx <= 2 || sz <= 2) return null
        val area = sx * sz
        if (area.toLong() * (layers + 1) > MAX_CELLS) return null

        val pos = BlockPos.MutableBlockPos()
        val solid = BooleanArray(area)
        val outside = BooleanArray(area)
        // The layer below, per column: hull there, or air inside her. Then which columns have met hull yet, and how
        // many have (the columns she has below the layer being read).
        val solidBelow = BooleanArray(area)
        val insideBelow = BooleanArray(area)
        // (N19/N20 review) Or air the outside reaches there: water beside a block a layer down lies on it first.
        val outsideBelow = BooleanArray(area)
        val started = BooleanArray(area)
        var footprint = 0
        val queue = IntArray(area)
        var tail = 0
        fun seed(c: Int) {
            if (outside[c] || solid[c]) return
            outside[c] = true
            queue[tail++] = c
        }
        // (N19/N20 review) Whether water outside her a layer down lies beside column [c]: the layer's rim.
        fun besideWater(c: Int): Boolean {
            val i = c / sz
            val k = c % sz
            return (i > 0 && outsideBelow[c - sz]) || (i < sx - 1 && outsideBelow[c + sz]) ||
                (k > 0 && outsideBelow[c - 1]) || (k < sz - 1 && outsideBelow[c + 1])
        }
        // (N19/N20 review) The lowest open top of any size met so far, in blocks above her keel (NaN: none yet).
        var firstOpen = Double.NaN

        // One layer past the last one read, all air, so the top of her highest layer meets the open sky.
        for (dy in 0..layers) {
            // (0.1.4) Columns she first reaches in this layer, counted into her footprint for the open-deck test below: a
            // keel line a block longer than the floor on it (a skeg) has its ends open to the sky, and against only the
            // keel's own columns they read as a deck.
            var newColumns = 0
            for (i in 0 until sx) for (k in 0 until sz) {
                pos.set(x0 + i, y0 + dy, z0 + k)
                val c = i * sz + k
                solid[c] = dy < layers && isHull(pos)
                if (solid[c] && !started[c]) newColumns++
            }
            // Flood this layer from its rim, which lies outside her footprint.
            outside.fill(false)
            tail = 0
            for (i in 0 until sx) { seed(i * sz); seed(i * sz + sz - 1) }
            for (k in 0 until sz) { seed(k); seed((sx - 1) * sz + k) }
            var head = 0
            while (head < tail) {
                val c = queue[head++]
                val i = c / sz
                val k = c % sz
                if (i > 0) seed(c - sz)
                if (i < sx - 1) seed(c + sz)
                if (k > 0) seed(c - 1)
                if (k < sz - 1) seed(c + 1)
            }
            // Water this high comes aboard: through a breach, or onto an open deck.
            // (N19/N20 review) At the lowest top among this layer's rim (besideWater), each block's own (topOf), not
            // its cell's: water lies on the rim first, and reaches an open top inside it only over it.
            var open = 0
            var breach = false
            var openTop = 1.0
            for (c in 0 until area) if (outside[c]) {
                if (insideBelow[c]) breach = true
                if (solidBelow[c]) {
                    open++
                    if (openTop > 0.0 && besideWater(c)) {
                        pos.set(x0 + c / sz, y0 + dy - 1, z0 + c % sz)
                        openTop = min(openTop, topOf(level, pos))
                    }
                }
            }
            val wetAt = dy - 1 + openTop
            if (breach) return wetAt
            if (open > 0) {
                if (firstOpen.isNaN()) firstOpen = wetAt
                if (open >= max(1, ceil((footprint + newColumns) * DECK_SHARE).toInt())) return wetAt
            }
            for (c in 0 until area) {
                if (solid[c] && !started[c]) {
                    started[c] = true
                    footprint++
                }
                solidBelow[c] = solid[c]
                insideBelow[c] = !solid[c] && !outside[c]
                // (N19/N20 review) And whether the outside reached it, for the next layer's rim (besideWater).
                outsideBelow[c] = outside[c]
            }
        }
        // Every column's top meets the sky in the last layer at the latest, so only a hull with no blocks gets here.
        return if (firstOpen.isNaN()) null else firstOpen
    }

    /**
     * (N19/N20 review) How high, 0 to 1, the block at [pos] fills its cell for water lying on it: its collision
     * shape's top, so a bottom slab 0.5, a carpet 1/16, a fence 1 (not its 1.5); 0 for one with no collision.
     */
    private fun topOf(level: BlockGetter, pos: BlockPos): Double {
        val shape = level.getBlockState(pos).getCollisionShape(level, pos)
        return if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y).coerceIn(0.0, 1.0)
    }

    /**
     * (N20) How deep, in blocks under the surface, V on the water may lower the keel of a hull of [freeboard]:
     * waterSinkDepthShare of it, and never nearer to it than waterSinkDeckGuard, so her deck never floods. NaN while
     * her freeboard is not known; 0 when the guard leaves nothing.
     */
    fun sinkCap(freeboard: Double): Double {
        if (freeboard.isNaN()) return Double.NaN
        val s = EurekaConfig.SERVER
        val share = freeboard * s.waterSinkDepthShare.coerceAtLeast(0.0)
        return min(share, freeboard - s.waterSinkDeckGuard.coerceAtLeast(0.0)).coerceAtLeast(0.0)
    }
}
