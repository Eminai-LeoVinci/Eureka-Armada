package org.valkyrienskies.eureka.ship

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import org.joml.Intersectiond
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.joml.primitives.AABBd
import org.valkyrienskies.mod.common.getShipsIntersecting
import org.valkyrienskies.mod.common.util.toJOML

/**
 * Ship decks counted as ground by vanilla's crouch edge check (N28).
 *
 * Crouching asks the level whether a thin box just under the player's feet is empty, and backs each step off while
 * it is. The level only knows its own blocks, and a ship's deck lives in the shipyard, far away, so on a ship every
 * direction read as a cliff: crouching froze the player in place, and nothing stopped them at the rim either.
 *
 * [shipSupports] answers that question for ships: does any ship block's collision reach into this world-space box?
 * MixinPlayerCrouchOnShips folds it into vanilla's own test, so crouching on a deck walks at vanilla's sneak speed
 * and leans out over the rim as on land, stopping with [RIM_INSET] of the hitbox still over the deck. That holds
 * at any heading or tilt, on a moving or turning ship, and on both sides, since the server runs the same move.
 *
 * VS2 has a crouch guard of its own (MixinPlayer, EntityDragger.backOff) that stops the player when the CENTRE of
 * their feet reaches the rim, but on the 1.21.x line its gate never opens, so vanilla's check is the one that runs.
 * If a VS2 port ever opens that gate again, its guard takes over from this one; the 1.20.1 tree shows how to keep
 * vanilla's feel when it does (MixinVS2CrouchBackOff).
 */
object ShipFooting {

    /** World axes: the axes of any world-space box. Read only, never written. */
    private val X = Vector3d(1.0, 0.0, 0.0)
    private val Y = Vector3d(0.0, 1.0, 0.0)
    private val Z = Vector3d(0.0, 0.0, 1.0)

    /**
     * How much of the hitbox a crouching player keeps over the deck at the rim, a side. Land never turns, so vanilla
     * stops a player with a sliver of the hitbox over the edge; a deck yaws under a hitbox that stays square to the
     * world, and a sliver is gone within a tick of a turn, which drops the player off a ship they had stopped on. A
     * tenth of a block covers several degrees of yaw a tick and keeps nearly all of vanilla's lean-out.
     */
    private const val RIM_INSET = 0.1

    /**
     * True when the collision of some ship block reaches into [box] (world space), as seen by [entity].
     *
     * Each ship whose bounds touch the box is asked in its own space: the box goes into ship space and is boxed
     * again there, which takes in every ship block that could touch it plus a few corners that can't, and an exact
     * oriented-box test against each block's shape throws those corners out. [entity] reaches the block shapes the
     * way it does in vanilla, so a scaffold or powder snow answers a crouching player as it would on land.
     */
    @JvmStatic
    fun shipSupports(level: Level, entity: Entity?, box: AABB): Boolean {
        val world = inset(box.toJOML())
        for (ship in level.getShipsIntersecting(box)) {
            val inShip = world.transform(ship.worldToShip, AABBd())
            val query = AABB(inShip.minX, inShip.minY, inShip.minZ, inShip.maxX, inShip.maxY, inShip.maxZ)
            for (shape in level.getBlockCollisions(entity, query)) {
                for (part in shape.toAabbs()) {
                    if (overlaps(part.toJOML(), ship.shipToWorld, world)) return true
                }
            }
        }
        return false
    }

    /** [box] narrowed by [RIM_INSET] a side, never past a quarter of its width. Only across: the drop is vanilla's. */
    private fun inset(box: AABBd): AABBd {
        val dx = minOf(RIM_INSET, (box.maxX - box.minX) * 0.25)
        val dz = minOf(RIM_INSET, (box.maxZ - box.minZ) * 0.25)
        return AABBd(box.minX + dx, box.minY, box.minZ + dz, box.maxX - dx, box.maxY, box.maxZ - dz)
    }

    /**
     * Whether [shipBox] (ship space), placed in the world by [shipToWorld], overlaps the world-axis [worldBox]: the
     * separating-axis test VS2 uses for block placement (MixinBlockItem), with the ship's scale in the sizes.
     */
    private fun overlaps(shipBox: AABBd, shipToWorld: Matrix4dc, worldBox: AABBd): Boolean {
        val ax = Vector3d(shipToWorld.m00(), shipToWorld.m01(), shipToWorld.m02())
        val ay = Vector3d(shipToWorld.m10(), shipToWorld.m11(), shipToWorld.m12())
        val az = Vector3d(shipToWorld.m20(), shipToWorld.m21(), shipToWorld.m22())
        // Half-sizes in WORLD units: each column's length is the ship's scale along that axis (VS2's smaller Ship
        // Creator builds at 0.5), which normalising the axes below throws away.
        val half = shipBox.getSize(Vector3d()).mul(0.5).mul(ax.length(), ay.length(), az.length())
        return Intersectiond.testObOb(
            shipToWorld.transformPosition(shipBox.center(Vector3d())), ax.normalize(), ay.normalize(), az.normalize(),
            half, worldBox.center(Vector3d()), X, Y, Z, worldBox.getSize(Vector3d()).mul(0.5)
        )
    }
}
