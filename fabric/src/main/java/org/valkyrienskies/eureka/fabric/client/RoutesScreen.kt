package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Renderable
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.fabric.PathNetworkingFabric
import org.valkyrienskies.eureka.gui.ScrollNotches
import org.valkyrienskies.eureka.gui.shiphelm.ShipHelmButton
import org.valkyrienskies.eureka.path.ClientPathState
import org.valkyrienskies.eureka.path.ShipPaths
import org.valkyrienskies.mod.client.ShipGamepad

/**
 * The Routes List (N21, the user's design of 12-07), opened from the top of the Routes wheel: every route this client
 * knows, to scroll through, show or hide, rename, delete, and pick for the wheel's Playback and Follow.
 *
 * Each row is an eye that shows or hides that route's line -- drawn open or crossed, with a tooltip saying which, the
 * way Blender and GIMP mark what is drawn -- then the name, in gold when it is the route the wheel will use, then Use,
 * Rename and Delete. Delete asks once more on the same button. Renames and deletes go to the server, which sends the
 * new list to every client (S05 made renames reach them), and this screen rebuilds when that list arrives.
 */
@Environment(EnvType.CLIENT)
class RoutesScreen : Screen(TITLE) {

    private var left = 0
    private var top = 0
    private var panelH = 0
    private var visible = 1
    private var scroll = 0
    private var renaming = 0L
    private var nameValue = ""
    private var nameBox: EditBox? = null
    private var confirmDelete = 0L
    private var seen = 0L

    /** A rebuild asked for by a click, run on the next tick; see [rebuildLater]. */
    private var dirty = false

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        visible = ((height - 40 - LIST_TOP - FOOTER) / ROW).coerceIn(1, MAX_ROWS)
        panelH = LIST_TOP + visible * ROW + FOOTER
        left = (width - PANEL_W) / 2
        top = (height - panelH) / 2
        seen = stamp()
        val routes = rows()
        scroll = scroll.coerceIn(0, (routes.size - visible).coerceAtLeast(0))

        for ((i, route) in routes.drop(scroll).take(visible).withIndex()) {
            val y = top + LIST_TOP + i * ROW
            addRenderableWidget(ShipHelmButton(left + EYE_X, y, EYE_W, BTN_H, Component.empty(), font) {
                ClientPathState.setVisible(route.id, !ClientPathState.isVisible(route.id))
            })
            if (renaming == route.id) {
                nameBox = addRenderableWidget(
                    EditBox(font, left + NAME_X, y, RENAME_X - NAME_X - GAP, BTN_H, RENAME_TEXT)
                ).also {
                    it.setMaxLength(ShipPaths.MAX_ROUTE_NAME)
                    it.value = nameValue
                    it.setResponder { typed -> nameValue = typed }
                    it.isFocused = true
                    this.focused = it
                }
                addRenderableWidget(ShipHelmButton(left + RENAME_X, y, RENAME_W, BTN_H, SAVE_TEXT, font) {
                    commitRename(send = true)
                })
                addRenderableWidget(ShipHelmButton(left + DELETE_X, y, DELETE_W, BTN_H, CANCEL_TEXT, font) {
                    commitRename(send = false)
                })
            } else {
                addRenderableWidget(ShipHelmButton(left + USE_X, y, USE_W, BTN_H, USE_TEXT, font) {
                    ClientPathState.preferredRouteId = route.id
                    rebuildLater()
                })
                addRenderableWidget(ShipHelmButton(left + RENAME_X, y, RENAME_W, BTN_H, RENAME_TEXT, font) {
                    nameValue = route.name
                    renaming = route.id
                    confirmDelete = 0L
                    rebuildLater()
                })
                val sure = confirmDelete == route.id
                addRenderableWidget(
                    ShipHelmButton(left + DELETE_X, y, DELETE_W, BTN_H, if (sure) SURE_TEXT else DELETE_TEXT, font) {
                        if (sure) delete(route.id) else confirmDelete = route.id
                        rebuildLater()
                    }
                )
            }
        }

        val footY = top + panelH - 8 - BTN_H
        addRenderableWidget(ShipHelmButton(left + 8, footY, NEAREST_W, BTN_H, NEAREST_TEXT, font) {
            ClientPathState.preferredRouteId = 0L
            rebuildLater()
        })
        addRenderableWidget(ShipHelmButton(left + PANEL_W - 8 - DONE_W, footY, DONE_W, BTN_H, DONE_TEXT, font) {
            onClose()
        })
    }

    private fun rebuild() {
        clearWidgets()
        nameBox = null
        // Nothing keeps focus across a rebuild: the widget that had it is gone, and Enter or Space would fire it.
        focused = null
        init()
    }

    /**
     * Rebuild on the next tick rather than inside a click: vanilla hands focus to the clicked button AFTER its
     * press, which took it straight back off the name box a Rename had just opened.
     */
    private fun rebuildLater() {
        dirty = true
    }

    /** Alphabetical, so a route keeps its place in the list while the ships around it come and go. */
    private fun rows(): List<ClientPathState.Route> =
        ClientPathState.routes.values.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))

    /**
     * Changes whenever a route is added, deleted or renamed: what tells this screen the server's list moved on. A
     * sum, so the map handing its routes back in another order is not mistaken for a change.
     */
    private fun stamp(): Long =
        ClientPathState.routes.values.sumOf { it.id * 1_000_003L + it.name.hashCode() } + ClientPathState.routes.size

    override fun tick() {
        // A pad's presses here are this screen's, not deck orders once it closes.
        ShipGamepad.drainPresses()
        if (dirty) {
            dirty = false
            rebuild()
            return
        }
        // Not while a name is being typed: rebuilding would throw the half-typed name away.
        if (renaming == 0L && stamp() != seen) rebuild()
    }

    /** The route the wheel acts on, decided as the server decides it: the one her ship flies, else the pick. */
    private fun wheelRoute(): Long {
        val flown = ClientPathState.localRouteId
        return if (flown != 0L && ClientPathState.routes.containsKey(flown)) flown else ClientPathState.preferredRouteId
    }

    private fun commitRename(send: Boolean) {
        val id = renaming
        val name = nameValue.trim()
        if (send && name.isNotEmpty() && name != ClientPathState.routes[id]?.name) {
            PathNetworkingFabric.sendRouteRename(id, name)
        }
        renaming = 0L
        rebuildLater()
    }

    private fun delete(id: Long) {
        PathNetworkingFabric.sendRouteDelete(id)
        if (ClientPathState.preferredRouteId == id) ClientPathState.preferredRouteId = 0L
        confirmDelete = 0L
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (renaming != 0L) {
            when (keyCode) {
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    commitRename(send = true)
                    return true
                }
                GLFW.GLFW_KEY_ESCAPE -> {
                    commitRename(send = false)
                    return true
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    /**
     * (0.1.4) The wheel's fractions, carried (ScrollNotches). A controller's stick under Controlify's cursor sends a
     * small step every frame, and a row for each of those raced down the list; now they add up to rows.
     */
    private val wheelNotches = ScrollNotches()

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (scrollY == 0.0 || renaming != 0L) return false
        val notches = wheelNotches.take(scrollY)
        if (notches != 0) {
            scroll -= notches
            rebuild()
        }
        return true
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTicks: Float) {
        // 1.21.1: renderBackground is ours to call, and FIRST -- it runs the menu blur, which would smear anything
        // drawn before it. Widgets drawn directly: super.render would call it again and blur the panel.
        renderBackground(guiGraphics, mouseX, mouseY, partialTicks)
        drawPanel(guiGraphics)
        for (child in children()) if (child is Renderable) child.render(guiGraphics, mouseX, mouseY, partialTicks)
        drawEyes(guiGraphics)
        eyeTooltip(mouseX, mouseY)?.let { guiGraphics.renderTooltip(font, it, mouseX, mouseY) }
    }

    /** Everything under the widgets: the panel, the header, the names, and the scroll marks. */
    private fun drawPanel(g: GuiGraphics) {
        g.fill(left - 1, top - 1, left + PANEL_W + 1, top + panelH + 1, BORDER)
        g.fill(left, top, left + PANEL_W, top + panelH, PANEL)
        g.drawString(font, TITLE, left + 8, top + 7, ACCENT, false)
        val flown = ClientPathState.routes[ClientPathState.localRouteId]?.name
        val picked = ClientPathState.routes[ClientPathState.preferredRouteId]?.name
        val uses = when {
            flown != null -> "Your ship is flying '$flown', so the wheel acts on it"
            picked != null -> "The wheel uses '$picked'"
            else -> "The wheel uses the nearest route"
        }
        g.drawString(font, font.plainSubstrByWidth(uses, PANEL_W - 16), left + 8, top + 18, DIM, false)

        val routes = rows()
        if (routes.isEmpty()) {
            g.drawCenteredString(font, EMPTY_TEXT, left + PANEL_W / 2, top + LIST_TOP + 6, DIM)
        }
        for ((i, route) in routes.drop(scroll).take(visible).withIndex()) {
            val y = top + LIST_TOP + i * ROW
            if (renaming == route.id) continue
            val colour = when {
                route.id == wheelRoute() -> ACCENT
                ClientPathState.isFlown(route.id) -> FLOWN
                else -> TEXT
            }
            val room = USE_X - NAME_X - GAP
            val name = if (font.width(route.name) <= room) route.name
            else font.plainSubstrByWidth(route.name, room - font.width("...")) + "..."
            g.drawString(font, name, left + NAME_X, y + (BTN_H - 8) / 2, colour, false)
        }
        if (scroll > 0) g.drawString(font, "^", left + PANEL_W - 8, top + LIST_TOP - 9, DIM, false)
        if (scroll + visible < routes.size) {
            g.drawString(font, "v", left + PANEL_W - 8, top + LIST_TOP + visible * ROW - 4, DIM, false)
        }
    }

    /** Each row's eye, over its blank button: drawn after the widgets, or the button's fill would cover it. */
    private fun drawEyes(g: GuiGraphics) {
        for ((i, route) in rows().drop(scroll).take(visible).withIndex()) {
            drawEye(g, left + EYE_X, top + LIST_TOP + i * ROW, ClientPathState.isVisible(route.id))
        }
    }

    /** An eye: open while the route's line is drawn, crossed through while it is not. */
    private fun drawEye(g: GuiGraphics, x: Int, y: Int, open: Boolean) {
        val cx = x + EYE_W / 2
        val cy = y + BTN_H / 2
        val ink = if (open) EYE_OPEN else EYE_SHUT
        for ((dy, half) in ALMOND) g.fill(cx - half, cy + dy, cx + half, cy + dy + 1, ink)
        g.fill(cx - 2, cy - 2, cx + 2, cy + 2, PUPIL)
        if (!open) {
            for (k in -6..5) g.fill(cx + k, cy - k - 1, cx + k + 2, cy - k, SLASH)
        }
    }

    /** What the eye under the pointer would do, for its tooltip. */
    private fun eyeTooltip(mouseX: Int, mouseY: Int): Component? {
        if (mouseX < left + EYE_X || mouseX >= left + EYE_X + EYE_W) return null
        val row = (mouseY - top - LIST_TOP).let { if (it < 0) return null else it / ROW }
        if ((mouseY - top - LIST_TOP) % ROW >= BTN_H) return null
        val route = rows().drop(scroll).getOrNull(row)?.takeIf { row < visible } ?: return null
        return if (ClientPathState.isVisible(route.id)) HIDE_TIP else SHOW_TIP
    }

    companion object {
        private val TITLE: Component = Component.literal("Routes")
        private val RENAME_TEXT: Component = Component.literal("Rename")
        private val SAVE_TEXT: Component = Component.literal("Save")
        private val CANCEL_TEXT: Component = Component.literal("Cancel")
        private val USE_TEXT: Component = Component.literal("Use")
        private val DELETE_TEXT: Component = Component.literal("Delete")
        private val SURE_TEXT: Component = Component.literal("Sure?")
        private val NEAREST_TEXT: Component = Component.literal("Use nearest")
        private val DONE_TEXT: Component = Component.literal("Done")
        private val EMPTY_TEXT: Component = Component.literal("No routes yet -- Record Route on the SHIFT+R wheel.")
        private val SHOW_TIP: Component = Component.literal("Show this route's line")
        private val HIDE_TIP: Component = Component.literal("Hide this route's line")

        private const val PANEL_W = 300
        private const val LIST_TOP = 32
        private const val FOOTER = 36
        private const val ROW = 24
        private const val MAX_ROWS = 8
        private const val BTN_H = 20
        private const val GAP = 4
        private const val EYE_X = 8
        private const val EYE_W = 20
        private const val NAME_X = EYE_X + EYE_W + GAP
        private const val USE_X = 154
        private const val USE_W = 34
        private const val RENAME_X = USE_X + USE_W + GAP
        private const val RENAME_W = 50
        private const val DELETE_X = RENAME_X + RENAME_W + GAP
        private const val DELETE_W = 44
        private const val NEAREST_W = 80
        private const val DONE_W = 50

        /** The eye's outline, row by row from its centre: (row offset, half width). */
        private val ALMOND = listOf(-3 to 2, -2 to 5, -1 to 7, 0 to 8, 1 to 7, 2 to 5, 3 to 2)

        private const val PANEL = 0xE0181818.toInt()
        private const val BORDER = 0xFF5A5A5A.toInt()
        private const val TEXT = 0xFFFFFFFF.toInt()
        private const val DIM = 0xFFA0A0A0.toInt()
        private const val ACCENT = 0xFFFFD24A.toInt()
        private const val FLOWN = 0xFF9BE38A.toInt()
        private const val EYE_OPEN = 0xFFE8E8E8.toInt()
        private const val EYE_SHUT = 0xFF6E6E6E.toInt()
        private const val PUPIL = 0xFF202020.toInt()
        private const val SLASH = 0xFFE05050.toInt()
    }
}
