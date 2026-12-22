package org.valkyrienskies.eureka.item

import net.minecraft.core.HolderLookup
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.TagKey
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import org.valkyrienskies.eureka.EurekaItems
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.EurekaConfig

/**
 * (0.1.5) The nine enchantments an emerald cannonball can hold. The enchantments themselves are data
 * (data/vs_eureka/enchantment): their weights, costs and levels live there. What each one does is code, and reads its
 * numbers off the config's "Emerald cannonballs" region.
 */
enum class RoundEnchant(val path: String, val maxLevel: Int) {
    HOMING("homing", 1),
    VELOCITY("velocity", 5),
    INCENDIARY("incendiary", 3),
    STORM_CALLER("storm_caller", 3),
    FREEZE("freeze", 1),
    BREACH("breach", 3),
    BOMB("bomb", 3),
    BOARDING("boarding", 1),
    WINDBURST("windburst", 5);

    val id: String = "${EurekaMod.MOD_ID}:$path"

    companion object {
        /** Every enchantment above, as the tag the enchanting table rolls emerald rounds from. In no vanilla tag. */
        @JvmField
        val TAG: TagKey<Enchantment> =
            TagKey.create(Registries.ENCHANTMENT, ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "cannonball"))

        fun byId(id: String): RoundEnchant? = entries.firstOrNull { it.id == id }

        /**
         * Pairs the enchanting table never puts on one ball (owner, 12-22): Homing on a Velocity round is every shot a hit
         * at any range. Kept here and not in the enchantments' own data, because vanilla's /enchant goes by that, and a
         * command may put anything on anything.
         */
        private val NEVER_TOGETHER = listOf(setOf(HOMING, VELOCITY))

        fun clash(a: RoundEnchant, b: RoundEnchant): Boolean = NEVER_TOGETHER.any { a != b && a in it && b in it }
    }
}

/**
 * (0.1.5) What a round is enchanted with: read off the stack as she is fired, and carried by the shot from there.
 *
 * [signature] is every enchantment on the stack, sorted ("vs_eureka:bomb=2;vs_eureka:velocity=5"), "" for none. It is
 * what crosses the wire and the save, and what tells one stack of enchanted rounds from another ([RoundKind]). For a stack
 * named at an anvil, [signatureOf] adds the name after a line break, so a named round is a kind of its own everywhere and
 * comes back out of a gun or a hold with its name on. A round in flight has no use for it: [parse] leaves it off.
 */
class RoundEnchants private constructor(val signature: String, private val levels: IntArray) {

    /** The level of [enchant] on this round, 0 without it. */
    operator fun get(enchant: RoundEnchant): Int = levels[enchant.ordinal]

    fun has(enchant: RoundEnchant): Boolean = levels[enchant.ordinal] > 0

    /** No cannonball enchantment at all: the round flies and lands exactly as an unenchanted one. */
    val isEmpty: Boolean = levels.all { it <= 0 }

    companion object {
        @JvmField
        val NONE = RoundEnchants("", IntArray(RoundEnchant.entries.size))

        /** Longest signature taken off the wire. Nine of ours come to under 250, and an anvil's name to 50. */
        const val MAX_SIGNATURE = 512

        fun parse(signature: String): RoundEnchants {
            val held = signature.substringBefore(NAMED)
            if (held.isEmpty()) return NONE
            val levels = IntArray(RoundEnchant.entries.size)
            for ((id, level) in pairs(held)) RoundEnchant.byId(id)?.let { levels[it.ordinal] = level }
            return RoundEnchants(held, levels)
        }

        fun of(stack: ItemStack): RoundEnchants = parse(signatureOf(stack))

        fun signatureOf(stack: ItemStack): String {
            val held = stack.get(DataComponents.ENCHANTMENTS)?.takeUnless { it.isEmpty }?.entrySet()
                ?.mapNotNull { entry -> entry.key.unwrapKey().orElse(null)?.let { "${it.location()}=${entry.intValue}" } }
                ?.sorted()
                ?.joinToString(";") ?: ""
            val name = stack.get(DataComponents.CUSTOM_NAME)?.string?.replace(NAMED, ' ')?.trim()?.take(MAX_NAME)
            return if (name.isNullOrEmpty()) held else held + NAMED + name
        }

        /** What a round with [signature] was named at an anvil, or null. */
        fun givenName(signature: String): String? = signature.substringAfter(NAMED, "").takeIf { it.isNotEmpty() }

        /** Between the enchantments and the name. An anvil lets no line break into one. */
        private const val NAMED = '\n'
        private const val MAX_NAME = 64

        private fun pairs(signature: String): List<Pair<String, Int>> = signature.substringBefore(NAMED).split(';').mapNotNull { part ->
            val at = part.lastIndexOf('=')
            val level = if (at > 0) part.substring(at + 1).toIntOrNull() else null
            if (level == null || level <= 0) null else part.substring(0, at) to level.coerceAtMost(MAX_LEVEL)
        }

        /** Vanilla's own ceiling on an enchantment's level. */
        private const val MAX_LEVEL = 255

        /** Put everything in [signature] on [stack], its name too. An enchantment this world does not have is left off. */
        fun apply(stack: ItemStack, signature: String, registries: HolderLookup.Provider) {
            givenName(signature)?.let { stack.set(DataComponents.CUSTOM_NAME, Component.literal(it)) }
            if (signature.substringBefore(NAMED).isEmpty()) return
            val lookup = registries.lookupOrThrow(Registries.ENCHANTMENT)
            EnchantmentHelper.updateEnchantments(stack) { held ->
                for ((id, level) in pairs(signature)) {
                    val key = ResourceLocation.tryParse(id) ?: continue
                    lookup.get(ResourceKey.create(Registries.ENCHANTMENT, key)).ifPresent { held.set(it, level) }
                }
            }
        }

        /** "Velocity V, Bomb II", for a list or a HUD; null for none. */
        fun names(signature: String): MutableComponent? {
            var out: MutableComponent? = null
            for ((id, level) in pairs(signature)) {
                val key = ResourceLocation.tryParse(id) ?: continue
                val name = Component.translatable(key.toLanguageKey("enchantment"))
                if (level != 1 || RoundEnchant.byId(id)?.maxLevel != 1) {
                    name.append(" ").append(Component.translatable("enchantment.level.$level"))
                }
                out = out?.append(", ")?.append(name) ?: name
            }
            return out
        }
    }
}

/**
 * (0.1.5) One kind of round: the metal, the charge, and whatever it is enchanted with and named.
 *
 * Everything that picks, counts, restocks or remembers rounds goes by this rather than by the item alone: two emerald
 * iron rounds with different enchantments are the same item and nothing like the same shot, and a stack rebuilt from
 * its item would lose what the player paid for.
 */
data class RoundKind(val ball: Cannonball, val charge: CannonCharge, val enchants: String = "") {

    val item: Item get() = EurekaItems.cannonball(ball, charge)

    /** Whether [stack] is this kind of round. */
    fun matches(stack: ItemStack): Boolean {
        val round = stack.item as? CannonballItem ?: return false
        return round.ball == ball && round.charge == charge && RoundEnchants.signatureOf(stack) == enchants
    }

    /** [count] of them, enchantments and all. */
    fun stack(registries: HolderLookup.Provider, count: Int = 1): ItemStack {
        val stack = ItemStack(item, count)
        RoundEnchants.apply(stack, enchants, registries)
        return stack
    }

    companion object {
        fun of(stack: ItemStack): RoundKind? {
            val round = stack.item as? CannonballItem ?: return null
            return RoundKind(round.ball, round.charge, RoundEnchants.signatureOf(stack))
        }

        /** From the ordinals and signature a packet carries; null for a round this build does not have. */
        fun read(ball: Int, charge: Int, enchants: String): RoundKind? {
            return RoundKind(
                Cannonball.entries.getOrNull(ball) ?: return null,
                CannonCharge.entries.getOrNull(charge) ?: return null,
                enchants
            )
        }

        /** The order every list of rounds runs in: by charge, then metal, then plain before enchanted. */
        @JvmField
        val ORDER: Comparator<RoundKind> = compareBy({ it.charge.ordinal }, { it.ball.ordinal }, { it.enchants })
    }
}

/** (0.1.5) The config's per-level lists ("6,11,16"): the number for a level, the last one for any level past the end. */
internal object LevelSpec {
    private val cache = HashMap<String, DoubleArray>()

    fun at(spec: String, level: Int, fallback: Double = 0.0): Double {
        if (level <= 0) return fallback
        val numbers = synchronized(cache) {
            if (cache.size > 64) cache.clear()
            cache.getOrPut(spec) { spec.split(',', ';').mapNotNull { it.trim().toDoubleOrNull() }.toDoubleArray() }
        }
        if (numbers.isEmpty()) return fallback
        return numbers[(level - 1).coerceAtMost(numbers.size - 1)].coerceAtLeast(0.0)
    }
}

/** (0.1.5) The most enchantments the table will put on one round. */
internal val maxRoundEnchants: Int get() = EurekaConfig.SERVER.emeraldCannonballMaxEnchantments.coerceAtLeast(0)
