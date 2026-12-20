package org.valkyrienskies.eureka.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalDoubleRef;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.core.api.ships.Ship;
import org.valkyrienskies.eureka.ship.ShipInfluence;

/**
 * (0.1.4) Sizes the VS2 port's influence border per ship (the client setting dynamicInfluence): how far past a hull an
 * airborne player stays carried. See {@link ShipInfluence#dynamicExtend} for the size and {@link ShipInfluence#faceShift}
 * for how it is applied.
 *
 * <p>The carry test in {@code EntityDragger.dragEntitiesWithShips} (VS2 port, Kotlin) reads the carried ship's id once,
 * to look up her helm direction, and then the six {@code VSClientConfig.Client.getInfluenceExtend*()} getters; none of
 * the seven calls appears anywhere else in that method (javap -c on the td.20 jars, fc1e262e26 and 539941e906, 12-16).
 * The id call is wrapped to note the ship's face shift in a {@code @Share}d local, and Front, Back, Left, Right and Top
 * each come back as the configured value plus that shift. Bottom is left as configured. Front/Back/Left/Right still go
 * through the port's helm rotation afterwards, which no longer matters for the shift since it is the same on all four.
 *
 * <p>A HEAD hook alone could only have made the border SMALLER: the port's own gate runs after it and lets go of anyone
 * outside its fixed box. {@code remap = false}: VS2 classes, and the target descriptors hold no Minecraft type.
 * {@code require = 0} on both, because official VS2 has no such getters: if either fails to apply the border is simply
 * the configured one (an unset share reads 0, no shift). ShipInfluence logs one line the first time the hook runs.
 * Runs on both sides: the server and the client each carry their own players.
 */
@Mixin(targets = "org.valkyrienskies.mod.common.util.EntityDragger", remap = false)
public abstract class MixinEntityDraggerDynamicInfluence {

    @WrapOperation(
        method = "dragEntitiesWithShips(Ljava/lang/Iterable;Z)V",
        at = @At(value = "INVOKE", target = "Lorg/valkyrienskies/core/api/ships/Ship;getId()J"),
        require = 0
    )
    private long vs_eureka$noteCarriedShip(final Ship ship, final Operation<Long> original,
        @Share("vs_eureka$influenceShift") final LocalDoubleRef shift) {
        ShipInfluence.noteDraggerHook();
        // Set on every pass, 0 included: the share lives for the whole method, which loops over every entity.
        shift.set(ShipInfluence.faceShift(ship));
        return original.call(ship);
    }

    @ModifyExpressionValue(
        method = "dragEntitiesWithShips(Ljava/lang/Iterable;Z)V",
        at = {
            @At(value = "INVOKE", target = "Lorg/valkyrienskies/mod/common/config/VSClientConfig$Client;getInfluenceExtendFront()D"),
            @At(value = "INVOKE", target = "Lorg/valkyrienskies/mod/common/config/VSClientConfig$Client;getInfluenceExtendBack()D"),
            @At(value = "INVOKE", target = "Lorg/valkyrienskies/mod/common/config/VSClientConfig$Client;getInfluenceExtendLeft()D"),
            @At(value = "INVOKE", target = "Lorg/valkyrienskies/mod/common/config/VSClientConfig$Client;getInfluenceExtendRight()D"),
            @At(value = "INVOKE", target = "Lorg/valkyrienskies/mod/common/config/VSClientConfig$Client;getInfluenceExtendTop()D")
        },
        require = 0
    )
    private double vs_eureka$dynamicFace(final double configured,
        @Share("vs_eureka$influenceShift") final LocalDoubleRef shift) {
        return configured + shift.get();
    }
}
