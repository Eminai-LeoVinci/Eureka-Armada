package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import org.valkyrienskies.eureka.bottle.ShipBottle
import org.valkyrienskies.eureka.item.BottledShipItem

/**
 * (0.1.4) The ship's name under the hotbar's item name, so a player carrying several Bottled Ships can tell which one
 * is in hand without opening the inventory.
 *
 * Vanilla shows the picked item's name above the hotbar for a couple of seconds after the slot changes, and every
 * filled bottle is called "Bottled Ship", so that line alone says nothing. MixinGuiHotbarShipName lifts it one line and
 * draws [lineFor] in its place -- the tooltip's own blue line, from the same builder (ShipBottle.nameLine) -- fading
 * with it. It also restarts vanilla's display when the slot moves from one bottle straight to another: vanilla only
 * restarts it when the item or its name changes, and two bottles are the same item under the same name.
 *
 * ## The band
 * PathHud's gunner line and helm-lost countdown sit just above the bars, which is where the blue line now goes. The
 * mixin hands over the rows the two lines took this frame ([markPair]); PathHud takes them ([takePair]) at the top of
 * its own render -- on 1.21.11 PathHud is a HudElementRegistry.addLast element, drawn after vanilla's item name in the
 * same frame -- and steps those lines up out of the way. Both ends run on the render thread, so plain fields do.
 */
@Environment(EnvType.CLIENT)
object HotbarShipName {

    /** How far apart the two lines are: the tooltip's own line pitch, so they read as one label. */
    const val PITCH = 10

    private var pairTop = 0
    private var pairBottom = 0
    private var pairLive = false

    /**
     * The ship's name on a FILLED bottle -- any item built on BottledShipItem, so a filled splash bottle made from that
     * class comes along -- or null. A marked Ship Bottle carries the same name, but it is a bottle waiting for a ship,
     * and keeps vanilla's single line.
     */
    fun nameOf(stack: ItemStack): String? =
        if (stack.item is BottledShipItem) ShipBottle.shipNameOf(stack) else null

    /** The blue line to draw under the item name, or null to leave vanilla's line alone (an empty bottle names no ship). */
    fun lineFor(stack: ItemStack): Component? = nameOf(stack)?.let(ShipBottle::nameLine)

    /** The rows, [top] to just short of [bottom], the two lines took this frame. */
    fun markPair(top: Int, bottom: Int) {
        pairTop = top
        pairBottom = bottom
        pairLive = true
    }

    /** The rows the two lines took this frame, or null if they did not show; either way the band is spent. */
    fun takePair(): IntRange? {
        if (!pairLive) return null
        pairLive = false
        return pairTop until pairBottom
    }
}
