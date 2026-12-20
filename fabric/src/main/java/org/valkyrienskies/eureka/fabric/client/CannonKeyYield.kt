package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import org.valkyrienskies.eureka.fabric.mixin.client.KeyMappingMapsAccessor

/**
 * (0.1.4) The cannon controls give their keys back to vanilla.
 *
 * On 1.21.1 and 1.20.1 a key presses exactly one binding -- whichever the game last filed under it. The cannon controls
 * default to F, Q, E, A and 1-3, which are vanilla's swap-hands, drop, inventory, strafe-left and hotbar keys; left in
 * that map they could quietly take those keys over everywhere, walking included. So wherever a cannon binding holds a
 * key, the key goes back to the other binding on it (or to none). The cannon controls never need it: they read their
 * keys from the window, and only while the player mans a gun (CannonClient), where the vanilla ones are silenced instead.
 */
@Environment(EnvType.CLIENT)
object CannonKeyYield {

    fun yieldNow() {
        val all = KeyMappingMapsAccessor.vsEurekaAll()
        val map = KeyMappingMapsAccessor.vsEurekaMap()
        for (mapping in all.values) {
            if (!mapping.name.startsWith(CannonClient.ID_PREFIX)) continue
            val key = KeyBindingHelper.getBoundKeyOf(mapping)
            if (map[key] !== mapping) continue
            // The LAST other binding on the key, in ALL's order: the one resetMapping would have left on it.
            val other = all.values.lastOrNull {
                it !== mapping && !it.name.startsWith(CannonClient.ID_PREFIX) && KeyBindingHelper.getBoundKeyOf(it) == key
            }
            if (other != null) map[key] = other else map.remove(key)
        }
    }
}
