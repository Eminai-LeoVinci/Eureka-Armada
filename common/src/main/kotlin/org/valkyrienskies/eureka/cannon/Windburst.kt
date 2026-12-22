package org.valkyrienskies.eureka.cannon

import net.minecraft.core.particles.ParticleTypes
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.crew.GunnerMounts
import org.valkyrienskies.eureka.item.LevelSpec
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * (0.1.5) Windburst: throws every player and mob round the impact up and away from it.
 *
 * Owner's rules, 12-22. Full strength at the impact, falling evenly to cannonEnchantWindburstEdgePercent of it at the
 * edge of the range. It goes through walls. It spares nobody's ship, the firing one included, but whoever is holding on
 * is not moved: anyone seated or mounted, at a helm or a gun, and a mob gunner at his post. Falling is on them.
 *
 * Called after everything else a round does to blocks ([CannonShot.land]).
 *
 * The config gives how high and how far, in blocks; [launch] finds the speeds that come to that under vanilla's gravity
 * and drag, so the numbers are the arc a player really flies over level ground.
 */
object Windburst {

    /** Throw everyone near [centre], save [spared]: whoever a Boarding round is about to bring here. */
    fun burst(level: ServerLevel, centre: Vec3, strength: Int, spared: Entity?) {
        val cfg = EurekaConfig.SERVER
        val range = LevelSpec.at(cfg.cannonEnchantWindburstRange, strength)
        val lift = LevelSpec.at(cfg.cannonEnchantWindburstLift, strength)
        val out = LevelSpec.at(cfg.cannonEnchantWindburstThrow, strength)
        show(level, centre, strength)
        if (range <= 0.0) return
        val edge = (cfg.cannonEnchantWindburstEdgePercent / 100.0).coerceIn(0.0, 1.0)
        for (who in level.getEntitiesOfClass(LivingEntity::class.java, AABB(centre, centre).inflate(range))) {
            if (who === spared || !moves(level, who)) continue
            val body = who.boundingBox.center
            val distance = body.distanceTo(centre)
            if (distance > range) continue
            val share = 1.0 - (1.0 - edge) * distance / range
            val (away, up) = launch(lift * share, out * share, who.onGround())
            var x = body.x - centre.x
            var z = body.z - centre.z
            val flat = Math.sqrt(x * x + z * z)
            if (flat < 1.0e-3) {
                val any = level.random.nextDouble() * Math.PI * 2.0
                x = cos(any)
                z = sin(any)
            } else {
                x /= flat
                z /= flat
            }
            who.deltaMovement = Vec3(x * away, up, z * away)
            who.hasImpulse = true
            // Players move themselves: this is what sends one the speed he is now going at.
            who.hurtMarked = true
        }
    }

    private fun moves(level: ServerLevel, who: LivingEntity): Boolean {
        if (!who.isAlive || who.isPassenger || Boarding.shielded(who)) return false
        return when (who) {
            is Player -> !who.isSpectator && !who.abilities.flying
            is Mob -> !who.isNoAi && GunnerMounts.postedShip(level, who) == null
            else -> false
        }
    }

    /** The speeds away and up that carry a body [height] blocks up and [out] blocks away by the time it is down again. */
    internal fun launch(height: Double, out: Double, grounded: Boolean): Pair<Double, Double> {
        if (height <= 0.0) return out.coerceAtLeast(0.0) * 0.3 to 0.0
        var low = 0.0
        var high = MOST_SPEED
        repeat(24) {
            val mid = (low + high) * 0.5
            if (arc(mid).first < height) low = mid else high = mid
        }
        val ticks = arc(high).second
        // The first tick still has the ground's grip on whoever was standing on it.
        val first = if (grounded) GROUND_KEPT else AIR_KEPT
        val carry = 1.0 + first * (1.0 - AIR_KEPT.pow((ticks - 1).coerceAtLeast(0))) / (1.0 - AIR_KEPT)
        return (out / carry).coerceIn(0.0, MOST_SPEED) to high
    }

    /** How high [speed] straight up goes, and how many ticks until it is back down where it began. */
    private fun arc(speed: Double): Pair<Double, Int> {
        var v = speed
        var at = 0.0
        var top = 0.0
        var ticks = 0
        while (ticks < 400) {
            at += v
            ticks++
            if (at > top) top = at
            if (at <= 0.0) break
            v = (v - GRAVITY) * FALL_KEPT
        }
        return top to ticks
    }

    private fun show(level: ServerLevel, centre: Vec3, strength: Int) {
        level.playSound(
            null, centre.x, centre.y, centre.z, SoundEvents.ENDER_DRAGON_FLAP, SoundSource.BLOCKS,
            2.0f + strength, 1.1f - 0.1f * strength
        )
        // Seen from as far as it is felt: the plain call sends particles to nobody past 32 blocks.
        for (player in level.players()) {
            if (player.distanceToSqr(centre) > SEEN_SQ) continue
            // 1.20.1 has no gust: a puff of explosions and a ring of cloud for it.
            level.sendParticles(player as ServerPlayer, ParticleTypes.EXPLOSION_EMITTER, true, centre.x, centre.y, centre.z, 1, 0.0, 0.0, 0.0, 0.0)
            level.sendParticles(
                player, ParticleTypes.CLOUD, true, centre.x, centre.y, centre.z, 12 * strength, 0.5, 0.3, 0.5, 0.15 + 0.12 * strength
            )
        }
    }

    // Vanilla's own numbers for a body in the air (LivingEntity.travel): gravity, and the share of speed kept each tick.
    private const val GRAVITY = 0.08
    private const val FALL_KEPT = 0.98
    private const val AIR_KEPT = 0.91
    private const val GROUND_KEPT = 0.546

    /** The fastest a motion packet can say, along one axis. */
    private const val MOST_SPEED = 3.9

    private const val SEEN_SQ = 128.0 * 128.0
}
