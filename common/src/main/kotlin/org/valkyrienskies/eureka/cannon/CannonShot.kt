package org.valkyrienskies.eureka.cannon

import org.valkyrienskies.eureka.util.nbt.*

import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.TicketType
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.ItemSupplier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.joml.Vector3f
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaEntities
import org.valkyrienskies.mod.common.getShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.eureka.item.CannonCharge
import org.valkyrienskies.eureka.item.Cannonball
import org.valkyrienskies.eureka.item.Load
import org.valkyrienskies.eureka.item.CannonballItem
import org.valkyrienskies.eureka.item.LevelSpec
import org.valkyrienskies.eureka.item.RoundEnchant
import org.valkyrienskies.eureka.item.RoundEnchants
import org.valkyrienskies.eureka.ship.ShipFreeze
import org.valkyrienskies.eureka.ship.ShipMarine
import org.valkyrienskies.eureka.util.ShipFireSpread
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import java.util.UUID
import kotlin.math.asin

/**
 * A round in flight.
 *
 * ## It finds ship blocks for free
 * `level.clip` is not vanilla's here: VS2 wraps `BlockGetter.clip` so every raycast walks the ships too. The
 * hit it returns is in **two different coordinate spaces at once**, and both are the ones we want:
 *
 *  - [net.minecraft.world.phys.BlockHitResult.getBlockPos] is a **shipyard** position, so it can be read and
 *    written directly and its neighbours are the real neighbours on that hull.
 *  - `location` has been transformed back to **world** space, so it is where the flash and the noise belong.
 *
 * Mixing those two up is the classic way to write a cannon that explodes in the ocean a thousand blocks from
 * the ship it hit.
 *
 * ## Why it steps its own raycast rather than extending Projectile
 * The same reason [org.valkyrienskies.eureka.bottle.ThrownShipBottle] does: a plain [Entity] that clips its
 * own path each tick is simpler to reason about than the projectile hierarchy's interaction with ship
 * transforms, and the clip mixin means it loses nothing by it.
 */
class CannonShot(type: EntityType<out CannonShot>, level: Level) : Entity(type, level), ItemSupplier {

    init {
        // Culling is the client's business and the shot's enemy: Sodium culls entities by the render
        // SECTION they stand in, and a shot past the loaded-chunk line stands in no section at all --
        // tracked by the server (MixinCannonShotTracking) yet skipped by the renderer. noCulling skips
        // section and frustum culling both; the distance gate stays shouldRenderAtSqrDistance, so the
        // player's /vs cannonball-render-distance knob still rules the draw.
        noCulling = true
    }

    /**
     * What this round is and what is packed behind it. Only meaningful on the server; the client just needs
     * the sprite, and the sprite it gets is the **plain** ball of that metal -- a charge is a thing inside
     * the shell, so a round in the air looks like the metal it is made of whatever it is carrying.
     */
    var load: Load = Load(Cannonball.IRON, CannonCharge.PLAIN)

    /**
     * Who fired it, so a shot does not immediately hit the gunner leaning over the barrel.
     *
     * Not persisted: a round is airborne for at most a couple of seconds, so a shot that survives a reload has
     * already outlived anything this would protect.
     */
    var firedBy: Entity? = null

    /**
     * Game time of the last CLIENT tick that ran, so the far-flight pass in EurekaModFabric can tell
     * a vanilla-ticked shot from one starved past the loaded-chunk line -- see that hook for the
     * frozen-anchor story. Server-side it just sits at its initial value.
     */
    var lastClientTick = Long.MIN_VALUE

    /** The last chunk this shot bought a simulation ticket for -- see the ticket block in [tick]. */
    private var lastTicketChunk = Long.MIN_VALUE

    /**
     * The blocks of the gun that fired this, which the shot passes straight through.
     *
     * A muzzle is not a point outside the gun -- it is a hole *in* it -- so at some elevations the shot
     * begins its first step inside its own barrel's collision box and detonates against the cannon that
     * fired it. Depressed 22.5 degrees was the case that showed it: the bore sits four thousandths of a
     * block above the front half's hitbox, close enough that the first step clips it. At full depression the
     * muzzle drops below that box and the same shot leaves cleanly, which is exactly the kind of margin that
     * should not be deciding whether a gun destroys itself.
     *
     * Only *this* gun is exempt, not cannons in general. Silencing an enemy's guns by shooting them is worth
     * having, so the exemption has to be about the shot's own origin rather than about the block type.
     */
    private var gun: Array<BlockPos> = emptyArray()

    /**
     * Where the bore's mouth was, in world space, and every ship of the vessel the gun stood on -- the
     * firing hull plus its welded armada. Together they decide what a round refuses to strike: any block
     * belonging to its own vessel, and anyone ABOARD its own vessel, at any range.
     *
     * The gun-block exemption above was not enough once the elevation went to five-degree steps, and a
     * distance grace was not enough either -- an instrumented build showed why. A gun laid fifteen degrees
     * down on a ranked broadside sends its bore line through the seated gunners of the rank AHEAD, about
     * four blocks out; at twenty-five it rakes two tiers. No radius fits every deck plan, so the rule is
     * identity instead: a ship's own guns cannot hole her and cannot kill her crew, wherever aboard her
     * they stand. An enemy alongside stays fair game at any range -- her hull and her crew are another
     * ship's -- which is what a radius could never get right in both directions at once.
     *
     * [ARMING_DISTANCE] remains as the muzzle-adjacent grace for what identity cannot cover: the ground
     * a shore battery stands on, and anything hugging the muzzle itself.
     *
     * None of this persists, like [firedBy]: a shot that outlives a chunk reload comes back fully armed,
     * which errs on the side of the ball behaving like a ball.
     */
    private var muzzle: Vec3? = null
    private var ownVessel: Set<Long> = emptySet()

    private var age = 0

    /**
     * Strikes this round has left: four for armor-piercing, one for everything else -- see [Load.impacts].
     * A round with strikes remaining flies on through whatever it just hit instead of being spent on it.
     */
    private var impactsLeft = 1

    /**
     * What the opening block strike rolled, which every follow-through is a share of. The chain hangs off
     * the FIRST hit alone -- 75%, 50%, 25% of it, never of each other -- so a lucky opening carries the
     * whole run and a poor one dooms it. Zero until that first hit lands.
     */
    private var baseRoll = 0

    /** How many block strikes have landed, indexing [Load.followThrough]'s shares. */
    private var blockImpacts = 0

    /**
     * Entities this round has already gone through, so a target as wide as the step never soaks two of an
     * armor-piercing round's strikes in consecutive ticks. Not persisted, same as [firedBy] and for the same
     * reason: nothing here outlives a flight measured in seconds.
     */
    private val pierced = HashSet<Int>()

    /**
     * Break effects this round has left to spend, across all of its impacts.
     *
     * A per-impact ration alone is not enough for an armor-piercing round: four impacts at four effects
     * each is sixteen, arriving in four bursts a tick or two apart, which is the stutter this exists to
     * stop. So the round carries one budget for its whole flight and the last impacts of a heavy one land
     * quietly -- by which point the ball is deep inside a hull and its holes are behind three walls that
     * nobody is looking through anyway.
     */
    private var effectBudget = EFFECT_BUDGET

    /** (0.1.5) A Homing round's steering; null for any other, and for one that woke from a save (it flies straight on). */
    private var guide: HomingGuide? = null

    /** (0.1.5) Who goes with a Boarding round, and the gun a mob among them was serving. See [Boarding]. */
    private var boarder: UUID? = null
    private var boarderGun: BlockPos? = null

    /** (0.1.5) Where a Boarding round went into the water it is in now, if it is in any. */
    private var splash: Vec3? = null

    /** (0.1.5) How far an enchanted round has come, in blocks. */
    private var travelled = 0.0

    /** (0.1.5) The chunks ahead a fast round has already asked for ([scoutAhead]). */
    private val scouted = HashSet<Long>()

    /** A cannonball is not a thing you can attack. */
    override fun hurt(source: DamageSource, amount: Float): Boolean = false

    /**
     * How far away a shot in flight still draws. Vanilla sizes this off the bounding box -- about 77
     * blocks for a shot -- which made long shots vanish mid-arc while the guns that threw them were still
     * plainly visible. Config-driven (client side, cosmetic); the tracking range at registration is what
     * actually caps it, see [EurekaEntities.CANNON_SHOT].
     */
    override fun shouldRenderAtSqrDistance(distance: Double): Boolean {
        val range = EurekaConfig.CLIENT.cannonShotRenderDistance.toDouble().coerceAtLeast(0.0)
        return distance < range * range
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        builder.define(SHOWN, ItemStack.EMPTY)
        builder.define(POWDER, PowderCharge.SINGLE.ordinal)
        builder.define(GRAVITY, PowderCharge.SINGLE.gravity.toFloat())
        builder.define(DRAG, PowderCharge.SINGLE.drag.toFloat())
        builder.define(FLIGHT, Vector3f())
    }

    /**
     * (0.1.5) The client takes a fast or steering round's velocity from [FLIGHT], whole, and not from the motion packets:
     * those carry at most 3.9 blocks a tick along each axis, a third of what a Velocity V round does, and the client
     * flying it at that between the server's corrections is a ball that stutters backwards across the sky.
     */
    override fun onSyncedDataUpdated(key: EntityDataAccessor<*>) {
        super.onSyncedDataUpdated(key)
        if (key == FLIGHT && level().isClientSide) flight()?.let { deltaMovement = it }
    }

    override fun lerpMotion(x: Double, y: Double, z: Double) {
        if (flight() == null) super.lerpMotion(x, y, z)
    }

    private fun flight(): Vec3? {
        val v = entityData.get(FLIGHT)
        return if (v.x == 0f && v.y == 0f && v.z == 0f) null else Vec3(v.x.toDouble(), v.y.toDouble(), v.z.toDouble())
    }

    private fun syncFlight() {
        if (!load.enchants.has(RoundEnchant.VELOCITY) && !load.enchants.has(RoundEnchant.HOMING)) return
        entityData.set(FLIGHT, Vector3f(deltaMovement.x.toFloat(), deltaMovement.y.toFloat(), deltaMovement.z.toFloat()))
    }

    override fun getItem(): ItemStack = entityData.get(SHOWN)

    /**
     * How much powder threw this, which is what decides its whole arc.
     *
     * **Synced, and it has to be.** The client integrates the flight itself rather than being told where the
     * ball is (see [tick]). Muzzle velocity does not need syncing -- it is spent once and rides along inside
     * the spawn packet's velocity -- and gravity and drag now ride their own [GRAVITY]/[DRAG] values, frozen
     * at launch, so a live /armada retune or a guest's stale local file cannot bend an arc mid-flight. The
     * ordinal still syncs for everything else that reads the measure off the shot.
     */
    val charge: PowderCharge get() = PowderCharge.of(entityData.get(POWDER))

    /**
     * [charge] is handed in rather than read off the gun, because by the time the ball is in the air the gun
     * is out of the picture -- and a shot's arc has to keep answering to the measure that actually threw it,
     * not to whatever the breech happens to be set to by the time it lands.
     */
    fun launch(
        from: Vec3,
        direction: Vec3,
        load: Load,
        shownAs: ItemStack,
        charge: PowderCharge,
        speedOverride: Double? = null
    ) {
        this.load = load
        this.impactsLeft = load.impacts
        entityData.set(SHOWN, shownAs.copyWithCount(1))
        entityData.set(POWDER, charge.ordinal)
        // Frozen at launch: an /armada gravity change mid-flight must not bend an arc already flying, and a
        // guest client's local config must not disagree with the number the server integrates. See GRAVITY.
        // (0.1.5) The charge's numbers, as a Velocity enchantment changes them: RoundFlight, which the crews solve by too.
        val flight = RoundFlight.of(charge, load.enchants)
        entityData.set(GRAVITY, flight.gravity.toFloat())
        entityData.set(DRAG, flight.drag.toFloat())
        setPos(from.x, from.y, from.z)
        // The override is the AI's solved muzzle speed -- spent once, right here, so it needs no syncing
        // and no persistence: the client reads the resulting velocity off the spawn packet like any other,
        // and gravity/drag still come from the synced charge.
        deltaMovement = direction.normalize().scale(speedOverride ?: flight.speed)
        if (load.enchants.has(RoundEnchant.HOMING)) {
            guide = HomingGuide(ownVessel, Math.toDegrees(asin(direction.normalize().y.coerceIn(-1.0, 1.0))))
        }
        syncFlight()
    }

    /**
     * Vanilla's fluid push is the ONE outside hand that could touch this flight -- a shot skimming a wave
     * would pick up a flow nudge the client (which re-integrates the arc itself, see [tick]) never applies,
     * and the solver (which promises the arc is pure arithmetic) never planned for. Refused on all three
     * counts.
     */
    override fun isPushedByFluid(): Boolean = false

    /** (0.1.4) A crew shot's aim (AimMemory): reported once, as a hit or a miss, when the ball first strikes or is gone. */
    private var aimTag: AimMemory.Tag? = null
    private var aimReported = false

    private fun reportAim(hit: Boolean) {
        val tag = aimTag ?: return
        if (aimReported) return
        aimReported = true
        (level() as? ServerLevel)?.let { AimMemory.report(it, tag, hit) }
    }

    // A crew member or passenger of the ship it was laid on counts as a hit on her.
    private fun onTarget(who: Entity): Boolean {
        val tag = aimTag ?: return false
        val ships = (level() as? ServerLevel)?.shipObjectWorld?.loadedShips ?: return false
        return tag.vessel.any { id ->
            val hull = ships.getById(id) ?: return@any false
            (AutoGunnery.hullDistanceSq(hull, who.position()) ?: return@any false) <= ON_TARGET_SQ
        }
    }

    override fun remove(reason: Entity.RemovalReason) {
        if (!level().isClientSide) reportAim(false)
        super.remove(reason)
    }

    override fun tick() {
        super.tick()

        val from = position()
        val to = from.add(deltaMovement)

        // The client flies it too, rather than waiting to be told where it is.
        //
        // A thrown bottle cannot do this -- its path homes on ship transforms the client has no way to
        // reproduce -- so it interpolates between server updates instead. A cannonball is pure ballistics: the
        // client already has the launch velocity from the spawn packet and can integrate the identical
        // arithmetic. Interpolating instead cost three ticks of lag, which at 2.5 blocks a tick is seven
        // blocks behind; a shot at a nearby wall was over before the render caught up, which is exactly the
        // "visible at the muzzle then gone" it produced. Any drift is irrelevant because the server discards
        // the shot on impact and the client simply stops seeing it.
        if (level().isClientSide) {
            lastClientTick = level().gameTime
            setPos(to.x, to.y, to.z)
            deltaMovement = deltaMovement.scale(entityData.get(DRAG).toDouble())
                .subtract(0.0, entityData.get(GRAVITY).toDouble(), 0.0)
            smoke()
            return
        }

        if (age++ > flightCapTicks()) {
            expire()
            return
        }

        // The ender-pearl treatment: a shot that outruns the loaded area must keep flying, not hang
        // frozen at the simulation edge until somebody wanders close and the impact lands minutes late
        // (1.21.2+ pearls got exactly this from vanilla; 1.21.1 predates it, so the shot buys its own).
        // A short self-expiring ticket rides the shot chunk to chunk -- radius 3 keeps the next chunk
        // already simulating when a fast ball crosses -- and expiry IS the cleanup, so a shot that dies
        // anywhere, anyhow, leaks nothing. Rearmed on a timer too, for a slow lob hanging in one chunk.
        if (EurekaConfig.SERVER.cannonballChunkLoading) {
            val chunk = chunkPosition()
            val key = ChunkPos.asLong(chunk.x, chunk.z)
            if (key != lastTicketChunk || age % 40 == 0) {
                lastTicketChunk = key
                (level() as? ServerLevel)?.chunkSource?.addRegionTicket(CHUNK_TICKET, chunk, 3, chunk)
            }
        }

        // (0.1.5) An enchanted round has its own way there: it steers, it outruns the chunks, and it does not stop for
        // people. An unenchanted one, emerald or not, never enters this.
        if (!load.enchants.isEmpty) {
            flyEnchanted(level() as ServerLevel)
            return
        }

        // Entities first: a round that punches through a crew to hit the hull behind them is not a
        // cannonball, it is a rumour. Except an armor-piercing one, whose whole purchase is that it does not
        // stop -- flesh costs it a strike like a wall does, and the ball flies on to whatever stands behind.
        // Anyone aboard the firing vessel is spared, at any range: a depressed gun on a ranked broadside
        // sends its bore line straight through the seated gunners of the rank ahead. See [muzzle].
        val struck = level().getEntities(this, AABB(from, to).inflate(0.5)).firstOrNull {
            it.isPickable && it !== firedBy && it.id !in pierced &&
                armedAt(it.position()) && !aboardOwnVessel(it.position())
        }
        if (struck != null) {
            reportAim(onTarget(struck))
            struck.hurt(damageSources().explosion(this, firedBy), load.maxBlocks.toFloat())
            pierced.add(struck.id)
            strike(struck.position(), null)
            if (isRemoved) return
            // Spent a strike, kept flying: the rest of this tick's flight continues below, so a wall a
            // hand's breadth behind the target is still hit this tick rather than slipped past.
        }

        val hit = level().clip(
            ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this)
        )
        // The gun's own blocks are compared in the same space the hit reports -- shipyard for a hull, world
        // for the ground -- because CannonFire records them from the same block positions the clip walks.
        // A hit on the firing ship inside the arming distance is not a hit at all -- the ball flies on
        // through its own gunport sill exactly as it flies through its own barrel.
        if (hit.type != HitResult.Type.MISS && !gun.contains(hit.blockPos) && !friendlyBlockHit(hit)) {
            // location: world space, for the flash. blockPos: shipyard space, for the damage.
            strike(hit.location, hit.blockPos)
            if (!isRemoved) {
                // Punched through. Pick up a step past the point of impact and let the next tick carry on:
                // the blocks this strike took are already air -- punch is synchronous -- so the ball can
                // never collide with something its own previous impact should have removed. Whatever the
                // hole's edge left standing in the path is a legitimate next wall.
                val step = deltaMovement.normalize().scale(0.1)
                setPos(hit.location.x + step.x, hit.location.y + step.y, hit.location.z + step.z)
            }
            return
        }

        setPos(to.x, to.y, to.z)
        deltaMovement = deltaMovement.scale(entityData.get(DRAG).toDouble())
            .subtract(0.0, entityData.get(GRAVITY).toDouble(), 0.0)
        smoke()
    }

    /**
     * (0.1.5) One tick of an enchanted round's flight.
     *
     * Three things differ from the plain one. It steers first, if it homes. It goes THROUGH people, hurting each once: its
     * enchantments are for a hull, and a stack of sixteen is too dear to be spent on whoever stood at the rail. And its
     * step can be seventeen blocks long, so everything that was near enough at three has to be exact -- people are tested
     * against the line it flies rather than the box round it, its own ship's blocks do not hide an enemy further down the
     * same step ([firstHit]), and the ground ahead is asked for before it is flown over ([scoutAhead]).
     */
    private fun flyEnchanted(level: ServerLevel) {
        val velocity = load.enchants[RoundEnchant.VELOCITY]
        if (velocity > 0 && travelled > EurekaConfig.SERVER.cannonEnchantVelocityRange) {
            expire()
            return
        }
        val strength = EurekaConfig.SERVER.cannonEnchantHomingStrength.coerceIn(0, 100)
        // Clear of her own muzzle and rigging before it turns.
        guide?.takeIf { armedAt(position()) }?.let { deltaMovement = it.steer(level, position(), deltaMovement, strength) }

        val from = position()
        val to = from.add(deltaMovement)
        if (EurekaConfig.SERVER.cannonballChunkLoading) {
            if (velocity > 0) scoutAhead(level)
            // Hang a moment rather than make the server load the chunk on the spot, or fly into one that is in but not
            // running yet: nothing ticks there, so the round would stop in the air and never ask for another chunk. The
            // flight-time cap is what ends a wait for a chunk that never comes.
            if (!clearAhead(level, from, to)) return
        }

        val hit = firstHit(level, from, to)
        val end = hit?.location ?: to
        cutThrough(level, from, end)
        if (boarder != null) splash = Boarding.wake(level, from, end, splash)
        if (hit != null) {
            land(level, hit)
            return
        }

        setPos(to.x, to.y, to.z)
        travelled += from.distanceTo(to)
        // Steered, it holds its speed and its height by as much as it is steered: a magic bullet does neither.
        val free = if (guide?.locked == true) 1.0 - strength / 100.0 else 1.0
        val kept = 1.0 - (1.0 - entityData.get(DRAG).toDouble()) * free
        deltaMovement = deltaMovement.scale(kept).subtract(0.0, entityData.get(GRAVITY).toDouble() * free, 0.0)
        syncFlight()
    }

    /** (0.1.5) The first block between [from] and [to] the round may strike, looking past its own gun and vessel. */
    private fun firstHit(level: ServerLevel, from: Vec3, to: Vec3): BlockHitResult? {
        val gap = to.subtract(from)
        val length = gap.length()
        if (length < 1.0e-6) return null
        val ahead = gap.scale(1.0 / length)
        var start = from
        repeat(LOOKS_PAST) {
            val hit = level.clip(ClipContext(start, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
            if (hit.type == HitResult.Type.MISS) return null
            if (!gun.contains(hit.blockPos) && !friendlyBlockHit(hit)) return hit
            // Half a block on from where it met her own timber, and look again from there.
            start = hit.location.add(ahead.scale(0.5))
            if (start.distanceToSqr(from) >= length * length) return null
        }
        return null
    }

    /** (0.1.5) Hurt everyone on the line from [from] to [end], once each for the whole flight, and fly on. */
    private fun cutThrough(level: ServerLevel, from: Vec3, end: Vec3) {
        for (who in level.getEntities(this, AABB(from, end).inflate(0.5))) {
            if (!who.isPickable || who === firedBy || who.id in pierced || !armedAt(who.position()) ||
                aboardOwnVessel(who.position())
            ) continue
            val body = who.boundingBox.inflate(0.5)
            if (!body.contains(from) && body.clip(from, end).isEmpty) continue
            pierced.add(who.id)
            // Flying on, so only a hit is news yet: the hull behind them may still be struck.
            if (onTarget(who)) reportAim(true)
            who.hurt(damageSources().explosion(this, firedBy), load.maxBlocks.toFloat())
            val at = who.boundingBox.center
            level.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z, 12, 0.3, 0.3, 0.3, 0.3)
        }
    }

    /** (0.1.5) A round that ran out of flight. One already under water is a miss like any other, and brings its gunner. */
    private fun expire() {
        val at = splash
        val who = boarder
        if (at != null && who != null) Boarding.miss(level() as ServerLevel, who, boarderGun, at)
        discard()
    }

    /**
     * (0.1.5) The end of an enchanted round's flight, in the order the owner set (12-22), and anything added keeps to it:
     * the walls Breach takes it through, the explosion or the hole, its fires, ice and storm ([strike]), then Windburst,
     * after every block that is going to break has, and last of all whoever comes with it.
     */
    private fun land(level: ServerLevel, hit: BlockHitResult) {
        var where = hit.location
        var spot = hit.blockPos
        var bored = false
        val breach = load.enchants[RoundEnchant.BREACH]
        if (breach > 0) {
            val path = BreachBore.plan(level, spot, where, deltaMovement, breach)
            if (path.through.isNotEmpty()) {
                level.playSound(null, where.x, where.y, where.z, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 2.0f, 1.5f)
                level.sendParticles(ParticleTypes.EXPLOSION, where.x, where.y, where.z, 1, 0.0, 0.0, 0.0, 0.0)
                effectBudget -= CannonDamage.bore(level, path.through, minOf(EFFECTS_PER_IMPACT, effectBudget))
                spot = path.end
                bored = true
                val at = Vector3d(spot.x + 0.5, spot.y + 0.5, spot.z + 0.5)
                level.getLoadedShipManagingPos(spot)?.shipToWorld?.transformPosition(at)
                where = Vec3(at.x, at.y, at.z)
            }
        }
        val who = boarder
        if (who != null) {
            // Asked now, while what it struck still stands; they arrive a tick from now.
            val sea = splash
            if (sea != null && level.getShipManagingPos(spot) == null) Boarding.miss(level, who, boarderGun, sea)
            else Boarding.hit(level, who, boarderGun, spot, where, deltaMovement, bored)
        }
        strike(where, spot)
        val wind = load.enchants[RoundEnchant.WINDBURST]
        if (wind > 0) Windburst.burst(level, where, wind, who?.let { level.getEntity(it) })
        // An emerald round has one strike, so this is already so; a commanded enchantment on another kind ends here too.
        if (!isRemoved) discard()
    }

    /**
     * (0.1.5) Ask for the chunks a fast round will be in over the next [SCOUT_TICKS] ticks. The ticket every shot buys
     * reaches three chunks, which a Velocity V round crosses in as many ticks: not long enough for one to load behind the
     * scenes. This is what lets it go on being simulated out past everybody's simulation distance.
     *
     * Asked for again every second: a ticket lasts three, and a round held up by fresh terrain can need longer.
     */
    private fun scoutAhead(level: ServerLevel) {
        if (age % 20 == 0) scouted.clear()
        var at = position()
        var v = deltaMovement
        val drag = entityData.get(DRAG).toDouble()
        val fall = entityData.get(GRAVITY).toDouble()
        repeat(SCOUT_TICKS) {
            val next = at.add(v)
            // A chunk is as long as a step can be, so half way along is looked at too.
            for (point in arrayOf(at.add(next).scale(0.5), next)) {
                val chunk = ChunkPos(BlockPos.containing(point))
                if (scouted.add(chunk.toLong())) level.chunkSource.addRegionTicket(CHUNK_TICKET, chunk, 2, chunk)
            }
            at = next
            v = v.scale(drag).subtract(0.0, fall, 0.0)
        }
    }

    /** (0.1.5) Whether every chunk from [from] to [to] is in and the last one is running, without loading any. */
    private fun clearAhead(level: ServerLevel, from: Vec3, to: Vec3): Boolean {
        if (!level.isPositionEntityTicking(BlockPos.containing(to))) return false
        val steps = (from.distanceTo(to) / 8.0).toInt() + 1
        for (i in 0..steps) {
            val at = BlockPos.containing(from.lerp(to, i.toDouble() / steps))
            if (level.chunkSource.getChunkNow(at.x shr 4, at.z shr 4) == null) return false
        }
        return true
    }

    /** Whether the round has travelled far enough from the muzzle to strike things at [where]. */
    private fun armedAt(where: Vec3): Boolean {
        val from = muzzle ?: return true
        return from.distanceToSqr(where) >= ARMING_DISTANCE_SQ
    }

    /**
     * Whether [hit] is a block the round refuses on principle: its own vessel's hull at any range, or --
     * for a gun with no vessel at all -- the plain ground inside the arming distance, which is a shore
     * battery's emplacement. Ship identity, not proximity: an ENEMY hull two blocks from the muzzle is the
     * most deliberate shot in the game and must land.
     */
    private fun friendlyBlockHit(hit: BlockHitResult): Boolean {
        val hitShipId = level().getShipManagingPos(hit.blockPos)?.id
        if (hitShipId != null) return hitShipId in ownVessel
        return ownVessel.isEmpty() && !armedAt(hit.location)
    }

    /**
     * Whether whatever stands at [pos] is aboard the firing vessel: its world position, carried back into
     * each member ship's own space, lands inside that hull's box (with a block of margin for a crewman
     * leaning over a rail). This is what stops a ranked broadside raking its own forward gunners -- see
     * [muzzle] for the trace that found them dying four blocks downrange of the tier behind.
     */
    private fun aboardOwnVessel(pos: Vec3): Boolean {
        if (ownVessel.isEmpty()) return false
        val level = level() as? ServerLevel ?: return false
        val world = level.shipObjectWorld
        val local = org.joml.Vector3d()
        for (shipId in ownVessel) {
            val ship = world.loadedShips.getById(shipId) ?: continue
            val box = ship.shipAABB ?: continue
            ship.worldToShip.transformPosition(local.set(pos.x, pos.y, pos.z))
            if (local.x >= box.minX() - 1.0 && local.x <= box.maxX() + 1.0 &&
                local.y >= box.minY() - 1.0 && local.y <= box.maxY() + 1.0 &&
                local.z >= box.minZ() - 1.0 && local.z <= box.maxZ() + 1.0
            ) return true
        }
        return false
    }

    /** A thin powder trail, so a shot can be followed back to the gun that fired it. */
    private fun smoke() {
        if (tickCount % 2 != 0) return
        level().addParticle(ParticleTypes.SMOKE, x, y, z, 0.0, 0.0, 0.0)
    }

    /**
     * Land one strike: noise and flash in world space, blocks taken in shipyard space.
     *
     * Deliberately not a vanilla explosion. A real one would pick its own blocks by blast resistance and
     * ignore the damage ladder entirely, and it would light fires and hurt everything nearby -- a cannon is
     * meant to punch a hole where it was aimed, not to level the deck around it.
     *
     * Most rounds get exactly one of these and are spent by it. An armor-piercing round gets four: the
     * opening block strike rolls the metal's ladder and every later one takes its dwindling share of that
     * roll -- see [Load.followThrough] -- until the strikes run out and the ball is spent like any other.
     */
    private fun strike(where: Vec3, blockHit: BlockPos?) {
        val level = level() as ServerLevel

        level.playSound(null, where.x, where.y, where.z, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 3.0f, 0.9f)

        // Built out of several bursts rather than one, because a single EXPLOSION particle is a fixed size
        // and there is no scale on it. EXPLOSION_EMITTER is the big TNT-style bloom; the ring of plain
        // EXPLOSION puffs around it is what makes the whole thing read as wide. Heavier shot throws more of
        // them, so a netherite hit looks like the hole it is about to make.
        //
        // The full bloom belongs to the FIRST strike alone. It is the most expensive thing a round does --
        // EXPLOSION_EMITTER spawns a cluster client-side, and an armor-piercing ball was firing four of them
        // a tick or two apart -- and it is also the least true after the first: the shot has already spent
        // itself getting through the first wall, and the strikes behind it are a ball grinding on through a
        // hull, not four fresh detonations. So the follow-throughs keep the shape and lose the scale.
        val firstStrike = impactsLeft == load.impacts
        // A follow-through is a ball grinding on through a hull, not a fresh detonation: one puff and a
        // wisp of smoke marks where it passed, and the bloom stays the first strike's alone.
        val bursts = if (firstStrike) 2 + load.ball.ordinal else 1
        if (firstStrike) {
            level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, where.x, where.y, where.z, 1, 0.0, 0.0, 0.0, 0.0)
        }
        for (i in 0 until bursts) {
            level.sendParticles(
                ParticleTypes.EXPLOSION,
                where.x + (random.nextDouble() - 0.5) * BURST_SPREAD,
                where.y + (random.nextDouble() - 0.5) * BURST_SPREAD,
                where.z + (random.nextDouble() - 0.5) * BURST_SPREAD,
                1, 0.0, 0.0, 0.0, 0.0
            )
        }
        val smoke = if (firstStrike) 24 else 5
        level.sendParticles(ParticleTypes.LARGE_SMOKE, where.x, where.y, where.z, smoke, 1.0, 1.0, 1.0, 0.03)

        if (blockHit != null) {
            aimTag?.let { tag -> reportAim(level.getShipManagingPos(blockHit)?.id?.let { it in tag.vessel } == true) }
            val bite = if (load.detonates) {
                // (0.1.5) Breach and Bomb: an explosive round's roll, and more. Bomb's width goes in beside it below.
                load.rollBlast(level.random)
            } else if (blockImpacts == 0) {
                load.roll(level.random).also { baseRoll = it }
            } else {
                load.followThrough(baseRoll, blockImpacts)
            }
            blockImpacts++
            // Destruction first, then fire. The order is the rule: an incendiary round lights what is left
            // standing, so burning can never be an extra helping of damage. See CannonDamage.kindle.
            //
            // The hole is always the full size the round rolled; only how loudly it is made is rationed --
            // this impact may show a few break effects, and never more than the round has left. See
            // CannonDamage.punch and [effectBudget].
            //
            // A bursting charge spends that same roll on a radius instead of a block tally, so it craters
            // where it stopped rather than boring on through -- see [Load.bursts] and CannonDamage.burst.
            val allowed = minOf(EFFECTS_PER_IMPACT, effectBudget)
            effectBudget -= if (load.bursts) {
                CannonDamage.burst(level, blockHit, bite, allowed, load.blastExtraRadius)
            } else {
                CannonDamage.punch(level, blockHit, bite, allowed)
            }
            CannonDamage.kindle(level, blockHit, load.incendiaryBlocks)
            if (!load.enchants.isEmpty) callDown(level, blockHit)
        }

        impactsLeft--
        if (impactsLeft <= 0) discard()
    }

    /**
     * (0.1.5) What an enchanted round does to the whole ship it hit, once the hole is made and its fires are set.
     *
     * A ship's marine potions cancel it outright (owner, 12-22), and only the ball's own damage is left: Thawing cancels
     * Freeze ([ShipFreeze.freeze]), and Fire Resistance cancels Incendiary, its fires in [CannonDamage.kindle] and here the
     * time fire may spread on her, which would otherwise outlast a potion about to run out. Storm Caller's bolts still
     * fall and still hurt people; each lights nothing if she has Fire Resistance as it strikes.
     */
    private fun callDown(level: ServerLevel, struck: BlockPos) {
        val cfg = EurekaConfig.SERVER
        val fire = load.enchants[RoundEnchant.INCENDIARY]
        if (fire > 0 && !ShipMarine.fireProof(level, struck)) {
            level.getLoadedShipManagingPos(struck)?.let {
                ShipFireSpread.open(level, it, LevelSpec.at(cfg.cannonEnchantIncendiarySpreadSeconds, fire))
            }
        }
        val storm = load.enchants[RoundEnchant.STORM_CALLER]
        if (storm > 0) StormCaller.call(level, struck, LevelSpec.at(cfg.cannonEnchantStormStrikes, storm).toInt())
        if (load.enchants.has(RoundEnchant.FREEZE)) ShipFreeze.freeze(level, struck)
    }

    // "Charge" is the SHELL type (plain/explosive/incendiary) and predates this; the powder measure gets its
    // own key rather than overloading it.
    override fun readAdditionalSaveData(input: CompoundTag) {
        age = input.getIntOr("Age", 0)
        load = Load(
            Cannonball.entries.getOrNull(input.getIntOr("Ball", Cannonball.IRON.ordinal)) ?: Cannonball.IRON,
            CannonCharge.entries.getOrNull(input.getIntOr("Charge", 0)) ?: CannonCharge.PLAIN,
            RoundEnchants.parse(input.getStringOr("Enchants", ""))
        )
        travelled = input.getDoubleOr("Travelled", 0.0)
        entityData.set(POWDER, input.getIntOr("PowderCharge", PowderCharge.SINGLE.ordinal))
        // Not saved: a reloaded shot re-arms against the charge's CURRENT config numbers, matching how the
        // rest of this method re-reads the world it wakes into.
        val flight = RoundFlight.of(charge, load.enchants)
        entityData.set(GRAVITY, flight.gravity.toFloat())
        entityData.set(DRAG, flight.drag.toFloat())
        syncFlight()
        entityData.set(SHOWN, input.read("Shown", ItemStack.CODEC, registryAccess()).orElse(ItemStack.EMPTY))
        // After load, which sets what "all of them" means for this round.
        impactsLeft = input.getIntOr("ImpactsLeft", load.impacts)
        baseRoll = input.getIntOr("BaseRoll", 0)
        blockImpacts = input.getIntOr("BlockImpacts", 0)
        effectBudget = input.getIntOr("EffectBudget", EFFECT_BUDGET)
    }

    override fun addAdditionalSaveData(output: CompoundTag) {
        output.putInt("Age", age)
        output.putInt("Ball", load.ball.ordinal)
        output.putInt("Charge", load.charge.ordinal)
        if (load.enchants.signature.isNotEmpty()) output.putString("Enchants", load.enchants.signature)
        if (travelled > 0.0) output.putDouble("Travelled", travelled)
        output.putInt("PowderCharge", entityData.get(POWDER))
        output.putInt("ImpactsLeft", impactsLeft)
        output.putInt("BaseRoll", baseRoll)
        output.putInt("BlockImpacts", blockImpacts)
        output.putInt("EffectBudget", effectBudget)
        if (!item.isEmpty) output.store("Shown", ItemStack.CODEC, registryAccess(), item)
    }

    companion object {
        private val SHOWN: EntityDataAccessor<ItemStack> =
            SynchedEntityData.defineId(CannonShot::class.java, EntityDataSerializers.ITEM_STACK)

        /** The powder measure that threw this, as a [PowderCharge] ordinal. See [charge] for why it syncs. */
        private val POWDER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(CannonShot::class.java, EntityDataSerializers.INT)

        /**
         * The gravity and drag this shot flies under, in blocks/tick^2 and fraction-kept-per-tick, FROZEN at
         * launch. Synced as their own values rather than derived from [POWDER], because the config numbers
         * behind a powder charge can change mid-flight now (/armada cannons gravity ...) and can differ
         * between a guest client's local file and the server's -- either would bend the client's
         * self-integrated arc off the path the server actually flies.
         */
        private val GRAVITY: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(CannonShot::class.java, EntityDataSerializers.FLOAT)
        private val DRAG: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(CannonShot::class.java, EntityDataSerializers.FLOAT)

        /** (0.1.5) A Velocity or Homing round's velocity, whole; zero for every other. See [onSyncedDataUpdated]. */
        private val FLIGHT: EntityDataAccessor<Vector3f> =
            SynchedEntityData.defineId(CannonShot::class.java, EntityDataSerializers.VECTOR3)

        /** (0.1.5) How many ticks ahead [scoutAhead] looks. */
        private const val SCOUT_TICKS = 16

        /** (0.1.5) How many times one step looks on past the round's own ship: half a block each, longer than any step. */
        private const val LOOKS_PAST = 64

        // Speed, gravity and drag live on EurekaConfig.SERVER, cut three ways by powder charge, so an arc can
        // be dialled in against a real ship with a /reload rather than a rebuild. The lifetime cap used to be
        // a hard 200 ticks on the old "not worth exposing" reasoning -- reversed once /armada cannons could
        // retune gravity live: a slow low-gravity lob needs more sky than ten seconds, and stranded shots are
        // now the operator's own rope. CannonSolver clamps its sweep to min(200, this) so the AI never plans
        // past what a ball lives -- or burns a frame sweeping an hour-long arc.
        /** The flight-time cap in ticks, from config; floored at one tick. Shared with [CannonSolver]. */
        internal fun flightCapTicks(): Long =
            (EurekaConfig.SERVER.cannonShotMaxFlightSeconds * 20.0).toLong().coerceAtLeast(1L)

        /**
         * Keeps a flying shot's chunks loaded and simulating without a player nearby -- what 1.21.2+
         * gives ender pearls from vanilla, hand-rolled here because 1.21.1 predates it. Self-expiring
         * (60 ticks, re-bought in flight) rather than managed, so no cleanup path can be forgotten; not
         * persistent, so a saved world starts clean and the first server tick buys fresh tickets.
         */
        private val CHUNK_TICKET: TicketType<ChunkPos> =
            TicketType.create("vs_eureka:cannonball", Comparator.comparingLong(ChunkPos::toLong), 60)

        /** (0.1.5) Keep the chunks within [radius] of [chunk] in and running for three seconds, as a shot's own are. */
        internal fun keepLoaded(level: ServerLevel, chunk: ChunkPos, radius: Int) {
            level.chunkSource.addRegionTicket(CHUNK_TICKET, chunk, radius, chunk)
        }

        /** How far the extra explosion puffs scatter from the point of impact, in blocks. */
        private const val BURST_SPREAD = 2.0

        /**
         * How far from the muzzle a round arms, in blocks. Sized to the worst self-strike the elevation
         * range can produce: at fifteen degrees down the bore line reaches its own deck about two and a
         * half blocks out, and everything steeper strikes closer. See [muzzle].
         */
        private const val ARMING_DISTANCE = 3.0
        private const val ARMING_DISTANCE_SQ = ARMING_DISTANCE * ARMING_DISTANCE

        /**
         * Break effects one impact may show, and one whole round may show across all of its impacts.
         *
         * Four is enough to read as "that block just came apart" -- past it the puffs pile up inside a
         * single hole and add nothing but packets. Eight for the round means an armor-piercing ball's
         * last two impacts land silently -- by which point it is deep inside a hull, its holes behind
         * walls nobody is looking through. Was twelve; the trailing bursts still read as clutter.
         */
        private const val EFFECTS_PER_IMPACT = 4

        // (0.1.4) Within this of her hull (squared, blocks) someone struck counts as aboard the ship the shot was laid on.
        private const val ON_TARGET_SQ = 4.0
        private const val EFFECT_BUDGET = 8

        fun spawn(
            level: ServerLevel,
            from: Vec3,
            direction: Vec3,
            load: Load,
            shownAs: ItemStack,
            charge: PowderCharge,
            firedBy: Entity? = null,
            gun: Array<BlockPos> = emptyArray(),
            ownVessel: Set<Long> = emptySet(),
            speedOverride: Double? = null,
            aimTag: AimMemory.Tag? = null,
            /** (0.1.5) Whoever is at the gun: who a Boarding round brings along. */
            crew: Entity? = null
        ): CannonShot {
            val shot = CannonShot(EurekaEntities.CANNON_SHOT.get(), level)
            shot.aimTag = aimTag
            shot.firedBy = firedBy
            shot.gun = gun
            shot.muzzle = from
            shot.ownVessel = ownVessel
            if (crew != null && load.enchants.has(RoundEnchant.BOARDING)) {
                shot.boarder = crew.uuid
                if (crew !is Player) shot.boarderGun = gun.firstOrNull()
            }
            shot.launch(from, direction, load, shownAs, charge, speedOverride)
            level.addFreshEntity(shot)
            return shot
        }

        /** What a stack in the shot slot actually is, or null if it is not shot at all. */
        fun loadOf(stack: ItemStack): Load? {
            val round = stack.item as? CannonballItem ?: return null
            // (0.1.5) Read off the stack in the breech, so before the round is taken out of it.
            val enchants = RoundEnchants.of(stack)
            return if (enchants.signature.isEmpty()) round.load else Load(round.ball, round.charge, enchants)
        }
    }
}
