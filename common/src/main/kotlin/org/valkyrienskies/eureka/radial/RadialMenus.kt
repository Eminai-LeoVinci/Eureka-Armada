package org.valkyrienskies.eureka.radial

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.npc.villager.Villager
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.crew.CrewCall
import org.valkyrienskies.eureka.crew.GunOrders
import org.valkyrienskies.eureka.crew.ShipCrews
import org.valkyrienskies.eureka.crew.VillagerTemptation
import org.valkyrienskies.eureka.follow.FollowMode
import org.valkyrienskies.eureka.follow.ShipCrew
import org.valkyrienskies.eureka.follow.ShipFollows
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.path.PathMode
import org.valkyrienskies.eureka.path.ShipPaths
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.shipObjectWorld
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The three SHIFT wheels -- follow (F), guns (G) and crew (C) -- as the server sees them.
 *
 * The key only ASKS for a wheel. The server answers with what the wheel should offer, because it is the only side
 * that can see what the crosshair is on, and it remembers what that was: the wheel acts on the ship or villager
 * under the crosshair when the key went down, however far it has moved by the time an option is picked. The client
 * draws what it is sent, coloured for the ship underfoot, and sends back an option number and nothing more.
 *
 * (0.1.4) A controller's crouch + D-pad Right on a ship opens a fifth, the ship's orders ([MASTER]): its four options
 * open the other four wheels, each on what the crosshair was on when the button was first pressed.
 */
object RadialMenus {
    const val FOLLOW = 0
    const val FIRE = 1
    const val CREW = 2

    /** The Routes wheel (N21, the user's 12-07 design): SHIFT+R. */
    const val ROUTES = 3

    /**
     * (0.1.4) The ship's orders: the wheel of wheels a controller opens with crouch + D-pad Right on a ship. Its four
     * options sit where the crouched D-pad already pointed (Up follow, Right routes, Down the gun order, Left the crew),
     * clockwise from the top. No keyboard key: SHIFT+F, G, C and R open their wheels directly.
     */
    const val MASTER = 4
    const val MASTER_FOLLOW = 0
    const val MASTER_ROUTES = 1
    const val MASTER_GUNS = 2
    const val MASTER_CREW = 3

    /**
     * (0.1.4) A wheel's text may be a lang key: the client draws its translation, with any arguments after this
     * separator. Text that is not a key (a ship's name, the older wheels' own words) is drawn as it is.
     */
    const val ARG = '\u0001'

    /** The option number of the button in the middle of a wheel. */
    const val CENTRE = 15

    // The Routes wheel, clockwise from the top: the list at the top, the two ways to fly a route on the right,
    // the show/hide toggle at the bottom, and recording and stopping on the left. The list and the toggle are
    // the client's own (Option.client): what is drawn and hidden, and the list screen, live there.
    const val ROUTE_LIST = 0
    const val ROUTE_PLAYBACK = 1
    const val ROUTE_FOLLOW = 2
    const val ROUTE_VISIBILITY = 3
    const val ROUTE_RECORD = 4
    const val ROUTE_STOP = 5

    // The crew wheel, clockwise from the top.
    private const val RECRUIT = 0
    private const val PAY_OFF = 1
    private const val RECRUIT_ALL = 2
    private const val DISMISS = 3
    private const val CALL = 4
    private val CREW_LABELS = listOf("Recruit", "Pay off", "Recruit all", "Dismiss crew", "Call Crewman")

    /** How far Call reaches for the crewman you look at (D15): the deck's length, not the 6-block signing-on reach. */
    private const val CALL_REACH = 32.0

    /** How long what a wheel opened on stays good for, in ticks. */
    private const val PENDING_TICKS = 20L * 60L

    /** Pushes one wheel to a client. Filled in by the Fabric layer; false when the client cannot take it. */
    @JvmStatic
    var sender: ((ServerPlayer, ByteArray) -> Boolean)? = null

    private class Pending(
        val kind: Int,
        val ship: Long,
        val villager: UUID?,
        val until: Long,
        /** The crew wheel only: the crewman Call sends for, looked at from further than [villager] can be. */
        val callTarget: UUID? = null,
        /** The Routes wheel only: the route its Playback and Follow act on, or 0. */
        val routeTarget: Long = 0L,
        /** The Routes wheel only: whether it offered Cancel Route (a recording was running) or Record Route. */
        val recording: Boolean = false,
        /** (0.1.4) The orders wheel only: what the crosshair was on when it was asked for. */
        val memo: Memo? = null
    )

    /**
     * (0.1.4) What the orders wheel saw at the first press, for the wheel picked from it: the same rays the four wheels
     * cast, taken once, so Follow acts on the ship looked at when the button went down however the view has moved by
     * the pick. [followName] is kept because a ship that unloads can no longer be named.
     */
    private class Memo(
        val followShip: Long,
        val followName: String,
        val villager: UUID?,
        val callTarget: UUID?,
        val helmPos: BlockPos?,
        val route: Long
    )

    /** [client]: drawn and run by the client itself, never picked back to the server (the Routes wheel's own two). */
    private class Option(
        val label: String,
        val enabled: Boolean,
        val active: Boolean = false,
        val client: Boolean = false
    )

    private val pending = ConcurrentHashMap<UUID, Pending>()

    fun open(level: ServerLevel, player: ServerPlayer, kind: Int, preferredRoute: Long = 0L) {
        when (kind) {
            FOLLOW -> openFollow(level, player)
            FIRE -> openFire(level, player)
            CREW -> openCrew(level, player)
            ROUTES -> openRoutes(level, player, preferredRoute)
            MASTER -> openMaster(level, player, preferredRoute)
        }
    }

    fun pick(level: ServerLevel, player: ServerPlayer, kind: Int, option: Int) {
        val held = pending.remove(player.uuid) ?: return
        if (held.kind != kind || level.gameTime > held.until) return
        when (kind) {
            FOLLOW -> pickFollow(level, player, held, option)
            FIRE -> pickFire(level, player, held, option)
            CREW -> pickCrew(level, player, held, option)
            ROUTES -> pickRoutes(level, player, held, option)
            MASTER -> pickMaster(level, player, held, option)
        }
    }

    /**
     * Once per level per tick: the standing gun orders' watch, crewmen walking to their captain, and (0.1.4) villagers
     * following a player who holds an emerald (VillagerTemptation, after CrewCall so a call just made already counts).
     */
    @JvmStatic
    fun tick(level: ServerLevel) {
        GunOrders.watch(level)
        CrewCall.tick(level)
        VillagerTemptation.tick(level)
    }

    @JvmStatic
    fun reset() {
        pending.clear()
        CrewCall.reset()
        VillagerTemptation.reset()
    }

    // region follow (SHIFT+F)

    /**
     * [memo] and [until]: (0.1.4) opened from the orders wheel, it follows the ship sighted at that wheel's first press
     * and keeps that press's time limit. Without them (SHIFT+F, crouch + D-pad Up) it looks where the crosshair is now.
     */
    private fun openFollow(
        level: ServerLevel, player: ServerPlayer, memo: Memo? = null, until: Long = level.gameTime + PENDING_TICKS
    ) {
        val world = level.shipObjectWorld
        val own = ShipCrew.standingOn(player)?.let { world.loadedShips.getById(it) }
        val locked = memo?.followShip ?: 0L
        val target = when {
            own == null -> null
            // (0.1.4) Gone from the loaded ships, or into another dimension, since the press: lost, not re-aimed.
            locked != 0L -> world.loadedShips.getById(locked)?.takeIf { it.chunkClaimDimension == level.dimensionId }
            else -> ShipFollows.sightedFrom(level, player, own)
        }
        val lost = own != null && locked != 0L && target == null
        val same = own != null && target != null && ArmadaGroup.sameVessel(level, own, target)
        // (12-13) A fleet's parent is joined, not followed.
        val fleetParent = !same && target != null && ShipFollows.leadsFleet(target)
        val sighted = target?.takeIf { !same && !fleetParent }
        val follower = own?.let { ShipFollows.followerFor(it.id) }
        val title = when {
            own == null -> "Stand on a ship to follow another"
            lost -> "gui.vs_eureka.radial.follow.lost$ARG${memo!!.followName}\ngui.vs_eureka.radial.follow.lost_hint"
            // (0.1.4) From the orders wheel (the pad's crouch + D-pad Right) a keyboard chord is no help.
            target == null && memo != null -> "gui.vs_eureka.radial.master.no_sighting\ngui.vs_eureka.radial.follow.lost_hint"
            target == null -> "No ship in sight\nLook at a ship, then SHIFT+F"
            same -> "That's your own vessel"
            fleetParent -> "'${ShipCrew.name(target!!)}' leads a fleet\nTick Armada Child at your helm to join"
            else -> "Follow '${ShipCrew.name(target)}'"
        }
        val options = FollowMode.values().map { mode ->
            Option(
                mode.label, sighted != null,
                active = sighted != null && follower != null && follower.leaderId == sighted.id &&
                    follower.mode == mode
            )
        }
        pending[player.uuid] = Pending(FOLLOW, sighted?.id ?: 0L, null, until)
        send(player, FOLLOW, themeOf(own ?: target), title, options, Option("Break off", follower != null))
    }

    private fun pickFollow(level: ServerLevel, player: ServerPlayer, held: Pending, option: Int) {
        if (option == CENTRE) {
            ShipFollows.breakOffOrder(level, player)
            return
        }
        val mode = FollowMode.values().getOrNull(option) ?: return
        val target = level.shipObjectWorld.loadedShips.getById(held.ship)
        if (held.ship == 0L || target == null) {
            PathMessages.send(player, "Lost sight of her -- that ship is gone.", PathMessages.Kind.ERROR)
            return
        }
        ShipFollows.order(level, player, target, mode)
    }

    // endregion

    // region guns (SHIFT+G)

    /** [until]: (0.1.4) the orders wheel's time limit, when opened from it. */
    private fun openFire(level: ServerLevel, player: ServerPlayer, until: Long = level.gameTime + PENDING_TICKS) {
        val ship = GunOrders.shipFor(level, player)
        val control = ship?.getAttachment(EurekaShipControl::class.java)
        val current = control?.let { GunOrders.current(it) } ?: -1
        val options = GunOrders.LABELS.mapIndexed { i, label -> Option(label, control != null, i == current) }
        val title = if (ship == null) "Stand aboard to order the guns" else "${ShipCrew.name(ship)}'s guns"
        pending[player.uuid] = Pending(FIRE, ship?.id ?: 0L, null, until)
        send(player, FIRE, themeOf(ship), title, options, null)
    }

    private fun pickFire(level: ServerLevel, player: ServerPlayer, held: Pending, option: Int) {
        if (option !in GunOrders.LABELS.indices) return
        // Read again rather than remembered: an order is given from where the captain stands when they give it.
        val ship = GunOrders.shipFor(level, player)
        if (ship == null || ship.id != held.ship) {
            PathMessages.send(player, "Stand aboard to order the guns.", PathMessages.Kind.ERROR)
            return
        }
        GunOrders.give(level, player, ship, option)
    }

    // endregion

    // region routes (SHIFT+R)

    /** [until]: (0.1.4) the orders wheel's time limit, when opened from it. */
    private fun openRoutes(
        level: ServerLevel, player: ServerPlayer, preferred: Long, until: Long = level.gameTime + PENDING_TICKS
    ) {
        val view = ShipPaths.wheelView(level, player, preferred)
        val route = view.route
        val ship = ShipCrews.shipUnderOf(level, player)
        val flyable = route != null && view.aboard && !view.recording
        val options = listOf(
            Option("Routes List", true, client = true),
            Option("Playback Route", flyable && route?.motion != null, active = view.mode == PathMode.REPLAY),
            Option("Follow Route", flyable, active = view.mode == PathMode.GEOMETRY),
            Option("Hide All", true, client = true),
            Option(if (view.recording) "Cancel Route" else "Record Route", view.aboard && view.mode == null),
            Option("Stop Route", view.mode != null)
        )
        val range = EurekaConfig.SERVER.pathEngageRange.toInt()
        val title = when {
            !view.aboard -> "Stand on a ship to fly a route"
            view.recording -> "Recording a route\nClose the loop to save it"
            route == null -> "No route within ${range}m\nRecord one, or pick one in the Routes List"
            else -> route.name
        }
        pending[player.uuid] = Pending(
            ROUTES, ship?.id ?: 0L, null, until,
            routeTarget = route?.id ?: 0L, recording = view.recording
        )
        send(player, ROUTES, themeOf(ship), title, options, null)
    }

    private fun pickRoutes(level: ServerLevel, player: ServerPlayer, held: Pending, option: Int) {
        when (option) {
            ROUTE_PLAYBACK -> ShipPaths.playOrPause(level, player, PathMode.REPLAY, held.routeTarget)
            ROUTE_FOLLOW -> ShipPaths.playOrPause(level, player, PathMode.GEOMETRY, held.routeTarget)
            // What the wheel offered when it opened, not a toggle now: the loop may have closed while it was up,
            // or another player started a recording.
            ROUTE_RECORD -> {
                if (held.recording) {
                    ShipPaths.cancelRecording(level, player)
                } else {
                    ShipPaths.startRecording(level, player)
                }
            }
            ROUTE_STOP -> ShipPaths.stop(level, player)
        }
    }

    // endregion

    // region crew (SHIFT+C)

    /**
     * [memo] and [until]: (0.1.4) opened from the orders wheel, the helm, villager and crewman are the ones under the
     * crosshair at that wheel's first press, and the press's time limit holds.
     */
    private fun openCrew(
        level: ServerLevel, player: ServerPlayer, memo: Memo? = null, until: Long = level.gameTime + PENDING_TICKS
    ) {
        // A wheel under the crosshair is still its articles, as SHIFT+C has always opened them.
        val helm = if (memo != null) {
            memo.helmPos?.let { level.getBlockEntity(it) as? ShipHelmBlockEntity }
        } else {
            ShipCrews.helmInSight(level, player)
        }
        if (helm != null) {
            ShipCrews.openArticlesAt(level, player, helm)
            return
        }
        val villager = if (memo != null) livingVillager(level, memo.villager) else ShipCrews.villagerInSight(level, player)
        val callTarget = if (memo != null) {
            livingVillager(level, memo.callTarget)
        } else {
            ShipCrews.crewInSight(level, player, CALL_REACH)
        }
        val ship = ShipCrews.shipUnderOf(level, player)
        val signed = villager != null && ShipCrews.isSignedOn(level, villager)
        val mine = villager != null && ShipCrews.isCaptainsCrew(level, villager, player.uuid)
        val options = listOf(
            Option(CREW_LABELS[RECRUIT], villager != null && !signed),
            Option(CREW_LABELS[PAY_OFF], mine),
            Option(CREW_LABELS[RECRUIT_ALL], ship != null),
            Option(CREW_LABELS[DISMISS], ShipCrews.crewAboard(level, player).isNotEmpty()),
            Option(
                callTarget?.let { "Call ${it.name.string}" } ?: CREW_LABELS[CALL],
                mine || callTarget != null || CrewCall.anyToCall(level, player)
            )
        )
        val title = villager?.name?.string ?: ship?.let { ShipCrew.name(it) } ?: "Crew orders"
        pending[player.uuid] = Pending(CREW, ship?.id ?: 0L, villager?.uuid, until, callTarget?.uuid)
        send(player, CREW, themeOf(ship), title, options, Option("Markers", ship != null))
    }

    private fun livingVillager(level: ServerLevel, uuid: UUID?): Villager? =
        uuid?.let { level.getEntity(it) as? Villager }?.takeIf { it.isAlive }

    private fun pickCrew(level: ServerLevel, player: ServerPlayer, held: Pending, option: Int) {
        val villager = held.villager?.let { level.getEntity(it) as? Villager }?.takeIf { it.isAlive }
        when (option) {
            RECRUIT, PAY_OFF -> {
                if (villager == null) {
                    PathMessages.send(player, "They're gone -- look at them and try again.", PathMessages.Kind.ERROR)
                    return
                }
                val who = villager.name.string
                val mine = ShipCrews.isCaptainsCrew(level, villager, player.uuid)
                if (option == RECRUIT && ShipCrews.isSignedOn(level, villager)) {
                    PathMessages.send(
                        player, if (mine) "$who is already signed on." else "$who is signed on with another captain.",
                        PathMessages.Kind.WARN
                    )
                    return
                }
                if (option == PAY_OFF && !mine) {
                    PathMessages.send(player, "$who isn't one of your crew.", PathMessages.Kind.WARN)
                    return
                }
                ShipCrews.recruitOrPayOff(level, player, villager)
            }
            RECRUIT_ALL -> ShipCrews.hireAll(level, player)
            DISMISS -> ShipCrews.dismissAboard(level, player)
            CALL -> CrewCall.call(
                level, player,
                held.callTarget?.let { level.getEntity(it) as? Villager }?.takeIf { it.isAlive } ?: villager
            )
            CENTRE -> ShipCrews.markCrew(level, player)
        }
    }

    // endregion

    // region the ship's orders (0.1.4, a controller's crouch + D-pad Right on a ship)

    /**
     * The wheel of wheels. Everything the four wheels look at is looked at NOW, at the first press, and kept with
     * the wheel ([Memo]) for the one picked from it, along with this press's time limit: Follow then acts on the ship
     * sighted here even after she has sailed off the crosshair, for up to [PENDING_TICKS] from this press. Follow is
     * grey off a ship, Guns when there is no ship to order. Line 2 of the title says what the press caught.
     */
    private fun openMaster(level: ServerLevel, player: ServerPlayer, preferredRoute: Long) {
        val world = level.shipObjectWorld
        val own = ShipCrew.standingOn(player)?.let { world.loadedShips.getById(it) }
        // Her own vessel is no sighting: the Follow wheel looks again and says so.
        val sighted = own?.let { deck ->
            ShipFollows.sightedFrom(level, player, deck)?.takeIf { !ArmadaGroup.sameVessel(level, deck, it) }
        }
        val memo = Memo(
            followShip = sighted?.id ?: 0L,
            followName = sighted?.let { ShipCrew.name(it) } ?: "",
            villager = ShipCrews.villagerInSight(level, player)?.uuid,
            callTarget = ShipCrews.crewInSight(level, player, CALL_REACH)?.uuid,
            helmPos = ShipCrews.helmInSight(level, player)?.blockPos,
            route = preferredRoute
        )
        val following = own != null && ShipFollows.followerFor(own.id) != null
        val flying = ShipPaths.wheelView(level, player, preferredRoute).mode != null
        val options = listOf(
            Option("gui.vs_eureka.radial.master.follow", own != null, active = following),
            Option("gui.vs_eureka.radial.master.routes", true, active = flying),
            Option("gui.vs_eureka.radial.master.guns", GunOrders.shipFor(level, player) != null),
            Option("gui.vs_eureka.radial.master.crew", true)
        )
        val name = own?.let { ShipCrew.name(it) } ?: "gui.vs_eureka.radial.master.title"
        val caught = sighted?.let { "gui.vs_eureka.radial.master.sighted$ARG${memo.followName}" }
            ?: "gui.vs_eureka.radial.master.no_sighting"
        pending[player.uuid] = Pending(MASTER, own?.id ?: 0L, null, level.gameTime + PENDING_TICKS, memo = memo)
        send(player, MASTER, themeOf(own), "$name\n$caught", options, null)
    }

    /** Opens the wheel picked, on what the orders wheel saw, inside the orders wheel's time limit. */
    private fun pickMaster(level: ServerLevel, player: ServerPlayer, held: Pending, option: Int) {
        val memo = held.memo ?: return
        when (option) {
            MASTER_FOLLOW -> openFollow(level, player, memo, held.until)
            MASTER_ROUTES -> openRoutes(level, player, memo.route, held.until)
            MASTER_GUNS -> openFire(level, player, held.until)
            MASTER_CREW -> openCrew(level, player, memo, held.until)
        }
    }

    // endregion

    /** The wheel's colours: the ship type of the ship underfoot -- boat blue, airship brass, submarine navy. */
    private fun themeOf(ship: LoadedServerShip?): Int =
        ship?.getAttachment(EurekaShipControl::class.java)?.activeProfile?.ordinal ?: 0

    private fun send(
        player: ServerPlayer, kind: Int, theme: Int, title: String, options: List<Option>, centre: Option?
    ) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(kind)
            out.writeByte(theme)
            out.writeUTF(title)
            out.writeByte(options.size)
            for (option in options) {
                out.writeUTF(option.label)
                out.writeByte(flags(option))
            }
            out.writeBoolean(centre != null)
            if (centre != null) {
                out.writeUTF(centre.label)
                out.writeByte(flags(centre))
            }
        }
        sender?.invoke(player, bytes.toByteArray())
    }

    private fun flags(option: Option): Int =
        (if (option.enabled) 1 else 0) or (if (option.active) 2 else 0) or (if (option.client) 4 else 0)
}
