package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;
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
 * <p>(0.1.5) The shader fog's capture runs at HEAD as well, ahead of both: under a shaderpack it copies the depth as it
 * stands before the world's water, and before the occluder's mask goes into it ({@link ShaderFogOverlay}).
 *
 * <p>RETURN is where the restore belongs without Sodium: VS2 draws a ship's own sections for a layer once this
 * call has returned for it, so the water comes off before the hull's glass goes on. With Sodium VS2 draws the
 * ship's sections INSIDE this call, and the restore runs from {@link MixinRenderSectionManagerPocket} instead;
 * RETURN then only checks that it did. {@code ArmadaPocketOccluder.endOfLayerCall} tells the two apart.
 *
 * <p>(0.1.4) The kelp pass (kelp and seagrass inside a hull's dry air, when the server's kelpMower is OCCLUDE)
 * brackets the world's CUTOUT terrain the same way, from the same two handlers. Without Sodium: HEAD and RETURN
 * of the call for {@code RenderType.cutout()}, which is where kelp, seagrass and sea pickles are drawn; VS2 draws
 * the ship's own cutout sections after that call has returned, so they are not touched. With Sodium the cutout
 * call draws nothing: Sodium draws its cutout pass inside the call for {@code RenderType.solid()}, so HEAD of that
 * call only keeps its matrices for the first half (which runs inside Sodium's layer, see
 * {@link MixinRenderSectionManagerPocket}) and RETURN of it checks that the pass's two halves both ran. The
 * occluder's methods tell the two pipelines apart themselves. No new target: the same method, descriptor and
 * points as before, only more layers looked at.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRendererPocket {

    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void vs_eureka$occludeBeforeWater(final RenderType renderType,
        final double x, final double y, final double z,
        final Matrix4f frustumMatrix, final Matrix4f projectionMatrix, final CallbackInfo ci) {
        if (renderType == RenderType.translucent()) {
            // (0.1.5) The shader fog's capture, first of all: its depth copy is taken before the occluder writes its
            // mask into the live depth.
            ShaderFogOverlay.captureBeforeTranslucent(frustumMatrix, projectionMatrix, x, y, z);
            SubFogClient.surfaceFog(frustumMatrix, projectionMatrix, x, y, z);
            ArmadaPocketOccluder.beginWorldTranslucent(frustumMatrix, projectionMatrix, x, y, z);
        } else if (renderType == RenderType.solid()) {
            // (0.1.4) With Sodium this call also draws the cutout pass: keep its matrices for the kelp pass.
            ArmadaPocketOccluder.solidLayerStarts(frustumMatrix, projectionMatrix);
        } else if (renderType == RenderType.cutout()) {
            // (0.1.4) Without Sodium: the kelp pass's first half, right before the world's cutout terrain.
            ArmadaPocketOccluder.cutoutLayerStarts(frustumMatrix, projectionMatrix, x, y, z);
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void vs_eureka$restoreAfterWater(final RenderType renderType,
        final double x, final double y, final double z,
        final Matrix4f frustumMatrix, final Matrix4f projectionMatrix, final CallbackInfo ci) {
        if (renderType == RenderType.translucent()) {
            ArmadaPocketOccluder.endOfLayerCall();
        } else if (renderType == RenderType.solid()) {
            // (0.1.4) With Sodium: the kelp pass's frame is over, or is dropped and counted.
            ArmadaPocketOccluder.solidLayerEnds();
        } else if (renderType == RenderType.cutout()) {
            // (0.1.4) Without Sodium: the kelp pass's restore, before VS2 draws the ship's own cutout blocks.
            ArmadaPocketOccluder.cutoutLayerEnds();
        }
    }
}
