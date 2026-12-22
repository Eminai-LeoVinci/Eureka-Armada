package org.valkyrienskies.eureka.crew

import net.minecraft.server.level.ServerLevel
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.cannon.CannonAim
import org.valkyrienskies.eureka.cannon.AutoGunnery
import org.valkyrienskies.eureka.cannon.GunLabels
import org.valkyrienskies.eureka.cannon.ShipGuns
import org.valkyrienskies.eureka.follow.ShipCrew
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.ship.ShipIntegrity
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld

/**
 * The standing order that lets a captain's gun crews do what the pillagers do: lay their own guns.
 *
 * `CrewDuties.broadside` is the captain's voice -- Shift+G, every manned gun speaks at whatever elevation
 * it is set to, and the aim is the captain's problem. This is the other half: switch it on from the
 * Operations tab and the same crew work their own solutions, gun by gun, for as long as there is a raider
 * within reach. Shift+G keeps working exactly as it did while the order stands, because the auto-lay
 * writes the gun's real elevation -- a hand-called volley fires the arc the crew have already dialled in.
 *
 * ## The same arithmetic the pirates use
 * Everything about HOW a gun is laid lives in [AutoGunnery] and is shared, deliberately: one aim point per
 * gun (the nearest planking to its own bore line, so a long enemy is engaged along her whole side rather
 * than at whoever is standing on her), one powder measure walked lightest-first, one hand's tremble of
 * scatter. A villager gun crew is not a worse gun crew than a pillager one; they simply work for someone.
 *
 * ## What ends it
 * Three things, and only three. The captain calls it off. The guns cannot find a shot -- which is not an
 * end at all, just silence, since the enemy passing astern for ten seconds is not a reason to make anybody
 * re-issue an order. Or the ship enters freefall, which IS an end: a hull shot below her line is not
 * commanding anything, and the order is struck so a later repair does not quietly reopen fire.
 *
 * ## Who is the enemy
 * Pirate hulls, and nothing else -- a hull is a raider exactly while a pirate-marked wheel stands aboard
 * it ([EurekaShipControl.pirateHelms]). Never another captain's ship, never an armada mate, and never a
 * raider already in freefall: she is beaten, she is a prize, and putting more iron into her only costs
 * powder and blocks the boarders would rather have standing.
 */
object FireAtWill {

    /** Server stopped: ship ids are dealt again in the next world. */
    fun reset() {
        said.clear()
    }

    // (0.1.4) The guns the crew swung under the order are saved on the ship (EurekaShipControl.fireAtWillSwung), so exactly
    // those swing back, after a relog too: never a locked berth's or a gun a captain swung by hand.
    // Only guns still swung the way the crew left them: one swung since by hand, or put back, is not theirs to undo.
    private fun standDown(level: ServerLevel, control: EurekaShipControl) {
        val list = control.fireAtWillSwung
        if (list.isEmpty()) return
        val rears = ArrayList<Long>()
        var i = 0
        while (i + 1 < list.size) {
            val rear = list[i]
            val swing = list[i + 1].toInt()
            if (CannonAim.traverseOf(level.getBlockState(net.minecraft.core.BlockPos.of(rear))) == swing) rears.add(rear)
            i += 2
        }
        control.fireAtWillSwung = ArrayList()
        CannonAim.centre(level, rears)
    }

    /** Per world tick: every ship under the order gets one look at the enemy. Self-silences to a flag check. */
    fun tick(level: ServerLevel) {
        val cfg = EurekaConfig.SERVER
        if (!cfg.fireAtWillEnabled) return
        val now = level.gameTime
        val stations = lazy { CrewLedger.get(level.server).stationedBerths().associateBy { it.station } }

        for (ship in level.shipObjectWorld.loadedShips) {
            if (ship.chunkClaimDimension != level.dimensionId) continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            if (!control.fireAtWill) {
                said.remove(ship.id)
                // (0.1.4) The order is over: guns the crew swung to bear swing back to straight ahead.
                standDown(level, control)
                continue
            }
            serve(level, ship, control, now, stations)
        }
    }

    /**
     * One ship's guns, one tick: hold the target, then walk the batteries until one of them speaks.
     *
     * The batteries are walked in LABEL order (L1 port bow to stern, then starboard, then the chasers) --
     * the same order a hand-called broadside rolls in, so an auto-firing ship sounds like a ship rather
     * than like a machine. Only one gun fires per stagger; each gun's own four-second reload is the real
     * ceiling, exactly as it is for a player.
     */
    private fun serve(
        level: ServerLevel,
        ship: LoadedServerShip,
        control: EurekaShipControl,
        now: Long,
        stations: Lazy<Map<Long?, CrewLedger.Berth>>
    ) {
        val cfg = EurekaConfig.SERVER

        // A ship below her freefall line is not commanding anything. Struck rather than merely silenced:
        // the captain who repairs her should have to say the word again.
        if (ShipIntegrity.freefall(control)) {
            control.fireAtWill = false
            control.fireAtWillTarget = 0L
            ShipCrew.tell(
                level, ship,
                "${ShipCrew.name(ship)} is going down -- the guns fall silent.",
                PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL
            )
            return
        }

        if (now >= control.fireAtWillNextScanAt) {
            control.fireAtWillNextScanAt = now + SCAN_INTERVAL
            val had = control.fireAtWillTarget
            control.fireAtWillTarget = pickTarget(level, ship)
            announceTarget(level, ship, control.fireAtWillTarget)
            // (0.1.4) Target lost: guns swung to bear swing back to straight ahead.
            if (had != 0L && control.fireAtWillTarget == 0L) standDown(level, control)
        }
        // The captain is holding G: keep the target, hold the shot.
        if (now < control.holdFireUntil) return
        if (control.fireAtWillTarget == 0L) return
        if (now < control.fireAtWillNextShotAt) return

        // (0.1.4) A target gone from the world is left for the next scan, which finds her lost and swings the guns back.
        val target = level.shipObjectWorld.loadedShips.getById(control.fireAtWillTarget) ?: return
        val fallback = AutoGunnery.shipCentre(target) ?: return

        // One crewman per cannon, the same rule the hand-called broadside is built on: a gun speaks only
        // while a stationed gunner holds it. Pick the crew off a deck and that deck goes quiet.
        val labeled = GunLabels.labeled(level, ship)
        val guns: List<CannonBlockEntity> =
            if (labeled.isEmpty()) ShipGuns.aboard(level, ship) else labeled.map { it.gun }

        var cannotBear = false
        for (gun in guns) {
            if (!gun.readyBy(now)) continue
            // (0.1.4) A gun a player is manning is theirs to fire, not the crew's.
            if (org.valkyrienskies.eureka.cannon.CannonMounts.isManned(level, gun.blockPos)) continue
            // (0.1.5) Nor is one whose gunner went over with his last ball.
            if (org.valkyrienskies.eureka.cannon.Boarding.gunLeft(gun.blockPos)) continue
            val berth = stations.value[gun.blockPos.asLong()] ?: continue
            val swungBefore = CannonAim.traverseOf(gun.blockState)
            // A LOCKED berth keeps its own settings, here as everywhere bulk: her crew solve on the
            // measure their captain left in the breech and refuse the shot rather than re-charging -- and (0.1.4) on
            // the swing she has, rather than swinging her. The rest take the best of her three swings, aimed where the
            // crew has learned it hits (AutoGunnery.fireOn).
            val refusal = AutoGunnery.fireOn(
                level, gun, target, fallback, ship.id, cfg.fireAtWillJitterBlocks,
                cfg.fireAtWillBearingToleranceDegrees, consume = true,
                only = if (berth.locked) gun.powderCharge else null,
                cooldownTicks = (cfg.cannonFireAtWillFireRateSeconds * 20.0).toLong(),
                swing = cfg.fireAtWillSwing && !berth.locked, adaptive = cfg.fireAtWillAdaptiveAim
            )
            if (refusal == null) {
                val swungAfter = CannonAim.traverseOf(level.getBlockState(gun.blockPos))
                if (swungAfter != swungBefore) {
                    val rear = gun.blockPos.asLong()
                    val list = ArrayList(control.fireAtWillSwung)
                    var j = 0
                    while (j + 1 < list.size) {
                        if (list[j] == rear) {
                            list.removeAt(j + 1)
                            list.removeAt(j)
                            break
                        }
                        j += 2
                    }
                    if (swungAfter != org.valkyrienskies.eureka.EurekaProperties.TRAVERSE_CENTRE) {
                        list.add(rear)
                        list.add(swungAfter.toLong())
                    }
                    control.fireAtWillSwung = list
                }
                control.fireAtWillNextShotAt = now + cfg.fireAtWillStaggerTicks.toLong().coerceAtLeast(1L)
                return
            }
            if (refusal.string == AutoGunnery.CANNOT_BEAR) cannotBear = true
        }
        // A manned, loaded gun was ready and none could lay on her: the hull is pointing the wrong way. Said now
        // and then, not every retry, so the captain hears it while they are still turning.
        if (cannotBear) {
            val note = said.getOrPut(ship.id) { Said() }
            if (now - note.cannotBearAt >= CANNOT_BEAR_REPEAT_TICKS) {
                note.cannotBearAt = now
                ShipCrew.tell(
                    level, ship, "No gun bears on '${ShipCrew.name(target)}' -- bring her broadside round.",
                    PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL
                )
            }
        }
        // Nothing could bear this tick. The hull is still turning, or the guns are dry -- either way the
        // answer changes at ship speed, not at tick speed, so sit out a moment rather than walking every
        // breech again next tick.
        control.fireAtWillNextShotAt = now + IDLE_RETRY_TICKS
    }

    /**
     * The nearest raider worth shooting: a loaded pirate hull in this dimension, not already beaten, whose
     * nearest planking is inside engage range.
     *
     * Range is measured hull to hull ([AutoGunnery.hullDistanceSq]) rather than between centres, for the
     * reason the pirates' own gate learned it: two big ships fighting alongside can have sixty blocks
     * between their middles while their rails are ten apart.
     */
    private fun pickTarget(level: ServerLevel, ship: LoadedServerShip): Long {
        val range = EurekaConfig.SERVER.fireAtWillEngageRange
        val rangeSq = range * range
        val centre = AutoGunnery.shipCentre(ship) ?: return 0L

        var best = 0L
        var bestSq = Double.MAX_VALUE
        for (candidate in level.shipObjectWorld.loadedShips) {
            if (candidate.id == ship.id) continue
            if (candidate.chunkClaimDimension != level.dimensionId) continue
            val theirs = candidate.getAttachment(EurekaShipControl::class.java) ?: continue
            if (theirs.pirateHelms <= 0) continue
            // Already beaten. She is a prize now; more iron only costs powder and breaks what the
            // boarding party would rather find standing.
            if (ShipIntegrity.freefall(theirs)) continue
            val distSq = AutoGunnery.hullDistanceSq(candidate, centre) ?: continue
            if (distSq > rangeSq || distSq >= bestSq) continue
            bestSq = distSq
            best = candidate.id
        }
        return best
    }

    /**
     * Tell everyone aboard when the target changes (D19): a raider taken under fire, or none left in range. Said on
     * a change only, so the twice-a-second scan doesn't repeat it, and once at the order's first scan, which is
     * the line a captain needs when nothing is in range and the guns otherwise sit there saying nothing.
     */
    private fun announceTarget(level: ServerLevel, ship: LoadedServerShip, target: Long) {
        val note = said.getOrPut(ship.id) { Said() }
        if (note.target == target) return
        note.target = target
        val raider = if (target == 0L) null else level.shipObjectWorld.loadedShips.getById(target)
        if (raider == null) {
            val range = EurekaConfig.SERVER.fireAtWillEngageRange.toInt()
            ShipCrew.tell(
                level, ship, "No raider within $range blocks -- the guns wait.",
                PathMessages.Kind.GOOD, PathMessages.Topic.GUNNERY_FIRE_AT_WILL
            )
        } else {
            ShipCrew.tell(
                level, ship, "Engaging '${ShipCrew.name(raider)}'.",
                PathMessages.Kind.WARN, PathMessages.Topic.GUNNERY_FIRE_AT_WILL
            )
        }
    }

    /** What everyone aboard was last told about one ship's Fire at Will. Dropped when the order lapses. */
    private class Said(var target: Long = -1L, var cannotBearAt: Long = Long.MIN_VALUE / 2)

    private val said = HashMap<Long, Said>()

    /** "No gun bears" at most this often per ship: every five seconds while the hull is still coming round. */
    private const val CANNOT_BEAR_REPEAT_TICKS = 100L

    /** Twice a second, like the pirates' own scan: targets change at ship speed, not tick speed. */
    private const val SCAN_INTERVAL = 10L

    /** How long to sit out after a walk of the batteries found nobody able to bear. */
    private const val IDLE_RETRY_TICKS = 10L
}
