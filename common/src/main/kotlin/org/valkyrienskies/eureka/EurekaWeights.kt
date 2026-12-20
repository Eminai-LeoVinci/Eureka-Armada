package org.valkyrienskies.eureka

import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CactusBlock
import net.minecraft.world.level.block.GrowingPlantBlock
import net.minecraft.world.level.block.SugarCaneBlock
import net.minecraft.world.level.block.VegetationBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.material.Fluids
import org.joml.Vector3ic
import org.valkyrienskies.core.internal.world.chunks.VsiBlockType
import org.valkyrienskies.core.internal.world.chunks.VsiTerrainUpdate
import org.valkyrienskies.mod.common.BlockStateInfo
import org.valkyrienskies.mod.common.BlockStateInfoProvider
import org.valkyrienskies.mod.common.DefaultBlockStateInfoProvider
import org.valkyrienskies.mod.common.VS2ChunkAllocator
import org.valkyrienskies.mod.common.config.MassDatapackResolver
import org.valkyrienskies.mod.common.vsCore
import org.valkyrienskies.mod.util.logger
import java.util.function.Predicate

/**
 * Armada's say in what VS2's physics makes of a block: the ballast's weight, and (0.1.4) foliage that ships pass
 * through. Priority 200, above VS2's datapack resolver (100) and its default (lowest), so for any block where this
 * answers it wins.
 *
 * VS2 asks for a block's mass and its type separately -- each is the first non-null answer down the providers
 * (BlockStateInfo.iterateRegistry) -- so a null here leaves that half to VS2. The answers are cached per block state
 * for the whole run (BlockStateInfo's cache), which is why the foliage switch needs a restart.
 */
object EurekaWeights : BlockStateInfoProvider {
    private val logger by logger()

    override val priority: Int
        get() = 200

    override fun getBlockStateMass(blockState: BlockState): Double? {
        if (blockState.block == EurekaBlocks.BALLAST.get()) {
            return EurekaConfig.SERVER.ballastWeight + (EurekaConfig.SERVER.ballastNoWeight - EurekaConfig.SERVER.ballastWeight) * (
                (
                    blockState.getValue(
                        BlockStateProperties.POWER
                    ) + 1
                    ) / 16.0
                )
        }

        // (0.1.4) Foliage keeps its datapack mass: only its TYPE changes, below.
        return null
    }

    /**
     * (0.1.4) Ships PHASE THROUGH foliage (owner 12-16: "only logs collide, not leaves"), with
     * [EurekaConfig.Server.shipsPhaseThroughFoliage] on. A foliage block ([isFoliage]) is AIR to the physics, so a
     * hull sails through a tree's leaves, a hedge or a cactus while its logs still stop her. This answer cannot tell
     * where the block stands, so it is the WORLD's; a ship's own foliage is given VS2's type back by [typeAt] and
     * [shipyardDenseUpdate], through Armada's mixins on VS2's block paths.
     *
     * A block holding water is never made air, or the water it holds would stop carrying ships: a waterlogged leaf
     * (mangrove swamps) reads as the plain water a water source block reads as to VS2, and a water plant with no
     * collision shape (seagrass, a waterlogged propagule) is left to VS2, which already counts it as water.
     */
    override fun getBlockStateType(blockState: BlockState): VsiBlockType? {
        if (!EurekaConfig.SERVER.shipsPhaseThroughFoliage || !isFoliage(blockState)) return null
        val fluid = blockState.fluidState
        if (fluid.isEmpty) return vsCore.blockTypes.air
        if (blockState.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty) return null
        if (!fluid.isSourceOfType(Fluids.WATER)) return null
        return MassDatapackResolver.getBlockStateType(Blocks.WATER.defaultBlockState()) ?: vsCore.blockTypes.water
    }

    /**
     * (0.1.4) Foliage, for [getBlockStateType]: every #minecraft:leaves block, and every bush-type plant -- on 1.21.11
     * that is each VegetationBlock, 1.21.1's BushBlock under its new name (azalea and flowering azalea, bushes and
     * firefly bushes, sweet berry bush, dead bush and the other dry grasses, flowers and eyeblossoms, flower beds,
     * leaf litter, cactus flowers, grass and ferns, tall plants, saplings, crops and stems, mushrooms and fungi, roots,
     * nether sprouts and wart, small dripleaf, lily pads, sea pickles, seagrass, mangrove propagules) -- plus cactus,
     * sugar cane, vines, and the hanging and climbing plants (twisting, weeping and cave vines; kelp too, though as a
     * water plant it is left to VS2 above). Subclasses count, so modded plants built on these come along.
     */
    private fun isFoliage(state: BlockState): Boolean {
        if (state.`is`(BlockTags.LEAVES)) return true
        val block = state.block
        return block is VegetationBlock || block is CactusBlock || block is SugarCaneBlock ||
            block is VineBlock || block is GrowingPlantBlock
    }

    /** [isFoliage] as a palette check, for [shipyardDenseUpdate]. */
    private val FOLIAGE = Predicate<BlockState> { isFoliage(it) }

    /**
     * (0.1.4 review) What a block set at a SHIPYARD position -- one of a ship's own blocks -- is to VS2, for
     * MixinShipyardFoliageSetBlock (VS2's BlockStateInfo.onSetBlock; [cached] is VS2's cached type). Foliage keeps VS2's
     * own type there ([vs2Type]), as before the phase-through: it counts toward her voxel box (shipAABB) and her active
     * chunks, and still collides with the world as part of her. Typed air, it fell out of both: the Ship Bottle,
     * blueprints, /armada template and pirate captures all walk that box and lost a ship's outer leaves, vines and
     * flowers, VS2's ship delete left them standing in the shipyard, and a chunk holding only foliage was never sent to
     * players. World foliage stays air ([getBlockStateType]). Anything else, or with the switch off, keeps [cached].
     */
    @JvmStatic
    fun typeAt(chunkX: Int, chunkZ: Int, state: BlockState, cached: VsiBlockType): VsiBlockType {
        if (state.isAir || !EurekaConfig.SERVER.shipsPhaseThroughFoliage || !isFoliage(state)) return cached
        if (!VS2ChunkAllocator.isChunkInShipyardCompanion(chunkX, chunkZ)) return cached
        noteShipyardHook()
        return vs2Type(state)
    }

    /**
     * (0.1.4 review) VS2's dense terrain update for a SHIPYARD chunk section that may hold foliage, for
     * MixinShipyardFoliageDense: built as VS2's VSGameUtilsKt.toDenseVoxelUpdate builds it (a ship's chunks loading, an
     * assembly's connectivity pass), with her foliage at VS2's own type as in [typeAt], so it collides after a reload as
     * it did when placed. Null -- VS2 builds its own -- for a world section, a section whose palette holds no foliage,
     * or with the switch off.
     */
    @JvmStatic
    fun shipyardDenseUpdate(section: LevelChunkSection, chunkPos: Vector3ic): VsiTerrainUpdate? {
        if (!EurekaConfig.SERVER.shipsPhaseThroughFoliage) return null
        if (!VS2ChunkAllocator.isChunkInShipyardCompanion(chunkPos.x(), chunkPos.z())) return null
        if (!section.maybeHas(FOLIAGE)) return null
        noteShipyardHook()
        val update = vsCore.newDenseTerrainUpdateBuilder(chunkPos.x(), chunkPos.y(), chunkPos.z())
        val info = BlockStateInfo.cache
        val air = vsCore.blockTypes.air
        for (x in 0..15) {
            for (y in 0..15) {
                for (z in 0..15) {
                    val state = section.getBlockState(x, y, z)
                    val type = if (!state.isAir && isFoliage(state)) vs2Type(state) else (info.get(state)?.second ?: air)
                    update.addBlock(x, y, z, type)
                }
            }
        }
        return update.build()
    }

    /** VS2's own type for [state]: its datapack resolver's (priority 100), else its default provider's. */
    private fun vs2Type(state: BlockState): VsiBlockType =
        MassDatapackResolver.getBlockStateType(state) ?: DefaultBlockStateInfoProvider.getBlockStateType(state)

    @Volatile private var shipyardHookNoted = false

    /** (0.1.4 review) The first time either VS2 hook types a ship's foliage: one log line saying they are live. */
    private fun noteShipyardHook() {
        if (shipyardHookNoted) return
        shipyardHookNoted = true
        logger.info("Armada keeps foliage built into ships solid (shipsPhaseThroughFoliage); VS2's block paths are hooked")
    }

    fun register() {
        Registry.register(BlockStateInfo.REGISTRY, Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "ballast"), this)
    }
}
