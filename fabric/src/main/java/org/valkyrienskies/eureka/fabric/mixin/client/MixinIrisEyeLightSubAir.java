package org.valkyrienskies.eureka.fabric.mixin.client;

import org.joml.Vector2i;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;

/**
 * (0.1.5) Tells a shaderpack that an eye in a dived sub's dry air stands in the light at the sea's surface, not in a cave
 * ({@link ShaderFogOverlay#eyeSkyLight}). Iris's eyeBrightness and eyeBrightnessSmooth, and what the packs smooth of them
 * themselves, all come from this one method (Iris 1.8.8 on 1.21.1 and 1.10.8 on 1.21.11 alike). Without Iris, or with one
 * that has it elsewhere, the hook is left out, and /vs sub-status says it was never asked for.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
public abstract class MixinIrisEyeLightSubAir {

    @Inject(method = "getEyeBrightness()Lorg/joml/Vector2i;", at = @At("RETURN"), cancellable = true, require = 0)
    private static void vs_eureka$eyeLightInSubAir(final CallbackInfoReturnable<Vector2i> cir) {
        final int sky = ShaderFogOverlay.eyeSkyLight();
        final Vector2i seen = cir.getReturnValue();
        // As Iris has it: block light and sky light, 16 a level. A new one, since it may hand out a shared zero.
        if (sky >= 0 && seen != null && seen.y < sky * 16) {
            cir.setReturnValue(new Vector2i(seen.x, sky * 16));
        }
    }
}
