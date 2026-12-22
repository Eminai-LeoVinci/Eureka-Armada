package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import kotlin.math.cos
import kotlin.math.sin

/**
 * (0.1.4) Which way a barrel points on the level, in the gun's own frame: her facing, swung by her traverse.
 *
 * One answer for everything that needs it -- the shot ([CannonFire]), the solver ([CannonSolver]) and the drawn barrel
 * -- so the ball always leaves along the barrel the player sees. The swing is about the breech block's centre, the
 * same pivot the renderer turns the barrel on.
 */
object CannonAim {

    /** How far the gun whose breech is at [rear] is swung (EurekaProperties.TRAVERSE_UNIT); straight ahead if there is none. */
    fun traverseOf(level: ServerLevel, rear: BlockPos): Int =
        (level.getBlockEntity(rear) as? CannonBlockEntity)?.traverse ?: EurekaProperties.TRAVERSE_CENTRE

    /**
     * (0.1.5) One key press on from [traverse]: the next 5-degree mark to the left (-1) or right (+1), or the stop. A gun
     * its crew left between two marks (they swing 22.5 degrees) comes onto the nearer one that way first.
     */
    fun step(traverse: Int, direction: Int): Int {
        val step = EurekaProperties.TRAVERSE_STEP
        val next = when {
            direction > 0 -> (Math.floorDiv(traverse, step) + 1) * step
            direction < 0 -> -(Math.floorDiv(-traverse, step) + 1) * step
            else -> traverse
        }
        return next.coerceIn(-EurekaProperties.TRAVERSE_LIMIT, EurekaProperties.TRAVERSE_LIMIT)
    }

    /**
     * The bore's level direction as (x, z), unit length: [facing] turned clockwise from above by the traverse's
     * degrees. Shipyard (or world, off a ship) axes, like the facing itself.
     */
    fun axis(facing: Direction, traverse: Int): DoubleArray {
        val radians = Math.toRadians(EurekaProperties.traverseDegrees(traverse))
        val sx = facing.stepX.toDouble()
        val sz = facing.stepZ.toDouble()
        val c = cos(radians)
        val s = sin(radians)
        return doubleArrayOf(sx * c - sz * s, sx * s + sz * c)
    }

    /**
     * (0.1.4) Swing the gun whose breech is at [rear] to [traverse] and/or lay it to the [elevation] index. Null leaves that
     * one as it is. (0.1.5) Written to the block entity and sent to everyone who can see it, so the chunk is not rebuilt for
     * it; a gun that was plain blocks becomes a simulated one ([CannonSimulation]).
     */
    fun pose(level: ServerLevel, rear: BlockPos, traverse: Int?, elevation: Int?) {
        val gun = level.getBlockEntity(rear) as? CannonBlockEntity ?: return
        val swungBefore = gun.traverse
        val laidBefore = gun.elevation
        if (traverse != null) gun.traverse = traverse
        if (elevation != null) gun.elevation = elevation
        if (gun.traverse == swungBefore && gun.elevation == laidBefore) return
        CannonSimulation.send(level, gun)
        CannonSimulation.refresh(level, gun)
    }

    /**
     * (0.1.4) Swing every gun aboard [ship] back to straight ahead: her crew standing down after swinging guns to bear.
     * A gun a player mans is theirs, and left as it is.
     */
    /** (0.1.4) Swing the guns whose breeches stand at [rears] back to straight ahead, guns a player mans excepted. */
    fun centre(level: ServerLevel, rears: Collection<Long>) {
        for (rear in rears) {
            val pos = BlockPos.of(rear)
            if (CannonMounts.isManned(level, pos)) continue
            pose(level, pos, EurekaProperties.TRAVERSE_CENTRE, null)
        }
    }

    fun centreAll(level: ServerLevel, ship: LoadedServerShip) {
        for (gun in ShipGuns.aboard(level, ship)) {
            if (gun.traverse == EurekaProperties.TRAVERSE_CENTRE) continue
            if (CannonMounts.isManned(level, gun.blockPos)) continue
            pose(level, gun.blockPos, EurekaProperties.TRAVERSE_CENTRE, null)
        }
    }
}
