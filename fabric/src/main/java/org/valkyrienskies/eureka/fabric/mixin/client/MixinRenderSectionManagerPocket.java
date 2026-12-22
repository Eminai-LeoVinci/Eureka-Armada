package org.valkyrienskies.eureka.fabric.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;

/**
 * Runs the pocket occluder's restore inside Sodium's layer call, between the world's water and the ship's glass.
 *
 * <p>Sodium's {@code RenderSectionManager.renderLayer} draws the world's render lists for one pass with a single
 * {@code ChunkRenderer.render} call and then flushes its command list. VS2 hooks that flush to draw every
 * ship's lists for the same pass first, so a ship's own translucent blocks are drawn inside this method, right
 * after the world's water. A restore at the end of the layer would come after the glass: the water behind a
 * window seen from outside would stay (the nearest fragment on those pixels is then the glass, outside the
 * pocket), and glass lying on the pocket's boundary could be taken for water and removed. Injecting directly
 * AFTER the {@code render} call puts the restore after the world's lists and ahead of VS2's hook at the flush,
 * whatever the two mixins' priorities are.
 *
 * <p>The hook fires for every pass (solid, cutout, translucent, and Iris's shadow lists);
 * {@code ArmadaPocketOccluder.endWorldTranslucent} does nothing unless the first half ran for this very layer,
 * which only {@link MixinLevelRendererPocket} starts, for the translucent one.
 *
 * <p>(0.1.4) The kelp pass (kelp and seagrass inside a hull's dry air, when the server's kelpMower is OCCLUDE)
 * uses the same call for the CUTOUT pass. Its first half runs right BEFORE the world's {@code render} call
 * ({@link #vs_eureka$beforeWorldLists}): the world's solid terrain has drawn by then, and so has the ship's (VS2
 * drew it at the SOLID pass's flush, unless Voxy holds it back to the end of the layer), and nothing of the
 * world's cutout terrain has. Its restore runs from the same AFTER hook as the water's
 * ({@code ArmadaPocketOccluder.endWorldCutout}, which does nothing unless the first half opened a frame for this
 * very pass), so the ship's own cutout blocks (ladders, lanterns, the wheel), drawn at the flush after it, are
 * never touched. Sodium's pass objects are compared by identity with {@code DefaultTerrainRenderPasses.CUTOUT},
 * looked up by name; the matrices come from the solid layer call that wraps this one.
 *
 * <p>No Sodium class is named in code, so the mod compiles and loads without Sodium: the target is a string,
 * {@code @Pseudo} lets it be missing, and {@code remap = false} because Sodium is not obfuscated. The first-half
 * handler takes Sodium's {@code ChunkRenderMatrices} and {@code TerrainRenderPass} arguments as plain
 * {@code Object}s through {@code @Coerce} (both extend Object, which Mixin's coercion check accepts).
 * {@code require = 0}: a Sodium build that draws the layer differently leaves the occluder without its second
 * half -- which it notices and reports, dropping the frame's restore (or, under a shaderpack, taking its depth
 * mask out late) -- where a required injection would stop the game from starting. Without the kelp pass's first
 * half the kelp simply stays visible, which the occluder also counts and reports.
 *
 * <p>Verified against Sodium 0.6.13 (the 1.21.1 instance's) with javap: {@code renderLayer(ChunkRenderMatrices,
 * TerrainRenderPass, double, double, double)} calls {@code ChunkRenderer.render} once, then
 * {@code CommandList.flush}; {@code SodiumWorldRenderer.drawChunkLayer} calls it for SOLID then CUTOUT in the solid
 * layer, and for TRANSLUCENT in the translucent one.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public abstract class MixinRenderSectionManagerPocket {

    @Inject(
        method = "renderLayer",
        require = 0,
        at = @At(
            value = "INVOKE",
            shift = At.Shift.AFTER,
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderer;render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;)V"
        )
    )
    private void vs_eureka$restoreAfterWorldWater(final CallbackInfo ci) {
        // (0.1.4) Each does nothing unless its own first half opened a frame for this pass.
        ArmadaPocketOccluder.endWorldCutout();
        ArmadaPocketOccluder.endWorldTranslucent();
        // (0.1.5) Last: the shader fog's second depth copy, after the occluder has put the depth back and before VS2 draws
        // the ship's glass. Nothing unless its capture opened this very layer.
        ShaderFogOverlay.afterWorldTranslucent();
    }

    /** (0.1.4) The kelp pass's first half, right before the world's lists of the CUTOUT pass draw. */
    @Inject(
        method = "renderLayer",
        require = 0,
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderer;render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;)V"
        )
    )
    private void vs_eureka$beforeWorldLists(@Coerce final Object matrices, @Coerce final Object pass,
        final double camX, final double camY, final double camZ, final CallbackInfo ci) {
        ArmadaPocketOccluder.beforeSodiumPass(pass, camX, camY, camZ);
    }
}
