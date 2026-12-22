package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.item.RoundEnchanting;
import org.valkyrienskies.eureka.item.RoundEnchants;

/**
 * (0.1.5) Emerald cannonballs at an enchanting table: a whole stack at once, one enchantment for one level, and back in
 * again for another. The rules and their reasons are in {@link RoundEnchanting}.
 *
 * <p>Vanilla's own path is unusable for them on three counts -- it takes one item, it refuses anything already
 * enchanted, and it charges 1 to 3 levels -- so each method is answered here for emerald rounds and left alone for
 * everything else.
 */
@Mixin(EnchantmentMenu.class)
public abstract class MixinEnchantmentMenu extends AbstractContainerMenu {

    @Shadow @Final private Container enchantSlots;
    @Shadow @Final private ContainerLevelAccess access;
    @Shadow @Final private RandomSource random;
    @Shadow @Final private DataSlot enchantmentSeed;
    @Shadow @Final public int[] costs;
    @Shadow @Final public int[] enchantClue;
    @Shadow @Final public int[] levelClue;

    protected MixinEnchantmentMenu(final MenuType<?> type, final int id) {
        super(type, id);
    }

    /** The item slot is the first one added. */
    @ModifyArg(
        method = "<init>(ILnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/inventory/ContainerLevelAccess;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/EnchantmentMenu;addSlot"
                + "(Lnet/minecraft/world/inventory/Slot;)Lnet/minecraft/world/inventory/Slot;",
            ordinal = 0
        )
    )
    private Slot vs_eureka$roomForAStackOfRounds(final Slot slot) {
        return new RoundEnchanting.TableSlot(slot.container, slot.getContainerSlot(), slot.x, slot.y);
    }

    @Inject(method = "slotsChanged", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$offerForRounds(final Container container, final CallbackInfo ci) {
        if (container != this.enchantSlots) {
            return;
        }
        final ItemStack round = container.getItem(0);
        if (!RoundEnchanting.handles(round)) {
            return;
        }
        ci.cancel();
        for (int i = 0; i < 3; i++) {
            this.enchantClue[i] = -1;
            this.levelClue[i] = -1;
        }
        if (!RoundEnchanting.canTake(round)) {
            for (int i = 0; i < 3; i++) {
                this.costs[i] = 0;
            }
            return;
        }
        this.access.execute((level, pos) -> {
            RoundEnchanting.offer(level, pos, round, this.random, this.enchantmentSeed.get(), this.costs);
            this.broadcastChanges();
        });
    }

    @Inject(method = "clickMenuButton", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$enchantRounds(final Player player, final int row,
        final CallbackInfoReturnable<Boolean> cir) {

        if (row < 0 || row >= this.costs.length) {
            return;
        }
        final ItemStack round = this.enchantSlots.getItem(0);
        if (!RoundEnchanting.handles(round)) {
            return;
        }
        final ItemStack lapis = this.enchantSlots.getItem(1);
        final int needed = row + 1;
        final boolean free = player.getAbilities().instabuild;
        // The row's level is what it takes to press it; one level is what it takes away.
        if (this.costs[row] <= 0 || !RoundEnchanting.canTake(round)
            || !free && (lapis.getCount() < needed || player.experienceLevel < Math.max(1, this.costs[row]))) {
            cir.setReturnValue(false);
            return;
        }
        this.access.execute((level, pos) -> {
            final EnchantmentInstance got = RoundEnchanting.pick(round, this.random,
                this.enchantmentSeed.get(), row, this.costs[row]);
            if (got == null) {
                return;
            }
            player.onEnchantmentPerformed(round, 1);
            round.enchant(got.enchantment, got.level);
            RoundEnchants.tidy(round);
            if (!free) {
                lapis.shrink(needed);
            }
            if (lapis.isEmpty()) {
                this.enchantSlots.setItem(1, ItemStack.EMPTY);
            }
            player.awardStat(Stats.ENCHANT_ITEM);
            if (player instanceof ServerPlayer serverPlayer) {
                CriteriaTriggers.ENCHANTED_ITEM.trigger(serverPlayer, round, 1);
            }
            this.enchantSlots.setChanged();
            this.enchantmentSeed.set(player.getEnchantmentSeed());
            this.slotsChanged(this.enchantSlots);
            level.playSound(null, pos, SoundEvents.ENCHANTMENT_TABLE_USE, SoundSource.BLOCKS, 1.0F,
                level.random.nextFloat() * 0.1F + 0.9F);
        });
        cir.setReturnValue(true);
    }

    /** Shift-click carries one item in; for rounds it carries the stack. */
    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void vs_eureka$carryTheStackIn(final Player player, final int index,
        final CallbackInfoReturnable<ItemStack> cir) {

        if (index < 2 || index >= this.slots.size()) {
            return;
        }
        final Slot slot = this.slots.get(index);
        final ItemStack stack = slot.getItem();
        if (!RoundEnchanting.handles(stack)) {
            return;
        }
        final ItemStack before = stack.copy();
        // 1.20.1: moveItemStackTo asks the slot what it holds of anything, which is one; safeInsert asks what it holds of this.
        this.slots.get(0).safeInsert(stack);
        if (stack.getCount() == before.getCount()) {
            cir.setReturnValue(ItemStack.EMPTY);
            return;
        }
        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        slot.onTake(player, stack);
        cir.setReturnValue(before);
    }
}
