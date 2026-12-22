package org.valkyrienskies.eureka.blockentity

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.NonNullList
import net.minecraft.server.level.ServerLevel
import net.minecraft.network.chat.Component
import net.minecraft.world.ContainerHelper
import net.minecraft.world.WorldlyContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaBlockEntities
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.block.CannonSim
import org.valkyrienskies.eureka.cannon.CannonSimulation
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import org.valkyrienskies.eureka.cannon.GunLabels
import org.valkyrienskies.eureka.cannon.PowderCharge
import org.valkyrienskies.eureka.gui.cannon.CannonScreenMenu
import org.valkyrienskies.eureka.item.CannonballItem
import org.valkyrienskies.eureka.item.RoundKind
import org.valkyrienskies.eureka.pirate.PirateFittings
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.util.KtContainerData
import org.valkyrienskies.mod.common.getLoadedShipManagingPos

/**
 * A cannon's magazine: three powder slots and one for shot.
 *
 * ## Why powder and shot are kept apart
 * A single slot would let a player load a gun with shot and no charge, or charge and no shot, and then wonder
 * why it will not fire. Separate slots make the requirement visible: the gun is ready when both kinds are
 * present, and a glance at the menu says which is missing.
 *
 * ## Why powder gets three slots
 * Because a gunner can pack one, two or three measures behind the ball (see
 * [org.valkyrienskies.eureka.cannon.PowderCharge]), and a column of three reads as the powder store for a gun
 * that thinks in threes. They are POOLED rather than one-slot-per-measure: a 3x shot takes three powder from
 * wherever they are, top down, so a magazine with two slots empty and one full still fires heavy. Tying each
 * measure to its own slot would have made a full 192 rounds of powder refuse a 3x shot for no reason a player
 * could see.
 *
 * ## It lives on the rear block only
 * A cannon is two blocks but one gun, and only [org.valkyrienskies.eureka.block.CannonPart.REAR] carries the
 * block entity -- the breech end, which is where you would load a real one. The front half forwards to it, so
 * clicking anywhere on the gun opens the same magazine. Putting a container on both halves would have given
 * one cannon two magazines and made "is it loaded?" a question with two answers.
 *
 * Contents are captured automatically by `vs$fillFromVoxelSet`, so a bottled or blueprinted ship keeps its
 * guns loaded with no extra work.
 */
class CannonBlockEntity(pos: BlockPos, state: BlockState) :
    BaseContainerBlockEntity(EurekaBlockEntities.CANNON.get(), pos, state),
    WorldlyContainer {

    val data = KtContainerData()

    /**
     * How much powder this gun packs per shot, as a [PowderCharge] ordinal.
     *
     * Delegated through [data] so it rides the menu's synced container data to the client, which is what lets
     * the breech button show the current setting without a packet of its own. An int rather than the enum
     * because that is what [net.minecraft.world.inventory.ContainerData] carries; read it through
     * [powderCharge].
     */
    var powderChargeOrdinal by data

    /** This gun's powder measure. Setting it writes the ordinal the menu syncs. */
    var powderCharge: PowderCharge
        get() = PowderCharge.of(powderChargeOrdinal)
        set(value) { powderChargeOrdinal = value.ordinal }

    /**
     * This gun's deck-and-bow-relative name ("L1 - D1"), packed through [org.valkyrienskies.eureka.cannon.GunLabels.encode];
     * 0 when it has none. Delegated through [data] like the charge, and refreshed in [createMenu] -- open
     * time is the one moment the label is wanted, the BE has no ticker, and labels shift only when guns are
     * added or removed, so computing it per open is both cheapest and always current.
     *
     * DECLARATION ORDER MATTERS: [data] hands out slot indices in declaration order, and
     * [CannonScreenMenu]'s clone mirrors this class field for field. This must stay second, after
     * [powderChargeOrdinal], as it is there.
     */
    var gunLabelCode by data

    /**
     * A MIRROR of [elevation] for the menu's Angle button, written only by its setter. Third slot; the declaration-order
     * rule above applies.
     */
    var elevationIndex by data

    init {
        elevationIndex = EurekaProperties.ELEVATION_LEVEL
    }

    /**
     * (0.1.5) THE POSE: how the barrel is laid, as an elevation index, and how far the gun is swung, in
     * EurekaProperties.TRAVERSE_UNITs right (+) or left (-) of straight ahead. Set through
     * [org.valkyrienskies.eureka.cannon.CannonAim.pose], which also tells the clients.
     *
     * Sent to clients ([getUpdateTag]) and deliberately NEVER saved. Assembling, disassembling or bottling a ship and
     * unloading a chunk each build this block entity afresh, so each of them brings the gun back level and straight ahead
     * -- the owner's rule, kept by there being nothing to forget. (A ship's chunks may stay loaded with nobody near:
     * CannonSimulation sees to those.)
     */
    var elevation: Int = EurekaProperties.ELEVATION_LEVEL
        set(value) {
            field = value.coerceIn(0, EurekaProperties.ELEVATION_TOP)
            elevationIndex = field
        }
    var traverse: Int = EurekaProperties.TRAVERSE_CENTRE
        set(value) {
            field = value.coerceIn(-EurekaProperties.TRAVERSE_LIMIT, EurekaProperties.TRAVERSE_LIMIT)
        }

    /**
     * (0.1.5) Server bookkeeping of [CannonSimulation], not saved for the same reason: somebody has manned, laid or swung
     * this gun and is still about (ashore that alone keeps it simulated); and the server tick before which it is not to be
     * made less simulated.
     */
    var inHand: Boolean = false
    var settleAt: Int = 0

    /**
     * CLIENT RENDER BOOKKEEPING, owned by CannonBlockEntityRenderer and meaningless everywhere else: the barrel pitch and
     * the gun's swing as they are drawn now (degrees), and the nanoTime they were last advanced. Never persisted, never
     * synced -- the renderer slews what it draws toward the pose at a fixed rate, so an order visibly lays the gun. NaN
     * marks a gun not drawn yet; the renderer snaps that straight to its target, no wiggle on load. The third is the swing
     * last asked for, by which it knows a crew's swing from a player's.
     */
    var barrelPitchShown: Float = Float.NaN
    var barrelSwingShown: Float = Float.NaN
    var barrelSwingAsked: Float = Float.NaN
    var barrelPitchNanos: Long = 0L

    /** (0.1.5) How much of the gun the renderer draws now, and until when it goes on once the block asks for less. */
    var simulationShown: CannonSim = CannonSim.NONE
    var simulationShownSince: Long = 0L
    var simulationShownUntil: Long = 0L

    /** The three powder slots, top to bottom, and the shot slot. */
    var powderA: ItemStack = ItemStack.EMPTY
    var powderB: ItemStack = ItemStack.EMPTY
    var powderC: ItemStack = ItemStack.EMPTY
    var shot: ItemStack = ItemStack.EMPTY

    /**
     * A raider's gun, not a shipwright's: this cannon came aboard with a pirate hull.
     *
     * Stamped once when the site is adopted (PirateShips.adopt), persisted, and never cleared -- which is
     * the point. A pirate's guns are furniture of the fight, not salvage: they give nothing when broken,
     * no gun and no magazine, so the sixty cannons of a conquered prize cannot be mined into sixty cannons
     * in a chest. Cannons are earned from the loot tables and nowhere else.
     *
     * It says nothing about who is FIRING her. Bottomless ammunition belongs to the raiders' gunnery
     * (pirateCannonInfiniteAmmo), so a prize taken and sailed away answers her new captain on real powder
     * and real shot -- she simply can never be sold for parts.
     */
    var pirate: Boolean = false

    /**
     * This raider's magazine has been cut to her ration ([org.valkyrienskies.eureka.pirate.PirateFittings.ration]):
     * once, at her conquest or the first time she pays out after it, and remembered, so a captain who restocks
     * a gun they took is never cut back again. Adoption clears it, so a hull saved from a prize and placed
     * again as a new raider is cut at her own conquest.
     */
    var rationed: Boolean = false

    /** Every measure of powder aboard this gun, across all three slots. */
    val powderCount: Int get() = powderA.count + powderB.count + powderC.count

    /**
     * The game tick this gun can next be fired on.
     *
     * An absolute deadline rather than a countdown, so it needs no ticker: a gun nobody visits costs nothing,
     * and a chunk that unloads mid-reload comes back with the wait already correctly elapsed rather than
     * restarting it.
     *
     * Stored as "when it is ready" rather than "when it last fired" because the latter needs a sentinel for
     * a gun that has never fired, and `gameTime - Long.MIN_VALUE` overflows to a negative wait -- which reads
     * in game as a cannon reloading for 2147483647 seconds. A fresh gun is simply ready at tick 0.
     */
    var readyAt: Long = 0L

    /**
     * Both barrels of the question: a gun with powder and no ball is as useless as the reverse.
     *
     * Powder is measured against the SELECTED charge rather than against zero, so a gun set to 3x with two
     * measures in it reads "not loaded" -- which is the truth, since firing it would be refused.
     */
    val loaded: Boolean get() = powderCount >= powderCharge.powder && !shot.isEmpty

    /**
     * Whether this gun's clock lets her speak at [now] -- which is NOT simply `readyAt <= now`.
     *
     * [readyAt] is an absolute game tick, so it only means anything against the clock that wrote it. A
     * stamp further ahead than one whole reload cannot be this gun being hot; it means the WORLD clock
     * moved underneath her. A hull spawned from a bottle, a blueprint or a template carries the game time
     * of the world it was captured in, and a restored backup rolls the clock back the same way -- either
     * leaves a perfectly loaded gun holding a stamp days in the future.
     *
     * [CannonFire] has always taken that view AT THE TRIGGER, so such a gun fires the moment a player
     * strikes her by hand. Every other reader of the clock used a bare comparison instead, and so quietly
     * dropped her from the volley she was standing ready for -- a battery full of powder and shot, manned,
     * and silent. That also explains why hand-firing "fixed" a gun for good: firing rewrote her stamp
     * against the live clock. One predicate now, so the trigger and everyone deciding what reaches it can
     * never disagree again.
     *
     * [cooldownTicks] is an override rate (fire-at-will's), measured against the LONGEST wait this gun
     * could honestly have been handed -- testing only one of the two rates breaks in both directions.
     */
    fun readyBy(now: Long, cooldownTicks: Long? = null): Boolean {
        val remaining = readyAt - now
        return remaining <= 0L || remaining > longestWait(cooldownTicks)
    }

    /**
     * (0.1.4) Ticks until this gun may fire again at [now], or 0 when she may -- including a stamp from another world's
     * clock, which [readyBy] treats as ready. What the gunner's reload readout counts down.
     */
    fun reloadLeft(now: Long): Long = if (readyBy(now)) 0L else readyAt - now

    /**
     * The longest wait this gun could honestly have been handed: every charge's reload and both fire-at-will rates, and
     * [cooldownTicks] if given. (0.1.4, F1) It used to be her CURRENT charge's reload, so a gun fired at 3x and then
     * set to 1x read her own fresh stamp as another world's clock and fired again at once -- as did a 1x gun just after
     * a slower fire-at-will shot. Anything further ahead than this really is a stale clock.
     */
    private fun longestWait(cooldownTicks: Long?): Long {
        val cfg = EurekaConfig.SERVER
        var longest = PowderCharge.entries.maxOf { it.reloadTicks }
        longest = maxOf(longest, (cfg.cannonFireAtWillFireRateSeconds * 20.0).toLong())
        longest = maxOf(longest, (cfg.pirateFireAtWillFireRateSeconds * 20.0).toLong())
        if (cooldownTicks != null && cooldownTicks > 0L) longest = maxOf(longest, cooldownTicks)
        return longest
    }

    /**
     * (0.1.4) The round a gunner chose for this gun from the ammo menu (CannonMounts): what she reloads with once her
     * shot slot runs dry. Null for a gun nobody has chosen one for. Saved by item id, (0.1.5) and its enchantments.
     */
    var chosenRound: RoundKind? = null

    override fun createMenu(containerId: Int, inventory: Inventory): AbstractContainerMenu {
        // Stamp the gun's current name just before the menu syncs it; see [gunLabelCode].
        val level = this.level
        if (level is ServerLevel) {
            val ship = level.getLoadedShipManagingPos(blockPos) as? LoadedServerShip
            val label = ship?.let { GunLabels.labelAt(level, it, blockPos) }
            gunLabelCode = GunLabels.encode(label)
        }
        return CannonScreenMenu(containerId, inventory, this)
    }

    override fun getDefaultName(): Component = Component.translatable("gui.vs_eureka.cannon")

    override fun getItems(): NonNullList<ItemStack> =
        NonNullList.of(ItemStack.EMPTY, powderA, powderB, powderC, shot)

    override fun setItems(list: NonNullList<ItemStack>) {
        powderA = list.getOrElse(POWDER_A) { ItemStack.EMPTY }
        powderB = list.getOrElse(POWDER_B) { ItemStack.EMPTY }
        powderC = list.getOrElse(POWDER_C) { ItemStack.EMPTY }
        shot = list.getOrElse(SHOT) { ItemStack.EMPTY }
    }

    // Saved by NAME, not by index, which is what lets a gun built before powder slots B and C existed come
    // back loaded: its single "Powder" stack is still slot A's key, and its "Shot" is untouched. A gun that
    // has never been given a charge setting reads 0 = 1x, which is what it always effectively fired at.
    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        if (!powderA.isEmpty) output.store("Powder", ItemStack.CODEC, powderA)
        if (!powderB.isEmpty) output.store("Powder2", ItemStack.CODEC, powderB)
        if (!powderC.isEmpty) output.store("Powder3", ItemStack.CODEC, powderC)
        if (!shot.isEmpty) output.store("Shot", ItemStack.CODEC, shot)
        output.putLong("ReadyAt", readyAt)
        output.putInt("PowderCharge", powderChargeOrdinal)
        if (pirate) output.putBoolean("Pirate", true)
        // Written either way on a raider's fitting: its absence marks one saved before rationing existed.
        if (pirate) output.putBoolean("PirateRationed", rationed)
        chosenRound?.let {
            output.putString("ChosenRound", BuiltInRegistries.ITEM.getKey(it.item).toString())
            if (it.enchants.isNotEmpty()) output.putString("ChosenEnchants", it.enchants)
        }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        // (0.1.5) Only ever in what the server sends a client (getUpdateTag), never in a save.
        elevation = input.getIntOr(POSE_ELEVATION, elevation)
        traverse = input.getIntOr(POSE_TRAVERSE, traverse)
        powderA = input.read("Powder", ItemStack.CODEC).orElse(ItemStack.EMPTY)
        powderB = input.read("Powder2", ItemStack.CODEC).orElse(ItemStack.EMPTY)
        powderC = input.read("Powder3", ItemStack.CODEC).orElse(ItemStack.EMPTY)
        shot = input.read("Shot", ItemStack.CODEC).orElse(ItemStack.EMPTY)
        readyAt = input.getLongOr("ReadyAt", 0L)
        powderChargeOrdinal = input.getIntOr("PowderCharge", PowderCharge.SINGLE.ordinal)
        pirate = input.getBooleanOr("Pirate", false)
        // Absent on a raider's fitting saved before rationing (0.1.2 and earlier): read as already rationed, so a
        // prize taken back then and restocked is never cut. A hull placed from a template gets the same, and her
        // adoption clears it for her own conquest (PirateFittings.stampAll).
        rationed = input.getBooleanOr("PirateRationed", pirate)
        chosenRound = input.getStringOr("ChosenRound", "").takeIf { it.isNotEmpty() }
            ?.let { Identifier.tryParse(it) }
            ?.let { BuiltInRegistries.ITEM.getOptional(it).orElse(null) }
            ?.let { it as? CannonballItem }
            ?.let { RoundKind(it.ball, it.charge, input.getStringOr("ChosenEnchants", "")) }
    }

    /**
     * 1.21.11 spills a container from here whenever its block goes without the skip flag: the front half of a gun
     * broken by hand, cannon fire, an explosion. For a raider's gun that bypassed both prize rules (S09) --
     * nothing at all while her wheel stands, and only her ration after -- so both are applied here, before
     * vanilla spills what is left. VS2 relocations empty the block entity first or set the skip flag (see
     * CannonBlock's note), so moving a hull does not spill through here.
     */
    override fun preRemoveSideEffects(pos: BlockPos, state: BlockState) {
        val level = level
        if (pirate && level != null && !level.isClientSide) {
            if (PirateHelm.dropsSuppressedAt(level, pos)) clearContent() else PirateFittings.ration(this, level.random)
        }
        super.preRemoveSideEffects(pos, state)
    }

    /** (0.1.5) A gun newly in its level is put right for where it stands ([CannonSimulation]); the level is not read here. */
    override fun setLevel(level: Level) {
        super.setLevel(level)
        if (level is ServerLevel) CannonSimulation.arrived(this)
    }

    /** (0.1.5) What a client is told of a gun: her pose, and nothing of her magazine. */
    override fun getUpdateTag(registries: HolderLookup.Provider): CompoundTag = CompoundTag().also {
        it.putInt(POSE_ELEVATION, elevation)
        it.putInt(POSE_TRAVERSE, traverse)
    }

    override fun getUpdatePacket(): Packet<ClientGamePacketListener>? = ClientboundBlockEntityDataPacket.create(this)

    /**
     * Take [amount] measures of powder, top slot first, and report whether the gun had them.
     *
     * All-or-nothing on purpose: a refused shot must not eat half a charge. The caller checks
     * [powderCount] first, so the guard here is for the case where two things fire the same gun on the
     * same tick.
     */
    fun consumePowder(amount: Int): Boolean {
        if (powderCount < amount) return false
        var left = amount
        for (slot in POWDER_A..POWDER_C) {
            if (left <= 0) break
            val stack = getItem(slot)
            val taken = minOf(left, stack.count)
            if (taken <= 0) continue
            stack.shrink(taken)
            if (stack.isEmpty) setItem(slot, ItemStack.EMPTY)
            left -= taken
        }
        return true
    }

    // region Container
    override fun getContainerSize(): Int = 4

    /**
     * The magazine holds 64 rounds even though shot only stacks to 16 in a player's hands.
     *
     * Those two limits answer different questions. Sixteen is about what a gunner can *carry* -- it is the
     * reason a magazine is a supply problem worth solving. Sixty-four is about what the gun *holds*, and a
     * cannon that had to be topped up every sixteen shots would make resupply the whole of the gameplay
     * rather than a constraint on it.
     *
     * Taking rounds back out is safe: every player-side slot still reports the item's own 16, so a stack of
     * 64 shift-clicked out lands as four stacks of 16 rather than one illegal pile.
     */
    override fun getMaxStackSize(): Int = MAGAZINE_CAPACITY

    // Both, not just the no-argument one. Container.getMaxStackSize(stack) defaults to min(container, item)
    // and is what every container-level write actually consults -- so leaving it alone let the magazine be
    // clamped back to the cannonball's own 16 by anything that set a slot rather than assigning the field.
    override fun getMaxStackSize(stack: ItemStack): Int = MAGAZINE_CAPACITY

    override fun isEmpty(): Boolean =
        powderA.isEmpty && powderB.isEmpty && powderC.isEmpty && shot.isEmpty

    override fun clearContent() {
        powderA = ItemStack.EMPTY
        powderB = ItemStack.EMPTY
        powderC = ItemStack.EMPTY
        shot = ItemStack.EMPTY
    }

    override fun getItem(slot: Int): ItemStack = when (slot) {
        POWDER_A -> powderA
        POWDER_B -> powderB
        POWDER_C -> powderC
        SHOT -> shot
        else -> ItemStack.EMPTY
    }

    override fun setItem(slot: Int, stack: ItemStack) {
        when (slot) {
            POWDER_A -> powderA = stack
            POWDER_B -> powderB = stack
            POWDER_C -> powderC = stack
            SHOT -> shot = stack
        }
    }

    // Through a list built from the live stacks and written back, because ContainerHelper.removeItem
    // mutates the list it is handed -- assigning EMPTY into it, not into these fields.
    override fun removeItem(slot: Int, amount: Int): ItemStack {
        val items = mutableListOf(powderA, powderB, powderC, shot)
        val taken = ContainerHelper.removeItem(items, slot, amount)
        powderA = items[POWDER_A]
        powderB = items[POWDER_B]
        powderC = items[POWDER_C]
        shot = items[SHOT]
        setChanged()
        return taken
    }

    override fun removeItemNoUpdate(slot: Int): ItemStack {
        val taken = getItem(slot)
        setItem(slot, ItemStack.EMPTY)
        return taken
    }

    override fun setChanged() {
        level?.let { setChanged(it, worldPosition, blockState) }
    }

    override fun stillValid(player: Player): Boolean =
        if (level!!.getBlockEntity(worldPosition) !== this) false
        else player.distanceToSqr(
            worldPosition.x + 0.5, worldPosition.y + 0.5, worldPosition.z + 0.5
        ) <= 64.0

    override fun canPlaceItem(slot: Int, stack: ItemStack): Boolean = when (slot) {
        POWDER_A, POWDER_B, POWDER_C -> stack.`is`(Items.GUNPOWDER)
        SHOT -> stack.item is CannonballItem
        else -> false
    }

    /**
     * Load what is in a hand straight into the magazine, and answer how much went in.
     *
     * The point of the gesture is to serve a gun deck without opening six screens, so it fills the way a
     * gun crew would: powder into whichever charges have room, in order, and shot into the shot slot. A
     * round of a DIFFERENT kind than the one already loaded is refused rather than merged -- the slot holds
     * one nature of round, and quietly mixing them would change what the gun fires without saying so.
     *
     * [consume] is false in creative, where the hand is bottomless and shrinking it is wrong.
     */
    fun load(stack: ItemStack, consume: Boolean): Int {
        if (stack.isEmpty) return 0
        val slots = if (stack.`is`(Items.GUNPOWDER)) POWDER_SLOTS else SHOT_SLOTS
        var moved = 0

        for (slot in slots) {
            val left = stack.count - moved
            if (left <= 0) break
            if (!canPlaceItem(slot, stack)) continue

            val current = getItem(slot)
            val room = when {
                current.isEmpty -> MAGAZINE_CAPACITY
                ItemStack.isSameItemSameComponents(current, stack) -> MAGAZINE_CAPACITY - current.count
                else -> 0
            }
            if (room <= 0) continue

            val take = minOf(room, left)
            if (current.isEmpty) setItem(slot, stack.copyWithCount(take)) else current.grow(take)
            moved += take
        }

        if (moved > 0) {
            if (consume) stack.shrink(moved)
            setChanged()
        }
        return moved
    }

    // Hoppers may feed a gun from any side but the bottom, and may not empty it. A gun deck should be
    // suppliable by machinery -- that is most of what makes a big broadside practical -- but a hopper
    // under a cannon quietly unloading it would be a trap rather than a feature.
    override fun getSlotsForFace(side: Direction): IntArray =
        intArrayOf(POWDER_A, POWDER_B, POWDER_C, SHOT)

    override fun canPlaceItemThroughFace(slot: Int, stack: ItemStack, direction: Direction?): Boolean =
        direction != Direction.DOWN && canPlaceItem(slot, stack)

    override fun canTakeItemThroughFace(slot: Int, stack: ItemStack, direction: Direction): Boolean = false
    // endregion

    companion object {
        const val POWDER_A = 0
        const val POWDER_B = 1
        const val POWDER_C = 2
        const val SHOT = 3

        private val POWDER_SLOTS = intArrayOf(POWDER_A, POWDER_B, POWDER_C)
        private val SHOT_SLOTS = intArrayOf(SHOT)

        // (0.1.5) The pose, in what a client is sent.
        private const val POSE_ELEVATION = "PoseElevation"
        private const val POSE_TRAVERSE = "PoseTraverse"

        /** Rounds a gun can hold, regardless of how few a player can carry in one slot. */
        const val MAGAZINE_CAPACITY = 64
    }
}
