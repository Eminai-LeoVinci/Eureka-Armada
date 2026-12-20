package org.valkyrienskies.eureka.util

import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
// 1.20.1: a shulker's contents are its BlockEntityTag's Items, read and written through ShipStores' shared pair.
import org.valkyrienskies.eureka.crew.packedItems
import org.valkyrienskies.eureka.crew.writePacked

/**
 * (0.1.4) The Auto-Shipwright's stores for one assembly: the assembling player's inventory and every chest and barrel
 * in the hull, tagged or not -- worked entirely on COPIES. Taking the floaters, balloons or sails it fits and putting
 * away the blocks it swaps out are both run here first, so a shortfall or a lack of room cancels the assembly with
 * nothing changed; only once the whole job fits is the copy written back ([writeInventory], [changedBoxes]).
 *
 * Where things go, in order (the owner's): the main inventory, then the hotbar, then the shulker boxes in the
 * inventory, then the chests and barrels aboard, nearest the helm first. Where sails come from for Fit Sails: the
 * inventory and offhand, its shulker boxes, then those chests and barrels. Floaters and balloons still come from the
 * inventory alone, as they always have.
 */
internal class ShipwrightStock private constructor(
    private val inventory: MutableList<ItemStack>,
    private val boxes: List<Box>
) {
    /** One chest or barrel aboard: where it stands, how a message names it, and a copy of what it holds. */
    class Box(val pos: BlockPos, val name: String, val items: MutableList<ItemStack>, val limit: Int) {
        var changed = false
    }

    /** How many items went into each chest or barrel, by name, in the order they were first used. */
    val boxUse = LinkedHashMap<String, Int>()

    fun countInventory(matches: (ItemStack) -> Boolean): Int =
        inventory.sumOf { if (!it.isEmpty && matches(it)) it.count else 0 }

    /** Take up to [amount] matching from the inventory's own slots, as floaters and balloons always were. */
    fun takeFromInventory(amount: Int, matches: (ItemStack) -> Boolean): Int = takeFrom(inventory, inventory.indices, amount, matches)

    /** How many matching are anywhere sails may come from: the inventory and offhand, its shulkers, the holds aboard. */
    fun countAnywhere(matches: (ItemStack) -> Boolean): Int {
        var n = 0
        for (i in POCKETS) {
            val stack = inventory[i]
            if (!stack.isEmpty && matches(stack)) n += stack.count
        }
        // The same shulker boxes [takeAnywhere] opens: single ones in the inventory and hotbar.
        for (i in SHULKER_SLOTS) {
            val box = inventory[i]
            if (!usableShulker(box)) continue
            packedItems(box)?.forEach { if (!it.isEmpty && matches(it)) n += it.count }
        }
        for (box in boxes) n += box.items.sumOf { if (!it.isEmpty && matches(it)) it.count else 0 }
        return n
    }

    /** Take up to [amount] matching from the inventory and offhand, then its shulker boxes, then the holds aboard. */
    fun takeAnywhere(amount: Int, matches: (ItemStack) -> Boolean): Int {
        var taken = takeFrom(inventory, POCKETS, amount, matches)
        if (taken >= amount) return taken
        for (i in SHULKER_SLOTS) {
            if (taken >= amount) break
            val box = inventory[i]
            if (!usableShulker(box)) continue
            if (packedItems(box) == null) continue
            val items = contentsOf(box)
            val got = takeFrom(items, items.indices, amount - taken, matches)
            if (got > 0) {
                writePacked(box, items)
                taken += got
            }
        }
        for (box in boxes) {
            if (taken >= amount) break
            val got = takeFrom(box.items, box.items.indices, amount - taken, matches)
            if (got > 0) {
                box.changed = true
                taken += got
            }
        }
        return taken
    }

    /**
     * Put [stack] away: the main inventory, then the hotbar, then the inventory's shulker boxes, then the chests and
     * barrels aboard. [stack] is used up by what fits; the count left over is returned (0 when all of it fitted).
     */
    fun put(stack: ItemStack): Int {
        if (stack.isEmpty) return 0
        val work = stack.copy()
        putInto(inventory, MAIN, work, work.maxStackSize)
        if (!work.isEmpty) putInto(inventory, HOTBAR, work, work.maxStackSize)
        if (!work.isEmpty && !isShulker(work)) {
            for (i in SHULKER_SLOTS) {
                if (work.isEmpty) break
                val box = inventory[i]
                if (!usableShulker(box)) continue
                val items = contentsOf(box)
                val before = work.count
                putInto(items, items.indices, work, work.maxStackSize)
                if (work.count != before) writePacked(box, items)
            }
        }
        for (box in boxes) {
            if (work.isEmpty) break
            val before = work.count
            putInto(box.items, box.items.indices, work, minOf(work.maxStackSize, box.limit))
            val moved = before - work.count
            if (moved > 0) {
                box.changed = true
                boxUse.merge(box.name, moved, Int::plus)
            }
        }
        return work.count
    }

    /** Write the copy of the inventory back to [player]'s, and answer the slots that changed (to sync to the client). */
    fun writeInventory(player: Player): List<Int> {
        val real = player.inventory
        val changed = ArrayList<Int>()
        for (i in inventory.indices) {
            if (!ItemStack.matches(real.getItem(i), inventory[i])) {
                real.setItem(i, inventory[i])
                changed.add(i)
            }
        }
        return changed
    }

    /**
     * The holds aboard that changed, with what each now holds, keyed by where it stands in the WORLD. Written after the
     * ship is built (ShipHelmBlockEntity), at the same spot in the shipyard: assembly marks each hold by what is in it,
     * and a chest that was handed back planks or wool must not come out of it marked as the ship's fuel.
     */
    fun changedBoxes(): Map<BlockPos, List<ItemStack>> =
        boxes.filter { it.changed }.associate { it.pos to it.items.toList() }

    companion object {
        private val HOTBAR = 0..8
        private val MAIN = 9..35
        private const val OFFHAND = 40

        // Where items are taken from: the hotbar and main inventory, and the offhand -- never the armour slots.
        private val POCKETS: List<Int> = (0..35).toList() + OFFHAND
        private val SHULKER_SLOTS: List<Int> = (9..35).toList() + (0..8).toList()

        /** The stores for one assembly: [player]'s inventory and the chests and barrels among [positions]. */
        fun of(level: ServerLevel, player: Player, positions: Set<BlockPos>, helm: BlockPos): ShipwrightStock {
            val inv = player.inventory
            val copies = MutableList(inv.containerSize) { inv.getItem(it).copy() }
            val boxes = ArrayList<Box>()
            for (pos in positions) {
                val be = level.getBlockEntity(pos)
                val kind = when (be) {
                    is ChestBlockEntity -> "chest"
                    is BarrelBlockEntity -> "barrel"
                    else -> continue
                }
                val container = be as Container
                boxes.add(
                    Box(
                        pos.immutable(), "the $kind at ${pos.x}, ${pos.y}, ${pos.z}",
                        MutableList(container.containerSize) { container.getItem(it).copy() }, container.maxStackSize
                    )
                )
            }
            boxes.sortBy { it.pos.distSqr(helm) }
            return ShipwrightStock(copies, boxes)
        }

        fun isShulker(stack: ItemStack): Boolean = !stack.isEmpty && Block.byItem(stack.item) is ShulkerBoxBlock

        // A single shulker box holding no more than a vanilla one can: one packed past 27 slots (a modded or hand-made
        // box) is left alone rather than rewritten into 27 and losing the rest.
        private fun usableShulker(stack: ItemStack): Boolean {
            if (!isShulker(stack) || stack.count != 1) return false
            // 1.20.1: every packed stack carries its Slot byte; one at slot 27 or past it is a box this would cut short.
            val packed = BlockItem.getBlockEntityData(stack)?.getList("Items", 10) ?: return true
            return (0 until packed.size).all { (packed.getCompound(it).getByte("Slot").toInt() and 255) < SHULKER_SIZE }
        }

        // A box's 27 slots, copied (empty ones included, so a write keeps the layout); all empty for a box never filled.
        private fun contentsOf(box: ItemStack): MutableList<ItemStack> {
            val list = NonNullList.withSize(SHULKER_SIZE, ItemStack.EMPTY)
            packedItems(box)?.forEachIndexed { i, it -> if (i < SHULKER_SIZE) list[i] = it.copy() }
            return list
        }

        private const val SHULKER_SIZE = 27

        private fun takeFrom(slots: MutableList<ItemStack>, indices: Iterable<Int>, amount: Int, matches: (ItemStack) -> Boolean): Int {
            var taken = 0
            for (i in indices) {
                if (taken >= amount) break
                val stack = slots[i]
                if (stack.isEmpty || !matches(stack)) continue
                val take = minOf(amount - taken, stack.count)
                stack.shrink(take)
                if (stack.isEmpty) slots[i] = ItemStack.EMPTY
                taken += take
            }
            return taken
        }

        // Onto matching stacks first, then into empty slots, each no fuller than [limit].
        private fun putInto(slots: MutableList<ItemStack>, indices: Iterable<Int>, work: ItemStack, limit: Int) {
            for (i in indices) {
                if (work.isEmpty) return
                val stack = slots[i]
                if (stack.isEmpty || !ItemStack.isSameItemSameTags(stack, work)) continue
                val room = minOf(limit, stack.maxStackSize) - stack.count
                if (room <= 0) continue
                val move = minOf(room, work.count)
                stack.grow(move)
                work.shrink(move)
            }
            for (i in indices) {
                if (work.isEmpty) return
                if (!slots[i].isEmpty) continue
                val move = minOf(limit, work.count)
                slots[i] = work.copyWithCount(move)
                work.shrink(move)
            }
        }
    }
}
