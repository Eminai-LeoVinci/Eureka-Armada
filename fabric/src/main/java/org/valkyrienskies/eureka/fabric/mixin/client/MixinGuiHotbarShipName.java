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
import net.minecraft.util.ARGB;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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
 * 1.21.11: renderSelectedItemName draws through exactly one drawStringWithBackdrop, which returns void here (Operation
 * of Void; 1.21.1's returns the width), and the colour helper is ARGB (1.21.1's FastColor.ARGB32); javap. 1.20.1 has no
 * drawStringWithBackdrop at all and does a fill and a drawString of its own, both of which that port wraps.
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
     * timing. Same item only -- any other change vanilla already catches. tick(Z)V exists too, hence the descriptor
     * (1.21.11: the private no-argument tick, called from tick(Z)V).
     */
    @Inject(method = "tick()V", at = @At("HEAD"))
    private void vs_eureka$reshowForAnotherShip(final CallbackInfo ci) {
        final LocalPlayer player = minecraft.player;
        if (player == null || lastToolHighlight.isEmpty()) return;
        final ItemStack held = player.getInventory().getSelectedItem();
        if (held.isEmpty() || !held.is(lastToolHighlight.getItem())) return;
        if (!Objects.equals(HotbarShipName.INSTANCE.nameOf(held), HotbarShipName.INSTANCE.nameOf(lastToolHighlight))) {
            lastToolHighlight = ItemStack.EMPTY;
        }
    }

    /**
     * (0.1.4) The white name one line up, then the blue ship line at vanilla's own spot (guiHeight - 59, or - 45 in
     * creative), each centred on its own. While the action bar shows ("Press Shift to dismount", a refusal), it sits just
     * above vanilla's name and the lifted line would print over it: vanilla's single line then, and the blue one appears
     * if the name is still up when the action bar goes.
     */
    @WrapOperation(
        method = "renderSelectedItemName",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawStringWithBackdrop(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIII)V"
        )
    )
    private void vs_eureka$shipNameUnder(
        final GuiGraphics graphics, final Font font, final Component name, final int x, final int y, final int width,
        final int color, final Operation<Void> original
    ) {
        final Component line = HotbarShipName.INSTANCE.lineFor(lastToolHighlight);
        if (line == null || (overlayMessageString != null && overlayMessageTime > 0)) {
            original.call(graphics, font, name, x, y, width, color);
            return;
        }
        final int top = y - HotbarShipName.PITCH;
        original.call(graphics, font, name, x, top, width, color);

        final int lineWidth = font.width(line);
        final int lineX = (graphics.guiWidth() - lineWidth) / 2;
        // Text Background "Everywhere" gives each line a backdrop, two rows above and below the text. The white line's
        // already overlaps this one's top rows, and doubling a translucent fill would leave a darker seam: fill only what
        // it does not cover -- below it, and either side where the blue line is the wider.
        final int backdrop = minecraft.options.getBackgroundColor(0.0F);
        if (backdrop != 0) {
            final int fill = ARGB.multiply(backdrop, color);
            final int seam = Math.max(y - 2, top + font.lineHeight + 2);
            final int left = lineX - 2;
            final int right = lineX + lineWidth + 2;
            graphics.fill(left, seam, right, y + font.lineHeight + 2, fill);
            if (left < x - 2) graphics.fill(left, y - 2, x - 2, seam, fill);
            if (right > x + width + 2) graphics.fill(x + width + 2, y - 2, right, seam, fill);
        }
        // Shadowed, like vanilla's own name.
        graphics.drawString(font, line, lineX, y, color);
        HotbarShipName.INSTANCE.markPair(top, y + font.lineHeight);
    }
}
