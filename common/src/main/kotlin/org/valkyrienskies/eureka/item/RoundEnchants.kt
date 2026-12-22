package org.valkyrienskies.eureka.item

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentCategory
import net.minecraft.world.item.enchantment.EnchantmentHelper
import org.valkyrienskies.eureka.EurekaItems
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.EurekaConfig

/**
 * (0.1.5) The nine enchantments an emerald cannonball can hold: how high each goes, how often the enchanting table draws
 * it ([weight]), and the level it asks for ([minCost]: the first level's, and so much more for each one above it). What
 * each one does reads its numbers off the config's "Emerald cannonballs" region.
 *
 * 1.20.1: these are data on 1.21.x (data/vs_eureka/enchantment). Here an enchantment is code, registered in
 * EurekaEnchantments, and the numbers are the same.
 */
enum class RoundEnchant(val path: String, val maxLevel: Int, val weight: Int, private val firstCost: Int, private val costStep: Int) {
    HOMING("homing", 1, 2, 30, 0),
    VELOCITY("velocity", 5, 10, 1, 8),
    INCENDIARY("incendiary", 3, 6, 6, 11),
    STORM_CALLER("storm_caller", 3, 5, 8, 10),
    FREEZE("freeze", 1, 3, 30, 0),
    BREACH("breach", 3, 6, 5, 13),
    BOMB("bomb", 3, 2, 30, 4),
    BOARDING("boarding", 1, 3, 30, 0),
    WINDBURST("windburst", 5, 6, 1, 8);

    val id: String = "${EurekaMod.MOD_ID}:$path"

    /** The power the enchanting table has to reach before this comes at [level]. */
    fun minCost(level: Int): Int = firstCost + (level - 1) * costStep

    companion object {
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
 * (0.1.5) [kind] as the game knows it. Not discoverable and not for trade, which is what keeps it off books, out of loot
 * and away from librarians: the enchanting table rolls emerald rounds by its own rules ([RoundEnchanting]) and is the
 * only way to one in survival.
 *
 * The category is only what vanilla insists on having. Nothing is looked up by it, since [canEnchant] answers for itself.
 */
class RoundEnchantment(val kind: RoundEnchant) :
    Enchantment(Rarity.RARE, EnchantmentCategory.VANISHABLE, arrayOf(EquipmentSlot.MAINHAND)) {

    override fun getMaxLevel(): Int = kind.maxLevel

    override fun getMinCost(level: Int): Int = kind.minCost(level)

    override fun getMaxCost(level: Int): Int = kind.minCost(level) + 50

    override fun canEnchant(stack: ItemStack): Boolean = RoundEnchanting.handles(stack)

    override fun isTradeable(): Boolean = false

    override fun isDiscoverable(): Boolean = false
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
            val held = if (!stack.isEnchanted) "" else EnchantmentHelper.getEnchantments(stack)
                .mapNotNull { (enchantment, level) -> BuiltInRegistries.ENCHANTMENT.getKey(enchantment)?.let { "$it=$level" } }
                .sorted()
                .joinToString(";")
            if (!stack.hasCustomHoverName()) return held
            val name = stack.hoverName.string.replace(NAMED, ' ').trim().take(MAX_NAME)
            return if (name.isEmpty()) held else held + NAMED + name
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

        /** Make [signature] what [stack] is enchanted with and named. An enchantment this game does not have is left off. */
        fun apply(stack: ItemStack, signature: String) {
            givenName(signature)?.let { stack.setHoverName(Component.literal(it)) }
            if (signature.substringBefore(NAMED).isEmpty()) return
            val held = LinkedHashMap<Enchantment, Int>()
            for ((id, level) in pairs(signature)) {
                val key = ResourceLocation.tryParse(id) ?: continue
                BuiltInRegistries.ENCHANTMENT.getOptional(key).ifPresent { held[it] = level }
            }
            EnchantmentHelper.setEnchantments(held, stack)
        }

        /**
         * 1.20.1: enchantments are a list here, and two stacks holding the same ones in a different order are two kinds
         * of thing to everything that compares them. Kept in the signature's order, the order they were won in does not
         * matter, as it does not on 1.21.x.
         */
        @JvmStatic
        fun tidy(stack: ItemStack) {
            val ids = stack.enchantmentTags.map { (it as CompoundTag).getString("id") + "=" }
            if (ids.size > 1 && ids != ids.sorted()) apply(stack, signatureOf(stack))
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
    fun stack(count: Int = 1): ItemStack {
        val stack = ItemStack(item, count)
        RoundEnchants.apply(stack, enchants)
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
