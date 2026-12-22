package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import net.caffeinemc.mods.sodium.client.render.model.MutableQuadViewImpl;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight;

/**
 * (0.1.5) The hull light's fixtures ({@link ShaderFogHullLight#fixture}, {@link ShaderFogHullLight#face}): a door,
 * trapdoor, slab, stair or pane between a dived sub's dry air and the sea has each face lit by the side it looks out
 * of, where the cell light ({@code MixinLightDataAccessHullLight}) can give its faces only the one light of their cell.
 *
 * <p>On 1.21.11 VS2 meshes a ship's blocks through the Fabric renderer, which hands each one to Sodium's
 * {@code NonTerrainBlockRenderContext} (not to its {@code BlockRenderer}, which builds the world's terrain):
 * {@code renderModel} takes one block with the level it is read from, its state and its position, and every quad of that
 * block passes {@code bufferQuad} once its light is worked out ({@code shadeQuad} has written each corner's packed light
 * into the quad), right before the corners are written out. So the block is decided at the head of {@code renderModel}
 * (one volatile read while no sub is registered), and a face of a fixture has its sky light held at the head of
 * {@code bufferQuad} (one compare for any other block). What was decided is kept in a field of the context, one per
 * thread, as a plain number, so the context, which outlives the world, holds on to nothing of it.
 *
 * <p>Both heads are hooked by an argument they take and give back as it came: that calls straight in, where an
 * {@code @Inject} would make a callback object for every block and every quad, this feature on or off. Neither method's
 * whole argument list is named, and an argument not found ({@code ordinal = 0}, {@code require = 0}) leaves the hook out
 * and does not stop the game: the fixtures are then as the cell light has them (their faces into the sea keep her
 * shipyard's light), which the status line's fixture faces count shows. A {@code renderModel} hook that does not land
 * leaves nothing decided, so no face is touched.
 *
 * <p>The target is a string and {@code @Pseudo} lets it be missing; {@code remap = false} because Sodium is not
 * obfuscated (the Minecraft types are this class's own, remapped with it). Nothing of the target is shadowed. Verified
 * against Sodium 0.8.11 (what this compiles against) and 0.8.12 with javap, one method of each name:
 * {@code renderModel(class_1920 level, class_324 colours, class_1087 model, class_2680 state, class_2338 pos, class_4587,
 * BlockVertexConsumerProvider, boolean, long, int)} and {@code bufferQuad(MutableQuadViewImpl, class_4588)}.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.frapi.render.NonTerrainBlockRenderContext", remap = false)
public abstract class MixinNonTerrainBlockRenderContextHullLight {

    // The block being meshed: 0, or, for a fixture of a registered sub's, what its faces are decided with.
    @Unique
    private int vs_eureka$hullFixture;

    @ModifyVariable(method = "renderModel", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
    private BlockState vs_eureka$hullBlock(final BlockState state,
        @Local(argsOnly = true) final BlockAndTintGetter level, @Local(argsOnly = true) final BlockPos pos) {
        vs_eureka$hullFixture = ShaderFogHullLight.fixture(level, state, pos.getX(), pos.getY(), pos.getZ());
        return state;
    }

    @ModifyVariable(method = "bufferQuad", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
    private MutableQuadViewImpl vs_eureka$hullFace(final MutableQuadViewImpl quad) {
        if (vs_eureka$hullFixture != 0) {
            ShaderFogHullLight.face(quad, vs_eureka$hullFixture);
        }
        return quad;
    }
}
