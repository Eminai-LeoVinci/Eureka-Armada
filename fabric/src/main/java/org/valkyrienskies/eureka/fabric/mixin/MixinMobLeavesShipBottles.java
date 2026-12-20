package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.bottle.ShipBottle;

/**
 * No mob picks up a Ship Bottle with a ship in it.
 *
 * <p>A bottle that comes home to a full inventory is left hanging at its thrower's feet, protected from despawning,
 * fire and the void. A zombie with an empty hand would still walk off with it, and what a mob drops later -- on
 * death, or for a better item -- is a brand-new item with none of that protection, so the ship could then despawn
 * or burn. Players and hoppers are unaffected.
 *
 * <p>Wrapped at the {@code wantsToPickUp} call inside {@code Mob.aiStep} rather than on {@code wantsToPickUp}
 * itself: every mob's pickup goes through that one loop, while several (allays, piglins, foxes, villagers, dolphins)
 * override {@code wantsToPickUp} or {@code pickUpItem} without calling up.
 */
@Mixin(Mob.class)
public class MixinMobLeavesShipBottles {

    @WrapOperation(
        method = "aiStep",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;wantsToPickUp(Lnet/minecraft/world/item/ItemStack;)Z")
    )
    private boolean vs_eureka$leaveShipBottles(final Mob self, final ItemStack stack, final Operation<Boolean> original) {
        if (ShipBottle.INSTANCE.templateOf(stack) != null) {
            return false;
        }
        return original.call(self, stack);
    }
}
