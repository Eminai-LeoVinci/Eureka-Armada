package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/** (0.1.5) The other way onto a book, "enchant randomly" loot: see {@link MixinEnchantmentHelperRounds}. */
@Mixin(EnchantRandomlyFunction.class)
public abstract class MixinEnchantRandomlyRounds {

    @ModifyExpressionValue(
        method = "run",
        at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;toList()Ljava/util/List;", remap = false)
    )
    private List<Holder<Enchantment>> vs_eureka$roundsOnlyOnRounds(final List<Holder<Enchantment>> from,
        @Local(argsOnly = true) final ItemStack stack) {
        return RoundEnchanting.notOnBooks(stack, from);
    }
}
