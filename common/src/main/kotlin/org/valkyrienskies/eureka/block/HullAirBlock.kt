package org.valkyrienskies.eureka.block

import net.minecraft.world.level.block.AirBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition

/**
 * Air that keeps the world's water out of a boat's hull, the way [SubAirBlock] keeps it out of a submarine's
 * cabin: whatever stands in it is dry, and the sea is not drawn through it. The assembler puts it behind the
 * hull's walls (see [org.valkyrienskies.eureka.armada.HullScan]), sealed or open-topped, so a boat that rides
 * low keeps a dry hold.
 *
 * It is a block of its own, and not more sub air, because sub air is what makes a pressure hull: a hull with sub
 * air and her helm's Submarine box dives. Hull air never does. A sealed room gets hull air on a boat and sub air
 * on a submarine.
 *
 * Air in every other respect, for the reasons given on [SubAirBlock]: no mass, no collision, replaceable. It is
 * switched off and on with [SubAirBlock.FLOODED] the same way, when she loses her wheel and when she gets one back.
 */
class HullAirBlock(properties: BlockBehaviour.Properties) : AirBlock(properties) {

    init {
        registerDefaultState(stateDefinition.any().setValue(SubAirBlock.FLOODED, false))
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(SubAirBlock.FLOODED)
    }
}
