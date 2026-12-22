package org.valkyrienskies.eureka

import net.minecraft.world.level.block.state.properties.EnumProperty
import net.minecraft.world.level.block.state.properties.IntegerProperty
import org.valkyrienskies.eureka.block.BenchPart
import org.valkyrienskies.eureka.block.CannonPart
import org.valkyrienskies.eureka.block.CannonSim
import org.valkyrienskies.eureka.block.HelmMark

object EurekaProperties {
    val HEAT = IntegerProperty.create("heat", 0, 4)

    /**
     * Who a ship helm answers to. See [HelmMark]. Shared by ShipHelmBlock and the virtual
     * ShipHelmWheelBlock so the renderer can copy it across with a single setValue.
     */
    val MARK: EnumProperty<HelmMark> = EnumProperty.create("mark", HelmMark::class.java)

    /** Which half of a two-block cannon this is. See [CannonPart]. */
    val CANNON_PART: EnumProperty<CannonPart> = EnumProperty.create("part", CannonPart::class.java)

    /**
     * Which of the six blocks of a Shipwright's Bench this is. See [BenchPart].
     *
     * Named "bench_part" rather than reusing "part": both blocks would otherwise offer a property of the same
     * name holding a different enum, which reads as one thing in a blockstate file and in `/setblock` while
     * being two.
     */
    val BENCH_PART: EnumProperty<BenchPart> = EnumProperty.create("bench_part", BenchPart::class.java)

    /**
     * (0.1.5) How much of a cannon its block entity draws, rather than the chunk. See [CannonSim].
     *
     * How the gun is laid and swung is NOT in the blockstate any more: nineteen elevations by thirty-seven swings by
     * everything else would be thousands of states, and a pose that is saved is one that has to be put back by hand. It
     * is the block entity's (CannonBlockEntity.elevation, traverse), in the units below. A gun saved with the old
     * `elevation` and `traverse` properties ([LEGACY_ELEVATION]) loads level and straight ahead.
     */
    val SIMULATED: EnumProperty<CannonSim> = EnumProperty.create("simulated", CannonSim::class.java)

    /**
     * What a cannon's block state held before 0.1.5: its elevation index, and its swing (0 left, 1 ahead, 2 right). Nothing
     * reads them and nothing writes them but to put them back to the default (CannonBlock.rotate). They stay, with the
     * same names and ranges, for the .schem files ships are kept in: WorldEdit drops every property of a block that has one
     * it does not know, and FAWE pastes such a block as air, so without them an older schematic loses all its guns.
     */
    val LEGACY_ELEVATION: IntegerProperty = IntegerProperty.create("elevation", 0, 18)
    val LEGACY_TRAVERSE: IntegerProperty = IntegerProperty.create("traverse", 0, 2)

    /**
     * A barrel's elevation is an index in 5-degree steps, from 0 (-45 degrees) to [ELEVATION_TOP] (+45), so that every
     * consumer (the scroll wheel, crew orders, the menus) walks the same ladder. This is the index at which the barrel is
     * horizontal: below it the gun is depressed, above it elevated.
     */
    const val ELEVATION_LEVEL = 9

    const val ELEVATION_TOP = 18

    /** Degrees above horizontal for an elevation index. */
    fun elevationDegrees(index: Int): Double = (index - ELEVATION_LEVEL) * 5.0

    /**
     * (0.1.4) How far a gun is swung from its facing, counted in [TRAVERSE_UNIT]s from [TRAVERSE_CENTRE], straight ahead:
     * positive to the gunner's right as they sit behind it, [TRAVERSE_LIMIT] at most either way. Relative to the facing,
     * so rotating the gun keeps it.
     *
     * (0.1.5) A gunner's key press is [TRAVERSE_STEP] of them (5 degrees), up to 45 degrees each way. A crew still swings
     * a gun to one of three places, [TRAVERSE_CREW] (22.5 degrees) left or right or straight ahead, which is why the unit
     * is half a step.
     */
    const val TRAVERSE_CENTRE = 0
    const val TRAVERSE_UNIT = 2.5
    const val TRAVERSE_LIMIT = 18
    const val TRAVERSE_STEP = 2
    const val TRAVERSE_CREW = 9

    /** Degrees a gun is swung for a traverse: positive to the gunner's right (clockwise from above). */
    fun traverseDegrees(traverse: Int): Double = (traverse - TRAVERSE_CENTRE) * TRAVERSE_UNIT
}
