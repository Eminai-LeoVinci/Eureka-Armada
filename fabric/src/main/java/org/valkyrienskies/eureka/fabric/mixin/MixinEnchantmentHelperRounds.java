package org.valkyrienskies.eureka.fabric.mixin;

import java.util.List;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/**
 * (0.1.5) Keeps the cannonball enchantments off books. They are in none of vanilla's tags, but a loot table or a command
 * that names no enchantments draws from every one there is, and a plain book passes for any of them.
 */
@Mixin(EnchantmentHelper.class)
public abstract class MixinEnchantmentHelperRounds {

    @ModifyVariable(method = "getAvailableEnchantmentResults", at = @At("HEAD"), argsOnly = true)
    private static Stream<Holder<Enchantment>> vs_eureka$roundsOnlyOnRounds(final Stream<Holder<Enchantment>> from,
        final int power, final ItemStack stack, final Stream<Holder<Enchantment>> sameStream) {
        return RoundEnchanting.notOnBooks(stack, from);
    }
}
