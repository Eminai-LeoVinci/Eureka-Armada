package org.valkyrienskies.eureka.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionBrewing;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * The Ship Bottle's brew: a Marine Potion under a Nautilus Shell. Vanilla brewing only turns a potion into another
 * potion, or moves a potion into another kind of bottle, so this one is answered before vanilla looks.
 *
 * The brewing stand asks three things of every brew, and these are all it needs: is this an ingredient (which is
 * also what lets the shell into the top slot, by hand or by hopper), does it brew with this bottle, and into what.
 *
 * (0.1.4) And the Splash Ship Bottle's: Gunpowder under a Ship Bottle, or a Nautilus Shell under a Marine Splash
 * Potion (EurekaPotions.makesSplashShipBottle). Gunpowder is already one of vanilla's ingredients, so isIngredient
 * needs nothing new.
 */
@Mixin(PotionBrewing.class)
public abstract class MixinPotionBrewingShipBottle {

    @Inject(method = "isIngredient", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$shellIsIngredient(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (EurekaPotions.isShipBottleIngredient(stack)) cir.setReturnValue(true);
    }

    @Inject(method = "hasMix", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$marineMakesShipBottle(ItemStack potion, ItemStack ingredient,
                                                 CallbackInfoReturnable<Boolean> cir) {
        if (EurekaPotions.makesShipBottle(potion, ingredient)
            || EurekaPotions.makesSplashShipBottle(potion, ingredient)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "mix", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$brewShipBottle(ItemStack ingredient, ItemStack potion,
                                          CallbackInfoReturnable<ItemStack> cir) {
        if (EurekaPotions.makesShipBottle(potion, ingredient)) {
            cir.setReturnValue(EurekaPotions.shipBottle());
        } else if (EurekaPotions.makesSplashShipBottle(potion, ingredient)) {
            cir.setReturnValue(EurekaPotions.splashShipBottle(potion.getCount()));
        }
    }
}
