package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.fabric.client.CannonKeyYield;

/**
 * (0.1.4) Keeps the cannon controls from taking their keys away from vanilla. See {@link CannonKeyYield}.
 *
 * <p>{@code resetMapping} rebuilds the one-binding-per-key map from every binding, after the options load and after
 * every rebind in Controls; whichever binding it happens to put last on a key wins it. Straight after, the cannon
 * bindings hand their keys back.
 */
@Mixin(KeyMapping.class)
public class MixinKeyMappingCannonYield {

    @Inject(method = "resetMapping", at = @At("TAIL"))
    private static void vs_eureka$yieldCannonKeys(final CallbackInfo ci) {
        CannonKeyYield.INSTANCE.yieldNow();
    }
}
