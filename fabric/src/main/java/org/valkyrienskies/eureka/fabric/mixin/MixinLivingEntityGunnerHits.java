package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.valkyrienskies.eureka.crew.GunnerMounts;
import org.valkyrienskies.eureka.pirate.PirateGunnerDismount;

/**
 * (0.1.4) Pirate gunners leave their guns when a player fights them ({@link PirateGunnerDismount} decides who and when).
 *
 * <p>1.21.x hangs this off Fabric's ServerLivingEntityEvents.AFTER_DAMAGE, which Fabric API 0.92.6 (1.20.1) does not
 * have (its entity events stop at ALLOW_DAMAGE / ALLOW_DEATH / AFTER_DEATH, javap). This is the same moment: the RETURN
 * of {@code LivingEntity.hurt(DamageSource, float)} (javap, merged 1.20.1) when it returned true -- the hit landed, a
 * top-up inside the hurt cooldown included, and a shield did not take it (1.20.1's hurt returns false for a blocked
 * hit) -- and the target is not dead or dying, so a killing blow, which needs no dismount, never arrives. Server side
 * only, and the filter in front is two cheap checks, since it runs for every hit on every living thing.
 */
@Mixin(LivingEntity.class)
public abstract class MixinLivingEntityGunnerHits {

    @Inject(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", at = @At("RETURN"))
    private void vs_eureka$gunnerHit(final DamageSource source, final float amount,
        final CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) return;
        final LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof final Mob mob) || !(self.level() instanceof ServerLevel)) return;
        if (!mob.getTags().contains(GunnerMounts.GUNNER_TAG) || mob.isDeadOrDying()) return;
        PirateGunnerDismount.INSTANCE.onHurt(mob, source, amount, false);
    }
}
