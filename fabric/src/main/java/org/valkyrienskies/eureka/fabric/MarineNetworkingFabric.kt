package org.valkyrienskies.eureka.fabric

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.ship.MarineClouds
import org.valkyrienskies.eureka.ship.MarineCloudsClient

/**
 * (0.1.4) The wire for the lingering ship potions' clouds ([MarineClouds]).
 *
 *  - `marine_clouds` (server to client): one level's snapshot, laid out by MarineClouds.send and read by
 *    [MarineCloudsClient.receive] -- the hulls carrying a cloud with how long each effect has left, and the free clouds
 *    on the water. Sent to the players of that level at once when something changes, once a second while there is
 *    anything to show, and once more empty when nothing is left. A few dozen bytes; the trail behind a moving ship is
 *    not sent, the client drops its own by the server's rule.
 *
 * The client draws its clouds once a client world tick and forgets them on leaving a server.
 */
object MarineNetworkingFabric {

    private val CLOUDS_TYPE = CustomPacketPayload.Type<CloudsPayload>(
        ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "marine_clouds")
    )

    private val CLOUDS_CODEC: StreamCodec<FriendlyByteBuf, CloudsPayload> =
        StreamCodec.composite(ByteBufCodecs.BYTE_ARRAY, CloudsPayload::data) { CloudsPayload(it) }

    /** An opaque blob, so the plain BYTE_ARRAY codec does; the layout is MarineClouds'. */
    class CloudsPayload(val data: ByteArray) : CustomPacketPayload {
        override fun type() = CLOUDS_TYPE
    }

    /** Register the payload type on both sides, and install the server's sender. Called from onInitialize. */
    fun registerCommon() {
        PayloadTypeRegistry.playS2C().register(CLOUDS_TYPE, CLOUDS_CODEC)
        MarineClouds.sender = { player, data ->
            if (ServerPlayNetworking.canSend(player, CLOUDS_TYPE)) ServerPlayNetworking.send(player, CloudsPayload(data))
        }
    }

    /** Register the client receiver, the per-tick drawing, and forgetting it all on leaving. Client initializer only. */
    @Environment(EnvType.CLIENT)
    fun registerClient() {
        // Fabric already calls this on the render thread, in packet order. Handed on through client().execute it was
        // queued behind the rest of the frame's packets, so a snapshot drained with a respawn could land in the NEXT
        // dimension's level; read here, it reaches the level it was sent for, and the tick's level check clears it after.
        // (1.20.1's FriendlyByteBuf receiver runs on the netty thread, so client.execute stays right there.)
        ClientPlayNetworking.registerGlobalReceiver(CLOUDS_TYPE) { payload, _ ->
            MarineCloudsClient.receive(payload.data)
        }
        ClientTickEvents.END_WORLD_TICK.register(ClientTickEvents.EndWorldTick { MarineCloudsClient.tick(it) })
        ClientPlayConnectionEvents.DISCONNECT.register(
            ClientPlayConnectionEvents.Disconnect { _, _ -> MarineCloudsClient.reset() }
        )
    }
}
