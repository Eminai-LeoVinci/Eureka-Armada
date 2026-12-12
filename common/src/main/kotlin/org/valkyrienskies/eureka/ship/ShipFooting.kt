package org.valkyrienskies.eureka.ship

import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Intersectiond
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.joml.primitives.AABBd
import org.valkyrienskies.mod.common.getShipsIntersecting
import org.valkyrienskies.mod.common.util.toJOML

/**
 * Ship decks counted as ground by vanilla's crouch edge check (N28).
 *
 * Crouching asks the level whether a box just under the player's feet is empty, and backs each step off while it
 * is. The level only knows its own blocks, and a ship's deck lives in the shipyard, far away, so on a ship every
 * direction reads as a cliff. [shipSupports] answers that question for ships: does any ship block's collision reach
 * into this world-space box?
 *
 * On 1.20.1 two things ask it:
 *  - MixinPlayerCrouchOnShips folds it into vanilla's own test. The server always runs that, and so does the client
 *    once the CENTRE of the player's feet is past the rim.
 *  - While that centre is over a ship block, official VS2 2.4.11 takes the client's check over with a guard of its
 *    own that stops the player there (MixinPlayer, EntityDragger.backOff). MixinVS2CrouchBackOff answers that guard
 *    with [backOffFromEdge], vanilla's stepping on the same footing.
 * Both give the same answer, so the client crouches exactly as the server expects: at vanilla's sneak speed, leaning
 * out over the rim as on land and stopping with [RIM_INSET] of the hitbox still over the deck.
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

    /** Vanilla's crouch step: each pass backs a move off by this much, and anything smaller goes to zero. */
    private const val STEP = 0.05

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

    /**
     * Vanilla 1.20.1's `Player.maybeBackOffFromEdge` stepping, with ship blocks counted as ground: [move] with each
     * horizontal component backed off toward zero until the player would still be standing on something.
     *
     * The other conditions vanilla checks first (not flying, not climbing, a player's own move, crouching) are the
     * ones VS2's guard has already checked before it calls in here; the one it leaves out, being above ground at
     * all, is checked here, so a player in mid-air is left alone exactly as vanilla leaves them.
     */
    @JvmStatic
    fun backOffFromEdge(player: Player, move: Vec3): Vec3 {
        if (!isAboveGround(player)) return move
        val down = -player.maxUpStep().toDouble()
        var dx = move.x
        var dz = move.z
        while (dx != 0.0 && noFooting(player, player.boundingBox.move(dx, down, 0.0))) dx = towardZero(dx)
        while (dz != 0.0 && noFooting(player, player.boundingBox.move(0.0, down, dz))) dz = towardZero(dz)
        while (dx != 0.0 && dz != 0.0 && noFooting(player, player.boundingBox.move(dx, down, dz))) {
            dx = towardZero(dx)
            dz = towardZero(dz)
        }
        return Vec3(dx, move.y, dz)
    }

    /** Vanilla 1.20.1's `Player.isAboveGround`, on the same footing. */
    private fun isAboveGround(player: Player): Boolean {
        if (player.onGround()) return true
        val step = player.maxUpStep()
        return player.fallDistance < step &&
            !noFooting(player, player.boundingBox.move(0.0, (player.fallDistance - step).toDouble(), 0.0))
    }

    /** Nothing to stand on in [box]: neither the world's blocks nor any ship's. */
    private fun noFooting(player: Player, box: AABB): Boolean =
        player.level().noCollision(player, box) && !shipSupports(player.level(), player, box)

    /** One vanilla crouch step toward zero. */
    private fun towardZero(v: Double): Double = when {
        v < STEP && v >= -STEP -> 0.0
        v > 0.0 -> v - STEP
        else -> v + STEP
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
