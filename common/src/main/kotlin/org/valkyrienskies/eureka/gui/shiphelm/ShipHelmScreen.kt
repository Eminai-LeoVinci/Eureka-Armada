package org.valkyrienskies.eureka.gui.shiphelm

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.BlockItem
import net.minecraft.world.phys.BlockHitResult
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaConfigLoader
import org.valkyrienskies.eureka.blockentity.FIT_PERCENT_NONE
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewRoll
import org.valkyrienskies.eureka.crew.HelmNames
import org.valkyrienskies.eureka.gui.PadMenu
import org.valkyrienskies.eureka.gui.PadMenus
import org.valkyrienskies.eureka.ship.ControlProfile
import org.valkyrienskies.eureka.ship.HandlingMode
import org.valkyrienskies.eureka.ship.HelmCap
import org.valkyrienskies.eureka.ship.TurnTunings
import org.valkyrienskies.mod.common.getShipManagingPos
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Overhauled ship-helm menu. Fully code-drawn (no baked texture): a flat grey panel with dark borders, matching
 * the fill-drawn checkboxes/buttons. Layout, top-down / left-to-right:
 *  - title strip: "Name: <ship>" + a Rename control.
 *  - the SHIP-CATEGORY tab strip: Boats & Ships / Airships / Submarine.
 *  - three columns: Cruise Control (master + three arm checkboxes, each with a manual value box, labelled for
 *    the category on show), Display HUD (master + Speed/Altitude/Heading), Eureka Auto-Shipwright (master +
 *    Fit Floaters/Balloons with their +N% boxes, Replace All, and the ship's weight).
 *  - a divider, then miscellaneous toggles: Keep Active over the HUD switch on the left, Armada Parent over
 *    Armada Child in the middle, and the Submarine box at the far right (S15 box).
 *  - bottom row: three info boxes (Top Speed / Blocks / Dimensions) bottom-left, the Assemble/Align/Disassemble
 *    buttons centre, and three boxes bottom-right (Engine Power %, then two readouts chosen by category).
 *
 * The tab strip replaced the old Advanced / Vanilla radio, and it is a fundamentally different kind of control.
 * The radio was a SETTING: it wrote a flag on the ship. A tab is not -- a ship's category is derived from what
 * it is built out of (floaters, balloons, or both plus where the waterline is), so the strip FOLLOWS the ship
 * and snaps to whatever it currently is. Clicking another tab only changes what this screen draws; it never
 * reaches the server and never changes how the ship handles. The Submarine tab is dim and unselectable until
 * the submarine control law exists.
 *
 * Each category carries its own accent colour, which runs through the tab, the dividers and the info-box
 * borders, so a glance at the panel says what kind of ship you are standing on.
 */
class ShipHelmScreen(handler: ShipHelmScreenMenu, playerInventory: Inventory, text: Component) :
    AbstractContainerScreen<ShipHelmScreenMenu>(handler, playerInventory, text), PadMenu {

    private lateinit var assembleButton: ShipHelmButton
    private lateinit var alignButton: ShipHelmButton
    private lateinit var disassembleButton: ShipHelmButton

    private lateinit var boatTab: ShipHelmTab
    private lateinit var airshipTab: ShipHelmTab
    private lateinit var submarineTab: ShipHelmTab

    // Which category's panel is on show. Follows the ship (see updateButtons); clicking a tab peeks at
    // another one until the ship's own category changes, which snaps the view back.
    private var viewedTab = ControlProfile.BOAT
    private var lastActiveTab: ControlProfile? = null

    private lateinit var cruiseMasterCheckbox: ShipHelmCheckbox
    private lateinit var cruiseSpeedCheckbox: ShipHelmCheckbox
    private lateinit var cruiseTurnCheckbox: ShipHelmCheckbox
    private lateinit var cruiseVerticalCheckbox: ShipHelmCheckbox
    private lateinit var cruiseSpeedBox: EditBox
    private lateinit var cruiseTurnBox: EditBox
    private lateinit var cruiseVerticalBox: EditBox

    // The ▼ in front of each cruise checkbox, and the pop-ups they open: (speed) Speed Handling on the Speed row, Turn
    // Handling on the Turn row, and on the Boats tab's third row Sway Handling. (N36) The third row's ▼ opens Climb
    // Handling on the Airships tab and Dive Handling on the Submarine tab (thirdPopup).
    private lateinit var speedCaret: ShipHelmCaretButton
    private lateinit var turnCaret: ShipHelmCaretButton
    private lateinit var verticalCaret: ShipHelmCaretButton
    private lateinit var turnPopup: HandlingPopup
    private lateinit var swayPopup: HandlingPopup
    private lateinit var speedPopup: HandlingPopup
    private lateinit var climbPopup: HandlingPopup
    private lateinit var divePopup: HandlingPopup

    // What the third cruise row's tooltip says, kept so the tooltip is only rebuilt when that changes. See
    // updateSwayTip.
    private var thirdRowTipText: Component? = null

    private lateinit var crewBookButton: CrewBookButton

    /**
     * The crew list, and the button that calls whoever it is showing.
     *
     * The list is NOT a widget -- see [CrewDropdown] for why an open dropdown cannot be one -- so it is held
     * here and driven by hand from render, mouseClicked and mouseScrolled.
     */
    private lateinit var crewList: CrewDropdown
    private lateinit var summonButton: ShipHelmIconButton
    private lateinit var returnButton: ShipHelmIconButton

    /** The wheel the roll on screen was drawn up for, so a stale one is not shown against another helm. */
    private var rolledFor: Long? = null

    /**
     * The wheel a roll has already been asked for, so the ask happens once rather than every frame.
     *
     * Asked from the per-frame update rather than from `init` because [pos] comes off the crosshair, and the
     * crosshair need not have resolved the wheel by the time the screen is built. Asking on the first frame
     * that knows which wheel this is costs one packet and cannot miss.
     */
    private var askedRollFor: Long? = null
    private lateinit var hudCheckbox: ShipHelmCheckbox

    private lateinit var assemblerMasterCheckbox: ShipHelmCheckbox
    private lateinit var assemblerFloaterCheckbox: ShipHelmCheckbox
    private lateinit var assemblerBalloonCheckbox: ShipHelmCheckbox
    private lateinit var assemblerReplaceAllCheckbox: ShipHelmCheckbox
    private lateinit var assemblerFloaterBox: EditBox   // "Fit Floaters + N%" manual bonus
    private lateinit var assemblerBalloonBox: EditBox   // "Fit Balloons + N%" manual bonus
    private lateinit var shipWeightBox: EditBox         // read-only ship mass readout (not editable)
    private var weightBoxX = 0                          // absolute X, computed in init from the label width
    private var weightBoxW = 0

    private lateinit var keepActiveCheckbox: ShipHelmCheckbox
    private lateinit var armadaParentCheckbox: ShipHelmCheckbox
    private lateinit var armadaChildCheckbox: ShipHelmCheckbox
    // (N19) The Flight Off box, and the tooltip text it was last given (see updateFlightLockTip).
    private lateinit var flightLockCheckbox: ShipHelmCheckbox
    private var flightLockTipText: Component? = null
    // (0.1.4) The Handling row: Default, Manual, Dynamic. Tooltips are rebuilt only when what they say changes.
    private val handlingButtons = ArrayList<Pair<HandlingMode, ShipHelmSegmentButton>>()
    private var handlingTipState = -1

    // (S15 box) The Submarine box, and what its tooltip says (rebuilt only when that changes; see updateSubmarineTip).
    private lateinit var submarineCheckbox: ShipHelmCheckbox
    private var submarineTipText: Component? = null
    // (0.1.4) The helm count the Disassemble tooltip was last built for (see updateDisassembleTip); -1 = none yet.
    private var disassembleTipHelms = -1

    private lateinit var renameButton: ShipHelmIconButton
    private lateinit var renameBox: EditBox
    private var renaming = false

    // The raycast is only ever a GUESS at which wheel this menu is on -- see updateButtons, where the
    // server-synced position takes over -- so it is at least required to have actually hit a wheel here.
    // Unvalidated, a seated player's stray crosshair latched a deck block and the name sources went dark.
    private var pos = (Minecraft.getInstance().hitResult as? BlockHitResult)?.blockPos
        ?.takeIf { Minecraft.getInstance().level?.getBlockState(it)?.block is ShipHelmBlock }
    private var ship: Ship? = pos?.let { Minecraft.getInstance().level?.getShipManagingPos(it) }

    init {
        titleLabelX = 8
        titleLabelY = 7
        imageWidth = PANEL_WIDTH
        imageHeight = PANEL_HEIGHT
    }

    override fun init() {
        super.init()
        val x = (width - imageWidth) / 2
        val y = (height - imageHeight) / 2

        // region Ship-category tab strip
        // No button ids: selecting a tab is a view change on this client and nothing else.
        boatTab = addRenderableWidget(
            ShipHelmTab(
                x + tabX(0), y + TAB_Y, TAB_W, TAB_H, TAB_BOAT_TEXT, font,
                ShipHelmTab.ACCENT_BOAT, { tabState(ControlProfile.BOAT) }
            ) { viewedTab = ControlProfile.BOAT }
        )
        airshipTab = addRenderableWidget(
            ShipHelmTab(
                x + tabX(1), y + TAB_Y, TAB_W, TAB_H, TAB_AIRSHIP_TEXT, font,
                ShipHelmTab.ACCENT_AIRSHIP, { tabState(ControlProfile.AIRSHIP) }
            ) { viewedTab = ControlProfile.AIRSHIP }
        )
        submarineTab = addRenderableWidget(
            ShipHelmTab(
                x + tabX(2), y + TAB_Y, TAB_W, TAB_H, TAB_SUBMARINE_TEXT, font,
                ShipHelmTab.ACCENT_SUBMARINE, { tabState(ControlProfile.SUBMARINE) }
            ) { viewedTab = ControlProfile.SUBMARINE }
        )
        // Live only for a submarine (S15 box) -- see updateButtons.
        submarineTab.active = false
        // endregion

        // region Column 1: Cruise Control
        cruiseMasterCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL1_X, y + HEADER_Y, checkboxWidth(CRUISE_TEXT),
                CRUISE_TEXT, font, { menu.cruising }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 8) }
        )
        // The three arm checkboxes are RE-LABELLED per category (Speed/Rudder/Sway on a boat,
        // Airspeed/Yaw/Climb on an airship -- see applyAxisLabels), so the panel talks about the ship you are
        // actually on. The first two rows are the same axes throughout. The third is the vertical everywhere but
        // on a boat, which has no use for one and sways instead, so what that row shows and which button it
        // presses follow the tab on show (swayRow). Their hitboxes are sized from the widest label any category
        // uses, so a re-label never clips or leaves dead pixels.
        cruiseSpeedCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL1_SUB_X, y + cruiseRowY(0), widestAxisWidth(0),
                CRUISE_SPEED_TEXT, font, { menu.cruiseSpeedArmed }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 9) }
        )
        cruiseTurnCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL1_SUB_X, y + cruiseRowY(1), widestAxisWidth(1),
                CRUISE_TURN_TEXT, font, { menu.cruiseTurnArmed }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 10) }
        )
        cruiseVerticalCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL1_SUB_X, y + cruiseRowY(2), widestAxisWidth(2),
                CRUISE_VERTICAL_TEXT, font, { if (swayRow) menu.cruiseSwayArmed else menu.cruiseVerticalArmed }
            ) {
                minecraft?.gameMode?.handleInventoryButtonClick(
                    menu.containerId, if (swayRow) ShipHelmScreenMenu.BUTTON_SWAY else 11
                )
            }
        )
        cruiseSpeedBox = addCruiseBox(x + COL1_BOX_X, y + cruiseRowY(0))
        cruiseTurnBox = addCruiseBox(x + COL1_BOX_X, y + cruiseRowY(1))
        cruiseVerticalBox = addCruiseBox(x + COL1_BOX_X, y + cruiseRowY(2))
        // (speed) The Speed row's ▼ opens Speed Handling, on every tab (see updateButtons).
        speedCaret = addRenderableWidget(
            ShipHelmCaretButton(x + CARET_X, y + cruiseRowY(0), SPEED_POPUP_TEXT, { speedPopup.open }) {
                if (renaming) cancelRename()
                crewList.close()
                speedPopup.toggle()
            }
        ).also { it.active = false }
        turnCaret = addRenderableWidget(
            ShipHelmCaretButton(x + CARET_X, y + cruiseRowY(1), TURN_POPUP_TEXT, { turnPopup.open }) {
                if (renaming) cancelRename()
                crewList.close()
                turnPopup.toggle()
            }
        )
        // The third ▼ opens Sway Handling on the Boats tab. (N36) On the other two it opens that tab's vertical
        // handling: Climb Handling on the Airships tab, Dive Handling on the Submarine tab (thirdPopup), each where
        // updateButtons lets it.
        verticalCaret = addRenderableWidget(
            ShipHelmCaretButton(x + CARET_X, y + cruiseRowY(2), SWAY_POPUP_TEXT, { thirdPopup.open }) {
                if (renaming) cancelRename()
                crewList.close()
                thirdPopup.toggle()
            }
        ).also { it.active = false }
        // endregion

        // region Column 2: the Crew & Operations book
        // The four Display-HUD checkboxes lived here; the whole column now belongs to the book that opens
        // the articles -- the screen a captain actually works a crewed ship from -- and the HUD collapsed
        // into one switch in the misc rows below.
        crewBookButton = addRenderableWidget(
            CrewBookButton(x + BOOK_X, y + BOOK_Y, BOOK_W, BOOK_H, font) {
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, ShipHelmScreenMenu.BUTTON_CREW_BOOK)
            }
        )

        // The crew list hangs under the book, because both are about the same thing: who is aboard. Picking
        // from it costs nothing and moves nobody -- it tells the wheel which crew Assemble should bring, and
        // which crew the Summon button opposite would call.
        crewList = CrewDropdown(font, CREW_LIST_X, CREW_LIST_Y, CREW_LIST_W, CREW_LIST_H).also {
            it.placeholder = CREW_LIST_EMPTY_TEXT
            it.onPick = { key -> pos?.let { p -> CrewRoll.clientSelect(p.asLong(), key as? UUID) } }
        }

        summonButton = addRenderableWidget(
            ShipHelmIconButton(x + SUMMON_X, y + SUMMON_Y, SUMMON_W, SUMMON_H, SUMMON_TEXT, font) {
                val picked = crewList.selected as? UUID
                val helm = pos
                if (picked != null && picked != CrewRoll.NO_CREW && helm != null) {
                    CrewRoll.clientSummon(helm.asLong(), picked)
                }
            }
        )

        // Directly under Summon, because it is the same gesture backwards and belongs to the same crew. The
        // pair moved up against the book to make room for it -- see RETURN_Y for how little there was.
        returnButton = addRenderableWidget(
            ShipHelmIconButton(x + RETURN_X, y + RETURN_Y, RETURN_W, RETURN_H, RETURN_TEXT, font) {
                val picked = crewList.selected as? UUID
                val helm = pos
                if (picked != null && picked != CrewRoll.NO_CREW && helm != null) {
                    CrewRoll.clientReturn(helm.asLong(), picked)
                }
            }
        )


        // endregion

        // region Column 3: Eureka Auto-Shipwright (per-player, server-friendly)
        assemblerMasterCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL3_X, y + HEADER_Y, checkboxWidth(ASSEMBLER_TEXT),
                ASSEMBLER_TEXT, font, { menu.assemblerEnabled }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 12) }
        )
        assemblerFloaterCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL3_SUB_X, y + cruiseRowY(0), checkboxWidth(ASSEMBLER_FLOATER_TEXT),
                ASSEMBLER_FLOATER_TEXT, font, { menu.assemblerFloater }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 13) }
        )
        assemblerBalloonCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL3_SUB_X, y + cruiseRowY(1),
                maxOf(checkboxWidth(ASSEMBLER_BALLOON_TEXT), checkboxWidth(ASSEMBLER_SAILS_TEXT)),
                ASSEMBLER_BALLOON_TEXT, font, { menu.assemblerBalloon }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 14) }
        )
        // Balloons only. There is no floater equivalent on purpose: past the waterline, more floaters just make
        // a boat ride high and roll, whereas more balloons straightforwardly climb better -- so "all of them"
        // is a sensible thing to ask for on one and not the other.
        assemblerReplaceAllCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + COL3_SUB2_X, y + cruiseRowY(2), checkboxWidth(ASSEMBLER_REPLACE_ALL_TEXT),
                ASSEMBLER_REPLACE_ALL_TEXT, font, { menu.assemblerReplaceAll || menu.assemblerSails }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 17) }
        )
        // Per-assembly "+ N%" bonus boxes, right of each sub-toggle (committed on Enter, reset to 0% after assemble).
        assemblerFloaterBox = addPctBox(x + PCT_BOX_X, y + cruiseRowY(0))
        assemblerBalloonBox = addPctBox(x + PCT_BOX_X, y + cruiseRowY(1))
        // Read-only "Ship's Weight" readout, styled like the % boxes (black bg, grey border, white text).
        //
        // Column ONE now, on the row under the three cruise boxes, and sharing their exact geometry -- it is a
        // reading about the ship, which is what that column is, and it was only ever in the Auto-Shipwright
        // column because that is where there happened to be a gap. Moving it freed the right-hand slot for the
        // Summon button below.
        weightBoxX = x + WEIGHT_BOX_X
        weightBoxW = WEIGHT_BOX_W
        shipWeightBox = addRenderableWidget(
            EditBox(font, weightBoxX, y + cruiseRowY(3) + WEIGHT_LABEL_H, weightBoxW, PCT_BOX_H, Component.empty())
        ).also {
            it.setBordered(true)
            it.setEditable(false)
            it.setTextColorUneditable(WEIGHT_TEXT_COLOR)
            it.active = false // purely a display -- never focus/accept clicks
            it.value = "0"
        }
        // (0.1.4) The Handling row, under Ship's Weight: three segments, the lit one her mode. Each sends the mode it names
        // (the state wanted, never a flip). See HandlingMode.
        handlingButtons.clear()
        HandlingMode.entries.forEachIndexed { i, mode ->
            val button = addRenderableWidget(
                ShipHelmSegmentButton(
                    x + HANDLING_X + i * HANDLING_W, y + HANDLING_Y, HANDLING_W, HANDLING_H, handlingLabel(mode), font,
                    { menu.handlingMode == mode }, { accentOf(viewedTab) }
                ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, ShipHelmScreenMenu.handlingButton(mode)) }
            )
            handlingButtons.add(mode to button)
        }
        handlingTipState = -1
        // endregion

        // region Miscellaneous stack (below the divider)
        keepActiveCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + MISC_X, y + MISC_Y, checkboxWidth(KEEP_ACTIVE_TEXT),
                KEEP_ACTIVE_TEXT, font, { menu.keepActive }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 4) }
        )
        // Armada role markers, second misc column: tick Parent at the lead ship, then Child at each ship that
        // should fly in its formation. Mutually exclusive (see updateButtons).
        armadaParentCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + MISC2_X, y + MISC_Y, checkboxWidth(ARMADA_PARENT_TEXT),
                ARMADA_PARENT_TEXT, font, { menu.isArmadaParent }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 15) }
        )
        armadaChildCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + MISC2_X, y + MISC_Y + MISC_DY, checkboxWidth(ARMADA_CHILD_TEXT),
                ARMADA_CHILD_TEXT, font, { menu.isArmadaChild }
            ) { minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 16) }
        )
        // The whole piloted-ship HUD behind one switch, under Keep Active the way Child sits under Parent -- it
        // was a master and three sub-toggles that shipped OFF, so ticking the master alone showed nothing at
        // all. Client config, persisted immediately, exactly as the old cluster was.
        hudCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                x + MISC_X, y + MISC_Y + MISC_DY, checkboxWidth(DISPLAY_HUD_TEXT),
                DISPLAY_HUD_TEXT, font, { EurekaConfig.CLIENT.displayHud }
            ) { EurekaConfig.CLIENT.displayHud = !EurekaConfig.CLIENT.displayHud; EurekaConfigLoader.save() }
        )
        // (S15 box) The Submarine box, at the far right of the misc rows, its label ending flush with the readout
        // boxes below (MISC3_RIGHT). Placed from the label's drawn width, at the scale labels are drawn, so it stays
        // flush in any language. Ticked before assembly, it makes her a submarine if her helm is sealed in.
        // (N39) It and the Flight Off box under it share one left edge, taken from the wider of their two labels, so
        // the boxes line up and the wider label still ends flush. Each used to be placed from its own label, which
        // left the Submarine box 3 px left of the Flight Off box with the vanilla font.
        val subLabelW = Math.round(font.width(SUBMARINE_TEXT) * ShipHelmCheckbox.LABEL_SCALE)
        val flightLabelW = Math.round(font.width(FLIGHT_LOCK_TEXT) * ShipHelmCheckbox.LABEL_SCALE)
        val misc3X = x + MISC3_RIGHT - ShipHelmCheckbox.BOX - ShipHelmCheckbox.GAP - maxOf(subLabelW, flightLabelW)
        submarineCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                misc3X, y + MISC_Y,
                checkboxWidth(SUBMARINE_TEXT), SUBMARINE_TEXT, font, { menu.submarineTicked }
            ) {
                // The state wanted, not a flip: the opposite of what the box shows now.
                val id = when {
                    menu.submarineTicked -> ShipHelmScreenMenu.BUTTON_SUBMARINE_OFF
                    else -> ShipHelmScreenMenu.BUTTON_SUBMARINE_ON
                }
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, id)
            }
        )
        // (N19) The Flight Off box, in the misc rows' third column under the Submarine box (1.21.11; the same spot on
        // every version). (N39) It takes the column's one left edge (misc3X, above). Ticked, she cannot fly; the server
        // says when it may be clicked (menu.flightLockUsable) and checks again on the click.
        flightLockCheckbox = addRenderableWidget(
            ShipHelmCheckbox(
                misc3X,
                y + MISC_Y + MISC_DY,
                checkboxWidth(FLIGHT_LOCK_TEXT), FLIGHT_LOCK_TEXT, font, { menu.flightLockTicked }
            ) {
                // The state wanted, not a flip: the opposite of what the box shows now.
                val id = if (menu.flightLockTicked) ShipHelmScreenMenu.BUTTON_FLIGHT_LOCK_OFF
                else ShipHelmScreenMenu.BUTTON_FLIGHT_LOCK_ON
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, id)
            }
        )
        // endregion

        // region Action buttons (centre-bottom, resized smaller)
        assembleButton = addRenderableWidget(
            ShipHelmButton(x + BTN_X, y + btnRowY(0), BTN_W, BTN_H, ASSEMBLE_TEXT, font) {
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 0)
            }
        )
        alignButton = addRenderableWidget(
            ShipHelmButton(x + BTN_X, y + btnRowY(1), BTN_W, BTN_H, ALIGN_TEXT, font) {
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 1)
            }
        )
        disassembleButton = addRenderableWidget(
            ShipHelmButton(x + BTN_X, y + btnRowY(2), BTN_W, BTN_H, DISSEMBLE_TEXT, font) {
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, 3)
            }
        )
        // endregion

        // region Rename control
        renameBox = addRenderableWidget(
            EditBox(font, x + RENAME_BOX_X, y + RENAME_BOX_Y, RENAME_BOX_W, RENAME_BOX_H, RENAME_TEXT)
        ).also {
            it.setMaxLength(48)
            it.visible = false
        }
        renameButton = addRenderableWidget(
            ShipHelmIconButton(x + RENAME_BTN_X, y + RENAME_BTN_Y, RENAME_BTN_W, RENAME_BTN_H, RENAME_TEXT, font) {
                toggleRename()
            }
        )
        // endregion

        // region Handling pop-ups
        // Their boxes and buttons are children, so clicks and typing reach them, but not renderables: render
        // draws an open pop-up last, over everything it covers. Turn sends on its own payload, addressed by the
        // wheel's position. Sway rides the menu's value payload, like the cruise boxes.
        turnPopup = HandlingPopup(font, x, y, HandlingPopup.TURN, { this.focused = it }) { field, value ->
            pos?.let { TurnTunings.clientSender(it, field, value) }
        }
        turnPopup.widgets.forEach { addWidget(it) }
        swayPopup = HandlingPopup(font, x, y, HandlingPopup.SWAY, { this.focused = it }) { field, value ->
            ShipHelmScreenMenu.valueSender(menu.containerId, ShipHelmScreenMenu.VALUE_SWAY + field, value)
        }
        swayPopup.widgets.forEach { addWidget(it) }
        // (speed) Speed Handling rides the menu's value payload too, from VALUE_SPEED up. Its note names the halt key
        // and the sway keys by their bound names.
        speedPopup = HandlingPopup(font, x, y, HandlingPopup.SPEED, { this.focused = it }) { field, value ->
            ShipHelmScreenMenu.valueSender(menu.containerId, ShipHelmScreenMenu.VALUE_SPEED + field, value)
        }
        speedPopup.note = SPEED_NOTE
        speedPopup.widgets.forEach { addWidget(it) }
        // (N36) Climb Handling and Dive Handling ride it too, from VALUE_CLIMB and VALUE_DIVE up. Climb's note says
        // what else caps a climb, Dive's when her dive set is used.
        climbPopup = HandlingPopup(font, x, y, HandlingPopup.CLIMB, { this.focused = it }) { field, value ->
            ShipHelmScreenMenu.valueSender(menu.containerId, ShipHelmScreenMenu.VALUE_CLIMB + field, value)
        }
        climbPopup.note = CLIMB_NOTE
        climbPopup.widgets.forEach { addWidget(it) }
        divePopup = HandlingPopup(font, x, y, HandlingPopup.DIVE, { this.focused = it }) { field, value ->
            ShipHelmScreenMenu.valueSender(menu.containerId, ShipHelmScreenMenu.VALUE_DIVE + field, value)
        }
        divePopup.note = DIVE_NOTE
        divePopup.widgets.forEach { addWidget(it) }
        // endregion

        disassembleButton.active = EurekaConfig.SERVER.allowDisassembly
        // A resize runs init again (Screen.rebuildWidgets), and every widget above is new, with no tooltip: forget
        // the tooltip texts the old ones were given, so updateButtons gives the new ones theirs. (S45) The third row's
        // too, or after a resize the Sway row went without its tooltip until what it says changed.
        thirdRowTipText = null
        submarineTipText = null
        flightLockTipText = null
        disassembleTipHelms = -1
        updateButtons()
    }

    // A compact numeric edit box for a manual cruise value. Filtered to a signed decimal; committed on Enter
    // (encoded into a container button id -- the server clamps to what the ship can physically do and syncs the
    // result back). Hidden until wired visible by updateButtons.
    private fun addCruiseBox(bx: Int, by: Int): EditBox =
        addRenderableWidget(EditBox(font, bx, by, CRUISE_BOX_W, CRUISE_BOX_H, Component.empty())).also {
            it.setMaxLength(8) // "-28.000" plus headroom, now that values carry three decimals
            it.setBordered(true)
            it.setFilter { s -> s.matches(NUMERIC) }
        }

    // A compact "N%" bonus box for the assembler (whole non-negative percent, up to 3 digits + the % sign).
    // Committed on Enter into the assembler-bonus button channel; the server stores it on the player's prefs and
    // resets it to 0 once a ship is assembled. The filter tolerates the trailing % so the displayed value re-parses.
    private fun addPctBox(bx: Int, by: Int): EditBox =
        addRenderableWidget(EditBox(font, bx, by, PCT_BOX_W, PCT_BOX_H, Component.empty())).also {
            it.setMaxLength(4) // "999%"
            it.setBordered(true)
            it.setFilter { s -> s.matches(PERCENT) }
        }

    /**
     * Open the name box, or commit what is in it.
     *
     * This names the SHIP. The wheel's own name is a different thing entirely -- it names the CREW, and is
     * typed in the crew menu or on an anvil, not here.
     *
     * The typed value goes over a payload rather than `sendCommand("vs rename ...")`. That command is gated
     * behind an op permission in VS2, so the old button silently did nothing for an ordinary player on a
     * server; it only ever appeared to work because a single-player host is op. Slugging is left to the
     * server, which uses the same `HelmNames.slugOf` this screen compares against below.
     */
    private fun toggleRename() {
        if (!renaming) {
            renameBox.value = shipName() ?: ""
            renameBox.visible = true
            this.focused = renameBox
            renameBox.isFocused = true
            renaming = true
            renameButton.message = SAVE_TEXT
        } else {
            val typed = renameBox.value.trim()
            val helmPos = pos
            val s = ship
            if (menu.inHand) {
                // A wheel in the hand: the name goes on the STACK, and there is no position to send. Blank
                // is allowed to clear it here -- on a hull it is not, because a ship must answer to
                // something, but a blank wheel in a chest is an ordinary thing to want.
                if (typed != (shipName() ?: "")) HelmNames.clientItemNameSender(typed)
            } else if (helmPos != null && typed.isNotEmpty() && typed != (shipName() ?: "")) {
                HelmNames.clientShipSender(helmPos, typed)
                // Ask the server what it made of that, rather than trusting the optimistic echo below to be
                // the last word: the name is slugged and length-capped on the way in, so what was typed and
                // what the ship ends up called are not always the same string.
                askedRollFor = null
                // Shown until vs-core's own value comes back, so the box does not flicker to the old name for
                // the round trip. Only a hull has an id to key the echo on; a bare wheel reads its own name
                // straight off its block entity, which the server updates in the same breath.
                if (s != null) pendingNames[s.id] = typed
            }
            cancelRename()
        }
    }

    /**
     * This ship's name as a player reads it, or null if it has none.
     *
     * `slug` is the stored form and it cannot hold a space, so the dashes are shown back as the spaces they
     * stand in for -- what the player typed is what the player sees. A pending local edit wins until vs-core's
     * version of it arrives.
     */
    private fun shipName(): String? {
        // A wheel in the hand IS its name -- there is no hull, no slug and no block entity, only the stack.
        // Read live off the held item rather than cached, so a rename shows the moment the server answers.
        if (menu.inHand) {
            val mc = Minecraft.getInstance()
            val held = mc.player?.let { p ->
                InteractionHand.entries.map { p.getItemInHand(it) }
                    .firstOrNull { (it.item as? BlockItem)?.block is ShipHelmBlock }
            } ?: return null
            return held.get(DataComponents.CUSTOM_NAME)?.string?.takeIf { it.isNotBlank() }
        }
        val s = ship
        if (s == null) {
            // Placed, but not yet assembled: the wheel's own name, which is what it will call the hull it
            // assembles. Its block entity is right there on the client and syncs on every rename.
            val wheel = pos?.let { Minecraft.getInstance().level?.getBlockEntity(it) } as? ShipHelmBlockEntity
            return wheel?.helmName?.string?.takeIf { it.isNotBlank() }
        }
        pendingNames[s.id]?.let { return it.ifEmpty { null } }
        // The WHEEL's copy first. `Ship.slug` on the client is only ever what the ship was called when it
        // loaded -- VS2 does not push later renames -- so a ship named by anything the player did not just
        // type here (an assembly, another captain's rename) reads stale from it forever. The helm block entity
        // syncs, so its copy is the current one. Falls back to the ship for a wheel that has not sampled yet.
        // What the SERVER said this wheel calls the hull, which is the only answer that cannot be behind.
        //
        // Every other source here is a client copy that goes stale and stays stale. `Ship.slug` is frozen at
        // chunk-load time -- VS2 never pushes a rename -- and the wheel's own block-entity fields push only
        // when the SERVER's value changes, so a client that misses one update has nothing left to correct it.
        // On a hull with eight helms that showed as eight wheels disagreeing about the ship's name until the
        // world was reloaded, with the same wheel even answering differently on two visits.
        //
        // The roll is asked for as the menu opens and re-asked after a rename, which is exactly when the name
        // matters, so this is fresh whenever anybody is looking at it.
        crewRoll?.takeIf { it.helm == pos?.asLong() }?.shipName?.takeIf { it.isNotBlank() }?.let { return it }

        val helm = pos?.let { Minecraft.getInstance().level?.getBlockEntity(it) } as? ShipHelmBlockEntity
        return (helm?.shipSlug ?: s.slug)?.replace('-', ' ')
    }

    private fun cancelRename() {
        renaming = false
        renameBox.visible = false
        renameBox.isFocused = false
        if (this.focused === renameBox) this.focused = null
        renameButton.message = RENAME_TEXT
    }

    // Parse + send one cruise value box (axis 0 = speed, 1 = turn, 2 = vertical, 3 = sway). Blank / unparseable
    // is ignored (the box refreshes back to the live synced value). Then unfocus so updateButtons re-syncs the
    // clamped value.
    private fun commitCruiseBox(axis: Int, box: EditBox) {
        box.value.trim().toDoubleOrNull()?.let { v ->
            ShipHelmScreenMenu.valueSender(menu.containerId, ShipHelmScreenMenu.VALUE_CRUISE + axis, v)
        }
        box.isFocused = false
        if (this.focused === box) this.focused = null
    }

    private fun cruiseBoxAxis(box: EditBox): Int = when (box) {
        cruiseSpeedBox -> 0
        cruiseTurnBox -> 1
        else -> if (swayRow) 3 else 2
    }

    // The third cruise row is the Sway while the Boats tab is on show -- see init.
    private val swayRow: Boolean get() = viewedTab == ControlProfile.BOAT

    // (N36) The pop-up the third row's ▼ opens on the tab on show.
    private val thirdPopup: HandlingPopup
        get() = when (viewedTab) {
            ControlProfile.BOAT -> swayPopup
            ControlProfile.AIRSHIP -> climbPopup
            ControlProfile.SUBMARINE -> divePopup
        }

    // Parse + send one assembler bonus box (which 0 = floater, 1 = balloon). Strips the trailing '%', ignores a
    // blank/unparseable entry (the box refreshes back to the synced value), then unfocuses so it re-syncs.
    private fun commitPctBox(which: Int, box: EditBox) {
        box.value.trim().removeSuffix("%").toIntOrNull()?.let { pct ->
            ShipHelmScreenMenu.valueSender(
                menu.containerId,
                if (which == 0) ShipHelmScreenMenu.VALUE_FLOATER_BONUS else ShipHelmScreenMenu.VALUE_BALLOON_BONUS,
                pct.toDouble()
            )
        }
        box.isFocused = false
        if (this.focused === box) this.focused = null
    }

    private fun pctBoxWhich(box: EditBox): Int = if (box === assemblerFloaterBox) 0 else 1

    /**
     * The bumpers walk the category tab strip, exactly as clicking the tabs does -- a view change on this
     * client and nothing else. Read straight off the hardware (VS2's ShipGamepad), because a controller
     * mod's screen handling never reaches a custom screen. Submarines join the cycle when their tab is
     * live.
     *
     * (0.1.4) Not once Armada's Controlify compat is hooked up: it owns the pad then, and its own tab buttons reach [padTab]
     * through Armada's compat, while D-pad right snaps its cursor (Crews & Operations is a click away).
     */
    override fun containerTick() {
        super.containerTick()
        if (PadMenus.controlifyLoaded) return
        // Nothing under an open handling pop-up answers, the pad included.
        if (turnPopup.open || swayPopup.open || speedPopup.open || climbPopup.open || divePopup.open) return
        // D-pad right opens the book -- "choose", in the crew screens' pad language, and the one control
        // on this menu a pad player reaches for. Drained so the press cannot double as a deck gesture the
        // moment the screen closes underneath it.
        if (org.valkyrienskies.mod.client.ShipGamepad.dpadRightPressed() && crewBookButton.active) {
            minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, ShipHelmScreenMenu.BUTTON_CREW_BOOK)
            org.valkyrienskies.mod.client.ShipGamepad.drainPresses()
            return
        }
        when {
            org.valkyrienskies.mod.client.ShipGamepad.bumperRightPressed() -> padTab(1)
            org.valkyrienskies.mod.client.ShipGamepad.bumperLeftPressed() -> padTab(-1)
        }
    }

    /**
     * (0.1.4) The bumpers' step along Boats & Ships | Air Ships (| Submarine while her tab is live), wrapping, the
     * same view change a click on the tab makes. Inert under a handling pop-up; an open crew list folds first, as
     * it would under a click elsewhere.
     */
    override fun padTab(step: Int): Boolean {
        if (turnPopup.open || swayPopup.open || speedPopup.open || climbPopup.open || divePopup.open) return false
        val tabs = mutableListOf(ControlProfile.BOAT, ControlProfile.AIRSHIP)
        if (submarineTab.active) tabs.add(ControlProfile.SUBMARINE)
        val next = tabs[(tabs.indexOf(viewedTab).coerceAtLeast(0) + step).mod(tabs.size)]
        if (next == viewedTab) return false
        crewList.close()
        viewedTab = next
        PadMenus.tabClick()
        return true
    }

    /**
     * (0.1.4) D-pad up / down scroll the crew list while it is open, wherever the cursor is. Otherwise false: the
     * D-pad snaps Controlify's cursor between the buttons, as on any container screen.
     */
    override fun padScroll(notches: Int): Boolean {
        if (turnPopup.open || swayPopup.open || speedPopup.open || climbPopup.open || divePopup.open) return false
        return crewList.scrollBy(notches)
    }

    /**
     * Lay a fresh roll into the list, keeping the pick where it can be kept.
     *
     * A roll arrives after anything that changes it, and re-selecting the crew now aboard would quietly undo
     * a captain's pick between opening the menu and pressing Assemble. So an existing pick survives if it is
     * still on the list, and only a list with nothing picked falls back to whoever is aboard.
     */
    private fun applyRoll(roll: CrewRoll.Roll) {
        crewList.rows = roll.entries.map { entry ->
            CrewDropdown.Row(
                key = entry.id,
                label = entry.name,
                trailing = when {
                    entry.aboard -> CREW_LIST_ABOARD_TEXT.string
                    entry.fare > 0 -> "${entry.fare}◆"
                    else -> "${entry.heads}"
                }
            )
        }
        // "No crew" leads the list and is what an unpicked wheel falls back to. Defaulting to whoever
        // was aboard meant Assemble always had somebody selected whether the captain had chosen them or
        // not, so a hull could be built with a crew nobody meant to risk. Nobody is now a thing you can
        // pick, and the thing you get by not picking.
        crewList.rows = listOf(CrewDropdown.Row(CrewRoll.NO_CREW, NO_CREW_TEXT.string, "")) + crewList.rows
        val kept = crewList.selected
        if (kept == null || (kept != CrewRoll.NO_CREW && roll.entries.none { it.id == kept })) {
            crewList.selected = CrewRoll.NO_CREW
        }
        // The optimistic echo has done its job the moment the server answers. It used to be cleared by
        // comparing against `Ship.slug`, which on the client is frozen at load -- so for a ship renamed this
        // session the comparison never came true and the echo masked every later answer, this roll included.
        if (roll.shipName.isNotBlank()) ship?.let { pendingNames.remove(it.id) }
        rolledFor = roll.helm
    }

    private fun updateButtons() {
        // Which wheel is this menu on? The SERVER's answer, from the menu's synced slots, wins outright:
        // the crosshair raycast guesses wrong exactly when it matters (a seated player's frozen camera
        // points wherever it happened to point, and sit() opens this menu with no aim at all), and a wrong
        // `pos` skipped both authoritative name sources -- the roll match and the wheel's synced slug -- so
        // the title fell back to the client's frozen Ship.slug: the generated-name flicker, corrected on
        // reopen. The raycast survives only as a fallback for the beat before the slots arrive, and only
        // when it actually hit a wheel.
        val syncedPos = menu.helmPos
        if (syncedPos != null) {
            pos = syncedPos
        } else {
            val newPos = (Minecraft.getInstance().hitResult as? BlockHitResult)?.blockPos
            if (newPos != null && Minecraft.getInstance().level?.getBlockState(newPos)?.block is ShipHelmBlock) {
                pos = newPos
            }
        }
        val newShip = pos?.let { Minecraft.getInstance().level?.getShipManagingPos(it) }
        if (newShip != null) ship = newShip

        // Drop the local echo once vs-core's own value agrees with it -- from then on the ship is the single
        // source, and a stale echo would survive a rename made from anywhere else. Compared through the same
        // slugging the server applies, so "Going Merry" and `Going-Merry` are recognised as the same answer.
        ship?.let { sh ->
            val pending = pendingNames[sh.id]
            if (pending != null && HelmNames.slugOf(Component.literal(pending)) == sh.slug) {
                pendingNames.remove(sh.id)
            }
        }

        val isLookingAtShip = ship != null
        // A wheel read in the HAND answers for nothing but itself: no hull to steer, weigh or take apart,
        // and no position for anything to be sent about. Everything below folds through this, and the
        // server refuses the same set anyway on the null block entity -- this is the half a player sees.
        val inHand = menu.inHand
        // Whether THIS helm's ship is assembled, from the server-synced DataSlot -- NOT the crosshair raycast.
        // The raycast reads null while the menu is open at close range (the frozen camera points off-ship),
        // which used to grey out cruise / keep-active / the mode radio even on a fully assembled ship.
        val assembled = menu.assembled
        // A ship bound as an armada child is read-only from its own helm -- it's steered only by its parent, so
        // its controls grey out. The readouts (Top Speed / Blocks / Dimensions / Engine Power, and the cruise
        // value boxes) stay visible so the child can still be inspected. Only "/armada unbind" releases it.
        val childLocked = menu.isArmadaChild

        // The view follows the ship. Snapping only when the ship's OWN category changes is what makes peeking
        // work: click Airships on a boat and it stays there, but the moment the hull actually becomes an
        // airship (or you open the menu on a different ship) the panel goes back to telling the truth.
        val activeTab = menu.controlProfile
        // The Submarine tab is a real tab only for a vessel that can be one: a submarine (S15 box), her Submarine box
        // ticked when she was built, with a dry interior -- at an armada's lead, any ship of her formation, since the
        // dive is pooled (menu.hasPressureHull). A boat with a dry hold is still a boat.
        submarineTab.active = menu.hasPressureHull && !inHand
        if (!submarineTab.active && viewedTab == ControlProfile.SUBMARINE) viewedTab = activeTab
        // (N36) Not while a pop-up tied to the tab on show is open (Sway, Climb, Dive): the snap would shut it under
        // the player's hand and send what was half typed, and her category now flips at the water's edge (N38), just
        // where a climb or a rise gets tuned. lastActiveTab is left behind, so the view snaps once the pop-up shuts.
        if (lastActiveTab != activeTab && !swayPopup.open && !climbPopup.open && !divePopup.open) {
            lastActiveTab = activeTab
            viewedTab = activeTab
        }

        assembleButton.active = !assembled && !childLocked && !inHand
        disassembleButton.active = EurekaConfig.SERVER.allowDisassembly && assembled && !childLocked
        alignButton.active = disassembleButton.active
        updateDisassembleTip(assembled)

        applyAxisLabels(viewedTab)

        keepActiveCheckbox.active = assembled && !childLocked

        // Armada role markers are mutually exclusive: a child can't be marked parent, and a parent (real or
        // just marked) can't be ticked child. Both need an assembled ship, since a bond is between two ships.
        // Child is the ONE control an armada child keeps -- unticking it is how the ship gets released.
        armadaParentCheckbox.active = assembled && !childLocked
        armadaChildCheckbox.active = assembled && (childLocked || !menu.isArmadaParent)

        // (N19) The Flight Off box: on a ship, live while the server says it may be clicked (to untick whenever it
        // is ticked, to tick only on the water or the ground with a balloon aboard), grey before assembly (it shows the
        // wheel's copy) and in the hand. (N19/N20 review) On an armada child it shows her own setting, which her lead's
        // overrides while she is bound (the tooltip says so): grey unticked, like her other controls, but live while
        // ticked, so she can always clear it.
        flightLockCheckbox.active = menu.flightLockUsable && assembled && !inHand &&
            (!childLocked || menu.flightLockTicked)
        updateFlightLockTip(assembled, childLocked)
        updateHandling()

        // (S15 box) The Submarine box: free before assembly, locked once she is built, ticked or not -- the server
        // says which (menu.submarineUsable) and checks it again on the click. Grey on an armada child, like her other
        // controls, and in the hand, where there is nothing to assemble.
        submarineCheckbox.active = menu.submarineUsable && !childLocked && !inHand
        updateSubmarineTip()

        // Cruise needs a ship, and is locked on a child. The value boxes stay VISIBLE (read-only) for a child
        // so its speed/turn/vertical setpoints remain legible; they're editable only when the section is
        // actually usable.
        val cruiseUsable = assembled && !childLocked
        val cruiseVisible = assembled
        cruiseMasterCheckbox.active = cruiseUsable
        cruiseSpeedCheckbox.active = cruiseUsable
        cruiseTurnCheckbox.active = cruiseUsable
        // On the Boats tab the third row is the Sway, offered only to a boat under her sway gate. Peeking
        // at the Boats tab from another category shows it too, but grey: a sway is a boat's.
        val swayUsable = cruiseUsable && menu.controlProfile == ControlProfile.BOAT && menu.swayAllowed
        val thirdUsable = if (swayRow) swayUsable else cruiseUsable
        cruiseVerticalCheckbox.active = thirdUsable
        updateCruiseBox(cruiseSpeedBox, cruiseVisible, cruiseUsable, menu.cruiseSpeed)
        updateCruiseBox(cruiseTurnBox, cruiseVisible, cruiseUsable, menu.cruiseTurn)
        updateCruiseBox(cruiseVerticalBox, cruiseVisible, thirdUsable, if (swayRow) menu.cruiseSway else menu.cruiseVertical)
        updateSwayTip()

        // The Turn pop-up tunes the ship, so it opens wherever cruise can be set -- and only once the server
        // has sent the ship's values, which read -1 while there is no ship to read them off.
        val turnUsable = cruiseUsable && menu.turnTopTenths >= 0
        turnCaret.active = turnUsable
        turnPopup.update(
            turnUsable,
            intArrayOf(menu.turnTopTenths, menu.turnHoldHundredths, menu.turnRampHundredths, menu.turnCutoffHundredths),
            menu.turnOwnFlags
        )

        // Sway Handling opens from the Boats tab's Sway row wherever cruise can be set, at any speed: the gate it
        // sets is what greys the row itself.
        val swayTuneUsable = cruiseUsable && swayRow && menu.swayGateHundredths >= 0
        swayPopup.note = swayNote()
        swayPopup.update(
            swayTuneUsable,
            intArrayOf(menu.swayGateHundredths, menu.swayTopHundredths, menu.swayTurnCutPct, menu.swaySpeedCutPct),
            menu.swayOwnFlags
        )
        // (N36) Climb Handling opens from the Airships tab's Climb row wherever cruise can be set, on a vessel with a
        // balloon (her pooled balloons, as the Flight Off box reads them); Dive Handling from the Submarine tab's Dive
        // row, which is there only for a vessel that dives. Each once the server has sent her values, which read -1
        // while there is no ship to read them off. Neither stays open once its tab is no longer on show.
        val climbValues = menu.climbHundredths
        val climbTuneUsable = cruiseUsable && viewedTab == ControlProfile.AIRSHIP && menu.flightLockBalloons &&
            climbValues[0] >= 0
        climbPopup.update(climbTuneUsable, climbValues, menu.climbOwnFlags)
        val diveValues = menu.diveHundredths
        val diveTuneUsable = cruiseUsable && viewedTab == ControlProfile.SUBMARINE && menu.hasPressureHull &&
            diveValues[0] >= 0
        divePopup.update(diveTuneUsable, diveValues, menu.diveOwnFlags)
        // The third ▼ answers for the tab on show (thirdPopup): grey where that pop-up cannot open, named for it.
        verticalCaret.active = when (viewedTab) {
            ControlProfile.BOAT -> swayTuneUsable
            ControlProfile.AIRSHIP -> climbTuneUsable
            ControlProfile.SUBMARINE -> diveTuneUsable
        }
        verticalCaret.message = when (viewedTab) {
            ControlProfile.BOAT -> SWAY_POPUP_TEXT
            ControlProfile.AIRSHIP -> CLIMB_POPUP_TEXT
            ControlProfile.SUBMARINE -> DIVE_POPUP_TEXT
        }

        // (speed) Speed Handling opens from the Speed row's ▼ on every tab wherever cruise can be set, once the server
        // has sent her values, which read -1 while there is no ship to read them off -- like Turn's.
        val speedValues = menu.speedHundredths
        val speedTuneUsable = cruiseUsable && speedValues[0] >= 0
        speedCaret.active = speedTuneUsable
        speedPopup.update(speedTuneUsable, speedValues, menu.speedOwnFlags)

        // The book opens the articles, and a captain's crews exist whether or not anything is afloat -- so
        // it is live at every wheel, in the hand included. Unassembled it opens read-only, on the Crews tab.
        crewBookButton.active = true

        // The crew list, from the last roll the server sent for THIS wheel. Kept statically because the
        // payload arrives with no screen in hand; matched on the wheel so a roll drawn up at another helm
        // is never shown against this one.
        val helmKey = pos?.asLong()
        if (helmKey != null && askedRollFor != helmKey) {
            askedRollFor = helmKey
            // A snapshot, never a poll -- the same rule the crew manifest follows. Asked once per wheel; the
            // server sends a fresh one unprompted after anything that changes it.
            CrewRoll.clientAsk(helmKey)
        }
        val roll = crewRoll
        if (helmKey != null && roll != null && roll.helm == helmKey && rolledFor != helmKey) {
            applyRoll(roll)
        }
        // Usable at any wheel in the WORLD -- the list feeds Assemble as well as Summon, so an unassembled
        // wheel still needs it. In the hand there is nothing to assemble and nothing to call the crew to.
        crewList.enabled = !inHand

        // Summon needs a deck to put people on, and somebody to put there. It used to grey out whenever the
        // picked crew was the one this wheel KEEPS -- but a binding is paperwork, not people: it outlives a
        // disassembly, a bottling and a relog by design, so a wheel went on refusing to call back the very
        // crew it had lost. What the button turns on is whether anybody is MISSING, which is a count of who
        // is actually found standing on the hull (Entry.present) against how many the articles carry.
        val picked = crewList.selected as? UUID
        val aboard = roll?.entries?.firstOrNull { it.aboard }?.id
        val pickedEntry = roll?.entries?.firstOrNull { it.id == picked }
        val anyMissing = pickedEntry != null && pickedEntry.present < pickedEntry.heads
        val realCrew = picked != null && picked != CrewRoll.NO_CREW
        summonButton.active = assembled && realCrew && (picked != aboard || anyMissing)
        // Return only means something for a crew that is actually standing here.
        returnButton.active = assembled && realCrew && pickedEntry != null && pickedEntry.present > 0

        // The section's name tells the truth about what the system is doing. Holding a SPEED is cruise
        // control -- that is the whole of what the words mean. The moment it is also holding a heading or
        // an altitude, it is flying the ship, and the label changes to say so. A small literalism, left in
        // deliberately for the kind of player who would otherwise raise it.
        cruiseMasterCheckbox.message =
            if (menu.cruising && (menu.cruiseTurnArmed || menu.cruiseVerticalArmed)) AUTO_PILOT_TEXT
            else CRUISE_TEXT

        // Auto-Shipwright subs grey out while the section master is off; the section is per-player (no ship
        // needed) and stays fully usable on every tab, because it is set BEFORE a ship exists -- at which
        // point the ship has no category to gate it by, and you may well be building a hybrid.
        // In the hand there is nothing to assemble, so the section that decides HOW to assemble goes with
        // the button: it is a per-player preference, but one that only means anything at a wheel on a hull.
        assemblerMasterCheckbox.active = !inHand
        hudCheckbox.active = !inHand
        val asmOn = menu.assemblerEnabled && !inHand
        assemblerFloaterCheckbox.active = asmOn
        assemblerBalloonCheckbox.active = asmOn
        // (0.1.4) With her balloons fitted by the Auto-Shipwright the box is Fit Sails, which puts every one back: Replace All
        // shows ticked and cannot be changed, and the % box has nothing to add to.
        assemblerBalloonCheckbox.message = if (menu.assemblerSails) ASSEMBLER_SAILS_TEXT else ASSEMBLER_BALLOON_TEXT
        assemblerReplaceAllCheckbox.active = asmOn && menu.assemblerBalloon && !menu.assemblerSails
        // The "+ N%" boxes are editable only when their sub is on; otherwise greyed (still show the synced
        // value). Replace All takes every convertible block there is, so a percentage on top of it means
        // nothing -- the balloon box greys out while it is ticked.
        updatePctBox(assemblerFloaterBox, asmOn && menu.assemblerFloater, menu.assemblerFloaterBonus)
        updatePctBox(
            assemblerBalloonBox,
            asmOn && menu.assemblerBalloon && !menu.assemblerReplaceAll && !menu.assemblerSails,
            menu.assemblerBalloonBonus
        )
        // Read-only weight readout (0 when this helm has no ship yet); thousands-separated like the Blocks box.
        val weightStr = String.format("%,d", menu.shipMass)
        if (shipWeightBox.value != weightStr) shipWeightBox.value = weightStr

        // Naming needs a WHEEL, not a ship. A helm sitting on the dock can be named before it has ever built
        // Naming needs a WHEEL, not a ship: in the hand, on the ground, or under way, a captain can always
        // say what this one is called -- which is the whole point of a name that travels with the block.
        // The three contexts differ only in what the name lands on; see toggleRename. Naming the CREW is a
        // separate thing and lives in the crew menu.
        val canName = inHand || pos != null
        renameButton.visible = canName
        renameButton.active = canName
        if (!canName && renaming) cancelRename()
    }

    // The third row's tooltip. On the Boats tab it explains the Sway, or says why it is grey, quoting the ship's
    // own gate; the other tabs' vertical row has none. Rebuilt only when what it says changes, so a tooltip on
    // show is not rebuilt every frame.
    private fun updateSwayTip() {
        val gate = Component.literal(
            String.format(Locale.ROOT, "%.2f", menu.swayGateHundredths.coerceAtLeast(0) / 100.0)
        )
        val text: Component? = when {
            !swayRow -> null
            menu.controlProfile != ControlProfile.BOAT -> SWAY_BOAT_TIP_TEXT
            !menu.swayAllowed -> Component.translatable("gui.vs_eureka.cruise_sway.slow_tip", gate)
            // (Q/E sway) Then Drop and Inventory by their bound names.
            menu.isHybridVessel ->
                Component.translatable("gui.vs_eureka.cruise_sway.hybrid_tip", gate, DROP_KEY_TEXT, INVENTORY_KEY_TEXT)
            else -> SWAY_TIP_TEXT
        }
        if (text == thirdRowTipText) return
        thirdRowTipText = text
        val tip = text?.let { Tooltip.create(it) }
        cruiseVerticalCheckbox.setTooltip(tip)
        cruiseVerticalBox.setTooltip(tip)
    }

    // (S15 box) The Submarine box's tooltip: what it does before assembly, and after it what she is and why the box
    // is grey: it was set before assembly, and changing it means a disassembly and a reassembly. Rebuilt only when
    // what it says changes, like the third row's.
    private fun updateSubmarineTip() {
        val text: Component? = when {
            menu.inHand -> null
            !menu.assembled -> SUBMARINE_TIP_TEXT
            // Locked on every ship, an armada child's included: one text for a submarine, one for a plain boat.
            menu.submarineTicked -> SUBMARINE_ON_TIP_TEXT
            else -> SUBMARINE_OFF_TIP_TEXT
        }
        if (text == submarineTipText) return
        submarineTipText = text
        submarineCheckbox.setTooltip(text?.let { Tooltip.create(it) })
    }

    // (0.1.4) The Disassemble button's tooltip, only on a hull over the helm cap (HelmCap): taken apart she is loose
    // blocks again, and her next assembly is held to the cap. Bottling her keeps every wheel. Rebuilt only when the
    // count changes, like the others.
    private fun updateDisassembleTip(assembled: Boolean) {
        val helms = if (assembled) menu.helmTotal else 0
        if (helms == disassembleTipHelms) return
        disassembleTipHelms = helms
        val tip = if (helms > HelmCap.MAX_HELMS_PER_SHIP) {
            Tooltip.create(
                Component.translatable("gui.vs_eureka.helm_cap.disassemble_tip", helms, HelmCap.MAX_HELMS_PER_SHIP)
            )
        } else {
            null
        }
        disassembleButton.setTooltip(tip)
    }

    // The note under Sway Handling's boxes. (N03) The arrows sway her and Space and V climb and dive at any speed, so
    // the notes that told a hybrid or a submarine to get under way first are gone: one note for every ship.
    private fun swayNote(): Component = SWAY_KEYS_NOTE

    // (N19) The Flight Off box's tooltip: what it does, and why it is grey when it is. Rebuilt only when what it says
    // changes, like the third row's.
    /** (0.1.4) The Handling row: live only where the mode can change, and a tooltip on each segment saying what it does. */
    private fun updateHandling() {
        val usable = !menu.inHand && menu.handlingUsable
        for ((_, button) in handlingButtons) button.active = usable
        val state = (if (usable) 1 else 0) or (menu.handlingSize shl 1) or (menu.handlingHeft shl 3)
        if (state == handlingTipState) return
        handlingTipState = state
        val size = Component.translatable("gui.vs_eureka.handling.size." + menu.handlingSize)
        for ((mode, button) in handlingButtons) {
            val tip = when (mode) {
                HandlingMode.DEFAULT -> Component.translatable("gui.vs_eureka.handling.default.tip")
                HandlingMode.MANUAL -> Component.translatable("gui.vs_eureka.handling.manual.tip")
                HandlingMode.DYNAMIC -> Component.translatable("gui.vs_eureka.handling.dynamic.tip", size, menu.handlingHeft)
            }
            button.setTooltip(Tooltip.create(tip))
        }
    }

    private fun updateFlightLockTip(assembled: Boolean, childLocked: Boolean) {
        val text: Component? = when {
            menu.inHand -> null
            !assembled -> FLIGHT_LOCK_WHEEL_TIP_TEXT
            childLocked -> FLIGHT_LOCK_CHILD_TIP_TEXT
            // (N19/N20 review) Ticked, but waiting until she is afloat or resting on the ground.
            menu.flightLockWaiting -> FLIGHT_LOCK_WAITING_TIP_TEXT
            menu.flightLockTicked -> FLIGHT_LOCK_ON_TIP_TEXT
            !menu.flightLockBalloons -> FLIGHT_LOCK_NO_BALLOON_TIP_TEXT
            !menu.flightLockUsable -> FLIGHT_LOCK_AIRBORNE_TIP_TEXT
            else -> FLIGHT_LOCK_OFF_TIP_TEXT
        }
        if (text == flightLockTipText) return
        flightLockTipText = text
        flightLockCheckbox.setTooltip(text?.let { Tooltip.create(it) })
    }

    // Show a cruise box and, while it isn't being edited, keep it displaying the live synced value. [visible]
    // and [editable] are separate so an armada child can keep the box readable (visible) while locking edits
    // (not editable). The synced value is in thousandths (see ShipHelmScreenMenu) so it renders with three
    // decimals for fine tuning; speed tracks the ship's live velocity (HUD-synced), turn/vertical show setpoints.
    private fun updateCruiseBox(box: EditBox, visible: Boolean, editable: Boolean, syncedThousandths: Int) {
        box.visible = visible
        box.setEditable(editable)
        // Locale.ROOT so the decimal separator is always '.', matching the box's NUMERIC filter (a locale that
        // formats with ',' would be rejected by the filter and truncate the value).
        if (visible && !box.isFocused) box.value = String.format(java.util.Locale.ROOT, "%.3f", syncedThousandths / 1000.0)
    }

    // Assembler "+ N%" box: always visible (matching the checkboxes), editable only when its sub is on. While not
    // being edited it shows the synced percent with a trailing '%' (the filter tolerates it so it re-parses on Enter).
    private fun updatePctBox(box: EditBox, usable: Boolean, syncedPercent: Int) {
        box.setEditable(usable)
        if (!box.isFocused) box.value = "$syncedPercent%"
    }

    override fun renderBg(guiGraphics: GuiGraphics, partialTicks: Float, mouseX: Int, mouseY: Int) {
        updateButtons()

        val x = (width - imageWidth) / 2
        val y = (height - imageHeight) / 2

        // The category on show tints the panel's chrome: the tab baseline, the two dividers and the info-box
        // borders. Enough to change the instrument's character at a glance without repainting the whole thing.
        val accent = accentOf(viewedTab)

        // Panel: border + inner fill.
        guiGraphics.fill(x - 1, y - 1, x + imageWidth + 1, y + imageHeight + 1, PANEL_BORDER)
        guiGraphics.fill(x, y, x + imageWidth, y + imageHeight, PANEL_BG)

        // Title separator stays neutral; the tab strip's baseline and the section divider take the accent.
        hLine(guiGraphics, x, y + DIVIDER1_Y, SEPARATOR)
        hLine(guiGraphics, x, y + TAB_BASELINE_Y, accent)
        hLine(guiGraphics, x, y + DIVIDER2_Y, accent)

        // Bottom info boxes (left) + engine/category boxes (right).
        for (row in 0..2) {
            frame(guiGraphics, x + INFO_X, y + boxRowY(INFO_Y0, row), INFO_W, BOX_H, accent)
            frame(guiGraphics, x + ENG_X, y + boxRowY(INFO_Y0, row), ENG_W, BOX_H, accent)
        }
    }

    private fun hLine(g: GuiGraphics, x: Int, absY: Int, color: Int) =
        g.fill(x + 4, absY, x + imageWidth - 4, absY + 1, color)

    // A framed readout box. The border carries the category accent; the fill stays neutral so the text in it
    // keeps the same contrast on every tab.
    private fun frame(g: GuiGraphics, bx: Int, by: Int, w: Int, h: Int, border: Int) {
        g.fill(bx, by, bx + w, by + h, border)
        g.fill(bx + 1, by + 1, bx + w - 1, by + h - 1, BOX_BG)
    }

    /**
     * Everything the container screen draws, then the open crew list on top of it, then an open handling pop-up.
     *
     * The list has to be painted after `super.render` or the widgets it hangs over would cover it: the
     * container screen paints background, then widgets, then labels, and an open dropdown belongs above all
     * three. Absolute coordinates here, unlike [renderLabels], because this pose is not translated.
     *
     * While the pop-up is open nothing else answers the mouse, so nothing else is shown the mouse either:
     * a widget under the pop-up would otherwise light up, or put its tooltip over it. The same while the open
     * crew list is over the mouse: the Submarine box (S15 box) sits under its lower rows, and a widget's
     * tooltip is drawn at the end of the frame, over the list.
     */
    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTicks: Float) {
        val blocked = turnPopup.open || swayPopup.open || speedPopup.open || climbPopup.open || divePopup.open ||
            crewList.coversOpen(leftPos, topPos, mouseX.toDouble(), mouseY.toDouble())
        super.render(guiGraphics, if (blocked) -1 else mouseX, if (blocked) -1 else mouseY, partialTicks)
        crewList.renderOpen(guiGraphics, leftPos, topPos, mouseX, mouseY)
        turnPopup.render(guiGraphics, mouseX, mouseY, partialTicks, accentOf(viewedTab))
        swayPopup.render(guiGraphics, mouseX, mouseY, partialTicks, accentOf(viewedTab))
        speedPopup.render(guiGraphics, mouseX, mouseY, partialTicks, accentOf(viewedTab))
        climbPopup.render(guiGraphics, mouseX, mouseY, partialTicks, accentOf(viewedTab))
        divePopup.render(guiGraphics, mouseX, mouseY, partialTicks, accentOf(viewedTab))
    }

    /**
     * An open crew list takes the click before any widget does, and folds on a click outside itself. An
     * open handling pop-up takes every click, and closes on one outside itself.
     *
     * Before `super`, because the widget list would otherwise answer first for anything the open list is
     * drawn over -- the click would land on a checkbox under the menu while the menu visibly sat on top of it.
     */
    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (turnPopup.mouseClicked(mouseX, mouseY, button)) return true
        if (swayPopup.mouseClicked(mouseX, mouseY, button)) return true
        if (speedPopup.mouseClicked(mouseX, mouseY, button)) return true
        if (climbPopup.mouseClicked(mouseX, mouseY, button)) return true
        if (divePopup.mouseClicked(mouseX, mouseY, button)) return true
        if (crewList.clicked(leftPos, topPos, mouseX, mouseY)) return true
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (turnPopup.open || swayPopup.open || speedPopup.open || climbPopup.open || divePopup.open) return true
        if (crewList.scrolled(leftPos, topPos, mouseX, mouseY, scrollY)) return true
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun renderLabels(guiGraphics: GuiGraphics, i: Int, j: Int) {
        // Panel-relative, because renderLabels runs with the pose already translated to the panel's corner.
        // Drawn here rather than in renderBg so the closed row sits OVER the widgets around it.
        // (S44) The mouse arrives in screen coordinates, so it is made panel-relative too for the hover test, which
        // otherwise lit the row for a mouse somewhere else on the screen.
        crewList.renderClosed(guiGraphics, 0, 0, i - leftPos, j - topPos, leftPos, topPos)
        if (this.menu.aligning) {
            alignButton.message = ALIGNING_TEXT
            alignButton.active = false
        } else {
            alignButton.message = ALIGN_TEXT
        }

        // Auto-Shipwright column extras -- drawn before the ship null-check because the section is per-player
        // and shown with or without a ship: a "+" between each sub-toggle and its % box, and the weight label.
        drawScaledLabel(guiGraphics, PLUS_TEXT, PLUS_X, cruiseRowY(0), PCT_BOX_H, INFO_TEXT)
        drawScaledLabel(guiGraphics, PLUS_TEXT, PLUS_X, cruiseRowY(1), PCT_BOX_H, INFO_TEXT)
        // Centred over its box rather than left-aligned beside it -- the pair reads as one readout that way,
        // and the box below is free to take the whole column.
        val weightLabelW = Math.round(font.width(SHIP_WEIGHT_TEXT) * ShipHelmCheckbox.LABEL_SCALE)
        drawScaledLabel(
            guiGraphics, SHIP_WEIGHT_TEXT,
            WEIGHT_BOX_X + (WEIGHT_BOX_W - weightLabelW) / 2, cruiseRowY(3), WEIGHT_LABEL_H, INFO_TEXT
        )

        // "now +N%": how far the assembled ship's fitted counts already sit over what its mass calls for.
        // Right-aligned into the gap between each row's label and its "+", small and grey so it reads as an
        // annotation rather than another control. This is the number that tells you what to type next time.
        drawFitPercent(guiGraphics, menu.floaterFitPercent, cruiseRowY(0))
        drawFitPercent(guiGraphics, menu.balloonFitPercent, cruiseRowY(1))

        // Drawn even with no ship: this is what the WHEEL is called, which on a hull is the hull's name and
        // off one is the name it will give the next hull it assembles. A captain carrying a wheel to a new
        // build wants to read it before they place it, not after. See shipName() for the three sources.
        if (!renaming) {
            shipName()?.let { shown ->
                guiGraphics.drawString(font, "Name: $shown", titleLabelX, titleLabelY, INFO_TEXT, false)
            }
        }

        // Which of this hull's wheels you are standing at. A big ship carries several and they are identical
        // to look at, so "Helm: 2/8" is the difference between giving an order and guessing.
        //
        // It sat right-aligned on the title strip at first and collided with the Rename control -- the ship
        // name is variable-width, so there was never a safe amount of room there. Now it heads the crew
        // column instead, where it belongs anyway: the book, Summon Crew and the crew dropdown are all
        // per-wheel, and this says WHICH wheel. Absent on a wheel that is not on a ship, because an
        // unassembled wheel is not one of anything yet.
        menu.helmNumber?.let { number ->
            // (0.1.4) An older hull over the helm cap keeps her wheels and takes no more: "Helm: 2/5 (max 3)", in red,
            // says so where the count already is. At or under the cap the label is as it always was.
            val overCap = menu.helmTotal > HelmCap.MAX_HELMS_PER_SHIP
            val text: Component = if (overCap) {
                Component.literal("Helm: $number ").append(HELM_CAP_MAX_TEXT)
            } else {
                Component.literal("Helm: $number")
            }
            val pose = guiGraphics.pose()
            pose.pushPose()
            pose.scale(HELM_NUMBER_SCALE, HELM_NUMBER_SCALE, 1f)
            // Centred on the book's spine, which is also what Summon Crew is centred on, so the three read
            // as one column. Pose is a 2D Matrix3x2fStack in 1.21.11, so the coordinates are divided by the
            // scale rather than multiplied.
            val width = font.width(text) * HELM_NUMBER_SCALE
            val tx = (BOOK_X + (BOOK_W - width) / 2f) / HELM_NUMBER_SCALE
            val ty = HELM_NUMBER_Y / HELM_NUMBER_SCALE
            val colour = if (overCap) HELM_OVER_CAP_TEXT else INFO_TEXT
            guiGraphics.drawString(font, text, Math.round(tx), Math.round(ty), colour, false)
            pose.popPose()
        }

        val s = ship ?: return

        // Bottom-left info boxes -- the same three whatever the ship is. The "from Damage" suffixes appear
        // only once the hull is hurt enough for the number to be non-zero, so a sound ship's boxes read
        // exactly as they always did; the suffixed lines outgrow their boxes and scroll (drawBoxText).
        val speedLoss = menu.damageSpeedLossPercent
        val speedSuffix = if (speedLoss > 0) " | -$speedLoss% from Damage" else ""
        val lost = menu.damageBlocksLost
        val topLine = "Top Speed: ${menu.topSpeed}m/s~$speedSuffix"
        val blockLine = "Blocks: " + String.format("%,d", menu.blockCount) +
            if (lost > 0) " | -" + String.format("%,d", lost) + " from Damage" else ""
        val dimLine = dimensionsText(s)
        drawBoxText(guiGraphics, topLine, INFO_X, boxRelY(INFO_Y0, 0), INFO_W)
        drawBoxText(guiGraphics, blockLine, INFO_X, boxRelY(INFO_Y0, 1), INFO_W)
        drawBoxText(guiGraphics, dimLine, INFO_X, boxRelY(INFO_Y0, 2), INFO_W)

        // Bottom-right: engine power, then the two readouts the category on show actually cares about.
        // The engines themselves are fine -- the suffix mirrors Top Speed's because a damaged hull wastes
        // the same share of whatever they put out.
        val powerLine = (if (menu.hasEngines) "Engine Power: ${menu.enginePower}%" else "Engine Power: --") +
            (if (menu.hasEngines) speedSuffix else "")
        drawBoxText(guiGraphics, powerLine, ENG_X, boxRelY(INFO_Y0, 0), ENG_W)
        val (line1, line2) = categoryReadouts(s)
        drawBoxText(guiGraphics, line1, ENG_X, boxRelY(INFO_Y0, 1), ENG_W)
        drawBoxText(guiGraphics, line2, ENG_X, boxRelY(INFO_Y0, 2), ENG_W)
    }

    /**
     * The two category-specific readouts for the bottom-right boxes.
     *
     * A boat wants to know what is under it and how far the beach is; an airship wants its height, both
     * absolute and above whatever it is over; a submarine wants the seabed below and the surface above. The
     * distances all come from the server (sampled off real blocks around the hull), except the airship's
     * absolute altitude, which the client already has from the ship's own transform.
     */
    private fun categoryReadouts(s: Ship): Pair<String, String> = when (viewedTab) {
        ControlProfile.BOAT ->
            "Depth: " + blocks(menu.seabedDistance) + sinkSuffix() to
                // Shore means nothing once the hull is under; swap in the climb back to air, which is the
                // reading that matters then -- and it is how the submersion detection can be seen working
                // before there is a submarine control law to see it with.
                if (menu.isSubmerged) "Surface: " + blocks(menu.surfaceDistance)
                else "Shore: " + blocks(menu.shoreDistance)
        ControlProfile.AIRSHIP ->
            "Altitude: " + s.transform.positionInWorld.y().roundToInt() + sinkSuffix() to
                "Ground: " + blocks(menu.groundDistance)
        ControlProfile.SUBMARINE ->
            "Seabed: " + blocks(menu.seabedDistance) + sinkSuffix() to
                "Surface: " + blocks(menu.surfaceDistance)
    }

    /**
     * The settle-rate suffix for the height/depth readout, or nothing while the ship is holding her own.
     *
     * The rate is the one the physics actually applied last tick, so it honestly reads nothing on a beached
     * boat (nowhere lower to go) and on a hull already in freefall (falling is not settling).
     */
    private fun sinkSuffix(): String {
        val tenths = menu.damageSinkTenths
        if (tenths <= 0) return ""
        return " | -" + String.format("%.1f", tenths / 10.0) + "m/s from Damage"
    }

    /** A block distance, or "--" for the server's "not known" sentinel (out of range / unloaded chunk). */
    private fun blocks(d: Int): String = if (d < 0) "--" else d.toString()

    // The "now +N%" annotation for one Auto-Shipwright row, right-aligned just left of that row's "+".
    private fun drawFitPercent(guiGraphics: GuiGraphics, percent: Int, relY: Int) {
        val text = if (percent == FIT_PERCENT_NONE) "--" else (if (percent >= 0) "+$percent%" else "$percent%")
        val scale = FIT_SCALE
        val w = font.width(text) * scale
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.scale(scale, scale, 1f)
        val tx = (PLUS_X - 2 - w) / scale
        val ty = (relY + (PCT_BOX_H - font.lineHeight * scale) / 2f) / scale
        guiGraphics.drawString(font, text, Math.round(tx), Math.round(ty), FIT_TEXT, false)
        pose.popPose()
    }

    /**
     * Re-label the three cruise arm checkboxes for the category on show, so the panel uses the words that
     * belong to the ship you are on: a boat has a rudder and sways, an airship yaws and climbs. A boat's third
     * row is a different axis altogether, the Sway -- see init.
     */
    private fun applyAxisLabels(tab: ControlProfile) {
        val labels = axisLabels(tab)
        cruiseSpeedCheckbox.message = labels[0]
        cruiseTurnCheckbox.message = labels[1]
        cruiseVerticalCheckbox.message = labels[2]
    }

    /** How this tab reads: ACTIVE = what the ship is, PEEK = being looked at, IDLE, DISABLED. */
    private fun tabState(tab: ControlProfile): ShipHelmTab.State = when {
        tab == ControlProfile.SUBMARINE && !menu.hasPressureHull -> ShipHelmTab.State.DISABLED
        tab == menu.controlProfile && tab == viewedTab -> ShipHelmTab.State.ACTIVE
        tab == viewedTab -> ShipHelmTab.State.PEEK
        else -> ShipHelmTab.State.IDLE
    }

    private fun dimensionsText(s: Ship): String {
        val a = s.shipAABB ?: return "H:- W:- L:-"
        val h = a.maxY() - a.minY() + 1
        val xExt = a.maxX() - a.minX() + 1
        val zExt = a.maxZ() - a.minZ() + 1
        val w = minOf(xExt, zExt)
        val l = maxOf(xExt, zExt)
        return "H:$h W:$w L:$l"
    }

    // Draw a small label (panel-relative), vertically centred against a box of height [boxH], at the same reduced
    // scale the checkbox labels use so the assembler "+" / "Ship's Weight:" text matches the rows around it.
    private fun drawScaledLabel(guiGraphics: GuiGraphics, text: Component, relX: Int, relY: Int, boxH: Int, color: Int) {
        val scale = ShipHelmCheckbox.LABEL_SCALE
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.scale(scale, scale, 1f)
        val tx = relX / scale
        val ty = (relY + (boxH - font.lineHeight * scale) / 2f) / scale
        guiGraphics.drawString(font, text, Math.round(tx), Math.round(ty), color, false)
        pose.popPose()
    }

    // Draw dark text centred in a bottom box (panel-relative x), auto-scaled so it fits the box width.
    /**
     * One info-box line, scrolled rather than shrunk when it outgrows its box.
     *
     * These boxes used to scale their text down to fit, which was fine while the longest thing in one was
     * a dimensions string. The damage readouts changed that: "Top Speed: 24m/s~ | -50% from Damage" shrunk
     * to fit 92 pixels is not text, it is a smudge -- and the whole point of a damage suffix is being read.
     * So an over-long line keeps its size, is clipped to its box, and walks end to end on the shared
     * [Marquee] clock, exactly as an over-long button label does. A line that fits never moves.
     *
     * (N40) The scissor is in screen coordinates: on 1.21.1 enableScissor ignores the pose, so the panel's corner
     * (leftPos, topPos) is added to it, as CrewDropdown.renderClosed does, while the draw stays panel-relative under
     * renderLabels' translation. Given the panel-relative box, the clip landed near the screen's corner instead and
     * a long line slid out of its box. The overflow is measured against the strip the scissor shows, so the line's
     * last pixels show at the end of its walk.
     */
    private fun drawBoxText(guiGraphics: GuiGraphics, text: String, boxX: Int, topY: Int, boxW: Int) {
        val scale = INFO_MAX_SCALE
        val shown = font.width(text) * scale
        val inner = boxW - 3
        val pose = guiGraphics.pose()
        val ty = (topY + (BOX_H - font.lineHeight * scale) / 2f) / scale

        if (shown <= inner) {
            pose.pushPose()
            pose.scale(scale, scale, 1f)
            guiGraphics.drawString(font, text, Math.round((boxX + 2) / scale), Math.round(ty), INFO_TEXT, false)
            pose.popPose()
            return
        }

        guiGraphics.enableScissor(leftPos + boxX + 2, topPos + topY, leftPos + boxX + inner, topPos + topY + BOX_H)
        pose.pushPose()
        pose.scale(scale, scale, 1f)
        // (N40) Wound back far enough to bring the line's end inside the strip the scissor shows, boxX + 2 to
        // boxX + inner: 2 px narrower than inner, so measuring against inner left the last 2 px hidden.
        val slide = Marquee.offset(ceil(shown - (inner - 2)).toInt())
        guiGraphics.drawString(font, text, Math.round((boxX + 2 - slide) / scale), Math.round(ty), INFO_TEXT, false)
        pose.popPose()
        guiGraphics.disableScissor()
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (turnPopup.keyPressed(keyCode, scanCode, modifiers)) return true
        if (swayPopup.keyPressed(keyCode, scanCode, modifiers)) return true
        if (speedPopup.keyPressed(keyCode, scanCode, modifiers)) return true
        if (climbPopup.keyPressed(keyCode, scanCode, modifiers)) return true
        if (divePopup.keyPressed(keyCode, scanCode, modifiers)) return true
        if (renaming) {
            when (keyCode) {
                GLFW.GLFW_KEY_ESCAPE -> { cancelRename(); return true }
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { toggleRename(); return true }
            }
            renameBox.keyPressed(keyCode, scanCode, modifiers)
            return true
        }
        // While a cruise value box is focused, keep keystrokes away from the inventory-close key and commit on
        // Enter. Characters still arrive via the base charTyped routing to the focused edit box.
        val f = this.focused
        if (f is EditBox && (f === cruiseSpeedBox || f === cruiseTurnBox || f === cruiseVerticalBox)) {
            when (keyCode) {
                GLFW.GLFW_KEY_ESCAPE -> { f.isFocused = false; this.focused = null; return true }
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { commitCruiseBox(cruiseBoxAxis(f), f); return true }
            }
            f.keyPressed(keyCode, scanCode, modifiers)
            return true
        }
        // Same handling for the assembler "+ N%" boxes: Enter commits the percent, Esc abandons the edit.
        if (f is EditBox && (f === assemblerFloaterBox || f === assemblerBalloonBox)) {
            when (keyCode) {
                GLFW.GLFW_KEY_ESCAPE -> { f.isFocused = false; this.focused = null; return true }
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { commitPctBox(pctBoxWhich(f), f); return true }
            }
            f.keyPressed(keyCode, scanCode, modifiers)
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    // mojank doesn't check mouse release for their widgets for some reason
    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        isDragging = false
        if (getChildAt(mouseX, mouseY)
                .filter { it.mouseReleased(mouseX, mouseY, button) }.isPresent
        ) {
            return true
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    companion object {
        /**
         * A just-typed name, keyed on the SHIP's id, held until vs-core's own copy of the slug agrees.
         *
         * Static because the screen is rebuilt on every resize and would otherwise forget an in-flight
         * rename. Ship-keyed, not wheel-keyed: a rename only exists while a hull does (the Rename control
         * hides otherwise), and the echo has to survive the captain walking between terminals of the same
         * ship, which a wheel-keyed echo would not.
         */
        private val pendingNames = HashMap<Long, String>()
        private val NUMERIC = Regex("-?\\d*\\.?\\d*")
        // Whole non-negative percent, up to 3 digits, with an optional trailing '%' (so the displayed "5%" re-parses).
        private val PERCENT = Regex("\\d{0,3}%?")

        // Panel. Wide (320) so the three column headers and the long Auto-Shipwright sub-labels fit
        // three-across without clipping; 222 tall since the Auto-Shipwright column grew a fourth row for
        // Replace All. init() centres it, so it stays on-screen at normal GUI scales.
        private const val PANEL_WIDTH = 320
        // Grown by 14 from 222 to make the band under the Crew & Operations book, where the crew list sits.
        // Every constant below DIVIDER2_Y is absolute from the panel top, so each one moved by the same 14 --
        // nothing in this layout reflows on its own.
        private const val PANEL_HEIGHT = 250
        /**
         * The last crew list the server sent, held statically.
         *
         * The payload arrives at the networking layer with no screen in hand, and the screen may not even be
         * open yet when it does. Static is the same answer the crew manifest reached for, and the wheel
         * position on the roll is what keeps it from being shown against the wrong helm.
         */
        @JvmStatic
        private var crewRoll: CrewRoll.Roll? = null

        /** Client: a roll has arrived. Called on the client thread. */
        @JvmStatic
        fun acceptCrewRoll(roll: CrewRoll.Roll) {
            crewRoll = roll
            (Minecraft.getInstance().screen as? ShipHelmScreen)?.applyRoll(roll)
        }

        private const val PANEL_BORDER = 0xFF000000.toInt()
        private const val PANEL_BG = 0xFFC6C6C6.toInt()
        private const val SEPARATOR = 0xFF8B8B8B.toInt()

        // Checkbox label helper (full font width for the clickable area).
        private fun checkboxWidth(text: Component) =
            ShipHelmCheckbox.BOX + ShipHelmCheckbox.GAP + Minecraft.getInstance().font.width(text)

        private fun accentOf(tab: ControlProfile): Int = when (tab) {
            ControlProfile.BOAT -> ShipHelmTab.ACCENT_BOAT
            ControlProfile.AIRSHIP -> ShipHelmTab.ACCENT_AIRSHIP
            ControlProfile.SUBMARINE -> ShipHelmTab.ACCENT_SUBMARINE
        }

        // The cruise rows, named for each category: forward, yaw, and a third that is the vertical everywhere
        // but on a boat, where it is the Sway.
        private fun axisLabels(tab: ControlProfile): Array<Component> = when (tab) {
            ControlProfile.BOAT -> arrayOf(CRUISE_SPEED_TEXT, CRUISE_RUDDER_TEXT, CRUISE_SWAY_TEXT)
            ControlProfile.AIRSHIP -> arrayOf(CRUISE_AIRSPEED_TEXT, CRUISE_YAW_TEXT, CRUISE_CLIMB_TEXT)
            ControlProfile.SUBMARINE -> arrayOf(CRUISE_SPEED_TEXT, CRUISE_RUDDER_TEXT, CRUISE_DIVE_TEXT)
        }

        // A cruise checkbox's hitbox is fixed at construction but its label changes with the tab, so size it
        // from the widest word any category puts on that row.
        private fun widestAxisWidth(axis: Int): Int =
            ControlProfile.values().maxOf { checkboxWidth(axisLabels(it)[axis]) }

        // Title / rename.
        private const val RENAME_BTN_W = 38
        private const val RENAME_BTN_H = 10
        private const val RENAME_BTN_X = PANEL_WIDTH - RENAME_BTN_W - 6
        private const val RENAME_BTN_Y = 5
        private const val RENAME_BOX_X = 8
        private const val RENAME_BOX_Y = 3
        private const val RENAME_BOX_W = 150
        private const val RENAME_BOX_H = 12

        private const val DIVIDER1_Y = 18
        private const val DIVIDER2_Y = 138

        // Ship-category tab strip, in exactly the band the Advanced / Vanilla radio used to occupy: below the
        // title separator at 18, above the column headers at 40. TAB_BASELINE_Y is the rule the strip sits
        // on -- a selected tab is drawn with its bottom edge open so it runs through this line into the panel.
        private const val TAB_Y = 20
        private const val TAB_H = 14
        private const val TAB_BASELINE_Y = TAB_Y + TAB_H
        private const val TAB_MARGIN = 8
        private const val TAB_GAP = 4
        private const val TAB_W = (PANEL_WIDTH - 2 * TAB_MARGIN - 2 * TAB_GAP) / 3
        private fun tabX(i: Int) = TAB_MARGIN + (TAB_W + TAB_GAP) * i

        // Three columns.
        private const val HEADER_Y = 40
        private const val ROW0_Y = 54
        private const val ROW_DY = 14
        private fun cruiseRowY(row: Int) = ROW0_Y + ROW_DY * row

        private const val COL1_X = 12            // Cruise Control master
        private const val COL1_SUB_X = 16        // the three cruise axis checkboxes
        private const val COL1_BOX_X = 72        // manual value boxes
        // The ▼ before each axis, centred between the panel's left wall and the checkbox. The wall is the border
        // column just outside the panel, so the gap is COL1_SUB_X wide: 6 pixels clear of the triangle on the
        // wall's side and 5 on the checkbox's.
        private const val CARET_X = (COL1_SUB_X - ShipHelmCaretButton.W + 1) / 2
        private const val COL2_X = 120           // Display HUD master
        private const val COL2_SUB_X = 124
        private const val COL3_X = 190           // Eureka Auto-Shipwright master
        private const val COL3_SUB_X = 194
        private const val COL3_SUB2_X = 200      // Replace All, indented a step under Fit Balloons

        // Wide enough for a full three-decimal value: "-15.140" is 40px in this font and a bordered EditBox
        // spends 8 of its width on the frame and left padding. The column is boxed in on both sides -- the
        // "Vertical:" label ends at COL1_SUB_X + BOX + GAP + 41 = 70, and the HUD sub-checkboxes start at
        // COL2_SUB_X = 124 -- so 72..120 is very nearly the whole space there is between them.
        private const val CRUISE_BOX_W = 48
        private const val CRUISE_BOX_H = 12

        // Auto-Shipwright "+ N%" bonus boxes (right-aligned to the panel's right edge) and the read-only weight box.
        private const val PANEL_RIGHT_MARGIN = 6
        private const val PCT_BOX_W = 30
        private const val PCT_BOX_H = 12
        private const val PCT_BOX_X = PANEL_WIDTH - PANEL_RIGHT_MARGIN - PCT_BOX_W // 284
        private const val PLUS_X = PCT_BOX_X - 8 // the "+" sits just left of each % box
        private const val WEIGHT_TEXT_COLOR = 0xFFE0E0E0.toInt() // near-white, matching the % EditBoxes' text
        // The "now +N%" annotation: smaller and lighter than the row it belongs to, so it reads as a note
        // about the ship rather than another number to set.
        private const val FIT_SCALE = 0.6f
        private const val FIT_TEXT = 0xFF5A5A5A.toInt()

        // Miscellaneous stack. Three columns: Keep Active over the HUD switch on the left, the armada role markers
        // in the middle, and the Submarine box at the far right of the top row (S15 box, MISC3_RIGHT below). MISC2_X
        // clears the widest left label ("Keep Active?" is ~78px wide including its box).
        private const val MISC_X = 14
        private const val MISC_Y = 144
        private const val MISC_DY = 13
        private const val MISC2_X = 120

        // Bottom row: info boxes (left), buttons (centre), engine boxes (right).
        private const val BOX_H = 15
        private const val INFO_Y0 = 190
        private const val BOX_ROW_DY = 17
        private fun boxRelY(y0: Int, row: Int) = y0 + BOX_ROW_DY * row
        private fun boxRowY(y0: Int, row: Int) = boxRelY(y0, row) // same offset; separated for readability at call sites

        private const val INFO_X = 10
        private const val INFO_W = 92
        private const val ENG_X = 218
        private const val ENG_W = 92
        // (S15 box) The misc rows' third column, the Submarine box over the Flight Off box (N19): where the wider of
        // their labels ends, flush with the right edge of the engine readout boxes below it (310). (N39) Both boxes
        // take their one x from it in init. Declared here, after ENG_X and ENG_W: a const may only be built from
        // consts declared above it.
        private const val MISC3_RIGHT = ENG_X + ENG_W

        private const val BTN_X = 126
        private const val BTN_W = 68
        private const val BTN_H = 16
        private const val BTN_ROW_DY = 18
        private fun btnRowY(row: Int) = INFO_Y0 + BTN_ROW_DY * row

        private const val INFO_MAX_SCALE = 0.8f
        private const val INFO_TEXT = 0xFF383838.toInt()
        private const val BOX_BG = 0xFFB0B0B0.toInt()

        private val KEEP_ACTIVE_TEXT = Component.translatable("gui.vs_eureka.keep_active")
        private val ARMADA_PARENT_TEXT = Component.translatable("gui.vs_eureka.armada_parent")
        private val ARMADA_CHILD_TEXT = Component.translatable("gui.vs_eureka.armada_child")
        // (S15 box) The Submarine box and its tooltips: before assembly, then, locked, on a submarine and on a plain
        // boat.
        private val SUBMARINE_TEXT = Component.translatable("gui.vs_eureka.submarine")
        private val SUBMARINE_TIP_TEXT: Component = Component.translatable("gui.vs_eureka.submarine.tip")
        private val SUBMARINE_ON_TIP_TEXT: Component = Component.translatable("gui.vs_eureka.submarine.on_tip")
        private val SUBMARINE_OFF_TIP_TEXT: Component = Component.translatable("gui.vs_eureka.submarine.off_tip")

        private val TAB_BOAT_TEXT = Component.translatable("gui.vs_eureka.tab_boat")
        private val TAB_AIRSHIP_TEXT = Component.translatable("gui.vs_eureka.tab_airship")
        private val TAB_SUBMARINE_TEXT = Component.translatable("gui.vs_eureka.tab_submarine")

        private val CRUISE_TEXT = Component.translatable("gui.vs_eureka.cruise_control")

        /** What the cruise section calls itself once it is steering as well as holding speed. */
        private val AUTO_PILOT_TEXT = Component.translatable("gui.vs_eureka.auto_pilot")
        // The cruise axes wear different names on each tab -- see axisLabels. CRUISE_VERTICAL_TEXT is the
        // neutral fallback the checkboxes are constructed with before the first applyAxisLabels.
        private val CRUISE_SPEED_TEXT = Component.translatable("gui.vs_eureka.cruise_speed")
        private val CRUISE_TURN_TEXT = Component.translatable("gui.vs_eureka.cruise_turn")
        private val CRUISE_VERTICAL_TEXT = Component.translatable("gui.vs_eureka.cruise_vertical")
        private val TURN_POPUP_TEXT = Component.translatable("gui.vs_eureka.turn_popup.title")
        private val CRUISE_RUDDER_TEXT = Component.translatable("gui.vs_eureka.cruise_rudder")
        private val CRUISE_SWAY_TEXT = Component.translatable("gui.vs_eureka.cruise_sway")
        // The Sway row's tooltip: what it does, or why it is grey (going too fast, or not a boat).
        // (Q/E sway) Drop and Inventory by their bound names (Q and E by default), which sway her at a helm too; the
        // same two each time, so the Sway row's tip is still rebuilt only when what it says changes.
        private val DROP_KEY_TEXT: Component = Component.keybind("key.drop")
        private val INVENTORY_KEY_TEXT: Component = Component.keybind("key.inventory")
        private val SWAY_TIP_TEXT: Component =
            Component.translatable("gui.vs_eureka.cruise_sway.tip", DROP_KEY_TEXT, INVENTORY_KEY_TEXT)
        private val SWAY_BOAT_TIP_TEXT: Component = Component.translatable("gui.vs_eureka.cruise_sway.boat_tip")
        private val SWAY_POPUP_TEXT = Component.translatable("gui.vs_eureka.sway_popup.title")
        // (speed) The Speed row's pop-up, and the note under its boxes: the halt key and the sway keys by their names.
        private val SPEED_POPUP_TEXT = Component.translatable("gui.vs_eureka.speed_popup.title")
        private val SPEED_NOTE: Component = Component.translatable(
            "gui.vs_eureka.speed_popup.note",
            Component.keybind("key.vs_eureka.helm_halt"),
            Component.keybind("key.vs_eureka.helm_sway_left"),
            Component.keybind("key.vs_eureka.helm_sway_right")
        )
        // (N36) The third row's other two pop-ups, named on its ▼, and the notes under their boxes.
        private val CLIMB_POPUP_TEXT = Component.translatable("gui.vs_eureka.climb_popup.title")
        private val DIVE_POPUP_TEXT = Component.translatable("gui.vs_eureka.dive_popup.title")
        private val CLIMB_NOTE: Component = Component.translatable("gui.vs_eureka.climb_popup.note")
        private val DIVE_NOTE: Component = Component.translatable("gui.vs_eureka.dive_popup.note")
        // (N03) The sway keys by their bound names (the arrows by default); Space and V climb and dive at any speed.
        // (Q/E sway) Then Drop and Inventory by theirs (Q and E by default), which sway her at a helm too.
        private val SWAY_KEYS_NOTE: Component = Component.translatable(
            "gui.vs_eureka.sway_popup.note",
            Component.keybind("key.vs_eureka.helm_sway_left"),
            Component.keybind("key.vs_eureka.helm_sway_right"),
            DROP_KEY_TEXT,
            INVENTORY_KEY_TEXT
        )
        private val CRUISE_AIRSPEED_TEXT = Component.translatable("gui.vs_eureka.cruise_airspeed")
        private val CRUISE_YAW_TEXT = Component.translatable("gui.vs_eureka.cruise_yaw")
        private val CRUISE_CLIMB_TEXT = Component.translatable("gui.vs_eureka.cruise_climb")
        private val CRUISE_DIVE_TEXT = Component.translatable("gui.vs_eureka.cruise_dive")

        private val DISPLAY_HUD_TEXT = Component.translatable("gui.vs_eureka.display_hud")
        // (N19) The Flight Off box and its tooltips.
        private val FLIGHT_LOCK_TEXT = Component.translatable("gui.vs_eureka.flight_lock")
        private val FLIGHT_LOCK_OFF_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.off_tip")
        private val FLIGHT_LOCK_ON_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.on_tip")
        private val FLIGHT_LOCK_AIRBORNE_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.airborne_tip")
        private val FLIGHT_LOCK_NO_BALLOON_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.no_balloon_tip")
        private val FLIGHT_LOCK_CHILD_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.child_tip")
        private val FLIGHT_LOCK_WHEEL_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.wheel_tip")
        // (N19/N20 review) Ticked but not holding yet.
        private val FLIGHT_LOCK_WAITING_TIP_TEXT = Component.translatable("gui.vs_eureka.flight_lock.waiting_tip")

        /** The Crew & Operations book, centred in the column the HUD checkboxes used to fill. */
        private const val BOOK_X = 131

        // Nudged down from 46 to clear a line above the book for the wheel's number. Summon and the crew
        // dropdown both derive their Y from this, so the whole column moves together and keeps its spacing.
        // Six pixels is as far as it can go: Summon's foot lands at 132 and DIVIDER2 sits at 138.
        private const val BOOK_Y = 52

        /** The wheel's number, on the line above the book. */
        private const val HELM_NUMBER_Y = BOOK_Y - 7

        /** Matches ShipHelmIconButton's own label scale, so "Helm: 6/6" reads at the same size as Summon Crew. */
        private const val HELM_NUMBER_SCALE = 0.65f
        /** (0.1.4) The wheel's number on a hull over the helm cap, and its "(max 3)": the crew card's danger red. */
        private const val HELM_OVER_CAP_TEXT = 0xFFA03030.toInt()
        private val HELM_CAP_MAX_TEXT: Component =
            Component.translatable("gui.vs_eureka.helm_cap.max", HelmCap.MAX_HELMS_PER_SHIP)
        private const val BOOK_W = 48
        private const val BOOK_H = 56

        // Summon sits under the book it belongs with, centred on its spine.
        private const val SUMMON_W = 58
        private const val SUMMON_X = BOOK_X + (BOOK_W - SUMMON_W) / 2   // 126
        private const val SUMMON_H = 12
        // Pulled up flush under the book to make room for Return beneath it. The column is boxed in:
        // the book ends at 108 and DIVIDER2 sits at 138, so the two buttons and their gaps have thirty
        // pixels to live in and use twenty-eight of them.
        private const val SUMMON_Y = BOOK_Y + BOOK_H + 2                // 110

        private const val RETURN_W = SUMMON_W
        private const val RETURN_H = SUMMON_H
        private const val RETURN_X = SUMMON_X
        private const val RETURN_Y = SUMMON_Y + SUMMON_H + 2            // 124, foot at 136

        // The crew list takes the wide right-hand slot the ship's weight used to hold, because a crew's name
        // is the longest string on this panel -- "Motley Crew Barnacle" needs the room, and a 76px box spent
        // most of its life marqueeing. Its left edge runs flush against Summon's right, so the pair reads as
        // one block of crew controls rather than two things that happen to be near each other -- so it shares
        // Summon's row as well as its edge.
        /**
         * Taken off EACH side of the crew list -- a tenth of the width it used to span, so the control reads
         * as its own thing rather than as a bar running from the book to the panel edge. It no longer sits
         * flush against Summon; that was the point of the flush arrangement, and this replaces it.
         */
        private const val CREW_LIST_INSET = 13
        private const val CREW_LIST_SPAN = PANEL_WIDTH - PANEL_RIGHT_MARGIN - (SUMMON_X + SUMMON_W) // 130
        private const val CREW_LIST_X = SUMMON_X + SUMMON_W + CREW_LIST_INSET               // 197
        private const val CREW_LIST_W = CREW_LIST_SPAN - 2 * CREW_LIST_INSET                // 104
        private const val CREW_LIST_H = 12
        private const val CREW_LIST_Y = SUMMON_Y

        // The weight readout, stacked rather than side by side: a laden first-rate runs to seven digits and a
        // label beside it left nowhere near enough room, so the label sits centred ABOVE the box. The box is
        // sized to the number rather than to the column -- it only ever holds a figure, and a box far wider
        // than anything it can contain reads as a field waiting to be filled in.
        private const val WEIGHT_BOX_X = 12
        private const val WEIGHT_BOX_W = 84
        private const val WEIGHT_LABEL_H = 11

        // (0.1.4) The Handling row: under the weight box (which ends at 119), above DIVIDER2 (138), across column one.
        private const val HANDLING_X = 12
        private const val HANDLING_Y = 123
        private const val HANDLING_W = 36
        private const val HANDLING_H = 12

        private fun handlingLabel(mode: HandlingMode): Component = Component.translatable(
            when (mode) {
                HandlingMode.DEFAULT -> "gui.vs_eureka.handling.default"
                HandlingMode.MANUAL -> "gui.vs_eureka.handling.manual"
                HandlingMode.DYNAMIC -> "gui.vs_eureka.handling.dynamic"
            }
        )

        private val ASSEMBLER_TEXT = Component.translatable("gui.vs_eureka.assembler")
        private val ASSEMBLER_FLOATER_TEXT = Component.translatable("gui.vs_eureka.assembler_floater")
        private val ASSEMBLER_BALLOON_TEXT = Component.translatable("gui.vs_eureka.assembler_balloon")
        private val ASSEMBLER_SAILS_TEXT = Component.translatable("gui.vs_eureka.assembler_sails")
        private val ASSEMBLER_REPLACE_ALL_TEXT = Component.translatable("gui.vs_eureka.assembler_replace_all")
        private val SHIP_WEIGHT_TEXT = Component.translatable("gui.vs_eureka.ship_weight")
        private val SUMMON_TEXT = Component.translatable("gui.vs_eureka.crew_summon")
        private val RETURN_TEXT = Component.translatable("gui.vs_eureka.crew_return")
        private val NO_CREW_TEXT = Component.translatable("gui.vs_eureka.crew_none")
        private val CREW_LIST_EMPTY_TEXT = Component.translatable("gui.vs_eureka.crew_list_empty")
        private val CREW_LIST_ABOARD_TEXT = Component.translatable("gui.vs_eureka.crew_list_aboard")
        private val PLUS_TEXT = Component.literal("+")

        private val RENAME_TEXT = Component.translatable("gui.vs_eureka.rename")
        private val SAVE_TEXT = Component.translatable("gui.vs_eureka.rename_save")

        private val ASSEMBLE_TEXT = Component.translatable("gui.vs_eureka.assemble")
        private val DISSEMBLE_TEXT = Component.translatable("gui.vs_eureka.disassemble")
        private val ALIGN_TEXT = Component.translatable("gui.vs_eureka.align")
        private val ALIGNING_TEXT = Component.translatable("gui.vs_eureka.aligning")
    }
}
