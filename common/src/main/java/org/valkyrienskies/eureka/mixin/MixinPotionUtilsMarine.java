package org.valkyrienskies.eureka.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * Gives the Marine Potion its aquamarine. A potion's colour comes from its effects, and a base potion has none, so
 * it would wear the same blue as water and Awkward. The item tint and the splash cloud read getColor(ItemStack),
 * and a CustomPotionColor on the stack still wins. getColor(Potion) is the same question asked of the bare potion.
 */
@Mixin(PotionUtils.class)
public abstract class MixinPotionUtilsMarine {

    @Inject(method = "getColor(Lnet/minecraft/world/item/ItemStack;)I", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$marineColor(ItemStack stack, CallbackInfoReturnable<Integer> cir) {
        CompoundTag tag = stack.getTag();
        boolean custom = tag != null && tag.contains("CustomPotionColor", Tag.TAG_ANY_NUMERIC);
        if (!custom && EurekaPotions.isMarine(PotionUtils.getPotion(stack))) cir.setReturnValue(EurekaPotions.MARINE_COLOR);
    }

    @Inject(method = "getColor(Lnet/minecraft/world/item/alchemy/Potion;)I", at = @At("HEAD"), cancellable = true)
    private static void vs_eureka$marinePotionColor(Potion potion, CallbackInfoReturnable<Integer> cir) {
        if (EurekaPotions.isMarine(potion)) cir.setReturnValue(EurekaPotions.MARINE_COLOR);
    }
}
