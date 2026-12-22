package org.valkyrienskies.eureka

import net.minecraft.core.registries.Registries
import net.minecraft.world.item.enchantment.Enchantment
import org.valkyrienskies.eureka.item.RoundEnchant
import org.valkyrienskies.eureka.item.RoundEnchantment
import org.valkyrienskies.eureka.registry.DeferredRegister
import org.valkyrienskies.eureka.registry.RegistrySupplier

/** (0.1.5) The emerald cannonball's enchantments. 1.20.1 only: on 1.21.x they are data, and nothing registers them. */
object EurekaEnchantments {
    private val ENCHANTMENTS = DeferredRegister.create(EurekaMod.MOD_ID, Registries.ENCHANTMENT)

    private val ROUNDS: Map<RoundEnchant, RegistrySupplier<Enchantment>> =
        RoundEnchant.entries.associateWith { kind -> ENCHANTMENTS.register(kind.path) { RoundEnchantment(kind) } }

    fun of(kind: RoundEnchant): Enchantment = ROUNDS.getValue(kind).get()

    fun register() {
        ENCHANTMENTS.applyAll()
    }
}
