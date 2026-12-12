package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

/**
 * (N41 round 6) Voxy 0.2.16 fogs its distant terrain by a submarine's clarity sphere, out past the render distance.
 *
 * <p>Voxy blits its LODs with the fog it finds in Sodium's fog parameters only when its "Enable environmental fog"
 * option is on, and even then holds that fog at its value at a reach of its own (1.73 times the larger of the render
 * distance and 20 chunks). With the option off its blit shader has no fog in it at all: the option is read once, when
 * the pipeline is built, and picks the shader's USE_ENV_FOG variant. So the sphere was held inside the render
 * distance, where Voxy leaves its terrain out, and nothing past it showed through the water.
 *
 * <p>Four hooks into Voxy's {@code NormalRenderPipeline} (its pipeline without a shaderpack):
 * <ul>
 * <li>the pipeline is always built with the fog variant, remembering when Voxy's own option was off;</li>
 * <li>with the option off, every frame the sphere does not drive takes Voxy's own "no fog" branch (a span of 0:
 * uniforms 4 and 5 zeroed, so the shader fogs nothing), exactly as Voxy draws with the option off;</li>
 * <li>while the sphere drives ({@link SubFogClient#voxyLodFogDriven}) the reach's hold is lifted, so every LOD is
 * fogged as the world is, in full past the sphere's end, and Armada is told it ran
 * ({@link SubFogClient#voxyLodFogRan}). With Voxy's own option off, only that proof, from the frame before, lets the
 * sphere's end pass the render distance ({@link SubFogClient#afterLods}). With it on, the end passes it anyway, held
 * a block inside Voxy's reach until the proof comes.</li>
 * <li>(N43) at Voxy's blit gate, in every frame, Armada is told the hook runs ({@link SubFogClient#voxyLodBlitShut}).
 * In a frame where a swimmer's water fog, put back after Voxy wiped it, ends at or past the render distance, the end
 * Voxy compares there reads 0. Voxy then leaves its distant terrain out, as the game does without Voxy. Without this
 * hook the swimmer's end is held a block inside the render distance instead, which shuts Voxy's own gate.</li>
 * </ul>
 *
 * <p>No Voxy class is named in code, so the mod compiles and loads without Voxy: the target is a string,
 * {@code @Pseudo} lets it be missing, and {@code remap = false} as Voxy is not obfuscated and the targets (two Voxy
 * fields, the Voxy super constructor the first hook is sliced from, two JDK calls and a Sodium call) name no
 * Minecraft member. {@code require = 0} on each: a Voxy built differently leaves a hook out, and where that stops the
 * proof the sphere stays held as before: inside the render distance, or a block inside Voxy's reach with Voxy's own
 * fog option on. No {@code @Local}: a local that cannot be found fails the game's start even with
 * {@code require = 0}.
 *
 * <p>Checked against the deployed voxy-0.2.16-beta+1.21.11.jar: the constructor reads
 * {@code VoxyConfig.useEnvironmentalFog} once (its only read in the class), after its super(...) call, and
 * {@code finish} calls {@code Math.abs(F)F} once (the span test) and {@code Math.clamp(FFF)F} once (the reach's hold,
 * uniform 4's z). The first hook looks only from that super(...) call on. While that call is found, a read inside it
 * is passed over, not hooked. Hooked there, it would fail the class's verification, {@code require = 0} or not. With
 * Voxy's own option off there is no proof then, and the sphere is held as before. Mixin starts the slice at the top
 * of the constructor when it cannot find that call (its superclass renamed, say), so re-check all three with javap
 * whenever Voxy is updated. Never for 1.21.1: its Voxy 0.2.14 port's NormalRenderPipeline has a different body (it
 * reads renderVoxyFog, not useEnvironmentalFog, and has no reach clamp).
 *
 * <p>(N43) {@code finish} reads {@code FogParameters.environmentalEnd()} once before its first read of the
 * {@code useEnvFog} field. That read is Voxy's blit gate: it is compared with the render distance, and the blit runs
 * only when it is not short of it. The gate hook looks only up to that field read. When the field cannot be found,
 * Mixin ends the slice where it starts, so the hook is left out, never put on the fog block's later read. Re-check
 * this too whenever Voxy is updated.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.NormalRenderPipeline", remap = false)
public abstract class MixinVoxyPipelineSubFog {

    /** Voxy's own option was off: the fog is in this pipeline's shader only because Armada put it there. */
    @Unique
    private boolean vs_eureka$lodFogForced;

    @ModifyExpressionValue(
        method = "<init>",
        require = 0,
        slice = @Slice(
            from = @At(value = "INVOKE", target = "Lme/cortex/voxy/client/core/AbstractRenderPipeline;<init>")
        ),
        at = @At(
            value = "FIELD",
            target = "Lme/cortex/voxy/client/config/VoxyConfig;useEnvironmentalFog:Z",
            opcode = Opcodes.GETFIELD
        )
    )
    private boolean vs_eureka$buildLodFog(final boolean original) {
        if (!original) {
            this.vs_eureka$lodFogForced = true;
        }
        return true;
    }

    @ModifyExpressionValue(
        method = "finish(Lme/cortex/voxy/client/core/rendering/Viewport;III)V",
        require = 0,
        at = @At(value = "INVOKE", target = "Ljava/lang/Math;abs(F)F")
    )
    private float vs_eureka$voxyOwnLodFog(final float original) {
        // A span of 0 fails Voxy's "more than a block" test: its else branch zeroes the fog, as with the option off.
        return this.vs_eureka$lodFogForced && !SubFogClient.voxyLodFogDriven() ? 0.0F : original;
    }

    @ModifyExpressionValue(
        method = "finish(Lme/cortex/voxy/client/core/rendering/Viewport;III)V",
        require = 0,
        at = @At(value = "INVOKE", target = "Ljava/lang/Math;clamp(FFF)F")
    )
    private float vs_eureka$sphereFogsEveryLod(final float original) {
        if (!SubFogClient.voxyLodFogDriven()) {
            return original;
        }
        SubFogClient.voxyLodFogRan();
        return 1.0F;
    }

    // (N43) Voxy's blit gate: finish's first read of the fog's end (byte 11), compared with the render distance. The
    // blit (bytes 207-269) runs only when the end is not short of it. Byte 202 tests that. The slice stops at the fog
    // block's useEnvFog read (byte 35), so the fog block's own read of the end (byte 54) is never taken for the gate.
    @ModifyExpressionValue(
        method = "finish(Lme/cortex/voxy/client/core/rendering/Viewport;III)V",
        require = 0,
        slice = @Slice(
            to = @At(
                value = "FIELD",
                target = "Lme/cortex/voxy/client/core/NormalRenderPipeline;useEnvFog:Z",
                opcode = Opcodes.GETFIELD
            )
        ),
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/util/FogParameters;environmentalEnd()F",
            ordinal = 0
        )
    )
    private float vs_eureka$swimmerLeavesLodsOut(final float original) {
        // An end of 0 is short of any render distance. Voxy then leaves its terrain out, as behind any close fog.
        return SubFogClient.voxyLodBlitShut() ? 0.0F : original;
    }
}
