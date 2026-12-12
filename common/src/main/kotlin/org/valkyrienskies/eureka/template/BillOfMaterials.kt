package org.valkyrienskies.eureka.template

import net.minecraft.core.BlockPos
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BedPart
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import org.valkyrienskies.eureka.EurekaProperties.BENCH_PART
import org.valkyrienskies.eureka.EurekaProperties.CANNON_PART
import org.valkyrienskies.eureka.block.BenchPart
import org.valkyrienskies.eureka.block.CannonPart

/**
 * What a ship costs, counted in the items a player would actually have to carry.
 *
 * This is the single most important thing a blueprint shows: the list you take to the shipwright. It is also
 * what the shipwright checks off as materials arrive in instalments, so "what does this hull need" and "what is
 * still outstanding" are the same question asked twice.
 *
 * ## Counted from the template, not the ship
 * A blueprint is read long after the hull it describes has sailed away -- possibly after it has sunk. Counting
 * from the saved [StructureTemplate] means the answer keeps working with nothing but the `.nbt`, and it means a
 * template that arrived in the mod jar (a pirate hull, say) can be priced the same way as one a player captured.
 *
 * ## Why this is not just "count the blocks"
 * A bed is two blocks and one item. So is a door, a tall flower, and every other thing built from a matched
 * pair -- and a naive count charges double for all of them. Rather than special-case each block class, both
 * halves are recognised through the shared state properties every double block uses, and only the half that
 * carries the item is counted. Getting this wrong is not a rounding error: it is the same shape as the bed
 * duplication bug that once let 1.20.1 players print beds by assembling a ship.
 */
object BillOfMaterials {

    /**
     * Every item needed to build [template], and how many of each.
     *
     * Blocks with no item form -- the helm's render-only wheel, fire, technical blocks -- are skipped rather
     * than reported as air, because a shopping list containing "12 air" helps nobody.
     */
    fun census(template: StructureTemplate): Map<Item, Int> {
        val tally = LinkedHashMap<Item, Int>()
        for (palette in template.palettes) {
            for (info in palette.blocks()) {
                val item = itemFor(info.state) ?: continue
                tally[item] = (tally[item] ?: 0) + 1
            }
        }
        return tally
    }

    /** Total items, i.e. the size of the pile rather than the number of distinct kinds. */
    fun total(census: Map<Item, Int>): Int = census.values.sum()

    /**
     * The item [state] would cost to place, or null if it costs nothing.
     *
     * Null covers three cases that all look different and behave the same: air, a block whose item is air
     * because it has none, and the second half of a double block whose first half was already charged for --
     * which takes in every part of a Shipwright's Bench or a cannon except its anchor.
     *
     * Public because everything that prices a block must agree on the answer. It used to be private with a
     * hand-copy in ShipRepair, and two copies of a rule about beds and doors is one copy too many -- the
     * shipwright's exclusions and swaps now hang off this, so a drift between them would show up as a bill
     * that cannot be paid.
     */
    fun itemFor(state: BlockState): Item? {
        if (state.isAir) return null

        // The upper half of a door or tall plant, and the head of a bed, are the same purchase as their
        // partner. Count one end only; which end does not matter as long as it is consistent.
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) &&
            state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
        ) {
            return null
        }
        if (state.hasProperty(BlockStateProperties.BED_PART) &&
            state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
        ) {
            return null
        }

        // Armada's own multi-blocks are the same purchase spread wider. A Shipwright's Bench is six blocks and
        // a cannon two, each placed from ONE item, so only the anchor -- the block that item was clicked onto,
        // which then laid the rest -- is charged. Charging every part priced one bench as six and every gun
        // twice over, and salvage paid out the same way, which made dismantling a ship a duplicator.
        if (state.hasProperty(BENCH_PART) && state.getValue(BENCH_PART) != BenchPart.ANCHOR) {
            return null
        }
        if (state.hasProperty(CANNON_PART) && state.getValue(CANNON_PART) != CannonPart.REAR) {
            return null
        }

        val item = state.block.asItem()
        return if (item == Items.AIR) null else item
    }

    /**
     * Where the anchor of a Shipwright's Bench or a cannon stands, seen from [pos] -- one of its other parts --
     * or null when [state] is not one of those other parts. The anchor itself answers null.
     *
     * The anchor is the part [itemFor] charges, so the rest follow it the way a door's upper half follows its
     * lower: struck out when it is struck out (`ShipAlterations`), and put back only once it stands
     * (`ShipRepair`). The offsets come off [BenchPart] and [CannonPart], where each layout is written down, by
     * the same inverse the blocks use to find their own anchor.
     */
    fun anchorOf(pos: BlockPos, state: BlockState): BlockPos? {
        if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return null
        val facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING)
        if (state.hasProperty(BENCH_PART)) {
            val part = state.getValue(BENCH_PART)
            if (part == BenchPart.ANCHOR) return null
            return pos.relative(facing.clockWise, -part.across).below(part.up)
        }
        if (state.hasProperty(CANNON_PART)) {
            val part = state.getValue(CANNON_PART)
            if (part == CannonPart.REAR) return null
            return pos.relative(facing.opposite, part.ordinal)
        }
        return null
    }
}
