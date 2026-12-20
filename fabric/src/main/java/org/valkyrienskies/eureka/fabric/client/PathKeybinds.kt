package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.level.Level
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaConfigLoader
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.fabric.PathNetworkingFabric
import org.valkyrienskies.eureka.fabric.client.pad.PadBridge
import org.valkyrienskies.eureka.fabric.client.pad.RawPadBackend
import org.valkyrienskies.eureka.path.ClientPathState
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.radial.RadialMenus
import org.valkyrienskies.eureka.client.ShipGamepad
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider

/**
 * The SHIFT hotkeys that drive routes, ship following, the guns and the crew, polled from the client tick.
 *
 * ## Why SHIFT, and how it works at the helm
 * A helm dismounts any rider whose SHIFT the server sees as down (see `ShipHelmBlockEntity` -- it has to, because
 * shipyard chunks never tick entities so vanilla's sneak-to-dismount never fires there), which once made these
 * hotkeys usable only standing on deck. Now a seated pilot's SHIFT is held back from the server until it is let go
 * of, and a wheel or chord used during the hold keeps them seated ([HelmShift]), so every one of them works from
 * the wheel as well.
 *
 * ## The keys
 * | key | does |
 * |---|---|
 * | SHIFT+R | the Routes wheel: the Routes List, Playback, Follow, show or hide, Record or Cancel, and Stop |
 * | CTRL+SHIFT+R | start recording, or throw away the recording under way, without the wheel |
 * | SHIFT+H | show or hide the route lines |
 * | H, alone at a helm | (halt) halt her while it is held: HelmKeys, not here |
 * | Left / Right arrows, or Q / E, at a helm | (N03)(Q/E sway) sway her while she is slow: HelmKeys, not here |
 * | SHIFT+F, SHIFT+G, SHIFT+C | the follow, guns and crew wheels |
 * | CTRL+SHIFT+C | sign on everyone the ship is carrying |
 * | G | the guns' standing order, with no SHIFT so it works mid-turn; twice quickly, cease fire |
 *
 * Routes are flown only from the wheel, as the user designed it (12-07): SHIFT+P and CTRL+SHIFT+P, which flew
 * a route and were held to release it, are gone, and so is holding SHIFT+R to discard. Every key is a press.
 *
 * ## CTRL is a modifier, not a binding of its own -- but a controller gets one anyway
 * A new [KeyMapping] only reaches a profile whose `options.txt` has never seen it, so shipping one means every
 * existing install has to be told to go and bind it by hand. A modifier on a key that is already bound arrives
 * working.
 *
 * The exception is [replay], UNBOUND by default, which is CTRL for anyone who has no CTRL: a raw window scan
 * can never see a gamepad, so a controller player binds this and holds it with the key it modifies. Being
 * unbound, it costs existing keyboard installs nothing -- which is the whole objection to another binding
 * answered. Its id is from when it asked for a route's exact replay, and stays so nobody loses their binding.
 *
 * ## Controllers
 * Four things make the whole file gamepad-clean. Sneak is taken from the binding, the shift flag, or the
 * crouch POSE ([sneakHeld]) -- the last is true whenever the player is visibly crouched, however a controller
 * mod expressed it. Crouched and on foot, the D-pad is read straight off the hardware (VS2's `ShipGamepad`,
 * no keybind delivery required): D-Left crew-all, D-Up follow, D-Right routes, D-Down broadside. While
 * crouching, a press that reaches one of our bindings by ANY route CLAIMS its whole button (the crouch layer in
 * [suppressVanillaCollisions]): a pad button usually carries a vanilla action of its own, both halves arrive
 * on one physical press, and crouch is what says which one was meant. And for pads driving the actions
 * through bound buttons instead, `hotkeysNeedSneak` (client config) drops the Sneak requirement entirely --
 * though without crouch armed, a double-bound button fires BOTH its meanings, so that mode wants the ship
 * actions on buttons of their own.
 *
 * (0.1.4) Crouched on a ship's deck, D-Right opens the ship's orders instead (RadialMenus.MASTER): one wheel whose
 * four options open the Follow, Routes, Guns and Crew wheels, each on what the crosshair was on at the press. With
 * Controlify on 1.21.x that press comes from its own binding (Ship orders, live only crouched on foot on a ship,
 * [padOrdersLive]). This 1.20.1 build has no Controlify support (Controlify 2.1.1, the last for 1.20.1, crashes at
 * launch), so here it always comes from Armada's raw ShipGamepad D-pad, as before.
 * Ashore crouch + D-Right still opens the Routes wheel.
 *
 * ## Collisions
 * Where our keys collide with a vanilla binding it is one that reads CLICKS, which [suppressVanillaCollisions]
 * simply drains. Nothing here reads a vanilla `isDown`, so movement is untouched.
 */
@Environment(EnvType.CLIENT)
object PathKeybinds {

    private val CATEGORY_ID: ResourceLocation = ResourceLocation(EurekaMod.MOD_ID, "paths")

    /** SHIFT+R: the Routes wheel, or with CTRL a recording. Its id is from when R did nothing but record. */
    private lateinit var record: KeyMapping
    private lateinit var show: KeyMapping
    private lateinit var follow: KeyMapping
    private lateinit var crew: KeyMapping
    private lateinit var broadside: KeyMapping
    private lateinit var replay: KeyMapping

    fun register() {
        record = bind("record", GLFW.GLFW_KEY_R)
        // `H` for hide, which is what this key is reached for nine times out of ten.
        show = bind("show", GLFW.GLFW_KEY_H)
        // `F` is vanilla's swap-offhand. That collision is handled for free by suppressVanillaCollisions, which
        // scans for whatever shares a key with one of `ours` rather than hard-coding any particular binding.
        follow = bind("follow", GLFW.GLFW_KEY_F)
        // `C` for crew. Unbound in vanilla today, but it goes through the same collision scan as the rest, so a
        // rebind or another mod landing on it is covered without anything here changing.
        crew = bind("crew", GLFW.GLFW_KEY_C)
        // `G` for guns, and the ONLY binding here with no sneak on it -- see the note on `tick`. Unbound in
        // vanilla, and it goes through the same collision scan as the rest if anything else takes it.
        broadside = bind("broadside", GLFW.GLFW_KEY_G)
        // The controller's CTRL, unbound by default -- see the class note. Held with another key, never alone.
        replay = bind("replay", GLFW.GLFW_KEY_UNKNOWN)

        // Vanilla suppression has to run BEFORE Minecraft.handleKeybinds, which END_CLIENT_TICK is far too late
        // for -- by then the colliding action has already happened.
        ClientTickEvents.START_CLIENT_TICK.register { client ->
            // Ahead of the entity tick as well, where VS2's seat reads its cruise key.
            HelmShift.guardCruise(client)
            suppressVanillaCollisions(client)
        }
        ClientTickEvents.END_CLIENT_TICK.register { client -> tick(client) }
        // SHIFT's state at a helm is the client's, not the world's: left behind, it stood a player who rejoined
        // seated up unasked (12-08 review).
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> HelmShift.reset() }
    }

    /**
     * Swallow the clicks of any VANILLA binding that shares a key with one of ours, while sneak is held.
     *
     * The case that showed up was SHIFT+P, back when it played routes: `P` is vanilla's Social Interactions key,
     * and vanilla does not care that sneak is down, so playing a route also fired it -- "Social interactions are
     * only available in Multiplayer worlds" in singleplayer, and the actual screen opening in multiplayer.
     *
     * Done by scanning for collisions rather than hard-coding any one binding, so it keeps holding after a
     * rebind in either direction: rebind ours off a vanilla key and that key works normally again with sneak
     * held; rebind ours onto some other occupied key and that one is covered too.
     *
     * Only CLICKS are drained. Movement and other held keys read `isDown`, which is untouched.
     */
    private fun suppressVanillaCollisions(client: Minecraft) {
        if (client.player == null) return
        // (0.1.4) A player manning a cannon has the gun's controls instead; CannonClient silences the rest.
        if (CannonClient.manning(client)) return

        // A controller mod's D-pad actions are NATIVE -- chat on up, a radial on right -- not keybinds,
        // so no click drain can reach them, and each opens a SCREEN over the very combo being pressed:
        // the layer below goes quiet the moment any screen is up, so crouch+D-Up became "chat opens,
        // follow dies". Close what the pad's own press opened (vanilla chat or anything of the
        // controller mod's) and carry on with the tick. The few-tick grace catches taps, whose screens
        // arrive after the button is already back up -- and the pad reads below consume LATCHED presses,
        // so a press that spent a few frames hidden under such a screen still lands when it clears.
        if (padGuard > 0) padGuard--
        if (ShipGamepad.dpadUp() || ShipGamepad.dpadDown() ||
            ShipGamepad.dpadLeft() || ShipGamepad.dpadRight()
        ) {
            padGuard = 5
        }
        val screen = client.screen
        if (screen != null) {
            if (padGuard > 0 && sneakHeld(client) &&
                (screen is ChatScreen || screen.javaClass.name.startsWith("dev.isxander"))
            ) {
                client.setScreen(null)
            }
            if (client.screen != null) return
        }
        if (!sneakHeld(client)) return

        for (mapping in client.options.keyMappings) {
            if (mapping === record || mapping === show || mapping === follow || mapping === crew ||
                mapping === broadside || mapping === replay
            ) continue
            // An unbound mapping can never be pressed, but it WOULD `same` every other unbound one -- and
            // `replay` ships unbound -- so skip them before the scan rather than trusting the match.
            if (mapping.isUnbound) continue
            // `same` compares the bound key, so this re-evaluates after any rebind with no state to keep.
            if (ours.none { mapping.same(it) }) continue
            while (mapping.consumeClick()) Unit
        }

        // The crouch layer, for controllers. A pad button often carries a vanilla action of its own -- D-pad
        // Left ships meaning Pick Block -- and a controller mod pressing both halves of a double-bound button
        // on one physical press is invisible to the key scan above, because the two are bound to different
        // KEYS. So while crouching, a press that reaches one of our bindings claims the WHOLE button: the ship
        // action is consumed here at the head of the tick (parked in a pending flag for `tick` to act on), and
        // every other click still queued this tick -- vanilla's or another mod's -- is taken to be the other
        // half of that button and drained before handleKeybinds can fire it. Crouching is what arms the layer,
        // which is exactly the chord it has always meant: crouch says "the next press is for the ship".
        //
        // The D-pad half reads the hardware itself (ShipGamepad) rather than any keybind, so it works
        // whether or not a controller mod deigns to deliver emulated presses: crouched and on foot, D-Left
        // signs on the crew, D-Up follows the ship you're looking at, D-Right brings up the Routes wheel (on a
        // ship, (0.1.4) the ship's orders), D-Down orders the broadside. Standing only --
        // while mounted the wheel owns the D-pad (zoom and altitude, handled VS2-side), and a seated player
        // cannot crouch anyway. The keybind route feeds the same pending flags, so a press that arrives by
        // BOTH routes (pad read + a delivered keybind) is still exactly one action.
        if (client.player?.vehicle == null) {
            // Consume-latched reads, not edges: a press whose edge tick was spent hidden under the
            // controller mod's popup is still here to be taken once the popup is gone.
            // D-Left is the pad's crew-all: it hires the whole deck, and still toggles one villager or opens
            // one wheel's articles when the crosshair is on either. See ACTION_CREW_ALL.
            if (ShipGamepad.consumeLeftPress()) pendingCrewAll = true
            if (ShipGamepad.consumeUpPress()) pendingFollow = true
            // (0.1.4) On a ship, D-Right is the ship's orders. With Controlify its own binding owns that press (read
            // in `tick`), so the raw one is dropped there rather than open the wheel twice. Ashore: the Routes wheel.
            if (ShipGamepad.consumeRightPress()) {
                if (!onShip(client)) {
                    pendingRoutes = true
                } else if (PadBridge.backend === RawPadBackend) {
                    pendingMaster = true
                }
            }
            if (ShipGamepad.consumeDownPress()) pendingBroadside = true
        }
        while (follow.consumeClick()) pendingFollow = true
        while (crew.consumeClick()) claimCrew(client)
        while (show.consumeClick()) pendingShow = true
        while (record.consumeClick()) claimRoutes(client)
        // A wheel or route key landing a tick after SHIFT was let go of at a helm (a rolled chord) is claimed here
        // through lettingGo, but marked the hold only at the tail, by when the filter had already stood the pilot
        // up: the wheel opened with them on deck. Marked here, the filter later this tick sees it (12-08 review).
        // A binding that lost its key to another gets no click, so its press is read off the key's edge here as
        // well, or the chord was a plain dismount.
        if (HelmShift.lettingGo()) {
            if (keyPressed(client, follow)) pendingFollow = true
            if (keyPressed(client, crew)) claimCrew(client)
            if (keyPressed(client, show)) pendingShow = true
            if (keyPressed(client, record)) claimRoutes(client)
            if (pendingFollow || pendingCrew || pendingCrewAll || pendingShow || pendingRoutes || pendingRecord) {
                HelmShift.chord()
            }
        }
        val claimed = pendingFollow || pendingCrew || pendingCrewAll || pendingShow || pendingBroadside ||
            pendingRoutes || pendingRecord || pendingMaster
        if (!claimed) return
        for (mapping in client.options.keyMappings) {
            if (ours.any { it === mapping }) continue
            while (mapping.consumeClick()) Unit
        }
    }

    /**
     * Ship actions claimed at the head of the tick by the crouch layer, acted on at the tail. Flags rather
     * than acting immediately, so both routes into an action -- the layer and the plain end-of-tick read --
     * land in one place, in the same order, once.
     */
    private var pendingFollow = false
    private var pendingCrew = false
    private var pendingCrewAll = false
    private var pendingShow = false
    private var pendingBroadside = false
    private var pendingRoutes = false
    private var pendingRecord = false

    /** (0.1.4) The pad's crouch + D-Right on a ship: the ship's orders wheel. */
    private var pendingMaster = false

    /**
     * Take one press of the crew key, deciding there and then which of the two crew actions it was.
     *
     * CTRL is read as the press is CONSUMED: a single click has no duration, so the moment it is taken is the
     * only moment there is, and holding CTRL+Sneak and tapping C reads exactly as the player meant it.
     */
    private fun claimCrew(client: Minecraft) {
        if (isControlDown(client)) pendingCrewAll = true else pendingCrew = true
    }

    /** One press of the routes key, read the way [claimCrew] reads C: with CTRL it records, without it the wheel. */
    private fun claimRoutes(client: Minecraft) {
        if (isControlDown(client)) pendingRecord = true else pendingRoutes = true
    }

    /** Ticks since the D-pad was last held -- the window in which a popup appearing is the pad's own echo. */
    private var padGuard = 0

    private val ours: List<KeyMapping> by lazy { listOf(record, show, follow, crew, broadside, replay) }

    /**
     * Whether sneak is held, by any device. The binding is what a keyboard physically holds; the shift flag
     * is what most input paths set; the crouch POSE is the one read that is true whenever the player is
     * visibly crouched, however a controller mod chose to express it -- toggle-sneak included, where no
     * input is held and (depending on the mod) no flag may be either.
     */
    private fun sneakHeld(client: Minecraft): Boolean {
        // A helm's dismount pulse (HelmShift) is SHIFT reported for a pilot on the way out, not held, so no key
        // pressed during it is a chord; and SHIFT let go of at a helm on the tick a wheel key landed still is one (a
        // rolled chord). Both from the 12-08 review.
        if (HelmShift.pulsing()) return client.options.keyShift.isDown
        return client.options.keyShift.isDown || HelmShift.lettingGo() ||
            client.player?.isShiftKeyDown == true || client.player?.isCrouching == true
    }

    /**
     * (0.1.4) Whether the pad's crouch layer is armed on a ship: nothing on screen, on foot (not seated), not manning a
     * gun, crouched ([sneakHeld], toggle-sneak included), and standing on a ship's deck. Controlify's Ship orders
     * binding is live only while this holds (ArmadaPadBindings.CROUCH_ON_SHIP, asked once a tick).
     */
    @JvmStatic
    fun padOrdersLive(client: Minecraft): Boolean {
        val player = client.player ?: return false
        if (client.screen != null || player.vehicle != null || CannonClient.manning(client)) return false
        return sneakHeld(client) && onShip(client)
    }

    /** Standing on a ship's deck, by VS2's own record of the deck underfoot (it lapses about a second after stepping off). */
    private fun onShip(client: Minecraft): Boolean {
        val player: LocalPlayer = client.player ?: return false
        return (player as? IEntityDraggingInformationProvider)?.draggingInformation?.isEntityBeingDraggedByAShip() == true
    }

    // 1.21.1: a key category is a plain translation-key STRING (the modern branch registers a Category object).
    private val category: String = "key.categories.${EurekaMod.MOD_ID}.paths"

    private fun bind(name: String, key: Int): KeyMapping = KeyBindingHelper.registerKeyBinding(
        KeyMapping("key.vs_eureka.path_$name", key, category)
    )

    private fun tick(client: Minecraft) {
        ticks++
        // Route ids are per dimension, so the list's pick and the lines shown or hidden belong to the level
        // they were chosen in: another dimension, or another world, starts clean.
        if (client.level !== lastLevel) {
            lastLevel = client.level
            ClientPathState.forgetPicks()
        }
        if (client.player == null || client.screen != null) {
            screenWasUp = true
            reset()
            return
        }
        // (0.1.4) Manning a cannon, the route, follow, crew and broadside keys stand down: F, Q, E and the rest are
        // the gun's (CannonClient). A key still down when the player gets up is not a fresh press.
        if (CannonClient.manning(client)) {
            screenWasUp = true
            reset()
            return
        }
        // A key still down as a screen closes was pressed for that screen (the R or G that closed a wheel), so
        // it is taken as already seen: read as a fresh press, it opened the wheel again or fired a broadside.
        if (screenWasUp) {
            screenWasUp = false
            refreshKeyLatch(client)
        }
        // (0.1.4) Controlify's Ship orders press (crouch + D-Right on a ship), read at the tail of the tick, after
        // Controlify polled the pad at its head. Its context is the crouch on a ship itself, so no gate is needed here.
        // Without Controlify the raw backend answers false: the raw D-pad press above opens the ship's orders instead.
        if (PadBridge.backend.shipOrders()) pendingMaster = true

        // The one binding polled before the sneak gate, because it must NOT have sneak on it: a broadside is
        // ordered from the wheel, mid-turn, by the person doing the steering, with one key. Read here, ahead of
        // the early return below, so it works seated as well as standing.
        //
        // Firing at nothing is harmless: the server refuses unless the player is aboard a ship with guns and
        // gunners, so a stray press ashore costs a line of text at worst.
        // Both halves are read EVERY tick, never short-circuited: keyPressed is an edge detector that
        // remembers last tick.s key state, so skipping it on the tick consumeClick answers leaves that
        // memory stale and it reports a second edge on the NEXT tick. That put two broadside orders on
        // the wire for one press of G -- one tick apart, too fast to be a human double-tap -- and the
        // duplicate volley then leapfrogged the real one, refusing on every gun it had already fired.
        val broadsideClicked = broadside.consumeClick()
        val broadsideEdge = keyPressed(client, broadside)
        if (broadsideClicked || broadsideEdge) {
            // SHIFT+G is the guns' wheel. G alone is whatever the standing order makes it (GunOrders).
            if (sneakHeld(client)) openRadial(RadialMenus.FIRE) else gunPress()
        }
        gunHold()

        // Every path hotkey is a SHIFT combination, so nothing here can fire during ordinary play -- unless
        // this client has said so: a controller profile turns hotkeysNeedSneak off and binds the actions to
        // buttons of their own, where the chord was the only thing the gate was buying.
        val sneaking = sneakHeld(client) || !EurekaConfig.CLIENT.hotkeysNeedSneak

        // Claims made by the crouch layer at the head of the tick land regardless of whether sneak survived
        // to the tail -- letting go of crouch a fraction after the button is an ordinary way to end a chord,
        // and a claim already SPENT the press, so dropping it here would eat the input outright.
        // A press arriving here rather than through the layer joins the same flags, so both routes are folded
        // in one place below and an action can never be counted twice.
        if (sneaking) {
            // Read both halves every tick -- see the broadside note above; short-circuiting the edge
            // detector makes these fire twice for one press, which on a toggle reads as doing nothing.
            val followClicked = follow.consumeClick()
            val followEdge = keyPressed(client, follow)
            if (followClicked || followEdge) pendingFollow = true
            val crewClicked = crew.consumeClick()
            val crewEdge = keyPressed(client, crew)
            if (crewClicked || crewEdge) claimCrew(client)
            val showClicked = show.consumeClick()
            val showEdge = keyPressed(client, show)
            if (showClicked || showEdge) pendingShow = true
            val routesClicked = record.consumeClick()
            val routesEdge = keyPressed(client, record)
            if (routesClicked || routesEdge) claimRoutes(client)
        } else if (!pendingFollow && !pendingCrew && !pendingCrewAll && !pendingShow && !pendingBroadside &&
            !pendingRoutes && !pendingRecord && !pendingMaster
        ) {
            drainClicks(show, follow, crew, record)
            // Pressed without sneak, so not ours; taken as seen, so sneaking afterwards is not a press of them.
            refreshKeyLatch(client)
            return
        }

        val doFollow = pendingFollow
        val doCrew = pendingCrew
        val doCrewAll = pendingCrewAll
        val doShow = pendingShow
        val doBroadside = pendingBroadside
        val doRoutes = pendingRoutes
        val doRecord = pendingRecord
        val doMaster = pendingMaster
        pendingFollow = false
        pendingCrew = false
        pendingCrewAll = false
        pendingShow = false
        pendingBroadside = false
        pendingRoutes = false
        pendingRecord = false
        pendingMaster = false

        // Single presses, not holds: each needs the crosshair on a target, and asking someone to hold a key
        // steady on a ship that is moving relative to them would be the fiddliest part of the whole feature.
        // Each is also self-undoing -- following the ship you already chase breaks off, signing on someone is
        // undone by pressing it at them again -- so a misfire costs one more press, not a different key. The
        // server decides what a crew press meant ("recruit" or "show me the roster"): it is the only side that
        // can see what the crosshair is on.
        // SHIFT+F and SHIFT+C bring up their wheels. The server answers with what the crosshair was on, and the
        // wheel opens on that answer (RadialScreen).
        if (doFollow) openRadial(RadialMenus.FOLLOW)
        if (doCrew) openRadial(RadialMenus.CREW)
        // CTRL held, or the pad's D-Left: sign on everyone the ship is carrying. Still the individual toggle
        // when the crosshair is on a villager -- the server decides, as it does for the plain crew key.
        if (doCrewAll) {
            HelmShift.chord()
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_CREW_ALL)
        }
        if (doShow) toggleShowAll(client)
        // SHIFT+R, or the pad's crouch + D-Right ashore: the Routes wheel. With CTRL, a recording without one.
        if (doRoutes) openRadial(RadialMenus.ROUTES)
        // (0.1.4) The pad's crouch + D-Right on a ship: the ship's orders, the wheel of the four wheels.
        if (doMaster) openRadial(RadialMenus.MASTER)
        if (doRecord) {
            HelmShift.chord()
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_RECORD_TOGGLE)
        }
        // The pad's broadside, claimed under crouch on deck: the same order the G key gives, and the server
        // applies the same refusals (aboard, guns, gunners).
        if (doBroadside) gunPress()
    }

    /**
     * Whether the CTRL modifier is held: either CTRL key, or the bindable [replay] stand-in for pads.
     *
     * CTRL is read from the window rather than through a [KeyMapping], because vanilla has no binding for it,
     * and not through `Screen.hasControlDown` because 1.21.11 removed that alongside `hasShiftDown` (see
     * `PATH_RECORDING_NOTES.md`). `InputConstants.isKeyDown` is what those helpers called anyway -- and it is
     * also why CTRL alone could never serve a controller, which no window scan can see.
     */

    /** Physical state of the keys behind [ours], remembered so a press can be told from a hold. */
    private val keyWasDown = HashMap<String, Boolean>()

    /**
     * Whether this binding's key is physically down, read from the window rather than from the KeyMapping.
     *
     * Minecraft keeps exactly ONE KeyMapping per key: the lookup it dispatches presses through is rebuilt by
     * iterating a hash map, so when two bindings share a key the winner is decided by hash order and the
     * loser never sees the key at all -- no press, no click, no isDown, and nothing to log. On this instance
     * vanilla won both Play (shared with Social Interactions) and Follow (shared with Swap Offhand), so those
     * two hotkeys were silently dead, while Record -- which shares R with Iris's reload and happened to win --
     * worked perfectly. That draw differs per instance and per version, which is exactly why the same code
     * behaves differently on 1.21.11.
     *
     * Reading the hardware makes our side of the chord independent of that draw. The conflicting binding is
     * still drained by suppressVanillaCollisions while crouching, so the vanilla action it would otherwise
     * have run does not also fire -- and outside the chord, that binding keeps working normally.
     *
     * Mouse buttons and unbound mappings have no key to scan and fall back to the mapping itself.
     */
    private fun keyHeld(client: Minecraft, mapping: KeyMapping): Boolean {
        if (mapping.isDown) return true
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        if (key.type != InputConstants.Type.KEYSYM || key.value == InputConstants.UNKNOWN.value) return false
        return InputConstants.isKeyDown(client.window.window, key.value)
    }

    /**
     * True on the tick this binding's key goes down, whichever route it arrived by.
     *
     * Edge-triggered off [keyHeld] and latched per mapping, so several call sites may poll the same binding
     * in one tick and the press still counts exactly once.
     */
    private fun keyPressed(client: Minecraft, mapping: KeyMapping): Boolean {
        val now = keyHeld(client, mapping)
        val was = keyWasDown.put(mapping.name, now) ?: false
        return now && !was
    }

    /** Whether a screen was up last tick; see the latch refresh at the top of [tick]. */
    private var screenWasUp = false

    /** Take the keys [keyPressed] watches as they are now, so only a later press of one counts as a press. */
    private fun refreshKeyLatch(client: Minecraft) {
        for (mapping in listOf(record, show, follow, crew, broadside)) {
            keyWasDown[mapping.name] = keyHeld(client, mapping)
        }
    }

    private fun isControlDown(client: Minecraft): Boolean =
        replay.isDown ||
            InputConstants.isKeyDown(client.window.window, GLFW.GLFW_KEY_LEFT_CONTROL) ||
            InputConstants.isKeyDown(client.window.window, GLFW.GLFW_KEY_RIGHT_CONTROL)

    private fun reset() {
        gunHeldTicks = -1
        pendingFollow = false
        pendingCrew = false
        pendingCrewAll = false
        pendingShow = false
        pendingRoutes = false
        pendingRecord = false
        pendingMaster = false
    }

    /**
     * SHIFT+H, which means one of two things depending on where you are standing.
     *
     * Aboard a ship that is flying a route, it toggles THAT route's line -- because the one place a route line
     * is least wanted is out the window of the ship following it.
     *
     * Anywhere else -- ashore, or on a ship with no route of its own -- it is all of them at once.
     *
     * The global half asks what is actually ON SCREEN rather than what some flag says, and that is the whole
     * fix rather than a nicety. A route being flown draws for a reason of its own, so a key that merely flipped
     * `showAll` could ADD lines when pressed to hide them, and could never clear a route anyone was flying --
     * which left walking to each ship in turn as the only way to get a clear view.
     */
    private fun toggleShowAll(client: Minecraft) {
        HelmShift.chord()
        val local = ClientPathState.localRouteId
        if (local != 0L) {
            val shown = ClientPathState.toggleVisible(local)
            val name = ClientPathState.routes[local]?.name ?: "this route"
            // Just the route name: hiding a line obviously doesn't stop the ship flying it, and saying so every
            // time was noise.
            PathHud.add(
                Component.literal(if (shown) "Showing '$name'" else "Hid '$name'"),
                SHOW_ARGB, PathMessages.Topic.ROUTES_VISIBILITY
            )
            return
        }

        val hiding = ClientPathState.anyVisible()
        if (hiding) {
            ClientPathState.hideEverything()
        } else {
            ClientPathState.showEverything()
            // Pull the current set in case a route was recorded while we weren't looking.
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_REQUEST_ROUTES)
        }

        // Written back as it always was -- though note nothing reads showAllPaths at client init, so today this
        // records the intent rather than surviving a restart. Which routes are HIDDEN deliberately never
        // persists: hiding is a "not right now" gesture, not a property of the route.
        EurekaConfig.CLIENT.showAllPaths = ClientPathState.showAll
        EurekaConfigLoader.save()

        PathHud.add(
            Component.literal(
                if (hiding) "All routes hidden" else "Showing ${ClientPathState.routes.size} route(s)"
            ),
            SHOW_ARGB, PathMessages.Topic.ROUTES_VISIBILITY
        )
    }

    private const val SHOW_ARGB = 0xFF9BE38A.toInt()

    /**
     * Ask the server for a wheel. It answers with what the wheel offers, and RadialScreen opens on that. The
     * Routes wheel also says which route the Routes List picked, so its Playback and Follow fly that one; so does
     * (0.1.4) the ship's orders, for the Routes wheel opened from it.
     */
    private fun openRadial(kind: Int) {
        HelmShift.chord()
        val route = if (kind == RadialMenus.ROUTES || kind == RadialMenus.MASTER) ClientPathState.preferredRouteId else 0L
        PathNetworkingFabric.sendRadialOpen(kind, route)
    }

    /** Client ticks, for telling a double press of G from two presses. */
    private var ticks = 0L

    /** The level the route picks belong to; see the top of [tick]. */
    private var lastLevel: Level? = null
    private var lastGunPress = -100L

    /** Ticks G has been held since it was pressed, or -1 when it isn't. */
    private var gunHeldTicks = -1

    /** Two presses of G inside this many ticks cease fire. */
    private const val DOUBLE_TAP_TICKS = 7

    /** G: the server reads the standing order -- fire on the mark, hold Fire at Will, or say it has ceased. */
    private fun gunPress() {
        if (ticks - lastGunPress <= DOUBLE_TAP_TICKS) {
            lastGunPress = -100L
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_CEASE_FIRE)
        } else {
            lastGunPress = ticks
            PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_BROADSIDE)
        }
        gunHeldTicks = 0
    }

    /** G held down: every few ticks, Fire at Will's guns are told to keep holding. */
    private fun gunHold() {
        if (gunHeldTicks < 0) return
        if (!broadside.isDown) {
            gunHeldTicks = -1
            return
        }
        if (++gunHeldTicks % 4 == 0) PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_GUNS_HOLD)
    }

    /** The keyboard key a wheel was opened with, or -1 when its binding is not a keyboard key. */
    fun keyCodeFor(kind: Int): Int {
        val mapping = when (kind) {
            RadialMenus.FOLLOW -> follow
            RadialMenus.FIRE -> broadside
            RadialMenus.CREW -> crew
            RadialMenus.ROUTES -> record
            else -> return -1
        }
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        return if (key.type == InputConstants.Type.KEYSYM) key.value else -1
    }

    /** Swallow presses that happened without shift so they can't fire later when shift goes down. */
    private fun drainClicks(vararg mappings: KeyMapping) {
        for (mapping in mappings) while (mapping.consumeClick()) Unit
    }

}
