package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.valkyrienskies.eureka.ship.BreakCause;

/**
 * Marks a player's own block break, so hull damage can tell it from a cannonball. See {@link BreakCause}.
 *
 * <p>{@code destroyBlock} is the single place a player breaks a block, survival and creative alike. Wrapped as a
 * whole, with the mark taken off in a finally, so an exception thrown by some other mod's break hook can never
 * leave the game thread marked and hand a cannonball's damage to a player.
 */
@Mixin(ServerPlayerGameMode.class)
public class MixinPlayerBreakCause {

    @Shadow
    @Final
    protected ServerPlayer player;

    @WrapMethod(method = "destroyBlock")
    private boolean vs_eureka$markPlayerBreak(final BlockPos pos, final Operation<Boolean> original) {
        final ServerPlayer previous = BreakCause.enter(player);
        try {
            return original.call(pos);
        } finally {
            BreakCause.exit(previous);
        }
    }

    /**
     * (0.1.4) A right-click on a block is the player's own hands too: the last bite of a cake, a TNT block lit and taken
     * away, a block another mod removes on use. Anything hostile it sets off (an explosion) carries its own mark, which
     * hull damage reads first.
     */
    @WrapMethod(method = "useItemOn")
    private InteractionResult vs_eureka$markPlayerUse(final ServerPlayer user, final Level level, final ItemStack stack,
        final InteractionHand hand, final BlockHitResult hit, final Operation<InteractionResult> original) {
        final ServerPlayer previous = BreakCause.enter(user);
        try {
            return original.call(user, level, stack, hand, hit);
        } finally {
            BreakCause.exit(previous);
        }
    }
}
