package org.valkyrienskies.eureka.fabric

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.network.FriendlyByteBuf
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
 *
 * 1.20.1 Fabric networking speaks raw channel bufs (ArmadaNetworkingFabric's style): the channel is just its id, the
 * blob rides as one byte array.
 */
object MarineNetworkingFabric {

    private val CLOUDS_RL: ResourceLocation = ResourceLocation(EurekaMod.MOD_ID, "marine_clouds")

    private fun wrap(data: ByteArray): FriendlyByteBuf = PacketByteBufs.create().also { it.writeByteArray(data) }

    /** Install the server's sender. Called from onInitialize; 1.20.1 has no payload type to register. */
    fun registerCommon() {
        MarineClouds.sender = { player, data ->
            if (ServerPlayNetworking.canSend(player, CLOUDS_RL)) ServerPlayNetworking.send(player, CLOUDS_RL, wrap(data))
        }
    }

    /** Register the client receiver, the per-tick drawing, and forgetting it all on leaving. Client initializer only. */
    @Environment(EnvType.CLIENT)
    fun registerClient() {
        // 1.20.1 runs this receiver on the netty thread: the bytes are read there and handed to the client thread in
        // arrival order (the same queue vanilla's own packets take), so a snapshot still reaches the level it was
        // sent for, and the tick's level check clears it after a dimension change.
        ClientPlayNetworking.registerGlobalReceiver(CLOUDS_RL) { client, _, buf, _ ->
            val data = buf.readByteArray()
            client.execute { MarineCloudsClient.receive(data) }
        }
        ClientTickEvents.END_WORLD_TICK.register(ClientTickEvents.EndWorldTick { MarineCloudsClient.tick(it) })
        ClientPlayConnectionEvents.DISCONNECT.register(
            ClientPlayConnectionEvents.Disconnect { _, _ -> MarineCloudsClient.reset() }
        )
    }
}
