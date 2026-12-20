package org.valkyrienskies.eureka.util

import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import org.valkyrienskies.eureka.EurekaBlocks
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.block.BalloonBlock
import org.valkyrienskies.eureka.block.FloaterBlock
import org.valkyrienskies.mod.common.BlockStateInfo
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The Eureka Auto-Shipwright. Runs during helm assembly (from ShipHelmBlockEntity.assemble), AFTER the
 * connected block set is collected but BEFORE the ship object is created, so it can replace hull
 * blocks in the world and cancel cleanly (no ship, no world mutation) if requirements aren't met.
 *
 * When the assembling player has a mode enabled ([AssemblerPreferences]):
 *  - `floater`: computes how many floaters keep the keel at the waterline (interior dry) and replaces
 *    whitelisted hull blocks with floaters, LAYER BY LAYER FROM THE KEEL UP -- each layer is drained
 *    across the whole material whitelist (oak plank, then spruce, then logs -- config order) before the
 *    next layer up, so the buoyancy stays packed as low as possible.
 *  - `balloon`: computes how many balloons let the ship ASCEND (sized for a target climb speed, not just
 *    neutral hover -- see [BuoyancyMath.ascendFactor] / assemblerBalloonAscendRate) and replaces whitelisted
 *    hull blocks (wool by default) with balloons, LAYER BY LAYER FROM THE TOP DOWN (same per-layer whitelist
 *    drain), so the lift stays packed as high as possible.
 *  - `balloonReplaceAll`: skips the sizing for balloons entirely and converts EVERY whitelisted block in the
 *    hull. For a ship built to be all lift, where the right answer is "as many as this will hold" and typing
 *    a percentage over a computed target is a guess at the same thing. Floaters have no equivalent: more
 *    floaters than the waterline calls for just makes a boat ride high and roll, whereas more balloons
 *    straightforwardly climb better.
 *  - both floater and balloon: balloons sized for flight + floaters sized for the resting waterline.
 *
 * Nothing is free in survival: the player must have the required floater/balloon items in inventory or the
 * whole assembly is cancelled with a chat message (kept in the chat history, press T) so the player can read
 * the full multi-line shortfall detail. In CREATIVE the items are drawn from the game's infinite supply and
 * nothing is consumed, the same way placing a block by hand is free there. Counts are solved against the ship's FINAL
 * post-swap mass (each replacement changes the total), through [BuoyancyMath] -- the same code
 * `/vs get-ship-weight` and the helm's "now +N%" readout use, so all three agree. Block masses are read live
 * from [BlockStateInfo], so pack rebalances are honored.
 *
 * Both counts include the server's floater and balloon boosts (12-08 request): BuoyancyMath solves for the fewest
 * floaters or balloons that reach the target with the boost their own number earns, so the more a boost gives, the
 * fewer it fits, and the summary says what the boost came to.
 */
object EurekaAssembler {

    // The count<->mass feedback (each swap changes ship mass, which changes the count needed) is a
    // fast-converging fixpoint; this is a generous cap so it always terminates.
    private const val MAX_SOLVE_ITERATIONS = 32

    // (0.1.4) The fewest floaters Fit Floaters leaves a hull with, so she always reads as a boat.
    private const val MIN_FLOATERS = 1

    sealed interface Outcome
    class Cancelled(val message: Component) : Outcome
    class Applied(
        val floatersPlaced: Int,
        val balloonsPlaced: Int,
        val fromCreative: Boolean,
        val balloonsReplacedAll: Boolean = false,
        // What the floater and balloon boosts come to on her finished counts, for the summary (12-08 request).
        val floaterBoost: Double = 1.0,
        val balloonBoost: Double = 1.0,
        // (0.1.4) Fit Sails: how many balloons went back to sails.
        val sailsRestored: Int = 0,
        // (0.1.4) Each balloon fitted, by WORLD position, with the registry id of the sail it replaced (FittedSails).
        val fittedSails: Map<BlockPos, String> = emptyMap(),
        // (0.1.4) Survival: how many swapped-out blocks were handed back, how many went into which chest or barrel, and
        // what those holds must hold once she is built (written then, at their shipyard spots -- ShipwrightStock).
        val returned: Int = 0,
        val boxUse: Map<String, Int> = emptyMap(),
        val boxWrites: Map<BlockPos, List<ItemStack>> = emptyMap()
    ) : Outcome

    private fun massOf(state: BlockState): Double = BlockStateInfo.get(state)?.first ?: 0.0

    private fun idOf(block: Block): String = BuiltInRegistries.BLOCK.getKey(block).toString()

    // A hull block eligible for replacement: its world position, its current VS mass, and the source block
    // (the balloon path needs the source to pick the color-matched balloon variant).
    private class Candidate(val pos: BlockPos, val mass: Double, val block: Block)

    // The dye color a source block maps its balloon to, read from the registry path (red_wool /
    // red_concrete -> RED). Start-anchored "<color>_" prefix, so light_blue/light_gray win over blue/gray
    // with no ambiguity. null = no color match (use the plain uncolored balloon).
    private fun dyeColorOf(block: Block): DyeColor? {
        val path = BuiltInRegistries.BLOCK.getKey(block).path
        return DyeColor.values().firstOrNull { path.startsWith(it.serializedName + "_") }
    }

    // The balloon block to place for a given source color. Every DyeColor has a matching Eureka balloon;
    // an uncolored/unmatched source (null) uses the plain balloon.
    private fun balloonBlockFor(color: DyeColor?): Block = when (color) {
        DyeColor.WHITE -> EurekaBlocks.WHITE_BALLOON.get()
        DyeColor.ORANGE -> EurekaBlocks.ORANGE_BALLOON.get()
        DyeColor.MAGENTA -> EurekaBlocks.MAGENTA_BALLOON.get()
        DyeColor.LIGHT_BLUE -> EurekaBlocks.LIGHT_BLUE_BALLOON.get()
        DyeColor.YELLOW -> EurekaBlocks.YELLOW_BALLOON.get()
        DyeColor.LIME -> EurekaBlocks.LIME_BALLOON.get()
        DyeColor.PINK -> EurekaBlocks.PINK_BALLOON.get()
        DyeColor.GRAY -> EurekaBlocks.GRAY_BALLOON.get()
        DyeColor.LIGHT_GRAY -> EurekaBlocks.LIGHT_GRAY_BALLOON.get()
        DyeColor.CYAN -> EurekaBlocks.CYAN_BALLOON.get()
        DyeColor.PURPLE -> EurekaBlocks.PURPLE_BALLOON.get()
        DyeColor.BLUE -> EurekaBlocks.BLUE_BALLOON.get()
        DyeColor.BROWN -> EurekaBlocks.BROWN_BALLOON.get()
        DyeColor.GREEN -> EurekaBlocks.GREEN_BALLOON.get()
        DyeColor.RED -> EurekaBlocks.RED_BALLOON.get()
        DyeColor.BLACK -> EurekaBlocks.BLACK_BALLOON.get()
        null -> EurekaBlocks.BALLOON.get()
    }

    // Candidate hull positions whose block id is in [whitelist], sorted LAYER-MAJOR: fill exhausts the
    // ENTIRE material whitelist on one layer before moving to the next, so lift blocks stay packed at the
    // extreme layer (floaters lowest, balloons highest) instead of a single material draining top-to-bottom
    // first. Primary key is Y (asc when [bottomUp], desc otherwise); WITHIN a layer the whitelist index
    // still decides which material converts first (oak plank before spruce, ...); X/Z break ties for
    // determinism.
    private fun candidates(
        level: ServerLevel,
        positions: Set<BlockPos>,
        whitelist: List<String>,
        bottomUp: Boolean
    ): List<Candidate> {
        if (whitelist.isEmpty()) return emptyList()
        val priority = HashMap<String, Int>(whitelist.size)
        whitelist.forEachIndexed { i, id -> priority.putIfAbsent(id, i) }

        val ranked = ArrayList<Pair<Int, Candidate>>()
        for (pos in positions) {
            val state = level.getBlockState(pos)
            val idx = priority[idOf(state.block)] ?: continue
            ranked.add(idx to Candidate(pos, massOf(state), state.block))
        }
        val byLayer: Comparator<Pair<Int, Candidate>> =
            if (bottomUp) compareBy { it.second.pos.y } else compareByDescending { it.second.pos.y }
        ranked.sortWith(
            byLayer.thenBy { it.first }.thenBy { it.second.pos.x }.thenBy { it.second.pos.z }
        )
        return ranked.map { it.second }
    }

    /**
     * Run the assembler over [positions] (the world-space block set that is about to become the ship).
     * Returns [Applied] with how many floaters/balloons were placed (0/0 if the ship already met the
     * targets), or [Cancelled] with a player-facing message if there aren't enough convertible blocks
     * or enough items in inventory. On [Cancelled] the world is left untouched.
     *
     * @param existingFloaters full-floater-equivalent count already present on the collected blocks
     * @param existingBalloons balloon count already present on the collected blocks
     * @param floaterBonusPercent extra % (0..) added on top of the auto-calculated floater target -- the helm
     *   menu's per-assembly "Auto Floaters + N%" nudge for a ship that rides too low
     * @param balloonBonusPercent extra % (0..) added on top of the auto-calculated balloon target -- the helm
     *   menu's per-assembly "Fit Balloons + N%" nudge for a ship that ascends too weakly
     * @param balloonReplaceAll convert EVERY whitelisted block to a balloon instead of sizing a target.
     *   Overrides [balloonBonusPercent], which is why the helm greys the % box out while this is ticked.
     */
    fun apply(
        level: ServerLevel,
        player: Player,
        positions: Set<BlockPos>,
        floaterMode: Boolean,
        balloonMode: Boolean,
        existingFloaters: Int,
        existingBalloons: Int,
        floaterBonusPercent: Int = 0,
        balloonBonusPercent: Int = 0,
        balloonReplaceAll: Boolean = false,
        plan: BuoyancyMath.FloatPlan? = null,
        helmPos: BlockPos? = null,
        sails: Map<BlockPos, String>? = null
    ): Outcome {
        val cfg = EurekaConfig.SERVER

        val floaterState = EurekaBlocks.FLOATER.get().defaultBlockState()
        val balloonState = EurekaBlocks.BALLOON.get().defaultBlockState()
        val floaterMass = massOf(floaterState)
        val balloonMass = massOf(balloonState)

        // Floaters fill lowest layer first (keep buoyancy at the keel); balloons fill highest layer first
        // (keep lift up top). Each layer is drained across the whole whitelist before the next -- see candidates().
        // (0.1.4) Fit Sails: with balloons the Auto-Shipwright fitted aboard (her wheel remembers them -- [sails]), the
        // balloon box swaps EVERY balloon back to the sail it replaced instead of fitting more: Replace All, in reverse.
        val sailsMode = balloonMode && sails != null
        val fitBalloons = balloonMode && !sailsMode
        val floaterCandidates =
            if (floaterMode) candidates(level, positions, cfg.assemblerFloaterReplaceWhitelist, bottomUp = true) else emptyList()
        val balloonCandidates =
            if (fitBalloons) candidates(level, positions, cfg.assemblerBalloonReplaceWhitelist, bottomUp = false) else emptyList()
        // Every balloon in the hull, and the sail it goes back as: the one it replaced, else the first of its colour.
        val sailPlacements: List<Pair<BlockPos, Block>> = if (!sailsMode) emptyList() else positions.mapNotNull { pos ->
            val state = level.getBlockState(pos)
            if (state.block !is BalloonBlock) return@mapNotNull null
            val remembered = sails?.get(pos)?.let(FittedSails::blockOf)
            pos.immutable() to (remembered ?: FittedSails.defaultSailFor(dyeColorOf(state.block)?.serializedName, cfg.assemblerBalloonReplaceWhitelist))
        }.sortedWith(compareBy<Pair<BlockPos, Block>> { it.first.y }.thenBy { it.first.x }.thenBy { it.first.z })
        val sailMassDelta = sailPlacements.sumOf { (pos, sail) -> massOf(sail.defaultBlockState()) - massOf(level.getBlockState(pos)) }

        val baseMass = positions.sumOf { massOf(level.getBlockState(it)) } + sailMassDelta
        // Replace All takes every candidate there is, so there is no target to solve and no percentage to
        // add to it -- the answer does not depend on mass at all.
        val replaceAll = fitBalloons && balloonReplaceAll
        // Manual helm-menu nudges: each adds its % on top of the auto-calculated target for THIS assembly only.
        val floaterBonusMul = 1.0 + max(0, floaterBonusPercent) / 100.0
        val balloonBonusMul = 1.0 + max(0, balloonBonusPercent) / 100.0

        // Solve the needed counts against the FINAL (post-swap) mass. placeF/placeB are what we'd
        // actually place (target minus what's already on the ship, clamped to available blocks); the
        // mass estimate uses those so it reflects the real assembled ship.
        var placeF = 0
        var placeB = if (replaceAll) balloonCandidates.size else 0
        var targetF = 0
        var targetB = 0
        repeat(MAX_SOLVE_ITERATIONS) {
            val finalMass = baseMass +
                floaterCandidates.take(placeF).sumOf { floaterMass - it.mass } +
                balloonCandidates.take(placeB).sumOf { balloonMass - it.mass }
            if (finalMass <= 0.0) return@repeat

            targetB = when {
                replaceAll -> existingBalloons + balloonCandidates.size
                // The ascend factor already provides genuine climb headroom (>= 1 balloon of surplus for any
                // real ship via ceil), so it supersedes a flat safety margin for balloons. The bonus
                // multiplier then adds the player's manual % on top.
                fitBalloons -> ceil(BuoyancyMath.recommendedBalloons(finalMass) * balloonBonusMul).toInt()
                else -> 0
            }

            // (0.1.4) Against what her own blocks float her on, measured at her waterline (BuoyancyMath.FloatPlan): only
            // what they fall short of. At least one floater, so a hull her wood carries alone still counts as a boat (the
            // water and hybrid handling go by floaters aboard). Without a plan, the old mass-only count.
            targetF = if (floaterMode) {
                val base = if (plan != null) BuoyancyMath.floatersForVolume(finalMass, plan.volume)
                else BuoyancyMath.recommendedFloaters(finalMass)
                // The + % box adds on top of the floor too, so it still does something on a hull her wood carries.
                ceil(max(MIN_FLOATERS, base) * floaterBonusMul).toInt()
            } else 0

            val newPlaceF = min(max(0, targetF - existingFloaters), floaterCandidates.size)
            val newPlaceB = min(max(0, targetB - existingBalloons), balloonCandidates.size)
            if (newPlaceF == placeF && newPlaceB == placeB) return@repeat // converged; remaining iters are no-ops
            placeF = newPlaceF
            placeB = newPlaceB
        }

        val needF = max(0, targetF - existingFloaters)
        val needB = max(0, targetB - existingBalloons)

        // Not enough whitelisted hull blocks to convert -> can't reach the target; abort before touching anything.
        if (needF > floaterCandidates.size || needB > balloonCandidates.size) {
            return Cancelled(
                blockShortfall(
                    floaterMode, balloonMode,
                    needF, floaterCandidates.size,
                    needB, balloonCandidates.size
                )
            )
        }

        // The exact balloons to place: the first needB candidates (bottom-up), each mapped to the balloon
        // variant matching the color of the block it replaces (red wool/concrete -> red balloon, ...).
        val balloonPlacements = balloonCandidates.take(needB).map { it.pos to balloonBlockFor(dyeColorOf(it.block)) }
        // How many of each colored balloon item the player must supply.
        val neededByBalloon = LinkedHashMap<Block, Int>()
        for ((_, target) in balloonPlacements) neededByBalloon.merge(target, 1, Int::plus)

        // Creative draws the floaters and balloons from the game's infinite supply, the same way placing a
        // block by hand is free there, so both the inventory gate below and the consumption further down are
        // skipped -- and (0.1.4) nothing is handed back either. The BLOCK-availability check above still applies either
        // way -- creative hands out items, not more hull to convert, so a ship without enough whitelisted blocks is still
        // cancelled.
        val creative = player.abilities.instabuild

        // (0.1.4) Survival: the whole job is worked on a copy of her stores first (ShipwrightStock) -- what she takes, then
        // where the blocks she swaps out go -- and only once it all fits is anything in the world or an inventory changed.
        var stock: ShipwrightStock? = null
        var returned = 0
        if (!creative) {
            val s = ShipwrightStock.of(level, player, positions, helmPos ?: positions.first())
            // Not enough to fit -> abort before touching anything. Floaters and balloons come from the inventory, as they
            // always have, balloons matched per colour; Fit Sails' sails from anywhere a sail may be (inventory, its
            // shulker boxes, any chest or barrel aboard), plain stacks only.
            val haveF = if (floaterMode) s.countInventory { isFloaterItem(it) } else 0
            val balloonShort = LinkedHashMap<Block, Pair<Int, Int>>()
            for ((target, need) in neededByBalloon) {
                val have = s.countInventory { isSpecificBalloonItem(it, target) }
                if (need > have) balloonShort[target] = need to have
            }
            val sailsNeeded = LinkedHashMap<Item, Int>()
            for ((_, sail) in sailPlacements) sail.asItem().takeIf { it !== Items.AIR }?.let { sailsNeeded.merge(it, 1, Int::plus) }
            val sailShort = LinkedHashMap<Item, Pair<Int, Int>>()
            for ((item, need) in sailsNeeded) {
                val have = s.countAnywhere { isPlain(it, item) }
                if (need > have) sailShort[item] = need to have
            }
            if ((floaterMode && needF > haveF) || balloonShort.isNotEmpty() || sailShort.isNotEmpty()) {
                return Cancelled(inventoryShortfall(floaterMode, needF, haveF, balloonShort, sailShort))
            }
            // Every take must come up full, or what was counted is not what is there: refuse rather than fit short.
            var short = needF > 0 && s.takeFromInventory(needF) { isFloaterItem(it) } < needF
            for ((target, need) in neededByBalloon) short = short || s.takeFromInventory(need) { isSpecificBalloonItem(it, target) } < need
            for ((item, need) in sailsNeeded) short = short || s.takeAnywhere(need) { isPlain(it, item) } < need
            if (short) return Cancelled(inventoryShortfall(floaterMode, needF, haveF, balloonShort, sailShort))
            // What she hands back: the blocks her floaters and balloons replace, and the balloons Fit Sails takes down.
            val back = LinkedHashMap<Item, Int>()
            fun handBack(block: Block) {
                block.asItem().takeIf { it !== Items.AIR }?.let { back.merge(it, 1, Int::plus) }
            }
            for (i in 0 until needF) handBack(floaterCandidates[i].block)
            for (c in balloonCandidates.take(needB)) handBack(c.block)
            for ((pos, _) in sailPlacements) handBack(level.getBlockState(pos).block)
            var left = 0
            for ((item, n) in back) {
                var rest = n
                val stack = ItemStack(item)
                while (rest > 0) {
                    val chunk = min(rest, stack.maxStackSize)
                    left += s.put(stack.copyWithCount(chunk))
                    rest -= chunk
                }
            }
            returned = back.values.sum()
            if (left > 0) return Cancelled(noRoom(returned, left))
            stock = s
        }

        // Commit: swap the chosen blocks, then consume the items. onPlace is a no-op here (the block is
        // still in the world, not on a ship yet); the counters are applied by the helm's applyControl.
        for (i in 0 until needF) {
            level.setBlock(floaterCandidates[i].pos, floaterState, Block.UPDATE_CLIENTS)
        }
        for ((pos, target) in balloonPlacements) {
            level.setBlock(pos, target.defaultBlockState(), Block.UPDATE_CLIENTS)
        }
        for ((pos, sail) in sailPlacements) {
            level.setBlock(pos, sail.defaultBlockState(), Block.UPDATE_CLIENTS)
        }
        // Creative pays nothing, so changedSlots stays empty and the re-sync below no-ops. Survival writes the copy back.
        val inv = player.inventory
        val changedSlots = stock?.writeInventory(player) ?: emptyList()
        if (changedSlots.isNotEmpty() && player is ServerPlayer) {
            // Keep the server's inventoryMenu snapshot in step with the real inventory...
            player.inventoryMenu.broadcastChanges()
            // ...but broadcastChanges() emits a containerId-0 sync, and assembly runs from the helm menu's
            // clickMenuButton, so the open container is the helm menu (a non-zero containerId). The client
            // drops a containerId-0 slot update for non-hotbar slots while another menu is open, leaving a
            // ghost stack in the main inventory. A direct per-slot player-inventory packet is applied by the
            // client regardless of the open container, so the consumed floaters/balloons vanish immediately.
            for (slot in changedSlots) {
                player.connection.send(ClientboundContainerSetSlotPacket(-2, 0, slot, inv.getItem(slot)))
            }
        }

        // The boosts on her finished counts, for the summary: they are why a big hull takes fewer than her weight
        // alone would say (12-08 request).
        val floaterBoost = if (floaterMode) BuoyancyMath.floaterBoost((existingFloaters + needF) * 15) else 1.0
        val balloonBoost = if (fitBalloons) BuoyancyMath.balloonBoost(existingBalloons + needB) else 1.0
        return Applied(
            needF, needB, creative, replaceAll, floaterBoost, balloonBoost,
            sailsRestored = sailPlacements.size,
            fittedSails = balloonCandidates.take(needB).associate { it.pos.immutable() to idOf(it.block) },
            returned = returned,
            boxUse = stock?.boxUse?.toMap() ?: emptyMap(),
            boxWrites = stock?.changedBoxes() ?: emptyMap()
        )
    }

    /**
     * Chat summary of what the assembler swapped in. Worth saying out loud because the swap happens to the
     * hull rather than to anything the player is looking at: in survival the inventory is the only other
     * signal, and in creative nothing is consumed at all, so without this the assembler is silent.
     */
    fun placementSummary(outcome: Applied): Component {
        val parts = ArrayList<String>(2)
        if (outcome.floatersPlaced > 0) parts.add("${outcome.floatersPlaced} ${plural(outcome.floatersPlaced, "floater")}")
        if (outcome.balloonsPlaced > 0) parts.add("${outcome.balloonsPlaced} ${plural(outcome.balloonsPlaced, "balloon")}")

        val msg = Component.literal("Eureka Auto-Shipwright").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
        // (0.1.4) Fit Sails, said on its own.
        if (outcome.sailsRestored > 0) {
            msg.append(
                Component.literal(" -- put ${outcome.sailsRestored} ${plural(outcome.sailsRestored, "sail")} back")
                    .withStyle(ChatFormatting.GREEN)
            )
            if (parts.isNotEmpty()) msg.append(Component.literal(" and fitted ${parts.joinToString(" and ")}").withStyle(ChatFormatting.GREEN))
            appendReturns(msg, outcome)
            return msg
        }
        if (parts.isEmpty()) {
            // The ship already met both targets, so nothing was swapped. Say so rather than nothing at all,
            // otherwise an enabled Auto-Shipwright looks broken when it was simply not needed.
            msg.append(
                Component.literal(" -- already had enough; nothing placed").withStyle(ChatFormatting.GRAY)
            )
            return msg
        }
        msg.append(Component.literal(" -- fitted ${parts.joinToString(" and ")}").withStyle(ChatFormatting.GREEN))
        // What the boosts added, so a player who knows her weight is not left wondering at the count (12-08 request).
        // Printed as /vs get-ship-weight prints them, through BuoyancyMath.fmtPct (12-08 review): rounded to a whole
        // percent, this said +7% where the command said +7.5%, and +0% for a real boost of 0.5%.
        val boosts = ArrayList<String>(2)
        if (outcome.floatersPlaced > 0 && outcome.floaterBoost > 1.0) {
            boosts.add("floater boost +" + BuoyancyMath.fmtPct(outcome.floaterBoost - 1.0))
        }
        if (outcome.balloonsPlaced > 0 && outcome.balloonBoost > 1.0) {
            boosts.add("balloon boost +" + BuoyancyMath.fmtPct(outcome.balloonBoost - 1.0))
        }
        if (boosts.isNotEmpty()) {
            msg.append(Component.literal(" (" + boosts.joinToString(", ") + ")").withStyle(ChatFormatting.GRAY))
        }
        if (outcome.balloonsReplacedAll) {
            msg.append(
                Component.literal(" (Replace All: every convertible block)")
                    .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
            )
        }
        if (outcome.fromCreative) {
            msg.append(Component.literal(" (Creative: no materials used)").withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC))
        }
        appendReturns(msg, outcome)
        return msg
    }

    // (0.1.4) Where the blocks she swapped out went: the inventory, and any chest or barrel aboard by name.
    private fun appendReturns(msg: net.minecraft.network.chat.MutableComponent, outcome: Applied) {
        if (outcome.returned <= 0) return
        val inBoxes = outcome.boxUse.values.sum()
        val text = StringBuilder(". ${outcome.returned} swapped-out ${plural(outcome.returned, "block")} handed back")
        if (inBoxes > 0) {
            text.append(": ")
            if (inBoxes < outcome.returned) text.append("${outcome.returned - inBoxes} to your inventory, ")
            text.append(outcome.boxUse.entries.joinToString(", ") { "${it.value} into ${it.key}" })
        }
        msg.append(Component.literal(text.toString()).withStyle(ChatFormatting.GRAY))
    }

    private fun plural(n: Int, word: String): String = if (n == 1) word else "${word}s"

    private fun isFloaterItem(stack: ItemStack): Boolean {
        val item = stack.item
        return item is BlockItem && item.block is FloaterBlock
    }

    // True when [stack] is the block item for exactly [block] (one specific colored balloon). Reference
    // equality on the block, so red_balloon items only satisfy red_balloon placements.
    private fun isSpecificBalloonItem(stack: ItemStack, block: Block): Boolean {
        val item = stack.item
        return item is BlockItem && item.block === block
    }

    // (0.1.4) A plain stack of [item]: what Fit Sails takes, so a renamed or enchanted block is never used up as a sail.
    private fun isPlain(stack: ItemStack, item: Item): Boolean = stack.item === item && stack.componentsPatch.isEmpty

    private fun newline() = Component.literal("\n")

    // A multi-line chat message (not the action bar): a bold red header, one yellow detail line per
    // shortfall, then a gray hint. Chat wraps each line to the screen and keeps it in the scrollback (T),
    // so nothing is cut off however long the detail gets. Matches ShipWeightCommand's formatting.
    private fun blockShortfall(
        floaterMode: Boolean, balloonMode: Boolean,
        needF: Int, availF: Int, needB: Int, availB: Int
    ): Component {
        val msg = Component.literal("Eureka Auto-Shipwright -- can't assemble this ship")
            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
        if (floaterMode && needF > availF) {
            msg.append(newline())
            msg.append(
                Component.literal("Needs $needF floaters, but only $availF convertible plank/log blocks in the hull")
                    .withStyle(ChatFormatting.YELLOW)
            )
        }
        if (balloonMode && needB > availB) {
            msg.append(newline())
            msg.append(
                Component.literal("Needs $needB balloons, but only $availB convertible wool/concrete blocks in the hull")
                    .withStyle(ChatFormatting.YELLOW)
            )
        }
        msg.append(newline())
        msg.append(
            Component.literal("Build the hull with more of those blocks, or turn it off with /vs auto-shipwright.")
                .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
        )
        return msg
    }

    // Balloons are reported per color (only the colors actually short), one line each, since each colored
    // balloon is a distinct item the player must supply -- e.g. a "red_balloon" line then a "blue_balloon" line.
    private fun inventoryShortfall(
        floaterMode: Boolean,
        needF: Int, haveF: Int,
        balloonShort: Map<Block, Pair<Int, Int>>,
        sailShort: Map<Item, Pair<Int, Int>> = emptyMap()
    ): Component {
        val msg = Component.literal("Eureka Auto-Shipwright -- missing materials")
            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
        if (floaterMode && needF > haveF) {
            msg.append(newline())
            msg.append(
                Component.literal("Need $needF floaters (have $haveF)").withStyle(ChatFormatting.YELLOW)
            )
        }
        for ((block, nh) in balloonShort) {
            msg.append(newline())
            msg.append(
                Component.literal("Need ${nh.first} ${BuiltInRegistries.BLOCK.getKey(block).path} (have ${nh.second})")
                    .withStyle(ChatFormatting.YELLOW)
            )
        }
        for ((item, nh) in sailShort) {
            msg.append(newline())
            msg.append(
                Component.literal("Need ${nh.first} ${BuiltInRegistries.ITEM.getKey(item).path} to put the sails back (have ${nh.second})")
                    .withStyle(ChatFormatting.YELLOW)
            )
        }
        msg.append(newline())
        msg.append(
            Component.literal(
                if (sailShort.isEmpty()) "Put these in your inventory, or turn it off with /vs auto-shipwright <floater|balloon> false."
                else "Sails can come from your inventory, its shulker boxes or any chest or barrel aboard."
            ).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
        )
        return msg
    }

    // (0.1.4) No room for the blocks she swaps out: the inventory, its shulker boxes and every chest and barrel aboard
    // are full, so nothing is swapped.
    private fun noRoom(total: Int, left: Int): Component {
        val msg = Component.literal("Eureka Auto-Shipwright -- not enough inventory space to use it")
            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
        msg.append(newline())
        msg.append(
            Component.literal(
                "It hands back the $total ${plural(total, "block")} it swaps out, and $left would not fit in your " +
                    "inventory, your shulker boxes or any chest or barrel aboard."
            ).withStyle(ChatFormatting.YELLOW)
        )
        msg.append(newline())
        msg.append(
            Component.literal("Make room, put a chest aboard, or turn it off with /vs auto-shipwright.")
                .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
        )
        return msg
    }
}
