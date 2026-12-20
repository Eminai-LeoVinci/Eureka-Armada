package org.valkyrienskies.eureka.gui.shiphelm

import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.DataSlot
import net.minecraft.world.item.ItemStack
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaScreens
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.blockentity.FIT_PERCENT_NONE
import org.valkyrienskies.eureka.blockentity.HANDLING_USABLE
import org.valkyrienskies.eureka.command.AssemblerPreferences
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.ship.ControlProfile
import org.valkyrienskies.eureka.ship.HandlingMode
import org.valkyrienskies.eureka.ship.ShipBearing
import org.valkyrienskies.eureka.ship.SwayTuning
import org.valkyrienskies.eureka.ship.SwayTunings
import org.valkyrienskies.eureka.ship.SpeedTuning
import org.valkyrienskies.eureka.ship.SpeedTunings
import org.valkyrienskies.eureka.ship.VerticalTuning
import org.valkyrienskies.eureka.ship.VerticalTunings
import kotlin.math.roundToInt

class ShipHelmScreenMenu(syncId: Int, playerInv: Inventory, private val blockEntity: ShipHelmBlockEntity?) :
    AbstractContainerMenu(EurekaScreens.SHIP_HELM.get(), syncId) {

    constructor(syncId: Int, playerInv: Inventory) : this(syncId, playerInv, null)

    // The player who opened this helm. Needed server-side to read/write that player's Eureka Auto-Shipwright
    // preferences (per-player, not per-ship). On the client this is the local player and is only used as a
    // harmless fallback -- the assembler checkbox states come from the synced DataSlot, not from here.
    private val player: Player = playerInv.player

    /**
     * Whether this menu is reading [helm] itself -- the object, not the position.
     *
     * Identity is the question that matters: a helm that assembles or disassembles is relocated, and the
     * menu keeps pointing at the discarded copy. That is exactly what this is used to find and close.
     */
    fun viewsHelm(helm: ShipHelmBlockEntity): Boolean = blockEntity === helm

    // Server->client sync of the ship's keep-active flag so the "Keep Active?" checkbox shows the real state.
    // On the server get() reads the live ship setting; on the client (blockEntity == null) it returns the
    // value pushed by set() via the vanilla data-slot sync. broadcastChanges() (per-tick) keeps it current.
    // Client-side mirrors of the server-authoritative stats, populated by the DataSlot set() calls below.
    private var syncedKeepActive = false
    private var syncedBlockLow = 0   // low 16 bits of the assembled block count
    private var syncedBlockHigh = 0  // remaining high bits (a DataSlot transmits only a 16-bit short)
    private var syncedTopSpeed = 0
    // Ship category, bit-packed: bits 0-3 the ControlProfile ordinal, bit4 "this vessel is a hybrid and can
    // switch", bit5 "the whole vessel is under water".
    private var syncedProfile = 0
    // (0.1.4) The Handling control (ShipHelmBlockEntity.handlingSlot): mode, usable, Dynamic size and heft.
    private var syncedHandling = 0
    private var syncedEnginePower = -1 // -1 = ship has no engines (helm shows "--")
    // bit0 cruising, bit1 speedArmed, bit2 turnArmed, bit3 verticalArmed, bit4 swayArmed, bit5 the ship is
    // making little enough headway to sway.
    private var syncedCruiseFlags = 0
    // Cruise readouts, each in signed thousandths split low/high (a DataSlot transmits only a 16-bit short):
    // speed m/s (+forward / -reverse), turn deg/s, vertical m/s (+up / -down).
    private var syncedCruiseSpeedLow = 0
    private var syncedCruiseSpeedHigh = 0
    private var syncedCruiseTurnLow = 0
    private var syncedCruiseTurnHigh = 0
    private var syncedCruiseVerticalLow = 0
    private var syncedCruiseVerticalHigh = 0
    private var syncedAssembler = 0    // bit0 enabled, bit1 floater, bit2 balloon, bit3 balloon Replace All
    // How far this ship's fitted floaters/balloons already sit over the recommendation, in percent, or
    // FIT_PERCENT_NONE when there is nothing to compare against.
    private var syncedFloaterFit = FIT_PERCENT_NONE
    private var syncedBalloonFit = FIT_PERCENT_NONE
    // Environment readouts for the per-category info boxes, in blocks; -1 = not known.
    private var syncedSeabed = -1
    private var syncedSurface = -1
    private var syncedGround = -1
    private var syncedShore = -1
    private var syncedFloaterBonus = 0 // transient "Auto Floaters + N%" textbox value (per-player)
    private var syncedBalloonBonus = 0 // transient "Auto Balloons + N%" textbox value (per-player)
    private var syncedMassLow = 0      // low 16 bits of the ship mass (kg) for the read-only weight box
    private var syncedMassHigh = 0     // remaining high bits (a DataSlot transmits only a 16-bit short)
    private var syncedAssembled = false // is THIS helm's ship assembled (authoritative, not the client raycast)
    private var syncedDamageSpeedLoss = 0 // percent of top speed lost to hull damage (0 = sound, hides suffix)
    private var syncedDamageSink = 0      // damage settle rate in TENTHS of m/s, as the physics applied it
    private var syncedDamageLostLow = 0   // blocks lost to damage, low 16 bits (counts can exceed a short)
    private var syncedDamageLostHigh = 0  // blocks lost to damage, high bits
    private var syncedIsChild = false   // is THIS helm's ship an armada child (its controls are read-only)
    private var syncedArmadaParent = 0  // bit0 leads an armada (has children), bit1 marked as parent by this player
    private var syncedHelmNumber = 0    // this wheel's "n of total" on its hull; 0 = not aboard a ship
    private var syncedHelmPos0 = 0      // the wheel's packed BlockPos in 16-bit chunks (see helmPos below)
    private var syncedHelmPos1 = 0
    private var syncedHelmPos2 = 0
    private var syncedHelmPos3 = 0
    private var syncedInHand = false // opened on a wheel in the hand: no ship, no position, no controls
    private var syncedAligning = false // is the ship snapping to the grid right now (the "Aligning" label)
    // The Turn pop-up: top speed in tenths of a deg/s, the three times in hundredths of a second (-1 = no
    // ship), and a bit per value the ship has set for itself. See ShipHelmBlockEntity.turnTopTenths.
    private var syncedTurnTop = -1
    private var syncedTurnHold = -1
    private var syncedTurnRamp = -1
    private var syncedTurnCutoff = -1
    private var syncedTurnOwn = 0
    // The Sway box's value, signed thousandths of a m/s split low/high like the other cruise readouts.
    private var syncedCruiseSwayLow = 0
    private var syncedCruiseSwayHigh = 0
    // The Sway Handling pop-up: the gate and the top sway speed in hundredths of a m/s, the two cuts in whole
    // percent (-1 = no ship), and a bit per value the ship has set for itself. See
    // ShipHelmBlockEntity.swayGateHundredths.
    private var syncedSwayGate = -1
    private var syncedSwayTop = -1
    private var syncedSwayTurnCut = -1
    private var syncedSwaySpeedCut = -1
    private var syncedSwayOwn = 0
    // (N19) The Flight Off box: ticked, clickable, the vessel has a balloon. See ShipHelmBlockEntity.flightLockFlags.
    // (N19/N20 review) And ticked but waiting to take hold (FLIGHT_BOX_WAITING).
    private var syncedFlightBox = 0
    // (speed) The Speed Handling pop-up: her six times in hundredths of a second (-1 = no ship), and a bit per value
    // the ship has set for herself. See ShipHelmBlockEntity.speedHundredths.
    private val syncedSpeed = IntArray(SpeedTuning.FIELDS) { -1 }
    private var syncedSpeedOwn = 0
    // (S15 box) The Submarine box: bit 0 ticked, bit 1 clickable. See ShipHelmBlockEntity.submarineBoxFlags.
    private var syncedSubmarineBox = 0
    // (N36) The Climb Handling and Dive Handling pop-ups: each set's five values in hundredths of a m/s or a second
    // (-1 = no ship), and a bit per value the ship has set for herself. See ShipHelmBlockEntity.climbHundredths.
    private val syncedClimb = IntArray(VerticalTuning.FIELDS) { -1 }
    private var syncedClimbOwn = 0
    private val syncedDive = IntArray(VerticalTuning.FIELDS) { -1 }
    private var syncedDiveOwn = 0

    /** "2/8" for the header, or null when this wheel is not on a ship and so is not one of anything. */
    val helmNumber: String?
        get() = ShipBearing.unpackNumber(blockEntity?.fittingNumber ?: syncedHelmNumber)

    /** (0.1.4) How many helms this wheel's hull carries, off the same synced int; 0 when it is not on a ship. */
    val helmTotal: Int
        get() = ShipBearing.unpackTotal(blockEntity?.fittingNumber ?: syncedHelmNumber)

    /**
     * The wheel this menu is open on, as the SERVER said -- or null on a client mirror the slots have not
     * reached yet. `0L` decodes to the origin at y=0, where no wheel lives, so treating the unsynced zero
     * as "not yet" costs nothing real. Never changes while the menu lives: a relocation closes menus.
     */
    /**
     * Whether this menu is reading a wheel in the player's HAND. Server-side the null block entity says so
     * directly; on the client it is the synced slot, because there the block entity is always null.
     */
    val inHand: Boolean get() = if (blockEntity != null) false else syncedInHand

    val helmPos: BlockPos?
        get() {
            blockEntity?.let { return it.blockPos }
            val packed = (syncedHelmPos0.toLong() and 0xFFFFL) or
                ((syncedHelmPos1.toLong() and 0xFFFFL) shl 16) or
                ((syncedHelmPos2.toLong() and 0xFFFFL) shl 32) or
                ((syncedHelmPos3.toLong() and 0xFFFFL) shl 48)
            return if (packed == 0L) null else BlockPos.of(packed)
        }

    init {
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity?.keepActive ?: syncedKeepActive) 1 else 0
            override fun set(value: Int) { syncedKeepActive = value == 1 }
        })
        // Assembled block count, split across two slots (a single DataSlot is a 16-bit short, but counts
        // can reach maxShipBlocks = 50000). The split also stays correct if the sync width is a full int.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.assembledBlockCount ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedBlockLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.assembledBlockCount ?: 0) ushr 16
            override fun set(value: Int) { syncedBlockHigh = value }
        })
        // Estimated top speed in m/s (already small -- fits one slot).
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.estimatedTopSpeed ?: 0
            override fun set(value: Int) { syncedTopSpeed = value }
        })
        // Damage readouts for the "... from Damage" suffixes: speed loss %, settle rate (tenths of m/s),
        // and blocks lost (split like the block count -- a big ship can lose more than a short holds).
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.damageSpeedLossPercent ?: 0
            override fun set(value: Int) { syncedDamageSpeedLoss = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.damageSinkTenths ?: 0
            override fun set(value: Int) { syncedDamageSink = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.damageBlocksLost ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedDamageLostLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.damageBlocksLost ?: 0) ushr 16
            override fun set(value: Int) { syncedDamageLostHigh = value }
        })
        // Ship category (per-ship, derived) so the tab strip can show which one is live, whether this vessel
        // is a hybrid that can switch, and whether it is under water.
        addDataSlot(object : DataSlot() {
            override fun get(): Int {
                val be = blockEntity ?: return 0
                var f = be.controlProfile.ordinal
                if (be.isHybridVessel) f = f or 0x10
                if (be.isSubmerged) f = f or 0x20
                if (be.hasPressureHull) f = f or 0x40
                return f
            }
            override fun set(value: Int) { syncedProfile = value }
        })
        // (0.1.4) The Handling control: her mode, whether it can be changed here, and the size Dynamic reads her as.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.handlingSlot ?: 0
            override fun set(value: Int) { syncedHandling = value }
        })
        // Engine power (fuel-tank %) 0..100, or -1 when the ship has no engines.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.let { if (it.engineCount > 0) it.enginePowerPercent else -1 } ?: -1
            override fun set(value: Int) { syncedEnginePower = value }
        })
        // Cruise state flags (bit-packed) so the master + 3 arm checkboxes reflect the live per-ship cruise.
        addDataSlot(object : DataSlot() {
            override fun get(): Int {
                val be = blockEntity ?: return 0
                var f = 0
                if (be.cruising) f = f or 1
                if (be.cruiseSpeedArmed) f = f or 2
                if (be.cruiseTurnArmed) f = f or 4
                if (be.cruiseVerticalArmed) f = f or 8
                if (be.cruiseSwayArmed) f = f or 0x10
                if (be.swayAllowed) f = f or 0x20
                return f
            }
            override fun set(value: Int) { syncedCruiseFlags = value }
        })
        // Current latched cruise values in THOUSANDTHS of a unit (signed m/s or deg/s * 1000) for the textbox
        // readouts, so the client can show three decimals. At that scale a value no longer fits the 16-bit
        // short a DataSlot transmits -- a 45 m/s ship alone is 45000 against a ceiling of 32767 -- so each
        // one is split low/high the same way the block count and ship mass above are. Splitting all three
        // rather than only speed keeps a raised baseImpulseDescendRate or turn cap from silently wrapping
        // its readout negative.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseSpeedThousandths ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedCruiseSpeedLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseSpeedThousandths ?: 0) shr 16
            override fun set(value: Int) { syncedCruiseSpeedHigh = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseTurnThousandths ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedCruiseTurnLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseTurnThousandths ?: 0) shr 16
            override fun set(value: Int) { syncedCruiseTurnHigh = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseVerticalThousandths ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedCruiseVerticalLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseVerticalThousandths ?: 0) shr 16
            override fun set(value: Int) { syncedCruiseVerticalHigh = value }
        })
        // Whether THIS helm's ship is assembled, server-authoritative: the client's blockEntity is null so it
        // can't tell, and the cruise/mode/action buttons gate on this instead of the fragile client raycast.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity?.assembled == true) 1 else 0
            override fun set(value: Int) { syncedAssembled = value == 1 }
        })
        // Eureka Auto-Shipwright preferences (per-player, bit-packed): master + floater + balloon + Replace All.
        addDataSlot(object : DataSlot() {
            override fun get(): Int {
                if (blockEntity == null) return 0
                val p = AssemblerPreferences.get(player.uuid)
                var f = 0
                if (p.enabled) f = f or 1
                if (p.floater) f = f or 2
                if (p.balloon) f = f or 4
                if (p.balloonReplaceAll) f = f or 8
                // (0.1.4) The Auto-Shipwright fitted her balloons: the balloon box reads Fit Sails (a property of the ship).
                if (blockEntity?.fittedSailsShown == true) f = f or 16
                return f
            }
            override fun set(value: Int) { syncedAssembler = value }
        })
        // How far the ASSEMBLED ship already sits over the recommended floater/balloon counts, in percent --
        // the "now +N%" beside each Fit row. Small signed values, one slot each.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.floaterFitPercent ?: FIT_PERCENT_NONE
            override fun set(value: Int) { syncedFloaterFit = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.balloonFitPercent ?: FIT_PERCENT_NONE
            override fun set(value: Int) { syncedBalloonFit = value }
        })
        // Environment readouts for the per-category info boxes. -1 = not known; the screen draws those as "--".
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.seabedDistance ?: -1
            override fun set(value: Int) { syncedSeabed = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.surfaceDistance ?: -1
            override fun set(value: Int) { syncedSurface = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.groundDistance ?: -1
            override fun set(value: Int) { syncedGround = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.shoreDistance ?: -1
            override fun set(value: Int) { syncedShore = value }
        })
        // The two manual bonus percentages (per-player, 0..MAX_BONUS -- fit one slot each). They reset to 0
        // server-side after a successful assemble, and this sync pushes that 0 back so the textboxes clear.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity == null) 0 else AssemblerPreferences.get(player.uuid).floaterBonusPercent
            override fun set(value: Int) { syncedFloaterBonus = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity == null) 0 else AssemblerPreferences.get(player.uuid).balloonBonusPercent
            override fun set(value: Int) { syncedBalloonBonus = value }
        })
        // Ship mass (kg), split across two slots like the block count (a DataSlot is a 16-bit short but a heavy
        // ship's mass easily exceeds that). 0 when this helm has no ship yet.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.shipMass ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedMassLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.shipMass ?: 0) ushr 16
            override fun set(value: Int) { syncedMassHigh = value }
        })
        // Whether THIS helm's ship is an armada child (server-authoritative). The screen greys out the ship's
        // controls when set; the client's blockEntity is null so it relies on this synced flag.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity?.isArmadaChild == true) 1 else 0
            override fun set(value: Int) { syncedIsChild = value == 1 }
        })
        // Armada Parent checkbox state, bit-packed: it ticks either because this ship really leads an armada
        // (bit0) or because this player has only just marked it as the parent to bind to (bit1, per-player --
        // hence read against the opener, not globally).
        addDataSlot(object : DataSlot() {
            override fun get(): Int {
                val be = blockEntity ?: return 0
                var f = 0
                if (be.isArmadaParent) f = f or 1
                if (be.isArmadaParentMarkedBy(player)) f = f or 2
                return f
            }
            override fun set(value: Int) { syncedArmadaParent = value }
        })
        // APPENDED: data slots are matched by index, so new slots go at the END, never inserted above.
        // Stamped once at open (see ShipHelmBlockEntity.fittingNumber) rather than recomputed here -- this
        // getter runs on every broadcast, and a hull walk at that rate would be absurd for a label that
        // never moves.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.fittingNumber ?: 0
            override fun set(value: Int) { syncedHelmNumber = value }
        })
        // The wheel's own position, in 16-bit chunks -- the mass/blockCount idiom, because A SLOT TRANSMITS
        // A SHORT. The screen's crosshair raycast is a GUESS at which wheel this menu is on, and it guesses
        // wrong exactly when it matters: a seated player's frozen camera points anywhere, and sit() opens
        // this menu with no aim at all. A wrong guess made the screen skip both authoritative name sources
        // and fall back to the client's frozen Ship.slug -- the rare generated-name flicker on open.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = ((blockEntity?.blockPos?.asLong() ?: 0L) and 0xFFFFL).toInt()
            override fun set(value: Int) { syncedHelmPos0 = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (((blockEntity?.blockPos?.asLong() ?: 0L) ushr 16) and 0xFFFFL).toInt()
            override fun set(value: Int) { syncedHelmPos1 = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (((blockEntity?.blockPos?.asLong() ?: 0L) ushr 32) and 0xFFFFL).toInt()
            override fun set(value: Int) { syncedHelmPos2 = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (((blockEntity?.blockPos?.asLong() ?: 0L) ushr 48) and 0xFFFFL).toInt()
            override fun set(value: Int) { syncedHelmPos3 = value }
        })
        // Whether this menu was opened on a wheel in the HAND rather than one in the world. Read from the
        // server's copy, where a null block entity means exactly that -- the client's is always null and
        // so can never tell the two apart on its own. The screen greys everything a ship would answer and
        // leaves the two a bare wheel answers for itself: its name, and the articles.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity == null) 1 else 0
            override fun set(value: Int) { syncedInHand = value == 1 }
        })
        // Whether the ship is snapping herself to the grid right now. The screen draws an "Aligning" label
        // off this, and it never once appeared: it used to be read straight off the block entity into a
        // `val` at construction time, and on the client the block entity is always null -- so the label was
        // reading a constant false, decided before the menu had even opened. Every other server-side fact
        // on this screen already travelled as a data slot; this one had simply never been added.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = if (blockEntity?.aligning == true) 1 else 0
            override fun set(value: Int) { syncedAligning = value == 1 }
        })
        // The Turn pop-up's four values and which of them are the ship's own. Appended, like every slot since
        // the helm number. Each fits one 16-bit slot: the largest is the default top speed of a hull a block
        // across, 2750 deg/s, and the times are clamped well inside it.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.turnTopTenths ?: -1
            override fun set(value: Int) { syncedTurnTop = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.turnHoldHundredths ?: -1
            override fun set(value: Int) { syncedTurnHold = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.turnRampHundredths ?: -1
            override fun set(value: Int) { syncedTurnRamp = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.turnCutoffHundredths ?: -1
            override fun set(value: Int) { syncedTurnCutoff = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.turnOwnFlags ?: 0
            override fun set(value: Int) { syncedTurnOwn = value }
        })
        // The Sway box's value, appended after the Turn pop-up's slots.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseSwayThousandths ?: 0) and 0xFFFF
            override fun set(value: Int) { syncedCruiseSwayLow = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = (blockEntity?.cruiseSwayThousandths ?: 0) shr 16
            override fun set(value: Int) { syncedCruiseSwayHigh = value }
        })
        // The Sway Handling pop-up's four values and which of them are the ship's own, appended in turn. The
        // speeds stop at the boat speed cap, a few thousand hundredths, well inside a 16-bit slot.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.swayGateHundredths ?: -1
            override fun set(value: Int) { syncedSwayGate = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.swayTopHundredths ?: -1
            override fun set(value: Int) { syncedSwayTop = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.swayTurnCutPct ?: -1
            override fun set(value: Int) { syncedSwayTurnCut = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.swaySpeedCutPct ?: -1
            override fun set(value: Int) { syncedSwaySpeedCut = value }
        })
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.swayOwnFlags ?: 0
            override fun set(value: Int) { syncedSwayOwn = value }
        })
        // (S15 box) The Submarine box, ticked and clickable, both the server's to decide. Appended, like every slot
        // since the helm number.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.submarineBoxFlags ?: 0
            override fun set(value: Int) { syncedSubmarineBox = value }
        })
        // (N19) The Flight Off box: ticked, clickable, and whether the vessel has a balloon, all the server's to
        // decide (ShipHelmBlockEntity.flightLockFlags). Appended, like every slot since the helm number.
        // (N19/N20 review) And whether it is ticked but waiting to take hold (FLIGHT_BOX_WAITING), in the same slot.
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.flightLockFlags ?: 0
            override fun set(value: Int) { syncedFlightBox = value }
        })
        // (speed) The Speed Handling pop-up's six times and which of them are the ship's own, appended in turn. Each is
        // clamped to 327.67 s at most (ShipHelmBlockEntity.swaySlot), inside a 16-bit slot.
        for (slot in 0 until SpeedTuning.FIELDS) {
            addDataSlot(object : DataSlot() {
                override fun get(): Int = blockEntity?.speedHundredths(slot) ?: -1
                override fun set(value: Int) { syncedSpeed[slot] = value }
            })
        }
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.speedOwnFlags ?: 0
            override fun set(value: Int) { syncedSpeedOwn = value }
        })
        // (N36) The Climb Handling and Dive Handling pop-ups' five values each and which of them are the ship's own,
        // appended in turn: the climb set, its flags, the dive set, its flags. Each is at most 20 s or 10 m/s, 2000
        // hundredths, inside a 16-bit slot.
        for (slot in 0 until VerticalTuning.FIELDS) {
            addDataSlot(object : DataSlot() {
                override fun get(): Int = blockEntity?.climbHundredths(slot) ?: -1
                override fun set(value: Int) { syncedClimb[slot] = value }
            })
        }
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.climbOwnFlags() ?: 0
            override fun set(value: Int) { syncedClimbOwn = value }
        })
        for (slot in 0 until VerticalTuning.FIELDS) {
            addDataSlot(object : DataSlot() {
                override fun get(): Int = blockEntity?.diveHundredths(slot) ?: -1
                override fun set(value: Int) { syncedDive[slot] = value }
            })
        }
        addDataSlot(object : DataSlot() {
            override fun get(): Int = blockEntity?.diveOwnFlags() ?: 0
            override fun set(value: Int) { syncedDiveOwn = value }
        })
    }

    // The Turn pop-up's values as synced above, in their display units (see ShipHelmBlockEntity.turnTopTenths).
    val turnTopTenths: Int get() = blockEntity?.turnTopTenths ?: syncedTurnTop
    val turnHoldHundredths: Int get() = blockEntity?.turnHoldHundredths ?: syncedTurnHold
    val turnRampHundredths: Int get() = blockEntity?.turnRampHundredths ?: syncedTurnRamp
    val turnCutoffHundredths: Int get() = blockEntity?.turnCutoffHundredths ?: syncedTurnCutoff
    val turnOwnFlags: Int get() = blockEntity?.turnOwnFlags ?: syncedTurnOwn

    // The Sway Handling pop-up's values as synced above (see ShipHelmBlockEntity.swayGateHundredths).
    val swayGateHundredths: Int get() = blockEntity?.swayGateHundredths ?: syncedSwayGate
    val swayTopHundredths: Int get() = blockEntity?.swayTopHundredths ?: syncedSwayTop
    val swayTurnCutPct: Int get() = blockEntity?.swayTurnCutPct ?: syncedSwayTurnCut
    val swaySpeedCutPct: Int get() = blockEntity?.swaySpeedCutPct ?: syncedSwaySpeedCut
    val swayOwnFlags: Int get() = blockEntity?.swayOwnFlags ?: syncedSwayOwn

    // (speed) The Speed Handling pop-up's values as synced above, in field order (ShipHelmBlockEntity.speedHundredths).
    val speedHundredths: IntArray
        get() = IntArray(SpeedTuning.FIELDS) { blockEntity?.speedHundredths(it) ?: syncedSpeed[it] }
    val speedOwnFlags: Int get() = blockEntity?.speedOwnFlags ?: syncedSpeedOwn

    // (N36) The Climb Handling and Dive Handling pop-ups' values as synced above, in field order
    // (ShipHelmBlockEntity.climbHundredths).
    val climbHundredths: IntArray
        get() = IntArray(VerticalTuning.FIELDS) { blockEntity?.climbHundredths(it) ?: syncedClimb[it] }
    val climbOwnFlags: Int get() = blockEntity?.climbOwnFlags() ?: syncedClimbOwn
    val diveHundredths: IntArray
        get() = IntArray(VerticalTuning.FIELDS) { blockEntity?.diveHundredths(it) ?: syncedDive[it] }
    val diveOwnFlags: Int get() = blockEntity?.diveOwnFlags() ?: syncedDiveOwn

    /** Server-authoritative, synced above: the ship is snapping to the grid, and the label should show. */
    val aligning: Boolean get() = blockEntity?.aligning ?: syncedAligning

    val keepActive: Boolean get() = blockEntity?.keepActive ?: syncedKeepActive
    // Server-authoritative, synced above: is this helm's ship assembled (the client's blockEntity is null).
    val assembled: Boolean get() = blockEntity?.assembled ?: syncedAssembled
    // Server-authoritative, synced above: is this helm's ship an armada child (controls read-only if so).
    val isArmadaChild: Boolean get() = blockEntity?.isArmadaChild ?: syncedIsChild

    // Whether the "Armada Parent" box shows ticked: this ship leads an armada, or the viewer has marked it as
    // the parent their next children bind to.
    val isArmadaParent: Boolean get() =
        blockEntity?.let { it.isArmadaParent || it.isArmadaParentMarkedBy(player) } ?: (syncedArmadaParent != 0)
    val blockCount: Int get() = blockEntity?.assembledBlockCount
        ?: ((syncedBlockHigh shl 16) or (syncedBlockLow and 0xFFFF))
    val topSpeed: Int get() = blockEntity?.estimatedTopSpeed ?: syncedTopSpeed
    // The damage suffixes' numbers. All zero on a sound ship, which is what hides the suffixes entirely.
    val damageSpeedLossPercent: Int get() = blockEntity?.damageSpeedLossPercent ?: syncedDamageSpeedLoss
    val damageSinkTenths: Int get() = blockEntity?.damageSinkTenths ?: syncedDamageSink
    val damageBlocksLost: Int get() = blockEntity?.damageBlocksLost
        ?: ((syncedDamageLostHigh shl 16) or (syncedDamageLostLow and 0xFFFF))

    // The category this vessel is actually steering by. The helm's tab strip follows this; clicking a tab is
    // a client-side view change only and never reaches the server, because nothing about the category is a
    // setting -- it is derived from what the ship is built out of.
    val controlProfile: ControlProfile get() =
        blockEntity?.controlProfile ?: PROFILES.getOrElse(syncedProfile and 0xF) { ControlProfile.BOAT }
    /** This vessel has both floaters and balloons, so its category changes with the waterline. */
    val isHybridVessel: Boolean get() = blockEntity?.isHybridVessel ?: (syncedProfile and 0x10 != 0)
    /** The whole vessel is under water. */
    val isSubmerged: Boolean get() = blockEntity?.isSubmerged ?: (syncedProfile and 0x20 != 0)
    /** (N19) The Flight Off box shows ticked: her lock on a ship, the wheel's copy before assembly. */
    val flightLockTicked: Boolean get() = flightBox and FLIGHT_BOX_TICKED != 0
    /** (N19) The Flight Off box can be clicked: to untick whenever it is ticked, to tick only on water or land. */
    val flightLockUsable: Boolean get() = flightBox and FLIGHT_BOX_USABLE != 0
    /** (N19) The vessel has a balloon; without one the box is grey, and its tooltip says why. */
    val flightLockBalloons: Boolean get() = flightBox and FLIGHT_BOX_BALLOONS != 0
    /** (N19/N20 review) Ticked but not holding yet: she is not afloat or resting, so her flight is still hers. */
    val flightLockWaiting: Boolean get() = flightBox and FLIGHT_BOX_WAITING != 0
    private val flightBox: Int get() = blockEntity?.flightLockFlags ?: syncedFlightBox
    /**
     * The vessel dives (S15 box, ShipHelmBlockEntity.hasPressureHull, pooled for an armada's lead): the Submarine
     * tab is live, and the sway note says so.
     */
    val hasPressureHull: Boolean get() = blockEntity?.hasPressureHull ?: (syncedProfile and 0x40 != 0)

    private val handlingBits: Int get() = blockEntity?.handlingSlot ?: syncedHandling
    /** (0.1.4) Her handling mode, for the Handling control. */
    val handlingMode: HandlingMode get() = HandlingMode.of(handlingBits and 3) ?: HandlingMode.DEFAULT
    /** (0.1.4) Whether the mode can be changed at this wheel. */
    val handlingUsable: Boolean get() = assembled && handlingBits and HANDLING_USABLE != 0
    /** (0.1.4) The size Dynamic reads her as: 0 Small, 1 Medium, 2 Large, 3 Massive. */
    val handlingSize: Int get() = (handlingBits ushr 3) and 3
    /** (0.1.4) Her heft, in percent. */
    val handlingHeft: Int get() = (handlingBits ushr 5) and 0x7F
    /** (S15 box) The Submarine box shows ticked: the wheel's setting before assembly, her own mark after. */
    val submarineTicked: Boolean
        get() = ((blockEntity?.submarineBoxFlags ?: syncedSubmarineBox) and SUB_BOX_TICKED) != 0
    /** (S15 box) The Submarine box can be clicked: only before assembly. On a ship it is locked. */
    val submarineUsable: Boolean
        get() = ((blockEntity?.submarineBoxFlags ?: syncedSubmarineBox) and SUB_BOX_USABLE) != 0

    // Environment readouts, in blocks; -1 = not known.
    val seabedDistance: Int get() = blockEntity?.seabedDistance ?: syncedSeabed
    val surfaceDistance: Int get() = blockEntity?.surfaceDistance ?: syncedSurface
    val groundDistance: Int get() = blockEntity?.groundDistance ?: syncedGround
    val shoreDistance: Int get() = blockEntity?.shoreDistance ?: syncedShore

    // Engine power: -1 (client mirror) or the real value; hasEngines tells the screen to show "--" vs "N%".
    val enginePower: Int get() = blockEntity?.let { if (it.engineCount > 0) it.enginePowerPercent else -1 } ?: syncedEnginePower
    val hasEngines: Boolean get() = enginePower >= 0

    // Cruise (read from the live block entity server-side, else the synced flags/values on the client).
    val cruising: Boolean get() = blockEntity?.cruising ?: (syncedCruiseFlags and 1 != 0)
    val cruiseSpeedArmed: Boolean get() = blockEntity?.cruiseSpeedArmed ?: (syncedCruiseFlags and 2 != 0)
    val cruiseTurnArmed: Boolean get() = blockEntity?.cruiseTurnArmed ?: (syncedCruiseFlags and 4 != 0)
    val cruiseVerticalArmed: Boolean get() = blockEntity?.cruiseVerticalArmed ?: (syncedCruiseFlags and 8 != 0)
    val cruiseSwayArmed: Boolean get() = blockEntity?.cruiseSwayArmed ?: (syncedCruiseFlags and 0x10 != 0)
    /** The ship is under her sway gate (Sway Handling), or already swaying. */
    val swayAllowed: Boolean get() = blockEntity?.swayAllowed ?: (syncedCruiseFlags and 0x20 != 0)
    // Thousandths of a unit (see the DataSlots above); the screen divides by 1000 for its three-decimal
    // display. Masking the low half discards the sign the short arrived with, so the high half restores it.
    val cruiseSpeed: Int get() = blockEntity?.cruiseSpeedThousandths
        ?: ((syncedCruiseSpeedHigh shl 16) or (syncedCruiseSpeedLow and 0xFFFF))
    val cruiseTurn: Int get() = blockEntity?.cruiseTurnThousandths
        ?: ((syncedCruiseTurnHigh shl 16) or (syncedCruiseTurnLow and 0xFFFF))
    val cruiseVertical: Int get() = blockEntity?.cruiseVerticalThousandths
        ?: ((syncedCruiseVerticalHigh shl 16) or (syncedCruiseVerticalLow and 0xFFFF))
    val cruiseSway: Int get() = blockEntity?.cruiseSwayThousandths
        ?: ((syncedCruiseSwayHigh shl 16) or (syncedCruiseSwayLow and 0xFFFF))

    // Eureka Auto-Shipwright prefs (per-player).
    val assemblerEnabled: Boolean get() = syncedAssembler and 1 != 0
    val assemblerFloater: Boolean get() = syncedAssembler and 2 != 0
    val assemblerBalloon: Boolean get() = syncedAssembler and 4 != 0
    val assemblerReplaceAll: Boolean get() = syncedAssembler and 8 != 0
    // (0.1.4) Her balloons were fitted by the Auto-Shipwright, so the balloon box is Fit Sails, Replace All forced on.
    val assemblerSails: Boolean get() = syncedAssembler and 16 != 0
    // "now +N%" per row; FIT_PERCENT_NONE when there's nothing to compare (no ship / no recommendation).
    val floaterFitPercent: Int get() = blockEntity?.floaterFitPercent ?: syncedFloaterFit
    val balloonFitPercent: Int get() = blockEntity?.balloonFitPercent ?: syncedBalloonFit
    // Manual per-assembly bonus percentages (server-side read live off the player's prefs, else the synced mirror).
    val assemblerFloaterBonus: Int get() = blockEntity?.let { AssemblerPreferences.get(player.uuid).floaterBonusPercent } ?: syncedFloaterBonus
    val assemblerBalloonBonus: Int get() = blockEntity?.let { AssemblerPreferences.get(player.uuid).balloonBonusPercent } ?: syncedBalloonBonus
    // Read-only ship mass (kg) for the "Ship's Weight" box; reassembled from the two synced halves on the client.
    val shipMass: Int get() = blockEntity?.shipMass ?: ((syncedMassHigh shl 16) or (syncedMassLow and 0xFFFF))

    override fun stillValid(player: Player): Boolean = true

    override fun clickMenuButton(player: Player, id: Int): Boolean {
        // A wheel in the hand answers for nothing but itself. Every ship control is refused by this one
        // line -- there is no ship, no position and nothing to steer -- with the articles carved out for
        // the same reason the armada-child lock carves them out below: reading a crew is not ship control.
        // The Rename control is not here at all; it travels as its own payload.
        if (blockEntity == null) {
            if (id != BUTTON_CREW_BOOK) return false
            if (!player.level().isClientSide) {
                val captain = player as? net.minecraft.server.level.ServerPlayer ?: return true
                val serverLevel = captain.level() as? net.minecraft.server.level.ServerLevel ?: return true
                captain.closeContainer()
                org.valkyrienskies.eureka.crew.ShipCrews.openArticlesInHand(serverLevel, captain)
            }
            return true
        }
        val server = !player.level().isClientSide

        // Pirate gate, door 9 of 14: the menu cannot OPEN on a pirate wheel, but a modified client can
        // still send clicks at one. Swallow everything server-side -- same shape as the armada-child
        // lock just below.
        if (server && PirateHelm.gated(blockEntity.blockState)) return true

        // A ship bound as an armada child is read-only from its own helm: swallow every ship-control action
        // server-side (the client greys these out too, but a modified client could still send the click). The
        // assembler + HUD ids are per-player prefs, not ship control, so they pass through. Only "/armada unbind"
        // (later, the helm's Child checkbox) releases it.
        if (server && blockEntity.isArmadaChild && isChildLockedButton(id)) return true

        // The typed numbers -- the cruise boxes and the Auto-Shipwright "+ N%" -- do not come this way; they
        // have their own payload. See receiveValue.

        // Assembler toggles are per-player and need no ship -- handle them before the ship-gated actions.
        when (id) {
            12 -> { if (server) AssemblerPreferences.setEnabled(player.uuid, !AssemblerPreferences.get(player.uuid).enabled); return true }
            13 -> { if (server) AssemblerPreferences.setFloater(player.uuid, !AssemblerPreferences.get(player.uuid).floater); return true }
            14 -> { if (server) AssemblerPreferences.setBalloon(player.uuid, !AssemblerPreferences.get(player.uuid).balloon); return true }
            17 -> { if (server) AssemblerPreferences.setBalloonReplaceAll(player.uuid, !AssemblerPreferences.get(player.uuid).balloonReplaceAll); return true }
        }

        if (id == 0 && !assembled && server) {
            blockEntity.assemble(player)
            return true
        }

        if (id == 1 && assembled && server) {
            blockEntity.align()
            return true
        }

        if (id == 3 && assembled && server && EurekaConfig.SERVER.allowDisassembly) {
            blockEntity.disassemble()
            return true
        }

        // "Keep Active?" checkbox -> toggle the ship's keep-active flag (same as /vs set-keep-active).
        if (id == 4 && server) {
            blockEntity.setKeepActive(!blockEntity.keepActive)
            return true
        }

        // Ids 2 and 5 were the Keep Name and Water Lock checkboxes, both since retired. Freed, not reused: a
        // stale client could still send either, and the wrong feature answering would be worse than silence.

        // The Crew & Operations book: close this menu and hand the player the articles -- the same screen
        // the crew key opens at the wheel. The close must run FIRST: the container-close packet has to land
        // before the manifest payload, or it closes the book it is meant to be replaced by. Deliberately
        // NOT child-locked -- reading the articles is not ship control. (Id 7 remains free; 6 and 7 were
        // the Advanced / Vanilla radio the ship-category tabs replaced.)
        if (id == BUTTON_CREW_BOOK) {
            if (server) {
                val captain = player as? net.minecraft.server.level.ServerPlayer ?: return true
                val serverLevel = captain.level() as? net.minecraft.server.level.ServerLevel ?: return true
                captain.closeContainer()
                org.valkyrienskies.eureka.crew.ShipCrews.openArticles(serverLevel, captain, blockEntity)
            }
            return true
        }

        // "Armada Parent" / "Armada Child" markers. 16 is deliberately NOT child-locked: unticking Child is how
        // a bound ship gets released, so it has to stay live at a child's otherwise read-only helm.
        if (id == 15 && server) { blockEntity.toggleArmadaParent(player); return true }
        if (id == 16 && server) { blockEntity.toggleArmadaChild(player); return true }

        // (S15 box) The Submarine box: tick and untick are two ids, each the state the player wants and never a flip,
        // so clicks that cross on the wire do not cancel out. Only an unassembled wheel takes either: see
        // ShipHelmBlockEntity.clickSubmarineBox.
        if (id == BUTTON_SUBMARINE_ON && server) { blockEntity.clickSubmarineBox(true); return true }
        if (id == BUTTON_SUBMARINE_OFF && server) { blockEntity.clickSubmarineBox(false); return true }

        // "Cruise Control" master -> toggle cruise; 9/10/11 arm the speed/turn/vertical sets, 18 the sway.
        if (id == 8 && server) { blockEntity.setCruise(!blockEntity.cruising); return true }
        if (id == 9 && server) { blockEntity.setCruiseAxis(0, !blockEntity.cruiseSpeedArmed); return true }
        if (id == 10 && server) { blockEntity.setCruiseAxis(1, !blockEntity.cruiseTurnArmed); return true }
        if (id == 11 && server) { blockEntity.setCruiseAxis(2, !blockEntity.cruiseVerticalArmed); return true }
        if (id == BUTTON_SWAY && server) { blockEntity.setCruiseAxis(3, !blockEntity.cruiseSwayArmed); return true }

        // (N19) The Flight Off box: tick and untick are two ids, each the state the player wants and never a flip, so
        // clicks that cross on the wire do not cancel out. The server rules on both (ShipHelmBlockEntity
        // .clickFlightLock): unticking always, ticking only on the water or the ground.
        if (id == BUTTON_FLIGHT_LOCK_ON && server) { blockEntity.clickFlightLock(true); return true }
        if (id == BUTTON_FLIGHT_LOCK_OFF && server) { blockEntity.clickFlightLock(false); return true }

        // (0.1.4) The Handling control: one id per mode, the state wanted rather than a flip.
        handlingModeOf(id)?.let { mode ->
            if (server && assembled) blockEntity.setHandlingMode(mode)
            return true
        }

        return super.clickMenuButton(player, id)
    }

    // Which helm buttons drive THIS ship (and so are locked while it's an armada child). The assembler toggles
    // (12/13/14/17) are per-player prefs, not ship control, so they stay usable at a child's helm.
    private fun isChildLockedButton(id: Int): Boolean = id in CHILD_LOCKED_IDS

    // One typed number, server-side, refused exactly where a click would be: at a wheel in the hand, at a
    // pirate wheel, and -- for the ship's own values, not the per-player "+ N%" -- at an armada child.
    private fun applyValue(player: Player, kind: Int, value: Double) {
        val helm = blockEntity ?: return
        if (player.level().isClientSide || PirateHelm.gated(helm.blockState)) return
        when (kind) {
            VALUE_FLOATER_BONUS -> AssemblerPreferences.setFloaterBonus(player.uuid, value.roundToInt())
            VALUE_BALLOON_BONUS -> AssemblerPreferences.setBalloonBonus(player.uuid, value.roundToInt())
            in VALUE_CRUISE..VALUE_CRUISE + 3 ->
                if (!helm.isArmadaChild) helm.setCruiseValue(kind - VALUE_CRUISE, value)
            in VALUE_SWAY..VALUE_SWAY + SwayTuning.RESET_ALL -> {
                val level = player.level() as? net.minecraft.server.level.ServerLevel ?: return
                if (!helm.isArmadaChild) SwayTunings.apply(level, helm, kind - VALUE_SWAY, value)
            }
            // (speed) The Speed Handling pop-up, refused where the Sway pop-up is.
            in VALUE_SPEED..VALUE_SPEED + SpeedTuning.RESET_ALL -> {
                val level = player.level() as? net.minecraft.server.level.ServerLevel ?: return
                if (!helm.isArmadaChild) SpeedTunings.apply(level, helm, kind - VALUE_SPEED, value)
            }
            // (N36) Climb Handling and Dive Handling, refused where the Speed pop-up is.
            in VALUE_CLIMB..VALUE_CLIMB + VerticalTuning.RESET_ALL -> {
                val level = player.level() as? net.minecraft.server.level.ServerLevel ?: return
                if (!helm.isArmadaChild) {
                    VerticalTunings.apply(level, helm, VerticalTuning.CLIMB, kind - VALUE_CLIMB, value)
                }
            }
            in VALUE_DIVE..VALUE_DIVE + VerticalTuning.RESET_ALL -> {
                val level = player.level() as? net.minecraft.server.level.ServerLevel ?: return
                if (!helm.isArmadaChild) {
                    VerticalTunings.apply(level, helm, VerticalTuning.DIVE, kind - VALUE_DIVE, value)
                }
            }
        }
    }

    override fun quickMoveStack(player: Player, index: Int): ItemStack {
        // Do nothing
        return ItemStack.EMPTY
    }

    companion object {
        val factory: (syncId: Int, playerInv: Inventory) -> ShipHelmScreenMenu = ::ShipHelmScreenMenu

        // Ship-control button ids locked while this helm's ship is an armada child (see isChildLockedButton):
        // 0 assemble, 1 align, 3 disassemble, 4 keep-active, 8 cruise master, 9/10/11 cruise speed/turn/vertical
        // arms, 18 the sway arm, 15 armada-parent (a child can't lead an armada). The typed cruise values are
        // refused the same way in applyValue. 16 (armada-child) is the one control a child keeps: it's the
        // release. 17 (Replace All) is a per-player preference like 12/13/14, so it isn't locked. 19 and 20, the
        // Submarine box's tick and untick (S15 box), are the ship's own setting like her other controls, so a child's
        // are locked too (the box is locked on any ship anyway).
        // (N19) 21, the Flight Off box's tick, is locked too: a child flies with her lead. (N19/N20 review) 22, its
        // untick, is not: a child may always clear her own box, so it cannot take hold when she is let go.
        private val CHILD_LOCKED_IDS = setOf(
            0, 1, 3, 4, 8, 9, 10, 11, 15, BUTTON_SWAY, BUTTON_SUBMARINE_ON, BUTTON_SUBMARINE_OFF,
            BUTTON_FLIGHT_LOCK_ON, BUTTON_HANDLING_DEFAULT, BUTTON_HANDLING_MANUAL, BUTTON_HANDLING_DYNAMIC
        )

        /** The Crew & Operations book. One of the two ids the old Advanced/Vanilla radio freed up. */
        const val BUTTON_CREW_BOOK = 6

        /** The Sway arm, the Boats tab's third cruise row. The other tabs' third row arms the vertical, 11. */
        const val BUTTON_SWAY = 18

        /**
         * (N19) The Flight Off box: tick it, and untick it, the state wanted rather than a flip. 21 and 22 on every
         * version, past 1.21.11's Submarine box (19 and 20), so the ids mean the same thing everywhere.
         */
        const val BUTTON_FLIGHT_LOCK_ON = 21
        const val BUTTON_FLIGHT_LOCK_OFF = 22

        /** (0.1.4) The Handling control: Default, Manual and Dynamic, one id each. Child-locked: a child runs no law. */
        const val BUTTON_HANDLING_DEFAULT = 23
        const val BUTTON_HANDLING_MANUAL = 24
        const val BUTTON_HANDLING_DYNAMIC = 25

        fun handlingButton(mode: HandlingMode): Int = when (mode) {
            HandlingMode.DEFAULT -> BUTTON_HANDLING_DEFAULT
            HandlingMode.MANUAL -> BUTTON_HANDLING_MANUAL
            HandlingMode.DYNAMIC -> BUTTON_HANDLING_DYNAMIC
        }

        fun handlingModeOf(id: Int): HandlingMode? = when (id) {
            BUTTON_HANDLING_DEFAULT -> HandlingMode.DEFAULT
            BUTTON_HANDLING_MANUAL -> HandlingMode.MANUAL
            BUTTON_HANDLING_DYNAMIC -> HandlingMode.DYNAMIC
            else -> null
        }

        /** (N19) The Flight Off box's data slot: ticked, clickable, and the vessel has a balloon. */
        const val FLIGHT_BOX_TICKED = 1
        const val FLIGHT_BOX_USABLE = 2
        const val FLIGHT_BOX_BALLOONS = 4
        /** (N19/N20 review) Ticked, but waiting to take hold until she is afloat or resting on the ground. */
        const val FLIGHT_BOX_WAITING = 8

        /**
         * (S15 box) The Submarine box: tick it, and untick it. The state wanted rather than a flip, so two players
         * clicking it at once, or a click on a box the server has not yet redrawn, cannot undo each other. The
         * server applies either only before assembly (ShipHelmBlockEntity.clickSubmarineBox).
         */
        const val BUTTON_SUBMARINE_ON = 19
        const val BUTTON_SUBMARINE_OFF = 20

        /** (S15 box) The Submarine box's data slot: bit 0 ticked, bit 1 clickable. */
        const val SUB_BOX_TICKED = 1
        const val SUB_BOX_USABLE = 2

        // Indexed by the low nibble of the synced category, so a value from a newer server can't throw.
        private val PROFILES = ControlProfile.values()

        /**
         * What a typed number is, on the wire: the four cruise boxes from VALUE_CRUISE up (speed m/s, turn
         * deg/s, vertical m/s, sway m/s -- the cruise axis is the kind less VALUE_CRUISE), the
         * Auto-Shipwright's two "+ N%" boxes, and the Sway Handling pop-up from VALUE_SWAY up (the SwayTuning
         * field is the kind less VALUE_SWAY, its RESET_ALL included). Append only.
         */
        const val VALUE_CRUISE = 0
        const val VALUE_FLOATER_BONUS = 4
        const val VALUE_BALLOON_BONUS = 5
        const val VALUE_SWAY = 6

        /** (speed) Speed Handling from here up: the SpeedTuning field is the kind less this, RESET_ALL too. */
        const val VALUE_SPEED = 11

        /**
         * (N36) Climb Handling from here up (18-23) and Dive Handling from [VALUE_DIVE] up (24-29): the VerticalTuning
         * field is the kind less each, RESET_ALL (all five back to her defaults) too. The helm_value payload carries
         * the kind as a signed byte, so kinds stay under 128.
         */
        const val VALUE_CLIMB = 18
        const val VALUE_DIVE = 24

        /**
         * Client: send one typed number to the helm menu open as the given container id. The menu lives in
         * :common and cannot reach the networking package, so it sends through this, which the Fabric client
         * installs -- the same seam the Turn pop-up uses (TurnTunings.clientSender).
         */
        @Volatile
        @JvmField
        var valueSender: (Int, Int, Double) -> Unit = { _, _, _ -> }

        /**
         * Server: a typed number from [player]'s helm menu.
         *
         * Its own payload rather than the menu's button channel, which is what carried these before: on 1.20.1
         * that channel sends the button id as a single byte, so a number packed into it reached a dedicated
         * server as its low byte -- and that could name a real button. Addressed by container id exactly as a
         * click is, so only the menu the player actually has open answers it.
         */
        fun receiveValue(player: Player, containerId: Int, kind: Int, value: Double) {
            if (player.isSpectator || value.isNaN() || value.isInfinite()) return
            val menu = player.containerMenu as? ShipHelmScreenMenu ?: return
            if (menu.containerId != containerId || !menu.stillValid(player)) return
            menu.applyValue(player, kind, value)
        }
    }
}
