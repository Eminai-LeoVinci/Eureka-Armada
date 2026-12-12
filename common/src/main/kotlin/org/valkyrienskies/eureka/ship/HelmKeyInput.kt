package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import org.valkyrienskies.mod.common.getLoadedShipManagingPos

/**
 * (N03)(halt) The server half of the helm keys: the Sway left and Sway right keys (the arrows by default) and Halt (H),
 * read on the client by the Fabric client's HelmKeys and sent as one byte of bits on path_action 17
 * (PathNetworkingFabric.ACTION_HELM_KEYS) when they change, and again every quarter second while any is held.
 *
 * Checked as VS2's own driving packet checks its sender (VSGamePackets): the player rides a controlling seat, and the
 * ship managing that seat's position has a control. The bits land on that control with a lease
 * ([EurekaShipControl.helmKeysUntil], [LEASE_TICKS] on), and her helm hands them to the physics only while a pilot sits
 * there and the lease runs (EurekaShipControl.updateInputHolds), so a dropped packet or a crash can never leave her
 * halted or swaying for more than a second. A pilot who stands up mid-halt leaves her to finish it and stay stopped
 * (EurekaShipControl.haltStands), rather than to take up a cruise again with nobody at the helm. Game thread.
 */
object HelmKeyInput {

    /**
     * The loaded ship managing [pos] in [level], for the client's halt readout: the fabric module cannot reach
     * VS2's top-level helpers from Kotlin on 1.21.x, so it asks here (speed build).
     */
    @JvmStatic
    fun shipAt(level: net.minecraft.world.level.Level, pos: net.minecraft.core.BlockPos) =
        level.getLoadedShipManagingPos(pos)

    /** Sway to starboard (Sway right, the right arrow by default; (Q/E sway) at a helm, Inventory, E by default). */
    const val SWAY_STARBOARD = 1

    /** Sway to port (Sway left, the left arrow by default; (Q/E sway) at a helm, Drop, Q by default). */
    const val SWAY_PORT = 2

    /** Halt: H, alone, held at the helm. */
    const val HALT = 4

    /**
     * A controller's D-pad up or down is held: the vertical the pad sends is a sway while she is under her sway gate,
     * as Space and V were before N03, until the controller pass (O1).
     */
    const val PAD_VERTICAL = 8

    private const val ALL = SWAY_STARBOARD or SWAY_PORT or HALT or PAD_VERTICAL

    /** How long a byte of helm keys holds, in game ticks. The client sends again every 5 while any is held. */
    const val LEASE_TICKS = 20L

    /** A byte of helm keys from [player]. */
    fun receive(level: ServerLevel, player: ServerPlayer, bits: Int) {
        val seat = player.vehicle as? ShipMountingEntity ?: return
        if (!seat.isController) return
        val ship = level.getLoadedShipManagingPos(seat.blockPosition()) ?: return
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return
        control.helmKeysIn = bits and ALL
        control.helmKeysUntil = level.gameTime + LEASE_TICKS
    }
}
