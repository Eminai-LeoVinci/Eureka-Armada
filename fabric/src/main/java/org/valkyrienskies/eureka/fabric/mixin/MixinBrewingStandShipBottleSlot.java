package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * (0.1.4) Lets a Ship Bottle into a brewing stand's bottle slots by hand, so it can be brewed with Gunpowder into a
 * Splash Ship Bottle (EurekaPotions.makesSplashShipBottle).
 *
 * <p>Vanilla's bottle slot takes only potions and glass bottles, and asks this one static check both for a click and
 * for a shift-click ({@code BrewingStandMenu.quickMoveStack} calls it too), so one injection covers both. Before this,
 * the only Ship Bottle that could take the Gunpowder was one still standing in the stand from its own brew. The slot
 * still holds one bottle. Hoppers ask the stand itself: MixinBrewingStandBlockEntityShipBottle.
 *
 * <p>{@code PotionSlot} is package-private, hence the string target.
 */
@Mixin(targets = "net.minecraft.world.inventory.BrewingStandMenu$PotionSlot")
public abstract class MixinBrewingStandShipBottleSlot {

    @Inject(method = "mayPlaceItem", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$shipBottleFits(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (EurekaPotions.fitsBottleSlot(stack)) cir.setReturnValue(true);
    }
}
