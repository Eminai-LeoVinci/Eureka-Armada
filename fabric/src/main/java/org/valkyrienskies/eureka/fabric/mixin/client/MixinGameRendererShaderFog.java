package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight;
import org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay;

/**
 * (0.1.5) The shader fog's frame ({@link ShaderFogOverlay}), from {@code GameRenderer.renderLevel}.
 *
 * <p>HEAD drops the last frame's capture, so a stale one never draws. Right after the method's one call to
 * {@code LevelRenderer.renderLevel} the pass is drawn: Iris has finished the frame by then (its end-of-level hook, at
 * that method's RETURN, draws the translucent hand, its composites and its final pass into the main target), and the
 * depth clear and vanilla's hand come after it. The capture itself runs from {@link MixinLevelRendererPocket}.
 *
 * <p>HEAD also gives the hull light ({@link ShaderFogHullLight}) its look at the dived subs near, before Sodium sets up
 * this frame's terrain (inside LevelRenderer.renderLevel), so the rebuilds it asks for are taken up this same frame.
 * It catches its own failures.
 *
 * <p>The draw hook is require = 0: another mod redirecting or wrapping that call one day should not stop the game
 * launching. The overlay counts captures that were never drawn instead, and says so in /vs sub-status and the log.
 */
@Mixin(GameRenderer.class)
public abstract class MixinGameRendererShaderFog {

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("HEAD"))
    private void vs_eureka$shaderFogFrame(final DeltaTracker deltaTracker, final CallbackInfo ci) {
        ShaderFogOverlay.frameBegins();
        ShaderFogHullLight.tick();
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", require = 0,
        at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;"
                + "ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;"
                + "Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
    private void vs_eureka$shaderFogDraw(final DeltaTracker deltaTracker, final CallbackInfo ci) {
        ShaderFogOverlay.drawAfterLevel();
    }
}
