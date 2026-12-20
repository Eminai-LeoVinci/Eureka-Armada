package org.valkyrienskies.eureka.item

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.component.TooltipDisplay
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.Level
import org.valkyrienskies.eureka.EurekaEntities
import org.valkyrienskies.eureka.bottle.ShipBottle
import org.valkyrienskies.eureka.bottle.ThrownShipBottle
import java.util.function.Consumer

/**
 * (0.1.4) An empty Splash Ship Bottle: a Ship Bottle brewed with Gunpowder.
 *
 * The Ship Bottle's two gestures made one. There is nothing to mark -- throw it, and it takes the first ship it hits,
 * which is what makes it the bottle for a captain on an elytra, or anyone who would rather not walk aboard first.
 * Once it holds a ship it is a plain Bottled Ship ([BottledShipItem]), the very item a Ship Bottle makes, icon and all
 * (owner, 12-18).
 *
 * It flies as the same [ThrownShipBottle] every bottle flies as ([ThrownShipBottle.launchSplash]), so the capture,
 * the refusals and the way home are the ones the Ship Bottle already has. A throw that hits anything but a ship, or a
 * ship that may not be bottled, comes back empty.
 *
 * No sneak refusal, unlike [ShipBottleItem]: nothing marks with a splash bottle, so a sneaking click is never a mark
 * arriving twice and simply throws.
 */
class SplashShipBottleItem(properties: Properties) : Item(properties) {

    // Both paths throw, for the same reason as BottledShipItem: a click that happens to land on a nearby block
    // throws exactly like a click at open sky.
    override fun useOn(context: UseOnContext): InteractionResult =
        hurl(context.level, context.player, context.hand)

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResult =
        hurl(level, player, hand)

    private fun hurl(level: Level, player: Player?, hand: InteractionHand): InteractionResult {
        if (player == null) return InteractionResult.PASS
        if (level.isClientSide) return InteractionResult.SUCCESS
        val serverLevel = level as? ServerLevel ?: return InteractionResult.PASS
        val serverPlayer = player as? ServerPlayer ?: return InteractionResult.PASS
        val stack = serverPlayer.getItemInHand(hand)

        val bottle = ThrownShipBottle(EurekaEntities.THROWN_BOTTLE.get(), serverLevel)
        bottle.launchSplash(serverPlayer, stack)
        serverLevel.addFreshEntity(bottle)

        serverLevel.playSound(
            null, serverPlayer.x, serverPlayer.y, serverPlayer.z,
            SoundEvents.SPLASH_POTION_THROW, SoundSource.PLAYERS, 0.5f, 0.4f
        )

        // Spent even in creative, as every bottle is; see ShipBottle.spendOne. The one in the air comes back.
        ShipBottle.spendOne(serverPlayer, hand, stack)
        return InteractionResult.SUCCESS
    }

    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        display: TooltipDisplay,
        adder: Consumer<Component>,
        flag: TooltipFlag
    ) {
        adder.accept(
            Component.translatable("item.vs_eureka.splash_ship_bottle.hint")
                .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
        )
    }
}
