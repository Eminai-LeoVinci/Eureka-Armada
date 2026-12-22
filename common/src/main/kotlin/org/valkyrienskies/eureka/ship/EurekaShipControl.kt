package org.valkyrienskies.eureka.ship

import com.fasterxml.jackson.annotation.JsonAutoDetect
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import org.joml.*
import org.valkyrienskies.core.api.VsBeta
import org.valkyrienskies.core.api.attachment.getAttachment
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.core.api.ships.PhysShip
import org.valkyrienskies.core.api.ships.ServerTickListener
import org.valkyrienskies.core.api.ships.ShipPhysicsListener
import org.valkyrienskies.core.api.world.PhysLevel
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaBody
import org.valkyrienskies.eureka.armada.ArmadaShipControl
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.util.BuoyancyMath
import org.valkyrienskies.eureka.util.FittedSails
import org.valkyrienskies.eureka.util.HullFreeboard
import org.valkyrienskies.mod.api.SeatedControllingPlayer
import org.valkyrienskies.mod.common.util.toJOMLD
import kotlin.math.*

@JsonAutoDetect(
    fieldVisibility = JsonAutoDetect.Visibility.ANY,
    getterVisibility = JsonAutoDetect.Visibility.NONE,
    isGetterVisibility = JsonAutoDetect.Visibility.NONE,
    setterVisibility = JsonAutoDetect.Visibility.NONE
)
@JsonIgnoreProperties(ignoreUnknown = true)
class EurekaShipControl : ShipPhysicsListener, ServerTickListener {

    @JsonIgnore
    internal var ship: LoadedServerShip? = null

    // Engine power, refreshed from this ship's engines once per SERVER tick and read on the PHYSICS thread --
    // by this ship, and by the parent when this one is a welded armada member. Volatile for that cross-thread,
    // cross-ship read.
    @Volatile
    private var extraForceLinear = 0.0
    @Volatile
    private var extraForceAngular = 0.0

    /**
     * Engine linear power of the WHOLE armada this ship leads -- its own plus every welded member's. Engines
     * pool for the same reason balloons do: an armada is one vessel, so it is driven by every engine aboard it
     * against its total mass, exactly as a single assembled hull would be.
     *
     * Valid only after the gather loop at the top of physTick has refreshed [armadaMembers]; it is this ship's
     * own power alone for a lone ship.
     */
    private val pooledForceLinear: Double
        get() {
            var total = extraForceLinear
            for (member in armadaMembers) total += member.extraForceLinear
            return total
        }

    var aligning = false
    // Disassembling also affects position. Not saved (12-08 review): the helm's retry of a deferred teardown is not
    // saved either, so a reload mid-align left this set for good, nudging her at the grid every tick and lifting the
    // pilotless brake, the coast, turn cruise and the depth hold. A reload now simply drops the teardown.
    @JsonIgnore
    var disassembling = false
    // Server ticks since the wheel waiting to carry out a deferred teardown last renewed it; see onServerTick.
    // Counted rather than stamped with the game time, which this attachment has no clock to read (12-08 review).
    @JsonIgnore
    var disassembleOrderAge = 0
    private var physConsumption = 0f

    // Physics ticks counted since the last server tick, folded into [physTicksPerGameTick] by onServerTick.
    // Physics-thread only (incremented at the top of physTick, read and reset on the game thread once a tick;
    // a stale-by-one read costs nothing here because the result is smoothed).
    @JsonIgnore
    private var physTickCount = 0

    private var angleUntilAligned = 0.0
    private var positionUntilAligned = Vector3d()
    val canDisassemble
        get() = ship != null &&
            disassembling &&
            abs(angleUntilAligned) < DISASSEMBLE_THRESHOLD &&
            positionUntilAligned.distanceSquared(this.ship!!.transform.positionInWorld) < 4.0
    var consumed = 0f
        private set

    @JsonIgnore
    private var wasCruisePressed = false

    // Cruise PERSISTS across a world reload so the ship keeps sailing/flying its course on relog. The
    // live working course lives in [controlData] -- a nested data class we deliberately DON'T serialize
    // (@JsonIgnore) to avoid depending on Jackson handling the nested type + Direction enum. Instead the
    // course is mirrored into the flat persisted fields below every cruising tick and rebuilt into
    // controlData on load (see the "resume cruise" block in physTick). [isCruising] and [oldSpeed] (the
    // captured, frozen throttle) persist directly. Previously isCruising persisted but oldSpeed did not,
    // so a reloaded ship came back "cruising" at zero speed -- it sat still AND swallowed player input.
    @JsonProperty("cruise")
    var isCruising = false

    // What kind of vessel this is, and so which settings block it handles by. NOT persisted and never chosen
    // by the player: it is re-derived every physics tick from the pooled balloon count, the vessel's water contact
    // and (N38) whether she is a dived submarine (see the classification block in physTick). Written on the physics
    // thread, read on the game thread by the helm menu and by setCruiseValueMenu's clamps -- hence volatile.
    @JsonIgnore
    @Volatile
    var activeProfile = ControlProfile.BOAT
        private set

    // True when this vessel has BOTH floaters and balloons, i.e. it is a hybrid. (N38) Not the only kind whose
    // category changes under her now: any ship with balloons is a boat while she is wet. Published for the helm,
    // and (N36) read by climbPreset on either thread: a hybrid on the water climbs on her boat numbers.
    @JsonIgnore
    @Volatile
    var isHybrid = false
        private set

    // The vessel's wet/dry state, with hysteresis: it goes wet the moment the keel reaches water and stays wet
    // until the hull has fully cleared it. Without that a ship sitting in surface chop would flicker between
    // two sets of handling several times a second. (N38) Read for every ship now, not a hybrid only: any ship with
    // balloons is a boat while she is wet, a balloons-only hull too. Physics thread only.
    @JsonIgnore
    private var vesselWet = false

    // (N38) Whether she is a submarine under water, with hysteresis (see physTick): she becomes one once the whole
    // vessel is under water, and stays one while she is in the water until submarineSurfaceShare of some hull's height
    // is out of it. ControlProfile.SUBMARINE, the dive latch and (N37) the swell under water follow it. Physics thread
    // only, never saved: like the dive latch, a reload takes it up afresh from the hull top.
    @JsonIgnore
    private var subDived = false

    // Flight off: a hybrid that came down into the water on V has stopped flying, and is a boat until she is
    // ordered to climb (see the classification in physTick). Her balloons float her rather than hold her up, so
    // they can't lift her keel out of the water, and she follows a river down. Persisted, so a ship left on the
    // water stays on it over a relog.
    @JsonProperty("flightOff")
    private var flightOff = false

    // Set by [startAsBoat] on the game thread and taken up by the next physics tick, which owns flightOff:
    // written across directly, a tick halfway through deciding flightOff could overwrite the order and lose it.
    @JsonIgnore
    @Volatile
    private var boatStartPending = false

    /**
     * Start her as a boat: flight off, as though her pilot had brought her down onto the water, so a hybrid sits
     * on it rather than hovering wherever she was let out. A Ship Bottle thrown onto water or ice asks for this.
     * Only a hybrid takes it up -- anything else already is the one thing it can be.
     */
    fun startAsBoat() {
        boatStartPending = true
    }

    // The settings block this ship reads its per-category handling off of -- engine power, speed, turning,
    // vertical response, thrust assists, stabilization and the waterline hold. Everything else (buoyancy and
    // lift, assembly-time knobs, path/follow gains, cruise hold times, debug toggles) stays GLOBAL on
    // EurekaConfig.SERVER; see the comment there for why lift in particular must not be per-category.
    // Computed getter, no backing field -- not serialized (the class uses getterVisibility = NONE), like the
    // `canDisassemble` getter.
    private val cfg get() = activeProfile.preset

    // Public view of this ship's category preset, for off-class consumers that must honor it. EngineBlockEntity
    // reads it for enginePowerLinear (the force this attachment's boost threshold is scaled against) and
    // engineHeatGain, so an airship's engine force and heat match its own preset rather than the boat's. Same
    // instance as [cfg]; exposed read-only. Computed getter with no backing field, so it isn't serialized (the
    // class sets getterVisibility = NONE), like [cfg]/[canDisassemble].
    val engineCfg: EurekaConfig.ShipHandling get() = cfg

    @JsonIgnore
    private var controlData: ControlData? = null

    // D05 (B19): a ship whose pilot stands up coasts exactly as a seated let-go does -- every key released, the
    // throttle decaying as it does under a seated pilot -- then parks. [coasting] is that state, [wasPiloted]
    // whether a pilot sat last tick, and [physSeq] / [pilotSeq] tell a coast that ran last tick from one an early
    // return cut short (physTickCount resets every game tick, so it can't). Physics thread, never saved.
    @JsonIgnore private var coasting = false
    @JsonIgnore private var wasPiloted = false
    @JsonIgnore private var physSeq = 0L
    @JsonIgnore private var pilotSeq = 0L

    // Flat, persisted mirror of the cruise course (rebuilt into controlData on load). cruiseSeatDir is
    // the seat-facing Direction ordinal, -1 = no captured course.
    @JsonProperty("cruiseSeatDir")
    private var cruiseSeatDir = -1
    @JsonProperty("cruiseFwd")
    private var cruiseFwd = 0.0f
    @JsonProperty("cruiseLeft")
    private var cruiseLeft = 0.0f
    @JsonProperty("cruiseUp")
    private var cruiseUp = 0.0f
    @JsonProperty("cruiseSprint")
    private var cruiseSprint = false

    @JsonIgnore
    var seatedPlayer: Player? = null

    // region Path following (see the org.valkyrienskies.eureka.path and .follow packages)
    // Two things drive these: a recorded route (PathFollower) and station-keeping on another ship (ShipFollower).
    // They are deliberately the same plumbing, because as far as the hull is concerned both are the same thing --
    // guidance arriving from something that isn't a seated pilot -- and everything below that has to be
    // suppressed for one has to be suppressed for the other.
    // Written on the GAME thread once per tick, read on the PHYSICS thread in physTick --
    // hence @Volatile, matching turnHold/fwdHold/vertHold. Null means "no path input", which is what lets the
    // pilot's own controls and the cruise latches behave exactly as they always did when nothing is following.
    // None of it is persisted -- these are one tick's guidance, meaningless after a reload. What DOES survive is
    // the binding that generates them, saved on the ship as a PathBinding and re-armed by ShipPaths.tick, which
    // then calls pathBegin() again and starts issuing fresh commands.
    @JsonIgnore
    @Volatile
    var pathTurnOmega: Double? = null
        private set

    @JsonIgnore
    @Volatile
    var pathVerticalRate: Float? = null
        private set

    /**
     * True from [pathBegin] until [pathRelease]: this ship is under a recorded route's guidance.
     *
     * Distinct from `pathTurnOmega != null`, which only becomes true once the follower has actually issued a
     * command. That gap matters, because everything this flag suppresses would otherwise fire on the very first
     * tick -- before the first command exists -- and dismantle the course the follower is about to steer.
     *
     * A path-following ship has no seated pilot, so as far as the rest of physTick is concerned it looks
     * abandoned. Three things follow from that and all three are wrong here:
     *
     *  - `controlData` is cleared every tick when nobody is aboard and no cruise is set, which wiped the course
     *    [pathBegin] had just established and left the follower with nothing to steer.
     *  - [stabilize] brakes yaw for an unpiloted hull, cancelling the follower's commanded turn -- which is why
     *    turning appeared to need the helm's Turn checkbox, that being the one other thing that lifts the brake.
     *  - [stabilize] also brakes linear velocity, fighting the thrust that carries the ship along the route.
     */
    @JsonIgnore
    @Volatile
    var pathFollowing = false
        private set

    /**
     * Forward speed ceiling in m/s while following, or null for no ceiling.
     *
     * The follower lowers this into a corner so the hull can physically hold the line it is being asked to hold
     * (see [org.valkyrienskies.eureka.path.PathFollower]). Strictly a CEILING -- it never adds speed, so the
     * pilot's throttle or cruise setting still owns how fast the route is flown.
     */
    @JsonIgnore
    @Volatile
    var pathSpeedCap: Double? = null
        private set

    /**
     * Forward speed COMMAND in m/s while following, or null to leave the throttle alone.
     *
     * The one thing a route never needed. A route only ever lowered [pathSpeedCap], because the pilot's cruise
     * setting owned how fast the line was flown -- there was no right answer for the route to have an opinion
     * about. Station-keeping on another ship is the opposite: the whole task IS a speed, since holding position
     * beside a moving vessel means matching its speed and adding just enough to close the remaining gap.
     *
     * Held closed-loop against the ship's REAL forward speed in [getPlayerForwardVel], exactly as a typed cruise
     * speed is, so it converges on the number asked for rather than drifting with engine heat and fuel. It is a
     * request, not a guarantee: the throttle it drives is clamped to +/-1, so a hull simply cannot be commanded
     * past its own top speed. That is what makes a follower fall behind a faster leader instead of matching it,
     * with no code anywhere having to know either ship's capability.
     */
    @JsonIgnore
    @Volatile
    var pathTargetSpeed: Double? = null
        private set

    /**
     * Where the hull is being placed this tick, when a route is being REPLAYED rather than steered.
     *
     * Null for everything else, and null is the ordinary state: Follow Route and station-keeping on
     * another ship both go through the commands above, which ask the hull's own control law to fly somewhere.
     * A replay does not ask. It states where the ship is, because that is what a recording IS -- and the
     * moment it went through the control law instead, it inherited that law's acceleration (it climbs to a
     * typed speed on its own schedule, not the one the route was flown at), its lag on a dive, and its
     * fight with the anti-velocity brake at a stop.
     *
     * Read on the physics thread, written on the game thread, and replaced wholesale rather than mutated so
     * the reader can never see half of one tick's target and half of the next's.
     */
    @JsonIgnore
    @Volatile
    var pathServo: PathServo? = null

    /**
     * How far the hull is from where [pathServo] wants it, in blocks. Zero when nothing is servoing.
     *
     * The one number the game side needs back: a route can be blocked by terrain built since it was recorded,
     * and a servo pushing at something immovable has to be noticed by someone rather than grinding forever.
     */
    @JsonIgnore
    @Volatile
    var pathServoError = 0.0
        private set

    /**
     * True while the servo is asking for speed and the hull is making almost none of it.
     *
     * The other half of "is this route blocked", and the half that carries the meaning. Distance alone cannot
     * answer it: a servo chasing a moving station lags in proportion to how fast that station is going, so a
     * fixed distance reads a brisk leg and a brick wall alike. This reads the hull instead -- told to move,
     * not moving -- which is what being blocked actually is.
     */
    @JsonIgnore
    @Volatile
    var pathServoStalled = false
        private set

    /**
     * One tick's worth of "put the ship here".
     *
     * Immutable, and carries the keel anchor in SHIP space rather than a world position for it: the physics
     * thread has the hull's transform and can do that multiplication itself, where asking the game side to
     * pre-compute it would bake in a pose one tick stale.
     */
    class PathServo(
        /** Where the keel should be, in world space. */
        val keelTarget: Vector3dc,
        /** How fast it should be getting there, world space -- the feed-forward that does most of the work. */
        val velocity: Vector3dc,
        /** Which way the bow should point, horizontal and normalised. */
        val forward: Vector3dc,
        /** The keel anchor in ship space, so the physics thread can find where the keel actually is. */
        val keelLocal: Vector3dc
    )

    /**
     * Fastest this hull climbs, m/s -- the ceiling a route's ascent has to fit inside. (N08)(D07) Her full climb as she
     * makes it now, within her climb cap (climbCapMps). (N36) On the vertical set in force (climbRefMps).
     */
    val pathClimbRateMax: Double @JsonIgnore get() = min(climbRefMps(), climbCapMps)

    /**
     * Fastest this hull descends, m/s. Separate from the climb rate, which is usually not the same number. (N08)(D07)
     * As she makes it now, never past DESCENT_CEILING. (N36) On the vertical set in force (descendRefMps).
     */
    val pathDescendRateMax: Double @JsonIgnore get() = min(descendRefMps(), DESCENT_CEILING)

    /**
     * Seat facing last reported by this ship's helm ([org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity]).
     *
     * Path playback has no seated pilot, so it needs a forward to thrust along just as a helm-menu cruise does.
     * A ship that has cruised before already has one in [cruiseSeatDir]; a ship that never has would otherwise
     * have nowhere to get it, and would silently sit still when told to fly a route.
     */
    @JsonIgnore
    @Volatile
    var helmSeatDir: Direction? = null
    // endregion

    /**
     * Where this ship keeps its articles: the SHIPYARD block position of the crew-station helm, packed with
     * `BlockPos.asLong()`, or [NO_CREW_STATION].
     *
     * A ship may carry up to three helms (0.1.4, HelmCap) and all of them steer; exactly one holds the crew, so bolting on
     * more wheels can never buy more berths. Claimed by the helm that assembles the ship, which is the "first
     * helm wins" rule stated plainly.
     *
     * A position rather than a search, because the alternative is walking a ship's block entities every time
     * anyone asks who is aboard -- and the roster itself lives on the block entity at this address, so a helm
     * that has been mined resolves to nothing and the ship correctly has no crew station until one is claimed
     * again.
     */
    @JsonProperty("crewHelm")
    var crewStationPos: Long = NO_CREW_STATION

    @JsonProperty("cruiseSpeed")
    var oldSpeed = 0.0

    // Exact forward speed (m/s) the pilot typed in the helm textbox, if any. getPlayerForwardVel trims the
    // throttle (oldSpeed) CLOSED-LOOP so the ship's REAL speed converges to it. The old open-loop path set
    // oldSpeed = typed / estimateTopSpeed(), but that estimate drifts with engine heat/fuel, so the same typed
    // number reached different real speeds (e.g. 4 -> 12). Cleared when the horizontal set is disarmed or a live
    // forward input takes over (the pilot drives). null = plain throttle mode (unchanged live driving).
    @JsonProperty("cruiseTargetSpeed")
    private var cruiseTargetSpeedMps: Double? = null

    // Additive correction (m/s) that lets the ship actually REACH the speed the helm advertises.
    // Forward thrust is a proportional controller on velocity error, so the ship settles wherever thrust
    // balances drag -- always short of the commanded velocity, by a factor that is a property of the hull
    // rather than anything the estimate can know. Integrating the shortfall drives that error to zero for
    // any hull without the estimate having to model drag at all, and it closes from both sides: a ship
    // running over the advertised figure trims down to it just as one running under trims up.
    // Most of what this was written to answer turned out to be the engine force being consumed on the
    // first physics tick that read it (see getPlayerForwardVel); what's left for it is genuinely small.
    // Transient: not persisted, rebuilds within a couple of seconds of driving.
    @JsonIgnore
    private var dragTrimMps = 0.0

    // Lock-in turn cruise -- the angular twin of oldSpeed. While cruising, holding a turn key spins the
    // ship up (turnAcceleration) and the achieved yaw rate is continuously latched here; releasing freezes
    // it so the ship holds a constant-radius circle hands-off instead of braking straight. Transient like
    // holdTargetY (rebuilt from the persisted mirror on reload). null = no orbit locked (straight cruise).
    @JsonIgnore
    private var cruiseTurnOmega: Double? = null

    // PERSISTED flag: true iff a turn rate is currently locked (cruiseTurnOmega non-null), kept in lockstep
    // with it via clearCruiseTurn()/the capture branch. Persisted as a primitive because the stabilize()
    // yaw-brake gate reads it on the first post-reload tick, which runs BEFORE the transient is rebuilt.
    @JsonProperty("cruiseTurning")
    private var cruiseTurning = false

    // Flat persisted numeric mirror of cruiseTurnOmega, written every cruising tick and read back into the
    // transient on the resume-cruise reload path (only meaningful when cruiseTurning is true).
    @JsonProperty("cruiseTurnRate")
    private var cruiseTurnOmegaSaved = 0.0

    // Per-set cruise latches. Cruise is THREE independent sets, each armed at activation and canceled
    // independently; only the C toggle clears the whole cruise. The TURN set is cruiseTurnOmega/cruiseTurning
    // above; these two are the HORIZONTAL (W/S) and VERTICAL (Space/V) sets. Persisted so they survive reload.
    @JsonProperty("cruiseHorizontal")
    private var cruiseHorizontalActive = false

    @JsonProperty("cruiseVertical")
    private var cruiseVerticalActive = false

    // Latched vertical climb/descend rate (additive: a held Space/V nudges it; release maintains). Replayed as
    // the upImpulse while the vertical set is latched, so the ship holds that climb/descend rate. Persisted.
    @JsonProperty("cruiseVerticalRate")
    private var cruiseVerticalRate = 0.0f

    // Per-set "hold the opposite input to cancel" trackers (physics-thread only). Each arms when a fresh hold
    // OPPOSES the set's current influence and cancels that set once the hold reaches the set's configured
    // seconds. See [CancelState] and the unified cancel block in physTick.
    @JsonIgnore
    private val fwdCancel = CancelState()
    @JsonIgnore
    private val vertCancel = CancelState()
    @JsonIgnore
    private val turnCancel = CancelState()

    // Scratch objects reused across phys ticks (fieldVisibility=ANY would otherwise serialize
    // them). Only intermediates live here — every vector handed to applyInvariantForce/Torque
    // stays freshly allocated because vs-core queues those by reference.
    @JsonIgnore
    private val scratchInvRotation = Quaterniond()

    @JsonIgnore
    private val scratchAxisAngle = AxisAngle4d()

    // Working vectors for the route servo (applyPathServo). Physics-thread only, like every other scratch here.
    @JsonIgnore
    private val servoKeel = Vector3d()

    @JsonIgnore
    private val servoVector = Vector3d()

    @JsonIgnore
    private val servoDrive = Vector3d()

    @JsonIgnore
    private val servoOmega = Vector3d()

    @JsonIgnore
    private val servoHeading = Vector3d()

    @JsonIgnore
    private val servoUp = Vector3d()

    // The armada this ship leads, seen as one rigid body -- just this ship when nothing is bound to it. Rebuilt
    // from the live members at the top of every physTick and reused, so a steady state allocates nothing. Only
    // the LEAD of an armada (or a lone ship) uses its own; a welded child returns before this is touched.
    @JsonIgnore
    private val armadaBody = ArmadaBody()

    // The welded children's controls, gathered alongside [armadaBody] each tick. Held so the pooled block
    // counts and the engine-fuel burn can reach them; empty for a lone ship. Physics-thread only.
    @JsonIgnore
    private val armadaMembers = ArrayList<EurekaShipControl>(3)

    // The armada's engine count and combined mass as of the last gather, for [estimateTopSpeed] -- written on
    // the physics thread, read on the game thread when the helm asks how fast this vessel can go. -1 means no
    // gather has run yet (a welded child, which returns long before it, or the ticks before the first one),
    // and the estimate then falls back to this hull's own numbers, which is what it always used.
    @JsonIgnore
    @Volatile
    private var pooledEngines = -1

    @JsonIgnore
    @Volatile
    private var pooledMass = 0.0

    // (0.1.4) The vessel's balloons, floaters (fifteenths) and assembled blocks, gathered with the mass above and published
    // for Dynamic handling, so an armada's heft and lift are measured on the same body her mass is. -1 before the first
    // gather, when this hull's own counts stand in.
    @JsonIgnore @Volatile private var pooledBalloonCount = -1
    @JsonIgnore @Volatile private var pooledFloaterCount = -1
    @JsonIgnore @Volatile private var pooledBlockCount = -1

    // Depth-hold state, for the submarine dive. Transient (re-latches from the hull's current Y on load):
    // while the dive latch holds, the vertical axis is pinned to holdTargetY instead of being left to
    // buoyancy. Both touched only from physTick (physics thread, sequential per ship), so no
    // synchronization is needed.
    @JsonIgnore
    private var holdTargetY: Double? = null

    @JsonIgnore
    private var holdEngaged = false

    // Real-world water contact at the keel, sampled on the GAME thread (ShipHelmBlockEntity.tick) and
    // read here on the physics thread. VS2 core's liquidOverlap is the submerged fraction measured
    // against the dimension's flat sea-level plane, so it reads 0 for water bodies away from sea level
    // (man-made / elevated / sunken rivers + lakes). This direct keel-vs-water sample lets the altitude
    // hold engage -- and a hybrid pick the BOAT category -- on ANY body of water at any altitude.
    //
    // It samples the WORLD at the ship's world position, and a ship's own blocks live in the shipyard, so
    // water assembled INTO a hull is invisible to it by construction: an airship with a pool on deck can
    // never read as touching water.
    @JsonIgnore
    @Volatile
    var keelInWater = false

    // Is THIS hull entirely under water -- sampled game-side at the TOP of the ship's world box, so it is
    // true only once even the highest part of the ship is submerged. Written on the game thread.
    @JsonIgnore
    @Volatile
    var fullySubmerged = false

    // The same question asked of the whole VESSEL: every hull of the armada under water, pooled in physTick
    // and published back for the game thread, for the helm. (N38) It is what makes her a submarine (subDived),
    // which she then stays until a share of her is out of the water.
    @JsonIgnore
    @Volatile
    var vesselSubmerged = false
        private set

    // Whether this hull has a dry interior at all -- any sub air, written at assembly (SubAir.fillAtAssembly)
    // and by the /armada subair command. PERSISTED, like the block counts: it is half of what lets a hull dive
    // (with [submarine]), and a relog must not turn a submarine back into a boat. Pooled across an armada with OR
    // in physTick.
    @Volatile
    var pressureHull = false

    // (S15 box) Whether she is a submarine, the only kind that dives on V: her helm's Submarine box, ticked before
    // she was assembled, which only a helm sealed in from the outside gets past (ShipHelmBlockEntity.assemble,
    // SubSeal). Every assembly writes it, true or false, and a raider's is always false. Set at assembly and no
    // other way: on a ship the box is locked, so changing it means disassembling her and reassembling her. A
    // hybrid, balloons and floaters both, is not ruled out for now (owner, 12-08): the box decides for her as for
    // any hull. /armada subair fills or clears sub air and does not change it. PERSISTED. Null on a hull saved
    // before the box, and on a control made afresh (a hull that lost her last wheel, floater, balloon and anchor,
    // then got a new wheel): no submarine, either of them ([submarineMarked]). Nothing on such a hull says her helm
    // passed the seal check, so a submarine from before the box needs one reassembly with it ticked, and one saved
    // dived surfaces on her first load.
    @Volatile
    var submarine: Boolean? = null

    /**
     * (S15 box) Marked a submarine: what her helm's Submarine box shows and her wheels carry. Only an explicit yes;
     * null (see [submarine]) is no submarine.
     */
    val submarineMarked: Boolean get() = submarine ?: false

    /**
     * (S15 box) She dives: marked a submarine, with a dry interior to breathe in. Pooled across an armada in
     * physTick and published as [vesselDiveCapable].
     */
    val diveCapable: Boolean get() = pressureHull && submarineMarked

    // (S15 box) Whether the VESSEL dives, for the helm: [diveCapable] ORed over the armada in physTick and published
    // back for the game thread, like [vesselSubmerged]. A lead's helm shows the Submarine tab and the sway note off
    // this, since a plain lead dives with a submarine child. It counts every child, an anchored (static) one too,
    // which the dive's own pool leaves out: at anchor nothing moves, but her tab must not go dim. A welded child
    // runs no control law, so hers goes stale while she is bound, and her helm reads her own [diveCapable]
    // (ShipHelmBlockEntity.hasPressureHull).
    @JsonIgnore
    @Volatile
    var vesselDiveCapable = false
        private set

    // The dive latch: set by descend with the keel wet on a pressure hull, held through the wet hysteresis,
    // and the one thing that engages the depth hold. Physics thread only.
    @JsonIgnore
    private var diveLatched = false

    // The pilot's vertical input as of the last physics tick, for the dive latch above. The hold has to be
    // decided before the tick's control data is assembled (buoyancy hangs off it), so this is one tick stale --
    // which for a held key is nothing.
    @JsonIgnore
    @Volatile
    private var lastUpImpulse = 0.0f

    // Whether the PILOT ordered a descent last tick: V read as a dive, or the cruise's vertical set holding one.
    // Only this starts flight off. A route or a followed ship can end it by climbing but never starts it: their
    // vertical is a servo correcting both ways around a height, and letting it throw the switch would trade
    // flight for float and back every few seconds. Physics thread.
    @JsonIgnore
    private var lastPilotDescent = false

    // (D06) The pilot's descent, remembered until she climbs: set on any tick the pilot ordered one
    // (lastPilotDescent), cleared by any climb, by landing, and by a route or a followed ship taking her over. A
    // touchdown with V let go a moment before the keel sample read wet used to leave her a boat held up by her
    // balloons, on top of the water. Kept through a dismount, so a coast into the water lands as a seated
    // let-go does. Physics thread, never saved.
    @JsonIgnore
    private var pilotDescentArmed = false

    // (D06) The splash: physics ticks left of the cut and the speed-up after it (see physTick), and whether one is
    // running this tick, which holds the typed-cruise and Follow throttle loops (getPlayerForwardVel) so the speed
    // she lost is not wound into her throttle. Physics thread, never saved.
    @JsonIgnore
    private var splashTicks = 0
    @JsonIgnore
    private var splashHold = false

    // (N19) The helm's Flight Off box (A6, C8): a lock on her flight, set and cleared only from the box. While it is
    // set and the vessel has a balloon she cannot fly -- her flight is off whatever Space, the cruise, a route or a
    // followed ship asks -- and her balloons float her instead (BuoyancyMath.balloonFloat), so a pure airship rides
    // the water and handles like a boat. Only unticking the box releases it; a hybrid is then a landed hybrid, as after
    // any landing, until she climbs. Its own flag, apart from #5's automatic latch ([flightOff]), which it holds on.
    // Written on the game thread (ShipHelmBlockEntity.clickFlightLock, and at assembly from her wheel's copy), read by
    // the physics. PERSISTED, so a relog keeps her on the water, and her wheels carry it to her next hull.
    @Volatile
    var flightLock = false

    // (N19) For the box, published by physTick: whether the vessel has a balloon, and whether the box may be ticked
    // now -- a balloon aboard and her on the water, on the ground, or with her flight already off -- so ticking it
    // never drops her out of the sky. Physics thread writes, the helm reads.
    @JsonIgnore
    @Volatile
    var flightLockBalloons = false
        private set
    @JsonIgnore
    @Volatile
    var flightLockReady = false
        private set

    // (N19) How long she has rested still within a block of the ground (physTick, for flightLockReady). Physics thread.
    @JsonIgnore
    private var flightLockGroundTime = 0.0

    // (N19/N20 review) Whether her ticked box has taken hold (physTick): set once she is ready with it ticked --
    // a hull of hers afloat on her own keel, resting on the ground, or let out of a bottle onto water or ice -- and
    // cleared by unticking it, by her last balloon going, by her being bound as an armada child, and by her being
    // plainly in the air for FLIGHT_LOCK_RELEASE_S (flightLockAirTime: driven off a quay or a cliff, the water gone
    // from under her). So a box ticked or carried anywhere else (let go from a formation in the air, a ticked wheel
    // assembling a hull in mid-air) waits, and never turns her flight off in the air. Persisted with the box, so a
    // relog finds it holding as it was. Physics thread writes, the helm reads (the box's "waiting" tooltip).
    @JsonProperty("flightLockHeld")
    @Volatile
    var flightLockHeld = false
        private set

    // (N19/N20 review) How long a held box has found her plainly in the air (physTick). Physics thread.
    @JsonIgnore
    private var flightLockAirTime = 0.0

    // (N19/N20 review) Her own keel wet under the centre of her footprint, its water reaching above her keel and not
    // falling (ShipHelmBlockEntity, every water sample): the proof she is afloat the box needs, ORed over a
    // formation's hulls in physTick. keelInWater takes any wet cell of her AABB's keel row, which a waterfall or a
    // lake shore beside her gives in the air. Game thread writes.
    @JsonIgnore @Volatile var keelCentreWet = false

    // (N20) V on the water (see physTick): her keel's depth under the surface and her freeboard, in blocks, measured
    // by her wheels (ShipHelmBlockEntity; -1 and NaN while not known), and the game time her freeboard was last read
    // (game thread). Whether her wheels should measure them at all, set by physTick (by her lead's for a formation):
    // only while she is piloted on the water and V could lower her. Then what her float is divided by to lower her
    // (1 is her own float), and whether her pilot held V last tick (physics thread).
    @JsonIgnore @Volatile var freeboardWanted = false
    @JsonIgnore @Volatile var keelDepth = -1.0
    @JsonIgnore @Volatile var freeboard = Double.NaN
    @JsonIgnore var freeboardScannedAt = -1L
    // (N38) Whether her wheels should read her keel depth for a submarine's sake, set by physTick (by her lead's for a
    // formation) while the vessel dives, and her world box's height at that read (NaN until read; game thread): how
    // much of each hull is out of the water (subDived), and how deep her top sits for the swell (N37).
    @JsonIgnore @Volatile var depthWanted = false
    @JsonIgnore @Volatile var hullHeight = Double.NaN
    // (N37 review) How far the top of her world box sits under the world's sea level, blocks (negative above it, NaN
    // until read; game thread): the swell's depth wherever the keel column cannot tell it -- resting on the seabed,
    // where the keel cell is solid, or under an overhang, where the scan stops at the roof.
    @JsonIgnore @Volatile var hullTopBelowSea = Double.NaN
    @JsonIgnore
    private var sinkDepthMult = 1.0
    @JsonIgnore
    private var lastPilotSink = false

    // Environment readouts for the helm's per-category info boxes, in blocks, sampled game-side on a slow
    // stagger. -1 means "not known" -- out of range, an unloaded chunk, or not applicable -- and the helm
    // draws those as "--" rather than a number.
    @JsonIgnore @Volatile var seabedDistance = -1   // keel down to the floor under the water
    @JsonIgnore @Volatile var surfaceDistance = -1  // hull top up to open air
    @JsonIgnore @Volatile var groundDistance = -1   // keel down to whatever solid ground is below
    @JsonIgnore @Volatile var shoreDistance = -1    // nearest non-water column, horizontally

    // (D04) Land mode, for a water ship run aground (see physTick): whether she is in it, how long she has been out
    // of the water, her land speed while in it (0 otherwise), and the speed her target is capped at -- eased down
    // from her speed as she beaches and back up as she leaves, NaN once she is clear of it. Then whether that cap cut
    // last tick's target, +1 ahead, -1 astern, 0 not, which holds the typed-cruise and Follow throttle loops from
    // winding further that way (landHeld). Physics thread, never saved.
    @JsonIgnore private var landMode = false
    @JsonIgnore private var landDryTime = 0.0
    @JsonIgnore private var landSpeedMps = 0.0
    @JsonIgnore private var landCeiling = Double.NaN
    @JsonIgnore private var landCapSign = 0

    // Per-axis hold state, written on the fixed-rate GAME thread (updateInputHolds, 20 TPS) and read on the
    // physics thread. SIGNED seconds: sign = held direction, magnitude = continuous-hold time (0 on release,
    // one tick on a fresh press / direction flip, else accumulating). Packed into ONE @Volatile each so the
    // physics thread reads direction + duration atomically (no torn rising-edge read).
    @JsonIgnore @Volatile var turnHold = 0.0
    @JsonIgnore @Volatile var fwdHold = 0.0
    @JsonIgnore @Volatile var vertHold = 0.0
    // (N03)(halt) The same for the arrows' sway (signed, + to starboard) and for Halt (seconds held, never signed):
    // the Follow adrift clock and a replay's manual takeover read them as they read the others.
    @JsonIgnore @Volatile var swayHold = 0.0
    @JsonIgnore @Volatile var haltHold = 0.0
    @JsonIgnore private var turnHoldLastGameTick = -1L

    // Per-set cruise "intent" direction (physics thread): the sign of each latched set's influence -- seeded
    // from the engaging input, then tracked from the influence whenever it leaves the dead-zone (retained
    // inside it). Used as the reference for hold-OPPOSITE-to-cancel so a set latched with near-zero influence
    // is still cancellable. 0 when the set isn't latched.
    @JsonIgnore private var fwdIntentSign = 0
    @JsonIgnore private var vertIntentSign = 0
    @JsonIgnore private var turnIntentSign = 0

    // The release cut-off's braking episode (physics thread only, see applyPlayerControl). yawBrakeSign is the
    // spin direction being stopped, 0 when no stop is under way, and yawBrakeRate is the yaw deceleration fixed
    // when the stop began. yawCommandedLastTick tells a turn that was just let go from a ship sitting idle.
    @JsonIgnore private var yawBrakeSign = 0
    @JsonIgnore private var yawBrakeRate = 0.0
    @JsonIgnore private var yawCommandedLastTick = false

    // Sway, the Boats tab's third cruise row: the whole hull sliding sideways without turning, + to starboard
    // (right) and - to port (left), the way Space and V push it. The cruise set holds a speed in m/s like the
    // other sets. A boat only, and only while she makes less headway than her sway gate (see SwayTuning):
    // physTick ends the set the moment either stops being true. Persisted like the other sets.
    @JsonProperty("cruiseSway")
    private var cruiseSwayActive = false
    @JsonProperty("cruiseSwaySpeed")
    private var cruiseSwaySpeed = 0.0

    // The sideways speed actually asked for this tick. It eases toward the commanded speed at SWAY_RAMP, and
    // back to nothing when the sway ends, so a sway never kicks the hull. Physics thread only.
    @JsonIgnore private var swayNow = 0.0

    // The sideways speed commanded this tick, by the keys or the cruise set, 0 while nothing sways. While it is
    // not 0 the ship's turning and her speed ahead are cut (see SwayTuning). Physics thread only.
    @JsonIgnore private var swayCommand = 0.0

    // The cut on the speed ahead, eased in and out at SWAY_CUT_RATE rather than switched, so letting go of a
    // sway with the throttle held does not throw the whole speed back on at once. 1 = no cut. Physics thread.
    @JsonIgnore private var swaySpeedScale = 1.0

    // True while she can sway: a boat under her sway gate, or one already swaying. (N03) The Sway left and Sway right
    // keys (the arrows) sway her then, and Space and V climb and dive at any speed. Written on the physics thread; the
    // game thread reads it too, so the arrows build a hold (swayHold, updateInputHolds) only while they sway her.
    @JsonIgnore @Volatile private var swayKeys = false

    // (N03) True while a controller's D-pad up or down sways her (swayKeys, and the pad bit of the helm keys): the
    // vertical a pad sends is then a sway, as Space and V were before N03, until the controller pass. Physics thread.
    @JsonIgnore @Volatile private var padSway = false

    /**
     * (12-13) The held sway, wherever it came from: a controller's D-pad sway rides [vertHold], as the cruise
     * cancel reads it.
     */
    val swayHeld: Double get() = if (padSway) vertHold else swayHold

    /** (12-13) Space/V held, and not a controller's D-pad sway borrowing the vertical hold. */
    val climbHeld: Boolean get() = vertHold != 0.0 && !padSway

    // The sway set's intent direction and its hold-the-opposite-key-to-cancel tracker, like the other sets'.
    @JsonIgnore private var swayIntentSign = 0
    @JsonIgnore private val swayCancel = CancelState()

    /**
     * True while the ship makes less headway than her sway gate, or is already swaying, so the helm can offer
     * Sway. Whether she is a boat is checked on top (canSway, and the menu's own test).
     */
    @JsonIgnore @Volatile var swayAllowed = true
        private set

    // True while the ship is going astern, which swaps A and D the way a car's wheel works in reverse: hold A
    // and the stern swings to port. Physics thread only, see physTick.
    @JsonIgnore private var steerAstern = false

    // This ship's own turn handling from the helm's Turn pop-up -- see TurnTuning. TurnTuning.UNSET is the
    // category's config default, so a ship nobody has tuned handles exactly as the config says. Persisted
    // with the ship and copied onto every wheel aboard (ShipHelmBlockEntity.turnTuningCopy), so it outlives a
    // disassembly or a bottle: the wheel that assembles the next hull hands it back. Set on the game thread,
    // read by the physics.
    @JsonProperty("turnTopSpeed") @Volatile private var turnTopSpeed = TurnTuning.UNSET
    @JsonProperty("turnHoldTime") @Volatile private var turnHoldTime = TurnTuning.UNSET
    @JsonProperty("turnRampTime") @Volatile private var turnRampTime = TurnTuning.UNSET
    @JsonProperty("turnCutoff") @Volatile private var turnCutoff = TurnTuning.UNSET

    /** The four as one value, for the pop-up and the wheels' copies. No backing field, so not saved twice. */
    var turnTuning: TurnTuning
        get() = TurnTuning(turnTopSpeed, turnHoldTime, turnRampTime, turnCutoff)
        set(value) {
            turnTopSpeed = value.topSpeed
            turnHoldTime = value.holdTime
            turnRampTime = value.rampTime
            turnCutoff = value.cutoff
        }

    // This ship's own sway handling from the helm's Sway Handling pop-up -- see SwayTuning. Kept, saved and
    // carried across a disassembly exactly like the turn tuning above (ShipHelmBlockEntity.swayTuningCopy).
    @JsonProperty("swayGate") @Volatile private var swayGate = SwayTuning.UNSET
    @JsonProperty("swayTop") @Volatile private var swayTop = SwayTuning.UNSET
    @JsonProperty("swayTurnCut") @Volatile private var swayTurnCut = SwayTuning.UNSET
    @JsonProperty("swaySpeedCut") @Volatile private var swaySpeedCut = SwayTuning.UNSET

    /** The four as one value, for the pop-up and the wheels' copies. No backing field, so not saved twice. */
    var swayTuning: SwayTuning
        get() = SwayTuning(swayGate, swayTop, swayTurnCut, swaySpeedCut)
        set(value) {
            swayGate = value.gate
            swayTop = value.topSpeed
            swayTurnCut = value.turnCut
            swaySpeedCut = value.speedCut
        }

    // (speed) This ship's own speed handling from the helm's Speed Handling pop-up -- see SpeedTuning. Kept, saved and
    // carried across a disassembly exactly like the turn and sway tuning above (ShipHelmBlockEntity.speedTuningCopy).
    @JsonProperty("speedHold") @Volatile private var speedHold = SpeedTuning.UNSET
    @JsonProperty("speedRamp") @Volatile private var speedRamp = SpeedTuning.UNSET
    @JsonProperty("speedCutoff") @Volatile private var speedCutoff = SpeedTuning.UNSET
    @JsonProperty("speedBrake") @Volatile private var speedBrake = SpeedTuning.UNSET
    @JsonProperty("speedAstern") @Volatile private var speedAstern = SpeedTuning.UNSET
    @JsonProperty("speedHalt") @Volatile private var speedHalt = SpeedTuning.UNSET

    /** (speed) The six as one value, for the pop-up and the wheels' copies. No backing field, so not saved twice. */
    var speedTuning: SpeedTuning
        get() = SpeedTuning(speedHold, speedRamp, speedCutoff, speedBrake, speedAstern, speedHalt)
        set(value) {
            speedHold = value.hold
            speedRamp = value.ramp
            speedCutoff = value.cutoff
            speedBrake = value.brake
            speedAstern = value.astern
            speedHalt = value.halt
        }

    // (N36) This ship's own vertical handling from the helm's Climb Handling and Dive Handling pop-ups -- see
    // VerticalTuning: the Climb set while her balloons fly her, the Dive set under the depth hold. Kept, saved and
    // carried across a disassembly exactly like the speed tuning above, on every wheel aboard.
    @JsonProperty("climbTopUp") @Volatile private var climbTopUp = VerticalTuning.UNSET
    @JsonProperty("climbTopDown") @Volatile private var climbTopDown = VerticalTuning.UNSET
    @JsonProperty("climbRampUp") @Volatile private var climbRampUp = VerticalTuning.UNSET
    @JsonProperty("climbRampDown") @Volatile private var climbRampDown = VerticalTuning.UNSET
    @JsonProperty("climbStop") @Volatile private var climbStop = VerticalTuning.UNSET
    @JsonProperty("diveTopUp") @Volatile private var diveTopUp = VerticalTuning.UNSET
    @JsonProperty("diveTopDown") @Volatile private var diveTopDown = VerticalTuning.UNSET
    @JsonProperty("diveRampUp") @Volatile private var diveRampUp = VerticalTuning.UNSET
    @JsonProperty("diveRampDown") @Volatile private var diveRampDown = VerticalTuning.UNSET
    @JsonProperty("diveStop") @Volatile private var diveStop = VerticalTuning.UNSET

    /** (N36) The Climb set as one value, for the pop-up and the wheels' copies. No backing field: not saved twice. */
    var climbTuning: VerticalTuning
        get() = VerticalTuning(climbTopUp, climbTopDown, climbRampUp, climbRampDown, climbStop)
        set(value) {
            climbTopUp = value.topUp
            climbTopDown = value.topDown
            climbRampUp = value.rampUp
            climbRampDown = value.rampDown
            climbStop = value.stop
        }

    /** (N36) The Dive set as one value, the same way. */
    var diveTuning: VerticalTuning
        get() = VerticalTuning(diveTopUp, diveTopDown, diveRampUp, diveRampDown, diveStop)
        set(value) {
            diveTopUp = value.topUp
            diveTopDown = value.topDown
            diveRampUp = value.rampUp
            diveRampDown = value.rampDown
            diveStop = value.stop
        }

    // (0.1.4) Her handling mode as chosen at the helm, a HandlingMode ordinal; -1 for a ship nobody has chosen one for,
    // which reads Manual if she has any handling of her own set (so nothing tuned before this changes) and Default
    // otherwise. Saved, and carried on her wheels like the tunings above (ShipHelmBlockEntity.handlingModeCopy).
    @JsonProperty("handlingMode") @Volatile var handlingModeRaw = -1

    /** (0.1.4) The mode she handles by. A pirate always runs Dynamic (pirateDynamicHandling). See HandlingMode. */
    val handlingMode: HandlingMode
        get() {
            if (pirateHelms > 0 && EurekaConfig.SERVER.pirateDynamicHandling) return HandlingMode.DYNAMIC
            HandlingMode.of(handlingModeRaw)?.let { return it }
            return if (anyOwnHandling()) HandlingMode.MANUAL else HandlingMode.DEFAULT
        }

    /** Whether any of her own handling values is set, in any pop-up. */
    fun anyOwnHandling(): Boolean =
        doubleArrayOf(
            turnTopSpeed, turnHoldTime, turnRampTime, turnCutoff, swayGate, swayTop, swayTurnCut, swaySpeedCut,
            speedHold, speedRamp, speedCutoff, speedBrake, speedAstern, speedHalt,
            climbTopUp, climbTopDown, climbRampUp, climbRampDown, climbStop,
            diveTopUp, diveTopDown, diveRampUp, diveRampDown, diveStop
        ).any { it >= 0.0 }

    /**
     * (0.1.4) One of her own handling values as the resolution reads it: itself on Manual, unset (her default, or her
     * Dynamic value) on Default and Dynamic. Every read of an own value that decides how she handles goes through here;
     * the composite getters above do not, so the pop-ups and wheels still see -- and keep -- what she has stored.
     */
    private fun own(value: Double): Double = if (handlingMode == HandlingMode.MANUAL) value else -1.0

    // (0.1.4) Marine potions on her (EurekaPotions, ShipMarine): the game time each ship effect ends, 0 for none. Saved, so
    // an effect outlives a restart; an older save reads 0. A new dose keeps the later of the two ends. Game time is the
    // same in every dimension and only moves forward. Server thread only (her tick, the fire and freeze hooks), and
    // written straight into the fields by the save, so nothing may rely on a setter.
    @JsonProperty("marineThawUntil") var marineThawUntil = 0L
    @JsonProperty("marineFireUntil") var marineFireUntil = 0L

    // (0.1.4) Whether a lingering ship potion's cloud rides her (MarineClouds: her outline on the water and her trail)
    // for as long as that effect lasts. Set when one lands on her, cleared by ShipMarine's index once the effect has run
    // out. Saved with the ends above, so her cloud comes back after a restart; an older save reads false.
    @JsonProperty("marineThawCloud") var marineThawCloud = false
    @JsonProperty("marineFireCloud") var marineFireCloud = false

    // (0.1.4, owner 12-18) Marine Defense on her (ShipMarine.cannonSpare): when Cannon Resistance ends, its level (1 or 2,
    // read as 1 when an end is set with no level) and whether its lingering cloud rides her. An older save reads 0 / 0 /
    // false: none.
    @JsonProperty("marineDefenseUntil") var marineDefenseUntil = 0L
    @JsonProperty("marineDefenseLevel") var marineDefenseLevel = 0
    @JsonProperty("marineDefenseCloud") var marineDefenseCloud = false

    // (0.1.4) Whose ship she is (owner, 12-18): the player who last assembled her at a wheel -- a bottle's release and a
    // Shipwright's hull both come out through that assembly -- or who claimed her as a pirate prize. Only her owner can
    // mark or take her with a bottle (ShipBottle.notHers); null, a hull saved before owners or a pirate's, is anyone's,
    // and whoever bottles her becomes her owner when she comes out. The name is the last one seen, for a refusal while
    // the owner is offline. Saved as text; an older save reads null.
    @JsonProperty("ownerUuid") var ownerUuid: String? = null
    @JsonProperty("ownerName") var ownerName: String? = null

    /** (0.1.4) [ownerUuid] as a UUID, or null for none (or one that does not read). */
    fun ownerOrNull(): java.util.UUID? = ownerUuid?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }

    /** (0.1.4) Make [player] her owner. */
    fun ownedBy(player: Player) {
        ownerUuid = player.uuid.toString()
        ownerName = player.gameProfile.name
    }

    // (0.1.4) Her Dynamic handling as of the last server tick, or DynamicHandling.NONE when she is not on Dynamic.
    // Immutable and published whole: the physics reads it.
    @JsonIgnore @Volatile var dynamic: DynamicHandling = DynamicHandling.NONE
        private set

    /** Her Dynamic multipliers if she is on Dynamic, else none (all 1). */
    private fun dynamicNow(): DynamicHandling =
        if (handlingMode == HandlingMode.DYNAMIC) dynamic else DynamicHandling.NONE

    /** (0.1.4) Her Dynamic handling and her SpeedLaw, worked out again now: her mode has changed. Game thread. */
    fun refreshHandling() {
        refreshDynamic()
        speedLaw = resolveSpeedLaw()
    }

    /** (0.1.4) Work her Dynamic handling out from what she is now. Game thread (onServerTick). */
    // Worked out whatever her mode -- only Dynamic uses it (dynamicNow), but the helm shows the size it reads her as on
    // every mode, so a captain can see what Dynamic would make of her before choosing it.
    private fun refreshDynamic() {
        val c = cfg
        val engineCount = if (pooledEngines >= 0) pooledEngines else engines
        val mass = (if (pooledMass > 0.0) pooledMass else ship?.inertiaData?.mass) ?: 0.0
        val capTop = if (capAheadGoal.isNaN()) c.topSpeedCap else capAheadGoal
        val surplus = if (capTop > 0.0 && engineCount > 0 && mass > 0.0)
            throttleSpeed(c, 1.0, steadyEnginePower(c, engineCount, mass)) / capTop else Double.NaN
        // Her lift against what she needs: her balloons while they fly her, else her floaters.
        val vesselBalloons = if (pooledBalloonCount >= 0) pooledBalloonCount else balloons
        val vesselFloaters = if (pooledFloaterCount >= 0) pooledFloaterCount else floaters
        val vesselBlocks = if (pooledBlockCount >= 0) pooledBlockCount else assembledBlocks
        // (0.1.4) Afloat, her whole float -- her blocks and her floaters -- against what she needs at her measured waterline,
        // when she has been measured and is not leading an armada (whose pooled mass her own hull's volume does not float).
        // The vessel's float volume, gathered with her mass; her own before the first gather. Only for a hull with floaters,
        // as dynamicLiftInfluence says: one with none is not nudged.
        val volume = if (pooledFloatVolume.isNaN()) floatVolume else pooledFloatVolume
        val measured = volume > 0.0 && vesselFloaters > 0
        val fit = if (mass <= 0.0) null else if (activeProfile == ControlProfile.AIRSHIP && vesselBalloons > 0)
            BuoyancyMath.fitPercent(vesselBalloons, BuoyancyMath.recommendedBalloons(mass))
        else if (measured) BuoyancyMath.floatFitPercent(vesselFloaters, mass, volume)
        else if (vesselFloaters > 0) BuoyancyMath.fitPercent(vesselFloaters / 15, BuoyancyMath.recommendedFloaters(mass))
        else null
        dynamic = DynamicHandling.of(mass, vesselBlocks, surplus, fit)
    }

    // (speed) The six times she runs on, with the speeds they are timed against: her SpeedLaw, worked out whole on the
    // game thread every server tick (onServerTick, resolveSpeedLaw) and read whole by the physics and the helm, so
    // neither sees half of one tick's law and half of the next's. Null until it is first worked out (speedLawNow).
    @JsonIgnore @Volatile private var speedLaw: SpeedLaw? = null

    // (speed) The throttle law's state (getPlayerForwardVel). Physics thread, never saved: the speed she is commanded,
    // m/s, + ahead; the throttle (oldSpeed) it was last solved to, so a throttle written anywhere else is taken up
    // (NaN: none yet); whether it was last taken up while her engines made nothing (a load, an assembly), so it is
    // taken up again once they do; the way W or S was held last tick; whether this press has braked her, and how long
    // it has since waited at 0 for her way to die and for her astern delay; the speed a latched cruise holds her at,
    // m/s (NaN: none, or not yet taken), kept through a halt to come back to and through engines that sag or run dry;
    // whether a replay drove the hull since the law last ran, so it takes up the way she has on. Then the halt's:
    // whether H was down last tick; whether a halt ended by the pilot standing up still has to finish (haltStands);
    // and whether a closed loop (a typed speed, a Follow) is coming back from a halt, kept to her law until caught up.
    @JsonIgnore private var speedCmd = 0.0
    @JsonIgnore private var speedCmdThrottle = Double.NaN
    @JsonIgnore private var speedCmdUnpowered = false
    @JsonIgnore private var speedKeySign = 0
    @JsonIgnore private var speedBraked = false
    @JsonIgnore private var speedStopClock = 0.0
    @JsonIgnore private var speedAsternClock = 0.0
    @JsonIgnore private var cruiseHeld = Double.NaN
    @JsonIgnore private var speedServoed = false
    @JsonIgnore private var haltWas = false
    @JsonIgnore private var haltStands = false
    @JsonIgnore private var speedRecovering = false

    // (N05)(N15) Her hard speed caps, m/s (speedCaps, physTick): the ones she is heading for -- her category's, or the
    // server's for a misfit on land -- and the ones she runs on now, eased to those at SPEED_CAP_EASE so a hybrid
    // crossing the waterline (30 in the air, 25 afloat) glides from one to the other. NaN until her first tick.
    // Physics thread writes; the helm (Top Speed, a typed speed), the law (resolveSpeedLaw) and a replay read them.
    @JsonIgnore @Volatile var capAheadGoal = Double.NaN
        private set
    @JsonIgnore @Volatile var capAsternGoal = Double.NaN
        private set
    @JsonIgnore @Volatile var capAhead = Double.NaN
        private set
    @JsonIgnore @Volatile var capAstern = Double.NaN
        private set

    // (N08) The fastest she climbs now, m/s: CLIMB_CEILING, or the top speed her running engines give, whichever is
    // less (speedCaps). Then the rate the elevation law asks of her (m/s, + up), eased toward what Space and V ask
    // (easeClimb): (N36) on her Climb set's ramps while her balloons fly her, else the old law -- a climb at once, and
    // V's descent eased in, so the balloons give up their share of her weight gradually. Physics thread writes; a
    // replay (PathFollower) reads the climb cap.
    @JsonIgnore @Volatile var climbCapMps = CLIMB_CEILING
        private set
    @JsonIgnore private var climbEased = 0.0
    // (N36) The same under the depth hold, on her Dive set's ramps (easeDive), from still each time the hold starts.
    @JsonIgnore private var diveEased = 0.0
    // (N08)(D07) The climb Space commands of her now, m/s, before her climb cap: the base rate plus her balloons'
    // bonus at the lift she has (getPlayerUpwardVel's own sum; nothing with none aboard, a submarine or a bare hull).
    // A typed or routed climb maps onto it (climbRefMps). NaN until her first tick. Physics thread writes.
    @JsonIgnore @Volatile private var climbFullMps = Double.NaN
    // (N36) The same sum on the Climb set's numbers (climbPreset: the airship's, bar a hybrid on the water), the Climb
    // set's top climb before a top of her own and her climb cap (climbSetTopMps). NaN until her first tick.
    @JsonIgnore @Volatile private var climbSetFullMps = Double.NaN
    // (N36) The vertical set in force, for the game thread's typed climbs and routes (climbRefMps, descendRefMps):
    // VerticalTuning.DIVE under the depth hold, VerticalTuning.CLIMB while her balloons fly her, else CATEGORY_SET,
    // her category's numbers. Physics thread writes.
    @JsonIgnore @Volatile private var verticalSet = CATEGORY_SET
    // (N37) The share of the swell her hulls feel (SubWaves), eased toward a dive's in physTick, and the ships she gave
    // a share under 1, so each has the whole swell back once it is full again or the hull is no longer hers. Physics
    // thread only.
    @JsonIgnore private var subWaveScale = 1.0
    @JsonIgnore private var waveHeld = LongArray(4)
    @JsonIgnore private var waveHeldCount = 0
    // (N37 review) How long, in seconds, her hulls have had less than the whole swell: once it passes
    // SUB_WAVE_HOOK_CHECK_S, SubWaves.checkHook logs once if the mixin never ran. Physics thread only.
    @JsonIgnore private var waveSharedS = 0.0

    // (N16) A cruise parked at anchor: whether one is, and the speed it held, m/s (0 with no speed set latched).
    // Saved, so a relog at anchor keeps it. Then whether she is at anchor now, for a replay, which waits there
    // (PathFollower). Physics thread writes.
    @JsonProperty("cruiseParked")
    private var cruiseParked = false
    @JsonProperty("cruiseParkedSpeed")
    private var cruiseParkedMps = 0.0
    @JsonIgnore @Volatile var atAnchor = false
        private set

    // (0.1.5) Held in the ice of a Freeze round (ShipFreeze, on the game thread, which clears it too). Read by physTick
    // as an anchor down. Never saved: a ship saved in the ice wakes up free of it.
    @JsonIgnore @Volatile var frozenNow = false

    // (halt) Set on the game thread (updateInputHolds) when a halt ends because nobody sits at the helm any more -- the
    // pilot stood up -- and taken by the physics as the halt ends: no letting go of H, so she finishes it (haltStands).
    @JsonIgnore @Volatile private var haltSeatLost = false

    // (N03)(halt) The helm keys as the seated pilot's client last sent them (HelmKeyInput): the bits, and the game time
    // they hold until -- a lease, so a dropped packet, a crash or a dismount can never leave her halted or swaying.
    // Game thread.
    @JsonIgnore @Volatile var helmKeysIn = 0
    @JsonIgnore @Volatile var helmKeysUntil = -1L

    // (N03)(halt) What the helm keys say this game tick (updateInputHolds), for the physics: the arrows' sway, +1 to
    // starboard, -1 to port, 0 neither or both; and whether a controller's D-pad up or down is held, which then sways
    // her under her gate as Space and V did before N03 (padSway). The halt is haltHold, beside the other holds.
    @JsonIgnore @Volatile private var swayKeyAxis = 0
    @JsonIgnore @Volatile private var padVertical = false

    private data class ControlData(
        val seatInDirection: Direction,
        var forwardImpulse: Float = 0.0f,
        var leftImpulse: Float = 0.0f,
        var upImpulse: Float = 0.0f,
        var sprintOn: Boolean = false
    ) {
        companion object {
            fun create(player: SeatedControllingPlayer): ControlData {
                return ControlData(
                    player.seatInDirection,
                    player.forwardImpulse,
                    player.leftImpulse,
                    player.upImpulse,
                    player.sprintOn
                )
            }
        }
    }

    /**
     * A hull held between losing her wheel and beginning to die (N27): on her own float ([holdBuoyantFactor]),
     * righted by the gyro her healthy ticks run, and on the water settled by [founderDip], so the hold reads as a
     * ship in trouble rather than one at anchor. Out of the water, or with no float of her own to settle on (a
     * floatless airship with her keel in the sea, a hybrid her balloons were flying, a dived submarine), her weight
     * is cancelled with a little damping instead, so she hangs where she was. Physics thread.
     * (N19/N20 review) [physLevel] reaches the hulls bound to her, which a hull V had lowered floats back up with her
     * (floatMembers).
     */
    private fun holdAfloat(physShip: PhysShip, physLevel: PhysLevel) {
        val float = if (holdBuoyantFactor > 0.0) holdBuoyantFactor else reloadFloat(physShip)
        // The dip eases in at a fixed rate from wherever it stands, so one that arrives late (a raider shot below her
        // line gets her conquest hold up to a second and a half into this one) still takes DIP_RAMP_SECONDS, rather
        // than landing as a step of what a clock started with the hold had already run (12-08 review).
        val dip = if (holdThisSession) founderDip else 0.0
        founderDipNow = min(dip, founderDipNow + dip * PHYS_DT / DIP_RAMP_SECONDS)
        // (N19/N20 review) Lowered by V on the water when her wheel went: she first floats back up to her own draft, as
        // letting go of V does (sinkDepthMult relaxing over SINK_RISE_S), and the hold takes its mark only at the top
        // of that rise, so it never keeps her at the depth V had her at. A plain boat hangs there, not lower, too.
        val lowered = sinkDepthMult > 1.0
        if (founderInWater && lowered) sinkDepthMult = 1.0 + (sinkDepthMult - 1.0) * SINK_RISE_DECAY
        val rising = founderInWater && sinkDepthMult > 1.0 &&
            (sinkDepthMult > SINK_HOLD_MULT || physShip.velocity.y() > SINK_HOLD_RISE_MPS)
        if (!rising) sinkDepthMult = 1.0
        // (N19/N20 review) Her formation was lowered with her (her healthy ticks give all its hulls one factor), and
        // helmless she is the only one who writes theirs: they rise with her on the same factor, and are left on her
        // float, where they were before V, once she has risen. Only while there is lowering to undo, so the hold's
        // own trim below stays hers, as it always was.
        if (lowered) floatMembers(physLevel, float / sinkDepthMult)
        if (rising) {
            physShip.buoyantFactor = float / sinkDepthMult
            founderSinkFrom = physShip.buoyantFactor
        } else if (founderInWater && float > 1.0) {
            val y = physShip.transform.positionInWorld.y()
            val capture = founderHoldY.isNaN()
            if (capture) founderHoldY = y
            // Her float trimmed in proportion to how far she rides above a mark eased down by the dip, plus a slow
            // clamped integral that finishes what the proportional part leaves short (98-99% of B16 on the shipped
            // hulls), damped by her rise in plain factor units: as a share of her float, a high float was
            // overcorrected every tick and chattered (12-08 review). The integral is saved, and reset only as her
            // wheel goes or comes back, so a hold resumed after a reload carries on from its trim rather than her
            // whole float. Depth is bought with buoyancy, never forced. With no dip (a player's ship) it holds her
            // where she floated.
            val above = y - (founderHoldY - founderDipNow)
            founderTrimI = (founderTrimI + DIP_INTEGRAL * above * PHYS_DT).coerceIn(-DIP_INTEGRAL_CAP, DIP_INTEGRAL_CAP)
            val factor = float * (1.0 - DIP_STIFFNESS * above - founderTrimI) - DIP_DAMPING * physShip.velocity.y()
            // Never above her float; never below a fifth of it, nor below neutral where that is lower.
            physShip.buoyantFactor = factor.coerceIn(min(float * DIP_MIN_FACTOR, 1.0), float)
            // What a release drains from: a quarter-second average of the hold's factor, never one tick's.
            founderSinkFrom = if (capture) {
                physShip.buoyantFactor
            } else {
                founderSinkFrom + (physShip.buoyantFactor - founderSinkFrom) * SINK_FROM_BLEND
            }
        } else {
            // In the water no lift on top of the cancelled weight, or a floatless hull at neutral would rise at up
            // to a full g. A release drains from her own float, as a falling hull always has.
            physShip.buoyantFactor = if (founderInWater) 0.0 else float
            physShip.applyInvariantForce(
                Vector3d(0.0, (-GRAVITY - physShip.velocity.y() * HOLD_DAMP) * physShip.mass, 0.0)
            )
            founderSinkFrom = float
        }
        // Upright through it, as at the helm: the righting torque alone, no brakes, so she drifts on as she was.
        armadaBody.clear()
        armadaBody.add(physShip)
        armadaBody.build()
        stabilize(armadaBody, cfg, linear = false, yaw = false)
    }

    /**
     * Her float factor recounted from her own floaters, for a hold entered by a reload before any healthy tick
     * could record it (balloons' flight-off float and an armada's pooled floaters are left out). The healthy tick's
     * own floater formula, floater boost and all (12-08 request).
     */
    private fun reloadFloat(physShip: PhysShip): Double =
        1.0 + BuoyancyMath.floaterFactor(floaters, max(1.0, physShip.mass))

    /**
     * (N19/N20 review) Gives every hull bound to her the buoyant factor [factor], as her healthy ticks do (one factor
     * for the formation), for the hold, which has no healthy tick to do it. A static (anchored) hull is left out, as
     * there. Physics thread.
     */
    private fun floatMembers(physLevel: PhysLevel, factor: Double) {
        val armada = ship?.let { ArmadaShipControl.get(it) } ?: return
        for (childId in armada.childShips.keys) {
            val childPhys = physLevel.getShipById(childId) ?: continue
            if (!childPhys.isStatic) childPhys.buoyantFactor = factor
        }
    }

    // Tracks a "hold the opposite input to cancel" gesture for one cruise set (physics-thread only). It arms
    // at the hold's RISING EDGE iff the held direction opposes the set's current influence sign -- captured
    // there so a mid-hold sign flip (the influence crossing zero as it's driven down) doesn't disarm it -- and
    // reports a cancel once that continuous hold reaches the set's duration.
    private class CancelState {
        private var prevHold = 0.0
        private var armed = false

        fun reset() {
            prevHold = 0.0
            armed = false
        }

        fun update(held: Double, heldSign: Int, infSign: Int, duration: Double): Boolean {
            val freshHold = held > 0.0 && (prevHold <= 0.0 || held < prevHold)
            if (freshHold) armed = heldSign != 0 && infSign != 0 && heldSign != infSign
            if (held <= 0.0) armed = false
            prevHold = held
            return armed && held >= duration
        }
    }

    @OptIn(VsBeta::class)
    override fun physTick(physShip: PhysShip, physLevel: PhysLevel) {
        // Before every early return below: this counts the physics rate itself, which is a property of the
        // server and not of whether this particular hull has anything to do this tick. [estimateTopSpeed]
        // needs it to work out how fast engines burn their heat off.
        physTickCount++
        physSeq++
        // A hull too far gone stands down exactly as a helmless one does: no forces, no gyro, plain physics
        // and fluid drag. Everything is behind this return, so recovery is free too -- repair her back over
        // the line and the very next tick stabilizes and answers the wheel. See ShipIntegrity.
        damageIntegrity = ShipIntegrity.integrityPercent(this)
        if (helms < 1 || ShipIntegrity.freefall(damageIntegrity, pirateHelms > 0)) {
            // Enable fluid drag if all the helms have been destroyed
            physShip.doFluidDrag = true
            // The foundering. A helm-less hull is dying, not parked. While a hold is coming or running (a
            // pirate's conquest window, a player's grace; see the pending window below) she keeps what she
            // floated on. Once it lapses, or with no hold at all, the ramp drains her buoyant factor from there
            // (from plain neutral when nothing held her) to nothing over the configured seconds, once she is in
            // water (ShipFoundering's game-thread probes feed the flag). Displacement alone can float a wooden
            // hull at ANY buoyant factor, so the drained share of gravity is also applied as plain downforce:
            // past the ramp, the sea wins. Fluid drag above is what keeps the descent a foundering rather than
            // a plunge. Recovery stays free -- a helm placed anywhere in this puts the next tick back in the main
            // body, which resets the ramp and answers the wheel, at the surface or on the seabed alike.
            // The moments between the wheel going and the game thread's verdict are held as well: the pirate
            // manager opens a conquest hold half a second later, ShipFoundering a player's grace within a second.
            // Ragdolled in that gap, a hull lost her floaters' lift at once and a top-heavy one rolled over before
            // any hold began (N27). Not for a hull shot down (she has had her window), nor an armada child.
            if (wasHealthy) {
                // The wheel has just gone, or a raider has just been shot below her line with her wheel still
                // aboard for the second ShipFoundering takes to strike it (ragdolled in that second she plunged
                // and bounced). A reload into this branch is not that moment, so it arms nothing. The window is
                // armed only where a hold is coming -- a pirate, or a player's lost wheel with grace on -- so a
                // disabled grace still drops her at once, as it promises. ShipFoundering's water probe is up to a
                // second away, so until it runs the helm's last keel sample says whether she is afloat.
                wasHealthy = false
                val child = ship?.let { ArmadaShipControl.get(it)?.isChild } == true
                // A raider below her line with her wheel aboard only if that wheel is about to be struck: with
                // damageFreefallBreaksHelm off nothing follows, and she must not be held for nothing then sunk.
                pendingArmed = !wrecked && !child && (
                    (lastHealthyPirate && (helms < 1 || EurekaConfig.SERVER.damageFreefallBreaksHelm)) ||
                        (helms < 1 && EurekaConfig.SERVER.helmlessGraceEnabled)
                    )
                founderPending = 0.0
                holdThisSession = true
                founderDipNow = 0.0
                founderTrimI = 0.0
                // Only where a hold will read it: ShipFoundering never probes an armada child, so a seeded flag
                // would stay true on her for good, and her sink branch would drain and press her down forever.
                if (pendingArmed) founderInWater = keelInWater
            }
            // A no-hold verdict inside the window (a hull shot down, or a prize nobody boarded under the
            // boarder-only setting) marks her wrecked, which ends it there. Not for a raider: her wheel's strike can
            // latch the wreck by the players' line, yet conquer() holds every loaded prize half a second later.
            // Never a hold on an armada child (12-08 review): she is her lead's to carry. A hold set on her before she
            // was bound (a player's grace, then /armada bind to tow her) cancelled her whole weight under the lead's
            // float for as long as she stayed bound, a player's ship for good. ShipFoundering drops the flag on its
            // next pass unless the pirate manager is holding her; until then, and for a prize, it is ignored here
            // wherever she can be told for a child (her ship is known once a wheel of hers has ticked this session).
            val boundChild = (founderHold || pendingArmed) && ship?.let { ArmadaShipControl.get(it)?.isChild } == true
            val held = founderHold && !boundChild
            val pending = pendingArmed && !boundChild && !founderNoHold && (!wrecked || lastHealthyPirate) &&
                !founderHold && founderRamp == 0.0 && founderPending < PENDING_SECONDS
            if (held || pending) {
                // The conquest window, or a player's grace: leaderless, not yet dying (holdAfloat). The break
                // only starts the clock -- the sea collects when the hold lapses.
                // A hold, once it comes, spends the pending time, so when it lapses she goes straight down.
                founderPending = if (held) PENDING_SECONDS else founderPending + PHYS_DT
                // A hold that begins after a drain had started clears it, so its lapse does not step her down.
                if (held) founderRamp = 0.0
                // (N19/N20 review) With the physics level, for the hulls bound to her (floatMembers).
                holdAfloat(physShip, physLevel)
            } else {
                // (0.1.4) The splash: a falling founder has just met water (ShipFoundering's per-tick probe). Her drain goes
                // straight to the end, so she never bobs back up on her own wood, and her descent is cut over SPLASH_TICKS
                // (the D06 pattern, on the vertical alone: 15 ticks leave 10%). From there she sinks under the same
                // drained factor, downforce and fluid drag as any foundering boat, so her sinking speed is a boat's.
                if (founderSplash) {
                    founderSplash = false
                    founderRamp = 1.0
                    founderSplashLeft = SPLASH_TICKS
                }
                if (founderSplashLeft > 0) {
                    founderSplashLeft--
                    physShip.applyInvariantForce(
                        Vector3d(0.0, -min(physShip.velocity.y(), 0.0) * physShip.mass * SPLASH_STEP / PHYS_DT, 0.0)
                    )
                }
                if (founderInWater) {
                    founderRamp = min(
                        1.0,
                        founderRamp + PHYS_DT / max(1.0, EurekaConfig.SERVER.helmlessBuoyancyLossSeconds)
                    )
                }
                // Drained from what she was floating on as the hold let go, so a released prize goes down from
                // where she rode rather than first bobbing up on a fresh factor. A hull shot down (a player's) goes
                // from neutral, as she always has, whatever the moments before the verdict held her on.
                // Never from above neutral out of the water: a prize held in the air, or read as in it, meets the sea
                // on her own wood, as a falling hull always has.
                if (!founderInWater) founderSinkFrom = min(founderSinkFrom, 1.0)
                val sinkFrom = if (founderNoHold || (wrecked && !lastHealthyPirate)) 1.0 else founderSinkFrom
                physShip.buoyantFactor = sinkFrom * (1.0 - founderRamp)
                if (founderRamp > 0.0) {
                    physShip.applyInvariantForce(
                        Vector3d(0.0, GRAVITY * physShip.mass * founderRamp * SINK_PUSH, 0.0)
                    )
                }
            }
            // Falling is not settling; the readout suffix would just be noise under a ship in freefall.
            damageSinkApplied = 0.0
            // The dive does not outlive the fall either. Left set, a wheel put back on a hull that sank on the way
            // sprang her to the depth she held when it went. Back under the law she latches afresh where she lies,
            // as after a reload.
            diveLatched = false
            holdEngaged = false
            holdTargetY = null
            // (N38)(N36) Her submarine state goes too, and her eased climb and dive rates (a stop of her own must not
            // ease a stale climb off once she is mended), and (N37) her hulls feel the whole swell again.
            subDived = false
            climbEased = 0.0
            diveEased = 0.0
            releaseSubWaves()
            // A cruise does NOT survive the fall. Cruise state is persistent by design -- it is meant to
            // outlive a relog and pick the course back up -- and that is exactly wrong here: mend a ship
            // that went down under orders and she would come back to life already under way, on a heading
            // set before whatever wrecked her. So the orders die with the fall, and a repaired ship waits
            // for her captain. The `if` is what makes this happen once per fall rather than every tick of
            // one: after the first, isCruising is false. See the anchor path below, which reads the same.
            if (isCruising) {
                val sets = automatedSets()
                isCruising = false
                clearCruiseLatches()
                showCruiseStatus(sets)
            }
            return
        }
        // A ship with a wheel is not foundering: the ramp re-arms fresh for the NEXT helm loss, which is
        // also what makes slapping a helm on a sinking hull a full recovery rather than a stay of execution.
        // The conquest hold clears the same way -- a claimed ship needs nothing from anyone.
        if (founderRamp != 0.0) founderRamp = 0.0
        if (founderHold) founderHold = false
        wasHealthy = true
        lastHealthyPirate = pirateHelms > 0
        pendingArmed = false
        holdThisSession = false
        founderPending = 0.0
        founderHoldY = Double.NaN
        founderDipNow = 0.0
        founderTrimI = 0.0
        founderSinkFrom = 1.0
        // Nothing probes a hull with a wheel, so her saved water flag must not outlive the dying it was for: an
        // armada child carrying one from an old hold was drained and pressed down for good (12-08 review). The next
        // wheel loss seeds it afresh. Her grace is hers again, too.
        founderInWater = false
        graceSpent = false
        // (0.1.4) And any splash still pending or running: a wheel set on a hull the instant she hit the water owes it nothing.
        founderSplash = false
        founderSplashLeft = 0
        // A claimed prize keeps no dip: the pirate manager sets it only while a hold runs.
        founderDip = 0.0
        founderNoHold = false

        // Disable fluid drag when helms are present, because it makes ships hard to drive. Per-category, and
        // this runs BEFORE the category is re-derived below, so it is one tick stale -- which costs nothing:
        // it is a boolean that only changes when a hybrid crosses the waterline, and the categories that
        // could differ on it are a tick late either way.
        physShip.doFluidDrag = cfg.doFluidDrag

        val ship = ship ?: return
        val armada = ArmadaShipControl.get(ship)

        // A welded child does NOT run its own control law. Its parent computes for the armada as ONE body and
        // applies this ship's share directly (see ArmadaBody), which is the only way the numbers can come out
        // right: every term here is sized from one hull's mass, inertia and block counts, so two instances
        // driving two rigidly welded bodies produce a result neither of them modelled. That is what pinned the
        // armada's heading, sank the child's side, and yawed the whole formation the moment the pilot stood up.
        if (armada != null && armada.isChild && armada.parentShip != null) {
            physShip.isStatic = armadaAnchored(armada.parentShip!!)
            // (CP5 review) Her own descent goes too, last tick's and the remembered one: the lead flies her now,
            // climbs she never sees included, and a V from before she was bound must not land her once she is let
            // go. So does her land mode, which now holds itself over (see physTick): let go, she takes it up again
            // from a fresh ground sample, not from the tick she was bound on.
            pilotDescentArmed = false
            lastPilotDescent = false
            landMode = false
            // (N20) And her own V on the water: the lead lowers the formation now, and let go she floats as built.
            lastPilotSink = false
            sinkDepthMult = 1.0
            // And her own dive: the lead holds the formation's depth now. Let go, she latches afresh from where she
            // is, not on the depth she was bound at.
            diveLatched = false
            holdEngaged = false
            holdTargetY = null
            // (N38)(N36) Her submarine state and eased climb and dive rates too (let go, she starts from still), and
            // (N37) any share of the swell she gave as a lead goes back: her lead gives her hers now.
            subDived = false
            climbEased = 0.0
            diveEased = 0.0
            releaseSubWaves()
            // (N19/N20 review) Her own Flight Off box lets go of her while she is bound (the lead's box decides), and
            // so does the flight-off it held: let go, it takes hold again only once she is afloat or resting on the
            // ground, so released in the air she keeps her flight and is not dropped. She may untick it meanwhile.
            // Her rest on the ground is counted afresh once she is let go, from a fresh ground sample, not from before
            // she was bound, and so is her time in the air.
            if (flightLockHeld) {
                flightLockHeld = false
                flightOff = false
            }
            flightLockGroundTime = 0.0
            flightLockAirTime = 0.0
            // (N19/N20 review) At anchor she is static, and her lead leaves a static hull out of the formation, so
            // never clears her sink reads: she clears them herself (raising the anchor gives them back to the lead).
            if (physShip.isStatic) {
                freeboardWanted = false
                // (N38) And her keel depth for a submarine's sake.
                depthWanted = false
            }
            return
        }

        // Gather the armada this ship leads as a single rigid body -- just this ship when nothing is bound to
        // it, in which case everything below is exactly the stock single-ship control law. The parent goes in
        // FIRST: it is the body's lead, so the armada steers, points and rights itself as the parent would.
        //
        // Block counts pool the same way the physics does. In one assembled Eureka ship it makes no difference
        // where the balloons sit; an armada is meant to be one vessel, so an over-ballooned parent carries an
        // under-ballooned child rather than each hull holding up only itself. Left un-pooled, each ship lifted
        // min(its own capacity, its own weight) -- not its share of the armada -- and the mismatch was a
        // standing roll the parent's own righting torque was far too small to clear.
        val body = armadaBody
        body.clear()
        body.add(physShip)
        armadaMembers.clear()

        var pooledBalloons = balloons
        var pooledFloaters = floaters
        var pooledKeelInWater = keelInWater
        // (N19/N20 review) ORed too: a hull of the vessel afloat on her own keel puts the vessel afloat, for her
        // Flight Off box (lockReady), whichever hull rides with her keel in the water.
        var pooledCentreWet = keelCentreWet
        // ANDed, not ORed, unlike the others: "the vessel is under water" has to mean EVERY hull of it is.
        var pooledFullySubmerged = fullySubmerged
        // ORed: one dry compartment anywhere in the formation is somewhere to breathe -- a submarine's (S15 box): a
        // hull her helm's Submarine box marked at assembly, with a dry interior ([diveCapable]). So the formation
        // dives if any hull of it is a submarine, lead or child. Any other dry hold keeps her crew dry and no more:
        // she floats, and V does what it does on any boat. A hull saved before the box is no submarine.
        var pooledPressureHull = diveCapable
        // (S15 box) The same for the helm (vesselDiveCapable), but over every child with a control, anchored ones
        // too: see the loop.
        var helmDiveCapable = diveCapable
        var pooledLiquidOverlap = physShip.liquidOverlap
        var pooledAnchorsActive = anchorsActive
        // (0.1.4) The vessel's float volume: every member the body takes, or -1 once one of them is unmeasured.
        var pooledVolume = if (floatVolume > 0.0) floatVolume else -1.0

        armada?.childShips?.forEach { (childId, childShip) ->
            val childControl = childShip.getAttachment(EurekaShipControl::class.java)

            // Anchors pool FIRST, before anything can drop a member from the rest of the gather: an anchor makes
            // its ship static, and a static member is exactly what the body below has to leave out. Read any
            // later and an anchored child would fall out of the gather, the armada would decide it wasn't
            // anchored, the child would go free, and the two would flip states against each other every tick.
            if (childControl != null) pooledAnchorsActive += childControl.anchorsActive
            // (S15 box) The helm's dive flag pools here too, ahead of the static skip below: at anchor every child
            // is static, and a plain lead's Submarine tab must not go dim while her submarine child rides at anchor
            // with her. The dive itself pools below (pooledPressureHull), from the members the body takes, as it did.
            if (childControl?.diveCapable == true) helmDiveCapable = true

            val childPhys = physLevel.getShipById(childId) ?: return@forEach
            // Never include a static member: PhysShip.applyQueuedForces skips those, so its share would pile up
            // in a queue that is never drained instead of being applied or dropped.
            if (childPhys.isStatic) return@forEach

            // Into the body regardless of what it still has aboard: it is welded on, so its mass and inertia
            // are part of the armada whether or not it can contribute anything. A child stripped of its last
            // Eureka block drops its attachment, and leaving it out here would make it dead weight hanging off
            // one side -- which is exactly the off-centre load this whole design exists to avoid.
            body.add(childPhys)
            val childVolume = childControl?.floatVolume ?: -1.0
            pooledVolume = if (pooledVolume > 0.0 && childVolume > 0.0) pooledVolume + childVolume else -1.0

            if (childControl == null) return@forEach
            armadaMembers.add(childControl)
            pooledBalloons += childControl.balloons
            pooledFloaters += childControl.floaters
            pooledKeelInWater = pooledKeelInWater || childControl.keelInWater
            // (N19/N20 review) Afloat on her own keel, for the vessel's Flight Off box (pooledCentreWet).
            pooledCentreWet = pooledCentreWet || childControl.keelCentreWet
            pooledFullySubmerged = pooledFullySubmerged && childControl.fullySubmerged
            pooledPressureHull = pooledPressureHull || childControl.diveCapable
            pooledLiquidOverlap = max(pooledLiquidOverlap, childPhys.liquidOverlap)
        }
        body.build()

        // What the vessel actually is, published for the game thread -- see [estimateTopSpeed]. The engines
        // and the mass have to be read off the SAME body the thrust is applied to, and until this was
        // gathered they weren't: a parent advertised its own engines against its own mass while the physics
        // divided the armada's pooled power across the armada's combined weight. A tug carrying a heavy
        // consort could therefore offer a top speed of twenty and hold three, with the helm insisting the
        // number had been accepted -- because it had, and the ship simply could not make it.
        var totalEngines = engines
        for (member in armadaMembers) totalEngines += member.engines
        pooledEngines = totalEngines
        pooledMass = body.mass
        pooledFloatVolume = pooledVolume
        pooledBalloonCount = pooledBalloons
        pooledFloaterCount = pooledFloaters
        var totalBlocks = assembledBlocks
        for (member in armadaMembers) totalBlocks += member.assembledBlocks
        pooledBlockCount = totalBlocks

        // Anchors hold the VESSEL, so one dropped anywhere in the armada holds all of it -- see [armadaAnchored].
        // (0.1.5) So does the ice of a Freeze round (ShipFreeze), which marks every hull of hers.
        val frozen = frozenNow
        val armadaAnchored = pooledAnchorsActive > 0 || frozen

        val mass = body.mass
        val omega: Vector3dc = body.angularVelocity
        val vel: Vector3dc = body.velocity

        // Water contact, pooled: any hull of the armada in the water puts the whole vessel in the water.
        // keelInWater is sampled game-side from real blocks, so it sees rivers, lakes and man-made water at
        // any altitude; VS2's liquidOverlap is the submerged fraction against the dimension's flat sea-level
        // plane, so it only sees the ocean. Either counts. Hysteresis: it takes waterAltitudeHoldMinOverlap
        // to become wet but a FULL clear of the water to become dry again.
        //
        // waterAltitudeHoldMinOverlap is read GLOBALLY here and nowhere else -- it is what decides the
        // CATEGORY, and the category decides which preset to read, so taking it per-category would be
        // circular. It answers "is this vessel in the water", a fact about the world rather than handling.
        val inWater = pooledKeelInWater || pooledLiquidOverlap > EurekaConfig.SERVER.waterAltitudeHoldMinOverlap
        val stillInWater = pooledKeelInWater || pooledLiquidOverlap > 0.0

        // What kind of vessel this is. Everything below reads its handling off `cfg`, so this has to be
        // settled before the first `cfg.` read (the balloon/engine cap immediately after). Classified from
        // the POOLED counts, so a welded armada is one vessel of one category rather than a flagship
        // disagreeing with its consorts.
        //
        // (N38) Where she is decides it, on the hysteresis above (vesselWet): a ship with balloons is a boat while
        // she touches water, a balloons-only hull too, and an airship once she is clear of it; a ship without
        // balloons is a boat. A ship that never meets the water, or never leaves it, never switches, so there is
        // nothing to chatter.
        //
        // A vessel entirely under water WITH a pressure hull is a submarine; one without is merely sinking and
        // stays whatever it was. (N38) She stays a submarine until a share of her is out of the water (subDived,
        // below), which is what hands a surfacing sub back to its floaters.
        isHybrid = pooledBalloons > 0 && pooledFloaters > 0
        // (S15 box) A hybrid is not ruled out: her Submarine box decides, as for any hull (owner, 12-08). Unticked,
        // the default, she is no submarine and V lands her on the water (D06); ticked, she dives like any submarine,
        // and V from the air dives her on touching the water rather than landing her.
        vesselSubmerged = pooledFullySubmerged
        // (S15 box) And whether she dives, for the helm: a lead's tab and sway note read the formation, not her hull.
        vesselDiveCapable = helmDiveCapable
        vesselWet = inWater || (vesselWet && stillInWater)
        // (N38) A submarine: she becomes one once the whole vessel is under water (pooled fullySubmerged), and stays
        // one while she is in the water until submarineSurfaceShare of some hull's height is out of it
        // (underSurfaceShare), so a periscope or a low conning tower above the surface leaves her one, holding her
        // depth with the keys let go. Each hull's keel depth is read for it while the vessel dives (depthWanted,
        // ShipHelmBlockEntity).
        subDived = pooledPressureHull && (pooledFullySubmerged || (subDived && stillInWater && underSurfaceShare()))
        depthWanted = pooledPressureHull
        for (member in armadaMembers) member.depthWanted = pooledPressureHull
        // Flight off. A hybrid her pilot brings down into the water -- V, or a descent the cruise holds -- stops
        // flying the moment her hull is in, and stays a boat whatever the water does under her, a river dropping
        // away included, until she is ordered to climb: Space once she has the headway for it to be a climb
        // rather than a sway, or any climb the cruise, a route or a followed ship asks for. Last tick's orders, so
        // the one that brought her in is the descent she made as an airship, before the sway gate turned V to sway.
        val flightWasOff = flightOff
        // Or she was let out of a bottle onto water or ice, and starts that way (startAsBoat).
        // (D06) That is no landing, so it takes no splash.
        val bottleStart = boatStartPending
        if (boatStartPending) {
            boatStartPending = false
            flightOff = true
        }
        // (D06) The pilot's descent is remembered until a climb (pilotDescentArmed), so a slow touchdown lands her
        // even when V was let go a moment before the keel sample read wet. Not once a route or a followed ship flies
        // her: their vertical is a servo, and a tap of V before one took over must not land her where it dips.
        if (pathFollowing || pathServo != null) pilotDescentArmed = false
        // (N19) Her Flight Off box, ticked with a balloon aboard the vessel (the lead's box decides for a formation):
        // flight off, ahead of everything below, so no climb -- Space, the cruise, a route, a followed ship -- lifts
        // her. A pure airship takes it too, the one way she ever has her flight off.
        // (N19/N20 review) But only while it holds (flightLockHeld): it takes hold where she is ready (lockReady) --
        // a hull of hers afloat on her own keel (keelCentreWet), resting still on the ground for FLIGHT_LOCK_SETTLE_S,
        // or let out of a bottle onto water or ice -- and ticked anywhere else it waits, her flight hers until then,
        // so it never turns her flight off in the air.
        flightLockBalloons = pooledBalloons > 0
        val restingOnGround = groundDistance in 0..1 && abs(vel.y()) < FLIGHT_LOCK_STILL_MPS &&
            hypot(vel.x(), vel.z()) < FLIGHT_LOCK_STILL_MPS
        flightLockGroundTime = if (restingOnGround) flightLockGroundTime + PHYS_DT else 0.0
        val lockReady = pooledCentreWet || bottleStart || flightLockGroundTime >= FLIGHT_LOCK_SETTLE_S
        // (N19/N20 review) Held, it lets go once she is plainly in the air for FLIGHT_LOCK_RELEASE_S: no hull of hers
        // touching water, no ground within FLIGHT_LOCK_AIR_GROUND blocks under her centre (or none read), and falling
        // -- driven off a quay or a cliff, or the water gone from under her. The flight-off it held goes with it, so
        // her flight takes her (a pure airship's hover hold, a hybrid's balloons) rather than her falling as a boat,
        // and ticked, it waits until she is ready again. Over a waterfall she is touching water, so it holds; at rest
        // on rough ground, or just loaded before her first ground sample, she is not falling.
        val plainlyAirborne = !stillInWater && (groundDistance < 0 || groundDistance > FLIGHT_LOCK_AIR_GROUND) &&
            vel.y() < -FLIGHT_LOCK_STILL_MPS
        flightLockAirTime = if (flightLockHeld && plainlyAirborne) flightLockAirTime + PHYS_DT else 0.0
        if (flightLockAirTime >= FLIGHT_LOCK_RELEASE_S) {
            flightLockHeld = false
            flightOff = false
            flightLockAirTime = 0.0
        }
        flightLockHeld = flightLock && pooledBalloons > 0 && (flightLockHeld || lockReady)
        val flightLocked = flightLockHeld
        flightOff = when {
            flightLocked -> true
            !isHybrid -> false
            flightOff -> lastUpImpulse <= 0.0f
            else -> inWater && (lastPilotDescent || pilotDescentArmed)
        }
        // (CP5 review) Nor while she is no hybrid: here as well as in the arm's own update below, which an anchored
        // or replaying ship returns before.
        if (flightOff || !isHybrid) pilotDescentArmed = false
        if (flightOff && !flightWasOff) clearCruiseVertical()
        // (N19) What the Flight Off box may do now: be ticked only on the water, with her flight already off, or at
        // rest on the ground -- the helm's centre-column sample reads her keel within a block of it, and she has been
        // still, across as well as up and down, for FLIGHT_LOCK_SETTLE_S, longer than that 1 s sample can be stale, so
        // it was read where she is. Never in the air, so ticking it never drops her (A6, 12-07): an airship skimming
        // the ground under way, or crossing a cliff's edge, waits until she has stopped. Unticking is always allowed.
        // (N19/N20 review) On the water means a hull of hers afloat on her own keel (lockReady, above), not any wet
        // cell of the formation's AABB. Ticked with a hybrid's flight already off on her way down, it waits until she
        // is down.
        flightLockReady = pooledBalloons > 0 && (lockReady || flightOff)
        // (D06) Touchdown: flight off this tick and an airship the last, so only a landing from the air takes the
        // splash below -- not a wet hybrid pressing V with headway, nor a bottle's start.
        // (N19) Nor the Flight Off box being ticked on land, where a hybrid is still an airship: that is no landing.
        // (N19/N20 review) On the water it is: a lock that waited in the air takes hold the tick she comes down on it,
        // and she takes the splash then, as any hybrid landing does.
        val touchedDown = isHybrid && flightOff && !flightWasOff && !bottleStart && !(flightLocked && !inWater) &&
            activeProfile == ControlProfile.AIRSHIP
        // (N19) Locked out of the air, a pure airship is the boat her balloons float (A6: she handles like a boat);
        // classify would make her an airship anywhere clear of the water, on the ground say. A hybrid is a boat with
        // her flight off anyway, and a submarine under water stays one (N38: subDived).
        activeProfile = if (flightLocked && !subDived) {
            ControlProfile.BOAT
        } else {
            ControlProfile.classify(pooledBalloons, vesselWet || flightOff, subDived)
        }
        // (D06) The splash, hybrids only (A6): on touchdown she sheds 90% of her speed across the water, and of any
        // descent, over a quarter second (SPLASH_TICKS, applied below), then gathers way again to boat speed on a
        // soft thrust (SPLASH_RECOVER_TICKS). The drag trim she built up at airship speed goes with it. Counted down
        // here, ahead of the anchor and replay returns, so it runs out on their ticks too. A take-off ends it: flying
        // again she needs neither the cut nor the soft thrust, and her throttle loops are hers again.
        if (!flightOff) splashTicks = 0
        if (touchedDown) {
            splashTicks = SPLASH_TICKS + SPLASH_RECOVER_TICKS
            dragTrimMps = 0.0
        }
        val splashLeft = splashTicks
        if (splashTicks > 0) splashTicks--
        splashHold = splashLeft > 0

        // Headway: speed along the helm's heading, + ahead and - astern. Sway is offered only below the ship's
        // sway gate (SwayTuning), and only on a boat, and the set ends the moment either stops being true.
        // Measured along the heading rather than as the whole speed, so a sway's own sideways speed never shuts
        // it off. A sway already under way holds the gate open, so a ship swaying with the throttle held keeps
        // swaying as she gathers way. (N03) Under the gate the arrows sway her (swayKeys), and Space and V climb and
        // dive at any speed, so a hybrid takes off from a standstill. The headway also decides which way the turn keys
        // steer -- see steerAstern below.
        val surge = surgeOf(physShip, vel, controlData?.seatInDirection ?: helmSeatDir)
        swayAllowed = abs(surge) < swayGateMps() || swayNow != 0.0 || swayCommand != 0.0
        // (N03) The keys that sway her are her own now, so nothing has to hand Space and V back clear of the water:
        // the clause that did (stillInWater || !flightOff) is gone. A controller's D-pad still sways her under the
        // gate (padSway), until the controller pass.
        swayKeys = canSway()
        padSway = swayKeys && padVertical
        if (cruiseSwayActive && !swayKeys) clearCruiseSway()

        // What the damage costs this tick. An airship settles wherever it is -- there is nothing under it
        // but air -- while a boat loses buoyancy, which only means anything while the keel is actually in
        // water: a beached wreck has nowhere lower to go. Computed once here, from THIS hull's integrity
        // (a welded child never reaches this line; pooling child integrity is future work), and published
        // so the helm's readouts report what was actually applied rather than a recomputation.
        val damageSink = when {
            activeProfile == ControlProfile.AIRSHIP -> ShipIntegrity.sinkRate(damageIntegrity, pirateHelms > 0)
            stillInWater -> ShipIntegrity.sinkRate(damageIntegrity, pirateHelms > 0)
            else -> 0.0
        }
        damageSinkApplied = damageSink

        // The balloon boost (12-08 request) steps up all her balloons' lift together, by BuoyancyMath.balloonBoost as
        // the Auto-Shipwright and the weight command count it: exactly 1.0 at its default, so the lift is as it always
        // was. It steps on every balloon aboard; an engine-short hull's cap below then scales the boosted lift.
        var balloonForceProvided = pooledBalloons * forcePerBalloon * BuoyancyMath.balloonBoost(pooledBalloons)

        if (EurekaConfig.SERVER.maxBalloonsPerEngine > 0 && pooledBalloons > 0) {
            balloonForceProvided *= min(
                1.0,
                ( pooledForceLinear * EurekaConfig.SERVER.maxBalloonsPerEngine ) / ( cfg.enginePowerLinear * pooledBalloons )
            )
        }

        // (N05)(N15)(N08) Her hard caps and her climb cap for this tick, ahead of the anchor and replay returns, so a
        // replay and the helm read them current. A misfit (no floater, no balloon aboard) out of the water takes the
        // server's caps; afloat she has her category's, a boat's (B2). Her full climb (climbFullMps) with them.
        speedCaps(pooledFloaters <= 0 && pooledBalloons <= 0 && !stillInWater, mass, balloonForceProvided)

        // (D04) Land mode, for a water ship run aground (A11): floaters aboard and her balloons not carrying her,
        // out of the water for LAND_ENGAGE_S, and on the ground -- the helm's centre-column sample reads it right
        // under her keel, and she is not falling. She then crawls at 1-3 m/s by her weight, engines or not, and turns
        // at a slow land rate (applyPlayerControl), where landThrustAssist drove her toward her water speed, engines
        // and all, and her turn could not break free of the ground's friction. A hybrid her balloons carry (flight
        // on, lift for her weight) handles as she always has, and so does a bare hull, a misfit rather than a water
        // ship (A2, B2). A waterfall or a cliff never engages it, however long she has been dry. Ahead of the anchor
        // and route returns, so it stays current through both.
        val balloonBorne = !flightOff && balloonForceProvided >= mass * -GRAVITY
        // Out of the water on the keel sample, which reads real water under any part of her keel, and with no more
        // than a sliver of VS2's sea-plane overlap (LAND_WET_OVERLAP): a hull resting on a beach level with the sea
        // can sit a hair into that plane by contact alone, and on stillInWater's any overlap she would never be dry.
        val landWet = pooledKeelInWater || pooledLiquidOverlap > LAND_WET_OVERLAP
        landDryTime = if (landWet) 0.0 else landDryTime + PHYS_DT
        // (CP5 review) The ground sample only puts her into land mode. She leaves it wet, carried by her balloons,
        // falling, or with no floaters left, never on that sample: it is one column under her centre, read once a
        // second, and a hull resting across a ditch, a stream cut or a hole reads 2 or more there. As a test to stay
        // in, one such reading took her out for a whole second, dry and aground, while the ceiling climbed under
        // landThrustAssist: a 2.4 m/s crawl surged to 4.8 m/s over a 1 s dip and 8.8 over 2 s, and on grippy ground
        // the ceiling was let go and she lurched toward her water speed (toy model).
        // (N19) A ship whose Flight Off box is ticked is a water ship too: her balloons float her, and aground she
        // crawls like any boat rather than taking landThrustAssist as a bare hull does.
        val dryWaterShip = (pooledFloaters > 0 || flightLocked) && !balloonBorne && !landWet
        landMode = dryWaterShip && landDryTime >= LAND_ENGAGE_S && vel.y() > -LAND_FALL_MPS &&
            (landMode || groundDistance in 0..1)
        val landSpeed = landSpeedFor(mass)
        landSpeedMps = if (landMode) landSpeed else 0.0
        // What her target speed is capped at: eased down at LAND_SLEW from the speed she beached at, so she grinds
        // down to her land speed over a few seconds rather than braking at once (some 36 g on the first tick from
        // 20 m/s), and back up at the same rate once she is in the water or her balloons carry her, let go once it
        // is LAND_RELEASE_MARGIN clear of her.
        val acrossGround = hypot(vel.x(), vel.z())
        val easedDown = (if (landCeiling.isNaN()) acrossGround else landCeiling) - LAND_SLEW * PHYS_DT
        landCeiling = when {
            // (CP5 review) Out of land mode but still a dry water ship -- falling off a ledge, or down again and
            // waiting on the ground sample -- it goes on easing down to her land speed, never up. It used to climb
            // through the fall, with nothing under her to slow her, and on until the sample read the ground again:
            // a crawl off a 10-block drop landed at up to 8.8 m/s, and on grippy ground lurched toward her water
            // speed (toy model).
            landMode || (dryWaterShip && !landCeiling.isNaN()) ->
                max(landSpeed, min(easedDown, max(acrossGround, landSpeed)))
            landCeiling.isNaN() || landCeiling > acrossGround + LAND_RELEASE_MARGIN -> Double.NaN
            else -> landCeiling + LAND_SLEW * PHYS_DT
        }

        // The dive. A hull with a dry interior goes under on the descend key with its keel wet: the depth hold
        // engages and is driven down, and once she is a submarine (subDived) it is the depth keeper outright. The
        // latch survives through the wet hysteresis so a sub holds its depth hands-off, and lets go only when
        // the hull leaves the water altogether (ascend until it pops) or stops being a pressure hull. It is the
        // only thing that engages the hold: a boat on the surface simply floats on her floaters.
        val diveOrdered = pooledPressureHull && stillInWater && lastUpImpulse < 0.0f
        // Ascend once she is no longer a submarine is "surface, please": the latch lets go and the floaters (or
        // balloons) take the hull the rest of the way up, so a boat that never leaves the water entirely can still
        // end its dive. (N38) Not before: with less than submarineSurfaceShare of her out of the water she is still a
        // submarine, and Space rises her on the hold until that much is out.
        val surfaceOrdered = lastUpImpulse > 0.0f && !subDived
        diveLatched = pooledPressureHull && (
            subDived || diveOrdered ||
                (diveLatched && holdEngaged && stillInWater && !surfaceOrdered)
        )

        // Not dropped for a disassembly (12-08 review): her buoyancy stays at the dive's neutral factor through the
        // align, so without the hold a dived submarine sank all the while and was taken apart on the seabed.
        holdEngaged = !armadaAnchored && diveLatched
        if (!holdEngaged) {
            holdTargetY = null
            // (N36) And the Dive set's eased rate: the next hold starts from still.
            diveEased = 0.0
        }
        // (N36) The vertical set she runs on (verticalSet, VerticalTuning): the Dive set under the depth hold, the
        // Climb set while her balloons fly her -- any category, so a take-off from the water climbs on her own values
        // too, though unset ones keep a hybrid on her boat numbers until she is clear (climbPreset) -- and her
        // category's numbers otherwise, when nothing lifts her.
        val vSet = when {
            // (N36 review) The latch rather than the engaged hold: they differ only at anchor, where the law returns
            // before reading the set, and a cruise typed there over a dive is meant for the Dive set.
            diveLatched -> VerticalTuning.DIVE
            pooledBalloons > 0 && !flightOff -> VerticalTuning.CLIMB
            else -> CATEGORY_SET
        }
        verticalSet = vSet
        // (N37) The swell under water (SubWaves, the fabric MixinWaveBuoyancySubmarine): while the hold is on or she is
        // a submarine she feels submarineWaveShare of VS2's bob with her top just under the surface, a share that falls
        // by e every submarineWaveFadeDepth blocks her top sits deeper (subWaveGoal), eased over SUB_WAVE_EASE_S so the
        // start of a dive is no jolt. Every hull of the formation feels the same share; surfaced she bobs as every boat
        // does. Ahead of the anchor and replay returns, so it keeps up through both.
        val waveGoal = if (holdEngaged || subDived) subWaveGoal() else 1.0
        subWaveScale += (waveGoal - subWaveScale) * SUB_WAVE_BLEND
        if (subWaveScale >= SUB_WAVE_FULL) subWaveScale = 1.0
        publishSubWaves(body, pooledLiquidOverlap > 0.0)

        // (N20) V on the water lowers her (A6, A11; owner 12-07): while her pilot holds V her float is eased down, so
        // she settles deeper, gently, to her depth cap -- a share of her freeboard, the height above her keel where
        // water would come aboard (HullFreeboard), never nearer to it than the deck guard, so her deck never floods.
        // The nearer the cap, the slower she goes, and letting go of V floats her back up over SINK_RISE_S. A boat, a
        // hybrid with her flight off and a ship whose Flight Off box is ticked (N19) all take it, unless
        // waterSinkNeedsBalloons asks for a balloon.
        // A submarine dives on V instead (S15 box), so she is left out.
        // It never sinks her: it divides her own float, closed on the keel depth her wheels measure, so the cap holds
        // whatever VS2's buoyancy does with the factor, and the member of a formation with the least room left
        // decides. Her live V only, not a sway (lastPilotSink, one tick stale): a cruise, a route or a followed ship
        // never lowers her. Toy-modelled (scratchpad batch/design/n19n20/sink3.js), not measured in VS2.
        val sinkCfg = EurekaConfig.SERVER
        // Whether V could lower her at all: piloted, on the water, a hull V lowers. Her keel depth and freeboard are
        // read only while it is (freeboardWanted, ShipHelmBlockEntity), and the lead asks them of every hull of her
        // formation, since the one with the least room decides.
        val sinkWanted = sinkCfg.waterSinkDepthShare > 0.0 && stillInWater && !pooledPressureHull && !armadaAnchored &&
            (pooledBalloons > 0 || !sinkCfg.waterSinkNeedsBalloons) &&
            // (N19/N20 review) And a hull V lowers rather than flies down: her flight off, no balloon, or a hybrid,
            // read ahead so her depth is there the tick V lands her. A pure airship flying reads nothing.
            (flightOff || pooledBalloons <= 0 || isHybrid) &&
            ship.getAttachment(SeatedControllingPlayer::class.java) != null
        freeboardWanted = sinkWanted
        for (member in armadaMembers) member.freeboardWanted = sinkWanted
        val sinkable = sinkWanted && lastPilotSink && (flightOff || pooledBalloons <= 0) &&
            pathServo == null && !pathFollowing && !aligning && !disassembling
        var sinkRoom = if (sinkable) sinkRoomOf(this) else Double.NaN
        var sinkDepth = keelDepth
        if (sinkable) for (member in armadaMembers) {
            val room = sinkRoomOf(member)
            if (!room.isNaN() && (sinkRoom.isNaN() || room < sinkRoom)) {
                sinkRoom = room
                sinkDepth = member.keelDepth
            }
        }
        sinkDepthMult = if (sinkRoom.isNaN()) {
            1.0 + (sinkDepthMult - 1.0) * SINK_RISE_DECAY
        } else {
            // (N19/N20 review) Never faster than SINK_SPEED_MAX, whatever the setting: faster, she overshoots her cap.
            val rate = sinkCfg.waterSinkSpeed.coerceIn(0.0, SINK_SPEED_MAX) * sinkRoom.coerceIn(-1.0, 1.0)
            (sinkDepthMult * (1.0 + rate * PHYS_DT / max(sinkDepth, SINK_MIN_DEPTH))).coerceIn(1.0, SINK_MAX_MULT)
        }

        // Her floaters' lift, the floater boost included, is BuoyancyMath.floaterFactor: the one formula the hold's
        // reloadFloat, /vs get-ship-weight and the Auto-Shipwright solve against as well, so none of them can promise
        // a float this tick does not give. The boost steps on the pooled floaters, so a welded formation's floaters
        // count together (12-08 request).
        //
        // Floater buoyancy. Every member gets the SAME armada-wide factor, from the pooled floaters and
        // combined mass: floaters hold up the vessel, not the hull they happen to sit in. The lead owns this
        // for the whole formation -- a child never sets it, so the two can't race depending on which ship's
        // physTick ran last.
        // For the whole of a dive the natural lift is only something for the depth hold to fight, so it is
        // handed the configured neutral factor (0 by default) and the hold's gravity feed-forward carries the
        // weight. The WHOLE dive, not just the fully-submerged part: the profile flips at the surface as the
        // hull top breaks it, and giving the lift back there while the feed-forward still cancels the weight
        // shoved the hull up and out. See EurekaConfig.SERVER.submarineNeutralBuoyancy.
        // With flight off the balloons float the hull instead of flying it: their lift goes in as buoyancy,
        // which pushes only on hull that is under water, so unlike the flying lift it can't carry the keel out.
        // (D06) With flight off they only make up what her floaters fall short of the recommended float
        // (BuoyancyMath.balloonFloat), so with the recommended floaters aboard she sits at her boat draft. Her
        // floaters' share is the boosted one she floats on, and the balloons' lift the boosted, engine-capped force
        // above, so the floater counts the Auto-Shipwright fits and /vs get-ship-weight asks for give that draft.
        val floaterAdded = BuoyancyMath.floaterFactor(pooledFloaters, mass)
        // (0.1.4) Toward the float her own blocks need at her measured waterline, once a 0.1.4 assembly has measured her.
        // The vessel's volume against the vessel's mass: a welded formation floats on every hull's blocks.
        val wanted = if (pooledVolume > 0.0) BuoyancyMath.balloonWanted(mass, pooledVolume) else null
        val floatFactor = 1.0 + floaterAdded + (
            if (!flightOff) 0.0
            else if (wanted != null) BuoyancyMath.balloonFloat(balloonForceProvided, mass * -GRAVITY, floaterAdded, wanted)
            else BuoyancyMath.balloonFloat(balloonForceProvided, mass * -GRAVITY, floaterAdded)
            )
        // Kept for a hold, should her wheel go: her own float, never the dive's neutral factor (N27). Dived, she keeps
        // neutral instead, which the hold reads as no float of her own to settle on: she hangs at her depth as the
        // dive held her, rather than taking her surface float fully under and shooting up (12-08 review).
        // So does a hull her balloons were flying (flight on, 12-08 review): her float leaves their lift out, so the
        // hold read a few floaters as all that held her up and let her settle to their draft over the grace. Hung,
        // she stays as she was, as an airship with no floaters does.
        holdBuoyantFactor = if (diveLatched || (pooledBalloons > 0 && !flightOff)) 1.0 else floatFactor
        // (N20) Lowered by V on the water (sinkDepthMult, above). The hold above keeps her own float, so a broken wheel
        // floats her back up as letting go of V does: holdAfloat lets her, and her formation, rise to her draft before
        // it takes her mark (N19/N20 review).
        val buoyantFactor =
            if (diveLatched) EurekaConfig.SERVER.submarineNeutralBuoyancy else floatFactor / sinkDepthMult
        physShip.buoyantFactor = buoyantFactor
        for (i in 1 until body.size) body.memberAt(i).buoyantFactor = buoyantFactor

        // region Aligning

        val invRotation = physShip.transform.shipToWorldRotation.invert(scratchInvRotation)
        val invRotationAxisAngle = scratchAxisAngle.set(invRotation)
        // Floor makes a number 0 to 3, which corresponds to direction
        val alignTarget = floor((invRotationAxisAngle.angle / (PI * 0.5)) + 4.5).toInt() % 4
        angleUntilAligned = (alignTarget.toDouble() * (0.5 * PI)) - invRotationAxisAngle.angle
        if (disassembling) {
            val pos = ship.transform.positionInWorld
            positionUntilAligned = pos.floor(Vector3d())
            val direction = pos.sub(positionUntilAligned, Vector3d())
            body.applyForce(direction)
        }
        if (aligning) {
            if (abs(angleUntilAligned) <= ALIGN_THRESHOLD) {
                // Arrived. Aligning is a MANOEUVRE, not a mode: it was only ever cleared by pressing the
                // button again or by a disassembly, so a ship that finished her turn stayed in it -- and a
                // ship in it cannot be driven, because the pilot brake below is lifted while aligning and the
                // stabiliser holds the heading instead. That is why the wheel felt dead afterwards, and why
                // taking her apart was the only thing that gave her back.
                aligning = false
            } else {
                // The old code raised any remaining angle under 0.3 radians UP to 0.3, to keep some authority
                // as the error got small. But "arrived" is 0.01, so everything inside that gap was pushed as
                // though nearly seventeen degrees were left: she overshot, the sign flipped, the next tick
                // pushed just as hard the other way, and she hunted left and right for ever without once
                // landing inside the window that would have ended it. The command now follows the real error,
                // so it decays as she comes round and she settles instead of ringing.
                val idealOmega = Vector3d(invRotationAxisAngle.x, invRotationAxisAngle.y, invRotationAxisAngle.z)
                    .mul(-angleUntilAligned)
                    .mul(cfg.stabilizationSpeed)

                body.applyAngularAcceleration(idealOmega)
            }
        }
        // endregion

        val controllingPlayer = ship.getAttachment(SeatedControllingPlayer::class.java)
        val validPlayer = controllingPlayer != null && !armadaAnchored

        // D05 (B19): stood up, she coasts as a seated let-go would and then parks. Only straight after a pilot,
        // or a coast that ran last tick (an early return -- freefall, an armada child, a missing ship -- ends it,
        // so a mended hull never moves off on an old throttle); never while anything else drives her; and only
        // while she still moves, turns, or her throttle still holds way. The first coasting tick lets go of every
        // key, which is all a seated let-go is.
        val ranLastTick = pilotSeq == physSeq - 1
        pilotSeq = physSeq
        val wasCoasting = coasting && ranLastTick
        // Sat down mid-coast at a helm facing another way: she starts from rest along it, as a fresh pilot would,
        // not with the coast's throttle swung onto the new heading.
        if (validPlayer && wasCoasting && controllingPlayer!!.seatInDirection != controlData?.seatInDirection) {
            oldSpeed = 0.0
            dragTrimMps = 0.0
        }
        // The armada's motion, which is what the controller and the brake act on, not the lead hull's own.
        val coastVel = body.velocity
        coasting = !validPlayer && !armadaAnchored && !isCruising && !pathFollowing && !aligning &&
            controlData != null && ranLastTick && (coasting || wasPiloted) &&
            (hypot(coastVel.x(), coastVel.z()) >= COAST_REST_MPS ||
                abs(body.angularVelocity.y()) >= COAST_REST_YAW || abs(oldSpeed) > COAST_REST_THROTTLE)
        // A pilot leaving lets go of every key unless a cruise holds the course: a coast is then a seated
        // let-go, and a ship on Follow Route or following another stops on her line instead of running on the
        // keys held as the pilot stood up.
        if (wasPiloted && !validPlayer && !isCruising) {
            controlData = controlData?.let { ControlData(it.seatInDirection) }
        }
        wasPiloted = validPlayer


        // (N16) At anchor she is stopped, so her speed law is held at 0 and she starts from rest when the anchor lifts:
        // she used to keep the command she had, jump ahead on it and coast to a stop. A cruise is parked rather than
        // ended (C6: anchoring forgot it): its sets stay latched, the speed it held is kept in m/s (cruiseParkedMps,
        // saved), and the anchor lifting takes it up again, climbing back within her Ramp time (the cruise hold,
        // which on a grey law presses toward full as W does, getPlayerForwardVel). A latched turn or climb comes back
        // at its own rate at once. A replay waits at anchor too (atAnchor, PathFollower, ShipPaths.checkBlocked).
        atAnchor = armadaAnchored
        if (armadaAnchored) {
            // (0.1.5) Frozen in, her cruise is over rather than parked: the ice letting go must not sail her off.
            if (frozen && isCruising) {
                val sets = automatedSets()
                isCruising = false
                clearCruiseLatches()
                showCruiseStatus(sets)
            }
            if (isCruising && !cruiseParked) {
                cruiseParked = true
                cruiseParkedMps = when {
                    !cruiseHorizontalActive -> 0.0
                    !cruiseHeld.isNaN() -> cruiseHeld
                    oldSpeed == speedCmdThrottle -> speedCmd
                    else -> {
                        val power = enginePowerOf(cfg, pooledForceLinear, mass * cfg.speedMassScale)
                        throttleSpeed(cfg, oldSpeed, power)
                    }
                }
                showCruiseParked()
            }
            // No cruise: nothing stays latched, as before, and nothing stays parked: a cruise switched off at anchor
            // and armed again there parks afresh, at 0, rather than taking up the speed the old one held.
            if (!isCruising) {
                clearCruiseLatches()
                cruiseParked = false
                cruiseParkedMps = 0.0
            }
            // A coast is parked as before, so raising the anchor later does not sail her off on what was left of it.
            if (wasCoasting) controlData = null
            oldSpeed = 0.0
            speedCmd = 0.0
            speedCmdThrottle = 0.0
            speedCmdUnpowered = false
            cruiseHeld = Double.NaN
            speedRecovering = false
            dragTrimMps = 0.0
            climbEased = 0.0

            physShip.isStatic = true
            return
        }
        // (N16) The anchor is up: a parked cruise picks up where it was. A held speed comes back through the cruise
        // hold, from rest at her Ramp time; a typed speed or a Follow eases back in at her law (speedRecovering), not
        // at the typed speed's seed. Switched off at anchor (the helm's Cruise box), it stays off.
        if (cruiseParked) {
            cruiseParked = false
            if (isCruising) {
                if (cruiseTargetSpeedMps != null || pathTargetSpeed != null) {
                    speedRecovering = true
                } else if (cruiseHorizontalActive && cruiseParkedMps != 0.0) {
                    cruiseHeld = cruiseParkedMps
                }
                showCruiseStatus()
            }
            cruiseParkedMps = 0.0
        }

        // A replayed route takes the hull over outright, so nothing below this line runs for it -- no
        // stabilize, no altitude hold, no thrust, no cruise. Deliberately AFTER the anchor branch: dropping an
        // anchor is a physical statement about the ship and outranks anything a recording has to say.
        pathServo?.let { servo ->
            // (CP4 review) A descent eases in afresh after a replay, so a latched descent left over from before it
            // cannot drop her for half a second on release.
            climbEased = 0.0
            // The depth hold does not run under a replay either, so its mark goes stale: dropped here, the first
            // tick the law runs again takes the depth the route left her at. The latch itself is kept (above).
            holdTargetY = null
            // (N36) And its eased rate: the hold starts from still again after a replay.
            diveEased = 0.0
            // (speed) The law does not run under a replay, so its command goes stale; the first tick it runs again
            // takes up the way she has on (getPlayerForwardVel), and a halt or a key that took the wheel back starts
            // from that rather than snapping her to the command she had before the replay.
            speedServoed = true
            applyPathServo(body, physShip, servo, flightLocked)
            return
        }

        // Braking and righting run against the armada as one body, so the brake is a single force through the
        // combined centre of mass (no lever arm, so no yaw) and the righting torque is sized for the whole
        // formation's inertia. This is the path that runs when nobody is at the helm, and getting it wrong is
        // what made a coasting armada wrench itself into a turn the moment the pilot stood up.
        stabilize(
            body,
            cfg,
            // A ship following a route counts as piloted for both brakes below: the follower IS the pilot, it
            // just isn't sitting down. Without this the anti-velocity brake fights the thrust carrying the ship
            // along its route.
            // A coast lifts it (D05): she glides as a seated let-go does. So does any cruise with a course: with
            // nobody seated, the cruise carries on as it would under its captain (B19), a sway included -- the
            // helm's own speed controller holds her to it, and this brake would only drag her back.
            // An unpiloted align keeps it (aligning only turns her), a disassembly's too (12-08 review): lifted for
            // her nudge onto the grid, a force under 2 N, a hull stood up from under way glided on at full speed and
            // was taken apart moving, though the unfill snaps her to the grid itself.
            !validPlayer && !pathFollowing && !coasting &&
                !(isCruising && controlData != null),
            // Yaw is braked when there's no pilot -- EXCEPT while a turn-cruise orbit is locked, so a saved/
            // pilotless circling ship keeps its rate instead of being dragged straight. Reads the PERSISTED
            // cruiseTurning (this runs before the resume block rebuilds the transient on the first reload tick).
            // A route being followed lifts the brake for the same reason a locked orbit does -- something is
            // deliberately commanding yaw. Leaving it on is what made a followed route steer only while the
            // helm's Turn box happened to be ticked: the ship turned, and the brake immediately undid it.
            // A coast lifts it too: a seated let-go stops her swing with the release cut-off, not with this brake.
            // So does any cruise with a course (B19: she carries on as under her captain, whose turn law and
            // release cut-off hold her heading); a locked orbit counts on the reload tick before the course exists.
            !validPlayer && !pathFollowing && !coasting && !(isCruising &&
                (controlData != null || (cruiseTurning && EurekaConfig.SERVER.enableTurnCruise)))
        )

        var idealUpwardVel = Vector3d(0.0, 0.0, 0.0)

        // Resume a cruise saved across a world reload: controlData (the live course) is transient, so
        // rebuild it from the persisted flat course the first tick after load. After this, the normal
        // control flow owns controlData. isCruising + oldSpeed (the cruise speed) were restored directly,
        // so the ship picks its course back up even before anyone (re)mounts the helm.
        if (isCruising && controlData == null) {
            if (cruiseSeatDir in 0..5) {
                controlData = ControlData(
                    Direction.values()[cruiseSeatDir],
                    cruiseFwd, cruiseLeft, cruiseUp, cruiseSprint
                )
                // Restore the locked turn rate (angular twin of oldSpeed) so a reloaded ship keeps circling
                // at the same rate; the release controller re-converges omega.y to it if physics drifted.
                cruiseTurnOmega =
                    if (cruiseTurning && EurekaConfig.SERVER.enableTurnCruise) cruiseTurnOmegaSaved else null
            } else {
                // isCruising was saved with no captured course (e.g. a helm-menu cruise activated with no
                // recorded inputs, or saved on the exact activation tick before any steering). Keep cruising
                // idle rather than dropping it -- the no-input auto-off was removed. controlData stays null so
                // the ship coasts until a player (re)mounts the helm and the live-control path rebuilds it, or
                // an armed set records a value. Rebuild the locked turn rate from the saved mirror if one was
                // armed.
                cruiseTurnOmega =
                    if (cruiseTurning && EurekaConfig.SERVER.enableTurnCruise) cruiseTurnOmegaSaved else null
            }
        }

        var liveControl: ControlData? = null
        if (validPlayer) {
            val player = controllingPlayer!!

            val live = getControlData(player)
            liveControl = live

            if (!isCruising) {
                // Only freeze the control while NOT cruising. On the tick cruise turns on this is
                // skipped, so controlData keeps the input the player held at activation -- the logged
                // course + direction. getPlayerForwardVel additionally freezes oldSpeed while cruising,
                // so the activation SPEED is held too. The captured TURN is NOT re-applied as a frozen
                // leftImpulse anymore -- it's owned by the lock-in turn cruise (cruiseTurnOmega), which
                // latches the achieved yaw RATE so releasing holds a constant-radius circle.
                controlData = live
            }

            wasCruisePressed = player.cruise
        } else {
            // A followed route holds the course open the same way a cruise does. Clearing it here is what made
            // binding a stationary, non-cruising ship to a route fail instantly: pathBegin() set the course, the
            // very next physics tick wiped it, and the follower reported having lost its way. Speed is untouched
            // either way -- the route steers, the pilot's throttle or cruise still drives.
            // A coast keeps its released course too (D05), until she parks.
            if (!isCruising && !pathFollowing && !coasting) {
                // If the player isn't controlling the ship, and not cruising, reset the control data
                controlData = null
                oldSpeed = 0.0
                clearCruiseLatches()
            }
        }

        // Mirror the live cruise course into the flat persisted fields so it survives a world reload
        // (controlData itself is @JsonIgnore). Cheap -- the course is frozen while cruising, so this just
        // tracks the occasional turn-drop. oldSpeed (the cruise speed) persists on its own field.
        if (isCruising) {
            controlData?.let { cd ->
                cruiseSeatDir = cd.seatInDirection.ordinal
                cruiseFwd = cd.forwardImpulse
                cruiseLeft = cd.leftImpulse
                cruiseUp = cd.upImpulse
                cruiseSprint = cd.sprintOn
            }
            // Mirror the locked turn rate so it survives a reload (cruiseTurnOmega is @JsonIgnore;
            // cruiseTurning persists directly and is kept in lockstep via capture/clearCruiseTurn()).
            cruiseTurnOmegaSaved = cruiseTurnOmega ?: 0.0
        }

        // Forward/back thrust gets a different assist depending on what carries the ship.
        // Land travel must overcome ground friction; water travel is tuned separately so it
        // can stay faster than land without the two sharing one knob. A ship with enough
        // balloon lift to fly keeps the normal, unassisted thrust.
        //
        // On water means the pooled contact worked out above, stillInWater: the keel sample, which sees water
        // at any height, or any overlap with the sea at all -- the same > 0 test this once made on the lead
        // hull's liquidOverlap alone. That overlap is measured against the flat sea-level plane, so on its own
        // a boat on a lake or a river above sea level read as beached and got the land assist, not the water one.
        val thrustMultiplier = when {
            // (D04) Aground, a stiff hold on her land ceiling: the gain comes out at LAND_GRIP per second whatever
            // the category's speedMassScale, enough to make her land speed against ground friction (at
            // landThrustAssist's 5.33 a 1 m/s target made about 0.06 m/s on grass, in the toy model) and never
            // more, engines or not, since the ceiling caps her target rather than her push.
            landMode -> LAND_GRIP / cfg.speedMassScale.coerceAtLeast(0.1)
            // Carried by her balloons: flight on (D06). With her flight off they float her, and she is driven like
            // the boat she is, with the water assist (A6: handles like a boat). This used to give her 1.0 whenever
            // her balloons could have carried her, flying or not.
            // (N38) Never under the depth hold or as a submarine: her balloons give a dived hull no lift, and at 1.0
            // her forward servo settled far short against the water's drag (13 m/s fell to 6). A take-off keeps it.
            balloonBorne && !holdEngaged && activeProfile != ControlProfile.SUBMARINE -> 1.0
            stillInWater -> cfg.waterThrustAssist
            else -> cfg.landThrustAssist
        }

        // (N03) What the pilot's keys ask of the sway and of the vertical this tick. The arrows sway her while she can
        // (swayKeys), -1 to port and +1 to starboard; a controller's D-pad up and down still do (padSway), and are then
        // no climb or dive. Space and V otherwise climb and dive at any speed -- at rest too, so a hybrid lifts off
        // from a standstill, a submarine dives at the pier, and V lowers a hull on the water (N20). Read ahead of the
        // trims below, which take them up, and of the course and the sway command further down.
        val swayIn = swayInput(liveControl?.upImpulse ?: 0.0f)
        val liveUp = if (padSway) 0.0f else (liveControl?.upImpulse ?: 0.0f)

        // Vertical additive trim: while the vertical set is latched, a held Space/V nudges the held climb/
        // descend rate toward full (tap = small, hold = ramp); releasing keeps it, so the ship holds that rate.
        // (N03) The arrows trim the sway set the same way (swayIn), toward the top sway speed.
        if (cruiseVerticalActive && !padSway) {
            if (liveUp != 0.0f) {
                cruiseVerticalRate =
                    (cruiseVerticalRate * (1f - VERTICAL_TRIM) + liveUp * VERTICAL_TRIM).coerceIn(-1.0f, 1.0f)
            }
        }
        if (cruiseSwayActive && swayKeys) {
            if (swayIn != 0.0f) {
                val top = swayTopMps()
                cruiseSwaySpeed =
                    (cruiseSwaySpeed * (1.0 - VERTICAL_TRIM) + swayIn * top * VERTICAL_TRIM).coerceIn(-top, top)
            }
        }

        // Cruise = three INDEPENDENT latched sets, all ADDITIVE while cruising: a held input nudges the held
        // value (oldSpeed / cruiseTurnOmega / cruiseVerticalRate), release maintains, and holding the OPPOSITE
        // input for the set's duration cancels just that set (unified cancel block below). A set NOT engaged at
        // activation stays free/live. Forward + turn pass the LIVE input through (so the additive ramps respond
        // and free sets steer); vertical replays the latched rate while latched, else live. Seat facing + the
        // held oldSpeed give the cruise heading/speed, so steering rotates the held velocity vector (circling).
        // A recorded route carries elevation, so while one is being followed it owns the vertical -- ahead of
        // the cruise latch, behind the pilot. Null when nothing is following, which leaves every case below
        // exactly as it was.
        val pathVertical = pathVerticalRate
        // (N03) The sway and the vertical the keys ask for (swayIn, liveUp) were read above, ahead of the trims.

        val effective = if (isCruising) {
            controlData?.let { frozen ->
                ControlData(
                    frozen.seatInDirection,
                    liveControl?.forwardImpulse ?: 0.0f,
                    liveControl?.leftImpulse ?: 0.0f,
                    if (pathVertical != null && liveUp == 0.0f) pathVertical
                    else if (cruiseVerticalActive) cruiseVerticalRate
                    else liveUp,
                    frozen.sprintOn
                )
            }
        } else if (pathVertical != null) {
            // Cruise off, but still fly the route's elevation.
            controlData?.let { frozen ->
                ControlData(
                    frozen.seatInDirection,
                    frozen.forwardImpulse,
                    frozen.leftImpulse,
                    if (liveUp != 0.0f) liveUp else pathVertical,
                    frozen.sprintOn
                )
            }
        } else if (padSway) {
            // (N03) A controller's D-pad sways her (padSway): the live course carries its up and down as a climb,
            // which they are not right now (see swayIn). Space and V on a keyboard always are.
            controlData?.let { if (it.upImpulse != 0.0f) it.copy(upImpulse = 0.0f) else it }
        } else {
            controlData
        }

        // True when there's a COMMANDED vertical -- live pilot input, OR a latched cruise climb/descend rate --
        // so the depth hold drives that rate; zero (a free set on release, or a latched rate trimmed to 0)
        // lets it spring-hold the current depth.
        val verticalInputActive = (effective?.upImpulse ?: 0.0f) != 0.0f
        // (N36) Whether that vertical is a route's or a followed ship's (pathVertical, her keys let go): a servo on her
        // height, so it is eased on the old law (easeClimb, easeDive), within the tops of the set in force
        // (verticalRateFor) but never on her own ramps or stop, which would put a lag inside its loop and overshoot.
        val servoVertical = effective != null && pathVertical != null && liveUp == 0.0f
        lastUpImpulse = effective?.upImpulse ?: 0.0f
        lastPilotDescent = liveUp < 0.0f || (isCruising && cruiseVerticalActive && cruiseVerticalRate < 0.0f)
        // (N20) V held on the water: her pilot's live V, not a sway and not the cruise's, is what lowers her.
        lastPilotSink = liveUp < 0.0f
        // (D06) Remembered until a climb: any climb -- Space, the cruise, a route, a followed ship -- forgets it, and
        // the flight-off decision forgets it once she has landed, or once a route or a follow takes her over.
        pilotDescentArmed = when {
            // (CP5 review) Only a hybrid's descent is remembered, the armada's pooled one included (isHybrid): an
            // airship's V or a boat's is not, so binding a floating boat to an airship that came down on V, or a
            // balloon hull to a boat that pressed V, no longer lands the formation on the next tick.
            !isHybrid -> false
            lastUpImpulse > 0.0f -> false
            lastPilotDescent -> true
            else -> pilotDescentArmed
        }

        // Astern, A and D steer the way a car's wheel does in reverse. Holding S counts as soon as the ship is
        // not still running ahead, so backing away from a standstill steers astern at once while braking with
        // S does not. Otherwise it takes real sternway, with a little hysteresis so the keys never flicker.
        // (halt) Not under a halt, where S does nothing.
        val reverseHeld = haltHold <= 0.0 && (liveControl?.forwardImpulse ?: 0.0f) < 0.0f
        steerAstern = when {
            reverseHeld -> surge < ASTERN_EXIT
            steerAstern -> surge < -ASTERN_EXIT
            else -> surge < -ASTERN_ENTER
        }
        // The sideways speed asked for this tick: the cruise set's while it is latched, else the keys' at the
        // ship's top sway speed. Nothing runs the speed controller without a course, so nothing would be easing
        // a sway out either.
        swayCommand = when {
            effective == null || !swayKeys -> 0.0
            isCruising && cruiseSwayActive -> cruiseSwaySpeed.coerceIn(-swayTopMps(), swayTopMps())
            else -> swayIn * swayTopMps()
        }
        if (effective == null) swayNow = 0.0

        // (D06) The splash cut: each of its ticks takes SPLASH_STEP of her speed across the water and of her descent
        // (never a climb), through the armada's centre of mass so it adds no turn, with her own thrust off; 15 of
        // them leave 10%. Then her thrust comes back at no more than 1x, blending up to her full assist over the
        // last SPLASH_RAMP_TICKS, so she gathers way again over a couple of seconds instead of in a lurch: at the
        // boat's 8 she would be back at speed in under half a second, and the splash would read as a jolt.
        val splashCut = splashLeft > SPLASH_RECOVER_TICKS
        if (splashCut) {
            body.applyForce(Vector3d(-vel.x(), -min(vel.y(), 0.0), -vel.z()).mul(mass * SPLASH_STEP / PHYS_DT))
        }
        val thrustNow = when {
            splashCut -> 0.0
            splashLeft > 0 -> {
                val soft = min(thrustMultiplier, 1.0)
                soft + (thrustMultiplier - soft) *
                    ((SPLASH_RAMP_TICKS - splashLeft).toDouble() / SPLASH_RAMP_TICKS).coerceIn(0.0, 1.0)
            }
            else -> thrustMultiplier
        }

        effective?.let { control ->
            applyPlayerControl(control, body, thrustNow)
            idealUpwardVel = getPlayerUpwardVel(control, body.mass, balloonForceProvided, vSet)
        }

        // region Elevation
        if (holdEngaged) {
            // verticalInputActive (computed above) is true whenever the pilot actively presses
            // ascend/descend -- including while cruising -- so cruise holds the depth only until you
            // press a key, and ascend/descend never drops cruise.
            // (N36) The rate eased on her Dive set's ramps (easeDive). (N37) And the swell's damping still on her hulls
            // (its share, subWaveScale), fed forward: VS2's bob damps every wet hull's rise and fall, and against the
            // hold's own gain it took two thirds of any rate she was asked for.
            diveEased = easeDive(idealUpwardVel.y(), servoVertical)
            val waveDamp = if (pooledLiquidOverlap > 0.0) subWaveScale * SubWaves.damping() else 0.0
            applyDepthHold(body, diveEased, verticalInputActive, damageSink, waveDamp)
            // (N08) The depth hold drives the rate as it is asked; the balloons' eased descent starts afresh after it.
            climbEased = 0.0
        } else {
            // Damage biases BOTH terms of the vertical system down by the settle rate. The drag term used
            // to damp vertical motion toward zero; damping it toward -sink instead makes a wounded airship
            // settle at exactly that rate with no other change -- and the same subtraction from the
            // commanded velocity means the pilot's ascend force fights the settling rather than being
            // measured against a target the damage already moved. Identical to the old arithmetic when the
            // sink is zero. See ShipIntegrity.
            // (N08) V's descent eases in (DESCENT_EASE), so the balloons give up their share of her
            // weight gradually: asked for at once, the force below went to nothing for the first 0.7 s of every
            // descent, and she dropped as if cut loose (B5). A climb is asked for at once, as before.
            // (N36) While her balloons fly her, on her Climb set's ramps and stop instead, each that same law until she
            // sets it (easeClimb, climbEased); a route's or a followed ship's climb always on that law (servoVertical).
            val wantUp = idealUpwardVel.y()
            climbEased = easeClimb(wantUp, vSet, balloonForceProvided / mass, servoVertical)
            val upCmd = climbEased
            // (N36) On the Climb set's snappiness while her balloons fly her (climbPreset), her category's when nothing
            // lifts her.
            val snap =
                if (vSet == VerticalTuning.CLIMB) climbPreset().elevationSnappiness else cfg.elevationSnappiness
            // (D07) Plus the drag term's pull at that rate (upCmd * mass), fed forward. Without it the drag below took
            // half of any rate she was asked for: a 15 m/s descent came out at 7.5, a climb at half its 30 or so.
            val idealUpwardForce =
                (upCmd - damageSink - vel.y() - (GRAVITY / snap)) *
                    mass * snap + upCmd * mass

            body.applyForce(Vector3d(0.0,
                // Nothing from the balloons while flight is off: they are floating the hull instead (buoyantFactor).
                (if (flightOff) 0.0 else min(balloonForceProvided, max(idealUpwardForce, 0.0))) +
                // Add drag to the y-component, damped toward the damage settle rate rather than zero.
                (-damageSink - vel.y()) * mass,
                0.0)
            )
        }
        // endregion

        // === Per-set "hold the opposite input to cancel" ===
        // Holding the input opposite a latched set's influence for the set's configured seconds unlatches just
        // that set (back to free/live), leaving the others AND leaving the whole cruise ON. Cruise no longer
        // auto-offs when the last set is canceled: with the helm-menu cruise, "cruising with no recorded sets"
        // is a valid idle state (the pilot re-records by driving or typing values). Cruise only ends on an
        // explicit off -- the C toggle or the helm "Cruise Control" master; (N16) anchoring parks it. A ship changing
        // CATEGORY deliberately does not end cruise: a hybrid crossing a shoreline under cruise keeps it.
        if (isCruising) {
            // Track each latched set's intent direction from its influence (retain inside the dead-zone), then
            // cancel the set when the OPPOSITE input is held for the set's duration. Reading abs()/sign() of one
            // signed @Volatile gives duration + held-direction atomically. Collect the set(s) canceled THIS tick
            // for the optional debug action-bar line (HOLD-cancels only -- the C toggle never enters this block).
            val canceledSets = ArrayList<String>(3)
            if (cruiseHorizontalActive) {
                signOfD(oldSpeed, 0.05).let { if (it != 0) fwdIntentSign = it }
                if (fwdCancel.update(abs(fwdHold), signOfD(fwdHold, 0.0), fwdIntentSign, EurekaConfig.SERVER.horizontalCancelHold)) {
                    cruiseHorizontalActive = false
                    canceledSets.add("Horizontal Disabled")
                }
            }
            // Space/V cancel the vertical set whenever they climb and dive (N03): on a keyboard always, on a
            // controller's D-pad only while it is not swaying her (padSway).
            if (cruiseVerticalActive && !padSway) {
                signOfD(cruiseVerticalRate.toDouble(), 0.05).let { if (it != 0) vertIntentSign = it }
                if (vertCancel.update(abs(vertHold), signOfD(vertHold, 0.0), vertIntentSign, EurekaConfig.SERVER.verticalCancelHold)) {
                    cruiseVerticalActive = false
                    canceledSets.add("Vertical Disabled")
                }
            }
            if (cruiseTurning) {
                signOfD(cruiseTurnOmega ?: 0.0, 0.02).let { if (it != 0) turnIntentSign = it }
                // Astern the keys steer the other way round (see steerAstern), and so the opposite key does too.
                val turnHeldSign = if (steerAstern) -signOfD(turnHold, 0.0) else signOfD(turnHold, 0.0)
                if (turnCancel.update(abs(turnHold), turnHeldSign, turnIntentSign, EurekaConfig.SERVER.turnCancelHold)) {
                    clearCruiseTurn()
                    canceledSets.add("Turn Disabled")
                }
            }
            if (cruiseSwayActive) {
                signOfD(cruiseSwaySpeed, 0.05).let { if (it != 0) swayIntentSign = it }
                // (N03) Held against it on the arrows, or on a controller's D-pad while that sways her (padSway).
                val swayHeld = if (padSway) vertHold else swayHold
                val swayCancelHold = EurekaConfig.SERVER.verticalCancelHold
                if (swayCancel.update(abs(swayHeld), signOfD(swayHeld, 0.0), swayIntentSign, swayCancelHold)) {
                    clearCruiseSway()
                    canceledSets.add("Sway Disabled")
                }
            }
            // (Removed) auto-off when every set is canceled: cruise now persists idle until an explicit off.
        }

        physShip.isStatic = armadaAnchored
    }

    /**
     * True when ANY ship in the armada led by [parent] has an anchor down -- [parent]'s own, or any welded
     * member's.
     *
     * Anchors hold the VESSEL, not the hull that happens to carry them, for the same reason balloons and engines
     * pool. Left per-hull it went wrong in both directions: a child that anchored itself went static while the
     * rest of the armada drove, so the welds turned it into a mooring the control law never saw -- the formation
     * simply refused to move, with nothing at the helm to say why. And an anchored parent went static while its
     * children stayed free, leaving them hanging off the joints.
     *
     * The lead reaches the same answer through its own pooled count, so this is only for the child side. Both
     * read the same game-thread fields rather than each other's results, so it holds whatever order their phys
     * ticks run in.
     */
    private fun armadaAnchored(parent: LoadedServerShip): Boolean {
        // (0.1.5) The ice of a Freeze round is written on every hull it holds, so hers is hers to read.
        if (frozenNow) return true
        if ((parent.getAttachment(EurekaShipControl::class.java)?.anchorsActive ?: 0) > 0) return true
        val parentArmada = ArmadaShipControl.get(parent) ?: return false
        for (member in parentArmada.childShips.values) {
            if ((member.getAttachment(EurekaShipControl::class.java)?.anchorsActive ?: 0) > 0) return true
        }
        return false
    }

    // Vertical controller used while the depth hold is engaged -- which is to say through a submarine's
    // dive. It OWNS the Y axis and applies gravity feed-forward (-GRAVITY * mass), so the hull neither sinks
    // nor surfaces on its own. On top of that it either drives a commanded velocity (player actively
    // ascending/descending) or holds a latched Y with a critically-damped spring (hands off / cruising). The
    // net force can be up OR down, so it holds the hull against whatever lift is left. The force is purely
    // vertical, so horizontal speed and momentum are never touched -- no jolt, no slow-down.
    // (N36) On the submarine's numbers (EurekaConfig.SUBMARINE: its snappiness and its hold stiffness) whatever her
    // category, the first part of a dive from the surface included, which ran on a boat's. [upCmd] is the rate asked
    // of her, m/s, eased on her Dive set's ramps (easeDive): while a stop of her own eases it to nothing she is still
    // driven, and the spring takes her where it ends. (N37) [waveDamp] is the swell's damping left on her hulls, per
    // second, fed forward at that rate, so the rate she is asked is the rate she makes.
    private fun applyDepthHold(
        body: ArmadaBody,
        upCmd: Double,
        verticalInputActive: Boolean,
        damageSink: Double,
        waveDamp: Double
    ) {
        val vel = body.velocity
        val mass = body.mass
        val sub = EurekaConfig.SUBMARINE
        // A damaged hull is losing its buoyancy, so the hold is not allowed to keep what the ship can no
        // longer keep: the latched setpoint itself slides down at the settle rate, and the hold then does
        // its ordinary faithful job of keeping the hull ON a line that is now sinking. The pilot's ascend
        // drives against the same offset, so power spent climbing genuinely buys height back.
        if (damageSink > 0.0) {
            holdTargetY = holdTargetY?.minus(damageSink * PHYS_DT)
        }
        // The armada's own centre, so a formation holds ITS depth rather than the lead hull's -- and the hold
        // force, being distributed by mass share, lifts it level instead of tipping it about that hull.
        val currentY = body.centerOfMass.y()
        val appliedY = if (verticalInputActive || upCmd != 0.0) {
            // Actively moving: drive toward the same commanded vertical velocity the helm already uses
            // (so it feels identical), and keep the setpoint pinned here so releasing the key holds at
            // this exact depth. Net force = mass * elevationSnappiness * (targetVel - vel.y).
            // (N36) Or a stop of her own still easing the rate to nothing.
            holdTargetY = currentY
            ((upCmd - damageSink - vel.y()) * sub.elevationSnappiness - GRAVITY) * mass +
                waveDamp * (upCmd - damageSink) * mass
        } else {
            // Holding: critically-damped spring to the latched Y. -GRAVITY cancels weight; the spring
            // and damping (the net force after gravity) pull the ship back to exactly holdTargetY and
            // settle it there with no overshoot. Latch on first hold tick if not already set.
            val target = holdTargetY ?: currentY.also { holdTargetY = it }
            val k = sub.waterAltitudeHoldStiffness
            val c = 2.0 * sqrt(k) // critical damping: firm hold, no oscillation/bounce
            ((target - currentY) * k - vel.y() * c - GRAVITY) * mass
        }
        body.applyForce(Vector3d(0.0, appliedY, 0.0))
    }

    private fun getControlData(player: SeatedControllingPlayer): ControlData {

        val currentControlData = ControlData.create(player)

        if (!wasCruisePressed && player.cruise) {
            if (!isCruising) {
                // Turn cruise ON, ENGAGE-TO-LATCH: latch each set whose input is active right now -- horizontal
                // (W/S), vertical (Space/V), turn (A/D). A set with no input stays free/live (turn auto-
                // straightens, vertical eases to a hover).
                val latchH = currentControlData.forwardImpulse != 0.0f
                // (N03) The arrows latch the sway (or a controller's D-pad while it sways her, padSway), at the top
                // sway speed that way; Space/V latch the vertical unless the pad's up and down are swaying her.
                val swayAt = swayInput(currentControlData.upImpulse)
                val latchS = swayKeys && swayAt != 0.0f
                val latchV = !padSway && currentControlData.upImpulse != 0.0f
                // Only latch turn when turn-cruise is enabled -- otherwise the orbit rate is never captured and
                // the set would be stuck (uncancellable); the turn key stays free/live.
                val latchT = currentControlData.leftImpulse != 0.0f && EurekaConfig.SERVER.enableTurnCruise
                // Cruise now turns on even with NOTHING engaged (was: gated on latchH||latchV||latchT). The
                // no-recorded-input auto-off was removed so a helm-menu-activated cruise (and a bare C press)
                // stays on, idle, until the pilot records inputs by driving or types exact values in the helm.
                isCruising = true
                controlData = currentControlData
                cruiseHorizontalActive = latchH
                cruiseVerticalActive = latchV
                cruiseVerticalRate = if (latchV) currentControlData.upImpulse else 0.0f
                cruiseSwayActive = latchS
                cruiseSwaySpeed = if (latchS) signOf(swayAt) * swayTopMps() else 0.0
                cruiseTurning = latchT
                if (!latchT) cruiseTurnOmega = null
                // Seed each latched set's intent direction so hold-opposite-to-cancel works from the start.
                fwdIntentSign = if (latchH) signOf(currentControlData.forwardImpulse) else 0
                vertIntentSign = if (latchV) signOf(currentControlData.upImpulse) else 0
                swayIntentSign = if (latchS) signOf(swayAt) else 0
                turnIntentSign = when {
                    !latchT -> 0
                    steerAstern -> -signOf(currentControlData.leftImpulse)
                    else -> signOf(currentControlData.leftImpulse)
                }
                showCruiseStatus()
            } else {
                // Turn cruise OFF.
                val sets = automatedSets()
                isCruising = false
                clearCruiseLatches()
                showCruiseStatus(sets)
            }
        }
        // Per-set cancel is no longer an instant opposite-input toggle: it's a HELD gesture (hold the opposite
        // input for the set's duration), handled uniformly for all three sets on the physics thread in physTick.

        return currentControlData
    }

    /**
     * [body] is the armada this ship leads seen as one rigid body, or just this ship when nothing is bound to
     * it. Note that the TURN RADIUS reference below stays the lead hull's own: the armada is deliberately
     * steered at the rate the parent would manage alone, rather than the slower rate its total size implies.
     * The body then delivers that commanded rate against the formation's real inertia.
     */
    private fun applyPlayerControl(control: ControlData, body: ArmadaBody, thrustMultiplier: Double) {

        if (ship == null) return
        val lead = body.lead
        val transform = lead.transform

        // region Player controlled rotation
        val omega: Vector3dc = body.angularVelocity

        // The ship's turn radius, which every turn rate below divides by, and the turn values it runs on: its
        // own from the helm's Turn pop-up, else its category's (see TurnTuning).
        val r = turnRadiusAt(transform.positionInShip)
        val top = Math.toRadians(turnTopSpeedDeg(r))
        // A swaying ship turns at a fraction of her rate (swayTurnCutPct), for the fine work of a berth. Only
        // the rates she is asked to turn at are cut. Her brakes and her heading hold keep their full strength.
        val turnScale = if (swayCommand != 0.0) 1.0 - swayTurnCutPct() / 100.0 else 1.0
        val holdTime = turnHoldSeconds()
        val ramp = turnRampSeconds()

        // === Turn law: engine-independent, with the TURN cruise set (one of the 3 independent sets) ===
        // turnSpeed = base turn rate, never above the top speed. Held past the hold time, the turn climbs in a
        // straight line from the base rate to the top speed over the ramp time.
        val baseCap = min(cfg.turnSpeed / r, top)
        // (D04) Aground she turns at a land rate: her ends swing at landTurnFactor of her land speed, never faster
        // than her base rate afloat (her own Turn setting binds through it), and nothing ramps it up. Ground friction
        // takes its share of it, so grippier ground turns her slower. 0 afloat, and while aligning or disassembling,
        // whose heading belongs to the align controller.
        val landOmega = if (landSpeedMps > 0.0 && !aligning && !disassembling) {
            min(EurekaConfig.SERVER.landTurnFactor.coerceAtLeast(0.0) * landSpeedMps / r, baseCap)
        } else {
            0.0
        }
        // The tap law keeps the config's own delay rather than the ship's hold time: it sizes how far a TAP
        // turns the ship, which is a matter of feel rather than of when a held turn starts to speed up.
        val delay = (cfg.turnAccelDelay * dynamicNow().turnRampMul).coerceAtLeast(0.05)
        val tapRate = baseCap / delay
        val held = abs(turnHold) // continuous turn-hold seconds (measured game-side at fixed 20 TPS)
        val turnKeyHeld = control.leftImpulse != 0.0f
        // Which way the keys turn the hull: swapped astern, like a car's wheel in reverse (see steerAstern).
        val turnIn = if (steerAstern) -signOf(control.leftImpulse) else signOf(control.leftImpulse)
        val dir = turnIn.toDouble()
        // Turn cruise is live only in free flight (never while disassembling/aligning, where yaw must snap to grid).
        val freeFlight = isCruising && !disassembling && !aligning && EurekaConfig.SERVER.enableTurnCruise
        // turnLatched = an orbit is armed (Case B: a turn was active at activation). Else Case A: free,
        // self-centering turning even while cruising (other sets unaffected). Canceling the orbit = hold the
        // OPPOSITE turn for turnCancelHold seconds (the unified per-set cancel block in physTick).
        val turnLatched = freeFlight && cruiseTurning

        // The ramp engages only after holding past the hold time (faster influence / sharper free turn).
        val accelerating = turnKeyHeld && held > holdTime
        val rampFraction = when {
            !accelerating -> 0.0
            ramp <= 0.0 -> 1.0
            else -> ((held - holdTime) / ramp).coerceIn(0.0, 1.0)
        }
        val effCap = (baseCap + (top - baseCap) * rampFraction) * turnScale
        // How fast the ramp climbs, rad/s^2: infinite for a ramp of 0, nothing for a category with no
        // turnAcceleration. With every value at its default this is turnAcceleration / r, as it always was.
        val rampRate = when {
            ramp <= 0.0 -> Double.POSITIVE_INFINITY
            ramp.isInfinite() -> 0.0
            else -> (top - baseCap).coerceAtLeast(0.0) / ramp
        }
        // Rate omega.y changes per second: the tap rate reaches baseCap in `delay`s (so taps stay small), then
        // the ramp's own rate. Also the center brake rate.
        val chase = if (accelerating) max(tapRate, rampRate) else tapRate
        // The maintain branch (a latched orbit rate with no live turn key) converges omega.y to
        // cruiseTurnOmega at a P-rate capped here. A C-captured orbit already sits at its rate, so its gap is
        // tiny and the gentle base cap is plenty. But a MENU-TYPED cruiseTurnOmega starts from omega.y = 0,
        // and on a large ship (r up to maxSizeForTurnSpeedPenalty) baseCap/delay is so small the ship crawls
        // -- it reads as "not turning". Cap the maintain approach at the turnAcceleration rate so a typed rate
        // is reached in ~a second regardless of ship size; the tiny-gap C-cruise hold is unaffected (its
        // error stays well under this cap, so the applied alpha is unchanged).
        // (0.1.4) Off Manual, the hull's own default ramp rate -- exactly turnAcceleration / r on Default, and on Dynamic
        // the slower climb her heft gives her, so a path or typed turn picks up no faster than a held one.
        val categoryRate = if (handlingMode == HandlingMode.MANUAL) cfg.turnAcceleration / r else rampRate.coerceAtMost(cfg.turnAcceleration / r)
        val maintainChase = max(tapRate, categoryRate)

        // A live path command outranks both cruise cases but never the pilot: grabbing the wheel always
        // wins, and pure pursuit simply re-acquires the line once the key is released.
        val pathOmega = pathTurnOmega

        // The release cut-off (turnReleaseCutoff). Letting go of a free turn used to brake at the TAP rate,
        // baseCap / delay: sized so a tap stays small, and 8 to 9 times weaker than a boat's or a submarine's
        // spin-up, so a hard held turn coasted for ten seconds and more and could swing a full circle. The
        // opposite key was no quicker at first, because the hold clock restarts when the key changes direction
        // and the brake stayed at that same tap rate until turnAccelDelay had passed again.
        //
        // Now stopping a turn is one braking EPISODE. It begins when a free turn is let go (or cruise or a route
        // stops commanding it) and when the opposite key is held against the spin. Its rate is fixed at that
        // moment from the spin, so the turn runs straight down to zero within the cut-off however fast it was
        // going, and never brakes softer than the tap rate did. A ship that was simply sitting idle starts none,
        // so its small corrections keep the gentle tap-rate brake. So does a ship aligning or disassembling,
        // whose heading belongs to the align controller.
        val spinSign = signOfD(omega.y(), YAW_STOP_EPS)
        // A latched orbit is left out of the opposite-key brake: there a tap of the opposite key is the fine
        // trim of the orbit rate, and a long hold is its cancel gesture.
        val opposing = turnKeyHeld && !turnLatched && spinSign != 0 && spinSign != turnIn
        val freeRelease = !turnKeyHeld && pathOmega == null && !turnLatched && !aligning && !disassembling
        if (yawBrakeSign != 0 && (spinSign != yawBrakeSign || !(opposing || freeRelease))) yawBrakeSign = 0
        if (yawBrakeSign == 0 && spinSign != 0 && (opposing || (freeRelease && yawCommandedLastTick))) {
            yawBrakeSign = spinSign
            val cutoff = turnCutoffSeconds()
            yawBrakeRate = max(
                if (cutoff <= 0.0) Double.POSITIVE_INFINITY else abs(omega.y()) / cutoff,
                tapRate
            )
        }
        yawCommandedLastTick = turnKeyHeld || pathOmega != null || turnLatched

        val idealAlphaY: Double = when {
            landOmega > 0.0 -> {
                // (D04) Aground: the rate wanted -- the keys', a route's or a locked orbit's, held to the land rate --
                // is chased stiffly (YAW_BRAKE_GAIN, capped in proportion to the land rate), since ground friction
                // eats a softer command whole: at the tap rate a hull never broke free, and once a held key's ramp
                // broke her free she spun up fast (toy model). Nothing wanted, the gentle hold keeps her heading.
                val want = when {
                    turnKeyHeld -> landOmega * dir * turnScale
                    pathOmega != null -> (pathOmega * turnScale).coerceIn(-landOmega, landOmega)
                    turnLatched -> ((cruiseTurnOmega ?: 0.0) * turnScale).coerceIn(-landOmega, landOmega)
                    else -> 0.0
                }
                val landChase = YAW_BRAKE_GAIN * landOmega
                if (want == 0.0) {
                    (0.0 - omega.y()).coerceIn(-chase, chase)
                } else {
                    ((want - omega.y()) * YAW_BRAKE_GAIN).coerceIn(-landChase, landChase)
                }
            }
            turnKeyHeld && yawBrakeSign != 0 -> {
                // Holding the opposite key against the spin: full strength at once, and never softer than
                // letting go would be. The target lies past zero, so the brake runs straight through it and
                // the next tick is an ordinary hold in the new direction.
                val rate = max(yawBrakeRate, rampRate)
                ((effCap * dir - omega.y()) * YAW_BRAKE_GAIN).coerceIn(-rate, rate)
            }
            turnKeyHeld && accelerating ->
                // Held past the hold time: follow the ramp closely, so the turn is at its top speed when the
                // ramp time says it will be. The base law below chases at a gain of 1/s, which on a ramp runs
                // about a second behind it -- the top speed used to arrive a second or more late, and a ramp
                // of 0 would never have looked instant.
                ((effCap * dir - omega.y()) * YAW_BRAKE_GAIN).coerceIn(-chase, chase)
            turnKeyHeld ->
                // Hold to turn: converge toward the base rate in the held direction. The ship starts turning
                // IMMEDIATELY; only after the hold time does effCap climb for a sharper turn (above). Latched
                // or not, the HOLD feel is identical -- the ONLY difference is on RELEASE (below): an
                // armed/latched turn keeps the rate it reached, a free turn re-centers. (Previously a latched
                // hold ADDED influence from zero, so on a big ship nothing perceptible happened until
                // acceleration kicked in and then it lurched; this converges smoothly.)
                (effCap * dir - omega.y()).coerceIn(-chase, chase)
            pathOmega != null ->
                // Following a recorded route: converge to the rate the follower asked for. maintainChase
                // is the right limit here for the same reason it is for a MENU-TYPED cruise rate (see
                // above) -- the command arrives with omega.y at 0 and no hold to ramp it in, so the gentler
                // base cap would leave a large hull visibly failing to make the corner.
                (pathOmega * turnScale - omega.y()).coerceIn(-maintainChase, maintainChase)
            turnLatched ->
                // Released while armed / a menu-typed rate: converge to and hold the locked orbit rate.
                ((cruiseTurnOmega ?: 0.0) * turnScale - omega.y()).coerceIn(-maintainChase, maintainChase)
            yawBrakeSign != 0 ->
                // Let go of a free turn: taper straight down to zero at the episode's rate.
                ((0.0 - omega.y()) * YAW_BRAKE_GAIN).coerceIn(-yawBrakeRate, yawBrakeRate)
            else ->
                // Free and not turning, or aligning: the gentle tap-rate brake holds the heading, as before.
                (0.0 - omega.y()).coerceIn(-chase, chase)
        }

        // While the orbit is armed, track the achieved rate so a held/tapped adjustment sticks once released.
        // (D04) Not aground, where she turns at the land rate: the orbit keeps the rate it was locked at for when
        // she is afloat again.
        if (turnLatched && turnKeyHeld && landOmega == 0.0) {
            // Swaying, the rate she makes is the cut one. The orbit keeps the uncut rate it stands for, so it
            // runs at that once the sway ends.
            if (turnScale > 0.0) cruiseTurnOmega = omega.y() / turnScale
        } else if (turnLatched && turnKeyHeld && turnScale > 0.0 && (cruiseTurnOmega ?: 0.0) == 0.0) {
            // (CP5 review) Unless it has no rate yet, as when C is pressed with A/D held aground: then it takes the
            // land rate the key turns her at, uncut, so she goes on turning when the key is let go, and afloat at
            // that rate until A/D is held there. With none she straightened on release, and afloat the armed turn
            // set held her straight.
            cruiseTurnOmega = landOmega * dir
        }

        // The cosmetic roll follows the commanded yaw acceleration, so a hard stop would throw the hull into
        // just as hard a roll the other way. It is capped at the strongest rate the category's own held turn
        // commands, so the roll out of a turn never exceeds the roll into it, and a ship tuned to spin up
        // faster does not roll any harder for it. Nothing the turn law commanded before the cut-off went past
        // the cap, so an untuned ship banks exactly as it did.
        val bankCap = max(tapRate, categoryRate)

        // The commanded yaw acceleration (which covers both the turn and the brake back to centre, since they
        // share idealAlphaY) plus the cosmetic roll into it. The two are about perpendicular axes, so they add
        // exactly and the body only has to distribute once. Sizing this for the armada's real inertia rather
        // than one hull's is the body's job -- nothing here needs to know how much is bound on.
        // (D04) Aground she has nothing to lean into, so she does not bank.
        val bank = if (landOmega > 0.0) 0.0 else -(idealAlphaY.coerceIn(-bankCap, bankCap))
        val idealAlpha = Vector3d(0.0, idealAlphaY, 0.0)
            .add(getPlayerControlledBankingAlpha(control, lead, bank))
        body.applyAngularAcceleration(idealAlpha)
        // endregion

        body.applyForce(getPlayerForwardVel(control, body).mul(thrustMultiplier))
    }

    /**
     * The roll INTO a turn, as an angular acceleration about the lead's left/right axis. Cosmetic: it banks the
     * hull the way an aircraft leans into a corner.
     *
     * Returns an acceleration rather than a torque because the caller hands it to the body, which is what knows
     * the inertia to convert it against -- one hull's, or the whole armada's.
     */
    private fun getPlayerControlledBankingAlpha(control: ControlData, lead: PhysShip, strength: Double): Vector3d {
        val rotationVector = control.seatInDirection.unitVec3i.toJOMLD()
        lead.transform.shipToWorldRotation.transform(rotationVector)
        rotationVector.y = 0.0
        rotationVector.mul(strength * 1.5)

        return rotationVector
    }

    // Player controlled forward and backward thrust
    private fun getPlayerForwardVel(control: ControlData, body: ArmadaBody): Vector3d {

        val lead = body.lead
        val scaledMass = body.mass * cfg.speedMassScale
        val vel: Vector3dc = body.velocity

        // region Player controlled forward and backward thrust
        // Heading is the LEAD's: the seat that reports "forward" is bolted to the parent.
        val forwardVector = control.seatInDirection.unitVec3i.toJOMLD()
        lead.transform.shipToWorldRotation.transform(forwardVector)
        forwardVector.normalize()

        // (speed) The throttle law moves in m/s, timed against her steady top speed (the 12-08 request; design note
        // 2026-12-08_speed-handling-halt-sway-design). The throttle used to move in throttle units, coasting at a rate
        // set by her mass -- some 89 s on a 35,000 t hull, so she held her speed for minutes once W was let go. Now the
        // speed she is commanded (speedCmd) moves toward each phase's goal at a rate set in seconds (her SpeedLaw, the
        // helm's Speed Handling pop-up), and the throttle is solved back from it at her engines' power (throttleFor).
        // A Ramp, Brake or Release cut-off left at its default runs the old law itself, the throttle its state
        // (pressSpeed, releaseSpeed; design question 7's fallback), so a ship nobody has tuned runs up, taps, sags with
        // heat and brakes exactly as she did, and coasts as she did unless the coast cap cuts it short; one of her own
        // is timed in m/s, so neither engine count nor heat can stretch it. Everything that reads the throttle -- the
        // heat drain, the save, the cruise latch and its cancel, the D05 park test -- reads it as before. The hull
        // still follows the command as a stiff velocity servo, so this is all the inertia she has.
        // One phase a tick, in order:
        //  1. Halt (H held at the helm, or one the pilot stood up from still to finish): to 0 over her Halt time. W and
        //     S do nothing; Follow and a typed speed wait.
        //  2. Follow (a station to keep, no W/S): today's closed loop on the throttle, kept to her law only if she has
        //     a Ramp, Cut-off or Brake of her own, or is coming back from a halt (loopTo).
        //  3. Brake (W/S held against her way): to 0 -- on a grey Brake time the old swing of the throttle, straight on
        //     through 0 when she has no astern delay; on her own, straight down at her top speed over it a second.
        //  4. Stopped (this press braked her, and she has an astern delay): held at 0 while her way dies (the hull lags
        //     the command in the air), then for her Astern delay. A press from a standstill skips it.
        //  5. Ramp (W/S along her way, or from rest): to full over her Ramp time -- or no further than her base speed
        //     until the key has been held her Hold time.
        //  6. Cruise hold (no W/S, the speed set latched): held in m/s at the speed she was left at (cruiseHeld),
        //     glided down only where her engines can no longer make it, back up as they recover, and back to it out
        //     of a halt. A typed speed runs today's trim loop, as Follow does in 2.
        //  7. Release (no W/S, nothing latched: a seated let-go, or a D05 coast): to 0 over her Release cut-off, which
        //     is capped by default (throttleCoastMaxSeconds), so she always stops within it.
        val law = speedLawNow()
        val top = law.top
        val engineForceLinear = pooledForceLinear
        val enginePower = enginePowerOf(cfg, engineForceLinear, scaledMass)
        val headway = vel.dot(forwardVector)
        // (halt) H held at the helm (updateInputHolds, from the helm keys). W and S do nothing under it.
        val halting = haltHold > 0.0
        // A throttle written outside this law -- an anchor, a seat change, an abandoned hull, the typed-speed seed in
        // setCruiseValueMenu, a load -- is taken up as the speed it stands for now, and a cruise she held then holds
        // that. So is one taken up while her engines made nothing (a load, before they report) once they do, as it
        // stands for more then (speedCmdUnpowered); engines that run dry under way and come back are no such case,
        // as her command was hers throughout. Not under a halt, which owns the command: a speed typed then (the helm
        // screen keeps the halt) is picked up by its loop once H is let go. On a ship with a Ramp, Cut-off or Brake of
        // her own a typed speed's seed is not taken up at a jump either: her loop eases there at her law
        // (speedRecovering), as after a halt. And out of a replay, which drove the hull without this law, she starts
        // from the way she has on (speedServoed), so a halt that takes the wheel back eases her down from it.
        if (speedServoed) {
            speedServoed = false
            speedCmd = headway
            speedCmdUnpowered = false
            cruiseHeld = Double.NaN
            oldSpeed = throttleFor(cfg, speedCmd, enginePower)
            speedCmdThrottle = oldSpeed
        } else if (!halting && (oldSpeed != speedCmdThrottle || (speedCmdUnpowered && enginePower != 0.0))) {
            if (law.limited && cruiseTargetSpeedMps != null && !speedCmdThrottle.isNaN()) {
                speedRecovering = true
            } else if (dynamicTypedRise(enginePower)) {
                // (0.1.4) On Dynamic a speed typed above the way she has on is not taken up at a jump either: the
                // typed loop's rise is held to her ramp in loopTo, so a heavy hull gets there at her own pace. A typed
                // speed below it is taken up at once, as ever.
            } else {
                speedCmd = throttleSpeed(cfg, oldSpeed, enginePower)
                speedCmdUnpowered = enginePower == 0.0
                cruiseHeld = Double.NaN
            }
        }
        // The throttle the old law's phases move on: as last solved, or for a throttle written outside the law, the
        // one that stands for the speed she is commanded.
        val lawThrottle = if (oldSpeed == speedCmdThrottle) oldSpeed else throttleFor(cfg, speedCmd, enginePower)
        val keySign = if (halting) 0 else signOf(control.forwardImpulse)
        // A fresh press, or the key let go or swapped, starts afresh: braking, and waiting at a stop.
        if (keySign != speedKeySign) {
            speedBraked = false
            speedStopClock = 0.0
            speedAsternClock = 0.0
        }
        speedKeySign = keySign
        // Follow guidance owns the throttle outright while it is engaged, which is the one way it differs from a
        // route (see [pathTargetSpeed]), and deliberately AHEAD of the latch test: a ship can be told to hold station
        // whether or not it was ever cruising. Yielding the moment a real forward/back input appears is what makes the
        // pilot's throttle authoritative at once; holding that input is separately what ends the follow.
        val followTarget = pathTargetSpeed
        // (halt) A latched cruise keeps the speed she held (cruiseHeld) through a halt and comes back to it once H is
        // let go (the owner, 12-08); a typed speed or a Follow picks up again on its own, kept to her law
        // (speedRecovering) until it has caught up. But a halt that ends because nobody sits at the helm any more
        // (haltSeatLost: the pilot stood up) is no letting go of H: she finishes it and stays stopped (haltStands),
        // a cruise held at 0 and a typed speed dropped, so she never sails off with nobody at the helm.
        if (halting && !haltWas) {
            haltSeatLost = false
            haltStands = false
            if (cruiseHeld.isNaN()) cruiseHeld = speedCmd
        }
        if (!halting && haltWas) {
            if (haltSeatLost) {
                haltSeatLost = false
                haltStands = true
                speedRecovering = false
                cruiseHeld = Double.NaN
                cruiseTargetSpeedMps = null
            } else if (followTarget != null || cruiseTargetSpeedMps != null) {
                speedRecovering = true
            }
        }
        haltWas = halting
        // W or S takes over from all of it. A live forward/back input hands control back to the pilot: drop the exact
        // typed target so driving isn't fought by the trim below.
        if (keySign != 0) {
            cruiseHeld = Double.NaN
            haltStands = false
            speedRecovering = false
            cruiseTargetSpeedMps = null
        }
        // A held cruise speed lasts only while it is what holds her -- the speed set latched, no typed speed, no
        // Follow -- so a typed speed always wins over it, and a Follow that ends leaves her holding the speed she has,
        // not one from before it. A stood-up halt gives way to a typed speed or a Follow the same way.
        if (!cruiseHorizontalActive || followTarget != null || cruiseTargetSpeedMps != null) cruiseHeld = Double.NaN
        if (followTarget != null || cruiseTargetSpeedMps != null) haltStands = false
        // After a brake, still making way against the key: with an astern delay to wait out she waits at 0 for it to
        // die first, though never longer than SPEED_STOP_WAIT_S, so a hull something else keeps moving that way is
        // never left without thrust. With none (the default) S swings on through, as it always did.
        val wayAgainst =
            law.astern > 0.0 && headway * keySign < -SPEED_STOP_HEADWAY && speedStopClock < SPEED_STOP_WAIT_S
        var solved = Double.NaN
        val phase = when {
            halting || haltStands -> {
                speedCmd = approachSpeed(speedCmd, 0.0, law.halt, top)
                if (!halting && speedCmd == 0.0) haltStands = false
                SPEED_HALT
            }
            followTarget != null && keySign == 0 -> {
                // (D06) Held through a splash and the speed-up after it (splashHold), as the typed cruise below is: the
                // speed the splash took is no shortfall of the throttle's, and wound into it she would overshoot her
                // station once she had way on again. (D04) Nor wound past a land ceiling (landHeld).
                if (!splashHold) {
                    val topRef = max(estimateTopSpeed(), 1.0)
                    solved = loopTo(
                        landHeld(
                            (oldSpeed + (followTarget * swaySpeedScale - headway) / topRef * CRUISE_SPEED_TRIM)
                                .coerceIn(-1.0, 1.0)
                        ),
                        loopAim(followTarget), law, enginePower
                    )
                }
                SPEED_LOOP
            }
            keySign != 0 && speedCmd * keySign < 0.0 -> {
                speedCmd = if (law.brakeTau > 0.0) {
                    // Her Brake time left grey: the throttle swings to full the other way as it always did, through 0
                    // and on astern at once -- unless she has an astern delay to wait out at 0 first.
                    val other = throttleSpeed(cfg, keySign.toDouble(), enginePower)
                    val next = pressSpeed(cfg, speedCmd, lawThrottle, other, law.brakeTau, enginePower)
                    if (next * keySign > 0.0 && law.astern > 0.0) 0.0 else next
                } else {
                    brakeSpeed(speedCmd, law.brake, top)
                }
                speedBraked = true
                SPEED_BRAKE
            }
            keySign != 0 && speedBraked && speedCmd == 0.0 && (wayAgainst || speedAsternClock < law.astern) -> {
                if (wayAgainst) speedStopClock += PHYS_DT else speedAsternClock += PHYS_DT
                SPEED_STOPPED
            }
            keySign != 0 -> {
                // Full at her engines' live heat, so a rested bank's sprint past her settled top speed stays.
                val full = throttleSpeed(cfg, keySign.toDouble(), enginePower)
                val held = law.hold <= 0.0 || (abs(fwdHold) >= law.hold && signOfD(fwdHold, 0.0) == keySign)
                val goal = if (held) full else keySign * min(max(law.creep, abs(speedCmd)), abs(full))
                speedCmd = if (law.rampTau > 0.0) {
                    // Her Ramp time left grey: the throttle opens as it always did, so every hull -- a light one with
                    // a big bank too -- runs up, taps and sags with heat exactly as before. Only a fall too sudden for
                    // a sag (a take-off, engines lost) is glided down over her Release cut-off (saggedSpeed).
                    saggedSpeed(speedCmd, pressSpeed(cfg, speedCmd, lawThrottle, goal, law.rampTau, enginePower), law)
                } else {
                    // Her own: to the goal over her Ramp time, in m/s; a goal under her speed (heat sag, a take-off,
                    // engines lost) is glided down to over her Release cut-off, not dropped. (N05)(N15) Toward her
                    // cap, never past it, so her Ramp time is timed to the cap. A grey Ramp above swings the throttle
                    // toward full as it always did, and the clamp after the phases holds her at the cap (B1).
                    val capped = capSpeed(goal)
                    approachSpeed(speedCmd, capped, if (abs(capped) < abs(speedCmd)) law.cutoff else law.ramp, top)
                }
                SPEED_RAMP
            }
            cruiseHorizontalActive -> {
                val target = cruiseTargetSpeedMps
                if (target != null) {
                    // Closed-loop trim: nudge the throttle so the ship's REAL forward speed converges to the typed
                    // m/s, instead of the open-loop oldSpeed = typed / estimateTopSpeed() that drifted with engine
                    // heat and fuel. Aimed at the sway's cut speed (swaySpeedScale below), or it would wind up against
                    // the cut and overshoot once the sway ended. (D06) Not through a splash, (D04) nor past a land
                    // ceiling.
                    if (!splashHold) {
                        val topRef = max(estimateTopSpeed(), 1.0)
                        solved = loopTo(
                            landHeld(
                                (oldSpeed + (target * swaySpeedScale - headway) / topRef * CRUISE_SPEED_TRIM)
                                    .coerceIn(-1.0, 1.0)
                            ),
                            loopAim(target), law, enginePower
                        )
                    }
                } else {
                    // Held in m/s at the speed she was left at (cruiseHeld), so a latched speed no longer drifts with
                    // engine heat: glided down over her Release cut-off where her engines can no longer make it, and
                    // brought back up at her Ramp time as they recover (refuelled, say) or out of a halt.
                    if (cruiseHeld.isNaN()) cruiseHeld = speedCmd
                    // (N05)(N15) No more than her cap allows: under a cap that eases down she glides to it.
                    val most = abs(capSpeed(throttleSpeed(cfg, if (cruiseHeld < 0.0) -1.0 else 1.0, enginePower)))
                    val goal = sign(cruiseHeld) * min(abs(cruiseHeld), most)
                    speedCmd = when {
                        goal == speedCmd -> goal
                        abs(goal) < abs(speedCmd) -> approachSpeed(speedCmd, goal, law.cutoff, top)
                        law.rampTau > 0.0 -> {
                            // (N16) Her Ramp time left grey: the throttle opens toward full as W's does and lands on
                            // the goal, so a cruise taken up again as the anchor lifts (or out of a halt) is back
                            // within her Ramp time. Pressed toward the goal's own throttle it closed exponentially
                            // and took up to three times her Ramp on a capped hull (toy model).
                            val full = throttleSpeed(cfg, sign(goal), enginePower)
                            val next = pressSpeed(cfg, speedCmd, lawThrottle, full, law.rampTau, enginePower)
                            if ((next - goal) * sign(goal) >= 0.0) goal else next
                        }
                        else -> approachSpeed(speedCmd, goal, law.ramp, top)
                    }
                }
                SPEED_HOLD
            }
            else -> {
                // Her Release cut-off left grey and within the cap: the throttle closes as it always did, so a light
                // hull coasts and a tap dies as before, landing on 0 by about her cut-off (releaseSpeed). Else -- her
                // own, or the cap's on a heavy ship -- straight down in m/s, with no hang at the top.
                speedCmd = if (law.coastTau > 0.0) {
                    saggedSpeed(speedCmd, releaseSpeed(cfg, lawThrottle, law, enginePower), law)
                } else {
                    approachSpeed(speedCmd, 0.0, law.cutoff, top)
                }
                SPEED_RELEASE
            }
        }
        if (speedCmd.isNaN()) speedCmd = 0.0
        // (N05)(N15) Her hard caps, whatever the phase (B1: caps, not a reshaped engine curve): a powerful ship reaches
        // hers part-way through the throttle and holds it there, and one that never reaches it runs as before. The
        // caps she runs on now (capAhead, capAstern) ease to a new category's, so a hybrid crossing the waterline
        // glides to her new cap. Clamped, the throttle is solved back from the capped command.
        val capped = capSpeed(speedCmd)
        if (capped != speedCmd) {
            speedCmd = capped
            solved = Double.NaN
        }
        oldSpeed = if (solved.isNaN()) throttleFor(cfg, speedCmd, enginePower) else solved
        speedCmdThrottle = oldSpeed
        // Target speed in REAL m/s from here down: the law's command. As before it is the throttle's base term (the
        // throttle times the engine-less speed, so an engine-less ship tops out at exactly baseSpeed) plus the
        // engines' atan (throttleSpeed), only now solved the other way round.
        var speed = speedCmd

        // (speed) Her engines' power is worked out with the law above (enginePowerOf); here they burn their heat.
        if (engineForceLinear != 0.0) {
            // Engine heat drain: track how much of the engine power is being used this phys tick
            // (full when sprinting, else throttle fraction -- oldSpeed is the smoothed forward
            // impulse, -1..1). onServerTick converts the accumulated total into `consumed`, which
            // EngineBlockEntity subtracts from its heat. Upstream removed its equivalent line in
            // a2f1f7b ("Fixed ships flying way too fast"), silently making heat drain a no-op;
            // this restores the intended fuel-burn feedback loop.
            val consumption = if (control.sprintOn) 1f else min(abs(oldSpeed), 1.0).toFloat()
            physConsumption += consumption
            // Every welded member's engines run at the armada's throttle, so they burn their fuel at it too --
            // otherwise a child's engines would push the formation (its power is pooled above) for free.
            for (member in armadaMembers) member.physConsumption += consumption
        }

        // Damage takes its cut of the WHOLE command -- base speed and engine term together -- and it takes
        // it here, before the drag trim: the trim integrates the gap between commanded and actual speed, so
        // scaled after it, the trim would spend its whole budget winding against the damage. Scaled before,
        // the trim faithfully converges the ship onto the reduced command instead. The typed-cruise loop
        // needs no separate handling -- it trims the throttle, the throttle saturates at 1.0, and full
        // throttle through this multiplier IS the damaged ceiling; asking for more simply means full power,
        // exactly as the clamp comment in setCruiseValueMenu promises. Integrity was published by physTick
        // at the head of this same physics tick.
        speed *= ShipIntegrity.speedMultiplier(damageIntegrity, pirateHelms > 0)

        // A swaying ship creeps ahead and astern at a fraction of her speed (swaySpeedCutPct), so the throttle
        // can walk her into a berth. Taken here with the damage, for the same reason: the drag trim below then
        // converges on the cut speed instead of winding against it. Eased in and out, see swaySpeedScale.
        val swayScaleTarget = if (swayCommand != 0.0) 1.0 - swaySpeedCutPct() / 100.0 else 1.0
        swaySpeedScale += (swayScaleTarget - swaySpeedScale).coerceIn(-SWAY_CUT_RATE * PHYS_DT, SWAY_CUT_RATE * PHYS_DT)
        speed *= swaySpeedScale

        // Drag trim: integrate the shortfall between the speed being asked for and the speed actually
        // being made, so the ship converges on the former instead of stalling out below it (see
        // dragTrimMps). Skipped while a typed cruise target is set, because that path already closes its
        // own loop on real speed by trimming the throttle -- two integrators on one plant would fight.
        // forwardVector is still the unit heading here, so this dot product is the forward component of
        // velocity, which ignores any sideways drift.
        // pathTargetSpeed is excluded for exactly the reason cruiseTargetSpeedMps is: it runs its own closed loop
        // on real speed above, and two integrators correcting the same shortfall wind each other up.
        // (D04) Nor under a land ceiling: the shortfall there is the cap, not drag, and wound up against it the trim
        // would throw her ahead once she is afloat. (D06) Nor through a splash (splashHold), which zeroed it: wound up
        // while she gathers way again on the soft thrust, it carried her some 2.7 m/s past a 25 m/s top speed at the
        // end of it (toy model). Held at 0, it rebuilds afterwards as on any run-up. That covers a throttle cruise
        // latched with no typed speed, which has only this loop.
        // (speed) And only while she holds or gathers speed: under a halt or a stop it bleeds off, so it can never push
        // her through zero, and under a brake too, unless S swings her through 0 as it always did (a grey Brake time
        // and no astern delay), where it winds as it did; on a release it is held as it stands, never more than its
        // share of the speed she is still asked for, so it shrinks with the coast and the coast ends where the law
        // ends it.
        val trimFree = cruiseTargetSpeedMps == null && pathTargetSpeed == null && landCeiling.isNaN() &&
            !splashHold && abs(speed) > DRAG_TRIM_DEAD_ZONE
        val brakeThrough = law.brakeTau > 0.0 && law.astern <= 0.0
        val trimWinds = phase != SPEED_HALT && phase != SPEED_STOPPED && (phase != SPEED_BRAKE || brakeThrough)
        if (trimFree && phase == SPEED_RELEASE) {
            val held = abs(speed) * DRAG_TRIM_MAX_FRACTION
            dragTrimMps = dragTrimMps.coerceIn(-held, held)
        } else if (trimFree && trimWinds) {
            val error = speed - vel.dot(forwardVector)
            // Only correct once the ship is in the last stretch of its run-up. Early in the run the error is
            // most of the target and isn't a shortfall at all, just acceleration still happening; integrating
            // it there would wind the correction far past anything the residual justifies and carry the ship
            // over the top speed the helm advertises, which is meant to be a ceiling. Outside the band the
            // trim is held rather than bled off, so it survives a burst of throttle or a knock off course.
            if (abs(error) < abs(speed) * DRAG_TRIM_BAND) {
                // Bounded so a ship that physically cannot make its speed -- grounded, anchored, or pushing
                // against something -- winds the trim up to a limit and stops, rather than without end.
                val maxTrim = abs(speed) * DRAG_TRIM_MAX_FRACTION
                dragTrimMps = (dragTrimMps + error * DRAG_TRIM_GAIN).coerceIn(-maxTrim, maxTrim)
            }
        } else {
            dragTrimMps *= DRAG_TRIM_RELEASE
        }
        // (N05)(N15) The trim may lift her target past her cap only by the shortfall she still has under it, so it
        // closes a drag shortfall at the cap but never carries her through it. Unguarded it wound up through a run-up
        // that met the cap and threw a light airship 2 m/s past her 30 for a few seconds (toy model).
        if (speed > 0.0 && speed + dragTrimMps > capAhead) {
            dragTrimMps = min(dragTrimMps, capAhead - speed + max(capAhead - headway, 0.0))
        } else if (speed < 0.0 && speed + dragTrimMps < -capAstern) {
            dragTrimMps = max(dragTrimMps, -capAstern - speed - max(capAstern + headway, 0.0))
        }
        speed += dragTrimMps

        // Corner ceiling: a route can ask for a turn tighter than the hull can hold at the speed it is making,
        // and the ship then runs wide and has to converge back. The follower works out the fastest speed at
        // which this hull can actually stay on the line through what is coming up, and that lands here as a
        // CEILING -- clamped, never raised, and never sign-flipped, so a slower throttle setting stays slower
        // and reverse stays reverse. The pilot keeps the throttle; the route only ever asks for less of it.
        pathSpeedCap?.let { cap -> speed = speed.coerceIn(-cap, cap) }

        // Target velocity, already in m/s. This used to be scaled by baseSpeed a SECOND time here, which
        // was right for the base term (it cancelled the /3 above) but silently tripled the engine term as
        // well -- so maxSpeedFromEngines = 24 actually commanded ~72 m/s, and the helm's "Top Speed"
        // readout, which mirrors this function up to that multiply, reported exactly a third of the real
        // cap. The base term now carries its own baseSpeed conversion, so the engine term is added in m/s
        // and the config key finally means what it says.
        forwardVector.mul(speed)

        // Sway: a sideways speed on top of the heading's, + to starboard, eased in and out at SWAY_RAMP so it
        // never kicks the hull. The controller below then holds the hull to it like any other target speed.
        swayNow += (swayCommand - swayNow).coerceIn(-SWAY_RAMP * PHYS_DT, SWAY_RAMP * PHYS_DT)
        if (swayNow != 0.0) {
            // Starboard is ahead x up, which in the ship's own frame is (-z, 0, x) of the seat's facing.
            val seat = control.seatInDirection
            val starboard = Vector3d(-seat.stepZ.toDouble(), 0.0, seat.stepX.toDouble())
            lead.transform.shipToWorldRotation.transform(starboard)
            forwardVector.add(starboard.mul(swayNow))
        }

        // (D04) Aground, the speed she is asked for, sway and all, is capped at her land ceiling, so engines buy her
        // no more than her land speed. Scaled, so it keeps its heading. Whether it cut, and which way, is kept for
        // the throttle loops at the top of the next tick (landCapSign, landHeld).
        landCapSign = 0
        if (!landCeiling.isNaN()) {
            val wanted = forwardVector.length()
            if (wanted > landCeiling) {
                forwardVector.mul(landCeiling / wanted)
                landCapSign = when {
                    speed > 0.0 -> 1
                    speed < 0.0 -> -1
                    else -> 0
                }
            }
        }

        val playerUpDirection = lead.transform.shipToWorldRotation.transform(Vector3d(0.0, 1.0, 0.0))
        val velOrthogonalToPlayerUp = vel.sub(playerUpDirection.mul(playerUpDirection.dot(vel)), Vector3d())

        // Velocity-error P controller: the target is a true ceiling, since overshooting it flips the sign.
        val forwardForce = forwardVector.sub(velOrthogonalToPlayerUp).mul(scaledMass)

        return forwardForce
    }

    // Player controlled elevation. [mass] and [balloonForceProvided] are the ARMADA's (pooled), so a formation
    // climbs on the lift it carries as a whole rather than on whatever the lead hull happens to hold.
    // (D07) The rate asked for here is now the rate she makes: the elevation force feeds the drag forward, where it
    // used to take half of it. A climb is the base rate plus the balloons' bonus, as before, (N08) held to her climb
    // cap (climbCapMps: CLIMB_CEILING, or her top speed with the engines running now, whichever is less); a descent is
    // the descent rate, never past DESCENT_CEILING. How fast she truly climbs is still what her spare lift can carry,
    // up to that cap (A2: spare lift keeps a bonus under it), so a hull with little spare lift (1.2x, ~2 m/s) climbs
    // as slowly as before: lifting her faster would take force her balloons do not have (an open question).
    // (N36) On the vertical set in force, [set] (verticalSet): the Dive set's top rise and dive under the depth hold,
    // the Climb set's top climb and descent while her balloons fly her, her category's rates otherwise, as before
    // (climbTopOf, descendRateOf). A top of her own is a ceiling: her lift and her climb cap still hold her under it.
    private fun getPlayerUpwardVel(
        control: ControlData,
        mass: Double,
        balloonForceProvided: Double,
        set: Int
    ): Vector3d {
        if (control.upImpulse == 0.0f) return Vector3d(0.0, 0.0, 0.0)
        val up = control.upImpulse.toDouble()
        val rate = if (up < 0.0) {
            max(up * descendRateOf(set), -DESCENT_CEILING)
        } else {
            // Smoothing for how the elevation scales as you approaches the balloonElevationMaxSpeed (climbTopOf)
            min(up * climbTopOf(set, balloonForceProvided / mass), climbCapMps)
        }
        return Vector3d(0.0, rate, 0.0)
    }

    /**
     * (N36) What Space asks of her at full on [set], m/s, before her climb cap: under the depth hold the Dive set's top
     * rise, the submarine's by default and never a balloon bonus, since her balloons give a dived hull nothing; while
     * her balloons fly her the Climb set's, the base rate plus her balloons' bonus at [lift] (their lift per kg of her)
     * on climbPreset's numbers, under a top of her own; otherwise her category's base rate and bonus, as before.
     */
    private fun climbTopOf(set: Int, lift: Double): Double = when (set) {
        VerticalTuning.DIVE -> own(diveTopUp).let { if (it >= 0.0) it else EurekaConfig.SUBMARINE.baseImpulseElevationRate }
        VerticalTuning.CLIMB -> {
            val c = climbPreset()
            val full = c.baseImpulseElevationRate + smoothing(2.0, c.balloonElevationMaxSpeed, lift)
            own(climbTopUp).let { if (it >= 0.0) min(it, full) else full }
        }
        else -> cfg.baseImpulseElevationRate + smoothing(2.0, cfg.balloonElevationMaxSpeed, lift)
    }

    /**
     * (N36) What V asks of her at full on [set], m/s, before DESCENT_CEILING: the Dive set's top dive or the Climb
     * set's top descent, the submarine's and climbPreset's by default; otherwise her category's descent rate, as
     * before.
     */
    private fun descendRateOf(set: Int): Double = when (set) {
        VerticalTuning.DIVE -> own(diveTopDown).let { if (it >= 0.0) it else EurekaConfig.SUBMARINE.baseImpulseDescendRate }
        VerticalTuning.CLIMB -> own(climbTopDown).let { if (it >= 0.0) it else climbPreset().baseImpulseDescendRate }
        else -> cfg.baseImpulseDescendRate
    }

    /**
     * (N36) The numbers the Climb set's defaults come from: the airship's -- her balloons fly her on them whatever her
     * category, a balloons-only hull on the water too, as she always flew there -- bar a hybrid not yet clear of the
     * water, who climbs on her category's (a boat's) until she is, as she always has, so a ship nobody has tuned
     * climbs as before. Values of her own apply either way. Either thread: activeProfile and isHybrid are published.
     */
    private fun climbPreset(): EurekaConfig.ShipHandling =
        if (isHybrid && activeProfile != ControlProfile.AIRSHIP) cfg else EurekaConfig.AIRSHIP

    /**
     * (N36) The elevation law's rate, one physics tick on toward [want], m/s (+ up): on her Climb set's ramps and stop
     * while her balloons fly her ([set]), each her default until she sets it; otherwise, and for every default, the old
     * law -- a climb and a let-go at once, V's descent eased in at DESCENT_EASE. A time of her own is timed against her
     * top climb at [lift] (her balloons' lift per kg of her) within her climb cap, or against her top descent. A
     * route's or a followed ship's rate ([servo]) is always eased on the old law: it is a servo on her height already.
     */
    private fun easeClimb(want: Double, set: Int, lift: Double, servo: Boolean): Double {
        val now = climbEased
        val inf = Double.POSITIVE_INFINITY
        if (set != VerticalTuning.CLIMB || servo) return slewVertical(now, want, inf, DESCENT_EASE, inf)
        val top = max(min(climbTopOf(set, lift), climbCapMps), abs(want))
        val bottom = max(min(descendRateOf(set), DESCENT_CEILING), abs(want))
        return slewVertical(
            now, want,
            slewRateOf(own(climbRampUp), top, inf),
            slewRateOf(own(climbRampDown), bottom, DESCENT_EASE),
            slewRateOf(own(climbStop), maxOf(if (now > 0.0) top else bottom, abs(now), STOP_REF_MIN), inf)
        )
    }

    /**
     * (N36) The depth hold's rate, one physics tick on toward [want], m/s (+ up), on her Dive set's ramps and stop:
     * each at once until she sets it, as the hold always drove, and a time of her own timed against her top rise
     * within her climb cap, or against her top dive. A route's or a followed ship's rate ([servo]) is driven at once.
     */
    private fun easeDive(want: Double, servo: Boolean): Double {
        if (servo) return want
        val now = diveEased
        val inf = Double.POSITIVE_INFINITY
        val top = max(min(climbTopOf(VerticalTuning.DIVE, 0.0), climbCapMps), abs(want))
        val bottom = max(min(descendRateOf(VerticalTuning.DIVE), DESCENT_CEILING), abs(want))
        return slewVertical(
            now, want,
            slewRateOf(own(diveRampUp), top, inf),
            slewRateOf(own(diveRampDown), bottom, inf),
            slewRateOf(own(diveStop), maxOf(if (now > 0.0) top else bottom, abs(now), STOP_REF_MIN), inf)
        )
    }

    /** (N36) A ramp's or a stop's rate, m/s per second: [top] over a [time] of hers, at once at 0 s, else [unset]. */
    private fun slewRateOf(time: Double, top: Double, unset: Double): Double = when {
        time < 0.0 -> unset
        time <= 0.0 -> Double.POSITIVE_INFINITY
        else -> top / time
    }

    /**
     * (N36) A vertical rate [now], m/s (+ up), one physics tick on toward [want]: first eased off -- toward 0, or down
     * to a smaller rate the same way -- at [stop], then built into a climb at [up] or a descent at [down], each in m/s
     * per second, POSITIVE_INFINITY for at once. Eased off at once, the whole tick is left to build the other way,
     * which is the old law exactly: it dropped a climb at once and eased V's descent in from 0.
     */
    private fun slewVertical(now: Double, want: Double, up: Double, down: Double, stop: Double): Double {
        var rate = now
        var time = PHYS_DT
        val off = when {
            rate > 0.0 && want < rate -> max(want, 0.0)
            rate < 0.0 && want > rate -> min(want, 0.0)
            else -> rate
        }
        if (off != rate) {
            val need = abs(off - rate)
            if (need > stop * time) return rate + sign(off - rate) * stop * time
            time -= need / stop
            rate = off
        }
        if (time <= 0.0) return rate
        return when {
            want > rate -> min(want, rate + up * time)
            want < rate -> max(want, rate - down * time)
            else -> rate
        }
    }

    /**
     * (N38) Whether no hull of her formation has submarineSurfaceShare of its height out of the water (exposedShareOf):
     * a submarine stays one while that holds. Hers and her pooled members' (armadaMembers). Physics thread. The key is
     * held to 0..1: above 1 no hull could ever reach it, and she would stay a submarine until she left the water.
     */
    private fun underSurfaceShare(): Boolean {
        val share = EurekaConfig.SERVER.submarineSurfaceShare.coerceIn(0.0, 1.0)
        if (exposedShareOf(this) >= share) return false
        for (member in armadaMembers) if (exposedShareOf(member) >= share) return false
        return true
    }

    /**
     * (N38) How much of hull [c]'s height is out of the water, 0..1, off her wheels' reads (ShipHelmBlockEntity): her
     * world box's height less her keel's depth under the surface, over that height. 0 while she is under water outright
     * (fullySubmerged), and 1 while her keel depth is not known, so a hull not read yet counts as surfaced.
     */
    private fun exposedShareOf(c: EurekaShipControl): Double {
        if (c.fullySubmerged) return 0.0
        val depth = c.keelDepth
        val height = c.hullHeight
        if (depth < 0.0 || !(height > 0.0)) return 1.0
        return ((height - depth) / height).coerceIn(0.0, 1.0)
    }

    /**
     * (N37) The share of the swell a dived submarine feels: submarineWaveShare with her top just under the surface,
     * falling by e every submarineWaveFadeDepth blocks her top sits deeper -- her keel's depth less her height, the
     * lead hull's, and 0 while it is not known. Physics thread.
     */
    private fun subWaveGoal(): Double {
        val s = EurekaConfig.SERVER
        val depth = keelDepth
        val height = hullHeight
        val scanTop = if (depth < 0.0 || !(height > 0.0)) 0.0 else max(0.0, depth - height)
        // (N37 review) And against the sea level VS2's bob is measured from, the deeper of the two: in the open sea
        // they agree, on the seabed or under a roof only the sea level knows; above it (a lake) it reads 0.
        val seaTop = hullTopBelowSea.let { if (it.isNaN()) 0.0 else max(0.0, it) }
        val top = max(scanTop, seaTop)
        val fade = s.submarineWaveFadeDepth
        return s.submarineWaveShare.coerceIn(0.0, 1.0) * (if (fade > 0.0) exp(-top / fade) else 1.0)
    }

    /**
     * (N37) Publishes her share of the swell (subWaveScale) in SubWaves for every hull of her formation ([body]: her
     * own and each child pooled this tick) while it is under the full swell, and hands the whole swell back to each
     * hull she gave a share that is no longer hers, or to all of them once it is full again. Physics thread.
     */
    private fun publishSubWaves(body: ArmadaBody, inSea: Boolean) {
        val scale = subWaveScale
        for (i in 0 until waveHeldCount) {
            val id = waveHeld[i]
            if (scale >= 1.0 || !bodyHolds(body, id)) SubWaves.clear(id)
        }
        waveHeldCount = 0
        if (scale >= 1.0) {
            waveSharedS = 0.0
            return
        }
        if (waveHeld.size < body.size) waveHeld = LongArray(body.size)
        for (i in 0 until body.size) {
            val id = body.memberAt(i).id
            SubWaves.set(id, scale)
            waveHeld[waveHeldCount++] = id
        }
        // (N37 review) A second into a share, VS2's bob has pushed her wet hulls dozens of times through the mixin if
        // it applied: if it never ran, that is logged once (the hook is require = 0 and would otherwise fail unseen).
        // (N37 review) Counted only while a hull of hers is in the sea ([inSea]): VS2's bob runs nowhere else, so a
        // lake dive says nothing about the mixin.
        if (inSea) waveSharedS += PHYS_DT
        if (waveSharedS >= SUB_WAVE_HOOK_CHECK_S) SubWaves.checkHook()
    }

    /** (N37) Whether the hull with ship id [id] is one of [body]'s this tick. */
    private fun bodyHolds(body: ArmadaBody, id: Long): Boolean {
        for (i in 0 until body.size) if (body.memberAt(i).id == id) return true
        return false
    }

    /** (N37) Every hull she gave a share of the swell has all of it back, hers too: she no longer leads a dive. */
    private fun releaseSubWaves() {
        for (i in 0 until waveHeldCount) SubWaves.clear(waveHeld[i])
        waveHeldCount = 0
        subWaveScale = 1.0
        waveSharedS = 0.0
    }

    /**
     * How many of the cruise sets -- speed, turn, vertical, sway -- are currently holding a value for the
     * pilot. This is what separates the two names the status line goes under: one set is a ship holding
     * one thing while you steer the rest, and that is cruise control; two or more and the ship is flying
     * itself, which is an auto-pilot.
     */
    private fun automatedSets(): Int =
        (if (cruiseHorizontalActive) 1 else 0) +
            (if (cruiseTurning) 1 else 0) +
            (if (cruiseVerticalActive) 1 else 0) +
            (if (cruiseSwayActive) 1 else 0)

    /**
     * [sets] is passed explicitly by the switching-OFF paths, because half of them clear the latches
     * before saying so and half after -- read live, the same shutdown would announce two different things
     * depending on which route reached it. Captured before the clear, the line always names the thing that
     * was actually switched off.
     */
    private fun showCruiseStatus(sets: Int = automatedSets()) {
        val autoPilot = sets >= 2
        // English inlined rather than a translation key, because this now goes through PathMessages, which
        // carries a String. Resolving a mod key server-side returns the key itself on a dedicated server --
        // MC's Language only ever loads minecraft's -- and every other message in this mod is a literal for
        // exactly that reason. The four hud.vs_eureka.*_cruising keys are retired with this change.
        val line = when {
            isCruising && autoPilot -> "Auto-Pilot enabled"
            isCruising -> "Cruise control enabled"
            autoPilot -> "Auto-Pilot disabled"
            else -> "Cruise control disabled"
        }
        val seated = seatedPlayer as? ServerPlayer ?: return
        // Four of this function's six callers run on the PHYSICS thread (see physTick), and the HUD send
        // reads Fabric's declared-channel set. Hop to the game thread rather than reason about whether
        // that set is safe to touch mid-tick: a status line is worth exactly zero tempo.
        (seated.level() as? ServerLevel)?.server?.execute {
            PathMessages.send(seated, line, PathMessages.Kind.GOOD, PathMessages.Topic.CRUISE_STATUS)
        }
    }

    // Clears any locked turn-cruise orbit. Called on EVERY cruise-end path (toggle off, opposite-input
    // cancel, anchor, dismount-while-not-cruising, reload with no captured course) so the persisted
    // cruiseTurning flag -- which the stabilize() yaw gate reads -- can never outlive the orbit.
    private fun clearCruiseTurn() {
        cruiseTurnOmega = null
        cruiseTurning = false
        turnIntentSign = 0
        turnCancel.reset()
    }

    // Clears ALL the cruise latch sets (horizontal / vertical / turn / sway) -- used on the whole-cruise-end paths
    // (C toggled off, anchored, dismount-while-not-cruising, reload with no captured course).
    private fun clearCruiseLatches() {
        cruiseHorizontalActive = false
        cruiseVerticalActive = false
        cruiseVerticalRate = 0.0f
        cruiseTargetSpeedMps = null
        fwdIntentSign = 0
        vertIntentSign = 0
        fwdCancel.reset()
        vertCancel.reset()
        clearCruiseTurn()
        clearCruiseSway()
    }

    // Ends a sway. Its sideways speed eases out from wherever it had got to rather than stopping dead.
    private fun clearCruiseSway() {
        cruiseSwayActive = false
        cruiseSwaySpeed = 0.0
        swayIntentSign = 0
        swayCancel.reset()
    }

    // Ends the vertical set alone. Flight off does this, so a dive the cruise was holding can't wait out the
    // landing and carry on the moment she flies again.
    private fun clearCruiseVertical() {
        cruiseVerticalActive = false
        cruiseVerticalRate = 0.0f
        vertIntentSign = 0
        vertCancel.reset()
    }

    // Whether a sway could run right now: a boat under her sway gate, or one already swaying (swayAllowed).
    private fun canSway(): Boolean = swayAllowed && activeProfile == ControlProfile.BOAT

    // (N03) The sway the pilot's keys ask for, -1 to port .. +1 to starboard, given the vertical [up] they send: the
    // arrows while she can sway (swayKeys), else a controller's D-pad up or down while it sways her (padSway).
    private fun swayInput(up: Float): Float = when {
        !swayKeys -> 0.0f
        swayKeyAxis != 0 -> swayKeyAxis.toFloat()
        padSway -> up
        else -> 0.0f
    }

    /**
     * The ship's headway in m/s: its velocity along the way [seatDir] faces, + ahead and - astern. With no
     * heading to measure along, all of the horizontal speed counts.
     */
    private fun surgeOf(lead: PhysShip, vel: Vector3dc, seatDir: Direction?): Double {
        if (seatDir == null) return sqrt(vel.x() * vel.x() + vel.z() * vel.z())
        val ahead = Vector3d(seatDir.stepX.toDouble(), seatDir.stepY.toDouble(), seatDir.stepZ.toDouble())
        lead.transform.shipToWorldRotation.transform(ahead)
        return vel.dot(ahead)
    }

    private fun signOf(v: Float): Int = if (v > 0.0f) 1 else if (v < 0.0f) -1 else 0
    private fun signOfD(v: Double, eps: Double): Int = if (v > eps) 1 else if (v < -eps) -1 else 0

    // One game tick (1/20 s) of SIGNED continuous-hold accounting for an axis (sign = held direction, abs =
    // seconds): 0 on release, one signed tick on a fresh press / direction flip, else accumulate.
    private fun accumSigned(impulse: Float, prev: Double): Double {
        val sign = signOf(impulse)
        if (sign == 0) return 0.0
        return if (sign == signOfD(prev, 0.0)) prev + sign * 0.05 else sign * 0.05
    }

    // Accumulates per-axis signed hold time on the fixed-rate GAME thread (physics TPS is variable). Called
    // once per game tick from the helm (guarded against multiple helms). The physics thread reads abs() for the
    // turn-acceleration phase and abs()+sign() for the per-set hold-to-cancel gesture (one atomic read each).
    // (N03)(halt) [seated]: a pilot sits at the helm. The helm keys (helmKeysIn) count only while one does and their
    // lease runs, so a dropped packet, a crash or a dismount lets go of the sway and the halt within a second. A W or S
    // held under a halt is no hold at all, so it cannot cancel a cruise she is halted under.
    fun updateInputHolds(gameTime: Long, forwardImpulse: Float, leftImpulse: Float, upImpulse: Float, seated: Boolean) {
        if (gameTime == turnHoldLastGameTick) return
        turnHoldLastGameTick = gameTime
        val keys = if (seated && gameTime <= helmKeysUntil) helmKeysIn else 0
        val halt = keys and HelmKeyInput.HALT != 0
        swayKeyAxis = (if (keys and HelmKeyInput.SWAY_STARBOARD != 0) 1 else 0) -
            (if (keys and HelmKeyInput.SWAY_PORT != 0) 1 else 0)
        padVertical = keys and HelmKeyInput.PAD_VERTICAL != 0
        // (halt) A halt that ends because nobody sits at the helm any more -- the pilot stood up -- is no letting go of
        // H (getPlayerForwardVel: haltStands). Written ahead of haltHold, which the physics reads first.
        if (haltHold > 0.0 && !halt && !seated) haltSeatLost = true
        haltHold = if (halt) haltHold + 0.05 else 0.0
        // (N03) The arrows count as held only while they sway her (swayKeys): above her gate they do nothing, so a
        // camera mod on them (Shoulder Surfing) can neither take a replay's wheel back nor keep a Follow in contact.
        swayHold = if (swayKeys) accumSigned(swayKeyAxis.toFloat(), swayHold) else 0.0
        turnHold = accumSigned(leftImpulse, turnHold)
        fwdHold = if (halt) 0.0 else accumSigned(forwardImpulse, fwdHold)
        vertHold = accumSigned(upImpulse, vertHold)
    }

    var powerLinear = 0.0
    var powerAngular = 0.0
    var anchors = 0 // Amount of anchors
        set(v) {
            field = v; deleteIfEmpty()
        }

    // Counted on the GAME thread and read on the PHYSICS thread -- by this ship, and across the armada by every
    // other member, since one anchor holds the whole vessel ([armadaAnchored]). Volatile for that cross-thread,
    // cross-ship read.
    @Volatile
    var anchorsActive = 0 // Anchors that are active

    // balloons/floaters are counted on the GAME thread and read on the PHYSICS thread -- by this ship, and by
    // the parent when this one is a welded armada member, which pools them across the formation. Volatile for
    // that cross-thread, cross-ship read.
    @Volatile
    var balloons = 0 // Amount of balloons
        set(v) {
            field = v; deleteIfEmpty()
        }

    var helms = 0 // Amount of helms
        set(v) {
            // (0.1.4) A hull that has had a wheel keeps her control for good ([governed]). Read off the OLD count as well as
            // the new one: Jackson writes the saved field straight in (setters are invisible to it), so a ship loaded from
            // an older save is marked by the very step that takes her last wheel away, before deleteIfEmpty looks.
            if (field > 0 || v > 0) governed = true
            field = v; deleteIfEmpty()
        }

    // (0.1.4) Whether this hull has ever had a wheel aboard. A governed hull keeps this control when her last wheel goes, so
    // she founders, latches a wreck and comes apart like any other: a hull with no floaters, balloons or anchors used to
    // lose it to deleteIfEmpty the moment her wheel broke, and was left a bare VS2 body that sank or floated on its own
    // and never broke up (12-16, the uncategorized vessel on the seabed). PERSISTED. Game thread only.
    var governed = false

    // How many of those helms are pirate-marked wheels. Nonzero means this hull is a raider, which is the
    // only thing the damage repercussions need to know to pick her thresholds (ShipIntegrity.band) -- and
    // it answers on the PHYSICS thread, which is why the question is a counted field here rather than a
    // lookup in the pirate manager's game-thread maps. Counted exactly as `helms` is: at assembly, and one
    // step per wheel placed or broken. No deleteIfEmpty -- zero is the normal state of nearly every ship.
    // Conquest keeps itself honest for free: breaking the marked wheel is what takes the ship, and the
    // same break drops this to zero, so the prize sails under the player numbers from that tick on.
    @Volatile
    var pirateHelms = 0

    // The Fire at Will standing order (see crew/FireAtWill): PERSISTED, because an order given is an order
    // given -- a ship left under it should still be under it after a relog, exactly as Keep Active is. The
    // three clocks beside it are not: a target and a stagger are a second of bookkeeping, and reloading
    // mid-broadside should re-scan rather than resume a fight that may be long over.
    var fireAtWill = false

    @JsonIgnore @Volatile var fireAtWillTarget = 0L
    @JsonIgnore @Volatile var fireAtWillNextScanAt = 0L
    @JsonIgnore @Volatile var fireAtWillNextShotAt = 0L

    // (0.1.4) Guns this ship's crew swung under Fire at Will, interleaved [breech shipyard pos, traverse, ...], so exactly
    // those swing back when the target is lost or the order ends, after a relog too. Saved. Game thread only.
    var fireAtWillSwung: ArrayList<Long> = ArrayList()

    // The SHIFT+G wheel (crew/GunOrders). On Mark fires on the captain's G and only then. Neither it nor the name of
    // the captain who gave an order is saved: an order belongs to a captain aboard to give it, so the watch strikes
    // a reloaded Fire at Will, whose captain it cannot know, and a ship comes back at cease fire.
    @JsonIgnore @Volatile var onMark = false
    @JsonIgnore @Volatile var fireOrderBy: java.util.UUID? = null

    /** Fire at Will holds until this game tick: the captain is holding G. */
    @JsonIgnore @Volatile var holdFireUntil = 0L

    // The Operations book's remembered settings -- the terminal memory. Every wheel on the hull projects
    // ONE book, so what a captain last ordered is a fact about the SHIP, persisted with it: counts, sides,
    // modes and the round last loaded seed the book at open, at any wheel, after any relog or restart.
    // Written when an ORDER fires (assign, restock, angle/power) -- never when a widget is merely fiddled
    // -- so a value typed but not sent still dies with the screen, exactly as it always has. Sides, modes
    // and the ammo pair are stored as the enums' ordinals (the wire format throughout the ops channel);
    // the ammo pair is -1 until a shot restock has ever named one. `opsRemembered` is the seal: until any
    // order fires on this hull, the book keeps the captain's own client-side habits instead of stomping
    // them with defaults. See CrewOperations.rememberOps and OpsMemory.
    var opsRemembered = false
    var opsGunnerCount = 0
    var opsFireCount = 0
    var opsCrewSide = 2 // CrewOperations.Side.BOTH
    var opsCtrlSide = 2
    var opsShotSide = 2
    var opsCrewMode = 0 // CrewOperations.AssignMode.KEEP
    var opsFireMode = 0
    var opsAmmoBall = -1
    var opsAmmoCharge = -1

    // (0.1.5) What that round is enchanted with (RoundEnchants.signature), "" for nothing.
    var opsAmmoEnchants = ""

    // The decks those three scopes point at, 0 = all. Beside the sides because they are half of the same
    // knob -- a side remembered without its deck is the half-answer that made re-opening the book feel
    // like it had forgotten something. The restock's is its OWN: it used to borrow the cannon controls'.
    var opsCrewLayer = 0
    var opsCtrlLayer = 0
    var opsShotLayer = 0

    @Volatile
    var floaters = 0 // Amount of floaters * 15
        set(v) {
            field = v; deleteIfEmpty()
        }

    // Captured at assembly (ShipHelmBlockEntity.assemble) and persisted as part of this attachment so the
    // helm menu can show ship stats: `engines` drives the top-speed estimate, `assembledBlocks` is the
    // non-air block count shown as "Blocks:". Plain vars (no deleteIfEmpty) so they never drop the attachment.
    var engines = 0
    var assembledBlocks = 0

    // The ship's block count RIGHT NOW, kept honest by ShipIntegrity.onSetBlock one delta at a time --
    // every block shot off, burned away, mined or repaired moves it the moment it happens. Against
    // assembledBlocks this is the hull's integrity, which is what the damage repercussions run on.
    var currentBlocks = 0

    // Whether currentBlocks has ever been established from a REAL count -- an assembly, or the one-time
    // census ShipIntegrity.census takes of a ship that predates the count. False means currentBlocks is
    // meaningless (integrity reads 100 and no deltas apply), and false is exactly what every ship from an
    // older save loads with, which is what gets a pre-damaged hull its true count instead of a guess: the
    // first version of this seeded old ships AT their baseline, and a ship shot half to pieces before the
    // feature existed then read 81% while the shipwright could plainly count 41% of it still standing.
    var blocksCounted = false

    // ---- Hull-weighted damage (0.1.4). See ShipIntegrity. ----
    // Which damage model this hull's numbers are in: 0 = before this existed (integrity is still the plain
    // currentBlocks/assembledBlocks ratio until the helm's next tick folds the old losses in), DAMAGE_MODEL =
    // weighted. Every assembly stamps the current model.
    var damageModel = 0

    // The weighted damage this hull carries (sum of the weights of the blocks lost and not yet put back), and
    // how many blocks that is. Written on the game thread, read every physics tick by integrityPercent.
    @Volatile var damageLost = 0.0
    @Volatile var damageLostCount = 0

    // Losses from before the weighted model, carried over at weight 1 with no positions known. Any block
    // placed aboard repairs one of these first, which is how repairs worked when they were made.
    var legacyLost = 0

    // Blocks players took off her for free (out of a fight) while she still carried old losses. A placement with no
    // loss recorded where it lands puts one of these back before it repairs an old loss, so breaking and replacing a
    // block -- or harvesting cane that grows back -- comes out even, as it did under the old count.
    var legacyCredit = 0

    // Where a placement repaired one of those old losses. Mining that block back out for free puts the loss back, so placing
    // blocks and taking them away again comes out even too. Saved; at most as many as the old losses carried over.
    private var legacyHealed: ArrayList<Long> = ArrayList()
    @JsonIgnore private var legacyHealedSet: HashSet<Long>? = null

    private fun legacyHealedSet(): HashSet<Long> = legacyHealedSet ?: HashSet(legacyHealed).also { legacyHealedSet = it }

    /** A placement at [pos] repaired an old loss: remember where. */
    fun noteLegacyHealed(pos: Long) {
        if (legacyHealedSet().add(pos)) legacyHealed.add(pos)
    }

    /** Whether any placement's repair of an old loss is still standing, to be taken back if it is mined out. */
    fun hasLegacyHealed(): Boolean = legacyHealed.isNotEmpty()

    /** Forget that [pos] repaired an old loss; true when it had. */
    fun forgetLegacyHealed(pos: Long): Boolean {
        if (!legacyHealedSet().remove(pos)) return false
        legacyHealed.remove(pos)
        return true
    }

    // The hull's height bands, in shipyard Y: the bottom layer and the height at assembly. The keel and the
    // halves are measured against these, never against the live shipAABB, which shrinks as she is shot away.
    var damageBandMinY = 0
    var damageBandHeight = 0

    // (0.1.4) What her own blocks float her on, measured at assembly (BuoyancyMath.FloatPlan): m^3 of her solid blocks under
    // the Auto-Shipwright's waterline, and under her freeboard less the deck guard. -1 until a 0.1.4 assembly measures her,
    // and every reader then falls back to the old mass-only counts.
    var floatVolume = -1.0
    var floodVolume = -1.0

    // (0.1.4) Her block count when that was measured: built onto or shot away by a tenth since, she is measured again
    // (ShipHelmBlockEntity), and a hull from before 0.1.4 (-1) is measured on her first tick.
    var floatBlocks = -1

    // (0.1.4) The whole vessel's float volume, gathered in physTick with her mass: her own, plus every welded member's;
    // -1 when any of them is unmeasured, NaN before the first gather.
    @JsonIgnore @Volatile private var pooledFloatVolume = Double.NaN

    // Every counted loss not yet repaired, interleaved [shipyard pos, weight as double bits, ...], so that a
    // block put back exactly where one was lost repairs exactly that loss and nothing else. Saved; the index
    // below is rebuilt from it on first use after a load. Game thread only.
    private var hullDamage: ArrayList<Long> = ArrayList()

    // (0.1.4) Balloons the Auto-Shipwright fitted aboard, by SHIPYARD position, and the registry id of the sail each
    // replaced (FittedSails) -- what Fit Sails puts back. Saved; every wheel aboard mirrors it in its own frame.
    private var fittedSailPositions: ArrayList<Long> = ArrayList()
    private var fittedSailBlocks: ArrayList<String> = ArrayList()

    /** Bumped on every change to the fitted sails, so the wheels mirror them only then. */
    @JsonIgnore
    var fittedSailsVersion = 1
        private set

    val hasFittedSails: Boolean get() = fittedSailPositions.isNotEmpty()

    fun fittedSails(): List<FittedSails.Entry> =
        fittedSailPositions.indices.map { FittedSails.Entry(net.minecraft.core.BlockPos.of(fittedSailPositions[it]), fittedSailBlocks[it]) }

    fun setFittedSails(entries: List<FittedSails.Entry>) {
        fittedSailPositions = ArrayList(entries.map { it.pos.asLong() })
        fittedSailBlocks = ArrayList(entries.map { it.block })
        fittedSailsVersion++
    }
    @JsonIgnore private var hullDamageIndex: HashMap<Long, Int>? = null

    private fun hullIndex(): HashMap<Long, Int> {
        hullDamageIndex?.let { return it }
        val index = HashMap<Long, Int>(hullDamage.size)
        var i = 0
        while (i + 1 < hullDamage.size) {
            index[hullDamage[i]] = i
            i += 2
        }
        hullDamageIndex = index
        return index
    }

    /** Record a counted loss at [pos] worth [weight]. A position already recorded is left as it was. */
    fun recordHullDamage(pos: Long, weight: Double) {
        val index = hullIndex()
        if (index.containsKey(pos)) return
        index[pos] = hullDamage.size
        hullDamage.add(pos)
        hullDamage.add(java.lang.Double.doubleToRawLongBits(weight))
        damageLost += weight
        damageLostCount += 1
    }

    /** A block is back at [pos]: repair the loss recorded there, if any. True when there was one. */
    fun repairHullDamage(pos: Long): Boolean {
        val index = hullIndex()
        val at = index.remove(pos) ?: return false
        val weight = java.lang.Double.longBitsToDouble(hullDamage[at + 1])
        // Swap the last pair into the hole, so removal stays O(1).
        val last = hullDamage.size - 2
        if (at != last) {
            hullDamage[at] = hullDamage[last]
            hullDamage[at + 1] = hullDamage[last + 1]
            index[hullDamage[at]] = at
        }
        hullDamage.removeAt(last + 1)
        hullDamage.removeAt(last)
        damageLost = (damageLost - weight).coerceAtLeast(0.0)
        damageLostCount = (damageLostCount - 1).coerceAtLeast(0)
        // Every positioned loss mended: whatever is left is the carried-over losses, exactly, with no rounding residue.
        if (hullDamage.isEmpty()) {
            damageLost = legacyLost.toDouble()
            damageLostCount = legacyLost
        }
        return true
    }

    /** Forget every recorded loss: a fresh assembly, or the carry-over from the old model. */
    fun clearHullDamage() {
        hullDamage = ArrayList()
        hullDamageIndex = null
        damageLost = 0.0
        damageLostCount = 0
        legacyLost = 0
        legacyCredit = 0
        legacyHealed = ArrayList()
        legacyHealedSet = null
    }

    // The hull's integrity as physTick last computed it, and the settle rate it actually applied -- zero
    // when the ship is sound, out of the water (a beached boat cannot sink), or already ungoverned. Both
    // published for the game thread: the helm's readouts show what the physics is really doing rather than
    // recomputing what it ought to be, so a suffix can never disagree with the ship under the player's feet.
    @JsonIgnore @Volatile var damageIntegrity = 100
    @JsonIgnore @Volatile var damageSinkApplied = 0.0

    // Helm-less foundering -- see ShipFoundering, which owns the game-thread half. [founderInWater] is
    // written there from real block probes and read by physTick, because the physics branch has no cheap
    // way to ask the world about water; PERSISTED too (N27), so a hold resumed after a restart knows at once
    // whether she floats rather than hanging on the air branch until the first probe. [founderRamp] is the
    // buoyancy already drained, 0..1; PERSISTED (not @JsonIgnore) so a restart mid-sink comes back still sinking
    // instead of bobbing to the surface to drown all over again. Cleared by the first healthy tick after a helm
    // returns.
    @Volatile var founderInWater = false
    @Volatile var founderRamp = 0.0

    // The grace between losing the last wheel and beginning to die: the pirate conquest window, and the
    // player-ship helm-broken timer. While true the hull keeps its pre-break buoyancy (bobbing on the
    // water, hanging in the air) and the ramp stays parked. PERSISTED; whoever owns the clock -- the
    // pirate manager for conquests, ShipFoundering for everyone else -- re-asserts or drops it, and the
    // first healthy tick after a helm returns clears it unasked.
    @Volatile var founderHold = false

    // Whether her helm-broken grace has run out: set by ShipFoundering as it lets the hold go, and by the pirate
    // manager as it lets a prize go (12-08 review), cleared by a healthy tick. PERSISTED, so a restart grants no
    // second grace to a hull already dying, in the water or out of it.
    @Volatile var graceSpent = false

    // (hull air) Whether her dry air is switched off: ShipFoundering lets the sea into her sub air and hull air
    // once she is going down (her grace run out, or shot to a wreck) and shuts it out again when a wheel answers.
    // PERSISTED with the blocks' own state, so a hull saved between the two is still put right afterwards. While
    // it is set the control is kept even with nothing left aboard to count (deleteIfEmpty): the flag is the only
    // record that her blocks are switched off, and a wheel set later has to find it.
    @Volatile var dryAirFlooded = false

    // Whether this control has put her dry air right against the blocks this session. A control made anew by a wheel
    // set on a hull whose old one was dropped knows nothing of a flood the old one let in, so ShipFoundering's first
    // healthy pass walks her blocks once whatever the flag above says. Runtime only.
    @JsonIgnore @Volatile var dryAirChecked = false

    // What a hull floats on through a hold (N27): her last healthy tick's float, her floaters' and, with flight off,
    // her balloons'. Dived, or flown by her balloons (12-08 review), she keeps neutral instead, which the hold hangs
    // rather than floats. The hold used to keep whatever the freefall branch had written, which was plain neutral,
    // so the floaters' lift went the instant the wheel did and a top-heavy hull rolled over before the hold began.
    // PERSISTED (the class ignores unknown properties, so an older build reading the save is unaffected), so a hold
    // resumed after a restart keeps it; 0 until a healthy tick has run, when she floats on what her floaters give
    // instead (reloadFloat).
    @Volatile var holdBuoyantFactor = 0.0

    // How far a held prize settles on the water, in blocks, by her size (backlog B16). Set by the pirate manager
    // with the hold and re-asserted each tick it runs; zero for a player's ship, which only keeps afloat.
    @JsonIgnore @Volatile var founderDip = 0.0

    // Set by the pirate manager when a prize gets no hold at all (the boarder-only option, nobody aboard): her
    // pending window ends at once, and she drains from neutral, as the option promises. Cleared by a healthy tick.
    // PERSISTED (12-08 review), as her drain-from factor and lastHealthyPirate are: a restart mid-drain brought it
    // back false, and she drained from the float her pending window had held her on, climbing back up some blocks.
    @Volatile var founderNoHold = false

    // Physics-thread hold state, never saved: whether the last tick was a healthy one (the transition is what arms
    // the pending window), whether that window is armed and how long it has run, where she floated when the hold
    // began, and how much of the dip has eased in.
    @JsonIgnore private var wasHealthy = false
    @JsonIgnore private var pendingArmed = false
    // Whether her wheel went in this session: only then does a hold dip her. A reload into a hold she has already
    // settled in must not take her down a second time.
    @JsonIgnore private var holdThisSession = false
    @JsonIgnore private var founderPending = 0.0
    @JsonIgnore private var founderHoldY = Double.NaN
    @JsonIgnore private var founderDipNow = 0.0

    // Physics-thread hold state that IS saved (12-08 review), so a reload carries a hold or a release on from where
    // it was: whether a pirate wheel stood on her last healthy tick (a prize released after a restart drains from
    // where she rode, not from neutral), the dip's integral trim (a resumed hold does not start from her whole
    // float and lift her), and the factor a release drains from.
    private var lastHealthyPirate = false
    private var founderTrimI = 0.0
    private var founderSinkFrom = 1.0

    // Whether this hull was SHOT DOWN, as opposed to merely losing its wheels. Integrity past the freefall
    // line is what sets it; see ShipWreck, which owns both the latch and the collider swap that follows.
    //
    // LATCHED rather than read live, and owned by the game thread alone, for two reasons. The swap costs a
    // walk of the whole hull, so it must never key off a predicate that can flicker at 60Hz. And a hull in
    // freefall gives no account of WHY -- the physics branch treats a de-wheeled ship and a shot-down one
    // identically, which is right for physics and wrong for everything downstream of it. This is the answer
    // to the question that branch throws away.
    //
    // PERSISTED, so a wreck relogged mid-fall is still a wreck. The swap itself is deliberately NOT
    // persisted: VS2 rebuilds a ship's physics voxels from its chunks on load, so a reloaded wreck comes
    // back with her real hull colliders and has to be swapped again -- which ShipWreck does, from the
    // in-memory set that is the honest record of what the physics engine currently believes.
    @Volatile var wrecked = false

    // Whether her wheel has already been struck for going ungoverned. Latched so it happens ONCE per
    // descent: without it, a helm placed on a still-falling hull would be smashed the instant it went
    // down, which would take the conquest window -- a boarder's whole reason to be aboard -- with it.
    // Cleared if she is ever mended back over the line, so a second fall strikes again.
    @Volatile var freefallStruck = false

    // (0.1.4) What she was when her last wheel went, judged once by ShipFoundering on its first pass over her helm-less
    // (within a second of the loss) and PERSISTED, so a restart does not judge her again from wherever she has got to.
    // [founderBare]: an uncategorized hull -- no floaters, balloons, engines, anchors or ballast, nor any VS2 block, and
    // not a submarine ([diveCapable]: a sealed hull marked one is a submarine with no block to show it). She gets no
    // countdown and is never taken apart on land (a debug test hull stays a ship until a player removes her); in the
    // water she sinks and wrecks like any other. [founderAirship]: she was flying as an airship (her category
    // frozen at her last healthy tick), so the countdown says she falls rather than sinks. Cleared, with [founderJudged],
    // when a wheel answers again. Game thread only.
    var founderJudged = false
    var founderBare = false
    var founderAirship = false

    // (0.1.4) Set by ShipFoundering's per-tick probe the tick a FALLING founder meets water (an airship dropping into the
    // sea), read and cleared by the next physics tick: her drain jumps to the end (no bob back up) and her descent is cut
    // over SPLASH_TICKS, after which she sinks as any foundering boat does. Not saved: a splash is one moment.
    @JsonIgnore @Volatile var founderSplash = false

    // (0.1.4) Physics ticks of that splash cut still to run. Physics thread only.
    @JsonIgnore private var founderSplashLeft = 0

    // Engine fuel-tank aggregate for the helm's "Engine Power: X%" readout. Each engine reports its fuel level
    // (a 0..1 fraction of a full fuel slot) once per tick via [reportEngineFuel]; onServerTick averages last
    // tick's reports into [engineFuelPercent] (0..100). Double-buffered (accum vs accumNext) so the value is
    // order-independent of whether the engine block-entity ticks run before or after onServerTick. The per-
    // engine fraction counts the unburned reservoir PLUS the burning charge and is monotonic as it burns, so
    // the aggregate no longer sawtooths (it was bouncing 53<->71% off the per-item burn-time cycle before).
    @JsonIgnore private var engineFuelAccum = 0.0
    @JsonIgnore private var engineFuelCount = 0
    @JsonIgnore private var engineFuelAccumNext = 0.0
    @JsonIgnore private var engineFuelCountNext = 0
    @JsonIgnore
    var engineFuelPercent = 0
        private set

    /** Called by each [org.valkyrienskies.eureka.blockentity.EngineBlockEntity] once per tick with its fuel
     *  level as a 0..1 fraction of a full fuel slot (reservoir + burning charge). */
    fun reportEngineFuel(fraction: Double) {
        engineFuelAccumNext += fraction.coerceIn(0.0, 1.0)
        engineFuelCountNext++
    }

    private fun deleteIfEmpty() {
        // Not while her dry air is switched off: dropped with the control, that flag would leave her blocks flooded
        // with nothing to say so, and a wheel set later would never dry her. She keeps it until she is put right.
        // (0.1.4) Nor on a hull that has had a wheel ([governed]): her foundering, the wreck latch and the teardown all live
        // on this control, so a hull of plain blocks whose wheel broke must keep it to go down and break up.
        if (helms <= 0 && floaters <= 0 && anchors <= 0 && balloons <= 0 && !dryAirFlooded && !governed) {
            ship?.removeAttachment(EurekaShipControl::class.java)
        }
    }

    /**
     * f(x) = max - smoothing / (x + (smoothing / max))
     */
    private fun smoothing(smoothing: Double, max: Double, x: Double): Double = max - smoothing / (x + (smoothing / max))

    /**
     * g(x) = (tan^(-1)(x * smoothing)) / smoothing
     */
    private fun smoothingATan(smoothing: Double, x: Double): Double = atan(x * smoothing) / smoothing

    // limit x to max using ATan
    private fun smoothingATanMax(max: Double, x: Double): Double = smoothingATan(1 / (max * 0.638), x)

    // region Helm-menu cruise control (server-side; called from ShipHelmBlockEntity)
    // Read-only views of the three per-set latch flags so the helm checkboxes reflect the live state.
    val cruiseHorizontalArmed: Boolean @JsonIgnore get() = cruiseHorizontalActive
    val cruiseVerticalArmed: Boolean @JsonIgnore get() = cruiseVerticalActive
    val cruiseTurnArmed: Boolean @JsonIgnore get() = cruiseTurning
    val cruiseSwayArmed: Boolean @JsonIgnore get() = cruiseSwayActive

    // Current latched values in human units, for the helm textbox readouts (signed: +fwd/-rev, +up/-down,
    // +/- turn). Vertical/turn read their locked setpoints; speed reads the ship's ACTUAL velocity.
    //
    // Speed is sourced from ship.velocity.length() -- the exact same value the speed HUD shows
    // ([EurekaSpeedHud]) -- so the helm readout and the HUD always agree. The old throttle-derived estimate
    // (oldSpeed * topSpeed) drifted well under the realized speed (e.g. showed 9 while the HUD read 16.6).
    // Signed by the throttle direction so reverse cruise reads negative; ~0 while idle.
    fun cruiseSpeedMps(): Double {
        val v = ship?.velocity?.length() ?: 0.0
        return if (oldSpeed < 0.0) -v else v
    }
    // (N08)(D07) In m/s as she makes them now (verticalMpsOf).
    fun cruiseVerticalMps(): Double = verticalMpsOf(cruiseVerticalRate.toDouble())
    fun cruiseTurnDegPerSec(): Double = (cruiseTurnOmega ?: 0.0) * 180.0 / PI
    fun cruiseSwayMps(): Double = if (cruiseSwayActive) cruiseSwaySpeed else 0.0

    // A helm-menu cruise has no seated pilot, so there is no ControlData -- and without one physTick's `effective`
    // is null, applyPlayerControl never runs, and a typed speed/turn/vertical can't move the ship (thrust needs a
    // seatInDirection to push along). Seed a zero-input course facing the helm the FIRST time menu cruise touches
    // this ship; the latched set values then drive it, and a pilot who mounts later steers additively on top. The
    // seat direction matches a real pilot's exactly (VSGamePackets feeds seatInDirection = seat.direction.opposite,
    // and the helm seat faces HORIZONTAL_FACING, so ShipHelmBlockEntity passes facing.opposite here) -- so the menu
    // and the C key agree on "forward". cruiseSeatDir is stamped too so the course survives a world reload.
    private fun ensureMenuCourse(seatDir: Direction) {
        if (controlData == null) {
            controlData = ControlData(seatDir)
            cruiseSeatDir = seatDir.ordinal
        }
    }

    // Helm "Cruise Control" master. Unlike the C key this can enable cruise with NO sets latched, and it STAYS
    // on (the no-input auto-off was removed) so the pilot can then record inputs by driving or type exact
    // values. Turning it off cancels every set, exactly like a C toggle-off.
    fun setCruiseFromMenu(enable: Boolean, seatDir: Direction) {
        if (enable == isCruising) return
        val sets = automatedSets()
        isCruising = enable
        if (enable) ensureMenuCourse(seatDir) else clearCruiseLatches()
        showCruiseStatus(sets)
    }

    // Arm/disarm one cruise set from a helm checkbox (0 = speed/horizontal, 1 = turn, 2 = vertical, 3 = sway).
    // Arming a set with no recorded value leaves it free/live at 0 until the pilot drives or types a value.
    // Arming any set also switches cruise on. A sway only arms where it could run (see canSway).
    fun setCruiseAxisArmed(axis: Int, armed: Boolean, seatDir: Direction) {
        when (axis) {
            0 -> {
                cruiseHorizontalActive = armed
                if (!armed) { fwdIntentSign = 0; fwdCancel.reset(); cruiseTargetSpeedMps = null }
                // (CP4 review) Disarmed at anchor, the parked speed goes too: re-armed there she resumes from rest.
                if (!armed && cruiseParked) cruiseParkedMps = 0.0
            }
            1 -> { if (armed) cruiseTurning = true else clearCruiseTurn() }
            2 -> { cruiseVerticalActive = armed; if (!armed) { cruiseVerticalRate = 0.0f; vertIntentSign = 0; vertCancel.reset() } }
            3 -> { if (!armed) clearCruiseSway() else if (canSway()) cruiseSwayActive = true else return }
        }
        if (armed) { isCruising = true; ensureMenuCourse(seatDir) }
    }

    // Manual cruise value entry from a helm textbox, clamped SERVER-side to what the ship can physically do
    // (the client sends the raw typed value; the server owns the real config + ship size). axis: 0 = speed m/s
    // (+fwd/-rev), 1 = turn deg/s (+/-), 2 = vertical m/s (+up/-down), 3 = sway m/s (+starboard/-port). Arms the
    // set and turns cruise on -- except a sway where none could run (see canSway), which changes nothing.
    fun setCruiseValueMenu(axis: Int, value: Double, seatDir: Direction) {
        if (axis == 3 && !canSway()) return
        isCruising = true
        ensureMenuCourse(seatDir)
        when (axis) {
            0 -> {
                // Bounded by her hard caps (N05, N15), NOT by this hull's estimated ceiling: the caps she is
                // heading for, or her category's before her first tick.
                //
                // Clamping the typed number to estimateTopSpeed() turned a model into a hard limit, and the
                // model is wrong often enough to matter -- it reads a captured engine count and, until
                // recently, the wrong hull's mass entirely. The pilot typed 20, the box accepted it, the ship
                // sat at 3, and nothing anywhere said why. The typed target needs no such protection: it is
                // held closed-loop below, and the throttle it trims saturates at 1.0, so asking for more than
                // the hull has simply means full power. Which is exactly what asking for it should mean.
                val fwdMax = if (capAheadGoal.isNaN()) cfg.topSpeedCap else capAheadGoal
                val revMax = if (capAsternGoal.isNaN()) min(cfg.reverseSpeedCap, fwdMax) else capAsternGoal
                val clamped = value.coerceIn(-revMax, fwdMax)
                // The astern seed as before: a fraction of the engine curve's own reverse ceiling.
                val revRef = cfg.baseSpeed + cfg.maxReverseSpeedFromEngines
                // Exact target held closed-loop by getPlayerForwardVel; oldSpeed is only the initial throttle
                // seed (open-loop estimate) that the trim then corrects onto the real speed. Seeded off the
                // ESTIMATE, since a throttle fraction is by definition a fraction of what this hull can do --
                // an optimistic estimate just starts the run at full power, which the trim then eases back.
                cruiseTargetSpeedMps = clamped
                val estimate = max(estimateTopSpeed(), 1.0)
                oldSpeed = (if (clamped >= 0.0) clamped / estimate
                            else (if (revRef > 0.0) clamped / revRef else 0.0)).coerceIn(-1.0, 1.0)
                cruiseHorizontalActive = true
                fwdIntentSign = signOfD(oldSpeed, 0.05)
            }
            1 -> {
                // Clamp the typed turn rate to the SMALLER of the ship's top turn speed and a fixed
                // CRUISE_TURN_DEG_MAX ceiling. The top speed alone reached ~86 deg/s on large ships, which
                // the pilot found far too aggressive; CRUISE_TURN_DEG_MAX keeps the tightest cruise turn sane.
                val physMax = Math.toRadians(turnTopSpeedDeg()) // rad/s
                // (0.1.4) Dynamic's lower top turn rate lowers this ceiling too, or it would hide it.
                val maxOmega = minOf(physMax, CRUISE_TURN_DEG_MAX * dynamicNow().turnTopMul * PI / 180.0)
                val omega = (value * PI / 180.0).coerceIn(-maxOmega, maxOmega)
                cruiseTurnOmega = omega
                // Also seed the persisted mirror: if the resume block ever rebuilds cruiseTurnOmega (it fires
                // when controlData reads null on a physics tick), it restores from cruiseTurnOmegaSaved -- which
                // was otherwise 0 until the next mirror pass, wiping a just-typed rate to zero (dead straight).
                cruiseTurnOmegaSaved = omega
                cruiseTurning = true
                turnIntentSign = signOfD(omega, 0.02)
            }
            2 -> {
                // (N08)(D07) A typed m/s is what she makes now (verticalRateFor), never past CLIMB_CEILING or
                // DESCENT_CEILING; the climb cap her engines set is applied as she flies.
                cruiseVerticalRate = verticalRateFor(value)
                cruiseVerticalActive = true
                vertIntentSign = signOfD(cruiseVerticalRate.toDouble(), 0.05)
            }
            3 -> {
                // No faster than the ship's top sway speed. The physics clamps it again, so lowering the top
                // later reins in a sway already under way.
                val swayMax = swayTopMps()
                cruiseSwaySpeed = value.coerceIn(-swayMax, swayMax)
                cruiseSwayActive = true
                swayIntentSign = signOfD(cruiseSwaySpeed, 0.05)
            }
        }
    }

    // region Path following (server-side; called from org.valkyrienskies.eureka.path.PathFollower)

    /** Turn radius estimate in blocks, for sizing the follower's aim-ahead distance to the hull. */
    /**
     * Whether this attachment is wired up to its hull yet, and so whether [pathForward] can answer at all.
     *
     * False on a freshly loaded ship, because an [EurekaShipControl] only learns its own ship on the first tick of
     * its helm block entity (`ShipHelmBlockEntity.tick`), and a ship appears in VS's loaded-ship index before its
     * shipyard chunks are ticking block entities. [physTick] returns early on the same condition, so nothing about
     * the hull is live in that window either -- waiting for the helm is simply how this mod comes up.
     *
     * Path playback has to check it because it is the one thing here that gets STARTED by something other than a
     * pilot: a binding re-armed from the save file (see `ShipPaths.restore`) has no seated player whose presence
     * would have implied the helm was already running.
     */
    val pathHullReady: Boolean @JsonIgnore get() = ship != null

    val pathTurnRadius: Double @JsonIgnore get() = turnRadiusEstimate()

    /** The yaw-rate ceiling for this hull, rad/s -- the same cap a typed cruise turn is clamped to. */
    val pathTurnCap: Double @JsonIgnore get() =
        minOf(Math.toRadians(turnTopSpeedDeg()), CRUISE_TURN_DEG_MAX * dynamicNow().turnTopMul * PI / 180.0)

    /**
     * The world-space direction thrust actually pushes along, written into [dest]; null when the ship has no
     * course yet.
     *
     * Derived exactly as [getPlayerForwardVel] derives it -- the seat's facing rotated by the hull's rotation.
     * A follower that measured heading any other way (the hull's +Z, say, or the velocity vector) would be
     * steering in a frame the thrust does not use, and the ship would crab along the route at a fixed angle.
     */
    fun pathForward(dest: Vector3d): Vector3d? {
        val dir = controlData?.seatInDirection ?: return null
        val transform = ship?.transform ?: return null
        dest.set(dir.unitVec3i.toJOMLD())
        transform.shipToWorldRotation.transform(dest)
        dest.y = 0.0
        return if (dest.lengthSquared() < 1.0e-9) null else dest.normalize()
    }

    /**
     * Make sure a course exists so thrust can be applied, and report whether one could be established.
     *
     * Same requirement (and same fix) as a helm-menu cruise: with `controlData == null` physTick's `effective`
     * is null, [applyPlayerControl] never runs, and neither a typed speed nor a path command can move the ship.
     * See [ensureMenuCourse].
     */
    fun pathBegin(): Boolean {
        val dir = controlData?.seatInDirection
            ?: helmSeatDir
            ?: cruiseSeatDir.takeIf { it in 0..5 }?.let { Direction.values()[it] }
            ?: return false
        // BEFORE the course, not after. This runs on the game thread while physTick runs on the physics thread,
        // and physTick clears `controlData` for a hull that is neither cruising nor following -- so setting the
        // course first leaves a window where the physics thread sees a course with nothing yet claiming it, and
        // wipes it. Nothing re-establishes it after that, because by then the flag says a course exists.
        pathFollowing = true
        ensureMenuCourse(dir)
        // Stamp the flat mirror unconditionally, not just via ensureMenuCourse's controlData == null branch. The
        // mirror at the top of physTick only runs while CRUISING, so a bound-but-not-cruising ship would save
        // with cruiseSeatDir still -1 -- and then this method, which is the first thing a re-armed binding calls
        // after a reload, would have nothing left to derive a course from and refuse. `dir` is already whatever
        // course the ship is on, so writing it is only ever recording what is true.
        cruiseSeatDir = dir.ordinal
        return true
    }

    /**
     * The follower's per-tick command: a yaw RATE (rad/s) and a vertical RATE (m/s), both clamped here rather
     * than in the follower so the limits stay with the hull that owns them.
     *
     * [targetSpeed] defaults to null, which is the plain route case: forward speed stays the pilot's cruise
     * setting, so one recorded route can be flown fast or slow without re-recording. Station-keeping on another
     * ship passes it because the whole task IS a speed (see [pathTargetSpeed]). A REPLAYED route does not come
     * through here at all -- it goes to [pathServo], which places the hull rather than asking it to fly.
     */
    fun pathCommand(
        turnOmega: Double,
        verticalMps: Double,
        speedCap: Double?,
        targetSpeed: Double? = null
    ) {
        val cap = pathTurnCap
        pathTurnOmega = turnOmega.coerceIn(-cap, cap)
        pathSpeedCap = speedCap
        pathTargetSpeed = targetSpeed

        // Convert m/s to the -1..1 impulse units the elevation law works in, exactly as setCruiseValueMenu's
        // vertical axis does: the up and down rates differ, so each direction scales by its own maximum.
        // (N08)(D07) As she makes them now, within CLIMB_CEILING and DESCENT_CEILING (verticalRateFor).
        pathVerticalRate = verticalRateFor(verticalMps)
    }

    /**
     * Put the hull where a replayed recording says it should be, and point it the way the route runs.
     *
     * ## Why this is a servo and not a set of controls
     * Everything else in this class asks the ship to fly somewhere: a throttle, a yaw rate, a climb rate, all
     * of them mediated by engine power, drag, buoyancy and the closed loops that trim them. That is right for
     * a pilot and wrong for a recording, because a recording is not a request. Routed through the control law
     * a replay inherits the law's dynamics rather than the pilot's -- most visibly its acceleration, which
     * climbs to a target speed on its own schedule, not the one the recording was flown at.
     *
     * So this bypasses the lot. It reads where the hull is, works out the velocity that would put it on the
     * line, and applies the force that produces that velocity. The ship is still a rigid body in the physics
     * engine -- it will shove another vessel aside and grind against terrain that was not there when the route
     * was recorded -- but nothing between the recording and the hull gets an opinion.
     *
     * ## Gains rather than a timestep
     * The textbook form of this is `F = m * (v_target - v) / dt`, which needs the physics timestep. [physTick]
     * is handed no timestep, so the gains below are rates in 1/s instead: a velocity error decays with a time
     * constant of `1 / pathServoVelGain`. That is stable for any `gain * dt < 2`, and at 60 Hz physics the
     * default 12 has two orders of magnitude in hand.
     *
     * Gravity is the one steady disturbance that a proportional loop alone would leave as standing sag, so it
     * is fed forward exactly. Buoyancy and fluid drag are simply switched off for the duration -- both are
     * re-set from scratch at the top of every [physTick], so releasing the route restores them by doing
     * nothing.
     */
    private fun applyPathServo(body: ArmadaBody, physShip: PhysShip, servo: PathServo, locked: Boolean) {
        if (body.mass <= 0.0) return
        // Named apart from the class's per-category `cfg` on purpose. The servo gains are deliberately GLOBAL
        // -- a recorded route is flown the same way whatever the ship is -- and a local called `cfg` would
        // shadow the category getter for this whole function, which is exactly the kind of silent capture
        // that survives a refactor unnoticed.
        val servoCfg = EurekaConfig.SERVER

        // An anchor drops out of this branch above, so a hull arriving here is meant to move -- including one
        // that was static when it was last anchored, since the line that clears that flag is the last of
        // physTick and this returns long before it.
        physShip.isStatic = false
        // (N19) With her Flight Off box ticked ([locked]) a replay steers her across the water but never lifts her:
        // she keeps the float and the fluid drag physTick gave her, as under the helm, and her weight and that float
        // have the vertical (see the drive).
        if (!locked) {
            physShip.buoyantFactor = 0.0
            physShip.doFluidDrag = false
            for (i in 1 until body.size) {
                val member = body.memberAt(i)
                member.buoyantFactor = 0.0
                member.doFluidDrag = false
            }
        }

        // region position and velocity
        val keel = servoKeel.set(servo.keelLocal)
        body.lead.transform.shipToWorld.transformPosition(keel)

        val error = servoVector.set(servo.keelTarget).sub(keel)
        pathServoError = error.length()

        // Told to move, and not moving -- see [pathServoStalled]. Both speeds are taken as plain magnitudes:
        // a hull grinding along a wall at right angles to where it is meant to be going is stuck by any
        // reading that matters, and a recorded pause asks for nothing, so it cannot read as stalled.
        val asked = servo.velocity.length()
        pathServoStalled = asked > STALL_MIN_SPEED && body.velocity.length() < asked * STALL_FRACTION

        // The recorded velocity does nearly all the work; the error term only closes whatever the last tick
        // failed to deliver. Capped as a whole, so a ship that has just been shoved a long way off its line
        // comes back briskly rather than at a speed of its own invention.
        val drive = servoDrive.set(servo.velocity).fma(servoCfg.pathServoPosGain, error)
        // (N19) Locked, no height is asked of her, so a climb on the line takes none of her speed along it.
        if (locked) drive.y = 0.0
        clampLength(drive, servoCfg.pathServoMaxSpeed)

        drive.sub(body.velocity).mul(servoCfg.pathServoVelGain)
        // (N19) Locked, the acceleration cap is the horizontal drive's alone, and her vertical, added after it, is only
        // damped, at 1/s as the helm damps a boat: she floats where her float puts her.
        if (locked) drive.y = 0.0 else drive.y -= GRAVITY
        clampLength(drive, servoCfg.pathServoMaxAccel)
        if (locked) drive.y = -body.velocity.y()
        body.applyForce(drive.mul(body.mass))
        // endregion

        // region heading and trim
        val omega = servoOmega.set(0.0, 0.0, 0.0)

        servoForward(physShip, servoHeading)?.let { heading ->
            // Signed yaw from where the bow points to where the route runs, about +Y -- the same atan2 of the
            // cross and dot the follower uses, already wrapped to +/-pi.
            val dx = servo.forward.x()
            val dz = servo.forward.z()
            val cross = heading.z * dx - heading.x * dz
            val dot = heading.x * dx + heading.z * dz
            omega.y = atan2(cross, dot) * servoCfg.pathServoRotGain
        }

        // Righting. The hull's own up crossed with the world's, `(-uz, 0, ux)`, is the axis that carries one
        // onto the other, with a magnitude that is the sine of how far out of level the ship is -- so a level
        // hull contributes nothing and a heeling one is turned upright about exactly the right axis. It comes
        // out horizontal, so it never fights the yaw term above.
        val up = servoUp.set(0.0, 1.0, 0.0)
        body.lead.transform.shipToWorldRotation.transform(up)
        omega.x -= up.z * servoCfg.pathServoRotGain
        omega.z += up.x * servoCfg.pathServoRotGain

        clampLength(omega, servoCfg.pathServoMaxOmega)
        omega.sub(body.angularVelocity).mul(servoCfg.pathServoOmegaGain)
        clampLength(omega, servoCfg.pathServoMaxAlpha)
        body.applyAngularAcceleration(omega)
        // endregion
    }

    /**
     * The world direction the bow points, taken from the PHYSICS transform rather than the game one.
     *
     * [pathForward] answers the same question for the game thread. The two cannot share an implementation
     * because they read different transforms, and mixing them would have the servo measuring its heading
     * error against a pose one tick stale from the one it is about to correct.
     */
    private fun servoForward(physShip: PhysShip, dest: Vector3d): Vector3d? {
        val dir = controlData?.seatInDirection ?: return null
        dest.set(dir.unitVec3i.toJOMLD())
        physShip.transform.shipToWorldRotation.transform(dest)
        dest.y = 0.0
        return if (dest.lengthSquared() < 1.0e-9) null else dest.normalize()
    }

    /** Shrink [v] to [max] if it is longer, leaving its direction alone. */
    private fun clampLength(v: Vector3d, max: Double) {
        val len = v.length()
        if (len > max && len > 1.0e-9) v.mul(max / len)
    }

    /**
     * Release path guidance. [stopShip] also drops cruise, so the ship coasts to rest instead of carrying on
     * in a straight line -- what "stop" means for a vessel the size of a ship near terrain.
     */
    fun pathRelease(stopShip: Boolean) {
        pathFollowing = false
        pathServo = null
        pathServoError = 0.0
        pathServoStalled = false
        pathTurnOmega = null
        pathVerticalRate = null
        pathSpeedCap = null
        // Whatever throttle the follow had wound up stays where it is; only the demand goes away. With nobody
        // seated, physTick's abandoned-hull branch now zeroes it and stabilize's (capped) anti-velocity brake
        // walks the ship down, and with a pilot aboard the throttle smoothing decays it toward their input. Both
        // are a gradual stop rather than a handbrake, which is what "come to a stop" has to mean for a vessel.
        pathTargetSpeed = null
        if (stopShip && isCruising) {
            isCruising = false
            clearCruiseLatches()
            showCruiseStatus()
        }
    }
    // endregion

    // Ship turn-radius estimate (blocks) for sizing the route follower's aim-ahead: half the horizontal
    // diagonal of the ship-local AABB, coerced to the same [0.5, maxSizeForTurnSpeedPenalty] band as turnRadius.
    private fun turnRadiusEstimate(): Double {
        val a = ship?.shipAABB ?: return cfg.maxSizeForTurnSpeedPenalty
        val dx = (a.maxX() - a.minX()) / 2.0
        val dz = (a.maxZ() - a.minZ()) / 2.0
        return sqrt(dx * dx + dz * dz).coerceIn(0.5, cfg.maxSizeForTurnSpeedPenalty)
    }

    /**
     * The hull's turn radius r, blocks: centre of mass to the farthest corner of the hull, on the level. Every
     * turn rate divides by it, so a big ship turns slower than a small one, up to maxSizeForTurnSpeedPenalty.
     *
     * Measured in the SHIP's frame. It used to be measured off the world box, which grows when a hull lies
     * diagonal to the world grid, so a small boat turned as much as a quarter slower heading north-east than
     * heading north -- and the Turn pop-up's top speed has to be a speed the ship actually turns at.
     */
    private fun turnRadiusAt(com: Vector3dc): Double {
        val a = ship?.shipAABB ?: return cfg.maxSizeForTurnSpeedPenalty
        val dx = max(abs(a.minX() - com.x()), abs(a.maxX() - com.x()))
        val dz = max(abs(a.minZ() - com.z()), abs(a.maxZ() - com.z()))
        return sqrt(dx * dx + dz * dz).coerceIn(0.5, cfg.maxSizeForTurnSpeedPenalty)
    }

    private fun turnRadius(): Double =
        ship?.let { turnRadiusAt(it.transform.positionInShip) } ?: cfg.maxSizeForTurnSpeedPenalty

    // The four turn values this ship runs on, in the Turn pop-up's units: its own, else its category's.

    /** The fastest a held turn gets, deg/s. The default is the old fixed ceiling, an edge speed of 24 m/s. */
    fun turnTopSpeedDeg(r: Double = turnRadius()): Double =
        own(turnTopSpeed).let { if (it >= 0.0) it else Math.toDegrees(TURN_OMEGA_MAX_LINEAR / r) * dynamicNow().turnTopMul }

    /** Seconds a turn key is held before the turn starts to speed up. */
    fun turnHoldSeconds(): Double =
        own(turnHoldTime).let { if (it >= 0.0) it else cfg.turnHoldTime.coerceAtLeast(0.0) }

    /**
     * Seconds the turn then takes to climb from the base rate to the top speed. The default is however long
     * the category's turnAcceleration takes to make that climb -- the r in the climb and in the rate cancels,
     * so it is the same for every size of hull -- and never, for a category with no acceleration at all.
     */
    fun turnRampSeconds(): Double = when {
        own(turnRampTime) >= 0.0 -> turnRampTime
        cfg.turnAcceleration > 0.0 ->
            (TURN_OMEGA_MAX_LINEAR - cfg.turnSpeed).coerceAtLeast(0.0) / cfg.turnAcceleration * dynamicNow().turnRampMul
        else -> Double.POSITIVE_INFINITY
    }

    /** Seconds a let-go turn takes to stop: the release cut-off. */
    fun turnCutoffSeconds(): Double =
        own(turnCutoff).let { if (it >= 0.0) it else cfg.turnReleaseCutoff.coerceAtLeast(0.0) * dynamicNow().turnCutoffMul }

    /** (N03) Headway in m/s under which the arrows sway her: the ship's own, else the server's swayGateSpeed. */
    fun swayGateMps(): Double =
        (own(swayGate).let { if (it >= 0.0) it else EurekaConfig.SERVER.swayGateSpeed }).coerceIn(0.0, SwayTuning.speedCap())

    /** The fastest the ship sways, m/s: her own, else the server's swayMaxSpeed. (N15) Never above 5 (B3). */
    fun swayTopMps(): Double =
        (own(swayTop).let { if (it >= 0.0) it else EurekaConfig.SERVER.swayMaxSpeed }).coerceIn(0.0, SwayTuning.TOP_CEILING)

    /** How much of her turning a swaying ship gives up, in percent. */
    fun swayTurnCutPct(): Double =
        (own(swayTurnCut).let { if (it >= 0.0) it else EurekaConfig.SERVER.swayTurnReduction }).coerceIn(0.0, 100.0)

    /** How much of her speed ahead and astern a swaying ship gives up, in percent. */
    fun swaySpeedCutPct(): Double =
        (own(swaySpeedCut).let { if (it >= 0.0) it else EurekaConfig.SERVER.swaySpeedReduction }).coerceIn(0.0, 100.0)

    /**
     * (N36) A Climb Handling value she runs on (a VerticalTuning field), in the pop-up's units, m/s or seconds: her
     * own, else her default on climbPreset's numbers (the airship's, bar a hybrid on the water) -- her top climb at the
     * lift she has now within her climb cap, the descent rate, a climb and a stop at once, and V's descent eased in at
     * DESCENT_EASE. Never negative. Game thread.
     */
    fun climbShown(field: Int): Double {
        val own = own(climbTuning.get(field))
        if (own >= 0.0) return own
        return when (field) {
            VerticalTuning.TOP_UP -> min(climbSetTopMps(), climbCapMps).coerceAtLeast(0.0)
            VerticalTuning.TOP_DOWN ->
                min(climbPreset().baseImpulseDescendRate, DESCENT_CEILING).coerceAtLeast(0.0)
            VerticalTuning.RAMP_DOWN -> climbShown(VerticalTuning.TOP_DOWN) / DESCENT_EASE
            else -> 0.0
        }
    }

    /**
     * (N36) A Dive Handling value she runs on, the same way: her own, else her default, the submarine's -- its rise
     * within her climb cap, its dive rate, and both ramps and the stop at once. Never negative. Game thread.
     */
    fun diveShown(field: Int): Double {
        val own = own(diveTuning.get(field))
        if (own >= 0.0) return own
        return when (field) {
            VerticalTuning.TOP_UP ->
                min(EurekaConfig.SUBMARINE.baseImpulseElevationRate, climbCapMps).coerceAtLeast(0.0)
            VerticalTuning.TOP_DOWN ->
                min(EurekaConfig.SUBMARINE.baseImpulseDescendRate, DESCENT_CEILING).coerceAtLeast(0.0)
            else -> 0.0
        }
    }

    /**
     * (D04) Her land speed in m/s by [mass]: landSpeedLight up to landMassLight, landSpeedHeavy from landMassHeavy,
     * and between them the same step for every tenfold in mass. Never below 0.
     */
    private fun landSpeedFor(mass: Double): Double {
        val s = EurekaConfig.SERVER
        val light = s.landMassLight.coerceAtLeast(1.0)
        val heavy = s.landMassHeavy.coerceAtLeast(light)
        val t = if (heavy <= light) {
            if (mass > light) 1.0 else 0.0
        } else {
            (ln(max(mass, 1.0) / light) / ln(heavy / light)).coerceIn(0.0, 1.0)
        }
        return (s.landSpeedLight + (s.landSpeedHeavy - s.landSpeedLight) * t).coerceAtLeast(0.0)
    }

    /**
     * (N20) How much room [c]'s hull has left under her depth cap (HullFreeboard.sinkCap), over the cap or
     * SINK_ROOM_REF, whichever is more: 1 is a long way to go, 0 is at the cap, and below 0 she is past it.
     * (N19/N20 review) NaN for a hull her wheels find out of the water (her keel dry, so no depth to read): she cannot
     * flood, so she is left out of the least-room test -- a lifeboat on deck, a hull alongside in the air, one bound
     * on a quay. Her wheels read her depth and freeboard on the same sample her keel turns wet. 0 while a wet hull's
     * keel depth or freeboard is not measured (her centre column dry over an assembly's bubble, a hull too big to
     * read, the ticks before the first read), and for a hull with no wheel, which nothing measures, wet or dry: no
     * room, so a hull nobody has measured, the lead or a member, holds the formation where it is rather than being
     * lowered past her own cap by the others.
     */
    private fun sinkRoomOf(c: EurekaShipControl): Double {
        val cap = HullFreeboard.sinkCap(c.freeboard)
        if (c.keelDepth < 0.0 && !c.keelInWater && c.helms > 0) return Double.NaN
        if (c.keelDepth < 0.0 || cap.isNaN()) return 0.0
        return (cap - c.keelDepth) / max(cap, SINK_ROOM_REF)
    }

    /**
     * (D04) The typed-cruise or Follow loop's [next] throttle, unless her land ceiling cut last tick's target and
     * [next] would push the throttle further that way (landCapSign): then it stays where it is. Aground the ceiling
     * caps her speed, not the throttle, so the loops read the cap as a shortfall and wound up to full, and back in
     * the water she followed the rising ceiling past her set speed: a typed 8 m/s peaked near 11.4, 15 near 17.5
     * (toy model). Held, they peak near 8.1 and 15.1. Easing off is never held, so a follower still slows on land,
     * and a cruise set while she was stopped still throttles up to the ceiling. The test is the cut itself, damage
     * and sway included, so neither leaves her short of her land speed.
     */
    private fun landHeld(next: Double): Double =
        if (landCapSign != 0 && !landCeiling.isNaN() && (next - oldSpeed) * landCapSign > 0.0) oldSpeed else next

    /**
     * (speed) A closed loop's [next] throttle (Follow's, a typed speed's), taken up. As it stands on a ship with no
     * Ramp, Cut-off or Brake of her own -- so pirates and untuned ships keep N30's Follow and pursuit exactly -- unless
     * she is coming back from a halt, or from a typed speed's seed (speedRecovering). Then her command may rise no
     * faster than her ramp law and fall no faster than her release law (limitSpeed), timed toward the speed the loop
     * is aiming at ([aim], m/s), until it has caught the loop up; and the throttle is solved back from it, which also
     * keeps the loop from winding up. Returns the throttle to write, or NaN to solve it.
     */
    /**
     * (0.1.4) Whether a typed speed's seed (setCruiseValueMenu) asks a ship on Dynamic for more way than she has on, or for
     * way the other way: then it is not taken up at a jump, and the typed loop takes her there at her ramp (loopTo) -- a
     * reversal by way of 0, at once, as any loop's fall is.
     */
    private fun dynamicTypedRise(enginePower: Double): Boolean {
        if (handlingMode != HandlingMode.DYNAMIC || dynamic.speedRampMul <= 1.0) return false
        if (cruiseTargetSpeedMps == null || speedCmdThrottle.isNaN() || oldSpeed == speedCmdThrottle) return false
        val seed = throttleSpeed(cfg, oldSpeed, enginePower)
        return seed * speedCmd < 0.0 || abs(seed) > abs(speedCmd)
    }

    /**
     * (0.1.4) The speed a loop aims for, in the units of her command ([speedCmd]): the command is cut by damage after the
     * law (ShipIntegrity.speedMultiplier), so a damaged hull must be commanded more than she is to make. A sway's cut is
     * on the loop's target as well, and cancels. Read by loopTo's held paths, which time their step toward it.
     */
    private fun loopAim(target: Double): Double {
        val damage = max(ShipIntegrity.speedMultiplier(damageIntegrity, pirateHelms > 0), DAMAGED_AIM_FLOOR)
        return capSpeed(target / damage)
    }

    private fun loopTo(next: Double, aim: Double, law: SpeedLaw, power: Double): Double {
        // (N05)(N15) Never past her caps, and a loop that meets one winds no further: its throttle is the cap's, so a
        // Follow or typed speed asking for more than she may make eases off at once below it (the leader slows, the
        // hybrid lands) rather than unwinding a full throttle first.
        val raw = throttleSpeed(cfg, next, power)
        val want = capSpeed(raw)
        val held = if (want != raw) throttleFor(cfg, want, power) else next
        // The aim, never past her full-throttle command -- the goal a held key's Ramp times toward. A target she cannot make
        // (typed above her top, or damage cutting her short of it) would otherwise pull every held step faster than her ramp.
        val full = capSpeed(throttleSpeed(cfg, if (aim < 0.0) -1.0 else 1.0, power))
        val reach = if (aim < 0.0) max(aim, full) else min(aim, full)
        // (0.1.4) On Dynamic a heavy hull gets under way at her own pace in a loop too -- Follow, a pirate's pursuit, a
        // typed speed -- or Dynamic would never reach any of them. Only the rise is held to her ramp: a loop that has to
        // slow (a follower dropping back into station) slows at once, as it always has.
        if (!law.limited && !speedRecovering && handlingMode == HandlingMode.DYNAMIC && dynamic.speedRampMul > 1.0) {
            // A loop that wants her the other way: down to 0 at once, as any loop's fall is, and up the far side held.
            if (want * speedCmd < 0.0) {
                speedCmd = 0.0
                return Double.NaN
            }
            if (abs(want) > abs(speedCmd)) {
                // Timed toward the speed the loop is aiming at, as a held key would take her: a loop creeps its want a
                // little each tick, and stepping toward that alone would take several times her ramp. The hold fades in
                // over the first stretch of her ramp multiplier, so a hull just past small is held next to not at all.
                val fade = ((dynamic.speedRampMul - 1.0) / DYNAMIC_LOOP_FADE).coerceIn(0.0, 1.0)
                speedCmd = limitSpeed(speedCmd, want, reach, law, law.ramp * fade)
                return Double.NaN
            }
        }
        if (!law.limited && !speedRecovering) {
            speedCmd = want
            return held
        }
        speedCmd = limitSpeed(speedCmd, want, reach, law)
        if (speedCmd == want) speedRecovering = false
        return Double.NaN
    }
    // endregion

    /**
     * Estimated forward top speed (m/s) at full engine heat, for the helm-menu "Top Speed:" readout.
     * Mirrors the steady-state of [getPlayerForwardVel] at full throttle (oldSpeed -> 1): the casual base
     * speed plus the engine term, which asymptotes to maxSpeedFromEngines and shrinks with mass (heavier
     * or fewer engines -> slower). Returns baseSpeed for an engine-less ship.
     *
     * This is the velocity the controller TARGETS, so it is a genuine ceiling -- the ship can no longer
     * blow past it under manual throttle. It stays an estimate, and the UI keeps its "~", because drag
     * leaves a realized speed a little under the target and live engine heat/fuel moves the engine term.
     */
    fun estimateTopSpeed(): Double {
        // The ARMADA's engines against the ARMADA's mass, exactly as getPlayerForwardVel drives it. Read off
        // this hull alone -- which is all this could see before the gather published them -- the estimate is a
        // statement about a ship that is not the one being flown, and since it is also the CLAMP on the helm's
        // typed cruise speed, a pilot could type a number, watch it be accepted, and never come near it.
        val engineCount = if (pooledEngines >= 0) pooledEngines else engines
        val mass = (if (pooledMass > 0.0) pooledMass else ship?.inertiaData?.mass)
            ?: return cfg.baseSpeed
        return estimateTopSpeed(cfg, engineCount, mass)
    }

    /**
     * (N05)(N15) The helm's "Top Speed:": [estimateTopSpeed] held to the cap she is heading for (her category's, or her
     * category's setting before her first tick). The model itself stays uncapped for the loops and the typed seed,
     * whose gains it scales.
     */
    fun topSpeedReadout(): Double = min(estimateTopSpeed(), if (capAheadGoal.isNaN()) cfg.topSpeedCap else capAheadGoal)

    /**
     * (speed) Her SpeedLaw as of now: her own Speed Handling times, else her defaults, worked out from the old throttle
     * law for this ship -- her mass and engines (pooled for an armada's lead) and her category's settings. A default
     * Ramp, Brake or Release cut-off is run on that old law itself (rampTau, brakeTau, coastTau), so a ship nobody has
     * tuned runs up, taps and brakes as she did, and coasts as she did unless that took longer than the cap:
     *  - Ramp: how long the old held key took her to 95% of her top speed, the throttle opening on the shorter of her
     *    mass's time constant and throttleRampSeconds (N17).
     *  - Release cut-off: how long the old let-go took to bleed her to 5% of her top speed on her mass's time constant,
     *    never longer than throttleCoastMaxSeconds: the owner's "come to a stop sooner" (12-08). Capped, it is timed in
     *    m/s, with no hang at the top.
     *  - Brake: how long the old S took to bring the throttle from full ahead to nothing.
     *  - Hold and Astern delay: throttleHoldSeconds and throttleAsternDelay, both 0 by default.
     *  - Halt: her Release cut-off, her own or the default: an all-stop that cruise cannot override.
     * Game thread (onServerTick), and once on the physics thread if it runs before that ever has (speedLawNow).
     */
    private fun resolveSpeedLaw(): SpeedLaw {
        val c = cfg
        val engineCount = if (pooledEngines >= 0) pooledEngines else engines
        val mass = (if (pooledMass > 0.0) pooledMass else ship?.inertiaData?.mass) ?: 0.0
        val power = steadyEnginePower(c, engineCount, mass)
        // (N05)(N15) Timed against her capped top speed: the cap she is heading for (capAheadGoal), else her
        // category's. Her grey Ramp is then the old run-up to 95% of it, her Brake the old swing from the cap's
        // throttle (oTop) through nothing, and her Cut-off the old let-go from it. Under her cap oTop is 1, and all
        // three are as before.
        val capTop = if (capAheadGoal.isNaN()) c.topSpeedCap else capAheadGoal
        val top = max(min(throttleSpeed(c, 1.0, power), capTop), SPEED_TOP_MIN)
        val oTop = max(abs(throttleFor(c, top, power)), SPEED_O05_MIN)
        // The old throttle's time constants, in seconds: let go (her mass's), and held (never slower than the ramp).
        val tauMass = smoothingATanMax(c.linearMaxMass, mass * c.linearMassScaling + c.linearBaseMass) * PHYS_DT
        val tauPress = min(tauMass, max(c.throttleRampSeconds, PHYS_DT))
        val o95 = min(abs(throttleFor(c, 0.95 * top, power)), SPEED_O95_MAX)
        val o05 = max(abs(throttleFor(c, 0.05 * top, power)), SPEED_O05_MIN)
        // (0.1.4) On Dynamic her heft stretches the old law's time constants -- never a value of her own, so she stays on
        // the old throttle law (heat sag and all) and Follow treats her as untuned. See DynamicHandling.
        val dyn = dynamicNow()
        val rampTau = tauPress * dyn.speedRampMul
        val brakeTau = tauPress * dyn.brakeMul
        val coastTau = tauMass * dyn.coastMul
        val coast = coastTau * ln(max(oTop / o05, 1.0))
        val cap = c.throttleCoastMaxSeconds * dyn.coastMul
        val capped = cap > 0.0 && coast > cap
        val t = if (handlingMode == HandlingMode.MANUAL) speedTuning else SpeedTuning.DEFAULT
        val cutoff = if (t.cutoff >= 0.0) t.cutoff else if (capped) cap else coast
        return SpeedLaw(
            hold = if (t.hold >= 0.0) t.hold else c.throttleHoldSeconds.coerceAtLeast(0.0),
            ramp = if (t.ramp >= 0.0) t.ramp else rampTau * ln(1.0 / (1.0 - o95)),
            cutoff = cutoff,
            brake = if (t.brake >= 0.0) t.brake else brakeTau * ln(1.0 + oTop),
            astern = if (t.astern >= 0.0) t.astern else c.throttleAsternDelay.coerceAtLeast(0.0),
            halt = if (t.halt >= 0.0) t.halt else cutoff,
            top = top,
            creep = (c.baseSpeed * c.linearCasualSpeed / 3.0).coerceIn(0.0, top),
            rampTau = if (t.ramp >= 0.0) 0.0 else rampTau,
            brakeTau = if (t.brake >= 0.0) 0.0 else brakeTau,
            coastTau = if (t.cutoff >= 0.0 || capped) 0.0 else coastTau,
            coastTail = o05,
            limited = t.isSet(SpeedTuning.RAMP) || t.isSet(SpeedTuning.CUTOFF) || t.isSet(SpeedTuning.BRAKE)
        )
    }

    /** (speed) Her SpeedLaw, worked out now if it never has been: a ship whose physics runs before her first tick. */
    fun speedLawNow(): SpeedLaw = speedLaw ?: resolveSpeedLaw().also { speedLaw = it }

    /** (speed) Work her SpeedLaw out again now, as her Speed Handling has changed (SpeedTunings.apply). Game thread. */
    fun refreshSpeedLaw() {
        speedLaw = resolveSpeedLaw()
    }

    /**
     * (N05)(N15) Her hard speed caps (A2, one table; B1: caps, not a reshaped engine curve): her category's
     * topSpeedCap and reverseSpeedCap -- airship 30 / 20, boat 25 / 20, submarine 15 / 15 -- reverse never above
     * ahead. A [misfitDry] hull, no floater and no balloon aboard and out of the water, takes the server's own
     * (30 / 20); afloat a misfit runs as the boat she is (25, B2), so stripping her floaters buys no speed on the
     * water. The caps she runs on (capAhead, capAstern) ease to these at SPEED_CAP_EASE, so a hybrid crossing the
     * waterline, or a misfit running off a beach, glides to her new cap rather than braking at once. (N08) And her
     * climb cap: CLIMB_CEILING, or the top speed her engines running now give at full throttle (dead or paused
     * engines count as none, so a hull with none running climbs no faster than her base speed), within her cap,
     * whichever is less. [mass] is the armada's. Physics thread.
     */
    private fun speedCaps(misfitDry: Boolean, mass: Double, balloonForce: Double) {
        val c: EurekaConfig.ShipHandling = if (misfitDry) EurekaConfig.SERVER else cfg
        val ahead = c.topSpeedCap.coerceAtLeast(0.0)
        val astern = min(c.reverseSpeedCap.coerceAtLeast(0.0), ahead)
        capAheadGoal = ahead
        capAsternGoal = astern
        val step = SPEED_CAP_EASE * PHYS_DT
        capAhead = if (capAhead.isNaN()) ahead else capAhead + (ahead - capAhead).coerceIn(-step, step)
        capAstern = if (capAstern.isNaN()) astern else capAstern + (astern - capAstern).coerceIn(-step, step)
        val power = enginePowerOf(cfg, pooledForceLinear, mass * cfg.speedMassScale)
        climbCapMps = min(CLIMB_CEILING, capSpeed(throttleSpeed(cfg, 1.0, power))).coerceAtLeast(0.0)
        // (N08)(D07) Her full climb as Space commands it now, getPlayerUpwardVel's sum on the same pooled lift: the
        // balloons' bonus is nothing with none aboard, so a submarine's typed 3 m/s maps to her base 3, not 3 of 8.5.
        val lift = if (mass > 0.0) balloonForce / mass else 0.0
        climbFullMps = max(cfg.baseImpulseElevationRate + smoothing(2.0, cfg.balloonElevationMaxSpeed, lift), 0.0)
        // (N36) The same sum on the Climb set's numbers (climbPreset: the airship's, bar a hybrid on the water), the
        // Climb set's top climb (climbSetTopMps). The category was settled this tick, ahead of this.
        val cc = climbPreset()
        climbSetFullMps = max(cc.baseImpulseElevationRate + smoothing(2.0, cc.balloonElevationMaxSpeed, lift), 0.0)
    }

    /** (N05)(N15) [speed], m/s, + ahead, held to the caps she runs on now: capAhead ahead, capAstern astern. */
    private fun capSpeed(speed: Double): Double = when {
        speed > 0.0 && !capAhead.isNaN() -> min(speed, capAhead)
        speed < 0.0 && !capAstern.isNaN() -> max(speed, -capAstern)
        else -> speed
    }

    /**
     * (N08)(D07) Her full climb, m/s, as Space commands it of her now (climbFullMps: the base rate plus her balloons'
     * bonus at the lift she has), which the elevation law now delivers: what a typed or routed climb maps onto. Before
     * her first tick, the base plus the bonus at its most.
     */
    // (N36) On the vertical set in force (verticalSet): the Dive set's top rise under the depth hold, the Climb set's
    // top climb while her balloons fly her (climbSetTopMps), and her category's, as before, otherwise.
    private fun climbRefMps(): Double = when (verticalSet) {
        VerticalTuning.DIVE ->
            own(diveTopUp).let { if (it >= 0.0) it else EurekaConfig.SUBMARINE.baseImpulseElevationRate }.coerceAtLeast(0.0)
        VerticalTuning.CLIMB -> climbSetTopMps()
        else ->
            if (climbFullMps.isNaN()) cfg.baseImpulseElevationRate.plus(cfg.balloonElevationMaxSpeed).coerceAtLeast(0.0)
            else climbFullMps
    }

    /**
     * (N36) The Climb set's top climb before her climb cap, m/s: the base rate plus her balloons' bonus at the lift she
     * has on climbPreset's numbers (climbSetFullMps), under a top of her own. Before her first tick, that base and
     * bonus at its most.
     */
    private fun climbSetTopMps(): Double {
        val cc = climbPreset()
        val full = climbSetFullMps.let {
            if (it.isNaN()) cc.baseImpulseElevationRate.plus(cc.balloonElevationMaxSpeed).coerceAtLeast(0.0) else it
        }
        return own(climbTopUp).let { if (it >= 0.0) min(it, full) else full }
    }

    /** (N36) Her full descent, m/s, as V asks it of her now on the vertical set in force: what a descent maps onto. */
    private fun descendRefMps(): Double = descendRateOf(verticalSet)

    /**
     * (N08)(D07) A climb or descent in m/s, + up, as the -1..1 rate the elevation law works in: within CLIMB_CEILING
     * and DESCENT_CEILING, scaled by her full climb (climbRefMps) or her descent rate. Her climb cap is applied as she
     * flies (getPlayerUpwardVel), so a rate set while her engines are cold is not cut for good.
     */
    private fun verticalRateFor(mps: Double): Float {
        // (N36) On the vertical set in force, so a top climb or descent of her own is the most she is asked here too.
        val upRef = climbRefMps()
        val downRef = descendRefMps()
        val upMax = min(upRef, CLIMB_CEILING)
        val downMax = min(downRef, DESCENT_CEILING)
        val clamped = mps.coerceIn(-downMax, upMax)
        val ref = if (clamped >= 0.0) upRef else downRef
        return (if (ref > 0.0) clamped / ref else 0.0).coerceIn(-1.0, 1.0).toFloat()
    }

    /** (N08)(D07) [verticalRateFor] the other way round: the m/s a latched rate asks of her, + up. */
    private fun verticalMpsOf(rate: Double): Double =
        if (rate >= 0.0) min(rate * climbRefMps(), CLIMB_CEILING)
        else max(rate * descendRefMps(), -DESCENT_CEILING)

    /** (N16) Said once, as a cruise is parked at anchor (physTick). A literal, as showCruiseStatus explains. */
    private fun showCruiseParked() {
        val seated = seatedPlayer as? ServerPlayer ?: return
        (seated.level() as? ServerLevel)?.server?.execute {
            PathMessages.send(
                seated, "Cruise held at anchor: it picks up again when she weighs anchor",
                PathMessages.Kind.GOOD, PathMessages.Topic.CRUISE_STATUS
            )
        }
    }

    companion object {
        /**
         * "This ship has no crew station."
         *
         * `BlockPos.asLong()` cannot produce this value -- it packs Y into 12 bits, so the sign bit of the
         * result is never set on its own like this -- which is what makes it safe as a sentinel rather than a
         * position somebody could theoretically stand at.
         */
        const val NO_CREW_STATION: Long = Long.MIN_VALUE

        /**
         * Estimated forward top speed (m/s) for a vessel of [mass] kg carrying [engineCount] engines, read off
         * the [cfg] settings block for its category.
         *
         * Split out from the instance method so a ship that does not exist yet can be quoted the same figure a
         * built one reads on its helm -- a blueprint is priced and rated before there is a hull to measure. Two
         * implementations of this would be two answers to "how fast is it", and the page would be the one
         * quietly lying.
         */
        /**
         * Physics ticks per server tick, as measured by any ship that is running (see [physTick]). Seeded at
         * the usual 3 so the figure is sane before the first sample and while nothing is loaded.
         *
         * A property of the server rather than of any one hull, which is why it is shared: engines burn heat
         * once per PHYSICS tick and shed it once per SERVER tick, so the ratio between the two is what decides
         * how hot an engine can stay -- see [steadyStateHeat].
         */
        @JvmStatic
        @Volatile
        var physTicksPerGameTick = 3.0
            private set

        /** `consumed = physConsumption * this`, per [onServerTick]. */
        private const val PHYS_CONSUMPTION_SCALE = 0.1

        /**
         * The heat (0..100) an engine settles at under sustained full throttle.
         *
         * The readout used to assume 100 -- every engine at its full [EurekaConfig.ShipHandling.enginePowerLinear] --
         * and no engine is ever near that while it is being used. Heat is a balance of three flows per server
         * tick: it gains `(100*exponent - heat*exponent + 1) * engineHeatGain`, sheds
         * `(heat*exponent + 1) * engineHeatLoss`, and is drained by `consumed`, which is one unit per physics
         * tick spent at full throttle scaled by [PHYS_CONSUMPTION_SCALE]. Setting gain equal to the two drains
         * and solving for heat gives the steady state directly.
         *
         * On stock numbers that lands at ~68, i.e. engines make ~68% of their advertised force under load --
         * which is very nearly the whole of the gap between the helm's quoted top speed and the speed a pilot
         * could actually reach.
         */
        @JvmStatic
        fun steadyStateHeat(cfg: EurekaConfig.ShipHandling): Double {
            // Sourced exactly as EngineBlockEntity sources them, which is NOT uniformly: the gain is taken off
            // the ship's own category preset, while the exponent and the loss are read globally. Reading all
            // three off one block would agree with the physics only for as long as the two blocks happen to
            // hold the same numbers, and would quietly start lying the first time either is tuned per category.
            val exponent = EurekaConfig.SERVER.engineHeatChangeExponent.toDouble()
            val gain = cfg.engineHeatGain.toDouble()
            val loss = EurekaConfig.SERVER.engineHeatLoss.toDouble()
            val drain = physTicksPerGameTick * PHYS_CONSUMPTION_SCALE
            val denominator = exponent * (gain + loss)
            // Degenerate config (no exponent, or no heat flow at all): the balance below has no solution, so
            // fall back to the old assumption when the engine can gain heat and to a dead cold one when it can't.
            if (denominator <= 0.0) return if (gain > drain + loss) 100.0 else 0.0
            return ((100.0 * exponent * gain + gain - drain - loss) / denominator).coerceIn(0.0, 100.0)
        }

        @JvmStatic
        fun estimateTopSpeed(cfg: EurekaConfig.ShipHandling, engineCount: Int, mass: Double): Double {
            val scaledMass = mass * cfg.speedMassScale
            var speed = cfg.linearCasualSpeed / 3.0 * cfg.baseSpeed // oldSpeed -> 1
            // What an engine ACTUALLY makes at the throttle this figure describes -- the same lerp
            // EngineBlockEntity applies, at the heat it settles to rather than at a full tank it never sees.
            val perEngine = cfg.enginePowerLinearMin +
                (cfg.enginePowerLinear - cfg.enginePowerLinearMin) * (steadyStateHeat(cfg) / 100.0)
            val fullPower = engineCount * perEngine
            if (fullPower > 0.0 && scaledMass > 0.0) {
                var extra = fullPower
                val boost = max(
                    (extra - cfg.enginePowerLinear * cfg.engineBoostOffset) * cfg.engineBoost,
                    0.0
                )
                extra += boost + boost * boost * cfg.engineBoostExponentialPower
                extra /= scaledMass
                val smoothing = 1 / (cfg.maxSpeedFromEngines * 0.638)
                speed += atan(extra * smoothing) / smoothing // * oldSpeed (=1)
            }
            return max(cfg.baseSpeed, speed)
        }

        /**
         * (speed) Her engines' power per unit of throttle, m/s, from their combined [force] against her [scaledMass]:
         * what the engine term of the speed is fed with, the boost and its square included. 0 with no engine force.
         * Worked out afresh each physics tick from extraForceLinear, never in place on it: onServerTick refreshes it
         * once a server tick, and boosted and divided in place, every physics tick after the first saw nothing.
         */
        @JvmStatic
        fun enginePowerOf(cfg: EurekaConfig.ShipHandling, force: Double, scaledMass: Double): Double {
            if (force == 0.0 || scaledMass <= 0.0) return 0.0
            val boost = max((force - cfg.enginePowerLinear * cfg.engineBoostOffset) * cfg.engineBoost, 0.0)
            return (force + boost + boost * boost * cfg.engineBoostExponentialPower) / scaledMass
        }

        /** (speed) [enginePowerOf] for [engineCount] engines at the heat they settle at under load: Top Speed's. */
        @JvmStatic
        fun steadyEnginePower(cfg: EurekaConfig.ShipHandling, engineCount: Int, mass: Double): Double {
            val perEngine = cfg.enginePowerLinearMin +
                (cfg.enginePowerLinear - cfg.enginePowerLinearMin) * (steadyStateHeat(cfg) / 100.0)
            return enginePowerOf(cfg, engineCount * perEngine, mass * cfg.speedMassScale)
        }

        /**
         * (speed) The speed, m/s, + ahead, a throttle [o] (-1..1) commands at engine [power]: the base term, the
         * throttle times the engine-less speed, and the engines' atan, capped at maxSpeedFromEngines ahead and
         * maxReverseSpeedFromEngines astern. The arithmetic getPlayerForwardVel ran on the throttle before the speed
         * law, and the helm's Top Speed at o = 1.
         */
        @JvmStatic
        fun throttleSpeed(cfg: EurekaConfig.ShipHandling, o: Double, power: Double): Double {
            val base = o * cfg.linearCasualSpeed / 3.0 * cfg.baseSpeed
            if (power == 0.0) return base
            val cap = if (base < 0.0) cfg.maxReverseSpeedFromEngines else cfg.maxSpeedFromEngines
            return base + atanMax(cap, power * o)
        }

        /**
         * (speed) The throttle that commands [speed] at engine [power]: [throttleSpeed]'s inverse, by bisection, since
         * it is monotonic. A speed past what full throttle makes reads as full throttle.
         */
        @JvmStatic
        fun throttleFor(cfg: EurekaConfig.ShipHandling, speed: Double, power: Double): Double {
            if (speed == 0.0 || speed.isNaN()) return 0.0
            val s = sign(speed)
            val wanted = abs(speed)
            if (wanted >= abs(throttleSpeed(cfg, s, power))) return s
            var lo = 0.0
            var hi = 1.0
            repeat(SPEED_SOLVE_STEPS) {
                val mid = (lo + hi) / 2.0
                if (abs(throttleSpeed(cfg, s * mid, power)) < wanted) lo = mid else hi = mid
            }
            return s * (lo + hi) / 2.0
        }

        // (speed) x limited to max by atan, as smoothingATanMax does; 0 for a cap of 0 or less.
        private fun atanMax(max: Double, x: Double): Double {
            if (max <= 0.0) return 0.0
            val k = 1.0 / (max * 0.638)
            return atan(x * k) / k
        }

        /**
         * (speed) [speed] moved one physics tick toward [goal] on the approach law: by (gap + K * [top]) / tau a
         * second, tau = [seconds] / ln((1 + K) / K), so a move from 0 to [top] takes exactly [seconds] and a smaller
         * one less, on the exponential shape the old throttle had, and it lands on [goal] rather than crawling at it
         * for minutes. 0 seconds = at once.
         */
        @JvmStatic
        fun approachSpeed(speed: Double, goal: Double, seconds: Double, top: Double): Double {
            if (seconds <= 0.0) return goal
            val gap = abs(goal - speed)
            val step = (gap + SPEED_APPROACH_TAIL * top) * SPEED_APPROACH_LN / seconds * PHYS_DT
            return if (gap <= step) goal else speed + sign(goal - speed) * step
        }

        /** (speed) [speed] braked one physics tick straight toward 0, at [top] / [seconds] m/s a second; 0 at once. */
        @JvmStatic
        fun brakeSpeed(speed: Double, seconds: Double, top: Double): Double {
            if (seconds <= 0.0) return 0.0
            val step = top / seconds * PHYS_DT
            return if (abs(speed) <= step) 0.0 else speed - sign(speed) * step
        }

        /**
         * (speed) The old throttle law, one physics tick, for a Ramp or Brake time left at its default: the throttle
         * [o] (as last solved) opened toward the one that commands [goal] on the time constant [tau], seconds, and the
         * speed that commands at engine [power] read back -- landing on [goal] rather than passing it from [speed], the
         * speed she was commanded. The throttle is the state, as it was, so the speed sags with heat as it did.
         */
        @JvmStatic
        fun pressSpeed(
            cfg: EurekaConfig.ShipHandling,
            speed: Double,
            o: Double,
            goal: Double,
            tau: Double,
            power: Double
        ): Double {
            val next = throttleSpeed(cfg, o + (throttleFor(cfg, goal, power) - o) * min(PHYS_DT / tau, 1.0), power)
            return if ((next - goal) * (speed - goal) <= 0.0) goal else next
        }

        /**
         * (speed) The old let-go, one physics tick, for a Release cut-off left at its default within the cap: the
         * throttle [o] closing on her mass's time constant ([SpeedLaw.coastTau]) as it did, plus a tail of
         * [SpeedLaw.coastTail] that lands it on 0 at about her cut-off rather than leaving it to crawl for minutes,
         * and the speed that commands at engine [power] read back.
         */
        @JvmStatic
        fun releaseSpeed(cfg: EurekaConfig.ShipHandling, o: Double, law: SpeedLaw, power: Double): Double {
            val step = (abs(o) + law.coastTail) * min(PHYS_DT / law.coastTau, 1.0)
            return if (abs(o) <= step) 0.0 else throttleSpeed(cfg, o - sign(o) * step, power)
        }

        /**
         * (speed) An old-law [next] speed, unless it falls from [speed] by more than SPEED_SAG_SHARE of her top speed
         * in one tick -- no heat sag does; a take-off or engines lost can -- when it is glided down to over her Release
         * cut-off instead, as a goal under her speed is on a law of her own.
         */
        @JvmStatic
        fun saggedSpeed(speed: Double, next: Double, law: SpeedLaw): Double =
            if (abs(speed) - abs(next) > SPEED_SAG_SHARE * law.top) {
                approachSpeed(speed, next, law.cutoff, law.top)
            } else {
                next
            }

        /**
         * (speed) A closed loop's [want] taken from [from] no faster than [law] lets a pilot: up at her ramp, down at
         * her release cut-off, and through 0 by way of a release to it. A loop creeps its want a little each tick, so
         * the step is timed toward the speed it is aiming at ([aim]) when that lies the same way and further on: she
         * then eases there at her Ramp time, as a held key would take her, never passing [want].
         */
        @JvmStatic
        fun limitSpeed(from: Double, want: Double, aim: Double, law: SpeedLaw, ramp: Double = law.ramp): Double {
            if (from * want < 0.0) return approachSpeed(from, 0.0, law.cutoff, law.top)
            val time = if (abs(want) > abs(from)) ramp else law.cutoff
            val toward = if ((aim - from) * (want - from) > 0.0 && abs(aim - from) > abs(want - from)) aim else want
            val next = approachSpeed(from, toward, time, law.top)
            return if ((next - want) * (from - want) <= 0.0) want else next
        }

        fun getOrCreate(ship: LoadedServerShip): EurekaShipControl {
            return ship.getAttachment<EurekaShipControl>()
                ?: EurekaShipControl().also { ship.setAttachment(it) }
        }

        private const val ALIGN_THRESHOLD = 0.01

        // (0.1.4) A loop's aim is never scaled up more than 1 / this for damage, so a hull all but stopped by it does
        // not aim at an absurd command.
        private const val DAMAGED_AIM_FLOOR = 0.05

        // (0.1.4) Dynamic's loop hold fades in over this much of her speed-ramp multiplier above 1 (0.6 is heft 0.15 at
        // the default dynamicMassiveSpeedRamp of 5), so one block past small is not a step in how a loop runs.
        private const val DYNAMIC_LOOP_FADE = 0.6
        private const val DISASSEMBLE_THRESHOLD = 0.02

        // The default top turn speed, as an edge LINEAR speed (m/s); divided by the ship's turn radius to get
        // the yaw rate. A ship's own top speed from the helm's Turn pop-up replaces it (see TurnTuning).
        private const val TURN_OMEGA_MAX_LINEAR = 24.0

        // Hard ceiling (deg/s) on a turn rate typed into the helm's manual Turn box. The physical cap above
        // reaches ~86 deg/s on large ships, which is too aggressive for a cruise orbit; this bounds the typed
        // value so the tightest settable circle stays reasonable. Only limits the MENU set, not driving.
        private const val CRUISE_TURN_DEG_MAX = 16.0

        // Drag-trim dials (see dragTrimMps). GAIN is per physics tick and deliberately far slower than the
        // force controller it wraps, so the outer loop can't oscillate against the inner one; raise it for
        // a quicker settle onto top speed, lower it if the speed hunts. BAND is how close to the target the
        // ship must already be before the correction starts accumulating at all. MAX_FRACTION then caps it,
        // as anti-windup for a ship that cannot move. Both are deliberately small: this now answers only the
        // real residual, the large shortfall it was originally sized for having turned out to be the engine
        // force being consumed on the first physics tick that read it. RELEASE bleeds the trim away when the
        // pilot lets off, so it never carries a stale correction into the next run.
        private const val DRAG_TRIM_GAIN = 0.03
        private const val DRAG_TRIM_BAND = 0.25
        private const val DRAG_TRIM_MAX_FRACTION = 0.25
        private const val DRAG_TRIM_RELEASE = 0.9
        private const val DRAG_TRIM_DEAD_ZONE = 0.05

        // Per-tick gain of the closed-loop throttle trim that lands a menu-typed forward speed on its exact m/s
        // (see cruiseTargetSpeedMps). Small so the outer loop stays slower than the inner force P-controller and
        // doesn't oscillate; the ship converges over ~1-2 s. Tunable feel dial.
        private const val CRUISE_SPEED_TRIM = 0.15

        // Below this commanded speed (m/s) a replay is not really asking the hull to go anywhere, so nothing
        // it does or fails to do says whether it is blocked. Covers every recorded pause.
        private const val STALL_MIN_SPEED = 0.5

        // Fraction of the commanded speed a hull must be making to count as under way rather than stuck. Low
        // on purpose: half speed is a ship having a hard time, and a quarter is a ship going nowhere.
        private const val STALL_FRACTION = 0.25

        // Per-phys-tick blend of a held Space/V into the latched vertical climb/descend rate (tap = small nudge,
        // hold = ramp toward full). Higher = snappier vertical trim.
        private const val VERTICAL_TRIM = 0.06f
        // balloonLiftMultiplier scales every balloon-lift consumer coherently: the physTick lift
        // budget, the ascend-speed bonus, and the airborne/thrust-assist check. 0 = balloons provide
        // no lift at all (debug lever for "ship hovers above the water" investigations). This is
        // flight lift, NOT water buoyancy -- the latter is VS2's buoyantFactor (floaters/air pockets).
        private val forcePerBalloon
            get() = EurekaConfig.SERVER.massPerBalloon * -GRAVITY * EurekaConfig.SERVER.balloonLiftMultiplier

        private const val GRAVITY = -10.0

        /**
         * How much of gravity a fully-drained founder has pressed on it, over and above losing its
         * buoyant factor. Displacement physics can float a wooden hull whatever the factor says, so the
         * ramp has to win by force; drag is what keeps the resulting descent slow.
         */
        private const val SINK_PUSH = 1.5

        /** Vertical-velocity damping (per second) on a held airborne hull, so the hang is a hang. */
        private const val HOLD_DAMP = 1.0

        /**
         * Longest a hull is held while the game thread decides on a hold (N27), in seconds: after her wheel goes, or
         * after a raider crosses her line, which ShipFoundering answers within a second by striking her wheel and
         * the conquest hold half a second after that.
         */
        private const val PENDING_SECONDS = 3.0

        /**
         * How hard a hold's dip trims her float: share of it per block she rides above the mark (N27, B16). Soft
         * enough to leave her about half her ride on 1.21.x's swell (simulated), firm enough to reach most of the dip.
         */
        private const val DIP_STIFFNESS = 2.0

        /**
         * The dip's damping, in factor units per block a second she is rising (N27). Absolute, not a share of her
         * float: a high float was overcorrected every tick and chattered (12-08 review). Simulated on the shipped
         * hulls and a float of 40: no chatter, and 94-99% of the dip reached.
         */
        private const val DIP_DAMPING = 6.0

        /** The share of the gap a release's drain-from value closes each tick: a quarter-second average (N27). */
        private const val SINK_FROM_BLEND = 1.0 / (60.0 * 0.25)

        /** Seconds over which a hold's dip eases its mark down to the full depth (N27). */
        private const val DIP_RAMP_SECONDS = 4.0

        /** The dip's integral, share of her float per block-second above the mark (N27): slow, only finishing. */
        private const val DIP_INTEGRAL = 0.2

        /** The most of her float the dip's integral may take or give, so it can never wind up into a plunge. */
        private const val DIP_INTEGRAL_CAP = 0.6

        /** The least of her float a hold's dip may leave her (N27). */
        private const val DIP_MIN_FACTOR = 0.2

        /**
         * One physics tick, in seconds. VS-core steps its physics at 60 Hz (the same figure the path
         * servo's stability note at [pathServo] is written against), and this file has always leaned on
         * that rate implicitly; the depth hold's sliding setpoint and a helmless hull's foundering ramp are
         * where the number is spelled out.
         */
        private const val PHYS_DT = 1.0 / 60.0

        /**
         * How stiffly the release cut-off brakes, per second. The episode's rate caps it, so this only decides
         * how the last of the turn is taken out: stiff enough that the turn runs straight down to zero instead
         * of trailing off. Half of one tick's worth at 60 Hz, so it settles without overshoot, and it stays
         * stable even if physics ran three times slower.
         */
        private const val YAW_BRAKE_GAIN = 0.5 / PHYS_DT

        /** Yaw rate (rad/s) below which a ship counts as not turning, about 0.06 degrees a second. */
        private const val YAW_STOP_EPS = 1e-3

        /**
         * D05: a coasting ship parks once she is slower than this across the water, in m/s... Low, so the brake
         * that takes over only finishes a creep a seated let-go would also be ending (0.3 cut airship glides short).
         */
        private const val COAST_REST_MPS = 0.05

        /** ...turns slower than this, in rad/s (about 1.1 degrees a second)... */
        private const val COAST_REST_YAW = 0.02

        /** ...and her throttle is under this share (an airship's 1% is still near 1 m/s, so speed decides there). */
        private const val COAST_REST_THROTTLE = 0.01

        /** How quickly a sway eases in and out, m/s per second: the default top sway speed in two seconds. */
        private const val SWAY_RAMP = 1.0

        /** How quickly a sway's cut on the speed ahead comes and goes, per second: 80% of it in 1.6 seconds. */
        private const val SWAY_CUT_RATE = 0.5

        /**
         * Sternway (m/s) that hands the turn keys over to steering astern, and the smaller figure under which
         * they come back -- see steerAstern. With S held they switch from anything under ASTERN_EXIT ahead.
         */
        private const val ASTERN_ENTER = 0.5
        private const val ASTERN_EXIT = 0.2

        /** (D06) Physics ticks of the splash cut: a quarter second at 60 Hz. */
        private const val SPLASH_TICKS = 15

        /** (D06) Physics ticks after the cut over which her thrust comes back softly: two seconds. */
        private const val SPLASH_RECOVER_TICKS = 120

        /** (D06) The last of those, over which it blends from the soft 1x up to her full assist: half a second. */
        private const val SPLASH_RAMP_TICKS = 30

        /** (D06) The share of her speed each cut tick takes, about 0.142: SPLASH_TICKS of them leave 10%. */
        private val SPLASH_STEP = 1.0 - 0.1.pow(1.0 / SPLASH_TICKS)

        /** (D04) Seconds out of the water, and on the ground, before land mode engages. */
        private const val LAND_ENGAGE_S = 0.5

        /**
         * (D04) VS2's sea-plane overlap up to which she still counts as out of the water for land mode: a hull resting
         * on a beach level with the sea can sit a sliver into that plane by contact alone. The keel sample still finds
         * real water under any part of her keel within 0.2 s, so all this gives up is the plane's quicker answer
         * below it. The same figure as waterAltitudeHoldMinOverlap's default.
         */
        private const val LAND_WET_OVERLAP = 0.05

        /**
         * (D04) Land mode's speed gain, per second: aground the thrust multiplier is this over the category's
         * speedMassScale. On grass (friction 0.5) she makes her land speed less about 0.25 m/s (toy model); raise it
         * (30 at most) if heavy hulls fall short in game.
         */
        private const val LAND_GRIP = 20.0

        /** (D04) How fast the land ceiling eases down on a beaching, and back up on leaving, m/s per second. */
        private const val LAND_SLEW = 4.0

        /** (D04) How far the rising ceiling must clear her speed, m/s, before it is let go. */
        private const val LAND_RELEASE_MARGIN = 2.0

        /**
         * (D04) Falling faster than this, m/s, she is off the ground, not aground: a drop off a ledge or a waterfall
         * passes it in about a third of a second, while driving down any slope at land speed stays under it.
         */
        private const val LAND_FALL_MPS = 3.0

        /** (N19) Moving faster than this, m/s, across or up and down, a ship over the ground is not resting on it. */
        private const val FLIGHT_LOCK_STILL_MPS = 0.5

        /**
         * (N19) How long, in seconds, a ship must rest still within a block of the ground before Flight Off can be
         * ticked there: longer than the helm's ground sample (every 20 ticks) can be stale.
         */
        private const val FLIGHT_LOCK_SETTLE_S = 1.5

        /**
         * (N19/N20 review) A held Flight Off lets go once she is plainly in the air -- no hull of hers touching water,
         * no ground within FLIGHT_LOCK_AIR_GROUND blocks under her centre (or none read), and falling faster than
         * FLIGHT_LOCK_STILL_MPS -- for FLIGHT_LOCK_RELEASE_S seconds. Two blocks keeps it holding over a ditch or a
         * stream cut on rough land; falling keeps it holding at rest before her first ground sample after a load.
         */
        private const val FLIGHT_LOCK_AIR_GROUND = 2
        private const val FLIGHT_LOCK_RELEASE_S = 0.5

        /**
         * (N20) The room left under her depth cap is taken over at least this many blocks: the deeper she goes the
         * slower V lowers her, but a small cap (a raft's half block) must not make the loop so stiff it rings. In the
         * toy model a raft with a 0.5 cap rang to 1.26 blocks deep without it.
         */
        private const val SINK_ROOM_REF = 1.5

        /** (N20) The keel depth the lowering rate is scaled by is never taken under this, in blocks (toy model). */
        private const val SINK_MIN_DEPTH = 0.5

        /** (N20) Let go of V, her float comes back with this time constant, in seconds. */
        private const val SINK_RISE_S = 1.5

        /** (N20) The share of her lowering each physics tick keeps once V is let go. */
        private val SINK_RISE_DECAY = exp(-PHYS_DT / SINK_RISE_S)

        /** (N20) The most her float is ever divided by: a bound far past any cap the guard allows. */
        private const val SINK_MAX_MULT = 40.0

        /**
         * (N19/N20 review) The fastest waterSinkSpeed is taken at, blocks/s: the default. In the toy model (sink3.js,
         * room floor on, heave laws p 0.7-1.5, damping 1-4/s, share 0.5 and 1.0) it overshoots her cap by 0.24 at most,
         * inside the 0.5 deck guard; 0.85 overshoots by 0.51 and 1.0 by 1.04, flooding decks at a high share.
         */
        private const val SINK_SPEED_MAX = 0.75

        /**
         * (N19/N20 review) The N27 hold takes its mark on a hull V had lowered once her lowering has relaxed to this
         * (her float divided by no more than it) and she is rising no faster than [SINK_HOLD_RISE_MPS], m/s.
         */
        private const val SINK_HOLD_MULT = 1.02
        private const val SINK_HOLD_RISE_MPS = 0.05

        /** (speed) The approach law's tail, K: a share of her top speed added to the gap, so an approach ends. */
        private const val SPEED_APPROACH_TAIL = 0.05

        /** (speed) ln((1 + K) / K): with it a full approach, 0 to top, takes exactly its time. */
        private val SPEED_APPROACH_LN = ln((1.0 + SPEED_APPROACH_TAIL) / SPEED_APPROACH_TAIL)

        /** (speed)(halt) Headway under this, m/s, is stopped: for the wait after a brake, and the client's "Halted". */
        const val SPEED_STOP_HEADWAY = 0.3

        /** (speed) The longest she waits at 0 after a brake for her way to die, seconds. */
        private const val SPEED_STOP_WAIT_S = 3.0

        /** (speed) The least top speed a law is timed against, m/s, so a hull that cannot move divides by no 0. */
        private const val SPEED_TOP_MIN = 0.1

        /** (speed) Bisection steps solving the throttle back from a speed: a millionth of its range. */
        private const val SPEED_SOLVE_STEPS = 20

        /** (speed) The throttles making 95% and 5% of her top speed (default Ramp and Cut-off), kept off 1 and 0. */
        private const val SPEED_O95_MAX = 0.999
        private const val SPEED_O05_MIN = 1e-4

        /**
         * (speed) The most an old-law speed may fall in one physics tick, as a share of her top speed, before it is
         * glided instead (saggedSpeed). Heat sags and the old let-go fall well under it; a take-off does not.
         */
        private const val SPEED_SAG_SHARE = 0.05

        // (speed) The law's phases (getPlayerForwardVel), for the drag trim's gate.
        private const val SPEED_HALT = 1
        private const val SPEED_LOOP = 2
        private const val SPEED_BRAKE = 3
        private const val SPEED_STOPPED = 4
        private const val SPEED_RAMP = 5
        private const val SPEED_HOLD = 6
        private const val SPEED_RELEASE = 7

        // (N05)(N15) How fast the caps she runs on ease to a new category's, m/s per second: a hybrid crossing the
        // waterline (30 to 25 and back) takes 2.5 s, and the command, clamped to them, glides with them.
        private const val SPEED_CAP_EASE = 2.0

        // (N08) The fastest anything climbs on its balloons or a route, m/s (A2), before her live top speed caps it
        // lower.
        const val CLIMB_CEILING = 10.0

        // (N08) The fastest a descent is ever asked for, m/s (A2, B5): V, a cruise, a route or a replay.
        const val DESCENT_CEILING = 10.0

        // (N08) How fast V's descent eases in, m/s per second (B5): from a hover to the airship's 7.5 in about 2 s,
        // while the balloons still carry a share of her weight throughout (toy model: never less than 0.58 m/s2 of
        // it).
        private const val DESCENT_EASE = 4.0

        // (N36 review) The least a Stop time of her own is timed against, m/s: with her top in the direction she is
        // moving set to 0 the ease-off would otherwise shrink by a share each tick and never reach still (the hold's
        // spring would never take over). Every default top is far above it.
        private const val STOP_REF_MIN = 0.1

        // (N36) verticalSet while neither the Dive set nor the Climb set is in force: her category's numbers, as
        // before.
        private const val CATEGORY_SET = -1

        // (N37) How long her share of the swell takes to ease to a dive's, in seconds (a time constant), and that as a
        // blend for one physics tick; and the share counted as the full swell, at which her hulls have it back whole.
        private const val SUB_WAVE_EASE_S = 0.5
        private val SUB_WAVE_BLEND = 1.0 - exp(-PHYS_DT / SUB_WAVE_EASE_S)
        private const val SUB_WAVE_FULL = 0.999
        // (N37 review) How long her hulls have had a share before SubWaves.checkHook looks for the mixin, seconds.
        private const val SUB_WAVE_HOOK_CHECK_S = 1.0
    }

    override fun onServerTick() {
        // A deferred teardown with no wheel left waiting on it (broken, or unloaded and rebuilt without its retry)
        // ends here after about a second, align and all (12-08 review). This attachment outlives both within a
        // session, so the flag stayed set until a restart, keeping turn cruise and the release cut-off off.
        if (!disassembling) {
            disassembleOrderAge = 0
        } else if (++disassembleOrderAge > 20) {
            disassembling = false
            aligning = false
            disassembleOrderAge = 0
        }
        extraForceLinear = powerLinear
        powerLinear = 0.0

        extraForceAngular = powerAngular
        powerAngular = 0.0

        consumed = physConsumption * /* should be physics ticks based*/ 0.1f
        physConsumption = 0.0f

        // Fold this ship's physics-tick count into the server-wide rate [estimateTopSpeed] reads. Smoothed
        // because the count jitters by one under load, and skipped on a zero count so a ship whose physics
        // isn't running (unloaded, or the tick after assembly) can't drag the figure to nothing.
        if (physTickCount > 0) {
            physTicksPerGameTick = physTicksPerGameTick * 0.9 + physTickCount * 0.1
            physTickCount = 0
        }

        // Finalize last tick's engine fuel-tank average into the synced percent, then swap the double buffer.
        // Order-independent of the engine block-entity ticks (they fill accumNext; we read the settled accum).
        engineFuelPercent = if (engineFuelCount > 0)
            ((engineFuelAccum / engineFuelCount) * 100.0).roundToInt().coerceIn(0, 100) else 0
        engineFuelAccum = engineFuelAccumNext
        engineFuelCount = engineFuelCountNext
        engineFuelAccumNext = 0.0
        engineFuelCountNext = 0

        // (0.1.4) Her Dynamic handling first, since the SpeedLaw below is built on it.
        refreshDynamic()
        // (speed) Her SpeedLaw for the ticks to come: her tuning, her category, her pooled mass and engines as of now.
        speedLaw = resolveSpeedLaw()
    }
}
