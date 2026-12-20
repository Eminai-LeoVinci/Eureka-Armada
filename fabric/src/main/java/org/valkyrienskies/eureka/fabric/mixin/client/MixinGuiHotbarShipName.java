package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.HotbarShipName;

/**
 * (0.1.4) A Bottled Ship picked on the hotbar shows its ship's name, in the tooltip's blue, under the white "Bottled
 * Ship" that vanilla puts above the hotbar -- so a player with several bottles can tell them apart. See HotbarShipName.
 *
 * The white name goes up one line and the blue line takes its place, rather than the blue line going under it, so
 * nothing new is drawn over the hearts, armour, food or air rows. Both use vanilla's own colour, whose alpha is the
 * fade: the font keeps the passed alpha under a style colour, so the blue line fades out with the white one.
 *
 * 1.20.1: renderSelectedItemName is public and has no drawStringWithBackdrop. It draws one backdrop
 * {@code GuiGraphics.fill(IIIII)V} (options.getBackgroundColor(0), transparent unless Text Background is Everywhere,
 * and never faded) and then one {@code GuiGraphics.drawString(Font, Component, III)I}; javap -c on the merged 1.20.1 jar
 * shows each is the only such call in the method, so each is wrapped: the backdrop and the white text go up one line,
 * the blue line's backdrop and text go at vanilla's spot. Both wrappers ask the same question ({@link #vs_eureka$line}),
 * which nothing between the two calls can change.
 */
@Mixin(Gui.class)
public abstract class MixinGuiHotbarShipName {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private ItemStack lastToolHighlight;

    @Shadow
    private Component overlayMessageString;

    @Shadow
    private int overlayMessageTime;

    /**
     * (0.1.4) Vanilla restarts the name only when the picked item, or its name, differs from last tick's. Two Bottled
     * Ships are the same item called "Bottled Ship", so scrolling from one straight onto another showed nothing. When the
     * ship names differ, forget last tick's stack: vanilla's own empty-stack branch then restarts the display with its own
     * timing. Same item only -- any other change vanilla already catches. tick(Z)V exists too, hence the descriptor: on
     * 1.20.1 the private tick()V is the one that times the item name.
     */
    @Inject(method = "tick()V", at = @At("HEAD"))
    private void vs_eureka$reshowForAnotherShip(final CallbackInfo ci) {
        final LocalPlayer player = minecraft.player;
        if (player == null || lastToolHighlight.isEmpty()) return;
        final ItemStack held = player.getInventory().getSelected();
        if (held.isEmpty() || !held.is(lastToolHighlight.getItem())) return;
        if (!Objects.equals(HotbarShipName.INSTANCE.nameOf(held), HotbarShipName.INSTANCE.nameOf(lastToolHighlight))) {
            lastToolHighlight = ItemStack.EMPTY;
        }
    }

    /**
     * The blue line to draw, or null for vanilla's single line: no ship's name on the picked stack, or the action bar is
     * showing ("Press Shift to dismount", a refusal), which sits just above vanilla's name and which the lifted line would
     * print over. The blue one appears if the name is still up when the action bar goes.
     */
    @Unique
    private Component vs_eureka$line() {
        if (overlayMessageString != null && overlayMessageTime > 0) return null;
        return HotbarShipName.INSTANCE.lineFor(lastToolHighlight);
    }

    /**
     * (0.1.4) The backdrop: the white name's one line up, then whatever of the blue line's its own does not already
     * cover -- below it, and either side where the blue line is the wider -- so a translucent backdrop never doubles
     * into a darker seam. Vanilla's fill is (x - 2, y - 2) to (x + width + 2, y + 9 + 2).
     */
    @WrapOperation(
        method = "renderSelectedItemName(Lnet/minecraft/client/gui/GuiGraphics;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;fill(IIIII)V")
    )
    private void vs_eureka$shipNameBackdrop(final GuiGraphics graphics, final int x0, final int y0, final int x1,
        final int y1, final int color, final Operation<Void> original) {
        final Component line = vs_eureka$line();
        if (line == null) {
            original.call(graphics, x0, y0, x1, y1, color);
            return;
        }
        original.call(graphics, x0, y0 - HotbarShipName.PITCH, x1, y1 - HotbarShipName.PITCH, color);
        if ((color >>> 24) == 0) return;
        final Font font = minecraft.font;
        final int x = x0 + 2;
        final int y = y0 + 2;
        final int width = x1 - x0 - 4;
        final int top = y - HotbarShipName.PITCH;
        final int lineWidth = font.width(line);
        final int lineX = (graphics.guiWidth() - lineWidth) / 2;
        final int seam = Math.max(y - 2, top + font.lineHeight + 2);
        final int left = lineX - 2;
        final int right = lineX + lineWidth + 2;
        graphics.fill(left, seam, right, y + font.lineHeight + 2, color);
        if (left < x - 2) graphics.fill(left, y - 2, x - 2, seam, color);
        if (right > x + width + 2) graphics.fill(x + width + 2, y - 2, right, seam, color);
    }

    /**
     * (0.1.4) The white name one line up, then the blue ship line at vanilla's own spot (guiHeight - 59, or - 45 in
     * creative), each centred on its own, in vanilla's colour (its alpha is the fade).
     */
    @WrapOperation(
        method = "renderSelectedItemName(Lnet/minecraft/client/gui/GuiGraphics;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I"
        )
    )
    private int vs_eureka$shipNameUnder(final GuiGraphics graphics, final Font font, final Component name, final int x,
        final int y, final int color, final Operation<Integer> original) {
        final Component line = vs_eureka$line();
        if (line == null) return original.call(graphics, font, name, x, y, color);
        final int top = y - HotbarShipName.PITCH;
        final int drawn = original.call(graphics, font, name, x, top, color);
        final int lineX = (graphics.guiWidth() - font.width(line)) / 2;
        // Shadowed, like vanilla's own name.
        graphics.drawString(font, line, lineX, y, color);
        HotbarShipName.INSTANCE.markPair(top, y + font.lineHeight);
        return drawn;
    }
}
