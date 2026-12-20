package org.valkyrienskies.eureka.fabric

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.fabric.client.KelpMowerClient
import org.valkyrienskies.eureka.ship.KelpMowerMode
import org.valkyrienskies.eureka.ship.ShipPlantMower

/**
 * (0.1.4) The wire for the server's kelp mower mode ([ShipPlantMower], the `kelpMower` setting).
 *
 *  - `kelp_mower` (server to client): one byte, the [KelpMowerMode] ordinal. Sent to each player as they join, and to
 *    everyone when /armada kelp-mower changes it. Clients need it for [KelpMowerMode.OCCLUDE], where they hide the kelp
 *    and seagrass standing inside a ship's dry air themselves; they keep it in [KelpMowerClient].
 *
 * An ordinal this build does not know (a newer server) is ignored, leaving the client on what it had.
 */
object KelpMowerNetworkingFabric {

    private val MODE_TYPE = CustomPacketPayload.Type<ModePayload>(
        ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "kelp_mower")
    )

    private val MODE_CODEC: StreamCodec<FriendlyByteBuf, ModePayload> =
        StreamCodec.composite(ByteBufCodecs.BYTE, ModePayload::mode) { ModePayload(it) }

    class ModePayload(val mode: Byte) : CustomPacketPayload {
        override fun type() = MODE_TYPE
    }

    /** Register the payload type on both sides, and install the server's sender. Called from onInitialize. */
    fun registerCommon() {
        PayloadTypeRegistry.playS2C().register(MODE_TYPE, MODE_CODEC)
        ShipPlantMower.modeSender = { player, mode -> send(player, mode) }
    }

    /** Register the client receiver, and forget the mode on leaving a server. Client initializer only. */
    @Environment(EnvType.CLIENT)
    fun registerClient() {
        ClientPlayNetworking.registerGlobalReceiver(MODE_TYPE) { payload, context ->
            val mode = KelpMowerMode.of(payload.mode.toInt()) ?: return@registerGlobalReceiver
            context.client().execute { KelpMowerClient.mode = mode }
        }
        ClientPlayConnectionEvents.DISCONNECT.register(
            ClientPlayConnectionEvents.Disconnect { _, _ -> KelpMowerClient.reset() }
        )
    }

    private fun send(player: ServerPlayer, mode: KelpMowerMode) {
        if (!ServerPlayNetworking.canSend(player, MODE_TYPE)) return
        ServerPlayNetworking.send(player, ModePayload(mode.ordinal.toByte()))
    }
}
