package org.valkyrienskies.eureka.ship

import org.valkyrienskies.eureka.EurekaConfig

/**
 * What kind of vessel a ship is, and therefore which settings block it steers by.
 *
 * (N38) A ship is classified from WHERE SHE IS and what she is built out of, not from anything the player declares:
 *
 * ```
 *   a submarine under water, until a share of her is out    -> SUBMARINE
 *   balloons aboard, and clear of the water                 -> AIRSHIP
 *   in the water, whatever carries her (balloons-only too)  -> BOAT
 *   no balloons                                             -> BOAT (a bare hull has to steer by something)
 * ```
 *
 * The classification runs on the physics thread in [EurekaShipControl.physTick], off the same pooled block
 * counts the rest of the control law uses -- so a welded armada is one vessel with one category, taken from
 * the whole formation's floaters and balloons rather than the flagship's.
 *
 * Both switches run on hysteresis, so a ship skimming the surface cannot flicker between two sets of handling: a ship
 * with balloons goes wet the moment she touches water and dry only once she is fully clear of it, and a submarine
 * stays one until EurekaConfig.SERVER.submarineSurfaceShare of her height is out of the water.
 *
 * @see EurekaConfig.BOAT for what is and is not per-category -- in short, categories change how a ship
 * HANDLES and never how much it floats, because a hybrid changes category in mid-air.
 */
enum class ControlProfile {
    BOAT,
    AIRSHIP,

    /**
     * Underwater handling (N38): a submarine -- a dry interior of sub air, filled at assembly, and her helm's
     * Submarine box -- that has gone wholly under water ([EurekaShipControl.fullySubmerged], pooled) and has not since
     * risen until EurekaConfig.SERVER.submarineSurfaceShare of her height is out of it, so a periscope or a low
     * conning tower above the surface leaves her one (her whole height counts, a tower's included). The depth hold
     * owns the vertical axis while this is live; see [EurekaShipControl.physTick].
     */
    SUBMARINE;

    /** The settings block a ship of this category reads its handling off. */
    val preset: EurekaConfig.ShipHandling
        get() = when (this) {
            BOAT -> EurekaConfig.BOAT
            AIRSHIP -> EurekaConfig.AIRSHIP
            SUBMARINE -> EurekaConfig.SUBMARINE
        }

    companion object {
        /**
         * Classify a vessel (N38). [wet] is her water contact and [dived] whether she is a submarine under water
         * (EurekaShipControl's subDived); the caller owns the hysteresis of both. [balloons] is in whole blocks,
         * matching the field on [EurekaShipControl]; only its sign is read here.
         */
        @JvmStatic
        fun classify(balloons: Int, wet: Boolean, dived: Boolean = false): ControlProfile = when {
            // Under water with a dry interior to breathe in: a submarine, whatever else it carries. A hull
            // that is under water WITHOUT one is not steering anything -- it is sinking, and stays a boat.
            dived -> SUBMARINE
            // Clear of the water with balloons aboard. On the water she is a boat, whatever carries her there.
            balloons > 0 && !wet -> AIRSHIP
            else -> BOAT
        }
    }
}
