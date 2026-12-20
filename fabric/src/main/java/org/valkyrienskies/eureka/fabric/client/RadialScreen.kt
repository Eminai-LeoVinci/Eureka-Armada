package org.valkyrienskies.eureka.fabric.client

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.resources.language.I18n
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.fabric.PathNetworkingFabric
import org.valkyrienskies.eureka.fabric.client.pad.PadBridge
import org.valkyrienskies.eureka.fabric.client.pad.WheelPad
import org.valkyrienskies.eureka.gui.shiphelm.ShipHelmTab
import org.valkyrienskies.eureka.radial.RadialMenus
import org.valkyrienskies.mod.client.ShipGamepad
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A SHIFT wheel -- follow, guns, crew or routes -- drawn from what the server sent (RadialMenus) and coloured for
 * the ship underfoot. Options sit clockwise from the top, and the pointer's DIRECTION from the middle is what picks
 * one, so a small flick is enough and the edge of the wheel is no boundary. Click to choose, or keep the key down,
 * point, and let go. Esc, a right click or the key again closes it; a greyed option cannot be picked. An option
 * the server marks as the client's own (the Routes wheel's list and show/hide) is labelled and run by [RouteWheel].
 *
 * (0.1.4) A controller points too ([padTick]): either stick lights the option it points at, the D-pad lights the one
 * in its direction (Left / Right again step round, Down again on the bottom lights the middle), a stick click lights
 * the middle, and Controlify's select (Enter, here) chooses what is lit while its back button closes. The ship's
 * orders ([RadialMenus.MASTER]) hands over in place: picking one of its four keeps it up, lit on the pick, until the
 * chosen wheel arrives and takes its place, so there is no flash of the deck between the two.
 */
@Environment(EnvType.CLIENT)
class RadialScreen private constructor(private val menu: Menu) : Screen(Component.literal(menu.title)) {

    /** [client]: one of the client's own options, labelled and run by [RouteWheel] rather than picked back. */
    private class Option(val label: String, val enabled: Boolean, val active: Boolean, val client: Boolean)

    private class Menu(val kind: Int, val theme: Int, val title: String, val options: List<Option>, val centre: Option?)

    private var hovered = NONE
    private var ticksOpen = 0

    /** (0.1.4) What the pad has lit, kept while the stick rests; [NONE] until the pad points at something. */
    private var padLit = NONE

    /** (0.1.4) The pad was used last (the raw read; Controlify says so itself). The mouse moving takes it back. */
    private var padUsed = false

    /** (0.1.4) The stick has been back at rest since the wheel opened: a stick still pushed from the deck points nowhere. */
    private var stickArmed = false

    /** (0.1.4) The ship's orders chose [handedTo] and waits for that wheel to replace it, for [HAND_OVER_TICKS]. */
    private var awaitingHandOver = false
    private var handedTo = NONE
    private var handOverTicks = 0

    /** The key the wheel came up on, and whether it is still down from the press that opened it. */
    private val openKey = PathKeybinds.keyCodeFor(menu.kind)
    private var held = openKey >= 0 && keyDown(openKey)

    override fun isPauseScreen() = false

    // No blur and no dim: the wheel is an order given on deck, and the deck should stay in view behind it.
    override fun renderBackground(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {}

    override fun tick() {
        ticksOpen++
        // A pad's presses here are this wheel's, not deck orders once it closes.
        ShipGamepad.drainPresses()
        if (awaitingHandOver) {
            // Nothing came: the pick was refused or ran out of time. Back to the deck.
            if (++handOverTicks > HAND_OVER_TICKS) onClose()
            return
        }
        if (padTick()) return
        if (!held || keyDown(openKey)) return
        held = false
        // Let go after a deliberate hold and whatever it points at is the pick. A quick tap leaves the wheel open.
        if (ticksOpen >= HOLD_PICK_TICKS && hovered != NONE) {
            choose(hovered)
            // Closed in the middle of the tick, after the cruise guard ran at its head (12-08 review).
            HelmShift.wheelClosedMidTick(Minecraft.getInstance())
        }
    }

    override fun render(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val cx = width / 2
        val cy = height / 2
        hovered = when {
            awaitingHandOver -> handedTo
            // (0.1.4) On the pad the mouse is ignored (Controlify parks it off screen): the pad's pick is what shows.
            padMode() -> padLit.takeIf { usable(it) } ?: NONE
            else -> pointAt(mouseX - cx, mouseY - cy).takeIf { usable(it) } ?: NONE
        }
        drawWheel(graphics, cx, cy)
        drawLabels(graphics, cx, cy)
    }

    /** (0.1.4) The real mouse moved: it points again, until the pad is next used. */
    override fun mouseMoved(mouseX: Double, mouseY: Double) {
        padUsed = false
        super.mouseMoved(mouseX, mouseY)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            onClose()
            return true
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false
        if (awaitingHandOver) return true
        val at = pointAt((event.x() - width / 2.0).roundToInt(), (event.y() - height / 2.0).roundToInt())
        when {
            at == NONE -> onClose()
            usable(at) -> choose(at)
        }
        return true
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        // Ignored while still held from the opening press: a held key repeats, and the repeat is not a second press.
        if (!held && openKey >= 0 && event.key() == openKey) {
            onClose()
            return true
        }
        // (0.1.4) Enter chooses what is lit: Controlify's select button arrives as Enter, and a keyboard player can
        // point with the mouse and press it too. Nothing lit, or greyed, does nothing.
        if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
            if (!awaitingHandOver && usable(hovered)) {
                choose(hovered)
                HelmShift.wheelClosedMidTick(Minecraft.getInstance())
            }
            return true
        }
        return super.keyPressed(event)
    }

    private fun choose(option: Int) {
        val own = menu.options.getOrNull(option)?.client == true
        if (!own) {
            val kind = menu.kind.toByte()
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_RADIAL_PICK, kind, option.toByte())
        }
        // (0.1.4) The ship's orders stays up, lit on the pick, until the wheel it asked for replaces it ([open]).
        if (menu.kind == RadialMenus.MASTER && !own) {
            awaitingHandOver = true
            handedTo = option
            handOverTicks = 0
            hovered = option
            return
        }
        onClose()
        // After the wheel has closed, so a screen the pick opens (the Routes List) is not closed along with it.
        if (own) RouteWheel.pick(menu.kind, option)
    }

    /** (0.1.4) Pointing with the pad: in Controlify's controller mode, or since the pad was last used. */
    private fun padMode(): Boolean = padUsed || PadBridge.backend.isController()

    /**
     * (0.1.4) One tick of the pad: the stick and the D-pad light an option ([padLit]); the raw read's select chooses it
     * and its back closes (Controlify's own select and back arrive as Enter and as a close instead). The first tick's
     * read belongs to the press that opened the wheel and is dropped. True when the wheel was chosen or closed.
     */
    private fun padTick(): Boolean {
        val pad = PadBridge.backend.wheel() ?: return false
        val tilt = sqrt(pad.x * pad.x + pad.y * pad.y)
        if (ticksOpen <= 1) {
            stickArmed = tilt < STICK_REST
            return false
        }
        if (!stickArmed) {
            if (tilt < STICK_REST) stickArmed = true
        } else if (tilt >= STICK_POINT) {
            // Pushed past half: the option it points at. Let go, and the last one pointed at stays lit.
            padLit = sectorOf(pad.x.toDouble(), pad.y.toDouble())
            padUsed = true
        }
        if (pad.dpad != 0) {
            padLit = dpadPick(pad.dpad)
            padUsed = true
        }
        if (pad.centre && menu.centre != null) {
            padLit = RadialMenus.CENTRE
            padUsed = true
        }
        if (pad.back) {
            onClose()
            return true
        }
        if (pad.select) {
            padUsed = true
            val lit = padLit.takeIf { usable(it) } ?: return false
            choose(lit)
            // Closed in the middle of the tick, as a hold-to-pick is.
            HelmShift.wheelClosedMidTick(Minecraft.getInstance())
            return true
        }
        return false
    }

    /**
     * (0.1.4) What a D-pad press lights: the option nearest its direction. Pressed again, Right steps on clockwise and
     * Left anticlockwise while the next option is still on that side of the wheel (so on the six-option Routes wheel
     * Right lights the upper right, then the lower right, then the upper right again), and Down on the bottom option
     * lights the middle button where there is one. Up always lights the top.
     */
    private fun dpadPick(direction: Int): Int {
        val n = menu.options.size
        if (n == 0) return NONE
        val target = nearestSector(direction)
        return when (direction) {
            WheelPad.DPAD_DOWN -> if (padLit == target && menu.centre != null) RadialMenus.CENTRE else target
            WheelPad.DPAD_RIGHT, WheelPad.DPAD_LEFT -> {
                val side = if (direction == WheelPad.DPAD_RIGHT) 1 else -1
                val next = ((padLit + side) % n + n) % n
                if (padLit in 0 until n && sideOf(padLit) == side && sideOf(next) == side) next else target
            }
            else -> target
        }
    }

    /** The option nearest a D-pad direction; a tie goes to the one nearer the top, then to the lower number. */
    private fun nearestSector(direction: Int): Int {
        val n = menu.options.size
        val want = when (direction) {
            WheelPad.DPAD_RIGHT -> PI / 2
            WheelPad.DPAD_DOWN -> PI
            WheelPad.DPAD_LEFT -> 3 * PI / 2
            else -> 0.0
        }
        var best = 0
        var bestOff = Double.MAX_VALUE
        var bestTop = Double.MAX_VALUE
        for (i in 0 until n) {
            val angle = i * 2 * PI / n
            val off = angularGap(angle, want)
            val top = angularGap(angle, 0.0)
            if (off < bestOff - TIE || (abs(off - bestOff) <= TIE && top < bestTop - TIE)) {
                best = i
                bestOff = off
                bestTop = top
            }
        }
        return best
    }

    /** Which side of the wheel an option sits on: 1 right, -1 left, 0 straight up or down. */
    private fun sideOf(option: Int): Int {
        val angle = option * 2 * PI / menu.options.size
        return when {
            angle > TIE && angle < PI - TIE -> 1
            angle > PI + TIE && angle < 2 * PI - TIE -> -1
            else -> 0
        }
    }

    private fun angularGap(a: Double, b: Double): Double {
        var d = abs(a - b) % (2 * PI)
        if (d > PI) d = 2 * PI - d
        return d
    }

    private fun usable(option: Int): Boolean = when (option) {
        NONE -> false
        RadialMenus.CENTRE -> menu.centre?.enabled == true
        else -> menu.options.getOrNull(option)?.enabled == true
    }

    /** Which option the pointer is on: the centre button, a sector by direction, or none in an empty middle. */
    private fun pointAt(dx: Int, dy: Int): Int {
        if (dx * dx + dy * dy <= INNER * INNER) return if (menu.centre != null) RadialMenus.CENTRE else NONE
        return sectorOf(dx.toDouble(), dy.toDouble())
    }

    /** Clockwise from straight up, which is sector 0. */
    private fun sectorOf(dx: Double, dy: Double): Int {
        val n = menu.options.size
        val step = 2 * PI / n
        var angle = atan2(dx, -dy)
        if (angle < 0) angle += 2 * PI
        return ((angle + step / 2) / step).toInt() % n
    }

    /**
     * The ring, a row at a time: each row is cut into runs of one colour and every run is one fill, which is a
     * few hundred quads for the whole wheel. A hairline gap separates the sectors and the centre button.
     */
    private fun drawWheel(graphics: GuiGraphics, cx: Int, cy: Int) {
        val accent = accentOf(menu.theme)
        val idle = mix(accent, BLACK, 0.45f, 0xC8)
        val hover = mix(accent, WHITE, 0.18f, 0xF0)
        val rim = mix(accent, WHITE, 0.35f, 0xFF)
        val n = menu.options.size
        val step = 2 * PI / n
        val fills = IntArray(n) { i ->
            when {
                !menu.options[i].enabled -> DIM
                i == hovered -> hover
                else -> idle
            }
        }
        val centre = menu.centre
        val middle = when {
            centre == null -> EMPTY_MIDDLE
            !centre.enabled -> DIM
            hovered == RadialMenus.CENTRE -> hover
            else -> idle
        }
        val outerSq = OUTER * OUTER
        val rimSq = (OUTER - 2) * (OUTER - 2)
        val innerSq = INNER * INNER
        val gapSq = (INNER + 2) * (INNER + 2)

        for (dy in -OUTER..OUTER) {
            var runStart = -OUTER
            var runColour = 0
            for (dx in -OUTER..OUTER + 1) {
                val colour = if (dx > OUTER) 0 else {
                    val d2 = dx * dx + dy * dy
                    when {
                        d2 > outerSq -> 0
                        d2 <= innerSq -> middle
                        d2 <= gapSq -> 0
                        d2 > rimSq -> rim
                        else -> {
                            var angle = atan2(dx.toDouble(), -dy.toDouble())
                            if (angle < 0) angle += 2 * PI
                            val shifted = angle + step / 2
                            val whole = (shifted / step).toInt()
                            val offset = shifted - whole * step
                            val r = sqrt(d2.toDouble())
                            if (offset * r < 1.0 || (step - offset) * r < 1.0) 0 else fills[whole % n]
                        }
                    }
                }
                if (colour != runColour) {
                    if (runColour != 0) graphics.fill(cx + runStart, cy + dy, cx + dx, cy + dy + 1, runColour)
                    runStart = dx
                    runColour = colour
                }
            }
        }
    }

    private fun drawLabels(graphics: GuiGraphics, cx: Int, cy: Int) {
        val n = menu.options.size
        val r = (INNER + OUTER) / 2.0
        for ((i, option) in menu.options.withIndex()) {
            val angle = i * 2 * PI / n
            val x = cx + (sin(angle) * r).roundToInt()
            val y = cy - (cos(angle) * r).roundToInt()
            // Measured against the room its sector leaves at this radius, and wrapped when it doesn't fit (N02):
            // "Call Crewman" sits over two lines rather than running across the rim. Measured, not hand-placed, so
            // other languages, font packs and wheels with more options all fit the same way.
            val label = if (option.client) RouteWheel.label(menu.kind, i, option.label) else option.label
            val lines = labelLines(label, angle, n, r)
            val top = y - lines.size * font.lineHeight / 2
            val colour = if (option.enabled) TEXT else DIM_TEXT
            for ((k, line) in lines.withIndex()) {
                graphics.drawCenteredString(font, line, x, top + k * font.lineHeight, colour)
            }
            // The order or station already standing, underlined.
            val under = top + lines.size * font.lineHeight + 1
            if (option.active) graphics.fill(x - 10, under, x + 10, under + 2, ACTIVE_BAR)
        }
        val centre = menu.centre
        if (centre != null) {
            graphics.drawCenteredString(font, centre.label, cx, cy - 4, if (centre.enabled) TEXT else DIM_TEXT)
        }
        // The title, and under it any line the server sent after it: a hint on what to do (D14, "Look at a ship,
        // then SHIFT+F" when the follow wheel has no ship in sight).
        val title = menu.title.split('\n')
        for ((k, line) in title.withIndex()) {
            val y = cy - OUTER - 14 - (title.size - 1 - k) * TITLE_LINE
            graphics.drawCenteredString(font, line, cx, y, if (k == 0) TEXT else HINT_TEXT)
        }
        // (0.1.4) On the pad, the pad's own hint, with Controlify's glyphs for its select and back buttons.
        val hint: Component = when {
            awaitingHandOver -> Component.empty()
            padMode() -> padHint()
            else -> Component.literal(HINT)
        }
        graphics.drawCenteredString(font, hint, cx, cy + OUTER + 6, HINT_TEXT)
    }

    private fun padHint(): Component {
        val select = PadBridge.backend.selectGlyph()
        val back = PadBridge.backend.backGlyph()
        return if (select != null && back != null) {
            Component.translatable("gui.vs_eureka.radial.hint_pad", select, back)
        } else {
            Component.translatable("gui.vs_eureka.radial.hint_pad_raw")
        }
    }

    /**
     * [label] as the lines it is drawn on: one if it fits its sector, else wrapped to the room two lines leave.
     */
    private fun labelLines(label: String, angle: Double, n: Int, r: Double): List<FormattedCharSequence> {
        val text = Component.literal(label)
        if (font.width(text) <= roomFor(angle, n, r, 1)) return listOf(text.visualOrderText)
        return font.split(text, roomFor(angle, n, r, 2))
    }

    /**
     * How wide [lines] lines of text centred at [angle] on radius [r] can be and still sit inside their sector:
     * clear of the centre gap, the rim and the hairlines either side. Found by trying half-widths, which copes
     * with any number of options -- the six-slice Routes wheel included -- rather than special-casing four.
     */
    private fun roomFor(angle: Double, n: Int, r: Double, lines: Int): Int {
        val step = 2 * PI / n
        val ox = sin(angle) * r
        val oy = -cos(angle) * r
        val halfHeight = lines * font.lineHeight / 2.0
        fun fits(half: Double): Boolean {
            for (dx in doubleArrayOf(-half, half)) {
                for (dy in doubleArrayOf(-halfHeight, halfHeight)) {
                    val px = ox + dx
                    val py = oy + dy
                    val d = sqrt(px * px + py * py)
                    if (d < INNER + EDGE || d > OUTER - EDGE) return false
                    if (n > 1) {
                        var off = atan2(px, -py) - angle
                        while (off > PI) off -= 2 * PI
                        while (off < -PI) off += 2 * PI
                        if (abs(off) * d > step / 2 * d - EDGE) return false
                    }
                }
            }
            return true
        }
        var lo = 0.0
        var hi = OUTER.toDouble()
        repeat(14) {
            val mid = (lo + hi) / 2
            if (fits(mid)) lo = mid else hi = mid
        }
        return (lo * 2).toInt().coerceAtLeast(MIN_LABEL_WIDTH)
    }

    companion object {
        private const val NONE = -1
        /** Pixels a label keeps clear of the rim, the centre gap and the hairlines between sectors. */
        private const val EDGE = 3.0
        /** Narrowest a label is ever wrapped to, so one tight sector cannot split it a letter a line. */
        private const val MIN_LABEL_WIDTH = 24
        /** Height of a line of the title or of a hint under it. */
        private const val TITLE_LINE = 11
        private const val INNER = 28
        private const val OUTER = 90
        private const val HOLD_PICK_TICKS = 4
        private const val HINT = "Click to choose  -  Esc to close"

        /** (0.1.4) A stick pushed this far points; under [STICK_REST] it is at rest. */
        private const val STICK_POINT = 0.5f
        private const val STICK_REST = 0.3f

        /** (0.1.4) How long the ship's orders waits for the wheel it asked for: a second. */
        private const val HAND_OVER_TICKS = 20

        /** (0.1.4) Two angles this close are a tie (radians). */
        private const val TIE = 1e-6

        private const val TEXT = 0xFFFFFFFF.toInt()
        private const val DIM_TEXT = 0xFF9A9A9A.toInt()
        private const val HINT_TEXT = 0xFFBDBDBD.toInt()
        private const val ACTIVE_BAR = 0xFFFFD24A.toInt()
        private const val DIM = 0xA0383838.toInt()
        private const val EMPTY_MIDDLE = 0x90101010.toInt()
        private const val BLACK = 0xFF000000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        /**
         * The server's answer to a wheel request. Never opens over another screen, whatever is up wins, but for
         * (0.1.4) the ship's orders waiting to hand over to the wheel it asked for.
         */
        fun open(data: ByteArray) {
            val menu = try {
                decode(data)
            } catch (t: Throwable) {
                return
            }
            val minecraft = Minecraft.getInstance()
            val up = minecraft.screen
            if (minecraft.player == null) return
            if (up != null && !(up is RadialScreen && up.awaitingHandOver)) return
            HelmShift.chord()
            minecraft.setScreen(RadialScreen(menu))
        }

        private fun decode(data: ByteArray): Menu = DataInputStream(ByteArrayInputStream(data)).use { input ->
            val kind = input.readByte().toInt()
            val theme = input.readByte().toInt()
            val title = input.readUTF().split('\n').joinToString("\n") { localize(it) }
            val options = List(input.readByte().toInt()) { readOption(input) }
            val centre = if (input.readBoolean()) readOption(input) else null
            Menu(kind, theme, title, options, centre)
        }

        private fun readOption(input: DataInputStream): Option {
            val label = localize(input.readUTF())
            val flags = input.readByte().toInt()
            return Option(label, (flags and 1) != 0, (flags and 2) != 0, (flags and 4) != 0)
        }

        /**
         * (0.1.4) A line the server sent as a lang key (RadialMenus.ARG before each argument), in the player's
         * language; any other line (a ship's name, the older wheels' own words) as it came.
         */
        private fun localize(line: String): String {
            val parts = line.split(RadialMenus.ARG)
            if (!I18n.exists(parts[0])) return line.replace(RadialMenus.ARG, ' ')
            return I18n.get(parts[0], *parts.drop(1).toTypedArray())
        }

        /** The helm menu's own accents: boat blue, airship brass, submarine. */
        private fun accentOf(theme: Int): Int = when (theme) {
            1 -> ShipHelmTab.ACCENT_AIRSHIP
            2 -> ShipHelmTab.ACCENT_SUBMARINE
            else -> ShipHelmTab.ACCENT_BOAT
        }

        private fun mix(a: Int, b: Int, t: Float, alpha: Int): Int {
            fun channel(shift: Int): Int =
                (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt().coerceIn(0, 255)
            return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }

        private fun keyDown(key: Int): Boolean =
            key >= 0 && InputConstants.isKeyDown(Minecraft.getInstance().window, key)
    }
}
