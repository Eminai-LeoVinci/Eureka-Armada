package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.item.CannonballItem;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/**
 * (0.1.5) No enchanted book goes on an emerald cannonball: the enchanting table is the only way to enchant one, and its
 * limit on how many a ball holds is not one an anvil would keep to. Naming them still works.
 */
@Mixin(AnvilMenu.class)
public abstract class MixinAnvilEmeraldRounds {

    @Shadow @Final private DataSlot cost;

    @Inject(method = "createResult", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$noBooksOnRounds(final CallbackInfo ci) {
        final AnvilMenu self = (AnvilMenu) (Object) this;
        if (!RoundEnchanting.handles(self.getSlot(AnvilMenu.INPUT_SLOT).getItem())
            || !RoundEnchanting.isBook(self.getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem())) {
            return;
        }
        self.getSlot(AnvilMenu.RESULT_SLOT).set(ItemStack.EMPTY);
        this.cost.set(0);
        ci.cancel();
    }

    /**
     * 1.20.1's anvil writes "worked on 0 times before" on whatever it names. That is nothing to a player, but it makes the
     * stack a different thing from the same round a gun or a hold hands back, and the two would never stack or restock.
     */
    @Inject(method = "createResult", at = @At("TAIL"))
    private void vs_eureka$namedRoundsStackWithTheirOwn(final CallbackInfo ci) {
        final ItemStack named = ((AnvilMenu) (Object) this).getSlot(AnvilMenu.RESULT_SLOT).getItem();
        if (named.getItem() instanceof CannonballItem && named.hasTag() && named.getBaseRepairCost() == 0) {
            named.removeTagKey("RepairCost");
        }
    }
}
