package org.valkyrienskies.eureka.crew

import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.ai.behavior.EntityTracker
import net.minecraft.world.entity.ai.memory.MemoryModuleType
import net.minecraft.world.entity.ai.memory.WalkTarget
import net.minecraft.world.entity.npc.villager.Villager
import net.minecraft.world.entity.schedule.Activity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.shipwright.ShipwrightTalk
import java.util.UUID

/**
 * (0.1.4) Villagers follow a player holding an emerald, the way cows follow wheat.
 *
 * A player with an emerald in his main hand or his off hand tempts every Villager within [TEMPT_RADIUS] blocks. They walk
 * to about [STOP_DISTANCE] blocks from him and stand there looking at him for as long as he holds it, following when he
 * moves. They let go when he puts the emerald away, leaves, changes dimension or gets more than [KEEP_RADIUS] blocks
 * ahead of them. Hired crewmen follow too, aboard a ship or ashore, off their stations included: it is how a captain
 * leads a crewman somewhere. Babies and nitwits follow; wandering traders are not Villagers and do not.
 *
 * ## Steering, not brain surgery
 * The walk is CrewCall's: the villager's WALK_TARGET and LOOK_TARGET memories are set toward the player and
 * re-asserted every tick, which beats the job site's tether and the strolls that would otherwise take the walk target
 * between two looks. Vanilla's own temptation (TemptingSensor and FollowTemptation) is not used: a villager's brain has
 * neither, and adding them means a new sensor type, a brain-provider hook and per-version constructor changes -- and it
 * would run during the villager's panic and raid activities too. This runs in all three versions with the same code.
 *
 * ## Who is left alone
 * A villager riding something (a seated gunner, a passenger in a boat), asleep, trading, frozen (no AI), or in the
 * PANIC, HIDE, RAID or PRE_RAID activity is never tempted, and one already following is let go the moment any of that
 * becomes true. So is a villager carrying out an Armada order that owns his feet: a crewman answering a call
 * (CrewCall), running to a fire (FireBrigade), or a shipwright held at his counter (ShipwrightTalk). Letting go only
 * ever erases a WALK_TARGET or LOOK_TARGET this class set, so an order or a vanilla behaviour that took the villager
 * over keeps its own.
 *
 * ## Two players with emeralds
 * The nearest holder wins, with a [SWITCH_MARGIN] of hysteresis: a villager following one player only changes over to
 * another who is that much nearer, so he does not flip between two players standing side by side.
 *
 * Server switch: villagersFollowEmeralds. Runtime state only, dropped at server stop ([reset]).
 */
object VillagerTemptation {

    /** One villager being led, by whom, and the memories we set, so letting go erases only those. */
    private class Lure(val player: UUID, val dimension: ResourceKey<Level>, val tracker: EntityTracker) {
        val walk = WalkTarget(tracker, WALK_SPEED, CLOSE_ENOUGH)

        // (0.1.4 review) The "stand here" target put in place of someone else's within reach ([steer]): it tracks the
        // villager himself, close enough 0, so the navigator reads his current block when it checks and finds it
        // reached at once, erasing it without solving a path -- even after a ship's drag (after END_WORLD_TICK, before
        // his next brain tick) has carried him into another block. Made afresh each time; only the latest is ours.
        var stand: WalkTarget? = null
    }

    /** Keyed by the villager being led. One map for every dimension; each level's tick works its own entries. */
    private val lured = HashMap<UUID, Lure>()

    /** How close, in blocks, a villager must be to notice the emerald: vanilla's temptation range. */
    private const val TEMPT_RADIUS = 10.0

    /** How far, in blocks, a villager already following keeps following before he gives up. */
    private const val KEEP_RADIUS = 16.0

    /** Within this many blocks of the player a villager stops and stands, looking at him: vanilla's 2.5. */
    private const val STOP_DISTANCE = 2.5

    /** Another holder must be this many blocks nearer than the current one to take a villager over. */
    private const val SWITCH_MARGIN = 3.0

    private const val WALK_SPEED = 0.6f

    /** The walk target's own "close enough", in blocks (the navigator's Manhattan test). */
    private const val CLOSE_ENOUGH = 2

    /** How often, in game ticks, the players holding emeralds look for villagers to tempt. Steering is every tick. */
    private const val SCAN_EVERY = 10L

    /** Once per level per tick, from RadialMenus.tick beside CrewCall. */
    fun tick(level: ServerLevel) {
        if (!EurekaConfig.SERVER.villagersFollowEmeralds) {
            // Switched off while villagers were following: let this level's go.
            if (lured.isNotEmpty()) releaseAll(level)
            return
        }
        if (level.gameTime % SCAN_EVERY == 0L) scan(level)
        if (lured.isEmpty()) return
        val iterator = lured.entries.iterator()
        while (iterator.hasNext()) {
            val (id, lure) = iterator.next()
            if (lure.dimension != level.dimension()) continue
            val villager = level.getEntity(id) as? Villager
            if (villager == null || !villager.isAlive) {
                // Gone, unloaded, or carried to another dimension: nothing of ours is left to erase on him here.
                iterator.remove()
                continue
            }
            val player = level.server.playerList.getPlayer(lure.player)
            if (player == null || !holdsTemptation(player, level) || !eligible(villager) ||
                villager.distanceToSqr(player) > KEEP_RADIUS * KEEP_RADIUS
            ) {
                release(villager, lure)
                iterator.remove()
                continue
            }
            steer(villager, player, lure)
        }
    }

    /** Server stopped: the villagers are gone with it. */
    fun reset() = lured.clear()

    /**
     * Each holder in this level tempts the eligible villagers within [TEMPT_RADIUS]. A villager already following
     * someone changes over only to a holder [SWITCH_MARGIN] blocks nearer than the one he follows.
     */
    private fun scan(level: ServerLevel) {
        val holders = level.players().filter { holdsTemptation(it, level) }
        if (holders.isEmpty()) return
        // The nearest holder for each villager any holder can tempt this scan.
        val best = HashMap<UUID, Pair<ServerPlayer, Double>>()
        val found = HashMap<UUID, Villager>()
        for (player in holders) {
            val near = level.getEntitiesOfClass(Villager::class.java, player.boundingBox.inflate(TEMPT_RADIUS)) {
                it.distanceToSqr(player) <= TEMPT_RADIUS * TEMPT_RADIUS && eligible(it)
            }
            for (villager in near) {
                val d = villager.distanceTo(player).toDouble()
                val held = best[villager.uuid]
                if (held == null || d < held.second) {
                    best[villager.uuid] = player to d
                    found[villager.uuid] = villager
                }
            }
        }
        for ((id, pick) in best) {
            val (player, d) = pick
            val current = lured[id]
            if (current != null) {
                if (current.player == player.uuid) continue
                val leader = level.server.playerList.getPlayer(current.player)
                // His leader still holds the emerald here and is not clearly farther: he stays with him.
                if (leader != null && holdsTemptation(leader, level)) {
                    val villager = found[id] ?: continue
                    if (villager.distanceTo(leader) - d < SWITCH_MARGIN) continue
                }
                // Changing over: drop what we set toward the old leader first.
                found[id]?.let { release(it, current) }
            }
            lured[id] = Lure(player.uuid, level.dimension(), EntityTracker(player, true))
        }
    }

    /**
     * Walk toward the player while farther than [STOP_DISTANCE], else stand; look at him either way. Re-asserted every
     * tick (CrewCall's lesson): anything that took the walk target in between -- a stroll, the job site's tether -- is
     * replaced by ours. Within reach a walk target of ours is erased and his walk stopped, so he stands; any other one is
     * replaced by a stand-in tracking himself ([Lure.stand]), which the navigator erases as reached, so he stands there
     * too.
     *
     * (0.1.4 review) Not ours for that: the navigator's "close enough" is a Manhattan count of blocks, so a villager
     * inside 2.5 straight-line blocks can still be 3 off it, and ours sent him re-pathing to the player while the
     * stroll or tether the gap let in sent him re-pathing away, a full path solve every tick, twitching on the spot. Nor
     * an erase alone with his walk left running: the running walk took up whatever was written into the gap.
     */
    private fun steer(villager: Villager, player: ServerPlayer, lure: Lure) {
        val brain = villager.brain
        if (brain.getMemory(MemoryModuleType.LOOK_TARGET).orElse(null) !== lure.tracker) {
            brain.setMemory(MemoryModuleType.LOOK_TARGET, lure.tracker)
        }
        val walk = brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null)
        if (villager.distanceToSqr(player) > STOP_DISTANCE * STOP_DISTANCE) {
            if (walk !== lure.walk) brain.setMemory(MemoryModuleType.WALK_TARGET, lure.walk)
        } else {
            when {
                walk === lure.walk -> {
                    brain.eraseMemory(MemoryModuleType.WALK_TARGET)
                    villager.navigation.stop()
                }
                walk === lure.stand -> {}
                walk != null -> {
                    val stand = WalkTarget(EntityTracker(villager, false), WALK_SPEED, 0)
                    lure.stand = stand
                    brain.setMemory(MemoryModuleType.WALK_TARGET, stand)
                }
            }
            villager.lookControl.setLookAt(player)
        }
    }

    /** Let [villager] go: erase only the memories this class set, so an order or behaviour that took him keeps its own. */
    private fun release(villager: Villager, lure: Lure) {
        val brain = villager.brain
        val walk = brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null)
        if (walk != null && (walk === lure.walk || walk === lure.stand)) {
            brain.eraseMemory(MemoryModuleType.WALK_TARGET)
        }
        if (brain.getMemory(MemoryModuleType.LOOK_TARGET).orElse(null) === lure.tracker) {
            brain.eraseMemory(MemoryModuleType.LOOK_TARGET)
        }
    }

    /** The switch went off: let every villager of this level go. */
    private fun releaseAll(level: ServerLevel) {
        val iterator = lured.entries.iterator()
        while (iterator.hasNext()) {
            val (id, lure) = iterator.next()
            if (lure.dimension != level.dimension()) continue
            (level.getEntity(id) as? Villager)?.let { release(it, lure) }
            iterator.remove()
        }
    }

    /** Does [player] hold an emerald in either hand, here in [level], alive and not a spectator? */
    private fun holdsTemptation(player: ServerPlayer, level: ServerLevel): Boolean =
        player.level() === level && player.isAlive && !player.isSpectator &&
            (player.mainHandItem.`is`(Items.EMERALD) || player.offhandItem.`is`(Items.EMERALD))

    /**
     * May [villager] be tempted (or keep following)? Not riding, asleep, trading, frozen, panicking or caught up in a
     * raid, and not carrying out an Armada order that owns his feet.
     */
    private fun eligible(villager: Villager): Boolean {
        if (!villager.isAlive || villager.isNoAi || villager.isPassenger || villager.isSleeping || villager.isTrading) {
            return false
        }
        val brain = villager.brain
        if (brain.isActive(Activity.PANIC) || brain.isActive(Activity.HIDE) ||
            brain.isActive(Activity.RAID) || brain.isActive(Activity.PRE_RAID)
        ) {
            return false
        }
        val id = villager.uuid
        return !CrewCall.isAnswering(id) && !FireBrigade.isWorking(id) && !ShipwrightTalk.isAttending(villager)
    }
}
