package org.valkyrienskies.eureka.ship

import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FrostedIceBlock
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * (0.1.5) Freeze: a cannonball that stops a ship dead and locks her in frosted ice.
 *
 * ## The hold
 * Every hull of the vessel is marked [EurekaShipControl.frozenNow], which her physics reads as an anchor down: no speed,
 * no turn, no climb, and a route or a pirate's chase waits and picks up afterwards, as at anchor. Unlike an anchor it
 * ends her cruise rather than parking it (owner: "cancels cruise control and all velocity"), so the ice letting go does
 * not sail her off.
 *
 * ## The ice
 * Vanilla frosted ice, in the world, in a band [BAND] blocks wide and [DEPTH] deep round her hull as it meets the water
 * ([HullOutline]). Only water source blocks turn; nothing of hers is touched, her shipyard least of all. A hull wholly
 * under water is caged down her sides instead, and one with no water round her is only held, for [DRY_TICKS].
 *
 * Frosted ice melts by itself only in the light, so at night it would sit there: it is aged here as well, a stage each
 * quarter of her time, and what is left when she is let go turns back to water at once.
 *
 * ## What lets her go
 * Her time (cannonEnchantFreezeSeconds); [FREE_SHARE] of the ice gone, melted or hacked away; or Thawing on any hull of
 * hers, however it got there -- which also keeps a thawing ship from being frozen in the first place.
 *
 * Not saved, neither the hold nor the list of ice: she is let go and her ice melted as the server stops.
 */
object ShipFreeze {

    private class Hold(
        val dimension: ResourceKey<Level>,
        val hulls: Set<Long>,
        val since: Long,
        val until: Long,
        val ice: LongArrayList
    ) {
        /** How much ice she started with, and how many ageing stages have been given it. */
        val laid = ice.size
        var stage = 0
    }

    private val holds = ArrayList<Hold>()

    /** Freeze the vessel [pos] belongs to. False on land, and on a thawing ship. */
    fun freeze(level: ServerLevel, pos: BlockPos): Boolean {
        val ship = level.getLoadedShipManagingPos(pos) ?: return false
        val now = level.gameTime
        val hulls = ArmadaGroup.idsOf(level, ship).mapNotNull { level.shipObjectWorld.loadedShips.getById(it) }
        val at = ship.shipToWorld.transformPosition(Vector3d(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5))
        if (hulls.any { ShipMarine.isThawing(it, now) }) {
            level.sendParticles(ParticleTypes.CLOUD, at.x, at.y, at.z, 30, 1.0, 1.0, 1.0, 0.05)
            level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 1.5f, 1.2f)
            return false
        }
        val ids = hulls.mapTo(HashSet()) { it.id }

        // Hit again while she is held: the ice that is left counts toward the new hold's, and the clock starts over.
        val ice = LongOpenHashSet()
        val again = holds.filter { it.dimension == level.dimension() && it.hulls.any(ids::contains) }
        for (hold in again) {
            for (i in 0 until hold.ice.size) if (frosted(level, hold.ice.getLong(i))) ice.add(hold.ice.getLong(i))
            ids.addAll(hold.hulls)
        }
        holds.removeAll(again)
        for (hull in hulls) lay(level, hull, now, ice)

        val dry = ice.isEmpty()
        val ticks = if (dry) DRY_TICKS else (EurekaConfig.SERVER.cannonEnchantFreezeSeconds * 20.0).toLong()
        if (ticks <= 0L) return false
        holds.add(Hold(level.dimension(), ids, now, now + ticks, LongArrayList(ice)))
        for (hull in hulls) hull.getAttachment(EurekaShipControl::class.java)?.frozenNow = true

        level.playSound(null, at.x, at.y, at.z, SoundEvents.PLAYER_HURT_FREEZE, SoundSource.BLOCKS, 3.0f, 0.6f)
        level.playSound(null, at.x, at.y, at.z, SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 3.0f, 0.5f)
        level.sendParticles(ParticleTypes.SNOWFLAKE, at.x, at.y, at.z, 80, 2.0, 2.0, 2.0, 0.1)
        for (player in level.players()) {
            if (hulls.none { ShipInfluence.insideBorder(it, player.x, player.y, player.z) }) continue
            PathMessages.send(
                player,
                if (dry) "Frozen: she is held for a moment."
                else "Frozen in! She is held until the ice melts. A potion of Thawing frees her at once.",
                PathMessages.Kind.WARN
            )
        }
        return true
    }

    fun tick(level: ServerLevel) {
        if (holds.isEmpty()) return
        val now = level.gameTime
        val each = holds.iterator()
        while (each.hasNext()) {
            val hold = each.next()
            if (hold.dimension != level.dimension()) continue
            val hulls = hold.hulls.mapNotNull { level.shipObjectWorld.loadedShips.getById(it) }
            val over = now >= hold.until || now < hold.since || hulls.isEmpty() ||
                hulls.any { ShipMarine.isThawing(it, now) } ||
                (hold.laid > 0 && (now - hold.since) % LOOK_EVERY == 0L && !holding(level, hold))
            if (over) {
                each.remove()
                release(level, hold)
                continue
            }
            // Written every tick, not only at the start: a hull whose control was made afresh meanwhile is held too.
            for (hull in hulls) hull.getAttachment(EurekaShipControl::class.java)?.frozenNow = true
            val stage = ((now - hold.since) * STAGES / (hold.until - hold.since)).toInt()
            if (stage > hold.stage) {
                hold.stage = stage
                age(level, hold, stage)
            }
        }
    }

    /** Whether enough of her ice is still there to hold her. */
    private fun holding(level: ServerLevel, hold: Hold): Boolean {
        val need = max(1, ceil(hold.laid * (1.0 - FREE_SHARE)).toInt())
        var left = 0
        for (i in 0 until hold.ice.size) {
            // Ice in a chunk that has gone out of play still counts: it has not melted.
            val pos = hold.ice.getLong(i)
            if ((!level.hasChunkAt(BlockPos.of(pos)) || frosted(level, pos)) && ++left >= need) return true
        }
        return false
    }

    /** Crack what is left of the ice to at least [stage], whatever the light. */
    private fun age(level: ServerLevel, hold: Hold, stage: Int) {
        val wanted = stage.coerceIn(0, FrostedIceBlock.MAX_AGE)
        for (i in 0 until hold.ice.size) {
            val pos = BlockPos.of(hold.ice.getLong(i))
            if (!level.hasChunkAt(pos)) continue
            val state = level.getBlockState(pos)
            if (!state.`is`(Blocks.FROSTED_ICE) || state.getValue(FrostedIceBlock.AGE) >= wanted) continue
            level.setBlock(pos, state.setValue(FrostedIceBlock.AGE, wanted), Block.UPDATE_CLIENTS)
        }
    }

    private fun release(level: ServerLevel, hold: Hold) {
        for (id in hold.hulls) {
            val hull = level.shipObjectWorld.loadedShips.getById(id) ?: continue
            val control = hull.getAttachment(EurekaShipControl::class.java) ?: continue
            control.frozenNow = false
            // Her own physics lifts the hold on its next step. A hull that lost her wheel in the ice has none to do it.
            if (control.helms < 1 && control.anchorsActive <= 0) hull.isStatic = false
        }
        melt(level, hold)
        val heard = hold.hulls.firstNotNullOfOrNull { level.shipObjectWorld.loadedShips.getById(it) } ?: return
        val at = heard.transform.positionInWorld
        if (hold.laid > 0) level.playSound(null, at.x(), at.y(), at.z(), SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 2.0f, 0.8f)
    }

    private fun melt(level: ServerLevel, hold: Hold) {
        for (i in 0 until hold.ice.size) {
            val pos = BlockPos.of(hold.ice.getLong(i))
            if (level.hasChunkAt(pos) && level.getBlockState(pos).`is`(Blocks.FROSTED_ICE)) {
                // Without the neighbour updates: this many of them at once, each asking its neighbours how many are left,
                // is the cost of the melt several times over, and still water beside still water has nothing to say.
                level.setBlock(pos, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE)
            }
        }
    }

    private fun frosted(level: ServerLevel, packed: Long): Boolean {
        val pos = BlockPos.of(packed)
        return level.hasChunkAt(pos) && level.getBlockState(pos).`is`(Blocks.FROSTED_ICE)
    }

    private fun waterBoilsAway(level: ServerLevel, ship: LoadedServerShip): Boolean {
        val at = ship.transform.positionInWorld
        return level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, BlockPos.containing(at.x(), at.y(), at.z()))
    }

    /** Turn the water round [ship]'s hull to frosted ice, adding every block of it to [ice]. */
    private fun lay(level: ServerLevel, ship: LoadedServerShip, now: Long, ice: LongOpenHashSet) {
        val box = ship.shipAABB ?: return
        if (ship.chunkClaimDimension != level.dimensionId || waterBoilsAway(level, ship)) return
        val outline = MarineClouds.outlineOf(level, ship, now)
        if (outline.empty) return
        val toWorld = ship.shipToWorld
        val toShip = ship.worldToShip
        val middle = toWorld.transformPosition(
            Vector3d((box.minX() + box.maxX() + 1) * 0.5, outline.bandY, (box.minZ() + box.maxZ() + 1) * 0.5)
        )

        var x0 = Double.MAX_VALUE
        var y0 = Double.MAX_VALUE
        var z0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE
        var y1 = -Double.MAX_VALUE
        var z1 = -Double.MAX_VALUE
        val point = Vector3d()
        for (i in 0 until 8) {
            point.set(
                (if (i and 1 == 0) box.minX() else box.maxX() + 1).toDouble(),
                (if (i and 2 == 0) box.minY() else box.maxY() + 1).toDouble(),
                (if (i and 4 == 0) box.minZ() else box.maxZ() + 1).toDouble()
            )
            toWorld.transformPosition(point)
            x0 = min(x0, point.x); y0 = min(y0, point.y); z0 = min(z0, point.z)
            x1 = max(x1, point.x); y1 = max(y1, point.y); z1 = max(z1, point.z)
        }
        // The water over her middle standing higher than all of her: she is under it.
        val surface = MarineClouds.surfaceY(level, middle.x, middle.z, middle.y)
        val under = surface > y1
        val reach = (if (under) CAGE else BAND) * toShip.transformDirection(Vector3d(1.0, 0.0, 0.0)).length()
        val shapeReach = Math.round(reach * 8.0) / 8.0

        val pos = BlockPos.MutableBlockPos()
        for (x in floor(x0 - BAND).toInt()..floor(x1 + BAND).toInt()) {
            for (z in floor(z0 - BAND).toInt()..floor(z1 + BAND).toInt()) {
                val top: Int
                val bottom: Int
                if (under) {
                    top = floor(y1).toInt()
                    bottom = floor(y0).toInt()
                } else {
                    // Straight down onto the water. The surface is a little under the top of its block.
                    top = floor(MarineClouds.surfaceY(level, x + 0.5, z + 0.5, middle.y) - 1.0e-3).toInt()
                    bottom = top - DEPTH + 1
                }
                for (y in top downTo bottom) {
                    if (ice.size >= MAX_ICE) return
                    toShip.transformPosition(point.set(x + 0.5, y + 0.5, z + 0.5))
                    val lx = floor(point.x).toInt()
                    val lz = floor(point.z).toInt()
                    if (outline.hull(lx, lz) || !outline.near(lx, lz, shapeReach)) continue
                    pos.set(x, y, z)
                    if (!level.hasChunkAt(pos)) continue
                    val state = level.getBlockState(pos)
                    // Still water and nothing else: not a waterlogged stair, not kelp, not a current.
                    if (!state.`is`(Blocks.WATER) || !state.fluidState.isSource) continue
                    level.setBlock(pos, Blocks.FROSTED_ICE.defaultBlockState(), Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE)
                    ice.add(pos.asLong())
                }
            }
        }
    }

    /** The server is stopping, its worlds still up: every ship let go, and her ice back to water before it is saved. */
    fun releaseAll(server: MinecraftServer) {
        for (hold in holds) server.getLevel(hold.dimension)?.let { release(it, hold) }
        holds.clear()
    }

    /** Server stopped. */
    fun reset() = holds.clear()

    /** How far out from her hull the ice reaches, in blocks, and how deep it is. */
    private const val BAND = 3.0
    private const val DEPTH = 2

    /** How far out the ice reaches round a hull wholly under water, all the way down her sides. */
    private const val CAGE = 1.5

    /** The most ice one vessel gets. */
    private const val MAX_ICE = 6000

    /** The share of the ice gone that lets her go early, and how often it is counted, in ticks. */
    private const val FREE_SHARE = 0.75
    private const val LOOK_EVERY = 10L

    /** Quarters of her time, each cracking the ice one stage further. */
    private const val STAGES = 4L

    /** How long a ship with no water to freeze is held, in ticks. */
    private const val DRY_TICKS = 40L
}
