package org.valkyrienskies.eureka.follow

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.TagKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.HalfTransparentBlock
import net.minecraft.world.level.block.IronBarsBlock
import net.minecraft.world.level.block.NetherPortalBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.valkyrienskies.mod.common.getShipManagingPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.armada.ArmadaShipControl
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.path.ShipPaths
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.ship.ShipFootprint
import org.valkyrienskies.eureka.ship.ShipIntegrity
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Owns every ship currently keeping station on another, and drives them from the server tick.
 *
 * Shaped after [ShipPaths], which does the same job for recorded routes, with one deliberate difference: this
 * is RUNTIME ONLY. A route is a place, and a ship bound to one can sensibly pick it up again next week; a
 * follow is an order given by a player who is standing there, about a leader that may not even exist by the
 * time they come back. So nothing here is written to the save, and logging out ends every pursuit.
 *
 * ## Why this isn't part of ShipPaths
 * The two cannot both run on one hull -- they would fight over the wheel -- so they are mutually exclusive by
 * construction (see the guards in [begin] and in `ShipPaths`). But they want different things from a ship: a
 * route needs the keel, a saved binding and a re-arm poll; a follow needs the hull's centre, a live second ship
 * and none of the persistence. Folding them together would have meant a class where half the fields are null
 * depending on which mode it is in.
 */
object ShipFollows {

    /** follower ship id -> its pursuit. */
    private val followers = ConcurrentHashMap<Long, ShipFollower>()

    private val scratch = Vector3d()

    // region tick

    /**
     * Advance every pursuit whose follower lives in [level]. Call once per server world tick.
     *
     * The dimension test is the same trap [ShipPaths.tick] documents: `loadedShips` is GLOBAL across dimensions
     * while this runs once per LEVEL, so without it a ship would be steered once per dimension that exists, and
     * looked up against the wrong level's blocks.
     */
    fun tick(level: ServerLevel) {
        if (followers.isEmpty()) return

        val dimension = level.dimensionId
        val world = level.shipObjectWorld

        for ((shipId, follower) in followers) {
            val ship = world.loadedShips.getById(shipId)
            // Deliberately KEPT rather than removed. A ship that has drifted out of simulation hasn't stopped
            // following, and if we dropped the entry here there would be no way to reach its EurekaShipControl to
            // clear `pathFollowing` -- the hull would come back believing something was steering it, with nothing
            // steering it, and the abandoned-hull brakes it suppresses would never come back on. Holding the
            // entry means the ship is released properly the moment it reloads, and costs one failed lookup a tick.
            if (ship == null) continue
            if (ship.chunkClaimDimension != dimension) continue
            tickFollower(level, ship, follower)
        }
    }

    private fun tickFollower(level: ServerLevel, ship: LoadedServerShip, follower: ShipFollower) {
        val cfg = EurekaConfig.SERVER
        val world = level.shipObjectWorld

        // Welded into an armada since the order was given: a child never runs its own control law (physTick
        // returns early for one), so it cannot steer itself anywhere and the pursuit is over.
        if (ArmadaShipControl.get(ship)?.isChild == true) {
            release(ship, stopShip = false)
            ShipCrew.tell(level, ship, "Pursuit ended -- this ship is part of an armada now.", PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING)
            return
        }

        val control = ship.getAttachment(EurekaShipControl::class.java)
        if (control == null) {
            // The helm is gone, so there is nothing left to steer with.
            release(ship, stopShip = false)
            return
        }
        // Not stale, just early -- a ship reloads into the loaded-ship index before its shipyard chunks tick
        // block entities, and the helm's tick is the only thing that hands the control its own ship.
        if (!control.pathHullReady) return

        val leader = world.loadedShips.getById(follower.leaderId)
        if (leader == null || leader.chunkClaimDimension != ship.chunkClaimDimension) {
            breakOff(level, ship, follower, "Lost contact -- the leader is gone.")
            return
        }

        // A leader going down is not a leader to station on. Attachment gone means every helm aboard was
        // broken (the control deletes itself with its last helm); too far gone means the damage floor put it
        // in freefall. Either way the ship ahead is falling, and a follower that kept station would follow
        // it faithfully into the ground or the seabed -- pursuit is for ships that are going somewhere.
        val leaderControl = leader.getAttachment(EurekaShipControl::class.java)
        if (leaderControl == null || ShipIntegrity.freefall(leaderControl)) {
            breakOff(level, ship, follower, "Breaking off -- the leader is going down.")
            return
        }

        // The leader has been bound into this ship's armada since the order (so the two are one welded vessel
        // and the pursuit would chase itself), or a player's leader has become an armada's parent, whom only
        // binding into her armada follows (the same refusal the order itself gives): the pursuit is over. She is
        // still a free ship (or the armada's parent), so she stops like any other break-off rather than carrying on
        // under a cruise latched before the order.
        if (ArmadaGroup.sameVessel(level, ship, leader)) {
            release(ship, stopShip = true)
            ShipCrew.tell(
                level, ship, "Pursuit ended -- '${ShipCrew.name(leader)}' is part of your armada now.",
                PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING
            )
            return
        }
        if (follower.ownerId != null && leadsFleet(leader)) {
            release(ship, stopShip = true)
            ShipCrew.tell(
                level, ship,
                "Pursuit ended -- '${ShipCrew.name(leader)}' leads a fleet now. To sail with her, tick Armada Child at your helm.",
                PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING
            )
            return
        }

        // No blocks to measure yet. Early rather than stale, same as the helm above.
        val frame = FollowGeometry.frameOf(leader) ?: return

        // The koi case: the leader is following US, so the pair orbit each other instead of one keeping
        // station on the other. Answered here because this object owns the followers map.
        val mutual = followers[follower.leaderId]?.leaderId == follower.shipId

        // No side or slot while orbiting -- a circle has neither beams nor a queue, and letting the flip
        // hysteresis run on orbital geometry would churn the slot for nothing. A captain's Circling order holds a
        // place in the centreline queue instead, trailing there until the leader stops (12-08 request), and after
        // until it is close astern of her in her lane, where it takes the nearer beam to start its laps from rather
        // than lapping nose-on from the trail station (12-08 review).
        if (follower.trailing) {
            if (follower.side != 0) {
                follower.side = 0
                follower.slot = claimSlot(follower.leaderId, 0, follower.shipId)
            }
        } else if (!follower.circling && follower.mode == FollowMode.CIRCLE) {
            if (follower.side != 0) {
                updateSide(level, ship, leader, follower, frame)
            } else if (follower.wantsBeam) {
                val centre = FollowGeometry.centreOf(ship, scratch)
                val near = if (centre == null) 0 else FollowGeometry.sideOf(frame, centre, 0.0)
                follower.side = if (near == 0) 1 else near
                follower.slot = claimSlot(follower.leaderId, follower.side, follower.shipId)
            }
        }

        // Every pursuit goes in as the formation, for a horseshoe to keep clear of the others on this leader.
        if (!follower.tick(level, ship, control, leader, frame, mutual, followers.values)) {
            breakOff(level, ship, follower, "Pursuit ended -- the ship lost its course.")
            return
        }
        // (12-13) The pilot held turn, throttle, sway or halt long enough to take her off the follow. Not stopShip:
        // she is being driven, so whatever cruise she had stays, as a route's takeover does.
        if (follower.pilotTookOver) {
            release(ship, stopShip = false)
            ShipCrew.tell(
                level, ship, "You took the helm -- broke off pursuit of '${ShipCrew.name(leader)}'.",
                PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_STATUS
            )
            ShipCrew.tell(
                level, leader, "'${ShipCrew.name(ship)}' is no longer following you.",
                PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_STATUS
            )
            return
        }
        // (12-13) Too far above or below the leader for followBreakGrace.
        if (follower.heightLost) {
            val name = ShipCrew.name(leader)
            breakOff(
                level, ship, follower,
                if (follower.lostAbove) "Lost '$name' -- too far above her. Breaking off."
                else "Lost '$name' -- too far below her. Breaking off."
            )
            return
        }

        // One line at each edge of the orbit, to whoever is standing on deck. Consumed here rather than sent
        // from the follower because messages need the level, and the follower deliberately never sees one.
        when (follower.consumeCircleTransition()) {
            1 -> ShipCrew.tell(
                level, ship,
                if (mutual) "Circling with '${ShipCrew.name(leader)}'." else "Circling '${ShipCrew.name(leader)}'.",
                PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_STATUS
            )
            -1 -> ShipCrew.tell(
                level, ship,
                // A captain's Circling order falls back in astern of her (12-08 request). Any other order -- a
                // mutual pair whose partner has broken off -- heads back for its station, as it always did.
                if (follower.trailUnderWay && follower.mode == FollowMode.CIRCLE) {
                    "'${ShipCrew.name(leader)}' is under way -- falling in astern."
                } else {
                    "'${ShipCrew.name(leader)}' is under way -- resuming pursuit."
                },
                PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_STATUS
            )
        }

        // One rule, and it is the user's: a pursuit ends when the leader OUTPACES the follower, and at nothing
        // else. Everything that makes that hold is in `secondsAdrift` -- the distance is measured from the
        // station rather than the leader's centre so a wide berth doesn't count against a ship that is keeping
        // perfect formation, and it has to hold continuously, because a leader putting the wheel over throws
        // the station point sideways faster than any hull can chase it and that is manoeuvring, not escaping.
        // The `> 0.0` is not redundant: it is what keeps a grace of zero meaning "the moment it goes adrift".
        if (follower.secondsAdrift > 0.0 && follower.secondsAdrift >= cfg.followBreakGrace) {
            val name = ShipCrew.name(leader)
            release(ship, stopShip = true)
            ShipCrew.tell(
                level, ship,
                "Lost '$name' -- too far astern to keep up. Breaking off.",
                PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_STATUS
            )
            ShipCrew.tell(
                level, leader,
                "'${ShipCrew.name(ship)}' has fallen behind and broken off.",
                PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_STATUS
            )
        }
    }

    /**
     * Move the follower to the leader's other beam once it is clearly over there, and re-slot it.
     *
     * The margin is what makes this usable rather than maddening. Which side a ship is on is the sign of one
     * dot product, and a follower sitting dead astern -- which is exactly where one spends the whole approach --
     * has that dot product hovering around zero. Flipping on the raw sign would swap its station from port to
     * starboard and back every tick, and the ship would simply shake.
     *
     * What this buys is the case the user actually asked about: a leader that turns about. Its beam vector
     * reverses with it, which puts the follower a whole standoff onto the other side in one go -- comfortably
     * past any sensible margin -- so it takes station on the near beam instead of swinging round the stern.
     */
    private fun updateSide(
        level: ServerLevel,
        ship: LoadedServerShip,
        leader: LoadedServerShip,
        follower: ShipFollower,
        frame: FollowGeometry.Frame
    ) {
        val cfg = EurekaConfig.SERVER
        val centre = FollowGeometry.centreOf(ship, scratch) ?: return

        val lateral = (centre.x - frame.centre.x) * frame.beam.x + (centre.z - frame.centre.z) * frame.beam.z
        // Last tick's standoff rather than a fresh one: this runs before the follower has been stepped, and the
        // ship's own heading -- which the standoff is now measured against -- is only worked out in there. A
        // tick of staleness in a hysteresis band is worth nothing. Zero on the very first tick, which is safe:
        // the side was just taken from this same dot product, so the test below cannot flip it.
        val threshold = follower.standoff * cfg.followSideFlipMargin

        if (lateral * follower.side >= -threshold) return

        follower.side = -follower.side
        follower.slot = claimSlot(follower.leaderId, follower.side, follower.shipId)
    }

    /** End a pursuit that can no longer be flown, bring the ship up, and tell whoever is aboard. */
    private fun breakOff(
        level: ServerLevel,
        ship: LoadedServerShip,
        follower: ShipFollower,
        message: String,
        topic: PathMessages.Topic = PathMessages.Topic.FOLLOW_STATUS
    ) {
        release(ship, stopShip = true)
        ShipCrew.tell(level, ship, message, PathMessages.Kind.ERROR, topic)
    }

    /**
     * Take a ship off its pursuit and release the hull's guidance. Returns what was removed, or null.
     *
     * Every way OFF a pursuit goes through here. The slot the follower held is freed implicitly, because slots
     * are read back out of this map rather than tracked separately -- there is no second structure to leave
     * stale, which is the failure this shape is chosen to make impossible.
     */
    private fun release(ship: LoadedServerShip, stopShip: Boolean): ShipFollower? {
        val follower = followers.remove(ship.id)
        // Guarded: `stopShip` drops the ship's cruise too, and a ship that was never following must not lose its
        // throttle just because something asked whether it was.
        if (follower != null) ship.getAttachment(EurekaShipControl::class.java)?.pathRelease(stopShip)
        return follower
    }

    /**
     * Drop every pursuit. Call when the SERVER stops, not when a level unloads.
     *
     * This object outlives a world: in single player, quitting to the title screen stops the integrated server
     * but leaves every singleton in the JVM standing. Without this, a ship in the NEXT world that happened to
     * take a follower's id would be steered at a leader from the last one. The route feature learned this the
     * hard way -- see `ShipPaths.reset`.
     */
    fun reset() = followers.clear()

    // endregion

    // region player actions

    /**
     * Sneak+F. Begin (or end) a pursuit of whatever ship the player is looking at.
     *
     * Pressing it again while already chasing that same ship breaks off, which is why there is no separate stop
     * key: the gesture that starts a thing is the obvious one for ending it, and the pilot is by definition
     * standing on the ship in question.
     */
    fun begin(level: ServerLevel, player: ServerPlayer) {
        val world = level.shipObjectWorld

        val ownId = ShipCrew.standingOn(player)
        val own = ownId?.let { world.loadedShips.getById(it) }
            ?: return fail(player, "Stand on a ship to make it follow another.")

        // Sized off the ship giving the order, not the one being pointed at -- reach is a fact about the vessel
        // setting off, and the target isn't known until the ray has already been cast.
        val reach = targetRange(own)
        val target = lookedAtShip(level, player, reach, own)
            ?: return fail(player, "Look at a ship to follow it (within ${reach.toInt()}m).")

        // Already chasing this exact ship: the key is a toggle.
        val existing = followers[own.id]
        if (existing != null && existing.leaderId == target.id) {
            release(own, stopShip = true)
            ShipCrew.tell(level, own, "Broke off pursuit of '${ShipCrew.name(target)}'.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
            ShipCrew.tell(
                level, target,
                "'${ShipCrew.name(own)}' is no longer following you.",
                PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING
            )
            return
        }

        when (bind(level, own, target, ownerId = player.uuid)) {
            null -> Unit
            BindRefusal.ARMADA_CHILD ->
                return fail(player, "An armada follows as one vessel -- give the order from the flagship's deck.")
            BindRefusal.NO_CONTROL ->
                return fail(player, "This ship has no helm to steer it.")
            BindRefusal.NOT_READY ->
                return fail(player, "This ship's helm hasn't come up yet -- try again in a moment.")
            BindRefusal.SAME_VESSEL ->
                return fail(player, "That's your own vessel.")
            BindRefusal.FLEET_PARENT ->
                return fail(player, fleetParentLine(target))
            BindRefusal.BUSY_ROUTE ->
                return fail(player, "This ship is busy with a route -- Stop Route on the SHIFT+R wheel first.")
            BindRefusal.FOLLOW_CHAIN ->
                return fail(player, "'${ShipCrew.name(target)}' is already in this ship's follow chain.")
            BindRefusal.NO_TARGET_FRAME ->
                return fail(player, "That ship has no blocks to take station on.")
            BindRefusal.NO_OWN_CENTRE ->
                return fail(player, "This ship has no blocks to measure from.")
            BindRefusal.NO_HELM ->
                return fail(player, "This ship needs a helm before it can follow anything.")
        }
        // Non-null after a successful bind -- bind() refused with NO_CONTROL otherwise.
        val control = own.getAttachment(EurekaShipControl::class.java) ?: return
        // A captain's order: Circling trails a leader under way (12-08 request).
        followers[own.id]?.trailUnderWay = true

        val leaderName = ShipCrew.name(target)
        PathMessages.send(
            player, stationLine(FollowMode.CIRCLE, leaderName),
            PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING
        )
        ShipCrew.tellOthers(
            level, own, player,
            "This ship is now in pursuit of '$leaderName'.",
            PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING
        )
        ShipCrew.tell(
            level, target,
            "'${ShipCrew.name(own)}' is following you.",
            PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING
        )

        // Worth saying once rather than leaving someone watching a ship that isn't moving. The follow owns the
        // throttle outright, so unlike a route it does NOT need a cruise speed set -- but it does need engines.
        if (control.estimateTopSpeed() < UNDER_POWERED) {
            PathMessages.send(
                player,
                "This ship has little power -- it may not be able to keep up.",
                PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING
            )
        }
    }

    /** Stop a ship's pursuit without needing a player. */
    fun stopShip(ship: LoadedServerShip): Boolean = release(ship, stopShip = true) != null

    /**
     * The SHIFT+F wheel's pick: keep [mode]'s station on [target], the ship that was under the crosshair when the
     * wheel opened. Picking the station already held breaks off, the way pressing the old key at the same ship
     * did, and picking another one moves to it without letting go.
     */
    fun order(level: ServerLevel, player: ServerPlayer, target: LoadedServerShip, mode: FollowMode) {
        val own = ShipCrew.standingOn(player)?.let { level.shipObjectWorld.loadedShips.getById(it) }
            ?: return fail(player, "Stand on a ship to make it follow another.")
        val leaderName = ShipCrew.name(target)

        val existing = followers[own.id]
        if (existing != null && existing.leaderId == target.id) {
            if (existing.mode == mode) {
                release(own, stopShip = true)
                ShipCrew.tell(level, own, "Broke off pursuit of '$leaderName'.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
                ShipCrew.tell(level, target, "'${ShipCrew.name(own)}' is no longer following you.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
                return
            }
            val frame = FollowGeometry.frameOf(target)
                ?: return fail(player, "That ship has no blocks to take station on.")
            val centre = FollowGeometry.centreOf(own, Vector3d())
                ?: return fail(player, "This ship has no blocks to measure from.")
            val side = sideFor(mode, frame, centre)
            existing.restation(mode, side, claimSlot(target.id, side, own.id))
            existing.trailUnderWay = true // a captain's order (12-08 request)
            PathMessages.send(player, stationLine(mode, leaderName), PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
            return
        }

        bind(level, own, target, ownerId = player.uuid, mode = mode)?.let { return fail(player, refusalLine(it, target)) }
        followers[own.id]?.trailUnderWay = true // a captain's order: Circling trails her under way (12-08 request)
        val control = own.getAttachment(EurekaShipControl::class.java) ?: return

        PathMessages.send(player, stationLine(mode, leaderName), PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
        ShipCrew.tellOthers(level, own, player, "This ship is now in pursuit of '$leaderName'.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
        ShipCrew.tell(level, target, "'${ShipCrew.name(own)}' is following you.", PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING)
        if (control.estimateTopSpeed() < UNDER_POWERED) {
            PathMessages.send(player, "This ship has little power -- it may not be able to keep up.", PathMessages.Kind.WARN, PathMessages.Topic.FOLLOW_BINDING)
        }
    }

    /** The wheel's centre button: let go of whatever this ship is following. */
    fun breakOffOrder(level: ServerLevel, player: ServerPlayer) {
        val own = ShipCrew.standingOn(player)?.let { level.shipObjectWorld.loadedShips.getById(it) }
            ?: return fail(player, "Stand on a ship to give the order.")
        val follower = release(own, stopShip = true) ?: return fail(player, "This ship isn't following anything.")
        val leader = level.shipObjectWorld.loadedShips.getById(follower.leaderId)
        if (leader == null) {
            ShipCrew.tell(level, own, "Broke off pursuit.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
            return
        }
        ShipCrew.tell(level, own, "Broke off pursuit of '${ShipCrew.name(leader)}'.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
        ShipCrew.tell(level, leader, "'${ShipCrew.name(own)}' is no longer following you.", PathMessages.Kind.GOOD, PathMessages.Topic.FOLLOW_BINDING)
    }

    /** What the wheel opens on: the ship under the crosshair, within this ship's reach. */
    fun sightedFrom(level: ServerLevel, player: ServerPlayer, own: LoadedServerShip): LoadedServerShip? =
        lookedAtShip(level, player, targetRange(own), own)

    private fun stationLine(mode: FollowMode, leader: String): String = when (mode) {
        FollowMode.CIRCLE -> "Circling '$leader' -- astern of her while she is under way."
        FollowMode.PORT -> "Taking station on the port beam of '$leader'."
        FollowMode.STARBOARD -> "Taking station on the starboard beam of '$leader'."
        FollowMode.BEHIND -> "Falling in astern of '$leader'."
    }

    private fun refusalLine(refusal: BindRefusal, target: LoadedServerShip): String = when (refusal) {
        BindRefusal.ARMADA_CHILD -> "An armada follows as one vessel -- give the order from the flagship's deck."
        BindRefusal.NO_CONTROL -> "This ship has no helm to steer it."
        BindRefusal.NOT_READY -> "This ship's helm hasn't come up yet -- try again in a moment."
        BindRefusal.SAME_VESSEL -> "That's your own vessel."
        BindRefusal.FLEET_PARENT -> fleetParentLine(target)
        BindRefusal.BUSY_ROUTE -> "This ship is busy with a route -- Stop Route on the SHIFT+R wheel first."
        BindRefusal.FOLLOW_CHAIN -> "'${ShipCrew.name(target)}' is already in this ship's follow chain."
        BindRefusal.NO_TARGET_FRAME -> "That ship has no blocks to take station on."
        BindRefusal.NO_OWN_CENTRE -> "This ship has no blocks to measure from."
        else -> "This ship needs a helm before it can follow anything."
    }

    /** The beam a [mode] keeps: fixed for Port and Starboard, the centreline for Behind, the nearer for Circling. */
    private fun sideFor(mode: FollowMode, frame: FollowGeometry.Frame, centre: Vector3d): Int = when (mode) {
        FollowMode.PORT -> 1
        FollowMode.STARBOARD -> -1
        FollowMode.BEHIND -> 0
        FollowMode.CIRCLE -> FollowGeometry.sideOf(frame, centre, 0.0).let { if (it == 0) 1 else it }
    }

    /** Why [bind] said no. [begin] maps each to its player-worded refusal; other callers act on the value. */
    enum class BindRefusal {
        ARMADA_CHILD, NO_CONTROL, NOT_READY, SAME_VESSEL, FLEET_PARENT, BUSY_ROUTE, FOLLOW_CHAIN,
        NO_TARGET_FRAME, NO_OWN_CENTRE, NO_HELM
    }

    /**
     * Bind [own] to keep station on [target] -- the whole mechanics of a pursuit, with no player anywhere
     * in it. [begin] is the Sneak+F wrapper (raycast, toggle, messages); this is what pirate ships call, and
     * every guard a pursuit needs lives HERE so the two callers cannot drift apart.
     *
     * @param ownerId who gave the order, if anyone. Recorded on the follower and read by nothing today; a
     * pirate's pursuit has no owner and passes null.
     * @return null on success, or the reason the bind was refused.
     */
    fun bind(
        level: ServerLevel,
        own: LoadedServerShip,
        target: LoadedServerShip,
        ownerId: UUID?,
        mode: FollowMode = FollowMode.CIRCLE
    ): BindRefusal? {
        // Deliberately NOT what ShipPaths.resolveShip does -- that one silently promotes a child to its
        // parent. An armada moves as one vessel under the flagship's control, so a follow order bound to a
        // welded-on child is ambiguous about which ship is meant to be doing the following.
        if (ArmadaShipControl.get(own)?.isChild == true) return BindRefusal.ARMADA_CHILD

        val control = own.getAttachment(EurekaShipControl::class.java) ?: return BindRefusal.NO_CONTROL
        if (!control.pathHullReady) return BindRefusal.NOT_READY
        if (ArmadaGroup.sameVessel(level, own, target)) return BindRefusal.SAME_VESSEL
        // (12-13) A fleet's parent is followed by joining her fleet, not by a follow order. Players only: a pirate
        // still chases a player's flagship.
        if (ownerId != null && leadsFleet(target)) return BindRefusal.FLEET_PARENT
        if (ShipPaths.isBusy(own.id)) return BindRefusal.BUSY_ROUTE

        // A pair marking EACH OTHER is the koi manoeuvre -- both ships enter the circling mode and orbit their
        // shared midpoint -- so the direct A<->B case is welcomed through. Longer loops (A follows B follows C
        // follows A) are still refused: nothing in a three-ship ring is circling anything in particular, and
        // each keeps station on something that is keeping station on it while the whole ring drifts.
        val mutualPair = followers[target.id]?.leaderId == own.id
        if (!mutualPair && leadsBackTo(own.id, target.id)) return BindRefusal.FOLLOW_CHAIN

        // BEFORE pathBegin, not after. pathBegin sets `pathFollowing`, which suppresses every abandoned-hull
        // brake in physTick on the promise that something is about to steer. Bailing out after it would leave
        // that promise unkept and the flag set with no follower to clear it -- the hull would coast, unbraked
        // and unsteered, until someone sat down at the wheel. Everything that can refuse has to refuse first.
        val frame = FollowGeometry.frameOf(target) ?: return BindRefusal.NO_TARGET_FRAME
        val centre = FollowGeometry.centreOf(own, Vector3d()) ?: return BindRefusal.NO_OWN_CENTRE

        if (!control.pathBegin()) return BindRefusal.NO_HELM

        // Whichever beam of the leader this ship is already on. Because the side is taken from where the
        // follower IS, the approach never has to cross the leader's centreline -- which is most of the reason
        // this can be a simple controller and still not cut across the leader's bow.
        // 0 (dead on the centreline, i.e. directly ahead or astern) has to become something, and either answer
        // is equally good there; +1 keeps it deterministic.
        val side = sideFor(mode, frame, centre)

        followers[own.id] = ShipFollower(
            shipId = own.id,
            leaderId = target.id,
            ownerId = ownerId,
            side = side,
            slot = claimSlot(target.id, side, own.id),
            mode = mode
        )
        return null
    }

    // endregion

    // region queries

    fun followerFor(shipId: Long): ShipFollower? = followers[shipId]
    fun isFollowing(shipId: Long): Boolean = followers.containsKey(shipId)

    // endregion

    // region helpers

    /**
     * How far this ship can reach to pick up something to follow, in blocks.
     *
     * Scaled because a fixed reach reads as two different features depending on what you are standing on: on a
     * raft 160 blocks is most of the horizon, and on a galleon that can barely see past its own rigging it is
     * the next ship over. Every size band adds `followTargetRangeStep`, so an 80-block reach on the smallest
     * hull becomes 200 at a footprint of 20 and tops out at `followTargetRangeMax`.
     */
    fun targetRange(ship: LoadedServerShip): Double {
        val cfg = EurekaConfig.SERVER
        val reach = cfg.followTargetRange + cfg.followTargetRangeStep * ShipFootprint.bands(ShipFootprint.of(ship))
        // coerceIn rather than coerceAtMost: a max edited below the base would otherwise invert the pair.
        return reach.coerceIn(cfg.followTargetRange, max(cfg.followTargetRange, cfg.followTargetRangeMax))
    }

    /**
     * The ship the player is looking at, or null.
     *
     * Cast on the SERVER, which is where the answer has to come from: the client's own hit result is famously
     * unreliable here (see the note in `ShipHelmScreen`), and a client-supplied ship id would be a client
     * choosing which ship it gets to command.
     *
     * `Entity.pick` goes through `Level.clip`, which VS2 wraps so the ray is transformed into each ship's model
     * space -- so this resolves ships as well as terrain, and the returned `blockPos` is in SHIPYARD
     * coordinates, which is exactly what makes the chunk-claim lookup below find the ship. Do not try to
     * reverse-map it. Terrain in the way blocks the pick, which is correct: you have to be able to see it.
     */
    private fun lookedAtShip(
        level: ServerLevel,
        player: ServerPlayer,
        range: Double,
        own: LoadedServerShip
    ): LoadedServerShip? {
        // (12-13) The same ray as Entity.pick, except that the see-through blocks of the player's OWN vessel (glass
        // of every colour, panes, bars, ice, slime, honey, a portal, and glass from mods) count as empty, so a
        // submarine's crew can pick a ship through her windows, through any number of layers. Another ship's glass
        // and the world's still stop it, so looking at another ship's window still picks that ship. VS2 reuses this
        // one ClipContext for every ship it tests, so the override reaches ship blocks too.
        val eye = player.getEyePosition(1.0f)
        val look = player.getViewVector(1.0f)
        val end = eye.add(look.x * range, look.y * range, look.z * range)
        val hit = level.clip(SightContext(eye, end, player, level, ArmadaGroup.idsOf(level, own)))
        if (hit.type != HitResult.Type.BLOCK) return null
        return level.getLoadedShipManagingPos(hit.blockPos) as? LoadedServerShip
    }

    /** (12-13) Whether [ship] leads a fleet: an armada parent with children aboard the server. */
    fun leadsFleet(ship: LoadedServerShip): Boolean = ArmadaShipControl.get(ship)?.childShipIds?.isNotEmpty() == true

    fun fleetParentLine(target: LoadedServerShip): String =
        "'${ShipCrew.name(target)}' leads a fleet. To sail with her, tick Armada Child at your helm."

    /** (12-13) A pick that sees through [vessel]'s own see-through blocks. */
    private class SightContext(
        from: Vec3,
        to: Vec3,
        entity: Entity,
        private val level: ServerLevel,
        private val vessel: Set<Long>
    ) : ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, entity) {
        override fun getBlockShape(state: BlockState, getter: BlockGetter, pos: BlockPos): VoxelShape {
            if (seeThrough(state) && level.getShipManagingPos(pos)?.id?.let { it in vessel } == true) {
                return Shapes.empty()
            }
            return super.getBlockShape(state, getter, pos)
        }
    }

    private val GLASS_BLOCKS: TagKey<Block> =
        TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "glass_blocks"))
    private val GLASS_PANES: TagKey<Block> =
        TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "glass_panes"))

    /**
     * See-through for a pick: glass of every colour and tinted glass, ice, slime and honey (HalfTransparentBlock),
     * panes and bars (IronBarsBlock), a nether portal, and anything a mod tags as glass (Connected Glass and the
     * like).
     */
    private fun seeThrough(state: BlockState): Boolean {
        val block = state.block
        return block is HalfTransparentBlock || block is IronBarsBlock || block is NetherPortalBlock ||
            state.`is`(GLASS_BLOCKS) || state.`is`(GLASS_PANES)
    }

    /**
     * The lowest station index on [leaderId]'s [side] that no other follower is holding.
     *
     * Slots are derived from the live map every time they are asked for, so a ship breaking off frees its
     * station with no bookkeeping. Deliberately NOT re-packed afterwards: the remaining ships keep the stations
     * they were given rather than all shuffling up one when someone leaves, which is both what a station order
     * means and far less alarming to watch.
     */
    private fun claimSlot(leaderId: Long, side: Int, selfId: Long): Int {
        val taken = HashSet<Int>()
        for ((id, other) in followers) {
            if (id == selfId) continue
            if (other.leaderId == leaderId && other.side == side) taken.add(other.slot)
        }
        var slot = 0
        while (slot in taken) slot++
        return slot
    }

    /**
     * Whether following [leaderId] would close a loop back to [ownId].
     *
     * The walk has to survive meeting SOMEONE ELSE'S mutual pair: two ships legitimately circling each other
     * are a cycle that never reaches [ownId], and the old depth-cap-means-refuse reading would have banned
     * following either of them. A visited set tells "a loop that includes me" from "a loop I merely lead to",
     * and only the first is a reason to refuse.
     */
    private fun leadsBackTo(ownId: Long, leaderId: Long): Boolean {
        val visited = HashSet<Long>()
        var current = leaderId
        var hops = 0
        while (hops++ < MAX_CHAIN) {
            if (current == ownId) return true
            if (!visited.add(current)) return false
            current = followers[current]?.leaderId ?: return false
        }
        // Deeper than any sane formation; whatever it is, it doesn't come back to us.
        return false
    }

    // Refusals only, every one of them -- so this defaults to ALWAYS and its callers say nothing about
    // topics at all. That is the refusal rule doing its work: a captain who has silenced every follow
    // report still gets told why a follow would not bind.
    private fun fail(player: ServerPlayer, message: String) =
        PathMessages.send(player, message, PathMessages.Kind.ERROR)

    /** Estimated top speed (m/s) below which a ship is warned it probably can't keep up with anything. */
    private const val UNDER_POWERED = 1.0

    /** How far to walk a follow chain before calling it a loop. */
    private const val MAX_CHAIN = 16

    // endregion
}
