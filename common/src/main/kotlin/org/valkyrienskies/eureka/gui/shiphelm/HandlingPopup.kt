package org.valkyrienskies.eureka.gui.shiphelm

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.ship.SwayTuning
import org.valkyrienskies.eureka.ship.SpeedTuning
import org.valkyrienskies.eureka.ship.TurnTuning
import org.valkyrienskies.eureka.ship.VerticalTuning
import java.util.Locale

/**
 * A handling pop-up: one set of a ship's own values, opened from the ▼ in front of a cruise checkbox. The Turn
 * row opens [TURN], the ship's turn handling (TurnTuning). The Boats tab's Sway row opens [SWAY], her sway
 * handling (SwayTuning). (speed) The Speed row, on every tab, opens [SPEED], her speed handling (SpeedTuning).
 * (N36) The third row opens [CLIMB] on the Airships tab and [DIVE] on the Submarine tab: her climb and dive sets
 * (VerticalTuning).
 *
 * A box per value, each showing the value the ship runs on. Grey is the default from the config, white is a value
 * the ship has of its own. Enter, Tab or clicking away sets a typed value; an emptied box goes back to the
 * default, and Defaults puts them all back. Under the boxes a spec can keep room for a short [note].
 *
 * Like [CrewDropdown] this is drawn and fed by the screen rather than being a widget itself, because it has
 * to sit over the panel and take the clicks meant for whatever it covers. Its boxes and buttons are real
 * widgets, added to the screen as children so typing reaches them, but drawn here, after everything else.
 *
 * Geometry is panel-relative, like the rest of the helm screen. [originX]/[originY] are the panel's corner.
 */
class HandlingPopup(
    private val font: Font,
    private val originX: Int,
    private val originY: Int,
    private val spec: Spec,
    /** Moves the screen's keyboard focus, which is also what unfocuses the box it leaves. */
    private val setFocus: (GuiEventListener?) -> Unit,
    /** Sends one value to the ship: a field and a value, a negative value meaning back to the default. */
    private val send: (Int, Double) -> Unit
) {

    /** What one pop-up shows and sends. The boxes are the fields in order, and a box's index is its field. */
    class Spec(
        val title: Component,
        val labels: List<Component>,
        val units: List<Component>,
        val tips: List<Component>,
        val defaultsTip: Component,
        /** The field the Defaults button sends: every value back to the default. */
        val resetAll: Int,
        /** A synced value as its box shows it. */
        val format: (field: Int, value: Int) -> String,
        /** Lines of [note] kept free under the boxes. */
        val noteLines: Int = 0
    ) {
        val fields: Int get() = labels.size
    }

    var open = false
        private set

    /** A short note under the boxes, set by the screen. Shown only where the spec keeps room for it. */
    var note: Component? = null

    private val fields = spec.fields

    // The rows under the boxes: the note's, then the buttons', so the pop-up grows by the note's lines.
    private val noteY = ROW0_Y + ROW_DY * fields
    private val buttonY = noteY + NOTE_DY * spec.noteLines + 2
    private val popH = buttonY + BUTTON_H + 6 - POP_Y

    private val boxes = Array(fields) { field ->
        EditBox(font, originX + BOX_X, originY + rowY(field), BOX_W, BOX_H, spec.labels[field]).also { box ->
            box.setMaxLength(7)
            box.setBordered(true)
            box.setFilter { it.matches(NUMBER) }
            box.setTooltip(Tooltip.create(spec.tips[field]))
            box.setResponder {
                if (!syncing) {
                    dirty[field] = true
                    box.setTextColor(OWN_TEXT)
                }
            }
            box.visible = false
        }
    }

    private val defaultsButton = ShipHelmIconButton(
        originX + DEFAULTS_X, originY + buttonY, DEFAULTS_W, BUTTON_H, DEFAULTS_TEXT, font
    ) { resetAll() }.also {
        it.setTooltip(Tooltip.create(spec.defaultsTip))
        it.visible = false
    }

    private val doneButton = ShipHelmIconButton(
        originX + DONE_X, originY + buttonY, DONE_W, BUTTON_H, DONE_TEXT, font
    ) { close() }.also { it.visible = false }

    /** Everything the screen has to register as a child, so clicks and typing can reach it. */
    val widgets: List<AbstractWidget> = boxes.toList() + defaultsButton + doneButton

    // A box the player has typed in and not yet sent. Sent the moment it loses focus, however that happens.
    private val dirty = BooleanArray(fields)

    // True while the screen writes a synced value into a box, so the responder can tell that from typing.
    private var syncing = false

    // The last synced values, and per box the value it showed when something was sent and when: the box
    // keeps what was typed until the server's answer arrives, rather than flicking back for a tick or two.
    private val synced = IntArray(fields) { -1 }
    private val sentOver = IntArray(fields)
    private val sentAt = LongArray(fields)

    fun toggle() = if (open) close() else show()

    private fun show() {
        open = true
        widgets.forEach { it.visible = true }
    }

    /** Close, sending anything typed and not yet sent. */
    fun close() {
        if (!open) return
        for (field in 0 until fields) if (dirty[field]) commit(field)
        if (boxes.any { it.isFocused }) setFocus(null)
        open = false
        widgets.forEach { it.visible = false }
    }

    /**
     * Per frame, from the screen: [usable] says whether this wheel can tune its ship at all, [values] are the
     * synced values in display units and [ownFlags] has a bit for each the ship has set for itself.
     */
    fun update(usable: Boolean, values: IntArray, ownFlags: Int) {
        if (open && !usable) close()
        val now = System.currentTimeMillis()
        for (field in 0 until fields) {
            synced[field] = values[field]
            val box = boxes[field]
            if (!box.isFocused && dirty[field]) commit(field)
            if (box.isFocused || dirty[field]) continue
            if (sentAt[field] != 0L) {
                if (values[field] == sentOver[field] && now - sentAt[field] < ANSWER_WAIT_MS) continue
                sentAt[field] = 0L
            }
            box.setTextColor(if (ownFlags and (1 shl field) != 0) OWN_TEXT else DEFAULT_TEXT)
            val text = spec.format(field, values[field])
            if (box.value != text) {
                syncing = true
                box.value = text
                box.moveCursorToStart(false)
                syncing = false
            }
        }
        defaultsButton.active = ownFlags != 0
    }

    private fun commit(field: Int) {
        dirty[field] = false
        val text = boxes[field].value.trim()
        val value = if (text.isEmpty()) UNSET else text.toDoubleOrNull() ?: return
        sentOver[field] = synced[field]
        sentAt[field] = System.currentTimeMillis()
        send(field, value)
    }

    private fun resetAll() {
        for (field in 0 until fields) {
            dirty[field] = false
            sentAt[field] = 0L
        }
        if (boxes.any { it.isFocused }) setFocus(null)
        send(spec.resetAll, 0.0)
    }

    private fun focus(field: Int) {
        val box = boxes[field]
        setFocus(box)
        // Selected whole, so typing replaces the number rather than adding to it.
        box.moveCursorToEnd(false)
        box.setHighlightPos(0)
    }

    /** Keys while the pop-up is open. It takes every one, so Escape closes the pop-up before the screen. */
    fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!open) return false
        val field = boxes.indexOfFirst { it.isFocused }
        if (field < 0) {
            when (keyCode) {
                GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> close()
                GLFW.GLFW_KEY_TAB -> focus(if (shiftDown(modifiers)) fields - 1 else 0)
            }
            // Anything else stops here too, or the arrow keys would walk the screen's focus onto a widget
            // the pop-up is covering.
            return true
        }
        when (keyCode) {
            GLFW.GLFW_KEY_ESCAPE -> {
                // Abandon the edit: the box goes back to the synced value on the next frame.
                dirty[field] = false
                setFocus(null)
                return true
            }
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (dirty[field]) commit(field)
                setFocus(null)
                return true
            }
            GLFW.GLFW_KEY_TAB -> {
                if (dirty[field]) commit(field)
                val step = if (shiftDown(modifiers)) fields - 1 else 1
                focus((field + step) % fields)
                return true
            }
        }
        // Everything else goes to the box, and no further: the inventory key must not close the screen
        // under a half-typed number.
        boxes[field].keyPressed(keyCode, scanCode, modifiers)
        return true
    }

    private fun shiftDown(modifiers: Int) = (modifiers and GLFW.GLFW_MOD_SHIFT) != 0

    /** A click while the pop-up is open. It takes every click; one outside it closes it. */
    fun mouseClicked(mx: Double, my: Double, mouseButton: Int): Boolean {
        if (!open) return false
        val x = originX + POP_X
        val y = originY + POP_Y
        if (mx < x || mx >= x + POP_W || my < y || my >= y + popH) {
            close()
            return true
        }
        for (box in boxes) {
            if (box.isMouseOver(mx, my)) {
                setFocus(box)
                box.mouseClicked(mx, my, mouseButton)
                return true
            }
        }
        for (button in listOf(defaultsButton, doneButton)) {
            if (button.isMouseOver(mx, my)) {
                button.mouseClicked(mx, my, mouseButton)
                return true
            }
        }
        if (boxes.any { it.isFocused }) setFocus(null)
        return true
    }

    /** Draw AFTER everything else, so it covers the panel it sits over. [accent] is the category's colour. */
    fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTicks: Float, accent: Int) {
        if (!open) return
        // Lifted clear of the screen it covers. The panel's boxes draw their text with a drop shadow, which the
        // font puts a hair in front of the panel (+0.03), so a pop-up drawn at the panel's own depth lost the
        // depth test to it and the numbers underneath showed through. 300 is above the panel and anything on
        // it, and below the tooltips (400).
        val pose = g.pose()
        pose.pushPose()
        pose.translate(0f, 0f, 300f)
        val x = originX + POP_X
        val y = originY + POP_Y
        g.fill(x + 2, y + 2, x + POP_W + 2, y + popH + 2, SHADOW)
        g.fill(x - 1, y - 1, x + POP_W + 1, y + popH + 1, BORDER)
        g.fill(x, y, x + POP_W, y + popH, BG)
        g.drawString(font, spec.title, x + PAD, y + 5, TEXT, false)
        g.fill(x + 4, y + RULE_Y, x + POP_W - 4, y + RULE_Y + 1, accent)
        for (field in 0 until fields) {
            val rowY = originY + rowY(field)
            small(g, spec.labels[field].visualOrderText, originX + LABEL_X, rowY, LABEL_SCALE, BOX_H)
            small(g, spec.units[field].visualOrderText, originX + UNIT_X, rowY, LABEL_SCALE, BOX_H)
            boxes[field].render(g, mouseX, mouseY, partialTicks)
        }
        // The note, wrapped to the pop-up at its own smaller scale, as many lines as the spec keeps room for.
        val text = note
        if (text != null && spec.noteLines > 0) {
            val lines = font.split(text, Math.round((POP_W - 2 * PAD) / NOTE_SCALE))
            for ((i, line) in lines.take(spec.noteLines).withIndex()) {
                small(g, line, originX + LABEL_X, originY + noteY + NOTE_DY * i, NOTE_SCALE, NOTE_DY, NOTE_TEXT)
            }
        }
        defaultsButton.render(g, mouseX, mouseY, partialTicks)
        doneButton.render(g, mouseX, mouseY, partialTicks)
        pose.popPose()
    }

    // Text at a reduced [scale], centred on a row [rowH] tall. The pose is a 3D PoseStack in 1.21.1, so
    // push/scale(s,s,1f) and divide the coordinates by the scale.
    private fun small(
        g: GuiGraphics, text: FormattedCharSequence, absX: Int, rowY: Int, scale: Float, rowH: Int, color: Int = TEXT
    ) {
        val pose = g.pose()
        pose.pushPose()
        pose.scale(scale, scale, 1f)
        val ty = (rowY + (rowH - font.lineHeight * scale) / 2f) / scale
        g.drawString(font, text, Math.round(absX / scale), Math.round(ty), color, false)
        pose.popPose()
    }

    companion object {
        // What an emptied box sends: back to the default. Every tuning uses -1 for it (TurnTuning.UNSET,
        // SwayTuning.UNSET).
        private const val UNSET = -1.0

        // Up to four whole digits and two decimals, or the "--" of a ramp that never ends.
        private val NUMBER = Regex("--|\\d{0,4}(\\.\\d{0,2})?")

        /** How long a box holds a sent value before giving up on the server's answer and showing what it has. */
        private const val ANSWER_WAIT_MS = 1500L

        // Over the cruise column and part of the book's, clear of the divider at 138.
        private const val POP_X = 10
        private const val POP_Y = 38
        private const val POP_W = 152
        private const val PAD = 6
        private const val RULE_Y = 16

        private const val ROW0_Y = POP_Y + 20
        private const val ROW_DY = 14
        private fun rowY(field: Int) = ROW0_Y + ROW_DY * field

        private const val BOX_W = 42
        private const val BOX_H = 12
        private const val UNIT_W = 14
        private const val BOX_X = POP_X + POP_W - PAD - UNIT_W - BOX_W
        private const val UNIT_X = BOX_X + BOX_W + 3
        private const val LABEL_X = POP_X + PAD

        // The labels at the helm checkboxes' reduced scale, the note smaller still, a line every NOTE_DY.
        private const val LABEL_SCALE = ShipHelmCheckbox.LABEL_SCALE
        private const val NOTE_SCALE = 0.65f
        private const val NOTE_DY = 7

        private const val BUTTON_H = 12
        private const val DEFAULTS_X = POP_X + PAD
        private const val DEFAULTS_W = 52
        private const val DONE_W = 40
        private const val DONE_X = POP_X + POP_W - PAD - DONE_W

        private const val SHADOW = 0x55000000
        private const val BORDER = 0xFF000000.toInt()
        private const val BG = 0xFFD0D0D0.toInt()
        private const val TEXT = 0xFF383838.toInt()
        private const val NOTE_TEXT = 0xFF505050.toInt()
        private const val OWN_TEXT = 0xFFE0E0E0.toInt()
        private const val DEFAULT_TEXT = 0xFF8C8C8C.toInt()

        private val DEFAULTS_TEXT = Component.translatable("gui.vs_eureka.turn_popup.defaults")
        private val DONE_TEXT = Component.translatable("gui.vs_eureka.turn_popup.done")

        /** The Turn row's pop-up: the ship's own turn handling (TurnTuning). */
        val TURN = Spec(
            title = Component.translatable("gui.vs_eureka.turn_popup.title"),
            labels = listOf(
                Component.translatable("gui.vs_eureka.turn_popup.top"),
                Component.translatable("gui.vs_eureka.turn_popup.hold"),
                Component.translatable("gui.vs_eureka.turn_popup.ramp"),
                Component.translatable("gui.vs_eureka.turn_popup.cutoff")
            ),
            units = listOf(
                Component.literal("°/s"),
                Component.literal("s"),
                Component.literal("s"),
                Component.literal("s")
            ),
            tips = listOf(
                Component.translatable("gui.vs_eureka.turn_popup.top.tip"),
                Component.translatable("gui.vs_eureka.turn_popup.hold.tip"),
                Component.translatable("gui.vs_eureka.turn_popup.ramp.tip"),
                Component.translatable("gui.vs_eureka.turn_popup.cutoff.tip")
            ),
            defaultsTip = Component.translatable("gui.vs_eureka.turn_popup.defaults.tip"),
            resetAll = TurnTuning.RESET_ALL,
            format = { field, value ->
                when {
                    value < 0 -> ""
                    field != TurnTuning.TOP && value >= TurnTuning.SLOT_NEVER -> "--"
                    field == TurnTuning.TOP -> String.format(Locale.ROOT, "%.1f", value / 10.0)
                    else -> String.format(Locale.ROOT, "%.2f", value / 100.0)
                }
            }
        )

        /** The Boats tab's Sway row's pop-up: the ship's own sway handling (SwayTuning). */
        val SWAY = Spec(
            title = Component.translatable("gui.vs_eureka.sway_popup.title"),
            labels = listOf(
                Component.translatable("gui.vs_eureka.sway_popup.gate"),
                Component.translatable("gui.vs_eureka.sway_popup.top"),
                Component.translatable("gui.vs_eureka.sway_popup.turn_cut"),
                Component.translatable("gui.vs_eureka.sway_popup.speed_cut")
            ),
            units = listOf(
                Component.literal("m/s"),
                Component.literal("m/s"),
                Component.literal("%"),
                Component.literal("%")
            ),
            tips = listOf(
                // (Q/E sway) Drop and Inventory by their bound names (Q and E by default) sway her at a helm too.
                Component.translatable(
                    "gui.vs_eureka.sway_popup.gate.tip",
                    Component.keybind("key.drop"),
                    Component.keybind("key.inventory")
                ),
                Component.translatable("gui.vs_eureka.sway_popup.top.tip"),
                Component.translatable("gui.vs_eureka.sway_popup.turn_cut.tip"),
                Component.translatable("gui.vs_eureka.sway_popup.speed_cut.tip")
            ),
            defaultsTip = Component.translatable("gui.vs_eureka.sway_popup.defaults.tip"),
            resetAll = SwayTuning.RESET_ALL,
            format = { field, value ->
                when {
                    value < 0 -> ""
                    field == SwayTuning.GATE || field == SwayTuning.TOP ->
                        String.format(Locale.ROOT, "%.2f", value / 100.0)
                    else -> value.toString()
                }
            },
            noteLines = 3
        )

        /**
         * (speed) The Speed row's pop-up, on every tab: the ship's own speed handling (SpeedTuning), six times in
         * seconds, to the hundredth. Six rows and a two-line note end at panel y 176, inside the panel.
         */
        val SPEED = Spec(
            title = Component.translatable("gui.vs_eureka.speed_popup.title"),
            labels = listOf(
                Component.translatable("gui.vs_eureka.speed_popup.hold"),
                Component.translatable("gui.vs_eureka.speed_popup.ramp"),
                Component.translatable("gui.vs_eureka.speed_popup.cutoff"),
                Component.translatable("gui.vs_eureka.speed_popup.brake"),
                Component.translatable("gui.vs_eureka.speed_popup.astern"),
                Component.translatable("gui.vs_eureka.speed_popup.halt")
            ),
            units = List(SpeedTuning.FIELDS) { Component.literal("s") },
            tips = listOf(
                Component.translatable("gui.vs_eureka.speed_popup.hold.tip"),
                Component.translatable("gui.vs_eureka.speed_popup.ramp.tip"),
                Component.translatable("gui.vs_eureka.speed_popup.cutoff.tip"),
                Component.translatable("gui.vs_eureka.speed_popup.brake.tip"),
                Component.translatable("gui.vs_eureka.speed_popup.astern.tip"),
                Component.translatable("gui.vs_eureka.speed_popup.halt.tip")
            ),
            defaultsTip = Component.translatable("gui.vs_eureka.speed_popup.defaults.tip"),
            resetAll = SpeedTuning.RESET_ALL,
            format = { _, value -> if (value < 0) "" else String.format(Locale.ROOT, "%.2f", value / 100.0) },
            noteLines = 2
        )

        // (N36) Every Climb and Dive Handling tip ends by saying that an emptied box goes back to her default.
        private val EMPTY_TIP = Component.translatable("gui.vs_eureka.vertical_popup.empty.tip")

        private fun verticalTip(key: String): Component = Component.translatable(key).append(" ").append(EMPTY_TIP)

        /**
         * (N36) The Airships tab's Climb row's pop-up: the ship's own climb set (VerticalTuning), used whenever her
         * balloons fly her. Two top rates in m/s and three times in seconds, to the hundredth like Speed Handling's.
         * Five rows and a two-line note end at panel y 162, inside the panel.
         */
        val CLIMB = Spec(
            title = Component.translatable("gui.vs_eureka.climb_popup.title"),
            labels = listOf(
                Component.translatable("gui.vs_eureka.climb_popup.top_up"),
                Component.translatable("gui.vs_eureka.climb_popup.top_down"),
                Component.translatable("gui.vs_eureka.climb_popup.ramp_up"),
                Component.translatable("gui.vs_eureka.climb_popup.ramp_down"),
                Component.translatable("gui.vs_eureka.climb_popup.stop")
            ),
            units = listOf(
                Component.literal("m/s"),
                Component.literal("m/s"),
                Component.literal("s"),
                Component.literal("s"),
                Component.literal("s")
            ),
            tips = listOf(
                verticalTip("gui.vs_eureka.climb_popup.top_up.tip"),
                verticalTip("gui.vs_eureka.climb_popup.top_down.tip"),
                verticalTip("gui.vs_eureka.climb_popup.ramp_up.tip"),
                verticalTip("gui.vs_eureka.climb_popup.ramp_down.tip"),
                verticalTip("gui.vs_eureka.climb_popup.stop.tip")
            ),
            defaultsTip = Component.translatable("gui.vs_eureka.climb_popup.defaults.tip"),
            resetAll = VerticalTuning.RESET_ALL,
            format = { _, value -> if (value < 0) "" else String.format(Locale.ROOT, "%.2f", value / 100.0) },
            noteLines = 2
        )

        /**
         * (N36) The Submarine tab's Dive row's pop-up: the ship's own dive set (VerticalTuning), used while her depth
         * hold is on, whatever tab is shown. The same shape as [CLIMB].
         */
        val DIVE = Spec(
            title = Component.translatable("gui.vs_eureka.dive_popup.title"),
            labels = listOf(
                Component.translatable("gui.vs_eureka.dive_popup.top_up"),
                Component.translatable("gui.vs_eureka.dive_popup.top_down"),
                Component.translatable("gui.vs_eureka.dive_popup.ramp_up"),
                Component.translatable("gui.vs_eureka.dive_popup.ramp_down"),
                Component.translatable("gui.vs_eureka.dive_popup.stop")
            ),
            units = listOf(
                Component.literal("m/s"),
                Component.literal("m/s"),
                Component.literal("s"),
                Component.literal("s"),
                Component.literal("s")
            ),
            tips = listOf(
                verticalTip("gui.vs_eureka.dive_popup.top_up.tip"),
                verticalTip("gui.vs_eureka.dive_popup.top_down.tip"),
                verticalTip("gui.vs_eureka.dive_popup.ramp_up.tip"),
                verticalTip("gui.vs_eureka.dive_popup.ramp_down.tip"),
                verticalTip("gui.vs_eureka.dive_popup.stop.tip")
            ),
            defaultsTip = Component.translatable("gui.vs_eureka.dive_popup.defaults.tip"),
            resetAll = VerticalTuning.RESET_ALL,
            format = { _, value -> if (value < 0) "" else String.format(Locale.ROOT, "%.2f", value / 100.0) },
            noteLines = 2
        )
    }
}
