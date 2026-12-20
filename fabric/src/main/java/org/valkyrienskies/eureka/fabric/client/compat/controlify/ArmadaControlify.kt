package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.api.ControlifyApi
import dev.isxander.controlify.api.entrypoint.ControlifyEntrypoint
import dev.isxander.controlify.api.entrypoint.InitContext
import dev.isxander.controlify.api.entrypoint.PreInitContext
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import org.slf4j.LoggerFactory
import org.valkyrienskies.eureka.fabric.client.pad.PadBridge
import org.valkyrienskies.eureka.gui.PadMenus

/**
 * (0.1.4) Armada's Controlify entrypoint ("controlify" in fabric.mod.json). Controlify calls it only when it is
 * installed, so this package is the only code that names a Controlify type, and it is reached from nowhere else but
 * the gated mixin config. Without Controlify, Armada never loads any of it.
 *
 * Pre-init registers the gun's bindings and the deck's ship orders, with their contexts ([ArmadaPadBindings]); init sets
 * up the menus ([ArmadaMenus]: the crew book's cursor, the tab buttons, the D-pad's scroll, the wheels' pad picking),
 * points Armada's pad reads at those bindings ([PadBridge], [ControlifyPadBackend]) and sets up the silencing fallback
 * ([GunSilence]). Controlify catches and logs what an entrypoint throws, so each step logs a line of its own: without
 * it in latest.log, the step did not happen.
 */
@Environment(EnvType.CLIENT)
class ArmadaControlify : ControlifyEntrypoint {

    override fun onControlifyPreInit(ctx: PreInitContext) {
        val count = ArmadaPadBindings.register(ctx.bindings())
        LOGGER.info("[vs_eureka] Controlify compat: {} bindings registered (cannon, ship orders)", count)
    }

    override fun onControlifyInit(ctx: InitContext) {
        // (0.1.4) The menus first: they lean on Controlify's own bindings only, not on Armada's.
        try {
            ArmadaMenus.install()
            // (0.1.4) Only now do the helm menu's and the crew book's raw ShipGamepad reads stand down: Controlify's tab
            // buttons and D-pad reach them through ArmadaMenus. Merely installed is not enough: if this setup throws
            // (an older or changed Controlify), the screens keep their 0.1.3 pad reads rather than lose the bumpers.
            PadMenus.controlifyLoaded = true
            LOGGER.info("[vs_eureka] Controlify compat: the crew book has the cursor, the tab buttons and D-pad work Armada's menus, and the wheels take the pad")
        } catch (t: Throwable) {
            LOGGER.error("[vs_eureka] Controlify compat: setting up Armada's menus failed; they keep Controlify's defaults and their own pad reads", t)
        }
        if (!ArmadaPadBindings.registered) {
            LOGGER.warn("[vs_eureka] Controlify compat: Armada's bindings were never registered; its cannon and ship-orders pad controls stay off")
            return
        }
        PadBridge.backend = ControlifyPadBackend
        GunSilence.install()
        LOGGER.info("[vs_eureka] Controlify compat: the pad is read through Controlify (cannon controls, ship orders, wheels)")
    }

    override fun onControllersDiscovered(api: ControlifyApi) = Unit

    private companion object {
        private val LOGGER = LoggerFactory.getLogger("vs_eureka")
    }
}
