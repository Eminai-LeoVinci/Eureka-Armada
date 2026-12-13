package org.valkyrienskies.eureka.pirate

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.TagKey
import net.minecraft.world.level.biome.Biome
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.template.ShipTemplate
import org.valkyrienskies.eureka.util.WeightedNames

/**
 * Which pirate hull a site gets, by how deep the water is and how hard the hull is.
 *
 * Hulls are sorted by the end of their template name, a category word and a number, such as
 * `pirate/pillager-pirate-small2`: the category is the size class (small, medium, large, any word the mixes
 * name) and the number is the hull's place in that class, 1 the easiest fight. A dash, underscore or dot may
 * sit between the two, so `pilpirsmall2` and `pirate_small_2` read the same. Each class
 * has a share for shallow water and one for deep water (pirateShallowMix, pirateDeepMix), and every step down
 * a class costs pirateRankFalloffPercent of the first hull's chance: with 5, number 2 draws 95% as often as
 * number 1, number 3 draws 90%, a 4th would draw 85%. Adding a hull is a matter of naming it into its place.
 *
 * Special hulls (pirateSpecialHulls) are not ranked. They only ever appear in deep water, and take
 * pirateSpecialDeepChancePercent of the deep draws between them.
 *
 * Deep water is the biome tag vs_eureka:has_structure/pirate_ship_deep, the same tag the deep pirate structure
 * generates in, so a regenerated site draws from the same mix its first ship came from. Frozen oceans are in
 * neither tag.
 *
 * First generation reads these weights through PirateWorldgen, which writes them over the two worldgen pools
 * as the server starts. Regeneration reads them here.
 */
object PirateHullMix {

    enum class Water { SHALLOW, DEEP }

    private val DEEP_TAG: TagKey<Biome> = TagKey.create(
        Registries.BIOME, ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "has_structure/pirate_ship_deep")
    )


    /**
     * The hulls each pool holds, recorded by PirateWorldgen as the server starts. Regeneration draws from the
     * same names. Empty until then, and in that case regeneration falls back to [FALLBACK].
     */
    @Volatile
    var poolHulls: Map<Water, List<String>> = emptyMap()

    /** The hulls this build ships, for a regeneration that runs before the pools were read. */
    private val FALLBACK = listOf(
        "pirate/pillager-pirate-small1", "pirate/pillager-pirate-small2", "pirate/pillager-pirate-small3",
        "pirate/pillager-pirate-medium1", "pirate/pillager-pirate-medium2", "pirate/pillager-pirate-medium3",
        "pirate/pillager-pirate-large1", "pirate/pillager-pirate-large2", "pirate/pillager-pirate-large3"
    )

    data class Ranked(val category: String, val rank: Int)

    /**
     * `pirate/pillager-pirate-small2` -> small, 2: the longest category the mixes name that ends the name, right
     * before its number. The namespace and folder do not matter. Null when no category fits.
     */
    fun rankOf(name: String): Ranked? {
        val tail = bare(name).substringAfterLast('/').lowercase()
        val number = Regex("""(\d+)$""").find(tail) ?: return null
        val rank = number.groupValues[1].toIntOrNull() ?: return null
        val stem = tail.substring(0, number.range.first).trimEnd('-', '_', '.')
        val cfg = EurekaConfig.SERVER
        val category = (cfg.pirateShallowMix + cfg.pirateDeepMix)
            .map { WeightedNames.parse(it).first.lowercase() }
            .filter { it.isNotEmpty() && stem.endsWith(it) }
            .maxByOrNull { it.length } ?: return null
        return Ranked(category, rank.coerceAtLeast(1))
    }

    fun isSpecial(name: String): Boolean =
        EurekaConfig.SERVER.pirateSpecialHulls.any { bare(WeightedNames.parse(it).first) == bare(name) }

    fun waterAt(level: ServerLevel, pos: BlockPos): Water =
        if (level.getBiome(pos).`is`(DEEP_TAG)) Water.DEEP else Water.SHALLOW

    /**
     * Each hull's share of the draw in this water. A ranked hull whose class has no share here, a special hull
     * in shallow water, and a name that is neither ranked nor special all come back as 0.
     */
    fun weights(names: Collection<String>, water: Water): LinkedHashMap<String, Double> {
        val cfg = EurekaConfig.SERVER
        val mix = (if (water == Water.DEEP) cfg.pirateDeepMix else cfg.pirateShallowMix)
            .map { WeightedNames.parse(it) }
            .associate { (category, weight) -> category.lowercase() to weight }
        val falloff = cfg.pirateRankFalloffPercent.coerceIn(0.0, 100.0) / 100.0

        val out = LinkedHashMap<String, Double>()
        val specials = ArrayList<String>()
        for (name in names) {
            if (isSpecial(name)) {
                specials.add(name)
                out[name] = 0.0
                continue
            }
            val ranked = rankOf(name)
            out[name] = if (ranked == null) 0.0 else {
                val share = mix[ranked.category] ?: 0.0
                (share * (1.0 - falloff * (ranked.rank - 1))).coerceAtLeast(0.0)
            }
        }

        // Specials take a fixed part of the deep draws between them, split by their own weights.
        val chance = cfg.pirateSpecialDeepChancePercent.coerceIn(0.0, 99.0) / 100.0
        if (water == Water.DEEP && specials.isNotEmpty() && chance > 0.0) {
            val regular = out.values.sum()
            val own = specials.associateWith { name ->
                cfg.pirateSpecialHulls.map { WeightedNames.parse(it) }
                    .firstOrNull { bare(it.first) == bare(name) }?.second ?: 1.0
            }
            val ownTotal = own.values.sum()
            if (regular > 0.0 && ownTotal > 0.0) {
                val specialTotal = regular * chance / (1.0 - chance)
                for ((name, weight) in own) out[name] = specialTotal * weight / ownTotal
            }
        }
        return out
    }

    /**
     * The hull a regenerating site gets: drawn from the hulls its water's pool holds, weighted as above, among
     * those that resolve to a template. Null when none does.
     */
    fun pick(level: ServerLevel, pos: BlockPos): String? {
        val water = waterAt(level, pos)
        val names = poolHulls[water]?.takeIf { it.isNotEmpty() } ?: FALLBACK
        val weighted = weights(names, water).filter { (name, weight) ->
            weight > 0.0 && ShipTemplate.find(level, name) != null
        }
        if (weighted.isEmpty()) return null
        var roll = level.random.nextDouble() * weighted.values.sum()
        for ((name, weight) in weighted) {
            roll -= weight
            if (roll < 0.0) return name
        }
        return weighted.keys.last()
    }

    /** "vs_eureka:pirate/brig" and "pirate/brig" are the same hull to a config author. */
    fun bare(id: String): String = id.substringAfter(':')
}
