package org.valkyrienskies.eureka.cannon

import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.item.LevelSpec
import org.valkyrienskies.eureka.item.RoundEnchant
import org.valkyrienskies.eureka.item.RoundEnchants

/**
 * (0.1.5) What a round flies on: the powder charge's speed, gravity and drag, as its Velocity enchantment changes them.
 *
 * One place for both the shot ([CannonShot.launch]) and the crews who solve for it ([AutoGunnery.lay]): a crew laying a
 * Velocity round by the plain numbers would put every ball over her masts.
 */
class RoundFlight private constructor(val speed: Double, val gravity: Double, val drag: Double) {
    companion object {
        fun of(charge: PowderCharge, enchants: RoundEnchants): RoundFlight {
            val level = enchants[RoundEnchant.VELOCITY]
            if (level <= 0) return RoundFlight(charge.speed, charge.gravity, charge.drag)
            val cfg = EurekaConfig.SERVER
            val faster = 1.0 + LevelSpec.at(cfg.cannonEnchantVelocitySpeedPercents, level) / 100.0
            val drop = LevelSpec.at(cfg.cannonEnchantVelocityDropPercents, level, 100.0) / 100.0
            // Drag is the share of speed KEPT each tick, so it is the share lost that shrinks.
            return RoundFlight(charge.speed * faster, charge.gravity * drop, 1.0 - (1.0 - charge.drag) * drop)
        }
    }
}
