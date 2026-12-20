package org.valkyrienskies.eureka.ship

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.mod.common.getShipManagingPos
import java.util.concurrent.ConcurrentHashMap

/**
 * When each ship was last hit by a cannonball or had fire burning on it, so other systems can tell a ship in a fight
 * from a ship at peace. Fed from CannonDamage (every punch, burst and kindle that lands on a ship), ShipFireBurn
 * (every burn check on a ship's fire) and ShipIntegrity (every block a ship loses to anything but a player's own
 * hands -- explosions, arrows on balloons, fire). In memory only; a restart counts as a long peace.
 */
object ShipCombat {

    private val lastHit = ConcurrentHashMap<Long, Long>()

    /** Record that the ship at [pos] (if [pos] is on one) was hit now. */
    @JvmStatic
    fun markHit(level: ServerLevel, pos: BlockPos) {
        val ship = level.getShipManagingPos(pos) ?: return
        lastHit[ship.id] = level.gameTime
    }

    /** Record that ship [shipId] was hit at [gameTime]: a block lost to anything but a player's hands. */
    @JvmStatic
    fun markHit(shipId: Long, gameTime: Long) {
        lastHit[shipId] = gameTime
    }

    /** Has [shipId] gone [ticks] game ticks without a cannon or fire hit? */
    @JvmStatic
    fun calmFor(shipId: Long, gameTime: Long, ticks: Long): Boolean {
        val hit = lastHit[shipId] ?: return true
        return gameTime - hit >= ticks
    }

    // (0.1.4) Hull damage keeps its own two clocks, apart from lastHit above. lastHit also ticks for a fire that only
    // burns -- a fireplace on netherrack ticks it forever -- which is fine for the crew's sense of calm but not for
    // deciding a captain's own pickaxe is battle damage. See ShipIntegrity.
    private val hostileLoss = ConcurrentHashMap<Long, Long>()
    private val playerBreak = ConcurrentHashMap<Long, Long>()

    /** (0.1.4) [shipId] lost a block to something hostile at [gameTime]: a real wound, not a fire that only flickers. */
    @JvmStatic
    fun markHostileLoss(shipId: Long, gameTime: Long) {
        hostileLoss[shipId] = gameTime
    }

    /** (0.1.4) Has [shipId] lost a block to something hostile within the last [ticks] game ticks? */
    @JvmStatic
    fun inCombat(shipId: Long, gameTime: Long, ticks: Long): Boolean {
        val loss = hostileLoss[shipId] ?: return false
        return gameTime - loss < ticks
    }

    /** (0.1.4) A player broke a block off [shipId] at [gameTime]. */
    @JvmStatic
    fun markPlayerBreak(shipId: Long, gameTime: Long) {
        playerBreak[shipId] = gameTime
    }

    /** (0.1.4) Did a player break a block off [shipId] within the last [ticks] game ticks? */
    @JvmStatic
    fun playerBrokeWithin(shipId: Long, gameTime: Long, ticks: Long): Boolean {
        val broke = playerBreak[shipId] ?: return false
        return gameTime - broke <= ticks
    }

    /** Server stopping. */
    @JvmStatic
    fun clear() {
        lastHit.clear()
        hostileLoss.clear()
        playerBreak.clear()
    }
}
