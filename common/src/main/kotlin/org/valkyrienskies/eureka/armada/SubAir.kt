package org.valkyrienskies.eureka.armada

import com.mojang.logging.LogUtils
import kotlin.math.ceil
import kotlin.math.floor
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaBlocks
import org.valkyrienskies.eureka.block.SubAirBlock
import org.valkyrienskies.mod.common.getShipsIntersecting
import org.valkyrienskies.mod.common.isBlockInShipyard

/**
 * The "dry interior" of a submarine or a boat: everything that decides whether a world position is shielded from
 * the ocean by a [org.valkyrienskies.eureka.block.SubAirBlock] or a
 * [org.valkyrienskies.eureka.block.HullAirBlock], plus the fill/clear passes that put those blocks into a ship.
 *
 * ## The coordinate problem this solves
 * A ship's blocks live in the SHIPYARD, but a player standing on that ship is at a WORLD position -- and when the
 * ship is underwater, that world position is ocean. Vanilla therefore has them swimming and drowning inside a dry
 * hull. [isShielded] closes the gap: it takes the world position, finds the ships containing it, transforms into
 * each ship's frame and asks what block is really there. Sub air means the hull, not the sea, wins.
 * [isShieldedWide] and [dryKindAt] ask the same of a cell a fitting stands in (a ladder, a slab, a door), which
 * holds no dry air of its own.
 *
 * Cost is kept off the common path by the CALLERS, not by caching here: every caller checks that water is
 * actually in play first (one or two block reads), so the ship lookup only happens for something that is about to
 * be treated as wet. Caching the answer per position would be wrong anyway -- a moving sub changes the answer for
 * a fixed world position every tick.
 */
object SubAir {

    private val LOGGER = LogUtils.getLogger()

    /** Half-extent of the probe box used to find ships around a point. Small: we want the ships containing it. */
    private const val PROBE = 0.001

    /**
     * Ceiling on the flood fill's working volume. A fill walks the ship's block AABB inflated by one, so this is
     * a cap on (w+2)(h+2)(d+2) -- roughly a 200-cube hull. Past that we refuse rather than freeze the server.
     */
    private const val MAX_FILL_CELLS = 8_000_000L

    /**
     * Is [block] one of the two dry airs: a submarine's sub air or a boat's hull air? Both keep the world's
     * water off whatever stands in them and out of sight. Only sub air makes a pressure hull ([hasAny]).
     */
    @JvmStatic
    fun isDryAir(block: Block): Boolean =
        block === EurekaBlocks.SUB_AIR.get() || block === EurekaBlocks.HULL_AIR.get()

    /**
     * Is [state] dry air that is doing its job? Sub air or hull air that has not been switched off: a hull going
     * down without a wheel keeps her dry air blocks but lets the sea in ([setFlooded]).
     */
    @JvmStatic
    fun isDry(state: BlockState): Boolean = isDryAir(state.block) && !state.getValue(SubAirBlock.FLOODED)

    /** Most cells one fixture walk may visit: the reach along a closed-in ladder well. */
    private const val FIXTURE_WALK_CELLS = 32

    /** A block that stands in its cell without filling it: not air, no fluid in it, collision shape not the cube. */
    private fun isFixture(level: Level, pos: BlockPos, state: BlockState): Boolean =
        !state.isAir && state.fluidState.isEmpty && !state.isCollisionShapeFullBlock(level, pos)

    /**
     * The dry air a shipyard cell counts as: its own, or for a fixture the dry air it stands in. Null = none.
     *
     * A ladder, a slab, a door or the wheel is a wall to the fill, so its cell never holds dry air, yet an eye or
     * a foot can be inside it. Such a cell counts as the dry air one of its six face neighbours holds. From the
     * cell asked about the walk also steps on through fixtures that touch it, and beyond those only through
     * fixtures with no open, wet cell beside them: a hatch over a ladder, a ladder well with walls all round.
     * Sub air wins over hull air. Plain air, dry air that is switched off, a cell with fluid in it, a full block
     * and a chunk that is not loaded never count, as the cell or as the neighbour.
     */
    @JvmStatic
    fun dryKindAt(level: Level, pos: BlockPos): Block? {
        if (!level.hasChunkAt(pos)) return null
        val own = level.getBlockState(pos)
        if (isDry(own)) return own.block
        if (!isFixture(level, pos, own)) return null

        val subAir = EurekaBlocks.SUB_AIR.get()
        val start = pos.immutable()
        val seen = HashSet<BlockPos>().apply { add(start) }
        val queue = ArrayDeque<BlockPos>().apply { addLast(start) }
        val cursor = BlockPos.MutableBlockPos()
        while (queue.isNotEmpty()) {
            val cell = queue.removeFirst()
            var hull: Block? = null
            var closedIn = true
            val onward = ArrayList<BlockPos>(6)
            for (face in FACES) {
                cursor.set(cell.x + face[0], cell.y + face[1], cell.z + face[2])
                // Never read: on the server a read would load the chunk.
                if (!level.hasChunkAt(cursor)) {
                    closedIn = false
                    continue
                }
                val state = level.getBlockState(cursor)
                if (isDry(state)) {
                    if (state.block === subAir) return subAir
                    hull = state.block
                } else if (isFixture(level, cursor, state)) {
                    onward.add(cursor.immutable())
                } else if (state.isAir || !state.fluidState.isEmpty) {
                    closedIn = false // open and not dry
                } // else a full block: a wall
            }
            if (hull != null) return hull
            if (cell == start || closedIn) {
                for (next in onward) {
                    if (seen.size >= FIXTURE_WALK_CELLS) break
                    if (seen.add(next)) queue.addLast(next)
                }
            }
        }
        return null
    }

    /** True when [x],[y],[z] (WORLD coordinates) sits inside some ship's sub air or hull air. */
    fun isShielded(level: Level, x: Double, y: Double, z: Double): Boolean {
        // Already in ship space (an entity teleported into the shipyard); read straight through.
        if (level.isBlockInShipyard(x, y, z)) {
            return isDryAirAt(level, BlockPos.containing(x, y, z))
        }
        val probe = AABB(x - PROBE, y - PROBE, z - PROBE, x + PROBE, y + PROBE, z + PROBE)
        for (ship in level.getShipsIntersecting(probe)) {
            val inShip = ship.worldToShip.transformPosition(Vector3d(x, y, z), Vector3d())
            if (isDryAirAt(level, BlockPos.containing(inShip.x, inShip.y, inShip.z))) return true
        }
        return false
    }

    /**
     * [isShielded] with the wider cell test of [dryKindAt]: true as well when the point is in the cell of a
     * fitting that stands in dry air. On its own it would also keep a swimmer dry who has one point in a cell of
     * the hull's skin from outside, so callers that decide what is wet ask it for every point they test, or for
     * things that only have to look right (particles).
     */
    @JvmStatic
    fun isShieldedWide(level: Level, x: Double, y: Double, z: Double): Boolean {
        if (level.isBlockInShipyard(x, y, z)) {
            return dryKindAt(level, BlockPos.containing(x, y, z)) != null
        }
        val probe = AABB(x - PROBE, y - PROBE, z - PROBE, x + PROBE, y + PROBE, z + PROBE)
        for (ship in level.getShipsIntersecting(probe)) {
            val inShip = ship.worldToShip.transformPosition(Vector3d(x, y, z), Vector3d())
            if (dryKindAt(level, BlockPos.containing(inShip.x, inShip.y, inShip.z)) != null) return true
        }
        return false
    }

    /**
     * Read a shipyard position without ever loading a chunk. A ship whose chunks are loaded always answers; an
     * unloaded one reads as "not dry air", which is the safe direction -- it just means no shielding, never a
     * chunk generated under a moving hull.
     */
    private fun isDryAirAt(level: Level, pos: BlockPos): Boolean {
        if (!level.hasChunkAt(pos)) return false
        return isDry(level.getBlockState(pos))
    }

    /**
     * Outcome of a fill/clear pass: how many blocks changed, how many sub air blocks were already there (a
     * re-assembled hull keeps its fill, so a second pass changes nothing and must still count as dry), or why
     * nothing happened.
     */
    class FillResult(val changed: Int, val present: Int, val error: String?) {
        /** The hull has sub air in it after this pass. */
        val dry: Boolean get() = changed + present > 0
    }

    /**
     * Which air a fill claims.
     *
     * [ENCLOSED] is the pure submarine rule: only air the outside cannot reach at all. [ALL] is the blunt one:
     * every air cell inside the ship's block AABB, sealed or not. [WATERLINE] is what every assembly runs:
     * the outside is flooded in from around the hull as two separate things -- AIR above the waterline and
     * WATER below it -- and neither may cross that line. Air the water cannot reach without climbing above
     * the surface, and the air cannot reach without diving below it, is the pocket.
     *
     * The distinction is not academic. Measured on `dolman-texture-nuke` (2026-07-24): [ENCLOSED] claimed 31
     * cells where the ship's real interior is ~174, because the hull is open above -- the flood pours in through
     * the roof gaps and correctly reports that almost nothing is sealed. Ships built to sit keel-under with an
     * open deck are exactly the case this feature exists for. [WATERLINE] gets those right: the deck well
     * below the surface is reachable only over a gunwale that stands above it, so the water flood cannot get
     * in and the air flood stops at the surface. A sealed hull comes out identical to [ENCLOSED], an open boat
     * on the surface claims nothing on its deck (the air reaches it), and a diver beside a conning tower is
     * in water the flood reached from the side. With no water in the column the hull stands in -- a dry dock,
     * an airship -- it falls back to [ENCLOSED].
     */
    enum class FillMode { ENCLOSED, ALL, WATERLINE }

    /**
     * The fill every assembly runs ([fillHull]), with its verdict logged. Returns whether the hull is a
     * "pressure hull" -- has sub air -- which, with her helm's Submarine box (S15 box), is what lets her dive.
     * A boat's hull air never counts: it keeps her hold dry and that is all.
     */
    fun fillAtAssembly(level: ServerLevel, ship: LoadedServerShip, submarine: Boolean, cap: Int?): Boolean {
        val result = fillHull(level, ship, submarine, cap)
        val error = result.error
        if (error != null) {
            LOGGER.warn("Dry air fill skipped for {}: {}", ship.slug, error)
            return false
        }
        LOGGER.info(
            "Filled {} {} blocks in {} ({} already there)",
            result.changed, if (submarine) "sub air" else "hull air", ship.slug, result.present
        )
        return submarine && result.dry
    }

    /**
     * Fill [ship]'s dry interior the way an assembly does, from the shape of her hull alone ([HullScan]).
     *
     * A [submarine] gets sub air in every sealed room and nothing else: an open well on a submarine floods when
     * she dives. Any other hull gets hull air in every sealed room, whole, and in the open-topped space behind
     * her walls up to the layer [cap] (a shipyard Y, the layer her lowest wheel stands on): the hold under a
     * hatch, the bilge below a gunwale. Nothing open-topped above that layer is claimed, which keeps a deck
     * between bulwarks plain air; with no [cap] only the sealed rooms are.
     *
     * Any block is a wall, as for [fill]. Where she floats plays no part, so a boat that settles deeper later is
     * still dry up to her walls. A cell holding the other dry air is rewritten; dry air the walk does not claim
     * is left as it is.
     */
    fun fillHull(level: ServerLevel, ship: LoadedServerShip, submarine: Boolean, cap: Int?): FillResult {
        val aabb = ship.shipAABB ?: return FillResult(0, 0, "That ship has no blocks.")
        val minX = aabb.minX() - 1
        val minY = aabb.minY() - 1
        val minZ = aabb.minZ() - 1
        val spanX = aabb.maxX() - minX + 2
        val spanY = aabb.maxY() - minY + 2
        val spanZ = aabb.maxZ() - minZ + 2

        val cells = spanX.toLong() * spanY.toLong() * spanZ.toLong()
        if (cells > MAX_FILL_CELLS) {
            return FillResult(0, 0, "That ship is too big to fill ($cells cells, limit $MAX_FILL_CELLS).")
        }

        fun index(x: Int, y: Int, z: Int) =
            ((x - minX) * spanY + (y - minY)) * spanZ + (z - minZ)

        // The one-cell shell around her block box is left open: that is where the sea comes from.
        val cursor = BlockPos.MutableBlockPos()
        val open = BooleanArray(cells.toInt()) { true }
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    cursor.set(x, y, z)
                    // Never generated = empty shipyard = air.
                    if (level.hasChunkAt(cursor) && !level.getBlockState(cursor).isAir) open[index(x, y, z)] = false
                }
            }
        }
        val kind = HullScan.sweep(spanX, spanY, spanZ, open)

        val target = if (submarine) EurekaBlocks.SUB_AIR.get() else EurekaBlocks.HULL_AIR.get()
        val dryAir = target.defaultBlockState()
        var changed = 0
        var present = 0
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    val claimed = when (kind[index(x, y, z)]) {
                        HullScan.SEALED -> true
                        HullScan.WELL -> !submarine && cap != null && y <= cap
                        else -> false
                    }
                    if (!claimed) continue
                    cursor.set(x, y, z)
                    if (!level.hasChunkAt(cursor)) continue
                    val state = level.getBlockState(cursor)
                    if (state.block === target) {
                        present++
                        continue
                    }
                    if (!state.isAir) continue
                    // Counted only when the write took: a chunk section holding nothing but air refuses an air
                    // state, dry air included, and the log should not call that cell filled.
                    if (level.setBlock(cursor.immutable(), dryAir, Block.UPDATE_CLIENTS)) changed++
                }
            }
        }
        return FillResult(changed, present, null)
    }

    /**
     * Does [ship] carry any sub air at all? One walk of its block box, stopping at the first hit -- for hulls
     * filled before the pressure-hull flag existed, or by the command, so the flag can be read off the blocks.
     */
    fun hasAny(level: ServerLevel, ship: LoadedServerShip): Boolean {
        val aabb = ship.shipAABB ?: return false
        val subAir = EurekaBlocks.SUB_AIR.get()
        val cursor = BlockPos.MutableBlockPos()
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    cursor.set(x, y, z)
                    if (!level.hasChunkAt(cursor)) continue
                    if (level.getBlockState(cursor).block === subAir) return true
                }
            }
        }
        return false
    }

    /**
     * Fill [ship]'s enclosed air with sub air.
     *
     * Interior is found by elimination rather than by seeding inside: flood the air INWARD from a one-block shell
     * around the ship's block AABB, and whatever air the flood never reaches is enclosed. That needs no guess at
     * where "inside" is, handles several separate compartments in one pass, and can't leak through a hull that is
     * genuinely sealed. See [FillMode] for what [WATERLINE] adds to the walk.
     *
     * Writes with [Block.UPDATE_CLIENTS] only: clients need these blocks (the camera check runs client-side), but
     * air replacing air changes no light and needs no neighbour updates, so a fill can't cascade.
     */
    fun fill(level: ServerLevel, ship: LoadedServerShip, mode: FillMode): FillResult {
        val aabb = ship.shipAABB ?: return FillResult(0, 0, "That ship has no blocks.")
        val minX = aabb.minX() - 1
        val minY = aabb.minY() - 1
        val minZ = aabb.minZ() - 1
        val maxX = aabb.maxX() + 1
        val maxY = aabb.maxY() + 1
        val maxZ = aabb.maxZ() + 1
        val spanX = maxX - minX + 1
        val spanY = maxY - minY + 1
        val spanZ = maxZ - minZ + 1

        val cells = spanX.toLong() * spanY.toLong() * spanZ.toLong()
        if (cells > MAX_FILL_CELLS) {
            return FillResult(0, 0, "That ship is too big to fill ($cells cells, limit $MAX_FILL_CELLS).")
        }

        // The waterline, in WORLD Y, when the walk is to respect one. Null means a plain enclosure walk.
        val waterline: Double? = if (mode == FillMode.WATERLINE) findWaterline(level, ship) else null
        val shipToWorld = ship.transform.shipToWorld
        val probe = Vector3d()

        fun index(x: Int, y: Int, z: Int) =
            ((x - minX) * spanY + (y - minY)) * spanZ + (z - minZ)

        val cursor = BlockPos.MutableBlockPos()
        fun isAirAt(x: Int, y: Int, z: Int): Boolean {
            cursor.set(x, y, z)
            if (!level.hasChunkAt(cursor)) return true // never generated = empty shipyard = air
            return level.getBlockState(cursor).isAir
        }

        // Which side of the waterline a cell's CENTRE sits on, in the world. Ships rotate, so this goes
        // through the transform rather than comparing shipyard Y.
        fun aboveWater(x: Int, y: Int, z: Int): Boolean {
            val line = waterline ?: return false
            shipToWorld.transformPosition(x + 0.5, y + 0.5, z + 0.5, probe)
            return probe.y >= line
        }

        // Flood the shell inward. Reached air is outside the hull; everything else that is air is enclosed.
        // ALL skips the flood entirely -- nothing is "outside", so every air cell in the AABB is claimed.
        // With a waterline, a step is only allowed between cells on the SAME side of it: the air outside
        // cannot dive, the water outside cannot climb.
        val outside = BooleanArray(cells.toInt())
        val above = BooleanArray(cells.toInt())
        val queue = ArrayDeque<Int>()
        if (mode != FillMode.ALL) {
            fun seed(x: Int, y: Int, z: Int) {
                val i = index(x, y, z)
                if (outside[i] || !isAirAt(x, y, z)) return
                outside[i] = true
                above[i] = aboveWater(x, y, z)
                queue.addLast(i)
            }
            for (x in minX..maxX) for (y in minY..maxY) {
                seed(x, y, minZ); seed(x, y, maxZ)
            }
            for (x in minX..maxX) for (z in minZ..maxZ) {
                seed(x, minY, z); seed(x, maxY, z)
            }
            for (y in minY..maxY) for (z in minZ..maxZ) {
                seed(minX, y, z); seed(maxX, y, z)
            }

            while (queue.isNotEmpty()) {
                val i = queue.removeFirst()
                val z = minZ + i % spanZ
                val y = minY + (i / spanZ) % spanY
                val x = minX + i / (spanZ * spanY)
                val side = above[i]
                for (face in FACES) {
                    val nx = x + face[0]
                    val ny = y + face[1]
                    val nz = z + face[2]
                    if (nx < minX || nx > maxX || ny < minY || ny > maxY || nz < minZ || nz > maxZ) continue
                    val ni = index(nx, ny, nz)
                    if (outside[ni] || !isAirAt(nx, ny, nz)) continue
                    val nSide = aboveWater(nx, ny, nz)
                    if (waterline != null && nSide != side) continue
                    outside[ni] = true
                    above[ni] = nSide
                    queue.addLast(ni)
                }
            }
        }

        val subAir = EurekaBlocks.SUB_AIR.get().defaultBlockState()
        var changed = 0
        var present = 0
        // Only the ship's own AABB, not the shell -- the shell is by definition outside.
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    if (outside[index(x, y, z)]) continue
                    cursor.set(x, y, z)
                    if (!level.hasChunkAt(cursor)) continue
                    val state = level.getBlockState(cursor)
                    if (state.block === EurekaBlocks.SUB_AIR.get()) {
                        present++
                        continue
                    }
                    if (!state.isAir) continue
                    // Counted only when the write took (see fillHull).
                    if (level.setBlock(cursor.immutable(), subAir, Block.UPDATE_CLIENTS)) changed++
                }
            }
        }
        return FillResult(changed, present, null)
    }

    /**
     * The surface of the water the hull stands in, as a world Y, or null when there is none. Read off the WORLD
     * columns at the middle and corners of the ship's world box, top down, taking the highest surface found: a
     * ship's own blocks are in the shipyard, so this only ever sees the sea (or the lake) around it.
     */
    private fun findWaterline(level: ServerLevel, ship: LoadedServerShip): Double? {
        val box = ship.worldAABB
        val top = ceil(box.maxY()).toInt() + 1
        val bottom = floor(box.minY()).toInt() - 1
        val xs = intArrayOf(
            floor((box.minX() + box.maxX()) * 0.5).toInt(), floor(box.minX()).toInt(), floor(box.maxX()).toInt()
        )
        val zs = intArrayOf(
            floor((box.minZ() + box.maxZ()) * 0.5).toInt(), floor(box.minZ()).toInt(), floor(box.maxZ()).toInt()
        )
        val pos = BlockPos.MutableBlockPos()
        var best: Double? = null
        for (x in xs) for (z in zs) {
            var y = top
            while (y >= bottom) {
                pos.set(x, y, z)
                if (level.hasChunkAt(pos)) {
                    val fluid = level.getFluidState(pos)
                    if (fluid.`is`(FluidTags.WATER)) {
                        val surface = y + fluid.getHeight(level, pos).toDouble()
                        if (best == null || surface > best) best = surface
                        break
                    }
                }
                y--
            }
        }
        return best
    }

    /**
     * Put [ship]'s sub air and hull air back to plain air. Used by the command, and before anything that takes
     * the hull away (disassembly, scuttling, bottling, salvage), since neither is a block VS2 moves or removes.
     */
    fun clear(level: ServerLevel, ship: LoadedServerShip): FillResult {
        val aabb = ship.shipAABB ?: return FillResult(0, 0, "That ship has no blocks.")
        val air = Blocks.AIR.defaultBlockState()
        val cursor = BlockPos.MutableBlockPos()
        var changed = 0
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    cursor.set(x, y, z)
                    if (!level.hasChunkAt(cursor)) continue
                    if (!isDryAir(level.getBlockState(cursor).block)) continue
                    if (level.setBlock(cursor.immutable(), air, Block.UPDATE_CLIENTS)) changed++
                }
            }
        }
        return FillResult(changed, 0, null)
    }

    /**
     * Let the sea into [ship]'s dry air, or shut it out again. Every sub air and hull air block stays where it is
     * and only changes state, so a hull that gets a wheel back before she is lost is dry exactly where she was.
     * Returns how many blocks changed.
     */
    fun setFlooded(level: ServerLevel, ship: LoadedServerShip, flooded: Boolean): Int {
        val aabb = ship.shipAABB ?: return 0
        val cursor = BlockPos.MutableBlockPos()
        var changed = 0
        for (x in aabb.minX()..aabb.maxX()) {
            for (y in aabb.minY()..aabb.maxY()) {
                for (z in aabb.minZ()..aabb.maxZ()) {
                    cursor.set(x, y, z)
                    if (!level.hasChunkAt(cursor)) continue
                    val state = level.getBlockState(cursor)
                    if (!isDryAir(state.block) || state.getValue(SubAirBlock.FLOODED) == flooded) continue
                    if (level.setBlock(
                            cursor.immutable(), state.setValue(SubAirBlock.FLOODED, flooded), Block.UPDATE_CLIENTS
                        )
                    ) {
                        changed++
                    }
                }
            }
        }
        return changed
    }

    private val FACES = arrayOf(
        intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0),
        intArrayOf(0, 1, 0), intArrayOf(0, -1, 0),
        intArrayOf(0, 0, 1), intArrayOf(0, 0, -1)
    )
}
