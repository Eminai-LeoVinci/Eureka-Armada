package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.FluidTags
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.phys.AABB
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld

/**
 * (0.1.5) Storm Caller: lightning all over the ship a round hit, whatever the weather.
 *
 * Each bolt picks its own spot as it falls, so she is struck where she is by then and not where she was: a column of her
 * box looked down on from above, or (one in three) a line in from one of her sides, and the first block of hers it
 * meets. A spot under water is passed over. The bolt itself is only light and noise -- a real one would turn the crew
 * into witches, and set its own fires by its own rules -- and the 1 to cannonEnchantStormFires fires are the cannon's
 * ([CannonDamage.kindle]), so they are contained like any fire aboard and fire resistance stops them. What it does to
 * people is done here too ([shock]): cannonEnchantStormDamage to every player and mob as near as real lightning reaches,
 * whoever's crew they are.
 *
 * A round that hits land strikes the ground round it instead.
 */
object StormCaller {

    private class Storm(val dimension: ResourceKey<Level>, val ship: Long?, val around: BlockPos, var left: Int, var nextAt: Long)

    private val storms = ArrayList<Storm>()

    fun call(level: ServerLevel, struck: BlockPos, bolts: Int) {
        if (bolts <= 0) return
        storms.add(Storm(level.dimension(), level.getLoadedShipManagingPos(struck)?.id, struck, bolts, level.gameTime + FIRST_DELAY))
    }

    fun tick(level: ServerLevel) {
        if (storms.isEmpty()) return
        val now = level.gameTime
        val each = storms.iterator()
        while (each.hasNext()) {
            val storm = each.next()
            if (storm.dimension != level.dimension() || now < storm.nextAt) continue
            val ship = storm.ship?.let { level.shipObjectWorld.loadedShips.getById(it) }
            if (storm.ship != null && ship == null) {
                each.remove()
                continue
            }
            strike(level, ship, storm.around)
            storm.nextAt = now + MIN_GAP + level.random.nextInt(GAP_SPREAD)
            if (--storm.left <= 0) each.remove()
        }
    }

    private fun strike(level: ServerLevel, ship: LoadedServerShip?, around: BlockPos) {
        val spot = (if (ship != null) onShip(level, ship) else onLand(level, around)) ?: return
        val at = Vector3d(spot.x + 0.5, spot.y.toDouble(), spot.z + 0.5)
        ship?.shipToWorld?.transformPosition(at)
        val bolt = EntityType.LIGHTNING_BOLT.create(level) ?: return
        bolt.moveTo(at.x, at.y, at.z)
        bolt.setVisualOnly(true)
        level.addFreshEntity(bolt)
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y + 0.5, at.z, 20, 0.5, 0.5, 0.5, 0.2)
        shock(level, at)
        val most = EurekaConfig.SERVER.cannonEnchantStormFires
        if (most > 0) CannonDamage.kindle(level, spot, 1 + level.random.nextInt(most))
    }

    /** Hurt every player and mob by the bolt at [at], within the box vanilla's own lightning strikes in. */
    private fun shock(level: ServerLevel, at: Vector3d) {
        val damage = EurekaConfig.SERVER.cannonEnchantStormDamage.toFloat()
        if (damage <= 0.0f) return
        val near = AABB(at.x - NEAR, at.y - NEAR, at.z - NEAR, at.x + NEAR, at.y + 6.0 + NEAR, at.z + NEAR)
        for (who in level.getEntitiesOfClass(LivingEntity::class.java, near)) {
            if (who is Player || who is Mob) who.hurt(level.damageSources().lightningBolt(), damage)
        }
    }

    /** The open block over (or beside) a block on [ship]'s outside, in her shipyard; null when no try found one. */
    private fun onShip(level: ServerLevel, ship: LoadedServerShip): BlockPos? {
        val box = ship.shipAABB ?: return null
        val random = level.random
        val world = Vector3d()
        repeat(TRIES) {
            val x = between(random, box.minX(), box.maxX())
            val y = between(random, box.minY(), box.maxY())
            val z = between(random, box.minZ(), box.maxZ())
            // The face she is looked at from, and the first cell of the line in from it.
            val face = if (random.nextInt(3) > 0) Direction.UP else Direction.Plane.HORIZONTAL.getRandomDirection(random)
            val cell = when (face) {
                Direction.UP -> BlockPos.MutableBlockPos(x, box.maxY(), z)
                Direction.EAST -> BlockPos.MutableBlockPos(box.maxX(), y, z)
                Direction.WEST -> BlockPos.MutableBlockPos(box.minX(), y, z)
                Direction.SOUTH -> BlockPos.MutableBlockPos(x, y, box.maxZ())
                else -> BlockPos.MutableBlockPos(x, y, box.minZ())
            }
            val length = when (face.axis) {
                Direction.Axis.X -> box.maxX() - box.minX()
                Direction.Axis.Y -> box.maxY() - box.minY()
                else -> box.maxZ() - box.minZ()
            }
            for (i in 0..length) {
                if (!level.getBlockState(cell).isAir) {
                    val open = cell.relative(face)
                    ship.shipToWorld.transformPosition(world.set(open.x + 0.5, open.y + 0.5, open.z + 0.5))
                    if (level.getFluidState(BlockPos.containing(world.x, world.y, world.z)).`is`(FluidTags.WATER)) return@repeat
                    return open
                }
                cell.move(face.opposite)
            }
        }
        return null
    }

    private fun onLand(level: ServerLevel, around: BlockPos): BlockPos? {
        val x = around.x + between(level.random, -LAND_SPREAD, LAND_SPREAD)
        val z = around.z + between(level.random, -LAND_SPREAD, LAND_SPREAD)
        if (!level.hasChunkAt(BlockPos(x, around.y, z))) return null
        return level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, BlockPos(x, around.y, z))
    }

    private fun between(random: RandomSource, low: Int, high: Int): Int = low + random.nextInt((high - low + 1).coerceAtLeast(1))

    /** Server stopped. */
    fun reset() = storms.clear()

    /** Ticks from the hit to the first bolt, and between bolts: [MIN_GAP] to [MIN_GAP] + [GAP_SPREAD] - 1. */
    private const val FIRST_DELAY = 6L
    private const val MIN_GAP = 3L
    private const val GAP_SPREAD = 7

    /** How far round a bolt it hurts, in blocks: vanilla's (LightningBolt.tick). */
    private const val NEAR = 3.0

    private const val TRIES = 24
    private const val LAND_SPREAD = 8
}
