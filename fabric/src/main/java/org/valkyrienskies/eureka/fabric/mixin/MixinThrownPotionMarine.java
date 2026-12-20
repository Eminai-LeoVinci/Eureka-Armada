package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.ship.ShipMarine;

/**
 * (0.1.4) A splash or lingering ship potion works on the ship it lands on ({@link ShipMarine#potionLanded}). At the
 * head of onHit, server side, before vanilla's own handling: a marine potion has no effects, so vanilla only plays its
 * coloured burst and discards it, which still happens.
 *
 * <p>1.21.11: splash and lingering are two entities (ThrownSplashPotion, ThrownLingeringPotion) sharing
 * AbstractThrownPotion, whose onHit(HitResult) both take as it is (javap).
 */
@Mixin(AbstractThrownPotion.class)
public abstract class MixinThrownPotionMarine {

    @Inject(method = "onHit(Lnet/minecraft/world/phys/HitResult;)V", at = @At("HEAD"))
    private void vs_eureka$marineLanded(final HitResult hit, final CallbackInfo ci) {
        final AbstractThrownPotion self = (AbstractThrownPotion) (Object) this;
        if (self.level() instanceof ServerLevel level) ShipMarine.potionLanded(level, self.getItem(), hit, self.getOwner());
    }
}
