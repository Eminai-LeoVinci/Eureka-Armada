package org.valkyrienskies.eureka.cannon

import net.minecraft.world.entity.Entity
import org.valkyrienskies.mod.common.entity.ShipMountingEntity

/**
 * (0.1.4) Telling a cannon's seat from VS2's other passenger seats, on every side.
 *
 * A player mans a gun from a VS2 passenger seat ([ShipMountingEntity.spawnPassengerSeat]), which VS2 draws with the rider
 * SITTING, half a block down. A gunner stands at the gun instead, and everyone watching has to know which seat is which.
 * The seat carries no flag of Armada's, but its custom name is synced to every client with the entity, so [CannonMounts]
 * names the seat [NAME] (never shown: the name tag is not visible) and the pose and mount-height mixins read it here.
 */
object CannonSeat {

    /** The custom name a cannon seat carries. */
    const val NAME = "vs_eureka:cannon_seat"

    /**
     * (0.1.5) The custom name of a seat at a gun ashore, on no ship. Its own name, because nothing carries that seat: it
     * holds its rider the way any vanilla vehicle does, and it must never outlive the manning ([CannonMounts.tick]).
     */
    const val SHORE_NAME = "vs_eureka:cannon_seat_ashore"

    /** How far VS2 drops a passenger seat's mount point for its sitting pose (ShipMountingEntity.SEAT_RENDER_DROP). */
    const val SITTING_DROP = 0.5

    /** Whether [entity] is a cannon's seat, aboard or ashore. */
    @JvmStatic
    fun isCannonSeat(entity: Entity?): Boolean =
        entity is ShipMountingEntity && entity.customName?.string.let { it == NAME || it == SHORE_NAME }

    /** (0.1.5) Whether [entity] is the seat of a cannon ashore. */
    @JvmStatic
    fun isShoreSeat(entity: Entity?): Boolean = entity is ShipMountingEntity && entity.customName?.string == SHORE_NAME
}
