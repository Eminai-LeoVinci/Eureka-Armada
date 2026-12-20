package org.valkyrienskies.eureka.util

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.Rotation

/**
 * (0.1.4) Where the Auto-Shipwright put balloons, and the sail block each one replaced -- so Fit Sails can put the
 * sails back as they were: red concrete where there was red concrete, a custom sail block where there was one.
 *
 * Kept on the ship while she is built (EurekaShipControl.fittedSailPositions / fittedSailBlocks, SHIPYARD positions) and
 * on every wheel aboard as a copy (ShipHelmBlockEntity.fittedSailsCopy) in that wheel's own frame: offsets from the wheel,
 * turned so the wheel faces north. A frame that moves and turns with the hull, so the copy survives a disassembly (which
 * squares her to the nearest quarter turn), a bottle and a blueprint, and any wheel aboard can read it back.
 *
 * A balloon with no entry -- placed by hand, or the copy lost -- goes back as the first sail block of its colour in the
 * balloon whitelist ([defaultSailFor]); an entry where no balloon now stands is simply passed over.
 */
object FittedSails {

    /** One balloon: where (in whichever frame the holder keeps), and the registry id of the sail it replaced. */
    class Entry(val pos: BlockPos, val block: String)

    /** The rotation that turns a wheel facing north into one facing [facing]. */
    private fun rotationOf(facing: Direction): Rotation = when (facing) {
        Direction.EAST -> Rotation.CLOCKWISE_90
        Direction.SOUTH -> Rotation.CLOCKWISE_180
        Direction.WEST -> Rotation.COUNTERCLOCKWISE_90
        else -> Rotation.NONE
    }

    private fun inverse(rotation: Rotation): Rotation = when (rotation) {
        Rotation.CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90
        Rotation.COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90
        else -> rotation
    }

    /** [pos] as an offset in the frame of a wheel at [wheel] facing [facing]. */
    fun toWheel(pos: BlockPos, wheel: BlockPos, facing: Direction): BlockPos =
        pos.subtract(wheel).rotate(inverse(rotationOf(facing)))

    /** An offset in the frame of a wheel at [wheel] facing [facing], back where it stands. */
    fun fromWheel(offset: BlockPos, wheel: BlockPos, facing: Direction): BlockPos =
        wheel.offset(offset.rotate(rotationOf(facing)))

    /** Saved as "dx dy dz id" strings, so the wheel's NBT and a bottle or blueprint carry them as plain text. */
    fun encode(entries: List<Entry>): List<String> = entries.map { "${it.pos.x} ${it.pos.y} ${it.pos.z} ${it.block}" }

    fun decode(lines: List<String>): List<Entry> = lines.mapNotNull { line ->
        val parts = line.split(' ')
        if (parts.size != 4) return@mapNotNull null
        val x = parts[0].toIntOrNull() ?: return@mapNotNull null
        val y = parts[1].toIntOrNull() ?: return@mapNotNull null
        val z = parts[2].toIntOrNull() ?: return@mapNotNull null
        Entry(BlockPos(x, y, z), parts[3])
    }

    /** The block a registry [id] names, or null for one this game does not have. */
    fun blockOf(id: String): Block? {
        val key = ResourceLocation.tryParse(id) ?: return null
        return BuiltInRegistries.BLOCK.getOptional(key).orElse(null)?.takeIf { it !== Blocks.AIR }
    }

    /**
     * The sail a balloon with no entry goes back as: the first block in the balloon whitelist of its colour ([colour],
     * the dye name a coloured balloon's id starts with), or for a plain balloon the first with no colour, else the first
     * of all; white wool when the whitelist names nothing this game has.
     */
    fun defaultSailFor(colour: String?, whitelist: List<String>): Block {
        val blocks = whitelist.mapNotNull { id -> blockOf(id)?.let { id to it } }
        val dyes = net.minecraft.world.item.DyeColor.values().map { it.serializedName + "_" }
        fun colourOf(id: String): String? {
            val path = ResourceLocation.tryParse(id)?.path ?: return null
            return dyes.firstOrNull { path.startsWith(it) }?.removeSuffix("_")
        }
        val pick = if (colour != null) blocks.firstOrNull { colourOf(it.first) == colour }
        else blocks.firstOrNull { colourOf(it.first) == null }
        return pick?.second ?: blocks.firstOrNull()?.second ?: Blocks.WHITE_WOOL
    }
}
