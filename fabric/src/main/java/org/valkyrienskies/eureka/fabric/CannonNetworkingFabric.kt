package org.valkyrienskies.eureka.fabric

import io.netty.buffer.Unpooled
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.core.BlockPos
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.cannon.CannonMounts
import org.valkyrienskies.eureka.fabric.client.CannonClient
import org.valkyrienskies.eureka.item.RoundEnchants
import org.valkyrienskies.eureka.item.RoundKind

/**
 * (0.1.4) The wire for players manning cannons ([CannonMounts]).
 *
 *  - `cannon_input` (client to server): one gunner control -- an action byte and up to two argument bytes. The server
 *    applies it to the gun the sender is sitting at, and nothing else, so the packet carries no position. The one
 *    exception is (0.1.4) [LAY_AT], SHIFT + scroll at a gun the sender is NOT manning, which appends the gun's block
 *    position as 8 more bytes; the server checks reach and everything else itself (CannonMounts.layAt).
 *  - `cannon_view` (server to client): the gunner's HUD line, and whether they are manning a gun at all.
 *  - `cannon_ammo` (server to client): the ammo menu's contents, answering the A key.
 *
 * Byte layouts are hand-written like the rest of Armada's payloads; the action numbers are the wire format, append only.
 */
object CannonNetworkingFabric {

    const val FIRE: Byte = 0
    const val TRAVERSE: Byte = 1
    const val ELEVATE: Byte = 2
    const val CHARGE: Byte = 3
    const val AMMO_MENU: Byte = 4
    const val AMMO_PICK: Byte = 5
    const val RESTOCK: Byte = 6

    /**
     * (0.1.4) SHIFT + scroll while looking at a gun, not manning it: [a] is the step (+1 up, -1 down), and bytes 3 to 10
     * are the block position looked at (BlockPos.asLong, big-endian). The array is variable length and an older server
     * ignores an action it does not know, so no new payload type was needed.
     */
    const val LAY_AT: Byte = 7

    /** (0.1.4) A [LAY_AT] packet's length: action, step, a spare byte, then the 8-byte position. */
    private const val LAY_AT_SIZE = 11

    private val INPUT_TYPE = CustomPacketPayload.Type<InputPayload>(rl("cannon_input"))
    private val VIEW_TYPE = CustomPacketPayload.Type<ViewPayload>(rl("cannon_view"))
    private val AMMO_TYPE = CustomPacketPayload.Type<AmmoPayload>(rl("cannon_ammo"))

    private val INPUT_CODEC: StreamCodec<FriendlyByteBuf, InputPayload> =
        StreamCodec.composite(ByteBufCodecs.BYTE_ARRAY, InputPayload::data) { InputPayload(it) }
    private val VIEW_CODEC: StreamCodec<FriendlyByteBuf, ViewPayload> =
        StreamCodec.composite(ByteBufCodecs.BYTE_ARRAY, ViewPayload::data) { ViewPayload(it) }
    private val AMMO_CODEC: StreamCodec<FriendlyByteBuf, AmmoPayload> =
        StreamCodec.composite(ByteBufCodecs.BYTE_ARRAY, AmmoPayload::data) { AmmoPayload(it) }

    class InputPayload(val data: ByteArray) : CustomPacketPayload {
        override fun type() = INPUT_TYPE
    }

    class ViewPayload(val data: ByteArray) : CustomPacketPayload {
        override fun type() = VIEW_TYPE
    }

    class AmmoPayload(val data: ByteArray) : CustomPacketPayload {
        override fun type() = AMMO_TYPE
    }

    private fun rl(path: String) = ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, path)

    /** Register the payload types on both sides, and install the server's senders. Called from onInitialize. */
    fun registerCommon() {
        PayloadTypeRegistry.playC2S().register(INPUT_TYPE, INPUT_CODEC)
        PayloadTypeRegistry.playS2C().register(VIEW_TYPE, VIEW_CODEC)
        PayloadTypeRegistry.playS2C().register(AMMO_TYPE, AMMO_CODEC)
        CannonMounts.viewSender = { player, view -> sendView(player, view) }
        CannonMounts.ammoSender = { player, menu -> sendAmmo(player, menu) }
    }

    /** Register the server receiver. Fabric runs it on the server thread. */
    fun registerServer() {
        ServerPlayNetworking.registerGlobalReceiver(INPUT_TYPE) { payload, context ->
            val player = context.player()
            val data = payload.data
            if (data.isEmpty() || player.isSpectator) return@registerGlobalReceiver
            val a = data.getOrNull(1)?.toInt() ?: 0
            val b = data.getOrNull(2)?.toInt() ?: 0
            when (data[0]) {
                FIRE -> CannonMounts.fire(player, struck = a == 1)
                TRAVERSE -> CannonMounts.traverse(player, a)
                ELEVATE -> CannonMounts.elevate(player, a)
                CHARGE -> CannonMounts.charge(player, a)
                AMMO_MENU -> CannonMounts.ammoMenu(player)
                // (0.1.5) The round's enchantments follow the three bytes, as text; none for a plain one.
                AMMO_PICK -> if (data.size <= 3 + RoundEnchants.MAX_SIGNATURE) {
                    CannonMounts.pickAmmo(player, a, b, String(data, minOf(3, data.size), maxOf(0, data.size - 3), Charsets.UTF_8))
                }
                RESTOCK -> CannonMounts.restock(player, fromMenu = a == 1)
                LAY_AT -> if (data.size >= LAY_AT_SIZE) CannonMounts.layAt(player, BlockPos.of(readLong(data, 3)), a)
            }
        }
    }

    /** Register the client receivers. Client initializer only. */
    @Environment(EnvType.CLIENT)
    fun registerClient() {
        ClientPlayNetworking.registerGlobalReceiver(VIEW_TYPE) { payload, context ->
            val view = runCatching { decodeView(payload.data) }.getOrNull() ?: return@registerGlobalReceiver
            context.client().execute { CannonClient.onView(view.takeIf { it.seatId >= 0 }) }
        }
        ClientPlayNetworking.registerGlobalReceiver(AMMO_TYPE) { payload, context ->
            val menu = runCatching { decodeAmmo(payload.data) }.getOrNull() ?: return@registerGlobalReceiver
            context.client().execute { CannonClient.onAmmo(menu) }
        }
    }

    /** Client: send one gunner control. */
    @Environment(EnvType.CLIENT)
    fun send(action: Byte, a: Int = 0, b: Int = 0) {
        if (!ClientPlayNetworking.canSend(INPUT_TYPE)) return
        ClientPlayNetworking.send(InputPayload(byteArrayOf(action, a.toByte(), b.toByte())))
    }

    /** (0.1.5) Client: switch the gun to [round] ([AMMO_PICK]). */
    @Environment(EnvType.CLIENT)
    fun sendPick(round: RoundKind) {
        if (!ClientPlayNetworking.canSend(INPUT_TYPE)) return
        ClientPlayNetworking.send(
            InputPayload(
                byteArrayOf(AMMO_PICK, round.ball.ordinal.toByte(), round.charge.ordinal.toByte()) +
                    round.enchants.toByteArray(Charsets.UTF_8)
            )
        )
    }

    /** (0.1.4) Client: lay the gun at [pos] one step ([direction] +1 up, -1 down) without manning it ([LAY_AT]). */
    @Environment(EnvType.CLIENT)
    fun sendLayAt(pos: BlockPos, direction: Int) {
        if (!ClientPlayNetworking.canSend(INPUT_TYPE)) return
        val data = ByteArray(LAY_AT_SIZE)
        data[0] = LAY_AT
        data[1] = direction.toByte()
        val packed = pos.asLong()
        for (i in 0 until 8) data[3 + i] = (packed ushr (56 - 8 * i)).toByte()
        ClientPlayNetworking.send(InputPayload(data))
    }

    /** (0.1.4) The big-endian long at [offset] in [data], as [sendLayAt] wrote it. */
    private fun readLong(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (data[offset + i].toLong() and 0xFF)
        return value
    }

    private fun sendView(player: ServerPlayer, view: CannonMounts.View?) {
        if (!ServerPlayNetworking.canSend(player, VIEW_TYPE)) return
        val buf = FriendlyByteBuf(Unpooled.buffer())
        if (view == null) {
            buf.writeVarInt(-1)
        } else {
            buf.writeVarInt(view.seatId)
            buf.writeByte(view.charge)
            buf.writeByte(view.traverse)
            buf.writeByte(view.elevation)
            buf.writeVarInt(view.reloadLeft)
            buf.writeByte(view.roundBall)
            buf.writeByte(view.roundCharge)
            buf.writeVarInt(view.rounds)
            buf.writeVarInt(view.powder)
            buf.writeUtf(view.roundEnchants.take(RoundEnchants.MAX_SIGNATURE))
        }
        ServerPlayNetworking.send(player, ViewPayload(bytes(buf)))
    }

    private fun sendAmmo(player: ServerPlayer, menu: CannonMounts.AmmoMenu) {
        if (!ServerPlayNetworking.canSend(player, AMMO_TYPE)) return
        val buf = FriendlyByteBuf(Unpooled.buffer())
        buf.writeByte(menu.charge)
        buf.writeByte(menu.chosenBall)
        buf.writeByte(menu.chosenCharge)
        buf.writeVarInt(menu.reloadTenths.size)
        for (t in menu.reloadTenths) buf.writeVarInt(t)
        buf.writeUtf(menu.chosenEnchants.take(RoundEnchants.MAX_SIGNATURE))
        val offers = menu.offers.take(MAX_OFFERS)
        buf.writeVarInt(offers.size)
        for (offer in offers) {
            buf.writeByte(offer.ball)
            buf.writeByte(offer.charge)
            buf.writeVarInt(offer.count)
            buf.writeUtf(offer.enchants.take(RoundEnchants.MAX_SIGNATURE))
        }
        ServerPlayNetworking.send(player, AmmoPayload(bytes(buf)))
    }

    private fun decodeView(data: ByteArray): CannonMounts.View {
        val buf = FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        val seat = buf.readVarInt()
        if (seat < 0) {
            return CannonMounts.View(
                -1, 1, EurekaProperties.TRAVERSE_CENTRE, EurekaProperties.ELEVATION_LEVEL, 0, -1, -1, 0, 0
            )
        }
        return CannonMounts.View(
            seatId = seat,
            charge = buf.readByte().toInt(),
            traverse = buf.readByte().toInt(),
            elevation = buf.readByte().toInt(),
            reloadLeft = buf.readVarInt(),
            roundBall = buf.readByte().toInt(),
            roundCharge = buf.readByte().toInt(),
            rounds = buf.readVarInt(),
            powder = buf.readVarInt(),
            roundEnchants = buf.readUtf(RoundEnchants.MAX_SIGNATURE)
        )
    }

    private fun decodeAmmo(data: ByteArray): CannonMounts.AmmoMenu {
        val buf = FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        val charge = buf.readByte().toInt()
        val chosenBall = buf.readByte().toInt()
        val chosenCharge = buf.readByte().toInt()
        val reloads = IntArray(buf.readVarInt().coerceIn(0, 8)) { buf.readVarInt() }
        val chosenEnchants = buf.readUtf(RoundEnchants.MAX_SIGNATURE)
        val n = buf.readVarInt().coerceIn(0, MAX_OFFERS)
        val offers = ArrayList<CannonMounts.AmmoOffer>(n)
        repeat(n) {
            offers.add(
                CannonMounts.AmmoOffer(
                    buf.readByte().toInt(), buf.readByte().toInt(), buf.readVarInt(), buf.readUtf(RoundEnchants.MAX_SIGNATURE)
                )
            )
        }
        return CannonMounts.AmmoMenu(charge, chosenBall, chosenCharge, reloads, offers, chosenEnchants)
    }

    /** (0.1.5) The most kinds of round one ammo menu lists: enchantments make far more kinds than there are items. */
    private const val MAX_OFFERS = 128

    private fun bytes(buf: FriendlyByteBuf): ByteArray {
        val out = ByteArray(buf.readableBytes())
        buf.readBytes(out)
        return out
    }
}
