package org.valkyrienskies.eureka.ship

import kotlin.math.abs
import kotlin.math.ceil
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.block.state.BlockState
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaBindings
import org.valkyrienskies.eureka.armada.ArmadaShipControl
import org.valkyrienskies.eureka.armada.SubAir
import org.valkyrienskies.eureka.block.AnchorBlock
import org.valkyrienskies.eureka.block.BallastBlock
import org.valkyrienskies.eureka.block.BalloonBlock
import org.valkyrienskies.eureka.block.EngineBlock
import org.valkyrienskies.eureka.block.FloaterBlock
import org.valkyrienskies.eureka.crew.CrewMuster
import org.valkyrienskies.eureka.crew.CrewStations
import org.valkyrienskies.eureka.crew.GunnerMounts
import org.valkyrienskies.eureka.follow.ShipCrew
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.pirate.PirateShips
import org.valkyrienskies.eureka.pirate.PirateStore
import org.valkyrienskies.eureka.util.ShipAssembler
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.util.EntityShipCollisionUtils
import org.valkyrienskies.mod.util.logger

/**
 * A ship that has lost its last wheel is a dying ship -- every ship, the pirates' and the players' alike.
 *
 * The life it has left: ragdoll where it is (an airship falls out of the sky -- that part has always been
 * true). Touch water and the buoyancy drains to nothing over a configured window, floaters and balloons
 * and honest wood notwithstanding, and she goes down slow under fluid drag. Come to rest -- the seabed, a
 * hillside an airship dropped onto, wherever the world catches her -- and after a settle grace the hull is
 * taken apart where it lies, blocks left as salvage. At ANY point in this, a helm placed aboard (yes,
 * underwater, for whoever is crazy enough) puts the very next physics tick back in the main control body:
 * gyro back, ramp reset, a working ship again wherever she happens to be.
 *
 * This object owns the game-thread half: the water probes physTick cannot cheaply make (fed to the
 * attachment as [EurekaShipControl.founderInWater]), the settle watch, and the helm-less teardown. The
 * physics half -- the ramp, the neutralized buoyant factor, the sink force -- lives in the freefall branch
 * of [EurekaShipControl.physTick].
 *
 * (0.1.4, 12-16) How the dying ends now, for every vessel, players' and pirates' alike: a short hold
 * (helmlessGraceSeconds, 5 s) with a countdown above the hotbar of everyone near her, then she sinks or falls.
 * One that founders in the WATER is a wreck the moment the sea has drained her (rolled, half buried, shattered,
 * waterlogged where she lies). One that comes to rest on LAND is torn down upright in a crash: her bottom half
 * takes the wreck shatter in full, her top half a little of it. An airship that falls into the sea splashes
 * (her fall cut, her drain spent at once) and then sinks as any boat does. An uncategorized hull -- plain blocks,
 * no ship parts at all -- gets no countdown and is never taken apart on land, so a debug test hull stays a ship.
 *
 * Deliberately NOT watched: armada children (they never steer themselves; the parent's wheel is theirs)
 * and static hulls (an anchor holding a helm-less hull, a conquest freeze -- held is not dying).
 */
object ShipFoundering {

    private val logger by logger()

    // [stableTicks] is the plain settle watch's still time; a wreck's watch uses it to count still samples in a row.
    private class Watch(var lastY: Double, var stableTicks: Long)

    private val watches = HashMap<Long, Watch>()

    /** shipId -> when its helm-broken grace lapses. Runtime-only: a restart regenerates a full grace. */
    private val graces = HashMap<Long, Long>()

    /**
     * shipId -> when a WRECK that has touched down comes apart. Set once, on first contact, and never
     * reset: a hull balanced on a box a fraction of her own size is always creeping slightly, and a clock
     * that restarted every time she shifted would be a clock that never rang.
     */
    private val grounded = HashMap<Long, Long>()

    /**
     * (0.1.4) Calls of [tick] per level, keyed by dimension id. One shared counter bumped once per level per server tick
     * gave each level only the calls whose index happened to fall on a multiple of 20: with 2, 4, 5, 6 or 10 levels
     * loaded (any dimension mod) the overworld never got a pass at all, so nothing there ever foundered or broke up.
     */
    private val passCounters = HashMap<String, Long>()

    /**
     * (0.1.4) Founders past their hold and out of the water: probed EVERY tick while they drop, for the tick they meet
     * water (the 1 Hz probe below would find a hull falling at 40 m/s already deep). Filled by the 1 Hz pass. Ship ids,
     * across every level; each level probes only its own.
     */
    private val airborne = HashSet<Long>()

    /** Advance every dying ship in [level]. Called once per server world tick. */
    fun tick(level: ServerLevel) {
        val dimension = level.dimensionId
        // Every tick, ahead of the once-a-second pass: the splash cannot wait for it.
        if (airborne.isNotEmpty()) probeFalling(level, dimension)

        val tickCount = (passCounters[dimension] ?: 0L) + 1L
        passCounters[dimension] = tickCount
        if (tickCount % 20 != 0L) return

        for (ship in level.shipObjectWorld.loadedShips) {
            if (ship.chunkClaimDimension != dimension) continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue

            // A hull that has gone ungoverned has no further use for a wheel. Before the wreck latch,
            // because breaking her helms is what hands a pirate to it.
            strikeIfUngoverned(level, ship, control)
            // The strike can take her last wheel and, with it, a control nothing else holds (deleteIfEmpty).
            // Nothing below may flood or latch through a control the ship no longer carries.
            if (ship.getAttachment(EurekaShipControl::class.java) !== control) continue

            // Maintained before anything else looks at this hull, because it decides WHICH of the two
            // deaths she is dying -- and a ship shot down keeps her wheel, so the test below would
            // otherwise wave her straight past.
            val wrecked = updateWreck(level, ship, control)

            if (control.helms >= 1 && !wrecked) {
                // Her water flag is cleared by her own physics on its first healthy tick, which cannot race a hold
                // still running there (a raider below her line keeps her wheel for the second it takes to strike it).
                watches.remove(ship.id)
                graces.remove(ship.id)
                airborne.remove(ship.id)
                // (0.1.4) A wheel answers: the next loss is judged afresh, from what she carries then.
                if (control.founderJudged) {
                    control.founderJudged = false
                    control.founderBare = false
                    control.founderAirship = false
                }
                // (hull air) A wheel answers again: the sea is shut out of her dry air, where it was. Not while she
                // is still under her freefall line, though: with the wreck latch off her physics goes on sinking
                // her there, wheel or no wheel, and she is put right on the pass that finds her mended (an armada
                // child excepted: her lead carries her). A control that has not looked yet this session looks once
                // whatever its flag says, since one made anew knows nothing of a flood an older one let in.
                val child = ArmadaShipControl.get(ship)?.isChild == true
                val falling = ShipIntegrity.freefall(control)
                // A child under her line has no healthy tick to clear these, so one bound while she was going down
                // kept her drain and was pressed down under her lead, wheel aboard.
                if (child && falling) {
                    control.founderInWater = false
                    control.founderRamp = 0.0
                }
                if ((control.dryAirFlooded || !control.dryAirChecked) && (!falling || child)) {
                    SubAir.setFlooded(level, ship, false)
                    control.dryAirFlooded = false
                    control.dryAirChecked = true
                }
                continue
            }
            // Never probed, an armada child never carries the water flag: a saved one had her ramp drain her and
            // press her down for good (12-08 review). Nor the drain it left, which her physics never undoes once the
            // flag is down, so a child already pressed down stayed so; nor a hold, which cancelled her whole weight
            // under her lead's float for as long as she stayed bound. A prize's hold is the pirate manager's to drop;
            // her physics ignores it while she is bound, where it can tell (both 12-08 review).
            if (ArmadaShipControl.get(ship)?.isChild == true) {
                control.founderInWater = false
                control.founderRamp = 0.0
                if (!PirateStore.get(level).frozenShips.containsKey(ship.id)) control.founderHold = false
                // (hull air) Carried by her lead she is not going down: the sea is shut out of her dry air again.
                if (control.dryAirFlooded) {
                    SubAir.setFlooded(level, ship, false)
                    control.dryAirFlooded = false
                }
                continue
            }
            if (ship.isStatic) {
                watches.remove(ship.id)
                continue
            }

            // A conquest window is the pirate manager's clock, not ours: keep the probes flowing (the hold
            // needs them to choose float over hover) and stand aside.
            if (PirateStore.get(level).frozenShips.containsKey(ship.id)) {
                control.founderInWater = probeWater(level, ship)
                watches.remove(ship.id)
                // (hull air) A held prize is dry, whatever a pass before conquer() made of her.
                if (control.dryAirFlooded) {
                    SubAir.setFlooded(level, ship, false)
                    control.dryAirFlooded = false
                }
                continue
            }

            // (0.1.4) A crew-killed (white) pirate wheel has just gone, and the pirate manager opens her conquest window
            // within half a second of it: stand aside until it has, so she is not counted down as a helm-less ship for
            // the moment in between. Her physics holds her meanwhile (the pending window).
            if (PirateShips.awaitingConquest(ship.id)) {
                watches.remove(ship.id)
                continue
            }

            // (0.1.4) What she was as her last wheel went: an airship or not (the countdown's words), and whether she
            // is an uncategorized hull (no countdown, never torn down on land). Once, on the first pass that finds her
            // helm-less, which is within a second of the loss.
            if (!control.founderJudged) judgeHelmLoss(level, ship, control)

            // The helm-broken grace, the players' version of the conquest window: the ship rides on as she
            // was for the configured time before the dying starts. Zero means forever -- a hull that never
            // founders and never breaks up. Disabled means none: the instant ragdoll of old.
            // (0.1.4) It is every vessel's now, a pirate's whose wheel broke while her crew lived included (no conquest
            // window from a broken wheel), and five seconds by default, counted down above the hotbar of everyone aboard
            // or near her -- all but an uncategorized hull, which has no countdown.
            val cfg = EurekaConfig.SERVER
            // Not for a wreck. The grace answers a wheel being taken from a sound ship; a hull shot to
            // pieces has already had her window, and it was the whole fight that got her here.
            // Nor for a hull whose grace has run out: that is saved, so a restart cannot grant her a fresh one and
            // refloat her from wherever she had got to, the seabed included (N27 critic), nor hang her in the air
            // again. Not read off her ramp: a restart in the second before this pass first held her could start it.
            if (!wrecked && cfg.helmlessGraceEnabled && !control.graceSpent) {
                val now = level.gameTime
                val deadline = graces.getOrPut(ship.id) {
                    if (cfg.helmlessGraceSeconds <= 0.0) Long.MAX_VALUE
                    else now + (cfg.helmlessGraceSeconds * 20.0).toLong()
                }
                if (now < deadline) {
                    control.founderHold = true
                    control.founderInWater = probeWater(level, ship)
                    watches.remove(ship.id)
                    airborne.remove(ship.id)
                    // (hull air) Riding out her grace she is dry too: a wheel set and lost again between two passes
                    // starts a fresh grace on a hull the last one left flooded.
                    if (control.dryAirFlooded) {
                        SubAir.setFlooded(level, ship, false)
                        control.dryAirFlooded = false
                    }
                    // (0.1.4) The countdown, once a pass: 5, 4, 3, 2, 1. Not for a grace that never ends.
                    if (deadline != Long.MAX_VALUE && !control.founderBare) tellCountdown(level, ship, control, deadline - now)
                    continue
                }
                control.graceSpent = true
            }
            control.founderHold = false

            // (hull air) She is going down now, her grace run out or shot to a wreck: the sea is let into her dry
            // air, so the water takes hold of whoever is aboard and shows in her rooms. The blocks keep their
            // places for the wheel that might still save her.
            if (!control.dryAirFlooded) {
                SubAir.setFlooded(level, ship, true)
                control.dryAirFlooded = true
            }

            control.founderInWater = probeWater(level, ship)
            // (0.1.4) Out of the water, she joins the per-tick watch for the moment she falls into it (probeFalling).
            if (control.founderInWater) airborne.remove(ship.id) else airborne.add(ship.id)

            val y = ship.transform.positionInWorld.y()

            if (wrecked) {
                if (tickWreck(level, ship, control, y)) {
                    watches.remove(ship.id)
                    grounded.remove(ship.id)
                    airborne.remove(ship.id)
                    logger.debug("ship {} broke up where she lay", ship.id)
                }
                continue
            }

            val watch = watches.getOrPut(ship.id) { Watch(y, 0L) }
            if (abs(y - watch.lastY) > SETTLE_EPSILON) {
                watch.lastY = y
                watch.stableTicks = 0L
                continue
            }
            watch.stableTicks += 20L

            // A hull lying perfectly still at the SURFACE mid-ramp is about to move -- resting only counts
            // once the water has taken all the buoyancy it is owed.
            if (control.founderInWater && control.founderRamp < 1.0) continue
            if (watch.stableTicks < settleTicks()) continue
            // (0.1.4) An uncategorized hull resting on land is never taken apart: she stays a ship, plain physics and all,
            // until a player removes her or puts a wheel back. In the water she still goes down and breaks up.
            if (control.founderBare && !control.founderInWater) continue
            // Not out from under anyone -- a diver stripping the wreck, a captain fumbling for a helm.
            if (ShipCrew.aboard(level, ship).isNotEmpty()) continue

            // (0.1.4) On land the crash teardown (upright, her bottom half ground away, her top half a little); in the
            // water -- only with the wreck latch off, as a foundering in the water is a wreck otherwise -- the plain one,
            // waterlogged where she lies.
            val drowned = control.founderInWater
            if (scuttle(level, ship, drown = drowned, crash = !drowned)) {
                watches.remove(ship.id)
                airborne.remove(ship.id)
            }
        }

        // Ships deleted elsewhere (bottled, scuttled in another dimension) leave records behind; sweep.
        if (tickCount % 200 == 0L) {
            val world = level.shipObjectWorld
            watches.keys.removeAll { world.allShips.getById(it) == null }
            graces.keys.removeAll { world.allShips.getById(it) == null }
            grounded.keys.removeAll { world.allShips.getById(it) == null }
            airborne.removeAll { world.allShips.getById(it) == null }
        }
    }

    /**
     * (0.1.4) The per-tick half of the water probe, for founders dropping through the air ([airborne]): the tick one meets
     * water her flag goes up, and if she was really falling she splashes ([EurekaShipControl.founderSplash]). Only while
     * she drops faster than SPLASH_MIN_FALL: a hull at rest on land never meets water by falling, and one nudged off a
     * bank is found by the 1 Hz probe and drains in the ordinary way. Not physShip.liquidOverlap, which is measured
     * against the sea-level plane and so misses lakes and reads land below sea level as sea.
     */
    private fun probeFalling(level: ServerLevel, dimension: String) {
        val world = level.shipObjectWorld
        val iterator = airborne.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            val ship = world.loadedShips.getById(id)
            if (ship == null) {
                // Unloaded (or gone): the 1 Hz pass puts her back when she is loaded and still falling.
                iterator.remove()
                continue
            }
            if (ship.chunkClaimDimension != dimension) continue
            val control = ship.getAttachment(EurekaShipControl::class.java)
            if (control == null || (control.helms >= 1 && !control.wrecked) || control.founderHold || control.founderInWater ||
                ship.isStatic || ArmadaShipControl.get(ship)?.isChild == true
            ) {
                iterator.remove()
                continue
            }
            if (ship.velocity.y() >= -SPLASH_MIN_FALL) continue
            if (!probeWater(level, ship)) continue
            control.founderInWater = true
            control.founderSplash = true
            iterator.remove()
            logger.debug("ship {} hit the water falling at {} m/s", ship.id, (-ship.velocity.y()).toInt())
        }
    }

    /**
     * (0.1.4) Judge a hull as her last wheel goes ([EurekaShipControl.founderJudged]): whether she was an airship, and
     * whether she is UNCATEGORIZED -- no floaters, balloons, engines, anchors or ballast, nor any VS2 block, and not a
     * submarine ([EurekaShipControl.diveCapable]). The counts answer most hulls at once; only a hull they call bare is
     * searched, for the parts no count sees (ballast, a floater powered right down to nothing, a VS2 block).
     */
    private fun judgeHelmLoss(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl) {
        control.founderJudged = true
        // Frozen at her last healthy tick, which is what she was flying as when the wheel went.
        control.founderAirship = control.activeProfile == ControlProfile.AIRSHIP
        // A submarine (her helm's Submarine box, with sealed sub air: what puts the Submarine tab on her helm) is never
        // uncategorized, though neither makes a block: a minimal sub of planks and glass dives on those alone.
        control.founderBare = !control.diveCapable && control.floaters <= 0 && control.balloons <= 0 &&
            control.engines <= 0 && control.anchors <= 0 && !carriesShipPart(level, ship)
        logger.debug(
            "ship {} lost her last wheel: {}{}", ship.id,
            if (control.founderAirship) "airship" else "vessel", if (control.founderBare) ", uncategorized" else ""
        )
    }

    /** (0.1.4) Whether any block of [ship] is a ship part ([isShipPart]). Palette first, so a section without one costs nothing. */
    private fun carriesShipPart(level: ServerLevel, ship: LoadedServerShip): Boolean {
        var found = false
        ship.activeChunksSet.forEach { chunkX, chunkZ ->
            if (found) return@forEach
            val chunk = level.getChunk(chunkX, chunkZ)
            for (section in chunk.sections) {
                if (section == null || section.hasOnlyAir() || !section.maybeHas { isShipPart(it) }) continue
                // The palette can remember a block since removed, so it only says where to look.
                for (x in 0..15) for (y in 0..15) for (z in 0..15) {
                    if (isShipPart(section.getBlockState(x, y, z))) {
                        found = true
                        return@forEach
                    }
                }
            }
        }
        return found
    }

    /** (0.1.4) A block that gives a hull a category or a job: floater, balloon, engine, anchor, ballast, or anything of VS2's. */
    private fun isShipPart(state: BlockState): Boolean {
        val block = state.block
        return block is FloaterBlock || block is BalloonBlock || block is EngineBlock || block is AnchorBlock ||
            block is BallastBlock || BuiltInRegistries.BLOCK.getKey(block).namespace == VS2_NAMESPACE
    }

    /**
     * (0.1.4) The helm-lost countdown, to everyone aboard or near [ship]: the whole seconds left of her hold, in the small
     * line above the hotbar (PathHud's countdown slot; MESSAGES helmLost switches it). "Falling" for an airship still in
     * the air, "sinking" for everything else.
     */
    private fun tellCountdown(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl, ticksLeft: Long) {
        val seconds = ceil(ticksLeft / 20.0).toInt().coerceAtLeast(1)
        val key = if (control.founderAirship && !control.founderInWater) "hud.vs_eureka.helm_lost.falling"
        else "hud.vs_eureka.helm_lost.sinking"
        val line = PathMessages.countdown(key, seconds)
        for (player in playersNear(level, ship, COUNTDOWN_REACH)) {
            PathMessages.send(player, line, PathMessages.Kind.COUNTDOWN, PathMessages.Topic.HELM_LOST)
        }
    }

    /**
     * The helm-less teardown: the essential core of ShipHelmBlockEntity.disassemble with everything the
     * wheel owned stripped away -- no menus to close, no name to remember, no alignment dance (the unfill
     * plan snaps rotation regardless, and a hull that came to rest is as aligned as it will ever be). Crew
     * are stood down by the box sweep with no name to call them by; a pirate's crew are already dead.
     *
     * (0.1.4) [drown]: she lies in water, so every block of hers written where the world had water is waterlogged
     * (and campfires and candles put out) rather than left dry in an air pocket. Off for a teardown on land or on the
     * ground an airship fell onto. [crash]: the land-crash teardown -- upright and on the grid like the plain one, but
     * her bottom half takes the wreck shatter chances in full and her top half crashTopShatterScale of them.
     */
    fun scuttle(
        level: ServerLevel,
        ship: LoadedServerShip,
        wreck: Boolean = false,
        drown: Boolean = false,
        crash: Boolean = false
    ): Boolean {
        ArmadaBindings.releaseFromArmada(level, ship)
        val aabb = ship.shipAABB ?: return false
        val anchor = BlockPos(
            (aabb.minX() + aabb.maxX()) / 2,
            (aabb.minY() + aabb.maxY()) / 2,
            (aabb.minZ() + aabb.maxZ()) / 2
        )
        val inWorld = ship.shipToWorld.transformPosition(
            Vector3d(anchor.x + 0.5, anchor.y + 0.5, anchor.z + 0.5)
        )
        val shipId = ship.id
        val holdAABB = EntityShipCollisionUtils.worldAABBForShip(ship)

        // A wreck goes UNDER the ground she came to rest on, and onto her side. She fell on her own hull
        // like any other ship -- the physics engine will always rest her on it -- so the burial is done
        // here, in the one instant her blocks are being written anyway. Nothing is displaced twice and
        // nothing can go wrong in flight.
        var fraction = 0.0
        var maxSink = 0
        var roll = 0
        if (wreck) {
            fraction = EurekaConfig.SERVER.wreckBurialFraction
            // Snapped to a quarter turn. Anything else rotates her blocks off the world lattice, and two
            // shipyard blocks landing on one world block means one of them silently wins.
            roll = ((Math.round(EurekaConfig.SERVER.wreckRollDegrees / 90.0).toInt() % 4) + 4) % 4 * 90
            // Never under the floor of the world. unfillShip REFUSES a hull that would land outside the
            // build range rather than clamping it, so a wreck on bedrock that asked to sink would simply
            // lie there forever, retrying once a second.
            maxSink = (holdAABB.minY - (level.minBuildHeight + 1)).toInt().coerceAtLeast(0)
        }

        EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 40L) // ~2s in TICKS -- 1.21.1 markWorldFreeze is tick-based, not nanos
        // Her sub air is cleared by unfillShip itself, once it is certain to go ahead.
        if (!ShipAssembler.unfillShip(
                level, ship, anchor,
                BlockPos.containing(inWorld.x, inWorld.y, inWorld.z),
                wreck = wreck, burialFraction = fraction, maxSink = maxSink, rollDegrees = roll,
                drown = drown, crash = crash && !wreck
            )
        ) {
            return false
        }
        if (wreck) {
            logger.debug(
                "ship {} laid down: rolled {} degrees, buried {}% (cap {} blocks){}",
                shipId, roll, (fraction * 100).toInt(), maxSink, if (drown) ", waterlogged" else ""
            )
        } else if (crash) {
            logger.debug("ship {} crashed on land and was torn down", shipId)
        }
        EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 40L) // ~2s in TICKS -- 1.21.1 markWorldFreeze is tick-based, not nanos
        // No crew ids: a foundering has no wheel in hand and no captain behind it, so the hull sweep is the
        // only source -- which is exactly the case that sweep exists for.
        CrewMuster.standDownShip(level, shipId, holdAABB, crewIds = emptyList())
        return true
    }

    /**
     * A hull too far gone to answer her helm loses it, and her gunners come off their guns.
     *
     * A ship that cannot be steered has no use for a wheel, and a crew still sighting down a barrel while
     * the deck falls away underneath them reads as a bug rather than as bravery. For a PIRATE this is also
     * what hands her to the conquest machinery: the wheel vanishing is the same event a boarder breaking it
     * would have caused, so the grace, the claim window and the wreck latch all follow by themselves.
     * (0.1.4) A claim window only for a white wheel (her crew killed). Struck while her crew still lives, the wheel
     * is simply broken: she gets every vessel's five-second hold and countdown, then goes down as a wreck.
     *
     * ONCE per descent. Without the latch a helm placed on a still-falling hull would be smashed the moment
     * it went down -- and that helm is a boarder claiming a prize, which is the entire point of the window
     * the break itself opens.
     *
     * Note the ordering this creates for a raider: her freefall band (65 by default) is crossed BEFORE her
     * own wheel-break line (pirateHelmBreaksBelow, 60), so this fires first and pirateHelmBreaksBelow --
     * along with the crew gate on it -- no longer decides anything. Put damageFreefallBelow's pirate band
     * under 60 if her crew should go on protecting the wheel.
     */
    private fun strikeIfUngoverned(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl) {
        if (!EurekaConfig.SERVER.damageFreefallBreaksHelm) return
        if (ArmadaShipControl.get(ship)?.isChild == true) return

        if (!ShipIntegrity.freefall(control)) {
            // Mended back over the line: a later fall gets its own strike.
            if (control.freefallStruck) control.freefallStruck = false
            return
        }
        if (control.freefallStruck) return
        control.freefallStruck = true

        val gunners = GunnerMounts.releaseAll(level, ship, "her ship is going down")
        var wheels = 0
        for (wheel in CrewStations.helmsAboard(level, ship).orEmpty()) {
            // No drops. A wheel that went down with the ship is wreckage, not salvage -- the same reading
            // PirateShips.shootDownWheel already takes of one that gave out under fire.
            level.destroyBlock(wheel.blockPos, false)
            wheels++
        }
        if (wheels > 0 || gunners > 0) {
            logger.debug(
                "ship {} went ungoverned at {}%: {} wheel(s) broken, {} gunner(s) cut loose",
                ship.id, ShipIntegrity.integrityPercent(control), wheels, gunners
            )
        }
    }

    /**
     * The wreck latch, and the collider swap that follows from it.
     *
     * ## There are TWO ways to be shot down, and damage is only one of them
     * The obvious one is integrity past the freefall line. The other is losing the WHEEL to an enemy: a
     * pirate whose helm is destroyed and whom nobody claims is a wreck at any integrity at all -- she can
     * be at 95% and still be going down, because what killed her was the boarding, not the cannon. That
     * case is latched where it happens, in [org.valkyrienskies.eureka.pirate.PirateShips], and arrives
     * here already set.
     *
     * The first cut of this tested integrity alone, which meant a raider taken exactly as intended -- crew
     * killed, white wheel broken by hand -- founded the old way, on top of the seabed, because a sound hull
     * reads sound however she died.
     *
     * ## The one death that is NOT a wreck
     * A captain unmaking her OWN ship. Mine the wheel out of a hull you built and she comes apart the way
     * she always did: full collision, settles on the ground, blocks left where they land. That is a
     * disassembly with extra steps, not a sinking, and neither way in above can fire on it.
     *
     * (0.1.4, 12-16) Except in the water. A third way in: ANY helm-less hull that founders in water -- her hold
     * over, the sea has drained her (her ramp at 1) -- is a wreck from then on, a captain's own ship included, and
     * comes apart on the bed as one, shatter and all (the owner's choice: no exemption for your own). Her wheel lost
     * on land, she still ends in a teardown of her own, the land crash (scuttle's crash flag), never a wreck.
     *
     * ## And one way out, for both
     * A hull stops being a wreck when she stops DYING -- a wheel aboard, and sound enough to answer it.
     * One rule serves both entrances: a captain who mends a shot-down ship back over the line, and a
     * boarder who slaps a helm on a conquered prize, are the same recovery.
     *
     * A PIRATE still carrying her own wheel is exempt from the damage entrance. She goes ungoverned far
     * earlier than a player's ship on purpose -- she is a prize, meant to be shot until a boarding party
     * can reach her -- so taking her shape away mid-chase, or breaking her up around the boarders, would
     * bury the fight she exists for. Breaking that wheel is what hands her to the other entrance.
     */
    private fun updateWreck(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl): Boolean {
        val cfg = EurekaConfig.SERVER
        if (!cfg.wreckBurialEnabled || ArmadaShipControl.get(ship)?.isChild == true) {
            if (control.wrecked) {
                control.wrecked = false
                grounded.remove(ship.id)
            }
            return false
        }

        val shotDown = control.pirateHelms < 1 && ShipIntegrity.freefall(control)
        if (shotDown && !control.wrecked) {
            control.wrecked = true
            // (0.1.4) Her wreck watch starts from a fresh mark, not from a settle watch she was keeping until now.
            watches.remove(ship.id)
            logger.debug(
                "ship {} shot down at {}% integrity",
                ship.id, ShipIntegrity.integrityPercent(control)
            )
        }
        // (0.1.4) Sunk: no wheel, her hold over, in the water and drained to nothing. The ramp is reset by every hold and
        // every healthy tick, so this can only be a hull already going down, and a wheel placed still rescues her below.
        val sunk = control.helms < 1 && !ship.isStatic && control.founderInWater && control.founderRamp >= 1.0
        if (sunk && !control.wrecked) {
            control.wrecked = true
            watches.remove(ship.id)
            logger.debug("ship {} foundered; she goes down as a wreck", ship.id)
        }

        if (control.wrecked && control.helms >= 1 && !shotDown) {
            control.wrecked = false
            grounded.remove(ship.id)
            logger.debug("ship {} answers a wheel again; she is a ship, not a wreck", ship.id)
        }

        return control.wrecked
    }

    /**
     * A wreck's own settle watch. Returns true when she has come apart.
     *
     * Looser than the helm-less watch and on a CLOCK rather than a condition, because a wreck rests on a
     * box a fraction of her size and never truly stops moving. Once she has touched down the clock is set
     * and never reset: a hull still grinding her way downhill comes apart on schedule rather than sliding
     * out of the feature entirely.
     */
    private fun tickWreck(
        level: ServerLevel,
        ship: LoadedServerShip,
        control: EurekaShipControl,
        y: Double
    ): Boolean {
        val cfg = EurekaConfig.SERVER

        val deadline = grounded[ship.id]
        if (deadline == null) {
            // Still coming down. The first pass has nothing to measure against and only lays the mark.
            val watch = watches[ship.id]
            if (watch == null) {
                watches[ship.id] = Watch(y, 0L)
                return false
            }
            val moved = abs(y - watch.lastY)
            watch.lastY = y
            if (moved > cfg.wreckLandedEpsilon) {
                watch.stableTicks = 0L
                return false
            }
            // A hull lying still at the SURFACE mid-ramp has not landed; she is about to go under.
            if (control.founderInWater && control.founderRamp < 1.0) return false
            // (0.1.4) Nor one barely moving in open water -- an airship the splash has all but stopped, a hull hanging at
            // the top of her plunge for the sample that caught her: she must have the bed under her keel. Unless she has
            // been still for LANDED_FALLBACK_TICKS on end, which is a hull resting on something the keel probes miss
            // (another ship, the lip of a ledge).
            watch.stableTicks += 20L
            if (!restingOnSolid(level, ship) && watch.stableTicks < LANDED_FALLBACK_TICKS) return false

            grounded[ship.id] = level.gameTime + (cfg.wreckGroundTimerSeconds * 20.0).toLong()
            logger.debug(
                "ship {} touched down at y={}; she comes apart in {}s",
                ship.id, y.toInt(), cfg.wreckGroundTimerSeconds
            )
            return false
        }

        if (level.gameTime < deadline) return false
        // Not out from under anyone -- and [ShipCrew.aboard] is the wrong question for a wreck. It resolves
        // through lastShipStoodOn, which a SWIMMER never stamps, and a hull on the seabed is stripped by
        // swimming through her. For a ship lying underwater, being near her IS being aboard her.
        if (anyoneNear(level, ship, cfg.wreckPlayerInfluenceMargin)) return false

        // (0.1.4) Waterlogged where she lies in water; a wreck shot down onto dry land stays dry.
        return scuttle(level, ship, wreck = true, drown = control.founderInWater)
    }

    /** Whether any player is inside [ship]'s hull box, generously inflated. Spectators do not count. */
    private fun anyoneNear(level: ServerLevel, ship: LoadedServerShip, margin: Double): Boolean =
        playersNear(level, ship, margin).isNotEmpty()

    /** (0.1.4) Every player inside [ship]'s hull box inflated by [margin]. Spectators do not count. */
    private fun playersNear(level: ServerLevel, ship: LoadedServerShip, margin: Double): List<ServerPlayer> {
        val box = EntityShipCollisionUtils.worldAABBForShip(ship)
        val m = margin.coerceAtLeast(0.0)
        return level.players().filter { player ->
            !player.isSpectator &&
                player.x >= box.minX - m && player.x <= box.maxX + m &&
                player.y >= box.minY - m && player.y <= box.maxY + m &&
                player.z >= box.minZ - m && player.z <= box.maxZ + m
        }
    }

    /**
     * (0.1.4) Whether a solid block lies under her keel: a 3x3 spread across her footprint, half a block and a block and a
     * half below the bottom of her box. Solid means it has a collision shape, so water, seagrass and kelp do not count
     * and sand, stone or an old wreck's blocks do.
     */
    private fun restingOnSolid(level: ServerLevel, ship: LoadedServerShip): Boolean {
        val box = ship.worldAABB
        val cursor = BlockPos.MutableBlockPos()
        for (dy in doubleArrayOf(0.5, 1.5)) {
            val y = box.minY() - dy
            for (fx in FOOTPRINT_SPREAD) for (fz in FOOTPRINT_SPREAD) {
                cursor.set(
                    BlockPos.containing(box.minX() + (box.maxX() - box.minX()) * fx, y, box.minZ() + (box.maxZ() - box.minZ()) * fz)
                )
                if (!level.isLoaded(cursor)) continue
                val state = level.getBlockState(cursor)
                if (!state.isAir && !state.getCollisionShape(level, cursor).isEmpty) return true
            }
        }
        return false
    }

    /**
     * Whether the hull is touching water: three probes down its own vertical -- centre, half-keel, keel.
     * Coarse on purpose; this feeds a ramp measured in tens of seconds, not a collision test.
     */
    private fun probeWater(level: ServerLevel, ship: LoadedServerShip): Boolean {
        val pos = ship.transform.positionInWorld
        val aabb = ship.shipAABB
        val halfHeight = if (aabb != null) (aabb.maxY() + 1 - aabb.minY()) * 0.5 else 2.0
        for (dy in doubleArrayOf(0.0, -halfHeight * 0.5, -halfHeight + 0.5)) {
            val at = BlockPos.containing(pos.x(), pos.y() + dy, pos.z())
            if (!level.isLoaded(at)) continue
            if (level.getFluidState(at).`is`(FluidTags.WATER)) return true
        }
        // Her keel layer too, across her footprint (N27 critic): a buoyant hull draws about a block, so in shallow
        // water the centre-line probes above read air and seabed, and a held prize read as airborne -- she hovered
        // through her hold and never foundered after it.
        val box = ship.worldAABB
        val keelY = box.minY() + 0.2
        for ((fx, fz) in KEEL_PROBES) {
            val at = BlockPos.containing(
                box.minX() + (box.maxX() - box.minX()) * fx, keelY, box.minZ() + (box.maxZ() - box.minZ()) * fz
            )
            if (!level.isLoaded(at)) continue
            if (level.getFluidState(at).`is`(FluidTags.WATER)) return true
        }
        return false
    }

    /** Forget every runtime record. SERVER_STOPPED teardown. */
    fun reset() {
        watches.clear()
        graces.clear()
        grounded.clear()
        airborne.clear()
        ShipWreck.reset()
        passCounters.clear()
    }

    private fun settleTicks(): Long = (EurekaConfig.SERVER.helmlessSettleSeconds * 20.0).toLong()

    /** A hull moving less than this per second is resting on something. */
    private const val SETTLE_EPSILON = 0.15

    /** (0.1.4) How fast (m/s, downward) a founder must be dropping for the per-tick probe to watch her, and for her to splash. */
    private const val SPLASH_MIN_FALL = 2.0

    /** (0.1.4) How far beyond her hull box the helm-lost countdown reaches, in blocks: aboard her or a few blocks off. */
    private const val COUNTDOWN_REACH = 6.0

    /** (0.1.4) Still samples in a row (in ticks) after which a wreck counts as landed even with no solid block found under her. */
    private const val LANDED_FALLBACK_TICKS = 100L

    /** (0.1.4) Where [restingOnSolid] looks across her footprint, as fractions of it on each axis. */
    private val FOOTPRINT_SPREAD = doubleArrayOf(0.15, 0.5, 0.85)

    /** (0.1.4) The registry namespace of VS2's own blocks, every one of which is a ship part to [isShipPart]. */
    private const val VS2_NAMESPACE = "valkyrienskies"

    /** Where [probeWater] samples her keel layer: her footprint's middle and four points toward its corners. */
    private val KEEL_PROBES = listOf(0.5 to 0.5, 0.25 to 0.25, 0.75 to 0.25, 0.25 to 0.75, 0.75 to 0.75)
}
