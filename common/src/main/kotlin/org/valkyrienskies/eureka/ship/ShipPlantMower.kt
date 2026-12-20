package org.valkyrienskies.eureka.ship

import java.lang.reflect.Method
import java.util.function.Predicate
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CactusBlock
import net.minecraft.world.level.block.KelpBlock
import net.minecraft.world.level.block.KelpPlantBlock
import net.minecraft.world.level.block.SugarCaneBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.SubAir
import org.valkyrienskies.mod.common.config.ConfigType
import org.valkyrienskies.mod.common.config.VSGameConfig
import org.valkyrienskies.mod.common.getLevelFromDimensionId
import org.valkyrienskies.mod.common.hooks.VSGameEvents
import org.valkyrienskies.mod.common.shipObjectWorld
import org.valkyrienskies.mod.util.logger

/**
 * (0.1.4) What a moving ship does to the plants in her way: the server setting `kelpMower`, set from chat with
 * `/armada kelp-mower [on|off|occlude]`.
 *
 *  - [ON]: she cuts the kelp, cactus and sugar cane her hull passes through.
 *  - [OFF]: she cuts no plants at all.
 *  - [OCCLUDE]: kelp and seagrass are left standing and the CLIENT hides whatever of them stands inside her dry air
 *    (her hull air or sub air); cactus and sugar cane are still cut.
 *
 * The ordinal is what goes over the wire to clients (the `kelp_mower` payload): append only. The config file holds
 * the name, read in any case (ON, on, On).
 */
enum class KelpMowerMode(val word: String) {
    ON("on"), OFF("off"), OCCLUDE("occlude");

    companion object {
        fun of(ordinal: Int): KelpMowerMode? = entries.getOrNull(ordinal)
    }
}

/**
 * (0.1.4) A moving ship cuts away the plants her hull physically passes through, so kelp no longer clips inside a
 * boat and a ship sliding over a desert does not wear a cactus through her deck. Moved into Armada from the VS2 port
 * (VS2's ShipPlantMower, ticked from its MixinMinecraftServer), whose own copy is switched off at runtime so only this
 * one runs ([silenceVs2Mower]). The same logic in Armada can serve 1.20.1 too, where official VS2 has no mower.
 *
 * What goes, silently and with NO drops (a quiet [ServerLevel.setBlock], never destroyBlock, so no loot rolls):
 *  - kelp and kelp_plant, replaced by the water they carried, in [KelpMowerMode.ON] only;
 *  - cactus and sugar cane, replaced by air, in [KelpMowerMode.ON] and [KelpMowerMode.OCCLUDE].
 * Seagrass is never cut: in OCCLUDE the client hides it inside her dry air, otherwise it phases through her as water.
 *
 * FELLING (owner's request 12-16, reversing VS2's June 2026 single-segment choice): from the LOWEST block a ship
 * touched in a column, everything above it in that column that is the same plant goes too -- the rest of a kelp
 * strand, a cactus, a stand of cane -- so no floating top is left inside her hold or above a sub. Blocks below the
 * cut are never touched, except that a kelp stump is given a proper tip at its full age ([tipStump]), so it neither
 * looks cut off nor grows straight back into her path. The scan meets each column's lowest touched block first
 * (sections bottom up, y outermost), so "from the lowest cut up" falls out of the order on its own.
 *
 * How a block counts as touched ([touches]): its voxel's CENTRE, moved into ship space, lands in a ship block that is
 * not air -- or in her dry air (hull air or sub air that is not flooded), so kelp standing in a dry hold is cut too
 * even where no hull block reaches it. Scanning the ship's world box alone over-deletes: a rotated or large hull's
 * box is far bigger than the hull, which is why kelp once vanished several blocks from the boat.
 *
 * Cost control, as VS2's: only ships actually moving are looked at, the exact world box with no padding, chunk
 * sections are skipped by a palette check ([net.minecraft.world.level.chunk.LevelChunkSection.maybeHas]) unless they
 * may hold a plant this mode cuts, the touch test runs only for those plants, and a block budget per server tick
 * (every block scanned or removed) bounds the worst case. Ticked once per server tick from the Fabric entrypoint.
 */
object ShipPlantMower {

    private val logger by logger()

    /** Ships drifting slower than this (m/s, squared) don't mow -- a parked ship leaves the plants be. */
    private const val MIN_SPEED_SQ = 0.01 * 0.01

    /** Defensive cap: skip pathological boxes (corrupt transforms) instead of scanning the world. */
    private const val MAX_AXIS_SPAN = 512.0

    /**
     * Hard ceiling on blocks examined per server tick across ALL ships, as VS2's. The palette check already makes
     * plant-free sections free, so this only bites when a very large ship sits over a dense kelp forest or cactus
     * field; what is left is picked up on later ticks, and a ship advances less than a block a tick.
     */
    private const val MAX_BLOCKS_PER_TICK = 32_768

    /** Most blocks one felling takes up a column (a kelp strand tops out at 26; generous for modded ones). */
    private const val MAX_FELL = 64

    /**
     * UPDATE_CLIENTS: players see the plant go. UPDATE_KNOWN_SHAPE: no neighbour shape updates -- the load-bearing
     * bit, as in VS2's mower: without it the block above or below is told its support changed, and kelp, cactus and
     * cane all answer that by breaking into a DROPPED item. setBlock itself never rolls loot.
     */
    private const val QUIET = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE

    /** The plants the mower knows, and what "the same plant" means when felling a column. */
    private enum class Plant { KELP, CACTUS, SUGAR_CANE }

    private fun plantOf(state: BlockState): Plant? = when (state.block) {
        is KelpBlock, is KelpPlantBlock -> Plant.KELP
        is CactusBlock -> Plant.CACTUS
        is SugarCaneBlock -> Plant.SUGAR_CANE
        else -> null
    }

    /** Palette checks: any plant (ON), or the land plants only (OCCLUDE leaves kelp standing). */
    private val anyPlant = Predicate<BlockState> { plantOf(it) != null }
    private val landPlant = Predicate<BlockState> { plantOf(it).let { p -> p != null && p != Plant.KELP } }

    /** Remaining block budget for the current tick (server thread only). */
    private var budget = 0

    /** Whether this tick cuts kelp ([KelpMowerMode.ON]). */
    private var cutKelp = false

    // Scratch reused across the scan; safe because tick() only ever runs on the server thread.
    private val scratchShipPos = Vector3d()
    private val scratchShipBlock = BlockPos.MutableBlockPos()
    private val cursor = BlockPos.MutableBlockPos()

    /** The mode the server runs, from the config ([EurekaConfig.Server.kelpMower]). */
    @JvmStatic
    fun mode(): KelpMowerMode = EurekaConfig.SERVER.kelpMower

    /** Once per server tick (END_SERVER_TICK). */
    @JvmStatic
    fun tick(server: MinecraftServer) {
        // Every tick, make sure VS2's own mower is still off: a reload of VS2's server config file (it is watched,
        // and /armada waves or /vs snow-accumulation write it) sets its fields back from the file, and VS2's mower runs
        // every server tick, ahead of this one. (0.1.4 review) Once a second let it cut kelp for up to a second in OFF
        // and OCCLUDE. One cached reflective read; the configUpdated listener (see [silenceVs2Mower]) answers the
        // reload itself, so at most one VS2 tick can slip through.
        silenceVs2Mower()

        val mode = mode()
        if (mode == KelpMowerMode.OFF) return
        cutKelp = mode == KelpMowerMode.ON
        val wanted = if (cutKelp) anyPlant else landPlant
        budget = MAX_BLOCKS_PER_TICK
        for (ship in server.shipObjectWorld.loadedShips) {
            if (budget <= 0) break
            ship.shipAABB ?: continue // blockless ship
            if (ship.velocity.lengthSquared() < MIN_SPEED_SQ) continue
            val level = server.getLevelFromDimensionId(ship.chunkClaimDimension) ?: continue
            mow(ship, level, wanted)
        }
    }

    private fun mow(ship: LoadedServerShip, level: ServerLevel, wanted: Predicate<BlockState>) {
        val aabb = ship.worldAABB
        if (aabb.maxX() - aabb.minX() > MAX_AXIS_SPAN ||
            aabb.maxY() - aabb.minY() > MAX_AXIS_SPAN ||
            aabb.maxZ() - aabb.minZ() > MAX_AXIS_SPAN
        ) return

        // The ship's exact world box, no padding: deletion is gated per block by touches(), so a tight box is right.
        val minX = floor(aabb.minX()).toInt()
        val maxX = floor(aabb.maxX()).toInt()
        val minZ = floor(aabb.minZ()).toInt()
        val maxZ = floor(aabb.maxZ()).toInt()
        val minY = max(floor(aabb.minY()).toInt(), level.minBuildHeight)
        // On 1.21.1 getMaxBuildHeight() is EXCLUSIVE (the first invalid Y), so -1 is the highest valid block.
        // (1.21.11: level.maxY, inclusive.)
        val maxY = min(floor(aabb.maxY()).toInt(), level.maxBuildHeight - 1)
        if (minY > maxY) return

        val worldToShip = ship.transform.worldToShip

        for (cx in (minX shr 4)..(maxX shr 4)) {
            for (cz in (minZ shr 4)..(maxZ shr 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for (sy in max(minY shr 4, level.minSection)..min(maxY shr 4, level.maxSection - 1)) {
                    val section = chunk.getSection(level.getSectionIndexFromSectionY(sy))
                    if (section.hasOnlyAir() || !section.maybeHas(wanted)) continue

                    val x0 = max(minX, cx shl 4)
                    val x1 = min(maxX, (cx shl 4) + 15)
                    val y0 = max(minY, sy shl 4)
                    val y1 = min(maxY, (sy shl 4) + 15)
                    val z0 = max(minZ, cz shl 4)
                    val z1 = min(maxZ, (cz shl 4) + 15)
                    // Charge the section's volume up front and scan it whole, then stop if the budget is spent
                    // (overshoot is at most one section plus its fellings).
                    budget -= (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1)
                    // y outermost and sections bottom up: each column's lowest touched block is met first. Reads are
                    // live, so a block a felling below has already taken reads as water or air here and is passed.
                    for (y in y0..y1) {
                        for (x in x0..x1) {
                            for (z in z0..z1) {
                                val plant = plantOf(section.getBlockState(x and 15, y and 15, z and 15)) ?: continue
                                if (plant == Plant.KELP && !cutKelp) continue
                                if (!touches(worldToShip, level, x, y, z)) continue
                                fell(level, chunk, x, y, z, plant)
                            }
                        }
                    }
                    if (budget <= 0) return
                }
            }
        }
    }

    /**
     * True if the ship occupies the world voxel ([x], [y], [z]): its centre, moved into ship space, lands in a ship
     * block that is not air, or in her dry air ([SubAir.isDry]: hull air or sub air that is not flooded, which are
     * air blocks to Minecraft). Reads the shipyard without ever loading a chunk: an unloaded one is "not touched".
     */
    private fun touches(worldToShip: Matrix4dc, level: ServerLevel, x: Int, y: Int, z: Int): Boolean {
        val p = worldToShip.transformPosition(x + 0.5, y + 0.5, z + 0.5, scratchShipPos)
        val bx = floor(p.x).toInt()
        val by = floor(p.y).toInt()
        val bz = floor(p.z).toInt()
        val shipChunk = level.chunkSource.getChunkNow(bx shr 4, bz shr 4) ?: return false
        val state = shipChunk.getBlockState(scratchShipBlock.set(bx, by, bz))
        return !state.isAir || SubAir.isDry(state)
    }

    /**
     * Takes the touched block at ([x], [y0], [z]) and every block above it in the column that is the same [plant],
     * up to [MAX_FELL] and the top of the world, each charged to the budget. Kelp goes back to its water, cactus and
     * cane to air ([BlockState.getFluidState] of a dry block is empty, whose legacy block is air). The column is in
     * [chunk], already loaded, so the walk loads nothing.
     */
    private fun fell(level: ServerLevel, chunk: LevelChunk, x: Int, y0: Int, z: Int, plant: Plant) {
        val top = min(level.maxBuildHeight - 1, y0 + MAX_FELL - 1)
        var y = y0
        while (y <= top) {
            val state = chunk.getBlockState(cursor.set(x, y, z))
            if (plantOf(state) != plant) break
            level.setBlock(BlockPos(x, y, z), state.fluidState.createLegacyBlock(), QUIET)
            budget--
            y++
        }
        if (plant == Plant.KELP) tipStump(level, chunk, x, y0 - 1, z)
    }

    /**
     * Gives the kelp left standing below a cut a proper tip. Vanilla would turn the new top kelp_plant into a kelp
     * head through a shape update, which [QUIET] suppresses, so the stump would end in a cut-off body block. The tip
     * is set at its full age (getMaxAgeState), so it never grows back up into the ship's path.
     */
    private fun tipStump(level: ServerLevel, chunk: LevelChunk, x: Int, y: Int, z: Int) {
        if (y < level.minBuildHeight) return
        val state = chunk.getBlockState(cursor.set(x, y, z))
        if (plantOf(state) != Plant.KELP) return
        val kelp = Blocks.KELP as KelpBlock
        val tip = kelp.getMaxAgeState(kelp.defaultBlockState())
        if (state == tip) return
        level.setBlock(BlockPos(x, y, z), tip, QUIET)
        budget--
    }

    // region VS2's own mower

    private var vs2Looked = false
    private var vs2Getter: Method? = null
    private var vs2Setter: Method? = null
    private var vs2Announced = false
    private var vs2Listening = false

    /**
     * Switches the VS2 port's own mower off for this run, so only Armada's cuts. VS2's switch is the server config
     * value shipsDestroyPlants, which official VS2 does not have (1.20.1) -- hence the reflection, and nothing to do
     * when it is missing. Only the live value is set: VS2's config file is never saved, so the operator's own value
     * stays in it. Called when the server has started (after VS2's server config is loaded) and every tick from
     * [tick], in case a reload of that file set it back. (0.1.4 review) The first call that finds the switch also
     * listens for VS2's configUpdated event, which a reload of that file fires right after it writes the value, and
     * switches it off again there (on the reload's thread, as VS2 writes its fields from there too).
     */
    @JvmStatic
    fun silenceVs2Mower() {
        val cfg: Any = VSGameConfig.SERVER
        if (!vs2Looked) {
            vs2Looked = true
            try {
                vs2Getter = cfg.javaClass.getMethod("getShipsDestroyPlants")
                vs2Setter = cfg.javaClass.getMethod("setShipsDestroyPlants", java.lang.Boolean.TYPE)
            } catch (e: NoSuchMethodException) {
                // Official VS2: no mower of its own, so nothing to switch off.
            }
        }
        val getter = vs2Getter ?: return
        val setter = vs2Setter ?: return
        if (!vs2Listening) {
            vs2Listening = true
            VSGameEvents.configUpdated.on { entries ->
                if (entries.any { it.configType == ConfigType.SERVER && it.name == "shipsDestroyPlants" }) silenceVs2Mower()
            }
        }
        try {
            if (getter.invoke(cfg) == true) {
                setter.invoke(cfg, false)
                if (!vs2Announced) {
                    vs2Announced = true
                    logger.info("Armada mows the plants ships pass through (kelpMower); VS2's own mower is switched off for this run")
                }
            }
        } catch (e: Exception) {
            logger.warn("Couldn't switch VS2's own plant mower off; both may cut kelp", e)
            vs2Getter = null
        }
    }

    // endregion

    // region The mode on clients

    /**
     * Sends a player the mode, installed by the Fabric networking (KelpMowerNetworkingFabric) so :common names no
     * packet. Clients need it for [KelpMowerMode.OCCLUDE], whose hiding they draw themselves.
     */
    @JvmStatic
    var modeSender: ((ServerPlayer, KelpMowerMode) -> Unit)? = null

    /** Tells one player the mode: at login. */
    @JvmStatic
    fun sendMode(player: ServerPlayer) {
        modeSender?.invoke(player, mode())
    }

    /** Tells every player the mode: after /armada kelp-mower changes it. */
    @JvmStatic
    fun broadcastMode(server: MinecraftServer) {
        val sender = modeSender ?: return
        val mode = mode()
        for (player in server.playerList.players) sender(player, mode)
    }

    // endregion
}
