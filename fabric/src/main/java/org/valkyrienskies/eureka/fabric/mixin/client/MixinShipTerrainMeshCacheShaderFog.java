package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import net.fabricmc.fabric.api.renderer.v1.render.BlockVertexConsumerProvider;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHide;

/**
 * (0.1.5) Keeps the pack from drawing a dived sub's glass while the shader fog draws it itself ({@link ShaderFogHide}).
 *
 * <p>Under a pack VS2 draws ships' translucent blocks from one method, {@code flushDeferredTranslucentGpu}, called once
 * a frame as the world's tripwire layer begins, just after its water. Two hooks in it, neither changing its flow:
 *
 * <ul>
 * <li>its one read of {@code frameIrisTranslucent}, the first thing it does: whether that route is on at all, told to
 * {@link ShaderFogHide#routeSeen} every frame, with something queued or not. That is how a hook that is never reached is
 * told apart from her glass being out of view.</li>
 * <li>the list handed to its first {@code drawItems} (glass and water; the second call draws the window sheets):
 * {@link ShaderFogHide#hold} gives it back without her sections. VS2 draws nothing for an empty list.</li>
 * </ul>
 *
 * <p>A third hook stands where VS2 bakes a ship's blocks ({@code bake}): the buffers handed to the block renderer, one
 * a layer, so that redstone dust goes with the hull and not with the glass ({@link ShaderFogHide#bakeLayers}).
 *
 * <p>Never cancel {@code flushDeferredTranslucentGpu}, and never empty its queue instead: VS2 counts the frames in which
 * a filled queue was not drawn, and after three gives the route up for the session. The hook of 1.21.1 (Sodium's
 * {@code DefaultChunkRenderer.render}) has no use here, since ships are not in Sodium's render lists on 1.21.11.
 *
 * <p>{@code remap = false}: VS2's class, and no Minecraft type in any of these descriptors (the block renderer's method
 * goes by its name alone, since its own is full of them). {@code @Pseudo} and {@code require = 0}: another VS2 may not
 * have the class or the method. The pack's glass then stays drawn, which the overlay notices (armed, and the draw never
 * seen) and reports, blending over it. Checked with javap of the 1.21.11 VS2 v3.3.4 jar.
 */
@Pseudo
@Mixin(targets = "org.valkyrienskies.mod.common.render.ShipTerrainMeshCache", remap = false)
public abstract class MixinShipTerrainMeshCacheShaderFog {

    @ModifyExpressionValue(
        method = "flushDeferredTranslucentGpu()V",
        at = @At(
            value = "FIELD",
            target = "Lorg/valkyrienskies/mod/common/render/ShipTerrainMeshCache;frameIrisTranslucent:Z",
            opcode = Opcodes.GETFIELD
        ),
        require = 0
    )
    private boolean vs_eureka$glassRoute(final boolean on) {
        ShaderFogHide.routeSeen(on);
        return on;
    }

    @ModifyArg(
        method = "flushDeferredTranslucentGpu()V",
        at = @At(
            value = "INVOKE",
            target = "Lorg/valkyrienskies/mod/common/render/ShipTerrainMeshCache;drawItems(Ljava/util/List;Lorg/joml/Matrix4f;ZLjava/util/function/Supplier;)V",
            ordinal = 0
        ),
        index = 0,
        require = 0
    )
    private List<?> vs_eureka$holdGlass(final List<?> items) {
        return ShaderFogHide.hold(items);
    }

    @ModifyArg(
        method = "bake",
        at = @At(
            value = "INVOKE",
            target = "Lnet/fabricmc/fabric/api/renderer/v1/render/FabricBlockModelRenderer;render"
        ),
        index = 5,
        require = 0
    )
    private BlockVertexConsumerProvider vs_eureka$dustWithHull(final BlockAndTintGetter level,
        final BlockStateModel model, final BlockState state, final BlockPos pos, final PoseStack pose,
        final BlockVertexConsumerProvider layers, final boolean cull, final long seed, final int overlay) {
        return ShaderFogHide.bakeLayers(state, layers);
    }
}
