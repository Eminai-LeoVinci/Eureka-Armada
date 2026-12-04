package org.valkyrienskies.eureka.gui.shiphelm

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component

/**
 * The small ▼ in front of a cruise checkbox that opens that axis's pop-up.
 *
 * Code-drawn like every other widget on the helm: a triangle pointing down, or up while its pop-up is open,
 * greyed when there is nothing to open. Like the other helm widgets it overrides renderContents (1.21.11 made
 * AbstractButton.renderWidget final).
 */
class ShipHelmCaretButton(
    x: Int,
    y: Int,
    narration: Component,
    private val isOpen: () -> Boolean,
    onPress: OnPress
) : Button(x, y, W, H, narration, onPress, DEFAULT_NARRATION) {

    override fun renderContents(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTicks: Float) {
        val open = isOpen()
        val color = when {
            !active -> DIM
            isHovered || isFocused || open -> HOVER
            else -> COLOR
        }
        // Five pixels wide and three tall, centred in the hitbox: rows of 5, 3 and 1, flipped while open.
        val cx = x + width / 2
        val top = y + (height - 3) / 2
        for (row in 0 until 3) {
            val half = if (open) row else 2 - row
            guiGraphics.fill(cx - half, top + row, cx + half + 1, top + row + 1, color)
        }
    }

    companion object {
        const val W = 7
        const val H = ShipHelmCheckbox.BOX
        private const val COLOR = 0xFF404040.toInt()
        private const val HOVER = 0xFF2A6099.toInt()
        private const val DIM = 0xFF8A8A8A.toInt()
    }
}
