package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.armada.SubAir;

/**
 * No water particles in a dry room -- whoever asks for them.
 *
 * <p>The rising motes come from {@code WaterFluid.animateTick} (cancelled at the source), but splashes and
 * drowning bubbles come from entities, and the streams of a bubble column from its blocks. All of them end in
 * {@code LevelRenderer.addParticleInternal}, so that is where a water particle at a world position that is sub
 * air inside a hull is dropped. The cell of a fitting that stands in dry air (a ladder, a slab) counts as dry too.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRendererSubAirParticles {

    @Shadow
    private ClientLevel level;

    @Inject(
        method = "addParticleInternal(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)Lnet/minecraft/client/particle/Particle;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void vs_eureka$noWaterParticlesInSubAir(final ParticleOptions options, final boolean force,
        final boolean decreased, final double x, final double y, final double z, final double xd,
        final double yd, final double zd, final CallbackInfoReturnable<Particle> cir) {
        final ParticleType<?> type = options.getType();
        if (type != ParticleTypes.UNDERWATER && type != ParticleTypes.BUBBLE && type != ParticleTypes.BUBBLE_POP
            && type != ParticleTypes.BUBBLE_COLUMN_UP && type != ParticleTypes.CURRENT_DOWN) {
            return;
        }
        if (this.level != null && SubAir.isShieldedWide(this.level, x, y, z)) {
            cir.setReturnValue(null);
        }
    }
}
