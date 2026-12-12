package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.fabric.client.SubAirClient;
import org.valkyrienskies.eureka.fabric.client.SubFogClient;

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
 * <p>(N41) Without a shaderpack those two numbers are the plain sea around a clarity sphere ({@link SubFogClient}):
 * the sea near the submarine is thinner, the more so the nearer her middle, so the water around her reads far
 * further than a swimmer sees, and what lies past the sphere is as hidden as before. It applies from inside her
 * pocket, where the start is held past her interior by her measured size, and from a third-person camera swung out
 * into the sea while the player is in her pocket or at her wheel. Under a shaderpack the plain start and end stand,
 * from inside the pocket only, as before.
 *
 * <p>(N43) Everywhere else, without a shaderpack, vanilla's water fog is handed on to SubFogClient.afterLods. Voxy,
 * with its "Enable environmental fog" off, wipes that fog, and afterLods puts it back.
 */
@Mixin(WaterFogEnvironment.class)
public abstract class MixinWaterFogEnvironmentSubAir {

    @Inject(method = "setupFog", at = @At("TAIL"))
    private void vs_eureka$pocketFog(final FogData data, final Camera camera, final ClientLevel level,
        final float renderDistance, final DeltaTracker delta, final CallbackInfo ci) {
        if (SubAirClient.shaderPackInUse()) {
            if (!SubAirClient.fogPocket()) {
                return;
            }
            final float start = (float) Math.max(0.0, EurekaConfig.CLIENT.getSubmarineFogStart());
            final float end = (float) Math.max(start + 1.0, EurekaConfig.CLIENT.getSubmarineFogEnd());
            data.environmentalStart = start;
            data.environmentalEnd = end;
            data.skyEnd = end;
            data.cloudEnd = end;
            return;
        }
        // (N41) No cap on the end: past the render distance vanilla's own render-distance fog closes in all the same,
        // and an LOD mod that takes that fog over is answered after its hook (MixinFogRendererSubFogSphere).
        final float[] fog = SubFogClient.waterFog(SubAirClient.fogPocket(), Float.POSITIVE_INFINITY, true);
        if (fog == null) {
            // (N43) No sub's sphere, so this is vanilla's sea. Voxy may wipe it next, and afterLods puts it back.
            SubFogClient.plainWaterFog(data.environmentalStart, data.environmentalEnd);
            return;
        }
        data.environmentalStart = fog[0];
        data.environmentalEnd = fog[1];
        data.skyEnd = fog[1];
        data.cloudEnd = fog[1];
    }
}
