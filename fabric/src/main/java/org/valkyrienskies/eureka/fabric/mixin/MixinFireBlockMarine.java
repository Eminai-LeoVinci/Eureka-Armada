package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.eureka.ship.ShipMarine;

/**
 * (0.1.4) A ship under Marine Fire Resistance doesn't burn ({@link ShipMarine#fireProofShip}): her blocks can't catch
 * fire, fire next to her can't burn them, and fire on her goes out. A hearth stays lit ({@link ShipMarine#hearth}).
 *
 * <ul>
 *   <li>onPlace, at the tail (after FireBlock's own body and VS2's head): fire set on one of her blocks goes straight
 *       out, however it got there -- spread from her own fire or, through VS2, from a world fire, an incendiary round,
 *       lava, flint and steel, a fireball, lightning. Its leftover scheduled tick finds no fire and does nothing.</li>
 *   <li>tick, at the head: fire already on her goes out on its next beat, and VS2's spread at the tail of the same
 *       tick is skipped with it.</li>
 *   <li>checkBurnOut, at the head: a fire beside her -- hers or, through VS2, a world fire -- can't burn her block. It
 *       runs inside MixinFireBurnHostileCause's wrap of the same method.</li>
 *   <li>getIgniteOdds, at the head: no fire spreads onto her, so a world fire beside her doesn't keep trying.</li>
 * </ul>
 */
@Mixin(FireBlock.class)
public abstract class MixinFireBlockMarine {

    @Inject(
        method = "onPlace(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)V",
        at = @At("TAIL"))
    private void vs_eureka$fireProofShipsSnuffIt(final BlockState state, final Level level, final BlockPos pos,
        final BlockState oldState, final boolean moved, final CallbackInfo ci) {
        if (!(level instanceof ServerLevel server)) return;
        final LoadedServerShip ship = ShipMarine.fireProofShip(level, pos);
        if (ship == null || !level.getBlockState(pos).is((FireBlock) (Object) this) || ShipMarine.hearth(level, pos)) return;
        ShipMarine.snuff(server, pos, ship);
    }

    @Inject(
        method = "tick(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$fireProofShipsDouseIt(final BlockState state, final ServerLevel level, final BlockPos pos,
        final RandomSource random, final CallbackInfo ci) {
        final LoadedServerShip ship = ShipMarine.fireProofShip(level, pos);
        if (ship == null || ShipMarine.hearth(level, pos)) return;
        ShipMarine.snuff(level, pos, ship);
        ci.cancel();
    }

    @Inject(
        method = "checkBurnOut(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;ILnet/minecraft/util/RandomSource;I)V",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$fireProofShipsDontBurn(final Level level, final BlockPos pos, final int chance,
        final RandomSource random, final int age, final CallbackInfo ci) {
        if (ShipMarine.fireProof(level, pos)) ci.cancel();
    }

    @Inject(
        method = "getIgniteOdds(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)I",
        at = @At("HEAD"), cancellable = true)
    private void vs_eureka$fireProofShipsDontCatch(final LevelReader reader, final BlockPos pos,
        final CallbackInfoReturnable<Integer> cir) {
        if (reader instanceof Level level && ShipMarine.fireProof(level, pos)) cir.setReturnValue(0);
    }
}
