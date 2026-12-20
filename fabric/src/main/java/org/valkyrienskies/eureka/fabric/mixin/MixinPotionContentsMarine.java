package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.core.Holder;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * Gives the Marine Potion its aquamarine. A potion's colour comes from its effects, and a base potion has none, so
 * it would wear the same blue as water and Awkward. The item tint and the splash cloud read getColor(), and a
 * custom colour on the stack still wins. getColor(Holder) is the same question asked of the bare potion.
 *
 * <p>(0.1.4) The ship potions have no mob effects either, so each gets its own colour the same way
 * ({@link EurekaPotions#colorOf}): coral for Marine Fire Resistance, light sky blue for the Marine Thawing Potion.
 */
@Mixin(PotionContents.class)
public abstract class MixinPotionContentsMarine {

    @Inject(method = "getColor()I", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$marineColor(CallbackInfoReturnable<Integer> cir) {
        PotionContents self = (PotionContents) (Object) this;
        if (self.customColor().isPresent()) return;
        final Integer color = EurekaPotions.colorOf(self);
        if (color != null) cir.setReturnValue(color);
    }

    @Inject(method = "getColor(Lnet/minecraft/core/Holder;)I", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$marinePotionColor(Holder<Potion> potion, CallbackInfoReturnable<Integer> cir) {
        final Integer color = EurekaPotions.colorOf(potion);
        if (color != null) cir.setReturnValue(color);
    }
}
