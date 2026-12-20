package org.valkyrienskies.eureka.util

import com.google.common.collect.Sets
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.objects.ObjectArrayList
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.Clearable
import net.minecraft.world.entity.decoration.HangingEntity
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.BaseFireBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CandleCakeBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.SimpleWaterloggedBlock
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.Fluids
import net.minecraft.world.phys.AABB
import org.joml.AxisAngle4d
import org.joml.Matrix4d
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.ServerShip
import org.valkyrienskies.core.util.datastructures.DenseBlockPosSet
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaProperties.HEAT
import org.valkyrienskies.eureka.blockentity.EngineBlockEntity
import org.valkyrienskies.eureka.crew.HoldRetag
import org.valkyrienskies.eureka.crew.HoldTags
import org.valkyrienskies.mod.common.assembly.ShipAssembler as VSShipAssembler
import org.valkyrienskies.mod.common.VS2ChunkAllocator
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import org.valkyrienskies.eureka.entity.DeckSeat
import org.valkyrienskies.mod.common.executeIf
import org.valkyrienskies.mod.common.inAssemblyBlacklist
import org.valkyrienskies.mod.common.isTickingChunk
import org.valkyrienskies.mod.common.networking.PacketRestartChunkUpdates
import org.valkyrienskies.mod.common.networking.PacketStopChunkUpdates
import org.valkyrienskies.mod.common.playerWrapper
import org.valkyrienskies.mod.common.util.toJOML
import org.valkyrienskies.mod.common.vsCore
import org.valkyrienskies.mod.util.logger
import org.valkyrienskies.mod.util.relocateBlock
import org.valkyrienskies.mod.util.updateBlock
import kotlin.collections.set
import kotlin.math.*
import org.valkyrienskies.eureka.EurekaMod

// The two tags a WRECK is taken apart by. They exist only on that path -- a ship a captain disassembles at
// her own wheel is rebuilt exactly as she always was -- and they are declared here, at their only point of
// use, rather than beside the assembly tags they are nothing to do with.

// Blocks a wreck does not bring down with her. A hull that came to rest on her side lays her blocks out
// rolled while their STATES stay as they were, so anything that hung on a wall, sat on a floor or pointed
// somewhere in particular arrives meaningless -- and vanilla then knocks most of it off, silently and
// without drops. Losing it on purpose is the same outcome, minus the surprise.
val WRECK_DISCARD: TagKey<Block> =
    TagKey.create(Registries.BLOCK, ResourceLocation(EurekaMod.MOD_ID, "wreck_discard"))

// World blocks that beat a wreck's own. Everywhere else the ship wins and buries herself -- sand, gravel,
// stone and water all give way, which is what makes her look part of the seabed rather than dropped onto
// it. Coral is the exception: a reef the hull came down through should grow back out through her deck,
// because a wreck erasing the reef it is lying in reads as damage rather than as time passing.
val WRECK_PRESERVE: TagKey<Block> =
    TagKey.create(Registries.BLOCK, ResourceLocation(EurekaMod.MOD_ID, "wreck_preserve"))

// Blocks that fall to what will hold them once a wreck is laid down. A hull comes apart around her cargo,
// and a chest left hanging in open water where a deck used to be reads as the wreck being unfinished.
val WRECK_SETTLES: TagKey<Block> =
    TagKey.create(Registries.BLOCK, ResourceLocation(EurekaMod.MOD_ID, "wreck_settles"))

object ShipAssembler {
    // BFS-collect the connected block set (world coordinates) that would become a ship, or null if it
    // exceeds maxShipBlocks. Deliberately does NOT clear snow or create the ship, so a caller can inspect
    // (and, for the Eureka Auto-Shipwright, mutate) the world set and still abort cleanly before anything is built.
    fun collectBlockPositions(level: ServerLevel, center: BlockPos, predicate: (BlockPos, BlockState) -> Boolean): HashSet<BlockPos>? {
        val blocks = DenseBlockPosSet()

        blocks.add(center.toJOML())
        if (!bfs(level, center, blocks, predicate)) return null

        val blockPositions = HashSet<BlockPos>()
        blocks.forEach { x, y, z -> blockPositions.add(BlockPos(x, y, z)) }
        return blockPositions
    }

    /**
     * A finished assembly, and the exact block map it was pasted with.
     *
     * VS2 lays the collected world blocks into the shipyard by pure integer translation -- a corner plus
     * each block's offset from the set's minimum -- so the only faithful way to answer "where did MY block
     * land" is to repeat that arithmetic. Asking the freshly seeded transform instead was the previous
     * answer, and it is wrong by whatever the ship's centre of mass does to the transform's offset term:
     * right most days, one block off on a bottle-released hull -- and everything keyed to the answer, the
     * crew station above all, quietly broke downstream of that one flooring.
     */
    class Assembled(val ship: ServerShip, private val corner: BlockPos, private val min: BlockPos) {
        /** Where [worldPos] -- one of the assembled blocks -- landed in the shipyard. Exact. */
        fun inShipyard(worldPos: BlockPos): BlockPos = corner.offset(worldPos.subtract(min))
    }

    // Turn a collected block set into a ship. Must run AFTER any pre-assembly world edits, since
    // VSShipAssembler reads the current world state into the ship. Clears orphaned resting snow first.
    fun finishAssembly(level: ServerLevel, blockPositions: Set<BlockPos>): Assembled {
        clearRestingSnowLayers(level, blockPositions)
        tagHoldsBeforeAssembly(level, blockPositions)

        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE; var maxZ = Int.MIN_VALUE
        for (pos in blockPositions) {
            minX = min(minX, pos.x); minY = min(minY, pos.y); minZ = min(minZ, pos.z)
            maxX = max(maxX, pos.x); maxY = max(maxY, pos.y); maxZ = max(maxZ, pos.z)
        }
        // Found BEFORE VS2 moves anything, while each one still hangs on its block.
        val fixtures = fixturesOn(level, blockPositions, BlockPos(minX, minY, minZ), BlockPos(maxX, maxY, maxZ))

        // (N04) The last world edit before VS2 copies her: 2.4.11 takes every block as it stands, water and all.
        dryHull(level, blockPositions)

        // VS2 clears the area through ordinary block updates; see ShipDropGuard for the bed and door
        // duplicates that otherwise fall out of it.
        val context = ShipDropGuard.during(blockPositions) {
            VSShipAssembler.assembleToShipFull(level, blockPositions, 1.0)
        }

        // Recompute the paste's corner exactly as the assembler computed it: min/max of the set, the box's
        // half-extent, corner = ceil(centre - halfExtent). Same doubles, same ceil, same answer.
        val offset = Vector3d(
            (maxX - minX + 1) / 2.0, (maxY - minY + 1) / 2.0, (maxZ - minZ + 1) / 2.0
        )
        val corner = Vector3d(context.toCenter).sub(offset).ceil()
        val assembled = Assembled(
            context.ship,
            BlockPos(corner.x.toInt(), corner.y.toInt(), corner.z.toInt()),
            BlockPos(minX, minY, minZ)
        )
        carryFixturesAboard(level, fixtures, assembled)
        return assembled
    }

    /**
     * Item frames, glow item frames, paintings and leash knots hanging on the blocks about to be assembled.
     *
     * They are entities, not blocks, so VS2's assembler never moves them: the wall goes to the shipyard and the
     * frame stays behind, hanging on nothing, until its next survival check pops it off with its item. Only
     * fixtures whose SUPPORT is assembled count. For a hanging entity that is the block behind it (it hangs in
     * the air block in front of the wall); a leash knot sits in the fence it is tied to, and on 1.20.1 a knot is
     * itself a HangingEntity, so it is told apart by class.
     */
    private fun fixturesOn(
        level: ServerLevel, blocks: Set<BlockPos>, min: BlockPos, max: BlockPos
    ): List<HangingEntity> {
        // A block bigger on every side: a fixture on an outward-facing hull face sits just outside the set.
        val box = AABB(
            min.x - 1.0, min.y - 1.0, min.z - 1.0,
            max.x + 2.0, max.y + 2.0, max.z + 2.0
        )
        return level.getEntitiesOfClass(HangingEntity::class.java, box).filter { entity ->
            val anchor = entity.pos
            val support = if (entity is LeashFenceKnotEntity) anchor else anchor.relative(entity.direction.opposite)
            !entity.isRemoved && blocks.contains(support)
        }
    }

    /**
     * Move the [fixtures] onto the new ship by the same offset its blocks took. Runs after VS2 has placed the
     * blocks, so nothing is unsupported at either end, and in the same tick, before any survival check.
     *
     * The mirror of the fixture carry in disassembly. HangingEntity.setPos re-derives the anchor block and the
     * bounding box from the position given, so aiming at the centre of the destination block moves the whole
     * thing. An item frame never sends position updates of its own, so clients are told explicitly.
     */
    private fun carryFixturesAboard(level: ServerLevel, fixtures: List<HangingEntity>, assembled: Assembled) {
        for (entity in fixtures) {
            if (entity.isRemoved) continue
            val to = assembled.inShipyard(entity.pos)
            entity.setPos(to.x + 0.5, to.y + 0.5, to.z + 0.5)
            level.chunkSource.chunkMap.broadcast(entity, ClientboundTeleportEntityPacket(entity))
        }
    }

    /**
     * Delete [ship] and its blocks with nothing dropping and nothing spilling: for a ship whose contents were saved
     * or paid out first (bottled, salvaged, a pirate despawning).
     *
     * VS2's deleteShip sets each block to air with neighbour updates on, so every torch, ladder, lantern and door
     * breaks off with a drop, and every chest and barrel spills, because a container spills whenever its block is
     * removed. Containers are emptied first, and ShipDropGuard covers the rest for the length of the call.
     */
    fun deleteShipWithoutDrops(level: ServerLevel, ship: ServerShip) {
        val box = ship.shipAABB
        if (box == null) {
            VSShipAssembler.deleteShip(level, ship, true, false)
            return
        }
        val cursor = BlockPos.MutableBlockPos()
        for (x in box.minX()..box.maxX()) for (y in box.minY()..box.maxY()) for (z in box.minZ()..box.maxZ()) {
            (level.getBlockEntity(cursor.set(x, y, z)) as? Clearable)?.clearContent()
        }
        ShipDropGuard.during(box) { VSShipAssembler.deleteShip(level, ship, true, false) }
    }

    /**
     * VS2's relocateBlock writes the block straight into the chunk, so the level never hears that a block changed:
     * villager points of interest (job sites, beds, bells) stay registered where the block was and are missing where
     * it is now, and a relocated helm or barrel no longer draws anyone. Tell the level about both ends.
     */
    private fun ServerLevel.relocateWithPoi(
        from: BlockPos, to: BlockPos, doUpdate: Boolean, toShip: ServerShip?, rotation: Rotation
    ) {
        val fromBefore = getBlockState(from)
        val toBefore = getBlockState(to)
        relocateBlock(from, to, doUpdate, toShip, rotation)
        onBlockStateChange(from, fromBefore, getBlockState(from))
        onBlockStateChange(to, toBefore, getBlockState(to))
    }

    // Back-compat one-shot collect-then-assemble (no pre-assembly hook). Kept for any external callers;
    // the helm now drives the two steps directly so it can run the Eureka Auto-Shipwright in between.
    fun collectBlocks(level: ServerLevel, center: BlockPos, predicate: (BlockPos, BlockState) -> Boolean): ServerShip? =
        collectBlockPositions(level, center, predicate)?.let { finishAssembly(level, it).ship }

    // Snow layers (minecraft:snow) are in the assemble_blacklist, so they're never collected into the
    // ship -- but excluding them just leaves them behind in the world, hovering over the spot the deck
    // used to occupy, where (once they stack up) their collision box stops the player from moving. A
    // layer always rests directly on the block beneath it, so any layer sitting on top of an assembled
    // block is one that would be orphaned: delete it before the ship relocates to the shipyard. Whole
    // snow blocks (minecraft:snow_block) are NOT SnowLayerBlock, so they assemble with the ship as usual.
    private fun clearRestingSnowLayers(level: ServerLevel, blockPositions: Set<BlockPos>) {
        val above = BlockPos.MutableBlockPos()
        for (pos in blockPositions) {
            above.set(pos.x, pos.y + 1, pos.z)
            // Another ship block sits directly on top -- can't be a resting layer, and skips a world read.
            if (blockPositions.contains(above)) continue
            if (level.getBlockState(above).block is SnowLayerBlock) {
                level.setBlock(above, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS)
            }
        }
    }

    /**
     * (N04) Take the water out of every waterlogged block of the hull, in the world, just before VS2 copies her.
     *
     * Official VS2 2.4.11 copies each block as it stands, waterlogging included, so a slab or stair built in the sea
     * came aboard full of it for good. The 1.21.x VS2 ports dry the copy instead (StructureTemplateMixin.vs$dry) and
     * leave the sea standing where the block was; 2.4.11 has no such step, so this tree dries the world block, which
     * 2.4.11 takes away a moment later anyway (barrier, then air): the sea is no worse off for it.
     *
     * The same rule as the ports: every waterlogged block VS2 is about to copy, lanterns and coral set wet on purpose
     * included (B9), and only the flag, so the block, its facing and its block entity come along as built. Blocks VS2
     * leaves behind (air, its assemble_blacklist) and anything outside [blockPositions] are not touched, and
     * UPDATE_KNOWN_SHAPE keeps the water and fixtures round her from hearing of it. A wet ship dries on her next
     * assembly; an op can also run /vs dry on one already afloat.
     */
    private fun dryHull(level: ServerLevel, blockPositions: Set<BlockPos>) {
        for (pos in blockPositions) {
            val state = level.getBlockState(pos)
            if (state.isAir || state.inAssemblyBlacklist()) continue
            if (!state.hasProperty(BlockStateProperties.WATERLOGGED)) continue
            if (!state.getValue(BlockStateProperties.WATERLOGGED)) continue
            level.setBlock(
                pos, state.setValue(BlockStateProperties.WATERLOGGED, false),
                Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE
            )
        }
    }

    // Teach every chest and barrel what it is for, from what is already in it, BEFORE the hull moves.
    //
    // Done here rather than after the ship exists for two reasons. The blocks are still in the world, so
    // reading them needs no shipyard chunk to have settled -- and a relocation carries a block entity's full
    // saved tag with it, so a tag written now arrives in the shipyard already attached to the right box.
    //
    // The alternative was making a captain open and shut forty barrels to tell the ship what it can plainly
    // see: a magazine stocked before the ship was raised is still a magazine.
    private fun tagHoldsBeforeAssembly(level: ServerLevel, blockPositions: Set<BlockPos>) {
        val holds = ArrayList<BaseContainerBlockEntity>()
        for (pos in blockPositions) {
            val blockEntity = level.getBlockEntity(pos) ?: continue
            if (HoldTags.isHold(blockEntity)) holds.add(blockEntity as BaseContainerBlockEntity)
        }
        if (holds.isNotEmpty()) HoldRetag.tagAllAboard(level, holds)
    }

    private fun roundToNearestMultipleOf(number: Double, multiple: Double) = multiple * round(number / multiple)

    // modified from https://gamedev.stackexchange.com/questions/83601/from-3d-rotation-snap-to-nearest-90-directions
    private fun snapRotation(direction: AxisAngle4d): AxisAngle4d {
        val x = abs(direction.x)
        val y = abs(direction.y)
        val z = abs(direction.z)
        val angle = roundToNearestMultipleOf(direction.angle, PI / 2)

        return if (x > y && x > z) {
            direction.set(angle, direction.x.sign, 0.0, 0.0)
        } else if (y > x && y > z) {
            direction.set(angle, 0.0, direction.y.sign, 0.0)
        } else {
            direction.set(angle, 0.0, 0.0, direction.z.sign)
        }
    }

    private fun rotationFromAxisAngle(axis: AxisAngle4d): Rotation {
        if (axis.y.absoluteValue < 0.1) {
            // if the axis isn't Y, either we're tilted up/down (which should not happen often) or we haven't moved and it's
            // along the z axis with a magnitude of 0 for some reason. In these cases, we don't rotate.
            return Rotation.NONE
        }

        // normalize into counterclockwise rotation (i.e. positive y-axis, according to testing + right hand rule)
        if (axis.y.sign < 0.0) {
            axis.y = 1.0
            // the angle is always positive and < 2pi coming in
            axis.angle = 2.0 * PI - axis.angle
            axis.angle %= (2.0 * PI)
        }

        val eps = 0.001
        if (axis.angle < eps)
            return Rotation.NONE
        else if ((axis.angle - PI / 2.0).absoluteValue < eps)
            return Rotation.COUNTERCLOCKWISE_90
        else if ((axis.angle - PI).absoluteValue < eps)
            return Rotation.CLOCKWISE_180
        else if ((axis.angle - 3.0 * PI / 2.0).absoluteValue < eps)
            return Rotation.CLOCKWISE_90
        else {
            logger.warn("failed to convert $axis into a rotation")
            return Rotation.NONE
        }
    }

    /**
     * Puts [ship]'s blocks back into the world and tears the ship down. Returns false without touching anything if
     * the ship can't be laid down where it is -- see the height check below.
     */
    /**
     * The exact block map the next [unfillShip] will apply: the ship-to-world matrix with its rotation
     * snapped to the nearest quarter turn, and the sub-block offset every relocated block -- and every
     * rider -- is carried by. Published so the crew's stand-down can measure posts in the lattice the ship
     * is about to be laid into: any other frame misses the snap, and a snap that actually turns shifts a
     * reconstruction by a whole block. [anchor] must be one of the ship's own blocks (the helm).
     */
    fun unfillPlan(ship: ServerShip, anchor: BlockPos): Pair<Matrix4d, Vector3d> =
        unfillPlan(ship, anchor, 0, 0.0, 0)

    /**
     * As above, but able to lay a WRECK down: [rollDegrees] tips her onto her side about her own keel line,
     * and [sink] puts her that many blocks under the ground she came to rest on.
     *
     * Both stay on the block lattice. The roll is a multiple of 90 so rotated block coordinates land back on
     * whole blocks, and the drop that re-seats her works out integral for the same reason -- so a laid wreck
     * reconstructs exactly as cleanly as an upright ship, just lower and on her side.
     */
    fun unfillPlan(
        ship: ServerShip,
        anchor: BlockPos,
        rollDegrees: Int,
        burialFraction: Double,
        maxSink: Int
    ): Pair<Matrix4d, Vector3d> {
        val upright = layMatrix(ship, 0)
        val laid = if (rollDegrees == 0 && burialFraction <= 0.0) {
            upright
        } else {
            val rolled = layMatrix(ship, rollDegrees)
            val (rolledLow, rolledHigh) = verticalSpan(ship, rolled)

            // Measured against her height AFTER the roll, which is the whole point. A first-rate laid on
            // her side is as tall as she is wide, and burying her by a fraction of the height she had while
            // upright put her masts-deep in the seabed -- one test hull could not be found at all. Half of
            // what you can actually see is what "half buried" means.
            val sink = ((rolledHigh - rolledLow) * burialFraction.coerceIn(0.0, 1.0))
                .toInt().coerceIn(0, maxSink)

            // Re-seat her. A roll swings the hull about the SHIP's origin, which is nowhere near her keel,
            // so without this she would come apart somewhere above or below where she actually lay. Put the
            // lowest point of the rolled hull exactly where the lowest point of the upright one was, then
            // take her under by `sink`.
            val drop = lowestCorner(ship, upright) - rolledLow - sink
            Matrix4d().translation(0.0, drop, 0.0).mul(rolled)
        }
        val gridOffset = laid
            .transformPosition(Vector3d(anchor.x + 0.5, anchor.y + 0.5, anchor.z + 0.5))
            .let { Vector3d(floor(it.x) + 0.5 - it.x, floor(it.y) + 0.5 - it.y, floor(it.z) + 0.5 - it.z) }
        return laid to gridOffset
    }

    /** The ship-to-world matrix with her rotation snapped to 90*, optionally rolled onto her side first. */
    private fun layMatrix(ship: ServerShip, rollDegrees: Int): Matrix4d = ship.transform.run {
        val m = Matrix4d()
            .translate(positionInWorld)
            .rotate(snapRotation(AxisAngle4d(shipToWorldRotation)))
        val snapped = snapRotation(AxisAngle4d(shipToWorldRotation))
        // A hull that already came down at an angle has heeled over by herself, and laying her down again
        // would stand her back up. The test is the one rotationFromAxisAngle uses to decide whether block
        // states can be rotated at all: a rotation about anything but Y is a ship that is not upright.
        val upright = snapped.angle < 1.0e-6 || abs(snapped.y) >= 0.9
        if (rollDegrees != 0 && upright) {
            // Applied in the SHIP's own frame, so she rolls about her keel line rather than about a world
            // axis: the longer of her two horizontal spans, which for anything built like a ship is her
            // length. The same rule sizes her wreck box, so the two always agree which way she is facing.
            val hull = ship.shipAABB
            val alongX = hull == null || (hull.maxX() - hull.minX()) >= (hull.maxZ() - hull.minZ())
            m.rotate(
                AxisAngle4d(
                    Math.toRadians(rollDegrees.toDouble()),
                    if (alongX) 1.0 else 0.0, 0.0, if (alongX) 0.0 else 1.0
                )
            )
        }
        m.scale(shipToWorldScaling)
            .translate(-positionInShip.x(), -positionInShip.y(), -positionInShip.z())
    }

    /**
     * Chests fall to whatever will hold them.
     *
     * A wreck loses a fair share of herself on the way down, and what she loses is mostly the deck a chest
     * was standing on -- so the cargo ends up hanging in open water above a hole. Dropping it to the first
     * thing underneath puts it on the seabed, or on the part of the hull that DID survive, which is where a
     * diver would expect to find it.
     *
     * Lowest first, so a chest that has already landed can be the thing the next one lands on.
     *
     * A double chest moves as a PAIR and only as far as the shyer half can go. Letting the two halves fall
     * independently would tear the pair in two -- one block of a two-block thing, with the contents of both
     * behind whichever half kept the block entity.
     *
     * (0.1.4) Underwater a chest lands waterlogged as the water it fell into was, and the cell it fell out of goes back
     * to the sea when it was the sea's before the wreck came ([wet]): relocateBlock leaves air there, an air bubble on
     * the seabed.
     */
    private fun settleCargo(
        level: ServerLevel,
        placed: Set<Triple<BlockPos, BlockPos, BlockState>>,
        wet: Set<BlockPos> = emptySet()
    ) {
        val floor = level.minBuildHeight + 1
        val moved = HashSet<BlockPos>()

        for (pos in placed.map { it.second }.sortedBy { it.y }) {
            if (pos in moved) continue
            val state = level.getBlockState(pos)
            if (!state.`is`(WRECK_SETTLES)) continue

            // The other half, when there is one. Read off the CURRENT state, not the shipyard's: a rolled
            // wreck lays its chests out having never rotated their block states, so the pairing on the
            // ground is whatever actually ended up next to what.
            val partner = if (state.hasProperty(ChestBlock.TYPE) &&
                state.getValue(ChestBlock.TYPE) != ChestType.SINGLE
            ) {
                pos.relative(ChestBlock.getConnectedDirection(state))
            } else {
                null
            }
            val halves = if (partner != null && level.getBlockState(partner).`is`(WRECK_SETTLES)) {
                listOf(pos, partner)
            } else {
                listOf(pos)
            }

            val drop = halves.minOf { fallDistance(level, it, floor) }
            if (drop <= 0) continue

            for (half in halves) {
                val to = half.below(drop)
                val landsWet = level.getFluidState(to).`is`(FluidTags.WATER)
                level.relocateWithPoi(half, to, true, null, Rotation.NONE)
                val landed = level.getBlockState(to)
                if (landed.hasProperty(BlockStateProperties.WATERLOGGED) &&
                    landed.getValue(BlockStateProperties.WATERLOGGED) != landsWet
                ) {
                    level.setBlock(to, landed.setValue(BlockStateProperties.WATERLOGGED, landsWet), Block.UPDATE_ALL)
                }
                if (half in wet) level.setBlock(half, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL)
                moved.add(half)
            }
        }
    }

    /**
     * How far [pos] can fall before something stops it: open air and water are not something.
     * (0.1.4) Nor kelp or seagrass, but a WATERLOGGED block with a shape is: a wreck's own slabs and fences come out
     * waterlogged underwater now, and a chest falling through them would overwrite them.
     */
    private fun fallDistance(level: ServerLevel, pos: BlockPos, floor: Int): Int {
        var drop = 0
        val cursor = BlockPos.MutableBlockPos()
        while (pos.y - drop - 1 >= floor) {
            cursor.set(pos.x, pos.y - drop - 1, pos.z)
            val below = level.getBlockState(cursor)
            if (!below.isAir && (below.fluidState.isEmpty || !below.getCollisionShape(level, cursor).isEmpty)) break
            drop++
        }
        return drop
    }

    /**
     * (0.1.4) A hull taken apart underwater: every one of her blocks written where the world had water ([wet]) gets the
     * water back. A waterloggable block is waterlogged through its own placeLiquid, which is also what puts out a
     * campfire (and plays its hiss) or a candle; a lit candle cake is put out by hand, as it holds no water; fire is
     * drowned; and a cell the block updates left empty (a torch that lost its wall) is the sea's again. Without this a
     * sunk hull's slabs, fences and stairs came out dry, little pockets of air on the seabed, and her fires burned on.
     */
    private fun drownBlocks(level: ServerLevel, wet: Set<BlockPos>) {
        val water = Fluids.WATER.getSource(false)
        for (pos in wet) {
            val state = level.getBlockState(pos)
            val block = state.block
            when {
                state.isAir || block is BaseFireBlock ->
                    level.setBlock(pos, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL)
                block is SimpleWaterloggedBlock && state.hasProperty(BlockStateProperties.WATERLOGGED) ->
                    if (!state.getValue(BlockStateProperties.WATERLOGGED)) block.placeLiquid(level, pos, state, water)
                block is CandleCakeBlock && state.getValue(CandleCakeBlock.LIT) ->
                    level.setBlock(pos, state.setValue(CandleCakeBlock.LIT, false), Block.UPDATE_ALL)
            }
        }
    }

    /**
     * (0.1.4 review) The inclusive block box (minX, minY, minZ, maxX, maxY, maxZ, in shipyard coordinates) of every block
     * [unfillShip]'s walk moves: each non-air block in the sections of her active chunks, walked as that loop walks
     * them. Null when there is nothing to move.
     */
    private fun occupiedBox(level: ServerLevel, ship: ServerShip): IntArray? {
        val box = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE)
        ship.activeChunksSet.forEach { chunkX, chunkZ ->
            val chunk = level.getChunk(chunkX, chunkZ)
            for (sectionIndex in 0 until chunk.sections.size) {
                val section = chunk.sections[sectionIndex]
                if (section == null || section.hasOnlyAir()) continue
                val bottomY = (sectionIndex shl 4) + level.minBuildHeight
                for (x in 0..15) {
                    for (y in 0..15) {
                        for (z in 0..15) {
                            if (section.getBlockState(x, y, z).isAir) continue
                            val realX = (chunkX shl 4) + x
                            val realY = bottomY + y
                            val realZ = (chunkZ shl 4) + z
                            if (realX < box[0]) box[0] = realX
                            if (realY < box[1]) box[1] = realY
                            if (realZ < box[2]) box[2] = realZ
                            if (realX > box[3]) box[3] = realX
                            if (realY > box[4]) box[4] = realY
                            if (realZ > box[5]) box[5] = realZ
                        }
                    }
                }
            }
        }
        return if (box[0] == Int.MAX_VALUE) null else box
    }

    /** The world Y of the lowest corner of the ship's block box through [m]. */
    private fun lowestCorner(ship: ServerShip, m: Matrix4d): Double = verticalSpan(ship, m).first

    /** The world Y of the lowest and highest corners of the ship's block box through [m]. */
    private fun verticalSpan(ship: ServerShip, m: Matrix4d): Pair<Double, Double> {
        val b = ship.shipAABB ?: return 0.0 to 0.0
        val probe = Vector3d()
        var lowest = Double.MAX_VALUE
        var highest = -Double.MAX_VALUE
        for (x in intArrayOf(b.minX(), b.maxX() + 1)) {
            for (y in intArrayOf(b.minY(), b.maxY() + 1)) {
                for (z in intArrayOf(b.minZ(), b.maxZ() + 1)) {
                    val corner = m.transformPosition(probe.set(x.toDouble(), y.toDouble(), z.toDouble()))
                    lowest = min(lowest, corner.y)
                    highest = max(highest, corner.y)
                }
            }
        }
        if (lowest == Double.MAX_VALUE) return 0.0 to 0.0
        return lowest to highest
    }

    /**
     * Take [ship] apart into world blocks.
     *
     * [wreck] is the difference between a captain disassembling her at the wheel and a hull that was shot
     * down coming apart where it fell. A wreck MERGES with the ground -- see [WRECK_DISCARD] and
     * [WRECK_PRESERVE] -- rather than stamping a ship-shaped hole into it. It defaults false, so every
     * existing caller keeps the exact behaviour it had.
     *
     * (0.1.4) [drown]: she is coming apart underwater, so every block written where the world had water is
     * waterlogged afterwards ([drownBlocks]); a hull on land has no water under her blocks, so it never matters there.
     * [crash]: the land crash of a helm-less ship -- no roll, no burial, nothing struck off by tag, but the wreck
     * shatter chances in full on her bottom half (by world height, as she lies) and crashTopShatterScale of them on her
     * top half, sail blocks no line names rolling at the wood line's chance. Her chests settle as a wreck's do.
     */
    fun unfillShip(
        level: ServerLevel,
        ship: ServerShip,
        shipCenter: BlockPos,
        center: BlockPos,
        wreck: Boolean = false,
        burialFraction: Double = 0.0,
        maxSink: Int = 0,
        rollDegrees: Int = 0,
        drown: Boolean = false,
        crash: Boolean = false
    ): Boolean {
        val rotation: Rotation = ship.transform.shipToWorldRotation
            .let(::AxisAngle4d)
            .let(ShipAssembler::snapRotation)
            .let(::rotationFromAxisAngle)

        val (shipToWorld, gridOffset) = unfillPlan(ship, shipCenter, rollDegrees, burialFraction, maxSink)

        // Every block below is written to floor(its world centre), and nothing downstream checks that against the
        // world's height range: a hull straddling the build ceiling -- which a high-flying ship reaches easily --
        // relocates blocks into a chunk section that doesn't exist and takes the server down with an out-of-bounds
        // index. Bail out before anything is mutated. Refusing beats the alternatives: skipping the offending
        // blocks would silently delete the top of someone's build, and clamping them would fuse it into a slab.
        // The rotation is snapped to 90* here, so the ship's block AABB through this matrix is exact.
        // (0.1.4 review) Measured over the blocks the walk below will really move ([occupiedBox]), not her shipAABB:
        // that is VS2's voxel box, and a block VS2 types as air (any such block, such as foliage on a hull built before
        // Armada's shipyard hook kept it solid) stands outside it yet is moved all the same -- leaves a block or two
        // above her top voxel passed this check and were written past the ceiling. Through block CENTRES, which is where the walk floors
        // each block to its cell, so the test is exact.
        val bounds = occupiedBox(level, ship)
        // (0.1.4) The world height that splits a crashing hull into the half that ground into the land and the half above.
        var crashMidY = Double.NaN
        if (bounds != null) {
            val probe = Vector3d()
            var lowest = Double.MAX_VALUE
            var highest = -Double.MAX_VALUE
            for (x in intArrayOf(bounds[0], bounds[3])) {
                for (y in intArrayOf(bounds[1], bounds[4])) {
                    for (z in intArrayOf(bounds[2], bounds[5])) {
                        val centre = shipToWorld.transformPosition(probe.set(x + 0.5, y + 0.5, z + 0.5))
                        lowest = min(lowest, centre.y)
                        highest = max(highest, centre.y)
                    }
                }
            }
            if (level.isOutsideBuildHeight(floor(lowest).toInt()) ||
                level.isOutsideBuildHeight(floor(highest).toInt())
            ) {
                return false
            }
            crashMidY = (lowest + highest) / 2.0
        }

        ship.isStatic = true

        val alloc0 = Vector3d()

        // gridOffset (from unfillPlan): every block below is written to floor(its world center), so a ship at
        // any sub-block offset -- which is every ship that hasn't come to rest exactly on the grid -- has its
        // whole structure snapped to the block grid on the way out, moving it by up to half a block on each
        // axis. The entities standing on it are not part of that write. When the deck rises into a player's
        // feet it leaves them embedded in it: never on ground (so no jump, and mining runs at the airborne
        // penalty), every neighbouring block at foot level is deck too, and the server keeps correcting the
        // client's attempt to fall out -- the rapid bob. Relogging can't clear it, because the position
        // genuinely is inside the block. So carry whatever was riding the ship by the same offset the blocks
        // take. Measured off the helm, which is one of this ship's own blocks and so goes through exactly the
        // math the loop applies; a 90-degree rotation maps the lattice onto itself, so one vector describes
        // the whole move.

        // Captured BEFORE the relocation: the block updates it triggers can spawn entities of their own (falling
        // sand off a column that just lost its support), and those already appear at their final position. The
        // query box is deliberately generous -- worldAABB is the hull, and someone standing on deck is a hair
        // outside it -- with the destination check below, not the box, keeping bystanders out of the move.
        val worldToShip = ship.transform.worldToShip
        val footprint = ship.worldAABB
        val riders = level.getEntities(
            null as Entity?,
            AABB(
                footprint.minX() - 1.0, footprint.minY() - 1.0, footprint.minZ() - 1.0,
                footprint.maxX() + 1.0, footprint.maxY() + 1.0, footprint.maxZ() + 1.0
            )
        ).filter { !it.isPassenger && it !is HangingEntity }

        // Fixtures -- item frames, paintings, leash knots -- are a separate problem from riders, and they were
        // being lost. A rider stands on the deck and is therefore at a WORLD position, which is what the query
        // above finds. Anything hanging on the hull was relocated INTO the shipyard when the ship assembled, so
        // it is nowhere near that box: disassembly moved the blocks out from under it and left it behind,
        // attached to a wall that no longer existed. Assembly learned to carry these in; nothing carried them
        // back out.
        //
        // Their anchor blocks are recorded now, while the shipyard still exists, and replayed through the same
        // transform the blocks take, below.
        val shipyardEntities = ship.shipAABB?.let { b ->
            val box = AABB(
                (b.minX() - 3).toDouble(), (b.minY() - 3).toDouble(), (b.minZ() - 3).toDouble(),
                (b.maxX() + 4).toDouble(), (b.maxY() + 4).toDouble(), (b.maxZ() + 4).toDouble()
            )
            // getEntities, not getEntitiesOfClass: the riders query above uses it and reliably sees ship-space
            // entities, and VS2 mixes into entity lookups -- the two calls do not necessarily agree.
            //
            // And BECAUSE the lookup is ship-aware, a shipyard box can answer with WORLD entities standing
            // on the hull's rendered position. Those already have correct world coordinates; putting one
            // through shipToWorld a SECOND time hurled it tens of thousands of blocks into nowhere -- that
            // was the gun seats, and their riders with them: the entire "crew nowhere to be found" report.
            // Only genuine shipyard residents take this ride.
            level.getEntities(null as Entity?, box).filter {
                VS2ChunkAllocator.isChunkInShipyardCompanion(it.blockX shr 4, it.blockZ shr 4)
            }
        } ?: emptyList()
        val fixtures = shipyardEntities.filterIsInstance<HangingEntity>()
        val fixtureAnchors = fixtures.associateWith { it.pos }

        // Everything ELSE living in the shipyard -- an armour stand placed on the deck after she sailed is the
        // one that bites. It is not a HangingEntity, so the fixture carry above could never take it, and it is
        // nowhere near the world-space riders box either: disassembly left it behind in a shipyard that goes
        // away with the ship, and the stand and everything on it went with it. Carried by the same transform
        // the riders take, since like a rider it is positioned rather than anchored to a wall.
        // Players are never in here (they ride a seat, or stand on the deck in world space); passengers move
        // with whatever carries them.
        val stowaways = shipyardEntities.filter {
            it !is HangingEntity && it !is Player && !it.isPassenger &&
                // A seat stands its own rider down when the ship dies (serverSeatTick); it needs no carry,
                // and it must never get one.
                it !is ShipMountingEntity && it !is DeckSeat
        }

        val chunksToBeUpdated = mutableMapOf<ChunkPos, Pair<ChunkPos, ChunkPos>>()

        ship.activeChunksSet.forEach { chunkX, chunkZ ->
            chunksToBeUpdated[ChunkPos(chunkX, chunkZ)] =
                Pair(ChunkPos(chunkX, chunkZ), ChunkPos(chunkX, chunkZ))
        }

        val chunkPairs = chunksToBeUpdated.values.toList()
        val chunkPoses = chunkPairs.flatMap { it.toList() }
        val chunkPosesJOML = chunkPoses.map { it.toJOML() }

        // Send a list of all the chunks that we plan on updating to players, so that they
        // defer all updates until assembly is finished
        level.players().forEach { player ->
            with (vsCore.simplePacketNetworking) {
                PacketStopChunkUpdates(chunkPosesJOML).sendToClient(player.playerWrapper)
            }
        }

        val toUpdate = Sets.newHashSet<Triple<BlockPos, BlockPos, BlockState>>()

        // Blocks that are NOT coming with her: struck off by tag, torn away on the way down, or beaten by
        // something the world would rather keep. Collected rather than cleared in place, because the walk
        // below is reading the very chunk sections a clear would rewrite.
        val discarded = ArrayList<BlockPos>()
        val shatter = if (wreck || crash) WreckDamage.rules() else emptyList()
        // (0.1.4) The land crash's two halves, and the sails it rolls as wood.
        val crashTopScale = EurekaConfig.SERVER.crashTopShatterScale.coerceIn(0.0, 1.0)
        val crashSails = if (crash) WreckDamage.sailBlocks() else emptySet()
        val crashSailPercent = if (crash) WreckDamage.woodPercent(shatter) else 0
        // (0.1.4) Where the world had water under one of her blocks, for drownBlocks.
        val wet = HashSet<BlockPos>()

        ship.activeChunksSet.forEach { chunkX, chunkZ ->
            val chunk = level.getChunk(chunkX, chunkZ)
            for (sectionIndex in 0 until chunk.sections.size) {
                val section = chunk.sections[sectionIndex]

                if (section == null || section.hasOnlyAir()) continue

                val bottomY = sectionIndex shl 4

                for (x in 0..15) {
                    for (y in 0..15) {
                        for (z in 0..15) {
                            val state = section.getBlockState(x, y, z)
                            if (state.isAir) continue

                            val realX = (chunkX shl 4) + x
                            val realY = bottomY + y + level.minBuildHeight
                            val realZ = (chunkZ shl 4) + z
                            val inShipPos = BlockPos(realX, realY, realZ)

                            if (wreck &&
                                (state.`is`(WRECK_DISCARD) || WreckDamage.shatters(state, shatter, level.random))
                            ) {
                                discarded.add(inShipPos)
                                continue
                            }

                            val inWorldPos = shipToWorld.transformPosition(alloc0.set(realX + 0.5, realY + 0.5, realZ + 0.5)).floor()

                            val inWorldBlockPos = BlockPos(inWorldPos.x.toInt(), inWorldPos.y.toInt(), inWorldPos.z.toInt())

                            // (0.1.4 review) The net under the height check above, which measures these same blocks: a
                            // write past the build limit takes the server down, so a block that would land there stays
                            // behind as discarded rather than crash it.
                            if (level.isOutsideBuildHeight(inWorldBlockPos)) {
                                discarded.add(inShipPos)
                                continue
                            }

                            // (0.1.4) The land crash: her bottom half ground away as she settled, her top half a little.
                            if (crash && !wreck) {
                                val scale = if (inWorldPos.y + 0.5 < crashMidY) 1.0 else crashTopScale
                                if (WreckDamage.crashShatters(state, shatter, level.random, scale, crashSails, crashSailPercent)) {
                                    discarded.add(inShipPos)
                                    continue
                                }
                            }

                            // The one place the world ever beats the ship. Everything else it lands on --
                            // sand, gravel, stone, water -- gives way, and that giving way is the burial.
                            if (wreck && level.getBlockState(inWorldBlockPos).`is`(WRECK_PRESERVE)) {
                                discarded.add(inShipPos)
                                continue
                            }

                            // (0.1.4) Read before the write below overwrites it: was this the sea's?
                            if (drown && level.getFluidState(inWorldBlockPos).`is`(FluidTags.WATER)) wet.add(inWorldBlockPos)
                            toUpdate.add(Triple(inShipPos, inWorldBlockPos, state))
                            level.relocateWithPoi(inShipPos, inWorldBlockPos, false, null, rotation)
                        }
                    }
                }
            }
        }

        // Taken out of the shipyard by hand, because NOTHING else will.
        //
        // unfillShip does not delete the ship -- it empties her and sets her static, and vs-core reaps a hull
        // once there is nothing left in it. A block merely skipped above is a block still standing in the
        // shipyard, so the ship never becomes empty and never goes: the first cut left every cannon on a
        // sunk hull floating at the wreck's old angle, solid, clickable, and droppable for its gunpowder.
        // A ghost ship made of exactly the parts that were supposed to be destroyed.
        //
        // Contents first and drops suppressed. A cannon holds its powder and shot, and a wreck's guns going
        // down with her should not rain their ammunition into the sea on the way.
        for (pos in discarded) {
            (level.getBlockEntity(pos) as? Clearable)?.clearContent()
            level.setBlock(
                pos, Blocks.AIR.defaultBlockState(),
                Block.UPDATE_KNOWN_SHAPE or Block.UPDATE_SUPPRESS_DROPS
            )
        }
        // We update the blocks after they're set to prevent blocks from breaking
        for (triple in toUpdate) {
            updateBlock(level, triple.first, triple.second, triple.third)
        }

        // (0.1.4) The water back into her, before her chests settle through it.
        if (wet.isNotEmpty()) drownBlocks(level, wet)

        if (wreck || crash) settleCargo(level, toUpdate, wet)

        // A sunk ship's engines are cold ones. Done HERE, on the world copy, rather than in the shipyard
        // before the move: relocateBlock rebuilds the block entity from a saved tag, so anything doused on
        // the way out would simply be restored on the way in.
        if (wreck) {
            for ((_, worldPos, _) in toUpdate) {
                val placed = level.getBlockState(worldPos)
                if (!placed.hasProperty(HEAT)) continue
                (level.getBlockEntity(worldPos) as? EngineBlockEntity)?.douse()
                if (placed.getValue(HEAT) != 0) {
                    level.setBlock(worldPos, placed.setValue(HEAT, 0), Block.UPDATE_ALL)
                }
            }
        }

        // The world blocks exist again, so the walls these hang on are back: move each fixture onto the world
        // block its shipyard anchor became, using the same centre-of-block transform the blocks themselves took.
        // Setting the anchor first matters -- setDirection recalculates position and bounding box FROM it, and a
        // hanging entity whose facing no longer meets a wall fails survives() and pops off on the next tick.
        val alloc2 = Vector3d()
        for (entity in fixtures) {
            if (entity.isRemoved) continue
            // A wreck loses hers. These hang on walls, and a hull that came to rest on her side puts those
            // walls at an angle nothing was ever nailed to; carrying a frame across only for vanilla to
            // knock it off a tick later is the same loss with an extra step. See WRECK_DISCARD.
            if (wreck) {
                entity.discard()
                continue
            }
            val anchor = fixtureAnchors[entity] ?: continue
            // gridOffset, exactly as the BLOCKS take it: every block is written to floor(its world centre)
            // plus this half-block snap, and a frame anchored to the unsnapped position lands up to a block
            // off the wall it hangs on -- where survives() fails and vanilla pops it off a tick later. That
            // is the whole "frames disappear on disassembly" report; the carry was working all along.
            val moved = shipToWorld
                .transformPosition(alloc2.set(anchor.x + 0.5, anchor.y + 0.5, anchor.z + 0.5))
                .add(gridOffset)
                .floor()
            val worldAnchor = BlockPos(moved.x.toInt(), moved.y.toInt(), moved.z.toInt())

            entity.pos = worldAnchor
            if (entity is HangingEntity) {
                // Rotation is snapped to 90* above, so a hull that turned takes its frames round with it.
                entity.setDirection(rotation.rotate(entity.direction))
            } else {
                entity.setPos(worldAnchor.x + 0.5, worldAnchor.y + 0.5, worldAnchor.z + 0.5)
            }
            // Tell the CLIENTS. A vanilla item frame never moves, so its sync policy is "never send
            // position updates" (updateInterval = MAX_VALUE, no deltas) -- the server-side move above is
            // correct, but without this every client keeps its copy at the old shipyard coordinates,
            // invisible 28 million blocks away. That was the whole "frames disappear on disassembly,
            // return on reassembly" report: reassembly carried the server frame back INTO a shipyard,
            // where the ship renderer showed it again. One explicit teleport broadcast closes it.
            level.chunkSource.chunkMap.broadcast(entity, ClientboundTeleportEntityPacket(entity))
        }

        // The stowaways ride the same round trip as the riders below, but FROM shipyard space: their stored
        // position is where they stood on the deck, so one shipToWorld is the whole move.
        val alloc3 = Vector3d()
        for (entity in stowaways) {
            if (entity.isRemoved) continue
            if (wreck) { entity.discard(); continue }
            val to = shipToWorld.transformPosition(alloc3.set(entity.x, entity.y, entity.z)).add(gridOffset)
            entity.teleportTo(to.x, to.y, to.z)
            // Same client-sync insurance as the fixtures: an armour stand syncs on a slow clock, and a
            // 28-million-block jump deserves better than "eventually".
            level.chunkSource.chunkMap.broadcast(entity, ClientboundTeleportEntityPacket(entity))
        }
        // The world blocks exist again: put the riders back where the structure carried them. A ship-space round
        // trip rather than a plain translate, so the rotation snap (up to the helm's disassemble threshold of
        // yaw) turns them with the hull instead of leaving them offset from it.
        val alloc1 = Vector3d()
        for (entity in riders) {
            if (entity.isRemoved) continue
            val to = shipToWorld
                .transformPosition(worldToShip.transformPosition(alloc1.set(entity.x, entity.y, entity.z)))
                .add(gridOffset)
            val moved = entity.boundingBox.move(to.x - entity.x, to.y - entity.y, to.z - entity.z)
            // A destination inside a block means this was never riding the ship -- a bystander standing against
            // the hull, caught by the generous query box. Leave it be; where it already is, is free.
            if (level.getBlockCollisions(entity, moved).iterator().hasNext()) continue
            entity.teleportTo(to.x, to.y, to.z)
        }

        level.server.executeIf(
            // This condition will return true if all modified chunks have been both loaded AND
            // chunk update packets were sent to players
            { chunkPoses.all(level::isTickingChunk) }
        ) {
            // Once all the chunk updates are sent to players, we can tell them to restart chunk updates
            level.players().forEach { player ->
                with (vsCore.simplePacketNetworking) {
                    PacketRestartChunkUpdates(chunkPosesJOML).sendToClient(player.playerWrapper)
                }
            }
        }
        return true
    }

    private fun bfs(
        level: ServerLevel,
        start: BlockPos,
        blocks: DenseBlockPosSet,
        predicate: (BlockPos, BlockState) -> Boolean
    ): Boolean {

        val blacklist = DenseBlockPosSet()
        val stack = ObjectArrayList<BlockPos>()

        // Mark seeds as visited as they're queued -- the SAME guard the pop loop uses below. Without it,
        // start's neighbors sit on the stack un-blacklisted, so once start itself is reached (a neighbor
        // re-offers it) it re-offers those same neighbors and they get processed a SECOND time. That
        // double-fires the predicate's side effects (the helm's floater/balloon/blockCount tally),
        // inflating the counts the assembler and applyControl consume. start is deliberately NOT
        // blacklisted: it must be reachable exactly once so ShipHelmBlock is counted (helms >= 1).
        directions(start) {
            if (!blacklist.contains(it.x, it.y, it.z)) {
                blacklist.add(it.x, it.y, it.z)
                stack.push(it)
            }
        }

        while (!stack.isEmpty) {
            val pos = stack.pop()

            if (predicate(pos, level.getBlockState(pos))) {
                blocks.add(pos.x, pos.y, pos.z)
                directions(pos) {
                    if (!blacklist.contains(it.x, it.y, it.z)) {
                        blacklist.add(it.x, it.y, it.z)
                        stack.push(it)
                    }
                }
            }
            if ((EurekaConfig.SERVER.maxShipBlocks > 0) and (blocks.size > EurekaConfig.SERVER.maxShipBlocks)) {
                logger.info("Stopped ship assembly due too many blocks")
                return false
            }
        }
        if (EurekaConfig.SERVER.maxShipBlocks > 0) {
            logger.info("Assembled ship with ${blocks.size} blocks, out of ${EurekaConfig.SERVER.maxShipBlocks} allowed")
        }
        return true
    }

    // Decides whether a patch of terrain-type blocks is part of a player's build or part of the world.
    //
    // Minecraft keeps no record of who placed a block -- a grass block in a hill and a grass block laid as
    // a ship's deck are the same value in the same chunk array -- so origin cannot be looked up; it has to
    // be inferred. What does distinguish a build from the landscape is EXTENT. A deck is a pocket of at
    // most a few thousand blocks sealed in by hull and air; a beach or a hillside just keeps going. So
    // when assembly meets a block of a terrain-type kind (the vs_eureka:assemble_terrain tag) it floods
    // outward through terrain-type blocks alone and asks whether the patch ENDS. Ends within the budget:
    // it is a build, and the whole patch sails. Still going when the budget runs out: it is the world, and
    // the whole patch stays. Air, hull blocks and blacklisted blocks bound the flood on every side.
    //
    // The honest limits of the inference: a genuinely tiny landform -- a sand islet smaller than the
    // budget -- reads as a build, so a ship parked touching one will take it. And a deck that physically
    // touches the shore reads as the world, so it stays behind exactly as it would have before. Both
    // resolve the moment the ship isn't parked against the thing it's being confused with.
    //
    // Verdicts are cached per assembly, and a flood that runs into an already-rejected patch rejects
    // immediately -- it has just proven it is connected to the same landmass.
    class TerrainPocketClassifier(
        private val level: ServerLevel,
        private val budget: Int,
        private val walkable: (BlockState) -> Boolean,
    ) {
        private val accepted = LongOpenHashSet()
        private val rejected = LongOpenHashSet()

        fun isBoundedPocket(start: BlockPos): Boolean {
            val startKey = start.asLong()
            if (accepted.contains(startKey)) return true
            if (rejected.contains(startKey)) return false
            if (budget <= 0) return false // 0 restores the old behavior: terrain-type blocks never assemble

            val region = LongOpenHashSet()
            val stack = ObjectArrayList<BlockPos>()
            region.add(startKey)
            stack.push(start)
            var bounded = true
            while (bounded && !stack.isEmpty) {
                val pos = stack.pop()
                directions(pos) {
                    val key = it.asLong()
                    if (bounded && !region.contains(key)) {
                        if (rejected.contains(key)) {
                            bounded = false // joined a patch already proven to be the landmass
                        } else if (walkable(level.getBlockState(it))) {
                            region.add(key)
                            if (region.size > budget) bounded = false else stack.push(it)
                        }
                    }
                }
            }
            if (bounded) accepted.addAll(region) else rejected.addAll(region)
            return bounded
        }
    }

    private fun directions(center: BlockPos, lambda: (BlockPos) -> Unit) {
        // diagonals=false means 6-connectivity ONLY; without this return the 26-neighbor loop
        // below always ran too, making the toggle a no-op (bug inherited from upstream).
        if (!EurekaConfig.SERVER.diagonals) {
            Direction.entries.forEach { lambda(center.relative(it)) }
            return
        }
        for (x in -1..1) {
            for (y in -1..1) {
                for (z in -1..1) {
                    if (x != 0 || y != 0 || z != 0) {
                        lambda(center.offset(x, y, z))
                    }
                }
            }
        }
    }

    private val logger by logger()
}
