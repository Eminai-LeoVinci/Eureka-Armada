package org.valkyrienskies.eureka.ship

import io.netty.buffer.Unpooled
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.Vec3
import org.joml.Intersectiond
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.joml.primitives.AABBdc
import org.joml.primitives.AABBic
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaPotions.MarineDose
import org.valkyrienskies.eureka.EurekaPotions.MarineEffect
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * (0.1.4) The clouds of the lingering ship potions. Owner, 12-18: "the lingering cloud will outline & surround the
 * ship's hull, it will remain on the surface of the water and go no higher. It will leave a cloud trail from the rear
 * of the ship's hull, that cloud trail behind lingers for 7 seconds before fading. Any ship that touches the lingering
 * cloud will gain the effect too."
 *
 * ## Her cloud
 * A lingering ship potion that lands on a ship doses her first (ShipMarine.potionLanded), then [landed] sets the cloud
 * flag of that effect on every hull of her vessel that took it ([EurekaShipControl.marineThawCloud] /
 * [EurekaShipControl.marineFireCloud], saved). The cloud rides her for as long as the effect lasts, so a later dose that
 * stretches the effect stretches the cloud too, and it comes back with her after a restart. It has two parts:
 *  - her OUTLINE: a ring [OUTLINE_MARGIN] wide round her hull as it meets the water (HullOutline: her columns from her
 *    keel to a block over her waterline; test fix 12-18, it was her box), lying flat on the water at her waterline
 *    ([surfaceY]), or at her keel when there is no water under her -- an airship carries it in the air;
 *  - her TRAIL: while she makes way, a piece is dropped off whichever end of her trails her motion, her stern when she
 *    sails ahead, every [TRAIL_SPACING] blocks she travels (further apart when she is fast, so a trail never holds more
 *    than [TRAIL_PIECES]). Each piece is a disc of radius [TRAIL_RADIUS] on the water that lingers whole for
 *    [TRAIL_TICKS] (the owner's 7 seconds) and then fades as its last swirls die, and goes at once when her effect
 *    runs out.
 * Another vessel whose hull touches her outline or a piece of her trail gets the effect until the cloud ship's own end,
 * never longer and never cutting a longer one of hers short (ShipMarine.spread), and no cloud of her own: there is no
 * chain reaction.
 *
 * ## A free cloud
 * A lingering ship potion that lands off any ship, or on a hull that can't take a dose, leaves a cloud on the water
 * where it landed. A thrown potion sinks to the seabed before it breaks, so the cloud is lifted to the surface above
 * ([surfaceY]); on land it lies where the potion broke, as vanilla's does. It keeps vanilla's numbers: radius
 * [FREE_RADIUS], shrinking to nothing over [FREE_TICKS] ticks and by [FREE_USE] for each vessel it doses. Any vessel that
 * touches it gets the full dose once, and no cloud of her own. Not saved: a restart loses at most half a minute of it.
 *
 * ## Touching
 * Every [CONTACT_PERIOD] ticks: another vessel touches an outline when a cell of her own ring (HullOutline) lies within
 * [RING_REACH] of a cell of the cloud ring (a spatial hash of the cloud rings' cells, a budget of look-ups a pass); a
 * trail piece or a free cloud is the square box round its disc, tested against her voxel box as she lies. A cloud ship's own vessel never touches her own cloud.
 *
 * ## The look
 * The particles are the client's (MarineCloudsClient), from one small `marine_clouds` snapshot per level ([snapshot]):
 * which hulls carry a cloud and how long it has left, and the free clouds. The client lays her outline round her where
 * it draws her and drops its own trail behind her by the same rule as here, so a cloud never lags a moving ship and the
 * trail costs no traffic. A snapshot goes out at once when something changes, once a second while there is anything to
 * show, and once more, empty, when nothing is left.
 *
 * Server thread only, like ShipMarine. Nothing here is saved but the flags.
 */
object MarineClouds {

    /**
     * The server's end of the `marine_clouds` payload (MarineNetworkingFabric): a snapshot to one player. Installed by
     * the loader; null, and nothing sent, until it is.
     */
    var sender: ((ServerPlayer, ByteArray) -> Unit)? = null

    /**
     * A piece of a ship's trail: where it lies, when it was dropped, whose vessel and hull dropped it, its effects' ends
     * (by MarineEffect ordinal, 0 for none: [endsOf]) and (0.1.4) her cannon resistance level.
     */
    private class Piece(
        val x: Double, val y: Double, val z: Double, val born: Long, val root: Long, val from: Long,
        val ends: LongArray, val defenseLevel: Int
    ) {
        /** [TRAIL_TICKS] after it was dropped, or when its effects run out, whichever is sooner. */
        val until: Long = min(born + TRAIL_TICKS, ends.max())
    }

    /** A free cloud on the water: where, since when, its dose, how often it has dosed and which vessels it has. */
    private class FreeCloud(val x: Double, val y: Double, val z: Double, val born: Long, val dose: MarineDose) {
        var used = 0
        val dosed = LongOpenHashSet()

        /** Vanilla's: shrinking by [FREE_SHRINK] a tick, and by [FREE_USE] for each vessel dosed. */
        fun radius(now: Long): Double = FREE_RADIUS - FREE_SHRINK * (now - born) - FREE_USE * used
    }

    /**
     * One cloud hull's trail state: where her last piece went, and her waterline, looked up every [SURFACE_PERIOD].
     * [surfaceKnown] gates the first lookup: a "never" of Long.MIN_VALUE in surfaceAt overflowed `now - surfaceAt` to a
     * negative, so the waterline was never looked up at all and her band sat at y = 0.
     */
    private class Trail {
        var lastX = 0.0
        var lastZ = 0.0
        var dropped = false
        var surfaceY = 0.0
        var surfaceAt = 0L
        var surfaceKnown = false
    }

    /** A zone a ship can touch: its box, whose vessel it belongs to (0 for a free cloud), and what it passes on. */
    private class Zone(val root: Long, val from: Long, val ends: LongArray, val defenseLevel: Int, val cloud: FreeCloud?) {
        val box = Obb()
    }

    /**
     * What touching some zones gave one vessel this pass: the latest end of each effect (by ordinal), the hull that did
     * it, and (0.1.4) the cannon resistance level that goes with its end.
     */
    private class Spread(val ship: LoadedServerShip) {
        val ends = LongArray(MarineEffect.entries.size)
        val froms = LongArray(MarineEffect.entries.size)
        var defenseLevel = 0
    }

    /** One level's clouds. */
    private class LevelState {
        /** The hulls carrying a cloud, from ShipMarine's index (and at once from [landed]). */
        val auras = LongOpenHashSet()
        val trails = Long2ObjectOpenHashMap<Trail>()
        val pieces = ArrayList<Piece>()
        val clouds = ArrayList<FreeCloud>()

        /** Something changed that the clients must hear of before the next periodic snapshot. */
        var dirty = false

        /** The last snapshot sent had something in it, so an empty one is owed once there is nothing left. */
        var shown = false
        var nextSnapshotAt = Long.MIN_VALUE

        val quiet: Boolean get() = auras.isEmpty() && pieces.isEmpty() && clouds.isEmpty()
    }

    private val levels = HashMap<ResourceKey<Level>, LevelState>()

    /** The server's own footprint scratch (the client has its own); server thread only. */
    private val footprint = Footprint()

    // ---- From ShipMarine -----------------------------------------------------------------------------------------

    /**
     * A lingering ship potion landed at [at] (world): on [ship], whose vessel this [dose] has just reached, or off any
     * ship (null, also for a hull that couldn't take it). On her, her cloud starts: the flag of the dose's effect on
     * every hull of hers whose effect is running. Off a ship, a free cloud on the water where it landed.
     */
    fun landed(level: ServerLevel, ship: LoadedServerShip?, dose: MarineDose, at: Vec3) {
        val state = state(level)
        val now = level.gameTime
        if (ship == null) {
            val y = surfaceY(level, at.x, at.z, at.y)
            state.clouds.add(FreeCloud(at.x, y, at.z, now, dose))
            state.dirty = true
            return
        }
        val ships = level.shipObjectWorld.loadedShips
        var hulls = 0
        for (id in ArmadaGroup.idsOf(level, ship)) {
            val control = ships.getById(id)?.getAttachment(EurekaShipControl::class.java) ?: continue
            if (ShipMarine.endOf(control, dose.effect) <= now) continue
            ShipMarine.setCloud(control, dose.effect, true)
            state.auras.add(id)
            hulls++
        }
        if (hulls == 0) return
        state.dirty = true
    }

    /**
     * ShipMarine's index, once a second: the hulls of this level that carry a cloud right now. A hull that stops being
     * one takes her trail state with her; her trail pieces live out their own time.
     */
    fun indexed(level: ServerLevel, auras: LongOpenHashSet) {
        val state = levels[level.dimension()]
        if (state == null) {
            if (auras.isEmpty()) return
            state(level).auras.addAll(auras)
            return
        }
        if (state.auras != auras) {
            state.dirty = true
            state.auras.clear()
            state.auras.addAll(auras)
        }
        state.trails.keys.retainAll(state.auras)
    }

    /** A dose or a spread moved an end on this level: tell the clients at once, if any cloud is showing here. */
    fun changed(level: ServerLevel) {
        val state = levels[level.dimension()] ?: return
        if (!state.quiet) state.dirty = true
    }

    /** Whether [control]'s hull carries a cloud right now: a bit per effect (1 shl ordinal), 0 for none. */
    fun maskOf(control: EurekaShipControl, now: Long): Int {
        var mask = 0
        for (effect in MarineEffect.entries) {
            if (ShipMarine.cloudOf(control, effect) && ShipMarine.endOf(control, effect) > now) mask = mask or bit(effect)
        }
        return mask
    }

    /** (0.1.4) [control]'s end of each effect in [mask], by ordinal; 0 for an effect not in it. */
    private fun endsOf(control: EurekaShipControl, mask: Int): LongArray = LongArray(MarineEffect.entries.size) {
        if (mask and (1 shl it) != 0) ShipMarine.endOf(control, MarineEffect.entries[it]) else 0L
    }

    /** A free cloud's zone passes nothing on: it doses instead. */
    private val NO_ENDS = LongArray(MarineEffect.entries.size)

    @JvmStatic
    fun bit(effect: MarineEffect): Int = 1 shl effect.ordinal

    // ---- The tick ------------------------------------------------------------------------------------------------

    /**
     * Once per server world tick (from ShipMarine.tick): drop trail pieces behind every moving cloud hull, every
     * [CONTACT_PERIOD] ticks let the old pieces and clouds go and test what touches them, and keep the clients told.
     * Nothing but a map lookup on a level with no cloud.
     */
    fun tick(level: ServerLevel) {
        val state = levels[level.dimension()] ?: return
        val now = level.gameTime
        if (state.quiet) {
            if (state.shown) send(level, state, now)
            return
        }
        if (state.auras.isNotEmpty()) dropTrail(level, state, now)
        if (now % CONTACT_PERIOD == 0L) {
            state.pieces.removeIf { now >= it.until }
            if (state.clouds.removeIf { it.radius(now) < FREE_MIN_RADIUS }) state.dirty = true
            contact(level, state, now)
        }
        if (state.dirty || now >= state.nextSnapshotAt) send(level, state, now)
    }

    /**
     * Drop a piece behind each cloud hull making way: off the end of her footprint that trails her motion,
     * [TRAIL_OFFSET] past it, once she is [TRAIL_SPACING] (or more when fast) from her last piece. The trail carries
     * her ends as they are now; a later dose reaches the pieces dropped after it.
     */
    private fun dropTrail(level: ServerLevel, state: LevelState, now: Long) {
        val ships = level.shipObjectWorld.loadedShips
        val ids = state.auras.iterator()
        while (ids.hasNext()) {
            val id = ids.nextLong()
            val ship = ships.getById(id) ?: continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            val mask = maskOf(control, now)
            if (mask == 0) continue
            val velocity = ship.velocity
            val speed = sqrt(velocity.x() * velocity.x() + velocity.z() * velocity.z())
            if (speed < TRAIL_MIN_SPEED) continue
            val box = ship.shipAABB ?: continue
            val print = footprint.of(box, ship.shipToWorld, ship.worldAABB)
            val dx = -velocity.x() / speed
            val dz = -velocity.z() / speed
            val reach = print.reach(dx, dz) + TRAIL_OFFSET
            val px = print.cx + dx * reach
            val pz = print.cz + dz * reach
            val trail = state.trails.getOrPut(id) { Trail() }
            if (trail.dropped) {
                val gap = trailSpacing(speed)
                val ox = px - trail.lastX
                val oz = pz - trail.lastZ
                if (ox * ox + oz * oz < gap * gap) continue
            }
            trail.lastX = px
            trail.lastZ = pz
            trail.dropped = true
            state.pieces.add(
                Piece(
                    px, surfaceY(level, px, pz, print.keel), pz, now, ArmadaGroup.rootOf(level, ship).id, id,
                    endsOf(control, mask), ShipMarine.defenseLevel(control, now)
                )
            )
        }
        // A runaway safety net, never reached in play: the oldest go first.
        if (state.pieces.size > MAX_PIECES) state.pieces.subList(0, state.pieces.size - MAX_PIECES).clear()
    }

    /**
     * What touches the clouds this pass. The zones first -- every cloud hull's outline, every trail piece, every free
     * cloud -- then every loaded ship of this level near any of them, tested against each zone of another vessel. A
     * vessel's touches are gathered first and passed on once, the latest end of each effect it touched.
     */
    private fun contact(level: ServerLevel, state: LevelState, now: Long) {
        val zones = ArrayList<Zone>()
        // (0.1.4, test fix 12-18) Her outline is the ring round her hull at the waterline (HullOutline), not a box: its
        // cells go into a spatial hash, and another vessel touches it when a cell of her own ring lies within
        // [RING_REACH] of one. The trail pieces and free clouds below stay discs tested against the hull's box.
        val rings = ArrayList<Zone>()
        val hash = RingHash()
        val ships = level.shipObjectWorld.loadedShips
        val auras = state.auras.iterator()
        val point = Vector3d()
        while (auras.hasNext()) {
            val id = auras.nextLong()
            val ship = ships.getById(id) ?: continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            val mask = maskOf(control, now)
            if (mask == 0) continue
            val box = ship.shipAABB ?: continue
            val print = footprint.of(box, ship.shipToWorld, ship.worldAABB)
            val trail = state.trails.getOrPut(id) { Trail() }
            if (!trail.surfaceKnown || now >= trail.surfaceAt + SURFACE_PERIOD) {
                trail.surfaceY = surfaceY(level, print.cx, print.cz, print.keel)
                trail.surfaceAt = now
                trail.surfaceKnown = true
            }
            val outline = outlineOf(level, ship, now)
            if (outline.empty) continue
            val zone = Zone(
                ArmadaGroup.rootOf(level, ship).id, id, endsOf(control, mask), ShipMarine.defenseLevel(control, now), null
            )
            val index = rings.size
            rings.add(zone)
            for (cell in outline.ring) {
                ship.shipToWorld.transformPosition(
                    point.set(outline.ringX(cell) + 0.5, outline.bandY, outline.ringZ(cell) + 0.5)
                )
                hash.add(point.x, trail.surfaceY, point.z, index)
            }
        }
        for (piece in state.pieces) {
            val zone = Zone(piece.root, piece.from, piece.ends, piece.defenseLevel, null)
            zone.box.disc(piece.x, piece.y, piece.z, TRAIL_RADIUS)
            zones.add(zone)
        }
        for (cloud in state.clouds) {
            val zone = Zone(0L, 0L, NO_ENDS, 0, cloud)
            zone.box.disc(cloud.x, cloud.y, cloud.z, cloud.radius(now))
            zones.add(zone)
        }
        if (zones.isEmpty() && hash.size == 0) return

        var minX = hash.minX - RING_REACH
        var minY = hash.minY - BAND_HALF_HEIGHT
        var minZ = hash.minZ - RING_REACH
        var maxX = hash.maxX + RING_REACH
        var maxY = hash.maxY + BAND_HALF_HEIGHT
        var maxZ = hash.maxZ + RING_REACH
        for (zone in zones) {
            minX = min(minX, zone.box.minX); minY = min(minY, zone.box.minY); minZ = min(minZ, zone.box.minZ)
            maxX = max(maxX, zone.box.maxX); maxY = max(maxY, zone.box.maxY); maxZ = max(maxZ, zone.box.maxZ)
        }

        val dimension = level.dimensionId
        val hull = Obb()
        val spreads = Long2ObjectOpenHashMap<Spread>()
        val freeDoses = ArrayList<Pair<LoadedServerShip, FreeCloud>>()
        val touched = BooleanArray(rings.size)
        var queries = 0
        for (ship in ships) {
            if (ship.chunkClaimDimension != dimension) continue
            val world = ship.worldAABB
            if (world.maxX() < minX || world.minX() > maxX || world.maxY() < minY || world.minY() > maxY ||
                world.maxZ() < minZ || world.minZ() > maxZ) continue
            val box = ship.shipAABB ?: continue
            var root = Long.MIN_VALUE
            if (zones.isNotEmpty()) {
                hull.hull(box, ship.shipToWorld)
                for (zone in zones) {
                    if (!hull.touches(zone.box)) continue
                    if (root == Long.MIN_VALUE) root = ArmadaGroup.rootOf(level, ship).id
                    val cloud = zone.cloud
                    if (cloud != null) {
                        if (cloud.dosed.add(root)) freeDoses.add(ship to cloud)
                        continue
                    }
                    if (zone.root == root) continue
                    touch(spreads, root, ship, zone)
                }
            }
            // Her own ring against the cloud rings, within a budget of cells a pass (a runaway safety net).
            if (hash.size == 0 || queries >= RING_QUERY_BUDGET) continue
            if (world.maxX() < hash.minX - RING_REACH - 1.0 || world.minX() > hash.maxX + RING_REACH + 1.0 ||
                world.maxZ() < hash.minZ - RING_REACH - 1.0 || world.minZ() > hash.maxZ + RING_REACH + 1.0) continue
            val outline = outlineOf(level, ship, now)
            if (outline.empty) continue
            if (root == Long.MIN_VALUE) root = ArmadaGroup.rootOf(level, ship).id
            touched.fill(false)
            for (cell in outline.ring) {
                if (++queries > RING_QUERY_BUDGET) break
                ship.shipToWorld.transformPosition(
                    point.set(outline.ringX(cell) + 0.5, outline.bandY, outline.ringZ(cell) + 0.5)
                )
                hash.near(point.x, point.y, point.z) { index ->
                    if (!touched[index] && rings[index].root != root) {
                        touched[index] = true
                        touch(spreads, root, ship, rings[index])
                    }
                }
            }
        }

        for (spread in spreads.values) {
            for (effect in MarineEffect.entries) {
                val end = spread.ends[effect.ordinal]
                if (end <= now) continue
                ShipMarine.spread(level, spread.ship, effect, end, spread.froms[effect.ordinal], spread.defenseLevel)
            }
        }
        for ((ship, cloud) in freeDoses) {
            if (ShipMarine.doseShip(level, ship, cloud.dose) == null) continue
            cloud.used++
            state.dirty = true
        }
    }

    /** What touching [zone] gives the vessel [root] ([ship] the hull that touched): the later end of each effect. */
    private fun touch(spreads: Long2ObjectOpenHashMap<Spread>, root: Long, ship: LoadedServerShip, zone: Zone) {
        val spread = spreads.getOrPut(root) { Spread(ship) }
        for (i in zone.ends.indices) {
            val end = zone.ends[i]
            if (end <= 0L) continue
            // (0.1.4) Cannon resistance: the stronger level first, then the later end.
            if (i == MarineEffect.CANNON_RESISTANCE.ordinal) {
                val strength = zone.defenseLevel.coerceAtLeast(1)
                if (strength < spread.defenseLevel || (strength == spread.defenseLevel && end <= spread.ends[i])) continue
                spread.defenseLevel = strength
            } else if (end <= spread.ends[i]) {
                continue
            }
            spread.ends[i] = end
            spread.froms[i] = zone.from
        }
    }

    /** (0.1.4) [ship]'s hull outline from the server's cache, rebuilt when her block count changes. */
    fun outlineOf(level: ServerLevel, ship: LoadedServerShip, now: Long): HullOutline {
        val stamp = ship.getAttachment(EurekaShipControl::class.java)?.currentBlocks ?: 0
        return HullOutlines.SERVER.get(
            level, ship.id, ship.shipAABB!!, ship.shipToWorld, ship.worldToShip, now, stamp
        ) { x, z, anchor -> surfaceY(level, x, z, anchor) }
    }

    /**
     * (0.1.4) The cloud rings' cells in the world, bucketed by block column: a cell is found from any point within
     * [RING_REACH] across and [BAND_HALF_HEIGHT] twice over up or down.
     */
    private class RingHash {
        private val buckets = Long2ObjectOpenHashMap<IntArrayList>()
        private val xs = DoubleArrayList()
        private val ys = DoubleArrayList()
        private val zs = DoubleArrayList()
        private val owner = IntArrayList()
        var minX = 0.0
        var minY = 0.0
        var minZ = 0.0
        var maxX = 0.0
        var maxY = 0.0
        var maxZ = 0.0
        val size: Int get() = xs.size

        fun add(x: Double, y: Double, z: Double, zone: Int) {
            if (xs.isEmpty) {
                minX = x; maxX = x; minY = y; maxY = y; minZ = z; maxZ = z
            } else {
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
                minZ = min(minZ, z); maxZ = max(maxZ, z)
            }
            val i = xs.size
            xs.add(x)
            ys.add(y)
            zs.add(z)
            owner.add(zone)
            buckets.computeIfAbsent(key(floor(x).toInt(), floor(z).toInt())) { IntArrayList() }.add(i)
        }

        /** Every cell near ([x], [y], [z]), as the index of its ring's zone (a zone may come more than once). */
        fun near(x: Double, y: Double, z: Double, found: (Int) -> Unit) {
            val bx = floor(x).toInt()
            val bz = floor(z).toInt()
            for (dz in -1..1) {
                for (dx in -1..1) {
                    val bucket = bucket(bx + dx, bz + dz) ?: continue
                    for (j in 0 until bucket.size) {
                        val i = bucket.getInt(j)
                        val ox = xs.getDouble(i) - x
                        val oz = zs.getDouble(i) - z
                        if (ox * ox + oz * oz > RING_REACH * RING_REACH) continue
                        if (abs(ys.getDouble(i) - y) > 2.0 * BAND_HALF_HEIGHT) continue
                        found(owner.getInt(i))
                    }
                }
            }
        }

        fun bucket(x: Int, z: Int): IntArrayList? = buckets.get(key(x, z))

        private fun key(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
    }

    // ---- The snapshot --------------------------------------------------------------------------------------------

    /**
     * Send this level's snapshot to its players: every hull carrying a cloud with what it carries and how long each
     * effect has left, then every free cloud with its radius now. Empty when nothing is left, which the clients read as
     * "draw nothing here".
     */
    private fun send(level: ServerLevel, state: LevelState, now: Long) {
        state.dirty = false
        state.nextSnapshotAt = now + SNAPSHOT_PERIOD
        val buf = FriendlyByteBuf(Unpooled.buffer())
        val ships = level.shipObjectWorld.loadedShips
        val entries = ArrayList<LongArray>()
        val ids = state.auras.iterator()
        while (ids.hasNext()) {
            val id = ids.nextLong()
            val control = ships.getById(id)?.getAttachment(EurekaShipControl::class.java) ?: continue
            val mask = maskOf(control, now)
            if (mask == 0) continue
            // (0.1.4) Id, mask, then each effect's ticks left in ordinal order (MarineCloudsClient.receive).
            val entry = LongArray(2 + MarineEffect.entries.size)
            entry[0] = id
            entry[1] = mask.toLong()
            for (effect in MarineEffect.entries) entry[2 + effect.ordinal] = ShipMarine.endOf(control, effect) - now
            entries.add(entry)
        }
        buf.writeVarInt(entries.size)
        for (entry in entries) {
            buf.writeLong(entry[0])
            buf.writeByte(entry[1].toInt())
            for (i in 2 until entry.size) buf.writeVarInt(entry[i].coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
        }
        buf.writeVarInt(state.clouds.size)
        for (cloud in state.clouds) {
            buf.writeDouble(cloud.x)
            buf.writeFloat(cloud.y.toFloat())
            buf.writeDouble(cloud.z)
            buf.writeFloat(cloud.radius(now).toFloat())
            buf.writeByte(cloud.dose.effect.ordinal)
        }
        state.shown = entries.isNotEmpty() || state.clouds.isNotEmpty()
        val data = ByteArray(buf.readableBytes())
        buf.readBytes(data)
        val out = sender ?: return
        for (player in level.players()) out(player, data)
    }

    // ---- Shared with the client ----------------------------------------------------------------------------------

    /**
     * Where the water's surface is in the world column at ([x], [z]), looked for around [anchorY] -- a ship's keel, or
     * where a potion broke: the top of the highest water from [SURFACE_BELOW] under it to [SURFACE_ABOVE] over it,
     * climbing on (up to [SURFACE_CLIMB] blocks) when the water reaches past that, as over a keel deep down or a potion
     * on the seabed. Ice on that water is the surface. [anchorY] itself where there is no water, or the chunk is not
     * loaded (never loaded for this). The same on both sides, so the server's zones and the client's particles agree:
     * a ship's blocks live in her shipyard, so the column under her is plain world.
     */
    @JvmStatic
    fun surfaceY(level: Level, x: Double, z: Double, anchorY: Double): Double {
        val bx = floor(x).toInt()
        val bz = floor(z).toInt()
        val chunk = level.chunkSource.getChunkNow(bx shr 4, bz shr 4) ?: return anchorY
        val anchor = floor(anchorY).toInt()
        val low = max(anchor - SURFACE_BELOW, level.minBuildHeight)
        val ceiling = level.maxBuildHeight - 1
        var y = min(anchor + SURFACE_ABOVE, ceiling)
        while (y >= low && !water(chunk, bx, y, bz)) y--
        if (y < low) return anchorY
        val top = min(y + SURFACE_CLIMB, ceiling)
        while (y < top && water(chunk, bx, y + 1, bz)) y++
        if (y < ceiling && chunk.getBlockState(BlockPos(bx, y + 1, bz)).`is`(BlockTags.ICE)) return y + 2.0
        return y + chunk.getFluidState(bx, y, bz).ownHeight.toDouble()
    }

    private fun water(chunk: LevelChunk, x: Int, y: Int, z: Int): Boolean =
        chunk.getFluidState(x, y, z).`is`(FluidTags.WATER)

    /** How far apart a hull moving at [speed] m/s drops her trail pieces, so 7 seconds of trail is [TRAIL_PIECES] at most. */
    @JvmStatic
    fun trailSpacing(speed: Double): Double = max(TRAIL_SPACING, speed * (TRAIL_TICKS / 20.0) / TRAIL_PIECES)

    /**
     * A ship's footprint on the water, which her outline is drawn round and her trail dropped behind: the centre of her
     * box in the world, the flat unit heading of her own x axis ([ux], [uz]; across is (-uz, ux)), her half length along
     * it and half breadth across it in world blocks (her scale counted), and her keel. A hull tipped past about 60
     * degrees, whose x axis stands nearly upright, gets her world box instead. Each side keeps its own instance.
     */
    class Footprint {
        var cx = 0.0
        var cz = 0.0
        var ux = 1.0
        var uz = 0.0
        var halfAlong = 0.0
        var halfAcross = 0.0
        var keel = 0.0
        private val scratch = Vector3d()

        /** This footprint, set from her voxel [box], [toWorld] and her [world] box. */
        fun of(box: AABBic, toWorld: Matrix4dc, world: AABBdc): Footprint {
            keel = world.minY()
            val scaleX = sqrt(toWorld.m00() * toWorld.m00() + toWorld.m01() * toWorld.m01() + toWorld.m02() * toWorld.m02())
            val scaleZ = sqrt(toWorld.m20() * toWorld.m20() + toWorld.m21() * toWorld.m21() + toWorld.m22() * toWorld.m22())
            val flat = sqrt(toWorld.m00() * toWorld.m00() + toWorld.m02() * toWorld.m02())
            if (flat < 0.5 * scaleX || flat < 1.0e-6) {
                cx = (world.minX() + world.maxX()) * 0.5
                cz = (world.minZ() + world.maxZ()) * 0.5
                ux = 1.0
                uz = 0.0
                halfAlong = (world.maxX() - world.minX()) * 0.5
                halfAcross = (world.maxZ() - world.minZ()) * 0.5
                return this
            }
            ux = toWorld.m00() / flat
            uz = toWorld.m02() / flat
            halfAlong = (box.maxX() + 1 - box.minX()) * 0.5 * scaleX
            halfAcross = (box.maxZ() + 1 - box.minZ()) * 0.5 * scaleZ
            toWorld.transformPosition(
                scratch.set((box.minX() + box.maxX() + 1) * 0.5, box.minY().toDouble(), (box.minZ() + box.maxZ() + 1) * 0.5)
            )
            cx = scratch.x
            cz = scratch.z
            return this
        }

        /** How far her edge is from her centre in the flat unit direction ([dx], [dz]). */
        fun reach(dx: Double, dz: Double): Double =
            abs(dx * ux + dz * uz) * halfAlong + abs(dz * ux - dx * uz) * halfAcross
    }

    /** An oriented box in the world: its centre, three unit axes, its half sizes along them, and its world bounds. */
    private class Obb {
        val c = Vector3d()
        val x = Vector3d(1.0, 0.0, 0.0)
        val y = Vector3d(0.0, 1.0, 0.0)
        val z = Vector3d(0.0, 0.0, 1.0)
        val half = Vector3d()
        var minX = 0.0
        var minY = 0.0
        var minZ = 0.0
        var maxX = 0.0
        var maxY = 0.0
        var maxZ = 0.0

        /** A hull: her voxel [box] placed by [toWorld], her scale in the sizes, as ShipFooting.overlaps has it. */
        fun hull(box: AABBic, toWorld: Matrix4dc) {
            x.set(toWorld.m00(), toWorld.m01(), toWorld.m02())
            y.set(toWorld.m10(), toWorld.m11(), toWorld.m12())
            z.set(toWorld.m20(), toWorld.m21(), toWorld.m22())
            val sx = x.length()
            val sy = y.length()
            val sz = z.length()
            x.div(sx)
            y.div(sy)
            z.div(sz)
            half.set(
                (box.maxX() + 1 - box.minX()) * 0.5 * sx,
                (box.maxY() + 1 - box.minY()) * 0.5 * sy,
                (box.maxZ() + 1 - box.minZ()) * 0.5 * sz
            )
            toWorld.transformPosition(
                c.set(
                    (box.minX() + box.maxX() + 1) * 0.5,
                    (box.minY() + box.maxY() + 1) * 0.5,
                    (box.minZ() + box.maxZ() + 1) * 0.5
                )
            )
            bound()
        }


        /** A disc of [radius] at a trail piece or a free cloud, as the square box round it. */
        fun disc(px: Double, py: Double, pz: Double, radius: Double) {
            c.set(px, py, pz)
            x.set(1.0, 0.0, 0.0)
            y.set(0.0, 1.0, 0.0)
            z.set(0.0, 0.0, 1.0)
            half.set(radius, BAND_HALF_HEIGHT, radius)
            bound()
        }

        private fun bound() {
            val ex = abs(x.x) * half.x + abs(y.x) * half.y + abs(z.x) * half.z
            val ey = abs(x.y) * half.x + abs(y.y) * half.y + abs(z.y) * half.z
            val ez = abs(x.z) * half.x + abs(y.z) * half.y + abs(z.z) * half.z
            minX = c.x - ex; maxX = c.x + ex
            minY = c.y - ey; maxY = c.y + ey
            minZ = c.z - ez; maxZ = c.z + ez
        }

        /** The world bounds first, then the separating-axis test VS2 uses for block placement. */
        fun touches(o: Obb): Boolean {
            if (maxX < o.minX || minX > o.maxX || maxY < o.minY || minY > o.maxY || maxZ < o.minZ || minZ > o.maxZ) {
                return false
            }
            return Intersectiond.testObOb(c, x, y, z, half, o.c, o.x, o.y, o.z, o.half)
        }
    }

    private fun state(level: ServerLevel): LevelState = levels.getOrPut(level.dimension()) { LevelState() }

    /** Server stopped: every ship id and cloud in here belonged to it. */
    fun reset() {
        levels.clear()
        HullOutlines.SERVER.clear()
    }

    /** How far her outline reaches out from her hull, in blocks: the 1-block ring of HullOutline. */
    const val OUTLINE_MARGIN = 1.0

    /** (0.1.4) Two rings touch when cells of theirs lie this close across, in blocks (cell centres). */
    const val RING_REACH = 1.0

    /** (0.1.4) The most ring cells of other ships one contact pass looks up: a runaway safety net. */
    private const val RING_QUERY_BUDGET = 20000

    /** How far above and below its surface an outline, a trail piece or a free cloud can be touched, in blocks. */
    const val BAND_HALF_HEIGHT = 0.75

    /** How long a piece of her trail lasts: the owner's 7 seconds. */
    const val TRAIL_TICKS = 140L

    /** A trail piece's radius, in blocks. */
    const val TRAIL_RADIUS = 1.5

    /** How far she travels between two trail pieces at an ordinary speed, in blocks. */
    const val TRAIL_SPACING = 1.5

    /** How far past the end of her footprint her trail starts, in blocks. */
    const val TRAIL_OFFSET = 0.75

    /** Slower than this, in m/s, she leaves no trail: her outline is all the cloud she has. */
    const val TRAIL_MIN_SPEED = 0.5

    /** The most pieces 7 seconds of one hull's trail holds; past that speed the pieces drop further apart. */
    const val TRAIL_PIECES = 64

    /** Vanilla's lingering cloud: radius 3, gone over 600 ticks, half a block smaller for each one it touches. */
    const val FREE_RADIUS = 3.0
    const val FREE_TICKS = 600L
    const val FREE_SHRINK = FREE_RADIUS / FREE_TICKS
    const val FREE_USE = 0.5

    /** Vanilla's cloud goes once its radius is under half a block. */
    const val FREE_MIN_RADIUS = 0.5

    /** The water search round an anchor (see [surfaceY]), in blocks. */
    private const val SURFACE_BELOW = 3
    private const val SURFACE_ABOVE = 8
    private const val SURFACE_CLIMB = 128

    /** Ticks between two looks at a cloud hull's waterline. */
    const val SURFACE_PERIOD = 10L

    /** Ticks between two contact passes. */
    private const val CONTACT_PERIOD = 5L

    /** Ticks between two snapshots while nothing changes. */
    private const val SNAPSHOT_PERIOD = 20L

    /** A runaway safety net on one level's trail pieces. */
    private const val MAX_PIECES = 1024
}
