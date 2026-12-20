package org.valkyrienskies.eureka.ship

import io.netty.buffer.Unpooled
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.Minecraft
import net.minecraft.client.ParticleStatus
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.FriendlyByteBuf
import org.joml.Vector3d
import org.joml.primitives.AABBic
import org.valkyrienskies.core.api.ships.ClientShip
import org.valkyrienskies.eureka.EurekaPotions.MarineEffect
import org.valkyrienskies.mod.common.shipObjectWorld
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * (0.1.4) The lingering ship potions' clouds as this client sees them (MarineClouds has the rules): vanilla's potion
 * swirls, in the potion's colour, round every hull that carries a cloud, along the trail behind her, and over every free
 * cloud on the water.
 *
 * The server sends a snapshot of the level the player is in (the `marine_clouds` payload, MarineNetworkingFabric): the
 * hulls carrying a cloud with how long each effect has left, and the free clouds with their radius. The rest is drawn
 * here, once a client tick:
 *  - her OUTLINE on the ring round her hull at the waterline (HullOutline) where she is rendered, at her waterline
 *    ([MarineClouds.surfaceY], looked up again every [MarineClouds.SURFACE_PERIOD] ticks) or at her keel off the water;
 *  - her TRAIL, dropped here by the server's own rule (behind her, every [MarineClouds.trailSpacing] blocks, once she
 *    makes [MarineClouds.TRAIL_MIN_SPEED]), each piece at full strength for [MarineClouds.TRAIL_TICKS], then fading as
 *    its last swirls die, and gone when her effect ends -- so a moving ship's trail starts right at her stern and costs
 *    no traffic;
 *  - every free cloud at vanilla's density, shrinking at vanilla's rate between snapshots.
 * Only within [VIEW] blocks of the camera, at most [MAX_PER_TICK] swirls a tick, and fewer on Decreased or Minimal
 * particles. Everything is dropped on leaving a server and whenever the level changes, since a snapshot belongs to one.
 *
 * Client thread only.
 */
@Environment(EnvType.CLIENT)
object MarineCloudsClient {

    /** A hull carrying a cloud: what it carries (MarineClouds.bit), and when each effect ends, on [now]'s clock. */
    private class Aura(val mask: Int, val ends: LongArray) {
        fun live(now: Long): Int {
            var live = 0
            for (i in ends.indices) if (mask and (1 shl i) != 0 && ends[i] > now) live = live or (1 shl i)
            return live
        }

        fun end(mask: Int): Long {
            var end = 0L
            for (i in ends.indices) if (mask and (1 shl i) != 0) end = max(end, ends[i])
            return end
        }
    }

    /**
     * A hull's trail as dropped here: her centre last tick and her eased speed, her last piece, her waterline.
     * [surfaceKnown] gates the first waterline lookup (a Long.MIN_VALUE "never" overflowed the period test, see
     * MarineClouds.Trail).
     */
    private class Trail {
        var seen = false
        var prevX = 0.0
        var prevZ = 0.0
        var vx = 0.0
        var vz = 0.0
        var dropped = false
        var lastX = 0.0
        var lastZ = 0.0
        var surfaceY = 0.0
        var surfaceAt = 0L
        var surfaceKnown = false
    }

    private class Piece(val x: Double, val y: Double, val z: Double, val born: Long, val until: Long, val mask: Int)

    private class Cloud(val x: Double, val y: Double, val z: Double, val radius: Double, val effect: MarineEffect, val at: Long)

    private var level: ClientLevel? = null

    /** This client's own clock, a client tick each. */
    private var now = 0L

    private val auras = Long2ObjectOpenHashMap<Aura>()
    private val trails = Long2ObjectOpenHashMap<Trail>()
    private val pieces = ArrayList<Piece>()
    private val clouds = ArrayList<Cloud>()
    private val footprint = MarineClouds.Footprint()

    /** (0.1.4) The client's own hull outlines (the ring her cloud lies on), and a scratch point for them. */
    private val outlines = HullOutlines()
    private val point = Vector3d()

    /**
     * Each effect's potion colour as red, green, blue in 0..1. 1.20.1's ENTITY_EFFECT is a plain particle that takes its
     * colour from its speed (SpellParticle.MobProvider), as vanilla 1.20.1's own lingering cloud spawns it.
     */
    private val swirls: Array<DoubleArray> by lazy {
        Array(MarineEffect.entries.size) {
            val argb = MarineEffect.entries[it].color
            doubleArrayOf((argb shr 16 and 0xFF) / 255.0, (argb shr 8 and 0xFF) / 255.0, (argb and 0xFF) / 255.0)
        }
    }

    /** A snapshot from the server, for the level the player is in now. */
    fun receive(data: ByteArray) {
        val current = Minecraft.getInstance().level ?: return
        if (current !== level) {
            clear()
            level = current
        }
        val buf = FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        auras.clear()
        repeat(buf.readVarInt()) {
            val id = buf.readLong()
            val mask = buf.readByte().toInt()
            // (0.1.4) Each effect's ticks left, in ordinal order (MarineClouds.send).
            val ends = LongArray(MarineEffect.entries.size) { now + buf.readVarInt() }
            auras.put(id, Aura(mask, ends))
        }
        trails.keys.retainAll(auras.keys)
        clouds.clear()
        repeat(buf.readVarInt()) {
            val x = buf.readDouble()
            val y = buf.readFloat().toDouble()
            val z = buf.readDouble()
            val radius = buf.readFloat().toDouble()
            val effect = MarineEffect.entries.getOrNull(buf.readByte().toInt()) ?: return@repeat
            clouds.add(Cloud(x, y, z, radius, effect, now))
        }
    }

    /** Once a client world tick (ClientTickEvents.END_WORLD_TICK): trails dropped, old pieces gone, swirls spawned. */
    fun tick(current: ClientLevel) {
        if (current !== level) {
            clear()
            level = current
            return
        }
        now++
        if (auras.isEmpty() && pieces.isEmpty() && clouds.isEmpty()) return
        val mc = Minecraft.getInstance()
        val camera = mc.gameRenderer.mainCamera
        val eye = camera.position
        val share = when (mc.options.particles().get()) {
            ParticleStatus.ALL -> 1.0
            ParticleStatus.DECREASED -> 0.5
            else -> 0.15
        }
        var budget = MAX_PER_TICK

        val ships = current.shipObjectWorld.loadedShips
        val ids = auras.keys.iterator()
        while (ids.hasNext()) {
            val id = ids.nextLong()
            val mask = auras.get(id).live(now)
            if (mask == 0) continue
            val ship = ships.getById(id) as? ClientShip ?: continue
            val box = ship.shipAABB ?: continue
            val print = footprint.of(box, ship.renderTransform.shipToWorld, ship.renderAABB)
            val trail = trails.getOrPut(id) { Trail() }
            if (!trail.surfaceKnown || now >= trail.surfaceAt + MarineClouds.SURFACE_PERIOD) {
                trail.surfaceY = MarineClouds.surfaceY(current, print.cx, print.cz, print.keel)
                trail.surfaceAt = now
                trail.surfaceKnown = true
            }
            dropTrail(current, trail, print, mask, auras.get(id).end(mask))
            if (!camera.isInitialized) continue
            val reach = max(print.halfAlong, print.halfAcross) + MarineClouds.OUTLINE_MARGIN + VIEW
            val ox = print.cx - eye.x
            val oz = print.cz - eye.z
            if (ox * ox + oz * oz > reach * reach) continue
            if (budget > 0) budget -= outline(current, ship, box, trail.surfaceY, mask, share, budget)
        }

        pieces.removeIf { now >= it.until }
        if (camera.isInitialized) {
            for (piece in pieces) {
                if (budget <= 0) break
                if (far(piece.x, piece.y, piece.z, eye.x, eye.y, eye.z)) continue
                // (0.1.4) Full strength for the piece's whole life, as the owner's "lingers for 7 seconds before fading"
                // asks and as long as the server lets it pass the effect on; the fade is its last swirls dying after.
                val count = min(budget, count(current, TRAIL_DENSITY * share))
                repeat(count) { disc(current, piece.x, piece.y, piece.z, MarineClouds.TRAIL_RADIUS, piece.mask) }
                budget -= count
            }
        }

        clouds.removeIf { radius(it) < MarineClouds.FREE_MIN_RADIUS }
        if (camera.isInitialized) {
            for (cloud in clouds) {
                if (budget <= 0) break
                if (far(cloud.x, cloud.y, cloud.z, eye.x, eye.y, eye.z)) continue
                val radius = radius(cloud)
                // Vanilla's lingering cloud: ceil(PI r^2) swirls a tick across its disc.
                val count = min(budget, count(current, PI * radius * radius * share))
                repeat(count) { disc(current, cloud.x, cloud.y, cloud.z, radius, MarineClouds.bit(cloud.effect)) }
                budget -= count
            }
        }
    }

    /**
     * The server's trail rule, on her rendered footprint: her speed from how far her centre moved since last tick
     * (eased, so one uneven frame doesn't swing it), a piece off whichever end of her trails her motion once she makes
     * [MarineClouds.TRAIL_MIN_SPEED] and is [MarineClouds.trailSpacing] from her last one. It lasts
     * [MarineClouds.TRAIL_TICKS], or until [end] when her effect runs out first.
     */
    private fun dropTrail(level: ClientLevel, trail: Trail, print: MarineClouds.Footprint, mask: Int, end: Long) {
        if (trail.seen) {
            trail.vx = trail.vx * 0.5 + (print.cx - trail.prevX) * 20.0 * 0.5
            trail.vz = trail.vz * 0.5 + (print.cz - trail.prevZ) * 20.0 * 0.5
        }
        trail.seen = true
        trail.prevX = print.cx
        trail.prevZ = print.cz
        val speed = sqrt(trail.vx * trail.vx + trail.vz * trail.vz)
        if (speed < MarineClouds.TRAIL_MIN_SPEED) return
        val dx = -trail.vx / speed
        val dz = -trail.vz / speed
        val reach = print.reach(dx, dz) + MarineClouds.TRAIL_OFFSET
        val px = print.cx + dx * reach
        val pz = print.cz + dz * reach
        if (trail.dropped) {
            val gap = MarineClouds.trailSpacing(speed)
            val ox = px - trail.lastX
            val oz = pz - trail.lastZ
            if (ox * ox + oz * oz < gap * gap) return
        }
        trail.dropped = true
        trail.lastX = px
        trail.lastZ = pz
        val y = MarineClouds.surfaceY(level, px, pz, print.keel)
        pieces.add(Piece(px, y, pz, now, min(now + MarineClouds.TRAIL_TICKS, end), mask))
        if (pieces.size > MAX_PIECES) pieces.subList(0, pieces.size - MAX_PIECES).clear()
    }

    /**
     * Her outline this tick: swirls scattered over the ring of cells round her hull at the waterline (HullOutline, built
     * from her blocks where the client has them; test fix 12-18, it was a rectangle round her box), one for every
     * [OUTLINE_SPACING] cells (times [share]), at [surface]. Returns how many it spawned, never more than [budget].
     */
    private fun outline(
        level: ClientLevel, ship: ClientShip, box: AABBic, surface: Double, mask: Int, share: Double, budget: Int
    ): Int {
        val toWorld = ship.renderTransform.shipToWorld
        val hull = outlines.get(level, ship.id, box, toWorld, ship.renderTransform.worldToShip, now, 0) { x, z, anchor ->
            MarineClouds.surfaceY(level, x, z, anchor)
        }
        val cells = hull.ring
        if (cells.isEmpty()) return 0
        val count = min(budget, count(level, cells.size / OUTLINE_SPACING * share)).coerceAtLeast(0)
        val random = level.random
        repeat(count) {
            val cell = cells[random.nextInt(cells.size)]
            toWorld.transformPosition(
                point.set(hull.ringX(cell) + random.nextDouble(), hull.bandY, hull.ringZ(cell) + random.nextDouble())
            )
            spawn(level, point.x, surface, point.z, mask)
        }
        return count
    }

    /** One swirl at a random point of the disc of [radius] round ([x], [y], [z]), as vanilla's cloud scatters them. */
    private fun disc(level: ClientLevel, x: Double, y: Double, z: Double, radius: Double, mask: Int) {
        val random = level.random
        val angle = random.nextDouble() * 2.0 * PI
        val distance = sqrt(random.nextDouble()) * radius
        spawn(level, x + cos(angle) * distance, y, z + sin(angle) * distance, mask)
    }

    /** One swirl at rest, in the colour of an effect in [mask] (any of them, at random, for a cloud carrying several). */
    private fun spawn(level: ClientLevel, x: Double, y: Double, z: Double, mask: Int) {
        val count = Integer.bitCount(mask and ((1 shl MarineEffect.entries.size) - 1))
        if (count == 0) return
        var pick = if (count == 1) 0 else level.random.nextInt(count)
        var effect = MarineEffect.entries[0]
        for (candidate in MarineEffect.entries) {
            if (mask and MarineClouds.bit(candidate) == 0) continue
            effect = candidate
            if (pick-- == 0) break
        }
        // Forced past vanilla's 32-block cut and particle setting: VIEW and the share above stand in for both.
        val rgb = swirls[effect.ordinal]
        level.addAlwaysVisibleParticle(ParticleTypes.ENTITY_EFFECT, true, x, y, z, rgb[0], rgb[1], rgb[2])
    }

    /** [expected] as a whole count: its whole part, and one more by the chance of its fraction. */
    private fun count(level: ClientLevel, expected: Double): Int {
        if (expected <= 0.0) return 0
        val whole = floor(expected)
        return whole.toInt() + if (level.random.nextDouble() < expected - whole) 1 else 0
    }

    private fun radius(cloud: Cloud): Double = cloud.radius - MarineClouds.FREE_SHRINK * (now - cloud.at)

    private fun far(x: Double, y: Double, z: Double, ex: Double, ey: Double, ez: Double): Boolean {
        val dx = x - ex
        val dy = y - ey
        val dz = z - ez
        return dx * dx + dy * dy + dz * dz > VIEW * VIEW
    }

    private fun clear() {
        auras.clear()
        outlines.clear()
        trails.clear()
        pieces.clear()
        clouds.clear()
    }

    /** Leaving a server: nothing here belongs to the next one. */
    fun reset() {
        clear()
        level = null
    }

    /** How far from the camera the clouds are drawn, in blocks. */
    private const val VIEW = 80.0

    /** One outline swirl a tick for every this many cells of her ring. */
    private const val OUTLINE_SPACING = 3.0

    /** Swirls a tick over a trail piece, for as long as it lasts. */
    private const val TRAIL_DENSITY = 1.6

    /** The most swirls all the clouds spawn in one tick. */
    private const val MAX_PER_TICK = 300

    /** A runaway safety net on the trail pieces held here. */
    private const val MAX_PIECES = 1024
}
