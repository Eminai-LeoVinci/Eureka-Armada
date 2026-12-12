package org.valkyrienskies.eureka.ship

import com.mojang.logging.LogUtils
import org.valkyrienskies.mod.common.config.VSGameConfig
import java.util.concurrent.ConcurrentHashMap

/**
 * (N37) How much of VS2's ocean swell each ship feels, as a share of it: what lets a dived submarine ride out the bob.
 *
 * VS2 bobs every hull touching the sea on its ocean waves (its WaveBuoyancyAttachment) at full strength whatever her
 * depth, so a dived submarine heaved and rocked as on the surface, and the bob's damping took two thirds of any rise
 * or dive her depth hold asked of her. A submarine's lead (EurekaShipControl.physTick) writes her formation's share
 * here every physics tick while she is dived -- submarineWaveShare with her top just under the water, fading with
 * depth -- and the fabric mixin MixinWaveBuoyancySubmarine scales the bob's force on each hull by it.
 *
 * A ship with no entry feels the whole swell, so the map holds dived hulls only: an entry goes as the share eases back
 * to 1, or as the hull leaves the formation, or as her lead loses her wheel, and any entry her lead stops renewing
 * lapses after a lease of two seconds. At SERVER_STOPPED [reset] empties the map: the next world hands the same ship
 * ids out again, and a ship there must not inherit a share.
 * Written and read on the physics thread, in a concurrent map all the same,
 * since the lead and the hulls she writes for need not tick in step.
 */
object SubWaves {

    private val LOGGER = LogUtils.getLogger()

    // (N37 review) Each share is leased: her lead renews it every physics tick (publishSubWaves), and one not renewed
    // for SHARE_LEASE_NS is dropped where it is read -- a lead that stops ticking without handing the swell back (her
    // ship deleted along with her wheel, a lead bottled or deleted with children aboard) leaves no hull on a share.
    private class Share(@JvmField val scale: Double, @JvmField val stamp: Long)

    private const val SHARE_LEASE_NS = 2_000_000_000L

    private val scales = ConcurrentHashMap<Long, Share>()

    // Set once VS2 turns out to have no ocean waves (a build without them): the damping reads 0 from then on.
    @Volatile
    private var wavesMissing = false

    // (N37 review) Whether the mixin has run at all (it is [scale]'s only caller), and whether its absence has been
    // logged: a require = 0 hook that fails to apply leaves no other trace (checkHook).
    @Volatile
    private var hookSeen = false
    @Volatile
    private var hookWarned = false

    /** The share of the swell ship [shipId] feels: 1, all of it, unless a dived submarine's lead has set one. */
    @JvmStatic
    fun scale(shipId: Long): Double {
        if (!hookSeen) hookSeen = true
        if (scales.isEmpty()) return 1.0
        val e = scales[shipId] ?: return 1.0
        if (System.nanoTime() - e.stamp > SHARE_LEASE_NS) {
            scales.remove(shipId, e)
            return 1.0
        }
        return e.scale
    }

    /** Sets [shipId]'s share of the swell, 0..1. */
    fun set(shipId: Long, scale: Double) {
        scales[shipId] = Share(scale.coerceIn(0.0, 1.0), System.nanoTime())
    }

    /** Gives [shipId] the whole swell back. */
    fun clear(shipId: Long) {
        scales.remove(shipId)
    }

    /** Every ship has the whole swell back: SERVER_STOPPED (the fabric entrypoint), as ship ids repeat next world. */
    @JvmStatic
    fun reset() {
        scales.clear()
    }

    /**
     * (N37 review) Logs once if a submarine has been dived a while (EurekaShipControl.publishSubWaves) with VS2's bob
     * on and the mixin has still never run: MixinWaveBuoyancySubmarine did not apply, and she may feel the whole swell.
     */
    fun checkHook() {
        if (hookSeen || hookWarned || damping() <= 0.0) return
        hookWarned = true
        LOGGER.warn("(N37) MixinWaveBuoyancySubmarine has not run with a submarine dived and the wave bob on: " +
            "she may feel the whole swell")
    }

    /**
     * The bob's vertical damping, per second (VS2's OceanWaves.damping), while its waves are on; 0 while they are off,
     * or with a VS2 that has none. The depth hold feeds what is left of it forward (EurekaShipControl.applyDepthHold).
     */
    fun damping(): Double {
        if (wavesMissing) return 0.0
        return try {
            val waves = VSGameConfig.SERVER.OceanWaves
            if (waves.enableWaveBuoyancy) waves.damping else 0.0
        } catch (e: LinkageError) {
            wavesMissing = true
            0.0
        }
    }
}
