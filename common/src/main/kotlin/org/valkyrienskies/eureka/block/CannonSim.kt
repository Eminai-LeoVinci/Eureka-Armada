package org.valkyrienskies.eureka.block

import net.minecraft.util.StringRepresentable
import net.minecraft.world.level.block.state.BlockState
import org.valkyrienskies.eureka.EurekaProperties

/**
 * (0.1.5) How much of a cannon is simulated: drawn by its block entity (CannonBlockEntityRenderer), which can turn it to
 * any angle, instead of being ordinary block geometry in the chunk.
 *
 * A gun standing ashore -- a sleeping raider's, a hull still being built -- is [NONE]: blocks like the deck around it, seen
 * as far as the deck is and in Voxy's distant terrain. Aboard an assembled ship it is never [NONE], and ashore it is
 * simulated only while somebody has it in hand. [org.valkyrienskies.eureka.cannon.CannonSimulation] decides which.
 *
 * Declared least first: a gun going up the list changes at once, one coming back down waits until it has swung home.
 */
enum class CannonSim(private val simName: String) : StringRepresentable {
    /** All blocks: carriage and level barrel, straight ahead. */
    NONE("none"),

    /** The carriage is blocks, the barrel is drawn: a gun aboard, straight ahead and with nobody at it. */
    BARREL("barrel"),

    /** The whole gun is drawn: a player is at it, or it is swung off centre. */
    WHOLE("whole");

    override fun getSerializedName(): String = simName

    companion object {
        /** What [state] says of its gun; [NONE] for a state that is not a cannon's. */
        @JvmStatic
        fun of(state: BlockState): CannonSim =
            if (state.hasProperty(EurekaProperties.SIMULATED)) state.getValue(EurekaProperties.SIMULATED) else NONE
    }
}
