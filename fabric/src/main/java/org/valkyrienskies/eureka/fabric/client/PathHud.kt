package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.ai.attributes.Attributes
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.path.PathMessages
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A small stack of path messages above the hotbar, and a single-slot prompt line.
 *
 * The action bar this replaces holds one message and is overwritten by the next, so a burst of three arriving
 * on the same tick showed only the third -- for a few frames. Here they queue instead: newest at the bottom,
 * each holding for several seconds and fading out on its own clock.
 *
 * ## Two channels, because they behave differently
 * [add] is for events -- things that happened once and are worth reading. They STACK.
 *
 * [prompt] is for "keep holding this key", which is re-sent every tick for as long as the key is down. Stacking
 * that would bury everything else under forty identical lines in two seconds, so it gets one slot that the
 * newest write replaces and that clears itself shortly after the writes stop.
 *
 * (The hold ring that sat round the crosshair went with the last keys that were held rather than tapped, when
 * the Routes wheel replaced SHIFT+P and SHIFT+R's hold in 0.1.3.)
 */
@Environment(EnvType.CLIENT)
object PathHud {

    private class Entry(val text: Component, val argb: Int, val bornMs: Long, val lifeMs: Long)

    // Written from the network thread's client-executor task and read on the render thread. Copy-on-write
    // because the list is tiny and read far more often than written; the renderer must never see a torn list.
    private val entries = CopyOnWriteArrayList<Entry>()

    @Volatile
    private var promptText: Component? = null

    @Volatile
    private var promptUntilMs = 0L

    // (halt) The halt line: one slot, fed every tick while H is held at a helm (HelmKeys), and when it was last fed.
    @Volatile
    private var haltText: Component? = null

    @Volatile
    private var haltFedMs = 0L

    // (0.1.4) The gunner's line: one slot, fed every tick while the player mans a cannon (CannonClient).
    @Volatile
    private var gunnerText: Component? = null

    @Volatile
    private var gunnerFedMs = 0L

    // (0.1.4) The helm-lost countdown: one slot, fed once a second by the server while a ship near the player rides out
    // her helm-less hold (PathMessages.Kind.COUNTDOWN), and when it was last fed.
    @Volatile
    private var countdownText: Component? = null

    @Volatile
    private var countdownFedMs = 0L

    /** Lines are dropped oldest-first past this, so a runaway sender can't fill the screen. */
    private const val MAX_ENTRIES = 6

    /** Fade duration at the end of a message's life. */
    private const val FADE_MS = 700L

    /** How long a prompt survives its last refresh. Two client ticks plus slack. */
    private const val PROMPT_LINGER_MS = 250L

    private const val LINE_HEIGHT = 11

    /** Bottom of the stack, measured up from the bottom of the screen -- clear of the hotbar and action bar. */
    private const val BOTTOM_MARGIN = 84

    // (halt) The halt line: its scale against the lines above it, its light grey and how opaque it is (0xB4, about
    // 70%), its backdrop's alpha (about 15%, the lines above have 38%), how long it holds after its last feed and how
    // long it then takes to fade, and the room the lines above leave it while it shows.
    private const val HALT_SCALE = 0.75f
    private const val HALT_RGB = 0xD0D0D0
    private const val HALT_TEXT_ALPHA = 0xB4
    private const val HALT_BACKDROP_ALPHA = 0x26
    private const val HALT_LINGER_MS = 250L
    private const val HALT_FADE_MS = 400L
    private const val HALT_ROOM = 10

    // (0.1.4) The hotbar's height, and the room the gunner's line takes above whatever it sits on.
    private const val HOTBAR_HEIGHT = 22
    private const val GUNNER_GAP = 9
    private const val ACTION_BAR_TOP = 73
    private const val ACTION_BAR_BOTTOM = 62

    // (0.1.4) How long the countdown holds after its last feed: it is fed once a second, so a second and a half bridges
    // the gap between two numbers with room to spare, and the last number fades out as she starts to go down.
    private const val COUNTDOWN_LINGER_MS = 1500L

    fun register() {
        HudElementRegistry.addLast(
            Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "path_messages"),
            HudElement { graphics, delta -> render(graphics, delta) }
        )
    }

    /**
     * Queue an event message, unless this player has switched its [topic] off.
     *
     * The filter lives HERE rather than in the packet handler, for two reasons. The route-visibility lines
     * are written straight to this HUD by the keybinds and never cross the wire at all, so a handler-side
     * gate would miss them. And [prompt] needs the same gate, which a gate on the incoming packet would
     * have to duplicate.
     *
     * [topic] is required, with no default, precisely because there are only three call sites in the tree:
     * making it explicit turns "forgot to tag the new one" into a compile error rather than a message that
     * silently cannot be switched off.
     *
     * [seconds] overrides how long this one holds; 0 -- what every caller passes now -- means the player's
     * own `messageSeconds`.
     */
    fun add(text: Component, argb: Int, topic: PathMessages.Topic, seconds: Float = 0.0f) {
        if (!topic.shown) return
        val configured = EurekaConfig.CLIENT.messageSeconds
        val held = if (seconds > 0.0f) seconds.toDouble() else configured
        val life = (held.coerceIn(0.5, 30.0) * 1000.0).toLong()
        entries.add(Entry(text, argb, System.currentTimeMillis(), life))
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
    }

    /** Set (or refresh) the single prompt line. Call every tick while the prompt should be up. */
    fun prompt(text: Component, topic: PathMessages.Topic) {
        if (!topic.shown) return
        promptText = text
        promptUntilMs = System.currentTimeMillis() + PROMPT_LINGER_MS
    }

    /**
     * (halt) Set (or refresh) the halt line, "Halting" or "Halted": call every tick while H is held at a helm. It
     * holds HALT_LINGER_MS after the last call, then fades. Switched in Messages (helmHalt), like any topic.
     */
    fun halt(text: Component) {
        if (!PathMessages.Topic.HELM_HALT.shown) return
        haltText = text
        haltFedMs = System.currentTimeMillis()
    }

    /**
     * (0.1.4) Set (or refresh) the gunner's line while a player mans a cannon: the charge, the round and the reload,
     * in the halt line's small, faint style. Call every tick; it lingers and fades like the halt line.
     */
    fun gunner(text: Component) {
        gunnerText = text
        gunnerFedMs = System.currentTimeMillis()
    }

    /**
     * (0.1.4) Set (or refresh) the helm-lost countdown, "Helm lost - sinking in 5": the server feeds it once a second. It
     * holds COUNTDOWN_LINGER_MS after the last feed, then fades, in the halt line's small, faint style at the gunner line's
     * place. Switched in Messages (helmLost).
     */
    fun countdown(text: Component, topic: PathMessages.Topic) {
        if (!topic.shown) return
        countdownText = text
        countdownFedMs = System.currentTimeMillis()
    }

    fun clear() {
        entries.clear()
        promptText = null
        haltText = null
        gunnerText = null
        countdownText = null
    }

    private fun render(graphics: GuiGraphics, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        // (0.1.4) The rows the hotbar's item name took this frame while it shows a ship's name under it (HotbarShipName),
        // taken before anything can return, so a band is never left over for a later frame.
        val shipNamePair = HotbarShipName.takePair()
        val mc = Minecraft.getInstance()
        if (mc.options.hideGui || mc.player == null) return

        val now = System.currentTimeMillis()
        entries.removeAll { now - it.bornMs >= it.lifeMs }

        val prompt = promptText?.takeIf { now < promptUntilMs }
        // (halt) The halt line, while it is fed and through its linger and fade after.
        val haltAge = now - haltFedMs
        val haltLine = haltText?.takeIf { haltAge < HALT_LINGER_MS + HALT_FADE_MS }
        // (0.1.4) The gunner's line, the same way.
        val gunnerAge = now - gunnerFedMs
        val gunnerLine = gunnerText?.takeIf { gunnerAge < HALT_LINGER_MS + HALT_FADE_MS }
        // (0.1.4) The countdown, the same way on its own longer linger.
        val countdownAge = now - countdownFedMs
        val countdownLine = countdownText?.takeIf { countdownAge < COUNTDOWN_LINGER_MS + HALT_FADE_MS }
        if (entries.isEmpty() && prompt == null && haltLine == null && gunnerLine == null && countdownLine == null) return

        val font = mc.font
        val centreX = graphics.guiWidth() / 2
        val guiHeight = graphics.guiHeight()

        // (0.1.4) The gunner's line has a place of its own, just above the hotbar and whatever bars sit on it; the
        // countdown takes that place, or the place one gap above it while the gunner's line shows. Both worked out
        // before the stack, which must start above them.
        val gunnerAt = if (gunnerLine != null) slimY(mc, guiHeight, true, countdownLine != null, shipNamePair) else null
        val countdownAt = if (countdownLine != null) {
            val base = slimY(mc, guiHeight, gunnerLine != null, true, shipNamePair)
            if (gunnerLine != null) base - GUNNER_GAP else base
        } else {
            null
        }

        // (0.1.4) The stack's bottom row sits at BOTTOM_MARGIN, unless a slim line was lifted into it -- over the
        // ship's name under the hotbar's item name, or above the action bar's band under tall rows of hearts -- when the
        // whole stack starts a line clear above the highest slim line instead, so neither prints over the other.
        var y = guiHeight - BOTTOM_MARGIN
        val slimTop = if (gunnerAt != null && countdownAt != null) min(gunnerAt, countdownAt) else gunnerAt ?: countdownAt
        if (slimTop != null) y = min(y, slimTop - 2 - LINE_HEIGHT)

        // (halt) At the very bottom of the group, small and faint, clear of the action bar and the item name; the lines
        // above make room for it while it shows.
        if (haltLine != null) {
            val fading = (haltAge - HALT_LINGER_MS).coerceAtLeast(0L).toFloat() / HALT_FADE_MS
            drawHalt(graphics, font, haltLine, centreX, y, (1.0f - fading).coerceIn(0.0f, 1.0f))
            y -= HALT_ROOM
        }
        if (gunnerLine != null && gunnerAt != null) {
            val fading = (gunnerAge - HALT_LINGER_MS).coerceAtLeast(0L).toFloat() / HALT_FADE_MS
            drawHalt(graphics, font, gunnerLine, centreX, gunnerAt, (1.0f - fading).coerceIn(0.0f, 1.0f))
        }
        if (countdownLine != null && countdownAt != null) {
            val fading = (countdownAge - COUNTDOWN_LINGER_MS).coerceAtLeast(0L).toFloat() / HALT_FADE_MS
            drawHalt(graphics, font, countdownLine, centreX, countdownAt, (1.0f - fading).coerceIn(0.0f, 1.0f))
        }

        // The prompt sits at the bottom of the group, closest to the crosshair, because it is the one line
        // that is asking the player to do something right now.
        if (prompt != null) {
            drawLine(graphics, font, prompt, centreX, y, 0xFFFFFFFF.toInt(), 1.0f)
            y -= LINE_HEIGHT
        }

        // Newest at the bottom, so a burst reads bottom-up in the order it arrived and older lines drift up
        // and out rather than shoving the newest one around.
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            val age = now - entry.bornMs
            val remaining = entry.lifeMs - age
            val alpha = if (remaining >= FADE_MS) 1.0f else (remaining.toFloat() / FADE_MS).coerceIn(0.0f, 1.0f)
            drawLine(graphics, font, entry.text, centreX, y, entry.argb, alpha)
            y -= LINE_HEIGHT
        }
    }

    /**
     * (0.1.4) The top of the gunner's line: just above the hotbar, or, where hearts, armour and food show, just above
     * those -- the same rows vanilla's Gui.renderPlayerHealth lays out: hearts from guiHeight - 39, extra rows for more
     * health or absorption packed tighter, armour a row above them, air a row above the food.
     */
    private fun gunnerY(mc: Minecraft, guiHeight: Int): Int {
        val player = mc.player
        if (player == null || mc.gameMode?.canHurtPlayer() != true) return guiHeight - HOTBAR_HEIGHT - GUNNER_GAP
        val maxHealth = max(player.getAttributeValue(Attributes.MAX_HEALTH).toFloat(), player.health)
        val absorption = ceil(player.absorptionAmount).toInt()
        val rows = ceil((maxHealth + absorption) / 2.0f / 10.0f).toInt().coerceAtLeast(1)
        val rowHeight = max(10 - (rows - 2), 3)
        var top = guiHeight - 39 - (rows - 1) * rowHeight
        if (player.armorValue > 0) top -= 10
        if (player.isEyeInFluid(FluidTags.WATER) || player.airSupply < player.maxAirSupply) top = min(top, guiHeight - 49)
        val y = top - GUNNER_GAP
        // Rows stacked high (armour over two rows of hearts) would put it in the action bar's band (about guiHeight - 73 to
        // - 62, where refusals and the seat prompt show): then it goes just above that band instead.
        return if (y - 2 < guiHeight - ACTION_BAR_BOTTOM && y + 7 > guiHeight - ACTION_BAR_TOP) guiHeight - ACTION_BAR_TOP - 9 else y
    }

    /**
     * (0.1.4) The top of the gunner's line, [gunner] and [countdown] saying which of the two lines show: [gunnerY],
     * unless the hotbar's item name is showing a ship's name under it ([pair], the rows those two lines take) and one of
     * them would land in it. The blue line takes vanilla's item-name spot, just above the armour row, which is where
     * gunnerY puts this pair in armoured survival (and the countdown above the gunner's line in creative); then both go
     * to the spot gunnerY already keeps above the action bar, and come back down when the name fades. That spot is in the
     * stack's bottom row, so render() starts the stack above it while it is used.
     */
    private fun slimY(mc: Minecraft, guiHeight: Int, gunner: Boolean, countdown: Boolean, pair: IntRange?): Int {
        val base = gunnerY(mc, guiHeight)
        if (pair == null) return base
        // A slim line's backdrop runs from 2 above its top to about 7 below it.
        fun lands(top: Int) = top - 2 <= pair.last && top + 7 > pair.first
        val clash = (gunner && lands(base)) || (countdown && lands(if (gunner) base - GUNNER_GAP else base))
        return if (clash) guiHeight - ACTION_BAR_TOP - 9 else base
    }

    private fun drawLine(
        graphics: GuiGraphics,
        font: net.minecraft.client.gui.Font,
        text: Component,
        centreX: Int,
        y: Int,
        argb: Int,
        alpha: Float
    ) {
        val width = font.width(text)
        val x = centreX - width / 2

        // Backdrop, because these are read against sky, water and terrain in turn and white-on-white is
        // unreadable exactly when a "route lost" message matters most. Fades with the text.
        val backdropAlpha = (alpha * 96).toInt().coerceIn(0, 255)
        graphics.fill(x - 3, y - 2, x + width + 3, y + 9, backdropAlpha shl 24)

        val textAlpha = (alpha * 255).toInt().coerceIn(0, 255)
        graphics.drawString(font, text, x, y, (argb and 0x00FFFFFF) or (textAlpha shl 24), true)
    }

    // (halt) The halt line, HALT_SCALE the size of the lines above, light grey and translucent over a faint backdrop,
    // centred on [centreX] with its top at [y]. [fade] is 1 while it is fed and falls to 0 over its fade. The pose is a
    // 2D Matrix3x2fStack in 1.21.11, so the coordinates are divided by the scale.
    private fun drawHalt(
        graphics: GuiGraphics,
        font: net.minecraft.client.gui.Font,
        text: Component,
        centreX: Int,
        y: Int,
        fade: Float
    ) {
        val textAlpha = (HALT_TEXT_ALPHA * fade).toInt().coerceIn(0, 255)
        // An alpha under 4 reads as opaque to the font, so a line all but faded out is simply not drawn.
        if (textAlpha < 4) return
        val pose = graphics.pose()
        pose.pushMatrix()
        pose.scale(HALT_SCALE, HALT_SCALE)
        val width = font.width(text)
        val x = Math.round(centreX / HALT_SCALE - width / 2.0f)
        val sy = Math.round(y / HALT_SCALE)
        val backdrop = (HALT_BACKDROP_ALPHA * fade).toInt().coerceIn(0, 255)
        graphics.fill(x - 3, sy - 2, x + width + 3, sy + 9, backdrop shl 24)
        graphics.drawString(font, text, x, sy, HALT_RGB or (textAlpha shl 24), false)
        pose.popMatrix()
    }
}
