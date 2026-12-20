package org.valkyrienskies.eureka.fabric.client

import org.valkyrienskies.eureka.ship.KelpMowerMode

/**
 * (0.1.4) What this client knows of the server's kelp mower mode (the `kelpMower` setting), from the `kelp_mower`
 * payload (KelpMowerNetworkingFabric): sent as we join a server, and again whenever an operator changes it with
 * /armada kelp-mower. Read it to decide whether to hide the kelp and seagrass inside a ship's dry air: only in
 * [KelpMowerMode.OCCLUDE] are they left standing there for the client to hide. The server cuts them in
 * [KelpMowerMode.ON], and in [KelpMowerMode.OFF] they stay visible.
 *
 * Starts, and goes back to on leaving a server, at [KelpMowerMode.ON]: nothing to hide until a server says otherwise.
 * Written on the client thread, read on the render thread (the same thread on this client).
 */
object KelpMowerClient {

    @JvmStatic
    @Volatile
    var mode: KelpMowerMode = KelpMowerMode.ON

    /** True while the server leaves kelp and seagrass for the client to hide inside dry air. */
    @JvmStatic
    val occlude: Boolean get() = mode == KelpMowerMode.OCCLUDE

    @JvmStatic
    fun reset() {
        mode = KelpMowerMode.ON
    }
}
