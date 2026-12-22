package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/**
 * (0.1.5) A grindstone does nothing for an emerald cannonball. A bad enchantment is the other side of the gamble, so it is
 * not ground off again; and a grindstone pays experience by what an enchantment asked for, not by the one level it cost.
 */
@Mixin(GrindstoneMenu.class)
public abstract class MixinGrindstoneEmeraldRounds {

    @Inject(method = "computeResult", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$roundsKeepTheirs(final ItemStack top, final ItemStack bottom,
        final CallbackInfoReturnable<ItemStack> cir) {

        if (RoundEnchanting.handles(top) || RoundEnchanting.handles(bottom)) {
            cir.setReturnValue(ItemStack.EMPTY);
        }
    }
}
