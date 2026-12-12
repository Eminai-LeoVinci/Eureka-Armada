package org.valkyrienskies.eureka.fabric.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

/**
 * (N41 round 6) Voxy 0.2.14 fogs its distant terrain by a submarine's clarity sphere, out past the render distance.
 *
 * <p>Voxy copies the terrain fog at the tail of {@code setupFog} (the sphere's, see MixinFogRendererSubAir) and blits
 * its LODs only while that fog ends at or past the render distance. It fogs them only with its "Enable render fog"
 * option on, which it reads once, when the pipeline is built, into the blit shader's USE_ENV_FOG variant: with the
 * option off the shader has no fog in it at all. So the sphere was held inside the render distance, where Voxy
 * leaves its terrain out, and nothing past it showed through the water.
 *
 * <p>Two hooks into Voxy's {@code NormalRenderPipeline} (its pipeline without a shaderpack's):
 * <ul>
 * <li>the blit shader is always built with the fog variant, remembering Voxy's own option. Its fog uniforms start
 * at 0 and the shader fogs only where the fog intensity is above 0, so with the option off nothing changes until
 * the hook below writes them;</li>
 * <li>in {@code finish}, after Voxy's own fog uniforms and before the blit, with the blit's program bound: while
 * the sphere set this frame's terrain fog ({@link SubFogClient#voxyDriven}) its start, end and colour are written,
 * spherical, at full intensity and with no curve, the shape the sphere is fitted to. So is a close fog of another
 * kind (Blindness, powder snow) that Voxy does not copy while it still blits by its copy of the sphere's
 * ({@link SubFogClient#otherTerrainFog}): its terrain goes under that fog with the world. When the sphere stops, Voxy's
 * own "no fog" is put back (option off; with it on, Voxy writes its own every frame). Every finish reports to
 * {@link SubFogClient#voxyBlitDone} (Voxy's gate may skip the blit): with Voxy's option off, only a recent one that
 * took Armada's fog lets the sphere's end pass the render distance. With it on, the terrain set-up's end passes it
 * anyway, unheld.</li>
 * </ul>
 * The uniform locations (4 to 8) are checked once per pipeline by name; another layout leaves the hook idle.
 *
 * <p>No Voxy class is named in code, so the mod compiles and loads without Voxy: the target is a string,
 * {@code @Pseudo} lets it be missing, and {@code remap = false} as Voxy is not obfuscated and the targets name no
 * Minecraft member. {@code require = 0} on both: a Voxy built differently leaves a hook out, no proof comes back,
 * and the sphere stays held inside the render distance as before, unless Voxy's own "Enable render fog" is on (the
 * terrain set-up's end passes it then, unheld). No {@code @Local}: a local that cannot be found fails the game's
 * start even with {@code require = 0}.
 *
 * <p>Checked against the deployed voxy-0.2.14-alpha.jar (the owner's port): the pipeline's only lambda,
 * {@code lambda$new$0}, an instance method, calls {@code defineIf("USE_ENV_FOG", useEnvFog)}, and {@code finish}
 * has one {@code GL45C.glBindTextureUnit} call, after its fog block. The lambda's name is the compiler's: re-check
 * it with javap whenever this Voxy is rebuilt. The method selector ends in {@code *}, so a static
 * {@code lambda$new$0} (a lambda that captures nothing, put before the fog one, or the fog one made static) is
 * passed over and the hook left out. Without the {@code *} Mixin would pick it and throw, as this handler is not
 * static, whatever {@code require} says. Never for 1.21.11: its Voxy 0.2.16's NormalRenderPipeline has a different
 * body (its fog read from Sodium, held at a reach, and written in another uniform layout: two vec4s at 4 and 5).
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.NormalRenderPipeline", remap = false)
public abstract class MixinVoxyBlitSubFog {

    /** 0 the shader was not built through the hook below, 1 Voxy's own option on, 2 off. */
    @Unique
    private int vs_eureka$voxyFog;
    /** 0 not checked yet, 1 the fog uniforms sit at 4 to 8, -1 they do not. */
    @Unique
    private int vs_eureka$fogLayout;
    /** Armada's fog is in the uniforms and Voxy (its option off) would leave it there. */
    @Unique
    private boolean vs_eureka$sphereLeft;

    @ModifyArg(
        method = "lambda$new$0*",
        require = 0,
        index = 1,
        at = @At(
            value = "INVOKE",
            target = "Lme/cortex/voxy/client/core/gl/shader/Shader$Builder;"
                + "defineIf(Ljava/lang/String;Z)Lme/cortex/voxy/client/core/gl/shader/Shader$Builder;"
        )
    )
    private boolean vs_eureka$buildLodFog(final String define, final boolean on) {
        if (!"USE_ENV_FOG".equals(define)) {
            return on;
        }
        this.vs_eureka$voxyFog = on ? 1 : 2;
        return true;
    }

    @Inject(
        method = "finish(Lme/cortex/voxy/client/core/rendering/Viewport;III)V",
        require = 0,
        at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL45C;glBindTextureUnit(II)V")
    )
    private void vs_eureka$sphereFogsTheLods(final CallbackInfo ci) {
        if (this.vs_eureka$voxyFog == 0) {
            SubFogClient.voxyBlitDone(false);
            return;
        }
        if (this.vs_eureka$fogLayout == 0) {
            this.vs_eureka$fogLayout = SubFogClient.voxyBlitFogLayout() ? 1 : -1;
        }
        if (this.vs_eureka$fogLayout < 0) {
            SubFogClient.voxyBlitDone(false);
            return;
        }
        if (SubFogClient.voxyDriven()) {
            SubFogClient.voxyBlitFog();
            this.vs_eureka$sphereLeft = this.vs_eureka$voxyFog == 2;
            SubFogClient.voxyBlitDone(true);
            return;
        }
        if (this.vs_eureka$sphereLeft) {
            SubFogClient.voxyBlitNoFog();
            this.vs_eureka$sphereLeft = false;
        }
        SubFogClient.voxyBlitDone(false);
    }
}
