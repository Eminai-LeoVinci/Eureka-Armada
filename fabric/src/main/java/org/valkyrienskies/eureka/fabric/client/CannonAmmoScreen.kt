package org.valkyrienskies.eureka.fabric.client

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.ComponentPath
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.navigation.FocusNavigationEvent
import net.minecraft.client.gui.navigation.ScreenDirection
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.cannon.CannonMounts
import org.valkyrienskies.eureka.cannon.CannonSeat
import org.valkyrienskies.eureka.fabric.CannonNetworkingFabric
import org.valkyrienskies.eureka.fabric.client.pad.PadBridge
import org.valkyrienskies.eureka.item.RoundKind
import java.util.Locale

/**
 * (0.1.4) The gunner's ammo menu, opened with A at a manned cannon: a thin, wide panel in the helm pop-ups' style.
 *
 * Top row: every kind of round on hand -- in the gunner's inventory and in the ship's Shot-tagged holds, shulker boxes
 * included -- plain copper to netherite, then explosive, incendiary and armor-piercing, each copper to netherite, with
 * how many there are. Click one to load the gun with it. Bottom row: the 1x, 2x and 3x charges, the gun's lit, each
 * with its reload; hovering says which key sets it at the gun. Bottom right: Restock, which fills every powder well and
 * the shot slot (R at the gun does the same).
 *
 * Over the game, not instead of it: no pause and no blur. Escape, right-click or the Ammo key again closes it.
 *
 * (0.1.4) On a pad (through Controlify) and on the arrow keys, a highlight walks the panel. Each painted cell is an
 * invisible focus stop ([Cell]); the panel paints them itself, so the mouse works the menu exactly as before.
 *  - Two areas: the rounds, and 1x / 2x / 3x / Restock. Left and right walk an area and wrap round at its ends. Down
 *    goes from the rounds to the lit charge, Up back to the round last highlighted (else the loaded one, else the first).
 *  - The highlight starts on the round the gun is loading (else the first round, else the lit charge), and a Restock
 *    refresh of the menu keeps it where it was ([Focus]).
 *  - Controlify's select (B on a Switch pad) or RT picks the highlighted cell, as a click does; Enter or Space too.
 *    Controlify's back (A on a Switch pad) or LT closes the menu, as Escape does. Controlify drives the stops through
 *    vanilla focus (nextFocusPath, onPress), so nothing here names a Controlify type: LT and RT come through [PadBridge].
 */
@Environment(EnvType.CLIENT)
class CannonAmmoScreen(
    private val menu: CannonMounts.AmmoMenu,
    /** (0.1.4) The highlight of the menu this one replaces (a Restock refresh, or a resize), or null for none. */
    private var carry: Focus? = null
) : Screen(Component.translatable("gui.vs_eureka.cannon_ammo.title")) {

    /**
     * (0.1.4) Where the highlight sat: a round by its kind ([round]), else a bottom cell ([bottom]:
     * 0-2 the charges, 3 Restock), and the round last highlighted ([visited]) for Up from the bottom row.
     */
    data class Focus(val round: RoundKind?, val bottom: Int, val visited: RoundKind?)

    private class Round(val kind: RoundKind, val count: Int, val stack: ItemStack)

    /**
     * (0.1.4) One focus stop: a round ([bottom] false, [index] into the rounds) or a bottom cell ([bottom] true, [index]
     * 0-2 the charges, 3 Restock). Never drawn and never clicked: the panel paints it and [mouseClicked] hit-tests it as
     * before. Selecting it (Controlify's select, Enter, Space, RT) does what a click on it does.
     */
    private inner class Cell(val bottom: Boolean, val index: Int, x: Int, y: Int, w: Int, h: Int, label: Component) :
        AbstractButton(x, y, w, h, label) {

        override fun onPress(input: InputWithModifiers) = activate(this)

        // 1.21.11: AbstractButton's renderWidget is final and paints through renderContents.
        override fun renderContents(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) = Unit

        override fun updateWidgetNarration(output: NarrationElementOutput) = defaultButtonNarrationText(output)
    }

    /** (0.1.5) At a gun ashore there are no holds to name. */
    private val ashore = CannonSeat.isShoreSeat(Minecraft.getInstance().player?.vehicle)
    private val noneText: Component = if (ashore) NONE_ASHORE_TEXT else NONE_TEXT

    private val rounds: List<Round> = menu.offers.mapNotNull { offer ->
        val kind = RoundKind.read(offer.ball, offer.charge, offer.enchants) ?: return@mapNotNull null
        val registries = Minecraft.getInstance().level?.registryAccess()
        Round(kind, offer.count, if (registries != null) kind.stack(registries) else ItemStack(kind.item))
    }

    /** The charge lit in the bottom row: the gun's, or the one just clicked. */
    private var charge = menu.charge

    private var panelX = 0
    private var panelY = 0
    private var panelW = 0
    private var cellsX = 0
    private var chargesX = 0
    private var restockX = 0
    private var restockW = 0

    /** (0.1.4) The focus stops, one per round and four along the bottom (1x, 2x, 3x, Restock), rebuilt by [init]. */
    private val roundCells = ArrayList<Cell>()
    private val bottomCells = ArrayList<Cell>()

    /** (0.1.4) The round last highlighted (an index into [rounds]), where Up from the bottom row goes back to; -1 none. */
    private var visited = -1

    /** The Ammo key is still down from opening the menu: until it is let go, it does not close it. */
    private var ammoKeyHeld = false

    /** The Restock key is down (held into this menu, or pressed in it): a held key repeats, and only a fresh press counts. */
    private var restockKeyHeld = false

    override fun isPauseScreen(): Boolean = false

    /**
     * The gun went (shot away, bottled, seat gone): the menu goes with it rather than sitting there doing nothing.
     * (0.1.4) The pad's menu buttons, through Controlify: LT / ZL again closes it (the press that opened it does not), RT
     * / ZR picks the highlighted cell, and Restock and Next charge work here too if the player bound them.
     */
    override fun tick() {
        super.tick()
        val mc = minecraft
        if (!CannonClient.manning(mc)) {
            onClose()
            return
        }
        val pad = PadBridge.backend.ammoMenu() ?: return
        if (pad.close) {
            onClose()
            return
        }
        if (pad.select) {
            pick()
            if (mc.screen !== this) return
        }
        if (pad.restock) restock()
        if (pad.chargeNext) setCharge(charge.coerceIn(1, 3) % 3 + 1)
    }

    /** No blur and no dim: the sea stays in view. */
    override fun renderBackground(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) = Unit

    override fun init() {
        val cellsW = maxOf(rounds.size, 1) * CELL
        val chargesW = 3 * CHARGE_W + 2 * CHARGE_GAP
        val noneW = if (rounds.isEmpty()) font.width(noneText) else 0
        restockW = maxOf(font.width(RESTOCK_TEXT) + 10, RESTOCK_MIN_W)
        panelW = maxOf(cellsW, chargesW + ROW_GAP + restockW, MIN_W, noneW) + PAD * 2
        // The Ammo key that opened this may still be down, and a held key repeats: it closes the menu only once let go.
        ammoKeyHeld = ammoKeyDown()
        restockKeyHeld = keyDown(CannonClient.restockKey())
        panelX = (width - panelW) / 2
        panelY = (height * 0.62).toInt() - PANEL_H / 2
        cellsX = panelX + (panelW - cellsW) / 2
        // The charges on the left of the bottom row, Restock on the right.
        chargesX = panelX + PAD
        restockX = panelX + panelW - PAD - restockW
        // (0.1.4) The focus stops, on the cells the panel paints (children only: render never draws them).
        roundCells.clear()
        bottomCells.clear()
        val rowY = panelY + ROUNDS_Y
        rounds.forEachIndexed { i, round ->
            roundCells += addWidget(Cell(false, i, cellsX + i * CELL, rowY, CELL, CELL, round.stack.hoverName))
        }
        val chargeY = panelY + CHARGES_Y
        for (n in 1..3) {
            val label = Component.translatable("gui.vs_eureka.cannon_ammo.charge", n)
            bottomCells += addWidget(Cell(true, n - 1, chargeX(n), chargeY, CHARGE_W, CHARGE_H, label))
        }
        bottomCells += addWidget(Cell(true, RESTOCK, restockX, chargeY, restockW, CHARGE_H, RESTOCK_TEXT))
    }

    /**
     * (0.1.4) The first highlight. A Restock refresh or a resize puts back the one the menu had. Otherwise vanilla focuses
     * only on the keyboard, or on the pad (Controlify lets it), and then the highlight starts on the loaded round: a
     * mouse player never sees one. A highlight already up stays (Controlify asks again when the pad wakes).
     */
    override fun setInitialFocus() {
        if (focused is Cell) return
        val carried = carry
        carry = null
        if (carried != null) {
            val cell = cellFor(carried)
            if (cell != null) {
                setInitialFocus(cell)
                return
            }
        }
        super.setInitialFocus()
        if (focused != null) preferred()?.let { setInitialFocus(it) }
    }

    /** (0.1.4) A resize rebuilds the stops: the highlight comes back on the same cell. */
    override fun rebuildWidgets() {
        if (carry == null) carry = padFocus()
        super.rebuildWidgets()
    }

    /** (0.1.4) Note the round last highlighted, for Up from the bottom row. */
    override fun setFocused(listener: GuiEventListener?) {
        super.setFocused(listener)
        val cell = listener as? Cell ?: return
        if (!cell.bottom) visited = cell.index
    }

    /**
     * (0.1.4) The pad's walk (Controlify sends the D-pad and the left stick here as arrow events): see the class note.
     * Null stays put. Other events (Tab) take vanilla's walk.
     */
    override fun nextFocusPath(event: FocusNavigationEvent): ComponentPath? {
        if (event !is FocusNavigationEvent.ArrowNavigation) return super.nextFocusPath(event)
        val target = step(event.direction()) ?: return null
        if (target === focused) return null
        return ComponentPath.path(this, ComponentPath.leaf(target))
    }

    /** (0.1.4) Where [direction] goes from the highlight; with none yet, the highlight appears where it would start. */
    private fun step(direction: ScreenDirection): Cell? {
        val at = focused as? Cell ?: return preferred()
        if (!at.bottom) {
            val n = roundCells.size
            return when (direction) {
                ScreenDirection.LEFT -> roundCells.getOrNull((at.index - 1 + n) % n)
                ScreenDirection.RIGHT -> roundCells.getOrNull((at.index + 1) % n)
                ScreenDirection.DOWN -> litCell()
                ScreenDirection.UP -> null
            }
        }
        val n = bottomCells.size
        return when (direction) {
            ScreenDirection.LEFT -> bottomCells.getOrNull((at.index - 1 + n) % n)
            ScreenDirection.RIGHT -> bottomCells.getOrNull((at.index + 1) % n)
            ScreenDirection.UP -> roundCells.getOrNull(visited) ?: loadedCell() ?: roundCells.firstOrNull()
            ScreenDirection.DOWN -> null
        }
    }

    /** (0.1.4) Where the highlight starts: the loaded round, else the first round, else the lit charge. */
    private fun preferred(): Cell? = loadedCell() ?: roundCells.firstOrNull() ?: litCell()

    /** (0.1.4) The stop of the round the gun is loading, if it is on hand. */
    private fun loadedCell(): Cell? =
        roundCells.getOrNull(rounds.indexOfFirst { chosen(it) })

    /** (0.1.5) Whether [round] is the kind the gun is loading, enchantments and all. */
    private fun chosen(round: Round): Boolean =
        round.kind.ball.ordinal == menu.chosenBall && round.kind.charge.ordinal == menu.chosenCharge &&
            round.kind.enchants == menu.chosenEnchants

    /** (0.1.4) The stop of the lit charge. */
    private fun litCell(): Cell? = bottomCells.getOrNull(charge.coerceIn(1, 3) - 1)

    /** (0.1.4) The highlight now, for the menu that replaces this one (CannonClient.onAmmo); null with none. */
    fun padFocus(): Focus? {
        val at = focused as? Cell ?: return null
        val last = rounds.getOrNull(visited)?.kind
        if (at.bottom) return Focus(null, at.index, last)
        val round = rounds.getOrNull(at.index) ?: return null
        return Focus(round.kind, -1, last)
    }

    /** (0.1.4) The stop a carried [focus] names here (a round used up falls back to the start), and its last round. */
    private fun cellFor(focus: Focus): Cell? {
        visited = focus.visited?.let { kind -> rounds.indexOfFirst { it.kind == kind } } ?: -1
        val round = focus.round ?: return bottomCells.getOrNull(focus.bottom)
        return roundCells.getOrNull(rounds.indexOfFirst { it.kind == round }) ?: preferred()
    }

    /** (0.1.4) What selecting [cell] does, the same as a click on it: load a round and close, set a charge, or restock. */
    private fun activate(cell: Cell) {
        if (!cell.bottom) {
            val round = rounds.getOrNull(cell.index) ?: return
            CannonNetworkingFabric.sendPick(round.kind)
            onClose()
        } else if (cell.index == RESTOCK) {
            restock()
        } else {
            setCharge(cell.index + 1)
        }
    }

    /** (0.1.4) RT's pick: the highlighted cell, as Controlify's select presses it; with none yet, the highlight appears. */
    private fun pick() {
        val at = focused as? Cell
        if (at == null) {
            preferred()?.let { setInitialFocus(it) }
            return
        }
        at.playDownSound(minecraft.soundManager)
        at.onPress(PAD_SELECT)
    }

    /** (0.1.4) A click on a cell moves a highlight that is up onto it, so it never sits on another cell. */
    private fun followClick(cell: Cell?) {
        if (cell != null && focused is Cell) focused = cell
    }

    // 1.21.11: GUI elements draw in the order they are submitted and tooltips go last by themselves, so the panel needs
    // no lift above the game (1.21.1 drew it 300 up, and its tooltips 300 higher still).
    override fun render(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        graphics.fill(panelX + 2, panelY + 2, panelX + panelW + 2, panelY + PANEL_H + 2, SHADOW)
        graphics.fill(panelX, panelY, panelX + panelW, panelY + PANEL_H, BORDER)
        graphics.fill(panelX + 1, panelY + 1, panelX + panelW - 1, panelY + PANEL_H - 1, BG)
        graphics.drawString(font, title, panelX + PAD, panelY + 4, TEXT, false)
        graphics.fill(panelX + PAD, panelY + RULE_Y, panelX + panelW - PAD, panelY + RULE_Y + 1, RULE)

        // (0.1.4) The highlighted cell gets the hover paint and a ring, white inside black, so it shows on a lit cell too.
        val at = focused as? Cell
        val rowY = panelY + ROUNDS_Y
        if (rounds.isEmpty()) {
            graphics.drawString(font, noneText, panelX + PAD, rowY + 4, NOTE, false)
        }
        var hovered: Round? = null
        rounds.forEachIndexed { i, round ->
            val x = cellsX + i * CELL
            val chosen = chosen(round)
            val over = mouseX in x until x + CELL && mouseY in rowY until rowY + CELL
            val focus = at != null && !at.bottom && at.index == i
            if (chosen) graphics.fill(x, rowY, x + CELL, rowY + CELL, LIT)
            if (over || focus) graphics.fill(x, rowY, x + CELL, rowY + CELL, HOVER)
            if (over) hovered = round
            if (focus) ring(graphics, x, rowY, CELL, CELL)
            graphics.renderItem(round.stack, x + 2, rowY + 2)
            graphics.renderItemDecorations(font, round.stack, x + 2, rowY + 2, countText(round.count))
        }

        val chargeY = panelY + CHARGES_Y
        var hoveredCharge = 0
        for (n in 1..3) {
            val x = chargeX(n)
            val lit = n == charge
            val over = mouseX in x until x + CHARGE_W && mouseY in chargeY until chargeY + CHARGE_H
            val focus = at != null && at.bottom && at.index == n - 1
            if (over) hoveredCharge = n
            graphics.fill(x, chargeY, x + CHARGE_W, chargeY + CHARGE_H, BUTTON_BORDER)
            graphics.fill(x + 1, chargeY + 1, x + CHARGE_W - 1, chargeY + CHARGE_H - 1, if (lit) ACCENT else if (over || focus) HOVER_BG else BUTTON_BG)
            if (focus) ring(graphics, x - 1, chargeY - 1, CHARGE_W + 2, CHARGE_H + 2)
            val label = Component.translatable("gui.vs_eureka.cannon_ammo.charge", n)
            graphics.drawString(font, label, x + (CHARGE_W - font.width(label)) / 2, chargeY + 2, if (lit) LIT_TEXT else TEXT, false)
        }
        val overRestock = mouseX in restockX until restockX + restockW && mouseY in chargeY until chargeY + CHARGE_H
        val focusRestock = at != null && at.bottom && at.index == RESTOCK
        graphics.fill(restockX, chargeY, restockX + restockW, chargeY + CHARGE_H, BUTTON_BORDER)
        graphics.fill(restockX + 1, chargeY + 1, restockX + restockW - 1, chargeY + CHARGE_H - 1, if (overRestock || focusRestock) HOVER_BG else BUTTON_BG)
        if (focusRestock) ring(graphics, restockX - 1, chargeY - 1, restockW + 2, CHARGE_H + 2)
        graphics.drawString(font, RESTOCK_TEXT, restockX + (restockW - font.width(RESTOCK_TEXT)) / 2, chargeY + 2, TEXT, false)

        // Tooltips on top of everything (1.21.11 draws them at the end of the frame by themselves).
        hovered?.let { round -> tooltip(graphics, roundTip(round, false), mouseX, mouseY) }
        if (hoveredCharge > 0) tooltip(graphics, chargeTip(hoveredCharge), mouseX, mouseY)
        if (overRestock) tooltip(graphics, restockTip(), mouseX, mouseY)
        // (0.1.4) Nothing under the mouse (Controlify parks it off screen): the highlighted cell's tooltip, above the panel.
        if (hovered == null && hoveredCharge == 0 && !overRestock && at != null) focusTooltip(graphics, at)
    }

    /** The left edge of the [n]x charge button. */
    private fun chargeX(n: Int): Int = chargesX + (n - 1) * (CHARGE_W + CHARGE_GAP)

    // (0.1.5) An enchanted round's enchantments under its name, as on the item itself.
    private fun roundTip(round: Round, pad: Boolean): List<Component> = listOf(round.stack.hoverName) + enchantLines(round) + listOf(
        Component.translatable("gui.vs_eureka.cannon_ammo.count", round.count),
        Component.translatable(if (pad) "gui.vs_eureka.cannon_ammo.load_tip_pad" else "gui.vs_eureka.cannon_ammo.load_tip")
    )

    private fun enchantLines(round: Round): List<Component> {
        val lines = ArrayList<Component>()
        round.stack.enchantments.addToTooltip(Item.TooltipContext.of(Minecraft.getInstance().level), lines::add, TooltipFlag.NORMAL, round.stack)
        return lines
    }

    private fun chargeTip(n: Int): List<Component> {
        val tenths = menu.reloadTenths.getOrNull(n - 1) ?: 0
        return listOf(
            Component.translatable("gui.vs_eureka.cannon_ammo.charge_tip", n, seconds(tenths)),
            Component.translatable("gui.vs_eureka.cannon_ammo.charge_key_tip", CannonClient.chargeKey(n))
        )
    }

    private fun restockTip(): List<Component> = listOf(
        Component.translatable(if (ashore) "gui.vs_eureka.cannon_ammo.restock_tip_ashore" else "gui.vs_eureka.cannon_ammo.restock_tip"),
        Component.translatable("gui.vs_eureka.cannon_ammo.restock_key_tip", CannonClient.restockKeyName())
    )

    /** (0.1.4) The highlighted [cell]'s tooltip, its bottom just above the panel, from the cell's left edge. */
    private fun focusTooltip(graphics: GuiGraphics, cell: Cell) {
        val lines = when {
            !cell.bottom -> roundTip(rounds.getOrNull(cell.index) ?: return, true)
            cell.index == RESTOCK -> restockTip()
            else -> chargeTip(cell.index + 1)
        }
        val wrapped = wrap(lines)
        // Vanilla draws a tooltip 12 right of and 12 above the point, 8 high for one line and 10 a line for more.
        val high = if (wrapped.size == 1) 8 else wrapped.size * 10
        graphics.setTooltipForNextFrame(font, wrapped, cell.x - 12, panelY + 7 - high)
    }

    /** (0.1.4) An outline ring around a highlighted cell: black outside, white inside. */
    private fun ring(graphics: GuiGraphics, x: Int, y: Int, w: Int, h: Int) {
        graphics.renderOutline(x, y, w, h, FOCUS_OUTER)
        graphics.renderOutline(x + 1, y + 1, w - 2, h - 2, FOCUS_INNER)
    }

    /** Restock the gun, and have the menu sent back to show it. */
    private fun restock() = CannonNetworkingFabric.send(CannonNetworkingFabric.RESTOCK, 1)

    /** Whether the Ammo binding's key or mouse button is down right now. */
    private fun ammoKeyDown(): Boolean = keyDown(CannonClient.ammoKey())

    /** Whether [key] (a key or a mouse button) is down right now. */
    private fun keyDown(key: InputConstants.Key): Boolean {
        val window = minecraft?.window ?: return false
        return when (key.type) {
            InputConstants.Type.KEYSYM -> key.value >= 0 && InputConstants.isKeyDown(window, key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window.handle(), key.value) == GLFW.GLFW_PRESS
            else -> false
        }
    }

    /** Whether [button] is the Ammo binding's mouse button (beyond left and right, which work the menu). */
    private fun isAmmoButton(button: Int): Boolean {
        val key = CannonClient.ammoKey()
        return button >= 2 && key.type == InputConstants.Type.MOUSE && key.value == button
    }

    private fun isAmmoKey(keyCode: Int): Boolean {
        val key = CannonClient.ammoKey()
        return key.type == InputConstants.Type.KEYSYM && key.value == keyCode
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val button = event.button()
        if (isAmmoButton(button)) {
            if (!ammoKeyHeld) onClose()
            return true
        }
        if (button == 1) {
            onClose()
            return true
        }
        // A charge or Restock bound to a mouse button works here too, as its key does.
        if (button >= 2 && CannonClient.restockKey() == InputConstants.Type.MOUSE.getOrCreate(button)) {
            restock()
            return true
        }
        if (button >= 2) {
            val measures = CannonClient.chargeFor(InputConstants.Type.MOUSE.getOrCreate(button))
            if (measures > 0) {
                setCharge(measures)
                return true
            }
        }
        if (button != 0) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt()
        val my = event.y().toInt()
        val rowY = panelY + ROUNDS_Y
        rounds.forEachIndexed { i, round ->
            val x = cellsX + i * CELL
            if (mx in x until x + CELL && my in rowY until rowY + CELL) {
                CannonNetworkingFabric.sendPick(round.kind)
                onClose()
                return true
            }
        }
        val chargeY = panelY + CHARGES_Y
        if (mx in restockX until restockX + restockW && my in chargeY until chargeY + CHARGE_H) {
            followClick(bottomCells.getOrNull(RESTOCK))
            restock()
            return true
        }
        for (n in 1..3) {
            val x = chargeX(n)
            if (mx in x until x + CHARGE_W && my in chargeY until chargeY + CHARGE_H) {
                followClick(bottomCells.getOrNull(n - 1))
                charge = n
                CannonNetworkingFabric.send(CannonNetworkingFabric.CHARGE, n)
                return true
            }
        }
        // A click off the panel closes it, as a pop-up would.
        if (mx !in panelX until panelX + panelW || my !in panelY until panelY + PANEL_H) {
            onClose()
            return true
        }
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (isAmmoButton(event.button())) {
            ammoKeyHeld = false
            return true
        }
        return super.mouseReleased(event)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (isAmmoKey(event.key())) {
            if (!ammoKeyHeld) onClose()
            return true
        }
        val pressedKey = InputConstants.getKey(event)
        if (pressedKey == CannonClient.restockKey()) {
            if (!restockKeyHeld) restock()
            restockKeyHeld = true
            return true
        }
        // The charge keys work here too, as the charge buttons' hints say.
        val measures = CannonClient.chargeFor(pressedKey)
        if (measures > 0) {
            setCharge(measures)
            return true
        }
        // (0.1.4) The arrow keys walk the highlight as the pad does: vanilla's own arrow walk would skip this screen's.
        val direction = when (event.key()) {
            GLFW.GLFW_KEY_LEFT -> ScreenDirection.LEFT
            GLFW.GLFW_KEY_RIGHT -> ScreenDirection.RIGHT
            GLFW.GLFW_KEY_UP -> ScreenDirection.UP
            GLFW.GLFW_KEY_DOWN -> ScreenDirection.DOWN
            else -> null
        }
        if (direction != null) {
            nextFocusPath(FocusNavigationEvent.ArrowNavigation(direction))?.let { changeFocus(it) }
            return true
        }
        // Enter and Space select the highlighted cell (vanilla's button press), Escape closes.
        return super.keyPressed(event)
    }

    override fun keyReleased(event: KeyEvent): Boolean {
        if (isAmmoKey(event.key())) ammoKeyHeld = false
        if (InputConstants.getKey(event) == CannonClient.restockKey()) restockKeyHeld = false
        return super.keyReleased(event)
    }

    private fun setCharge(measures: Int) {
        charge = measures
        CannonNetworkingFabric.send(CannonNetworkingFabric.CHARGE, measures)
    }

    /**
     * A tooltip, each line wrapped to [TIP_WIDTH] so a long hint never runs off the screen. 1.21.11 draws it at the end
     * of the frame, over everything.
     */
    private fun tooltip(graphics: GuiGraphics, lines: List<Component>, mouseX: Int, mouseY: Int) {
        graphics.setTooltipForNextFrame(font, wrap(lines), mouseX, mouseY)
    }

    private fun wrap(lines: List<Component>): List<FormattedCharSequence> = lines.flatMap { font.split(it, TIP_WIDTH) }

    private fun countText(count: Int): String = if (count > 999) "999+" else count.toString()

    private fun seconds(tenths: Int): String = String.format(Locale.ROOT, "%.1f", tenths / 10.0).removeSuffix(".0")

    companion object {
        private const val PAD = 6
        private const val CELL = 20
        private const val MIN_W = 120
        private const val RULE_Y = 14
        private const val ROUNDS_Y = 18
        private const val CHARGES_Y = 42
        private const val CHARGE_W = 30
        private const val CHARGE_H = 12
        private const val CHARGE_GAP = 4
        private const val PANEL_H = 60
        private const val ROW_GAP = 8
        private const val RESTOCK_MIN_W = 44
        private const val TIP_WIDTH = 200

        /** (0.1.4) Restock's place in the bottom row's focus stops, after the three charges. */
        private const val RESTOCK = 3

        /** (0.1.4) 1.21.11: a button's press names its input; RT's pick presses as Enter would. */
        private val PAD_SELECT = object : InputWithModifiers {
            override fun input(): Int = GLFW.GLFW_KEY_ENTER
            override fun modifiers(): Int = 0
        }

        // The helm pop-ups' palette (HandlingPopup).
        private const val SHADOW = 0x55000000
        private const val BORDER = 0xFF000000.toInt()
        private const val BG = 0xFFD0D0D0.toInt()
        private const val TEXT = 0xFF383838.toInt()
        private const val NOTE = 0xFF505050.toInt()
        private const val RULE = 0xFF8B8B8B.toInt()
        private const val LIT = 0x401F5C8B
        private const val HOVER = 0x30FFFFFF
        private const val BUTTON_BORDER = 0xFF404040.toInt()
        private const val BUTTON_BG = 0xFFC6C6C6.toInt()
        private const val HOVER_BG = 0xFFE0E0E0.toInt()
        private const val ACCENT = 0xFF1F5C8B.toInt()
        private const val LIT_TEXT = 0xFFFFFFFF.toInt()

        // (0.1.4) The pad's highlight ring.
        private const val FOCUS_OUTER = 0xFF000000.toInt()
        private const val FOCUS_INNER = 0xFFFFFFFF.toInt()

        private val NONE_TEXT: Component = Component.translatable("gui.vs_eureka.cannon_ammo.none")
        private val NONE_ASHORE_TEXT: Component = Component.translatable("gui.vs_eureka.cannon_ammo.none_ashore")
        private val RESTOCK_TEXT: Component = Component.translatable("gui.vs_eureka.cannon_ammo.restock")
    }
}
