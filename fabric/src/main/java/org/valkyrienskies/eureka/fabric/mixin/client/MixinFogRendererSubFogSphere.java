package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

/**
 * (N41) A submarine's clarity sphere, against an LOD mod's hook on the same fog.
 *
 * <p>Voxy hooks {@code setupFog} at this very spot -- after the fog environments have run, right before the fog is
 * uploaded -- and with its "environmental fog" option off pushes the environmental fog out to 1e8 blocks whenever it
 * ends 10 or more out, so that its distant terrain draws with no fog. That wiped the sphere (and every swimmer's
 * water fog) and left the LODs bare to the horizon. This hook runs after Voxy's -- priority 1500, and Mixin puts a
 * later hook on the same call nearer the call -- and puts the sphere back ({@link SubFogClient#afterLods}).
 *
 * <p>(N41 round 6) Once Armada's hook in Voxy's pipeline (MixinVoxyPipelineSubFog) has fogged Voxy's terrain by the
 * sphere, the sphere stands whole and the LODs past the render distance fade out by it. Until then, or with no such
 * hook, its end is held inside the render distance, which is also what makes Voxy leave its terrain out; and with the
 * option on, where Voxy keeps the sphere and fogs its terrain by it only out to a reach of its own, inside that.
 *
 * <p>(N43) It puts a swimmer's water fog back too, as vanilla set it, with vanilla's render-distance fog.
 */
@Mixin(value = FogRenderer.class, priority = 1500)
public abstract class MixinFogRendererSubFogSphere {

    @Inject(
        method = "setupFog",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;getDevice()Lcom/mojang/blaze3d/systems/GpuDevice;",
            remap = false
        )
    )
    private void vs_eureka$sphereAfterLods(final Camera camera, final int renderDistanceChunks,
        final DeltaTracker delta, final float darken, final ClientLevel level,
        final CallbackInfoReturnable<Vector4f> cir, @Local(type = FogData.class) final FogData data) {
        SubFogClient.afterLods(data, renderDistanceChunks * 16.0F);
    }
}
