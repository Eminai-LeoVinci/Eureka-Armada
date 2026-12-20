package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.getShipMountedTo
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider

/**
 * (0.1.4) Which ship a projectile hit. VS2 swaps a projectile's block clip for one that also sees ship blocks, and a hit
 * on one comes back with the block in her SHIPYARD (the hit location is turned back into the world), so the ship is the
 * one managing that block. A hit on somebody aboard counts as a hit on her: the ship they sit in, or the one VS2 is
 * carrying them on. Used by the thrown marine potions (ShipMarine); the Splash Ship Bottle makes the same block test
 * itself (ThrownShipBottle.splash).
 */
object ShipStruck {

    /** The loaded ship [hit] landed on, or null for the world, the sky or somebody who is not aboard a ship. */
    fun shipStruck(level: ServerLevel, hit: HitResult): LoadedServerShip? = when {
        hit.type == HitResult.Type.MISS -> null
        hit is BlockHitResult -> level.getLoadedShipManagingPos(hit.blockPos)
        hit is EntityHitResult -> shipAboard(level, hit.entity)
        else -> null
    }

    /**
     * The loaded ship [entity] is aboard: seated in, carried by while VS2's carry state is live (lastShipStoodOn alone is
     * never cleared by time), or living in her shipyard. Null for anybody ashore or afloat on their own.
     */
    fun shipAboard(level: ServerLevel, entity: Entity): LoadedServerShip? {
        val ships = level.shipObjectWorld.loadedShips
        (getShipMountedTo(entity) as? Ship)?.let { mounted -> ships.getById(mounted.id)?.let { return it } }
        val info = (entity as? IEntityDraggingInformationProvider)?.draggingInformation
        if (info != null && info.isEntityBeingDraggedByAShip()) {
            info.lastShipStoodOn?.let { id -> ships.getById(id)?.let { return it } }
        }
        return level.getLoadedShipManagingPos(entity.blockPosition())
    }
}
