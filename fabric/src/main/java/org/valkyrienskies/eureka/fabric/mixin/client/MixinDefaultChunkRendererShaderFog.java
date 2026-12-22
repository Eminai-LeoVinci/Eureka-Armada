package org.valkyrienskies.eureka.fabric.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHide;

/**
 * (0.1.5) Keeps the pack from drawing a dived sub's glass while the shader fog draws it itself ({@link ShaderFogHide}).
 *
 * <p>Sodium's {@code DefaultChunkRenderer.render} draws one set of render lists for one pass: the world's lists from
 * {@code RenderSectionManager.renderLayer}, and each ship's from VS2's hook at that method's command-list flush, which
 * calls the chunk renderer once per ship. VS2's call sits inside VS2's own merged mixin method, where a redirect of the
 * invoke from here could not reach it; the head of the callee sees every call. Cancelled at HEAD, before the call has
 * bound its program or begun its pass (it does both itself, then unbinds and ends the pass at its end), so a skipped call
 * leaves Sodium's and Iris's state exactly as the call before it left it. Iris 1.8.8 keeps this renderer for every
 * terrain pass, its shadow pass included: it swaps the program inside {@code ShaderChunkRenderer.begin} and changes two
 * values inside this method, and replaces neither. In the shadow pass her translucent call is skipped only by the
 * shadow hold, the frame after the main pass armed it for a dived sub ({@link ShaderFogHide#skips}).
 *
 * <p>No Sodium class is named in code, so the mod compiles and loads without Sodium: the target is a string,
 * {@code @Pseudo} lets it be missing, and {@code remap = false} because Sodium is not obfuscated. All five arguments are
 * taken as plain {@code Object}s through {@code @Coerce} (Mixin's coercion check takes Object as a supertype of any
 * class or interface). {@code require = 0}: a Sodium build without this method leaves the pack's glass drawn, which the
 * overlay notices (her call never skipped while armed) and reports, blending over the pack's glass as before.
 *
 * <p>Verified against Sodium 0.6.13 (the 1.21.1 instance's) with javap: {@code DefaultChunkRenderer.render(
 * ChunkRenderMatrices, CommandList, ChunkRenderListIterable, TerrainRenderPass, CameraTransform)}, which opens with
 * {@code ShaderChunkRenderer.begin(pass)} and closes with {@code end(pass)}; and Iris 1.8.8's
 * {@code MixinDefaultChunkRenderer} (a FIELD read of useBlockFaceCulling in render, and prepareIndexedTessellation) and
 * {@code MixinShaderChunkRenderer} (begin's compileProgram).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer", remap = false)
public abstract class MixinDefaultChunkRendererShaderFog {

    @Inject(
        method = "render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;)V",
        at = @At("HEAD"),
        cancellable = true,
        require = 0
    )
    private void vs_eureka$skipPackGlass(@Coerce final Object matrices, @Coerce final Object commandList,
        @Coerce final Object lists, @Coerce final Object pass, @Coerce final Object camera, final CallbackInfo ci) {
        if (ShaderFogHide.skips(pass, lists)) {
            ci.cancel();
        }
    }
}
