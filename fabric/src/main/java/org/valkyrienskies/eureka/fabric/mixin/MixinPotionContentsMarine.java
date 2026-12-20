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
 * splash cloud), and a custom colour on the stack still wins. (1.21.11 has no static getColor(Holder): getColor()
 * reads getColorOr too, so this one hook covers what 1.21.1 hooks twice.)
 *
 * <p>(0.1.4) The ship potions have no mob effects either, so each gets its own colour the same way
 * ({@link EurekaPotions#colorOf}): coral for Marine Fire Resistance, light sky blue for the Marine Thawing Potion.
 */
@Mixin(PotionContents.class)
public abstract class MixinPotionContentsMarine {

    @Inject(method = "getColorOr", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$marineColor(int fallback, CallbackInfoReturnable<Integer> cir) {
        PotionContents self = (PotionContents) (Object) this;
        if (self.customColor().isPresent()) return;
        final Integer color = EurekaPotions.colorOf(self);
        if (color != null) cir.setReturnValue(color);
    }
}
