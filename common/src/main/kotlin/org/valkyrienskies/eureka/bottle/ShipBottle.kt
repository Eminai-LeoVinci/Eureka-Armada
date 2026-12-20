package org.valkyrienskies.eureka.bottle

import org.valkyrienskies.eureka.util.nbt.*

import java.util.UUID
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.FluidTags
import net.minecraft.world.Clearable
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaItems
import org.valkyrienskies.eureka.armada.ArmadaBindings
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.armada.SubAir
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewMuster
import org.valkyrienskies.eureka.crew.CrewStations
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.template.PlacementCheck
import org.valkyrienskies.eureka.template.ShipTemplate
import org.valkyrienskies.mod.common.assembly.ShipAssembler as VSShipAssembler
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider

/**
 * A whole ship, carried in one hand.
 *
 * ## Why the bottle holds a name, not a ship
 * The hull lives where every other captured ship lives -- a `.nbt` under `<world>/generated`, written by
 * [ShipTemplate]. The item carries only the template's name and the ship's, because an item component is
 * synced to every client that can see the stack and a real ship is megabytes. A bottle in a chest in a loaded
 * chunk would otherwise be a permanent broadcast.
 *
 * The consequence worth knowing: a bottled ship is meaningful only in the world it was made in. That is the
 * right trade for a survival item, and it is the same trade blueprints make.
 *
 * ## Why the name comes with it, unlike a blueprint
 * Capture runs with `keepShipName = true`. A blueprint is a design and deliberately forgets which ship it was
 * taken from -- five hulls from one page must not share a name. A bottle is not a copy: the original ship
 * stops existing the moment it goes in, so there is exactly one vessel at any time and it should come back
 * under the name its captain gave it.
 */
object ShipBottle {

    private const val TEMPLATE_KEY = "vs_eureka:bottle_template"
    private const val SHIP_NAME_KEY = "vs_eureka:bottle_ship"
    private const val MARKED_HELM_KEY = "vs_eureka:marked_helm"

    // Mirrors the key ShipHelmBlockEntity.saveAdditional writes for its crew-station flag; read here off the
    // template's block NBT so the release can tell which of several wheels holds the articles.
    private const val CREW_STATION_KEY = "vs_eureka:crew_station"

    // The wheel's durable identity (ShipHelmBlockEntity.bottleBinding), written alongside the position.
    // The position alone was the whole bug: capture deletes the ship and release builds a new one on a new
    // chunk claim, so every OTHER bottle marked on the same wheel was left holding a shipyard address into
    // dead space -- "not loaded anywhere nearby" at best, some other ship's recycled chunk at worst.
    private const val BINDING_KEY = "vs_eureka:bottle_binding"

    // How far into the sea a keel let out on water sits, in blocks. See releaseOnWater.
    private const val KEEL_DEPTH = 0.5

    // (0.1.4) Her marine effects, kept through the bottle (owner, 12-18): each effect's REMAINING ticks at the capture
    // and whether its cloud rode her. The clock stops while she is bottled; release starts it again from now.
    private const val MARINE_THAW_KEY = "vs_eureka:marine_thaw_left"
    private const val MARINE_FIRE_KEY = "vs_eureka:marine_fire_left"
    private const val MARINE_THAW_CLOUD_KEY = "vs_eureka:marine_thaw_cloud"
    private const val MARINE_FIRE_CLOUD_KEY = "vs_eureka:marine_fire_cloud"
    private const val MARINE_DEFENSE_KEY = "vs_eureka:marine_defense_left"
    private const val MARINE_DEFENSE_LEVEL_KEY = "vs_eureka:marine_defense_level"
    private const val MARINE_DEFENSE_CLOUD_KEY = "vs_eureka:marine_defense_cloud"

    /**
     * (0.1.4) Owner, 12-18: "it should capture any ship that is the player's. Ships owned by other players can't be
     * captured and will reject." True, after telling [player] whose she is, when [ship] has an owner on record and it is
     * someone else. A ship with none (saved before owners, or a pirate's) is anyone's. No exception for operators, the
     * single-player world or a LAN host: they are players like any other here.
     */
    fun notHers(level: ServerLevel, player: ServerPlayer, ship: LoadedServerShip): Boolean {
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return false
        val owner = control.ownerOrNull() ?: return false
        if (owner == player.uuid) return false
        val whose = level.server.playerList.getPlayer(owner)?.gameProfile?.name ?: control.ownerName ?: owner.toString()
        val name = CrewStations.stationOf(level, ship)?.helmName?.string ?: ship.slug?.replace('-', ' ') ?: "unnamed ship"
        player.displayClientMessage(
            Component.translatable("info.vs_eureka.bottle.not_yours", name, whose).withStyle(ChatFormatting.YELLOW), true
        )
        return true
    }

    /** Templates written by a bottle are named for nothing else, so a player cannot collide with one by hand. */
    private fun templateNameFor(id: UUID) = "bottled/${id.toString().replace("-", "")}"

    /**
     * Mark [stack] for the ship this wheel steers, without taking it yet.
     *
     * Marking and taking are two acts on purpose. A bottle that swallowed a ship the instant you touched its
     * wheel would give the player nothing to watch and no moment to change their mind; marked, it becomes a
     * thing you then *throw*, and the throw is where the ship goes.
     */
    fun mark(level: ServerLevel, player: ServerPlayer, helm: BlockPos, stack: ItemStack): Boolean {
        // Pirate gate, door 5 of 14: without this, a Ship Bottle is a free ship -- walk up, click, throw.
        if (PirateHelm.gated(level.getBlockState(helm))) {
            PirateHelm.deny(player)
            return false
        }
        val ship = level.getLoadedShipManagingPos(helm) as? LoadedServerShip ?: run {
            PathMessages.send(player, "That wheel is not part of an assembled ship.", PathMessages.Kind.WARN)
            return false
        }
        // (0.1.4) Only her owner marks her.
        if (notHers(level, player, ship)) return false
        val helmEntity = level.getBlockEntity(helm) as? ShipHelmBlockEntity ?: run {
            PathMessages.send(player, "That wheel is broken -- it has no workings.", PathMessages.Kind.WARN)
            return false
        }
        // The DISPLAY name, spaces and all: the station wheel is the master and its name IS the ship's,
        // with the un-dashed slug standing in for a hull still sailing under a generated name. What is
        // written here is what the tooltip prints and what release stamps back -- storing the raw slug was
        // why an old bottle read `black-pearl`, and why an apostrophe never came home.
        val shipName = CrewStations.stationOf(level, ship)?.helmName?.string
            ?: ship.slug?.replace('-', ' ')
            ?: "unnamed ship"

        val tag = CompoundTag()
        tag.putString(SHIP_NAME_KEY, shipName)
        tag.putLong(MARKED_HELM_KEY, helm.asLong())
        // The identity that outlives the address. Every bottle ever marked on this wheel carries the same
        // binding, which is what lets a whole stack stay valid across any number of capture/release cycles.
        tag.putString(BINDING_KEY, helmEntity.mintBottleBinding().toString())

        // Mark ONE bottle, not the stack. Components belong to the stack, so writing the mark in place brands
        // every bottle the player is holding -- and throwing spends only one, leaving the rest apparently
        // marked for a ship that is about to stop existing. They read as duplicates of the bottle that was
        // just used, and their mark is a helm position that no longer resolves, so they cannot even be thrown.
        if (stack.count > 1) {
            val marked = stack.copyWithCount(1)
            marked.set(DataComponents.CUSTOM_DATA, CustomData.of(tag))
            stack.shrink(1)
            if (!player.inventory.add(marked)) player.drop(marked, false)
        } else {
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag))
        }

        // GOOD, not PROMPT: the prompt channel is a single slot meant to be re-sent every tick while a key is
        // held, and it expires a quarter second after its last refresh. This is said once and needs to survive
        // long enough to walk away on.
        PathMessages.send(player, "Marked '$shipName' -- throw the bottle to take it.", PathMessages.Kind.GOOD, PathMessages.Topic.BOTTLE_MARKING)
        return true
    }

    /**
     * Mark [stack] for the ship [pos] is part of, from any block aboard: planking, a balloon, a door, a fence.
     * False when [pos] is on no assembled ship at all, so the click can carry on as it would have; true when
     * the click was about a ship, whether it marked her or refused with a message.
     *
     * The mark itself is still a WHEEL's -- the wheel's binding is the identity that survives a capture and
     * release (see [resolveMarkedHelm]) -- so it goes on the ship's crew station, the one wheel every bottle
     * marked this way shares, or on any wheel aboard a hull with no station. A welded hull with no wheel of its
     * own (a balloon or a tender bonded to her) marks the vessel it belongs to.
     */
    fun markShip(level: ServerLevel, player: ServerPlayer, pos: BlockPos, stack: ItemStack): Boolean {
        if (level.getLoadedShipManagingPos(pos) !is LoadedServerShip) return false
        val wheel = captureWheel(level, player, pos, "mark") ?: return true
        mark(level, player, wheel, stack)
        return true
    }

    /**
     * (0.1.4) The wheel a bottle goes through to take the ship [pos] is part of -- her crew station, any wheel aboard a
     * hull without one, or the vessel's wheel for a wheel-less hull welded to her -- or null after telling [player] why
     * not. Null without a word when [pos] is on no assembled ship at all.
     *
     * Marking ([markShip]) and a Splash Ship Bottle's hit both come through here, so the two can never disagree about
     * which ship a block belongs to, or which ships a bottle may not have. [doing] is the verb the refusal uses.
     */
    fun captureWheel(level: ServerLevel, player: ServerPlayer, pos: BlockPos, doing: String): BlockPos? {
        val clicked = level.getLoadedShipManagingPos(pos) as? LoadedServerShip ?: return null
        val wheel = wheelOf(level, clicked)
            ?: ArmadaGroup.rootOf(level, clicked).takeIf { it.id != clicked.id }?.let { wheelOf(level, it) }
        if (wheel == null) {
            PathMessages.send(player, "That ship has no wheel -- a bottle needs one to $doing her.", PathMessages.Kind.WARN)
            return null
        }
        // mark() and take() gate the wheel; this gates the whole ship. A raider is pirate everywhere, and her
        // planking must not be the way round the door on her wheel.
        val ship = CrewStations.shipOf(level, wheel)
        if (ship != null && PirateHelm.shipHasPirateWheel(level, ship)) {
            PirateHelm.deny(player)
            return null
        }
        // (0.1.4) And only her owner's bottle: the ship whose wheel it is, a welded hull's vessel for a wheel-less one.
        if (ship != null && notHers(level, player, ship)) return null
        return wheel.blockPos
    }

    /** The wheel a bottle marked anywhere on [ship] is bound to: her crew station, or else any wheel aboard. */
    private fun wheelOf(level: ServerLevel, ship: LoadedServerShip): ShipHelmBlockEntity? =
        CrewStations.stationOf(level, ship) ?: CrewStations.helmsAboard(level, ship)?.firstOrNull()

    /**
     * Where a marked wheel is right now, in world space, or null if its ship is not loaded.
     *
     * Everything else here works in the wheel's own coordinates, because that is what a click on a ship block
     * arrives as and what every ship lookup wants. A thrown bottle is the one thing that needs the other space:
     * the wheel of an assembled ship sits in the shipyard, millions of blocks from where the hull is drawn, and
     * a bottle aimed at the raw position would set off across the world and never arrive.
     *
     * Resolved fresh on every tick of the flight rather than once at the throw, which is also what lets the
     * bottle run down a ship that is still under sail.
     */
    fun helmWorldPos(level: ServerLevel, helm: BlockPos): Vec3? {
        val ship = level.getLoadedShipManagingPos(helm) ?: return null
        val centre = ship.shipToWorld.transformPosition(Vector3d(helm.x + 0.5, helm.y + 0.5, helm.z + 0.5))
        return Vec3(centre.x, centre.y, centre.z)
    }

    /** The wheel a marked bottle is pointed at, or null on an unmarked one. */
    fun markedHelm(stack: ItemStack): BlockPos? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        val tag = data.copyTag()
        if (tag.getStringOpt(TEMPLATE_KEY).isPresent) return null // already full, not a mark
        return tag.getLongOpt(MARKED_HELM_KEY).orElse(null)?.let { BlockPos.of(it) }
    }

    /** The binding a marked bottle carries, or null on an unmarked or pre-binding one. */
    private fun markedBinding(stack: ItemStack): UUID? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        val tag = data.copyTag()
        if (tag.getStringOpt(TEMPLATE_KEY).isPresent) return null
        return tag.getStringOpt(BINDING_KEY).orElse(null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }

    /**
     * Where the marked wheel is RIGHT NOW -- the address a throw should actually fly at -- or null when it
     * cannot be answered. Null is honest: it means the wheel has not reported from anywhere reachable, not
     * that the bottle is broken, so callers should say "not loaded" and leave the mark alone.
     *
     * The stored position is only the wheel's address AT MARKING TIME, and a capture/release cycle re-homes
     * the wheel to a fresh shipyard address. So resolution goes identity-first: the binding names the wheel,
     * [BottleBindings] says where it last reported from, and the block entity there is re-checked for the
     * same binding because positions outlive the things at them -- a registry answer pointing at a mined
     * wheel, or at a chunk some other ship now claims, must read as "nowhere" rather than as a target.
     *
     * A pre-binding bottle falls back to its stored position, and when that still points at a real wheel the
     * bottle is quietly upgraded in place -- marked stacks from before this existed heal on their next throw.
     * A pre-binding bottle whose position has already died stays dead (one re-mark is its migration).
     */
    fun resolveMarkedHelm(level: ServerLevel, stack: ItemStack): BlockPos? {
        val binding = markedBinding(stack)
        if (binding != null) {
            val pos = BottleBindings.find(level, binding) ?: return null
            val wheel = level.getBlockEntity(pos) as? ShipHelmBlockEntity ?: return null
            return if (wheel.bottleBinding == binding) pos else null
        }

        // Legacy mark: position only. Deliberately requires the wheel itself, not just a ship owning the
        // chunk -- the old chunk-claim lookup is exactly what sent bottles after recycled claims.
        val stored = markedHelm(stack) ?: return null
        val wheel = level.getBlockEntity(stored) as? ShipHelmBlockEntity ?: return null
        val tag = stack.get(DataComponents.CUSTOM_DATA)?.copyTag() ?: return null
        tag.putString(BINDING_KEY, wheel.mintBottleBinding().toString())
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag))
        return stored
    }

    /**
     * Take the ship this wheel steers and hand back the bottle holding it, or null if it could not be taken.
     *
     * @return the Bottled Ship stack. The caller decides where it goes -- a thrown bottle drops it, and
     * anything taking a ship by hand would put it straight in the inventory. (0.1.4) A Splash Ship Bottle's capture
     * makes the same Bottled Ship (owner, 12-18), and her marine effects go into it ([bottleOf]).
     */
    // Order is not negotiable: the template must be safely on disk before the hull is destroyed. A capture
    // that failed after deletion would trade somebody's ship for an empty bottle.
    fun take(level: ServerLevel, player: ServerPlayer, helm: BlockPos): ItemStack? {
        val helmEntity = level.getBlockEntity(helm) as? ShipHelmBlockEntity ?: return null

        // Pirate gate, door 6 of 14 -- the DEFERRED door. A bottle marked while this ship was still honest
        // resolves its wheel all the way to the taking, so the gate at mark() alone would leave a pre-marked
        // bottle as a free conquest. Null here is the flight's own "could not take" answer: the thrown
        // bottle keeps its empty self and flies home.
        if (PirateHelm.gated(level.getBlockState(helm))) {
            PirateHelm.deny(player)
            return null
        }

        // A wheel sitting in the world steers nothing -- only an assembled hull can be bottled. Resolved here
        // rather than at the call site because VS2's ship lookups are Kotlin extensions that only resolve in
        // the common module.
        val ship = level.getLoadedShipManagingPos(helm) as? LoadedServerShip ?: run {
            PathMessages.send(player, "That wheel is not part of an assembled ship.", PathMessages.Kind.WARN)
            return null
        }
        // (0.1.4) The deferred owner door too: a bottle marked by her owner and thrown by someone else takes nothing.
        if (notHers(level, player, ship)) return null
        // The display name, exactly as mark() takes it -- see the comment there. Read while the ship still
        // exists: capture is about to delete her.
        val shipName = CrewStations.stationOf(level, ship)?.helmName?.string
            ?: ship.slug?.replace('-', ' ')
            ?: "unnamed ship"
        // (0.1.4) Her marine effects as they stand, read while she still exists.
        val marine = MarineLeft.of(ship.getAttachment(EurekaShipControl::class.java), level.gameTime)

        val templateName = templateNameFor(UUID.randomUUID())
        val capturedEntities = when (val outcome = ShipTemplate.capture(level, ship, templateName, keepShipName = true)) {
            is ShipTemplate.Failed -> {
                PathMessages.send(player, outcome.message, PathMessages.Kind.ERROR)
                return null
            }
            is ShipTemplate.Captured -> outcome.capturedEntities
            else -> return null
        }

        // Empty every container before the hull goes, or their contents rain onto the ground as items -- the
        // coal in each engine, the cargo in each chest. It is already safe in the template's block-entity NBT,
        // so this is emptying a copy, not throwing anything away. deleteShip's dropBlocks flag governs the
        // BLOCKS; what is inside them is a separate question and nothing else asks it.
        ship.shipAABB?.let { hull ->
            val cursor = BlockPos.MutableBlockPos()
            for (x in hull.minX()..hull.maxX()) {
                for (y in hull.minY()..hull.maxY()) {
                    for (z in hull.minZ()..hull.maxZ()) {
                        cursor.set(x, y, z)
                        (level.getBlockEntity(cursor) as? Clearable)?.clearContent()
                    }
                }
            }
        }

        // Everything the template just captured is still standing alive in the level: captureEntities
        // SERIALIZES and deliberately removes nothing, because its other callers are photographing ships
        // that keep existing. Here the original hull is about to be deleted, so every live original left
        // behind is pure duplication -- a frame drops off the vanished wall, an armour stand plunges into
        // the sea still wearing its armour, and each comes back out of the bottle as well. Discarding
        // exactly what was serialized (rather than sweeping the world box) also spares a dock-side frame
        // that hangs NEAR the hull but was never aboard, which the old sweep used to void.
        //
        // discard() rather than kill()/remove-with-drops: the original is being replaced by the captured
        // copy, not destroyed, so it should leave nothing behind at all.
        for (aboard in capturedEntities) {
            if (!aboard.isRemoved) aboard.discard()
        }

        // The crew go into the articles before the deck goes away, so muster can put them back on release.
        // Their villagers are world-space entities standing (or seated) on a hull that is about to stop
        // existing; standing them down snapshots each one into the CrewLedger rather than leaving them to fall.
        //
        // The crews are read off the CREW STATION, not the marked wheel. The bottle is thrown at whichever
        // helm it was marked on, and on a hull with several wheels that is usually NOT the one holding the
        // articles -- the old gate read the marked wheel's NAME and skipped the entire stand-down whenever it
        // was blank or wrong, which is how a whole crew once went over the side. The marked wheel's own
        // bindings are unioned in as the fallback for a ship with no recorded station.
        val station = CrewStations.stationOf(level, ship)
        val bottleCrewIds = LinkedHashSet<UUID>().apply {
            station?.let { addAll(it.crewBindings().values) }
            (level.getBlockEntity(helm) as? ShipHelmBlockEntity)?.let { addAll(it.crewBindings().values) }
        }
        // Where everybody is standing, taken before they are taken off: a bottled crew comes back out of the
        // bottle onto the same spots, so a ship that was a shop is still a shop when it is poured out.
        val posts = CrewMuster.postsOf(level, ship, station?.blockPos ?: helm)
        val crewReport =
            CrewMuster.standDownShip(level, ship.id, ship.worldAABB, bottleCrewIds, posts)

        // Only now that the ship exists in writing does the original stop existing -- and it must actually stop.
        // disassemble() hands the hull back to the WORLD, which would leave the ship standing there as well as
        // sitting in the bottle: one ship in, two ships out. deleteShip removes it and its blocks outright, and
        // dropBlocks = false because the materials left with the template, not onto the seabed.
        val shipId = ship.id
        val deck = ship.worldAABB.let {
            AABB(
                it.minX() - 2.0, it.minY() - 2.0, it.minZ() - 2.0,
                it.maxX() + 2.0, it.maxY() + 2.0, it.maxZ() + 2.0
            )
        }

        // (12-13) Out of any fleet first: a parent's children are let go, a child leaves her parent, and every
        // joint goes before the hull does. Left bound, a fleet kept a member that no longer existed.
        (ship as? LoadedServerShip)?.let { ArmadaBindings.releaseFromArmada(level, it) }
        // Her dry air goes first, as it does before a disassembly: it is air to VS2, and the wipe below would
        // otherwise leave some of it behind in her old shipyard space.
        (ship as? LoadedServerShip)?.let { SubAir.clear(level, it) }
        VSShipAssembler.deleteShip(level, ship, true, false)

        // Let go of anyone the ship was carrying, the instant it stops existing.
        //
        // VS2 keeps carrying an entity for TICKS_TO_DRAG_ENTITIES after it last stood on a hull, which is right
        // for stepping off a deck and wrong for a deck that has been put in a bottle: there is no longer a ship
        // to be carried BY. Left alone the carry ran on for its full count with the hull's last movement still
        // applied, so a captain standing on their own ship as they took it was towed for a beat by a vessel that
        // was already in their hand -- and kept being towed after they landed, ashore, on solid ground.
        //
        // fallDistance goes too. The carry holds an entity up while gravity keeps counting, so the tick the hold
        // expired cashed in a fall that never happened -- half a heart bar for standing still. Whatever fall
        // follows the capture should be measured from here.
        //
        // A ship taken by a bottle is meant to drop whoever was aboard, and this is what makes it drop them
        // NOW rather than a second and a half later.
        for (entity in level.getEntities(null as Entity?, deck)) {
            val dragging = (entity as? IEntityDraggingInformationProvider)?.draggingInformation ?: continue
            if (dragging.lastShipStoodOn != shipId) continue
            dragging.lastShipStoodOn = null
            dragging.addedMovementLastTick = Vector3d()
            dragging.addedYawRotLastTick = 0.0
            entity.fallDistance = 0.0f
        }

        val bottled = bottleOf(templateName, shipName, marine)
        PathMessages.send(player, "'$shipName' is in the bottle.", PathMessages.Kind.GOOD, PathMessages.Topic.BOTTLE_CAPTURE)
        // The crew's fate is said out loud, not just logged. Silence here once meant eighty villagers falling
        // out of the sky with nobody the wiser until the death messages started; a captain who bottles a
        // crewed ship should see the articles close over them -- and a count of zero with crew aboard is the
        // one outcome that must never again pass without a word.
        if (crewReport.stood > 0) {
            val crew = if (crewReport.stood == 1) "crew member" else "crew"
            PathMessages.send(player, "${crewReport.stood} $crew stood down into the articles.", PathMessages.Kind.GOOD, PathMessages.Topic.CREW_STAND_DOWN)
        } else if (crewReport.berthedAboard > 0) {
            PathMessages.send(
                player,
                "Crew were aboard but none could be stood down -- check the server log.",
                PathMessages.Kind.WARN
            )
        }
        return bottled
    }

    /**
     * Let the ship out onto open water, keel half a block into it and centred on where the player aimed, and as
     * a boat: a hybrid starts with her flight off, as though her pilot had brought her down, instead of hovering
     * at the height she came out at.
     *
     * The surface is found by walking up from [water] until the fluid stops, never assumed: lakes sit at
     * whatever height the terrain gave them, and a hardcoded sea level would strand a ship in the air over one
     * and bury it in another. Terrain Diffusion makes that worse, not better.
     *
     * Nothing here worries about the ship assembling the sea along with itself. The hull that gets assembled is
     * the exact block list the template describes, so water is not on it -- the keel can rest in as much of it
     * as it likes.
     */
    fun releaseOnWater(level: ServerLevel, player: ServerPlayer, stack: ItemStack, water: BlockPos): Boolean {
        val templateName = templateOf(stack) ?: return false
        val template = ShipTemplate.find(level, templateName) ?: run {
            PathMessages.send(player, "That bottle is empty -- its ship is missing.", PathMessages.Kind.ERROR)
            return false
        }
        val size = template.size

        var surface = water.y
        val probe = BlockPos.MutableBlockPos()
        while (surface < (level.maxBuildHeight - 1)) {
            probe.set(water.x, surface + 1, water.z)
            if (level.getFluidState(probe).isEmpty) break
            surface++
        }

        // Blocks only go down on whole blocks, and water stands 8/9 of one high, so a keel laid in the top block
        // of the sea sits nearly a block deep. She is laid there and lifted the difference once she is a ship.
        // Lava keeps the old way, and no boat: nothing floats on it.
        val top = BlockPos(water.x, surface, water.z)
        val fluid = level.getFluidState(top)
        val onWater = fluid.`is`(FluidTags.WATER)
        val lift = if (onWater) (fluid.getHeight(level, top) - KEEL_DEPTH).coerceAtLeast(0.0) else 0.0

        // Centred on the aim rather than cornered on it: a ship set down at sea should appear where the player
        // was looking, not offset by its own beam.
        val corner = BlockPos(water.x - size.x / 2, surface, water.z - size.z / 2)
        return release(level, player, stack, corner, asBoat = onWater, liftBy = lift)
    }

    /**
     * Let the ship out onto ice, keel on its surface and centred on where the bottle came down, and as a boat the
     * way [releaseOnWater] does it: sea ice is the sea, frozen, and a hybrid let out on it should sit there rather
     * than hover. Space flies her as usual.
     *
     * Ice that is not flat under the whole hull -- a berg, a ridge -- can refuse the keel at the surface, and then
     * she comes out one block higher and settles onto it, as she would on the ground.
     */
    fun releaseOnIce(level: ServerLevel, player: ServerPlayer, stack: ItemStack, ice: BlockPos): Boolean {
        val templateName = templateOf(stack) ?: return false
        val template = ShipTemplate.find(level, templateName) ?: run {
            PathMessages.send(player, "That bottle is empty -- its ship is missing.", PathMessages.Kind.ERROR)
            return false
        }
        val size = template.size
        val onSurface = BlockPos(ice.x - size.x / 2, ice.y + 1, ice.z - size.z / 2)
        val fits = PlacementCheck.test(level, template, onSurface) is PlacementCheck.Fits
        return release(level, player, stack, if (fits) onSurface else onSurface.above(), asBoat = true)
    }

    /**
     * Let the ship out onto dry land, keel resting on [ground] and centred on it.
     *
     * Centred rather than cornered because the bottle was *thrown* there: a ship should appear around the spot
     * it landed on, not hanging off one corner of it.
     */
    fun releaseOnGround(level: ServerLevel, player: ServerPlayer, stack: ItemStack, ground: BlockPos): Boolean {
        val templateName = templateOf(stack) ?: return false
        val template = ShipTemplate.find(level, templateName) ?: run {
            PathMessages.send(player, "That bottle is empty -- its ship is missing.", PathMessages.Kind.ERROR)
            return false
        }
        val size = template.size
        // One block of clearance above the landing surface: laying the keel AT ground level let the hull
        // start intersecting slightly uneven terrain, and the physics answered by shoving the ship up and
        // sideways as it forced itself out of the overlap. A block of air under the keel costs nothing --
        // the hull settles the gap in a moment -- and spawning clear beats spawning wedged.
        return release(level, player, stack, BlockPos(ground.x - size.x / 2, ground.y + 1, ground.z - size.z / 2))
    }

    /**
     * Let the ship in [stack] out, with its keel resting at [corner].
     *
     * Refuses before writing anything if the hull will not fit -- the bottle stays in hand and the player keeps
     * their ship. That check is the whole reason [PlacementCheck] exists.
     *
     * [asBoat] starts her as a boat (EurekaShipControl.startAsBoat), and [liftBy] raises her that far once she is
     * a ship, for a keel that belongs between two whole blocks.
     */
    fun release(
        level: ServerLevel,
        player: ServerPlayer,
        stack: ItemStack,
        corner: BlockPos,
        asBoat: Boolean = false,
        liftBy: Double = 0.0
    ): Boolean {
        val templateName = templateOf(stack) ?: return false
        val template = ShipTemplate.find(level, templateName) ?: run {
            PathMessages.send(player, "That bottle is empty -- its ship is missing.", PathMessages.Kind.ERROR)
            return false
        }

        when (val fit = PlacementCheck.test(level, template, corner)) {
            is PlacementCheck.Blocked -> {
                PathMessages.send(
                    player,
                    "There is no room here -- ${fit.by} is in the way.",
                    PathMessages.Kind.WARN
                )
                return false
            }
            is PlacementCheck.OutOfWorld -> {
                PathMessages.send(player, "There is no room here -- not enough sky.", PathMessages.Kind.WARN)
                return false
            }
            is PlacementCheck.Fits -> Unit
        }

        // Hand over the exact blocks rather than letting the wheel rediscover them. A released hull is usually
        // resting ON something, and the flood-fill cannot tell a deck from the roof it is sitting on -- stripped
        // logs and smooth sandstone are not terrain-tagged, so it walks into the building and the assembly dies
        // on maxShipBlocks. We placed these blocks; there is nothing to discover.
        val placed = HashSet<BlockPos>()
        for (palette in template.palettes) {
            for (info in palette.blocks()) {
                if (info.state.isAir) continue
                placed.add(BlockPos(corner.x + info.pos.x, corner.y + info.pos.y, corner.z + info.pos.z))
            }
        }

        // A lift raises her into whatever is overhead by as much, so anything solid there -- a bridge, a pier's
        // deck -- keeps her where her blocks went down.
        val lift = if (liftBy > 0.0 && clearOverhead(level, placed)) liftBy else 0.0

        // Remember the sea we are about to build into. Assembly relocates the hull to the shipyard and leaves
        // air behind it, with neighbour updates suppressed for speed -- so nothing tells the surrounding water
        // to flow back, and a ship launched into the ocean leaves a ship-shaped hole in it.
        val flooded = HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>()
        for (pos in placed) {
            val existing = level.getBlockState(pos)
            if (!existing.fluidState.isEmpty) flooded[pos] = existing
        }

        // (N04) Set down dry: vanilla's placement would pour the sea she lands in into her keel's slabs and stairs,
        // and she would carry it aboard. The sea she displaces goes back from [flooded] once she is built.
        if (ShipTemplate.place(level, templateName, corner, keepLiquids = false) !is ShipTemplate.Placed) {
            PathMessages.send(player, "The ship would not come out of the bottle.", PathMessages.Kind.ERROR)
            return false
        }

        // Loose blocks are not a ship. Hand them to the wheel's own assemble, which is what sets up control,
        // counts floaters, arms the world-freeze and musters the crew -- reimplementing any of that here would
        // be a second copy destined to drift from the first.
        val helm = helmIn(level, template, corner)
        val helmEntity = helm?.let { level.getBlockEntity(it) as? ShipHelmBlockEntity }
        val shipName = shipNameOf(stack) ?: "The ship"
        if (helmEntity == null) {
            PathMessages.send(
                player,
                "$shipName is out, but its wheel is missing -- place one to sail it.",
                PathMessages.Kind.WARN
            )
        } else {
            // holdEntities = false: see ShipHelmBlockEntity.assemble. The fall-through hold exists to catch
            // people standing on a deck that is briefly not collidable, and a hull coming out of a bottle has
            // nobody standing on it -- so all the freeze can do here is grab whoever is passing overhead, which
            // on a thrown bottle is very often the person who threw it, mid-elytra.
            // Her name goes back on the wheel BEFORE she is built -- which also makes that wheel the MASTER
            // the assembly names the hull from, so a bottle cycle restores the same master it captured.
            //
            // A bottle's name is not a preference -- it is what was captured, it is printed on the bottle,
            // and the message the captain is about to read says it out loud. Left to the wheel's own NBT, a
            // hull sometimes came out under a freshly invented slug while the bottle in the player's hand
            // still said otherwise.
            //
            // Stamped on the wheel rather than applied to the ship afterwards, so it travels the same road
            // every other assembly name takes -- HelmNames.applyShipName's verify-loop included, which is
            // what makes a name survive a hull vs-core is still building.
            // As shipNameOf returns it -- already un-dashed for a legacy bottle, and NOT re-un-dashed here,
            // so a name a captain deliberately wrote a dash into survives its bottle cycle.
            shipNameOf(stack)?.takeIf { it.isNotBlank() }?.let { captured ->
                helmEntity.setHelmName(Component.literal(captured))
            }
            // (0.1.4) Her marine effects come back with her, their clocks restarted from the moment she is built.
            val marine = marineOf(stack)
            helmEntity.assemble(player, placed, holdEntities = false, asBoat = asBoat, liftBy = lift) { control ->
                marine?.restore(control, level.gameTime)
            }
            // Said out loud on purpose: a hull resting on the ground looks exactly like a pile of blocks, so
            // "it came out" and "it came out as a ship" are indistinguishable without being told which.
            PathMessages.send(player, "$shipName is afloat again.", PathMessages.Kind.GOOD, PathMessages.Topic.BOTTLE_RELEASE)
        }

        // Put the sea back. The hull has moved to the shipyard by now, so every one of these is air again, and
        // UPDATE_ALL is deliberate -- these need the neighbour updates the relocation suppressed, or the water
        // sits in a grid of disconnected source blocks instead of settling.
        for ((pos, fluid) in flooded) {
            if (level.getBlockState(pos).isAir) level.setBlock(pos, fluid, Block.UPDATE_ALL)
        }

        // One bottle, one ship. The empty does not come back: a reusable bottle would make a ship freely
        // portable forever, and the whole point of a bottle is that using it spends something.
        stack.shrink(1)

        ShipTemplate.forget(level, templateName)
        return true
    }

    /** Whether nothing solid sits directly over the [hull], so lifting her can't push her into it. */
    private fun clearOverhead(level: ServerLevel, hull: Set<BlockPos>): Boolean = hull.all { pos ->
        val over = pos.above()
        over in hull || level.getBlockState(over).getCollisionShape(level, over).isEmpty
    }

    /**
     * Where the wheel landed, in world coordinates, so the release can hand it its own assembly.
     *
     * Not just ANY wheel. Whichever helm this returns is the one `assemble` runs from, and assembling is a
     * claim: that wheel becomes the crew station, and its name is what the muster looks the crew up under. A
     * hull can carry several wheels, and palette order is build order, not importance -- first-found once
     * handed a release to a blank spare, which mustered nobody (no name to look up) and re-dealt every gun
     * label from the wrong bow. So the wheel already holding the articles wins, a named wheel beats a blank
     * one, and only a hull with neither falls back to first-found.
     */
    private fun helmIn(level: ServerLevel, template: net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate, corner: BlockPos): BlockPos? {
        var best: BlockPos? = null
        var bestScore = -1
        for (palette in template.palettes) {
            for (info in palette.blocks()) {
                if (info.state.block !is ShipHelmBlock) continue
                val at = BlockPos(corner.x + info.pos.x, corner.y + info.pos.y, corner.z + info.pos.z)
                if (level.getBlockState(at).block !is ShipHelmBlock) continue
                var score = 0
                if (info.nbt?.getBooleanOr(CREW_STATION_KEY, false) == true) score += 2
                if (info.nbt?.contains("CustomName") == true) score += 1
                if (score > bestScore) {
                    bestScore = score
                    best = at
                }
            }
        }
        return best
    }

    /**
     * A Bottled Ship holding [templateName], labelled [shipName].
     *
     * Exists so that anything which can produce a ship -- a shipwright taking delivery, and in time a pirate
     * hold or a harbor's stock -- writes the same three keys in the same way. The tag layout is this object's
     * business and nowhere else's; a second place assembling it by hand is a second place to get it subtly
     * wrong, and the failure would look like an empty bottle rather than a mistake.
     *
     * The caller owns the template. Whatever is named here will be **forgotten** when the ship comes out, so
     * hand this a template nothing else depends on.
     */
    /**
     * Rub out a mark whose wheel is gone, so a returning bottle comes back usable.
     *
     * A capture that never happened hands the bottle back on purpose -- a hull that will not fit must never
     * cost somebody their ship. But it was handing it back still pointed at a wheel that had since stopped
     * existing, which is worse than an empty bottle: it cannot be thrown at all ("not loaded anywhere
     * nearby") and gives no hint that the fix is to mark something again. An unmarked bottle at least says
     * what to do with itself.
     */
    fun forgetDeadMark(level: ServerLevel, stack: ItemStack) {
        // A bound mark is never wiped. "Unresolvable right now" is not "dead": after a restart the wheel's
        // chunk may simply not have loaded and reported yet, and wiping the mark would throw away an
        // identity that was about to start working again. Only the old position-only marks -- which have no
        // way back once their address dies -- still get the courtesy of being cleared.
        if (markedBinding(stack) != null) return
        val helm = markedHelm(stack) ?: return
        if (helmWorldPos(level, helm) != null) return
        stack.remove(DataComponents.CUSTOM_DATA)
    }

    /**
     * Spend one bottle out of the hand, in a way creative mode cannot undo.
     *
     * `ServerPlayerGameMode.useItemOn` reads the count before the interaction and, for a player with infinite
     * materials, calls `setCount` afterwards to put it back -- so shrinking the stack in place is silently
     * reverted while the bottle in the air, a separate copy, goes on doing its job. A creative captain kept
     * the marker after a capture, and kept a bottled ship that would release the same hull again for free.
     *
     * The restore writes to the stack OBJECT it captured, not to whatever the slot holds by then, so putting
     * a different object in the slot leaves it correcting one nothing else can see. Deferring the shrink to
     * the server's task queue does not work: on the server thread `execute` runs the task inline, still
     * inside the interaction.
     */
    fun spendOne(player: ServerPlayer, hand: InteractionHand, stack: ItemStack) {
        val left = stack.count - 1
        player.setItemInHand(hand, if (left > 0) stack.copyWithCount(left) else ItemStack.EMPTY)
    }

    /** (0.1.4) [marine] is what was left of her marine effects at the capture, kept in the bottle; null for none. */
    fun bottleOf(templateName: String, shipName: String, marine: MarineLeft? = null): ItemStack {
        val bottled = ItemStack(EurekaItems.BOTTLED_SHIP.get())
        val tag = CompoundTag()
        tag.putString(TEMPLATE_KEY, templateName)
        tag.putString(SHIP_NAME_KEY, shipName)
        if (marine != null) {
            if (marine.thaw > 0L) tag.putLong(MARINE_THAW_KEY, marine.thaw)
            if (marine.fire > 0L) tag.putLong(MARINE_FIRE_KEY, marine.fire)
            if (marine.thawCloud) tag.putBoolean(MARINE_THAW_CLOUD_KEY, true)
            if (marine.fireCloud) tag.putBoolean(MARINE_FIRE_CLOUD_KEY, true)
            if (marine.defense > 0L) {
                tag.putLong(MARINE_DEFENSE_KEY, marine.defense)
                tag.putInt(MARINE_DEFENSE_LEVEL_KEY, marine.defenseLevel)
            }
            if (marine.defenseCloud) tag.putBoolean(MARINE_DEFENSE_CLOUD_KEY, true)
        }
        bottled.set(DataComponents.CUSTOM_DATA, CustomData.of(tag))
        return bottled
    }

    /** (0.1.4) The marine effects a Bottled Ship keeps, or null when it keeps none. */
    private fun marineOf(stack: ItemStack): MarineLeft? {
        val tag = stack.get(DataComponents.CUSTOM_DATA)?.copyTag() ?: return null
        val left = MarineLeft(
            tag.getLongOpt(MARINE_THAW_KEY).orElse(0L),
            tag.getLongOpt(MARINE_FIRE_KEY).orElse(0L),
            tag.getBooleanOr(MARINE_THAW_CLOUD_KEY, false),
            tag.getBooleanOr(MARINE_FIRE_CLOUD_KEY, false),
            tag.getLongOpt(MARINE_DEFENSE_KEY).orElse(0L),
            tag.getIntOr(MARINE_DEFENSE_LEVEL_KEY, 1),
            tag.getBooleanOr(MARINE_DEFENSE_CLOUD_KEY, false)
        )
        return left.takeIf { it.thaw > 0L || it.fire > 0L || it.defense > 0L }
    }

    /**
     * (0.1.4) What was left of a ship's marine effects when she was bottled: the ticks each had to run (0 for none) and
     * whether its lingering cloud rode her. Restored on her new body as now + what was left (owner, 12-18: bottling
     * her no longer strips her potions).
     */
    class MarineLeft(
        val thaw: Long, val fire: Long, val thawCloud: Boolean, val fireCloud: Boolean,
        // (0.1.4, owner 12-18) Marine Defense: its ticks left, its level (1 or 2) and its cloud.
        val defense: Long = 0L, val defenseLevel: Int = 1, val defenseCloud: Boolean = false
    ) {
        fun restore(control: EurekaShipControl, now: Long) {
            if (thaw > 0L) {
                control.marineThawUntil = maxOf(control.marineThawUntil, now + thaw)
                control.marineThawCloud = control.marineThawCloud || thawCloud
            }
            if (fire > 0L) {
                control.marineFireUntil = maxOf(control.marineFireUntil, now + fire)
                control.marineFireCloud = control.marineFireCloud || fireCloud
            }
            if (defense > 0L) {
                val strength = defenseLevel.coerceIn(1, 2)
                val had = if (control.marineDefenseUntil > now) control.marineDefenseLevel.coerceIn(1, 2) else 0
                if (strength > had || (strength == had && now + defense > control.marineDefenseUntil)) {
                    control.marineDefenseUntil = now + defense
                    control.marineDefenseLevel = strength
                }
                control.marineDefenseCloud = control.marineDefenseCloud || defenseCloud
            }
        }

        companion object {
            /** Hers at [now], or null when she has none running. */
            fun of(control: EurekaShipControl?, now: Long): MarineLeft? {
                control ?: return null
                val thaw = (control.marineThawUntil - now).coerceAtLeast(0L)
                val fire = (control.marineFireUntil - now).coerceAtLeast(0L)
                val defense = (control.marineDefenseUntil - now).coerceAtLeast(0L)
                if (thaw == 0L && fire == 0L && defense == 0L) return null
                return MarineLeft(
                    thaw, fire, thaw > 0L && control.marineThawCloud, fire > 0L && control.marineFireCloud,
                    defense, control.marineDefenseLevel.coerceIn(1, 2), defense > 0L && control.marineDefenseCloud
                )
            }
        }
    }

    fun templateOf(stack: ItemStack): String? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        return data.copyTag().getStringOpt(TEMPLATE_KEY).orElse(null)?.takeIf { it.isNotEmpty() }
    }

    /** The ship's name, for the tooltip. Null on an empty bottle. */
    fun shipNameOf(stack: ItemStack): String? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        val stored = data.copyTag().getStringOpt(SHIP_NAME_KEY).orElse(null)?.takeIf { it.isNotEmpty() } ?: return null
        // Bottles filled before the master-helm rework stored the raw SLUG -- dashes standing for spaces.
        // One choke point un-dashes them for every reader (tooltips, throw messages, the release stamp);
        // a stored name that already carries a space is a real display name and is kept exactly as written.
        return if (' ' !in stored && '-' in stored) stored.replace('-', ' ') else stored
    }

    /**
     * (0.1.4) The blue ship-name line a filled bottle shows: its tooltip's line, and the line under the item name above
     * the hotbar when it is picked (the Fabric client's HotbarShipName). One builder, so the two cannot drift apart.
     */
    fun nameLine(name: String): Component = Component.literal(name).withStyle(ChatFormatting.AQUA)

    /** The block flag placement uses, kept here so release and the debug command cannot drift apart. */
    const val PLACE_FLAGS = Block.UPDATE_CLIENTS

    /**
     * How far a marked ship may be when the bottle is thrown.
     *
     * Checked at the throw and nowhere else. Once a bottle is in the air its chase accelerates without limit up
     * to [ThrownShipBottle.MAX_CHASE], so the range is not a thing the ship can escape by running -- it is a
     * statement about how far a captain can reach, and it wants to be answered before the bottle leaves the
     * hand rather than after it has flown off over the horizon.
     */
    const val CAPTURE_RANGE = 160.0
}
