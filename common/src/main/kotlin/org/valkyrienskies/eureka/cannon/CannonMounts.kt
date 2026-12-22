package org.valkyrienskies.eureka.cannon

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityAttachment
import net.minecraft.world.entity.Pose
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.EurekaProperties.CANNON_PART
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.crew.GunStations
import org.valkyrienskies.eureka.crew.GunnerMounts
import org.valkyrienskies.eureka.crew.HoldTag
import org.valkyrienskies.eureka.item.RoundKind
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.pirate.PirateHelm
import org.valkyrienskies.eureka.pirate.PirateShips
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.isBlockInShipyard
import kotlin.math.atan2

/**
 * (0.1.4) Players manning cannons: who sits at which gun, and everything a gunner can do from there.
 *
 * A player mans a gun by right-clicking it with an empty hand ([mount]). They sit where a crew gunner would -- on the
 * deck behind the breech, in a VS2 passenger seat that rides the ship -- facing down the barrel. From there the client
 * sends the gun's controls ([fire], [traverse], [elevate], [charge], [ammoMenu], [pickAmmo]); every one is checked here
 * against the gun this player is actually sitting at, so a client can only ever work its own gun.
 *
 * ## Reloading
 * A manned gun reloads itself. Each shot first tops the magazine up with what that shot needs -- powder for the charge,
 * and one round once the shot slot is empty, of the chosen kind or the first on hand -- from [GunnerSupply]: the
 * gunner's own inventory first (counted, not spent, in creative), then the ship's Powder- and Shot-tagged holds,
 * shulker boxes included in both. The reload clock still gates every shot, so a press during the reload loads her and
 * leaves her ready.
 *
 * ## Ashore
 * (0.1.5) A gun on no ship -- on a hull still being built, or set down on a wall -- is manned the same way, from a seat that
 * nothing carries ([shoreSeat]). There are no holds to draw on, so she is served from the gunner's own inventory. A
 * sleeping raider's guns are refused, as a waking one's are.
 *
 * ## Occupancy
 * A gun has one gunner. A player cannot man a gun a crew villager or a mob gunner is stationed at, and neither of those
 * is seated at a gun a player is manning ([isManned], checked by GunStations and GunnerMounts).
 *
 * State lives in memory only: a seat is not saved for a player, so a restart or a logout simply ends the manning.
 */
object CannonMounts {

    /** What a gunner's client is told about their gun: their HUD line, and whether they are manning one at all. */
    class View(
        /** The seat entity's id: the client knows it is manning a gun while it rides this one. */
        val seatId: Int,
        /** The powder charge, 1 to 3. */
        val charge: Int,
        /** How far the gun is swung (EurekaProperties.TRAVERSE_UNIT), and her elevation index. */
        val traverse: Int,
        val elevation: Int,
        /** Game ticks until the gun may fire again; 0 when she may. */
        val reloadLeft: Int,
        /** The round in the gun or chosen for it, as Cannonball and CannonCharge ordinals; -1 for none. */
        val roundBall: Int,
        val roundCharge: Int,
        /** That round, in the gun and on hand together. */
        val rounds: Int,
        /** Powder in the gun and on hand together. */
        val powder: Int,
        /** (0.1.5) What that round is enchanted with (RoundEnchants.signature), "" for nothing. */
        val roundEnchants: String = ""
    )

    /** One kind of round the gunner can switch to, and how many there are. */
    class AmmoOffer(val ball: Int, val charge: Int, val count: Int, val enchants: String = "")

    /** The ammo menu: every round on hand, the gun's charge and choice, and each charge's reload in tenths of a second. */
    class AmmoMenu(
        val charge: Int,
        val chosenBall: Int,
        val chosenCharge: Int,
        val reloadTenths: IntArray,
        val offers: List<AmmoOffer>,
        val chosenEnchants: String = ""
    )

    /** Sends a gunner their [View], or null to say they are no longer manning a gun. Installed by the Fabric side. */
    @Volatile
    var viewSender: (ServerPlayer, View?) -> Unit = { _, _ -> }

    /** Sends a gunner the ammo menu. Installed by the Fabric side. */
    @Volatile
    var ammoSender: (ServerPlayer, AmmoMenu) -> Unit = { _, _ -> }

    private class Mount(val dimension: ResourceKey<Level>, val rear: BlockPos, val seat: ShipMountingEntity) {
        var nextView = 0L
        /** Game time before which another Restock is ignored: a held key or a fast mouse button cannot hammer the holds. */
        var nextRestock = 0L
    }

    private val mounts = ConcurrentHashMap<UUID, Mount>()

    /** The magazine's room: three powder slots and one shot slot, a stack of 64 each. */
    private const val POWDER_ROOM = 3 * CannonBlockEntity.MAGAZINE_CAPACITY

    /** Ticks between two Restocks of one gunner. */
    private const val RESTOCK_COOLDOWN = 5L

    /** How often a gunner's HUD is refreshed even when nothing they did changed it, in game ticks. */
    private const val VIEW_EVERY = 10L

    /** Is a player manning the gun whose breech is at [rear]? */
    @JvmStatic
    fun isManned(level: ServerLevel, rear: BlockPos): Boolean =
        mounts.values.any { it.dimension == level.dimension() && it.rear == rear && !it.seat.isRemoved }

    /**
     * Sit [player] at the gun whose breech is at [rear], or tell them why not. Server only; the cannon's empty-hand
     * right-click (CannonBlock.useWithoutItem) calls this after its pirate check.
     */
    fun mount(level: ServerLevel, player: ServerPlayer, rear: BlockPos) {
        if (player.isSpectator) return
        val state = level.getBlockState(rear)
        if (state.block !is CannonBlock || level.getBlockEntity(rear) !is CannonBlockEntity) return
        // Null for a gun ashore (0.1.5).
        val ship = level.getLoadedShipManagingPos(rear) as? LoadedServerShip
        if (ship == null) {
            // In the shipyard with no ship about her: a hull still loading, or one just gone. Nowhere to sit.
            if (level.isBlockInShipyard(rear)) return
            // CannonBlock.useWithoutItem asks a waking raider; this is the same rule for one still asleep. Her own guns only: one
            // a player set down beside her is theirs.
            val hers = (level.getBlockEntity(rear) as? CannonBlockEntity)?.pirate == true
            if (hers && PirateShips.nearDormantPirateHull(level, rear)) return PirateHelm.denyGuns(player)
        }
        mounts[player.uuid]?.let { if (it.rear == rear && player.vehicle === it.seat) return }
        if (isManned(level, rear)) return say(player, "Someone is already manning that gun.")
        val crewed = if (ship != null) GunnerMounts.gunnerBoundAboard(level, ship, rear) else GunnerMounts.gunnerAt(level, rear) != null
        if (GunStations.manned(rear) || crewed) {
            return say(player, "A gunner is already stationed at that gun.")
        }
        val surface = GunStations.standSurface(level, rear)
            ?: return say(player, "You can't man that gun: " + (GunStations.footingProblem(level, rear) ?: "there is no room behind it") + ".")

        val facing = state.getValue(HORIZONTAL_FACING)
        val behind = rear.relative(facing.opposite)
        // The seat's anchor is the gunner's FEET on the deck behind the breech, in shipyard coordinates -- VS2's own
        // sit-down convention for players. The seat carries itself (and them) with the ship from there.
        val relX = behind.x + 0.5
        val relY = surface
        val relZ = behind.z + 0.5
        if (player.isPassenger) player.stopRiding()
        val seat = if (ship == null) {
            shoreSeat(level, player, relX, relY, relZ, facing.toYRot()) ?: return
        } else {
            val world = ship.shipToWorld.transformPosition(Vector3d(relX, relY, relZ))
            ShipMountingEntity.spawnPassengerSeat(
                level, world.x, world.y, world.z, worldYaw(ship, rear, facing), 0.0f, ship.id, relX, relY, relZ, true
            ) ?: return
        }
        // Named so every client knows it for a gun's seat and stands the gunner up (CannonSeat).
        seat.customName = Component.literal(if (ship == null) CannonSeat.SHORE_NAME else CannonSeat.NAME)
        if (!player.startRiding(seat, true, true)) {
            seat.kill(level)
            return
        }
        val mount = Mount(level.dimension(), rear.immutable(), seat)
        mounts[player.uuid] = mount
        // (0.1.5) From here the whole gun is simulated, so it can be turned to any angle (CannonSimulation).
        (level.getBlockEntity(rear) as? CannonBlockEntity)?.let { CannonSimulation.refresh(level, it) }
        // Face down the barrel. A player's look is theirs (the client's), so it is asked of the client, not set here.
        lookAlongBore(level, player, ship, rear, facing)
        // The seat aboard says this itself, once it is carried by its ship.
        if (ship == null) player.displayClientMessage(Component.literal("You Are Seated: Press SHIFT to stand"), true)
        level.playSound(null, rear, SoundEvents.ARMOR_EQUIP_IRON.value(), SoundSource.PLAYERS, 0.5f, 1.2f)
        sendView(level, player, mount)
    }

    /** Fire the gun. A manned gun tops her magazine up first, so the gunner never has to load by hand. */
    fun fire(player: ServerPlayer, struck: Boolean = false) {
        val (level, mount, gun) = current(player) ?: return
        // Struck with flint and steel rather than fired with the key: it needs the flint in a hand, and wears it as
        // striking any gun does -- only for a shot that goes off, as CannonFire.strike does.
        val hand = if (struck) igniterHand(player) ?: return else null
        refill(level, player, mount, gun)
        val refusal = CannonFire.fire(level, mount.rear, player)
        if (refusal != null) {
            player.displayClientMessage(refusal, true)
        } else if (hand != null && !player.hasInfiniteMaterials()) {
            player.getItemInHand(hand).hurtAndBreak(1, player, hand)
        }
        sendView(level, player, mount)
    }

    /** The hand [player] holds flint and steel in, main hand first, or null. */
    private fun igniterHand(player: ServerPlayer): InteractionHand? = when {
        CannonFire.isIgniter(player.mainHandItem.item) -> InteractionHand.MAIN_HAND
        CannonFire.isIgniter(player.offhandItem.item) -> InteractionHand.OFF_HAND
        else -> null
    }

    /** Swing the gun 5 degrees left (-1) or right (+1), up to 45 each way ([CannonAim.step]). One press, one step. */
    fun traverse(player: ServerPlayer, direction: Int) {
        val (level, mount, gun) = current(player) ?: return
        val next = CannonAim.step(gun.traverse, direction)
        if (next == gun.traverse) return
        CannonAim.pose(level, mount.rear, next, null)
        level.playSound(null, mount.rear, SoundEvents.LANTERN_PLACE, SoundSource.BLOCKS, 0.6f, 1.2f)
        sendView(level, player, mount)
    }

    /** Lay the barrel one step up (+1) or down (-1), stopping at the top and bottom rather than wrapping. */
    fun elevate(player: ServerPlayer, direction: Int) {
        val (level, mount, gun) = current(player) ?: return
        val next = (gun.elevation + direction.coerceIn(-1, 1)).coerceIn(0, EurekaProperties.ELEVATION_TOP)
        if (next == gun.elevation) return
        CannonAim.pose(level, mount.rear, null, next)
        level.playSound(null, mount.rear, SoundEvents.LANTERN_PLACE, SoundSource.BLOCKS, 0.5f, 1.4f)
        sendView(level, player, mount)
    }

    /**
     * (0.1.4) SHIFT + scroll while looking at a gun the player is NOT manning (CannonNetworkingFabric.LAY_AT): lay the gun
     * at [pos] (either half) one step up (+1) or down (-1), stopping at the top and bottom like a manned gun, not
     * wrapping like the magazine's Angle button. Works on a gun ashore, which becomes a simulated one for it (0.1.5,
     * CannonSimulation), and on a crewed gun, whose crew re-lays it at their next solved shot, as after the Angle button.
     *
     * The packet names a position, so everything is checked here. Refused silently: a spectator, an unloaded chunk, no
     * cannon there, out of reach (Player.isWithinBlockInteractionRange, ship-aware on the VS2 port), or a block the player may not
     * touch (Level.mayInteract: spawn protection). A pirate's gun says so (throttled, a spun wheel sends a packet a notch),
     * and a gun another player mans says so on the action bar. Each step clicks and shows the new angle on the action bar
     * (info.vs_eureka.cannon_elevation); at the top or bottom the angle shows with no click.
     */
    fun layAt(player: ServerPlayer, pos: BlockPos, direction: Int) {
        if (player.isSpectator) return
        val level = player.level()
        if (!level.hasChunkAt(pos)) return
        val state = level.getBlockState(pos)
        if (state.block !is CannonBlock || !state.hasProperty(HORIZONTAL_FACING) || !state.hasProperty(CANNON_PART)) return
        if (!player.isWithinBlockInteractionRange(pos, 1.0) || !level.mayInteract(player, pos)) return
        // A raider's guns are hers until her wheel goes, the same rule as her magazine (CannonBlock.useWithoutItem).
        if (PirateHelm.aboardPirateShip(level, pos)) {
            PirateHelm.denyGunsThrottled(player)
            return
        }
        val rear = pos.relative(state.getValue(HORIZONTAL_FACING).opposite, state.getValue(CANNON_PART).ordinal)
        val gun = level.getBlockEntity(rear) as? CannonBlockEntity ?: return
        // (0.1.5) A sleeping raider's own guns too, as in [mount].
        if (gun.pirate && PirateShips.nearDormantPirateHull(level, rear)) {
            PirateHelm.denyGunsThrottled(player)
            return
        }
        val own = mounts[player.uuid]?.let { it.rear == rear && it.dimension == level.dimension() } == true
        if (!own && isManned(level, rear)) {
            player.displayClientMessage(Component.translatable("info.vs_eureka.cannon_lay_manned"), true)
            return
        }
        val next = (gun.elevation + direction.coerceIn(-1, 1)).coerceIn(0, EurekaProperties.ELEVATION_TOP)
        if (next != gun.elevation) {
            CannonAim.pose(level, rear, null, next)
            level.playSound(null, rear, SoundEvents.LANTERN_PLACE, SoundSource.BLOCKS, 0.5f, 1.4f)
        }
        val degrees = EurekaProperties.elevationDegrees(next).toInt()
        player.displayClientMessage(
            Component.translatable("info.vs_eureka.cannon_elevation", if (degrees > 0) "+$degrees" else "$degrees"),
            true
        )
    }

    /** Set the powder charge: 1, 2 or 3 measures. */
    fun charge(player: ServerPlayer, measures: Int) {
        val (level, mount, gun) = current(player) ?: return
        val wanted = PowderCharge.entries.firstOrNull { it.powder == measures } ?: return
        if (gun.powderCharge != wanted) {
            gun.powderCharge = wanted
            gun.setChanged()
        }
        sendView(level, player, mount)
    }

    /** Send the gunner the ammo menu: every kind of round on hand, in the menu's order. */
    fun ammoMenu(player: ServerPlayer) {
        val (level, mount, gun) = current(player) ?: return
        val ship = level.getLoadedShipManagingPos(mount.rear) as? LoadedServerShip
        val onHand = HashMap(GunnerSupply.of(level, player, ship).rounds())
        RoundKind.of(gun.shot)?.let { onHand.merge(it, gun.shot.count, Int::plus) }
        val offers = onHand.entries.filter { it.value > 0 }.sortedWith(compareBy(RoundKind.ORDER) { it.key })
            .map { (round, count) -> AmmoOffer(round.ball.ordinal, round.charge.ordinal, count, round.enchants) }
        val chosen = RoundKind.of(gun.shot) ?: gun.chosenRound
        ammoSender(
            player,
            AmmoMenu(
                charge = gun.powderCharge.powder,
                chosenBall = chosen?.ball?.ordinal ?: -1,
                chosenCharge = chosen?.charge?.ordinal ?: -1,
                reloadTenths = PowderCharge.entries.map { ((it.reloadTicks * 10L + 10L) / 20L).toInt() }.toIntArray(),
                offers = offers,
                chosenEnchants = chosen?.enchants ?: ""
            )
        )
    }

    /**
     * Switch the gun to another kind of round: whatever is in her shot slot goes to the gunner (at their feet if they
     * have no room), and she is loaded with the new kind from the holds and the gunner's inventory.
     */
    fun pickAmmo(player: ServerPlayer, ball: Int, charge: Int, enchants: String = "") {
        val (level, mount, gun) = current(player) ?: return
        val round = RoundKind.read(ball, charge, enchants) ?: return
        val ship = level.getLoadedShipManagingPos(mount.rear) as? LoadedServerShip
        if (!gun.shot.isEmpty && !round.matches(gun.shot)) {
            val old = gun.shot.copy()
            gun.setItem(CannonBlockEntity.SHOT, ItemStack.EMPTY)
            giveBack(player, old)
        }
        gun.chosenRound = round
        if (gun.shot.isEmpty) {
            val got = GunnerSupply.of(level, player, ship).take(HoldTag.CANNONBALLS, round::matches, 1)
            if (got > 0) loadOrReturn(player, gun, round.stack(level.registryAccess(), got))
        }
        gun.setChanged()
        sendView(level, player, mount)
    }

    /**
     * (0.1.4) Restock the gun to full -- R at the gun, or the ammo menu's Restock: every powder well, and the shot slot with
     * the round already in it, or (empty) the chosen round while there is any, else the first kind on hand, not
     * remembered. From the gunner's own inventory first, then the ship's Powder- and Shot-tagged holds, as the reload
     * draws. [fromMenu] sends the menu back, so it shows what the gun now holds.
     */
    fun restock(player: ServerPlayer, fromMenu: Boolean) {
        val (level, mount, gun) = current(player) ?: return
        if (level.gameTime < mount.nextRestock) return
        mount.nextRestock = level.gameTime + RESTOCK_COOLDOWN
        val ship = level.getLoadedShipManagingPos(mount.rear) as? LoadedServerShip
        val supply = GunnerSupply.of(level, player, ship)
        // Only the room plain stock can fill: a renamed stack in a well or the shot slot takes nothing more, so nothing
        // is drawn for it (load() would refuse it and hand it to the gunner).
        fun plain(stack: ItemStack) = stack.componentsPatch.isEmpty
        val wells = (CannonBlockEntity.POWDER_A..CannonBlockEntity.POWDER_C).sumOf { slot ->
            val held = gun.getItem(slot)
            when {
                held.isEmpty -> CannonBlockEntity.MAGAZINE_CAPACITY
                held.`is`(Items.GUNPOWDER) && plain(held) -> CannonBlockEntity.MAGAZINE_CAPACITY - held.count
                else -> 0
            }
        }
        var powder = 0
        if (wells > 0) {
            val got = supply.take(HoldTag.GUNPOWDER, { it.`is`(Items.GUNPOWDER) && plain(it) }, wells)
            if (got > 0) powder = loadCounted(player, gun, ItemStack(Items.GUNPOWDER, got))
        }
        var rounds = 0
        // (0.1.5) A round's own enchantments are part of what it is, not something done to the stack: the room is for more
        // of exactly the same.
        val round = RoundKind.of(gun.shot) ?: nextRound(gun, supply.rounds())
        val pattern = round?.stack(level.registryAccess())
        fun same(stack: ItemStack) = pattern != null && ItemStack.isSameItemSameComponents(stack, pattern)
        val shotRoom = if (gun.shot.isEmpty || same(gun.shot)) CannonBlockEntity.MAGAZINE_CAPACITY - gun.shot.count else 0
        if (pattern != null && shotRoom > 0) {
            val got = supply.take(HoldTag.CANNONBALLS, ::same, shotRoom)
            if (got > 0) rounds = loadCounted(player, gun, pattern.copyWithCount(got))
        }
        gun.setChanged()
        when {
            powder > 0 || rounds > 0 -> PathMessages.send(
                player,
                "Restocked: " + listOfNotNull(
                    "$powder powder".takeIf { powder > 0 }, "$rounds shot".takeIf { rounds > 0 }
                ).joinToString(" and ") + ".",
                PathMessages.Kind.GOOD
            )
            wells <= 0 && shotRoom <= 0 -> say(player, "The gun is already full.")
            ship == null -> say(player, "Nothing to restock with in your inventory.")
            else -> say(player, "Nothing to restock with in your inventory or the ship's holds.")
        }
        sendView(level, player, mount)
        if (fromMenu) ammoMenu(player)
    }

    /** Players leaving, guns breaking, seats going: end the manning that has ended, and refresh the HUDs. */
    fun tick(server: MinecraftServer) {
        standOrphans(server)
        if (mounts.isEmpty()) return
        val entries = mounts.entries.iterator()
        while (entries.hasNext()) {
            val (id, mount) = entries.next()
            val player = server.playerList.getPlayer(id)
            val level = server.getLevel(mount.dimension)
            val gunStands = level != null && level.getBlockEntity(mount.rear) is CannonBlockEntity
            val seated = player != null && player.vehicle === mount.seat && !mount.seat.isRemoved
            if (player == null || level == null || !seated || !gunStands) {
                entries.remove()
                if (player != null && player.vehicle === mount.seat) {
                    // The gun went out from under them: stand them up where they sit.
                    player.stopRiding()
                    say(player, "The gun is gone.")
                }
                if (!mount.seat.isRemoved && mount.seat.passengers.isEmpty()) {
                    (mount.seat.level() as? ServerLevel)?.let { mount.seat.kill(it) }
                }
                // (0.1.5) Nobody at her now: aboard, her carriage goes back to blocks once she stands straight.
                if (level != null) (level.getBlockEntity(mount.rear) as? CannonBlockEntity)?.let { CannonSimulation.refresh(level, it) }
                if (player != null) viewSender(player, null)
                continue
            }
            if (level.gameTime >= mount.nextView) sendView(level, player, mount)
        }
    }

    /**
     * (0.1.5) [player] is leaving the game, before they are saved: a gunner ashore stands up. Vanilla saves a rider's
     * vehicle with them, and a shore seat that came back that way would be a seat at no gun. (Aboard, VS2 sees to it.)
     */
    @JvmStatic
    fun standDown(player: ServerPlayer) {
        if (CannonSeat.isShoreSeat(player.vehicle)) stand(player)
    }

    /** (0.1.5) The server is stopping: [standDown] for everyone, before the last save. */
    @JvmStatic
    fun standAllDown(server: MinecraftServer) {
        for (player in server.playerList.players) standDown(player)
    }

    /**
     * A player on a shore seat that no manning accounts for: saved with them by a server that then went down without
     * stopping. They are stood up where they are.
     */
    private fun standOrphans(server: MinecraftServer) {
        for (player in server.playerList.players) {
            val seat = player.vehicle ?: continue
            if (CannonSeat.isShoreSeat(seat) && mounts[player.uuid]?.seat !== seat) stand(player)
        }
    }

    private fun stand(player: ServerPlayer) {
        val seat = player.vehicle ?: return
        player.stopRiding()
        seat.discard()
    }

    /** Server stopped. */
    fun reset() = mounts.clear()

    // ---- Internals ------------------------------------------------------------------------------------------

    /** The gun [player] is manning, with its level and block entity, or null when they are not at one. */
    private fun current(player: ServerPlayer): Triple<ServerLevel, Mount, CannonBlockEntity>? {
        val mount = mounts[player.uuid] ?: return null
        if (player.vehicle !== mount.seat || mount.seat.isRemoved) return null
        val level = player.level()
        if (level.dimension() != mount.dimension) return null
        val gun = level.getBlockEntity(mount.rear) as? CannonBlockEntity ?: return null
        return Triple(level, mount, gun)
    }

    /**
     * Top the magazine up with exactly what the next shot needs: the powder her charge is short of, and one round if
     * her shot slot is empty -- the chosen kind while there is any, else the first kind on hand (not remembered, so a
     * choice is only ever the gunner's own).
     */
    private fun refill(level: ServerLevel, player: ServerPlayer, mount: Mount, gun: CannonBlockEntity) {
        val ship = level.getLoadedShipManagingPos(mount.rear) as? LoadedServerShip
        val supply = GunnerSupply.of(level, player, ship)
        val needed = minOf(gun.powderCharge.powder - gun.powderCount, POWDER_ROOM - gun.powderCount)
        if (needed > 0) {
            val got = supply.take(HoldTag.GUNPOWDER, { it.`is`(Items.GUNPOWDER) }, needed)
            if (got > 0) loadOrReturn(player, gun, ItemStack(Items.GUNPOWDER, got))
        }
        if (gun.shot.isEmpty) {
            val round = nextRound(gun, supply.rounds()) ?: return
            val got = supply.take(HoldTag.CANNONBALLS, round::matches, 1)
            if (got > 0) loadOrReturn(player, gun, round.stack(level.registryAccess(), got))
        }
        gun.setChanged()
    }

    /** The round an empty gun takes next: the chosen one while there is any, else the first kind on hand in menu order. */
    private fun nextRound(gun: CannonBlockEntity, onHand: Map<RoundKind, Int>): RoundKind? =
        gun.chosenRound?.takeIf { (onHand[it] ?: 0) > 0 } ?: onHand.filterValues { it > 0 }.keys.minWithOrNull(RoundKind.ORDER)

    /** Put [stack] into the magazine and answer how much went in; anything it will not take goes back to the gunner. */
    private fun loadCounted(player: ServerPlayer, gun: CannonBlockEntity, stack: ItemStack): Int {
        val moved = gun.load(stack, true)
        if (!stack.isEmpty) giveBack(player, stack)
        return moved
    }

    /** Put [stack] into the magazine; anything it will not take goes back to the gunner. */
    private fun loadOrReturn(player: ServerPlayer, gun: CannonBlockEntity, stack: ItemStack) {
        gun.load(stack, true)
        if (!stack.isEmpty) giveBack(player, stack)
    }

    /** Into the player's inventory, or at their feet if it is full. */
    private fun giveBack(player: ServerPlayer, stack: ItemStack) {
        if (stack.isEmpty) return
        if (!player.inventory.add(stack) && !stack.isEmpty) player.drop(stack, false)
    }

    /** Tell the gunner about their gun now, and again in [VIEW_EVERY] ticks. */
    private fun sendView(level: ServerLevel, player: ServerPlayer, mount: Mount) {
        mount.nextView = level.gameTime + VIEW_EVERY
        val gun = level.getBlockEntity(mount.rear) as? CannonBlockEntity ?: return
        val ship = level.getLoadedShipManagingPos(mount.rear) as? LoadedServerShip
        val supply = GunnerSupply.of(level, player, ship)
        val round = RoundKind.of(gun.shot) ?: gun.chosenRound
        var rounds = 0
        if (round != null) {
            rounds = supply.count(HoldTag.CANNONBALLS, round::matches)
            if (round.matches(gun.shot)) rounds += gun.shot.count
        }
        val powder = gun.powderCount + supply.count(HoldTag.GUNPOWDER) { it.`is`(Items.GUNPOWDER) }
        viewSender(
            player,
            View(
                seatId = mount.seat.id,
                charge = gun.powderCharge.powder,
                traverse = gun.traverse,
                elevation = gun.elevation,
                reloadLeft = gun.reloadLeft(level.gameTime).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                roundBall = round?.ball?.ordinal ?: -1,
                roundCharge = round?.charge?.ordinal ?: -1,
                rounds = rounds,
                powder = powder,
                roundEnchants = round?.enchants ?: ""
            )
        )
    }

    /**
     * (0.1.5) A seat at a gun ashore, with the gunner's feet at ([x], [feet], [z]).
     *
     * VS2's passenger seat again, for what every client already knows of it, but bound to no ship: with no anchor it neither
     * moves itself nor looks for a hull, and its rider is placed and drawn as on any vanilla vehicle -- hung from it by the
     * player's own attachment point, which is why it stands that much above their feet.
     */
    private fun shoreSeat(level: ServerLevel, player: ServerPlayer, x: Double, feet: Double, z: Double, yaw: Float): ShipMountingEntity? {
        // Of the standing pose, which startRiding is about to put them in: one swimming or crawling up to the gun has none.
        val y = feet + player.getDimensions(Pose.STANDING).attachments().get(EntityAttachment.VEHICLE, 0, player.yRot).y
        val seat = ShipMountingEntity.spawnPassengerSeat(level, x, y, z, yaw, 0.0f, NO_SHIP, x, y, z, true) ?: return null
        // Cleared before its first tick, on which it would look for the ship and stand its rider up.
        seat.driveShipId = null
        seat.driveRelPos = null
        return seat
    }

    /** No ship has this id: a client that looks a shore seat's ship up finds none, and leaves the seat where it is. */
    private const val NO_SHIP = -1L

    /** The world yaw of the gun's facing, so the seat (and the player in it) face down the barrel. */
    private fun worldYaw(ship: LoadedServerShip, rear: BlockPos, facing: Direction): Float {
        val here = ship.shipToWorld.transformPosition(Vector3d(rear.x + 0.5, rear.y + 0.5, rear.z + 0.5))
        val ahead = ship.shipToWorld.transformPosition(
            Vector3d(rear.x + 0.5 + facing.stepX, rear.y + 0.5, rear.z + 0.5 + facing.stepZ)
        )
        // Minecraft's yaw: 0 looks along +Z, and +90 swings to -X.
        return Math.toDegrees(atan2(-(ahead.x - here.x), ahead.z - here.z)).toFloat()
    }

    /** Turn the player's view down the barrel, as it is swung and laid now. */
    private fun lookAlongBore(level: ServerLevel, player: ServerPlayer, ship: LoadedServerShip?, rear: BlockPos, facing: Direction) {
        val bore = CannonSolver.Bore(rear, facing, CannonAim.traverseOf(level, rear), ship?.shipToWorld)
        val target: Vec3 = bore.muzzle.add(bore.direction.scale(16.0))
        player.lookAt(EntityAnchorArgument.Anchor.EYES, target)
    }

    private fun say(player: ServerPlayer, message: String) =
        PathMessages.send(player, message, PathMessages.Kind.WARN)
}
