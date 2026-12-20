package org.valkyrienskies.eureka.gui.shiphelm

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component

/**
 * (0.1.4) One segment of a fill-drawn segmented control on the ship-helm menu: the Handling row's Default, Manual and
 * Dynamic. Drawn like [ShipHelmIconButton], except that the [selected] segment is filled with the tab's [accent] and
 * lettered white, so the row reads as one control with one choice lit. Like the other helm widgets it overrides
 * renderContents (1.21.11 made AbstractButton.renderWidget final).
 */
class ShipHelmSegmentButton(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    text: Component,
    private val font: Font,
    private val selected: () -> Boolean,
    private val accent: () -> Int,
    onPress: OnPress
) : Button(x, y, width, height, text, onPress, DEFAULT_NARRATION) {

    override fun renderContents(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTicks: Float) {
        val lit = selected()
        guiGraphics.fill(x, y, x + width, y + height, if (active) BORDER else DIM_BORDER)
        val bg = when {
            lit -> if (active) accent() else DIM_LIT
            !active -> DIM_BG
            isHovered -> BG_HOVER
            else -> BG
        }
        guiGraphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, bg)

        // pose is a 2D Matrix3x2fStack in 1.21.11 so divide coords by scale.
        val pose = guiGraphics.pose()
        pose.pushMatrix()
        pose.scale(LABEL_SCALE, LABEL_SCALE)
        val labelW = font.width(message) * LABEL_SCALE
        val tx = (x + (width - labelW) / 2f) / LABEL_SCALE
        val ty = (y + (height - font.lineHeight * LABEL_SCALE) / 2f) / LABEL_SCALE
        val color = when {
            lit -> LIT_TEXT
            active -> TEXT
            else -> DIM_TEXT
        }
        guiGraphics.drawString(font, message, Math.round(tx), Math.round(ty), color, false)
        pose.popMatrix()
    }

    companion object {
        private const val LABEL_SCALE = 0.65f
        private const val BORDER = 0xFF404040.toInt()
        private const val BG = 0xFFC6C6C6.toInt()
        private const val BG_HOVER = 0xFFE0E0E0.toInt()
        private const val TEXT = 0xFF404040.toInt()
        private const val LIT_TEXT = 0xFFFFFFFF.toInt()
        private const val DIM_BORDER = 0xFF5A5A5A.toInt()
        private const val DIM_BG = 0xFF8B8B8B.toInt()
        private const val DIM_LIT = 0xFF6E6E6E.toInt()
        private const val DIM_TEXT = 0xFF6E6E6E.toInt()
    }
}
