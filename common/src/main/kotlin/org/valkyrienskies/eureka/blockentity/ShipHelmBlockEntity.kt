package org.valkyrienskies.eureka.blockentity

import org.valkyrienskies.eureka.util.FittedSails

import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Direction.Axis
import net.minecraft.core.HolderLookup
import net.minecraft.core.component.DataComponentGetter
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import com.mojang.serialization.Codec
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.world.MenuProvider
import net.minecraft.world.Nameable
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import net.minecraft.world.level.block.state.properties.Half
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.minecraft.world.phys.AABB
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.primitives.AABBd
import org.valkyrienskies.core.api.attachment.getAttachment
import org.valkyrienskies.core.api.VsBeta
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaBlockEntities
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaBindings
import org.valkyrienskies.eureka.armada.ArmadaSelection
import org.valkyrienskies.eureka.armada.ArmadaShipControl
import org.valkyrienskies.eureka.armada.SubAir
import org.valkyrienskies.eureka.armada.SubSeal
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.block.AnchorBlock
import org.valkyrienskies.eureka.block.BalloonBlock
import org.valkyrienskies.eureka.block.EngineBlock
import org.valkyrienskies.eureka.block.FloaterBlock
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.block.HelmMark
import org.valkyrienskies.eureka.bottle.BottleBindings
import org.valkyrienskies.eureka.cannon.CannonSeat
import org.valkyrienskies.eureka.pirate.PirateShips
import org.valkyrienskies.eureka.command.AssemblerPreferences
import org.valkyrienskies.eureka.crew.CrewData
import org.valkyrienskies.eureka.crew.CrewLedger
import org.valkyrienskies.eureka.crew.CrewSummon
import org.valkyrienskies.eureka.crew.CrewMuster
import org.valkyrienskies.eureka.crew.CrewStations
import org.valkyrienskies.eureka.crew.HelmNames
import org.valkyrienskies.eureka.follow.ShipCrew
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.crew.CrewRoster
import org.valkyrienskies.eureka.crew.CrewTickets
import org.valkyrienskies.eureka.gui.shiphelm.ShipHelmScreenMenu
import org.valkyrienskies.eureka.ship.ControlProfile
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.ship.SwayTuning
import org.valkyrienskies.eureka.ship.SpeedTuning
import org.valkyrienskies.eureka.ship.TurnTuning
import org.valkyrienskies.eureka.ship.VerticalTuning
import org.valkyrienskies.eureka.ship.ShipIntegrity
import org.valkyrienskies.eureka.ship.HandlingMode
import org.valkyrienskies.eureka.ship.HandlingModes
import org.valkyrienskies.eureka.ship.HelmCap
import org.valkyrienskies.eureka.util.BuoyancyMath
import org.valkyrienskies.eureka.util.EurekaAssembler
import org.valkyrienskies.eureka.util.HullFreeboard
import org.valkyrienskies.eureka.util.ShipAssembler
import org.valkyrienskies.mod.api.SeatedControllingPlayer
import org.valkyrienskies.mod.common.ValkyrienSkiesMod
import org.valkyrienskies.mod.common.executeIf
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.common.vsCore
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import org.valkyrienskies.mod.common.util.EntityShipCollisionUtils
import org.valkyrienskies.mod.common.util.settings
import org.valkyrienskies.mod.common.util.toDoubles
import org.valkyrienskies.mod.common.util.toJOMLD
import org.valkyrienskies.mod.util.logger
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

// Blocks that never assemble, full stop: fluids, portals, and the world's own guard blocks.
val ASSEMBLE_BLACKLIST: TagKey<Block> =
    TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "assemble_blacklist"))

// Blocks the WORLD is made of -- stone, dirt, sand, ice, vegetation. These are neither banned nor free:
// whether one assembles depends on whether the patch it belongs to is a player's build or the landscape,
// which ShipAssembler.TerrainPocketClassifier decides by extent (a deck ends; a beach doesn't). This is
// what keeps a ship from swallowing the hillside next to it while still letting a grass-decked raft fly.
val ASSEMBLE_TERRAIN: TagKey<Block> =
    TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "assemble_terrain"))

private const val ORPHAN_SCAN_INTERVAL_TICKS = 20

// "There is no fit percentage to show" -- no ship, or a recommendation of zero. Far outside any real reading
// and comfortably inside the 16 bits a DataSlot carries, so it survives the sync as itself.
const val FIT_PERCENT_NONE = -1000

/** (0.1.4) ShipHelmBlockEntity.handlingSlot: the mode can be changed at this wheel. */
const val HANDLING_USABLE = 4

// --- Environment probes for the helm's per-category info boxes (see sampleEnvironment). ---
// All of these are readouts only: nothing in the physics steers by them, so they are budgeted for a screen
// rather than a control loop.

// Ticks between refreshes. 20 = once a second, which is faster than a helm's numbers need to move.
private const val ENVIRONMENT_SAMPLE_TICKS = 20L

// Ticks between POI ticket repairs (see CrewTickets). 600 = every thirty seconds: this fixes damage a save is
// already carrying, so it only has to be sooner than a player gives up on the wheel.
private const val TICKET_HEAL_TICKS = 600L

// Namespaced because it is written into `custom_data` on the ITEM as well as into block-entity NBT, and
// custom_data is a shared bag every mod may put things in. LEGACY INPUT ONLY since the master-helm rework:
// read so a pre-rework wheel still surfaces the name it was keeping, never written back. Its old companion
// `vs_eureka:keep_name` is retired entirely -- stale keys in saves, items and templates are simply ignored.
private const val REMEMBERED_SHIP_KEY = "vs_eureka:remembered_ship"
private const val SHIP_SLUG_KEY = "vs_eureka:ship_slug"
private const val BOTTLE_BINDING_KEY = "vs_eureka:bottle_binding"

// The wheel's copy of its ship's turn tuning (TurnTuning), four doubles in field order. Written only when the
// ship has a tuning of its own, so an ordinary wheel leaves no trace.
private const val TURN_TUNING_KEY = "vs_eureka:turn_tuning"

// The same for its sway tuning (SwayTuning).
private const val SWAY_TUNING_KEY = "vs_eureka:sway_tuning"

// (speed) And its speed tuning (SpeedTuning).
private const val SPEED_TUNING_KEY = "vs_eureka:speed_tuning"

// (N36) And its Climb Handling and Dive Handling (VerticalTuning, one set each).
private const val CLIMB_TUNING_KEY = "vs_eureka:climb_tuning"
private const val DIVE_TUNING_KEY = "vs_eureka:dive_tuning"

// (N19) The wheel's copy of her Flight Off box (ShipHelmBlockEntity.flightLockCopy). Written only when ticked, so an
// ordinary wheel leaves no trace, and a wheel saved before the box reads unticked.
private const val FLIGHT_LOCK_KEY = "vs_eureka:flight_lock"

// (0.1.4) The wheel's copy of her handling mode (ShipHelmBlockEntity.handlingModeCopy), a HandlingMode ordinal. Written
// only once one has been chosen, so a wheel saved before the modes reads unchosen.
private const val HANDLING_MODE_KEY = "vs_eureka:handling_mode"

// (0.1.4) The wheel's copy of where the Auto-Shipwright fitted balloons and the sails they replaced (FittedSails), in the
// wheel's own frame. Written only while there are some, so an ordinary wheel leaves no trace.
private const val FITTED_SAILS_KEY = "vs_eureka:fitted_sails"

// (0.1.4) Re-measuring her float: at least this many blocks' change (or a tenth), and never over more cells than this.
private const val FLOAT_REMEASURE_MIN = 8
private const val FLOAT_REMEASURE_MAX_CELLS = 600_000L
private const val FLOAT_REMEASURE_STAGGER = 20L

// (S15 box) The wheel's Submarine box (ShipHelmBlockEntity.submarineMark). Written only when ticked, so an ordinary
// wheel leaves no trace, and a wheel saved before the box -- a bottle filled before it, say -- reads unticked.
private const val SUBMARINE_KEY = "vs_eureka:submarine"

// (S15 box) How long, in ticks, the helm repeats a seal-check refusal instead of searching again: a big hull's
// search can take a good part of a tick, and Assemble is easy to click over and over (see assemble).
private const val SEAL_RECHECK_TICKS = 20L

// Which crew this wheel calls, per captain. Namespaced for the same reason as the Keep Name pair: it rides in
// `custom_data` on the item, and that bag belongs to everybody.
//
// A list of "captain=crew" strings rather than a list of compounds, so the same encoding serves the block
// entity's codec-driven save AND the raw-NBT tag the item carries, and so a rescue by hand needs no more than
// a text editor. Both halves are plain UUID strings, like the bottle binding and the pirate papers below.
private const val CREW_BINDINGS_KEY = "vs_eureka:crew_bindings"

/** "captain=crew" for every binding on a wheel. */
private fun encodeCrewBindings(bindings: Map<UUID, UUID>): List<String> =
    bindings.map { (captain, crew) -> "$captain=$crew" }

/** The inverse. A malformed entry is dropped rather than taking the wheel's other bindings with it. */
private fun decodeCrewBindings(raw: List<String>): Map<UUID, UUID> {
    val out = LinkedHashMap<UUID, UUID>()
    for (entry in raw) {
        val split = entry.indexOf('=')
        if (split <= 0) continue
        val captain = runCatching { UUID.fromString(entry.substring(0, split)) }.getOrNull() ?: continue
        val crew = runCatching { UUID.fromString(entry.substring(split + 1)) }.getOrNull() ?: continue
        out[captain] = crew
    }
    return out
}

// The pirate wheel's papers. The first two are DESIGN facts -- written by the authoring command, baked into
// the template a pirate hull ships as, identical on every copy. The second two are INSTANCE facts -- written
// by the pirate manager for one placed ship, and stripped at capture so no copy inherits another's crew or
// berth (ShipTemplate mirrors these key names for exactly that strip).
private const val PIRATE_TEMPLATE_KEY = "vs_eureka:pirate_template"
private const val PIRATE_CREW_KEY = "vs_eureka:pirate_crew"
private const val PIRATE_CREW_UUIDS_KEY = "vs_eureka:pirate_crew_uuids"
private const val PIRATE_BERTH_KEY = "vs_eureka:pirate_berth"

// How long after a ship loads before its remembered name is applied. Long enough for vs-core to have finished
// building the ship -- a slug set while it is still doing so does not survive -- and far too short to see.
private const val NAME_APPLY_DELAY_TICKS = 5L

// How far a vertical probe walks before giving up and reporting "not known". Deep enough to cross an ocean
// trench or clear a mountain, short enough that a ship over the void costs nothing.
private const val VERTICAL_PROBE_LIMIT = 128

// (N20) How often, in game ticks, a piloted hull afloat has her freeboard read again (HullFreeboard): a read of her
// lower layers, so not every sample, but often enough to follow a hull built onto, or shot down, as she sails.
private const val FREEBOARD_RESCAN_TICKS = 600L

// The shore probe: eight compass rays, sampled every SHORE_STEP blocks out to SHORE_LIMIT. Coarse on
// purpose -- 4 blocks is finer than the number is ever read to.
private const val SHORE_STEP = 4
private const val SHORE_LIMIT = 128
private val SHORE_RAYS = arrayOf(
    1 to 0, -1 to 0, 0 to 1, 0 to -1,
    1 to 1, 1 to -1, -1 to 1, -1 to -1
)

class ShipHelmBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(EurekaBlockEntities.SHIP_HELM.get(), pos, state), MenuProvider, Nameable {

    private val ship: LoadedServerShip? get() = (level as ServerLevel).getLoadedShipManagingPos(this.blockPos)
    private val control: EurekaShipControl? get() = ship?.getAttachment(EurekaShipControl::class.java)

    // True when this helm's ship is currently bound as an armada child. The helm menu greys out this ship's
    // controls (assemble/disassemble/cruise/mode/keep-active) while so -- a child is steered only by its parent.
    // Unticking the menu's "Armada Child" checkbox (or "/armada unbind") releases it. Server truth, synced to the menu.
    val isArmadaChild: Boolean get() = ship?.let { ArmadaShipControl.get(it)?.isChild == true } ?: false

    // region Armada Parent / Child checkboxes
    // The helm menu's two armada markers, which together do what "/armada bind <parent> <child>" does from a
    // place that only knows one ship: tick Parent at the lead ship's helm to mark it (per-player, see
    // ArmadaSelection), then tick Child at each other ship's helm to lock it into that parent's formation.
    // The two are mutually exclusive -- a child can't be marked parent, and a marked/actual parent can't be
    // ticked child -- and unticking either releases exactly what it holds.

    /** True when this ship actually leads an armada (has at least one bound child). */
    val isArmadaParent: Boolean get() = ship?.let { ArmadaShipControl.get(it)?.childShipIds?.isNotEmpty() == true } ?: false

    /** True when [player] has marked this ship as the parent to bind their next children to (children optional). */
    fun isArmadaParentMarkedBy(player: Player): Boolean =
        ship?.let { ArmadaSelection.isSelected(player.uuid, it.id) } ?: false

    /**
     * "Armada Parent" checkbox. Ticking marks this ship as [player]'s parent; unticking clears the mark AND
     * releases every child it has picked up, so one click dissolves the armada from its lead ship.
     */
    fun toggleArmadaParent(player: Player) {
        val ship = ship ?: return
        val level = level as? ServerLevel ?: return
        if (isArmadaChild) {
            armadaFeedback(player, "This ship is an armada child -- untick Armada Child first.")
            return
        }

        if (isArmadaParent || isArmadaParentMarkedBy(player)) {
            // releaseFromArmada also drops the mark, so unticking at a parent someone ELSE marked doesn't
            // silently clear this player's mark on a different ship.
            val released = ArmadaShipControl.get(ship)?.childShipIds?.size ?: 0
            ArmadaBindings.releaseFromArmada(level, ship)
            armadaFeedback(
                player,
                if (released > 0) "Armada dissolved -- released $released ship(s)." else "Armada parent unmarked."
            )
            return
        }

        // Keep Active from the moment a ship is nominated to lead, before any child has bound: a parent that
        // falls out of simulation strands the formation, and the point of marking one is that ships are about to
        // be locked to it. ArmadaBindings.bindChild does the same for both ends of each bond.
        ship.settings.keepActive = true
        ArmadaSelection.select(player.uuid, ship.id)
        armadaFeedback(player, "Marked as armada parent. Tick Armada Child at another ship's helm to add it.")
    }

    /**
     * "Armada Child" checkbox. Ticking locks this ship into the parent [player] marked; unticking releases only
     * this ship, leaving the rest of the armada flying.
     */
    fun toggleArmadaChild(player: Player) {
        val ship = ship ?: return
        val level = level as? ServerLevel ?: return

        if (isArmadaChild) {
            ArmadaBindings.unbindChild(level, ship)
            armadaFeedback(player, "Released from the armada.")
            return
        }
        if (isArmadaParent || isArmadaParentMarkedBy(player)) {
            armadaFeedback(player, "This ship is the armada parent -- untick Armada Parent first.")
            return
        }

        val parentId = ArmadaSelection.get(player.uuid)
        if (parentId == null) {
            armadaFeedback(player, "No armada parent marked -- tick Armada Parent at the lead ship's helm first.")
            return
        }
        val parent = level.shipObjectWorld.loadedShips.getById(parentId)
        if (parent == null) {
            ArmadaSelection.forgetShip(parentId)
            armadaFeedback(player, "The marked parent ship isn't loaded -- get closer to it and try again.")
            return
        }

        val refusal = ArmadaBindings.bindChild(parent, ship)
        player.displayClientMessage(refusal ?: Component.literal("Bound into the armada."), false)
    }

    // Armada checkbox feedback goes to CHAT, not the action bar: the helm menu is open when these fire and the
    // HUD is hidden behind it, so an action-bar line would be gone before the player could read it. Chat keeps
    // the message in the log for when they close the menu.
    private fun armadaFeedback(player: Player, message: String) =
        player.displayClientMessage(Component.literal(message), false)
    // endregion

    // Keep-active (VS2 ShipSettings), toggled from the helm menu's "Keep Active?" checkbox -- equivalent to
    // `/vs set-keep-active <ship> <bool>` but usable by players without command access. Server-side only.
    val keepActive: Boolean get() = ship?.settings?.keepActive ?: false
    fun setKeepActive(value: Boolean) {
        ship?.let { it.settings.keepActive = value }
    }

    // Ship stats surfaced to the helm menu (synced to the client via DataSlots in ShipHelmScreenMenu).
    // Both are captured at assembly and persisted on the EurekaShipControl attachment, so a ship assembled
    // before this feature existed reads 0 until it is re-assembled.
    val assembledBlockCount: Int get() = control?.assembledBlocks ?: 0
    // (N05)(N15) Held to her hard cap (topSpeedReadout).
    val estimatedTopSpeed: Int get() = ceil(control?.topSpeedReadout() ?: 0.0).toInt()
    // Live ship mass (kg) for the helm menu's read-only "Ship's Weight" box; 0 when this helm has no ship yet.
    // Same source as /vs get-ship-weight (ship.inertiaData.mass), synced to the client via two DataSlots.
    val shipMass: Int get() = (ship?.inertiaData?.mass ?: 0.0).roundToInt()

    // What the hull's damage is costing, for the readout suffixes ("... | -X from Damage"). The speed cut
    // and the missing blocks are recomputed from the live counts so the menu is current the tick it opens;
    // the settle rate is the one the physics ACTUALLY applied last tick (damageSinkApplied), so a beached
    // boat honestly reads no loss -- it has nowhere lower to go. All zero on a sound ship, which is what
    // hides the suffixes. See ShipIntegrity.
    val damageSpeedLossPercent: Int get() = control?.let {
        ((1.0 - ShipIntegrity.speedMultiplier(ShipIntegrity.integrityPercent(it), it.pirateHelms > 0)) * 100).roundToInt()
    } ?: 0
    val damageSinkTenths: Int get() = ((control?.damageSinkApplied ?: 0.0) * 10).roundToInt()
    val damageBlocksLost: Int get() = control?.let {
        when {
            !it.blocksCounted -> 0
            // (0.1.4) The blocks counted as damage and not yet put back -- not every block missing, since a
            // captain's own peacetime mining is not damage. See ShipIntegrity.
            it.damageModel >= ShipIntegrity.DAMAGE_MODEL -> it.damageLostCount
            else -> (it.assembledBlocks - it.currentBlocks).coerceAtLeast(0)
        }
    } ?: 0

    // What category this vessel is steering by, for the helm's tab strip. Derived on the physics thread from
    // the ship's own floaters and balloons -- never chosen -- so this is a readout, not a setting. BOAT when
    // there is no ship yet, which is what the tab strip falls back to before assembly.
    val controlProfile: ControlProfile get() = control?.activeProfile ?: ControlProfile.BOAT
    // Whether this vessel has both floaters and balloons, i.e. its category can change under way.
    val isHybridVessel: Boolean get() = control?.isHybrid ?: false
    // Whether the whole vessel is under water. Detection only for now -- see EurekaShipControl.vesselSubmerged.
    val isSubmerged: Boolean get() = control?.vesselSubmerged ?: false
    // Whether the vessel dives (S15 box): a hull marked a submarine by her Submarine box, with a dry interior to
    // breathe in -- what makes the Submarine tab live and the sway note say she can dive. Any other dry hold keeps
    // her crew dry. Pooled for an armada's lead (EurekaShipControl.vesselDiveCapable): a plain lead dives with a
    // submarine child. A child's helm reads her own hull, since her lead publishes nothing to her.
    val hasPressureHull: Boolean
        get() {
            val curControl = control ?: return false
            return if (isArmadaChild) curControl.diveCapable else curControl.vesselDiveCapable
        }

    // Environment readouts for the per-category info boxes, in blocks; -1 = not known, drawn as "--".
    val seabedDistance: Int get() = control?.seabedDistance ?: -1
    val surfaceDistance: Int get() = control?.surfaceDistance ?: -1
    val groundDistance: Int get() = control?.groundDistance ?: -1
    val shoreDistance: Int get() = control?.shoreDistance ?: -1

    /**
     * (N19) What the helm menu's Flight Off box shows, for its data slot (ShipHelmScreenMenu.FLIGHT_BOX_TICKED,
     * FLIGHT_BOX_USABLE and FLIGHT_BOX_BALLOONS). On a ship her own lock: clickable to untick whenever it is ticked,
     * and to tick only with a balloon aboard the vessel and her on the water or the ground (EurekaShipControl
     * .flightLockReady), so ticking it never drops her. Before assembly the wheel's copy, grey: it is set on a ship,
     * and the wheel hands it to her next hull. A wheel in the hand has no block entity: grey and empty.
     * (N19/N20 review) And FLIGHT_BOX_WAITING: ticked but not holding yet (EurekaShipControl.flightLockHeld), as she is
     * not afloat or resting on the ground, so her flight is still hers.
     */
    val flightLockFlags: Int
        get() {
            val curControl = control ?: return if (flightLockCopy) ShipHelmScreenMenu.FLIGHT_BOX_TICKED else 0
            var flags = when {
                curControl.flightLock -> ShipHelmScreenMenu.FLIGHT_BOX_TICKED or ShipHelmScreenMenu.FLIGHT_BOX_USABLE
                curControl.flightLockReady -> ShipHelmScreenMenu.FLIGHT_BOX_USABLE
                else -> 0
            }
            if (curControl.flightLockBalloons) flags = flags or ShipHelmScreenMenu.FLIGHT_BOX_BALLOONS
            // (N19/N20 review) Ticked but not holding yet: she is not afloat or resting, so her flight is still hers.
            if (curControl.flightLock && !curControl.flightLockHeld && curControl.flightLockBalloons) {
                flags = flags or ShipHelmScreenMenu.FLIGHT_BOX_WAITING
            }
            return flags
        }

    /**
     * (N19) The Flight Off box, clicked: [wanted] is the state the player asked for, never a flip (the menu's
     * BUTTON_FLIGHT_LOCK_ON and BUTTON_FLIGHT_LOCK_OFF). Unticking always goes through; ticking only while the
     * physics says she may be (see [flightLockFlags]), checked again here since a click can be a tick stale.
     * (N19/N20 review) An armada child's untick gets here, so she can always clear her own box; her tick never does
     * (the menu's child lock).
     */
    fun clickFlightLock(wanted: Boolean) {
        val curControl = control ?: return
        if (wanted && !curControl.flightLockReady) return
        curControl.flightLock = wanted
        noteFlightLock(wanted)
    }

    // How far this ASSEMBLED ship's floaters and balloons already sit over what BuoyancyMath recommends for
    // its mass, as a percentage. This is the "now +N%" the Auto-Shipwright rows show, and the whole point of
    // showing it: a hull that flies well at +30% tells you what to type into the box next time you build one
    // like it. -1000 is the sentinel for "nothing to compare" (no ship, or no recommendation), which the
    // helm draws as "--"; it sits far outside any real reading and inside a DataSlot's 16 bits.
    val floaterFitPercent: Int get() {
        // (0.1.4) Against the floaters her measured waterline calls for (at least one, as the Auto-Shipwright fits), once
        // a 0.1.4 assembly has measured her blocks; before that, the old mass-only count.
        val volume = control?.floatVolume ?: -1.0
        return if (volume > 0.0) fitPercent((control?.floaters ?: 0) / 15) { mass ->
            maxOf(1, BuoyancyMath.floatersForVolume(mass, volume))
        } else fitPercent((control?.floaters ?: 0) / 15, BuoyancyMath::recommendedFloaters)
    }
    val balloonFitPercent: Int get() = fitPercent(
        control?.balloons ?: 0,
        BuoyancyMath::recommendedBalloons
    )

    private fun fitPercent(placed: Int, recommend: (Double) -> Int): Int {
        val mass = ship?.inertiaData?.mass ?: return FIT_PERCENT_NONE
        return BuoyancyMath.fitPercent(placed, recommend(mass))?.coerceIn(-999, 9999) ?: FIT_PERCENT_NONE
    }

    // Engine fuel-tank readout for the helm's "Engine Power: X%" box. engineCount == 0 -> no reading (the helm
    // shows "--" instead of 0%). Both resolve off the live EurekaShipControl (aggregated in onServerTick).
    val engineCount: Int get() = control?.engines ?: 0
    val enginePowerPercent: Int get() = control?.engineFuelPercent ?: 0

    // Helm-menu cruise control bridge (server-side). The menu routes its "Cruise Control" master, the three
    // Speed/Turn/Vertical arm checkboxes, and the manual value textboxes here; state getters feed the DataSlot
    // sync so the widgets reflect the live per-ship cruise. All no-ops when this helm isn't managing a ship.
    val cruising: Boolean get() = control?.isCruising ?: false
    val cruiseSpeedArmed: Boolean get() = control?.cruiseHorizontalArmed ?: false
    val cruiseTurnArmed: Boolean get() = control?.cruiseTurnArmed ?: false
    val cruiseVerticalArmed: Boolean get() = control?.cruiseVerticalArmed ?: false
    val cruiseSwayArmed: Boolean get() = control?.cruiseSwayArmed ?: false
    // Whether the ship is under her sway gate, or already swaying, which greys the helm's Sway row when not.
    val swayAllowed: Boolean get() = control?.swayAllowed ?: true
    // Thousandths of a unit (value * 1000) so the helm can show three decimals; the client divides by 1000.
    // A turn especially wants that third place -- a tenth of a degree per second is a visibly different
    // circle. Scaled this far the values outgrow the 16-bit DataSlot, so the menu splits each across two.
    val cruiseSpeedThousandths: Int get() = ((control?.cruiseSpeedMps() ?: 0.0) * 1000.0).roundToInt()
    val cruiseTurnThousandths: Int get() = ((control?.cruiseTurnDegPerSec() ?: 0.0) * 1000.0).roundToInt()
    val cruiseVerticalThousandths: Int get() = ((control?.cruiseVerticalMps() ?: 0.0) * 1000.0).roundToInt()
    val cruiseSwayThousandths: Int get() = ((control?.cruiseSwayMps() ?: 0.0) * 1000.0).roundToInt()
    // The forward a helm-menu cruise thrusts along when nobody is seated. A seated pilot's forward is
    // seat.direction.opposite (VSGamePackets), and the helm seat faces this block's HORIZONTAL_FACING, so the
    // matching seat direction is facing.opposite -- passed into the cruise bridge so a menu-activated cruise has
    // a real course (and moves on a typed speed/turn) even with no one at the wheel. Agrees with the C key.
    private val helmSeatDirection: Direction get() = blockState.getValue(HORIZONTAL_FACING).opposite

    fun setCruise(enable: Boolean) { control?.setCruiseFromMenu(enable, helmSeatDirection) }
    fun setCruiseAxis(axis: Int, armed: Boolean) { control?.setCruiseAxisArmed(axis, armed, helmSeatDirection) }
    fun setCruiseValue(axis: Int, value: Double) { control?.setCruiseValueMenu(axis, value, helmSeatDirection) }

    // The helm menu's Turn pop-up (server-side, read by the DataSlot sync): the four turn values this ship runs
    // on in display units -- top speed in tenths of a degree a second, the times in hundredths of a second --
    // and a bit for each one the ship has set for itself. -1 when this wheel has no ship to tune.
    val turnTopTenths: Int get() = control?.let { turnSlot(it.turnTopSpeedDeg() * 10.0) } ?: -1
    val turnHoldHundredths: Int get() = control?.let { turnSlot(it.turnHoldSeconds() * 100.0) } ?: -1
    val turnRampHundredths: Int get() = control?.let { turnSlot(it.turnRampSeconds() * 100.0) } ?: -1
    val turnCutoffHundredths: Int get() = control?.let { turnSlot(it.turnCutoffSeconds() * 100.0) } ?: -1
    val turnOwnFlags: Int get() = if (!manual) 0 else control?.turnTuning?.let { t ->
        (0 until TurnTuning.FIELDS).fold(0) { flags, field -> if (t.isSet(field)) flags or (1 shl field) else flags }
    } ?: 0

    // What one 16-bit DataSlot can carry. A ramp that never ends, on a category with no turnAcceleration,
    // is the top of the range, which the screen shows as "--".
    private fun turnSlot(scaled: Double): Int =
        if (scaled.isInfinite()) TurnTuning.SLOT_NEVER else scaled.roundToInt().coerceIn(0, TurnTuning.SLOT_NEVER)

    // The helm menu's Sway Handling pop-up, the same way: the gate and the top sway speed in hundredths of a m/s,
    // the two cuts in whole percent, and a bit for each value the ship has set for itself. -1 with no ship.
    val swayGateHundredths: Int get() = control?.let { swaySlot(it.swayGateMps() * 100.0) } ?: -1
    val swayTopHundredths: Int get() = control?.let { swaySlot(it.swayTopMps() * 100.0) } ?: -1
    val swayTurnCutPct: Int get() = control?.let { swaySlot(it.swayTurnCutPct()) } ?: -1
    val swaySpeedCutPct: Int get() = control?.let { swaySlot(it.swaySpeedCutPct()) } ?: -1
    val swayOwnFlags: Int get() = if (!manual) 0 else control?.swayTuning?.let { t ->
        (0 until SwayTuning.FIELDS).fold(0) { flags, field -> if (t.isSet(field)) flags or (1 shl field) else flags }
    } ?: 0

    private fun swaySlot(scaled: Double): Int = scaled.roundToInt().coerceIn(0, Short.MAX_VALUE.toInt())

    // (speed) The helm menu's Speed Handling pop-up, the same way: each of her six times in hundredths of a second, as
    // her SpeedLaw has them (her own, else her defaults), and a bit for each the ship has set for herself. -1 with no
    // ship.
    fun speedHundredths(field: Int): Int = control?.let { swaySlot(it.speedLawNow().get(field) * 100.0) } ?: -1
    val speedOwnFlags: Int get() = if (!manual) 0 else control?.speedTuning?.let { t ->
        (0 until SpeedTuning.FIELDS).fold(0) { flags, field -> if (t.isSet(field)) flags or (1 shl field) else flags }
    } ?: 0

    // (N36) The helm menu's Climb Handling and Dive Handling pop-ups, the same way: each of a set's five values in
    // hundredths of a m/s or a second, as she runs on it (her own, else her default: EurekaShipControl.climbShown and
    // diveShown), and a bit for each the ship has set for herself. -1 with no ship, or for a value not worked out yet.
    fun climbHundredths(field: Int): Int = control?.let { verticalSlot(it.climbShown(field)) } ?: -1
    fun climbOwnFlags(): Int = if (!manual) 0 else control?.let { verticalOwnFlags(it.climbTuning) } ?: 0
    fun diveHundredths(field: Int): Int = control?.let { verticalSlot(it.diveShown(field)) } ?: -1
    fun diveOwnFlags(): Int = if (!manual) 0 else control?.let { verticalOwnFlags(it.diveTuning) } ?: 0

    // A value the physics has not worked out yet (NaN) reads -1, as with no ship: nothing to show yet, so its box
    // stays blank, and a NaN top rate keeps the pop-up shut until the real one arrives (roundToInt throws on a NaN).
    private fun verticalSlot(value: Double): Int = if (value.isNaN()) -1 else swaySlot(value * 100.0)

    private fun verticalOwnFlags(t: VerticalTuning): Int = (0 until VerticalTuning.FIELDS).fold(0) { flags, field ->
        if (t.isSet(field)) flags or (1 shl field) else flags
    }

    // (0.1.4) Whether she handles by her own values. On Default and Dynamic they are kept but not used, so the pop-ups
    // show none of them as hers: every box reads what she actually runs on.
    private val manual: Boolean get() = control?.handlingMode == HandlingMode.MANUAL

    /**
     * (0.1.4) The helm's Handling control, packed for one DataSlot: bits 0-1 her HandlingMode, bit 2 whether it can be
     * changed here (not an armada child, not a pirate held to Dynamic), bits 3-4 the size Dynamic reads her as, bits
     * 5-11 her heft in percent. 0 with no ship.
     */
    val handlingSlot: Int get() {
        // No ship (an unassembled wheel): the mode this wheel carries into her next hull, shown but not usable here.
        val c = control ?: return HandlingMode.of(handlingModeCopy)?.ordinal
            ?: if (wheelHasOwnHandling()) HandlingMode.MANUAL.ordinal else HandlingMode.DEFAULT.ordinal
        var v = c.handlingMode.ordinal and 3
        val pirateHeld = c.pirateHelms > 0 && EurekaConfig.SERVER.pirateDynamicHandling
        if (!isArmadaChild && !pirateHeld) v = v or HANDLING_USABLE
        v = v or ((c.dynamic.sizeClass and 3) shl 3)
        v = v or ((c.dynamic.heft * 100.0).roundToInt().coerceIn(0, 100) shl 5)
        return v
    }

    /** (0.1.4) Whether this wheel carries any handling of her own, for a wheel that has never had a mode chosen. */
    private fun wheelHasOwnHandling(): Boolean =
        !turnTuningCopy.isDefault || !swayTuningCopy.isDefault || !speedTuningCopy.isDefault ||
            !climbTuningCopy.isDefault || !diveTuningCopy.isDefault

    /** (0.1.4) Her handling mode, chosen at this wheel. Not on an armada child (the menu locks it) or a pirate. */
    fun setHandlingMode(mode: HandlingMode) {
        val c = control ?: return
        val sLevel = level as? ServerLevel ?: return
        if (isArmadaChild || (c.pirateHelms > 0 && EurekaConfig.SERVER.pirateDynamicHandling)) return
        val ship = CrewStations.shipOf(sLevel, this) ?: return
        HandlingModes.set(sLevel, ship, c, mode)
    }

    /**
     * This wheel's copy of its ship's turn tuning -- see TurnTuning. Kept in step with the ship every tick
     * while the wheel is aboard, and saved with the wheel, which is what lets the tuning outlive the hull: a
     * disassembly, a bottle and a blueprint copy all carry the wheel's data across, and the wheel that
     * assembles the next hull hands it back (see assemble).
     */
    var turnTuningCopy: TurnTuning = TurnTuning.DEFAULT
        private set

    fun noteTurnTuning(tuning: TurnTuning) {
        if (tuning == turnTuningCopy) return
        turnTuningCopy = tuning
        setChanged()
    }

    /** This wheel's copy of its ship's sway tuning (SwayTuning), kept and carried exactly like [turnTuningCopy]. */
    var swayTuningCopy: SwayTuning = SwayTuning.DEFAULT
        private set

    fun noteSwayTuning(tuning: SwayTuning) {
        if (tuning == swayTuningCopy) return
        swayTuningCopy = tuning
        setChanged()
    }

    /**
     * (speed) This wheel's copy of its ship's speed tuning (SpeedTuning), kept and carried exactly like
     * [turnTuningCopy].
     */
    var speedTuningCopy: SpeedTuning = SpeedTuning.DEFAULT
        private set

    fun noteSpeedTuning(tuning: SpeedTuning) {
        if (tuning == speedTuningCopy) return
        speedTuningCopy = tuning
        setChanged()
    }

    /**
     * (N36) This wheel's copies of its ship's Climb Handling and Dive Handling (VerticalTuning, her climb and dive
     * sets), kept and carried exactly like [turnTuningCopy].
     */
    var climbTuningCopy: VerticalTuning = VerticalTuning.DEFAULT
        private set
    var diveTuningCopy: VerticalTuning = VerticalTuning.DEFAULT
        private set

    fun noteClimbTuning(tuning: VerticalTuning) {
        if (tuning == climbTuningCopy) return
        climbTuningCopy = tuning
        setChanged()
    }

    fun noteDiveTuning(tuning: VerticalTuning) {
        if (tuning == diveTuningCopy) return
        diveTuningCopy = tuning
        setChanged()
    }

    /**
     * (N19) This wheel's copy of her Flight Off box (EurekaShipControl.flightLock), kept and carried exactly like
     * [turnTuningCopy]: aboard it follows the ship every tick, and the wheel that assembles her next hull hands it
     * back, so a disassembly, a bottle or a blueprint keeps it (C8). Saved with the wheel, not carried on the item.
     */
    var flightLockCopy = false
        private set

    fun noteFlightLock(locked: Boolean) {
        if (locked == flightLockCopy) return
        flightLockCopy = locked
        setChanged()
    }

    /**
     * (0.1.4) This wheel's copy of her handling mode (EurekaShipControl.handlingModeRaw), kept and carried exactly like
     * [flightLockCopy]. -1 is a wheel nobody has chosen one on.
     */
    var handlingModeCopy = -1
        private set

    /**
     * (0.1.4) This wheel's copy of the balloons the Auto-Shipwright fitted aboard and the sails they replaced
     * (EurekaShipControl.fittedSails), as offsets in this wheel's own frame ([FittedSails.toWheel]), so a disassembly, a
     * bottle or a blueprint carries them and Fit Sails can put the sails back from any wheel aboard.
     */
    var fittedSailsCopy: List<FittedSails.Entry> = emptyList()
        private set
    private var fittedSailsMirrored = 0

    private fun noteFittedSails(control: EurekaShipControl) {
        if (control.fittedSailsVersion == fittedSailsMirrored) return
        fittedSailsMirrored = control.fittedSailsVersion
        val facing = blockState.getValue(HORIZONTAL_FACING)
        fittedSailsCopy = control.fittedSails().map { FittedSails.Entry(FittedSails.toWheel(it.pos, blockPos, facing), it.block) }
        setChanged()
    }

    /**
     * (0.1.4) Measure what her own blocks float her on again (BuoyancyMath.FloatPlan), off her blocks in the shipyard.
     * Skipped for a hull too big to read in one go; she keeps what she was measured at.
     */
    private fun remeasureFloat(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl, blocks: Int) {
        val box = ship.shipAABB ?: return
        // Every chunk she stands in loaded first, or a part still loading reads as air and the fragment's float would
        // stand until a tenth of her changed: not yet, then -- the next try comes round on its own.
        // The chunks VS2 holds for her (every block of hers lies in one); a column of her box outside them is empty.
        var ready = true
        ship.activeChunksSet.forEach { cx, cz -> if (!level.hasChunk(cx, cz)) ready = false }
        if (!ready) return
        control.floatBlocks = blocks
        val cells = (box.maxX() - box.minX() + 1).toLong() * (box.maxY() - box.minY() + 1) * (box.maxZ() - box.minZ() + 1)
        if (cells <= 0L || cells > FLOAT_REMEASURE_MAX_CELLS) return
        val positions = HashSet<BlockPos>()
        val pos = BlockPos.MutableBlockPos()
        for (x in box.minX()..box.maxX()) for (y in box.minY()..box.maxY()) for (z in box.minZ()..box.maxZ()) {
            pos.set(x, y, z)
            if (level.hasChunkAt(pos) && !level.getBlockState(pos).isAir) positions.add(pos.immutable())
        }
        val plan = BuoyancyMath.planFor(level, positions) ?: return
        control.floatVolume = plan.volume
        control.floodVolume = plan.floodVolume
    }

    /** (0.1.4) Whether her balloons were fitted by the Auto-Shipwright, so the helm's balloon box reads Fit Sails. */
    val fittedSailsShown: Boolean get() = control?.hasFittedSails ?: fittedSailsCopy.isNotEmpty()

    fun noteHandlingMode(raw: Int) {
        if (raw == handlingModeCopy) return
        handlingModeCopy = raw
        setChanged()
    }

    /**
     * (S15 box) This wheel's Submarine box. Before assembly it is the wheel's own setting, ticked and unticked from
     * the helm menu, and the assembly reads it: ticked, she is built a submarine if her pilot's space passes the
     * seal check (see [assemble]). Aboard, it follows the ship's own verdict (EurekaShipControl.submarine, true only
     * when she was built ticked) every tick, like [turnTuningCopy], so a disassembly, a bottle or a blueprint carries
     * it to the next hull. Saved with the wheel, not carried on the item.
     */
    var submarineMark = false
        private set

    fun noteSubmarineMark(mark: Boolean) {
        if (mark == submarineMark) return
        submarineMark = mark
        setChanged()
    }

    // (S15 box) The last seal-check refusal this wheel gave, and the game time it gave it: repeated rather than
    // searched again for SEAL_RECHECK_TICKS (see assemble). Not saved.
    private var sealRefusal: Component? = null
    private var sealRefusedAt = 0L

    // (S15 box) Refuse an assembly that failed the seal check: close the helm menu, then send the line to chat. The
    // menu's opaque panel covers most of chat at the default GUI scale, and the count of openings is what the player
    // needs to read. The close goes first, as for the crew book (ShipHelmScreenMenu.clickMenuButton), so the screen
    // is gone when the line arrives.
    private fun refuseSeal(player: Player, refusal: Component) {
        (player as? ServerPlayer)?.closeContainer()
        player.displayClientMessage(refusal, false)
    }

    /**
     * (S15 box) What the helm menu's Submarine box shows, for its data slot (ShipHelmScreenMenu.SUB_BOX_TICKED and
     * SUB_BOX_USABLE). Before assembly the wheel's own setting, free to change. On a ship her own mark, ticked for a
     * submarine and unticked for a plain boat, and locked either way: it is set before assembly, and changing it
     * means disassembling her and reassembling her. An armada lead's box shows her own mark, though her formation
     * dives if any ship of it is a submarine (see [hasPressureHull]). A wheel in the hand has no block entity, so
     * its box is greyed and empty.
     */
    val submarineBoxFlags: Int
        get() {
            val curShip = ship
            if (curShip == null) {
                val ticked = if (submarineMark) ShipHelmScreenMenu.SUB_BOX_TICKED else 0
                return ShipHelmScreenMenu.SUB_BOX_USABLE or ticked
            }
            val marked = curShip.getAttachment(EurekaShipControl::class.java)?.submarineMarked ?: false
            return if (marked) ShipHelmScreenMenu.SUB_BOX_TICKED else 0
        }

    /**
     * (S15 box) The Submarine box, clicked: [wanted] is the state the player asked for, never a flip, so two clicks
     * at once, or a click on a box the server has not yet redrawn, land where they were meant to (the menu's
     * BUTTON_SUBMARINE_ON and BUTTON_SUBMARINE_OFF). Only a wheel not yet assembled takes it. On a ship the box is
     * locked (see [submarineBoxFlags]), so a click there, which only a modified client could send, is ignored.
     */
    fun clickSubmarineBox(wanted: Boolean) {
        if (ship != null) return
        noteSubmarineMark(wanted)
    }

    /**
     * The articles kept at this wheel: who is signed on, and who signed them.
     *
     * Held by the BLOCK ENTITY on purpose. Breaking the helm takes the block entity with it and the roster is
     * simply gone -- no listener, no cleanup pass, no chance of a list outliving the thing it described. That
     * is the behaviour, not a side effect of it: tear out the wheel and the crew has to be picked again.
     *
     * It survives assembly and disassembly for the same structural reason. Both directions RELOCATE blocks
     * rather than break and re-place them, carrying block-entity data across exactly as a chest carries its
     * contents, so a crew signed on at a dock is still signed on once the ship is built.
     *
     * Only the ship's PRIMARY helm's copy is ever read -- see [isCrewStation].
     */
    val crew = CrewRoster()

    /**
     * Which crew this wheel calls, one per captain.
     *
     * The durable half of the crew feature, and what replaced the old name key. A crew is a minted id now (see
     * [CrewLedger]) and this is where a wheel says which one it wants -- so renaming the wheel, on an anvil or
     * anywhere else, no longer moves anybody. The name became a label; this is the address.
     *
     * PER CAPTAIN, because a wheel is not one player's. Two captains can crew the same ship from the same
     * articles, each against their own berths, and each has to be able to say which of THEIR crews answers
     * here. It is also what makes a stolen wheel harmless: it arrives carrying its old owner's binding and
     * nothing at all under the new holder's name, so it assembles a ship and musters nobody.
     *
     * Rides the item in `custom_data`, so mining a wheel and re-placing it keeps every binding on it.
     */
    private val crewBindings = LinkedHashMap<UUID, UUID>()

    /** The crew [captain] has bound to this wheel, or null if they have never chosen one here. */
    fun boundCrew(captain: UUID): UUID? = crewBindings[captain]

    /** Every binding on this wheel. A COPY: assembly rewrites the original while callers are reading it. */
    fun crewBindings(): Map<UUID, UUID> = LinkedHashMap(crewBindings)

    /** Point [captain]'s berth at crew [crew] on this wheel, or clear it with null. */
    fun bindCrew(captain: UUID, crew: UUID?) {
        if (crewBindings[captain] == crew) return
        if (crew == null) crewBindings.remove(captain) else crewBindings[captain] = crew
        setChanged()
        level?.let { it.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_ALL) }
    }

    /** Replace every binding at once, for the paths that rebuild a wheel rather than edit one. */
    private fun loadCrewBindings(bindings: Map<UUID, UUID>) {
        crewBindings.clear()
        crewBindings.putAll(bindings)
    }

    /**
     * The crew each captain has PICKED in the helm menu but has not yet called.
     *
     * Neither persisted nor carried on the item, and both on purpose: a selection is a half-finished thought,
     * and the durable answer is [crewBindings], written only when the crew actually comes aboard. What makes
     * the difference matter is the fare -- picking a crew costs nothing, calling one that is not already
     * yours costs a pearl a head, and the two fields are how that question is asked.
     *
     * Kept on the BLOCK rather than in the menu because Assemble is a container button, not a payload, and
     * has no room to carry a crew id of its own -- so the dropdown writes here and the button reads it.
     */
    private val crewSelection = HashMap<UUID, UUID>()

    /** What [captain] has picked at this wheel, or null if they have picked nothing. */
    fun selectedCrew(captain: UUID): UUID? = crewSelection[captain]

    /** Pick a crew at this wheel for [captain], or clear the pick with null. Nothing is called or charged. */
    fun selectCrew(captain: UUID, crew: UUID?) {
        if (crew == null) crewSelection.remove(captain) else crewSelection[captain] = crew
    }

    /**
     * Whether this is the wheel a ship's articles are kept at.
     *
     * A ship can carry up to three helms (0.1.4, HelmCap) and all of them steer, but exactly one holds the crew, so adding
     * wheels can never add berths. Claimed by the helm that assembles the ship, which makes "the first one" the
     * simple rule the feature was asked for. If that helm is destroyed the ship has no crew station at all
     * until someone aims at another wheel and presses the crew key, which is the moment the articles are
     * rewritten -- see `CrewStations`.
     */
    var isCrewStation = false

    /**
     * The name written on this wheel, or null while it is still blank.
     *
     * This is the ship's identity, not a label on a block. The wheel that orders an assembly is the MASTER:
     * the hull takes this name (or, if the wheel is blank, adopts vs-core's generated one as its real name),
     * every OTHER wheel aboard is wiped so the terminals stay interchangeable, and disassembly stamps the
     * master's name back onto all of them -- every wheel mined off a named ship carries her name.
     *
     * Stored as vanilla's own `CustomName`, deliberately NOT under a `vs_eureka:` prefix like the roster
     * beside it. That key is a contract with three pieces of vanilla we want for free: the implicit-component
     * round trip below, the `copy_custom_name` in the helm loot tables, and the anvil. Namespacing it would
     * mean re-implementing all three by hand.
     */
    var helmName: Component? = null
        private set

    /**
     * Write (or erase, with null) the name on this wheel.
     *
     * Marks dirty AND pushes a block update, because the name has to reach the client: it is drawn in the helm
     * menu, and unlike everything else on this block entity there is no menu slot carrying it. Blank and
     * whitespace-only are both stored as null, so "is this wheel named?" is one null check everywhere else.
     */
    fun setHelmName(name: Component?) {
        helmName = name?.takeIf { it.string.isNotBlank() }
        setChanged()
        level?.let { it.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_ALL) }
    }

    /**
     * LEGACY: the slug a pre-rework wheel was keeping under the old Keep Name feature, or null.
     *
     * Read-only input now. On load it is PROMOTED into [helmName] (un-dashed) when the wheel has no name of
     * its own, and never written again -- since the master-helm rework the wheel's name IS the memory,
     * stamped onto every wheel at disassembly. Kept as the assembly-time fallback too, belt and braces for
     * a wheel that somehow reaches assembly unpromoted.
     */
    var rememberedShipName: String? = null
        private set

    /**
     * The name of the ship this wheel is currently part of, as the CLIENT should display it.
     *
     * `Ship.slug` cannot be read on the client and trusted: VS2 tells a client a ship's name when the ship
     * loads and does not push later changes, so a renamed ship keeps its old name on every client until
     * something reloads it. The helm menu appeared to work only because it echoes what the player typed --
     * a name set by anything else (an assembly, another player's `/vs rename`) showed the stale one.
     *
     * So the wheel carries it. This block entity already syncs to clients, so the name rides along with
     * everything else and the menu has a value it can trust. Refreshed on the same slow stagger as the
     * environment probes; a name that takes a second to appear is not a name anyone is watching change.
     */
    var shipSlug: String? = null

    // Hulls filled before the pressure-hull flag existed (or by the /armada subair command) carry sub air the
    // flag knows nothing about. Read it off the blocks once per session, from the tick below.
    private var pressureHullChecked = false
        private set

    // The anchor counts get the same once-a-session read. Before AnchorBlock.onPlace told a redstone toggle from a
    // placement, every toggle counted one more anchor and nothing ever took a powered one back off, so a hull whose
    // anchor had been powered once stayed held after it was let go -- and was saved that way. See recountAnchors.
    private var anchorsRecounted = false

    /**
     * The durable name Ship Bottles know this wheel by, or null until one is marked here.
     *
     * A bottle cannot remember its ship by anything the ship has: capture DELETES the ship -- id, chunk
     * claim, shipyard address all die -- and release mints a new one of each. What survives the cycle is
     * this block entity's NBT, riding the bottle's template exactly as the ship's name does. So the wheel
     * carries the identity, every bottle marked here shares it, and [BottleBindings] (fed from [tick])
     * answers where the wheel is now. Minted lazily by [mintBottleBinding] so the overwhelming majority of
     * wheels -- never bottled -- carry nothing.
     */
    var bottleBinding: UUID? = null
        private set

    /**
     * Which shipped hull design this pirate wheel belongs to ("pirate/sloop"), or null on every honest
     * wheel. Written once by the authoring command and baked into the template, so a generated ship knows
     * its own design -- which is what the crew respawn and the 30-minute site regeneration select by.
     */
    var pirateTemplate: String? = null

    /**
     * The ship's crew complement as full entity snapshots, taken at authoring time. This is the DESIGN of
     * the crew -- who stands on this hull when it is whole -- not the live roster; the pirate manager
     * restores from these (fresh UUIDs) whenever the complement must come back.
     */
    var pirateCrew: List<CompoundTag> = emptyList()

    /** The LIVE crew: entity UUIDs the pirate manager spawned or adopted for this one placed ship. */
    var pirateCrewUuids: List<UUID> = emptyList()

    /**
     * The spawn site this wheel was adopted into, as a packed BlockPos, or null before first adoption.
     * Null is load-bearing: it is what makes the manager's adoption idempotent.
     */
    var pirateBerth: Long? = null

    /**
     * Shut this wheel's menu on everyone reading it, because the wheel is about to stop being here.
     *
     * Assembling and disassembling both RELOCATE the helm -- into the shipyard and back -- and a relocation
     * builds a new block entity at the destination and discards this one. An open menu holds a hard
     * reference to the object it was opened on, so from that moment it is reading a ghost: every readout
     * freezes at whatever the discarded copy last held, and a checkbox reads its constructor default rather
     * than the wheel's real setting. That is not a stale number, it is a menu quietly telling lies -- it
     * cost an afternoon chasing a settings checkbox that appeared to tick itself back on when the setting
     * had in fact been saved correctly all along.
     *
     * Re-resolving by position instead would not save it: the wheel does not merely change object, it
     * changes ADDRESS, out of the world and into the shipyard. There is nothing at the old position to look
     * up. Closing is the honest answer, and it is what a player does by reflex anyway.
     *
     * Everyone, not just whoever pressed the button -- a second player reading the same wheel is looking at
     * the same ghost.
     */
    private fun closeMenusOnThisHelm() {
        val server = (level as? ServerLevel)?.server ?: return
        for (viewer in server.playerList.players) {
            val menu = viewer.containerMenu
            if (menu is ShipHelmScreenMenu && menu.viewsHelm(this)) viewer.closeContainer()
        }
    }

    /** This wheel's bottle identity, minting one the first time a bottle is marked here. */
    fun mintBottleBinding(): UUID {
        bottleBinding?.let { return it }
        val minted = UUID.randomUUID()
        bottleBinding = minted
        setChanged()
        return minted
    }

    /**
     * Blank this wheel's identity, for an assembly it did not order.
     *
     * The legacy remembered slug goes with the name, deliberately: the load-time promotion in
     * [loadAdditional] would otherwise resurrect the very name the wipe just took off, the next time the
     * chunk reloaded. Internal to the master-helm arrangement -- everything else goes through [setHelmName].
     */
    internal fun wipeIdentityForAssembly() {
        rememberedShipName = null
        setHelmName(null)
    }

    /**
     * Push the menu-readout slug NOW rather than waiting for [tick]'s slow stagger to notice.
     *
     * A rename used to leave every wheel's copy stale for up to a second -- worse, the block update its own
     * name-write sent carried the OLD slug, actively re-teaching every client the wrong name. See
     * `HelmNames.renameShip` and the assembly master loop, the callers.
     */
    internal fun noteShipSlug(slug: String?) {
        if (shipSlug == slug) return
        shipSlug = slug
        setChanged()
        level?.let { it.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_ALL) }
    }

    override fun getName(): Component = helmName ?: blockState.block.name

    override fun getCustomName(): Component? = helmName

    /**
     * Carries the name across the block/item boundary in both directions.
     *
     * [applyImplicitComponents] runs when a named helm is PLACED, reading the stack's `custom_name`;
     * [collectImplicitComponents] runs when one is picked up. Between them and the `copy_custom_name` in the
     * loot tables, a wheel can be mined, stacked, renamed on an anvil and re-placed without a line of code in
     * the block class. This is the same mechanism a shulker box uses.
     */
    override fun applyImplicitComponents(componentGetter: DataComponentGetter) {
        super.applyImplicitComponents(componentGetter)
        helmName = componentGetter.get(DataComponents.CUSTOM_NAME)

        // The remembered ship name has no vanilla component of its own, so it travels in custom_data. Read
        // defensively: this component belongs to everybody, and a stack that has been through another mod's
        // hands may carry anything at all under keys that are not ours.
        val custom = componentGetter.get(DataComponents.CUSTOM_DATA)
        if (custom != null) {
            val tag = custom.copyTag()
            rememberedShipName = tag.getString(REMEMBERED_SHIP_KEY).orElse(null)?.takeIf { it.isNotEmpty() }
            // The crew bindings ride here too, and this is the line that makes an ANVIL rename harmless: the
            // anvil rewrites `custom_name` and touches nothing else, so a wheel renamed from White Pearl to
            // Black Pearl comes back pointing at exactly the crew it left with.
            loadCrewBindings(
                decodeCrewBindings(
                    tag.getList(CREW_BINDINGS_KEY).orElse(ListTag())
                        .mapNotNull { (it as? StringTag)?.asString()?.orElse(null) }
                )
            )
        }
        // Promote a legacy Keep Name wheel the moment it lands: pre-rework items carry a remembered slug and
        // often no custom_name. The wheel's own name is the one identity now, so the memory becomes the name.
        if (helmName == null) rememberedShipName?.let { helmName = Component.literal(it.replace('-', ' ')) }
        // ...unless it just landed on an ASSEMBLED ship, in which case it arrives as a blank terminal,
        // whatever its item said. While she sails there is ONE identity and it is the ship's: a name carried
        // aboard would title this wheel's menu with some other ship for as long as she stayed assembled --
        // assembly wipes the siblings it FINDS, and a wheel placed afterwards must not slip past that rule.
        // Disassembly stamps the real name onto every wheel, this one included. The crew bindings stay,
        // because a wheel's crew was never its name. The readout slug is seeded in the same breath, so the
        // menu answers correctly on the very first open rather than after the first sample tick.
        (level as? ServerLevel)?.let { sLevel ->
            sLevel.getLoadedShipManagingPos(blockPos)?.let { aboard ->
                rememberedShipName = null
                helmName = null
                shipSlug = aboard.slug
                setChanged()
                sLevel.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_ALL)
            }
        }
    }

    override fun collectImplicitComponents(components: DataComponentMap.Builder) {
        super.collectImplicitComponents(components)
        components.set(DataComponents.CUSTOM_NAME, helmName)

        // Only written when there is something to say. A wheel with no crew bindings -- which is most of them
        // -- puts no custom_data on the item at all, so an ordinary helm stacks with every other ordinary
        // helm instead of splitting into singletons. The legacy remembered slug is deliberately NOT carried
        // out: it was promoted into the name on the way in, and the name rides `custom_name` above.
        if (crewBindings.isNotEmpty()) {
            val tag = CompoundTag()
            val list = ListTag()
            for (entry in encodeCrewBindings(crewBindings)) list.add(StringTag.valueOf(entry))
            tag.put(CREW_BINDINGS_KEY, list)
            components.set(DataComponents.CUSTOM_DATA, CustomData.of(tag))
        }
    }

    /** Stops the name being written twice -- once as a component, once as raw block-entity NBT on the stack. */
    override fun removeComponentsFromTag(output: ValueOutput) {
        output.discard("CustomName")
    }

    /**
     * Sends this wheel's saved data to clients that can see it.
     *
     * The helm menu has to draw the name, and a container menu cannot carry one -- its sync slots are ints.
     * So the name rides the ordinary block-entity update instead, which is also what makes it correct after a
     * chunk reload rather than only right after someone typed it.
     *
     * [saveCustomOnly] sends the roster along with it. That is a few dozen bytes on a block nobody updates in
     * a hot loop, and the alternative is a hand-built tag that has to be kept in step with [saveAdditional]
     * every time a field is added -- a bug waiting on the next feature, to save nothing worth saving.
     */
    // (0.1.4) Less the fitted-sails record: the client never reads it, and on a big airship it would run past the chunk
    // packet's per-tag limit. Saves, templates and relocation go through the full save, so it still travels with her.
    override fun getUpdateTag(registries: HolderLookup.Provider): CompoundTag =
        saveCustomOnly(registries).also { it.remove(FITTED_SAILS_KEY) }

    override fun getUpdatePacket(): Packet<ClientGamePacketListener>? = ClientboundBlockEntityDataPacket.create(this)

    /**
     * Persisted alongside the roster so a reload cannot leave a ship with two crew stations or none.
     *
     * `super` first in both, then our own keys; the roster is stored under a namespaced name because block
     * entity NBT is a flat shared namespace and "Crew" is exactly the sort of key another mod would also pick.
     */
    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.storeNullable("CustomName", ComponentSerialization.CODEC, helmName)
        if (!crew.isEmpty) output.store("vs_eureka:crew", CrewRoster.CODEC, crew.entries())
        if (isCrewStation) output.putBoolean("vs_eureka:crew_station", true)
        // The legacy remembered slug is read but never written back: the load below promotes it into the
        // wheel's own name, and saving it again would be a second copy of the name waiting to drift.
        // Written for the sync rather than for the save -- getUpdateTag is saveCustomOnly, so this is how the
        // client learns the ship's name at all. Harmless on disk; re-derived from the ship on the next tick.
        shipSlug?.let { output.putString(SHIP_SLUG_KEY, it) }
        // As a string rather than an int array: ShipTemplate.stripShipName edits this tag as raw NBT in a
        // template palette, and a string key can be removed there without agreeing on an encoding.
        bottleBinding?.let { output.putString(BOTTLE_BINDING_KEY, it.toString()) }
        if (!turnTuningCopy.isDefault) output.store(TURN_TUNING_KEY, Codec.DOUBLE.listOf(), turnTuningCopy.toList())
        if (!swayTuningCopy.isDefault) output.store(SWAY_TUNING_KEY, Codec.DOUBLE.listOf(), swayTuningCopy.toList())
        // (speed) Only when not default, like the two above.
        if (!speedTuningCopy.isDefault) {
            output.store(SPEED_TUNING_KEY, Codec.DOUBLE.listOf(), speedTuningCopy.toList())
        }
        // (N36) And her Climb and Dive Handling, the same way.
        if (!climbTuningCopy.isDefault) {
            output.store(CLIMB_TUNING_KEY, Codec.DOUBLE.listOf(), climbTuningCopy.toList())
        }
        if (!diveTuningCopy.isDefault) {
            output.store(DIVE_TUNING_KEY, Codec.DOUBLE.listOf(), diveTuningCopy.toList())
        }
        if (flightLockCopy) output.putBoolean(FLIGHT_LOCK_KEY, true)
        if (handlingModeCopy >= 0) output.putInt(HANDLING_MODE_KEY, handlingModeCopy)
        if (fittedSailsCopy.isNotEmpty()) output.store(FITTED_SAILS_KEY, Codec.STRING.listOf(), FittedSails.encode(fittedSailsCopy))
        if (submarineMark) output.putBoolean(SUBMARINE_KEY, true)
        // Written only when there is a binding, so an ordinary wheel leaves no trace -- which is also what
        // keeps unbound helms stacking with each other on the item side.
        if (crewBindings.isNotEmpty()) {
            output.store(CREW_BINDINGS_KEY, Codec.STRING.listOf(), encodeCrewBindings(crewBindings))
        }
        // The pirate papers. UUIDs as strings for the same strip-as-raw-NBT reason as the binding above.
        pirateTemplate?.let { output.putString(PIRATE_TEMPLATE_KEY, it) }
        if (pirateCrew.isNotEmpty()) output.store(PIRATE_CREW_KEY, CompoundTag.CODEC.listOf(), pirateCrew)
        if (pirateCrewUuids.isNotEmpty()) {
            output.store(PIRATE_CREW_UUIDS_KEY, Codec.STRING.listOf(), pirateCrewUuids.map { it.toString() })
        }
        pirateBerth?.let { output.putLong(PIRATE_BERTH_KEY, it) }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        helmName = BlockEntity.parseCustomNameSafe(input, "CustomName")
        crew.replaceAll(input.read("vs_eureka:crew", CrewRoster.CODEC).orElse(emptyList()))
        isCrewStation = input.getBooleanOr("vs_eureka:crew_station", false)
        rememberedShipName = input.getString(REMEMBERED_SHIP_KEY).orElse(null)?.takeIf { it.isNotEmpty() }
        // Promote a legacy Keep Name wheel the moment it loads: pre-rework saves carry a remembered slug and
        // often no CustomName. The wheel's own name is the one identity now, so the memory becomes the name.
        if (helmName == null) rememberedShipName?.let { helmName = Component.literal(it.replace('-', ' ')) }
        shipSlug = input.getString(SHIP_SLUG_KEY).orElse(null)?.takeIf { it.isNotEmpty() }
        bottleBinding = input.getString(BOTTLE_BINDING_KEY).orElse(null)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        turnTuningCopy = TurnTuning.fromList(input.read(TURN_TUNING_KEY, Codec.DOUBLE.listOf()).orElse(emptyList()))
        swayTuningCopy = SwayTuning.fromList(input.read(SWAY_TUNING_KEY, Codec.DOUBLE.listOf()).orElse(emptyList()))
        speedTuningCopy =
            SpeedTuning.fromList(input.read(SPEED_TUNING_KEY, Codec.DOUBLE.listOf()).orElse(emptyList()))
        climbTuningCopy =
            VerticalTuning.fromList(input.read(CLIMB_TUNING_KEY, Codec.DOUBLE.listOf()).orElse(emptyList()))
        diveTuningCopy =
            VerticalTuning.fromList(input.read(DIVE_TUNING_KEY, Codec.DOUBLE.listOf()).orElse(emptyList()))
        flightLockCopy = input.getBooleanOr(FLIGHT_LOCK_KEY, false)
        handlingModeCopy = input.getIntOr(HANDLING_MODE_KEY, -1)
        fittedSailsCopy = FittedSails.decode(input.read(FITTED_SAILS_KEY, Codec.STRING.listOf()).orElse(emptyList()))
        submarineMark = input.getBooleanOr(SUBMARINE_KEY, false)
        loadCrewBindings(decodeCrewBindings(input.read(CREW_BINDINGS_KEY, Codec.STRING.listOf()).orElse(emptyList())))
        pirateTemplate = input.getString(PIRATE_TEMPLATE_KEY).orElse(null)?.takeIf { it.isNotEmpty() }
        pirateCrew = input.read(PIRATE_CREW_KEY, CompoundTag.CODEC.listOf()).orElse(emptyList())
        pirateCrewUuids = input.read(PIRATE_CREW_UUIDS_KEY, Codec.STRING.listOf()).orElse(emptyList())
            .mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
        pirateBerth = input.read(PIRATE_BERTH_KEY, Codec.LONG).orElse(null)
    }

    private val seats = mutableListOf<ShipMountingEntity>()
    val assembled get() = ship != null
    val aligning get() = control?.aligning ?: false
    private var shouldDisassembleWhenPossible = false
    private var orphanScanCooldown = 0

    /**
     * This wheel's "n of total" on its own hull, packed through [org.valkyrienskies.eureka.ship.ShipBearing.packNumber]; 0 when it is not
     * on a ship. Stamped in [createMenu] rather than recomputed per broadcast -- the menu's data slots are
     * read every sync, and a hull walk at that rate to keep a label current would be indefensible for a
     * number that only moves when a wheel is added or removed.
     */
    var fittingNumber = 0
        private set

    override fun createMenu(id: Int, playerInventory: Inventory, player: Player): AbstractContainerMenu {
        // Stamp this wheel's number just before the menu syncs it; see [fittingNumber].
        val level = this.level
        if (level is ServerLevel) {
            val ship = level.getLoadedShipManagingPos(blockPos) as? LoadedServerShip
            fittingNumber = ship?.let { CrewStations.numberAt(level, it, blockPos) } ?: 0
        }
        return ShipHelmScreenMenu(id, playerInventory, this)
    }

    /**
     * The menu title. A named wheel puts its own name up there, so you can tell at a glance which of a big
     * ship's helms you opened; a blank one keeps the generic title it always had.
     *
     * Resolves the [MenuProvider] / [Nameable] clash explicitly -- both declare `getDisplayName`, one abstract
     * and one defaulted -- which is why this override has to exist rather than being inherited.
     */
    override fun getDisplayName(): Component = helmName ?: Component.translatable("gui.vs_eureka.ship_helm")

    // Needs to get called server-side
    fun spawnSeat(blockPos: BlockPos, state: BlockState, level: ServerLevel): ShipMountingEntity {
        val newPos = blockPos.relative(state.getValue(HorizontalDirectionalBlock.FACING))
        val newState = level.getBlockState(newPos)
        val newShape = newState.getShape(level, newPos)
        val newBlock = newState.block
        var height = 0.5
        if (!newState.isAir) {
            height = if (
                newBlock is StairBlock &&
                (!newState.hasProperty(StairBlock.HALF) || newState.getValue(StairBlock.HALF) == Half.BOTTOM)
            )
                0.5 // Valid StairBlock
            else
                newShape.max(Axis.Y)
        }
        // Standing-helmsman foot leveling: the rider stands centred on the block in front of the
        // helm, so their feet rest on that block's floor (newPos.below()). If that floor sits
        // lower than the block the helm is placed on -- e.g. a bottom slab against a full-block
        // deck -- drop the seat by the difference so the feet meet the lower floor instead of
        // hovering. Capped at half a block; a flush floor, or a gap with nothing solid to stand
        // on, leaves the rider at the normal deck height.
        val deckTopY = floorTopWorldY(level, blockPos.below())
        val frontFloorTopY = floorTopWorldY(level, newPos.below())
        val standDrop = if (deckTopY != null && frontFloorTopY != null)
            (deckTopY - frontFloorTopY).coerceIn(0.0, 0.5)
        else
            0.0

        val entity = ValkyrienSkiesMod.SHIP_MOUNTING_ENTITY_TYPE.create(level, EntitySpawnReason.MOB_SUMMONED)!!.apply {
            val seatEntityPos: Vector3dc = Vector3d(newPos.x + .5, (newPos.y - .5) + height - standDrop, newPos.z + .5)
            snapTo(seatEntityPos.x(), seatEntityPos.y(), seatEntityPos.z(), yRot, xRot)

            lookAt(
                EntityAnchorArgument.Anchor.EYES,
                state.getValue(HORIZONTAL_FACING).unitVec3i.toDoubles().add(position())
            )

            isController = true
        }

        level.addFreshEntityWithPassengers(entity)
        return entity
    }

    // World-space Y of the top surface of the block at [pos], or null if there is nothing solid
    // there to stand on (air / empty shape). Used to level the standing helmsman onto the floor
    // in front of the helm.
    private fun floorTopWorldY(level: ServerLevel, pos: BlockPos): Double? {
        val state = level.getBlockState(pos)
        if (state.isAir) return null
        val shape = state.getShape(level, pos)
        if (shape.isEmpty) return null
        return pos.y + shape.max(Axis.Y)
    }

    // Water contact and full submersion, sampled across a coarse grid of the hull's world FOOTPRINT at one Y.
    // [any] = true asks "is any of it in water" (the keel test); false asks "is all of it in water" (the
    // submersion test). Game-thread only -- it touches the world.
    //
    // This is what lets the waterline hold, and a hybrid's category, work on ANY body of water: VS2's
    // liquidOverlap only sees the dimension's flat sea-level plane, so it reads 0 for rivers, lakes and
    // man-made water away from that height.
    //
    // It samples the WORLD at the ship's world position. A ship's own blocks live in the shipyard, not there,
    // so water assembled INTO the hull is invisible here by construction -- an airship carrying a pool can
    // never read as touching water.
    private fun sampleWaterAt(level: ServerLevel, ship: LoadedServerShip, y: Int, any: Boolean): Boolean {
        val aabb = ship.worldAABB
        val minX = floor(aabb.minX()).toInt()
        val maxX = floor(aabb.maxX()).toInt()
        val minZ = floor(aabb.minZ()).toInt()
        val maxZ = floor(aabb.maxZ()).toInt()
        // Coarse grid (~6x6 max) so a large hull doesn't cost a full-footprint scan every tick.
        val stepX = max(1, (maxX - minX) / 5)
        val stepZ = max(1, (maxZ - minZ) / 5)
        val pos = BlockPos.MutableBlockPos()
        var x = minX
        while (x <= maxX) {
            var z = minZ
            while (z <= maxZ) {
                pos.set(x, y, z)
                val water = level.hasChunkAt(pos) && level.getFluidState(pos).`is`(FluidTags.WATER)
                if (any && water) return true
                if (!any && !water) return false
                z += stepZ
            }
            x += stepX
        }
        return !any
    }

    // (N19/N20 review) Whether her keel is wet at the centre of her world footprint, the column sampleKeelDepth reads:
    // the keel cell there is water, not falling, and its water comes up past her keel. The Flight Off box's proof that
    // she is afloat, where a wet cell anywhere in her AABB's keel row can be a waterfall or a shore beside her, and
    // falling water (a waterfall through her centre) holds nothing up. Game thread.
    private fun sampleKeelCentreWet(level: ServerLevel, ship: LoadedServerShip): Boolean {
        val aabb = ship.worldAABB
        val pos = BlockPos(
            floor((aabb.minX() + aabb.maxX()) * 0.5).toInt(),
            floor(aabb.minY()).toInt(),
            floor((aabb.minZ() + aabb.maxZ()) * 0.5).toInt()
        )
        if (!level.hasChunkAt(pos)) return false
        val fluid = level.getFluidState(pos)
        val falling = fluid.hasProperty(BlockStateProperties.FALLING) && fluid.getValue(BlockStateProperties.FALLING)
        if (falling) return false
        return fluid.`is`(FluidTags.WATER) && pos.y + fluid.getHeight(level, pos).toDouble() > aabb.minY()
    }

    // (N20) How deep her keel sits under the water's surface, in blocks, at the centre of her world footprint: from
    // her keel row up through the water there, to the top of the highest water block (its own height, 8/9 for still
    // water), less her keel's height. -1 when the keel cell there is not water (a dry spot under her, such as the
    // bubble an assembly can leave) or its chunk is not loaded. Never below 0. Game thread only.
    private fun sampleKeelDepth(level: ServerLevel, ship: LoadedServerShip): Double {
        val aabb = ship.worldAABB
        val cx = floor((aabb.minX() + aabb.maxX()) * 0.5).toInt()
        val cz = floor((aabb.minZ() + aabb.maxZ()) * 0.5).toInt()
        val keelY = floor(aabb.minY()).toInt()
        val pos = BlockPos.MutableBlockPos()
        var surface = Double.NaN
        var d = 0
        while (d < VERTICAL_PROBE_LIMIT) {
            pos.set(cx, keelY + d, cz)
            if (!level.hasChunkAt(pos)) return -1.0
            val fluid = level.getFluidState(pos)
            if (!fluid.`is`(FluidTags.WATER)) break
            surface = pos.y + fluid.getHeight(level, pos).toDouble()
            d++
        }
        return if (surface.isNaN()) -1.0 else (surface - aabb.minY()).coerceAtLeast(0.0)
    }

    // How far down from [fromY] the water goes before something that is not water stops it: the depth of
    // water under the keel. -1 when the keel is not in water at all, or the floor is further than the cap.
    private fun sampleDepthBelow(level: ServerLevel, x: Int, z: Int, fromY: Int): Int {
        val pos = BlockPos.MutableBlockPos()
        var d = 0
        while (d < VERTICAL_PROBE_LIMIT) {
            val y = fromY - d
            if (y < level.minY) return -1
            pos.set(x, y, z)
            if (!level.hasChunkAt(pos)) return -1
            if (!level.getFluidState(pos).`is`(FluidTags.WATER)) return if (d == 0) -1 else d
            d++
        }
        return -1
    }

    // How far up from [fromY] to open air: the distance a submerged hull would have to rise to surface.
    // -1 when there is no water above at all, or the surface is further than the cap.
    private fun sampleSurfaceAbove(level: ServerLevel, x: Int, z: Int, fromY: Int): Int {
        val pos = BlockPos.MutableBlockPos()
        var d = 0
        while (d < VERTICAL_PROBE_LIMIT) {
            val y = fromY + d
            if (y > level.maxY) return -1
            pos.set(x, y, z)
            if (!level.hasChunkAt(pos)) return -1
            if (!level.getFluidState(pos).`is`(FluidTags.WATER)) return if (d == 0) -1 else d
            d++
        }
        return -1
    }

    // How far down from [fromY] to the first solid block -- ground under a flying ship, or the seabed under
    // one afloat, since it walks straight through water. -1 when nothing solid is within the cap.
    private fun sampleGroundBelow(level: ServerLevel, x: Int, z: Int, fromY: Int): Int {
        val pos = BlockPos.MutableBlockPos()
        var d = 1
        while (d <= VERTICAL_PROBE_LIMIT) {
            val y = fromY - d
            if (y < level.minY) return -1
            pos.set(x, y, z)
            if (!level.hasChunkAt(pos)) return -1
            val state = level.getBlockState(pos)
            if (!state.isAir && state.fluidState.isEmpty) return d
            d++
        }
        return -1
    }

    // Distance to the nearest column that is not water, at the keel's own height: how far off the beach the
    // ship is. Eight compass rays rather than a ring scan, stepped coarsely, because this is a readout and
    // not something the physics steers by -- 8 x 32 lookups on a 20-tick stagger. -1 when open water runs
    // past the cap in every direction, which is also what an inland ship reads (its first sample is land).
    private fun sampleShoreDistance(level: ServerLevel, x: Int, z: Int, y: Int): Int {
        val pos = BlockPos.MutableBlockPos()
        var best = -1
        for ((dx, dz) in SHORE_RAYS) {
            var d = SHORE_STEP
            while (d <= SHORE_LIMIT) {
                if (best in 1 until d) break // another ray already found something closer
                pos.set(x + dx * d, y, z + dz * d)
                if (!level.hasChunkAt(pos)) break
                if (!level.getFluidState(pos).`is`(FluidTags.WATER)) {
                    best = d
                    break
                }
                d += SHORE_STEP
            }
        }
        return best
    }

    // Refresh the environment readouts the helm's per-category info boxes draw. One column -- the centre of
    // the hull's world footprint -- is enough for a readout, and keeps this to a few hundred block lookups
    // on a 20-tick stagger.
    private fun sampleEnvironment(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl) {
        val aabb = ship.worldAABB
        val cx = floor((aabb.minX() + aabb.maxX()) * 0.5).toInt()
        val cz = floor((aabb.minZ() + aabb.maxZ()) * 0.5).toInt()
        val keelY = floor(aabb.minY()).toInt()
        val topY = ceil(aabb.maxY()).toInt() - 1

        control.seabedDistance = sampleDepthBelow(level, cx, cz, keelY)
        control.surfaceDistance = sampleSurfaceAbove(level, cx, cz, topY)
        control.groundDistance = sampleGroundBelow(level, cx, cz, keelY)
        control.shoreDistance =
            if (control.keelInWater) sampleShoreDistance(level, cx, cz, keelY) else -1
    }

    fun startRiding(player: Player, force: Boolean, blockPos: BlockPos, state: BlockState, level: ServerLevel): Boolean {
        for (i in seats.size - 1 downTo 0) {
            if (!seats[i].isVehicle) {
                seats[i].kill(level)
                seats.removeAt(i)
            } else if (!seats[i].isAlive) {
                seats.removeAt(i)
            }
        }

        val seat = spawnSeat(blockPos, blockState, level)
        val ride = player.startRiding(seat, force, true)

        if (ride) {
            control?.seatedPlayer = player
            seats.add(seat)
        }

        return ride
    }

    /**
     * Count the anchors aboard [ship] off her blocks, tallied exactly as assembly tallies them, and put the true
     * numbers on [control]. Assembly sets both counts from its own census, so a reassembly always healed a drifted
     * hull; this does the same for one that is simply loaded, once a session, from [tick].
     *
     * Walks the ship's own chunks rather than her shipAABB, and only the sections whose palette holds an anchor at
     * all, so even a big hull costs next to nothing. Returns false while any of those chunks is still loading, and
     * the tick asks again: a count taken off half a hull would be wrong the other way, and an anchor it missed
     * would not hold.
     */
    private fun recountAnchors(level: ServerLevel, ship: LoadedServerShip, control: EurekaShipControl): Boolean {
        var anchorCount = 0
        var activeAnchorCount = 0
        var loaded = true
        ship.activeChunksSet.forEach { chunkX, chunkZ ->
            // One chunk still loading already decides the answer; the rest are not worth reading this time.
            if (!loaded) return@forEach
            val chunk = level.chunkSource.getChunkNow(chunkX, chunkZ)
            if (chunk == null) {
                loaded = false
                return@forEach
            }
            for (section in chunk.sections) {
                if (section == null || section.hasOnlyAir() || !section.maybeHas { it.block is AnchorBlock }) continue
                for (x in 0..15) for (y in 0..15) for (z in 0..15) {
                    val state = section.getBlockState(x, y, z)
                    if (state.block is AnchorBlock) {
                        anchorCount++
                        if (state.getValue(BlockStateProperties.POWERED)) activeAnchorCount++
                    }
                }
            }
        }
        if (!loaded) return false

        if (control.anchors != anchorCount || control.anchorsActive != activeAnchorCount) {
            logger.info(
                "[anchors] recount ship={} anchors {} -> {}, active {} -> {}",
                ship.slug, control.anchors, anchorCount, control.anchorsActive, activeAnchorCount
            )
            // Only what changed: the anchors setter is also where an attachment with nothing left aboard deletes
            // itself, and a recount has no business poking that for a count that was already right.
            if (control.anchors != anchorCount) control.anchors = anchorCount
            control.anchorsActive = activeAnchorCount
        }
        return true
    }

    fun tick() {
        // Keep the bottle-binding registry current. Every tick rather than on load because assembly and
        // release MOVE this block entity (RelocationUtil), and no lifecycle hook fires at the new address;
        // the report is a no-op map read when nothing changed.
        bottleBinding?.let { binding ->
            (level as? ServerLevel)?.let { BottleBindings.report(it, binding, blockPos) }
        }

        // A pirate wheel introduces itself to its keeper, for exactly the reason the bottle binding reports:
        // worldgen placed it with no code running, and every later relocation is silent too. First report
        // adopts the ship (berth + crew); the rest are how the zone follows a hull under sail.
        if (blockState.getValue(EurekaProperties.MARK) != HelmMark.NORMAL) {
            (level as? ServerLevel)?.let { PirateShips.report(it, blockPos, this) }
        }

        // One shipyard lookup per tick: the [ship]/[control] getters walk the loaded-ship index
        // on every call, and this tick used to do that two or three times.
        val curShip = ship
        val curControl = curShip?.getAttachment(EurekaShipControl::class.java)
        // A deferred teardown lives on the wheel waiting to carry it out, and the order on her control only as long
        // as one waits (12-08 review): this wheel renews it each tick it waits, and gives up its retry once the order
        // has ended without it.
        if (shouldDisassembleWhenPossible && curControl != null) {
            if (curControl.disassembling) curControl.disassembleOrderAge = 0 else shouldDisassembleWhenPossible = false
        }
        if (shouldDisassembleWhenPossible && curControl?.canDisassemble == true) {
            this.disassemble()
        }
        curControl?.ship = curShip

        // Feed the control real-world water contact at the keel (game thread = safe world access). VS2's
        // liquidOverlap only sees the dimension's flat sea-level plane, so this is what lets a vessel count as
        // on the water -- and a pressure hull dive -- on man-made / elevated water bodies, not just the ocean
        // at sea level.
        val sLevel = level
        if (curControl != null && curShip != null && sLevel is ServerLevel) {
            // One-time bridge for ships that predate the damage system: count the hull as it actually
            // stands (a ship damaged before the update owns that damage). Assembly stamps blocksCounted,
            // so this is a no-op for everything assembled since. See ShipIntegrity.census.
            if (!curControl.blocksCounted) ShipIntegrity.census(sLevel, curShip, curControl)
            // (0.1.4) And, once counted, onto the hull-weighted damage model, carrying any old losses over as
            // they stood. A no-op for everything assembled since, which is stamped on it. See ShipIntegrity.
            if (curControl.damageModel < ShipIntegrity.DAMAGE_MODEL) ShipIntegrity.carryOver(curShip, curControl)
            // The same one-time bridge for the pirate damage band, which the count above is read against:
            // a raider already afloat when this shipped has a zero in a field that did not exist when she
            // was assembled, and would answer to the player thresholds until she next assembled. A marked
            // wheel that finds the count at zero seeds it. Idempotent by the zero test, and self-healing:
            // the delta on a broken wheel can only take it back to zero, where a surviving marked wheel
            // puts it back the next tick.
            if (blockState.getValue(EurekaProperties.MARK) != HelmMark.NORMAL && curControl.pirateHelms <= 0) {
                curControl.pirateHelms = 1
            }
            // (0.1.4) Her float measured again once she is built onto or shot away by a tenth -- or, a hull from before
            // 0.1.4, measured now -- so the helm's readout, Dynamic and her flight-off float keep up with her.
            if (curControl.blocksCounted) {
                val measuredAt = curControl.floatBlocks
                val blocksNow = curControl.currentBlocks
                // Staggered by ship, so a world of old hulls loading at once is not measured all on one tick.
                if ((measuredAt < 0 || kotlin.math.abs(blocksNow - measuredAt) > maxOf(FLOAT_REMEASURE_MIN, measuredAt / 10)) &&
                    sLevel.gameTime % FLOAT_REMEASURE_STAGGER == Math.floorMod(curShip.id, FLOAT_REMEASURE_STAGGER)
                ) {
                    remeasureFloat(sLevel, curShip, curControl, blocksNow)
                }
            }
            // ~36 fluid reads per helm per sample, so only every 4th tick, staggered by block position so a
            // fleet of helms doesn't all sample on the same one. The hysteresis downstream (wet on contact,
            // dry only on a full clear -- see EurekaShipControl) absorbs a verdict up to 0.2s stale.
            //
            // Unconditional: water contact is what puts a hybrid on the Boats & Ships category and what lets
            // a pressure hull dive, so it is sampled whatever else is switched on.
            if (sLevel.gameTime and 3L == (blockPos.hashCode() and 3).toLong()) {
                val keelY = floor(curShip.worldAABB.minY()).toInt()
                curControl.keelInWater = sampleWaterAt(sLevel, curShip, keelY, any = true)
                // Only worth asking once the keel is wet -- a ship out of the water is not under it.
                curControl.fullySubmerged = curControl.keelInWater &&
                    sampleWaterAt(sLevel, curShip, ceil(curShip.worldAABB.maxY()).toInt() - 1, any = false)
                // (N20) How deep her keel sits, every sample, and her freeboard every FREEBOARD_RESCAN_TICKS: what V on
                // the water lowers her by, and how far. Only while the physics wants them (freeboardWanted: piloted on
                // the water, a hull V lowers, or a hull of such a formation), so an unpiloted fleet and a ship V cannot
                // lower read neither. Whichever wheel finds the read due first makes it for the ship.
                // (N38) Her keel depth is read for a submarine too, and for every hull of a submarine's formation
                // (depthWanted), with her world box's height (hullHeight): how much of each hull is out of the water,
                // which decides whether she is still a submarine, and how deep her top sits, which the swell fades by
                // (N37). A submarine dives on V rather than being lowered, so her freeboard is never scanned, and V
                // never reads her keel depth (EurekaShipControl's sinkWanted leaves a submarine's formation out).
                // (N19/N20 review) Whether her own keel is wet under her centre, for the Flight Off box
                // (keelCentreWet): one read, every sample, since the box shows it whether or not anyone is at the helm.
                curControl.keelCentreWet = curControl.keelInWater && sampleKeelCentreWet(sLevel, curShip)
                val sinkReads = curControl.keelInWater && curControl.freeboardWanted
                val depthReads = curControl.keelInWater &&
                    (curControl.freeboardWanted || curControl.depthWanted || curControl.diveCapable)
                curControl.keelDepth = if (depthReads) sampleKeelDepth(sLevel, curShip) else -1.0
                curControl.hullHeight = curShip.worldAABB.maxY() - curShip.worldAABB.minY()
                curControl.hullTopBelowSea = sLevel.seaLevel - curShip.worldAABB.maxY()
                val scannedAt = curControl.freeboardScannedAt
                if (sinkReads && (scannedAt < 0L || sLevel.gameTime - scannedAt >= FREEBOARD_RESCAN_TICKS)) {
                    curControl.freeboardScannedAt = sLevel.gameTime
                    curControl.freeboard = HullFreeboard.scan(sLevel, curShip) ?: Double.NaN
                }
                if (!pressureHullChecked) {
                    pressureHullChecked = true
                    if (!curControl.pressureHull && SubAir.hasAny(sLevel, curShip)) curControl.pressureHull = true
                }
                // (S15 box) Whether she is a submarine is no longer read off her blocks here: her Submarine box
                // decides it at assembly (see assemble), and this wheel carries it (noteSubmarineMark, below).
                if (!anchorsRecounted) anchorsRecounted = recountAnchors(sLevel, curShip, curControl)
            }
            // The helm's info-box readouts: a few hundred lookups, so a much slower stagger than the water
            // contact above. Nothing steers by these -- they are numbers on a screen.
            if (sLevel.gameTime % ENVIRONMENT_SAMPLE_TICKS == (blockPos.hashCode().toLong() and 0xFL) % ENVIRONMENT_SAMPLE_TICKS) {
                sampleEnvironment(sLevel, curShip, curControl)
                // The name the MENU shows. A readout rather than a memory: it follows the ship even while
                // the name is a generated one. Pushed to clients only when it actually changes.
                if (shipSlug != curShip.slug) {
                    shipSlug = curShip.slug
                    setChanged()
                    sLevel.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_ALL)
                }
            }
            // Measure per-axis input-hold time on the fixed-rate game thread (physics TPS is variable) so the
            // physics turn law can gate the acceleration phase and all three sets can do hold-to-cancel.
            val seat = curShip.getAttachment(SeatedControllingPlayer::class.java)
            curControl.updateInputHolds(
                sLevel.gameTime,
                seat?.forwardImpulse ?: 0.0f,
                seat?.leftImpulse ?: 0.0f,
                seat?.upImpulse ?: 0.0f,
                // (N03)(halt) And whether a pilot sits at her helm: the helm keys count only while one does.
                seat != null
            )
            // Path playback has no seated pilot and so no seat facing to thrust along. Stamping it from here
            // means a ship that has never cruised can still be told to fly a route -- the same forward the
            // helm menu's cruise uses, so both agree on which way is ahead.
            curControl.helmSeatDir = helmSeatDirection
            // This wheel's copy of the ship's turn tuning, so it leaves with the wheel -- see turnTuningCopy.
            noteTurnTuning(curControl.turnTuning)
            noteSwayTuning(curControl.swayTuning)
            noteSpeedTuning(curControl.speedTuning)
            // (N36) And her Climb and Dive Handling.
            noteClimbTuning(curControl.climbTuning)
            noteDiveTuning(curControl.diveTuning)
            // (N19) And her Flight Off box, so it leaves with the wheel too (C8).
            noteFlightLock(curControl.flightLock)
            noteHandlingMode(curControl.handlingModeRaw)
            // (0.1.4) And the balloons the Auto-Shipwright fitted, so Fit Sails can find them from any wheel.
            noteFittedSails(curControl)
            // (S15 box) And her Submarine box, so it leaves with the wheel too: only her own explicit verdict, so a
            // hull saved before the box (null) ticks no wheel, and her next assembly needs a deliberate tick.
            noteSubmarineMark(curControl.submarine == true)
        }

        // Hand back berths that vanilla's job-site code took and never returned. Slow and staggered by
        // position: this is a repair, not a service, and a healthy helm bails out on one record read. See
        // CrewTickets -- a helm drained before the leak was fixed would otherwise stay drained for good.
        if (sLevel is ServerLevel &&
            sLevel.gameTime % TICKET_HEAL_TICKS == (blockPos.hashCode().toLong() and 0xFFL) % TICKET_HEAL_TICKS
        ) {
            CrewTickets.heal(sLevel, blockPos)
        }

        // The ShipMountingEntity seat does not tick server-side: shipyard chunks are only
        // promoted to BLOCK_TICKING (see VS2 MixinChunkHolder), never ENTITY_TICKING, so the
        // vanilla Player.rideTick() sneak-to-dismount check never runs for a seated player.
        // The helm block entity itself does tick (BLOCK_TICKING), so drive the dismount here.
        val lvl = level
        if (lvl is ServerLevel) {
            // A world reload recreates this block entity with an empty [seats] list, but the
            // ShipMountingEntity seat (with its rider) was persisted. Re-adopt that orphaned
            // seat so the dismount loop below still works after a reload. Orphans only appear
            // right after a reload or a late player join, so probe at most once a second —
            // every unmanned helm hits this branch every tick otherwise.
            if (seats.isEmpty()) {
                if (--orphanScanCooldown <= 0) {
                    orphanScanCooldown = ORPHAN_SCAN_INTERVAL_TICKS
                    // Down to a block under the seat cell: spawnSeat lowers a seat onto a low front block by up to
                    // 0.9375, and one missed here was never adopted, so SHIFT never stood its rider up (12-08 review).
                    val seatBox = AABB(blockPos.relative(blockState.getValue(HORIZONTAL_FACING))).inflate(0.5)
                        .expandTowards(0.0, -0.5, 0.0)
                    for (player in lvl.players()) {
                        val vehicle = player.vehicle
                        // (0.1.5) Not a gunner ashore, whose gun may stand right beside an unmanned wheel.
                        if (vehicle is ShipMountingEntity && vehicle.isAlive && !CannonSeat.isCannonSeat(vehicle) &&
                            seatBox.contains(vehicle.x, vehicle.y, vehicle.z)
                        ) {
                            vehicle.isController = true
                            seats.add(vehicle)
                        }
                    }
                }
            }

            val iter = seats.iterator()
            while (iter.hasNext()) {
                val seat = iter.next()
                val rider = seat.passengers.firstOrNull()
                if (rider == null || !seat.isAlive) {
                    seat.kill(lvl)
                    iter.remove()
                } else if (rider is Player && rider.isShiftKeyDown) {
                    rider.stopRiding()
                    // SHIFT is left as it is (12-08 review). 1.20.1 and 1.21.1 clear it here, as there a rider's SHIFT
                    // reaches the server only while riding; 1.21.11's client sends its input whenever it changes,
                    // seated or not, so the release arrives anyway. Cleared, it stranded a player who pressed SHIFT
                    // again before their client saw the dismount: their input had not changed since the pulse, so
                    // nothing was sent, and the server took SHIFT as up while they held it.
                    if (curShip != null && rider is ServerPlayer) {
                        val inWorld = curShip.shipToWorld.transformPosition(
                            Vector3d(seat.x, seat.y, seat.z)
                        )
                        rider.teleportTo(inWorld.x, inWorld.y, inWorld.z)
                    }
                    seat.kill(lvl)
                    iter.remove()
                } else {
                    // Drive the rider's server position from the seat each tick. The seat
                    // sits in shipyard chunks (BLOCK_TICKING only per VS2 MixinChunkHolder),
                    // so the seat never ticks server-side, so vanilla rideTick() ->
                    // positionRider() never runs. Without this, the rider's server pos
                    // stays frozen at mount-time world coords even though the seat is
                    // being carried around by ship physics. That caused two bugs:
                    //   - Other clients see the rider drift away as the ship moves
                    //     (LAN: visible body floats off behind / through the ship).
                    //   - On descent, the dismount teleportTo() jumps the rider from the
                    //     stale (high) Y to the current (low) seat Y, which produced
                    //     instant fall-death in singleplayer survival.
                    // Vanilla EntityDragger explicitly skips mounted entities, so it can't
                    // close this gap either. With the per-tick sync the dismount teleport
                    // becomes a no-op (rider is already at the seat's world pos).
                    if (curShip != null) {
                        val worldPos = curShip.shipToWorld.transformPosition(
                            Vector3d(seat.x, seat.y, seat.z)
                        )
                        rider.snapTo(worldPos.x, worldPos.y, worldPos.z, rider.yRot, rider.xRot)
                    }
                }
            }
        }
    }

    /**
     * Turn this wheel's hull into a ship.
     *
     * @param knownBlocks the exact blocks to assemble, when the caller already knows them. Left null the hull
     * is discovered by flood-filling out from the wheel, which is right for a player pressing Assemble on
     * something they built. It is wrong for anything that placed the hull itself and can simply say what it
     * put down -- see the note at the branch below.
     */
    // Needs to get called server-side
    /**
     * @param holdEntities whether to freeze entities over the footprint through the swap.
     *
     * True for a wheel somebody pressed Assemble on, which is the case the hold was built for: the hull leaves
     * the world and reappears in the shipyard, neither copy is collidable for a moment, and anything standing
     * on the deck would drop through it.
     *
     * False for a ship coming out of a bottle, where the same hold is a menace. Nobody is standing on that deck
     * -- it did not exist a tick ago -- so there is nothing to catch, and the freeze grabs whatever happens to
     * be passing over the spot instead. A player gliding in on an elytra to drop a ship ahead of themselves
     * flies straight into their own two-second hold and falls out of the sky.
     */
    // player is nullable because pirate ships assemble themselves: nobody pressed the button, so nobody
    // gets the too-big message, nobody's auto-shipwright preferences apply, and nobody's crew musters.
    // asBoat and liftBy are a Ship Bottle's, let out onto water or ice: she starts as a boat (see
    // EurekaShipControl.startAsBoat), and once she is a ship she is lifted liftBy blocks, because blocks only go
    // down on whole blocks and her keel belongs half a block into the sea rather than most of one.
    fun assemble(
        player: Player?,
        knownBlocks: Set<BlockPos>? = null,
        holdEntities: Boolean = true,
        asBoat: Boolean = false,
        liftBy: Double = 0.0,
        onBuilt: ((EurekaShipControl) -> Unit)? = null
    ) {
        val level = level as ServerLevel

        // Check the block state before assembling to avoid creating an empty ship
        val blockState = level.getBlockState(blockPos)
        if (blockState.block !is ShipHelmBlock) return

        // Capture the helm's forward (bow) direction NOW, while the helm is still in the world and ship space is
        // about to be frozen aligned to world axes. Seeds ShipInfluenceOrientation at ASSEMBLY so the influence-
        // border faces lock to the helm the instant the ship exists (see the seed call after finishAssembly).
        val forwardAtAssembly = helmSeatDirection

        // The wheel's identity, read NOW for the same reason the bow direction is.
        //
        // Assembly relocates this wheel into the shipyard, and the relocation RESETS the block entity it moved
        // FROM -- the destination copy gets the data, and this object is reloaded from an empty tag. `this` is
        // therefore blank by the time the deferred applyControl below runs, and reading the field there yields
        // null however long it waits. That is not a timing problem and no amount of deferring fixes it; the
        // value simply has to be taken off the block before the assembly starts.
        //
        // This is also what made the first attempt at naming a ship from its wheel fail: it read the helm's
        // name inside applyControl and wrote a null every time.
        val rememberedAtAssembly = rememberedShipName
        // The wheel's own name, which is what the hull is called from here on. Falls back to the remembered
        // ship name for a wheel saved before the two were joined -- those carry a remembered slug and no
        // CustomName, and reading only the wheel would silently drop the name they had been keeping.
        val wheelNameAtAssembly = helmName?.string?.let { HelmNames.slugOf(Component.literal(it)) }
            ?: rememberedAtAssembly
        // The same name as a captain would read it, spaces and all -- the slug above is for vs-core, which
        // cannot hold a space. This is what every other wheel on the hull is renamed to.
        val helmDisplayAtAssembly = helmName?.string
        // The turn tuning this wheel carries from its last ship, read now for the same reason: the hull being
        // built takes it over in applyControl, so a ship disassembled or bottled and built again keeps it.
        val turnTuningAtAssembly = turnTuningCopy
        val swayTuningAtAssembly = swayTuningCopy
        val speedTuningAtAssembly = speedTuningCopy
        // (N36) And her Climb and Dive Handling.
        val climbTuningAtAssembly = climbTuningCopy
        val diveTuningAtAssembly = diveTuningCopy
        // (N19) And her Flight Off box, read now for the same reason.
        val flightLockAtAssembly = flightLockCopy
        val handlingModeAtAssembly = handlingModeCopy

        // The wheel's crew bindings, read here for exactly the same reason: mustering runs in the deferred
        // branch below, by which point this block entity has been blanked by its own relocation.
        // Adopted before it is read: a wheel from before crew ids carries a name and no binding, and assembly
        // is the one path that reads the bindings and then destroys the block it read them from. Left to the
        // helm menu to trigger, a captain who assembled without opening it would find nobody aboard.
        val assemblingCaptain = player as? ServerPlayer
        val serverLevelForCrew = level as? ServerLevel
        if (assemblingCaptain != null && serverLevelForCrew != null) {
            CrewLedger.get(serverLevelForCrew.server).bindingFor(this, assemblingCaptain.uuid)
        }
        val bindingsAtAssembly = crewBindings()
        val selectionAtAssembly = (player as? ServerPlayer)?.let { crewSelection[it.uuid] }

        // Assembly places blocks straight into the shipyard without firing onPlace, so the
        // counters BalloonBlock/FloaterBlock/AnchorBlock/ShipHelmBlock maintain via onPlace
        // would all stay zero on a freshly assembled ship -- leaving it with no buoyancy.
        // Tally them during the collect pass and apply the totals to EurekaShipControl below.
        var helmCount = 0
        var balloonCount = 0
        var floaterCount = 0
        var anchorCount = 0
        var activeAnchorCount = 0
        var engineCount = 0
        var blockCount = 0 // total non-air assembled blocks (block entities like chests count too)

        // What assembles: everything a player could have placed. Air never; the config blockBlacklist and
        // the assemble_blacklist tag never (portals, world-guard blocks); fluids never, so the sea is
            // left where it is; and terrain-type blocks
        // (the assemble_terrain tag) exactly when the patch they belong to is small enough to be a build
        // rather than the landscape -- see TerrainPocketClassifier for how that inference works and where
        // it can be wrong. Verdicts are cached in the classifier for the duration of this one assembly.
        // What a ship is made of, counted the same way however the block set was arrived at. This used to be a
        // side effect of the flood-fill predicate, which welded "which blocks are the ship" to "what are they".
        var pirateWheelAboard = false
        var pirateHelmCount = 0
        fun tally(state: BlockState) {
            blockCount++
            when (state.block) {
                is ShipHelmBlock -> {
                    helmCount++
                    if (state.getValue(EurekaProperties.MARK) != HelmMark.NORMAL) {
                        pirateWheelAboard = true
                        pirateHelmCount++
                    }
                }
                is BalloonBlock -> balloonCount++
                // Floater buoyancy scales with 15 - redstone power, matching FloaterBlock.onPlace.
                is FloaterBlock -> floaterCount += 15 - state.getValue(BlockStateProperties.POWER)
                is EngineBlock -> engineCount++
                is AnchorBlock -> {
                    anchorCount++
                    if (state.getValue(BlockStateProperties.POWERED)) activeAnchorCount++
                }
            }
        }

        val blockPositions = if (knownBlocks != null) {
            // The caller already knows exactly which blocks are the ship -- a bottle letting out the hull it
            // just wrote down, for instance. Rediscovering them by flood-fill would be worse than redundant:
            // set a ship down on a player-built roof and the flood walks straight into it, because stripped
            // logs and smooth sandstone are no more "terrain" than the hull is, and the assembly then dies on
            // maxShipBlocks having swallowed somebody's building.
            for (pos in knownBlocks) tally(level.getBlockState(pos))
            knownBlocks
        } else {
            // What assembles: everything a player could have placed. Air never; the config blockBlacklist and
            // the assemble_blacklist tag never (portals, world-guard blocks); fluids never, so the sea is
            // left where it is; and terrain-type blocks
            // (the assemble_terrain tag) exactly when the patch they belong to is small enough to be a build
            // rather than the landscape -- see TerrainPocketClassifier for how that inference works and where
            // it can be wrong. Verdicts are cached in the classifier for the duration of this one assembly.
            val terrain = ShipAssembler.TerrainPocketClassifier(
                level, EurekaConfig.SERVER.terrainPocketMaxBlocks
            ) { state ->
                !state.isAir && state.`is`(ASSEMBLE_TERRAIN) && !state.`is`(ASSEMBLE_BLACKLIST) &&
                    !EurekaConfig.SERVER.blockBlacklist.contains(BuiltInRegistries.BLOCK.getKey(state.block).toString())
            }
            ShipAssembler.collectBlockPositions(
                level,
                blockPos
            ) { pos, it ->
                val allowed = when {
                    it.isAir -> false
                    // The sea is not part of the ship. A hull with its keel in the water is touching an
                    // ocean, and water is a block like any other to a flood fill -- so without this the walk
                    // leaves the hull through the waterline and keeps going, and every source block it
                    // reaches is both CARRIED into the shipyard and DELETED from the world on the way out.
                    // On a big enough body of water that is also how an assembly fails for being too large,
                    // having swallowed the sea rather than anybody's build.
                    //
                    // Only standalone fluid blocks are refused here. A waterlogged fence or stair is a real
                    // ship block and still comes aboard; it simply arrives dry, which is
                    // StructureTemplateMixin.vs$dry's job rather than this one.
                    it.block is LiquidBlock -> false
                    EurekaConfig.SERVER.blockBlacklist.contains(BuiltInRegistries.BLOCK.getKey(it.block).toString()) -> false
                    it.`is`(ASSEMBLE_BLACKLIST) -> false
                    it.`is`(ASSEMBLE_TERRAIN) -> terrain.isBoundedPocket(pos)
                    else -> true
                }
                if (allowed) tally(it)
                return@collectBlockPositions allowed
            }
        }

        if (blockPositions == null) {
            // `info.`, not `gui.` -- the key is defined under info in all four lang files and nowhere
            // under gui, so this asked for a key that does not exist and drew the raw string. On the
            // commonest assembly refusal there is. Fixed here rather than by adding the gui key, which
            // would need four edits and leave two near-identical keys for the next person to pick wrong.
            player?.displayClientMessage(Component.translatable("info.vs_eureka.too_big", EurekaConfig.SERVER.maxShipBlocks), true)
            logger.warn("Failed to assemble to large of a ship for ${player?.name?.string ?: "a scripted assembly"}")
            return
        }

        // No player raises a hull that answers to a pirate wheel -- placing your own helm on a beached
        // pirate ship and assembling it would be the whole conquest without the fight. Break their wheel
        // (it breaks once its crew are dead), THEN the hull is yours to raise. The pirate manager's own
        // scripted assemblies pass through, being the one caller with any business raising one.
        if (player != null && pirateWheelAboard) {
            (player as? ServerPlayer)?.let {
                PathMessages.send(
                    it,
                    "This hull answers to its pirate wheel -- break it before the ship can be yours.",
                    PathMessages.Kind.ERROR
                )
            }
            return
        }

        // (0.1.4) The helm cap (HelmCap): a hull with more helms than a ship may carry is not raised. Before anything is
        // changed or charged, like the seal check below, and for the same reason the menu closes and it is said in chat:
        // the fix is to go and break helms. Not on a bottle's release (knownBlocks): that is an existing ship coming back,
        // whatever she carried when she went in, and a refusal would strand her blocks in the world with the bottle spent.
        // A pirate's own wake is held to it too -- her hull is authored with one wheel, so this is only the backstop.
        if (knownBlocks == null && helmCount > HelmCap.MAX_HELMS_PER_SHIP) {
            if (player != null) {
                (player as? ServerPlayer)?.closeContainer()
                player.displayClientMessage(HelmCap.assemblyRefusal(helmCount), false)
            } else {
                logger.warn(
                    "pirate hull at {} has {} helms (cap {}) -- not assembled; re-author it with /vs pirate capture",
                    blockPos, helmCount, HelmCap.MAX_HELMS_PER_SHIP
                )
            }
            return
        }

        // (S15 box) Whether she is built a submarine: this wheel's Submarine box, read now for the same reason as its
        // name and tunings above (the relocation blanks this block entity). A raider never is. Nor is a release from
        // a bottle filled before the box: its wheel has none, so it reads unticked, and she comes out a plain boat
        // (owner, 12-08: the box is ticked before assembly), to be reassembled ticked if she was a submarine.
        val submarineAtAssembly = submarineMark && !pirateWheelAboard
        // The seal check, before anything is changed or charged -- the Auto-Shipwright below swaps blocks and takes
        // items. Ticked, she is built only if her pilot's space (this wheel's cell, the seat cell in front of it and
        // the cell above, where you sit to steer) is shut off from the outside by her own blocks (SubSeal); if not,
        // the menu closes and you are told in chat how many openings there are to close (refuseSeal). Not on
        // a bottle's release: that hull was decided when she was first built, and a refusal there would strand her
        // blocks in the world. The Auto-Shipwright only swaps whitelisted full blocks for floaters and balloons,
        // which are full blocks too, so the seal it checked still holds once it has fitted them.
        if (submarineAtAssembly && knownBlocks == null && player != null) {
            // A refusal is repeated, not searched again, for a second after it is given: the search can take a
            // good part of a tick on a big hull, and Assemble is easy to click again and again (a second player's
            // menu, say). The refusal closes the menu, and filling a hole and opening it again takes longer than that.
            val now = level.gameTime
            val lastRefusal = sealRefusal
            if (lastRefusal != null && now - sealRefusedAt in 0L until SEAL_RECHECK_TICKS) {
                refuseSeal(player, lastRefusal)
                return
            }
            val seat = blockPos.relative(blockState.getValue(HORIZONTAL_FACING))
            val seal = SubSeal.check(level, blockPositions, blockPos, seat)
            if (!seal.sealed) {
                val refusal = seal.refusal()
                sealRefusal = refusal
                sealRefusedAt = now
                refuseSeal(player, refusal)
                return
            }
            sealRefusal = null
        }

        // (0.1.4) What her own blocks float her on, measured before anything is swapped (a swap trades a full block for a
        // full block, so it changes her weight, not her volume). The Auto-Shipwright fits against it, and she keeps it.
        val floatPlan = BuoyancyMath.planFor(level, blockPositions)

        // Eureka Auto-Shipwright: if this player has floater/balloon auto-fill on, replace hull blocks with the
        // floaters/balloons the ship needs (gated on inventory) BEFORE the ship is built. A shortfall aborts
        // the whole assembly -- no ship, no world changes -- with a chat message the player can re-read.
        val prefs = player?.let { AssemblerPreferences.get(it.uuid) }
        // (0.1.4) The balloons this wheel remembers the Auto-Shipwright fitting, back in the world where they stand: with the
        // balloon box ticked they make it Fit Sails. Carried onto the ship as they are unless this assembly changes them.
        val wheelFacing = blockState.getValue(HORIZONTAL_FACING)
        // A wheel placed since (or never mirrored) has no copy: any other wheel aboard that has one stands in, read in its
        // own frame, so assembling from a new wheel does not lose the record for the whole ship.
        val sailsAtAssembly: Map<BlockPos, String>? = fittedSailsCopy.takeIf { it.isNotEmpty() }
            ?.associate { FittedSails.fromWheel(it.pos, blockPos, wheelFacing) to it.block }
            ?: blockPositions.firstNotNullOfOrNull { pos ->
                val other = level.getBlockEntity(pos) as? ShipHelmBlockEntity ?: return@firstNotNullOfOrNull null
                if (other === this || other.fittedSailsCopy.isEmpty()) return@firstNotNullOfOrNull null
                val otherFacing = other.blockState.getValue(HORIZONTAL_FACING)
                other.fittedSailsCopy.associate { FittedSails.fromWheel(it.pos, other.blockPos, otherFacing) to it.block }
            }
        var sailRecord: Map<BlockPos, String> = sailsAtAssembly ?: emptyMap()
        // Fit Sails only from a wheel that shows it -- its own copy -- as the menu's box reads from it; another wheel's copy
        // only carries the record over.
        val ownSails = fittedSailsCopy.isNotEmpty()
        var boxWrites: Map<BlockPos, List<net.minecraft.world.item.ItemStack>> = emptyMap()
        // Not on a bottle release (knownBlocks): she was fitted when she was first built, and a refusal now would leave her
        // standing in the world as loose blocks with the bottle spent -- the same reason the seal check above stands aside.
        if (knownBlocks == null && player != null && prefs != null && prefs.enabled && (prefs.floater || prefs.balloon)) {
            when (
                val outcome = EurekaAssembler.apply(
                    level, player, blockPositions, prefs.floater, prefs.balloon,
                    existingFloaters = floaterCount / 15, existingBalloons = balloonCount,
                    floaterBonusPercent = prefs.floaterBonusPercent, balloonBonusPercent = prefs.balloonBonusPercent,
                    balloonReplaceAll = prefs.balloonReplaceAll, plan = floatPlan,
                    helmPos = blockPos, sails = if (prefs.balloon && ownSails) sailsAtAssembly else null
                )
            ) {
                is EurekaAssembler.Cancelled -> {
                    // Send to chat (overlay=false), not the action bar: the shortfall detail can run several
                    // lines and the action bar neither wraps nor persists, so it was getting cut off. In chat
                    // it word-wraps and stays in the scrollback (press T) for the player to re-read.
                    // Bonuses are LEFT intact on a cancel so the player can fix inventory and retry the same %.
                    player.displayClientMessage(outcome.message, false)
                    return
                }
                is EurekaAssembler.Applied -> {
                    // Replacements bypass onPlace, so fold the newly-placed buoyancy into the tally the
                    // applyControl below writes onto EurekaShipControl (floaters are stored in fifteenths).
                    floaterCount += outcome.floatersPlaced * 15
                    balloonCount += outcome.balloonsPlaced - outcome.sailsRestored
                    // (0.1.4) The record Fit Sails reads: the balloons just fitted, or none once the sails are back. Either
                    // way the balloon box unticks, so her next assembly neither undoes nor redoes what this one did.
                    val sailsRan = prefs.balloon && ownSails
                    if (sailsRan) sailRecord = emptyMap()
                    else if (outcome.fittedSails.isNotEmpty()) sailRecord = sailRecord + outcome.fittedSails
                    if (sailsRan || outcome.balloonsPlaced > 0) AssemblerPreferences.setBalloon(player.uuid, false)
                    // Chests and barrels that took swapped-out blocks are written once she is built (ShipwrightStock).
                    boxWrites = outcome.boxWrites
                    // Report the swap in chat (overlay=false) like the cancel paths, so it survives in the
                    // scrollback. In creative nothing leaves the inventory, so this is the only feedback.
                    player.displayClientMessage(EurekaAssembler.placementSummary(outcome), false)
                    // The manual % boxes are per-assembly: reset them now that a ship was built (syncs 0% back).
                    AssemblerPreferences.clearBonuses(player.uuid)
                }
            }
        }

        // Fall-through hold through the BUILD, the mirror of the one disassemble() arms for the teardown. The
        // hull is about to be lifted out of the world and re-created in the shipyard, and for a moment neither
        // copy is collidable -- so anything standing on the deck drops. Disassembly has been holding entities
        // through that gap since the stuck-in-the-deck fix; assembly never was, which is why the blink could
        // drop you through the lower deck one time in several.
        //
        // Keyed on the WORLD footprint of the blocks being taken, computed while they are still in the world,
        // rather than on the new ship's id: the id-keyed spawn grace VS2 arms inside assembleToShip needs the
        // ship's chunk set to be populated before it can decide who is standing over it, and during the swap
        // it briefly isn't. A box needs nothing to be ready.
        //
        // Armed twice, before and after, for the same reason disassemble() does: the second one starts its
        // clock when the world-side work is finished rather than when it began.
        val holdAABB = worldFootprint(blockPositions)
        if (holdEntities) {
            EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 2_000_000_000L) // ~2s, self-expiring
        }

        // This wheel becomes the ship's crew station -- "the first helm wins", stated as the one that built the
        // ship. Set BEFORE the assembly, so the flag is part of the block entity data the relocation carries
        // into the shipyard rather than something that has to be written to it afterwards.
        isCrewStation = true
        setChanged()

        // (hull air) The layer her lowest wheel stands on, read off the hull while it is still in the world. A
        // wheel is nearly always above the deck, so this is as high as open-topped hull space is kept dry
        // (SubAir.fillHull): the hold and the bilge, never the deck between her bulwarks. A wheel set lower
        // later takes a reassembly to count.
        val lowestHelmY = blockPositions
            .filter { level.getBlockState(it).block is ShipHelmBlock }
            .minOfOrNull { it.y } ?: this.blockPos.y
        val hullAirCapInWorld = BlockPos(this.blockPos.x, lowestHelmY - 1, this.blockPos.z)

        // Past every refusal, so a rejected assembly never shuts a menu for nothing. From here the wheel is
        // moving into the shipyard and any menu open on it is about to be reading a ghost.
        closeMenusOnThisHelm()

        val assembled = ShipAssembler.finishAssembly(level, blockPositions)
        val builtShip = assembled.ship
        // (0.1.4) The swapped-out blocks the Auto-Shipwright put in chests and barrels aboard, written now that assembly has
        // marked her holds by what was in them, so a chest handed back planks or wool is not made her fuel store.
        for ((pos, items) in boxWrites) {
            val box = level.getBlockEntity(assembled.inShipyard(pos)) as? net.minecraft.world.Container ?: continue
            for (i in items.indices) if (i < box.containerSize) box.setItem(i, items[i])
            box.setChanged()
        }
        val sailRecordInShipyard = sailRecord.map { (pos, id) -> FittedSails.Entry(assembled.inShipyard(pos), id) }

        if (holdEntities) {
            EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 2_000_000_000L)
        }

        // Where that wheel ended up, so the roster can be found in one block-entity lookup instead of a walk
        // of the ship's blocks. EXACT integer arithmetic off the paste itself -- asking the freshly seeded
        // transform instead was how a bottle-released hull recorded its crew station one block off, and every
        // name-keyed thing aboard (roster, dropdowns, gun labels) went quietly dead behind that one flooring.
        val crewStation = assembled.inShipyard(this.blockPos).asLong()
        // The same layer in the shipyard: the paste is a whole-block shift, so heights carry over exactly.
        val hullAirCap = assembled.inShipyard(hullAirCapInWorld).y
        // (0.1.4) Her height bands for hull-weighted damage -- the bottom layer and the height she was built to --
        // taken off the same whole-block paste, so the keel is her real keel however she is shot away later.
        val worldMinY = blockPositions.minOf { it.y }
        val damageBandMinY = assembled.inShipyard(BlockPos(this.blockPos.x, worldMinY, this.blockPos.z)).y
        val damageBandHeight = blockPositions.maxOf { it.y } - worldMinY + 1

        // A freshly-assembled ship is created as ShipData and only becomes a
        // LoadedServerShip once vs-core builds its ShipObject (usually the next
        // ship-world tick). Attachments require a LoadedServerShip, so attach
        // EurekaShipControl now if the ship is already loaded, otherwise defer.
        val shipId = builtShip.id

        // Lock the influence-border orientation to the helm's facing at assembly: the Front/Back/Left/Right faces
        // follow the bow from the moment the ship is created, so the expand/contract commands and the border
        // wireframe are correct immediately -- no longer wrong until someone sits at the helm. Seeded reflectively
        // because ShipInfluenceOrientation is a VS2 port addition that isn't on the VS2 API version Eureka compiles
        // against; the deployed port VS2 jar has it at runtime. On stock VS2 the class is absent and this no-ops.
        InfluenceOrientationBridge.seedForward(shipId, forwardAtAssembly)

        fun applyControl(loadedShip: LoadedServerShip) {
            // The lift first, before anything below goes by where she is -- the crew are brought aboard by it.
            if (liftBy > 0.0) liftHull(level, loadedShip, liftBy)
            // Keep Active on by default for anything Eureka assembles. A ship only physics-ticks while a player
            // is within vanilla simulation distance, so without this a ship left cruising, hovering or holding
            // altitude quietly stops the moment you walk away and is found wherever it stalled. Turn it off per
            // ship from the helm or `/vs set-keep-active` if you'd rather a parked hull cost nothing.
            loadedShip.settings.keepActive = true
            val control = EurekaShipControl.getOrCreate(loadedShip)
            // Set helms (>= 1 for any real ship) first so the deleteIfEmpty() in the
            // remaining setters can't drop the attachment mid-update when a count is 0.
            control.helms = helmCount
            // Which set of damage thresholds this hull answers to, decided by her wheel. See ShipIntegrity.
            control.pirateHelms = pirateHelmCount
            control.balloons = balloonCount
            control.floaters = floaterCount
            control.anchors = anchorCount
            control.anchorsActive = activeAnchorCount
            control.engines = engineCount
            control.assembledBlocks = blockCount
            // The live count starts life equal to the baseline -- an assembly IS the definition of 100%
            // integrity -- and this reset is also what heals any drift the per-block deltas ever picked up.
            control.currentBlocks = blockCount
            control.blocksCounted = true
            // (0.1.4) No damage yet, on the weighted model, measured against the bands she was built to.
            ShipIntegrity.stampAssembly(control, damageBandMinY, damageBandHeight)
            // (0.1.4) What her own blocks float her on (BuoyancyMath.FloatPlan), for every reader of her float.
            control.floatVolume = floatPlan?.volume ?: -1.0
            control.floodVolume = floatPlan?.floodVolume ?: -1.0
            control.floatBlocks = if (floatPlan != null) blockCount else -1
            // (0.1.4) The balloons the Auto-Shipwright fitted, for Fit Sails.
            control.setFittedSails(sailRecordInShipyard)
            control.crewStationPos = crewStation
            control.turnTuning = turnTuningAtAssembly
            control.swayTuning = swayTuningAtAssembly
            // (speed) And her Speed Handling, as her wheel carried it from her last hull.
            control.speedTuning = speedTuningAtAssembly
            // (N36) And her Climb and Dive Handling, as her wheel carried them from her last hull.
            control.climbTuning = climbTuningAtAssembly
            control.diveTuning = diveTuningAtAssembly
            // (N19) Her Flight Off box, as her wheel carried it from her last hull (C8).
            control.flightLock = flightLockAtAssembly
            // (0.1.4) Her handling mode, as her wheel carried it from her last hull.
            control.handlingModeRaw = handlingModeAtAssembly
            // (S15 box) A submarine or not, as her wheel's Submarine box said and the seal check let it: written on
            // every assembly, so only a hull saved before the box reads null, which is no submarine. Diving also
            // takes the dry interior the fill below finds (diveCapable).
            control.submarine = submarineAtAssembly
            if (asBoat) control.startAsBoat()
            // (0.1.4) She is the assembling player's (owner, 12-18): this is also how a bottle's releaser and a
            // Shipwright's customer come to own her. A pirate assembles herself with nobody, and stays nobody's.
            if (player != null) control.ownedBy(player)
            // (0.1.4) What the caller restores on her new body -- a bottle's marine effects (ShipBottle.release).
            onBuilt?.invoke(control)

            // The dry interior. Every hull gets one, read off her own shape (SubAir.fillHull): the air the sea
            // cannot reach without climbing over her walls. A boat gets hull air, in her sealed rooms and in
            // the open-topped space behind her walls up to the layer her lowest wheel stands on, so her hold
            // stays dry however low she rides. A submarine gets sub air in her sealed rooms instead, and
            // whether any was found is her pressureHull -- with her Submarine box (S15 box), what lets her
            // dive; the air of a sealed pilot's space is enclosed, so it is found. Deferred like the settle
            // below: the fill walks shipAABB, which vs-core fills in a beat after the ship loads.
            run {
                val filledId = loadedShip.id
                val server = level.server
                val fillAt = server.overworld().gameTime + NAME_APPLY_DELAY_TICKS
                server.executeIf({ server.overworld().gameTime >= fillAt }) {
                    val built = level.shipObjectWorld.loadedShips.getById(filledId) ?: return@executeIf
                    val dry = SubAir.fillAtAssembly(level, built, submarineAtAssembly, hullAirCap)
                    built.getAttachment(EurekaShipControl::class.java)?.pressureHull = dry
                }
            }
            // One station per ship, and a written record of where it landed. This wheel flagged itself
            // before the relocation; the wheels that did NOT win keep old flags forever unless somebody
            // clears them, and stale flags mis-rank every later sweep and template score. Deferred the
            // same few ticks the ship's name is: the sweep reads shipAABB, which vs-core fills in a beat
            // after the ship loads.
            run {
                val settledId = loadedShip.id
                val server = level.server
                val settleAt = server.overworld().gameTime + NAME_APPLY_DELAY_TICKS
                server.executeIf({ server.overworld().gameTime >= settleAt }) {
                    level.shipObjectWorld.loadedShips.getById(settledId)?.let {
                        CrewStations.settle(level, it, BlockPos.of(crewStation))
                    }
                }
            }

            // Give the hull the master wheel's name, using the value read off the block BEFORE the assembly
            // reset it (see wheelNameAtAssembly above).
            //
            // Through HelmNames.applyShipName rather than a plain deferred write, and the difference is the
            // whole bug it fixed: a slug written into a ship vs-core is still assembling does not survive,
            // and how long the build takes scales with the hull. The old single write at a fixed five ticks
            // was tuned to an ordinary assembly; a bottle-released ship sometimes came up under its
            // generated name with this wheel remembering the right one and nothing left to apply it. The
            // helper writes both stores and checks its own work until the name sticks.
            //
            // The name is the WHEEL's: a captain types one name, the wheel wears it, the item carries it and
            // the hull answers to it. A blank wheel leaves vs-core's generated slug standing -- and then
            // ADOPTS it as its real name, in the master loop below.
            if (wheelNameAtAssembly != null) {
                HelmNames.applyShipName(level, loadedShip.id, wheelNameAtAssembly)
            }

            // The wheel that ordered the assembly is the MASTER: the hull takes its name, and every OTHER
            // wheel aboard is WIPED blank. A ship carrying three helms under three different names was a
            // ship with three answers to "what is she called" -- the menu showed whichever wheel you
            // happened to be standing at, and assembling from the wrong one quietly renamed the ship to
            // something else. While she sails, the wheels are interchangeable terminals projecting one
            // identity; disassembly stamps the master's name back onto every one of them.
            //
            // A master that has never been named takes the name vs-core made up, and keeps it. That is the
            // one moment a blank wheel stops being blank: from here it has a name on the item, a name for
            // the hull and a row in the helm's crew list that reads as something. And it wins even when a
            // SIBLING carries a name -- the accessed wheel always decides, so which wheel a captain pressed
            // never becomes a question the ship answers differently.
            //
            // The master is found by ADDRESS -- the exact shipyard position the paste put this wheel at --
            // never by the isCrewStation flag: CrewStations.settle runs on this same deferred tick, and
            // which of the two goes first is nobody's promise.
            //
            // Deferred like the settle above, and for the same two reasons -- the generated slug is not final
            // until vs-core has finished building the ship, and the wheels cannot be found until it has filled
            // in the hull's bounds.
            run {
                val namedId = loadedShip.id
                val server = level.server
                val nameAt = server.overworld().gameTime + NAME_APPLY_DELAY_TICKS
                server.executeIf({ server.overworld().gameTime >= nameAt }) {
                    val built = level.shipObjectWorld.loadedShips.getById(namedId) ?: return@executeIf
                    val master = helmDisplayAtAssembly
                        ?: wheelNameAtAssembly?.replace('-', ' ')
                        ?: built.slug?.replace('-', ' ')
                    val masterPos = BlockPos.of(crewStation)
                    var wiped = 0
                    var adopted = 0
                    for (wheel in CrewStations.helmsAboard(level, built).orEmpty()) {
                        // Pirate wheels keep their own papers. Renaming one would rewrite a design fact that
                        // every copy of that hull shares.
                        if (PirateHelm.gated(wheel.blockState)) continue

                        if (wheel.blockPos == masterPos) {
                            // The master wears the settled name -- including a generated one it just adopted.
                            if (master != null && wheel.helmName?.string != master) {
                                wheel.setHelmName(Component.literal(master))
                            }
                        } else {
                            // A sibling with a legacy block-entity roster resolves its crew BY NAME the
                            // first time anyone asks. Adopt it into the ledger while the name is still on
                            // the wheel, or the wipe below would orphan that crew for good.
                            if (!wheel.crew.isEmpty && wheel.helmName != null) {
                                CrewLedger.get(server).adoptLegacy(server, wheel)
                                adopted++
                            }
                            if (wheel.helmName != null || wheel.rememberedShipName != null) wiped++
                            wheel.wipeIdentityForAssembly()
                        }
                        // The menu's readout is pushed in the same breath. Left to converge on its own slow
                        // stagger it pushes only when the SERVER's value changes -- so a wheel whose client
                        // copy was already behind had nothing to correct it, and went on showing whatever the
                        // ship was called when its chunk loaded. The settled name is preferred over the
                        // ship's current slug, which for these first few ticks can still be the generated
                        // one applyShipName is busy replacing.
                        val slug = wheelNameAtAssembly ?: built.slug
                        if (slug != null) wheel.noteShipSlug(slug)
                    }
                }
            }

            // Bring the crew this wheel calls aboard. Deferred with everything else here because the deck has
            // to exist to stand on, and fed entirely from values read before the assembly, because the wheel
            // this ran from no longer holds them.
            //
            // Only the ASSEMBLING captain's binding is mustered, and `CrewMuster.muster` checks the ownership
            // again for itself. A wheel taken off another player carries its old owner's binding and nothing
            // under the new holder's name, so it builds the ship and musters nobody -- which is the whole of
            // the stolen-helm rule.
            //
            // The PICKED crew wins over the bound one, which is how choosing from the helm's list and pressing
            // Assemble in one breath brings a different crew aboard. Both go through the same call, so the
            // fare is decided in one place: asking for the crew this wheel already keeps is free, asking for
            // any other is a pearl a head. See CrewSummon.
            val assembling = player as? ServerPlayer
            val crewAtAssembly = assembling?.let { selectionAtAssembly ?: bindingsAtAssembly[it.uuid] }
            val settledHelm = level.getBlockEntity(BlockPos.of(crewStation)) as? ShipHelmBlockEntity
            if (assembling != null && crewAtAssembly != null && settledHelm != null) {
                // A refusal does NOT undo the assembly. The ship is built and named either way; only the crew
                // stayed behind, and the captain is told why so they can call them with the button once they
                // have the fare. Refusing the whole assembly over a crew would be a far worse trade.
                CrewSummon.bring(level, assembling, loadedShip, settledHelm, crewAtAssembly, crewStation)
                    ?.let { PathMessages.send(assembling, it, PathMessages.Kind.ERROR) }
            }
        }

        val loaded = level.shipObjectWorld.loadedShips.getById(shipId)
        if (loaded != null) {
            applyControl(loaded)
        } else {
            level.server.executeIf({ level.shipObjectWorld.loadedShips.getById(shipId) != null }) {
                level.shipObjectWorld.loadedShips.getById(shipId)?.let { loadedShip ->
                    applyControl(loadedShip)
                }
            }
        }
    }

    /**
     * The world-space box the collected blocks occupy, with a block of slack on every side.
     *
     * [EntityShipCollisionUtils.isInWorldFreeze] tests an entity's POSITION POINT, not its bounding box, and
     * someone standing on the top deck has their feet at exactly the hull's upper face -- on the boundary,
     * where a strict test is a coin flip. The slack is what makes standing on deck unambiguous, and it also
     * covers a mob mid-step off the gunwale.
     *
     * [ShipAssembler.collectBlockPositions] always seeds the set with the helm, so it is never empty.
     */
    private fun worldFootprint(blockPositions: Set<BlockPos>): AABBd {
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        var maxZ = Int.MIN_VALUE
        for (pos in blockPositions) {
            if (pos.x < minX) minX = pos.x
            if (pos.y < minY) minY = pos.y
            if (pos.z < minZ) minZ = pos.z
            if (pos.x > maxX) maxX = pos.x
            if (pos.y > maxY) maxY = pos.y
            if (pos.z > maxZ) maxZ = pos.z
        }
        // maxN + 1 is the far face of the block at maxN; the extra 1 on each side is the slack.
        return AABBd(
            minX - 1.0, minY - 1.0, minZ - 1.0,
            maxX + 2.0, maxY + 2.0, maxZ + 2.0
        )
    }

    /** Lift a ship that has just been built straight up by [by] blocks, at rest and on her heading. See [assemble]. */
    @OptIn(VsBeta::class)
    private fun liftHull(level: ServerLevel, ship: LoadedServerShip, by: Double) {
        val at = ship.transform
        vsCore.teleportShip(
            level.shipObjectWorld, ship,
            vsCore.newShipTeleportData(
                newPos = Vector3d(at.positionInWorld).add(0.0, by, 0.0),
                newRot = at.shipToWorldRotation,
                newVel = Vector3d(),
                newOmega = Vector3d(),
                newDimension = ship.chunkClaimDimension,
                // Pinned, so newPos moves the very point she is placed by now and every block rises by [by].
                newPosInShip = at.positionInShip
            )
        )
    }

    fun disassemble() {
        val ship = ship ?: return
        val level = level ?: return
        val control = control ?: return

        // Release this ship from any armada first: a welded ship must not tear down with a live joint (the
        // joint would reference a ship that no longer exists), and a child dragged by a weld can end up
        // tilted/out of position, which makes unfillShip relocate blocks out of the world's height range and
        // crash. Idempotent, so it's safe to call every waiting tick. See ArmadaBindings.
        if (level is ServerLevel) ArmadaBindings.releaseFromArmada(level, ship)

        if (!control.canDisassemble) {
            shouldDisassembleWhenPossible = true
            control.disassembling = true
            control.aligning = true
            return
        }

        // Everything the crew stand-down below needs, read while the ship still exists and while this block
        // entity is still the one holding the articles. The unfill relocates the wheel back into the world,
        // which resets THIS object exactly as an assembly does -- see the top of `assemble`.
        //
        // The crews to stand down are the CREW STATION's, not necessarily this wheel's: any helm can order the
        // teardown, and on a hull with several wheels the pressed one need not be the one keeping articles.
        // This wheel's own bindings are unioned in as the fallback for a ship that never recorded a station.
        //
        // EVERY captain's binding, not just one. Disassembly is nobody's action in particular -- the ship
        // comes apart for all of them at once.
        val crewStation = CrewStations.stationOf(level as ServerLevel, ship)
        val shipName = crewStation?.helmName?.string ?: helmName?.string

        // The master's name goes onto EVERY wheel, now -- while the ship still exists to walk, and while
        // these are still the shipyard block entities whose NBT the unfill below is about to carry out into
        // the world. This is the other half of the master-helm arrangement: assembly wiped the siblings so
        // the terminals could not disagree; disassembly hands each of them the identity, so every wheel
        // mined off this ship bears her name and any one of them can seed her next hull. Deliberately AFTER
        // the canDisassemble gate, so a deferred teardown stamps once, when it actually happens.
        //
        // The stamped list is for the refusal path below: an unfill the world declines leaves the ship
        // ASSEMBLED, and an assembled ship must not sail on with every terminal named.
        val masterStamp = shipName ?: ship.slug?.replace('-', ' ')
        val stampedWheels = ArrayList<ShipHelmBlockEntity>()
        if (masterStamp != null) {
            for (wheel in CrewStations.helmsAboard(level as ServerLevel, ship).orEmpty()) {
                // Pirate wheels keep their own papers, at teardown as at assembly.
                if (PirateHelm.gated(wheel.blockState)) continue
                if (wheel.helmName?.string == masterStamp) continue
                wheel.setHelmName(Component.literal(masterStamp))
                stampedWheels.add(wheel)
            }
        }
        val crewIdsAtTeardown = LinkedHashSet<UUID>().apply {
            crewStation?.let { addAll(it.crewBindings().values) }
            addAll(crewBindings().values)
        }
        val shipIdAtTeardown = ship.id
        val sailors = ShipCrew.aboard(level as ServerLevel, ship)

        // Where each crew member is standing, measured NOW. The stand-down itself deliberately waits until
        // after the unfill -- a refused unfill must not strand a crew in the articles -- but by then there
        // is no ship left to measure against, and a post is only meaningful in the ship's own frame.
        // Measured in the lattice the unfill below is about to lay the ship into -- the same snapped matrix
        // and the same sub-block carry the blocks themselves get. "Where will they stand after the unfill,
        // minus where the wheel will" is exact by the same arithmetic that places the deck under them.
        //
        // Anchored on the crew station when there is one and on THIS wheel when there is not -- the same
        // fallback the crew's name takes, and for the same reason: a ship whose recorded station has gone
        // stale must still remember where its people were standing, or the fallback is a heap on the helm.
        val (plannedShipToWorld, plannedCarry) = ShipAssembler.unfillPlan(ship, this.blockPos, level as ServerLevel)
        val crewPosts = CrewMuster.postsInLattice(
            level as ServerLevel, ship, plannedShipToWorld, plannedCarry, crewStation?.blockPos ?: this.blockPos
        )

        val inWorld = ship.shipToWorld.transformPosition(this.blockPos.toJOMLD())

        // Fall-through hold through the teardown: the shipyard collision vanishes for a split second before the
        // world blocks become collidable, so the player / mobs / animals / armor stands would otherwise drop a
        // block. Hold every entity over the ship's world footprint BEFORE the unfill, and once more (a touch
        // longer) AFTER it, in case the world-side blocks need an extra moment to register. World-AABB keyed
        // because unfillShip removes the ship (its id can't be used); the box is captured now, while the ship is
        // still valid, and reused for both arms.
        val holdAABB = EntityShipCollisionUtils.worldAABBForShip(ship)
        EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 2_000_000_000L) // ~2s, mobs and other entities

        // The teardown is really happening now -- past the canDisassemble gate, so a deferred one waiting on
        // a ship to come to rest does not boot anybody early. The wheel is about to come back out into the
        // world as a different object, taking every open menu's reference with it.
        closeMenusOnThisHelm()

        val serverLevel = level as ServerLevel
        // Her dry pocket is cleared by unfillShip itself, once it is certain to go ahead: cleared here, a refusal
        // below left her assembled with no sub air.
        if (!ShipAssembler.unfillShip(serverLevel, ship, this.blockPos, BlockPos.containing(inWorld.x, inWorld.y, inWorld.z))) {
            // The hull doesn't fit under (or over) the world's height limit where it's floating, so it was left
            // alone rather than relocating blocks into a chunk section that doesn't exist. Hand control back --
            // otherwise the ship stays stuck aligning, retrying this every tick -- and say why, because from the
            // helm it just looks like the button stopped working.
            shouldDisassembleWhenPossible = false
            control.disassembling = false
            control.aligning = false
            // Un-stamp: the ship is still assembled, so the terminals go back to blank and the master keeps
            // the name alone. Only wheels the stamp actually CHANGED are in the list, so a name-bearing
            // master is never touched here.
            for (wheel in stampedWheels) wheel.setHelmName(null)
            val centre = ship.transform.positionInWorld
            for (player in serverLevel.players()) {
                if (player.distanceToSqr(centre.x(), centre.y(), centre.z()) < 128.0 * 128.0) {
                    player.displayClientMessage(Component.translatable("gui.vs_eureka.disassemble_out_of_world"), true)
                }
            }
            return
        }
        // ship.die() TODO i think we do need this no? or autodetecting on all air

        EntityShipCollisionUtils.markWorldFreeze(level, holdAABB, 2_000_000_000L)
        shouldDisassembleWhenPossible = false

        if (masterStamp != null) {
            logger.info(
                "[name] disassembly ship={} stamped '{}' onto {} wheels",
                shipIdAtTeardown, masterStamp, stampedWheels.size
            )
        }

        // Take the crew off the deck and into the articles, now that there is definitely no deck. Deliberately
        // AFTER the unfill rather than before it: the unfill can decline (a hull that will not fit under the
        // world's height limit is left assembled), and a crew stood down for a disassembly that then did not
        // happen would be villagers vanishing off a ship that is still floating.
        //
        // The box is the one captured above, because the ship is gone by now and cannot be asked where it was.
        // The crew have not moved -- they are world-space entities standing where the deck used to be, which is
        // where its blocks now are.
        //
        // Unlike mustering, this is nobody's action in particular: disassembly has no player behind it, so
        // every berthed villager on the hull is stood down, whoever signed them on and whichever wheel their
        // articles hang from. The ship comes apart for everybody at once.
        val report =
            CrewMuster.standDownShip(serverLevel, shipIdAtTeardown, holdAABB, crewIdsAtTeardown, crewPosts)
        if (report.stood > 0) {
            val who = if (report.stood == 1) "crew member is" else "crew are"
            val shipTitle = shipName ?: "she"
            for (sailor in sailors) {
                PathMessages.send(
                    sailor,
                    "${report.stood} $who back on the articles. They muster when $shipTitle sails again.",
                    PathMessages.Kind.GOOD, PathMessages.Topic.CREW_STAND_DOWN
                )
            }
        }
    }

    fun align() {
        val control = control ?: return
        control.aligning = !control.aligning
    }

    override fun setRemoved() {
        if (level?.isClientSide == false) {
            for (i in seats.indices) {
                seats[i].kill(level as ServerLevel)
            }
            seats.clear()
        }

        super.setRemoved()
    }

    fun sit(player: Player, force: Boolean = false): Boolean {
        // If player is already controlling the ship, open the helm menu
        if (!force && player.vehicle?.type == ValkyrienSkiesMod.SHIP_MOUNTING_ENTITY_TYPE && seats.contains(player.vehicle as ShipMountingEntity)) {
            player.openMenu(this)
            return true
        }

        return startRiding(player, force, blockPos, blockState, level as ServerLevel)
    }
    private val logger by logger()
}

/**
 * Reflective bridge to VS2's `ShipInfluenceOrientation.observeForward`, which records a ship's forward (bow)
 * direction so the influence-border faces (Front/Back/Left/Right) follow the helm. That class is a VS2 port
 * addition that isn't on the VS2 API version Eureka compiles against, so we resolve it reflectively against the
 * runtime jar (cached after the first call). On stock VS2 the class is absent and [seedForward] is a no-op.
 */
private object InfluenceOrientationBridge {
    private var resolved = false
    private var instance: Any? = null
    private var method: java.lang.reflect.Method? = null

    fun seedForward(shipId: Long, forward: Direction) {
        if (!resolved) {
            try {
                val clazz = Class.forName("org.valkyrienskies.mod.common.util.ShipInfluenceOrientation")
                instance = clazz.getField("INSTANCE").get(null)
                method = clazz.getMethod("observeForward", java.lang.Long.TYPE, Direction::class.java)
            } catch (e: ReflectiveOperationException) {
                method = null // stock VS2: no helm-oriented influence border to seed
            }
            resolved = true
        }
        try {
            method?.invoke(instance, shipId, forward)
        } catch (e: ReflectiveOperationException) {
            // best-effort: fall back to mount-time seeding (if present)
        }
    }
}
