package org.valkyrienskies.eureka.crew

import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.ai.behavior.BehaviorUtils
import net.minecraft.world.entity.ai.memory.MemoryModuleType
import net.minecraft.world.entity.npc.villager.Villager
import net.minecraft.world.level.Level
import org.valkyrienskies.eureka.path.PathMessages
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Call crewman, from the SHIFT+C wheel: one of the captain's crew walks over to stand by them.
 *
 * Mostly for fire-fighting -- a captain at a blaze wants a hand with a bucket now -- but it serves trading, or
 * anything else a captain wants a crewman at their elbow for. The crewman under the crosshair is the one who
 * comes. With nobody under it, it is whichever of the captain's crew has the shortest walk, and gunners at their
 * guns stay where they are. The walk is FireBrigade's: WALK_TARGET held and re-asserted toward the captain, who
 * may well be moving, until the crewman is within a few blocks or gives up.
 */
object CrewCall {
    private class Job(val captain: UUID, val dimension: ResourceKey<Level>, val giveUpAt: Long) {
        /** The game tick his stand-by ends once he has arrived, or 0 while he is still on the way. */
        var standByUntil = 0L
    }

    /** Keyed by the crewman walking. */
    private val walking = ConcurrentHashMap<UUID, Job>()

    /** Arrived: within this many blocks of the captain. */
    private const val ARRIVED = 3.0
    private const val CLOSE_ENOUGH = 2
    private const val WALK_SPEED = 0.7f
    /** A called crewman stays with the captain this long after arriving, then goes about his day (A8). */
    private const val STAND_BY_TICKS = 20L * 30L
    private const val GIVE_UP_TICKS = 20L * 40L
    private const val SEARCH_RADIUS = 64.0

    /** How many of the nearest crew have their walk worked out to find the shortest. */
    private const val PATH_CANDIDATES = 4

    /** Whether the wheel's Call option has anybody to call. */
    fun anyToCall(level: ServerLevel, player: ServerPlayer): Boolean = candidates(level, player).isNotEmpty()

    fun call(level: ServerLevel, player: ServerPlayer, chosen: Villager?) {
        val aimed = chosen?.takeIf { ShipCrews.isCaptainsCrew(level, it, player.uuid) }
        if (aimed != null) {
            val station = CrewLedger.get(level.server).stationedBerths().firstOrNull { it.villager == aimed.uuid }
            if (station != null) {
                // Named by its label, so the captain knows which gun to stand him down from.
                val gun = station.stationLabel?.let { "gun $it" } ?: "a gun"
                PathMessages.send(
                    player, "${aimed.name.string} is manning $gun -- stand them down first.", PathMessages.Kind.WARN
                )
                return
            }
        }
        val crewman = aimed ?: nearest(level, player)
        if (crewman == null) {
            PathMessages.send(player, "None of your crew is free to come.", PathMessages.Kind.WARN)
            return
        }
        val job = Job(player.uuid, level.dimension(), level.gameTime + GIVE_UP_TICKS)
        walking[crewman.uuid] = job
        if (crewman.distanceTo(player) <= ARRIVED) {
            // Already at the captain's elbow: the stand-by starts here instead of after a walk (A8).
            job.standByUntil = level.gameTime + STAND_BY_TICKS
            stop(crewman)
            PathMessages.send(player, "${crewman.name.string} is standing by.", PathMessages.Kind.GOOD)
            return
        }
        // Named either way, so the captain knows who is coming when nobody was under the crosshair (D15).
        PathMessages.send(
            player,
            if (aimed != null) "${crewman.name.string} is on the way."
            else "Calling the nearest hand, ${crewman.name.string}.",
            PathMessages.Kind.GOOD
        )
    }

    fun tick(level: ServerLevel) {
        if (walking.isEmpty()) return
        val now = level.gameTime
        val iterator = walking.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val job = entry.value
            if (job.dimension != level.dimension()) continue

            val villager = level.getEntity(entry.key) as? Villager
            val captain = level.server.playerList.getPlayer(job.captain)
            if (villager == null || !villager.isAlive || captain == null || captain.level() !== level) {
                villager?.let { stop(it) }
                iterator.remove()
                continue
            }
            if (job.standByUntil > 0L) {
                if (now >= job.standByUntil) {
                    stop(villager)
                    iterator.remove()
                    continue
                }
                // Standing by (A8): he stays with the captain, following if they move, and nothing he would
                // rather be doing -- the job site's tether, a stroll -- takes him off until the time is up.
                if (villager.distanceTo(captain) > ARRIVED) walkTo(villager, captain) else stop(villager)
                villager.lookControl.setLookAt(captain)
                continue
            }
            if (villager.distanceTo(captain) <= ARRIVED) {
                job.standByUntil = now + STAND_BY_TICKS
                stop(villager)
                villager.lookControl.setLookAt(captain)
                PathMessages.send(captain, "${villager.name.string} is standing by.", PathMessages.Kind.GOOD)
                continue
            }
            if (now >= job.giveUpAt) {
                stop(villager)
                iterator.remove()
                PathMessages.send(captain, "${villager.name.string} couldn't find a way to you.", PathMessages.Kind.WARN)
                continue
            }
            // Re-aimed EVERY tick at where the captain is now (D16). Every half second left a gap in which the
            // job site's tether or a stroll took the walk target and he visibly turned away; the sink only
            // re-paths when the target block moves, so holding it costs nothing while the captain stands still.
            walkTo(villager, captain)
        }
    }

    fun reset() = walking.clear()

    /**
     * (0.1.4) Is [villager] answering a call right now, walking to the captain or standing by him? His WALK_TARGET is
     * this class's then, so VillagerTemptation leaves him alone.
     */
    fun isAnswering(villager: UUID): Boolean = walking.containsKey(villager)

    /** The captain's own crew within reach of them, gunners at their guns left out. */
    private fun candidates(level: ServerLevel, player: ServerPlayer): List<Villager> {
        val ledger = CrewLedger.get(level.server)
        val gunners = gunners(level)
        return level.getEntitiesOfClass(Villager::class.java, player.boundingBox.inflate(SEARCH_RADIUS)) { villager ->
            villager.isAlive && villager.uuid !in gunners &&
                ledger.crewOf(villager.uuid)?.let { ledger.crew(it) }?.captain == player.uuid
        }
    }

    private fun gunners(level: ServerLevel): Set<UUID> =
        CrewLedger.get(level.server).stationedBerths().mapTo(HashSet()) { it.villager }

    /**
     * Shortest WALK among the few nearest, not the shortest line: a crewman one deck down is close as the crow
     * flies and a long way round by the ladder. Falls back to the nearest when no path can be worked out.
     */
    private fun nearest(level: ServerLevel, player: ServerPlayer): Villager? {
        val near = candidates(level, player).sortedBy { it.distanceToSqr(player) }
        if (near.isEmpty()) return null
        val target = player.blockPosition()
        var best: Villager? = null
        var bestNodes = Int.MAX_VALUE
        for (villager in near.take(PATH_CANDIDATES)) {
            val path = villager.navigation.createPath(target, CLOSE_ENOUGH) ?: continue
            if (!path.canReach()) continue
            if (path.nodeCount < bestNodes) {
                bestNodes = path.nodeCount
                best = villager
            }
        }
        return best ?: near.first()
    }

    private fun walkTo(villager: Villager, captain: ServerPlayer) {
        if (villager.isSleeping) villager.stopSleeping()
        BehaviorUtils.setWalkAndLookTargetMemories(
            villager, BlockPos.containing(captain.x, captain.y, captain.z), WALK_SPEED, CLOSE_ENOUGH
        )
    }

    private fun stop(villager: Villager) {
        villager.brain.eraseMemory(MemoryModuleType.WALK_TARGET)
    }
}
