package org.valkyrienskies.eureka.item

import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.util.RandomSource
import net.minecraft.util.random.WeightedRandom
import net.minecraft.world.Container
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.EnchantmentInstance
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.EnchantingTableBlock
import java.util.stream.Stream
import kotlin.math.max

/**
 * (0.1.5) How an enchanting table treats emerald cannonballs. The menu itself is patched on the Fabric side
 * (MixinEnchantmentMenu); the rules are here.
 *
 *  - The whole stack goes in, and every ball in it takes the same enchantment: a gamble with sixteen balls on it.
 *  - One enchantment a visit, up to emeraldCannonballMaxEnchantments on a ball, never one it already has nor one that does
 *    not go with what it has ([RoundEnchant.clash]). So a stack that has some goes back in for more, which vanilla allows
 *    nothing else to do.
 *  - It costs one level, whichever row is pressed, though the row still asks for the level it shows. Lapis as usual.
 *  - No hint of what it will be: with one enchantment to a visit, the usual hint would be the answer.
 *
 * The enchantments are in no vanilla tag, so nothing else rolls them; [notOnBooks] covers the two places that roll from
 * every enchantment there is. The table is the only way to them in survival.
 */
object RoundEnchanting {

    @JvmStatic
    fun handles(stack: ItemStack): Boolean = (stack.item as? CannonballItem)?.charge == CannonCharge.EMERALD

    /** Whether [stack] has room for another. */
    @JvmStatic
    fun canTake(stack: ItemStack): Boolean = handles(stack) && stack.enchantments.size() < maxRoundEnchants

    /** Fill in the level each of the three rows asks for; 0 for a row with nothing to offer. */
    @JvmStatic
    fun offer(level: Level, table: BlockPos, stack: ItemStack, random: RandomSource, seed: Int, costs: IntArray) {
        val shelves = EnchantingTableBlock.BOOKSHELF_OFFSETS.count { EnchantingTableBlock.isValidBookShelf(level, table, it) }
        random.setSeed(seed.toLong())
        for (row in costs.indices) {
            val cost = EnchantmentHelper.getEnchantmentCost(random, row, shelves, stack)
            costs[row] = if (cost < row + 1) 0 else cost
        }
        for (row in costs.indices) {
            if (costs[row] > 0 && pick(level.registryAccess(), stack, random, seed, row, costs[row]) == null) costs[row] = 0
        }
    }

    /**
     * What pressing [row] puts on [stack]; the same answer each time for the same table seed.
     *
     * An enchantment is in the draw if the row's own level reaches its first level, so the ones that ask for 30 are only
     * ever drawn on a level 30 row. How high a level it comes at goes by the row's level with vanilla's spread on it, never
     * less than the row itself.
     */
    @JvmStatic
    fun pick(
        registries: RegistryAccess,
        stack: ItemStack,
        random: RandomSource,
        seed: Int,
        row: Int,
        cost: Int
    ): EnchantmentInstance? {
        random.setSeed((seed + row).toLong())
        val rounds = registries.registryOrThrow(Registries.ENCHANTMENT).getTag(RoundEnchant.TAG).orElse(null) ?: return null
        val spread = stack.item.enchantmentValue / 4 + 1
        val base = cost + 1 + random.nextInt(spread) + random.nextInt(spread)
        val power = max(cost, Math.round(base * (1.0f + (random.nextFloat() + random.nextFloat() - 1.0f) * 0.15f)))
        val held = stack.enchantments
        val on = RoundEnchants.of(stack)
        val has = RoundEnchant.entries.filter { on.has(it) }
        val draw = ArrayList<EnchantmentInstance>()
        for (holder in rounds) {
            val enchantment = holder.value()
            if (held.getLevel(holder) > 0 || cost < enchantment.getMinCost(enchantment.minLevel)) continue
            val ours = holder.unwrapKey().orElse(null)?.let { RoundEnchant.byId(it.location().toString()) }
            if (ours != null && has.any { RoundEnchant.clash(ours, it) }) continue
            val level = (enchantment.maxLevel downTo enchantment.minLevel).firstOrNull { power >= enchantment.getMinCost(it) }
            draw.add(EnchantmentInstance(holder, level ?: continue))
        }
        return WeightedRandom.getRandomItem(random, draw).orElse(null)
    }

    /** [from] without the cannonball enchantments, unless it is a cannonball being enchanted. */
    @JvmStatic
    fun notOnBooks(stack: ItemStack, from: Stream<Holder<Enchantment>>): Stream<Holder<Enchantment>> =
        if (handles(stack)) from else from.filter { !it.`is`(RoundEnchant.TAG) }

    @JvmStatic
    fun notOnBooks(stack: ItemStack, from: List<Holder<Enchantment>>): List<Holder<Enchantment>> =
        if (handles(stack) || from.none { it.`is`(RoundEnchant.TAG) }) from else from.filter { !it.`is`(RoundEnchant.TAG) }

    /** Whether [stack] is an enchanted book of a cannonball enchantment. */
    @JvmStatic
    fun isBookOfOurs(stack: ItemStack): Boolean =
        stack.get(DataComponents.STORED_ENCHANTMENTS)?.keySet()?.any { it.`is`(RoundEnchant.TAG) } == true

    /** The table's item slot: one of anything, as ever, and a whole stack of emerald rounds. */
    class TableSlot(container: Container, slot: Int, x: Int, y: Int) : Slot(container, slot, x, y) {
        override fun getMaxStackSize(): Int = 1

        override fun getMaxStackSize(stack: ItemStack): Int = if (handles(stack)) stack.maxStackSize else super.getMaxStackSize(stack)
    }
}
