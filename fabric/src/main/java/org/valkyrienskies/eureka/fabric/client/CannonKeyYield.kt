package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import org.valkyrienskies.eureka.fabric.mixin.client.KeyMappingMapsAccessor

/**
 * (0.1.4) The cannon controls give their keys back to vanilla.
 *
 * On 1.21.11 a key presses every binding filed under it. The cannon controls default to F, Q, E, A and 1-3, which are
 * vanilla's swap-hands, drop, inventory, strafe-left and hotbar keys; left in that map they would be pressed along with
 * those everywhere, walking included, and pile up clicks nobody reads. So the cannon bindings are taken off every key's
 * list (and a key left with none is dropped). The cannon controls never need it: they read their keys from the window,
 * and only while the player mans a gun (CannonClient), where the vanilla ones are silenced instead.
 */
@Environment(EnvType.CLIENT)
object CannonKeyYield {

    fun yieldNow() {
        val map = KeyMappingMapsAccessor.vsEurekaMap()
        val keys = map.entries.iterator()
        while (keys.hasNext()) {
            val bindings = keys.next().value
            bindings.removeIf { it.name.startsWith(CannonClient.ID_PREFIX) }
            if (bindings.isEmpty()) keys.remove()
        }
    }
}
