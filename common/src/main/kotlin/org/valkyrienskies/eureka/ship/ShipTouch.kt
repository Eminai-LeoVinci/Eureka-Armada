package org.valkyrienskies.eureka.ship

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.BlockTags
import net.minecraft.world.phys.AABB
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.mod.common.getShipMountedTo
import org.valkyrienskies.mod.common.getShipsIntersecting
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * (0.1.4) Whether a player is physically touching a ship: seated aboard her, standing on her or carried by her (VS2's
 * carry state), or with his body against a solid block of hers. Moved here from PirateGunnerDismount, which still asks
 * it for the pirate gunners' ranged rule, so the marine potion pour (ShipMarine) can ask it too without pirate code.
 */
object ShipTouch {

    /**
     * Whether [player] is physically touching any of the ships in [group]: seated aboard, standing on one or carried
     * by one (VS2's carry state), or with his body against a solid block of hers ([contact]).
     */
    fun touching(level: ServerLevel, group: Set<Long>, player: ServerPlayer): Boolean {
        if (!player.isAlive || player.isSpectator) return false
        (getShipMountedTo(player) as? Ship)?.let { if (it.id in group) return true }
        // VS2's carry state, which it keeps fresh for a player aboard -- standing on her deck, or in the air inside
        // her border after leaving it -- and lets lapse 25 ticks after he is off her. lastShipStoodOn on its own is
        // never cleared by time, so it is only trusted together with the carry test.
        val info = (player as IEntityDraggingInformationProvider).draggingInformation
        if (info.lastShipStoodOn in group && info.isEntityBeingDraggedByAShip()) return true
        val ships = level.shipObjectWorld.loadedShips
        return group.any { id -> ships.getById(id)?.let { contact(level, it, player) } == true }
    }

    /**
     * (0.1.4) The ship [player] is touching ([touching]), or null: the one he is seated in, then the one VS2 carries him
     * on, then any loaded ship whose box reaches within a block of his body and that he is pressed against. The first
     * that answers wins, so a player standing on one deck with a hand on a neighbour's rail gets the deck he stands on.
     */
    fun touchedShip(level: ServerLevel, player: ServerPlayer): LoadedServerShip? {
        if (!player.isAlive || player.isSpectator) return null
        val ships = level.shipObjectWorld.loadedShips
        (getShipMountedTo(player) as? Ship)?.let { mounted -> ships.getById(mounted.id)?.let { return it } }
        val info = (player as IEntityDraggingInformationProvider).draggingInformation
        if (info.isEntityBeingDraggedByAShip()) {
            info.lastShipStoodOn?.let { id -> ships.getById(id)?.let { return it } }
        }
        // getShipsIntersecting walks every ship of this dimension, loaded or not: only a loaded one has blocks to touch.
        for (ship in level.getShipsIntersecting(player.boundingBox.inflate(1.0))) {
            val loaded = ships.getById(ship.id) ?: continue
            if (contact(level, loaded, player)) return loaded
        }
        return null
    }

    /**
     * Whether [player]'s body is against a block of [ship], within [CONTACT_MARGIN]: a hand on her rail, a foot on her
     * ladder, a swimmer pressed to her planks -- what the carry state misses, since VS2 only claims a body standing on
     * her. Her blocks live in her shipyard frame, so his body goes there: a box of his own width and height, centred on
     * him and squared to her (a body is round, so which way the box faces is no fact about him), scaled with her. A
     * block counts by its collision shape, so a fence post is touched at the post and not at the edge of its cell, or
     * if it can be climbed (a vine) and his body is in its cell. Water and air never count.
     *
     * The same idea as the dormant-hull boarder test, PirateShips.touchingHull, with a much tighter margin: that one
     * wakes a hull for a hand near her rail, while this one decides whether a shot from beside her counts, and a player
     * on his own deck a few hand-widths off her side is not touching her. One who really is against her is held there
     * by collision, at no distance at all.
     */
    private fun contact(level: ServerLevel, ship: Ship, player: ServerPlayer): Boolean {
        val hull = ship.shipAABB ?: return false
        val toShip = ship.worldToShip
        val midY = player.y + player.bbHeight / 2.0
        val centre = toShip.transformPosition(Vector3d(player.x, midY, player.z))
        // Shipyard blocks per world block: 1 unless she is scaled.
        val scale = toShip.transformPosition(Vector3d(player.x + 1.0, midY, player.z)).distance(centre)
        val halfWidth = (player.bbWidth / 2.0 + CONTACT_MARGIN) * scale
        val halfHeight = (player.bbHeight / 2.0 + CONTACT_MARGIN) * scale
        val body = AABB(
            centre.x - halfWidth, centre.y - halfHeight, centre.z - halfWidth,
            centre.x + halfWidth, centre.y + halfHeight, centre.z + halfWidth
        )
        // Only her own blocks can be touched, so the walk is clipped to her voxel box (max inclusive); that also keeps
        // it inside her own chunks, which are loaded for as long as she is.
        val x0 = max(floor(body.minX).toInt(), hull.minX())
        val x1 = min(floor(body.maxX).toInt(), hull.maxX())
        val y0 = max(floor(body.minY).toInt(), hull.minY())
        val y1 = min(floor(body.maxY).toInt(), hull.maxY())
        val z0 = max(floor(body.minZ).toInt(), hull.minZ())
        val z1 = min(floor(body.maxZ).toInt(), hull.maxZ())
        if (x0 > x1 || y0 > y1 || z0 > z1) return false
        // A hull scaled far down would turn one body into thousands of cells; the carry state still covers her deck.
        if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_CONTACT_CELLS) return false
        val cursor = BlockPos.MutableBlockPos()
        for (x in x0..x1) {
            for (y in y0..y1) {
                for (z in z0..z1) {
                    cursor.set(x, y, z)
                    // hasChunkAt, as GunnerMounts reads her chunks: no world-border test to trip over shipyard coordinates.
                    @Suppress("DEPRECATION")
                    val loaded = level.hasChunkAt(cursor)
                    if (!loaded) continue
                    val state = level.getBlockState(cursor)
                    if (state.isAir) continue
                    if (state.`is`(BlockTags.CLIMBABLE)) return true
                    for (box in state.getCollisionShape(level, cursor).toAabbs()) {
                        if (box.move(cursor).intersects(body)) return true
                    }
                }
            }
        }
        return false
    }

    /**
     * How close a solid block of hers must be to a player's body to count as touching, in blocks: slack for a hull that
     * moves under him between ticks, not reach (PirateShips' dormant-hull test allows 0.35).
     */
    private const val CONTACT_MARGIN = 0.1

    /** The most shipyard cells [contact] walks for one body. */
    private const val MAX_CONTACT_CELLS = 512L
}
