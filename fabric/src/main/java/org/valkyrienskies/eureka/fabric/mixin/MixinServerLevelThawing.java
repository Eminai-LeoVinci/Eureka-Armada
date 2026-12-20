package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.ship.ShipMarine;

/**
 * (0.1.4) No ice forms inside the influence border of a ship under the Marine Thawing Potion ({@link
 * ShipMarine#thawingAt}). The weather tick is the only place vanilla freezes water, and its one shouldFreeze call is
 * what decides it. Anything that wraps the inside of shouldFreeze, not this call, composes with it.
 *
 * <p>1.20.1: there is no tickPrecipitation yet; the weather pass sits inside {@code tickChunk(LevelChunk, int)}, which
 * holds the only {@code Biome.shouldFreeze(LevelReader, BlockPos)} call in ServerLevel (javap -c, merged 1.20.1).
 */
@Mixin(ServerLevel.class)
public abstract class MixinServerLevelThawing {

    @WrapOperation(
        method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/Biome;shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean vs_eureka$thawingShipsHoldTheIce(final Biome biome, final LevelReader reader, final BlockPos below,
        final Operation<Boolean> original) {
        return original.call(biome, reader, below) && !ShipMarine.thawingAt((ServerLevel) (Object) this, below);
    }
}
