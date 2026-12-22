package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.world.Container;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/**
 * (0.1.5) A grindstone does nothing for an emerald cannonball. A bad enchantment is the other side of the gamble, so it is
 * not ground off again; and a grindstone pays experience by what an enchantment asked for, not by the one level it cost.
 */
@Mixin(GrindstoneMenu.class)
public abstract class MixinGrindstoneEmeraldRounds {

    @Shadow @Final private Container resultSlots;
    @Shadow @Final Container repairSlots;

    @Inject(method = "createResult", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$roundsKeepTheirs(final CallbackInfo ci) {
        if (RoundEnchanting.handles(this.repairSlots.getItem(0)) || RoundEnchanting.handles(this.repairSlots.getItem(1))) {
            this.resultSlots.setItem(0, ItemStack.EMPTY);
            ((GrindstoneMenu) (Object) this).broadcastChanges();
            ci.cancel();
        }
    }
}
