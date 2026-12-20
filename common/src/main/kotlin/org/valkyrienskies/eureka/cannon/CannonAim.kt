package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaProperties.ELEVATION
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.block.CannonPart
import net.minecraft.world.level.block.state.BlockState
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.EurekaProperties.TRAVERSE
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

    /** The traverse index of a cannon [state]; straight ahead for a state without one. */
    fun traverseOf(state: BlockState): Int =
        if (state.hasProperty(TRAVERSE)) state.getValue(TRAVERSE) else EurekaProperties.TRAVERSE_CENTRE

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
     * (0.1.4) Set a gun's [traverse] and/or [elevation] index on both halves, one write per half and none for a half
     * already there. Null leaves that one as it is.
     */
    fun pose(level: ServerLevel, rear: BlockPos, traverse: Int?, elevation: Int?) {
        val state = level.getBlockState(rear)
        if (state.block !is CannonBlock || !state.hasProperty(HORIZONTAL_FACING)) return
        val facing = state.getValue(HORIZONTAL_FACING)
        for (part in CannonPart.entries) {
            val pos = rear.relative(facing, part.ordinal)
            val there = level.getBlockState(pos)
            if (there.block !is CannonBlock) continue
            var next = there
            if (traverse != null && next.hasProperty(TRAVERSE)) next = next.setValue(TRAVERSE, traverse)
            if (elevation != null && next.hasProperty(ELEVATION)) next = next.setValue(ELEVATION, elevation)
            if (next != there) level.setBlock(pos, next, Block.UPDATE_CLIENTS)
        }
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
            val state = level.getBlockState(pos)
            if (state.block !is CannonBlock || traverseOf(state) == EurekaProperties.TRAVERSE_CENTRE) continue
            pose(level, pos, EurekaProperties.TRAVERSE_CENTRE, null)
        }
    }

    fun centreAll(level: ServerLevel, ship: LoadedServerShip) {
        for (gun in ShipGuns.aboard(level, ship)) {
            if (traverseOf(gun.blockState) == EurekaProperties.TRAVERSE_CENTRE) continue
            if (CannonMounts.isManned(level, gun.blockPos)) continue
            pose(level, gun.blockPos, EurekaProperties.TRAVERSE_CENTRE, null)
        }
    }
}
