package org.valkyrienskies.eureka.ship

import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.Level
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import org.valkyrienskies.core.api.ships.Ship
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity

/**
 * (0.1.4) The helm cap: no ship carries more than [MAX_HELMS_PER_SHIP] helms.
 *
 * Owner, 12-17: a player ship takes at most three, pirates may grow to three in time, and three is a hard cap per
 * ship. A constant rather than a setting. Each VS2 ship counts on its own, so every hull of a welded armada may carry
 * three, and a pirate's hull is held to the same three as anybody's: a pirate ship can grow to three wheels without
 * anything here changing.
 *
 * ## It only ever refuses
 * A helm placed by hand ([ShipHelmBlock.getStateForPlacement]), a fresh assembly ([ShipHelmBlockEntity.assemble]), a
 * bottle filled from plans (Shipwright.bottle) and a helm the shipwright would put back (ShipRepair.assess). Nothing a
 * ship already carries is ever taken off her: an old save or a bottled ship with more keeps every wheel, and simply
 * takes no more. A bottle's release is an existing ship coming back, so she comes out as she went in.
 *
 * ## Counted off the blocks
 * The helms standing in her own chunks, never EurekaShipControl.helms: that counter can drift (a VS2 split, a
 * /setblock), and the block entities cannot. The same walk as CrewStations.helmsAboard, typed for either side, so the
 * client can refuse a placement before it predicts one -- VS2 serves a ship's chunks to getChunkNow on the client too.
 */
object HelmCap {

    /** The most helms one ship may carry. Exactly this many is allowed; one more is refused. */
    const val MAX_HELMS_PER_SHIP = 3

    /**
     * Helms standing on [ship], on either side, or null while her box is unknown.
     *
     * getChunkNow, never getChunk: a ship's own chunks are loaded for as long as she is, so a miss is a chunk that is
     * not part of her. On the client a chunk not yet received reads as empty, so the count can only come out LOW
     * there, never high, and the server's own count has the last word.
     */
    fun helmsOn(level: Level, ship: Ship): Int? {
        val aabb = ship.shipAABB ?: return null
        var helms = 0
        for (chunkX in (aabb.minX() shr 4)..(aabb.maxX() shr 4)) {
            for (chunkZ in (aabb.minZ() shr 4)..(aabb.maxZ() shr 4)) {
                val chunk = level.chunkSource.getChunkNow(chunkX, chunkZ) ?: continue
                for (blockEntity in chunk.blockEntities.values) {
                    if (blockEntity !is ShipHelmBlockEntity) continue
                    val pos = blockEntity.blockPos
                    if (pos.x < aabb.minX() || pos.x > aabb.maxX() ||
                        pos.y < aabb.minY() || pos.y > aabb.maxY() ||
                        pos.z < aabb.minZ() || pos.z > aabb.maxZ()
                    ) continue
                    helms++
                }
            }
        }
        return helms
    }

    /** Helms [template] lays down: each cell once, however many palettes it has (an Armada template has one). */
    fun helmsIn(template: StructureTemplate): Int {
        val cells = HashSet<BlockPos>()
        for (palette in template.palettes) {
            for (info in palette.blocks()) {
                if (info.state.block is ShipHelmBlock) cells.add(info.pos)
            }
        }
        return cells.size
    }

    /** A hand placement refused on a ship already carrying [aboard] helms: at the cap, or an older ship over it. */
    fun placeRefusal(aboard: Int): Component =
        (if (aboard > MAX_HELMS_PER_SHIP) {
            Component.translatable("info.vs_eureka.helm_cap.place_over", aboard, MAX_HELMS_PER_SHIP)
        } else {
            Component.translatable("info.vs_eureka.helm_cap.place_full", MAX_HELMS_PER_SHIP)
        }).withStyle(ChatFormatting.RED)

    /** An assembly refused for a hull with [helms] helms. */
    fun assemblyRefusal(helms: Int): Component =
        Component.translatable(
            "info.vs_eureka.helm_cap.assemble", helms, MAX_HELMS_PER_SHIP, helms - MAX_HELMS_PER_SHIP
        ).withStyle(ChatFormatting.RED)

    /** The shipwright laid [shipName] with [helms] helms, too many to assemble until some come off. */
    fun buildWarning(shipName: String, helms: Int): Component =
        Component.translatable(
            "info.vs_eureka.helm_cap.build", shipName, helms, helms - MAX_HELMS_PER_SHIP, MAX_HELMS_PER_SHIP
        ).withStyle(ChatFormatting.YELLOW)

    /** The shipwright will not bottle [shipName]: her plans carry [helms] helms. */
    fun bottleRefusal(shipName: String, helms: Int): Component =
        Component.translatable(
            "info.vs_eureka.helm_cap.bottle", shipName, helms, MAX_HELMS_PER_SHIP, helms - MAX_HELMS_PER_SHIP
        ).withStyle(ChatFormatting.YELLOW)

    /** A repair that left [withheld] helms off the hull, because putting them back would go over the cap. */
    fun repairNote(withheld: Int): Component =
        (if (withheld == 1) {
            Component.translatable("info.vs_eureka.helm_cap.repair.one", MAX_HELMS_PER_SHIP)
        } else {
            Component.translatable("info.vs_eureka.helm_cap.repair.many", withheld, MAX_HELMS_PER_SHIP)
        }).withStyle(ChatFormatting.YELLOW)
}
