package org.valkyrienskies.eureka.cannon

import net.minecraft.world.entity.Entity
import org.valkyrienskies.eureka.entity.DeckSeat

/**
 * (0.1.4) Telling a cannon's seat from the other deck seats, on every side.
 *
 * A player mans a gun from a deck seat -- on 1.20.1 Armada's own [DeckSeat] ([DeckSeat.spawn]), official VS2 having no
 * passenger seats -- which is drawn with the rider SITTING, half a block down. A gunner stands at the gun instead, and
 * everyone watching has to know which seat is which. The seat carries no flag of its own for it, but its custom name is
 * synced to every client with the entity, so [CannonMounts] names the seat [NAME] (never shown: the name tag is not
 * visible) and the pose code (PlayerEntityModelMixin) and the seat's mount height (DeckSeat.provideShipMountedToData)
 * read it here.
 */
object CannonSeat {

    /** The custom name a cannon seat carries. */
    const val NAME = "vs_eureka:cannon_seat"

    /**
     * (0.1.5) The custom name of a seat at a gun ashore, on no ship. Its own name, because nothing carries that seat: it
     * holds its rider the way any vanilla vehicle does, and it must never outlive the manning ([CannonMounts.tick]).
     */
    const val SHORE_NAME = "vs_eureka:cannon_seat_ashore"

    /** How far a deck seat drops its mount point for its sitting pose (DeckSeat's SEAT_RENDER_DROP). */
    const val SITTING_DROP = 0.5

    /** Whether [entity] is a cannon's seat, aboard or ashore. */
    @JvmStatic
    fun isCannonSeat(entity: Entity?): Boolean =
        entity is DeckSeat && entity.customName?.string.let { it == NAME || it == SHORE_NAME }

    /** (0.1.5) Whether [entity] is the seat of a cannon ashore. */
    @JvmStatic
    fun isShoreSeat(entity: Entity?): Boolean = entity is DeckSeat && entity.customName?.string == SHORE_NAME
}
