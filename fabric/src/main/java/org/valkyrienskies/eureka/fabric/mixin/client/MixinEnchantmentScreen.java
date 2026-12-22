package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.item.RoundEnchanting;

/**
 * (0.1.5) The enchanting screen for emerald cannonballs: every row says it costs one level, because it does, and hovering
 * one says what is being gambled instead of giving vanilla's hint (which is not sent for them, see RoundEnchanting).
 */
@Mixin(EnchantmentScreen.class)
public abstract class MixinEnchantmentScreen extends AbstractContainerScreen<EnchantmentMenu> {

    protected MixinEnchantmentScreen(final EnchantmentMenu menu, final Inventory inventory, final Component title) {
        super(menu, inventory, title);
    }

    /** The orbs beside the rows are numbered 1 to 3 for the levels each takes. */
    @WrapOperation(
        method = "renderBg",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite"
                + "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V"
        )
    )
    private void vs_eureka$everyRowCostsOne(final GuiGraphics graphics, final RenderPipeline pipeline,
        final Identifier sprite, final int x, final int y, final int width, final int height,
        final Operation<Void> blitSprite) {

        Identifier shown = sprite;
        if (sprite.getPath().startsWith("container/enchanting_table/level_")
            && RoundEnchanting.handles(this.menu.getSlot(0).getItem())) {
            shown = Identifier.withDefaultNamespace("container/enchanting_table/level_1"
                + (sprite.getPath().endsWith("_disabled") ? "_disabled" : ""));
        }
        blitSprite.call(graphics, pipeline, shown, x, y, width, height);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void vs_eureka$sayWhatIsGambled(final GuiGraphics graphics, final int mouseX, final int mouseY,
        final float partial, final CallbackInfo ci) {

        final ItemStack rounds = this.menu.getSlot(0).getItem();
        final Player player = this.minecraft == null ? null : this.minecraft.player;
        if (player == null || !RoundEnchanting.handles(rounds)) {
            return;
        }
        for (int row = 0; row < 3; row++) {
            final int asks = this.menu.costs[row];
            if (asks <= 0 || !this.isHovering(60, 14 + 19 * row, 108, 17, mouseX, mouseY)) {
                continue;
            }
            final List<Component> lines = new ArrayList<>();
            lines.add(Component.translatable("container.vs_eureka.enchant.gamble").withStyle(ChatFormatting.WHITE));
            if (rounds.getCount() > 1) {
                lines.add(Component.translatable("container.vs_eureka.enchant.gamble_stack", rounds.getCount())
                    .withStyle(ChatFormatting.GRAY));
            }
            if (!player.getAbilities().instabuild) {
                lines.add(CommonComponents.EMPTY);
                if (player.experienceLevel < asks) {
                    lines.add(Component.translatable("container.enchant.level.requirement", asks)
                        .withStyle(ChatFormatting.RED));
                } else {
                    final int lapis = row + 1;
                    lines.add((lapis == 1 ? Component.translatable("container.enchant.lapis.one")
                        : Component.translatable("container.enchant.lapis.many", lapis))
                        .withStyle(this.menu.getGoldCount() >= lapis ? ChatFormatting.GRAY : ChatFormatting.RED));
                    lines.add(Component.translatable("container.enchant.level.one").withStyle(ChatFormatting.GRAY));
                }
            }
            graphics.setComponentTooltipForNextFrame(this.font, lines, mouseX, mouseY);
            return;
        }
    }
}
