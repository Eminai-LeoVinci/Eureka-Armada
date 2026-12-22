package org.valkyrienskies.eureka.cannon

import java.util.concurrent.ConcurrentLinkedQueue
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.EurekaProperties.CANNON_PART
import org.valkyrienskies.eureka.EurekaProperties.SIMULATED
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.block.CannonPart
import org.valkyrienskies.eureka.block.CannonSim
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.mod.common.getShipManagingPos
import org.valkyrienskies.mod.common.isBlockInShipyard

/**
 * (0.1.5) Which cannons are simulated and which are plain blocks (the owner's rules):
 *
 *  - Aboard an assembled ship a gun is simulated: its barrel always, the whole gun while a player mans it or it is swung.
 *  - Ashore -- a raider that has not woken, a hull on the slip -- it is blocks, like everything round it.
 *  - Ashore, a gun a player mans (or lays from the deck) becomes simulated and works as it does aboard. It stays so until
 *    no player has its chunk in view any more, then goes back to blocks.
 *  - A gun left swung or laid aboard goes back to its normal pose once no player has its ship in view.
 *
 * ## Where the pose goes
 * How a gun is laid and swung is kept by its block entity and never saved (CannonBlockEntity.elevation, traverse). A ship
 * assembled, disassembled or bottled, and a chunk unloaded and loaded again, all build the block entity afresh, so every
 * one of them brings the gun back to its normal pose with nothing here to do it. The chunks of a ship at sea, though, need
 * never unload (VS2 keeps them on 1.21.x), so a gun taken in hand is also watched here ([watched]) until it is left alone.
 * What IS saved is the block's own
 * [SIMULATED] state, so each gun that arrives in a level is looked at once ([arrived]) and put right for where it stands.
 *
 * Server thread only, but for [arrived], which only queues: a chunk calls it while it is still loading, when nothing may be
 * read from the level yet.
 */
object CannonSimulation {

    private class Due(val gun: CannonBlockEntity, val tick: Int, val tries: Int = 0, val resend: Boolean = false)

    /** Guns to look at, from any thread; drained into [waiting] each tick. */
    private val incoming = ConcurrentLinkedQueue<Due>()
    private val waiting = ArrayList<Due>()

    /** Guns taken in hand -- manned, laid or swung, ashore or aboard -- until every player has left them. */
    private val watched = ArrayList<CannonBlockEntity>()

    /** [gun] has just come into its level: placed, loaded, or moved there with its ship. */
    fun arrived(gun: CannonBlockEntity) {
        incoming.add(Due(gun, 0))
    }

    /**
     * The front half of the gun whose breech is at [rear] was put down on its own, as a shipwright's repair does: the
     * breech did not arrive with it, so it is looked at for both.
     */
    fun frontPlaced(level: ServerLevel, rear: BlockPos) {
        val chunk = level.chunkSource.getChunkNow(rear.x shr 4, rear.z shr 4) ?: return
        (chunk.blockEntities[rear] as? CannonBlockEntity)?.let { arrived(it) }
    }

    /**
     * Something about [gun] changed: a player took it or left it, or it was laid or swung. More simulation is given at
     * once. Less waits [SETTLE_TICKS], so a gun swinging home is seen to arrive before its carriage turns back into blocks.
     */
    fun refresh(level: ServerLevel, gun: CannonBlockEntity) {
        if (!gun.inHand && inUse(level, gun)) {
            gun.inHand = true
            watched.add(gun)
        }
        val want = wanted(level, gun)
        val have = CannonSim.of(gun.blockState)
        if (want > have) {
            write(level, gun, want)
        } else if (want < have) {
            gun.settleAt = level.server.tickCount + SETTLE_TICKS
            incoming.add(Due(gun, gun.settleAt))
        }
    }

    /** End of a server tick. */
    fun tick(server: MinecraftServer) {
        val now = server.tickCount
        while (true) waiting.add(incoming.poll() ?: break)
        if (waiting.isNotEmpty()) {
            val ready = waiting.filter { it.tick <= now }
            if (ready.isNotEmpty()) {
                waiting.removeIf { it.tick <= now }
                for (due in ready) settle(due, now)
            }
        }
        if (watched.isNotEmpty() && now % WATCH_EVERY == 0) watched.removeIf { !stillWatched(it) }
    }

    /** Server stopped. */
    fun reset() {
        incoming.clear()
        waiting.clear()
        watched.clear()
    }

    private fun settle(due: Due, now: Int) {
        val gun = due.gun
        val level = gun.level as? ServerLevel ?: return
        if (gun.isRemoved) return
        if (!loaded(level, gun.blockPos)) {
            // Its chunk is still on its way in, or out again; out takes the gun with it, and it is looked at when it returns.
            if (due.tries < MAX_TRIES) incoming.add(Due(gun, now + RETRY_TICKS, due.tries + 1, due.resend))
            return
        }
        if (due.resend) {
            if (posed(gun)) send(level, gun)
            return
        }
        // Changed again since this was asked for: the later one settles it.
        if (now < gun.settleAt) return
        // Its front half lies over a chunk border and that chunk is not in: asked again for as long as the gun stands.
        if (!write(level, gun, wanted(level, gun))) {
            incoming.add(Due(gun, now + RETRY_TICKS))
            return
        }
        // While a ship assembles, VS2 holds a client's chunks back but not its block entity updates, so a pose set in those
        // first moments can be lost on it. Sent once more when that is over, to a gun that has one.
        if (due.tick == 0) incoming.add(Due(gun, now + RESEND_TICKS, 0, true))
    }

    /** False once [gun] needs no more watching; one every player has left goes back to its normal pose (and blocks) here. */
    private fun stillWatched(gun: CannonBlockEntity): Boolean {
        if (gun.isRemoved || !gun.inHand) return false
        val level = gun.level as? ServerLevel ?: return false
        if (!loaded(level, gun.blockPos)) {
            // On its way out, or back in without ever having unloaded: which one it is shows soon enough. But a deleted ship's
            // chunks may go without a word to their block entities (VS2 on 1.21.x), and then there is nothing to wait for.
            if (!level.isBlockInShipyard(gun.blockPos) || level.getShipManagingPos(gun.blockPos) != null) return true
            gun.inHand = false
            return false
        }
        if (CannonMounts.isManned(level, gun.blockPos)) return true
        val aboard = level.isBlockInShipyard(gun.blockPos)
        // Aboard and back in its normal pose already: nothing left to put right. A gun ashore stays simulated all the same.
        if (!aboard || posed(gun)) {
            if (inView(level, ChunkPos(gun.blockPos), aboard)) return true
            if (!write(level, gun, if (aboard) CannonSim.BARREL else CannonSim.NONE)) return true
            gun.traverse = EurekaProperties.TRAVERSE_CENTRE
            gun.elevation = EurekaProperties.ELEVATION_LEVEL
            send(level, gun)
        }
        gun.inHand = false
        return false
    }

    /**
     * Whether some player has [chunk] in view and not merely on the rim of it. The rim counts as gone because the change
     * back to blocks still reaches a client there: one that had already dropped the chunk would keep the gun as it last saw
     * it in its distant terrain (Voxy), and a simulated gun has nothing there to see.
     *
     * A ship's chunk has no rim: VS2 adds the players watching the ship to both answers, so [aboard] asks only for them.
     */
    private fun inView(level: ServerLevel, chunk: ChunkPos, aboard: Boolean): Boolean {
        val chunks = level.chunkSource.chunkMap
        val near = chunks.getPlayers(chunk, false)
        if (near.isEmpty() || aboard) return near.isNotEmpty()
        val rim = chunks.getPlayers(chunk, true)
        return near.any { it !in rim }
    }

    /**
     * Send [gun]'s pose to everyone who can see it. Its front half goes too: a client whose copy of the ship was still on
     * its way when that half last changed would otherwise be left with two halves that do not agree.
     */
    fun send(level: ServerLevel, gun: CannonBlockEntity) {
        level.chunkSource.blockChanged(gun.blockPos)
        val state = gun.blockState
        if (state.block is CannonBlock) {
            level.chunkSource.blockChanged(gun.blockPos.relative(state.getValue(HORIZONTAL_FACING), CannonPart.FRONT.ordinal))
        }
    }

    private fun posed(gun: CannonBlockEntity): Boolean =
        gun.traverse != EurekaProperties.TRAVERSE_CENTRE || gun.elevation != EurekaProperties.ELEVATION_LEVEL

    private fun inUse(level: ServerLevel, gun: CannonBlockEntity): Boolean =
        posed(gun) || CannonMounts.isManned(level, gun.blockPos)

    private fun wanted(level: ServerLevel, gun: CannonBlockEntity): CannonSim = when {
        !gun.inHand && !level.isBlockInShipyard(gun.blockPos) -> CannonSim.NONE
        gun.traverse != EurekaProperties.TRAVERSE_CENTRE || CannonMounts.isManned(level, gun.blockPos) -> CannonSim.WHOLE
        else -> CannonSim.BARREL
    }

    /** Set both halves of [gun] to [sim]. False when the front half's chunk is not there to be written yet. */
    private fun write(level: ServerLevel, gun: CannonBlockEntity, sim: CannonSim): Boolean {
        val state = gun.blockState
        if (state.block !is CannonBlock) return true
        val facing = state.getValue(HORIZONTAL_FACING)
        if (!loaded(level, gun.blockPos.relative(facing, CannonPart.FRONT.ordinal))) return false
        for (part in CannonPart.entries) {
            val pos = gun.blockPos.relative(facing, part.ordinal)
            val there = level.getBlockState(pos)
            // Only this gun's own halves: a second gun may stand nose to tail with it.
            if (there.block !is CannonBlock || there.getValue(CANNON_PART) != part) continue
            if (there.getValue(HORIZONTAL_FACING) != facing || there.getValue(SIMULATED) == sim) continue
            // Clients only, as laying a gun always was: nothing resting against it hears of it.
            level.setBlock(pos, there.setValue(SIMULATED, sim), Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE)
        }
        return true
    }

    /** Asked of the chunk source so that looking never loads one. */
    private fun loaded(level: ServerLevel, pos: BlockPos): Boolean =
        level.chunkSource.getChunkNow(pos.x shr 4, pos.z shr 4) != null

    /** Long enough for a gun at the default slew (35 degrees a second) to swing home from its full 45. */
    private const val SETTLE_TICKS = 40

    private const val RETRY_TICKS = 20
    private const val MAX_TRIES = 30
    private const val RESEND_TICKS = 100

    /** Often enough to catch a player crossing the one-chunk rim of their view, even on an elytra. */
    private const val WATCH_EVERY = 4
}
