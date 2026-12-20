package org.valkyrienskies.eureka.fabric.client.compat.controlify.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.isxander.controlify.api.bind.InputBinding;
import dev.isxander.controlify.bindings.InputBindingImpl;
import dev.isxander.controlify.controller.input.InputComponent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.fabric.client.compat.controlify.GunSilence;

/**
 * (0.1.4) While the player mans a cannon, Controlify's own in-game actions on the gun's buttons do nothing: no hotbar
 * turn on the bumpers, no inventory, no radial, chat, drop or pick block on the D-pad, no attack or use on the triggers.
 * Controlify has no API for that (a binding's context only gates its own outputs, and its key emulation ignores even
 * that), so this zeroes the state each such binding reads from the pad, once a tick, right where it is read. Its
 * history then never rises: its native action and its emulated key both stay quiet, and rebinding is respected on both
 * sides, because the rule looks at what each binding is bound to. Which bindings, and for how long: GunSilence.
 *
 * Controlify 3.0.1+lts (the 1.21.1 and 1.21.11 builds alike): pushState calls Input.state(ControllerStateView) once,
 * at the head, and stores the float before the fake-press override and the history push (javap). Only Controlify
 * types in the target, so remap = false. Its own config, applied only with Controlify loaded (ControlifyMixinPlugin),
 * require 0: if a later Controlify moves this, GunSilence logs it on the first manned tick and undoes the actions
 * instead.
 */
@Mixin(value = InputBindingImpl.class, remap = false)
public abstract class MixinInputBindingImplGunSilence {

    @Shadow
    @Final
    private InputComponent inputComponent;

    /** This binding was silenced at the gun last tick and its button was still down: it stays silent until let go. */
    @Unique
    private boolean vs_eureka$gunHeld;

    @ModifyExpressionValue(
        method = "pushState",
        at = @At(
            value = "INVOKE",
            target = "Ldev/isxander/controlify/bindings/input/Input;state(Ldev/isxander/controlify/controller/input/ControllerStateView;)F"
        )
    )
    private float vs_eureka$silenceAtGun(float raw) {
        boolean silence = GunSilence.silence((InputBinding) (Object) this, inputComponent, raw, vs_eureka$gunHeld);
        // (0.1.4) "Let go" is below GunSilence.stickyRelease, not exactly 0: an analog trigger can rest a hair above 0.
        vs_eureka$gunHeld = silence && raw > GunSilence.stickyRelease(inputComponent);
        return silence ? 0f : raw;
    }
}
