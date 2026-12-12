package org.valkyrienskies.eureka.fabric.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;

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
 * <p>No Sodium class is named in code, so the mod compiles and loads without Sodium: the target is a string,
 * {@code @Pseudo} lets it be missing, and {@code remap = false} because Sodium is not obfuscated.
 * {@code require = 0}: a Sodium build that draws the layer differently leaves the occluder without its second
 * half -- which it notices and reports, dropping the frame's restore (or, under a shaderpack, taking its depth
 * mask out late) -- where a required injection would stop the game from starting.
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
        ArmadaPocketOccluder.endWorldTranslucent();
    }
}
