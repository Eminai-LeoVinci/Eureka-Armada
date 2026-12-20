package org.valkyrienskies.eureka

import net.minecraft.ChatFormatting
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.util.StringUtil
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.effect.MobEffectCategory
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.Potion
import net.minecraft.world.item.alchemy.PotionContents
import org.valkyrienskies.eureka.registry.DeferredRegister
import org.valkyrienskies.eureka.registry.RegistrySupplier
import java.util.function.Consumer

/**
 * Armada's potions, and the brew that turns one of them into a Ship Bottle.
 *
 * The Marine Potion is a base potion like Awkward: no effects of its own, brewed from a water bottle and a Heart of
 * the Sea, and the starting point for ship and ocean potions to come. A Marine Potion and a Nautilus Shell brew
 * into a Ship Bottle, one shell for up to three bottles like any brew. That second step is not a potion-to-potion
 * mix vanilla can express, so the brewing stand asks [makesShipBottle] through MixinPotionBrewingShipBottle. The
 * first is an ordinary mix, registered with the Fabric brewing builder in EurekaModFabric.
 *
 * (0.1.4) Gunpowder turns a Ship Bottle into a Splash Ship Bottle ([makesSplashShipBottle]), through the same mixin;
 * MixinBrewingStandShipBottleSlot and MixinBrewingStandBlockEntityShipBottle let a Ship Bottle into the bottle slots.
 *
 * (0.1.4) The marine potions for ships, brewed up from the Marine Potion with ordinary mixes (EurekaModFabric): Magma
 * Cream makes Marine Fire Resistance, a Fermented Spider Eye corrupts that into the Marine Thawing Potion, and Redstone
 * stretches either from 3 to 8 minutes. Gunpowder and Dragon's Breath make their splash and lingering forms the way
 * vanilla does for any potion. None of them carries a mob effect, so nobody who drinks or stands in one feels a thing --
 * and none can be drunk anyway (MixinPotionItemMarine): they are poured on a ship, or thrown at one, and work on HER
 * ([doseOf], ShipMarine). The long ones share the short ones' names, as vanilla's long potions do.
 */
object EurekaPotions {
    private val POTIONS = DeferredRegister.create(EurekaMod.MOD_ID, Registries.POTION)

    // The name is the translation suffix (item.minecraft.potion.effect.<name> and its splash, lingering and
    // tipped arrow twins), namespaced so it can never meet another mod's "marine".
    val MARINE: RegistrySupplier<Potion> = POTIONS.register("marine") { Potion("vs_eureka.marine") }

    private val MARINE_KEY: ResourceKey<Potion> = key("marine")

    // (0.1.4) The ship potions. The name is the translation suffix as above; a long one shares its short one's.
    val MARINE_FIRE_RESISTANCE: RegistrySupplier<Potion> =
        POTIONS.register("marine_fire_resistance") { Potion("vs_eureka.marine_fire_resistance") }
    val LONG_MARINE_FIRE_RESISTANCE: RegistrySupplier<Potion> =
        POTIONS.register("long_marine_fire_resistance") { Potion("vs_eureka.marine_fire_resistance") }
    val MARINE_THAWING: RegistrySupplier<Potion> =
        POTIONS.register("marine_thawing") { Potion("vs_eureka.marine_thawing") }
    val LONG_MARINE_THAWING: RegistrySupplier<Potion> =
        POTIONS.register("long_marine_thawing") { Potion("vs_eureka.marine_thawing") }

    // (0.1.4, owner 12-18) Marine Defense: a Turtle Scute over a Marine Potion. The only marine potion with a level --
    // Glowstone makes level II, Redstone the long one, and (unlike vanilla) a long level II too: all four share a name.
    val MARINE_DEFENSE: RegistrySupplier<Potion> =
        POTIONS.register("marine_defense") { Potion("vs_eureka.marine_defense") }
    val LONG_MARINE_DEFENSE: RegistrySupplier<Potion> =
        POTIONS.register("long_marine_defense") { Potion("vs_eureka.marine_defense") }
    val STRONG_MARINE_DEFENSE: RegistrySupplier<Potion> =
        POTIONS.register("strong_marine_defense") { Potion("vs_eureka.marine_defense") }
    val LONG_STRONG_MARINE_DEFENSE: RegistrySupplier<Potion> =
        POTIONS.register("long_strong_marine_defense") { Potion("vs_eureka.marine_defense") }

    private val FIRE_RESISTANCE_KEY = key("marine_fire_resistance")
    private val LONG_FIRE_RESISTANCE_KEY = key("long_marine_fire_resistance")
    private val THAWING_KEY = key("marine_thawing")
    private val LONG_THAWING_KEY = key("long_marine_thawing")
    private val DEFENSE_KEY = key("marine_defense")
    private val LONG_DEFENSE_KEY = key("long_marine_defense")
    private val STRONG_DEFENSE_KEY = key("strong_marine_defense")
    private val LONG_STRONG_DEFENSE_KEY = key("long_strong_marine_defense")

    private fun key(path: String): ResourceKey<Potion> =
        ResourceKey.create(Registries.POTION, Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, path))

    // (0.1.4) The ship effects as a player sees them (owner, 12-18: "like how in survival you see the potion of
    // invisibility icon with timer when pressing E, you also see it in the upper right corner ... only show the icon for
    // the ship's effects to a player when inside a ship's influence zone that has the effects"). Two real effects that
    // do nothing themselves; ShipMarine gives them to players inside such a border, so vanilla draws the HUD icon and
    // the inventory line with its timer. Icons: textures/mob_effect/<name>.png. Colours as the potions'.
    private val MOB_EFFECTS = DeferredRegister.create(EurekaMod.MOD_ID, Registries.MOB_EFFECT)

    val SHIP_THAWING: RegistrySupplier<MobEffect> =
        MOB_EFFECTS.register("ship_thawing") { ShipEffect(0x87CEFA) }
    val SHIP_FIRE_RESISTANCE: RegistrySupplier<MobEffect> =
        MOB_EFFECTS.register("ship_fire_resistance") { ShipEffect(0xFF7F50) }
    // (0.1.4, owner 12-18) Marine Defense's, given at her level (amplifier 0 or 1), so vanilla writes I or II.
    val SHIP_CANNON_RESISTANCE: RegistrySupplier<MobEffect> =
        MOB_EFFECTS.register("ship_cannon_resistance") { ShipEffect(0x52A83C) }

    /** (0.1.4) The player-side effect that shows [effect] is on a ship whose border they are inside. */
    fun shipEffect(effect: MarineEffect): Holder<MobEffect> = BuiltInRegistries.MOB_EFFECT.wrapAsHolder(
        when (effect) {
            MarineEffect.THAWING -> SHIP_THAWING
            MarineEffect.FIRE_RESISTANCE -> SHIP_FIRE_RESISTANCE
            MarineEffect.CANNON_RESISTANCE -> SHIP_CANNON_RESISTANCE
        }.get()
    )

    /** An effect that only shows: what it stands for is done to the ship (ShipMarine), not to the player. */
    private class ShipEffect(color: Int) : MobEffect(MobEffectCategory.BENEFICIAL, color)

    /** (0.1.4) How long a dose of a ship potion lasts on her, in ticks: 3:00, and 8:00 with Redstone. */
    const val MARINE_TICKS = 3600
    const val LONG_MARINE_TICKS = 9600

    /**
     * (0.1.4, owner 12-18) Marine Defense II's: 2:00 and 4:00 with Redstone. The owner first set 1:30, then raised every
     * level II marine timer from 1:30 to 2:00 "to keep the timing clean and uniform".
     */
    const val STRONG_DEFENSE_TICKS = 2400
    const val LONG_STRONG_DEFENSE_TICKS = 4800

    /** (0.1.4, owner 12-18) Lingering Marine Defense, set by the owner: I 1:00, long I 2:00, II 0:30, long II 1:00. */
    private const val LINGER_DEFENSE_TICKS = 1200
    private const val LINGER_LONG_DEFENSE_TICKS = 2400
    private const val LINGER_STRONG_DEFENSE_TICKS = 600
    private const val LINGER_LONG_STRONG_DEFENSE_TICKS = 1200

    /** (0.1.4, owner 12-18) How many fewer of her blocks each cannonball hit breaks under Cannon Resistance I and II. */
    @JvmStatic
    fun defenseSpare(amplifier: Int): Int = if (amplifier >= 1) 6 else 4

    /**
     * (0.1.4) What a ship potion does to the ship it lands on. [key] names it (potion.vs_eureka.<key>, and its .desc
     * line). [color] is the potion's, ARGB: CSS coral for fire resistance, CSS lightskyblue ("meltwater") for thawing,
     * (owner 12-18) a turtle-scute green for cannon resistance. Ordinals are sent to the client (MarineClouds): append only.
     */
    enum class MarineEffect(val key: String, val color: Int) {
        /** Her blocks can't catch fire or burn, and fire already on her goes out. See ShipMarine.fireProof. */
        FIRE_RESISTANCE("ship_fire_resistance", 0xFFFF7F50.toInt()),

        /** Ice within 6 blocks of her hull melts, and none forms inside her influence border. See ShipMarine. */
        THAWING("ship_thawing", 0xFF87CEFA.toInt()),

        /** (0.1.4) Each cannonball hit on her breaks 4 (level II: 6) fewer of her blocks. See ShipMarine.cannonSpare. */
        CANNON_RESISTANCE("ship_cannon_resistance", 0xFF52A83C.toInt());

        /** "Ship Fire Resistance" / "Ship Thawing" / "Ship Cannon Resistance". */
        fun title(): MutableComponent = Component.translatable("potion.vs_eureka.$key")

        /** What it does, in one line; cannon resistance names its blocks for [amplifier]. */
        fun description(amplifier: Int = 0): MutableComponent =
            if (this == CANNON_RESISTANCE) Component.translatable("potion.vs_eureka.$key.desc", defenseSpare(amplifier))
            else Component.translatable("potion.vs_eureka.$key.desc")
    }

    /** (0.1.4) One dose of a ship potion: its [effect], for [ticks], at [amplifier] (0 = I; only cannon resistance has II). */
    class MarineDose(val effect: MarineEffect, val ticks: Int, val amplifier: Int = 0) {
        /** Its effect's name, with vanilla's "II" after it at level II. */
        fun title(): MutableComponent = levelled(effect, amplifier)
    }

    /** [effect]'s name, with vanilla's potency numeral after it above level I. */
    fun levelled(effect: MarineEffect, amplifier: Int): MutableComponent =
        if (amplifier <= 0) effect.title()
        else Component.translatable("potion.withAmplifier", effect.title(), Component.translatable("potion.potency.$amplifier"))

    /**
     * (0.1.4, owner 12-18) [dose] as a lingering potion gives it: Marine Defense gets the owner's lingering times (I 1:00,
     * long I 2:00, II 0:30, long II 1:00: vanilla's quarter, rounded up to clean values); thawing and fire resistance keep
     * their full time.
     */
    @JvmStatic
    fun lingered(dose: MarineDose): MarineDose {
        if (dose.effect != MarineEffect.CANNON_RESISTANCE) return dose
        val ticks = when {
            dose.amplifier >= 1 && dose.ticks >= LONG_STRONG_DEFENSE_TICKS -> LINGER_LONG_STRONG_DEFENSE_TICKS
            dose.amplifier >= 1 -> LINGER_STRONG_DEFENSE_TICKS
            dose.ticks >= LONG_MARINE_TICKS -> LINGER_LONG_DEFENSE_TICKS
            else -> LINGER_DEFENSE_TICKS
        }
        return MarineDose(dose.effect, ticks, dose.amplifier)
    }

    /** (0.1.4) [doseOf] the potion in [stack], with the lingering cut ([lingered]) for a lingering one. */
    @JvmStatic
    fun doseOf(stack: ItemStack): MarineDose? {
        val dose = stack.get(DataComponents.POTION_CONTENTS)?.let { doseOf(it) } ?: return null
        return if (stack.`is`(Items.LINGERING_POTION)) lingered(dose) else dose
    }

    /**
     * The Marine Potion's colour, ARGB: a soft aquamarine (CSS mediumaquamarine). Water, Awkward, Mundane and Thick
     * all share one blue, because a potion with no effects has no colour of its own -- so PotionContents is taught
     * this one (MixinPotionContentsMarine), just enough to tell the Marine Potion apart.
     */
    @JvmField
    val MARINE_COLOR: Int = 0xFF66CDAA.toInt()

    /** The registered holder, which is what the brewing builder takes. */
    @JvmStatic
    fun marineHolder(): Holder<Potion> = BuiltInRegistries.POTION.wrapAsHolder(MARINE.get())

    @JvmStatic
    fun isMarine(contents: PotionContents): Boolean = contents.potion().map { it.`is`(MARINE_KEY) }.orElse(false)

    /**
     * (0.1.4) Any of Armada's potions, the Marine Potion and the ship potions alike, in any bottle: what can't be drunk
     * (MixinPotionItemMarine) and gets Armada's tooltip (MixinPotionTooltipMarine). Every potion Armada registers is one.
     */
    @JvmStatic
    fun isMarineFamily(contents: PotionContents): Boolean =
        contents.potion().flatMap { it.unwrapKey() }.map { it.identifier().namespace == EurekaMod.MOD_ID }.orElse(false)

    /** (0.1.4) [isMarineFamily] for a stack: the bottle's potion, whatever the bottle. */
    @JvmStatic
    fun isMarineFamily(stack: ItemStack): Boolean =
        stack.get(DataComponents.POTION_CONTENTS)?.let { isMarineFamily(it) } == true

    /** (0.1.4) What a ship potion does to a ship and for how long; null for the Marine Potion and any other potion. */
    @JvmStatic
    fun doseOf(contents: PotionContents): MarineDose? {
        val potion = contents.potion()
        return when {
            potion.isEmpty -> null
            potion.get().`is`(FIRE_RESISTANCE_KEY) -> MarineDose(MarineEffect.FIRE_RESISTANCE, MARINE_TICKS)
            potion.get().`is`(LONG_FIRE_RESISTANCE_KEY) -> MarineDose(MarineEffect.FIRE_RESISTANCE, LONG_MARINE_TICKS)
            potion.get().`is`(THAWING_KEY) -> MarineDose(MarineEffect.THAWING, MARINE_TICKS)
            potion.get().`is`(LONG_THAWING_KEY) -> MarineDose(MarineEffect.THAWING, LONG_MARINE_TICKS)
            potion.get().`is`(DEFENSE_KEY) -> MarineDose(MarineEffect.CANNON_RESISTANCE, MARINE_TICKS)
            potion.get().`is`(LONG_DEFENSE_KEY) -> MarineDose(MarineEffect.CANNON_RESISTANCE, LONG_MARINE_TICKS)
            potion.get().`is`(STRONG_DEFENSE_KEY) -> MarineDose(MarineEffect.CANNON_RESISTANCE, STRONG_DEFENSE_TICKS, 1)
            potion.get().`is`(LONG_STRONG_DEFENSE_KEY) ->
                MarineDose(MarineEffect.CANNON_RESISTANCE, LONG_STRONG_DEFENSE_TICKS, 1)
            else -> null
        }
    }

    /**
     * (0.1.4) The colour of one of Armada's potions, ARGB, or null for anyone else's: the Marine Potion's aquamarine, or
     * the ship potion's own ([MarineEffect.color]). See MixinPotionContentsMarine.
     */
    @JvmStatic
    fun colorOf(contents: PotionContents): Int? {
        if (isMarine(contents)) return MARINE_COLOR
        return doseOf(contents)?.effect?.color
    }

    /** (0.1.4) [colorOf] the bare potion. */
    @JvmStatic
    fun colorOf(potion: Holder<Potion>): Int? = colorOf(PotionContents(potion))

    /**
     * (0.1.4) The tooltip of any of Armada's potions, in place of vanilla's (MixinPotionTooltipMarine), which would only
     * say "No Effects": what a ship potion does to a ship and for how long, in the blue and grey of vanilla's effect
     * lines, then how it is used. A lingering one lasts its full time, unlike vanilla's quarter -- but for Marine
     * Defense, which takes the quarter ([lingered]), and shows its level. [tickRate] is the tooltip context's, as
     * vanilla's durations use. (1.21.11) Lines go to a [Consumer], the shape of PotionContents.addToTooltip, which is
     * where a potion's tooltip is written on this version.
     */
    @JvmStatic
    fun appendShipTooltip(stack: ItemStack, tickRate: Float, tooltip: Consumer<Component>) {
        val contents = stack.get(DataComponents.POTION_CONTENTS) ?: return
        val drinkable = stack.`is`(Items.POTION)
        val dose = doseOf(stack)
        if (dose == null) {
            tooltip.accept(Component.translatable("potion.vs_eureka.marine.base").withStyle(ChatFormatting.GRAY))
            if (drinkable) {
                tooltip.accept(Component.translatable("potion.vs_eureka.marine.no_drink").withStyle(ChatFormatting.DARK_GRAY))
            }
            return
        }
        val duration = StringUtil.formatTickDuration(dose.ticks, tickRate)
        tooltip.accept(Component.translatable("potion.withDuration", dose.title(), duration).withStyle(ChatFormatting.BLUE))
        tooltip.accept(dose.effect.description(dose.amplifier).withStyle(ChatFormatting.GRAY))
        // (0.1.4) A lingering one says what its cloud does (ShipMarine / MarineClouds).
        val usage = when {
            drinkable -> "potion.vs_eureka.marine.pour"
            stack.`is`(Items.LINGERING_POTION) -> "potion.vs_eureka.marine.linger"
            else -> "potion.vs_eureka.marine.throw"
        }
        tooltip.accept(Component.translatable(usage).withStyle(ChatFormatting.DARK_GRAY))
    }

    /** (0.1.4) The registered holders, for the brewing builder in EurekaModFabric. */
    @JvmStatic
    fun fireResistanceHolder(long: Boolean): Holder<Potion> =
        BuiltInRegistries.POTION.wrapAsHolder((if (long) LONG_MARINE_FIRE_RESISTANCE else MARINE_FIRE_RESISTANCE).get())

    @JvmStatic
    fun thawingHolder(long: Boolean): Holder<Potion> =
        BuiltInRegistries.POTION.wrapAsHolder((if (long) LONG_MARINE_THAWING else MARINE_THAWING).get())

    /** (0.1.4) Marine Defense's four: [long] with Redstone, [strong] (level II) with Glowstone. */
    @JvmStatic
    fun defenseHolder(long: Boolean, strong: Boolean): Holder<Potion> = BuiltInRegistries.POTION.wrapAsHolder(
        when {
            long && strong -> LONG_STRONG_MARINE_DEFENSE
            strong -> STRONG_MARINE_DEFENSE
            long -> LONG_MARINE_DEFENSE
            else -> MARINE_DEFENSE
        }.get()
    )

    /** A Nautilus Shell over a Marine Potion: the drinkable kind only, not a splash or lingering one. */
    @JvmStatic
    fun makesShipBottle(potion: ItemStack, ingredient: ItemStack): Boolean =
        ingredient.`is`(Items.NAUTILUS_SHELL) && potion.`is`(Items.POTION) &&
            potion.get(DataComponents.POTION_CONTENTS)?.let { isMarine(it) } == true

    /** What may go in the brewing stand's top slot on the Ship Bottle's account. */
    @JvmStatic
    fun isShipBottleIngredient(stack: ItemStack): Boolean = stack.`is`(Items.NAUTILUS_SHELL)

    /** An empty Ship Bottle, as the crafting recipe used to make. */
    @JvmStatic
    fun shipBottle(): ItemStack = ItemStack(EurekaItems.SHIP_BOTTLE.get())

    /**
     * (0.1.4) The Splash Ship Bottle's brews, the two ways vanilla makes any splash potion: Gunpowder over a Ship Bottle
     * (powder after the brew), or a Nautilus Shell over a Marine Splash Potion (powder before it). A marked Ship Bottle
     * brews too and comes out unmarked -- a splash bottle has no use for a mark. A Bottled Ship is another item and
     * never brews.
     */
    @JvmStatic
    fun makesSplashShipBottle(potion: ItemStack, ingredient: ItemStack): Boolean =
        (ingredient.`is`(Items.GUNPOWDER) && potion.`is`(EurekaItems.SHIP_BOTTLE.get())) ||
            (ingredient.`is`(Items.NAUTILUS_SHELL) && potion.`is`(Items.SPLASH_POTION) &&
                potion.get(DataComponents.POTION_CONTENTS)?.let { isMarine(it) } == true)

    /**
     * (0.1.4) [count] empty Splash Ship Bottles: as many as the Ship Bottles brewed. A brewing stand's own slot holds one,
     * but a transfer mod can fill a slot through the hopper rule with a whole stack, and the brew must not eat the rest.
     */
    @JvmStatic
    fun splashShipBottle(count: Int): ItemStack = ItemStack(EurekaItems.SPLASH_SHIP_BOTTLE.get(), count.coerceAtLeast(1))

    /**
     * (0.1.4) What a brewing stand's bottle slots take on top of vanilla's potions and glass bottles: a Ship Bottle,
     * so one from the inventory -- by hand, shift-click or hopper -- can be brewed into a Splash Ship Bottle, not only
     * one still standing in the stand from its own brew.
     */
    @JvmStatic
    fun fitsBottleSlot(stack: ItemStack): Boolean = stack.`is`(EurekaItems.SHIP_BOTTLE.get())

    fun register() {
        POTIONS.applyAll()
        MOB_EFFECTS.applyAll()
    }
}
