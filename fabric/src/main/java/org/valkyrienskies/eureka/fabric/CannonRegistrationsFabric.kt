package org.valkyrienskies.eureka.fabric

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.InteractionResult
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.pirate.PirateFittings
import org.valkyrienskies.eureka.pirate.PirateHelm
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import org.valkyrienskies.eureka.cannon.Boarding
import org.valkyrienskies.eureka.cannon.CannonFire

/**
 * The one cannon gesture the block itself can never see: **crouching with flint and steel in hand**.
 *
 * Vanilla does not call a block's `useItemOn` at all when a crouching player has a full hand -- it goes
 * straight to using the item, which for flint and steel means setting the gun alight. A cannon is iron and oak
 * and does not burn, and a fire block on the barrel would be in the way of the next shot besides.
 *
 * So this claims that one combination and **fires the gun**, exactly as a standing click would. Flint and
 * steel means fire whatever your stance -- making it elevate instead would be a second, invisible rule keyed
 * on a crouch nobody was told about.
 *
 * Everything else passes straight through, deliberately: crouch-placing a block against a gun has to keep
 * working, so only the igniter is intercepted.
 */
object CannonRegistrationsFabric {

    fun register() {
        // (0.1.5) Nothing hurts whoever has just come over with a Boarding round, short of the void and /kill.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register { who, source, _ ->
            !Boarding.shielded(who) || source.`is`(DamageTypeTags.BYPASSES_INVULNERABILITY)
        }
        // (0.1.4) Crouch with an empty main hand opens the magazine -- an empty hand standing mans the gun. Vanilla skips a
        // block's own crouch handling whenever EITHER hand holds something, so a torch in the off-hand would lock every
        // magazine; this catches it first. SUCCESS on both sides, so the off-hand item is not used as well.
        UseBlockCallback.EVENT.register { player, level, hand, hit ->
            if (hand != InteractionHand.MAIN_HAND || !player.isSecondaryUseActive) return@register InteractionResult.PASS
            if (!player.mainHandItem.isEmpty || player.isSpectator) return@register InteractionResult.PASS
            // Flint in the off-hand still fires the gun when crouching, on the off-hand pass below.
            if (CannonFire.isIgniter(player.offhandItem.item)) return@register InteractionResult.PASS
            val state = level.getBlockState(hit.blockPos)
            if (state.block !is CannonBlock) return@register InteractionResult.PASS
            if (level.isClientSide) return@register InteractionResult.SUCCESS
            if (PirateHelm.aboardPirateShip(level, hit.blockPos)) {
                PirateHelm.denyGuns(player)
                return@register InteractionResult.SUCCESS
            }
            val facing = state.getValue(HORIZONTAL_FACING)
            val rear = hit.blockPos.relative(facing.opposite, state.getValue(EurekaProperties.CANNON_PART).ordinal)
            val magazine = level.getBlockEntity(rear) as? CannonBlockEntity ?: return@register InteractionResult.SUCCESS
            PirateFittings.ration(magazine, level.random)
            player.openMenu(magazine)
            InteractionResult.SUCCESS
        }
        UseBlockCallback.EVENT.register { player, level, hand, hit ->
            if (level.isClientSide) return@register InteractionResult.PASS
            if (!player.isSecondaryUseActive) return@register InteractionResult.PASS

            val stack = player.getItemInHand(hand)
            if (!CannonFire.isIgniter(stack.item)) return@register InteractionResult.PASS
            if (level.getBlockState(hit.blockPos).block !is CannonBlock) return@register InteractionResult.PASS

            val serverLevel = level as? ServerLevel ?: return@register InteractionResult.PASS
            CannonFire.strike(serverLevel, hit.blockPos, player as? ServerPlayer, stack, hand)

            // Claimed either way, so the flint never gets its turn and no fire is placed on the gun.
            InteractionResult.SUCCESS
        }
    }
}
