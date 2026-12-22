package org.valkyrienskies.eureka.fabric.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.valkyrienskies.eureka.bottle.ThrownShipBottle;
import org.valkyrienskies.eureka.cannon.CannonMounts;

/**
 * A player leaving the game takes the Ship Bottles they still have in the air with them.
 *
 * <p>HEAD of {@code PlayerList.remove}, because that is the one place every way of leaving goes through -- quitting,
 * a kick, a dropped connection, a shutdown's {@code removeAll} -- and it is on the server thread, before the
 * {@code save(player)} it opens with. A bottle put in the inventory here is in the saved file.
 *
 * <p>Not Fabric's {@code ServerPlayConnectionEvents.DISCONNECT}: that usually fires from {@code channelInactive} on
 * the network thread, while the server thread is still ticking the very bottles it would be handing over, and
 * possibly before or after the player is saved. See {@link ThrownShipBottle#sendAllHome(ServerPlayer)}.
 */
@Mixin(PlayerList.class)
public class MixinPlayerListBottlesHome {

    @Inject(method = "remove", at = @At("HEAD"))
    private void vs_eureka$bottlesHome(final ServerPlayer player, final CallbackInfo ci) {
        ThrownShipBottle.sendAllHome(player);
        // (0.1.5) The same moment for a gunner ashore, whose seat would be saved with them.
        CannonMounts.standDown(player);
    }
}
