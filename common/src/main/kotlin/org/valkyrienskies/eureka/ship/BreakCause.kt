package org.valkyrienskies.eureka.ship

import net.minecraft.server.level.ServerPlayer

/**
 * What is behind the block change happening right now: a player's own hands, a hostile cause, or a piston.
 *
 * Hull damage ([ShipIntegrity]) does not count a player breaking blocks off a ship -- by hand, with a tool, or in
 * creative -- unless that ship is in a fight. The chunk write that reports a lost block cannot tell who caused it,
 * so the one place a player breaks a block (`ServerPlayerGameMode.destroyBlock`, which creative goes through too)
 * marks the game thread for the length of the call. Everything that falls with the block inside that call -- the
 * other half of a door or bed, a torch on the wall -- is the player's doing too; anything later is not.
 */
object BreakCause {

    private val breaker = ThreadLocal<ServerPlayer?>()

    /** Mark [player] as breaking; returns whoever was marked before, for [exit]. */
    @JvmStatic
    fun enter(player: ServerPlayer): ServerPlayer? {
        val previous = breaker.get()
        breaker.set(player)
        return previous
    }

    /** End the mark started by [enter], putting back what it returned. */
    @JvmStatic
    fun exit(previous: ServerPlayer?) {
        if (previous == null) breaker.remove() else breaker.set(previous)
    }

    /** The player breaking a block on this thread right now, or null. */
    @JvmStatic
    fun player(): ServerPlayer? = breaker.get()

    // A piston moving blocks: they are moved, not lost, so nothing in the move is damage or a repair.
    private val moving = ThreadLocal<Int>()

    /** A piston starts moving blocks on this thread. Nests; pair with [exitMove]. */
    @JvmStatic
    fun enterMove() {
        moving.set((moving.get() ?: 0) + 1)
    }

    @JvmStatic
    fun exitMove() {
        val depth = (moving.get() ?: 1) - 1
        if (depth <= 0) moving.remove() else moving.set(depth)
    }

    /** Whether a piston is moving blocks on this thread right now. */
    @JvmStatic
    fun pistonMoving(): Boolean = (moving.get() ?: 0) > 0

    // (0.1.4) Something hostile taking blocks off: a cannonball, an explosion, fire burning through, a projectile popping
    // a balloon. Its losses are hits that start or keep up a fight, whoever was nearby a moment ago -- a player's break
    // three seconds earlier must not make a broadside free. Checked before the player mark, as the more specific cause.
    private val hostile = ThreadLocal<Int>()

    /** Something hostile starts taking blocks off on this thread. Nests; pair with [exitHostile]. */
    @JvmStatic
    fun enterHostile() {
        hostile.set((hostile.get() ?: 0) + 1)
    }

    @JvmStatic
    fun exitHostile() {
        val depth = (hostile.get() ?: 1) - 1
        if (depth <= 0) hostile.remove() else hostile.set(depth)
    }

    /** Whether something hostile is taking blocks off on this thread right now. */
    @JvmStatic
    fun hostileNow(): Boolean = (hostile.get() ?: 0) > 0

    /** Run [block] as a hostile cause. */
    inline fun <T> asHostile(block: () -> T): T {
        enterHostile()
        try {
            return block()
        } finally {
            exitHostile()
        }
    }
}
