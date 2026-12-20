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
 * for a shift-click ({@code BrewingStandMenu.quickMoveStack} calls it too), so on 1.21.1 one injection covers both
 * (1.20.1: see the last paragraph). Before this,
 * the only Ship Bottle that could take the Gunpowder was one still standing in the stand from its own brew. The slot
 * still holds one bottle. Hoppers ask the stand itself: MixinBrewingStandBlockEntityShipBottle.
 *
 * <p>{@code PotionSlot} is package-private on 1.21.1, hence the string target; on 1.20.1 it is public (the annotation
 * processor says so, harmlessly) and the same string resolves (refmap: class_1708$class_1711.method_7631, static
 * mayPlaceItem(ItemStack)Z, javap). On 1.20.1 this alone covers only a click: quickMoveStack calls it too, but there
 * it also wants {@code stack.getCount() == 1} (javap, offset 173), so a stacked Ship Bottle would never shift-click in.
 * MixinBrewingStandMenuShipBottleShiftClick lifts that test and moves one bottle per shift-click, as 1.21.1 does.
 */
@Mixin(targets = "net.minecraft.world.inventory.BrewingStandMenu$PotionSlot")
public abstract class MixinBrewingStandShipBottleSlot {

    @Inject(method = "mayPlaceItem", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$shipBottleFits(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (EurekaPotions.fitsBottleSlot(stack)) cir.setReturnValue(true);
    }
}
