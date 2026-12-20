package org.valkyrienskies.eureka.ship

import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import org.joml.Vector3d
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Keeps you carried by a ship while you are in the air around it.
 *
 * VS2 carries an entity with a ship for 25 ticks after it last touched the ship. That is fine for a hop, but a
 * player who falls off a tall ship, glides with an elytra, or flies in creative leaves that window and is left
 * behind as the ship sails on. So before VS2 drags anything each tick ([beforeDrag], called from
 * MixinEntityDraggerInfluence), this adjusts the drag state VS2 keeps on each entity:
 *
 * - Standing on the hull keeps the carry alive outright, measured against the ship's raw box in ship space. VS2's
 *   own standing test misreads slabs, stairs, fences and deck edges, and dropped players standing on them.
 * - Standing or swimming OFF the hull (on shore, in world water) releases the carry at once.
 * - Airborne (falling, gliding, creative flight) inside the ship's influence border keeps the carry; leaving the
 *   border releases it at once. The border is the hull's box grown per face by the client config's
 *   `influenceExtend*` values, with Front/Back/Left/Right following the helm ([ShipInfluenceOrientation]).
 *
 * Only an entity VS2 already carries is touched: the carry is still only ever picked up by touching the ship.
 * The drag itself stays entirely VS2's; this only decides whether its window stays open.
 *
 * Our VS2 build did this inside its own entity dragger. It lives in Armada now so Armada runs on the official
 * release.
 *
 * (0.1.4) With the client setting dynamicInfluence on (the default), each ship's border is sized by her length instead
 * of the fixed 2 blocks ([dynamicExtend]). The configured faces still shift it: every face but the bottom becomes
 * `dynamic + (configured - 2)`, i.e. the configured value plus [faceShift]; the bottom keeps its configured value. The
 * carry test here and the fabric InfluenceBorder wireframe both read [insideBorder]'s numbers, so they agree. Computed
 * live from the ship's box on whichever side asks, so a dedicated server (whose faces default to 2) and its clients
 * agree too.
 */
object ShipInfluence {

    /**
     * Horizontal slack, in ship-space blocks, on the standing-on-hull test, so a bounding box that hangs over the
     * deck rim still reads as aboard. Always on, and deliberately not widened by the influence border.
     */
    private const val HULL_EDGE_MARGIN = 0.5

    /** The default face, in blocks: what a dynamic border replaces. */
    private const val BASE_EXTEND = 2.0

    /** The dynamic border's bounds, in blocks: a raft keeps the default 2, the biggest ship stops at 12. */
    private const val MIN_EXTEND = 2
    private const val MAX_EXTEND = 12

    @JvmStatic
    fun beforeDrag(entities: Iterable<Entity>) {
        for (entity in entities) {
            if (entity.isRemoved) continue
            val info = (entity as? IEntityDraggingInformationProvider)?.draggingInformation ?: continue
            var carriedShipId = info.lastShipStoodOn ?: continue

            val isGliding = (entity as? LivingEntity)?.isFallFlying == true
            val isFreefallingPlayer = entity is Player && !entity.onGround() && !entity.abilities.flying
            val isFlyingPlayer = entity is Player && entity.abilities.flying

            if (entity is Player) {
                val hullShip = entity.level().shipObjectWorld.allShips.getById(carriedShipId)
                val hull = hullShip?.shipAABB
                val onCarriedHull = if (hullShip != null && hull != null) {
                    // The player's position before this tick's carry is anchored to the ship's PREVIOUS transform,
                    // so measure it with that transform; the current one would slide a stern-stander backward by a
                    // tick of travel and drop them off a fast ship.
                    val wp = entity.position()
                    val lp = hullShip.prevTickTransform.worldToShip.transformPosition(wp.x, wp.y, wp.z, Vector3d())
                    lp.x >= hull.minX() - HULL_EDGE_MARGIN && lp.x <= hull.maxX() + 1.0 + HULL_EDGE_MARGIN &&
                        lp.z >= hull.minZ() - HULL_EDGE_MARGIN && lp.z <= hull.maxZ() + 1.0 + HULL_EDGE_MARGIN &&
                        lp.y >= hull.minY() - 1.0 && lp.y <= hull.maxY() + 2.0
                } else {
                    false
                }
                if (!onCarriedHull && (entity.onGround() || entity.isInWater)) {
                    // On shore or in world water: let go now.
                    release(info)
                    continue
                } else if (entity.onGround() && onCarriedHull) {
                    info.ticksSinceStoodOnShip = 0
                }
            }

            if (!(isGliding || isFreefallingPlayer || isFlyingPlayer)) continue
            val ship = entity.level().shipObjectWorld.allShips.getById(carriedShipId)
            val inside = ship != null && insideBorder(ship, entity.x, entity.y, entity.z)
            if (inside) {
                // Keep VS2's carry window open.
                info.ticksSinceStoodOnShip = 0
            } else {
                // Left the border: let go now, with nothing buffered to push them along afterwards.
                release(info)
            }
        }
    }

    /**
     * Is world position ([x], [y], [z]) inside [ship]'s influence border: its hull box grown per face by the
     * `influenceExtend*` config, Front/Back/Left/Right following the helm? False if the ship has no box yet.
     * (0.1.4) [dynamic] false measures the configured faces alone, without her length-sized [faceShift]: crew overboard
     * asks that way, so a crewman thrown off is fetched back once he is past the default 2 blocks, as in 0.1.3, however
     * big the ship (owner, 12-16).
     */
    @JvmStatic
    @JvmOverloads
    fun insideBorder(
        ship: org.valkyrienskies.core.api.ships.Ship, x: Double, y: Double, z: Double, dynamic: Boolean = true
    ): Boolean {
        val box = ship.shipAABB ?: return false
        val lp = ship.worldToShip.transformPosition(x, y, z, Vector3d())
        val cfg = EurekaConfig.CLIENT
        // (0.1.4) The per-ship shift of the dynamic border (the fabric InfluenceBorder wireframe draws the same).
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
    fun dynamicExtend(ship: org.valkyrienskies.core.api.ships.Ship): Double {
        val box = ship.shipAABB ?: return BASE_EXTEND
        val longest = max(box.maxX() + 1 - box.minX(), box.maxZ() + 1 - box.minZ()).coerceAtLeast(1)
        // The 1e-9 only matters at L = 36, the one step that lands exactly on x.5: in doubles 1.15 * 6 - 3.4 comes out
        // as 3.4999999999999996 and rounded to 3, not the formula's 4 (0.1.4 review). No other step moves.
        return (1.15 * sqrt(longest.toDouble()) - 3.4 + 1e-9).roundToInt().coerceIn(MIN_EXTEND, MAX_EXTEND).toDouble()
    }

    /**
     * (0.1.4) How far [ship]'s Front/Back/Left/Right/Top faces move out from their configured values: her
     * [dynamicExtend] less the default 2, or 0 with dynamicInfluence off. Never negative.
     */
    @JvmStatic
    fun faceShift(ship: org.valkyrienskies.core.api.ships.Ship): Double =
        if (EurekaConfig.CLIENT.dynamicInfluence) dynamicExtend(ship) - BASE_EXTEND else 0.0

    private fun release(info: org.valkyrienskies.mod.common.util.EntityDraggingInformation) {
        info.lastShipStoodOn = null
        info.addedMovementLastTick = Vector3d()
        info.addedYawRotLastTick = 0.0
    }
}
