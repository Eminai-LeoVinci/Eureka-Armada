package org.valkyrienskies.eureka.crew

import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.follow.ShipCrew
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.ship.ShipInfluence
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld

/**
 * The guns' standing order, given on the SHIFT+G wheel, and what a press of G means under each one.
 *
 *  - Cease Fire, the default: G says so and does nothing else.
 *  - On Mark: G is the mark -- one broadside from every manned, loaded gun ([CrewDuties.broadside]).
 *  - Fire at Will: the gun crews lay and fire their own ([FireAtWill]), and holding G holds their fire for as long
 *    as it is held.
 *
 * Two quick presses of G cease fire from either order. A standing order belongs to the captain who gave it: once
 * they are out of the ship's influence -- ashore, overboard, logged off -- the ship falls back to cease fire, and a
 * ship loads at cease fire, because nobody aboard has given her an order yet.
 */
object GunOrders {
    const val AT_WILL = 0
    const val ON_MARK = 1
    const val CEASE = 2

    /** The wheel's options, clockwise from the top, in the order of the constants above. */
    val LABELS = listOf("Fire at Will", "On Mark", "Cease Fire")

    /** How long one press or keep-alive of G holds Fire at Will's guns, in ticks. The client repeats every 4. */
    private const val HOLD_TICKS = 10L

    fun current(control: EurekaShipControl): Int = when {
        control.fireAtWill -> AT_WILL
        control.onMark -> ON_MARK
        else -> CEASE
    }

    /** The ship [player] can give gun orders on: the one under them, while they are inside its influence. */
    fun shipFor(level: ServerLevel, player: ServerPlayer): LoadedServerShip? {
        val id = ShipCrew.standingOn(player) ?: return null
        val ship = level.shipObjectWorld.loadedShips.getById(id) ?: return null
        return ship.takeIf { aboard(player, it) }
    }

    /** Seated aboard her, or anywhere inside her influence border. */
    private fun aboard(player: ServerPlayer, ship: LoadedServerShip): Boolean =
        (player.vehicle != null && ShipCrew.standingOn(player) == ship.id) ||
            ShipInfluence.insideBorder(ship, player.x, player.y, player.z)

    /** The wheel's pick. */
    fun give(level: ServerLevel, player: ServerPlayer, ship: LoadedServerShip, order: Int) {
        val control = ship.getAttachment(EurekaShipControl::class.java)
        if (control == null) {
            PathMessages.send(player, "That hull has no wheel to give the order from.", PathMessages.Kind.ERROR)
            return
        }
        if (PirateHelm.shipHasPirateWheel(level, ship)) {
            PirateHelm.denyGuns(player)
            return
        }
        // Cease Fire stops a broadside still rolling down the guns, not only the next one (D18).
        if (order == CEASE) CrewDuties.cancelVolleys(level, ship.id)
        control.fireAtWill = order == AT_WILL
        control.onMark = order == ON_MARK
        control.fireAtWillTarget = 0L
        control.holdFireUntil = 0L
        control.fireOrderBy = if (order == CEASE) null else player.uuid

        val topic = PathMessages.Topic.GUNNERY_FIRE_AT_WILL
        when (order) {
            AT_WILL -> {
                PathMessages.send(
                    player, "Fire at will -- the gun crews will lay their own. Hold G to hold their fire.",
                    PathMessages.Kind.GOOD, topic
                )
                ShipCrew.tellOthers(
                    level, ship, player, "${ShipCrew.name(ship)}'s guns are free to fire.", PathMessages.Kind.WARN, topic
                )
            }
            ON_MARK -> PathMessages.send(player, "On my mark -- the guns fire when you press G.", PathMessages.Kind.GOOD, topic)
            else -> PathMessages.send(player, "Cease fire.", PathMessages.Kind.GOOD, topic)
        }
    }

    /** G, pressed. Outside a ship's influence it means nothing at all. */
    fun press(level: ServerLevel, player: ServerPlayer) {
        val ship = shipFor(level, player) ?: return
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return
        when (current(control)) {
            ON_MARK -> CrewDuties.broadside(level, player)
            AT_WILL -> hold(level, player)
            else -> PathMessages.send(
                player, "The guns are at cease fire -- SHIFT+G to give them an order.",
                PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL
            )
        }
    }

    /** G, still held: Fire at Will's guns keep holding. On the prompt line, which lives only while it is re-sent. */
    fun hold(level: ServerLevel, player: ServerPlayer) {
        val ship = shipFor(level, player) ?: return
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return
        if (!control.fireAtWill) return
        control.holdFireUntil = level.gameTime + HOLD_TICKS
        PathMessages.send(player, "Holding fire...", PathMessages.Kind.PROMPT)
    }

    /** G, twice. */
    fun ceaseFire(level: ServerLevel, player: ServerPlayer) {
        val ship = shipFor(level, player) ?: return
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return
        // The first tap's volley is still waiting out its beat (CrewDuties' MARK_DELAY_TICKS): it never starts. A
        // broadside already rolling stops too, even when the standing order was cease fire all along.
        CrewDuties.cancelVolleys(level, ship.id)
        if (current(control) == CEASE) return
        give(level, player, ship, CEASE)
    }

    /**
     * Once a second: a standing order lapses when its captain is out of the ship's influence.
     *
     * An order with no captain on record lapses quietly. That is the one a ship carries in from her save -- Fire
     * at Will is still written to disk -- and saying "the captain has left" to a captain who has just logged in
     * aboard her would be the wrong way round.
     */
    fun watch(level: ServerLevel) {
        if (level.gameTime % 20L != 0L) return
        for (ship in level.shipObjectWorld.loadedShips) {
            if (ship.chunkClaimDimension != level.dimensionId) continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            if (!control.fireAtWill && !control.onMark) continue
            val by = control.fireOrderBy
            val captain = by?.let { level.server.playerList.getPlayer(it) }
            if (captain != null && captain.level() === level && aboard(captain, ship)) continue

            control.fireAtWill = false
            control.onMark = false
            control.fireAtWillTarget = 0L
            control.fireOrderBy = null
            if (by == null) continue

            val line = "The captain has left ${ShipCrew.name(ship)} -- cease fire."
            ShipCrew.tell(level, ship, line, PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL)
            if (captain != null) {
                PathMessages.send(captain, line, PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL)
            }
        }
    }
}
