package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.item.alchemy.PotionContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * Gives the Marine Potion its aquamarine. A potion's colour comes from its effects, and a base potion has none, so
 * it would wear the same blue as water and Awkward. getColorOr is where every colour is read (the item tint, the
 * splash cloud), and a custom colour on the stack still wins.
 */
@Mixin(PotionContents.class)
public abstract class MixinPotionContentsMarine {

    @Inject(method = "getColorOr", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$marineColor(int fallback, CallbackInfoReturnable<Integer> cir) {
        PotionContents self = (PotionContents) (Object) this;
        if (self.customColor().isEmpty() && EurekaPotions.isMarine(self)) cir.setReturnValue(EurekaPotions.MARINE_COLOR);
    }
}
