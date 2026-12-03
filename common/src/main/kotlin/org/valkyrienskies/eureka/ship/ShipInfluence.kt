package org.valkyrienskies.eureka.ship

import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.mod.common.config.VSClientConfig
import org.valkyrienskies.mod.common.util.ShipInfluenceOrientation

/**
 * The ship's influence border: the hull's box grown per face by VS2's `influenceExtend*` client config, with
 * Front/Back/Left/Right following the helm. Same box VS2's entity dragger carries airborne entities within.
 */
object ShipInfluence {

    @JvmStatic
    fun insideBorder(ship: Ship, x: Double, y: Double, z: Double): Boolean {
        val box = ship.shipAABB ?: return false
        val lp = ship.worldToShip.transformPosition(x, y, z, Vector3d())
        val cfg = VSClientConfig.CLIENT
        val h = ShipInfluenceOrientation.horizontalExtents(
            ShipInfluenceOrientation.forwardFor(ship.id),
            cfg.influenceExtendFront, cfg.influenceExtendBack, cfg.influenceExtendLeft, cfg.influenceExtendRight
        )
        return lp.x >= box.minX() - h[0] && lp.x <= box.maxX() + h[1] &&
            lp.y >= box.minY() - cfg.influenceExtendBottom && lp.y <= box.maxY() + cfg.influenceExtendTop &&
            lp.z >= box.minZ() - h[2] && lp.z <= box.maxZ() + h[3]
    }
}
