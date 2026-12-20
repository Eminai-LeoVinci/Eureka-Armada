package org.valkyrienskies.eureka.bottle

import java.util.UUID
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.TicketType
import net.minecraft.util.datafix.DataFixTypes
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.world.level.saveddata.SavedDataType
import org.valkyrienskies.eureka.EurekaMod

/**
 * Where Ship Bottles were left by players who are now offline, so each one comes back to life when its thrower
 * logs in again.
 *
 * A bottle ends up here when its thrower leaves under a return cap of -1, or leaves dead, or when a bottle loads
 * while its thrower is offline (stranded by a crash, say -- it writes its own note). Any other way of leaving
 * hands the bottle straight over ([ThrownShipBottle.sendAllHome]). While its thrower is away a bottle holds no
 * chunks -- nothing is kept loaded for a player who is not here -- so left alone it would sit unloaded until
 * somebody happened to walk by. At login each of the player's bottles gets a short wake-up ticket on its chunk,
 * long enough for the chunk and the bottle to load, and from its first tick the bottle holds its own chunk again
 * (or flies home, or teleports, depending on the cap). A 1.21.2+ ender pearl does the same: kept with its thrower
 * while they are away, and resuming when they return.
 *
 * A note is only removed once its bottle has ticked with its thrower online ([forget]) -- not when the wake-up is
 * sent, because the thrower may leave again, or the chunk take longer than [WAKE_TICKS] to load, before the
 * bottle ever runs. A note whose bottle is really gone is dropped after [MAX_WAKES] wake-ups that found nothing.
 * Lives on the overworld, one store for every dimension.
 */
class BottleAnchors : SavedData() {

    private class Anchor(val owner: UUID, val dimension: String, val chunk: Long, var wakes: Int = 0)

    /** Keyed by the bottle, so the same bottle noted twice (leaving, then a shutdown) keeps one note. */
    private val anchors = LinkedHashMap<UUID, Anchor>()

    // 1.21.11: SavedData has no save() to override; TYPE's codec calls this (the PathStore / CrewLedger idiom).
    fun saveToTag(tag: CompoundTag): CompoundTag {
        val list = ListTag()
        for ((bottle, anchor) in anchors) {
            val entry = CompoundTag()
            entry.putString(BOTTLE_KEY, bottle.toString())
            entry.putString(OWNER_KEY, anchor.owner.toString())
            entry.putString(DIMENSION_KEY, anchor.dimension)
            entry.putLong(CHUNK_KEY, anchor.chunk)
            entry.putInt(WAKES_KEY, anchor.wakes)
            list.add(entry)
        }
        tag.put(ANCHORS_KEY, list)
        return tag
    }

    companion object {
        const val SAVED_DATA_ID = "${EurekaMod.MOD_ID}_bottle_anchors"

        private const val ANCHORS_KEY = "anchors"
        private const val BOTTLE_KEY = "bottle"
        private const val OWNER_KEY = "owner"
        private const val DIMENSION_KEY = "dimension"
        private const val CHUNK_KEY = "chunk"
        private const val WAKES_KEY = "wakes"

        /** Fifteen seconds: plenty for a chunk and its entities to load from disk, after which it lapses alone. */
        private const val WAKE_TICKS = 300

        /** Logins whose wake-up found no bottle before a note is given up on. */
        private const val MAX_WAKES = 3

        /** Radius 2, as the bottle's own ticket, so the bottle's chunk is simulated and the bottle ticks. */
        private const val WAKE_RADIUS = 2

        // 1.21.11: tickets carry no key and a TicketType is a plain (timeout, flags) record. One shared type is
        // enough here: a wake-up is never removed, it only lapses, and re-adding one on a chunk only resets its
        // timer. Loading, simulating and keeping the dimension awake: an ender pearl's flags.
        private val WAKE_TICKET: TicketType = TicketType(
            WAKE_TICKS.toLong(),
            TicketType.FLAG_LOADING or TicketType.FLAG_SIMULATION or TicketType.FLAG_KEEP_DIMENSION_ACTIVE
        )

        private val TYPE: SavedDataType<BottleAnchors> = SavedDataType(
            SAVED_DATA_ID,
            { BottleAnchors() },
            CompoundTag.CODEC.xmap({ load(it) }, { it.saveToTag(CompoundTag()) }),
            DataFixTypes.LEVEL
        )

        private fun get(level: ServerLevel): BottleAnchors =
            level.server.overworld().dataStorage.computeIfAbsent(TYPE)

        /** Note a bottle left in [level] by [owner], who is offline or leaving. */
        @JvmStatic
        fun remember(level: ServerLevel, bottle: UUID, owner: UUID, chunk: ChunkPos) {
            val store = get(level)
            store.anchors[bottle] = Anchor(owner, level.dimension().identifier().toString(), chunk.toLong())
            store.setDirty()
        }

        /** The bottle has ticked with its thrower online: its note, if it has one, has done its job. */
        @JvmStatic
        fun forget(level: ServerLevel, bottle: UUID) {
            val store = get(level)
            if (store.anchors.remove(bottle) != null) store.setDirty()
        }

        /**
         * [player] has just joined: send a wake-up to every bottle they left. The notes stay until each bottle
         * ticks ([forget]). A bottle that wakes and finds them in its dimension flies home; one that finds them
         * elsewhere waits and keeps its chunk.
         */
        @JvmStatic
        fun wake(player: ServerPlayer) {
            val server = player.level().server
            val store = get(player.level())
            val mine = store.anchors.entries.filter { it.value.owner == player.uuid }
            if (mine.isEmpty()) return
            for ((bottle, anchor) in mine) {
                if (++anchor.wakes > MAX_WAKES) {
                    store.anchors.remove(bottle)
                    continue
                }
                val id = Identifier.tryParse(anchor.dimension) ?: continue
                val level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id)) ?: continue
                level.chunkSource.addTicketWithRadius(WAKE_TICKET, ChunkPos(anchor.chunk), WAKE_RADIUS)
                // Same reason as the bottle's own hold: an empty dimension stops moving its entities.
                level.resetEmptyTime()
            }
            store.setDirty()
        }

        fun load(tag: CompoundTag): BottleAnchors {
            val store = BottleAnchors()
            for (element in tag.getListOrEmpty(ANCHORS_KEY)) {
                val entry = element as? CompoundTag ?: continue
                // An unreadable note is dropped rather than the store: the worst it costs is one bottle that
                // waits for somebody to walk by, as every bottle did before this existed.
                val bottle = runCatching { UUID.fromString(entry.getStringOr(BOTTLE_KEY, "")) }.getOrNull() ?: continue
                val owner = runCatching { UUID.fromString(entry.getStringOr(OWNER_KEY, "")) }.getOrNull() ?: continue
                val dimension = entry.getStringOr(DIMENSION_KEY, "")
                if (dimension.isEmpty() || !entry.contains(CHUNK_KEY)) continue
                store.anchors[bottle] = Anchor(
                    owner, dimension, entry.getLongOr(CHUNK_KEY, 0L), entry.getIntOr(WAKES_KEY, 0)
                )
            }
            return store
        }
    }
}
