package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

/**
 * Brackets the world's translucent terrain draw with the submarine pocket occluder.
 *
 * <p>{@code renderSectionLayer} is the one method that draws world water, with Sodium and without: Sodium
 * replaces its body and keeps its name and arguments, so a hook here sits in front of either pipeline. The
 * level pass calls it for {@code RenderType.translucent()} exactly once a frame, with the model-view and
 * projection matrices the layer is drawn with and the camera position its sections are offset by; the occluder
 * takes all of them from here.
 *
 * <p>HEAD puts the occluder's first half immediately before the water: after the opaque scene, entities and
 * block entities are in the main target, and before anything of the layer has drawn.
 *
 * <p>(N45/N46) The hull fog's pass runs at HEAD too, in this same handler and first, so the colour the occluder saves
 * and puts back already carries the fog ({@link SubFogClient#surfaceFog}).
 *
 * <p>RETURN is where the restore belongs without Sodium: VS2 draws a ship's own sections for a layer once this
 * call has returned for it, so the water comes off before the hull's glass goes on. With Sodium VS2 draws the
 * ship's sections INSIDE this call, and the restore runs from {@link MixinRenderSectionManagerPocket} instead;
 * RETURN then only checks that it did. {@code ArmadaPocketOccluder.endOfLayerCall} tells the two apart.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRendererPocket {

    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void vs_eureka$occludeBeforeWater(final RenderType renderType,
        final double x, final double y, final double z,
        final Matrix4f frustumMatrix, final Matrix4f projectionMatrix, final CallbackInfo ci) {
        if (renderType == RenderType.translucent()) {
            SubFogClient.surfaceFog(frustumMatrix, projectionMatrix, x, y, z);
            ArmadaPocketOccluder.beginWorldTranslucent(frustumMatrix, projectionMatrix, x, y, z);
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void vs_eureka$restoreAfterWater(final RenderType renderType,
        final double x, final double y, final double z,
        final Matrix4f frustumMatrix, final Matrix4f projectionMatrix, final CallbackInfo ci) {
        if (renderType == RenderType.translucent()) {
            ArmadaPocketOccluder.endOfLayerCall();
        }
    }
}
