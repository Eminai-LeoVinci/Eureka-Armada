package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.EurekaPotions;
import org.valkyrienskies.eureka.ship.ShipMarine;

/**
 * (0.1.4) No marine potion can be drunk, the Marine Potion included (owner, 12-18): it is poured on a ship instead, by
 * crouching and using it while touching her ({@link ShipMarine#use}).
 *
 * <p>1.21.11: drinking is the Consumable component's, started from {@code Item.use} ({@code Consumable.startConsuming})
 * and finished in {@code Item.finishUsingItem} ({@code Consumable.onConsume}); PotionItem overrides neither (javap). So
 * both hooks stand in front of Item's own methods and act only for a PotionItem holding a marine potion.
 * ThrowablePotionItem.use (splash and lingering) overrides use and never calls Item's, so throwing is untouched.
 *
 * <p>A mixin rather than Fabric's use-item event: the client sends its use packet whatever {@code use} returns, so the
 * server, which knows whether he is touching a ship, makes the decision. finishUsingItem is a safety net for anything
 * else that starts a player drinking one: it ends with the bottle untouched and nothing drunk.
 */
@Mixin(Item.class)
public abstract class MixinPotionItemMarine {

    @Inject(
        method = "use(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$pourInsteadOfDrinking(final Level level, final Player player, final InteractionHand hand,
        final CallbackInfoReturnable<InteractionResult> cir) {
        if (!((Object) this instanceof PotionItem)) return;
        final ItemStack stack = player.getItemInHand(hand);
        if (EurekaPotions.isMarineFamily(stack)) cir.setReturnValue(ShipMarine.use(level, player, hand, stack));
    }

    @Inject(
        method = "finishUsingItem(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/item/ItemStack;",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$neverDrunk(final ItemStack stack, final Level level, final LivingEntity drinker,
        final CallbackInfoReturnable<ItemStack> cir) {
        if ((Object) this instanceof PotionItem && EurekaPotions.isMarineFamily(stack)) cir.setReturnValue(stack);
    }
}
