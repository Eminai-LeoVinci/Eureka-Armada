package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.npc.villager.Villager
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.crew.GunStations
import org.valkyrienskies.eureka.crew.GunnerMounts
import org.valkyrienskies.eureka.pirate.PirateGunnerDismount
import org.valkyrienskies.eureka.pirate.PirateShips
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.getShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider
import java.util.UUID
import kotlin.math.abs

/**
 * (0.1.5) Boarding: whoever fired the gun is brought to where the ball comes down.
 *
 * ## Who (owner, 12-22)
 * Only the one at the gun. A gun fired by a player's own hand moves that player. One fired on an order moves the mob
 * serving it, a villager at his station or a mob gunner at his post, and never the captain who gave the order.
 *
 * ## Always last
 * The arrival waits for the tick after the hit. By then every block the round breaks is gone, on the server and on every
 * client's screen, its explosion is over and any Windburst has blown: nobody arrives inside a block that is about to go.
 *
 * ## Where
 * A hit on a ship puts them on that ship ([place]). From above, that is on the deck beside the hole. From the side it is
 * the first place along the ball's own path, through the hole it made, with room for a body and a floor; failing one, the
 * hole itself, which the blocks a round breaks always leave tall enough. Breach goes in deeper, so its passenger does too.
 * If nothing broke they stand in front of it. A ball that ends in the sea leaves them on the water where it went in, not
 * on the bottom where it stopped.
 *
 * ## What it costs
 * An ender pearl's damage, then [shielded] for cannonEnchantBoardingShieldSeconds: nothing hurts them, their own fire
 * and lightning included, and then everything does. A mob is never killed by the trip itself.
 *
 * ## A gunner who has gone over ([Visit])
 * A villager, or a mob a captain put at a gun, is back at his gun after cannonEnchantBoardingGunnerSeconds. A pirate stays
 * for as long as he is aboard her, and fights; one whose ball met no ship is fetched back like the others. Until then his
 * gun has nobody at it. The chunks round him are kept loaded
 * meanwhile, and a server that stops brings everyone home first: none of this is saved.
 */
object Boarding {

    private class Arrival(
        val dimension: ResourceKey<Level>,
        val who: UUID,
        /** The rear of the gun he was serving; null for a player. */
        val gun: BlockPos?,
        val ship: Long?,
        /** The last block the round struck, in its ship's shipyard, and its line of flight there. */
        val spot: BlockPos,
        val heading: Vector3d,
        val fromAbove: Boolean,
        /** Where it went into the sea, in the world; null for a hit. */
        val splash: Vec3?,
        val due: Long
    )

    private class Visit(
        val dimension: ResourceKey<Level>, val gun: BlockPos, val home: Long?, val host: Long?, val pirate: Boolean, var until: Long
    )

    private val arrivals = ArrayList<Arrival>()
    private val visits = HashMap<UUID, Visit>()

    /** Who has just arrived, and the game time their shield ends. */
    private val shields = HashMap<UUID, Long>()

    /** The mob serving the gun whose rear is [gun], who goes with a round it fires on an order. */
    fun gunnerAt(level: ServerLevel, gun: BlockPos): Mob? = GunStations.gunnerAt(level, gun) ?: GunnerMounts.gunnerAt(level, gun)

    /** Whether [who] arrived so lately that nothing hurts them yet. */
    @JvmStatic
    fun shielded(who: Entity): Boolean {
        if (shields.isEmpty()) return false
        val until = shields[who.uuid] ?: return false
        return who.level().gameTime < until
    }

    /** Whether the mob [id] is away from his gun with a boarding round. */
    fun visiting(id: UUID): Boolean = visits.isNotEmpty() && id in visits

    /** Whether the gun whose rear is [gun] stands empty because its gunner went with his ball. */
    fun gunLeft(gun: BlockPos): Boolean = visits.isNotEmpty() && visits.values.any { it.gun == gun }

    /** A round struck [spot] at the world point [where], flying along [heading]; [bored] if Breach took it there. */
    fun hit(level: ServerLevel, who: UUID, gun: BlockPos?, spot: BlockPos, where: Vec3, heading: Vec3, bored: Boolean) {
        val ship = level.getLoadedShipManagingPos(spot)
        // A ship on her way out of the world: there is nowhere to put anybody.
        if (ship == null && level.getShipManagingPos(spot) != null) return
        val dir = Vector3d(heading.x, heading.y, heading.z)
        val at = Vector3d(where.x, where.y, where.z)
        if (ship != null) {
            ship.worldToShip.transformDirection(dir)
            ship.worldToShip.transformPosition(at)
        }
        if (dir.lengthSquared() < 1.0e-12) dir.set(0.0, -1.0, 0.0) else dir.normalize()
        val falling = dir.y < 0.0
        val fromAbove = if (bored) falling && -dir.y >= maxOf(abs(dir.x), abs(dir.z)) else falling && enteredByTop(level, spot, at, dir)
        arrivals.add(Arrival(level.dimension(), who, gun, ship?.id, spot.immutable(), dir, fromAbove, null, level.gameTime + 1))
    }

    /** A round that went into the sea at [splash] and met no ship there. */
    fun miss(level: ServerLevel, who: UUID, gun: BlockPos?, splash: Vec3) {
        arrivals.add(
            Arrival(level.dimension(), who, gun, null, BlockPos.containing(splash), Vector3d(0.0, -1.0, 0.0), false, splash, level.gameTime + 1)
        )
    }

    /**
     * Where the round flying [from] to [to] went into water, given where it had already ([sofar]): the first wet point of
     * the stretch it is in now, null once it is out in the air again.
     */
    fun wake(level: ServerLevel, from: Vec3, to: Vec3, sofar: Vec3?): Vec3? {
        var splash = sofar
        val length = from.distanceTo(to)
        val steps = (length * 2.0).toInt() + 1
        // Up to a hair short of the end, which may be the face of the block that stopped it.
        val last = 1.0 - 0.01 / maxOf(length, 0.02)
        for (i in 1..steps) {
            val at = from.lerp(to, minOf(i.toDouble() / steps, last))
            val wet = level.getFluidState(BlockPos.containing(at)).`is`(FluidTags.WATER)
            splash = if (wet) splash ?: at else null
        }
        return splash
    }

    fun tick(level: ServerLevel) {
        val now = level.gameTime
        if (arrivals.isNotEmpty()) {
            val due = arrivals.filter { it.dimension == level.dimension() && now >= it.due }
            arrivals.removeAll(due)
            for (arrival in due) arrive(level, arrival)
        }
        if (visits.isNotEmpty()) watch(level, now)
        if (shields.isNotEmpty() && now % 20L == 0L) shields.values.removeIf { it <= now }
    }

    private fun arrive(level: ServerLevel, arrival: Arrival) {
        val who = level.getEntity(arrival.who) as? LivingEntity ?: return
        if (!who.isAlive || who.isSpectator || who.isSleeping) return
        val ship = arrival.ship?.let { level.shipObjectWorld.loadedShips.getById(it) ?: return }
        val to = (if (arrival.splash != null) afloat(level, arrival.splash, who) else {
            place(level, arrival, who)?.let { spot ->
                val at = ship?.shipToWorld?.transformPosition(Vector3d(spot)) ?: spot
                Vec3(at.x, at.y, at.z)
            }
        }) ?: return
        if (!level.worldBorder.isWithinBounds(BlockPos.containing(to))) return

        val gun = arrival.gun
        if (who is Mob && gun != null) leaveGun(level, who, gun, ship)
        val cfg = EurekaConfig.SERVER
        move(level, who, to, ship)
        // A pirate comes to fight: straight for whoever is nearest where he has landed.
        if (who is Mob && visits[who.uuid]?.pirate == true) {
            level.getNearestPlayer(who, PIRATE_EYES)?.let { if (!it.isCreative && !it.isSpectator) who.target = it }
        }
        // The pearl's price, and no more: a mob is left standing whatever it had left.
        var damage = cfg.cannonEnchantBoardingDamage.toFloat()
        if (who is Mob) damage = minOf(damage, who.health - 1.0f)
        if (damage > 0.0f) {
            shields.remove(who.uuid)
            who.invulnerableTime = 0
            who.hurtServer(level, level.damageSources().enderPearl(), damage)
        }
        val shield = (cfg.cannonEnchantBoardingShieldSeconds * 20.0).toLong()
        if (shield > 0L) shields[who.uuid] = level.gameTime + shield
    }

    private fun move(level: ServerLevel, who: LivingEntity, to: Vec3, ship: LoadedServerShip?) {
        flash(level, who.position())
        if (who.isPassenger) who.stopRiding()
        // The chunk he lands in is running because the ball was in it; this keeps it so until he is settled there.
        CannonShot.keepLoaded(level, ChunkPos(BlockPos.containing(to)), 2)
        who.teleportTo(to.x, to.y, to.z)
        who.deltaMovement = Vec3.ZERO
        who.resetFallDistance()
        // Carried by her from this tick on, rather than once he has touched her deck.
        if (ship != null) (who as IEntityDraggingInformationProvider).draggingInformation.lastShipStoodOn = ship.id
        // A plain teleport to everyone watching a mob, past VS2's ship-relative updates (see CrewOverboard.rescue).
        if (who !is ServerPlayer) level.chunkSource.sendToTrackingPlayers(who, ClientboundEntityPositionSyncPacket.of(who))
        flash(level, to)
    }

    private fun flash(level: ServerLevel, at: Vec3) {
        level.playSound(null, at.x, at.y, at.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 1.0f, 1.0f)
        level.sendParticles(ParticleTypes.PORTAL, at.x, at.y + 1.0, at.z, 40, 0.3, 0.6, 0.3, 0.5)
    }

    // region Where to stand

    /** A spot for [who], feet at the point given, in the space the struck block is in; null if there is none at all. */
    private fun place(level: ServerLevel, arrival: Arrival, who: LivingEntity): Vector3d? {
        val body = Body(who.bbWidth.toDouble(), who.bbHeight.toDouble())
        val spot = arrival.spot
        if (arrival.fromAbove) for (height in ON_DECK) beside(level, spot, body, height..height)?.let { return it }

        if (solid(level, spot)) {
            // Nothing broke: in front of it, back along the way it came.
            val back = open(level, spot, Vector3d(arrival.heading).negate(), IN_FRONT)
            return standIn(level, back, body, FLOOR_REACH) ?: standIn(level, back, body, NO_FLOOR) ?: beside(level, spot, body, ANYWHERE)
        }
        val hole = listOf(spot)
        val inside = open(level, spot, arrival.heading, INSIDE)
        return standIn(level, inside, body, FLOOR_REACH)
            ?: standIn(level, hole, body, FLOOR_REACH)
            ?: beside(level, spot, body, ANYWHERE)
            ?: standIn(level, hole, body, NO_FLOOR)
            ?: standIn(level, inside, body, NO_FLOOR)
    }

    private class Body(val width: Double, val height: Double)

    /** The open cells after [spot] along [heading], nearest first, up to [reach] blocks on or the first thing in the way. */
    private fun open(level: ServerLevel, spot: BlockPos, heading: Vector3d, reach: Double): List<BlockPos> {
        val cells = ArrayList<BlockPos>()
        val at = Vector3d(spot.x + 0.5, spot.y + 0.5, spot.z + 0.5)
        val step = Vector3d(heading).mul(0.1)
        var last = spot
        repeat((reach * 10.0).toInt()) {
            at.add(step)
            val cell = BlockPos.containing(at.x, at.y, at.z)
            if (cell == last) return@repeat
            if (solid(level, cell)) return cells
            cells.add(cell)
            last = cell
        }
        return cells
    }

    /** The first of [cells] a body has room in, with a floor no more than [floor] blocks under it; below 0 asks for none. */
    private fun standIn(level: ServerLevel, cells: List<BlockPos>, body: Body, floor: Int): Vector3d? {
        for (cell in cells) {
            // The ball came in at the height of his chest as likely as at his feet.
            for (feet in arrayOf(cell.below(), cell)) {
                val y = feetIn(level, feet, body) ?: continue
                if (floor >= 0 && !floorUnder(level, feet, floor)) continue
                return Vector3d(feet.x + 0.5, y + LIFT, feet.z + 0.5)
            }
        }
        return null
    }

    /**
     * The nearest place to stand round [spot], on something solid, with its feet at one of [heights] over that block: 1 is
     * on the deck beside the hole. One with a clear line to the hit is taken before one behind a wall.
     */
    private fun beside(level: ServerLevel, spot: BlockPos, body: Body, heights: IntRange): Vector3d? {
        var walled: Vector3d? = null
        val from = Vector3d(spot.x + 0.5, spot.y + (if (heights.first > 0) 1.5 else 0.5), spot.z + 0.5)
        for (off in ring) {
            for (dy in heights.sortedBy { abs(it - heights.last) }) {
                val feet = spot.offset(off.x, dy, off.z)
                val y = feetIn(level, feet, body) ?: continue
                if (!floorUnder(level, feet, 0)) continue
                val at = Vector3d(feet.x + 0.5, y + LIFT, feet.z + 0.5)
                if (clear(level, from, Vector3d(at).add(0.0, 1.0, 0.0))) return at
                if (walled == null) walled = at
            }
        }
        return walled
    }

    /** Every column within [RING] of the middle one, nearest first. */
    private val ring: List<BlockPos> by lazy {
        (-RING..RING).flatMap { x -> (-RING..RING).map { z -> BlockPos(x, 0, z) } }
            .filter { it.x * it.x + it.z * it.z <= RING * RING }
            .sortedBy { it.x * it.x + it.z * it.z }
    }

    /** The height of the feet of a body standing in [cell], or null if it does not fit there. */
    private fun feetIn(level: ServerLevel, cell: BlockPos, body: Body): Double? {
        if (!level.hasChunkAt(cell)) return null
        val shape = level.getBlockState(cell).getCollisionShape(level, cell)
        val top = if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y)
        if (top > STEP) return null
        val half = body.width * 0.5
        val y = cell.y + top
        val room = AABB(
            cell.x + 0.5 - half, y + 0.01, cell.z + 0.5 - half, cell.x + 0.5 + half, y + body.height, cell.z + 0.5 + half
        )
        return if (level.noCollision(null, room)) y else null
    }

    private fun floorUnder(level: ServerLevel, feet: BlockPos, reach: Int): Boolean =
        solid(level, feet) || (0..reach).any { solid(level, feet.below(1 + it)) }

    private fun solid(level: ServerLevel, pos: BlockPos): Boolean =
        !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty

    /** Whether nothing solid is between [from] and [to], which are in the same space. */
    private fun clear(level: ServerLevel, from: Vector3d, to: Vector3d): Boolean {
        val steps = (from.distance(to) * 4.0).toInt() + 1
        val at = Vector3d()
        for (i in 1..steps) {
            from.lerp(to, i.toDouble() / steps, at)
            if (solid(level, BlockPos.containing(at.x, at.y, at.z))) return false
        }
        return true
    }

    /** Whether a round meeting [spot] at [at] came in through the top of it. */
    private fun enteredByTop(level: ServerLevel, spot: BlockPos, at: Vector3d, dir: Vector3d): Boolean {
        // Read before anything is broken, so this is still the block it struck.
        val shape = level.getBlockState(spot).getCollisionShape(level, spot)
        val top = spot.y + if (shape.isEmpty) 1.0 else shape.max(Direction.Axis.Y)
        return abs(at.y - top) < 1.0e-3 && dir.y < 0.0
    }

    /** On the sea over [splash]: his feet at its surface, or as near above it as there is room. */
    private fun afloat(level: ServerLevel, splash: Vec3, who: LivingEntity): Vec3 {
        var cell = BlockPos.containing(splash)
        var up = 0
        while (up++ < SEA_DEEP && level.getFluidState(cell.above()).`is`(FluidTags.WATER)) cell = cell.above()
        var y = cell.y + level.getFluidState(cell).getHeight(level, cell).toDouble()
        val half = who.bbWidth * 0.5
        repeat(8) {
            val room = AABB(splash.x - half, y + 0.01, splash.z - half, splash.x + half, y + who.bbHeight, splash.z + half)
            if (level.noCollision(who, room)) return Vec3(splash.x, y, splash.z)
            y = Math.floor(y) + 1.0
        }
        return Vec3(splash.x, y, splash.z)
    }

    // endregion

    // region Gunners away

    private fun leaveGun(level: ServerLevel, who: Mob, gun: BlockPos, host: LoadedServerShip?) {
        val home = level.getLoadedShipManagingPos(gun)?.id
        val stay = (EurekaConfig.SERVER.cannonEnchantBoardingGunnerSeconds * 20.0).toLong().coerceAtLeast(0L)
        val pirate = PirateShips.CREW_TAG in who.tags && home != null
        when {
            who is Villager && GunStations.gunnerAt(level, gun) === who -> GunStations.standOff(level, who)
            pirate -> PirateGunnerDismount.gone(level, who, home!!)
            else -> GunnerMounts.standOff(who)
        }
        visits[who.uuid] = Visit(level.dimension(), gun, home, host?.id, pirate, level.gameTime + stay)
    }

    private fun watch(level: ServerLevel, now: Long) {
        val each = visits.entries.toList()
        for ((id, visit) in each) {
            if (visit.dimension != level.dimension()) continue
            val who = level.getEntity(id) as? Mob
            if (who == null || !who.isAlive) {
                visits.remove(id)
                continue
            }
            if (now % 20L == 0L) CannonShot.keepLoaded(level, who.chunkPosition(), 2)
            if (now < visit.until) continue
            if (visit.pirate && aboard(level, who, visit.host)) {
                visit.until = now + 20L
                continue
            }
            visits.remove(id)
            // A pirate put over the side in the fight is his own ship's business again: her crew watch hauls him home or
            // gives him up, by its own rules.
            if (!visit.pirate || visit.host == null) goHome(level, who, visit)
        }
    }

    private fun aboard(level: ServerLevel, who: Mob, host: Long?): Boolean {
        if (who.isInWater) return false
        val ship = host?.let { level.shipObjectWorld.loadedShips.getById(it) } ?: return false
        return (AutoGunnery.hullDistanceSq(ship, who.position()) ?: return false) <= ABOARD_SQ
    }

    /**
     * Back to his gun, or beside it if he cannot have it. A mob gunner is re-posted by the once-a-second reconcile, a
     * pirate when the fight is over ([PirateGunnerDismount]).
     */
    private fun goHome(level: ServerLevel, who: Mob, visit: Visit) {
        val ship = visit.home?.let { level.shipObjectWorld.loadedShips.getById(it) }
        // Her gone, or taken apart: he is where he is.
        if (visit.home != null && ship == null) return
        val gunStands = level.getBlockEntity(visit.gun) is CannonBlockEntity
        flash(level, who.position())
        if (gunStands && who is Villager && GunStations.stationNow(level, who.uuid, visit.gun)) return
        val at = beside(level, visit.gun, Body(who.bbWidth.toDouble(), who.bbHeight.toDouble()), BESIDE_GUN) ?: return
        val world = ship?.shipToWorld?.transformPosition(Vector3d(at)) ?: at
        move(level, who, Vec3(world.x, world.y, world.z), ship)
    }

    /** The server is stopping: everyone home, so nobody is saved on a stranger's deck with a gun waiting for him. */
    fun recallAll(server: MinecraftServer) {
        for ((id, visit) in visits.entries.toList()) {
            val level = server.getLevel(visit.dimension) ?: continue
            val who = level.getEntity(id) as? Mob ?: continue
            if (who.isAlive) goHome(level, who, visit)
        }
        visits.clear()
    }

    /** Server stopped. */
    fun reset() {
        arrivals.clear()
        visits.clear()
        shields.clear()
    }

    // endregion

    /** How far on through the hole, and back in front of an unbroken block, a place to stand is looked for, in blocks. */
    private const val INSIDE = 8.0
    private const val IN_FRONT = 3.0

    /** How far under a body a floor still counts, and the mark for not asking for one. */
    private const val FLOOR_REACH = 4
    private const val NO_FLOOR = -1

    /** Heights over the struck block a body may stand at. The deck it was in is looked over for the whole of [RING] first. */
    private val ON_DECK = intArrayOf(1, 0, 2, -1)
    private val ANYWHERE = -3..1
    private val BESIDE_GUN = -2..0

    private const val RING = 7

    /** The highest thing in a cell a body still stands in it on: a slab, a carpet. */
    private const val STEP = 0.6

    /** A hair off the floor, so a rolling deck does not have him in it. */
    private const val LIFT = 0.05

    private const val SEA_DEEP = 128
    private const val PIRATE_EYES = 32.0

    /** Within this of her hull (squared, blocks) he is still aboard. */
    private const val ABOARD_SQ = 9.0
}
