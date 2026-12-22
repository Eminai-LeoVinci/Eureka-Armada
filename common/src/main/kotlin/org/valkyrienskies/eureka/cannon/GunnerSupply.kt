package org.valkyrienskies.eureka.cannon

import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.crew.HoldTag
import org.valkyrienskies.eureka.crew.ShipStores
import org.valkyrienskies.eureka.item.RoundKind

/**
 * (0.1.4) Where a player manning a gun draws powder and shot from, and how much there is: one snapshot per action
 * ([of]), so a key press walks the ship's holds once however many questions it asks.
 *
 * Two places, both looked into shulker boxes and all:
 *  - the gunner's own inventory, hotbar included, first;
 *  - then the ship's holds TAGGED for the job -- Shot for rounds, Powder for powder. Only tagged ones: a gunner reaching
 *    into the cargo hold for the captain's private stock is not what the tag means, which is why this does not use
 *    ShipStores' crew order (tagged first, then everything else).
 */
class GunnerSupply private constructor(
    private val level: ServerLevel,
    private val player: ServerPlayer,
    private val ship: LoadedServerShip?
) {
    private var manifest: ShipStores.Manifest? = null
    private var manifestRead = false
    private val tagged = HashMap<HoldTag, ShipStores.Manifest?>()

    /** How many items matching [predicate] there are to draw on. */
    fun count(tag: HoldTag, predicate: (ItemStack) -> Boolean): Int =
        pocketCount(player, predicate) + (holds(tag)?.count(predicate) ?: 0)

    /** Take up to [amount] items matching [predicate]: the player's own first, then the tagged holds. How many came. */
    fun take(tag: HoldTag, predicate: (ItemStack) -> Boolean, amount: Int): Int {
        if (amount <= 0) return 0
        // A creative player's own pockets are bottomless, as loading by hand is: counted, not spent. A hold is the ship's
        // stock, not their hand, and is spent either way.
        var taken = if (player.hasInfiniteMaterials()) minOf(amount, pocketCount(player, predicate))
        else pocketTake(player, predicate, amount)
        if (taken < amount) taken += holds(tag)?.withdraw(tag, predicate, amount - taken)?.taken ?: 0
        return taken
    }

    /**
     * Every kind of round on hand, with how many: the player's inventory and the holds tagged for Shot, shulker boxes
     * included, in one walk. (0.1.5) By [RoundKind], so rounds with different enchantments are counted apart.
     */
    fun rounds(): Map<RoundKind, Int> {
        val tag = HoldTag.CANNONBALLS
        val out = HashMap<RoundKind, Int>()
        fun add(stack: ItemStack): Boolean {
            val kind = RoundKind.of(stack) ?: return false
            out.merge(kind, stack.count, Int::plus)
            return true
        }
        fun walk(stack: ItemStack) {
            if (stack.isEmpty || add(stack)) return
            stack.get(DataComponents.CONTAINER)?.nonEmptyItems()?.forEach { add(it) }
        }
        val inventory = player.inventory
        for (slot in 0 until inventory.containerSize) walk(inventory.getItem(slot))
        holds(tag)?.holds?.forEach { hold ->
            val box = hold.box
            for (slot in 0 until box.containerSize) walk(box.getItem(slot))
        }
        return out
    }

    /** The ship's holds tagged for [tag], as a manifest of their own; null off a ship or with none tagged. */
    private fun holds(tag: HoldTag): ShipStores.Manifest? = tagged.getOrPut(tag) {
        if (!manifestRead) {
            manifestRead = true
            manifest = ship?.let { ShipStores.manifest(level, it) }
        }
        val all = manifest ?: return@getOrPut null
        val mine = all.holds.filter { it.isFor(tag) }
        if (mine.isEmpty()) null else ShipStores.Manifest(level, mine)
    }

    companion object {
        /** A fresh look at [player]'s and [ship]'s stores, for one action. */
        fun of(level: ServerLevel, player: ServerPlayer, ship: LoadedServerShip?) = GunnerSupply(level, player, ship)

        /** Matching items in the player's inventory, loose and inside shulker boxes. */
        private fun pocketCount(player: ServerPlayer, predicate: (ItemStack) -> Boolean): Int {
            val inventory = player.inventory
            var total = 0
            for (slot in 0 until inventory.containerSize) {
                val stack = inventory.getItem(slot)
                if (stack.isEmpty) continue
                if (predicate(stack)) {
                    total += stack.count
                    continue
                }
                val packed = stack.get(DataComponents.CONTAINER) ?: continue
                for (inner in packed.nonEmptyItems()) if (predicate(inner)) total += inner.count
            }
            return total
        }

        /**
         * Take from the player's inventory: loose stacks first, then into shulker boxes, emptiest first. A shulker's
         * contents are rewritten in place, on the same stack in the same slot, as ShipStores does for the holds -- the box
         * never leaves the player's hands. The inventory syncs itself (no other menu is open while manning a gun).
         */
        private fun pocketTake(player: ServerPlayer, predicate: (ItemStack) -> Boolean, amount: Int): Int {
            val inventory = player.inventory
            var taken = 0
            for (slot in 0 until inventory.containerSize) {
                if (taken >= amount) break
                val stack = inventory.getItem(slot)
                if (stack.isEmpty || !predicate(stack)) continue
                val take = minOf(amount - taken, stack.count)
                stack.shrink(take)
                if (stack.isEmpty) inventory.setItem(slot, ItemStack.EMPTY)
                taken += take
            }
            if (taken < amount) {
                val boxes = (0 until inventory.containerSize)
                    .filter { slot ->
                        val stack = inventory.getItem(slot)
                        !stack.isEmpty && !predicate(stack) && stack.get(DataComponents.CONTAINER) != null
                    }
                    .sortedBy { slot ->
                        inventory.getItem(slot).get(DataComponents.CONTAINER)?.nonEmptyItems()
                            ?.filter(predicate)?.sumOf { it.count } ?: 0
                    }
                for (slot in boxes) {
                    if (taken >= amount) break
                    val box = inventory.getItem(slot)
                    val packed = box.get(DataComponents.CONTAINER) ?: continue
                    val items = packed.stream().map { it.copy() }.toList()
                    var drawn = 0
                    for (inner in items) {
                        if (taken + drawn >= amount) break
                        if (inner.isEmpty || !predicate(inner)) continue
                        val take = minOf(amount - taken - drawn, inner.count)
                        inner.shrink(take)
                        drawn += take
                    }
                    if (drawn == 0) continue
                    box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
                    taken += drawn
                }
            }
            if (taken > 0) inventory.setChanged()
            return taken
        }
    }
}
