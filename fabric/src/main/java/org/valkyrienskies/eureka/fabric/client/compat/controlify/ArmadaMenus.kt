package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.api.bind.ControlifyBindApi
import dev.isxander.controlify.api.bind.InputBindingSupplier
import dev.isxander.controlify.api.event.ControlifyEvents
import dev.isxander.controlify.controller.ControllerEntity
import dev.isxander.controlify.screenop.ScreenProcessor
import dev.isxander.controlify.screenop.ScreenProcessorFactory
import dev.isxander.controlify.screenop.ScreenProcessorProvider
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import org.slf4j.LoggerFactory
import org.valkyrienskies.eureka.fabric.client.RadialScreen
import org.valkyrienskies.eureka.fabric.client.crew.CrewManifestScreen
import org.valkyrienskies.eureka.gui.PadMenu

/**
 * (0.1.4) Armada's menus on a controller, through Controlify.
 *
 *  - The Crew & Operations book gets Controlify's free cursor, on every tab and the crew card ([CrewBookProcessor]).
 *    The helm menu has it already, as every container screen does.
 *  - Controlify's own tab buttons (`controlify:gui_next_tab` / `gui_prev_tab`: R / L on a Switch pad, RB / LB on an
 *    Xbox pad, wherever the player rebound them) step the tab strip of whichever Armada screen is open: the helm's
 *    Boats & Ships | Air Ships | Submarine, the book's Operations | Roster | Crews ([PadMenu.padTab]). Controlify's own
 *    handling only works a vanilla TabNavigationBar, and Armada's strips are not one, so its tab buttons did nothing.
 *  - The D-pad's up / down scroll a screen's list where it has one in view ([PadMenu.padScroll]), handed over by the
 *    gated mixin into Controlify's cursor snap (MixinVirtualMouseHandlerPadScroll). Elsewhere they snap the cursor.
 *  - (0.1.4) The wheels (RadialScreen) never get the cursor, and Controlify's focus walk stands aside there
 *    ([WheelProcessor]): the wheel points with the sticks and the D-pad itself, and Controlify's select and back
 *    choose (as Enter) and close.
 *
 * The screens stay vanilla: they implement [PadMenu] and name no Controlify type. Nothing here may throw into
 * Controlify's tick (it would crash the game there): a failure is logged once and that part switches itself off.
 */
@Environment(EnvType.CLIENT)
object ArmadaMenus {

    private val LOGGER = LoggerFactory.getLogger("vs_eureka")

    private lateinit var nextTab: InputBindingSupplier
    private lateinit var prevTab: InputBindingSupplier

    private var tabsFailed = false
    private var scrollFailed = false

    /** Once, at Controlify's init. */
    fun install() {
        ScreenProcessorProvider.registerProvider(
            CrewManifestScreen::class.java,
            object : ScreenProcessorFactory.Factory<CrewManifestScreen> {
                override fun apply(screen: CrewManifestScreen): ScreenProcessor<in CrewManifestScreen> = CrewBookProcessor(screen)
            }
        )
        ScreenProcessorProvider.registerProvider(
            RadialScreen::class.java,
            object : ScreenProcessorFactory.Factory<RadialScreen> {
                override fun apply(screen: RadialScreen): ScreenProcessor<in RadialScreen> = WheelProcessor(screen)
            }
        )
        val binds = ControlifyBindApi.get()
        nextTab = binds.createSupplier(ResourceLocation.fromNamespaceAndPath(CONTROLIFY, "gui_next_tab"))
        prevTab = binds.createSupplier(ResourceLocation.fromNamespaceAndPath(CONTROLIFY, "gui_prev_tab"))
        // Fired after Controlify has run the open screen's processor on this tick's pad state, so a press read here
        // is this tick's (Controlify.tickActiveController). Only in controller mode, which is the only time it matters.
        ControlifyEvents.ACTIVE_CONTROLLER_TICKED.register { update -> tabs(update.controller()) }
    }

    private fun tabs(controller: ControllerEntity) {
        if (tabsFailed) return
        try {
            val menu = Minecraft.getInstance().screen as? PadMenu ?: return
            when {
                nextTab.onOrNull(controller)?.justPressed() == true -> menu.padTab(1)
                prevTab.onOrNull(controller)?.justPressed() == true -> menu.padTab(-1)
            }
        } catch (t: Throwable) {
            tabsFailed = true
            LOGGER.error("[vs_eureka] Controlify compat: switching Armada's menu tabs failed; the tab buttons are off", t)
        }
    }

    /**
     * The D-pad's up ([up]) or down, from Controlify's cursor snap: true when the open Armada screen scrolled a list
     * with it, and the snap is then skipped. Called by MixinVirtualMouseHandlerPadScroll.
     */
    @JvmStatic
    fun dpadScroll(up: Boolean): Boolean {
        if (scrollFailed) return false
        return try {
            val menu = Minecraft.getInstance().screen as? PadMenu ?: return false
            menu.padScroll(if (up) 1 else -1)
        } catch (t: Throwable) {
            scrollFailed = true
            LOGGER.error("[vs_eureka] Controlify compat: D-pad scrolling in Armada's menus failed and is off", t)
            false
        }
    }

    private const val CONTROLIFY = "controlify"
}
