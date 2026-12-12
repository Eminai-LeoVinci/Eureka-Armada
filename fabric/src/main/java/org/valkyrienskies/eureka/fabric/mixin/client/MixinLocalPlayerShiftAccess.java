package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Write access to the SHIFT a player last sent from off a seat, so HelmShift can have it sent afresh when a helm's
 * dismount cuts its pulse short (12-08 review). Off a seat, 1.20.1 and 1.21.1 send SHIFT to the server only when it
 * differs from this field, which a seated player never updates: an attack or an entity click made during the pulse
 * carried the pulse's SHIFT to the server after the helm had cleared it, no release followed, and the server kept
 * the player crouched until they next tapped SHIFT.
 */
@Mixin(LocalPlayer.class)
public interface MixinLocalPlayerShiftAccess {

    @Accessor("wasShiftKeyDown")
    void vs_eureka_setWasShiftKeyDown(boolean value);
}
