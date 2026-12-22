package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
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
            || !self.getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem().has(DataComponents.STORED_ENCHANTMENTS)) {
            return;
        }
        self.getSlot(AnvilMenu.RESULT_SLOT).set(ItemStack.EMPTY);
        this.cost.set(0);
        ci.cancel();
    }
}
