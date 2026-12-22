package org.valkyrienskies.eureka.pirate

import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Mob
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.crew.GunnerMounts
import org.valkyrienskies.eureka.ship.ShipInfluence
import org.valkyrienskies.eureka.ship.ShipTouch
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import java.util.UUID
import kotlin.math.max

/**
 * (0.1.4) Pirate gunners leave their guns when a player fights them, and go back once she is clear of players.
 *
 * Owner, 12-17: a gunner leaves his cannon after one or two melee hits. A ranged hit only counts when the player who
 * made it is inside her influence border AND physically touching her: in her proximity but on your own ship pulls
 * nobody off a gun.
 *
 * ## What counts as a hit
 * Only a hit a PLAYER caused (the damage source's causing entity), that did some damage, that landed at least
 * [HIT_SPACING] ticks after the last hit that counted on this gunner, and that did not kill him -- the Fabric hook is
 * not fired for a kill, and a dead gunner needs no dismount. The spacing is judged against his own counted hits, not
 * the hurt cooldown every damage shares: a top-up inside the cooldown of his own last counted hit, or the other bolts
 * of a multishot volley, count for nothing, but a fresh blow after a fire tick, a crewmate's stray bolt or another
 * player's arrow still counts. Pets, other mobs, fire and drowning count for nothing, and so does a snowball or an egg
 * (no damage).
 * - Melee: the player is the hit's direct entity himself -- a fist, a sword, an axe, a sweep. Counts wherever he
 *   stands, so a player reaching across from his own rail counts too.
 * - Ranged: everything else the player caused -- arrows, crossbow bolts and fireworks, a trident, a wind charge, a
 *   potion, TNT he lit, the shot of a gun he fired. It counts only while he is inside her influence border
 *   ([ShipInfluence.insideBorder]) AND [touching] her at the moment it lands. Cannon fire is ranged like the rest,
 *   which in practice means it never knocks a gunner off: a player cannot man her guns while her wheel stands, and his
 *   own guns fire from his own deck. It still kills gunners exactly as before.
 *
 * Each gunner rolls how many counted hits he takes, from pirateGunnerDismountMinHits to pirateGunnerDismountMaxHits
 * (1 or 2 by default), on his first one, and keeps that number until he leaves his gun.
 *
 * ## Off his gun
 * [GunnerMounts.standOff] takes him off his post, so his gun falls silent that tick, and gives him back his brain and
 * his weight with his papers kept. The hit's knockback is no longer undone by the hold, so he is visibly shoved off the
 * gun, and from then on he fights as any of her crew: the combat outfit, the boarder swarm and the tether of the crew
 * watch, and vanilla's retaliation, which also rallies his mates.
 *
 * ## Back to his gun
 * Once no player has touched her for pirateGunnerReturnSeconds (15 by default), counted from the last touch or the last
 * hit on him that would have counted, whichever came later, GunnerMounts' once-a-second reconcile puts him back on his
 * post with the same snap a relog's re-post makes. If his gun was shot away or a mate was dealt it, the reconcile's
 * own rules give him another free gun aboard or stand him down into the deck crew. If her pirate wheel is gone he is
 * let go for good, as the freefall strike lets her gunners go. If she stands down to a dormant hull while he is away,
 * he stays on her deck as crew and the next assembly re-posts him.
 *
 * ## Nothing saved
 * The counts and who is off his gun live in runtime maps, gone at a restart or when the gunner unloads; a reconcile
 * then finds a gunner with papers and no post and re-posts him within the second, as after any relog. Nothing extra
 * rides the templates, the capture snapshots or the save.
 */
object PirateGunnerDismount {

    /** What [GunnerMounts] does with a gunner who is off his gun, asked once a second. */
    enum class Verdict { STAY, RETURN, RELEASE }

    /** A posted gunner part-way to leaving: the counted hits he takes ([needed]) and those he has taken. */
    private class Grit(val needed: Int, val dimension: String) {
        var hits = 0
        var lastHitAt = Long.MIN_VALUE
    }

    /** A gunner off his gun: her ship, and when his return clock last started over. */
    private class Away(val shipId: Long, val dimension: String, var since: Long)

    /** Posted gunners who have taken counted hits but not yet enough. */
    private val grit = HashMap<UUID, Grit>()

    /** Gunners off their guns. */
    private val away = HashMap<UUID, Away>()

    /** Pirate ship id -> game time a player was last seen touching her, sampled on the reconcile clock. */
    private val lastTouched = HashMap<Long, Long>()

    /** One look at a ship, at game time [at]: whether her pirate wheel still stands. */
    private class Sample(val at: Long, val wheel: Boolean)

    /** Pirate ship id -> her latest [Sample], so a deck of away gunners walks her helms and scans the players once. */
    private val samples = HashMap<Long, Sample>()

    /**
     * A hit landed on mob gunner [mob] and did not kill him: Fabric's AFTER_DAMAGE, filtered by the caller to a [Mob]
     * with the gunner tag. [damage] is what the hit did; [blocked] is a shield taking it. 1.20.1: Fabric API 0.92.6 has no
     * AFTER_DAMAGE, so the fabric side calls this from a LivingEntity.hurt RETURN mixin when the hurt landed.
     */
    fun onHurt(mob: Mob, source: DamageSource, damage: Float, blocked: Boolean) {
        val level = mob.level() as? ServerLevel ?: return
        if (blocked || damage <= 0f || !mob.isAlive) return
        // An egg-mounted gunner on a player's own ship has no crew tag: not a pirate, and never leaves his gun.
        if (PirateShips.CREW_TAG !in mob.tags) return
        val attacker = source.entity as? ServerPlayer ?: return
        val maxHits = EurekaConfig.SERVER.pirateGunnerDismountMaxHits
        if (maxHits <= 0 || PirateShips.peaceful(level)) return
        val now = level.gameTime
        val melee = source.directEntity === attacker

        // Already off his gun: a hit that would have counted starts his return clock over, so he is not snapped back
        // to his gun in the middle of a fight with somebody reaching across the rail.
        away[mob.uuid]?.let { off ->
            val ship = level.shipObjectWorld.loadedShips.getById(off.shipId)
            if (melee || (ship != null && boarding(level, ship, attacker))) off.since = now
            return
        }

        val ship = GunnerMounts.postedShip(level, mob) ?: return // not at a gun, or asleep on a dormant hull
        // One counted hit per cooldown, judged against his own last counted hit and not the shared invulnerableTime,
        // which any damage restarts (a fire tick, a crewmate's stray bolt) and would make a real blow read as a top-up.
        // A top-up of his own counted hit and the other bolts of a multishot volley land inside the spacing.
        grit[mob.uuid]?.let { if (now - it.lastHitAt < HIT_SPACING) return }
        if (!melee && !boarding(level, ship, attacker)) return
        val g = grit.getOrPut(mob.uuid) { Grit(roll(level, maxHits), level.dimensionId) }
        g.lastHitAt = now
        g.hits++
        if (g.hits < g.needed) return

        grit.remove(mob.uuid)
        GunnerMounts.standOff(mob)
        away[mob.uuid] = Away(ship.id, level.dimensionId, now)
        // His crew outfit now rather than on the crew watch's next pass (it skips a mob whose brain is off), and the
        // man who hit him as his first target; HurtByTargetGoal would pick him too, and still rallies his mates.
        PirateCombat.outfit(level, mob)
        mob.target = attacker
    }

    /**
     * (0.1.5) [mob], a gunner of the pirate ship [shipId], went with a Boarding round he fired: off his gun as if he had been
     * fought off it, and back to it by the same rules once he is home. Until then Boarding keeps him.
     */
    fun gone(level: ServerLevel, mob: Mob, shipId: Long) {
        grit.remove(mob.uuid)
        GunnerMounts.standOff(mob)
        away[mob.uuid] = Away(shipId, level.dimensionId, level.gameTime)
        PirateCombat.outfit(level, mob)
    }

    /** Whether [mob] is a gunner off his gun. */
    fun isAway(mob: Mob): Boolean = mob.uuid in away

    /**
     * GunnerMounts' reconcile, once a second, for a gunner off his gun: whether he stays off it, goes back
     * ([Verdict.RETURN], and the reconcile's own paths re-post him), or is let go for good.
     */
    fun tickAway(level: ServerLevel, mob: Mob): Verdict {
        val off = away[mob.uuid] ?: return Verdict.RETURN
        val ship = level.shipObjectWorld.loadedShips.getById(off.shipId)
            ?.takeIf { it.chunkClaimDimension == level.dimensionId }
        if (ship == null) {
            // She stood down to a dormant hull, was taken apart, or is not here: the reconcile takes him from here. A
            // dormant deck keeps him as crew with his papers, and her next assembly re-posts him.
            away.remove(mob.uuid)
            return Verdict.RETURN
        }
        val now = level.gameTime
        // Her pirate wheel is gone (shot out, or broken as she goes ungoverned): no gun of hers will fire again.
        if (!sample(level, ship, now).wheel) {
            away.remove(mob.uuid)
            return Verdict.RELEASE
        }
        val seconds = EurekaConfig.SERVER.pirateGunnerReturnSeconds
        if (seconds < 0.0) return Verdict.STAY
        val quietSince = max(off.since, lastTouched[ship.id] ?: Long.MIN_VALUE)
        if (now - quietSince < (seconds * 20.0).toLong()) return Verdict.STAY
        away.remove(mob.uuid)
        calm(mob)
        return Verdict.RETURN
    }

    /**
     * The ranged rule: [player] is inside the influence border of [ship] (or of a hull welded to her) and touching
     * her or one of them.
     */
    fun boarding(level: ServerLevel, ship: LoadedServerShip, player: ServerPlayer): Boolean {
        val group = ArmadaGroup.idsOf(level, ship)
        val ships = level.shipObjectWorld.loadedShips
        val inside = group.any { id ->
            ships.getById(id)?.let { ShipInfluence.insideBorder(it, player.x, player.y, player.z) } == true
        }
        return inside && touching(level, group, player)
    }

    /**
     * Whether [player] is physically touching any of the ships in [group]: seated aboard, standing on one or carried
     * by one (VS2's carry state), or with his body against a solid block of hers. (0.1.4) The test itself now lives in
     * [ShipTouch.touching], shared with the marine potion pour; this is the same call.
     */
    fun touching(level: ServerLevel, group: Set<Long>, player: ServerPlayer): Boolean =
        ShipTouch.touching(level, group, player)

    /**
     * Look at [ship] once per tick however many of her gunners are away: whether her pirate wheel stands, and whether
     * any player is touching her (or a hull welded to her) right now, which moves [lastTouched].
     */
    private fun sample(level: ServerLevel, ship: LoadedServerShip, now: Long): Sample {
        samples[ship.id]?.let { if (it.at == now) return it }
        val sample = Sample(now, PirateHelm.shipHasPirateWheel(level, ship))
        samples[ship.id] = sample
        val group = ArmadaGroup.idsOf(level, ship)
        if (level.players().any { touching(level, group, it) }) lastTouched[ship.id] = now
        return sample
    }

    /**
     * Before he goes back on his post: whatever he was doing in the fight is stopped, so nothing is left half-done
     * once his brain is off again -- a crossbow drawn for good, a target kept, a path half-walked.
     */
    private fun calm(mob: Mob) {
        for (goal in mob.goalSelector.availableGoals) if (goal.isRunning) goal.stop()
        for (goal in mob.targetSelector.availableGoals) if (goal.isRunning) goal.stop()
        mob.target = null
        mob.navigation.stop()
        if (mob.isUsingItem) mob.stopUsingItem()
        mob.isAggressive = false
    }

    /** How many counted hits a gunner takes: min to max inclusive, min held to 1..max. */
    private fun roll(level: ServerLevel, maxHits: Int): Int {
        val minHits = EurekaConfig.SERVER.pirateGunnerDismountMinHits.coerceIn(1, maxHits)
        return level.random.nextIntBetweenInclusive(minHits, maxHits)
    }

    /**
     * GunnerMounts' reconcile, once a second per level: forget this level's gunners that died or unloaded. One that
     * loads again has papers and no post, and is re-posted like any gunner after a relog.
     */
    fun prune(level: ServerLevel) {
        if (grit.isEmpty() && away.isEmpty()) return
        val dimension = level.dimensionId
        grit.entries.removeIf { (id, g) -> g.dimension == dimension && (level.getEntity(id) as? Mob)?.isAlive != true }
        away.entries.removeIf { (id, a) -> a.dimension == dimension && (level.getEntity(id) as? Mob)?.isAlive != true }
        val ships = away.values.mapTo(HashSet()) { it.shipId }
        lastTouched.keys.retainAll(ships)
        samples.keys.retainAll(ships)
    }

    /** A gunner died or was released: nothing about him is kept. */
    fun forget(id: UUID) {
        grit.remove(id)
        away.remove(id)
    }

    /** Server stopped: every uuid and ship id in here belonged to it. */
    fun reset() {
        grit.clear()
        away.clear()
        lastTouched.clear()
        samples.clear()
    }

    /**
     * The fewest ticks between two counted hits on one gunner: vanilla's half cooldown (LivingEntity.hurt takes a hit
     * in full once the 20-tick hurt cooldown is down to 10, and only tops one up before that).
     */
    private const val HIT_SPACING = 10L
}
