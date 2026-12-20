package org.valkyrienskies.eureka.fabric.mixin;

import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.LingeringPotionItem;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * (0.1.4) Armada's potions say what they do to a ship, in place of vanilla's "No Effects" ({@link
 * EurekaPotions#appendShipTooltip}). The drinkable and splash bottles share PotionItem's tooltip; the lingering bottle
 * has its own (vanilla's quarter durations). Tipped arrows are left alone.
 *
 * <p>1.20.1: {@code appendHoverText(ItemStack, Level, List, TooltipFlag)}, declared on both PotionItem and
 * LingeringPotionItem (javap, merged 1.20.1); no tick rate to pass (EurekaPotions formats 20 ticks a second).
 */
@Mixin({PotionItem.class, LingeringPotionItem.class})
public abstract class MixinPotionTooltipMarine {

    @Inject(
        method = "appendHoverText(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Ljava/util/List;Lnet/minecraft/world/item/TooltipFlag;)V",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$shipTooltip(final ItemStack stack, final Level level, final List<Component> tooltip,
        final TooltipFlag flag, final CallbackInfo ci) {
        if (!EurekaPotions.isMarineFamily(stack)) return;
        EurekaPotions.appendShipTooltip(stack, tooltip);
        ci.cancel();
    }
}
