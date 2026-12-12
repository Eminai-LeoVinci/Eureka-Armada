package org.valkyrienskies.eureka.armada

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.BlockTags
import net.minecraft.tags.TagKey
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.StainedGlassPaneBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.min

/**
 * (S15 box) The seal check a submarine passes at assembly (ShipHelmBlockEntity.assemble): is the space her pilot
 * steers from shut off from the outside, and if not, how many openings are there to close?
 *
 * ## The pilot's space
 * The seat cell in front of the wheel and the cell above it, where the pilot sits, and the wheel's own cell. The
 * wheel is no full block, so it seals nothing, and it cannot be filled without moving it: counting it as the
 * pilot's makes a wheel set into the outer wall ask for the cell behind it, which is the one a player can fill.
 * None of the three is ever counted as an opening.
 *
 * VS2 seats the pilot with his eyes about a block over the seat cell's floor (ShipHelmBlockEntity.spawnSeat, less
 * the 0.6 a player rides below his seat), so in the cell above it whatever the seat is made of. A hull block that
 * seals the seat cell (a full block for a stool) stays part of the seal, and the pilot is checked through the cells
 * left open. One that seals the head cell leaves no room for his head -- a wheel facing its own wall, a ceiling one
 * block over the seat -- and the check says so ([Result.noRoom]) rather than count openings behind a solid block.
 *
 * ## What seals a cell (the owner's rule, 12-08)
 * A block of the hull being assembled whose collision shape is the whole block, or a door, a trapdoor (open or
 * shut, either half) or a glass pane, plain or stained. Everything else is open: air, sub air, water, and any
 * block that leaves part of its cell empty -- levers, buttons, torches, lightning rods, carpets, pots, beds,
 * signs, slabs, stairs, fences, walls, chains, iron bars, chests, the wheel itself. Entities (item frames,
 * paintings) never seal: they are not blocks. Only the hull's own blocks count: a dock wall, the seabed or a patch
 * of terrain the assembly leaves behind stays in the world when she leaves, so its cell is open.
 *
 * ## The count
 * The fewest open cells that would have to be filled to cut the pilot's space off from the outside: a minimum
 * vertex cut, so two holes into a closet with one door out read as one. The grid is the hull's box and the pilot's
 * space, two cells larger all round: the first ring is open cells that could be filled (a block set on the outside
 * of the hull), the second is the outside. Found as a maximum flow in which each open cell carries one unit, the
 * pilot's space is the source and the outside the sink: every way out found is one more cell to fill (Menger).
 * Faces only: two blocks that meet along an edge close the gap between them, as they do to water and players.
 * The pilot's own open neighbours are always a cut, so the count never passes 13 for a real helm (11 on an open
 * deck); the search stops there, and at [MAX_OPENINGS].
 *
 * Tested on hand-made and random grids through a line-for-line JS mirror (S15 box build note).
 */
object SubSeal {
    /**
     * Past this many openings the count reads "64+". Never reached by a real helm (see above): it bounds the
     * search all the same.
     */
    const val MAX_OPENINGS = 64

    // Rings of cells round the hull's box: the first can be filled, the second is the outside.
    private const val MARGIN = 2

    // A grid past this many cells is refused rather than searched: a few bytes a cell, and a hull with this much
    // box for at most maxShipBlocks blocks is a frame, no submarine. The sub air fill stops at twice this. A search
    // near it with far openings takes about a quarter of a second, so the helm repeats a refusal for a second
    // rather than search again (SEAL_RECHECK_TICKS in ShipHelmBlockEntity.kt).
    private const val MAX_CELLS = 4_000_000L

    // What a cell is to the search.
    private const val OPEN: Byte = 0
    private const val SEALED: Byte = 1
    private const val PILOT: Byte = 2
    private const val OUTSIDE: Byte = 3

    // The flow's "no face", and the search's ways back to a state (see Flow).
    private const val NONE: Byte = -1
    private const val ZERO: Byte = 0
    private const val FROM_IN: Byte = 1
    private const val FROM_NEXT: Byte = 2
    private const val FROM_OUT: Byte = 7
    private const val CANCEL_IN = 0
    private const val CANCEL_OUT = 1
    private const val ADD_IN = 2
    private const val ADD_OUT = 3

    // The convention tag for glass panes, matched as well as vanilla's own panes in case a mod's are tagged. Plain
    // glass pane shares iron bars' class, so vanilla's are matched by the block and by StainedGlassPaneBlock.
    private val GLASS_PANES: TagKey<Block> =
        TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "glass_panes"))

    /**
     * What the check found: [openings] to close, 0 when sealed; [capped] when there are at least [MAX_OPENINGS];
     * [tooBig] when the hull's box was too large to search; [noRoom] when a block of hers fills the pilot's head
     * cell, so there was nothing to search from.
     */
    class Result(val openings: Int, val capped: Boolean, val tooBig: Boolean, val noRoom: Boolean = false) {
        val sealed: Boolean get() = !tooBig && !noRoom && openings == 0

        /** The chat line that refuses the assembly. */
        fun refusal(): Component {
            if (noRoom) {
                return Component.literal(
                    "There is no room for you at this helm: clear the block above the one in front of the wheel, " +
                        "where your head goes."
                )
            }
            if (tooBig) {
                return Component.literal(
                    "She is too big to check for a seal. Untick Submarine to assemble her as a boat."
                )
            }
            val count = if (capped) "$MAX_OPENINGS+" else openings.toString()
            val noun = if (!capped && openings == 1) "opening" else "openings"
            return Component.literal(
                "Not sealed for a submarine: you have $count $noun around the helm to close with full blocks, " +
                    "doors, trapdoors or glass panes."
            )
        }
    }

    /** Whether [state], a block of the hull at [pos], seals its cell (the owner's rule above). */
    fun seals(level: BlockGetter, pos: BlockPos, state: BlockState): Boolean {
        if (state.isAir) return false
        val block = state.block
        if (block is DoorBlock || block is TrapDoorBlock) return true
        if (state.`is`(BlockTags.DOORS) || state.`is`(BlockTags.TRAPDOORS)) return true
        if (block === Blocks.GLASS_PANE || block is StainedGlassPaneBlock || state.`is`(GLASS_PANES)) return true
        return state.isCollisionShapeFullBlock(level, pos)
    }

    /**
     * The check for a hull about to be assembled: [hull] its blocks, still standing in [level], [wheel] her helm's
     * cell and [seat] the cell in front of it, where the pilot sits; his head is in the cell above that.
     */
    fun check(level: BlockGetter, hull: Set<BlockPos>, wheel: BlockPos, seat: BlockPos): Result {
        val head = seat.above()
        // No room for the pilot's head: a block of hers would be in it (see "The pilot's space").
        if (head in hull && seals(level, head, level.getBlockState(head))) {
            return Result(0, capped = false, tooBig = false, noRoom = true)
        }
        val pilot = listOf(wheel, seat, head)
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        var maxZ = Int.MIN_VALUE
        for (cells in listOf(hull, pilot)) for (p in cells) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.z < minZ) minZ = p.z
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (p.z > maxZ) maxZ = p.z
        }
        val nx = maxX - minX + 1 + 2 * MARGIN
        val ny = maxY - minY + 1 + 2 * MARGIN
        val nz = maxZ - minZ + 1 + 2 * MARGIN
        if (nx.toLong() * ny * nz > MAX_CELLS) return Result(0, capped = false, tooBig = true)
        val ox = minX - MARGIN
        val oy = minY - MARGIN
        val oz = minZ - MARGIN
        fun at(x: Int, y: Int, z: Int) = (x * ny + y) * nz + z
        fun index(p: BlockPos) = at(p.x - ox, p.y - oy, p.z - oz)

        // Every cell starts OPEN; the hull's sealing blocks, the pilot's space and the outer ring are marked. A pilot
        // cell a hull block seals (a stool for a seat) stays SEALED: it is part of the seal. The head cell is open
        // (see above), so the pilot's space is never empty.
        val kind = ByteArray(nx * ny * nz)
        for (p in hull) if (seals(level, p, level.getBlockState(p))) kind[index(p)] = SEALED
        val pilots = pilot.map { index(it) }.filter { kind[it] != SEALED }.distinct().toIntArray()
        for (i in pilots) kind[i] = PILOT
        for (x in 0 until nx) for (y in 0 until ny) {
            kind[at(x, y, 0)] = OUTSIDE
            kind[at(x, y, nz - 1)] = OUTSIDE
        }
        for (x in 0 until nx) for (z in 0 until nz) {
            kind[at(x, 0, z)] = OUTSIDE
            kind[at(x, ny - 1, z)] = OUTSIDE
        }
        for (y in 0 until ny) for (z in 0 until nz) {
            kind[at(0, y, z)] = OUTSIDE
            kind[at(nx - 1, y, z)] = OUTSIDE
        }
        val n = minOpenings(ny, nz, kind, pilots, MAX_OPENINGS)
        return Result(n, capped = n >= MAX_OPENINGS, tooBig = false)
    }

    /**
     * The fewest OPEN cells of [kind] -- a grid [ny] by [nz] in its two inner axes, x major, its outermost ring
     * OUTSIDE -- to fill so that no path of face-adjacent cells leads from a PILOT cell ([pilots], by index) to an
     * OUTSIDE one: 0 when sealed, at most [cap].
     */
    fun minOpenings(ny: Int, nz: Int, kind: ByteArray, pilots: IntArray, cap: Int): Int {
        val step = intArrayOf(ny * nz, -ny * nz, nz, -nz, 1, -1)
        // The pilot's own open neighbours are a cut already, so the count never passes them: stop there rather
        // than run one more search to learn it. A pilot cell beside the outside could never be cut off at all
        // (the margin rules it out).
        val around = HashSet<Int>()
        for (s in pilots) for (f in 0 until 6) {
            val v = s + step[f]
            if (kind[v] == OUTSIDE) return cap
            if (kind[v] == OPEN) around.add(v)
        }
        val bound = min(cap, around.size)
        val flow = Flow(kind, ny, nz, pilots)
        var n = 0
        while (n < bound && flow.augment()) n++
        return n
    }

    /**
     * The flow the count is found by, over one grid. Each OPEN cell is two states, its in side and its out side,
     * joined by an edge that carries one unit; a cell's out side joins each open neighbour's in side, without limit.
     * An augmenting path may run back along an earlier one to reroute it, which is what makes the count the
     * minimum rather than the first set of holes found.
     */
    private class Flow(private val kind: ByteArray, ny: Int, nz: Int, private val pilots: IntArray) {
        // Index steps per face, in opposite pairs, so face xor 1 is the way back. Every cell the search stands on is
        // OPEN or PILOT, inside the OUTSIDE ring, so a step from it never leaves the grid.
        private val step = intArrayOf(ny * nz, -ny * nz, nz, -nz, 1, -1)

        // The flow: the face each cell's unit comes in by and goes out by, NONE when it carries none. A face toward
        // the pilot's space is the source, one toward the outside the sink.
        private val inFace = ByteArray(kind.size).also { it.fill(NONE) }
        private val outFace = ByteArray(kind.size).also { it.fill(NONE) }

        // A search's way back to each state, ZERO when not reached. An in side: 1 + the face it was entered by, or
        // FROM_OUT, back across its own unit. An out side: FROM_IN across the cell, or FROM_NEXT, back along its
        // unit from the cell that unit goes on to.
        private val backIn = ByteArray(kind.size)
        private val backOut = ByteArray(kind.size)
        private var queue = IntArray(256)
        private var tail = 0
        private var endCell = -1
        private var endFace = 0

        // What an augmenting path changes, noted while the way back is walked over the flow as it stood:
        // cell shl 5 or type shl 3 or face.
        private var changes = IntArray(64)
        private var count = 0

        /** Find one more way out and take it, or false when there is none left. */
        fun augment(): Boolean {
            if (!search()) return false
            count = 0
            note(ADD_OUT, endCell, endFace)
            var v = endCell
            var outSide = true
            while (true) {
                if (outSide) {
                    if (backOut[v] == FROM_IN) {
                        outSide = false
                        continue
                    }
                    // Back along v's own unit, which the path takes off it and off the cell it went to.
                    val w = v + step[outFace[v].toInt()]
                    note(CANCEL_OUT, v, 0)
                    note(CANCEL_IN, w, 0)
                    v = w
                    outSide = false
                } else {
                    val b = backIn[v]
                    if (b == FROM_OUT) {
                        outSide = true
                        continue
                    }
                    val f = b - 1
                    val u = v + step[f]
                    note(ADD_IN, v, f)
                    if (kind[u] == PILOT) break
                    note(ADD_OUT, u, f xor 1)
                    v = u
                    outSide = true
                }
            }
            // Cancellations first, so a cell the path reroutes ends with its new faces.
            for (i in 0 until count) {
                val c = changes[i]
                when ((c shr 3) and 3) {
                    CANCEL_IN -> inFace[c ushr 5] = NONE
                    CANCEL_OUT -> outFace[c ushr 5] = NONE
                }
            }
            for (i in 0 until count) {
                val c = changes[i]
                when ((c shr 3) and 3) {
                    ADD_IN -> inFace[c ushr 5] = (c and 7).toByte()
                    ADD_OUT -> outFace[c ushr 5] = (c and 7).toByte()
                }
            }
            return true
        }

        // Breadth-first from the pilot's space through what the flow leaves free, to the first cell beside the
        // outside. A state is a cell's index shl 1, plus 1 for its out side.
        private fun search(): Boolean {
            backIn.fill(ZERO)
            backOut.fill(ZERO)
            tail = 0
            for (s in pilots) for (f in 0 until 6) {
                val v = s + step[f]
                if (kind[v] == OPEN && backIn[v] == ZERO) {
                    backIn[v] = (1 + (f xor 1)).toByte()
                    push(v shl 1)
                }
            }
            var head = 0
            while (head < tail) {
                val state = queue[head++]
                val v = state ushr 1
                if ((state and 1) == 0) {
                    // An in side: across the cell if it carries nothing, else back along the unit coming in.
                    val f = inFace[v]
                    if (f == NONE) {
                        if (backOut[v] == ZERO) {
                            backOut[v] = FROM_IN
                            push(state or 1)
                        }
                    } else {
                        val p = v + step[f.toInt()]
                        if (kind[p] == OPEN && backOut[p] == ZERO) {
                            backOut[p] = FROM_NEXT
                            push((p shl 1) or 1)
                        }
                    }
                } else {
                    // An out side: into any open neighbour, out if one is the outside, or back across its own unit.
                    for (f in 0 until 6) {
                        val u = v + step[f]
                        val k = kind[u]
                        if (k == OUTSIDE) {
                            endCell = v
                            endFace = f
                            return true
                        }
                        if (k == OPEN && backIn[u] == ZERO) {
                            backIn[u] = (1 + (f xor 1)).toByte()
                            push(u shl 1)
                        }
                    }
                    if (inFace[v] != NONE && backIn[v] == ZERO) {
                        backIn[v] = FROM_OUT
                        push(v shl 1)
                    }
                }
            }
            return false
        }

        private fun push(state: Int) {
            if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
            queue[tail++] = state
        }

        private fun note(type: Int, cell: Int, face: Int) {
            if (count == changes.size) changes = changes.copyOf(changes.size * 2)
            changes[count++] = (cell shl 5) or (type shl 3) or face
        }
    }
}
