package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.EurekaPotions;

/**
 * (0.1.4, 1.20.1 only) Lets a shift-clicked stack of Ship Bottles reach a brewing stand's bottle slots, as on 1.21.1.
 *
 * <p>1.20.1's {@code BrewingStandMenu.quickMoveStack} sends a stack to the bottle slots only when
 * {@code PotionSlot.mayPlaceItem(stack) && stack.getCount() == 1} (javap, offsets 165-189). Potions never stack, so
 * vanilla never needed more, but Ship Bottles stack to shipBottleStackSize. 1.21.1 has no count test.
 *
 * <p>Two wraps. The first answers 1 for a Ship Bottle at that count test (the method's first getCount call, offset
 * 173; the other two, at 297 and 301, are vanilla's end-of-move checks). The second replaces the move that follows
 * (moveItemStackTo(stack, 0, 3, false), the fifth moveItemStackTo call, offset 186) for a Ship Bottle: 1.20.1's merge
 * pass caps at the item's own max stack size, not the slot's 1, so it would pile up to a whole stack onto a bottle slot
 * that already holds one. Instead one bottle goes into the first empty bottle slot that takes it, and when every
 * bottle slot is full nothing moves (quickMoveStack then returns EMPTY, as 1.21.1 does).
 *
 * <p>By hand and by hopper already work: MixinBrewingStandShipBottleSlot and MixinBrewingStandBlockEntityShipBottle.
 */
@Mixin(BrewingStandMenu.class)
public abstract class MixinBrewingStandMenuShipBottleShiftClick {

    @WrapOperation(
        method = "quickMoveStack",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getCount()I", ordinal = 0)
    )
    private int vs_eureka$shipBottleShiftClick(final ItemStack stack, final Operation<Integer> original) {
        return EurekaPotions.fitsBottleSlot(stack) ? 1 : original.call(stack);
    }

    @WrapOperation(
        method = "quickMoveStack",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/BrewingStandMenu;moveItemStackTo(Lnet/minecraft/world/item/ItemStack;IIZ)Z",
            ordinal = 4
        )
    )
    private boolean vs_eureka$shipBottleOneToASlot(final BrewingStandMenu menu, final ItemStack stack, final int start,
        final int end, final boolean reverse, final Operation<Boolean> original) {
        if (!EurekaPotions.fitsBottleSlot(stack)) return original.call(menu, stack, start, end, reverse);
        for (int i = start; i < end; i++) {
            final Slot slot = menu.slots.get(i);
            if (!slot.getItem().isEmpty() || !slot.mayPlace(stack)) continue;
            slot.setByPlayer(stack.split(1));
            slot.setChanged();
            return true;
        }
        return false;
    }
}
