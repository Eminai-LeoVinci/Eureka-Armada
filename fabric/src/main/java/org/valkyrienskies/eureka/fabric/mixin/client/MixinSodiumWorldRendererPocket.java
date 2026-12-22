package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;
import org.valkyrienskies.eureka.fabric.client.HullFogClient;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;

/**
 * Brackets the world's translucent terrain draw with the submarine pocket occluder.
 *
 * <p>This is the one method that draws world water: vanilla's {@code ChunkSectionsToRender.renderGroup} is
 * replaced by Sodium (the pipeline this mod is built and tested against), and for {@code TRANSLUCENT} it makes exactly one
 * {@code RenderSectionManager.renderLayer} call. Hooking HEAD and RETURN here puts the occluder's depth write
 * immediately before the water and the restore immediately after it -- after Iris has copied its
 * pre-translucent depth, before VS2 draws the ship's own glass and other translucent blocks (it holds those
 * back until this layer has returned), and before particles, clouds and the shaderpack's composite ever look
 * at the depth buffer.
 *
 * <p>(N45/N46) The hull fog's pass ({@link HullFogClient}) runs at the same HEAD, before that write: the depth holds
 * the scene the sea is seen in, and nothing of the water, the glass or the occluder yet.
 *
 * <p>(0.1.5) The shader fog's capture runs at the same HEAD, ahead of both: under a shaderpack it copies the depth as
 * it stands before the world's water, and before the occluder writes into it ({@link ShaderFogOverlay}). The occluder's
 * own second draw of the layer comes back through this HEAD with that depth already changed, so the capture is left
 * out of it.
 *
 * <p>(0.1.4) The kelp pass (kelp and seagrass inside a hull's dry air, when the server's kelpMower is OCCLUDE) wraps
 * the CUTOUT pass of the OPAQUE group the same way. For OPAQUE, Sodium 0.8's {@code drawChunkLayer} calls
 * {@code renderLayer} twice, SOLID then CUTOUT (javap of Sodium 0.8.11); the wrap runs the kelp pass's first half
 * right before the CUTOUT call (the world's solid terrain has drawn, its cutout terrain has not) and its restore
 * right after it. VS2 draws a ship's own blocks later still, from its mesh cache at the tail of
 * {@code LevelRenderer.submitBlockEntities}, so they are never touched. The wrap compares the pass by identity with
 * {@code DefaultTerrainRenderPasses.CUTOUT} and calls the original for every pass, so other mods' wraps of the same
 * call chain on as usual. Its target names {@code renderLayer} without a descriptor: with {@code remap = false} the
 * descriptor string would not be remapped, and Sodium's real one carries a Minecraft class (the sampler).
 * {@code require = 0}: a Sodium that draws the group differently leaves the kelp visible inside a hull, which the
 * occluder notices at the group's RETURN and reports ({@code kelpHookMissing} in {@code /vs sub-status}), where a
 * required injection would stop the game from starting.
 *
 * <p>{@code remap = false}: Sodium is not obfuscated. The parameter types are vanilla classes and are remapped
 * by Loom like any other reference, so the descriptor matches Sodium's intermediary-named build at runtime.
 */
@Mixin(value = SodiumWorldRenderer.class, remap = false)
public abstract class MixinSodiumWorldRendererPocket {

    @Inject(method = "drawChunkLayer", at = @At("HEAD"))
    private void vs_eureka$occludeBeforeWater(final ChunkSectionLayerGroup group,
        final ChunkRenderMatrices matrices, final double x, final double y, final double z,
        final GpuSampler sampler, final CallbackInfo ci) {
        if (group == ChunkSectionLayerGroup.TRANSLUCENT) {
            // (0.1.5) First of all: the shader fog's depth copy, before the occluder writes into the live depth. Not in
            // the occluder's own second draw of the layer, which comes back through this hook with a seeded depth. The
            // model-view goes first here, the other way round from the next call.
            if (!ArmadaPocketOccluder.beyondPassActive()) {
                ShaderFogOverlay.captureBeforeTranslucent(matrices.modelView(), matrices.projection(), x, y, z);
            }
            // (N45/N46) The aboard fog next: it fogs the sea past the hull before the world's water draws over it,
            // and before the occluder keeps the colour it puts back inside the pockets.
            HullFogClient.beforeWorldTranslucent(matrices.projection(), matrices.modelView(), x, y, z);
            // The renderer and the call's arguments go along: under a shaderpack the occluder draws this very
            // layer a second time itself (see ArmadaPocketOccluder.beginShaderInner).
            ArmadaPocketOccluder.beginWorldTranslucent(this, matrices, x, y, z, sampler);
        } else if (group == ChunkSectionLayerGroup.OPAQUE) {
            // (0.1.4) Bookkeeping only: did the CUTOUT pass reach the kelp pass's wrap this call?
            ArmadaPocketOccluder.opaqueGroupStarts();
        }
    }

    @Inject(method = "drawChunkLayer", at = @At("RETURN"))
    private void vs_eureka$restoreAfterWater(final ChunkSectionLayerGroup group,
        final ChunkRenderMatrices matrices, final double x, final double y, final double z,
        final GpuSampler sampler, final CallbackInfo ci) {
        if (group == ChunkSectionLayerGroup.TRANSLUCENT) {
            ArmadaPocketOccluder.endWorldTranslucent();
            // (0.1.5) Last: the shader fog's second depth copy, after the occluder has put the depth back and before VS2
            // draws the ships' glass. Nothing unless its capture opened this very layer, and not in the occluder's own
            // second draw of the layer, which comes back through here half way.
            if (!ArmadaPocketOccluder.beyondPassActive()) {
                ShaderFogOverlay.afterWorldTranslucent();
            }
        } else if (group == ChunkSectionLayerGroup.OPAQUE) {
            ArmadaPocketOccluder.opaqueGroupEnds();
        }
    }

    /** (0.1.4) The kelp pass around the world's cutout terrain (Sodium's CUTOUT pass); see the class comment. */
    @WrapOperation(
        method = "drawChunkLayer",
        require = 0,
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSectionManager;renderLayer"
        )
    )
    private void vs_eureka$kelpAroundCutout(final RenderSectionManager manager, final ChunkRenderMatrices matrices,
        final TerrainRenderPass pass, final double x, final double y, final double z, final FogParameters fog,
        final GpuSampler sampler, final Operation<Void> original) {
        if (pass != DefaultTerrainRenderPasses.CUTOUT) {
            original.call(manager, matrices, pass, x, y, z, fog, sampler);
            return;
        }
        ArmadaPocketOccluder.beginWorldCutout();
        original.call(manager, matrices, pass, x, y, z, fog, sampler);
        ArmadaPocketOccluder.endWorldCutout();
    }
}
