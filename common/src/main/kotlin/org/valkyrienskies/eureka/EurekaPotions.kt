package org.valkyrienskies.eureka

import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.resources.ResourceKey
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.Potion
import net.minecraft.world.item.alchemy.PotionContents
import org.valkyrienskies.eureka.registry.DeferredRegister
import org.valkyrienskies.eureka.registry.RegistrySupplier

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
 */
object EurekaPotions {
    private val POTIONS = DeferredRegister.create(EurekaMod.MOD_ID, Registries.POTION)

    // The name is the translation suffix (item.minecraft.potion.effect.<name> and its splash, lingering and
    // tipped arrow twins), namespaced so it can never meet another mod's "marine".
    val MARINE: RegistrySupplier<Potion> = POTIONS.register("marine") { Potion("vs_eureka.marine") }

    private val MARINE_KEY: ResourceKey<Potion> =
        ResourceKey.create(Registries.POTION, ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "marine"))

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
    }
}
