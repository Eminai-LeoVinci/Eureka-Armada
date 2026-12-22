package org.valkyrienskies.eureka.ship

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.stats.Stats
import net.minecraft.util.StringUtil
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.PotionUtils
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FireBlock
import net.minecraft.world.level.block.IceBlock
import net.minecraft.world.level.block.LevelEvent
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.phys.HitResult
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaPotions
import org.valkyrienskies.eureka.EurekaPotions.MarineDose
import org.valkyrienskies.eureka.EurekaPotions.MarineEffect
import org.valkyrienskies.eureka.armada.ArmadaGroup
import org.valkyrienskies.eureka.crew.CrewStations
import org.valkyrienskies.eureka.util.ShipFireBurn
import org.valkyrienskies.mod.common.dimensionId
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.isBlockInShipyard
import org.valkyrienskies.mod.common.shipObjectWorld
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * (0.1.4) Marine potions on ships: the doses, the two ship effects, and the hooks that make them work.
 *
 * ## Getting a dose onto her
 * Owner, 12-18: no marine potion can be drunk. A drinkable one is POURED on a ship -- held in hand, crouch + use while
 * standing on or touching an assembled ship, anywhere on her ([pour], from MixinPotionItemMarine). A splash one works on
 * the ship it splashes on, and so does a lingering one ([potionLanded], from MixinThrownPotionMarine). A welded armada is
 * one vessel, so a dose lands on every hull of hers that carries Armada's ship data ([EurekaShipControl]). A hull with no
 * helm, balloon, floater or anchor, never governed by a wheel, has none and can't take one: making one for her would hand
 * a bare VS2 hull to the helmless-foundering physics. A dose lasts 3 minutes, 8 with Redstone, however it got there, and
 * a new dose sets her remaining time to the longer of the two. The end is saved on her by game time.
 *
 * ## THAWING
 * Every [MELT_PERIOD] ticks, world ice and frosted ice within [THAW_REACH] blocks of her hull melt the vanilla way (to
 * water; in an ultra-warm dimension to nothing). Packed and blue ice are building blocks and stay, and so does ice that
 * is one of her own blocks or another ship's -- only world chunks are scanned, never a shipyard, so her deck can't flood.
 * While it lasts no ice forms anywhere inside her influence border ([thawingAt], from MixinServerLevelThawing): vanilla
 * freezes water in exactly one place, the weather tick, and that is where it is asked.
 *
 * ## FIRE RESISTANCE
 * What it does to a ship is our reading, not the owner's words (12-18): while it lasts, her blocks can't catch fire or
 * burn, and fire already on her goes out ([douse] when the dose lands, and the fire's own next tick).
 * MixinFireBlockMarine puts out any fire placed on her -- spread from her own or a world fire (VS2 lets fire cross between
 * ship and world), an incendiary round, lava, flint and steel, a fireball, lightning -- and stops a fire next to her from
 * burning or catching her blocks. A hearth
 * stays lit: a fire standing on her dimension's infiniburn blocks (netherrack or magma in the Overworld) can't burn
 * anything, so it is left alone, and soul fire and campfires are other blocks. People and mobs aboard still burn in fire
 * or lava: a marine potion carries no mob effect.
 *
 * ## CANNON RESISTANCE
 * (0.1.4, owner 12-18) Marine Defense: while it lasts, every cannonball strike on her breaks 4 fewer of her blocks
 * (level II: 6), never below none ([cannonSpare], from CannonDamage). The only effect with a level: a new dose keeps the
 * stronger level, and at the same level the later end ([stronger]); a lingering one lasts a quarter (EurekaPotions.lingered).
 *
 * ## The lingering cloud
 * A lingering potion doses the ship it lands on like a splash one, and its cloud then rides her for as long as the
 * effect lasts: her outline on the water and her trail behind her. One that lands off any ship leaves a free cloud on
 * the water. Any other ship that touches a cloud gets the effect too ([spread], or a dose from a free cloud), with no
 * cloud of her own. See [MarineClouds].
 *
 * Everything here runs on the server thread. The per-level index of ships under an effect is rebuilt once a second
 * from the loaded ships (so a ship that loads with an effect still running picks it up) and at once on a dose; nothing
 * in it is saved, the ends on [EurekaShipControl] are.
 */
object ShipMarine {

    /**
     * One level's ships under an effect right now, and where each thawing ship's round-robin melt walk goes next: the
     * section itself (SectionPos.asLong), not its place in the list, so a list rebuilt as she crosses a chunk line
     * doesn't make the walk jump.
     */
    private class LevelState {
        val thawing = LongOpenHashSet()
        val fireproof = LongOpenHashSet()
        val defended = LongOpenHashSet()
        val meltCursor = Long2LongOpenHashMap()
        var nextIndexAt = Long.MIN_VALUE
    }

    private val levels = HashMap<ResourceKey<Level>, LevelState>()

    private val ICE = Predicate<BlockState> { it.`is`(Blocks.ICE) || it.`is`(Blocks.FROSTED_ICE) }
    private val FIRE = Predicate<BlockState> { it.block is FireBlock }

    /**
     * A chunk section the melt scan will walk: its chunk column, its section Y and the section itself, (0.1.4) the cells
     * of it inside the scan's world box, and how far ahead of her it lies, for a bow-first pass.
     */
    private class SectionRef(
        val cx: Int, val sy: Int, val cz: Int, val section: LevelChunkSection,
        val x0: Int, val y0: Int, val z0: Int, val x1: Int, val y1: Int, val z1: Int
    ) {
        var ahead = 0.0
        val key: Long get() = SectionPos.asLong(cx, sy, cz)

        /** Where this section comes in the scan's own walk order (cx, then cz, then section Y) against [other]. */
        fun walkOrder(other: Long): Int {
            if (cx != SectionPos.x(other)) return cx.compareTo(SectionPos.x(other))
            if (cz != SectionPos.z(other)) return cz.compareTo(SectionPos.z(other))
            return sy.compareTo(SectionPos.y(other))
        }
    }

    // ---- The hooks ----------------------------------------------------------------------------------------------

    /**
     * MixinPotionItemMarine, for a drinkable marine potion: never drunk. The client always claims the click and sends it
     * on, so the server alone decides whether she is poured ([pour]); a claimed click doesn't swing, drink or try the
     * other hand.
     */
    @JvmStatic
    fun use(level: Level, player: Player, hand: InteractionHand, stack: ItemStack): InteractionResultHolder<ItemStack> {
        if (level !is ServerLevel || player !is ServerPlayer) return InteractionResultHolder.consume(stack)
        val left = pour(level, player, hand, stack) ?: return InteractionResultHolder.fail(stack)
        // SUCCESS: the server swings his arm for everybody, him included.
        return InteractionResultHolder.success(left)
    }

    /**
     * Crouch + use with a drinkable marine potion: pour it on the ship [player] is touching ([ShipTouch.touchedShip]).
     * Returns what is left in his hand, or null when nothing was poured -- with a hint above his hotbar saying why, and
     * the potion kept. In survival the bottle comes back empty.
     */
    private fun pour(level: ServerLevel, player: ServerPlayer, hand: InteractionHand, stack: ItemStack): ItemStack? {
        if (!player.isSecondaryUseActive) return hint(player, "crouch")
        // 1.20.1: the bare potion, off the stack's NBT (PotionUtils); a drinkable potion is never lingering.
        val dose = EurekaPotions.doseOf(PotionUtils.getPotion(stack)) ?: return hint(player, "no_effect")
        val ship = ShipTouch.touchedShip(level, player) ?: return hint(player, "not_touching")
        val left = doseShip(level, ship, dose) ?: return hint(player, "cannot_hold")

        level.playSound(null, player.x, player.y, player.z, SoundEvents.BOTTLE_EMPTY, SoundSource.PLAYERS, 1.0f, 1.0f)
        coloured(level, dose.effect.color, player.x, player.y + 0.2, player.z, 24, 0.5, 0.1, 0.5)
        level.sendParticles(ParticleTypes.SPLASH, player.x, player.y + 0.1, player.z, 12, 0.4, 0.05, 0.4, 0.0)
        player.awardStat(Stats.ITEM_USED.get(stack.item))
        player.displayClientMessage(
            Component.translatable(
                "info.vs_eureka.marine.poured", nameOf(level, ship), doseTitle(level, ship, dose), time(level, left)
            ),
            true
        )

        if (player.abilities.instabuild) return stack
        stack.shrink(1)
        if (stack.isEmpty) return ItemStack(Items.GLASS_BOTTLE)
        val bottle = ItemStack(Items.GLASS_BOTTLE)
        if (!player.inventory.add(bottle)) player.drop(bottle, false)
        return stack
    }

    /**
     * MixinThrownPotionMarine: a thrown potion landed (server side, before vanilla's own splash, which for a marine potion
     * is only its coloured burst -- it has no effects to splash or cloud). A ship potion doses the ship it struck
     * ([ShipStruck]); a splash one off any ship does nothing. A lingering one then leaves its cloud ([MarineClouds.landed]):
     * riding the ship it dosed, or free on the water where it landed -- also on a hull that couldn't take it.
     */
    @JvmStatic
    fun potionLanded(level: ServerLevel, stack: ItemStack, hit: HitResult, owner: Entity?) {
        val lingering = stack.`is`(Items.LINGERING_POTION)
        // (0.1.4) Marine Defense takes vanilla's lingering quarter, the others keep their full time: doseOf(stack) cuts a
        // lingering one already (EurekaPotions.lingered).
        val dose = EurekaPotions.doseOf(stack) ?: return
        val thrower = owner as? ServerPlayer
        val struck = ShipStruck.shipStruck(level, hit)
        var dosed: LoadedServerShip? = null
        if (struck != null) {
            val left = doseShip(level, struck, dose)
            if (left != null) {
                dosed = struck
                thrower?.displayClientMessage(
                    Component.translatable(
                        "info.vs_eureka.marine.splashed", nameOf(level, struck), doseTitle(level, struck, dose), time(level, left)
                    ),
                    true
                )
            } else {
                thrower?.let { hint(it, "cannot_hold") }
            }
        }
        if (lingering) MarineClouds.landed(level, dosed, dose, hit.location)
    }

    /**
     * MixinFireBlockMarine: the ship under fire resistance whose block [pos] is, or null. Any position off a ship fails
     * the shipyard test straight away, and every level without a fire-resistant ship answers from an empty set.
     */
    @JvmStatic
    fun fireProofShip(level: Level, pos: BlockPos): LoadedServerShip? {
        if (level !is ServerLevel) return null
        val state = levels[level.dimension()] ?: return null
        if (state.fireproof.isEmpty()) return null
        if (!level.isBlockInShipyard(pos)) return null
        val ship = level.getLoadedShipManagingPos(pos) ?: return null
        if (!state.fireproof.contains(ship.id)) return null
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return null
        return ship.takeIf { control.marineFireUntil > level.gameTime }
    }

    /** [fireProofShip] as a yes or no. */
    @JvmStatic
    fun fireProof(level: Level, pos: BlockPos): Boolean = fireProofShip(level, pos) != null

    /**
     * Whether the fire at [firePos] is a hearth: standing on her dimension's infiniburn blocks (netherrack or magma in the
     * Overworld), where it burns for ever and never takes the block. Fire resistance leaves a hearth lit -- vanilla's own
     * FireBlock.tick reads the same tag to keep it going.
     */
    @JvmStatic
    fun hearth(level: Level, firePos: BlockPos): Boolean =
        level.getBlockState(firePos.below()).`is`(level.dimensionType().infiniburn())

    /**
     * Put out the fire at [pos], one of [ship]'s blocks: gone with vanilla's hiss and a puff of smoke where she is in the
     * world, and its burn clock ([ShipFireBurn]) dropped.
     */
    @JvmStatic
    fun snuff(level: ServerLevel, pos: BlockPos, ship: LoadedServerShip) {
        level.removeBlock(pos, false)
        // A shipyard position: VS2 carries the sound to her place in the world, the particles are placed there by hand.
        level.levelEvent(LevelEvent.SOUND_EXTINGUISH_FIRE, pos, 0)
        val at = ship.shipToWorld.transformPosition(Vector3d(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5))
        level.sendParticles(ParticleTypes.SMOKE, at.x, at.y, at.z, 6, 0.25, 0.25, 0.25, 0.01)
        ShipFireBurn.forget(level, pos)
    }

    /**
     * MixinServerLevelThawing, from the weather tick, for the water at [pos] it is about to freeze: whether a thawing
     * ship holds it -- [pos] inside her influence border ([ShipInfluence.insideBorder]), or water she carries aboard.
     */
    @JvmStatic
    fun thawingAt(level: ServerLevel, pos: BlockPos): Boolean {
        val state = levels[level.dimension()] ?: return false
        if (state.thawing.isEmpty()) return false
        val now = level.gameTime
        if (level.isBlockInShipyard(pos)) {
            val ship = level.getLoadedShipManagingPos(pos) ?: return false
            return state.thawing.contains(ship.id) && thawing(ship, now)
        }
        val ships = level.shipObjectWorld.loadedShips
        val x = pos.x + 0.5
        val y = pos.y + 0.5
        val z = pos.z + 0.5
        val ids = state.thawing.iterator()
        while (ids.hasNext()) {
            val ship = ships.getById(ids.nextLong()) ?: continue
            if (thawing(ship, now) && ShipInfluence.insideBorder(ship, x, y, z)) return true
        }
        return false
    }

    // ---- Doses -------------------------------------------------------------------------------------------------

    /**
     * Give [ship]'s vessel -- every hull of her armada that carries an [EurekaShipControl] -- [dose], keeping the longer
     * of her remaining time and the dose's. Fire resistance puts out the fire already on her at once ([douse]). Returns
     * the ticks the effect now has left, or null when no hull of hers can take a dose.
     */
    fun doseShip(level: ServerLevel, ship: LoadedServerShip, dose: MarineDose): Long? {
        val now = level.gameTime
        val state = state(level)
        val ships = level.shipObjectWorld.loadedShips
        var left = -1L
        var hulls = 0
        for (id in ArmadaGroup.idsOf(level, ship)) {
            val hull = ships.getById(id) ?: continue
            val control = hull.getAttachment(EurekaShipControl::class.java) ?: continue
            val until = when (dose.effect) {
                MarineEffect.THAWING -> extend(control.marineThawUntil, now, dose.ticks).also {
                    control.marineThawUntil = it
                    state.thawing.add(id)
                }
                MarineEffect.FIRE_RESISTANCE -> extend(control.marineFireUntil, now, dose.ticks).also {
                    control.marineFireUntil = it
                    state.fireproof.add(id)
                    douse(level, hull)
                }
                // (0.1.4, owner 12-18) The stronger level wins; at the same level, the later end.
                MarineEffect.CANNON_RESISTANCE -> {
                    if (stronger(control, now, dose.amplifier + 1, now + dose.ticks)) {
                        control.marineDefenseUntil = now + dose.ticks
                        control.marineDefenseLevel = dose.amplifier + 1
                    }
                    state.defended.add(id)
                    control.marineDefenseUntil
                }
            }
            left = max(left, until - now)
            hulls++
        }
        if (hulls == 0) return null
        MarineClouds.changed(level)
        return left
    }

    /**
     * (0.1.4) [ship] touched another vessel's lingering cloud -- her outline or her trail ([MarineClouds]): every hull of
     * [ship]'s vessel that carries an [EurekaShipControl] gets [effect] until [sourceEnd], the cloud ship's own end, so
     * never longer than she has it and never cutting a longer one short. No cloud comes with it: no chain reaction.
     * [from] is the cloud hull. Returns whether an end actually moved.
     * (0.1.4) [defenseLevel] is the cloud ship's cannon resistance level (1 or 2), which she passes on with it: a hull
     * with a stronger level running keeps hers, and at the same level the later end wins.
     */
    fun spread(
        level: ServerLevel, ship: LoadedServerShip, effect: MarineEffect, sourceEnd: Long, from: Long, defenseLevel: Int = 1
    ): Boolean {
        val now = level.gameTime
        val end = min(sourceEnd, now + EurekaPotions.LONG_MARINE_TICKS)
        if (end <= now) return false
        val state = state(level)
        val ships = level.shipObjectWorld.loadedShips
        var hulls = 0
        for (id in ArmadaGroup.idsOf(level, ship)) {
            val hull = ships.getById(id) ?: continue
            val control = hull.getAttachment(EurekaShipControl::class.java) ?: continue
            when (effect) {
                MarineEffect.THAWING -> {
                    if (min(control.marineThawUntil, now + EurekaPotions.LONG_MARINE_TICKS) >= end) continue
                    control.marineThawUntil = end
                    state.thawing.add(id)
                }
                MarineEffect.FIRE_RESISTANCE -> {
                    if (min(control.marineFireUntil, now + EurekaPotions.LONG_MARINE_TICKS) >= end) continue
                    val was = control.marineFireUntil
                    control.marineFireUntil = end
                    state.fireproof.add(id)
                    if (was <= now) douse(level, hull)
                }
                MarineEffect.CANNON_RESISTANCE -> {
                    val strength = defenseLevel.coerceIn(1, 2)
                    if (!stronger(control, now, strength, end)) continue
                    control.marineDefenseUntil = end
                    control.marineDefenseLevel = strength
                    state.defended.add(id)
                }
            }
            hulls++
        }
        if (hulls == 0) return false
        MarineClouds.changed(level)
        return true
    }

    /** A dose's end: the later of [current] and [ticks] from [now]. An end further off than any dose reaches is stale. */
    private fun extend(current: Long, now: Long, ticks: Int): Long =
        max(min(current, now + EurekaPotions.LONG_MARINE_TICKS), now + ticks)

    /**
     * (0.1.4) Whether cannon resistance at [strength] (1 or 2) until [end] beats what [control] has running: a higher
     * level, or the same level ending later. An end further off than any dose reaches is stale, as in [extend].
     */
    private fun stronger(control: EurekaShipControl, now: Long, strength: Int, end: Long): Boolean {
        val current = min(control.marineDefenseUntil, now + EurekaPotions.LONG_MARINE_TICKS)
        if (current <= now) return end > now
        val had = defenseLevel(control, now)
        return strength > had || (strength == had && end > current)
    }

    /** (0.1.4) [control]'s cannon resistance level running at [now]: 1 or 2, 0 for none (an older save's 0 reads 1). */
    @JvmStatic
    fun defenseLevel(control: EurekaShipControl, now: Long): Int =
        if (control.marineDefenseUntil > now) control.marineDefenseLevel.coerceIn(1, 2) else 0

    /** (0.1.4) When [effect] ends on [control], 0 for never given. */
    @JvmStatic
    fun endOf(control: EurekaShipControl, effect: MarineEffect): Long = when (effect) {
        MarineEffect.THAWING -> control.marineThawUntil
        MarineEffect.FIRE_RESISTANCE -> control.marineFireUntil
        MarineEffect.CANNON_RESISTANCE -> control.marineDefenseUntil
    }

    /** (0.1.4) Whether [effect]'s lingering cloud rides [control]'s hull (the flag only; see MarineClouds.maskOf). */
    @JvmStatic
    fun cloudOf(control: EurekaShipControl, effect: MarineEffect): Boolean = when (effect) {
        MarineEffect.THAWING -> control.marineThawCloud
        MarineEffect.FIRE_RESISTANCE -> control.marineFireCloud
        MarineEffect.CANNON_RESISTANCE -> control.marineDefenseCloud
    }

    @JvmStatic
    fun setCloud(control: EurekaShipControl, effect: MarineEffect, on: Boolean) {
        when (effect) {
            MarineEffect.THAWING -> control.marineThawCloud = on
            MarineEffect.FIRE_RESISTANCE -> control.marineFireCloud = on
            MarineEffect.CANNON_RESISTANCE -> control.marineDefenseCloud = on
        }
    }

    /**
     * (0.1.4, owner 12-18) CannonDamage, for a cannonball striking [pos]: how many fewer blocks it breaks there -- 4
     * under Cannon Resistance I, 6 under II, 0 off any such ship. Any position off a ship fails the shipyard test
     * straight away, and a level with no defended ship answers from an empty set.
     */
    @JvmStatic
    fun cannonSpare(level: ServerLevel, pos: BlockPos): Int {
        val state = levels[level.dimension()] ?: return 0
        if (state.defended.isEmpty()) return 0
        if (!level.isBlockInShipyard(pos)) return 0
        val ship = level.getLoadedShipManagingPos(pos) ?: return 0
        if (!state.defended.contains(ship.id)) return 0
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return 0
        val strength = defenseLevel(control, level.gameTime)
        return if (strength == 0) 0 else EurekaPotions.defenseSpare(strength - 1)
    }

    /** (0.1.4) What [dose] left on [ship] is called in a message: cannon resistance at the level she now has. */
    private fun doseTitle(level: ServerLevel, ship: LoadedServerShip, dose: MarineDose): Component {
        if (dose.effect != MarineEffect.CANNON_RESISTANCE) return dose.title()
        val control = ship.getAttachment(EurekaShipControl::class.java) ?: return dose.title()
        val strength = defenseLevel(control, level.gameTime)
        return if (strength == 0) dose.title() else EurekaPotions.levelled(dose.effect, strength - 1)
    }

    /** (0.1.5) Whether [ship] is under Thawing now: she can't be frozen in, and it lets go one that is (ShipFreeze). */
    internal fun isThawing(ship: LoadedServerShip, now: Long): Boolean = thawing(ship, now)

    private fun thawing(ship: LoadedServerShip, now: Long): Boolean =
        (ship.getAttachment(EurekaShipControl::class.java)?.marineThawUntil ?: 0L) > now

    private fun state(level: ServerLevel): LevelState = levels.getOrPut(level.dimension()) { LevelState() }

    // ---- The tick ----------------------------------------------------------------------------------------------

    /**
     * Once per server world tick: the index once a second, the lingering clouds ([MarineClouds.tick]), and the melt
     * around each thawing ship every [MELT_PERIOD] ticks. Nothing more while no ship of this level is thawing.
     */
    fun tick(level: ServerLevel) {
        val state = state(level)
        val now = level.gameTime
        if (now >= state.nextIndexAt) {
            index(level, state, now)
            badges(level, state, now)
            state.nextIndexAt = now + INDEX_PERIOD
        }
        MarineClouds.tick(level)
        if (state.thawing.isEmpty() || now % MELT_PERIOD != 0L) return
        val ships = level.shipObjectWorld.loadedShips
        val ids = state.thawing.iterator()
        while (ids.hasNext()) {
            val ship = ships.getById(ids.nextLong()) ?: continue
            if (thawing(ship, now)) melt(level, state, ship, now)
        }
    }

    /**
     * Rebuild [state] from this level's loaded ships: who is thawing, who is fire resistant, and (0.1.4) who carries a
     * lingering cloud, handed to [MarineClouds.indexed]; the cloud flag of an effect that has run out is cleared here.
     */
    private fun index(level: ServerLevel, state: LevelState, now: Long) {
        state.thawing.clear()
        state.fireproof.clear()
        state.defended.clear()
        val auras = LongOpenHashSet()
        val dimension = level.dimensionId
        val ships = level.shipObjectWorld.loadedShips
        for (ship in ships) {
            if (ship.chunkClaimDimension != dimension) continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            if (control.marineThawUntil > now) state.thawing.add(ship.id)
            if (control.marineFireUntil > now) state.fireproof.add(ship.id)
            if (control.marineDefenseUntil > now) state.defended.add(ship.id)
            var aura = false
            for (effect in MarineEffect.entries) {
                if (!cloudOf(control, effect)) continue
                if (endOf(control, effect) <= now) {
                    setCloud(control, effect, false)
                } else {
                    aura = true
                }
            }
            if (aura) auras.add(ship.id)
        }
        state.meltCursor.keys.retainAll(state.thawing)
        MarineClouds.indexed(level, auras)
    }

    // ---- What players see --------------------------------------------------------------------------------------

    /**
     * (0.1.4, owner 12-18) Once a second: every player of this level inside the influence border (ShipInfluence) of a
     * ship with a marine effect running gets the matching player effect (EurekaPotions.shipEffect) for what that ship has
     * left -- the longest, under several -- ambient, no particles, icon shown, so vanilla draws it at the top right and in
     * the inventory with its timer. Anyone else loses these two effects and nothing else. Milk, death or a dimension
     * change take it away or carry it over for at most a second; the next pass puts it right.
     */
    private fun badges(level: ServerLevel, state: LevelState, now: Long) {
        val players = level.players()
        if (players.isEmpty()) return
        val thaw = EurekaPotions.shipEffect(MarineEffect.THAWING)
        val fire = EurekaPotions.shipEffect(MarineEffect.FIRE_RESISTANCE)
        val defense = EurekaPotions.shipEffect(MarineEffect.CANNON_RESISTANCE)
        for (player in players) {
            badge(player, thaw, if (state.thawing.isEmpty()) 0L else leftAround(level, state.thawing, player, now, MarineEffect.THAWING))
            badge(player, fire, if (state.fireproof.isEmpty()) 0L else leftAround(level, state.fireproof, player, now, MarineEffect.FIRE_RESISTANCE))
            // (0.1.4) Cannon resistance shows her level (amplifier 0 or 1, so vanilla writes I or II): the strongest, then longest.
            if (state.defended.isEmpty()) {
                badge(player, defense, 0L)
            } else {
                val best = leftAround(level, state.defended, player, now, MarineEffect.CANNON_RESISTANCE)
                badge(player, defense, best and DEFENSE_LEFT_MASK, (best ushr DEFENSE_LEVEL_SHIFT).toInt().coerceAtLeast(1) - 1)
            }
        }
    }

    /**
     * The most ticks any ship of [ids] whose border [player] is inside has left of [effect]. For cannon resistance the
     * strongest level wins first, and the answer carries it: level shl [DEFENSE_LEVEL_SHIFT] or ticks.
     */
    private fun leftAround(level: ServerLevel, ids: LongOpenHashSet, player: ServerPlayer, now: Long, effect: MarineEffect): Long {
        val ships = level.shipObjectWorld.loadedShips
        var best = 0L
        val it = ids.iterator()
        while (it.hasNext()) {
            val ship = ships.getById(it.nextLong()) ?: continue
            val control = ship.getAttachment(EurekaShipControl::class.java) ?: continue
            val ticks = (endOf(control, effect) - now).coerceIn(0L, DEFENSE_LEFT_MASK)
            if (ticks <= 0L) continue
            val left = if (effect == MarineEffect.CANNON_RESISTANCE) {
                (defenseLevel(control, now).toLong() shl DEFENSE_LEVEL_SHIFT) or ticks
            } else ticks
            if (left <= best) continue
            if (ShipInfluence.insideBorder(ship, player.x, player.y, player.z)) best = left
        }
        return best
    }

    /**
     * [player] shows [effect] for [left] ticks at [amplifier], or not at all at 0. Re-given only when its timer has
     * drifted or its level changed.
     */
    private fun badge(player: ServerPlayer, effect: MobEffect, left: Long, amplifier: Int = 0) {
        val had = player.getEffect(effect)
        if (left <= 0L) {
            if (had != null) player.removeEffect(effect)
            return
        }
        val ticks = left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (had != null && had.isAmbient && !had.isVisible && had.amplifier == amplifier &&
            abs(had.duration - ticks) <= BADGE_DRIFT) return
        if (had != null) player.removeEffect(effect)
        player.addEffect(MobEffectInstance(effect, ticks, amplifier, true, false, true))
    }

    /**
     * One melt pass around [ship]: world ice within [THAW_REACH] blocks of her hull goes to water. Her voxel box is grown
     * by the reach in her own frame (so a turned hull reaches the same 6 blocks off every side), and the world box around
     * that is walked one loaded chunk section at a time. A section with no ice in its palette is skipped without looking
     * at a block, which drops nearly all of them, and chunks that aren't loaded are never loaded. A pass stops after
     * [MELT_BUDGET] melts or [CELL_BUDGET] cells, and the next pass carries on from the section it reached.
     *
     * (0.1.4) A big hull on a frozen sea has more ice sections round her than one pass walks, and a plain round-robin came
     * back to the ones at her bow only once a sweep, by when she had sailed into them. So a section that lies wholly
     * outside her grown box (the empty corners of the world box round a turned hull) is never listed, and while she makes
     * way ([BOW_FIRST_SPEED]) every other pass walks the sections furthest ahead of her first; the passes between carry
     * the round-robin on, so her sides and stern still get done.
     *
     * (0.1.4, test fix 12-18) Owner: "melting ice only melts the ice from the influence border, not the actual hull, so
     * the melting of ice just makes a rectangle rather than matching the shape of the ship". Across, a cell now melts
     * only within the reach of her HULL as it meets the water (HullOutline.near: her waterline columns grown by a disc
     * of the reach, in her frame); her grown box still bounds the walk and the height. Her box alone stands in while
     * her outline has no blocks to go by.
     */
    private fun melt(level: ServerLevel, state: LevelState, ship: LoadedServerShip, now: Long) {
        val box = ship.shipAABB ?: return
        val toShip = ship.worldToShip
        val toWorld = ship.shipToWorld
        // Shipyard blocks per world block: 1 unless she is scaled.
        val reach = THAW_REACH * toShip.transformDirection(Vector3d(1.0, 0.0, 0.0)).length()
        // (0.1.4) Her hull's shape, and the reach rounded so the disc mask is not rebuilt for rounding noise.
        val outline = MarineClouds.outlineOf(level, ship, now).takeUnless { it.empty }
        val shapeReach = Math.round(reach * 8.0) / 8.0
        val sx0 = box.minX() - reach
        val sy0 = box.minY() - reach
        val sz0 = box.minZ() - reach
        val sx1 = box.maxX() + 1.0 + reach
        val sy1 = box.maxY() + 1.0 + reach
        val sz1 = box.maxZ() + 1.0 + reach

        var wx0 = Double.MAX_VALUE
        var wy0 = Double.MAX_VALUE
        var wz0 = Double.MAX_VALUE
        var wx1 = -Double.MAX_VALUE
        var wy1 = -Double.MAX_VALUE
        var wz1 = -Double.MAX_VALUE
        val corner = Vector3d()
        for (i in 0 until 8) {
            corner.set(if (i and 1 == 0) sx0 else sx1, if (i and 2 == 0) sy0 else sy1, if (i and 4 == 0) sz0 else sz1)
            toWorld.transformPosition(corner)
            wx0 = min(wx0, corner.x); wy0 = min(wy0, corner.y); wz0 = min(wz0, corner.z)
            wx1 = max(wx1, corner.x); wy1 = max(wy1, corner.y); wz1 = max(wz1, corner.z)
        }
        val minX = floor(wx0).toInt()
        val minZ = floor(wz0).toInt()
        val maxX = floor(wx1).toInt()
        val maxZ = floor(wz1).toInt()
        val minY = max(floor(wy0).toInt(), level.minBuildHeight)
        val maxY = min(floor(wy1).toInt(), level.maxBuildHeight - 1)
        if (minY > maxY) return

        val found = ArrayList<SectionRef>()
        for (cx in (minX shr 4)..(maxX shr 4)) {
            for (cz in (minZ shr 4)..(maxZ shr 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for (sy in (minY shr 4)..(maxY shr 4)) {
                    val index = chunk.getSectionIndexFromSectionY(sy)
                    if (index < 0 || index >= chunk.sectionsCount) continue
                    val section = chunk.getSection(index)
                    if (section.hasOnlyAir() || !section.maybeHas(ICE)) continue
                    val x0 = max(minX, cx shl 4)
                    val x1 = min(maxX, (cx shl 4) + 15)
                    val y0 = max(minY, sy shl 4)
                    val y1 = min(maxY, (sy shl 4) + 15)
                    val z0 = max(minZ, cz shl 4)
                    val z1 = min(maxZ, (cz shl 4) + 15)
                    // (0.1.4) Its 8 corners in her frame, all past one face of her grown box: nothing in it can melt.
                    var lx0 = Double.MAX_VALUE
                    var ly0 = Double.MAX_VALUE
                    var lz0 = Double.MAX_VALUE
                    var lx1 = -Double.MAX_VALUE
                    var ly1 = -Double.MAX_VALUE
                    var lz1 = -Double.MAX_VALUE
                    for (i in 0 until 8) {
                        corner.set(
                            if (i and 1 == 0) x0.toDouble() else x1 + 1.0,
                            if (i and 2 == 0) y0.toDouble() else y1 + 1.0,
                            if (i and 4 == 0) z0.toDouble() else z1 + 1.0
                        )
                        toShip.transformPosition(corner)
                        lx0 = min(lx0, corner.x); ly0 = min(ly0, corner.y); lz0 = min(lz0, corner.z)
                        lx1 = max(lx1, corner.x); ly1 = max(ly1, corner.y); lz1 = max(lz1, corner.z)
                    }
                    if (lx1 < sx0 || lx0 > sx1 || ly1 < sy0 || ly0 > sy1 || lz1 < sz0 || lz0 > sz1) continue
                    found.add(SectionRef(cx, sy, cz, section, x0, y0, z0, x1, y1, z1))
                }
            }
        }
        if (found.isEmpty()) {
            state.meltCursor.remove(ship.id)
            return
        }

        // (0.1.4) A bow pass, every other pass while she makes way: the sections furthest ahead of her (by her world
        // velocity) first, from the top of the list, leaving the round-robin where it was. Otherwise the round-robin
        // carries on from the section it reached, or the first one after it in the walk order when that one has gone.
        val velocity = ship.velocity
        val speed = sqrt(velocity.x() * velocity.x() + velocity.z() * velocity.z())
        val bowPass = speed >= BOW_FIRST_SPEED && (now / MELT_PERIOD) % 2L == 0L
        var cursor = 0
        if (bowPass) {
            val midX = (wx0 + wx1) * 0.5
            val midZ = (wz0 + wz1) * 0.5
            for (ref in found) ref.ahead = ((ref.x0 + ref.x1 + 1) * 0.5 - midX) * velocity.x() +
                ((ref.z0 + ref.z1 + 1) * 0.5 - midZ) * velocity.z()
            found.sortByDescending { it.ahead }
        } else if (state.meltCursor.containsKey(ship.id)) {
            val saved = state.meltCursor.get(ship.id)
            cursor = found.indexOfFirst { it.walkOrder(saved) >= 0 }.coerceAtLeast(0)
        }
        var cells = 0
        var melted = 0
        var visited = 0
        val pos = BlockPos.MutableBlockPos()
        val local = Vector3d()
        sections@ while (visited < found.size) {
            val ref = found[cursor]
            val x0 = ref.x0
            val x1 = ref.x1
            val y0 = ref.y0
            val y1 = ref.y1
            val z0 = ref.z0
            val z1 = ref.z1
            for (y in y0..y1) {
                for (z in z0..z1) {
                    for (x in x0..x1) {
                        if (!ICE.test(ref.section.getBlockState(x and 15, y and 15, z and 15))) continue
                        toShip.transformPosition(local.set(x + 0.5, y + 0.5, z + 0.5))
                        if (local.x < sx0 || local.x > sx1 || local.y < sy0 || local.y > sy1 ||
                            local.z < sz0 || local.z > sz1) continue
                        if (outline != null && !outline.near(floor(local.x).toInt(), floor(local.z).toInt(), shapeReach)) {
                            continue
                        }
                        meltIce(level, pos.set(x, y, z))
                        // Out of melts part-way through a section: the next pass starts again at this one.
                        if (++melted >= MELT_BUDGET) break@sections
                    }
                }
            }
            cells += (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1)
            cursor = (cursor + 1) % found.size
            visited++
            if (cells >= CELL_BUDGET) break
        }
        if (!bowPass) state.meltCursor.put(ship.id, found[cursor].key)
    }

    /** IceBlock.melt, which is protected: water in its place (nothing in an ultra-warm dimension), neighbours told. */
    private fun meltIce(level: ServerLevel, pos: BlockPos) {
        if (level.dimensionType().ultraWarm()) {
            level.removeBlock(pos, false)
            return
        }
        val water = IceBlock.meltsInto()
        level.setBlockAndUpdate(pos, water)
        level.neighborChanged(pos, water.block, pos)
    }

    /**
     * Put out every fire on [ship]'s blocks but a hearth ([hearth]), when fire resistance lands on her. Her own chunks are
     * loaded for as long as she is, and a section with no fire in its palette is skipped without looking at a block. At
     * most [DOUSE_SECTIONS] sections with fire are walked; anything past that goes out on its own next fire tick.
     */
    private fun douse(level: ServerLevel, ship: LoadedServerShip): Int {
        val box = ship.shipAABB ?: return 0
        var sections = 0
        var doused = 0
        val pos = BlockPos.MutableBlockPos()
        for (cx in (box.minX() shr 4)..(box.maxX() shr 4)) {
            for (cz in (box.minZ() shr 4)..(box.maxZ() shr 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for (sy in (box.minY() shr 4)..(box.maxY() shr 4)) {
                    val index = chunk.getSectionIndexFromSectionY(sy)
                    if (index < 0 || index >= chunk.sectionsCount) continue
                    val section = chunk.getSection(index)
                    if (section.hasOnlyAir() || !section.maybeHas(FIRE)) continue
                    if (++sections > DOUSE_SECTIONS) return doused
                    for (ly in 0..15) {
                        for (lz in 0..15) {
                            for (lx in 0..15) {
                                if (section.getBlockState(lx, ly, lz).block !is FireBlock) continue
                                pos.set((cx shl 4) + lx, (sy shl 4) + ly, (cz shl 4) + lz)
                                if (hearth(level, pos)) continue
                                snuff(level, pos, ship)
                                doused++
                            }
                        }
                    }
                }
            }
        }
        return doused
    }

    // ---- Words ---------------------------------------------------------------------------------------------------

    /** A hint above [player]'s hotbar (info.vs_eureka.marine.<key>). Always null, for the callers' early returns. */
    private fun hint(player: ServerPlayer, key: String): Nothing? {
        player.displayClientMessage(Component.translatable("info.vs_eureka.marine.$key"), true)
        return null
    }

    /**
     * Her name as her wheels carry it -- her crew station's first, on any hull of her armada -- or VS2's name for her.
     * A plain read of her wheels (CrewStations.helmsAboard), not CrewStations.stationOf, which repairs her station as it
     * looks and has no business doing so on somebody else's ship, a pirate's included.
     */
    private fun nameOf(level: ServerLevel, ship: LoadedServerShip): String {
        val ships = level.shipObjectWorld.loadedShips
        for (id in ArmadaGroup.idsOf(level, ship)) {
            val wheels = ships.getById(id)?.let { CrewStations.helmsAboard(level, it) } ?: continue
            val named = wheels.firstOrNull { it.isCrewStation && it.helmName != null }
                ?: wheels.firstOrNull { it.helmName != null }
            named?.helmName?.string?.let { return it }
        }
        return ship.slug ?: ship.id.toString()
    }

    /** [ticks] the way vanilla's potion tooltips write a duration (03:00). 1.20.1 has no tick rate to scale by. */
    @Suppress("UNUSED_PARAMETER")
    private fun time(level: ServerLevel, ticks: Long): String =
        StringUtil.formatTickDuration(ticks.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())

    /**
     * (0.1.4) [count] swirls of the potion colour [argb] round ([x], [y], [z]), spread by up to ([dx], [dy], [dz]) like
     * sendParticles' own spread. 1.20.1's ENTITY_EFFECT is a plain particle that takes its colour from its speed (red,
     * green, blue in 0..1), and only a packet with a count of 0 hands the speed over as it is, so each swirl is its own
     * packet with the spread rolled here -- the way vanilla 1.20.1's server sends any coloured swirl.
     */
    @JvmStatic
    fun coloured(
        level: ServerLevel, argb: Int, x: Double, y: Double, z: Double, count: Int, dx: Double, dy: Double, dz: Double
    ) {
        val r = (argb shr 16 and 0xFF) / 255.0
        val g = (argb shr 8 and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val random = level.random
        repeat(count) {
            level.sendParticles(
                ParticleTypes.ENTITY_EFFECT,
                x + random.nextGaussian() * dx, y + random.nextGaussian() * dy, z + random.nextGaussian() * dz,
                0, r, g, b, 1.0
            )
        }
    }

    /** Server stopped: every ship id in here belonged to it, and (0.1.4) every cloud. */
    fun reset() {
        levels.clear()
        MarineClouds.reset()
    }

    /** How far from her hull a thawing ship melts ice, in blocks (owner, 12-18). */
    const val THAW_REACH = 6.0

    /**
     * Ticks between two melt passes around a thawing ship: at 10 m/s she moves 2.5 blocks, well inside her reach. (0.1.4)
     * A hull whose ice fits one pass ([CELL_BUDGET]) keeps her channel open below about 24 m/s (her reach every 5 ticks);
     * a bigger one's bow is walked first every other pass, so below about 12 m/s.
     */
    private const val MELT_PERIOD = 5L

    /** (0.1.4) The speed (m/s, across the water) from which every other melt pass walks the sections ahead of her first. */
    private const val BOW_FIRST_SPEED = 1.0

    /** Ticks between two rebuilds of the index. */
    private const val INDEX_PERIOD = 20L

    /** (0.1.4) How far a player's ship effect timer may drift from her ship's before it is given again, in ticks. */
    private const val BADGE_DRIFT = 40

    /** (0.1.4) How [leftAround] packs a cannon resistance level above its ticks. */
    private const val DEFENSE_LEVEL_SHIFT = 40
    private const val DEFENSE_LEFT_MASK = (1L shl DEFENSE_LEVEL_SHIFT) - 1L

    /** The most ice one melt pass turns to water around one ship. */
    private const val MELT_BUDGET = 256

    /** The most cells one melt pass looks at around one ship, counted a whole section at a time. */
    private const val CELL_BUDGET = 32768

    /** The most sections with fire in them one dose's [douse] walks per hull. */
    private const val DOUSE_SECTIONS = 64
}
