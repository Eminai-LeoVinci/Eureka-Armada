package org.valkyrienskies.eureka.fabric.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import org.valkyrienskies.eureka.item.CannonballItem;

/**
 * (0.1.5) Puts an enchanted round's tooltip in the order a weapon's is in: name, enchantments, then what the item says for
 * itself. Vanilla asks the item for its lines before it writes the enchantments, and a sword has none to ask for.
 */
public final class RoundTooltip {

    private RoundTooltip() {
    }

    public static void arrange(final ItemStack stack, final Item.TooltipContext context, final TooltipFlag flag,
        final List<Component> lines) {

        if (!(stack.getItem() instanceof CannonballItem) || !stack.isEnchanted()) {
            return;
        }
        final List<Component> enchantments = new ArrayList<>();
        stack.getEnchantments().addToTooltip(context, enchantments::add, flag, stack);
        final List<Component> own = new ArrayList<>();
        stack.getItem().appendHoverText(stack, context,
            stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT), own::add, flag);
        if (enchantments.isEmpty() || own.isEmpty()) {
            return;
        }
        final int first = lines.indexOf(own.get(0));
        // Only when they are where vanilla puts them; anything else has been arranged by somebody already.
        if (first < 0 || first + own.size() > lines.size() || !lines.subList(first, first + own.size()).equals(own)) {
            return;
        }
        if (lines.lastIndexOf(enchantments.get(enchantments.size() - 1)) < first) {
            return;
        }
        lines.subList(first, first + own.size()).clear();
        lines.addAll(lines.lastIndexOf(enchantments.get(enchantments.size() - 1)) + 1, own);
    }
}
