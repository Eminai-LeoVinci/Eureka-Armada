package org.valkyrienskies.eureka.follow

import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.levelgen.Heightmap
import org.valkyrienskies.eureka.ship.ControlProfile
import org.valkyrienskies.eureka.ship.EurekaShipControl
import java.util.UUID
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Holds one ship on station beside another -- or, when there is no station worth holding, in orbit around it.
 *
 * ## What "on station" means
 * A point off the leader's beam, level with it, [slot] ships astern of abeam. The follower steers at that point
 * and throttles to hold it. There is no joint and no constraint anywhere -- if the follower is shoved, or the
 * leader turns inside it, nothing snaps it back. It simply finds itself off station and closes again, which is
 * why the whole thing degrades gracefully instead of having a failure mode.
 *
 * ## Circling
 * Station-keeping assumes the leader is going somewhere. Against one that isn't -- parked, or drifting slower
 * than [EurekaConfig.Server.followCircleBelow] -- "alongside and matching speed" collapses to "parked next to
 * it", so a follower that has actually arrived swaps to a slow lap of the leader instead ([circling]). The same
 * mode is what a MUTUAL pair runs: two ships ordered after each other each orbit the other's centre, and with
 * the same handedness that is a stable circle about their shared midpoint -- the koi-pond manoeuvre. Mutual
 * pairs skip the speed gate entirely, since each is being kept moving by the other.
 *
 * The orbit's radius is sized from both hulls' horizontal diagonals plus [EurekaConfig.Server.followCircleGap]
 * -- deliberately NOT the alongside gap, whose cap would put a galleon's corner through its partner -- and the
 * guidance is the ordinary pursuit steering aimed at a point a little way round the circle, so the radial error
 * corrects itself through the same wheel everything else uses.
 *
 * ## Manual driving
 * The physics already yields every axis to a live input, so a pilot can grab the wheel mid-follow, joyride, and
 * let go -- and the station simply re-acquires. The one thing that had to be built for that is the adrift clock:
 * left running it would call "lost contact" on a pilot who flew off for the fun of it, so manual input holds
 * [secondsAdrift] at zero, and releasing re-arms [bestError] from wherever the joyride ended so the trip home
 * counts as making ground rather than as being outrun. A leader that genuinely escapes still breaks the follow.
 * (12-13) Holding turn, throttle, sway or halt for followManualBreakHold (4 s) takes her off the follow
 * ([pilotTookOver]); Space/V never do, and a submarine or an airship moves the height she keeps with them.
 *
 * ## Three loops, deliberately separate
 * Heading, throttle and elevation are computed independently and handed over together. They are not independent
 * in the plant -- turning costs speed -- but coupling them in the controller would mean tuning one changed the
 * others, and the whole point of the config knobs is that each does one thing.
 *
 * The separation is sharper than it first was, and had to be. The station error is split in the leader's own
 * frame into how far ahead or behind station this ship is and how far inside or outside it, and **only the
 * sideways half ever reaches the wheel**. Steering at the station point itself -- which is what the first
 * version did -- gives a controller that answers "you are eight blocks too far forward" with a hard turn, and
 * eight blocks too far forward is the normal state of affairs every time a leader slows down.
 *
 * ## Everything the follower measures about itself, it measures in its own frame
 * Its half-beam, its half-length, its heading error. Nothing about the station may depend on the follower's
 * instantaneous attitude, or the act of turning toward the station moves the station -- and a hull measured
 * across the leader's beam is exactly that, since a long ship swung thirty degrees reads twice as wide. The
 * leader's contribution is measured in the leader's frame for the same reason.
 *
 * ## Throttle
 * A recorded route never commanded speed, because the pilot's cruise setting owned it and a route had no
 * opinion worth having. Station-keeping is a speed problem before it is a steering one: the leader's speed is
 * most of the answer, and the rest is a correction for being ahead of or behind where you should be. See
 * [EurekaShipControl.pathTargetSpeed]. What the command may NOT do is jump: it rises through a slew limiter at
 * [EurekaConfig.Server.followAcceleration], seeded from the hull's real speed when the pursuit starts, which is
 * what turns the old instant zoom into a spool-up. Falling is never limited -- braking beside another hull must
 * not wait on a ramp.
 *
 * ## What it will not do
 * Exceed the hull's own capability, because it cannot -- the throttle it drives is clamped to +/-1. A follower
 * told to keep up with something faster than it simply falls behind, and [ShipFollows] eventually calls the
 * pursuit off. That is the whole of "the ship doesn't magically gain the leader's speed"; there is no code for it.
 *
 * ## The horseshoe (12-08 request)
 * A station across the leader's hull -- her other beam, astern on her centreline, or any beam from ahead of her
 * bow -- used to be steered for straight, which ran the follower into her side. [planDetour] takes her round
 * instead: out of the leader's lane if she is ahead of the bow, then easing off and veering a little out along her
 * own side until astern of the leader and of every ship keeping station astern of her, across, and up the far
 * side. A ship queued astern of her on her own side is passed outside: she goes out past it at her own depth,
 * keeping pace, and only then drops back. Beside the leader no leg leans her further off the leader's course than
 * her stern can swing through without closing half a gap on the hull inside her. Each leg steers for a point of
 * its own by the ordinary laws, except the crossing, which aims at its point outright: no course parallel to a
 * leader at rest moves a ship sideways. A ship already astern crosses over at her own depth, once she has dropped
 * straight back past any ship keeping station on the far beam there; one further astern than the horseshoe
 * reaches -- a stern chase -- closes in the old way until she is within it. Like the rest of a pursuit none of it
 * is saved; it is read from where the two ships are every tick, so a leader turning mid-manoeuvre only changes
 * which leg applies.
 *
 * Beside a leader at rest the parallel law can only go ahead or astern, so there more of the way round is flown by
 * the crossing law (12-08 review): the crossing holds the depth it started at and makes no way ahead while she
 * turns, the come-up after it is flown the same way, and a station astern on her centreline is turned into by it
 * too. Backing down her own side, she swings her bow in before she makes way astern, and past a ship queued on
 * her side she leans no further than the water between them allows.
 *
 * ## Trailing a Circling order (12-08 request)
 * A captain's Circling order falls in astern of the leader while she is under way, in the centreline queue Behind
 * uses, and starts its laps only once she has come to a stop; if she gets under way again it falls in astern
 * again. It never starts them from her lane astern of her, nose-on to her stern: close astern there it first goes
 * out to the nearer beam (12-08 review). "Stopped" has hysteresis on both edges -- see [watchLeader] -- so a leader
 * drifting about the threshold, or slowing for a moment in a turn, does not flip it. A pirate's pursuit keeps the
 * old Circling: it comes alongside to fight, and laps a leader that slows.
 */
class ShipFollower(
    val shipId: Long,
    val leaderId: Long,
    val ownerId: UUID?,
    /** Which beam of the leader to sit off: +1 or -1 against the leader frame's own beam vector. */
    var side: Int,
    /** 0 = abeam the leader, 1 = one ship astern of that, and so on. Owned by [ShipFollows]. */
    var slot: Int,
    /** The station picked on the SHIFT+F wheel. Only [FollowMode.CIRCLE] laps the leader or changes beams. */
    var mode: FollowMode = FollowMode.CIRCLE
) {

    /** Live distance from the ship to its station -- or, while [circling], to the circle itself. */
    var stationError = 0.0
        private set

    /** Last computed centre-to-centre lateral station distance. Read by `ShipFollows.updateSide`. */
    var standoff = 0.0
        private set

    /**
     * The closest to station this pursuit has ever got. Ratchets downward only, from wherever it started.
     *
     * This is what lets a target be picked up from further away than the break-off distance. Without it, an
     * order given at the far end of the crosshair's reach would break off on the very next tick, having never
     * been given a chance to close -- the player would get "in pursuit" and "lost contact" in the same breath.
     * With it, a distant pursuit runs while it is still making ground, and once it has closed to inside the
     * configured break range the flat rule takes over again for good.
     *
     * Starts at infinity so the first tick sets it to whatever the truth is, which also means the break-off
     * test below cannot possibly fire before the ship has been steered once. Re-armed to the current error
     * when a pilot releases the controls, for the same reason it starts loose -- see the class doc.
     */
    var bestError = Double.MAX_VALUE
        private set

    /**
     * Seconds spent CONTINUOUSLY beyond the break-off limit, zeroed the moment the ship is back inside it.
     *
     * The pursuit is called off on this rather than on a bare distance because a single tick over the line
     * means nothing. A leader putting the wheel over swings the station point sideways at a speed no hull can
     * match -- the wider the berth, the faster it swings -- so the follower is briefly a long way adrift every
     * time the leader turns, and recovers on its own. Only a leader that is genuinely outrunning it holds it
     * out there. Held at zero outright while the pilot is driving.
     */
    var secondsAdrift = 0.0
        private set

    /** True while orbiting rather than keeping station. Read by [ShipFollows] to skip the side bookkeeping. */
    var circling = false
        private set

    /**
     * Set by [ShipFollows] when a player gave the order (12-08 request). A Circling order of theirs then falls in
     * astern of a leader under way, and starts its laps only once she has come to a stop; a pirate's pursuit
     * leaves it off and comes alongside to fight, as Circling always did.
     */
    var trailUnderWay = false

    /**
     * A captain's Circling order with the leader under way: [ShipFollows] holds it in the centreline queue while
     * this is true (12-08 review).
     */
    val trailing: Boolean get() = trailUnderWay && mode == FollowMode.CIRCLE && !leaderStopped

    /**
     * A captain's Circling order that has reached a leader at rest, but in her lane astern of her, where it must
     * not start its laps: from the trail station they would start nose-on to her stern, with as little as a raft's
     * few blocks of water. [ShipFollows] gives it the nearer beam to go out to instead (12-08 review).
     */
    var wantsBeam = false
        private set

    /**
     * How far astern of the leader's centre this ship's station lies, and her own half-length and half-beam, all
     * in blocks, armada included, as of her last tick (12-08 request). Read by the rest of the formation, so a
     * horseshoe can drop back outside the ships queued on its side and cross astern of all of them.
     */
    var stationAstern = 0.0
        private set
    var halfLength = 0.0
        private set
    var halfBeam = 0.0
        private set

    /** Move to another station on the same leader -- the wheel picked again. A fixed station never laps. */
    fun restation(newMode: FollowMode, newSide: Int, newSlot: Int) {
        mode = newMode
        side = newSide
        slot = newSlot
        if (newMode != FollowMode.CIRCLE) circling = false
    }

    /** Which way round the orbit runs, +1 or -1. Chosen at entry; forced +1 for a mutual pair (see [tick]). */
    private var orbit = 1

    /** +1 the tick an orbit begins, -1 the tick one ends, 0 otherwise. One-shot, for the orchestrator. */
    private var circleTransition = 0

    /** Commanded-speed slew state, m/s. NaN until the first tick seeds it from the hull's real speed. */
    private var commandedSpeed = Double.NaN

    /** Whether a manual input was held last tick, for re-arming [bestError] on release. */
    private var wasManual = false

    /** (12-13) A pilot held turn, throttle, sway or halt for followManualBreakHold: [ShipFollows] lets her go. */
    var pilotTookOver = false
        private set

    /** (12-13) How this follower picks her height (see [heightRuleFor]), and the gap or height it keeps. */
    private var heightRule = HeightRule.LEADER
    private var heightHold = Double.NaN

    /** (12-13) The smallest distance she has been outside the height band, and whether she has ever been inside it. */
    private var bandBest = Double.MAX_VALUE
    private var everInBand = false

    /** (12-13) Seconds outside the height band about the leader (followBreakDepth / followBreakHeight). */
    private var secondsOutOfBand = 0.0

    /** (12-13) Whether she was above the leader the last time the band was checked, for the break-off message. */
    var lostAbove = false
        private set

    /** (12-13) Outside the height band for followBreakGrace: [ShipFollows] breaks off. */
    val heightLost: Boolean
        get() = secondsOutOfBand > 0.0 && secondsOutOfBand >= EurekaConfig.SERVER.followBreakGrace

    private val station = Vector3d()
    private val heading = Vector3d()
    private val ownBeam = Vector3d()
    private val centre = Vector3d()

    /** The leg of a horseshoe being flown, or NONE for a clear run to the station: see [planDetour] (12-08 request). */
    private var detour = Detour.NONE

    /** Which of the leader's beams she is on, +1 or -1, held while she is on neither (12-08 request). */
    private var onSide = 1

    /** [planDetour]'s two memories: clear astern of the leader, and clear of her lane (12-08 request). */
    private var clearAstern = false
    private var clearOfLane = false

    /**
     * In the leader's lane astern of her stern, as [planDetour] last saw it: where a Circling order may not start
     * its laps. True until first measured (12-08 review).
     */
    private var laneAstern = true

    /** The depth, in the leader's frame, a crossing holds from the tick it starts: see [planDetour] (12-08 review). */
    private var crossAlong = 0.0

    /** The last leg's point, in the leader's frame, so [planDetour] can tell when it jumps (12-08 request). */
    private var legAlongWas = 0.0
    private var legLateralWas = 0.0

    /** Water between her inner side and the leader's hull, as [planDetour] last measured it (12-08 request). */
    private var insideWater = 0.0

    /** Whether [insideWater] is to a ship of the queue she is dropping back past, not the leader (12-08 review). */
    private var queueInside = false

    /** Whether the leader has come to a stop, as a Circling order reads it: see [watchLeader] (12-08 request). */
    private var leaderStopped = false
    private var leaderWatched = false
    private var paceSeconds = 0.0

    /** The point a horseshoe's leg steers for, the crossing's ground velocity, and a spare direction. */
    private val waypoint = Vector3d()
    private val want = Vector3d()
    private val flip = Vector3d()

    /** The orbit transition this tick, if any: +1 began, -1 ended, 0 neither. Clears itself when read. */
    fun consumeCircleTransition(): Int {
        val t = circleTransition
        circleTransition = 0
        return t
    }

    /**
     * One guidance step. Returns false if the ship can no longer be steered, which the caller treats as a
     * reason to break off.
     *
     * [leaderFrame] is passed in rather than derived here because the caller has already built it to decide
     * whether the side should flip, and it is the same frame either way. [mutual] is true when the leader is
     * itself following this ship -- the caller owns the followers map, so it answers that question. [formation]
     * is that map's every pursuit, for a horseshoe to keep clear of the others on the same leader (12-08 request).
     */
    fun tick(
        level: ServerLevel,
        ship: LoadedServerShip,
        control: EurekaShipControl,
        leader: LoadedServerShip,
        leaderFrame: FollowGeometry.Frame,
        mutual: Boolean,
        formation: Collection<ShipFollower>
    ): Boolean {
        val cfg = EurekaConfig.SERVER

        FollowGeometry.centreOf(ship, centre) ?: return false
        val ownHeading = control.pathForward(heading) ?: return false
        FollowGeometry.beamOf(ownHeading, ownBeam)

        // How fast the leader is actually moving over the ground, direction-blind: a leader drifting sideways
        // is exactly as parked, for circling purposes, as one holding still.
        val leaderPace = sqrt(
            leader.velocity.x() * leader.velocity.x() + leader.velocity.z() * leader.velocity.z()
        )

        // The orbit's size, and where this ship sits about the leader, both needed to decide the mode.
        val radius = FollowGeometry.orbitRadius(leader, ship, ownBeam, cfg)
        val offX = centre.x - leaderFrame.centre.x
        val offZ = centre.z - leaderFrame.centre.z
        val range = sqrt(offX * offX + offZ * offZ)

        // Mode. A mutual pair always orbits. Otherwise enter on "leader slow AND we have actually arrived" --
        // the plain approach law handles the whole trip in -- and leave on the leader making way again, with
        // hysteresis so a nudged hull doesn't flap between modes at the threshold.
        // A captain's Circling order trails the leader while she is under way and laps her only once she has come
        // to a stop, from its trail station or nearer, with [watchLeader]'s hysteresis on both edges (12-08 request).
        // Never from her lane astern of her, though: the lap asks for full speed at once, and from the trail station
        // it would start nose-on to her stern. From there it first goes out to the nearer beam -- see [wantsBeam] --
        // and starts its laps once out of the lane (12-08 review).
        watchLeader(leaderPace, cfg)
        val wasCircling = circling
        val inReach = range < max(radius, stationAstern) + CIRCLE_ENTRY_MARGIN
        circling = when {
            mutual -> true
            mode != FollowMode.CIRCLE -> false
            trailUnderWay -> leaderStopped && (wasCircling || inReach && !laneAstern)
            wasCircling -> leaderPace <= cfg.followCircleBelow + CIRCLE_EXIT_HYSTERESIS
            else -> leaderPace < cfg.followCircleBelow && range < radius + CIRCLE_ENTRY_MARGIN
        }
        wantsBeam = trailUnderWay && mode == FollowMode.CIRCLE && leaderStopped && !circling && inReach && laneAstern
        if (circling != wasCircling) {
            circleTransition = if (circling) 1 else -1
            // A fresh run at the adrift ratchet, as for each leg of a horseshoe: the ring and the station are
            // different targets, and the way from one to the other is not ground lost. No leg carries over either
            // (12-08 request).
            bestError = Double.MAX_VALUE
            detour = Detour.NONE
            if (circling) {
                // Whichever way round the bow already leans, so entry is a merge rather than a U-turn. A
                // mutual pair must AGREE instead: opposite hands cancel into the pair sliding sideways across
                // the map together, same hands is the stable orbit -- so both take +1 by decree.
                orbit = if (mutual) 1 else {
                    val cross = ownHeading.x * offZ - ownHeading.z * offX
                    if (cross >= 0.0) 1 else -1
                }
            }
        }

        // Level KEELS rather than level centres, unless the config says otherwise -- what stops a deep hull
        // stationing itself half-submerged beside a launch, and what makes a formation in the air read as
        // ships on one deck instead of ships at one middle. The same height serves the orbit: a lap flown at
        // the leader's own level is the whole spectacle.
        val keelLift = if (cfg.followMatchKeel) FollowGeometry.keelLiftFor(leader, ship) else 0.0

        // (12-13) Her height. A boat keeps the leader's level, keel-matched, as she always has. A submarine or an
        // airship following her own kind keeps a gap to the leader's level, none at first, so she starts at the
        // leader's depth or altitude and then climbs and dives with her. One following another kind holds her own
        // height. Space/V move either freely while held (live input already overrides this command), and the new
        // gap or height is kept on release.
        val rule = heightRuleFor(control, leader.getAttachment(EurekaShipControl::class.java))
        if (rule != heightRule) {
            heightRule = rule
            heightHold = Double.NaN
        }
        val leaderLevel = leaderFrame.centre.y + keelLift
        val pilotClimbing = control.climbHeld
        when (rule) {
            HeightRule.KIN -> {
                if (heightHold.isNaN()) heightHold = 0.0
                if (pilotClimbing) {
                    heightHold = centre.y - leaderLevel
                    // A mutual pair each aim at the other: their gaps must stay opposite, or one ship's gap chases
                    // the other's and both drift up or down for ever. The partner takes the same gap the other way.
                    if (mutual) formation.firstOrNull { it.shipId == leaderId }?.takePartnerGap(-heightHold)
                }
            }
            HeightRule.OWN -> if (heightHold.isNaN() || pilotClimbing) heightHold = centre.y
            HeightRule.LEADER -> Unit
        }
        val rawTargetY = when (rule) {
            HeightRule.LEADER -> leaderLevel
            HeightRule.KIN -> leaderLevel + heightHold
            HeightRule.OWN -> heightHold
        }
        // A kept gap or height is held inside the band about the leader, so one set outside it (or a follow bound
        // from outside it) brings her back in instead of ending the follow. The leader's own level is never moved.
        val targetY = if (rule == HeightRule.LEADER) rawTargetY else rawTargetY.coerceIn(
            leaderFrame.centre.y - cfg.followBreakDepth + BAND_MARGIN,
            leaderFrame.centre.y + cfg.followBreakHeight - BAND_MARGIN
        )

        val turnOmega: Double
        val desiredSpeed: Double

        if (circling) {
            // The circle IS the station, so the error the break-off machinery watches is distance from the
            // ring, not from any point on it -- a ship anywhere on its lap is exactly where it should be.
            stationError = abs(range - radius)

            // Aim at a point a little way round the ring. On the ring the aim leads the lap; inside or
            // outside it, the same point pulls the ship back toward the ring, so one target does both jobs.
            // The lead arc is floored by the ordinary lookahead so a tiny orbit still steers smoothly, and
            // capped well under a quarter-turn so a big one never aims at the far side.
            val leadArc = (max(cfg.followLookahead, radius * LEAD_FRACTION) / max(radius, 1.0))
                .coerceIn(MIN_LEAD_RAD, MAX_LEAD_RAD)
            // Advancing along the +1 tangent (up x radial) DECREASES the atan2 angle, hence the minus.
            val aimAngle = atan2(offZ, offX) - orbit * leadArc
            val aimX = leaderFrame.centre.x + cos(aimAngle) * radius - centre.x
            val aimZ = leaderFrame.centre.z + sin(aimAngle) * radius - centre.z
            val error = signedYaw(ownHeading.x, ownHeading.z, aimX, aimZ)
            turnOmega = cfg.followTurnGain * error - cfg.followTurnDamping * ship.angularVelocity.y()

            desiredSpeed = cfg.followCircleSpeed
        } else {
            // Both hull measurements are taken about the FOLLOWER'S OWN axes, so the station stops moving
            // whenever this ship turns. See FollowGeometry.standoff for why that mattered enough to pass them in.
            // Both ships are measured as whole vessels, armada and all, so a station or a horseshoe clears the
            // ships welded to either of them as well as the hulls themselves (12-08 request).
            val gap = FollowGeometry.gapBetween(leader, ship)
            halfBeam = halfSpan(level, ship, centre, ownBeam)
            halfLength = halfSpan(level, ship, centre, ownHeading)
            val portReach = FollowGeometry.reachAlong(level, leader, leaderFrame.centre, leaderFrame.beam)
            val starboardReach =
                FollowGeometry.reachAlong(level, leader, leaderFrame.centre, flip.set(leaderFrame.beam).negate())
            val aftReach =
                FollowGeometry.reachAlong(level, leader, leaderFrame.centre, flip.set(leaderFrame.forward).negate())
            standoff = FollowGeometry.standoff(if (side < 0) starboardReach else portReach, halfBeam, gap)
            // Queue spacing uses THIS hull's length, so a long ship taking slot 2 doesn't overlap the one in
            // slot 1, and the same size-scaled gap the beam gets.
            val ownLength = halfLength * 2.0
            // Behind is a station on the leader's centreline, with any queue of followers stacking aft from it. It
            // keeps clear of her stern by the trail gap rather than the beam's: sized off both footprints the same
            // way, but with room for a big ship's length (12-08 request). A captain's Circling order holds the same
            // station while the leader is under way, and once she stops until [ShipFollows] gives it a beam to go out
            // to (12-08 review).
            val trailGap = FollowGeometry.trailGapBetween(leader, ship)
            val behind = mode == FollowMode.BEHIND || mode == FollowMode.CIRCLE && trailUnderWay && side == 0
            val astern = if (behind) {
                aftReach + ownLength / 2.0 + trailGap + slot * (ownLength + trailGap)
            } else {
                slot * (ownLength + gap)
            }
            stationAstern = astern

            FollowGeometry.stationPoint(leaderFrame, if (behind) 0 else side, standoff, astern, keelLift, station)

            // The horseshoe (12-08 request): a station across the leader's hull is steered for a leg at a time, each
            // by the same laws as the station, at the leg's own point. See [planDetour].
            val leg = planDetour(leaderFrame, station, portReach, starboardReach, aftReach, gap, trailGap, formation)
            // Each leg is a fresh run at the adrift ratchet: the point steered for jumps as the leg changes, and a
            // ship exactly where her way round puts her must not read as losing ground. A jump of the point within a
            // leg re-arms it in [planDetour].
            if (leg != detour) bestError = Double.MAX_VALUE
            detour = leg
            val goal = if (leg == Detour.NONE) station else waypoint
            // (12-13) A submarine or an airship is stationed at the height she keeps, not the leader's.
            if (heightRule != HeightRule.LEADER) goal.y = targetY

            stationError = goal.distance(centre)

            // region heading
            // The station error, split into "ahead of / behind station" and "inside / outside it". Read in the
            // LEADER's frame, so the two stay told apart while the leader manoeuvres. Only when the leader's
            // forward is an untrusted keel line -- a guess whose sign is as likely backwards as not -- is our
            // own frame used instead, which is the same decomposition against the only heading we can trust.
            val dx = goal.x - centre.x
            val dz = goal.z - centre.z

            val refFx: Double
            val refFz: Double
            val refBx: Double
            val refBz: Double
            if (leaderFrame.alignTrusted) {
                refFx = leaderFrame.forward.x; refFz = leaderFrame.forward.z
                refBx = leaderFrame.beam.x; refBz = leaderFrame.beam.z
            } else {
                refFx = ownHeading.x; refFz = ownHeading.z
                refBx = ownBeam.x; refBz = ownBeam.z
            }

            val along = dx * refFx + dz * refFz
            val lateral = dx * refBx + dz * refBz

            // Aim at a point one lookahead ahead along the reference heading, shifted sideways by however far
            // off the station is. `along` never enters the steering: it is floored at the lookahead, so a
            // station ten blocks astern and a station a hundred blocks ahead both steer dead level with the
            // leader, and closing the distance is left to the throttle, which is the only thing that can do
            // it. What steers is `lateral` alone -- the aim leans over by atan(lateral / lookahead), which
            // saturates near a right angle however far out we are and unwinds to zero on station.
            val aimAhead = max(along, max(cfg.followLookahead, MIN_LOOKAHEAD))

            // The throttle's working, ahead of the wheel, which needs to know whether she is about to go astern
            // (12-08 review). The leader's speed along its own heading is the baseline -- match that and the gap
            // stops growing. The correction is how far ahead of or behind station we are, measured along OUR heading
            // because that is the axis the throttle actually pushes on. A ship crabbing in hard toward a
            // station off to one side is pointing most of the way at it, and this reads that as ground to make
            // up; the leader-frame reading would see barely any and leave it dawdling across.
            val alongError = dx * ownHeading.x + dz * ownHeading.z
            val leaderSpeed = leader.velocity.x() * leaderFrame.forward.x +
                leader.velocity.z() * leaderFrame.forward.z
            // Capping the CLOSING rate rather than the absolute speed is what lets this work at any leader
            // speed. An absolute cap would quietly forbid ever catching a leader travelling faster than the
            // cap, however much engine the follower had.
            // On a leg of the horseshoe she drops back at [MIN_DROP_BACK] at the least, so a reverse speed tuned to
            // nothing cannot hold her beside the leader for good, with the adrift clock stopped (12-08 request).
            val dropBack =
                if (leg == Detour.NONE) cfg.followReverseSpeed else max(cfg.followReverseSpeed, MIN_DROP_BACK)
            val closing = (cfg.followClosingGain * alongError)
                .coerceIn(-dropBack, cfg.followClosingSpeed)

            // Backing down a leg of the horseshoe beside a leader at rest, a lean toward the point would carry the
            // hull away from it, stern first, so there the lean is the other way (12-08 request). From the tick the
            // throttle asks for astern, not only once she is making way astern: until then her bow still leaned
            // out, going astern under it carried her in, and she swapped legs at the line for good (12-08 review).
            val backing = leg != Detour.NONE &&
                (ship.velocity.x() * ownHeading.x + ship.velocity.z() * ownHeading.z < -BACKING_SPEED ||
                    // Beside the leader any astern wish reverses it: a slow drop-back under a bow still leaning out
                    // drifted a big ship into her at a leader speed just under followReverseSpeed (12-08 review).
                    leaderSpeed + closing < (if (leg.beside) 0.0 else -BACKING_SPEED))
            // Beside the leader -- on her way out of the lane, or round -- the lean is held to an angle her stern can
            // swing through and still leave half a gap of the water between her and the hull inside her: at her
            // station that is half a gap (no limit for a raft, about 7 degrees for a galleon), and it opens as she
            // gets out, so a big ship eases away at first and then turns out freely. However far out the point lies
            // (a queue on her side, a short lookahead, a wide veer), she never slews her quarter in (12-08 request).
            // Dropping back past a ship queued on her side, that ship's hull is the one inside her, and she may have as
            // little as a quarter of a gap of water to it: there no lean is allowed that leaves less than half a gap,
            // with no half-gap floor to get out by -- she is already out (12-08 review).
            val leanCap = if (leg.beside) {
                val half = 0.5 * max(gap, MIN_MARGIN)
                val room = max(if (queueInside) 0.0 else half, insideWater - half)
                aimAhead * tan(asin(min(1.0, room / max(halfLength, 1.0))))
            } else {
                Double.MAX_VALUE
            }
            val lean = (if (backing) -lateral else lateral).coerceIn(-leanCap, leanCap)
            // The crossing astern aims along the ground velocity that takes her there instead (see [crossing]): a
            // sideways shift no course parallel to the leader can make with her at rest, and astern of her there is
            // room to turn (12-08 request). Dropping straight back past the far beam's queue first (PAST) keeps to
            // the parallel law: no turn, and no sideways shift until she is past it. The come-up from a crossing (UP)
            // flies the crossing law too, at the station itself (12-08 review).
            val across = leg == Detour.ACROSS || leg == Detour.UP
            if (across) crossing(leader, dx, dz, cfg)
            val aimX = if (across) want.x else refFx * aimAhead + refBx * lean
            val aimZ = if (across) want.z else refFz * aimAhead + refBz * lean
            val error = signedYaw(ownHeading.x, ownHeading.z, aimX, aimZ)

            // Rate feedback: take the yaw the hull has already got back out of the demand. Heading error alone
            // is a spring with no damper -- the ship is swinging hardest at the instant the error hits zero, so
            // it sails through and comes back, which is the wallowing the leader's every course change set off.
            turnOmega = cfg.followTurnGain * error - cfg.followTurnDamping * ship.angularVelocity.y()
            // endregion

            // region throttle
            // The leader's speed plus the closing correction, worked out above the wheel (12-08 review).
            // Crossing, the speed is that velocity's share along her own heading: next to none until she has turned.
            var speed = if (across) want.length() * cos(error) else leaderSpeed + closing
            // And while she turns, no more way across her leg than it asks for, but a creep (12-08 review). Crossing,
            // none ahead along the leader's course: a ship half turned went forward as she turned, into the leader's
            // stern or a queued ship's beside a leader at rest. Coming up, none sideways: beside a leader at rest
            // that carried her past her station's line, where the plain law cannot bring a ship back and she stopped
            // wide of it. Under way her lean takes that out, so the allowance there grows with the leader's speed.
            if (leg == Detour.ACROSS) speed = heldTo(speed, ownHeading, refFx, refFz, 0.0)
            if (leg == Detour.UP) speed = heldTo(speed, ownHeading, refBx, refBz, abs(leaderSpeed))
            // Astern beside the leader while she still has to get out, only as fast as that does not carry her in
            // under a bow still leaning out: she swings it in first, and then backs (12-08 review).
            val outward = onSide * (dx * leaderFrame.beam.x + dz * leaderFrame.beam.z) > 0.0
            if (leg.beside && speed < 0.0 && outward) {
                val out = onSide * (ownHeading.x * leaderFrame.beam.x + ownHeading.z * leaderFrame.beam.z)
                if (out > 0.0) speed = max(speed, -CREEP_SPEED / out)
            }
            desiredSpeed = speed.coerceAtLeast(-dropBack)
            // endregion
        }

        // The adrift clock, with the pilot written out of it: manual input holds the clock at zero, and the
        // moment it is released the ratchet re-arms from HERE -- so the way home after a joyride counts as
        // making ground under the followBreakSlack rule, exactly like the opening leg of a long-range order.
        // (N03)(halt) The arrows' sway and a held halt count too: halting at the helm is never "losing contact".
        // (12-13) Holding turn, throttle, sway or halt for followManualBreakHold takes her off the follow. Space/V
        // never do: a submarine or an airship climbs and dives freely while she follows.
        val steering =
            max(max(abs(control.turnHold), abs(control.fwdHold)), max(abs(control.swayHeld), control.haltHold))
        if (cfg.followManualBreakHold > 0.0 && steering >= cfg.followManualBreakHold) pilotTookOver = true
        val manual = abs(control.turnHold) > 0.0 || abs(control.fwdHold) > 0.0 || abs(control.vertHold) > 0.0 ||
            abs(control.swayHold) > 0.0 || control.haltHold > 0.0
        if (manual) {
            wasManual = true
            secondsAdrift = 0.0
        } else {
            if (wasManual) {
                wasManual = false
                bestError = stationError
            }
            if (stationError < bestError) bestError = stationError
            // Flat limit once the ship has ever been within reach of its station; the ratchet plus slack only
            // while it never has, which is where a long-range order starts.
            val adriftLimit = max(cfg.followBreakRange, bestError + cfg.followBreakSlack)
            secondsAdrift = if (stationError > adriftLimit) secondsAdrift + TICK_SECONDS else 0.0
        }

        // region elevation
        // Exactly zero inside the deadband, which is load-bearing rather than tidy on a submarine: the depth
        // hold latches only while the commanded vertical is zero, so a permanently jittering near-zero command
        // would knock it out of hold every tick and the sub would slowly sink. The orbit holds the same height
        // the station would -- the leader's level, keel-matched.
        // A follower will wet its keel to keep station, but it will not go under.
        //
        // The station's height is the leader's, keel-matched, which is right up until the leader is sinking
        // -- and then "match her keel" reads as "follow her to the seabed". A pirate would ride a
        // foundering prize all the way down, still circling, still firing, both hulls under water.
        //
        // The line is drawn at the follower's own hull rather than at the leader's behaviour, which is what
        // keeps a sinking ship a legitimate target instead of a way to shake a pursuit: a leader may swamp
        // herself to the gunwales and still be chased and shot at, which is exactly the desperate escape
        // that ought to be available to her. What she cannot do is take the pursuer down with her.
        //
        // [MAX_KEEL_SUBMERSION] blocks of keel may go under. Below that the descent command is dropped --
        // not reversed, and nothing else is touched: the ship is not shoved back up, it simply stops being
        // driven down, and buoyancy does the rest at its own pace. Climbing is never clamped, so a follower
        // still rises with a leader that rises.
        //
        // The surface is sampled under the hull rather than assumed to be at sea level, so the same rule
        // covers a lake on a mountain and a flooded quarry. Gated on keelInWater, which is a real block
        // sample at the keel -- VS2's own liquidOverlap measures against the dimension's flat sea-level
        // plane and reads zero for every body of water that is not at it.
        var climbError = targetY - centre.y
        if (heightRule == HeightRule.LEADER && climbError < 0.0 && control.keelInWater &&
            control.activeProfile != ControlProfile.SUBMARINE
        ) {
            val surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING, centre.x.toInt(), centre.z.toInt()).toDouble()
            // Centre height at which the keel sits exactly MAX_KEEL_SUBMERSION under the surface. Measured
            // about world UP so a heeled hull is judged on how it is actually lying, the same way
            // FollowGeometry sizes everything else.
            val floor = surface - MAX_KEEL_SUBMERSION + FollowGeometry.halfHeightOf(ship)
            if (centre.y <= floor) climbError = 0.0
        }
        val verticalMps = if (abs(climbError) < cfg.followVerticalDeadband) 0.0
        else cfg.followVerticalGain * climbError

        // (12-13) Too far above or below the leader breaks off after the same grace as falling astern, held input
        // or not: up to followBreakHeight above her and followBreakDepth below.
        // Like the horizontal ratchet: a follow that has never been inside the band only counts while it is losing
        // ground past the closest it has come (plus followBreakSlack), so one bound from outside it may close in.
        // Once she has been inside, any time outside counts.
        val above = centre.y - leaderFrame.centre.y
        lostAbove = above > 0.0
        val excess = max(above - cfg.followBreakHeight, -above - cfg.followBreakDepth)
        if (excess <= 0.0) everInBand = true
        if (excess < bandBest) bandBest = excess
        val counting = excess > 0.0 && (everInBand || excess > bandBest + cfg.followBreakSlack)
        secondsOutOfBand = if (counting) secondsOutOfBand + TICK_SECONDS else 0.0
        // endregion

        // The slew limiter -- see the class doc. Seeded from the hull's REAL forward speed so a pursuit begun
        // under way starts from the speed it has, not from zero. A non-positive acceleration means the limiter
        // is switched off, which is also what keeps a config of 0 from silently forbidding motion entirely.
        val actualForward = ship.velocity.x() * ownHeading.x + ship.velocity.z() * ownHeading.z
        if (commandedSpeed.isNaN()) commandedSpeed = actualForward
        commandedSpeed = when {
            cfg.followAcceleration <= 0.0 -> desiredSpeed
            desiredSpeed > commandedSpeed ->
                min(commandedSpeed + cfg.followAcceleration * TICK_SECONDS, desiredSpeed)
            else -> desiredSpeed
        }

        control.pathCommand(
            turnOmega = turnOmega,
            verticalMps = verticalMps,
            // No corner ceiling: unlike a route, there is no known curve ahead to be too fast for. The closing
            // cap above is what keeps the approach from being a charge.
            speedCap = null,
            targetSpeed = commandedSpeed
        )
        return true
    }

    /**
     * The horseshoe (12-08 request): which leg of the way round the leader she is on, with the point that leg
     * steers for written into [waypoint]. [Detour.NONE] when the straight run to [station] is clear.
     *
     * Read in the leader's frame -- how far ahead of her centre this ship is, and how far out on which beam -- and
     * decided afresh every tick, so a leader turning mid-manoeuvre simply changes which leg applies, and a leader
     * at rest is gone round the same way, dropping back being backing down. Two remembered bits give it
     * hysteresis: clear astern of the leader, and clear of her lane, the strip her hull sweeps fore and aft. Each
     * is gained with half a gap of water to spare and kept until only a quarter is left. The legs:
     *
     *  - OUT: in her lane and not astern of her -- ahead of her bow, or crowding her side. Out to the side she is
     *    on, keeping pace.
     *  - WIDE: the first part of AROUND, with a ship queued astern of her on this side and she not yet half a gap
     *    outside it. Out past it at her own depth, keeping pace: backing down inside its outer edge would put her
     *    into it.
     *  - AROUND: out on one beam, the station across her (the other beam, or astern on her centreline). Ease off,
     *    veer out a little (followSwapVeer) and drop back along this side, outside any ship queued astern on it,
     *    until astern of the leader and of every ship keeping station astern of her -- or, for a station on her
     *    centreline, level with it, to turn in there.
     *  - PAST: the first part of a crossing, for a ship astern of her with a ship keeping station on the far beam
     *    across her own depth. Straight back along her own line until her swing and a gap of water are astern of
     *    that ship's stern, then ACROSS. Taken only while nothing keeps station on her own line in the way;
     *    otherwise she crosses where she is, as before.
     *  - ACROSS: astern of her, the station up a beam she is not yet out on. Hold astern and cross over -- at once,
     *    for a ship that was astern to begin with. Only within the horseshoe's own depth, out to a trail gap past
     *    its crossing line: a ship further astern -- a stern chase -- closes in the plain way until she is there.
     *    She holds the depth she started across at, and makes no way ahead while she turns (12-08 review). The same
     *    leg turns her into a station on the leader's centreline from a beam, at the station's depth.
     *  - UP: out on the station's beam after a crossing, still astern of the leader. Up it by the same law, at the
     *    station itself, making no way sideways while she turns (12-08 review).
     *  - NONE: the station is on her side, or astern with her: straight there, as always.
     *
     * Each margin is the beam or trail gap, floored at [MIN_MARGIN] so gaps tuned to nothing, or below it, still
     * leave the hysteresis some water to work in (12-08 request).
     */
    private fun planDetour(
        frame: FollowGeometry.Frame,
        station: Vector3d,
        portReach: Double,
        starboardReach: Double,
        aftReach: Double,
        gap: Double,
        trailGap: Double,
        formation: Collection<ShipFollower>
    ): Detour {
        val fx = frame.forward.x
        val fz = frame.forward.z
        val bx = frame.beam.x
        val bz = frame.beam.z
        val along = (centre.x - frame.centre.x) * fx + (centre.z - frame.centre.z) * fz
        val lateral = (centre.x - frame.centre.x) * bx + (centre.z - frame.centre.z) * bz
        val stationAlong = (station.x - frame.centre.x) * fx + (station.z - frame.centre.z) * fz
        val stationLateral = (station.x - frame.centre.x) * bx + (station.z - frame.centre.z) * bz
        // Held through the centreline, so a ship ahead of the bow leaves by the side she was already on.
        if (abs(lateral) > SIDE_DEADBAND) onSide = if (lateral > 0.0) 1 else -1
        val stationSide = if (stationLateral > SIDE_DEADBAND) 1 else if (stationLateral < -SIDE_DEADBAND) -1 else 0

        // The water every line below keeps, beside her and astern of her: the beam and trail gaps, floored so that
        // gaps tuned to nothing, or below it, still leave the hysteresis room to work in (12-08 request).
        val laneMargin = max(gap, MIN_MARGIN)
        val sternMargin = max(trailGap, MIN_MARGIN)
        // Her swing -- the radius her corners sweep as she turns -- rather than her half-length, so a ship clear
        // astern can turn any way without a corner reaching the leader's stern.
        val swing = sqrt(halfLength * halfLength + halfBeam * halfBeam)
        val sternLine = aftReach + swing
        val standoffHere = (if (onSide > 0) portReach else starboardReach) + halfBeam + gap
        insideWater = onSide * lateral - ((if (onSide > 0) portReach else starboardReach) + halfBeam)
        clearAstern = along < -(sternLine + sternMargin * (if (clearAstern) 0.25 else 0.5))
        clearOfLane = onSide * lateral > standoffHere - laneMargin * (if (clearOfLane) 0.75 else 0.5)
        laneAstern = !clearOfLane && along < -aftReach

        // The rest of this leader's formation, as of each ship's last tick: how far astern the deepest of them
        // reaches, how far out the queue on this beam reaches anywhere astern of her bow, and the deepest stern of
        // the ships on the beam she is bound for that lie across her own depth, her swing and half a gap either
        // way -- 0 if none do (12-08 request). Ships circling hold no station to keep clear of.
        val depth = -along
        var deepest = aftReach
        var queueEdge = 0.0
        var farQueueStern = 0.0
        var insideEdge = 0.0
        for (other in formation) {
            if (other.shipId == shipId || other.leaderId != leaderId || other.circling) continue
            val otherStern = other.stationAstern + other.halfLength
            deepest = max(deepest, otherStern)
            if (other.side == onSide && otherStern > depth - halfLength) {
                queueEdge = max(queueEdge, other.standoff + other.halfBeam)
            }
            // Inside her for the lean, dropping back past it, until she is her swing and half a gap astern of its
            // stern: her bow swings no further than that as she turns in (12-08 review).
            if (other.side == onSide && otherStern > depth - swing - laneMargin * 0.5) {
                insideEdge = max(insideEdge, other.standoff + other.halfBeam)
            }
            if (stationSide != 0 && other.side == stationSide && otherStern > depth - swing - laneMargin * 0.5 &&
                other.stationAstern - other.halfLength < depth + swing + laneMargin * 0.5
            ) {
                farQueueStern = max(farQueueStern, otherStern)
            }
        }
        // Where she turns in or across. A beam station is crossed to astern of every ship keeping station astern of
        // the leader; one on her centreline is turned into at its own depth, between the ships queued ahead of it
        // and those behind, and never short of where she counts as clear of the leader.
        val crossAt =
            if (stationSide == 0) max(sternLine + sternMargin, -stationAlong) else deepest + swing + sternMargin
        // Out past her own beam's queue by a gap of water, or out on her station's line if that is further; the veer
        // on top. Until she is half that gap outside the queue she holds her depth: see WIDE below.
        val queueOut = queueEdge + halfBeam + laneMargin
        val laneOut = max(standoffHere, queueOut) + max(EurekaConfig.SERVER.followSwapVeer, 0.0)
        // A station further astern than she counts as clear of the leader is reached straight, both being astern.
        val stationBeside = stationAlong > -(sternLine + sternMargin * 0.5)
        // Past the far beam's queue (12-08 request): her swing and a gap of water astern of the deepest stern across
        // her depth, or the crossing depth if that is nearer, which clears every station. Dropped back to only along
        // her own line while nothing keeping station on it lies between here and there.
        val pastFarQueue = min(farQueueStern + swing + laneMargin, crossAt)
        val lineClear = farQueueStern <= 0.0 || formation.none { other ->
            other.shipId != shipId && other.leaderId == leaderId && !other.circling && other.stationAstern > depth &&
                other.stationAstern - other.halfLength < pastFarQueue + halfLength + laneMargin &&
                abs(other.side * other.standoff - lateral) < halfBeam + other.halfBeam + laneMargin * 0.5
        }
        // The crossing is the horseshoe's own leg, taken only within its depth: gained a trail gap past the crossing
        // line and kept to half as much again, so a stern chase on that line does not flicker between the two laws.
        val acrossDepth = crossAt + sternMargin * (if (detour == Detour.ACROSS || detour == Detour.PAST) 1.5 else 1.0)

        val leg = when {
            // Once dropping back, on until she is at that depth, astern of the formation as well as of the leader.
            (detour == Detour.AROUND || detour == Detour.WIDE) && clearOfLane && stationSide != onSide &&
                along > -(crossAt - sternMargin * 0.5) -> Detour.AROUND
            // Astern of her, or in her lane close under her stern: across, if the station is up a beam -- past the
            // far beam's queue first -- and she is within the horseshoe's depth. A ship further astern, a stern
            // chase among them, keeps the plain approach until she is (12-08 request).
            clearAstern || (!clearOfLane && along < -aftReach) -> when {
                // A station on her centreline is turned into from a beam by the crossing law, at its own depth: the
                // plain law beside a leader at rest stopped short of it, with the station square to her heading. The
                // plain law again within a quarter of a gap of the centreline, or from her lane (12-08 review).
                stationSide == 0 ->
                    if ((clearOfLane || detour == Detour.ACROSS && abs(lateral - stationLateral) > laneMargin * 0.25) &&
                        depth <= acrossDepth
                    ) Detour.ACROSS else Detour.NONE
                !stationBeside -> Detour.NONE
                // Out on the station's beam: a crossing comes up it by the same law, until she is up to the leader's
                // stern (12-08 review).
                clearOfLane && onSide == stationSide ->
                    if (detour == Detour.ACROSS || detour == Detour.UP) Detour.UP else Detour.NONE
                depth > acrossDepth -> Detour.NONE
                // Once across, back to PAST only from a whole gap inside the line PAST lets go at, not half: at one
                // line she went back and forth between the two for good beside a leader at rest (12-08 review).
                farQueueStern > 0.0 && lineClear &&
                    depth < pastFarQueue - laneMargin * (if (detour == Detour.ACROSS) 1.0 else 0.5) -> Detour.PAST
                else -> Detour.ACROSS
            }
            !clearOfLane -> Detour.OUT
            stationSide != onSide -> Detour.AROUND
            else -> Detour.NONE
        }.let {
            // Out past a ship queued astern of her on this side before dropping back, keeping pace beside it
            // (12-08 request). A leg of its own, so the jump in the point steered for re-arms the adrift ratchet.
            // Once out and dropping back, back to WIDE only if she has come in to a quarter of a gap outside it: at
            // one line she went back and forth across it for good beside a leader at rest (12-08 review).
            val wideLine = queueEdge + halfBeam + laneMargin * (if (detour == Detour.AROUND) 0.25 else 0.5)
            if (it == Detour.AROUND && queueEdge > 0.0 && onSide * lateral < wideLine) {
                Detour.WIDE
            } else {
                it
            }
        }
        // Dropping back past a ship queued on this side, the hull inside her is that ship's (12-08 review).
        queueInside = leg == Detour.AROUND && insideEdge > (if (onSide > 0) portReach else starboardReach)
        if (queueInside) insideWater = onSide * lateral - (insideEdge + halfBeam)
        val legAlong = when (leg) {
            Detour.OUT, Detour.WIDE -> along
            Detour.AROUND -> -crossAt
            Detour.PAST -> -pastFarQueue
            // The depth she started across at, held, closing up to the crossing line from further astern, and never
            // nearer the leader than a little past where she counts as clear of her. Held rather than her own depth,
            // which went forward with her as she turned, back into what she had dropped clear of (12-08 review).
            // Turning in to her centreline, the station's own depth.
            Detour.ACROSS -> {
                if (detour != Detour.ACROSS) crossAlong = along
                if (stationSide == 0) -crossAt else min(max(crossAlong, -crossAt), -(sternLine + sternMargin * 0.75))
            }
            Detour.UP -> stationAlong
            Detour.NONE -> return leg
        }
        // Beside the leader, out on this beam's lane-out line; passing the far queue, her own line; crossing or coming
        // up, the station's.
        val legLateral = when (leg) {
            Detour.PAST -> lateral
            Detour.ACROSS, Detour.UP -> stationLateral
            else -> onSide * laneOut
        }
        // A point that jumps within a leg -- a deeper ship of the far queue come across her depth, the formation
        // changing astern -- is a fresh run at the adrift ratchet, as a change of leg is: the ground between the two
        // points is not ground lost. A point that only moves with her, or with the formation's drift, never jumps a
        // lane margin in a tick.
        if (leg == detour && abs(legAlong - legAlongWas) + abs(legLateral - legLateralWas) > laneMargin) {
            bestError = Double.MAX_VALUE
        }
        legAlongWas = legAlong
        legLateralWas = legLateral
        waypoint.set(frame.centre).fma(legAlong, frame.forward).fma(legLateral, frame.beam)
        waypoint.y = station.y
        return leg
    }

    /**
     * The ground velocity that takes her to a point [dx], [dz] off while the leader carries that point along: the
     * leader's own velocity plus the ordinary closing law aimed straight at it, capped at followClosingSpeed.
     * Written into [want] (12-08 request).
     */
    private fun crossing(leader: LoadedServerShip, dx: Double, dz: Double, cfg: EurekaConfig.Server) {
        want.set(dx, 0.0, dz).mul(cfg.followClosingGain)
        val closing = want.length()
        val cap = max(cfg.followClosingSpeed, 0.0)
        if (closing > cap) want.mul(cap / closing)
        want.add(leader.velocity.x(), 0.0, leader.velocity.z())
    }

    /**
     * [speed] along [heading], held to no more way along the axis ([ax], [az]), whichever way her bow points along
     * it, than the crossing velocity in [want] makes there, give or take [CREEP_SPEED] and [slack] (12-08 review).
     * Never held below a standstill: she turns where she is rather than going astern for it.
     */
    private fun heldTo(speed: Double, heading: Vector3d, ax: Double, az: Double, slack: Double): Double {
        val share = heading.x * ax + heading.z * az
        if (abs(share) < 1e-6) return speed
        val asked = (want.x * ax + want.z * az) * (if (share > 0.0) 1.0 else -1.0)
        return min(speed, max(asked + CREEP_SPEED + slack, 0.0) / abs(share))
    }

    /**
     * Whether the leader has come to a stop, for a Circling order (12-08 request). She has once her pace has stayed
     * under followCircleBelow for followStopSeconds, and is under way again once it has stayed over
     * followCircleBelow + [CIRCLE_EXIT_HYSTERESIS] for [UNDER_WAY_SECONDS]: two speeds and a wait, so a leader
     * drifting about the line, or slowing for a moment in a turn, does not flip her follower between trailing and
     * circling. The first tick takes her as she is, so a leader already at rest is circled without the wait.
     */
    private fun watchLeader(pace: Double, cfg: EurekaConfig.Server) {
        if (!leaderWatched) {
            leaderWatched = true
            leaderStopped = pace < cfg.followCircleBelow
            return
        }
        val toward = if (leaderStopped) pace > cfg.followCircleBelow + CIRCLE_EXIT_HYSTERESIS
        else pace < cfg.followCircleBelow
        paceSeconds = if (toward) paceSeconds + TICK_SECONDS else 0.0
        if (toward && paceSeconds >= (if (leaderStopped) UNDER_WAY_SECONDS else cfg.followStopSeconds)) {
            leaderStopped = !leaderStopped
            paceSeconds = 0.0
        }
    }

    /** The larger of [ship]'s reaches either way along [dir] from [from]: her half-size that way (12-08 request). */
    private fun halfSpan(level: ServerLevel, ship: LoadedServerShip, from: Vector3d, dir: Vector3d): Double = max(
        FollowGeometry.reachAlong(level, ship, from, dir),
        FollowGeometry.reachAlong(level, ship, from, flip.set(dir).negate())
    )

    /**
     * The legs of a horseshoe: see [planDetour] (12-08 request; UP, 12-08 review). [beside] marks the legs flown
     * alongside the leader or a queue, whose lean is held to a hull-safe angle.
     */
    private enum class Detour(val beside: Boolean) {
        NONE(false), OUT(true), WIDE(true), AROUND(true), PAST(false), ACROSS(false), UP(false)
    }

    /**
     * Signed yaw from heading (hx, hz) to direction (dx, dz), about +Y.
     *
     * Taken as the atan2 of the cross and dot products rather than as the difference of two atan2 headings: it
     * comes out already wrapped to +/-pi, so there is no wraparound case to get wrong at due north.
     */
    private fun signedYaw(hx: Double, hz: Double, dx: Double, dz: Double): Double =
        atan2(hz * dx - hx * dz, hx * dx + hz * dz)

    /** (12-13) Which height a follower keeps; see the height block in [tick]. */
    private enum class HeightRule { LEADER, KIN, OWN }

    private enum class Kind { BOAT, SUBMARINE, AIRSHIP }

    /** A submarine if she can dive (or is under), an airship while she flies, otherwise a boat. */
    private fun kindOf(c: EurekaShipControl): Kind = when {
        c.vesselDiveCapable || c.activeProfile == ControlProfile.SUBMARINE -> Kind.SUBMARINE
        c.activeProfile == ControlProfile.AIRSHIP -> Kind.AIRSHIP
        else -> Kind.BOAT
    }

    /** (12-13) A mutual partner set her gap: keep the opposite one, so the pair holds it instead of drifting. */
    fun takePartnerGap(gap: Double) {
        if (heightRule == HeightRule.KIN) heightHold = gap
    }

    private fun heightRuleFor(own: EurekaShipControl, leader: EurekaShipControl?): HeightRule {
        val ownKind = kindOf(own)
        if (ownKind == Kind.BOAT) return HeightRule.LEADER
        return if (leader != null && kindOf(leader) == ownKind) HeightRule.KIN else HeightRule.OWN
    }

    private companion object {
        /** Seconds per server tick. [ShipFollows.tick] runs once per world tick, at Minecraft's fixed 20 TPS. */
        const val TICK_SECONDS = 0.05

        /** (12-13) How far inside the height band a kept gap or height is held, in blocks. */
        const val BAND_MARGIN = 4.0

        /** Floor under the configured lookahead, so an aim vector always has a direction to point in. */
        const val MIN_LOOKAHEAD = 1.0

        /** Blocks beyond the orbit radius inside which a slow leader's follower counts as having arrived. */
        const val CIRCLE_ENTRY_MARGIN = 24.0

        /** m/s above followCircleBelow the leader must reach before an orbit is abandoned -- mode hysteresis. */
        const val CIRCLE_EXIT_HYSTERESIS = 0.5

        /** The lead arc as a fraction of the radius, before the lookahead floor and the angular clamps. */
        const val LEAD_FRACTION = 0.3

        /** Angular clamps on the orbit's aim lead, radians: enough to steer by, never near the far side. */
        /** How many blocks of keel a follower may put under water to hold station. See the climb clamp. */
        const val MAX_KEEL_SUBMERSION = 1.5

        const val MIN_LEAD_RAD = 0.2
        const val MAX_LEAD_RAD = 0.8

        /** Blocks off the leader's centreline inside which a ship's side is held rather than read (12-08 request). */
        const val SIDE_DEADBAND = 0.5

        /** Seconds a stopped leader must hold her pace before a Circling order trails her again (12-08 request). */
        const val UNDER_WAY_SECONDS = 1.0

        /** m/s astern over the ground past which a horseshoe's leg leans the other way (12-08 request). */
        const val BACKING_SPEED = 0.25

        /** Least water, in blocks, any line of a horseshoe keeps, however the gaps are tuned (12-08 request). */
        const val MIN_MARGIN = 2.0

        /** Least m/s a horseshoe drops back at, however followReverseSpeed is tuned (12-08 request). */
        const val MIN_DROP_BACK = 1.0

        /**
         * m/s a crossing or a come-up may make across its own leg while she turns, and a ship backing down beside
         * the leader may close on the hull inside her: next to nothing, but not nothing, so a turn that only
         * approaches its heading still gets her under way (12-08 review).
         */
        const val CREEP_SPEED = 0.1
    }
}
