package org.valkyrienskies.eureka.pirate

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.RandomSource
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.phys.AABB
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.blockentity.EngineBlockEntity

/**
 * Turns the fittings of a newly adopted pirate site into a raider's own.
 *
 * A pirate wheel is marked by its blockstate and a pirate crew by an entity tag; a pirate GUN or ENGINE is
 * marked by a flag on its block entity ([CannonBlockEntity.pirate], [EngineBlockEntity.pirate]), which is
 * the same place her powder, shot and coal live and therefore travels everywhere they do -- assembly into a
 * ship, a template save, a bottling, the placement of the next generated hull.
 *
 * The stamp is what keeps the economy honest, and it does the same job at both fittings. Guns are meant to
 * be won out of a raider's holds; a conquered prize carrying sixty of them bolted to her decks would
 * otherwise be a mine. Coal is meant to be dug; a hull authored with five engines filled to the brim so she
 * will sail for ever would otherwise be the cheapest colliery in the game. Neither pays out what she was
 * stocked with: while her wheel still stands neither yields anything at all, and once she is taken each is
 * cut to a ration ([ration]) -- a few rounds for a gun, a few coal for an engine -- and that is all there is.
 *
 * It also buys her the other half of being a raider: bottomless magazines and bottomless bunkers while she
 * is fighting, so a long chase never ends because a pillager ran out of powder or coal. Both are config
 * switches (`pirateCannonInfiniteAmmo`, `pirateEngineInfiniteFuel`) and both still require the fitting to be
 * STOCKED -- an empty gun is silent and an empty engine is cold, whatever the stamp says.
 *
 * The stamp says nothing about who is USING her. A prize taken and sailed away answers her new captain on
 * real powder and real coal that they have to find; what she can never be is broken up for the powder and
 * coal already in her.
 */
object PirateFittings {

    /**
     * What a raider's fittings are cut to once she is taken (backlog A5, 2026-12-07): a gun keeps 4-8 powder and 1-4
     * shot of her own ball, an engine 2-8 plain coal, each drawn once per fitting. Deliberately NOT configurable,
     * as the fixed token they replace was not: it is a rule about what a prize is worth, not a difficulty knob.
     */
    private const val RATION_POWDER_MIN = 4
    private const val RATION_POWDER_MAX = 8
    private const val RATION_SHOT_MIN = 1
    private const val RATION_SHOT_MAX = 4
    private const val RATION_COAL_MIN = 2
    private const val RATION_COAL_MAX = 8

    /**
     * Stamp every gun and engine in [box], and report how many were newly marked.
     *
     * Swept by chunk rather than block by block, exactly as [PirateLoot] sweeps for containers: a box twice
     * the size of the hull costs the same as a tight one, and being generous is what caught the guns a
     * wheel-centred box had been missing on a big ship. Both fittings ride the SAME sweep for the same
     * reason they share a rule -- two passes over the same chunks would be two chances to disagree about
     * which of them is aboard.
     *
     * Adoption also clears a fitting's ration mark, so a hull saved from a prize and placed again as a new raider
     * is cut to her ration at her own conquest, not left with whatever her last one left her.
     */
    fun stampAll(level: ServerLevel, box: AABB): Int {
        var stamped = 0
        forEachFitting(level, box) { blockEntity ->
            when {
                blockEntity is CannonBlockEntity && (!blockEntity.pirate || blockEntity.rationed) -> {
                    if (!blockEntity.pirate) stamped++
                    blockEntity.pirate = true
                    blockEntity.rationed = false
                    blockEntity.setChanged()
                }
                blockEntity is EngineBlockEntity && (!blockEntity.pirate || blockEntity.rationed) -> {
                    if (!blockEntity.pirate) stamped++
                    blockEntity.pirate = true
                    blockEntity.rationed = false
                    blockEntity.setChanged()
                }
            }
        }
        return stamped
    }

    /**
     * Cut every raider's gun and engine in [box] to her ration, and report how many were cut. Run at conquest, over
     * the conquered hull; see [ration]. [include] can pass over fittings by position (another raider's).
     */
    fun rationAll(level: ServerLevel, box: AABB, include: (BlockPos) -> Boolean = { true }): Int {
        var cut = 0
        forEachFitting(level, box) { blockEntity ->
            if (include(blockEntity.blockPos)) {
                when (blockEntity) {
                    is CannonBlockEntity -> if (ration(blockEntity, level.random)) cut++
                    is EngineBlockEntity -> if (ration(blockEntity, level.random)) cut++
                }
            }
        }
        return cut
    }

    /**
     * Cut a raider's gun to her ration, once: 4-8 powder and 1-4 shot of the ball she was loaded with. Returns
     * whether it cut anything.
     *
     * Conquest cuts every gun aboard ([rationAll]); every way a gun pays out -- opening her magazine, breaking her,
     * her magazine spilling -- also calls this first, which covers a gun broken in the moments between the wheel
     * falling and that sweep, or on a hull that was not loaded for it. The [CannonBlockEntity.rationed] mark makes
     * it once and once only, so a captain who restocks a gun they took is never cut back.
     *
     * It only ever lowers a stock: a draw above what the gun holds leaves her as she is, and an empty gun stays
     * empty, because the template's author decided which of her guns could fire.
     */
    fun ration(gun: CannonBlockEntity, random: RandomSource): Boolean {
        if (!gun.pirate || gun.rationed) return false
        val powder = listOf(gun.powderA, gun.powderB, gun.powderC).firstOrNull { !it.isEmpty }
        if (powder != null) {
            val keep = minOf(gun.powderCount, random.nextIntBetweenInclusive(RATION_POWDER_MIN, RATION_POWDER_MAX))
            gun.powderA = powder.copyWithCount(keep)
            gun.powderB = ItemStack.EMPTY
            gun.powderC = ItemStack.EMPTY
        }
        if (!gun.shot.isEmpty) {
            gun.shot = gun.shot.copyWithCount(
                minOf(gun.shot.count, random.nextIntBetweenInclusive(RATION_SHOT_MIN, RATION_SHOT_MAX))
            )
        }
        gun.rationed = true
        gun.setChanged()
        return true
    }

    /**
     * Cut a raider's engine to her ration, once: 2-8 plain coal in place of whatever she was stocked with (a
     * generated hull's engines carry coal BLOCKS). Returns whether it cut anything. The same once-only rule as the
     * gun's ([ration]); an engine already holding no more than her draw in plain coal keeps it, and an empty bunker
     * stays empty.
     */
    fun ration(engine: EngineBlockEntity, random: RandomSource): Boolean {
        if (!engine.pirate || engine.rationed) return false
        val fuel = engine.fuel
        if (!fuel.isEmpty) {
            val draw = random.nextIntBetweenInclusive(RATION_COAL_MIN, RATION_COAL_MAX)
            if (!(fuel.`is`(Items.COAL) && fuel.count <= draw)) engine.fuel = ItemStack(Items.COAL, draw)
        }
        engine.rationed = true
        engine.setChanged()
        return true
    }

    /**
     * Every block entity in [box], swept by chunk. getChunkNow, never getChunk: the hull being stamped or cut is
     * loaded by definition, and forcing a neighbouring chunk in to go looking for fittings would be a worse bug
     * than missing one.
     */
    private inline fun forEachFitting(level: ServerLevel, box: AABB, action: (BlockEntity) -> Unit) {
        val minChunkX = Math.floorDiv(Math.floor(box.minX).toInt(), 16)
        val maxChunkX = Math.floorDiv(Math.floor(box.maxX).toInt(), 16)
        val minChunkZ = Math.floorDiv(Math.floor(box.minZ).toInt(), 16)
        val maxChunkZ = Math.floorDiv(Math.floor(box.maxZ).toInt(), 16)

        for (chunkX in minChunkX..maxChunkX) {
            for (chunkZ in minChunkZ..maxChunkZ) {
                val chunk = level.chunkSource.getChunkNow(chunkX, chunkZ) ?: continue
                for (blockEntity in chunk.blockEntities.values) {
                    val pos = blockEntity.blockPos
                    if (!box.contains(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)) continue
                    action(blockEntity)
                }
            }
        }
    }
}
