package org.valkyrienskies.eureka.fabric.mixin.client;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.fabric.client.DynamicInfluenceBorder;

/**
 * (0.1.4) While dynamicInfluence is on, the VS2 port's influence-border wireframe ({@code /vs influence-border true}) is
 * drawn by Armada instead ({@link DynamicInfluenceBorder}): VS2's renderer reads the six faces once, before its loop
 * over the ships, so a per-ship border cannot be fed into it. Armada draws in its place, inside the same
 * AFTER_ENTITIES callback, so the two never both draw.
 *
 * <p>Target: the port's private {@code ShipInfluenceBorderRenderer.render(WorldRenderContext)} (Kotlin object, VS2
 * fabric module; javap on the td.20 jars, 12-16; on 1.21.11 its argument is rendering.v1.world.WorldRenderContext, javap
 * of the 2.4.205 jar). {@code remap = false}: a VS2 class, and WorldRenderContext is a
 * Fabric API name, never remapped. {@code @Pseudo} and {@code require = 0}: official VS2 has no such class, and should
 * it fail to apply VS2 simply draws its own fixed box.
 */
@Pseudo
@Mixin(targets = "org.valkyrienskies.mod.fabric.common.ShipInfluenceBorderRenderer", remap = false)
public abstract class MixinShipInfluenceBorderRenderer {

    @Inject(
        method = "render(Lnet/fabricmc/fabric/api/client/rendering/v1/world/WorldRenderContext;)V",
        at = @At("HEAD"),
        cancellable = true,
        require = 0
    )
    private void vs_eureka$drawDynamicBorder(final WorldRenderContext context, final CallbackInfo ci) {
        if (!EurekaConfig.CLIENT.getDynamicInfluence()) return;
        DynamicInfluenceBorder.render(context);
        ci.cancel();
    }
}
