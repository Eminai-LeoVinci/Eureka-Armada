package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * (0.1.5) What a Homing round steers for, one per shot.
 *
 * It takes the ship nearest its line of flight, within [CONE_DEGREES] either side of it and cannonEnchantHomingRange
 * ahead, and keeps her: a round that changed its mind at every mast in a crowded fight would hit nothing. It loses her
 * only if she is gone, and then looks again. Never a hull of the vessel that fired it.
 *
 * It steers for a BLOCK of hers, the one nearest the middle of her that is really there, not for the middle itself: the
 * middle of a hull is mostly hold, and a round sent at empty air in an open boat goes through it and out again.
 *
 * How hard it turns is cannonEnchantHomingStrength ([turnDegrees]); at 100 it simply points at her.
 */
class HomingGuide(private val ownVessel: Set<Long>) {
    private var target: Long? = null
    private var spot: BlockPos? = null

    /** Whether there is a ship it is steering for right now. */
    var locked = false
        private set

    /** The velocity to fly this tick, from [velocity] at [from]: turned toward the target, the speed unchanged. */
    fun steer(level: ServerLevel, from: Vec3, velocity: Vec3, strength: Int): Vec3 {
        locked = false
        val speed = velocity.length()
        if (strength <= 0 || speed < 1.0e-6) return velocity
        val heading = velocity.scale(1.0 / speed)
        val ship = target?.let { level.shipObjectWorld.loadedShips.getById(it) } ?: seek(level, from, heading) ?: return velocity
        target = ship.id
        val aim = aimPoint(level, ship) ?: return velocity.also { target = null }
        locked = true
        val gap = aim.subtract(from)
        val distance = gap.length()
        if (distance < 1.0e-6) return velocity
        val wanted = gap.scale(1.0 / distance)
        val angle = acos(heading.dot(wanted).coerceIn(-1.0, 1.0))
        val turn = Math.toRadians(turnDegrees(strength))
        if (strength >= 100 || angle <= turn) return wanted.scale(speed)
        // Part of the way round, in the plane of the two: the sideways part of [wanted], made a unit.
        val aside = wanted.subtract(heading.scale(heading.dot(wanted)))
        val across = aside.length()
        // Dead astern there is no plane to turn in. Climb out of it; the next tick has one.
        val side = if (across > 1.0e-6) aside.scale(1.0 / across) else Vec3(0.0, 1.0, 0.0)
        return heading.scale(cos(turn)).add(side.scale(sin(turn))).normalize().scale(speed)
    }

    private fun seek(level: ServerLevel, from: Vec3, heading: Vec3): LoadedServerShip? {
        val range = EurekaConfig.SERVER.cannonEnchantHomingRange
        val narrowest = cos(Math.toRadians(CONE_DEGREES))
        var best: LoadedServerShip? = null
        var bestCos = narrowest
        val dimension = level.dimensionId
        for (ship in level.shipObjectWorld.loadedShips) {
            if (ship.id in ownVessel || ship.chunkClaimDimension != dimension) continue
            val reach = AutoGunnery.hullDistanceSq(ship, from) ?: continue
            if (reach > range * range) continue
            val centre = AutoGunnery.shipCentre(ship) ?: continue
            val gap = centre.subtract(from)
            val distance = gap.length()
            if (distance < 1.0e-6) return ship
            val along = heading.dot(gap) / distance
            if (along > bestCos) {
                bestCos = along
                best = ship
            }
        }
        return best
    }

    /** The world point of the block of [ship]'s it steers for, picked again once that block is shot away. */
    private fun aimPoint(level: ServerLevel, ship: LoadedServerShip): Vec3? {
        val held = spot
        val block = if (held != null && !level.getBlockState(held).isAir) held else nearestToMiddle(level, ship).also { spot = it }
        block ?: return null
        val at = ship.shipToWorld.transformPosition(Vector3d(block.x + 0.5, block.y + 0.5, block.z + 0.5))
        return Vec3(at.x, at.y, at.z)
    }

    private fun nearestToMiddle(level: ServerLevel, ship: LoadedServerShip): BlockPos? {
        val box = ship.shipAABB ?: return null
        val x = floor((box.minX() + box.maxX() + 1) * 0.5).toInt()
        val y = floor((box.minY() + box.maxY() + 1) * 0.5).toInt()
        val z = floor((box.minZ() + box.maxZ() + 1) * 0.5).toInt()
        // Shell by shell outward, so the first block met is about the nearest.
        for (r in 0..SPOT_REACH) {
            for (dy in -r..r) for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(Math.abs(dx), Math.abs(dy), Math.abs(dz)) != r) continue
                val pos = BlockPos(x + dx, y + dy, z + dz)
                if (!level.getBlockState(pos).isAir) return pos
            }
        }
        return null
    }

    companion object {
        /** How far off its line of flight a round will take a ship, in degrees either side. */
        private const val CONE_DEGREES = 45.0

        /** How far from the middle of her box a block to steer for is looked for. */
        private const val SPOT_REACH = 16

        /** Degrees a round turns in a tick at [strength]: its square, so the low end is a nudge and the high end a hook. */
        fun turnDegrees(strength: Int): Double = strength.coerceIn(0, 100).let { it * it } * 0.003
    }
}
