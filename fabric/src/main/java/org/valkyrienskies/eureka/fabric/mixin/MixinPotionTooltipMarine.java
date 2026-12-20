package org.valkyrienskies.eureka.fabric.mixin;

import java.util.function.Consumer;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * (0.1.4) Armada's potions say what they do to a ship, in place of vanilla's "No Effects" ({@link
 * EurekaPotions#appendShipTooltip}). Tipped arrows are left alone.
 *
 * <p>1.21.11: a potion's lines are no longer the item's appendHoverText but its POTION_CONTENTS component's, which
 * {@code ItemStack.addDetailsToTooltip} writes through {@code ItemStack.addToTooltip(type, context, display, adder,
 * flag)}. That call is taken over here for POTION_CONTENTS on a PotionItem (the drinkable, splash and lingering
 * bottles; javap: all three extend PotionItem, the tipped arrow does not) holding a marine potion, where the component
 * itself would only know its contents and not which bottle it is in. A tooltip display that hides the component still
 * hides it: vanilla's call then runs, and writes nothing.
 */
@Mixin(ItemStack.class)
public abstract class MixinPotionTooltipMarine {

    @Inject(
        method = "addToTooltip(Lnet/minecraft/core/component/DataComponentType;Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/item/component/TooltipDisplay;Ljava/util/function/Consumer;Lnet/minecraft/world/item/TooltipFlag;)V",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$shipTooltip(final DataComponentType<?> type, final Item.TooltipContext context,
        final TooltipDisplay display, final Consumer<Component> adder, final TooltipFlag flag, final CallbackInfo ci) {
        if (type != DataComponents.POTION_CONTENTS || !display.shows(type)) return;
        final ItemStack stack = (ItemStack) (Object) this;
        if (!(stack.getItem() instanceof PotionItem) || !EurekaPotions.isMarineFamily(stack)) return;
        EurekaPotions.appendShipTooltip(stack, context.tickRate(), adder);
        ci.cancel();
    }
}
