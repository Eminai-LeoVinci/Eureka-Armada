package org.valkyrienskies.eureka.ship

import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.mod.common.config.VSClientConfig
import org.valkyrienskies.mod.common.util.ShipInfluenceOrientation
import org.valkyrienskies.mod.util.logger
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The ship's influence border: the hull's box grown per face by VS2's `influenceExtend*` client config, with
 * Front/Back/Left/Right following the helm. Same box VS2's entity dragger carries airborne entities within.
 *
 * (0.1.4) With the client setting dynamicInfluence on (the default), each ship's border is sized by her length instead
 * of VS2's fixed 2 blocks ([dynamicExtend]). The configured faces still shift it: every face but the bottom becomes
 * `dynamic + (configured - 2)`, i.e. the configured value plus [faceShift]; the bottom keeps its configured value. The
 * VS2 port's own carry test and border wireframe follow the same number through MixinEntityDraggerDynamicInfluence and
 * MixinShipInfluenceBorderRenderer, so all three agree. Computed live from the ship's box on whichever side asks, so a
 * dedicated server (whose VS2 faces are always 2) and its clients agree too.
 */
object ShipInfluence {

    /** VS2's default face, in blocks: what a dynamic border replaces. */
    private const val BASE_EXTEND = 2.0

    /** The dynamic border's bounds, in blocks: a raft keeps VS2's 2, the biggest ship stops at 12. */
    private const val MIN_EXTEND = 2
    private const val MAX_EXTEND = 12

    private val logger by logger()

    @Volatile
    private var hookNoted = false

    /**
     * Whether the world point lies inside [ship]'s influence border. (0.1.4) [dynamic] false measures the configured
     * faces alone, without her length-sized [faceShift]: crew overboard asks that way, so a crewman thrown off is
     * fetched back once he is past VS2's 2 blocks, as in 0.1.3, however big the ship (owner, 12-16).
     */
    @JvmStatic
    @JvmOverloads
    fun insideBorder(ship: Ship, x: Double, y: Double, z: Double, dynamic: Boolean = true): Boolean {
        val box = ship.shipAABB ?: return false
        val lp = ship.worldToShip.transformPosition(x, y, z, Vector3d())
        val cfg = VSClientConfig.CLIENT
        // (0.1.4) The same per-ship shift the VS2 port's carry test gets (MixinEntityDraggerDynamicInfluence).
        val shift = if (dynamic) faceShift(ship) else 0.0
        val h = ShipInfluenceOrientation.horizontalExtents(
            ShipInfluenceOrientation.forwardFor(ship.id),
            cfg.influenceExtendFront + shift, cfg.influenceExtendBack + shift,
            cfg.influenceExtendLeft + shift, cfg.influenceExtendRight + shift
        )
        return lp.x >= box.minX() - h[0] && lp.x <= box.maxX() + h[1] &&
            lp.y >= box.minY() - cfg.influenceExtendBottom && lp.y <= box.maxY() + cfg.influenceExtendTop + shift &&
            lp.z >= box.minZ() - h[2] && lp.z <= box.maxZ() + h[3]
    }

    /**
     * (0.1.4) [ship]'s dynamic influence border, in whole blocks: `clamp(round(1.15 * sqrt(L) - 3.4), 2, 12)`, where L is
     * the longest horizontal side of her voxel box counted in blocks, `max(maxX + 1 - minX, maxZ + 1 - minZ)` (the same
     * `+1` ShipFootprint uses). Fitted to the owner's ratings of the ten pirate templates (12-16): small1-2 give 2, small3
     * 3, medium1 4, medium2-3 5, large2 6, large1 and large3 8, the Ashen Pearl 12. Read as steps of L: up to 26 gives 2,
     * 27-35 3, 36-47 4, 48-59 5, 60-74 6, 75-89 7, 90-107 8, 108-125 9, 126-146 10, 147-167 11, 168 and up 12.
     * Live from the box, so a ship that loses her bowsprit shrinks a little; each part of a welded armada is its own
     * VS2 ship and gets its own border. 2 for a ship with no box.
     */
    @JvmStatic
    fun dynamicExtend(ship: Ship): Double {
        val box = ship.shipAABB ?: return BASE_EXTEND
        val longest = max(box.maxX() + 1 - box.minX(), box.maxZ() + 1 - box.minZ()).coerceAtLeast(1)
        // The 1e-9 only matters at L = 36, the one step that lands exactly on x.5: in doubles 1.15 * 6 - 3.4 comes out
        // as 3.4999999999999996 and rounded to 3, not the formula's 4 (0.1.4 review). No other step moves.
        return (1.15 * sqrt(longest.toDouble()) - 3.4 + 1e-9).roundToInt().coerceIn(MIN_EXTEND, MAX_EXTEND).toDouble()
    }

    /**
     * (0.1.4) How far [ship]'s Front/Back/Left/Right/Top faces move out from their configured values: her
     * [dynamicExtend] less VS2's default 2, or 0 with dynamicInfluence off. Never negative.
     */
    @JvmStatic
    fun faceShift(ship: Ship): Double =
        if (EurekaConfig.CLIENT.dynamicInfluence) dynamicExtend(ship) - BASE_EXTEND else 0.0

    /** (0.1.4) MixinEntityDraggerDynamicInfluence's first call: one log line saying the VS2 hook is live. */
    @JvmStatic
    fun noteDraggerHook() {
        if (hookNoted) return
        hookNoted = true
        logger.info("Armada sizes each ship's influence border by her length (dynamicInfluence); VS2's carry test is hooked")
    }
}
