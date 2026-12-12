package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.fabric.client.SubAirClient;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

/**
 * Gives the fog its own opinion of where the camera is.
 *
 * <p>The camera says {@code NONE} inside a hull (see {@code MixinCameraSubAir}) so that the blue overlay, the
 * FOV squeeze and -- unless asked otherwise -- the shaderpack all treat the interior as air. Left at that, the
 * fog renderer picks the open-air fog and the sea outside the windows renders crisp and sky-blue, like the
 * surface. The July screenshots. So the fog TYPE alone is steered back to water whenever the camera is in sub
 * air with world water around it; the water branches of {@code setupColor} and {@code setupFog} then supply the
 * biome's navy and the hook at the tail of {@code setupFog} pushes its start out past the hull, which is what
 * keeps the interior clear.
 *
 * <p>Applied after the default-priority mixins on purpose. Voxy has a tail hook of its own on {@code setupFog}
 * that asks the camera directly and, hearing {@code NONE}, pushes the terrain fog out to a billion blocks for
 * its distant terrain; the pocket's start and end have to be written after that, or they are lost. The same
 * order is what lets the camera's WATER answer for {@code setupFog} (the head hook below) last until Voxy's hook
 * has asked.
 *
 * <p>(N41) Without a shaderpack the water fog is a submarine's clarity sphere ({@link SubFogClient}): from inside her
 * pocket, and from a third-person camera swung out into the sea while the player is in her pocket or at her wheel.
 * It is written where vanilla writes its own fog, before every tail hook, so that Voxy's copy for its distant terrain
 * is the sphere's, and written again at the tail, after Voxy's hook has set its sky fog.
 *
 * <p>(N43) Under water with no sphere -- a swimmer -- vanilla's fog never ends past the render distance and nothing
 * past it is drawn. But Voxy blits its distant terrain, bare with its "Enable render fog" off, once the end it copies
 * reaches the render distance. Blindness's fog is too close for Voxy to copy, and it keeps an older copy, the open
 * air's say. So the end Voxy copies is held a float step inside the render distance, and the tail puts vanilla's end
 * back for the world.
 */
@Mixin(value = FogRenderer.class, priority = 1500)
public abstract class MixinFogRendererSubAir {

    @ModifyExpressionValue(
        method = {"setupColor", "setupFog"},
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;getFluidInCamera()Lnet/minecraft/world/level/material/FogType;"
        ),
        require = 2
    )
    private static FogType vs_eureka$fogSeesTheSea(final FogType original) {
        final boolean pocket = EurekaConfig.CLIENT.getSubmarineExteriorFog()
            && SubAirClient.cameraSubmergedInPocket();
        // Known to the water-fog hook either way: in the legacy shader look the camera itself answers WATER,
        // vanilla's water fog runs, and the pack reads its start/end -- which should still be the tuned ones.
        SubAirClient.setFogPocket(pocket);
        if (!pocket) {
            return original;
        }
        // The fog TYPE is steered for vanilla rendering only. A shaderpack draws its own fog and reads vanilla's
        // fog colour as a hint; handing it the water colour while it believes the eye is in air would tint the
        // cabin in some packs.
        if (SubAirClient.shaderPackInUse()) {
            return original;
        }
        return original == FogType.NONE ? FogType.WATER : original;
    }

    /**
     * The steering above only reaches vanilla's own call. Voxy's tail hook on {@code setupFog} asks the camera
     * itself, and hearing {@code NONE} it kept its distant terrain drawn, unfogged, past the pocket's navy. So for
     * the length of {@code setupFog} the camera answers WATER too (see {@code MixinCameraSubAir}); the tail hook
     * below, which runs after Voxy's, ends it. Never under a shaderpack, where the type is not steered.
     */
    @Inject(method = "setupFog", at = @At("HEAD"))
    private static void vs_eureka$steerCameraForFogSetup(final Camera camera, final FogRenderer.FogMode fogMode,
        final float farPlaneDistance, final boolean thickFog, final float partialTick, final CallbackInfo ci) {
        SubAirClient.setFogSetupSteered(EurekaConfig.CLIENT.getSubmarineExteriorFog()
            && !SubAirClient.shaderPackInUse() && SubAirClient.cameraSubmergedInPocket());
        // (N41 round 6) A new terrain fog: Voxy's LOD blit takes the sphere's only once the hook below writes it.
        if (fogMode == FogRenderer.FogMode.FOG_TERRAIN) {
            SubFogClient.terrainFogBegins();
        }
    }

    /**
     * (N41) The clarity sphere, written where vanilla writes its own fog -- the end of setupFog's body, before any
     * tail hook -- so that Voxy's tail hook, which copies the terrain fog for its distant terrain, copies the
     * sphere's. Voxy draws that terrain only while the copy ends at or past the render distance, and fogs it only with
     * its "Enable render fog" option on or (N41 round 6) through Armada's hook in its blit (MixinVoxyBlitSubFog, which
     * takes the terrain set-up's numbers from here), so the end may pass the render distance only then, and only in
     * the terrain set-up: the option on, or a recent finish of Voxy's pipeline that took the sphere's fog. Otherwise
     * it is held a block inside it, or just inside where her interior comes near it (SubFogSphere.limit: only an
     * interior within a block and a half of it takes the end past it): the world drawn here fades out before its edge,
     * and Voxy leaves its terrain out rather than drawing it bare. A sphere's first frame is held so, and so is the
     * sky's set-up in every frame, Voxy's option on or off. In that first frame Voxy's gate skips its blit, but its
     * finish proves the hook for the next. The sky's discs are drawn at made-up distances (512 blocks at most) and
     * would show bare under a far end, and Voxy copies only the terrain set-up's fog (its tail hook gives the sky's a
     * distance of its own and copies nothing), so its gate and its fog are the same either way. A terrain set-up whose
     * fog is not the sphere's goes to SubFogClient.otherTerrainFog, for Voxy's blit. The fog type is WATER here for
     * the pocket (steered) and for a camera out in the sea.
     *
     * <p>Remapped, not {@code remap = false}: FogShape is obfuscated in 1.21.1 (intermediary class_6854), so only the
     * refmap's entry for this target matches the call in the built jar. Without it the hook finds nothing outside
     * the dev run, and with defaultRequire 1 the game fails to start. After a build, the fabric refmap should map
     * this target to {@code setShaderFogShape(Lnet/minecraft/class_6854;)V}.
     */
    @Inject(
        method = "setupFog",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;"
                + "setShaderFogShape(Lcom/mojang/blaze3d/shaders/FogShape;)V",
            shift = At.Shift.AFTER
        )
    )
    private static void vs_eureka$sphereFog(final Camera camera, final FogRenderer.FogMode fogMode,
        final float farPlaneDistance, final boolean thickFog, final float partialTick, final CallbackInfo ci,
        @Local final FogType fogType) {
        SubFogClient.take(); // nothing carried over from a set-up that never reached its tail
        if (fogType != FogType.WATER || SubAirClient.shaderPackInUse() || vs_eureka$effectFog(camera)) {
            vs_eureka$notTheSphere(fogMode, fogType, farPlaneDistance);
            return;
        }
        // (N41 round 6) Past the render distance where Voxy's distant terrain is fogged by this fog, through Voxy's
        // option or Armada's hook: the terrain set-up only. The sky's stays held whatever the option.
        final boolean lift = fogMode == FogRenderer.FogMode.FOG_TERRAIN
            && (SubFogClient.voxyFogsItsTerrain() || SubFogClient.voxyLodFogLive());
        final float maxEnd = lift ? Float.POSITIVE_INFINITY : farPlaneDistance - 1.0F;
        // setupFog runs twice a frame here (sky, then terrain): the sub-air read moves on at the terrain's only.
        final float[] fog = SubFogClient.waterFog(SubAirClient.fogPocket(), maxEnd,
            fogMode == FogRenderer.FogMode.FOG_TERRAIN);
        if (fog != null) {
            RenderSystem.setShaderFogStart(fog[0]);
            RenderSystem.setShaderFogEnd(fog[1]);
            RenderSystem.setShaderFogShape(FogShape.SPHERE);
            if (fogMode == FogRenderer.FogMode.FOG_TERRAIN) {
                // (N41 round 6) For Voxy's LOD blit: the same floats and colour Voxy's tail hook copies.
                SubFogClient.driveVoxy(fog[0], fog[1], RenderSystem.getShaderFogColor());
            }
        } else {
            vs_eureka$notTheSphere(fogMode, fogType, farPlaneDistance);
        }
    }

    /**
     * The underwater fog, as seen from inside a dry hull: the sea beyond the glass goes navy, the interior stays
     * clear.
     *
     * <p>Vanilla's water fog starts behind the eye and ends at a distance that ramps up with time spent under
     * water -- which is never, in sub air, so it would sit at its murkiest. Both ends are replaced with the client
     * config's: the start is pushed out to roughly the size of the interior, so nothing inside the hull is fogged,
     * and the end is brought in so the sea past the windows reads as sea. Fog is by distance, so there is a clear
     * zone in the water immediately outside the glass the width of the start; that is the price of doing this
     * without a per-pixel mask, and the two numbers are there to be tuned.
     *
     * <p>(N41) Without a shaderpack those numbers are the clarity sphere's, from the hook above. Under a shaderpack
     * the plain start and end stand, from inside the pocket only, as before.
     *
     * <p>(N43) First, where the end Voxy copies was held inside its gate ({@code vs_eureka$notTheSphere}), vanilla's
     * end goes back for the world.
     */
    @Inject(method = "setupFog", at = @At("TAIL"))
    private static void vs_eureka$pocketFog(final Camera camera, final FogRenderer.FogMode fogMode,
        final float farPlaneDistance, final boolean thickFog, final float partialTick, final CallbackInfo ci,
        @Local final FogType fogType) {
        // The camera goes back to its own answer: every hook that asked it inside setupFog has run by now.
        SubAirClient.setFogSetupSteered(false);
        // (N43) Voxy's tail hook has copied the held end by now: the world gets vanilla's back.
        final float waterEnd = SubFogClient.releaseVoxyUnderWater(RenderSystem.getShaderFogEnd());
        if (!Float.isNaN(waterEnd)) {
            RenderSystem.setShaderFogEnd(waterEnd);
        }
        // (N41) The sphere's numbers from the hook above, written again: Voxy's tail hook, which ran in between, sets
        // the sky's fog to a distance of its own.
        final float[] sphere = SubFogClient.take();
        if (sphere != null) {
            RenderSystem.setShaderFogStart(sphere[0]);
            RenderSystem.setShaderFogEnd(sphere[1]);
            RenderSystem.setShaderFogShape(FogShape.SPHERE);
            return;
        }
        // Only where the water fog is the one in force: the steered type, or the camera's own WATER in the
        // legacy shader look. Any other type means some other fog was set up and is left alone.
        if (!SubAirClient.fogPocket() || fogType != FogType.WATER) {
            return;
        }
        if (vs_eureka$effectFog(camera)) {
            return;
        }
        final float start = (float) Math.max(0.0, EurekaConfig.CLIENT.getSubmarineFogStart());
        final float end = (float) Math.max(start + 1.0, EurekaConfig.CLIENT.getSubmarineFogEnd());
        RenderSystem.setShaderFogStart(start);
        RenderSystem.setShaderFogEnd(end);
    }

    /**
     * (N41 round 6 review) A terrain set-up whose fog is not the sphere's, as vanilla (or another hook before this one)
     * left it: Voxy's LOD blit takes it where Voxy still blits by its copy of the sphere's
     * ({@link SubFogClient#otherTerrainFog}).
     *
     * <p>(N43) With the fog type WATER (a swimmer, or an effect's fog under water or in her pocket) the end Voxy copies
     * is held inside Voxy's gate when this fog's end would reach the gate, or when this fog is too close for Voxy to
     * copy (Blindness's) ({@link SubFogClient#holdVoxyUnderWater}). It is written here, before Voxy's tail hook copies
     * it, and vanilla's end goes back at the tail ({@code vs_eureka$pocketFog}). The far plane tells the world's set-up
     * from Sodium's cloud set-up.
     */
    private static void vs_eureka$notTheSphere(final FogRenderer.FogMode fogMode, final FogType fogType,
        final float farPlaneDistance) {
        if (fogMode != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }
        final float start = RenderSystem.getShaderFogStart();
        final float end = RenderSystem.getShaderFogEnd();
        SubFogClient.otherTerrainFog(start, end, RenderSystem.getShaderFogColor());
        if (fogType == FogType.WATER && !SubAirClient.shaderPackInUse()) {
            final float held = SubFogClient.holdVoxyUnderWater(start, end, farPlaneDistance);
            if (!Float.isNaN(held)) {
                RenderSystem.setShaderFogEnd(held);
            }
        }
    }

    /**
     * Blindness and darkness outrank water in setupFog: with either on the entity the water branch never ran, and
     * the effect's own fog stands.
     */
    private static boolean vs_eureka$effectFog(final Camera camera) {
        return camera.getEntity() instanceof final LivingEntity living
            && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
    }
}
