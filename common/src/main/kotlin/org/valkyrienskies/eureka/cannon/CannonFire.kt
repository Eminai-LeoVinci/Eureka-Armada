package org.valkyrienskies.eureka.cannon

import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.item.ItemStack
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.valkyrienskies.eureka.EurekaItems
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.EurekaProperties.CANNON_PART
import org.valkyrienskies.eureka.armada.ArmadaShipControl
import org.valkyrienskies.eureka.block.CannonBlock
import org.valkyrienskies.eureka.block.CannonPart
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.eureka.item.CannonCharge
import org.valkyrienskies.eureka.item.RoundEnchant
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.shipObjectWorld
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING

/**
 * Touching a linstock to the touch-hole.
 *
 * ## The gun does not aim
 * A cannon fires exactly where its barrel points, and the barrel is bolted to the hull. Pointing it is the
 * *ship's* job -- which is the whole reason a fight is about manoeuvring rather than about clicking faster,
 * and why the existing pursuit code turns into a combat AI almost for free.
 *
 * ## Shipyard in, world out
 * Everything about a cannon lives in shipyard space: the block, its facing, the muzzle offset derived from
 * the model. A projectile lives in world space. The conversion is the only fiddly part, and it is done by
 * transforming **two** points down the bore and subtracting them, rather than by rotating a direction vector
 * -- that way the ship's rotation and its scale are both handled by the same transform that placed the muzzle,
 * and there is no second code path to get subtly wrong.
 */
object CannonFire {

    // One shot per gun per reload, and how long that is now depends on the powder measure -- see
    // PowderCharge.reloadTicks. Broadside weight still comes from gun count, not from fire rate.

    /**
     * The bore, measured off the model, relative to the rear block's centre and in blocks.
     *
     * The trunnions are the pivot, so the muzzle is not at a fixed offset -- it swings on an arc as the gun
     * is laid. Deriving it from the pivot and the barrel's length means the flash always leaves the actual
     * mouth of the bore, at every elevation, without a lookup table to keep in step with the models.
     */
    // Internal rather than private: CannonSolver computes firing solutions off the same geometry, and a
    // solver working from its own copy of the trunnion would drift the first time the model moves.
    internal const val TRUNNION_FORWARD = -0.3125
    internal const val TRUNNION_HEIGHT = 0.53
    internal const val BORE_LENGTH = 1.375

    /**
     * Why a gun would not fire, or null if it did. (0.1.5) [byHand] is whether [player] is the one at the gun, rather than
     * the captain whose order it is: who a Boarding round brings along.
     */
    fun fire(level: ServerLevel, clicked: BlockPos, player: ServerPlayer?, byHand: Boolean = true): Component? {
        val state = level.getBlockState(clicked)
        if (state.block !is CannonBlock) return null

        // Either half of the gun is a valid place to strike a spark; the magazine is on the breech.
        val facing = state.getValue(HORIZONTAL_FACING)
        val rear = clicked.relative(facing.opposite, state.getValue(CANNON_PART).ordinal)
        val laid = (level.getBlockEntity(rear) as? CannonBlockEntity)?.elevation ?: EurekaProperties.ELEVATION_LEVEL
        val pitch = Math.toRadians(EurekaProperties.elevationDegrees(laid))
        return fireCore(
            level, rear, pitch, worldArc = false, speedOverride = null, consume = true, player = player,
            cooldownTicks = null, byHand = byHand
        )
    }

    /**
     * The AI's trigger: fire the EXACT solved arc, while the drawn barrel snaps to its nearest 5-degree
     * step. The drawn pose is cosmetic here in precisely the way the helm's wheel is -- the mechanism is
     * simulated past its own detents, which is the whole reason a pirate can land shots a player's five
     * -degree ladder would straddle. The player path ([fire]) is untouched: it still flies exactly as the
     * gun is laid.
     *
     * The pitch is a WORLD pitch (degrees above the horizon) and the arc is assembled in world terms --
     * level bore azimuth plus solved elevation -- so the ball flies the arc that was solved even when the
     * hull is heeled mid-turn. [consume] off is the infinite-ammo server option: the checks still demand
     * a stocked magazine (an empty gun is silent either way); only the deduction is skipped.
     */
    fun fireAimed(
        level: ServerLevel,
        rear: BlockPos,
        pitchDegrees: Double,
        speed: Double,
        consume: Boolean = true,
        player: ServerPlayer? = null,
        /** Reload to use INSTEAD of the breech's own, in ticks. Fire at Will's rate; null keeps the gun's. */
        cooldownTicks: Long? = null,
        /** (0.1.4) The traverse the arc was solved swung to; the gun is swung there as she fires. Null: as she is. */
        traverse: Int? = null,
        /** (0.1.4) A crew shot's aim, for the gunners to learn whether it struck (AimMemory). */
        aimTag: AimMemory.Tag? = null
    ): Component? {
        val state = level.getBlockState(rear)
        if (state.block !is CannonBlock) return Component.translatable("info.vs_eureka.cannon_broken")
        val clamped = pitchDegrees.coerceIn(-45.0, 45.0)
        // The drawn barrel walks to the 5-degree step nearest the solved pitch -- CrewOperations.layGun's walk -- and
        // (0.1.4) swings to the solved traverse, both only once the shot is sure to go (fireCore), so a refused shot
        // leaves the gun as it was.
        val elevation = (Math.round(clamped / 5.0).toInt() + EurekaProperties.ELEVATION_LEVEL).coerceIn(0, 18)
        return fireCore(
            level, rear, Math.toRadians(clamped), worldArc = true,
            speedOverride = speed, consume = consume, player = player, cooldownTicks = cooldownTicks,
            traverseOverride = traverse, poseElevation = elevation, aimTag = aimTag
        )
    }

    private fun fireCore(
        level: ServerLevel,
        rear: BlockPos,
        pitchRadians: Double,
        worldArc: Boolean,
        speedOverride: Double?,
        consume: Boolean,
        player: ServerPlayer?,
        cooldownTicks: Long?,
        traverseOverride: Int? = null,
        poseElevation: Int? = null,
        aimTag: AimMemory.Tag? = null,
        byHand: Boolean = true
    ): Component? {
        val state = level.getBlockState(rear)
        if (state.block !is CannonBlock) return Component.translatable("info.vs_eureka.cannon_broken")
        val facing = state.getValue(HORIZONTAL_FACING)
        // (0.1.4) The bore's level direction: her facing, swung by her traverse (or the one the crew solved). CannonAim.
        val traverse = traverseOverride ?: CannonAim.traverseOf(level, rear)
        val axis = CannonAim.axis(facing, traverse)
        val fx = axis[0]
        val fz = axis[1]
        val magazine = level.getBlockEntity(rear) as? CannonBlockEntity
            ?: return Component.translatable("info.vs_eureka.cannon_broken")

        // The gun's own transform, resolved once: it puts the muzzle into world space further down.
        val ship = level.getLoadedShipManagingPos(rear)

        // What the breech is set to, which decides the arc, the powder cost AND the reload.
        val charge = magazine.powderCharge
        val reload = charge.reloadTicks

        // Firing at will overrides the powder-derived reload: the whole battery keeps ONE rhythm, whatever
        // measure each breech happens to be set to, so a captain turning the order on knows how fast their
        // ship will speak. A hand-called shot keeps the gun's own reload, as it always has.
        val cooldown = cooldownTicks?.takeIf { it > 0L } ?: reload

        // Whether the clock lets her speak lives on the gun itself ([CannonBlockEntity.readyBy]) -- both
        // the "she is simply hot" case and the "her stamp outlived the world that wrote it" one. It lives
        // there rather than here so that this trigger and every gate deciding what REACHES it -- the
        // broadside's muster, fire-at-will, the pirates' gunnery -- read one clock. They did not, and a
        // battery whose stamps came from another world sat out its own broadside while firing perfectly
        // well by hand.
        val remaining = magazine.readyAt - level.gameTime
        if (!magazine.readyBy(level.gameTime, cooldown)) {
            return Component.translatable("info.vs_eureka.cannon_cooling", (remaining / 20.0 + 0.5).toInt().coerceAtLeast(1))
        }

        // A gun set heavier than it is stocked refuses rather than quietly firing light. Dropping to the
        // charge it CAN afford would send the ball down an arc the breech does not claim, which in a fight
        // reads as the gun being broken rather than as the player being out of powder.
        if (magazine.powderCount <= 0) return Component.translatable("info.vs_eureka.cannon_no_powder")
        if (magazine.powderCount < charge.powder) {
            return Component.translatable(
                "info.vs_eureka.cannon_not_enough_powder", charge.powder, magazine.powderCount
            )
        }
        val load = CannonShot.loadOf(magazine.shot) ?: return Component.translatable("info.vs_eureka.cannon_no_shot")

        // Bore geometry, in whatever space the block lives in. The shot leaves along the barrel, so the
        // elevation the player set is the elevation it flies at -- the model and the trajectory are driven
        // by the same number rather than merely looking like they agree.
        val alongBore = Math.cos(pitchRadians)
        val upBore = Math.sin(pitchRadians)

        val forward = TRUNNION_FORWARD + BORE_LENGTH * alongBore
        val height = TRUNNION_HEIGHT + BORE_LENGTH * upBore

        val shipyardMuzzle = Vector3d(
            rear.x + 0.5 + fx * forward,
            rear.y + 0.5 + height,
            rear.z + 0.5 + fz * forward
        )
        val shipyardAhead = Vector3d(shipyardMuzzle).add(
            fx * alongBore, upBore, fz * alongBore
        )

        // ...and the same two points in world space. On solid ground the transform is the identity, so this
        // costs nothing and needs no special case.
        val muzzle = ship?.shipToWorld?.transformPosition(Vector3d(shipyardMuzzle)) ?: shipyardMuzzle
        val ahead = ship?.shipToWorld?.transformPosition(Vector3d(shipyardAhead)) ?: shipyardAhead

        val from = Vec3(muzzle.x, muzzle.y, muzzle.z)
        val direction: Vec3 = if (!worldArc) {
            Vec3(ahead.x - muzzle.x, ahead.y - muzzle.y, ahead.z - muzzle.z)
        } else {
            // The AI's arc was solved in WORLD terms, so it is assembled the same way: the bore's LEVEL
            // azimuth (two points at zero pitch, both carried through the ship transform) plus the solved
            // elevation. On an even keel this is exactly the mechanical line; heeled mid-turn, the ball
            // still flies the arc that was solved rather than the heel's corruption of it.
            val flatForward = TRUNNION_FORWARD + BORE_LENGTH
            val flatMuzzle = Vector3d(
                rear.x + 0.5 + fx * flatForward,
                rear.y + 0.5 + TRUNNION_HEIGHT,
                rear.z + 0.5 + fz * flatForward
            )
            val flatAhead = Vector3d(flatMuzzle).add(fx, 0.0, fz)
            val fm = ship?.shipToWorld?.transformPosition(Vector3d(flatMuzzle)) ?: flatMuzzle
            val fa = ship?.shipToWorld?.transformPosition(flatAhead) ?: flatAhead
            val azimuthX = fa.x - fm.x
            val azimuthZ = fa.z - fm.z
            val flat = Math.sqrt(azimuthX * azimuthX + azimuthZ * azimuthZ)
            if (flat < 1.0e-6) return Component.translatable("info.vs_eureka.cannon_broken")
            Vec3(azimuthX / flat * alongBore, upBore, azimuthZ / flat * alongBore)
        }
        if (direction.lengthSqr() < 1.0e-6) return Component.translatable("info.vs_eureka.cannon_broken")

        // The shot flies as the PLAIN ball of its metal. A charge is inside the shell, so an explosive round
        // in the air is still just an iron ball -- and the gunpowder pip on the item sprite is a label for
        // the player's inventory, not something you would see going past you.
        //
        // (0.1.5) A coat is on the outside, so the diamond and emerald rounds fly as what they look like, and an
        // enchanted one glints.
        val shown = ItemStack(EurekaItems.cannonball(load.ball, if (load.charge.coats) load.charge else CannonCharge.PLAIN))
        if (load.enchants.signature.isNotEmpty()) shown.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
        if (consume) {
            magazine.consumePowder(charge.powder)
            magazine.shot.shrink(1)
        }
        magazine.readyAt = level.gameTime + cooldown
        magazine.setChanged()

        // Hand the shot its own gun's blocks so it cannot detonate against the barrel it just left, and
        // the whole VESSEL's identity -- the firing hull plus its welded armada -- so the round knows
        // what it must never strike: its own ship's blocks, or anyone aboard her. See CannonShot.muzzle
        // for the ranked-broadside story this exists for.
        val gun = CannonPart.entries.map { rear.relative(facing, it.ordinal) }.toTypedArray()
        val vessel: Set<Long> = if (ship == null) emptySet() else buildSet {
            add(ship.id)
            // A child gun names its parent; whoever the vessel's head is, every welded member counts.
            val head = ArmadaShipControl.get(ship)?.parentShipId
                ?.let { level.shipObjectWorld.loadedShips.getById(it) } ?: ship
            add(head.id)
            ArmadaShipControl.get(head)?.childShips?.keys?.let { addAll(it) }
        }
        // (0.1.4) A crew's lay is shown on the gun as she fires: the swing they chose and the elevation step together.
        if (traverseOverride != null || poseElevation != null) CannonAim.pose(level, rear, traverseOverride, poseElevation)
        val crew = if (!load.enchants.has(RoundEnchant.BOARDING)) null
        else if (player != null && byHand) player else Boarding.gunnerAt(level, rear)
        CannonShot.spawn(level, from, direction, load, shown, charge, player, gun, vessel, speedOverride, aimTag, crew)

        level.playSound(null, from.x, from.y, from.z, SoundEvents.FLINTANDSTEEL_USE, SoundSource.BLOCKS, 1.0f, 1.2f)
        level.playSound(null, from.x, from.y, from.z, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 4.0f, 1.4f)
        val puff = direction.normalize()
        level.sendParticles(
            ParticleTypes.LARGE_SMOKE,
            from.x + puff.x, from.y + puff.y, from.z + puff.z,
            18, 0.25, 0.25, 0.25, 0.05
        )
        level.sendParticles(ParticleTypes.FLAME, from.x + puff.x, from.y + puff.y, from.z + puff.z, 6, 0.15, 0.15, 0.15, 0.03)

        player?.let { level.gameEvent(it, net.minecraft.world.level.gameevent.GameEvent.EXPLODE, from) }
        return null
    }

    /**
     * The whole gesture: fire the gun, explain if it will not, and spend the flint only on a shot that
     * actually happened.
     *
     * Shared because the same gesture arrives by two routes -- standing, it reaches the block's `useItemOn`
     * the ordinary way; crouching, vanilla skips the block entirely and a Fabric hook has to catch it. Both
     * must behave identically, so both call this.
     */
    fun strike(
        level: ServerLevel,
        clicked: BlockPos,
        player: ServerPlayer?,
        stack: ItemStack,
        hand: InteractionHand
    ) {
        val refusal = fire(level, clicked, player)
        if (refusal != null) {
            // Asking a gun whether it is loaded should be free; charging durability for a refusal would
            // punish a player for checking.
            player?.displayClientMessage(refusal, true)
        } else if (player != null && !player.hasInfiniteMaterials()) {
            stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand))
        }
    }

    /**
     * What lights a gun: flint and steel, and nothing else.
     *
     * The spark, not a flame -- which is also why the gesture must claim the click rather than let the item
     * run. A cannon is iron and oak and does not burn, so a fire block appearing on the barrel would be wrong
     * twice over: wrong about the material, and sitting in the way of the next shot.
     */
    fun isIgniter(item: net.minecraft.world.item.Item): Boolean = item == Items.FLINT_AND_STEEL
}
