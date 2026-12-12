package org.valkyrienskies.eureka.armada

/**
 * Which air inside a hull the sea cannot reach: the walk behind [SubAir.fillHull], kept free of Minecraft types so
 * it can be run on a plain grid.
 *
 * The grid is the ship's block box with one extra cell on every side, and that outer shell is the outside. Water
 * is raised around the hull one layer at a time. At each height it floods in from the shell through every open
 * cell at or below that height: sideways, down, and back up as far as its own level, the way water finds its way
 * through a hull. A cell still dry when its own layer goes under is behind the hull's walls, because the water
 * has to climb over something higher to get to it. That is an open boat's hold as much as a sealed cabin, and it
 * is nothing at all on a raft, which has no walls to climb over.
 *
 * One walk gives two answers:
 *  - [WELL]: dry when its own layer went under, and reached only once the water stood higher. Open-topped space
 *    behind walls: a hold under a hatch, the bilge below a gunwale.
 *  - [SEALED]: never reached, even with the whole hull under.
 *
 * Steps go across faces only, so two blocks meeting on an edge close the gap between them, as they do to the eye.
 * A hole in the bottom is a way in at its own height, so the space above it is not a well.
 */
object HullScan {

    /** The sea reaches this cell at its own height, or a block stands in it. */
    const val OUTSIDE: Byte = 0

    /** Behind walls, open above: the sea only gets in by rising over them. */
    const val WELL: Byte = 1

    /** The sea never gets in. */
    const val SEALED: Byte = 2

    /**
     * [open] holds one flag per cell of a [spanX] x [spanY] x [spanZ] grid, indexed `(x * spanY + y) * spanZ + z`
     * with y up: true where water can pass, false where a block stands. Returns [OUTSIDE], [WELL] or [SEALED] for
     * every cell. The grid's outer layer of cells is the outside the water comes from.
     */
    fun sweep(spanX: Int, spanY: Int, spanZ: Int, open: BooleanArray): ByteArray {
        val cells = spanX * spanY * spanZ
        val stepX = spanY * spanZ
        val kind = ByteArray(cells)
        val reached = BooleanArray(cells)
        // Every cell goes on the stack once at most.
        val stack = IntArray(cells)
        var top = 0
        // Cells of the next layer up with water already standing under them, waiting for it to rise. One per
        // column at most: only the cell directly below can put a cell here.
        var waiting = IntArray(spanX * spanZ)
        var waitingCount = 0
        var rising = IntArray(spanX * spanZ)

        for (level in 0 until spanY) {
            val risingCount = waitingCount
            val swap = rising
            rising = waiting
            waiting = swap
            waitingCount = 0
            for (k in 0 until risingCount) {
                val i = rising[k]
                if (!reached[i]) {
                    reached[i] = true
                    stack[top++] = i
                }
            }

            // The shell at this height: its four sides, and the whole layer at the very bottom and top.
            val wholeLayer = level == 0 || level == spanY - 1
            for (x in 0 until spanX) {
                val edgeX = x == 0 || x == spanX - 1
                for (z in 0 until spanZ) {
                    if (!wholeLayer && !edgeX && z != 0 && z != spanZ - 1) continue
                    val i = (x * spanY + level) * spanZ + z
                    if (open[i] && !reached[i]) {
                        reached[i] = true
                        stack[top++] = i
                    }
                }
            }

            while (top > 0) {
                val i = stack[--top]
                val z = i % spanZ
                val y = (i / spanZ) % spanY
                val x = i / stepX
                if (x > 0) {
                    val n = i - stepX
                    if (open[n] && !reached[n]) { reached[n] = true; stack[top++] = n }
                }
                if (x < spanX - 1) {
                    val n = i + stepX
                    if (open[n] && !reached[n]) { reached[n] = true; stack[top++] = n }
                }
                if (z > 0) {
                    val n = i - 1
                    if (open[n] && !reached[n]) { reached[n] = true; stack[top++] = n }
                }
                if (z < spanZ - 1) {
                    val n = i + 1
                    if (open[n] && !reached[n]) { reached[n] = true; stack[top++] = n }
                }
                if (y > 0) {
                    val n = i - spanZ
                    if (open[n] && !reached[n]) { reached[n] = true; stack[top++] = n }
                }
                if (y < spanY - 1) {
                    val n = i + spanZ
                    if (open[n] && !reached[n]) {
                        if (y < level) {
                            reached[n] = true
                            stack[top++] = n
                        } else {
                            // The water stands at this cell's top and no higher yet.
                            waiting[waitingCount++] = n
                        }
                    }
                }
            }

            // Whatever of this layer is still dry has walls between it and the sea.
            for (x in 0 until spanX) {
                val row = (x * spanY + level) * spanZ
                for (z in 0 until spanZ) {
                    val i = row + z
                    if (open[i] && !reached[i]) kind[i] = WELL
                }
            }
        }

        for (i in 0 until cells) {
            if (open[i] && !reached[i]) kind[i] = SEALED
        }
        return kind
    }
}
