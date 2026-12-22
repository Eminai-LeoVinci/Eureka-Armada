package org.valkyrienskies.eureka.cannon

import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.item.RoundEnchants
import org.valkyrienskies.eureka.ship.EurekaShipControl
import kotlin.math.ceil

/**
 * Gun-laying without a hand on the breech: what a crew works out between a ship bearing up and the ball
 * leaving the muzzle.
 *
 * The ship aims (the helmsman's business, or the pursuit AI's), the solver computes ([CannonSolver]'s),
 * the gun fires ([CannonFire.fireAimed]'s). What lives HERE is the judgment in between -- which point of
 * the enemy this gun can actually reach, which powder measure to spend on it, and the scatter that keeps
 * a gun crew from boring one hole -- and it lives in ONE place because a pillager gunner and a villager
 * gunner do exactly the same arithmetic. `PirateGunnery` owns who the raiders shoot at; `FireAtWill` owns
 * who a captain's crew shoot at; both come here to work out how.
 *
 * ## Charges walked lightest-first
 * A close target is a one-powder shot and a distant one costs three -- the same economy a player runs at
 * the breech, because powder is finite on both sides of a fight. The walk tries each measure the gun's
 * own magazine can afford, solving under THAT measure's drag, gravity and speed ceiling, and the first
 * that reaches wins. A gun whose crew are under orders not to be touched ([only]) is solved on the
 * measure already in her, and refuses rather than being re-charged behind her captain's back.
 */
object AutoGunnery {

    /** One gun's answer: the arc, and the powder measure that flies it. */
    class Lay(val solution: CannonSolver.GunSolution, val charge: PowderCharge)

    /**
     * Where THIS gun lays against [target]: the piece of enemy hull its own bore can reach. Per gun, never
     * once per broadside.
     *
     * The first version of this aimed every gun at the enemy CAPTAIN, which is a fine idea until the enemy
     * is a hundred blocks long. A gun answers only within a few degrees of its bore ([CannonSolver]'s
     * bearing gate), so a captain walking from the stern to the bow swung the aim point through most of a
     * right angle and the whole broadside lost its bearing at once -- guns falling silent for no reason
     * visible from either deck, and speaking again when they walked back. Cannons shoot SHIPS; who is
     * standing where only decides WHICH ship.
     *
     * So each gun is asked the geometric question instead: of every point in the enemy's hull box, which
     * lies closest to my bore line? Answered in the TARGET's ship space, where its box is axis-aligned and
     * the closest point is a clamp -- alternating clamp-to-box and project-onto-bore, because each of
     * those answers depends on the other, which is the standard convex alternation and settles in two
     * passes at these scales. A bore that passes through the hull converges to a point inside it and the
     * ball strikes the near face on its way; a bore that misses converges on the nearest planking, and the
     * bearing gate is then free to decide that is no shot at all.
     */
    fun aimFor(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: LoadedServerShip,
        /** (0.1.4) The traverse to aim swung to; by default, as she is. */
        traverse: Int = gun.traverse,
        /** (0.1.4) Lay at the top of her keel instead of her deck (AimMemory). */
        low: Boolean = false
    ): Vec3? = aimDetail(level, gun, target, traverse, low)?.point

    /**
     * (0.1.4) A gun's aim on a ship: the [point] to lay on, whether her bore line [crosses] the hull's footprint at all
     * (only then can laying higher or lower turn a miss into a hit), and how far [offCentre] of her middle it runs, as a
     * share of her half-width across it (0 through her centre, 1 at an end or beside her).
     */
    class Aim(val point: Vec3, val crosses: Boolean, val offCentre: Double)

    /**
     * (0.1.4) [aimFor], worked out exactly in the TARGET's ship space, where her box is axis-aligned: the bore ray against
     * her footprint, a 2D slab test. Crossing it, the point is a block inside where the ray enters (half the chord on a
     * thin hull); missing it, the point of her footprint nearest the ray -- the nearest planking, as before. Height: her
     * deck, as the muzzle's height clamped into her box, or with [low] the top of her keel. The two-pass clamp-and-project
     * this replaces left a residual sideways error at an angle, enough to refuse a bore that ran straight into her side.
     */
    fun aimDetail(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: LoadedServerShip,
        traverse: Int = gun.traverse,
        low: Boolean = false
    ): Aim? {
        val bore = CannonSolver.boreOf(level, gun, traverse) ?: return null
        val box = target.shipAABB ?: return null

        val origin = Vector3d(bore.muzzle.x, bore.muzzle.y, bore.muzzle.z)
        target.worldToShip.transformPosition(origin)
        val line = Vector3d(bore.direction.x, 0.0, bore.direction.z)
        target.worldToShip.transformDirection(line)
        val flat = Math.sqrt(line.x * line.x + line.z * line.z)
        if (flat < 1.0e-6) return null
        val ux = line.x / flat
        val uz = line.z / flat
        // How far the bore line climbs in her ship space per block along her deck: 0 on an even keel, and on a heeled or
        // pitched hull what keeps the point at the muzzle's height in the world rather than in her tilted frame.
        val slope = line.y / flat

        val minX = box.minX().toDouble()
        val minY = box.minY().toDouble()
        val minZ = box.minZ().toDouble()
        val maxX = box.maxX() + 1.0
        val maxY = box.maxY() + 1.0
        val maxZ = box.maxZ() + 1.0

        // The ray o + u t, t >= 0, against [minX,maxX] x [minZ,maxZ].
        var enter = 0.0
        var exit = Double.MAX_VALUE
        var crosses = true
        fun slab(o: Double, u: Double, lo: Double, hi: Double) {
            if (Math.abs(u) < 1.0e-12) {
                if (o < lo || o > hi) crosses = false
                return
            }
            val t1 = (lo - o) / u
            val t2 = (hi - o) / u
            enter = maxOf(enter, minOf(t1, t2))
            exit = minOf(exit, maxOf(t1, t2))
        }
        slab(origin.x, ux, minX, maxX)
        slab(origin.z, uz, minZ, maxZ)
        if (enter > exit) crosses = false

        val px: Double
        val pz: Double
        val along: Double
        if (crosses) {
            // A block inside where the bore enters her -- and never nearer than point-blank range while it is still inside
            // her, so a hull lying alongside (or overhanging the guns with her yards) is still a shot.
            val t = maxOf(enter + minOf(AIM_INSET, (exit - enter) * 0.5), minOf(exit, POINT_BLANK))
            px = origin.x + ux * t
            pz = origin.z + uz * t
            along = t
        } else {
            // The nearest point of her footprint to the ray: at the ray's start, or level with one of her corners.
            var bestX = origin.x.coerceIn(minX, maxX)
            var bestZ = origin.z.coerceIn(minZ, maxZ)
            var bestD = (bestX - origin.x) * (bestX - origin.x) + (bestZ - origin.z) * (bestZ - origin.z)
            for (cx in doubleArrayOf(minX, maxX)) for (cz in doubleArrayOf(minZ, maxZ)) {
                val t = ((cx - origin.x) * ux + (cz - origin.z) * uz).coerceAtLeast(0.0)
                val rx = origin.x + ux * t
                val rz = origin.z + uz * t
                val nx = rx.coerceIn(minX, maxX)
                val nz = rz.coerceIn(minZ, maxZ)
                val d = (nx - rx) * (nx - rx) + (nz - rz) * (nz - rz)
                if (d < bestD) {
                    bestD = d
                    bestX = nx
                    bestZ = nz
                }
            }
            px = bestX
            pz = bestZ
            along = ((px - origin.x) * ux + (pz - origin.z) * uz).coerceAtLeast(0.0)
        }
        // (0.1.4) Laid low: the same spot along her side, at the top of her keel, where the hull-weighted damage makes a
        // hit count three times. The middle of the top keel layer, so a shot that clips the box face still meets keel.
        val py = if (low) keelTop(target, box.minY(), box.maxY()).coerceIn(minY + 0.5, maxY - 0.5)
        else (origin.y + slope * along).coerceIn(minY, maxY)

        // How far off her middle the bore runs, against her half-width across it.
        val cx = (minX + maxX) * 0.5
        val cz = (minZ + maxZ) * 0.5
        val offset = Math.abs((cx - origin.x) * uz - (cz - origin.z) * ux)
        val halfWidth = (Math.abs(uz) * (maxX - minX) + Math.abs(ux) * (maxZ - minZ)) * 0.5
        val offCentre = if (halfWidth <= 1.0e-6) 1.0 else (offset / halfWidth).coerceIn(0.0, 1.0)

        val point = Vector3d(px, py, pz)
        target.shipToWorld.transformPosition(point)
        return Aim(Vec3(point.x, point.y, point.z), crosses, offCentre)
    }

    /**
     * (0.1.4) The middle of [target]'s top keel layer, in her shipyard Y: her damage bands as she was built
     * (ShipIntegrity), else her box's bottom layer.
     */
    private fun keelTop(target: LoadedServerShip, boxMinY: Int, boxMaxY: Int): Double {
        val control = target.getAttachment(EurekaShipControl::class.java)
        val step = EurekaConfig.SERVER.damageKeelLayerStep.coerceAtLeast(1)
        if (control == null || control.damageBandHeight <= 0) {
            val height = boxMaxY - boxMinY + 1
            return boxMinY + ceil(height.toDouble() / step) - 0.5
        }
        val layers = ceil(control.damageBandHeight.toDouble() / step)
        return control.damageBandMinY + layers - 0.5
    }

    /**
     * Distance squared from [from] to the nearest point of [ship]'s hull -- the range a gunner would call
     * out, which is neither of the two this was first written as.
     *
     * Centre to centre came first, and had the guns declaring an enemy out of range whose rails were ten
     * blocks from their own. Centre to the PEOPLE aboard it came second, which fixed that and quietly
     * introduced the bug the aim point above describes: on a long ship the range then depended on where
     * the captain happened to be standing. The hull is the thing being shot at, so the hull is the thing
     * measured, by the same clamp into ship space [aimFor] lays by.
     */
    fun hullDistanceSq(ship: LoadedServerShip, from: Vec3): Double? {
        val box = ship.shipAABB ?: return null
        val local = Vector3d(from.x, from.y, from.z)
        ship.worldToShip.transformPosition(local)
        local.set(
            local.x.coerceIn(box.minX().toDouble(), box.maxX() + 1.0),
            local.y.coerceIn(box.minY().toDouble(), box.maxY() + 1.0),
            local.z.coerceIn(box.minZ().toDouble(), box.maxZ() + 1.0)
        )
        ship.shipToWorld.transformPosition(local)
        return local.distanceSquared(from.x, from.y, from.z)
    }

    /** The hull's live centre: shipyard box middle through the live transform, never the stored worldAABB. */
    fun shipCentre(ship: LoadedServerShip): Vec3? {
        val box = ship.shipAABB ?: return null
        val centre = Vector3d(
            (box.minX() + box.maxX() + 1) * 0.5,
            (box.minY() + box.maxY() + 1) * 0.5,
            (box.minZ() + box.maxZ() + 1) * 0.5
        )
        ship.shipToWorld.transformPosition(centre)
        return Vec3(centre.x, centre.y, centre.z)
    }

    /**
     * The best affordable arc from [gun] to [target], or null when no measure in her magazine carries that
     * far or the target is off the bore line. Cooldown is NOT checked -- readiness is the caller's rhythm;
     * this is pure "could she reach". [only] restricts the walk to one measure, for a gun whose settings
     * are under a lock.
     */
    fun lay(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: Vec3,
        bearingToleranceDegrees: Double,
        only: PowderCharge? = null,
        /** (0.1.4) The traverse to solve swung to; by default, as she is. */
        traverse: Int? = null
    ): Lay? {
        // (0.1.5) Solved for the round in her: a Velocity round flies on numbers of its own.
        val enchants = RoundEnchants.of(gun.shot)
        for (charge in (if (only != null) listOf(only) else PowderCharge.entries)) {
            if (gun.powderCount < charge.powder) continue
            val flight = RoundFlight.of(charge, enchants)
            val solution = CannonSolver.solveForGun(
                level, gun, target,
                drag = flight.drag,
                gravity = flight.gravity,
                maxSpeed = flight.speed,
                bearingToleranceDegrees = bearingToleranceDegrees,
                traverse = traverse
            ) ?: continue
            return Lay(solution, charge)
        }
        return null
    }

    /**
     * Solve and fire one gun at [target], jittered by [jitterBlocks]. Returns null on a shot away, or the
     * reason there wasn't one -- either the solver's silence ("cannot bear") or the gun's own refusal
     * (cooling, nothing in the breech).
     *
     * The breech's powder measure is WRITTEN with the chosen charge before firing, because everything
     * downstream -- powder cost, reload, and the drag/gravity pair synced to the client so it can fly the
     * same arc -- reads the measure off the breech. The AI setting the measure it solved with is the same
     * gesture as a player choosing it at the breech, just made per shot.
     */
    /** The refusal [fireAt] gives when no charge and elevation can put the ball on target from this gun. */
    const val CANNOT_BEAR = "cannot bear"

    fun fireAt(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: Vec3,
        jitterBlocks: Double,
        bearingToleranceDegrees: Double,
        consume: Boolean,
        only: PowderCharge? = null,
        /** Reload to hand the gun instead of its own, in ticks. The caller's fire-at-will rate, or null. */
        cooldownTicks: Long? = null
    ): Component? {
        if (CannonShot.loadOf(gun.shot) == null) {
            return Component.translatable("info.vs_eureka.cannon_no_shot")
        }
        val aimPoint = if (jitterBlocks > 0.0) jitter(level, target, jitterBlocks) else target
        val lay = lay(level, gun, aimPoint, bearingToleranceDegrees, only)
            ?: return Component.literal(CANNOT_BEAR)
        gun.powderCharge = lay.charge
        return CannonFire.fireAimed(
            level, gun.blockPos, lay.solution.pitchDegrees, lay.solution.speed, consume,
            cooldownTicks = cooldownTicks
        )
    }

    /**
     * (0.1.4) One gun's best lay on a ship: the traverse it swings to, the point it aims at, the arc, and whether her bore
     * crosses the hull at all (only those shots teach the crew where to aim -- AimMemory).
     */
    class Pick(val traverse: Int, val aim: Vec3, val lay: Lay, val crosses: Boolean)

    /**
     * (0.1.4) The best lay [gun] has on [target], trying each of her three traverses when [swing] is on (owner's request:
     * crews swing a gun left, ahead or right to whichever is likeliest to hit), else only as she is.
     *
     * Likeliest to hit is the one whose ball passes nearest the point it is laid on -- 0 where the bore line crosses her
     * hull -- then the one whose bore runs nearer her middle than an end, and between those near enough equal, the one
     * with no swing to make, then straight ahead, then the shorter flight: a gun already bearing stays put rather than
     * swinging every shot. [low] lays at her keel instead of her deck.
     */
    fun bestPick(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: LoadedServerShip,
        fallback: Vec3,
        bearingToleranceDegrees: Double,
        only: PowderCharge?,
        swing: Boolean,
        low: Boolean
    ): Pick? {
        val current = gun.traverse
        // Her crew's three places, whatever a player may have left her at (EurekaProperties.TRAVERSE_CREW).
        val crew = EurekaProperties.TRAVERSE_CREW
        val options = if (swing) listOf(-crew, EurekaProperties.TRAVERSE_CENTRE, crew) else listOf(current)
        var best: Pick? = null
        var bestScore = Double.MAX_VALUE
        for (traverse in options) {
            val detail = aimDetail(level, gun, target, traverse, low)
            val aim = detail?.point ?: fallback
            val lay = lay(level, gun, aim, bearingToleranceDegrees, only, traverse) ?: continue
            val score = lay.solution.lateralMiss +
                (detail?.offCentre ?: 1.0).let { it * it } * DEPTH_COST +
                (if (traverse != current) SWING_COST else 0.0) +
                (if (traverse != EurekaProperties.TRAVERSE_CENTRE) OFF_CENTRE_COST else 0.0) +
                lay.solution.flightTicks * FLIGHT_COST
            if (score < bestScore) {
                bestScore = score
                best = Pick(traverse, aim, lay, detail?.crosses == true)
            }
        }
        return best
    }

    /**
     * (0.1.4) Lay and fire [gun] on the ship [target] the way a crew does now: the best of her three traverses when
     * [swing] is on, at the deck or (by what [AimMemory] has learned of this enemy when [adaptive] is on) at the keel, then
     * the hand-tremble, and the shot tagged so it reports whether it struck. Null on a shot away, else the refusal, as
     * [fireAt]. [shooter] is the firing ship's id.
     */
    fun fireOn(
        level: ServerLevel,
        gun: CannonBlockEntity,
        target: LoadedServerShip,
        fallback: Vec3,
        shooter: Long,
        jitterBlocks: Double,
        bearingToleranceDegrees: Double,
        consume: Boolean,
        only: PowderCharge? = null,
        cooldownTicks: Long? = null,
        swing: Boolean = true,
        adaptive: Boolean = true
    ): Component? {
        if (CannonShot.loadOf(gun.shot) == null) {
            return Component.translatable("info.vs_eureka.cannon_no_shot")
        }
        val wantLow = adaptive && level.random.nextDouble() < AimMemory.lowChance(shooter, target.id, level.gameTime)
        var low = wantLow
        // Laid low and no arc reaches her keel (too close under the guns, say): at her deck instead.
        val pick = (if (wantLow) bestPick(level, gun, target, fallback, bearingToleranceDegrees, only, swing, true) else null)
            ?: bestPick(level, gun, target, fallback, bearingToleranceDegrees, only, swing, false).also { low = false }
            ?: return Component.literal(CANNOT_BEAR)
        // The tremble on the chosen point, solved on the chosen swing; a trembled point out of reach keeps the clean lay.
        val lay = if (jitterBlocks > 0.0) {
            lay(level, gun, jitter(level, pick.aim, jitterBlocks), bearingToleranceDegrees, only, pick.traverse) ?: pick.lay
        } else pick.lay
        gun.powderCharge = lay.charge
        return CannonFire.fireAimed(
            level, gun.blockPos, lay.solution.pitchDegrees, lay.solution.speed, consume,
            cooldownTicks = cooldownTicks, traverse = pick.traverse,
            // Only a shot whose bore crosses her teaches the crew anything about height; one passing beside her misses
            // whatever height it was laid at. A hit on any hull of her armada is a hit on her.
            aimTag = if (pick.crosses) AimMemory.Tag(shooter, target.id, low, ArmadaGroup.idsOf(level, target)) else null
        )
    }

    /**
     * The deliberate hand-tremble: a uniform scatter in a horizontal disc plus half a block of height,
     * applied to the AIM POINT before solving -- so the error flows through the whole arc the way a real
     * mislay would, rather than being pasted onto the muzzle direction afterwards.
     */
    private fun jitter(level: ServerLevel, target: Vec3, radius: Double): Vec3 {
        val random = level.random
        val angle = random.nextDouble() * 2.0 * Math.PI
        val reach = radius * Math.sqrt(random.nextDouble())
        return Vec3(
            target.x + Math.cos(angle) * reach,
            target.y + (random.nextDouble() - 0.5),
            target.z + Math.sin(angle) * reach
        )
    }

    /** Clamp-and-project passes in [aimFor]. Two settle this geometry; a third moves the point by microns. */
    private const val AIM_PASSES = 2

    // (0.1.4) How far inside her footprint a crossing bore is laid, in blocks along it (half her chord if she is thinner).
    private const val AIM_INSET = 1.0

    // (0.1.4) Just over CannonSolver's point-blank floor (2 blocks), the nearest a crossing bore is laid.
    private const val POINT_BLANK = 2.5

    // (0.1.4) How [bestPick] weighs its options, in blocks of miss: a swing costs a little, off centre a little more
    // (a swung gun is heavier to draw), and a tick of flight a hundredth of a block.
    private const val SWING_COST = 0.75
    // Squared off-centre share times this: a bore grazing her end (near 1) outweighs a full swing to one through her
    // middle, while two bores both well inside her (0.6 or less) still prefer no swing.
    private const val DEPTH_COST = 1.5
    private const val OFF_CENTRE_COST = 0.25
    private const val FLIGHT_COST = 0.01
}
