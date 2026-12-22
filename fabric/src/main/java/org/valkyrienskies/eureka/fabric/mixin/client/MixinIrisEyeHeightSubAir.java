package org.valkyrienskies.eureka.fabric.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;

/**
 * (0.1.5) Goes with {@link MixinIrisEyeLightSubAir}: a shaderpack told of the light at the sea's surface is told the eye is
 * at that height too ({@link ShaderFogOverlay#eyeAltitude}). Iris's eyeAltitude alone comes from this method (Iris 1.8.8 on
 * 1.21.1 and 1.10.8 on 1.21.11 alike); the camera's position is another and stays as it is.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CameraUniforms$CameraPositionTracker", remap = false)
public abstract class MixinIrisEyeHeightSubAir {

    @Inject(method = "getCurrentCameraPositionY()D", at = @At("RETURN"), cancellable = true, require = 0)
    private void vs_eureka$eyeHeightInSubAir(final CallbackInfoReturnable<Double> cir) {
        final double own = cir.getReturnValueD();
        final double told = ShaderFogOverlay.eyeAltitude(own);
        if (told != own) {
            cir.setReturnValue(told);
        }
    }
}
