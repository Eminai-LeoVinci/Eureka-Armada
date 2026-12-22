package org.valkyrienskies.eureka.fabric.client

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.Options
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.lwjgl.glfw.GLFW
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.cannon.CannonFire
import org.valkyrienskies.eureka.cannon.CannonMounts
import org.valkyrienskies.eureka.cannon.CannonSeat
import org.valkyrienskies.eureka.fabric.CannonNetworkingFabric
import org.valkyrienskies.eureka.fabric.client.pad.GunPad
import org.valkyrienskies.eureka.fabric.client.pad.PadBridge
import org.valkyrienskies.eureka.item.Cannonball
import org.valkyrienskies.eureka.item.CannonCharge
import org.valkyrienskies.eureka.item.RoundEnchants
import org.valkyrienskies.mod.client.ShipCameraZoom
import org.valkyrienskies.mod.client.ShipGamepad
import org.valkyrienskies.mod.client.ShipMountPerspective
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * (0.1.4) The gunner's side of manning a cannon ([CannonMounts]): the controls, and the HUD line.
 *
 * While the player sits at a gun vanilla's keys are inert -- inventory, drop, swap hands, the hotbar keys and wheel, the
 * player list, attack and use -- and so are Armada's and VS2's, and anything bound to one of the gun's keys. Other
 * mods' keys keep working. The gun's own controls take over:
 *  - Fire (F): fire the gun. No flint and steel needed; a right-click with flint and steel in hand strikes it too.
 *  - Traverse left / right (Q / E): swing the whole gun 5 degrees a press, up to 45 each way. Holding the key does nothing
 *    more: only a press moves her ([pressed]).
 *  - Scroll wheel: lay the barrel a step up or down (see MixinMouseHandlerCannon).
 *  - Charge 1x / 2x / 3x (1, 2, 3, and the numpad's 1, 2, 3): the powder charge.
 *  - Ammo (A): the ammo menu ([CannonAmmoScreen]).
 *  - Restock (R): fill every powder well and the shot slot (CannonMounts.restock).
 *  - SHIFT, let go: stand up, as at a helm (HelmShift).
 *
 * (0.1.4) Not manning a gun, SHIFT + scroll while looking at one lays it a step a notch all the same ([layTarget],
 * [onLayScroll]), for a gun a crew works or one ashore; the server checks reach and the rest (CannonMounts.layAt).
 *
 * The bindings are real ones, in their own "Eureka Cannon" group in Controls, so each can be rebound. On 1.21.11 a key
 * presses every binding on it, so these are kept out of that map (MixinKeyMappingCannonYield) and read from the window
 * instead: F, Q, E, A and 1-3 stay vanilla's everywhere but at a gun.
 *
 * (0.1.4) On a controller, through Controlify (PadBridge; the bindings sit in Controlify's own binding screen under
 * the same "Eureka Cannon" group, compat/controlify/ArmadaPadBindings):
 *  - RT (ZR): fire. LB / RB (L / R), and D-pad Left / Right: swing 5 degrees left / right, a press at a time.
 *  - D-pad Up / Down: lay the barrel a 5-degree step, repeating while held. The left stick lays it too, faster the
 *    further it is pushed; it must come back to rest once after mounting (or a menu) before it lays.
 *  - LT (ZL): the ammo menu, which LT closes again. Restock and Next charge: unbound, for the player to place.
 *    The menu itself is walked with the D-pad or the left stick and picked with Controlify's select or RT
 *    ([CannonAmmoScreen]); its highlight carries over a Restock refresh ([onAmmo]).
 *  - Crouch: stand up. Controlify's own actions on those buttons do nothing at the gun (GunSilence).
 * Without Controlify, a pad GLFW can see swings and lays the gun on the bumpers and the D-pad (VS2's ShipGamepad).
 * Either way the raw D-pad presses VS2 latches are dropped every tick at the gun, so one made laying the gun cannot
 * fire a crouch + D-pad action (PathKeybinds) the moment the player stands up.
 *
 * Whether the player is manning a gun is the server's word ([onView]): the seat they ride, by entity id.
 */
@Environment(EnvType.CLIENT)
object CannonClient {

    private val CATEGORY_ID: Identifier = Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "cannon")

    /** 1.21.11: KeyMapping's 3rd arg is a Category keyed by Identifier, registered once (lang: key.category.*). */
    private val category: KeyMapping.Category by lazy { KeyMapping.Category.register(CATEGORY_ID) }

    /** Every cannon binding's id starts with this, which is how the key-map mixin knows them. */
    const val ID_PREFIX = "key.vs_eureka.cannon_"

    private lateinit var fire: KeyMapping
    private lateinit var left: KeyMapping
    private lateinit var right: KeyMapping
    private lateinit var ammo: KeyMapping
    private lateinit var restock: KeyMapping
    private lateinit var charges: Array<KeyMapping>

    /** The numpad's 1, 2 and 3, which set the charge as well as the bindings do. */
    private val NUMPAD = intArrayOf(GLFW.GLFW_KEY_KP_1, GLFW.GLFW_KEY_KP_2, GLFW.GLFW_KEY_KP_3)

    /** What the server last said about the gun being manned, and the client tick it arrived on. */
    @Volatile
    private var view: CannonMounts.View? = null
    private var viewTick = 0L

    /** Keys down at the end of the last tick, for down edges. */
    private val wasDown = HashSet<Int>()

    /** Whether the player was manning a gun last tick: the first tick at a gun reads no key as a fresh press. */
    private var wasManning = false

    /** A screen was up last tick: the first tick after it closes reads no key as a fresh press either. */
    private var screenWasUp = false

    /** Use-key clicks drained while manning since the last tick: with flint and steel in hand, each tick's strike fires. */
    private var strikes = 0

    /**
     * Keys and mouse buttons pressed while manning since the last tick, as the events came in: a tap made and let go
     * between two ticks is never down when the tick looks, and would be lost to the edge test alone.
     */
    private val pressedSince = HashSet<Int>()

    /**
     * A key went down while the debug modifier (F3 unless rebound) was held since the last tick: a debug chord, which
     * works nothing at the gun.
     */
    private var debugChord = false

    /** An ammo menu was asked for with the Ammo key and has not come yet: only that one may open the menu. */
    private var ammoMenuPending = false

    /** Part of a scroll notch, from a trackpad or a smooth wheel, carried to the next event. */
    private var scrollCarry = 0.0

    /** (0.1.4) The same for SHIFT + scroll at a gun not manned, and the gun it was gathered for. */
    private var layCarry = 0.0
    private var layCarryAt: BlockPos? = null

    /** (0.1.4) The pad's D-pad lay being held for its repeat (+1 up, -1 down, 0 none), and for how many ticks. */
    private var padLayDir = 0
    private var padLayTicks = 0

    /** (0.1.4) The left stick has been at rest since mounting (or since a menu): only then does it lay the gun. */
    private var padStickArmed = false

    /** (0.1.4) The way the stick is laying the gun (+1, -1, 0), and the ticks to its next step. */
    private var padStickDir = 0
    private var padStickWait = 0

    fun register() {
        fire = bind("fire", GLFW.GLFW_KEY_F)
        left = bind("left", GLFW.GLFW_KEY_Q)
        right = bind("right", GLFW.GLFW_KEY_E)
        ammo = bind("ammo", GLFW.GLFW_KEY_A)
        restock = bind("restock", GLFW.GLFW_KEY_R)
        charges = arrayOf(bind("charge_1", GLFW.GLFW_KEY_1), bind("charge_2", GLFW.GLFW_KEY_2), bind("charge_3", GLFW.GLFW_KEY_3))
        CannonKeyYield.yieldNow()
        // At the head of the tick, ahead of vanilla's handleKeybinds, which is where a click would otherwise land.
        ClientTickEvents.START_CLIENT_TICK.register { client -> silenceVanilla(client) }
        ClientTickEvents.END_CLIENT_TICK.register { client -> tick(client) }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> forget() }
    }

    private fun bind(name: String, key: Int): KeyMapping =
        KeyBindingHelper.registerKeyBinding(KeyMapping(ID_PREFIX + name, key, category))

    /** The server's word on the gun this player mans, or null: they are not manning one. */
    fun onView(newView: CannonMounts.View?) {
        view = newView
        viewTick = Minecraft.getInstance().level?.gameTime ?: 0L
    }

    /**
     * The ammo menu arrived: open it, if the player is still at the gun with nothing else on screen -- or, with the menu
     * already up (a Restock from it), show it afresh.
     */
    fun onAmmo(menu: CannonMounts.AmmoMenu) {
        val client = Minecraft.getInstance()
        val asked = ammoMenuPending
        ammoMenuPending = false
        if (!manning(client)) return
        val screen = client.screen
        // A refresh (Restock from the menu) only ever replaces the menu that is up: one that comes after it closed is old.
        // (0.1.4) The pad's highlight carries over to the menu that replaces it.
        if (screen is CannonAmmoScreen || (asked && screen == null)) {
            client.setScreen(CannonAmmoScreen(menu, (screen as? CannonAmmoScreen)?.padFocus()))
        }
    }

    /** Is the player manning a gun right now -- riding the seat the server put them in? */
    fun manning(client: Minecraft): Boolean {
        val seat = client.player?.vehicle as? ShipMountingEntity ?: return false
        return manning(seat)
    }

    /** Is [seat] the one the server says this player mans a gun from? */
    fun manning(seat: ShipMountingEntity): Boolean {
        val v = view ?: return false
        return v.seatId == seat.id
    }

    /** The key or mouse button the Ammo binding is on, for the menu to close on. */
    fun ammoKey(): InputConstants.Key = KeyBindingHelper.getBoundKeyOf(ammo)

    /** The key or mouse button the Restock binding is on, and its name, for the ammo menu. */
    fun restockKey(): InputConstants.Key = KeyBindingHelper.getBoundKeyOf(restock)
    fun restockKeyName(): Component = restock.translatedKeyMessage

    /** The charge (1 to 3) a key or mouse button sets, by its binding or the numpad, or 0. */
    fun chargeFor(key: InputConstants.Key): Int {
        for (i in charges.indices) {
            if (KeyBindingHelper.getBoundKeyOf(charges[i]) == key) return i + 1
            if (key.type == InputConstants.Type.KEYSYM && key.value == NUMPAD[i]) return i + 1
        }
        return 0
    }

    /** A key went down (MixinKeyboardHandlerCannon): noted for the next tick while manning with nothing on screen. */
    fun noteKeyPress(key: Int) {
        val client = Minecraft.getInstance()
        if (key < 0 || client.screen != null || !manning(client)) return
        // Part of a debug chord (F3+A, F3+Q...): the debug key's, never the gun's, even if the modifier is let go before
        // the tick. On 1.21.11 the modifier is a binding that can be moved off F3, so it is read from the binding.
        if (debugModifierDown(client)) {
            val modifier = KeyBindingHelper.getBoundKeyOf(client.options.keyDebugModifier)
            if (!(modifier.type == InputConstants.Type.KEYSYM && modifier.value == key)) debugChord = true
            return
        }
        pressedSince.add(key)
    }

    /** A mouse button went down (MixinMouseHandlerCannon), likewise. */
    fun noteMousePress(button: Int) {
        val client = Minecraft.getInstance()
        if (button >= 0 && client.screen == null && manning(client)) pressedSince.add(MOUSE_CODE_BASE + button)
    }

    /** The key that sets charge [measures] (1 to 3), by name, for the ammo menu's hints. */
    fun chargeKey(measures: Int): Component =
        charges.getOrNull(measures - 1)?.translatedKeyMessage ?: Component.literal(measures.toString())

    /**
     * A scroll of [amount] notches (positive up) while manning: lay the barrel. True when it was taken, so the hotbar
     * does not also turn. VS2's ship-camera zoom keeps the wheel while that view is up.
     */
    fun onScroll(amount: Double): Boolean {
        if (!wheelIsOurs()) return false
        scrollCarry += amount
        while (scrollCarry >= 1.0) {
            scrollCarry -= 1.0
            CannonNetworkingFabric.send(CannonNetworkingFabric.ELEVATE, 1)
        }
        while (scrollCarry <= -1.0) {
            scrollCarry += 1.0
            CannonNetworkingFabric.send(CannonNetworkingFabric.ELEVATE, -1)
        }
        return true
    }

    /**
     * Whether the scroll wheel belongs to the gun right now: manning, nothing on screen, and not VS2's ship-camera zoom.
     * All of it is then the gun's -- a sideways scroll included, which would otherwise still turn the hotbar.
     */
    fun wheelIsOurs(): Boolean {
        val client = Minecraft.getInstance()
        if (client.screen != null || !manning(client)) return false
        return !ShipCameraZoom.isShipCameraActive()
    }

    /**
     * (0.1.4) The gun SHIFT + scroll would lay without manning it: the block under the crosshair when it is a cannon
     * (either half), or null. Only with no screen up, standing (riding nothing, so SHIFT at a helm or a seat stays
     * VS2's and HelmShift's), not a spectator (whose wheel sets the flying speed), with the sneak key down (it respects
     * rebinding and toggle-sneak) and not in VS2's ship-camera zoom. Vanilla's crosshair pick already stops at reach,
     * and it sees blocks on ships, giving their shipyard position, which is what the server wants.
     */
    fun layTarget(): BlockPos? {
        val client = Minecraft.getInstance()
        if (client.screen != null) return null
        val player = client.player ?: return null
        if (player.isSpectator || player.vehicle != null) return null
        if (!client.options.keyShift.isDown || ShipCameraZoom.isShipCameraActive()) return null
        val hit = client.hitResult as? BlockHitResult ?: return null
        if (hit.type != HitResult.Type.BLOCK) return null
        val level = client.level ?: return null
        val pos = hit.blockPos
        return pos.takeIf { level.getBlockState(it).block is CannonBlock }
    }

    /**
     * (0.1.4) A SHIFT + scroll of [amount] notches (positive up) at the gun at [pos], not manned: one LAY_AT step a whole
     * notch, part-notches carried while the crosshair stays on the same block. The mixin cancels the scroll, so the
     * hotbar does not turn.
     */
    fun onLayScroll(pos: BlockPos, amount: Double) {
        if (layCarryAt != pos) {
            layCarry = 0.0
            layCarryAt = pos.immutable()
        }
        layCarry += amount
        while (layCarry >= 1.0) {
            layCarry -= 1.0
            CannonNetworkingFabric.sendLayAt(pos, 1)
        }
        while (layCarry <= -1.0) {
            layCarry += 1.0
            CannonNetworkingFabric.sendLayAt(pos, -1)
        }
    }

    /**
     * Manning a gun, the keys that would do something else are inert: their clicks drained and their held state dropped.
     * That is vanilla's own keys but the few a gunner still needs (SHIFT to stand up, chat and commands, screenshots,
     * fullscreen, the perspective key), Armada's and VS2's keys, and any other binding on one of the gun's keys -- on
     * 1.21.11 the key presses every binding on it but the gun's own (CannonKeyYield). Other mods' keys are left alone: a
     * zoom key still zooms. Escape is not a binding and is untouched; on 1.21.11 the F3 keys are bindings, in the Debug
     * group, and are skipped, so the debug combos on A and 1-3 still work. Use is drained into [strikes] rather than
     * reaching the game: a click there would open the chest beside the gun, or hop to the next one. Runs at the head of
     * every tick, and again straight after every key event (MixinKeyboardHandlerCannon), so a held key -- the player
     * list on TAB -- never shows.
     */
    fun silenceVanilla(client: Minecraft) {
        if (!manning(client) || client.screen != null) return
        val options = client.options
        while (options.keyUse.consumeClick()) strikes++
        options.keyUse.setDown(false)
        val kept = setOf(
            options.keyShift, options.keyChat, options.keyCommand, options.keyScreenshot,
            options.keyFullscreen, options.keyTogglePerspective
        )
        val vanilla = vanillaKeys(options)
        val gunKeys = gunKeys()
        for (mapping in options.keyMappings) {
            if (mapping in kept || mapping.name.startsWith(ID_PREFIX)) continue
            // 1.21.11: the F3 combos are bindings; KeyboardHandler works them off the key event, never a click.
            if (mapping.category == KeyMapping.Category.DEBUG) continue
            val ours = mapping in vanilla || mapping.name.startsWith("key.vs_eureka.") ||
                mapping.name.startsWith("key.valkyrienskies")
            if (!ours && KeyBindingHelper.getBoundKeyOf(mapping) !in gunKeys) continue
            while (mapping.consumeClick()) Unit
            mapping.setDown(false)
        }
    }

    /** Vanilla's own bindings, from the Options fields (keyMappings also holds every mod's). */
    private fun vanillaKeys(options: Options): Set<KeyMapping> {
        cachedVanilla?.let { if (cachedFor === options) return it }
        val set = HashSet<KeyMapping>()
        set += listOf(
            options.keyUp, options.keyLeft, options.keyDown, options.keyRight, options.keyJump, options.keyShift,
            options.keySprint, options.keyInventory, options.keySwapOffhand, options.keyDrop, options.keyUse,
            options.keyAttack, options.keyPickItem, options.keyChat, options.keyPlayerList, options.keyCommand,
            options.keySocialInteractions, options.keyScreenshot, options.keyTogglePerspective, options.keySmoothCamera,
            options.keyFullscreen, options.keySpectatorOutlines, options.keyAdvancements, options.keySaveHotbarActivator,
            options.keyLoadHotbarActivator,
            // 1.21.11's new vanilla keys that act on a click (Minecraft.handleKeybinds). F1 and the spectator shader
            // toggle are worked off the key event in KeyboardHandler, so a drained click would change nothing.
            options.keyQuickActions, options.keySpectatorHotbar
        )
        set += options.keyHotbarSlots
        cachedVanilla = set
        cachedFor = options
        return set
    }

    private var cachedVanilla: Set<KeyMapping>? = null
    private var cachedFor: Options? = null

    /** The keys the gun's controls are on right now, numpad 1-3 included. */
    private fun gunKeys(): Set<InputConstants.Key> {
        val keys = HashSet<InputConstants.Key>()
        for (mapping in listOf(fire, left, right, ammo, restock) + charges) keys += KeyBindingHelper.getBoundKeyOf(mapping)
        for (code in NUMPAD) keys += InputConstants.Type.KEYSYM.getOrCreate(code)
        keys -= InputConstants.UNKNOWN
        return keys
    }

    private fun tick(client: Minecraft) {
        val manningNow = manning(client)
        if (!manningNow) {
            // (0.1.4) Just stood up (mid-tick, perhaps): a D-pad press VS2 latched at the gun is dropped, not left for
            // the crouch + D-pad layer to fire on deck.
            if (wasManning) ShipGamepad.drainPresses()
            resetPad()
            wasManning = false
            screenWasUp = false
            strikes = 0
            pressedSince.clear()
            debugChord = false
            ammoMenuPending = false
            wasDown.clear()
            scrollCarry = 0.0
            // (0.1.4) SHIFT let go: a part-notch gathered at a gun is dropped (not every tick: a trackpad's scroll spans several).
            if (!client.options.keyShift.isDown) layCarry = 0.0
            // The seat is gone and the server has not said so yet (or never will, after a disconnect): forget it.
            if (view != null && client.player?.vehicle !is ShipMountingEntity) view = null
            return
        }
        feedHud(client)
        // (0.1.5) Ashore there is no ship to look at: VS2's F5 cycle is moved on past its ship view. Here, at the end of the
        // tick, because VS2 has by then noted the ship view and does not take this for a cycle of the player's own.
        if (CannonSeat.isShoreSeat(client.player?.vehicle) && ShipMountPerspective.isShipViewEngaged()) {
            ShipMountPerspective.cycleMounted(client)
        }
        // The first tick at the gun, a screen up or just closed (a key that closed the ammo menu or the chat is still down),
        // or the debug modifier held (F3 unless rebound; its combos are the debug keys): note what is down and act on
        // nothing, so only a press made at the gun works it.
        val debugHeld = debugModifierDown(client)
        val screenUp = client.screen != null
        if (!wasManning || screenUp || screenWasUp || debugHeld || debugChord) {
            wasManning = true
            screenWasUp = screenUp
            strikes = 0
            pressedSince.clear()
            debugChord = false
            // (0.1.4) The pad likewise: no repeat carries over, and the stick must come back to rest first.
            resetPad()
            ShipGamepad.drainPresses()
            remember(client)
            return
        }
        // A right-click with flint and steel in hand strikes the gun, as it would standing: once a tick at most.
        val struck = strikes > 0 && holdsIgniter(client)
        strikes = 0
        val keyFired = struck || pressed(client, fire)
        if (struck) CannonNetworkingFabric.send(CannonNetworkingFabric.FIRE, 1)
        else if (keyFired) CannonNetworkingFabric.send(CannonNetworkingFabric.FIRE)
        if (pressed(client, left)) CannonNetworkingFabric.send(CannonNetworkingFabric.TRAVERSE, -1)
        if (pressed(client, right)) CannonNetworkingFabric.send(CannonNetworkingFabric.TRAVERSE, 1)
        if (pressed(client, ammo)) {
            ammoMenuPending = true
            CannonNetworkingFabric.send(CannonNetworkingFabric.AMMO_MENU)
        }
        if (pressed(client, restock)) CannonNetworkingFabric.send(CannonNetworkingFabric.RESTOCK)
        for (i in charges.indices) {
            if (pressed(client, charges[i]) || pressedKey(client, NUMPAD[i])) {
                CannonNetworkingFabric.send(CannonNetworkingFabric.CHARGE, i + 1)
            }
        }
        // (0.1.4) The pad, through Controlify (or VS2's raw read without it).
        PadBridge.backend.gun()?.let { actOnPad(it, keyFired) }
        ShipGamepad.drainPresses()
        pressedSince.clear()
        remember(client)
    }

    /** (0.1.4) One tick of the gun's pad controls (see the class note). [keyFired]: a key fired this tick already. */
    private fun actOnPad(pad: GunPad, keyFired: Boolean) {
        if (pad.fire && !keyFired) CannonNetworkingFabric.send(CannonNetworkingFabric.FIRE)
        if (pad.swing != 0) CannonNetworkingFabric.send(CannonNetworkingFabric.TRAVERSE, pad.swing)
        layOnPad(pad)
        if (pad.ammo) {
            ammoMenuPending = true
            CannonNetworkingFabric.send(CannonNetworkingFabric.AMMO_MENU)
        }
        if (pad.restock) CannonNetworkingFabric.send(CannonNetworkingFabric.RESTOCK)
        if (pad.chargeNext) view?.let { CannonNetworkingFabric.send(CannonNetworkingFabric.CHARGE, it.charge % 3 + 1) }
    }

    /**
     * (0.1.4) Laying the barrel from the pad. The D-pad steps once a press and, held, again after [PAD_REPEAT_DELAY]
     * ticks and every [PAD_REPEAT_EVERY] after. The left stick, past [STICK_START], steps at once and then every
     * [STICK_SLOW] ticks at a light push down to every [STICK_FAST] at a full one; the D-pad wins while it is held.
     * The server stops the barrel at -45 and +45 degrees.
     */
    private fun layOnPad(pad: GunPad) {
        if (pad.layPress != 0) {
            padLayDir = pad.layPress
            padLayTicks = 0
            CannonNetworkingFabric.send(CannonNetworkingFabric.ELEVATE, padLayDir)
        } else if (padLayDir != 0 && pad.layHeld == padLayDir) {
            padLayTicks++
            if (padLayTicks >= PAD_REPEAT_DELAY && (padLayTicks - PAD_REPEAT_DELAY) % PAD_REPEAT_EVERY == 0) {
                CannonNetworkingFabric.send(CannonNetworkingFabric.ELEVATE, padLayDir)
            }
        } else {
            padLayDir = 0
            padLayTicks = 0
        }
        val push = abs(pad.stick)
        val dir = if (push < STICK_START) 0 else if (pad.stick > 0f) 1 else -1
        if (dir == 0) {
            padStickArmed = true
            padStickDir = 0
            return
        }
        if (!padStickArmed || padLayDir != 0) return
        if (dir != padStickDir || --padStickWait <= 0) {
            padStickDir = dir
            padStickWait = stickInterval(push)
            CannonNetworkingFabric.send(CannonNetworkingFabric.ELEVATE, dir)
        }
    }

    /** (0.1.4) Ticks between the stick's steps at a push of [push] (from [STICK_START] to 1). */
    private fun stickInterval(push: Float): Int {
        val t = ((push - STICK_START) / (1f - STICK_START)).coerceIn(0f, 1f)
        return (STICK_SLOW - t * (STICK_SLOW - STICK_FAST)).roundToInt().coerceIn(STICK_FAST, STICK_SLOW)
    }

    /** (0.1.4) Forget the pad's repeat and stick state, and disarm the stick until it is back at rest. */
    private fun resetPad() {
        padLayDir = 0
        padLayTicks = 0
        padStickArmed = false
        padStickDir = 0
        padStickWait = 0
    }

    private fun holdsIgniter(client: Minecraft): Boolean {
        val player = client.player ?: return false
        return CannonFire.isIgniter(player.mainHandItem.item) || CannonFire.isIgniter(player.offhandItem.item)
    }

    /** [mapping]'s key pressed since the last tick: a down edge, or a press that came and went in between. */
    private fun pressed(client: Minecraft, mapping: KeyMapping): Boolean {
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        return when (key.type) {
            InputConstants.Type.KEYSYM -> pressedKey(client, key.value)
            InputConstants.Type.MOUSE -> {
                val down = GLFW.glfwGetMouseButton(client.window.handle(), key.value) == GLFW.GLFW_PRESS
                val code = MOUSE_CODE_BASE + key.value
                (down && code !in wasDown) || code in pressedSince
            }
            else -> false
        }
    }

    private fun pressedKey(client: Minecraft, key: Int): Boolean =
        key >= 0 && ((InputConstants.isKeyDown(client.window, key) && key !in wasDown) || key in pressedSince)

    /**
     * The debug modifier is held: F3 by default, but on 1.21.11 a binding (Debug group) that can be moved, key or mouse
     * button. KeyboardHandler reads it the same way; silenceVanilla skips the Debug group, so nothing here clears it.
     */
    private fun debugModifierDown(client: Minecraft): Boolean = client.options.keyDebugModifier.isDown

    /** Note every key the gunner uses as up or down, for the next tick's edges. */
    private fun remember(client: Minecraft) {
        wasDown.clear()
        val window = client.window
        val mappings = listOf(fire, left, right, ammo, restock) + charges
        for (mapping in mappings) {
            val key = KeyBindingHelper.getBoundKeyOf(mapping)
            when (key.type) {
                InputConstants.Type.KEYSYM -> if (key.value >= 0 && InputConstants.isKeyDown(window, key.value)) wasDown.add(key.value)
                InputConstants.Type.MOUSE ->
                    if (GLFW.glfwGetMouseButton(window.handle(), key.value) == GLFW.GLFW_PRESS) wasDown.add(MOUSE_CODE_BASE + key.value)
                else -> Unit
            }
        }
        for (key in NUMPAD) if (InputConstants.isKeyDown(window, key)) wasDown.add(key)
    }

    /** The gunner's line: the charge, the round and how many, the lay, and the reload. */
    private fun feedHud(client: Minecraft) {
        val v = view ?: return
        val now = client.level?.gameTime ?: viewTick
        val left = (v.reloadLeft - (now - viewTick)).coerceAtLeast(0L)
        val round = roundName(v.roundBall, v.roundCharge, v.roundEnchants)
        val lay = EurekaProperties.elevationDegrees(v.elevation).toInt()
        val swing = EurekaProperties.traverseDegrees(v.traverse)
        val swingText = when {
            swing < 0.0 -> Component.translatable("hud.vs_eureka.cannon.left", format(-swing))
            swing > 0.0 -> Component.translatable("hud.vs_eureka.cannon.right", format(swing))
            else -> Component.translatable("hud.vs_eureka.cannon.ahead")
        }
        val state = when {
            v.roundBall < 0 || v.rounds <= 0 -> Component.translatable("hud.vs_eureka.cannon.no_shot")
            v.powder < v.charge -> Component.translatable("hud.vs_eureka.cannon.no_powder")
            left > 0L -> Component.translatable("hud.vs_eureka.cannon.reloading", format(left / 20.0))
            else -> Component.translatable("hud.vs_eureka.cannon.ready")
        }
        PathHud.gunner(
            Component.translatable(
                "hud.vs_eureka.cannon.line", v.charge, round, v.rounds,
                if (lay > 0) "+$lay" else "$lay", swingText, state
            )
        )
    }

    private fun roundName(ball: Int, charge: Int, enchants: String): Component {
        val metal = Cannonball.entries.getOrNull(ball) ?: return Component.translatable("hud.vs_eureka.cannon.no_round")
        val kind = CannonCharge.entries.getOrNull(charge) ?: CannonCharge.PLAIN
        val name = RoundEnchants.givenName(enchants)?.let { Component.literal(it) }
            ?: Component.translatable("item.vs_eureka.${kind.prefix}${metal.metal}_cannonball")
        return RoundEnchants.names(enchants)?.let { name.append(" (").append(it).append(")") } ?: name
    }

    private fun format(value: Double): String = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")

    private fun forget() {
        view = null
        strikes = 0
        pressedSince.clear()
        debugChord = false
        screenWasUp = false
        wasDown.clear()
        scrollCarry = 0.0
        layCarry = 0.0
        layCarryAt = null
        resetPad()
    }

    /** Mouse buttons share [wasDown] with keys, above any key code. */
    private const val MOUSE_CODE_BASE = 100_000

    /** (0.1.4) The pad's lay repeat: Armada's menus' pad cadence (CrewManifestScreen). */
    private const val PAD_REPEAT_DELAY = 6
    private const val PAD_REPEAT_EVERY = 3

    /** (0.1.4) The left stick's lay: how far it must be pushed, and its slowest and fastest step, in ticks. */
    private const val STICK_START = 0.3f
    private const val STICK_SLOW = 8
    private const val STICK_FAST = 2
}
