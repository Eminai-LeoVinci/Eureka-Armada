package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * (0.1.4) The hopper half of MixinBrewingStandShipBottleSlot: a hopper at the side of a brewing stand may feed a Ship
 * Bottle into an empty bottle slot, as it feeds a potion, so a Gunpowder brew into Splash Ship Bottles can run
 * unattended. Slots 0 to 2 are the bottle slots; the ingredient (3) and fuel (4) slots are left to vanilla.
 */
@Mixin(BrewingStandBlockEntity.class)
public abstract class MixinBrewingStandBlockEntityShipBottle {

    @Inject(method = "canPlaceItem", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$shipBottleFits(int slot, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (slot >= 0 && slot < 3 && EurekaPotions.fitsBottleSlot(stack)
            && ((Container) (Object) this).getItem(slot).isEmpty()) {
            cir.setReturnValue(true);
        }
    }
}
