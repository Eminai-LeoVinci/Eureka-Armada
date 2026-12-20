package org.valkyrienskies.eureka.fabric.client.compat.controlify

import dev.isxander.controlify.screenop.ScreenProcessor
import dev.isxander.controlify.virtualmouse.VirtualMouseBehaviour
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import org.valkyrienskies.eureka.fabric.client.crew.CrewManifestScreen

/**
 * (0.1.4) Controlify's handling of the Crew & Operations book: its free cursor, always, on every tab and the crew card.
 *
 * The helm menu gets the cursor because it is a container screen, and Controlify gives every container its own
 * processor with the cursor forced on. The book is a plain Screen. Left to Controlify's default it ran in focus mode
 * instead, where the focus only reached the tabs and the few real buttons (and showed on neither), and the painted
 * rows (berths, crews, Operations stops, the card's controls) could not be reached at all. With the cursor (ENABLED)
 * the left stick moves it, Controlify's select clicks (B on a Switch pad, A on an Xbox pad), the right stick is the
 * scroll wheel, and the D-pad snaps between the buttons (up / down scroll a list where one is in view: ArmadaMenus).
 * Controlify's back button (A on a Switch pad) closes the book. The cursor cannot be switched off here, as in the helm.
 *
 * Registered at Controlify's init ([ArmadaMenus.install]). Controlify builds the processor inside Screen's own
 * constructor, before the book's fields exist, so it must never touch screen state; it doesn't.
 */
@Environment(EnvType.CLIENT)
class CrewBookProcessor(screen: CrewManifestScreen) : ScreenProcessor<CrewManifestScreen>(screen) {

    override fun virtualMouseBehaviour(): VirtualMouseBehaviour = VirtualMouseBehaviour.ENABLED
}
