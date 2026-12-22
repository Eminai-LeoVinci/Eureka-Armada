package org.valkyrienskies.eureka.util

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.mod.common.getShipManagingPos
import java.util.concurrent.ConcurrentHashMap

/**
 * (0.1.5) Ships fire is allowed to spread on for a while: what an Incendiary round leaves behind it.
 *
 * MixinShipFireContainment keeps a fire aboard a ship to the block it caught on unless shipFireSpreads is on for
 * everyone. This is the same switch for one vessel and a set time: every hull of the armada that was hit, until her
 * time is up, after which whatever still burns is contained again. The crew's fire watch still sees and fights it
 * (the containment hook goes on registering each fire). Not saved: a restart ends it.
 */
object ShipFireSpread {
    private val until = ConcurrentHashMap<Long, Long>()

    /** Let fire spread on [ship]'s whole vessel for [seconds] from now, or longer if it already may. */
    fun open(level: ServerLevel, ship: LoadedServerShip, seconds: Double) {
        val ticks = (seconds * 20.0).toLong()
        if (ticks <= 0L) return
        val now = level.gameTime
        until.values.removeIf { it <= now }
        for (id in ArmadaGroup.idsOf(level, ship)) until.merge(id, now + ticks, ::maxOf)
    }

    /** Whether [pos] is aboard a ship fire may spread on just now. */
    @JvmStatic
    fun spreadingAt(level: Level, pos: BlockPos): Boolean {
        if (until.isEmpty()) return false
        val ship = level.getShipManagingPos(pos) ?: return false
        return (until[ship.id] ?: return false) > level.gameTime
    }

    /** Server stopped. */
    fun reset() = until.clear()
}
