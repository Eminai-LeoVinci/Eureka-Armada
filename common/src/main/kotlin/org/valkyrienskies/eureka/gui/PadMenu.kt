package org.valkyrienskies.eureka.gui

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvents

/**
 * (0.1.4) An Armada screen a game controller drives past what Controlify does by itself: the bumpers walk its tab
 * strip, and the D-pad scrolls its list where it has one.
 *
 * Vanilla types only. The helm menu lives in common, and Armada must load and play with no Controlify at all, so no
 * screen ever names a Controlify type. With Controlify installed its compat (fabric, compat/controlify/ArmadaMenus)
 * calls these from Controlify's own controller tick: its tab buttons (L / R on a Switch pad, LB / RB on an Xbox pad,
 * wherever the player rebound them) and the D-pad's cursor snap up / down. Without it the screens call [padTab]
 * from their raw ShipGamepad reads, as before.
 */
interface PadMenu {

    /** Step the tab strip: +1 the next tab (R / RB), -1 the previous one (L / LB), wrapping. True if the tab changed. */
    fun padTab(step: Int): Boolean

    /**
     * The D-pad's up / down as a wheel: [notches] +1 is up, -1 down, the way a wheel reports it. True when the screen
     * took the press (it has a list in view to scroll); false leaves it to Controlify, whose cursor then snaps as usual.
     */
    fun padScroll(notches: Int): Boolean = false
}

/** (0.1.4) What every [PadMenu] shares. */
object PadMenus {

    /**
     * Set once, by Armada's Controlify compat (fabric, ArmadaControlify) when its menus are hooked up, not merely when
     * Controlify is installed: Controlify then owns the pad, and the bumpers, the D-pad and the sticks reach Armada's
     * screens through it. So the screens' raw ShipGamepad reads stand down. On a pad GLFW can see as well (XInput) each
     * press would otherwise act twice, and on the Switch Pro pad that Controlify's SDL drives, GLFW sees nothing anyway.
     * If that hookup fails, it stays false and the screens keep their own pad reads. This 1.20.1 build has no Controlify
     * compat (Controlify 2.1.1, the last for 1.20.1, crashes at launch), so here it is always false.
     */
    @JvmField
    @Volatile
    var controlifyLoaded = false

    /** The click a tab makes when the mouse picks it, for a tab the pad picked. */
    fun tabClick() {
        Minecraft.getInstance().soundManager.play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f))
    }
}
