package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight;

/**
 * (0.1.5) The hull light's fixtures ({@link ShaderFogHullLight#mixedCap}, {@link ShaderFogHullLight#face}): a door,
 * trapdoor, slab, stair or pane between a dived sub's dry air and the sea has each face lit by the side it looks out
 * of, where the cell light ({@code MixinLightDataAccessHullLight}) can give its faces only the one light of their cell.
 *
 * <p>Sodium's {@code BlockRenderer} meshes one block at a time on a build thread: {@code prepare} hands it the build's
 * own copy of the world (its {@code LevelSlice}, a BlockAndTintGetter), {@code renderModel} each block with its state
 * and position, and every quad of that block passes {@code bufferQuad} once its light is worked out ({@code shadeQuad}
 * has written each corner's packed light into the quad), right before the corners are written out. So the copy is kept
 * from {@code prepare}, the block is decided at the head of {@code renderModel} (one volatile read while no sub is
 * registered), and a face of a fixture has its sky light held at the head of {@code bufferQuad}. The three are Sodium's
 * own methods, each one of its name in the class; Iris 1.8.8 injects at renderModel's head and tail and wraps a call
 * inside bufferQuad, which leaves these be. Kept in fields of the renderer itself, one per build thread; a renderer
 * {@code release}d lets the copy go.
 *
 * <p>No Sodium class is named in code, so the mod compiles and loads without Sodium: the target is a string,
 * {@code @Pseudo} lets it be missing, Sodium's own types are taken as {@code @Coerce} Objects, and {@code remap = false}
 * because Sodium is not obfuscated (renderModel's Minecraft types are this class's own, remapped with it). Nothing of
 * the target is shadowed. {@code require = 0}: a Sodium without these leaves the fixtures as the cell light has them
 * (their faces into the sea keep her shipyard's light), which the status line's fixture faces count shows. A
 * renderModel hook that does not land leaves nothing decided, so no face is touched. Verified against Sodium 0.6.13
 * (the 1.21.1 instance's) with javap: {@code prepare(ChunkBuildBuffers, LevelSlice, TranslucentGeometryCollector)},
 * {@code renderModel(class_1087, class_2680, class_2338 pos, class_2338 origin)} (pos the block's own position, origin
 * its place in the section), {@code bufferQuad(MutableQuadViewImpl, float[], Material)}, {@code release()};
 * {@code LevelSlice implements class_1920}; {@code MutableQuadViewImpl} a Fabric renderer {@code QuadEmitter}.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
public abstract class MixinBlockRendererHullLight {

    // The build's copy of the world, and the block being meshed: a fixture of a registered sub's (her level in cap),
    // and where it is.
    @Unique
    private BlockAndTintGetter vs_eureka$hullLevel;
    @Unique
    private boolean vs_eureka$hullFixture;
    @Unique
    private int vs_eureka$hullCap;
    @Unique
    private int vs_eureka$hullX;
    @Unique
    private int vs_eureka$hullY;
    @Unique
    private int vs_eureka$hullZ;

    @Inject(method = "prepare", at = @At("HEAD"), require = 0)
    private void vs_eureka$hullPrepare(@Coerce final Object buffers, @Coerce final Object slice,
        @Coerce final Object collector, final CallbackInfo ci) {
        vs_eureka$hullLevel = slice instanceof final BlockAndTintGetter level ? level : null;
        vs_eureka$hullFixture = false;
    }

    @Inject(method = "renderModel", at = @At("HEAD"), require = 0)
    private void vs_eureka$hullBlock(final BakedModel model, final BlockState state, final BlockPos pos,
        final BlockPos origin, final CallbackInfo ci) {
        final int cap = ShaderFogHullLight.mixedCap(vs_eureka$hullLevel, state, pos.getX(), pos.getY(), pos.getZ());
        vs_eureka$hullFixture = cap >= 0;
        if (cap >= 0) {
            vs_eureka$hullCap = cap;
            vs_eureka$hullX = pos.getX();
            vs_eureka$hullY = pos.getY();
            vs_eureka$hullZ = pos.getZ();
        }
    }

    @Inject(method = "bufferQuad", at = @At("HEAD"), require = 0)
    private void vs_eureka$hullFace(@Coerce final Object quad, final float[] brightness, @Coerce final Object material,
        final CallbackInfo ci) {
        if (vs_eureka$hullFixture) {
            ShaderFogHullLight.face(quad, vs_eureka$hullLevel, vs_eureka$hullX, vs_eureka$hullY, vs_eureka$hullZ,
                vs_eureka$hullCap);
        }
    }

    @Inject(method = "release", at = @At("HEAD"), require = 0)
    private void vs_eureka$hullRelease(final CallbackInfo ci) {
        vs_eureka$hullLevel = null;
        vs_eureka$hullFixture = false;
    }
}
