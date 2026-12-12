package org.valkyrienskies.eureka.armada

import kotlin.math.max
import kotlin.math.min

/**
 * (N41) A submarine's clarity sphere, as the two numbers vanilla's water fog takes: where the fog starts and where it
 * is full, in blocks from the camera. Plain arithmetic with no Minecraft in it, so the fog hooks of both trees share
 * it; fabric's SubFogClient picks the ship, measures her and writes the result into the fog.
 *
 * The sphere is centred on the middle of her sub air -- the mean of all its cells, every pocket counted, which is
 * where her crew is, and stays low in a sub whose tower stands well above her pocket -- and reaches the farthest
 * corner of her block box from there plus 16 blocks for each clarity chunk (submarineFogClarityChunks). The sea in
 * it is thinner than outside: a strength of s% at a point means a block standing there is fogged s% as much as the
 * same block in the plain sea at the same distance. The plain sea is the sub fog's own start and end
 * (submarineFogStart / submarineFogEnd), the look from inside a sub before the sphere. The strength runs in a
 * straight line from the centre's (submarineFogCenterStrength) to the edge's (submarineFogEdgeStrength), and past
 * the edge the sea is plain again. The edge is never clearer than the centre: an edge strength below the centre's
 * counts as the centre's, as a fog that thins outwards is not one vanilla's start and end can follow.
 *
 * Vanilla fogs by the distance from the camera alone, so the sphere is read along one ray: from the camera straight
 * away from the centre, where the sea thickens fastest. A block d out along it stands x = c + d from the centre
 * (c is the camera's own distance from it) and is wanted fogged f(d) = rho(x) * L(d), where rho(x) =
 * sc + (se - sc) x / R inside the sphere and 1 outside it, and L is the plain sea's fog as the shader draws it:
 * 1.21.11 fades linearly from the plain start to the plain end, 1.21.1 smoothsteps. Vanilla draws one start and one
 * end, which cannot follow f, so [fit] starts the fog where the plain sea's starts and fits the end alone by least
 * squares ([fitEnd]). The end never comes nearer than the plain sea's, so no block is fogged more than in the plain
 * sea, and never goes farther than the plain fog's own length past the sphere's edge, so what lies beyond that stays
 * hidden (her interior and the render distance's cap aside, see [limit]); with the strength at 100 throughout the
 * fit hands the plain start and end back. A strength per point, not the sea's thickness added up along the ray:
 * added up, the plain sea's 38 blocks of fog are spent halfway out at the defaults, and even a 2048-chunk sphere
 * would end the view under 500 blocks out.
 *
 * From inside her pocket the start is held past the farthest of her sub air (the camera's distance from the centre
 * plus [fit]'s interiorReach), so nothing of her own interior is fogged, even where that takes the end past the
 * render distance's cap ([limit]). At 0 clarity chunks there is no sphere: the plain start and end, the start still
 * held past her interior from inside her pocket.
 */
object SubFogSphere {

    /** The most clarity chunks a sphere takes; the command's cap too. */
    const val MAX_CLARITY_CHUNKS = 2048

    /** Blocks the sphere reaches past her hull for each clarity chunk. */
    private const val BLOCKS_PER_CHUNK = 16.0

    /** Points along the fog's ramp that [slope] reads. */
    private const val FIT_SAMPLES = 48

    /** Bisection steps for the end, at most: 2^-40 of a 2048-chunk sphere's range is far under a block. */
    private const val FIT_STEPS = 40

    /** The bisection stops once the end is known to this, in blocks. */
    private const val FIT_TOLERANCE = 1.0 / 1024.0

    /**
     * The least the end stands past the start, in blocks, but for an end [limit] holds just short of the cap's edge,
     * which still stands more than a block past the start. Voxy (1.21.1 and 1.21.11 alike) draws its distant terrain
     * with no fog at all when the fog it copies spans a block or less, so an end her interior set a block past the
     * start, out past the render distance, left her LODs bare.
     */
    private const val MIN_SPAN = 2.0

    /**
     * The least room an end held short of the cap's edge ([limit]) leaves between its start and the edge. The span
     * is this less [EDGE_MARGIN]: over a block, so Voxy's fog stays on, with nearly half a block to spare.
     */
    private const val SHORT_SPAN = 1.5

    /**
     * How far short of the cap's edge ([limit]) such an end is held. A 64th of a block outlasts a float's rounding at
     * any cap under 2^17 blocks, so the end Voxy reads stays short of the edge too.
     */
    private const val EDGE_MARGIN = 1.0 / 64.0

    /** The sphere's radius in blocks: her [hullReach] plus 16 blocks for each of [clarityChunks]. */
    @JvmStatic
    fun radius(hullReach: Double, clarityChunks: Int): Double =
        max(0.0, hullReach) + BLOCKS_PER_CHUNK * clarityChunks.coerceIn(0, MAX_CLARITY_CHUNKS)

    /**
     * The fog's start and end, in blocks from the camera, as [start, end, uncut end].
     *
     * [cameraDistance] is the camera's distance from the sphere's centre, [hullReach] the farthest corner of her
     * block box from it and [interiorReach] the farthest of her sub air cells from it plus one, all in blocks.
     * [clarityChunks], [centerStrength] and [edgeStrength] are the three settings (0 chunks: no sphere), and
     * [plainStart] / [plainEnd] the plain sea's fog. [cameraInPocket] holds the start past her interior; [maxEnd] is
     * the farthest the end may go (see [limit]; her interior wins over it), infinity for no cap. [smoothstep] is the
     * fog shader's shape: false where it fades linearly from start to end (1.21.11), true where it smoothsteps
     * (1.21.1). The third number is the end as it would be with no [maxEnd], so a caller can tell when the cap, and
     * not the sphere, set the end. Under the cap the end is the cap whenever the fit would go past it (her interior
     * near the cap aside, see [limit]), and the start stays the plain sea's (or her interior's): a start pushed out to
     * mimic the strengths inside a short view would leave the near sea clearer than any setting asks for.
     */
    @JvmStatic
    fun fit(
        cameraDistance: Double,
        hullReach: Double,
        interiorReach: Double,
        clarityChunks: Int,
        centerStrength: Double,
        edgeStrength: Double,
        plainStart: Double,
        plainEnd: Double,
        cameraInPocket: Boolean,
        maxEnd: Double,
        smoothstep: Boolean
    ): DoubleArray {
        val s0 = max(0.0, plainStart)
        val e0 = max(s0 + MIN_SPAN, plainEnd)
        val c = max(0.0, cameraDistance)
        val floor = if (cameraInPocket) c + max(0.0, interiorReach) else 0.0
        val chunks = clarityChunks.coerceIn(0, MAX_CLARITY_CHUNKS)
        val r = radius(hullReach, chunks)
        val sc = centerStrength.coerceIn(1.0, 100.0) / 100.0
        // Never clearer at the edge than at the centre: a fog that thins outwards is not one a single start and end
        // can follow, so an edge set lower reads as the centre's.
        val se = max(sc, edgeStrength.coerceIn(1.0, 100.0) / 100.0)
        var start = s0
        var end = e0
        // No sphere, the plain sea throughout (100 at the centre is 100 to the edge), or a camera outside the sphere,
        // whose ray out never meets it: the plain start and end, exactly.
        if (chunks > 0 && sc < 1.0 && c < r) {
            // The start does not hang on the strengths: then a murkier setting can only bring the end in.
            start = max(floor, s0)
            end = fitEnd(start, c, r, sc, se, s0, e0, smoothstep)
        }
        val out = DoubleArray(3)
        hold(start, end, maxEnd, floor, out)
        out[2] = max(end, max(start, floor) + MIN_SPAN)
        return out
    }

    /**
     * [start, end] with the end brought in to [maxEnd] when it lies past it and the start kept [MIN_SPAN] short of
     * that, then the start held at [startFloor] at least and the end [MIN_SPAN] past the start. Where nothing past
     * the render distance is drawn with this fog, a fog that ends beyond it leaves the world cut off bare at its edge,
     * and Voxy with its fog off draws its distant terrain bare once the fog ends at the render distance or past it
     * (unless Armada's hook fogs that terrain, once proven: N41 round 6, see SubFogClient); the fog hooks pass the
     * render distance less a block then, and on 1.21.11 Voxy's fog reach less a block where Voxy fogs that terrain
     * (see SubFogClient). [maxEnd] + 1 is the cap's edge: that render distance, or that reach.
     *
     * The floor is her interior's from inside her pocket (0 elsewhere) and wins over the cap: her own interior is
     * never fogged. A floor within a block of the cap would carry the end to the edge or past it, so while the floor
     * stands [SHORT_SPAN] or more inside the edge, an end that would come within [EDGE_MARGIN] of the edge is held
     * that short of it instead (the start no nearer the edge than [SHORT_SPAN]): a span of more than a block, which
     * Voxy needs to fog its terrain at all. Only a floor nearer the edge than that -- a long sub at a short render
     * distance -- takes the end to the edge or past it.
     */
    @JvmStatic
    fun limit(start: Double, end: Double, maxEnd: Double, startFloor: Double): DoubleArray {
        val out = DoubleArray(2)
        hold(start, end, maxEnd, startFloor, out)
        return out
    }

    /** [limit], into [out]'s first two places: [fit] hands back the one array. */
    private fun hold(start: Double, end: Double, maxEnd: Double, startFloor: Double, out: DoubleArray) {
        var s = start
        var e = end
        if (e > maxEnd) {
            e = max(MIN_SPAN, maxEnd)
            s = min(s, e - MIN_SPAN)
        }
        s = max(s, startFloor)
        e = max(e, s + MIN_SPAN)
        // Her interior near the cap took the end to its edge or nearly: held just short of the edge, as long as the
        // floor leaves the start room for a span over a block.
        val edge = maxEnd + 1.0
        if (e > edge - EDGE_MARGIN && startFloor <= edge - SHORT_SPAN) {
            s = min(s, edge - SHORT_SPAN)
            e = edge - EDGE_MARGIN
        }
        out[0] = s
        out[1] = e
    }

    /**
     * The end, with [start] fixed, whose fog comes nearest f along the ray: least squares, evenly over the distance
     * from the start to a plain fog's length past the sphere's edge (or past the plain end, if that is farther).
     * Past the end the fog drawn is full whatever the end, so the misfit's slope with the end comes from the ramp
     * alone ([slope]), and that only grows with the end, as f only grows along the ray. So the misfit has a single
     * dip, and a bisection on the slope finds it: a bounded number of steps, nothing allocated. A search of the misfit
     * itself, read at fixed points, finds false dips where the end passes a point. The end stays between the plain
     * sea's end and that last distance; the cap is [fit]'s.
     */
    private fun fitEnd(
        start: Double, c: Double, r: Double, sc: Double, se: Double, s0: Double, e0: Double, smoothstep: Boolean
    ): Double {
        val far = max(r - c, e0) + (e0 - s0)
        val near = max(start + MIN_SPAN, e0)
        if (far <= near || slope(near, start, c, r, sc, se, s0, e0, smoothstep) >= 0.0) {
            return near
        }
        if (slope(far, start, c, r, sc, se, s0, e0, smoothstep) <= 0.0) {
            return far
        }
        var a = near
        var b = far
        var step = 0
        while (step < FIT_STEPS && b - a > FIT_TOLERANCE) {
            val mid = 0.5 * (a + b)
            if (slope(mid, start, c, r, sc, se, s0, e0, smoothstep) < 0.0) {
                a = mid
            } else {
                b = mid
            }
            step++
        }
        return 0.5 * (a + b)
    }

    /**
     * The misfit's slope with the end at [end], over a positive factor: along the ramp from [start] to [end], at
     * [FIT_SAMPLES] evenly spaced points, the fog wanted less the fog drawn, each weighted by how much moving the end
     * moves the drawn fog there. Below 0 the end should go out, above 0 come in.
     */
    private fun slope(
        end: Double, start: Double, c: Double, r: Double, sc: Double, se: Double, s0: Double, e0: Double,
        smoothstep: Boolean
    ): Double {
        var sum = 0.0
        for (i in 0 until FIT_SAMPLES) {
            val t = (i + 0.5) / FIT_SAMPLES
            val d = start + (end - start) * t
            val x = c + d
            val rho = if (x < r) sc + (se - sc) * x / r else 1.0
            val wanted = rho * shape((d - s0) / (e0 - s0), smoothstep)
            // d(drawn)/d(end) is -t * shape'(t) / (end - start); the common factor is left out.
            val weight = if (smoothstep) 6.0 * t * t * (1.0 - t) else t
            sum += (wanted - shape(t, smoothstep)) * weight
        }
        return sum
    }

    /** The shader's fog the fraction [t] of the way from its start to its end, held to 0..1. */
    private fun shape(t: Double, smoothstep: Boolean): Double {
        val u = min(1.0, max(0.0, t))
        return if (smoothstep) u * u * (3.0 - 2.0 * u) else u
    }
}
