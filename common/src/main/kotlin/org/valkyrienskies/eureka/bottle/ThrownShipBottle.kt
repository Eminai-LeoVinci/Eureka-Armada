package org.valkyrienskies.eureka.bottle

import org.valkyrienskies.eureka.util.nbt.*

import java.util.UUID
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.TicketType
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.BlockTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.projectile.ItemSupplier
import net.minecraft.util.Mth
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.Level
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.joml.primitives.AABBdc
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaEntities
import org.valkyrienskies.eureka.EurekaItems
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.armada.SubAir
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.getShipMountedTo
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.world.clipIncludeShips

/**
 * A Ship Bottle in flight -- thrown to take a ship, or thrown to let one out.
 *
 * One entity covers both because they are the same object in the air, and which one it is is simply which stack
 * it is carrying. A bottle with a wheel marked on it goes and *fetches*; a bottle with a ship in it goes and
 * *spills*. Everything up to the moment it lands is identical.
 *
 * ## The arc
 * It leaves the hand like an ender pearl at half strength and falls under gravity -- about twenty blocks on a
 * good throw. It is not fragile and not flammable: it will ride a lava lake as happily as a pond, because a
 * bottle that burned up with a ship inside it would be an unrecoverable loss on a bad throw.
 *
 * On water or lava it comes to rest **at the surface** rather than on top of it -- the waterline runs through
 * the bottle, which is both what a floating bottle looks like and where the ship's keel wants to be.
 *
 * ## After it lands
 * A **bottled ship** lets its ship out where it stopped: afloat if that was water, keel on the ground if it was
 * not.
 *
 * A **marked bottle** floats up off wherever it landed and sets out for its wheel, closing at a speed that
 * winds up over distance so that a ship under sail cannot outrun it. Inside the ship's influence border it eases
 * off and is carried along by the hull, exactly as a player standing on the deck is -- which is what makes the
 * capture certain rather than a chase. It stations [RISE_ABOVE] blocks over the wheel, takes the ship, holds
 * for [HOVER_TICKS] so the moment reads, and then comes home.
 *
 * (0.1.4) A **Splash Ship Bottle** has no wheel to go and fetch: it takes the first ship it comes down on, right
 * where it struck, holds for [HOVER_TICKS] and comes home as a Bottled Ship (the same one any bottle makes, owner
 * 12-18) -- or, having hit anything else,
 * comes straight home empty. See [launchSplash] and [splash].
 *
 * ## Coming home
 * It never drops what it is holding. Whatever the outcome -- a ship caught, a ship refused, a wheel that went
 * missing mid-flight -- the bottle flies back to whoever threw it and puts itself in their inventory, passing
 * through anything in the way. A ship is too much to lose to a bad landing.
 *
 * The trip home is capped by `shipBottleReturnSeconds` (30 by default; [returnCapTicks]). A bottle that has not
 * made it when that runs out appears in the thrower's inventory, wherever they are, the way an ender pearl
 * simply arrives. 0 sends it there at once; -1 means the cap never runs out.
 *
 * A thrower in another dimension, or more than [FLY_RANGE] away, is not chased: the bottle stops where it is and
 * waits, still holding its chunk and still counting ([goHome]) -- for them to come back within range (it flies
 * home), for the cap (it arrives), or for another player to walk into its chunk (it goes to its owner at once).
 * At -1 a bottle that has had to wait stays put until a player walks into its chunk, which makes one left behind
 * on purpose a chunk loader, as a pearl is one. A capture carries on while its thrower is away; a release does not.
 *
 * A thrower leaving the game gets every bottle they still have out in their inventory ([sendAllHome]) -- left
 * behind, it would be saved in a chunk nobody may load again. At -1, or leaving dead, the bottles stay in the
 * world instead and wake at the thrower's next login ([BottleAnchors]). A dead thrower is waited for, since an
 * item given to a player on the respawn screen is thrown away when they respawn; so is one in the End credits,
 * or falling into the void.
 *
 * ## Keeping its chunk alive
 * An entity only moves while its chunk is simulated, and outside the server's simulation distance nothing is.
 * A captain sailing away faster than the bottle could come home used to leave it hanging in mid-air wherever
 * the simulated area ended, until they went back for it. So while its thrower is online the bottle holds a
 * short, self-expiring chunk ticket on the chunk it is in -- the treatment vanilla gave ender pearls in 1.21.2,
 * which 1.21.1 predates -- plus the chunk it is about to cross into, so that a bottle at full speed does not
 * stall at every chunk edge waiting for the next one to come up. It also keeps its dimension awake, which an
 * empty one otherwise stops being after fifteen seconds. See [holdChunks].
 *
 * ## Where the ship actually goes
 * Nothing about the flight owns the ship. Capture is [ShipBottle.take] and release is [ShipBottle.releaseOnWater],
 * [ShipBottle.releaseOnIce] or [ShipBottle.releaseOnGround] -- the flight is presentation over transactions that
 * already worked.
 */
class ThrownShipBottle(type: EntityType<out ThrownShipBottle>, level: Level) : Entity(type, level), ItemSupplier {

    private enum class Phase { ARC, HOMING, HOVER, RETURN }

    private var phase = Phase.ARC

    /** The wheel this bottle is going for, in the ship's own coordinates. Null on a bottle carrying a ship. */
    private var helm: BlockPos? = null
    private var thrower: UUID? = null

    /** What the bottle is holding. Starts as the thrown stack and becomes the bottled ship on a capture. */
    private var carried: ItemStack = ItemStack.EMPTY

    /**
     * (0.1.4) The ship a splash bottle flies straight through: the ship its thrower was seated in when they threw it
     * (her helm or a gun), so a captain can throw at another ship from the wheel without taking his own. Null for every
     * other bottle. Saved, so a throw whose chunk saves mid-flight still passes her.
     */
    private var passThrough: Long? = null

    private var hover = 0
    private var chase = APPROACH_SPEED

    /**
     * Ticks spent on the way out: the throw, the chase and the hover. A bottle that has not reached its wheel
     * by [OUTBOUND_TICKS] gives up and heads home. Saved, unlike [tickCount], which starts again from nothing
     * every time the chunk loads.
     */
    private var outbound = 0

    /** Ticks spent on the way home, flying or waiting. At the configured cap the bottle arrives. Saved. */
    private var returning = 0

    /**
     * Under a cap of -1, set once the bottle has had to stop and wait (its thrower in another dimension or too
     * far away), and kept until a player walks into its chunk: that is what makes it stay put as a chunk loader
     * instead of setting off the moment its thrower is back in its dimension somewhere. Saved.
     */
    private var waiting = false

    /** Whether this bottle has written a [BottleAnchors] note since it loaded. Not saved. */
    private var noted = false

    /** Whether this bottle has cleared any old note since it loaded. Not saved. */
    private var settled = false

    /**
     * The chunks this bottle holds a ticket on, as [ChunkPos.toLong] keys -- the one it is in and the one it is
     * about to enter, so never more than four. Not saved: tickets do not survive a restart, and the first tick
     * after a load buys fresh ones.
     */
    private val held = HashSet<Long>(4)

    /**
     * What makes the flight look like a flight.
     *
     * This bottle's path is decided entirely on the server -- it is steered by ship transforms the client
     * cannot reproduce -- so unlike an arrow or an eye of ender there is no physics for the client to run
     * alongside. Without a handler the client simply snaps to each position packet and the renderer has a
     * single tick to catch up, which reads as roughly ten frames a second no matter how well the game is
     * running. The modern branch hands this to vanilla's InterpolationHandler; 1.21.1 has no such class,
     * so this is the boat-style lerp written out: [lerpTo] stores each packet's target and the client tick
     * eases toward it over [INTERPOLATION_STEPS] ticks.
     */
    private var lerpSteps = 0
    private var lerpX = 0.0
    private var lerpY = 0.0
    private var lerpZ = 0.0

    override fun lerpTo(x: Double, y: Double, z: Double, yRot: Float, xRot: Float, steps: Int) {
        lerpX = x
        lerpY = y
        lerpZ = z
        lerpSteps = INTERPOLATION_STEPS
    }

    private fun interpolateClient() {
        if (lerpSteps <= 0) return
        setPos(
            x + (lerpX - x) / lerpSteps,
            y + (lerpY - y) / lerpSteps,
            z + (lerpZ - z) / lerpSteps
        )
        lerpSteps--
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        builder.define(SHOWN, ItemStack.EMPTY)
    }

    /** Not a target, and not fuel. Shooting one down would strand the ship inside it nowhere at all. */
    override fun hurt(source: DamageSource, amount: Float): Boolean = false

    /** What the client draws. The swap from empty bottle to full one is the whole visual payoff of a capture. */
    override fun getItem(): ItemStack = entityData.get(SHOWN)

    private fun carry(stack: ItemStack) {
        carried = stack
        entityData.set(SHOWN, stack.copy())
    }

    /**
     * Throw this bottle. [helm] is the marked wheel for a capture, or null for a bottle carrying a ship out.
     */
    fun launch(from: ServerPlayer, stack: ItemStack, helm: BlockPos?) {
        this.thrower = from.uuid
        this.helm = helm
        carry(stack.copyWithCount(1))
        setPos(from.x, from.eyeY - 0.15, from.z)
        deltaMovement = from.lookAngle.scale(THROW_POWER)
    }

    /**
     * (0.1.4) Throw a Splash Ship Bottle: [launch] with no wheel, plus two things a thrown splash potion does. It leaves
     * with its thrower's own motion, as vanilla's Projectile.shootFromRotation adds it -- without that, a captain on an
     * elytra overtakes the bottle the moment it leaves the hand -- and it ignores the ship its thrower was seated in
     * ([passThrough]). The Ship Bottle and the Bottled Ship still leave the hand as they always have.
     */
    fun launchSplash(from: ServerPlayer, stack: ItemStack) {
        launch(from, stack, null)
        val moving = from.knownMovement
        deltaMovement = deltaMovement.add(moving.x, if (from.onGround()) 0.0 else moving.y, moving.z)
        passThrough = shipAboard(from)
    }

    /**
     * (0.1.4) Whether this is a Splash Ship Bottle on its way out: empty, with no wheel to fetch, so it takes the first
     * ship it hits. Read off what the bottle carries, which is saved with its item id, so it needs no flag of its own;
     * once it holds a ship it is simply a bottle coming home.
     */
    private fun splashing(): Boolean = helm == null && carried.`is`(EurekaItems.SPLASH_SHIP_BOTTLE.get())

    override fun tick() {
        super.tick()

        val level = level() as? ServerLevel ?: run {
            interpolateClient()
            return
        }

        val owner = owner(level)
        if (owner == null) {
            // No thrower on record at all: there is nobody to fly to, ever, so set it down safely.
            val id = thrower ?: run {
                putDown(level)
                return
            }
            // The thrower is offline: left under a cap of -1, left dead, stranded by a crash, or from before this
            // version. It waits where it is, holding no chunks, because chunks are not kept loaded for a player
            // who is not here. It notes itself down (once per load), so that its thrower's next login wakes it
            // even if this chunk is never visited again. See [BottleAnchors].
            holdStill()
            releaseChunks(level)
            if (!noted) {
                BottleAnchors.remember(level, uuid, id, chunkPosition())
                noted = true
            }
            return
        }
        // Its thrower is here, so any note saying where it was left has done its job.
        if (noted || !settled) {
            BottleAnchors.forget(level, uuid)
            noted = false
            settled = true
        }
        if (!canReceive(owner)) {
            // Dead on the respawn screen, watching the End credits, or falling through the void. An item handed
            // to a dead player is thrown away with the rest of their inventory when they respawn, and one handed
            // to a player in the void goes with them, so the bottle waits in the air -- still holding its chunk,
            // and with its clock stopped, so that it is still flying when they come back, wherever they respawn.
            holdStill()
            holdChunks(level)
            return
        }

        // A capture carries on without its captain -- ShipBottle.take only needs them for the chat lines -- so a
        // thrower who steps through a portal straight after throwing still comes back to a full bottle. A release
        // does not: a ship let out into a world its captain has left would be the wrong surprise, and a bottle
        // carrying one out has spent nothing yet, so it simply heads back with her. (0.1.4) A splash bottle on its way
        // out is a capture, and carries on like one.
        if (phase == Phase.ARC && helm == null && !splashing() && owner.level() !== level) beginReturn()

        trail(level)

        when (phase) {
            Phase.ARC -> arc(level, owner)
            Phase.HOMING -> home(level, owner)
            Phase.HOVER -> {
                deltaMovement = Vec3.ZERO
                if (--hover <= 0) beginReturn()
            }
            Phase.RETURN -> goHome(level, owner)
        }
        if (isRemoved) return

        // A bottle that lost its ship -- the wheel broken mid-flight, the chunk gone -- must not orbit forever.
        // Running out of patience sends it home rather than ending it.
        if (phase != Phase.RETURN && ++outbound > OUTBOUND_TICKS) beginReturn()

        // After the move, not before: a bottle that has just crossed into a chunk nobody is simulating would
        // not get another tick to ask for it.
        holdChunks(level)
    }

    /**
     * Stop where it is for this tick. Mid-throw the bottle's velocity lives in [deltaMovement] and nowhere else,
     * so it is left alone then: a throw paused while its thrower jumps or dies carries on along its arc after,
     * instead of dropping straight down from where it stopped. (Holding still is simply not calling [arc].)
     */
    private fun holdStill() {
        if (phase != Phase.ARC) deltaMovement = Vec3.ZERO
    }

    // ---- Act one: the throw -------------------------------------------------------------------------------

    private fun arc(level: ServerLevel, owner: ServerPlayer) {
        val motion = deltaMovement.add(0.0, -GRAVITY, 0.0).scale(DRAG)
        val from = position()
        val to = from.add(motion)
        // Held in the air, gravity and all, until the chunk ahead is simulated (see [canEnter]). The unchanged
        // motion is what has [holdChunks] keep asking for that chunk.
        if (!canEnter(level, to)) return
        // Fluid.ANY is what makes the sea a surface to land on rather than something to fall through. The hit
        // lands on the top face of the topmost fluid block, which is the waterline exactly. (Clipped only once
        // [to] is simulated: a clip reads blocks, and reading a chunk that is not loaded loads it on the spot.)
        // (0.1.5) Not for a splash bottle in a sub's or a boat's dry air (sub air, hull air): the world there is the
        // sea, so the waterline would catch it as it left the thrower's hand and send it home empty. In dry air only
        // blocks stop it, the hull's own included, so it takes the ship it was thrown inside.
        val inDryAir = splashing() &&
            (SubAir.isShielded(level, from.x, from.y, from.z) || SubAir.isShielded(level, to.x, to.y, to.z))
        val fluid = if (inDryAir) ClipContext.Fluid.NONE else ClipContext.Fluid.ANY
        val context = ClipContext(from, to, ClipContext.Block.COLLIDER, fluid, this)
        // VS2 makes every clip see ships too, so a hit can be a block of a ship: its blockPos then sits in her
        // shipyard and its location in the world. (0.1.4) A splash bottle's clip leaves out its thrower's own ship.
        val skip = passThrough?.takeIf { splashing() }
        val hit = if (skip != null) level.clipIncludeShips(context, true, skip) else level.clip(context)
        // A diagonal step can stop in a corner chunk on the way to [to]; that one has to be ready too.
        if (hit.type == HitResult.Type.BLOCK && !canEnter(level, hit.location)) return
        deltaMovement = motion

        if (hit.type == HitResult.Type.BLOCK) {
            setPos(hit.location.x, hit.location.y, hit.location.z)
            deltaMovement = Vec3.ZERO
            land(level, hit, owner)
            return
        }

        setPos(to.x, to.y, to.z)
        // Thrown off the edge of the world. Nothing has been spent yet, so it can still be handed back.
        if (y < level.minBuildHeight - 8) beginReturn()
    }

    private fun land(level: ServerLevel, hit: BlockHitResult, captain: ServerPlayer) {
        if (splashing()) {
            splash(level, hit, captain)
            return
        }
        val marked = helm
        if (marked != null) {
            // An empty bottle floats where it fell -- on the waterline, on the ground, on lava -- and sets off.
            phase = Phase.HOMING
            chase = APPROACH_SPEED
            return
        }

        // On water or ice she comes out a boat, on anything else as she always has. Ice counts only when the
        // bottle came down on top of it -- the side of a floe or a berg is a wall like any other.
        val let = when {
            !level.getFluidState(hit.blockPos).isEmpty ->
                ShipBottle.releaseOnWater(level, captain, carried, hit.blockPos)
            hit.direction == Direction.UP && level.getBlockState(hit.blockPos).`is`(BlockTags.ICE) ->
                ShipBottle.releaseOnIce(level, captain, carried, hit.blockPos)
            else -> ShipBottle.releaseOnGround(level, captain, carried, hit.blockPos.relative(hit.direction))
        }

        // A refusal has already said why in chat. The ship is still in the bottle and the bottle goes back --
        // a hull that will not fit must never cost the player the ship.
        if (let) discard() else beginReturn()
    }

    /**
     * (0.1.4) A Splash Ship Bottle has come down. On a ship it takes her, through the same wheel and the same refusals
     * as a marked bottle ([ShipBottle.captureWheel], then [ShipBottle.take]), and becomes a Bottled Ship. On
     * anything else, or refused, it heads straight back empty, by the road home every bottle takes.
     *
     * Only blocks stop it, as they stop every bottle: mobs, players and other bottles are flown through. A ship of its
     * thrower's own vessel -- a hull welded to the one they threw from -- is not taken either; the clip can only leave
     * out one ship, and the rest of the vessel is caught here.
     */
    private fun splash(level: ServerLevel, hit: BlockHitResult, captain: ServerPlayer) {
        level.sendParticles(ParticleTypes.SPLASH, x, y, z, 12, 0.25, 0.1, 0.25, 0.0)
        val struck = level.getLoadedShipManagingPos(hit.blockPos) as? LoadedServerShip ?: run {
            beginReturn()
            return
        }
        val own = passThrough?.let { level.shipObjectWorld.loadedShips.getById(it) }
        if (own != null && ArmadaGroup.sameVessel(level, struck, own)) {
            PathMessages.send(captain, "That is your own ship -- the bottle is coming back.", PathMessages.Kind.WARN)
            beginReturn()
            return
        }
        val wheel = ShipBottle.captureWheel(level, captain, hit.blockPos, "take") ?: run {
            beginReturn()
            return
        }
        takeTheShip(level, wheel, captain)
    }

    // ---- Act two: the chase -------------------------------------------------------------------------------

    private fun home(level: ServerLevel, captain: ServerPlayer) {
        val marked = helm ?: run { beginReturn(); return }
        val ship = level.getLoadedShipManagingPos(marked) ?: run {
            PathMessages.send(captain, "The bottle lost its ship.", PathMessages.Kind.WARN)
            beginReturn()
            return
        }

        // Asked again every tick, because the wheel is on a ship: it moves, and its own coordinates say nothing
        // about where the hull is drawn.
        val wheel = ship.shipToWorld.transformPosition(
            Vector3d(marked.x + 0.5, marked.y + 0.5, marked.z + 0.5)
        )
        val to = Vec3(wheel.x, wheel.y + RISE_ABOVE, wheel.z)
        val gap = to.subtract(position())
        val distance = gap.length()

        if (distance < ARRIVED_WITHIN) {
            takeTheShip(level, marked, captain)
            return
        }

        // Inside the border the bottle eases off and rides with the hull; outside it winds up. The wind-up is
        // what makes the capture certain: a bottle held to one steady pace would trail a ship under sail
        // forever, and one that never slowed would arrive at the wheel as a blur.
        val aboard = withinInfluence(ship.worldAABB, position())
        chase = if (aboard) {
            (chase - BRAKE).coerceAtLeast(APPROACH_SPEED)
        } else {
            (chase + ACCELERATION).coerceAtMost(MAX_CHASE)
        }

        var step = gap.normalize().scale(minOf(chase, distance))
        if (aboard) {
            // Carried, exactly as a player standing on the deck is. VS2's own carry is a client-side affair
            // decided by the local player's influence border, so this is the server-side equivalent: take the
            // hull's motion as our own, and the ship cannot sail out from under us.
            val v = ship.velocity
            step = step.add(v.x() / 20.0, v.y() / 20.0, v.z() / 20.0)
        }

        deltaMovement = step
        if (canEnter(level, position().add(step))) setPos(x + step.x, y + step.y, z + step.z)
    }

    /** (0.1.4) Every capture makes the one Bottled Ship (owner, 12-18). */
    private fun takeTheShip(level: ServerLevel, marked: BlockPos, captain: ServerPlayer) {
        helm = null
        deltaMovement = Vec3.ZERO

        val taken = ShipBottle.take(level, captain, marked)
        if (taken != null) {
            carry(taken)
            level.playSound(null, x, y, z, SoundEvents.BOTTLE_FILL, SoundSource.PLAYERS, 1.0f, 1.0f)
        }
        // On a refusal the bottle keeps the empty it set out with, and still goes home with it.

        phase = Phase.HOVER
        hover = HOVER_TICKS
    }

    // ---- Act three: the way back --------------------------------------------------------------------------

    private fun beginReturn() {
        phase = Phase.RETURN
        chase = APPROACH_SPEED
        returning = 0
    }

    private fun comeHome(level: ServerLevel, captain: ServerPlayer) {
        // Out of time: stop flying and arrive. Checked before the move, so a cap of 0 skips the flight entirely.
        if (outOfTime()) {
            sendHome(captain, level)
            return
        }

        // Never below the floor arc() turns back at: a captain falling into the void must not take the bottle
        // down past the line where the game deletes entities, ship and all. It waits there for them instead.
        val target = captain.position().add(0.0, captain.bbHeight * 0.5, 0.0)
        val to = Vec3(target.x, maxOf(target.y, level.minBuildHeight - 8.0), target.z)
        val gap = to.subtract(position())
        val distance = gap.length()

        if (distance < CAUGHT_WITHIN) {
            sendHome(captain, level)
            return
        }

        // Straight through whatever is in the way. The bottle is guaranteed to arrive, so terrain is not
        // allowed a say in it.
        chase = (chase + ACCELERATION).coerceAtMost(MAX_CHASE)
        val step = gap.normalize().scale(minOf(chase, distance))
        deltaMovement = step
        if (canEnter(level, position().add(step))) setPos(x + step.x, y + step.y, z + step.z)
    }

    /**
     * Whether the bottle may move to [to] this tick: always within its own chunk, and into another only once that
     * one is simulated. An entity that crosses into a chunk that is not stops being ticked on the spot, so it
     * could never renew the ticket that would bring the chunk up, and it would hang there with its ship inside.
     * Inside the view distance the next chunk is ready at once; beyond it, the lookahead in [holdChunks] asked
     * for it a few ticks early, and if it is still coming up the bottle simply waits a tick or two.
     */
    private fun canEnter(level: ServerLevel, to: Vec3): Boolean {
        if ((Mth.floor(to.x) shr 4) == (Mth.floor(x) shr 4) && (Mth.floor(to.z) shr 4) == (Mth.floor(z) shr 4)) {
            return true
        }
        return level.isPositionEntityTicking(BlockPos.containing(to))
    }

    /**
     * The game deletes anything that falls 64 blocks below the world, and a bottle with a ship in it must never
     * be deleted. [comeHome] and [arc] already keep it above that line; this is the backstop.
     */
    override fun onBelowWorld() {
        if (level().isClientSide) return super.onBelowWorld()
        setPos(x, level().minBuildHeight - 8.0, z)
        deltaMovement = Vec3.ZERO
        if (phase != Phase.RETURN) beginReturn()
    }

    /**
     * Put the bottle in [captain]'s inventory and end the flight -- caught, out of time, left behind by a portal,
     * or its thrower leaving the game. [level] is the bottle's own level, which is where any mark it carries
     * points.
     */
    private fun sendHome(captain: ServerPlayer, level: ServerLevel, quietly: Boolean = false) {
        if (isRemoved) return
        // A bottle can be a long time coming home -- it chases its wheel until it arrives or runs out of
        // patience -- and the ship it was marked for may be gone by the time it gets here, bottled by
        // something else or taken apart. Handing back a bottle still pointed at it is handing back one
        // that cannot be thrown, so the mark goes and the bottle is simply empty again.
        ShipBottle.forgetDeadMark(level, carried)
        val stack = carried
        carried = ItemStack.EMPTY
        if (!stack.isEmpty) {
            // In creative, Inventory.add "succeeds" with a full inventory by deleting the stack, ship and all, so
            // a creative captain with no free slot gets it on the ground like anybody else with a full one.
            val roomless = captain.hasInfiniteMaterials() && captain.inventory.freeSlot < 0
            if (roomless || !captain.inventory.add(stack)) {
                // At their feet, unless their feet are in the void, where it would be deleted: then where the
                // bottle is. Callers never hand a bottle to a player who cannot receive it (see [canReceive]).
                if (captain.y >= captain.level().minBuildHeight) {
                    captain.drop(stack, false)?.let(::keepSafe)
                } else {
                    placeSafely(level, stack)
                }
            }
        }
        if (!quietly) {
            captain.level().playSound(
                null, captain.x, captain.y, captain.z,
                SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.4f, 1.6f
            )
        }
        discard()
    }

    /** Last resort: a bottle with no thrower on record. Leave it where it is rather than deleting a ship. */
    private fun putDown(level: ServerLevel) {
        if (isRemoved) return
        if (!carried.isEmpty) placeSafely(level, carried)
        carried = ItemStack.EMPTY
        discard()
    }

    /** [stack] on the ground where the bottle is, never below the world, and protected by [keepSafe]. */
    private fun placeSafely(level: ServerLevel, stack: ItemStack) {
        val item = ItemEntity(level, x, maxOf(y, level.minBuildHeight + 1.0), z, stack)
        keepSafe(item)
        level.addFreshEntity(item)
    }

    /**
     * A bottle with a ship in it that has to go on the ground -- a full inventory, or no thrower to give it to --
     * must not despawn after five minutes or burn, the way any dropped item would. The ship goes with it.
     */
    private fun keepSafe(item: ItemEntity) {
        if (ShipBottle.templateOf(item.item) == null) return
        item.setUnlimitedLifetime()
        item.isInvulnerable = true
        // Hangs where it is put instead of falling. Invulnerability does not cover the void -- the game simply
        // deletes anything 64 blocks under the world -- and a drop over the End's void, or an airship's deck that
        // has moved on, would otherwise fall all the way.
        item.isNoGravity = true
        item.deltaMovement = Vec3.ZERO
    }

    /**
     * `/kill`, or a lag-clearing mod's sweep, would otherwise delete the ship inside along with the bottle. A
     * waiting bottle can now stay in the world for a long time, so the ship is handed over instead -- to its
     * thrower if they can take it, or set down safely where the bottle was -- and the bottle goes as asked.
     */
    override fun kill() {
        val level = level() as? ServerLevel ?: return super.kill()
        val owner = owner(level)
        if (owner != null && canReceive(owner)) sendHome(owner, level, quietly = true) else putDown(level)
    }

    /**
     * The trip home. The bottle flies to its thrower while they are in this dimension and within [FLY_RANGE];
     * otherwise it stops where it is and waits, keeping its chunk loaded.
     *
     * Waiting, with a cap of 0 or more: the clock keeps running, and the bottle sets off again if the thrower
     * comes back within range, arrives in their inventory when the clock runs out, or goes to them at once if
     * another player walks into its chunk -- wherever they are.
     *
     * Waiting, with a cap of -1: the clock never runs out, and the bottle stays put until a player walks into its
     * chunk. Its thrower: it flies to them. Anybody else: it goes to its thrower's inventory, wherever they are.
     * Its thrower merely coming back to the dimension, or near it, is not enough -- that is what lets a bottle
     * left behind on purpose keep a farm running, the way an ender pearl does.
     *
     * [FLY_RANGE] is also what keeps a bottle from ploughing a line of loaded (and, past the edge of the explored
     * world, newly generated) chunks across the map after a thrower who teleported far away.
     */
    private fun goHome(level: ServerLevel, owner: ServerPlayer) {
        val cap = returnCapTicks()
        if (cap != null) waiting = false // only -1 holds a bottle in place; a changed cap lets it go
        val elsewhere = owner.level() !== level || horizontalDistanceSqr(owner) > FLY_RANGE * FLY_RANGE
        if (cap == null && elsewhere) waiting = true

        if (!waiting && !elsewhere) {
            comeHome(level, owner)
            return
        }

        deltaMovement = Vec3.ZERO
        val visitors = level.players().filter { it.isAlive && !it.isSpectator && it.chunkPosition() == chunkPosition() }
        if (waiting) {
            if (visitors.any { it === owner }) {
                waiting = false
                comeHome(level, owner)
            } else if (visitors.isNotEmpty()) {
                sendHome(owner, level)
            } else {
                tickLikeAPearl(level)
            }
            return
        }
        if (visitors.any { it !== owner } || outOfTime()) {
            sendHome(owner, level)
            return
        }
        tickLikeAPearl(level)
    }

    private fun horizontalDistanceSqr(player: ServerPlayer): Double {
        val dx = player.x - x
        val dz = player.z - z
        return dx * dx + dz * dz
    }

    /**
     * Random ticks for the chunk a waiting bottle holds, so the crops in it grow.
     *
     * 1.21.1 only random-ticks a chunk with a player within 128 blocks of it, ticket or no ticket; 1.21.5+ ticks
     * every chunk an ender pearl's ticket keeps fully simulated. A bottle left on purpose as a farm loader should
     * behave the same on every version, so it ticks its own chunk -- that one only, as a pearl's ticket does --
     * whenever no player is near enough for the game to be doing it already. Mobs still only spawn near players,
     * as they do around a pearl.
     */
    private fun tickLikeAPearl(level: ServerLevel) {
        val here = chunkPosition()
        if (!level.isNaturalSpawningAllowed(here)) return
        // Exactly vanilla's test (ChunkMap.euclideanDistanceSquared, from the chunk's middle block), so the bottle
        // ticks the chunk precisely when the game is not doing it already.
        val cx = here.middleBlockX.toDouble()
        val cz = here.middleBlockZ.toDouble()
        val near = level.players().any {
            !it.isSpectator && (it.x - cx) * (it.x - cx) + (it.z - cz) * (it.z - cz) < RANDOM_TICK_RANGE_SQR
        }
        if (near) return
        // Once per chunk per game tick, however many bottles wait in it -- a pearl's ticket never stacks either,
        // and sixteen bottles parked in one farm must not grow it sixteen times as fast.
        val ticked = RANDOM_TICKED.getOrPut(level.dimension()) { RandomTicked() }
        if (ticked.time != level.gameTime) {
            ticked.time = level.gameTime
            ticked.chunks.clear()
        }
        if (!ticked.chunks.add(here.toLong())) return
        val chunk = level.chunkSource.getChunkNow(here.x, here.z) ?: return
        level.tickChunk(chunk, level.gameRules.getInt(GameRules.RULE_RANDOMTICKING))
    }

    /**
     * Whether [player] can be handed a bottle right now: alive and in the world (not on the respawn screen, and
     * not removed for the End credits), and not falling into the void to a death that would take their
     * inventory with them.
     */
    private fun canReceive(player: ServerPlayer): Boolean = player.isAlive && !intoTheVoid(player)

    /**
     * One more tick on the way home, and whether that was one too many. Counted while flying and while waiting
     * in another dimension, together: the cap is the whole trip home. Never true at -1.
     */
    private fun outOfTime(): Boolean {
        val spent = returning
        if (returning < Int.MAX_VALUE) returning++
        val cap = returnCapTicks() ?: return false
        return spent >= cap
    }

    // ---- Keeping the chunk alive ----------------------------------------------------------------------------

    /**
     * Keep the bottle simulating wherever it is, by holding a ticket on the chunk it is in.
     *
     * Radius 2 is the smallest that makes the chunk itself fully simulated; its neighbours come up one level
     * short of that, which is how the game works for any chunk ticket and the same as an ender pearl's. It
     * also tickets the chunk the bottle will be in [LOOKAHEAD_TICKS] from now. Promoting a chunk to simulated
     * takes a tick or more, and a bottle at full speed crosses a chunk every six or seven ticks, so without
     * that it would stop at every chunk edge to wait. Nothing outside the bottle's own path is held.
     *
     * The tickets are renewed every tick (re-adding an existing ticket only resets its timer) and expire on
     * their own [TICKET_TIMEOUT] ticks after the last renewal, so a bottle that stops ticking for any reason
     * lets go by itself. Chunks it has left are let go at once rather than left to expire, so it never trails
     * loaded ground. Renewing on the bottle's own clock instead would go wrong after any pause in its ticking,
     * since the tickets age on the server's clock.
     */
    private fun holdChunks(level: ServerLevel) {
        val cx = Mth.floor(x) shr 4
        val cz = Mth.floor(z) shr 4
        // Clamped to the next chunk over on each axis, so this is at most a 2x2 square whatever the speed.
        val ax = ((Mth.floor(x + deltaMovement.x * LOOKAHEAD_TICKS) shr 4) - cx).coerceIn(-1, 1)
        val az = ((Mth.floor(z + deltaMovement.z * LOOKAHEAD_TICKS) shr 4) - cz).coerceIn(-1, 1)

        val want = HashSet<Long>(4)
        for (dx in minOf(0, ax)..maxOf(0, ax)) {
            for (dz in minOf(0, az)..maxOf(0, az)) want.add(ChunkPos.asLong(cx + dx, cz + dz))
        }

        val source = level.chunkSource
        for (key in held) {
            if (key !in want) source.removeRegionTicket(CHUNK_TICKET, ChunkPos(key), TICKET_RADIUS, uuid)
        }
        for (key in want) source.addRegionTicket(CHUNK_TICKET, ChunkPos(key), TICKET_RADIUS, uuid)
        held.clear()
        held.addAll(want)

        // A dimension with no players in it stops moving entities 300 ticks after the last one leaves
        // (ServerLevel.tick), ticket or no ticket -- and a bottle that stopped moving would stop renewing its
        // tickets too. Its thrower going through a portal is exactly what empties it, so the bottle keeps the
        // dimension awake while it holds a chunk there, as a 1.21.2+ ender pearl does.
        level.resetEmptyTime()
    }

    private fun releaseChunks(level: ServerLevel) {
        if (held.isEmpty()) return
        val source = level.chunkSource
        for (key in held) source.removeRegionTicket(CHUNK_TICKET, ChunkPos(key), TICKET_RADIUS, uuid)
        held.clear()
    }

    /**
     * Every way of ending a flight on purpose comes through here, so this is where the tickets are let go.
     * Unloading with the chunk does not (that path is final in [Entity]), but a chunk that is still ticketed
     * does not unload, so by then the tickets have already expired.
     */
    override fun remove(reason: RemovalReason) {
        (level() as? ServerLevel)?.let(::releaseChunks)
        super.remove(reason)
    }

    /**
     * A thin thread of light behind the bottle, so the eye has something to follow it by.
     *
     * Every other tick and one particle at a time: the bottle spends most of its flight small and far away
     * against sky or sea, and a denser trail would read as a firework rather than as a thing being carried.
     * End rod drifts almost not at all, which is what keeps the line looking like a path rather than a cloud.
     */
    private fun trail(level: ServerLevel) {
        if (isRemoved || tickCount % 2 != 0) return
        level.sendParticles(ParticleTypes.END_ROD, x, y, z, 1, 0.0, 0.0, 0.0, 0.0)
    }

    /** Whoever threw this, wherever they are on the server. Null when they are offline. */
    private fun owner(level: ServerLevel): ServerPlayer? =
        thrower?.let { level.server.playerList.getPlayer(it) }

    /**
     * (0.1.4) The id of the ship [player] is seated in at the throw (her helm or a gun), or null. Only a seat lets the
     * bottle fly through her, so a captain can throw at another ship from the wheel, while a splash thrown at the ship
     * under your feet takes her (or refuses her) like any other.
     */
    private fun shipAboard(player: ServerPlayer): Long? = (getShipMountedTo(player) as? Ship)?.id

    private fun withinInfluence(box: AABBdc, at: Vec3): Boolean =
        at.x >= box.minX() - INFLUENCE_MARGIN && at.x <= box.maxX() + INFLUENCE_MARGIN &&
            at.y >= box.minY() - INFLUENCE_MARGIN && at.y <= box.maxY() + INFLUENCE_MARGIN &&
            at.z >= box.minZ() - INFLUENCE_MARGIN && at.z <= box.maxZ() + INFLUENCE_MARGIN

    // ---- Persistence --------------------------------------------------------------------------------------

    override fun readAdditionalSaveData(input: CompoundTag) {
        helm = input.read(HELM_KEY, BlockPos.CODEC).orElse(null)
        carry(input.read(CARRIED_KEY, ItemStack.CODEC, registryAccess()).orElse(ItemStack.EMPTY))
        hover = input.getIntOr(HOVER_KEY, 0)
        outbound = input.getIntOr(OUTBOUND_KEY, 0)
        returning = input.getIntOr(RETURNING_KEY, 0)
        waiting = input.getIntOr(WAITING_KEY, 0) != 0
        phase = Phase.entries.getOrElse(input.getIntOr(PHASE_KEY, 0)) { Phase.ARC }
        thrower = runCatching { UUID.fromString(input.getStringOr(THROWER_KEY, "")) }.getOrNull()
        passThrough = input.getLongOpt(PASS_THROUGH_KEY).orElse(null)
    }

    override fun addAdditionalSaveData(output: CompoundTag) {
        helm?.let { output.store(HELM_KEY, BlockPos.CODEC, it) }
        if (!carried.isEmpty) output.store(CARRIED_KEY, ItemStack.CODEC, registryAccess(), carried)
        output.putInt(HOVER_KEY, hover)
        output.putInt(OUTBOUND_KEY, outbound)
        output.putInt(RETURNING_KEY, returning)
        output.putInt(WAITING_KEY, if (waiting) 1 else 0)
        output.putInt(PHASE_KEY, phase.ordinal)
        thrower?.let { output.putString(THROWER_KEY, it.toString()) }
        passThrough?.let { output.putLong(PASS_THROUGH_KEY, it) }
    }

    companion object {
        private val SHOWN: EntityDataAccessor<ItemStack> =
            SynchedEntityData.defineId(ThrownShipBottle::class.java, EntityDataSerializers.ITEM_STACK)

        private const val HELM_KEY = "vs_eureka:helm"
        private const val CARRIED_KEY = "vs_eureka:carried"
        private const val HOVER_KEY = "vs_eureka:hover"
        private const val PHASE_KEY = "vs_eureka:phase"
        private const val OUTBOUND_KEY = "vs_eureka:outbound"
        private const val RETURNING_KEY = "vs_eureka:returning"
        private const val WAITING_KEY = "vs_eureka:waiting"
        private const val THROWER_KEY = "vs_eureka:thrower"
        private const val PASS_THROUGH_KEY = "vs_eureka:pass_through"

        /** Half an ender pearl's, which lands it around twenty blocks out on a level throw. */
        const val THROW_POWER = 0.75
        private const val GRAVITY = 0.03
        private const val DRAG = 0.99

        /** Station height over the wheel. High enough to see the whole ship go, low enough to stay in frame. */
        const val RISE_ABOVE = 4.0

        /** The unhurried pace of the last few blocks, and the floor the chase eases back down to. */
        const val APPROACH_SPEED = 0.35
        const val MAX_CHASE = 2.5
        private const val ACCELERATION = 0.08
        private const val BRAKE = 0.25
        const val ARRIVED_WITHIN = 0.7
        const val CAUGHT_WITHIN = 1.0

        /** How far outside the hull the bottle counts as aboard. Matches VS2's default per-face extension. */
        private const val INFLUENCE_MARGIN = 2.0

        /**
         * How many ticks the client eases each position update over. Three is vanilla's own default: enough to
         * cover ordinary network jitter, short enough that the bottle is never visibly behind where it is.
         */
        private const val INTERPOLATION_STEPS = 3

        /** One second of holding the ship before it sets off home -- the beat that reads as "it is in there". */
        const val HOVER_TICKS = 20
        /** Roughly a minute to reach a ship. The way back is capped by `shipBottleReturnSeconds`. */
        private const val OUTBOUND_TICKS = 1200

        /**
         * The configured trip home in ticks, or null for -1 (never). Anything below -1 reads as -1 -- the loader
         * also rewrites it to -1 -- and a huge number cannot overflow into a negative one.
         */
        @JvmStatic
        fun returnCapTicks(): Int? {
            val seconds = EurekaConfig.SERVER.shipBottleReturnSeconds
            if (seconds < 0) return null
            return (seconds.toLong() * 20L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        /** Two is the smallest radius that makes the ticketed chunk itself simulate. */
        private const val TICKET_RADIUS = 2
        /** How far ahead along its path the bottle tickets the chunk it is about to enter. */
        private const val LOOKAHEAD_TICKS = 4.0
        /** Only matters once the bottle has stopped renewing: five seconds, then the chunk is let go. */
        private const val TICKET_TIMEOUT = 100

        /**
         * How far away (sideways) a thrower can be for the bottle to fly to them: its own tracking range, so a
         * bottle coming home is one the thrower can see coming. Farther than that it waits, like a bottle whose
         * thrower is in another dimension -- see [goHome].
         */
        private const val FLY_RANGE = 256.0

        /** Vanilla's own test for a player close enough to random-tick a chunk: 128 blocks from its middle. */
        private const val RANDOM_TICK_RANGE_SQR = 128.0 * 128.0

        /** The chunks waiting bottles have random-ticked this game tick, per dimension. See [tickLikeAPearl]. */
        private class RandomTicked {
            var time = Long.MIN_VALUE
            val chunks = HashSet<Long>()
        }

        private val RANDOM_TICKED = HashMap<ResourceKey<Level>, RandomTicked>()

        /**
         * A player in mid-air with nothing under them all the way down -- not standing, not seated, not flying or
         * gliding -- or already below the world: they are falling into the void, and whatever is in their
         * inventory dies with them. A seated captain on an airship over the void is a passenger, so not this.
         *
         * "Nothing under them", not "nothing in the column": a player dropping out of the bottom of a tunnel
         * through an End island has the island above them. The heightmap answers most cases at once; only with
         * blocks overhead is the column below their feet looked at, stopping at the first thing that would
         * catch them.
         */
        @JvmStatic
        fun intoTheVoid(player: ServerPlayer): Boolean {
            val level = player.level()
            val floor = level.minBuildHeight
            if (player.y < floor) return true
            if (player.onGround() || player.isPassenger || player.abilities.flying || player.isFallFlying) return false
            val top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, player.blockX, player.blockZ)
            if (top <= floor) return true
            if (top <= player.blockY) return false
            val pos = BlockPos.MutableBlockPos(player.blockX, player.blockY - 1, player.blockZ)
            while (pos.y >= floor) {
                val state = level.getBlockState(pos)
                if (state.blocksMotion() || !state.fluidState.isEmpty) return false
                pos.move(Direction.DOWN)
            }
            return true
        }

        /**
         * One bottle's hold on a chunk. Keyed by the bottle, not the chunk, so a bottle letting go of a chunk it
         * has left cannot take a second bottle's hold on the same chunk with it. Self-expiring, and never saved.
         */
        private val CHUNK_TICKET: TicketType<UUID> =
            TicketType.create("vs_eureka:ship_bottle", Comparator.naturalOrder(), TICKET_TIMEOUT)

        /**
         * Put every bottle [player] still has in the air into their inventory, now.
         *
         * Called as they leave the game. A bottle left flying would end up saved in whatever chunk it had
         * reached, and with its thrower gone nothing keeps that chunk loaded, so it would sit there until
         * somebody happened by -- possibly forever, and with a ship inside. Quietly, because nobody is there
         * to hear it.
         *
         * Runs on the server thread just before the player is saved: from a mixin at the head of
         * `PlayerList.remove`, and from SERVER_STOPPING. Not from Fabric's DISCONNECT event, which usually fires
         * on the network thread while the server thread carries on ticking these very bottles.
         */
        @JvmStatic
        fun sendAllHome(player: ServerPlayer) {
            val id = player.uuid
            // At -1 a bottle never teleports, so leaving does not send it home either. It stays where it is,
            // holding nothing while its thrower is away (chunks are not kept loaded for an offline player), and
            // is noted down so their next login can bring its chunk back up -- the way a 1.21.2+ ender pearl
            // is kept with its thrower and resumes when they return. See [BottleAnchors]. A player leaving dead,
            // or falling through the void, is treated the same way: whatever went into their inventory now would
            // be lost on the respawn, so their bottles wait for them and wake at the next login. (A player in
            // the End credits is not dead, and keeps everything through them, so theirs go home.)
            val stays = returnCapTicks() == null || player.isDeadOrDying || intoTheVoid(player)
            for (level in player.server.allLevels) {
                for (bottle in level.getEntities(EurekaEntities.THROWN_BOTTLE.get()) { it.thrower == id }) {
                    bottle.releaseChunks(level)
                    if (stays) {
                        BottleAnchors.remember(level, bottle.uuid, id, bottle.chunkPosition())
                        bottle.noted = true
                    } else {
                        bottle.sendHome(player, level, quietly = true)
                    }
                }
            }
        }

        /** [sendAllHome] for everyone, as the server shuts down. */
        @JvmStatic
        fun sendAllHome(server: MinecraftServer) {
            for (player in server.playerList.players.toList()) sendAllHome(player)
        }
    }
}
