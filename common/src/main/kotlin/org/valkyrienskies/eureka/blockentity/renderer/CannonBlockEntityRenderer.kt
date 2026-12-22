package org.valkyrienskies.eureka.blockentity.renderer

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.ClientShip
import org.valkyrienskies.eureka.EurekaBlocks
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaProperties
import org.valkyrienskies.eureka.block.CannonSim
import org.valkyrienskies.eureka.blockentity.CannonBlockEntity
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the part of a cannon that is simulated ([CannonSim]), the way [ShipHelmBlockEntityRenderer] draws the helm's
 * wheel: the barrel, and the carriage too of a gun that is manned or swung, as virtual-block models
 * ([EurekaBlocks.CANNON_BARREL] and the two carriage halves) turned here on the pose stack. Baked models could only ever
 * offer the five angles vanilla element rotation permits; this is what lets a gun be laid and swung in 5-degree steps.
 *
 * (0.1.5) A gun on no assembled ship is all blocks and nothing is drawn here: its level barrel is in the chunk with its
 * carriage, seen from as far away as the hull it stands on.
 *
 * Only the rear half hosts the block entity, so exactly one barrel is drawn per gun.
 *
 * The drawn angles are not the ordered ones: they slew toward them at the config's
 * `cannonBarrelSlewDegreesPerSecond`, so an order visibly lays and (0.1.5) swings the gun (zero snaps it). The
 * bookkeeping lives on the block entity ([CannonBlockEntity.barrelPitchShown]), advanced here per frame off the wall
 * clock -- a gun that goes unrendered simply arrives at its target, which is also what a freshly loaded gun does (NaN
 * sentinel). Ballistics never look at any of this: CannonFire reads the pose itself, so a shot mid-slew flies at the
 * ordered angle. Orders are the truth; the gun is catching up to them.
 *
 * (1.21.11 splits this into extract + submit over a render state; 1.21.1 block entities render
 * immediately, so the slew bookkeeping and the draw share [render].)
 */
class CannonBlockEntityRenderer(ctx: BlockEntityRendererProvider.Context) :
    BlockEntityRenderer<CannonBlockEntity> {

    // The barrel spans a block past the breech the block entity sits on; without this the whole gun
    // barrel vanishes whenever the breech's own chunk section leaves the frustum while the muzzle's
    // section is still in view.
    override fun shouldRenderOffScreen(blockEntity: CannonBlockEntity): Boolean = true

    // (0.1.5) Vanilla's is 64 blocks, past which a ship showed no barrels. This is the one hook every path honours: vanilla
    // ashore, and VS2's own distance check for a gun on a ship, which never asks shouldRender on 1.21.11.
    override fun getViewDistance(): Int = EurekaConfig.CLIENT.cannonRenderDistance.coerceAtLeast(MIN_VIEW_DISTANCE)

    override fun shouldRender(blockEntity: CannonBlockEntity, cameraPos: Vec3): Boolean =
        (CannonSim.of(blockEntity.blockState) != CannonSim.NONE || blockEntity.simulationShown != CannonSim.NONE) &&
            super.shouldRender(blockEntity, cameraPos)

    // Reused across draws (render thread only), same idiom as the helm's wheel.
    private val scratchRotation = Quaternionf()
    private val scratchPos = Vector3d()

    /**
     * Whether this gun is far enough behind the viewer that drawing it cannot possibly matter.
     *
     * [shouldRenderOffScreen] above buys the barrel correctness at a real price: a global block entity is
     * exempt from SECTION culling entirely, so every gun on every loaded hull is re-tessellated every
     * frame whichever way the camera happens to be pointing. A profile of a 120-gun ship put this
     * renderer at 18.8 percent of a fully saturated render thread with shaders off -- the largest single
     * cost in the frame, and most of it guns behind the player's head.
     *
     * The obvious hook is `shouldRender`, and it does not work: VS2's own
     * `MixinBlockEntityRenderDispatcher` WRAPS that call and turns a false back into a true for any block
     * entity belonging to a ship inside its distance check. So the test has to live here, where nothing
     * can overrule it.
     *
     * A HALF-SPACE test rather than a cone, which is what makes it safe to do at all: anything behind the
     * plane through the camera cannot appear on screen at any field of view, so there is no angle to tune
     * and nothing to pop at the edge of vision as the ship swings. [CULL_MARGIN] then holds the plane a
     * few blocks back, which covers the barrel's own length and the fact that the position tested is the
     * breech rather than the muzzle.
     *
     * Ship guns live in the shipyard, so the render transform is applied first -- the same conversion
     * VS2's distance check performs, and for the same reason. Off a ship the two spaces are one.
     */
    private fun behindTheCamera(blockEntity: CannonBlockEntity): Boolean {
        if (!EurekaConfig.CLIENT.cannonBarrelCullBehindCamera) return false
        val away = fromCamera(blockEntity) ?: return false
        val look = Minecraft.getInstance().gameRenderer.mainCamera.lookVector
        return away.x * look.x() + away.y * look.y() + away.z * look.z() < -CULL_MARGIN
    }

    /** Where this gun stands in the world, from the camera. Null while either is not there yet. */
    private fun fromCamera(blockEntity: CannonBlockEntity): Vector3d? {
        val level = blockEntity.level ?: return null
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        if (!camera.isInitialized) return null

        val pos = blockEntity.blockPos
        scratchPos.set(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        (level.getLoadedShipManagingPos(pos) as? ClientShip)
            ?.renderTransform?.shipToWorld?.transformPosition(scratchPos)
        val eye = camera.position
        return scratchPos.sub(eye.x, eye.y, eye.z)
    }

    /**
     * Whether this gun is too far off to be worth drawing into the shadow map. That pass is handed every gun within
     * [getViewDistance], whichever way the camera looks, and a pack's map reaches nothing like so far.
     */
    private fun beyondShadows(blockEntity: CannonBlockEntity): Boolean =
        (fromCamera(blockEntity)?.lengthSquared() ?: 0.0) > SHADOW_DISTANCE * SHADOW_DISTANCE

    /**
     * How much of [gun] to draw now. What its block asks for, but a gun that has just gone back to blocks is drawn a moment
     * longer: its chunk is rebuilt behind the scenes and takes a few frames to show them, and without this it would blink.
     * For as long as both may be there it is drawn just behind them ([setBack]).
     */
    private fun drawnOf(gun: CannonBlockEntity, now: Long): CannonSim {
        val asked = CannonSim.of(gun.blockState)
        if (asked >= gun.simulationShown) {
            if (asked > gun.simulationShown) gun.simulationShownSince = now
            gun.simulationShown = asked
            gun.simulationShownUntil = now + LINGER_NANOS
        } else if (now >= gun.simulationShownUntil) {
            gun.simulationShown = asked
        }
        return gun.simulationShown
    }

    /** Whether [gun]'s blocks may be showing where it is drawn: it has only just stopped, or started, being blocks. */
    private fun changing(gun: CannonBlockEntity, now: Long): Boolean =
        CannonSim.of(gun.blockState) != gun.simulationShown || now - gun.simulationShownSince < LINGER_NANOS

    /**
     * Move what is drawn next a hair further from the camera, along the line of sight, so blocks standing in the same place
     * hide it instead of flickering with it. Every point stays where it was on the screen.
     */
    private fun setBack(poseStack: PoseStack) {
        poseStack.last().pose().scaleLocal(SET_BACK)
    }

    /** Move the drawn angles of [gun] on toward her pose, for the time since they were last moved. */
    private fun slew(gun: CannonBlockEntity, now: Long) {
        val asked = CannonSim.of(gun.blockState)
        val pitch = EurekaProperties.elevationDegrees(gun.elevation).toFloat()
        // A gun whose carriage is blocks stands straight, whatever it was doing a moment ago: never half and half.
        val swing = if (asked == CannonSim.WHOLE) EurekaProperties.traverseDegrees(gun.traverse).toFloat() else 0.0f
        val rate = EurekaConfig.CLIENT.cannonBarrelSlewDegreesPerSecond.toFloat()
        // Degrees since this gun was last drawn. A long gap (off-screen, dimension change) yields a step past the whole
        // remaining arc, which lands exactly on target -- the desired outcome.
        val step = rate * (now - gun.barrelPitchNanos) / 1e9f
        gun.barrelPitchShown = if (rate <= 0f || asked == CannonSim.NONE) pitch else toward(gun.barrelPitchShown, pitch, step)
        // A crew swings its gun on the tick it fires, by a whole 22.5 or 45 degrees, and the ball is away along the new line at
        // once: snapped, as it always was, or she would be seen to fire first and turn after. A player's presses are 5 each.
        val snap = rate <= 0f || asked != CannonSim.WHOLE || abs(swing - gun.barrelSwingAsked) >= CREW_SWING
        gun.barrelSwingShown = if (snap) swing else toward(gun.barrelSwingShown, swing, step)
        gun.barrelSwingAsked = swing
        gun.barrelPitchNanos = now
    }

    private fun toward(shown: Float, target: Float, step: Float): Float = when {
        shown.isNaN() -> target
        shown < target -> min(target, shown + step)
        else -> max(target, shown - step)
    }

    override fun render(
        blockEntity: CannonBlockEntity,
        partialTick: Float,
        poseStack: PoseStack,
        buffers: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int
    ) {
        val blockState = blockEntity.blockState
        if (!blockState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return
        val now = System.nanoTime()
        // Asked here as well as in shouldRender: for a gun on a ship VS2 turns that no into a yes.
        val drawn = drawnOf(blockEntity, now)
        if (drawn == CannonSim.NONE) return
        // The shadow map is the frame's other half, and a barrel drawn into it is a barrel paid for twice. See
        // [IrisShadowPass] for what skipping it costs and what it does not. A carriage that is drawn here still casts its
        // shadow, as the one made of blocks does -- from behind the viewer too, where a shadow can still fall into view.
        val shadowPass = IrisShadowPass.active()
        val withBarrel = !shadowPass || EurekaConfig.CLIENT.cannonBarrelCastsShadows
        if (!withBarrel && drawn != CannonSim.WHOLE) return
        if (if (shadowPass) beyondShadows(blockEntity) else behindTheCamera(blockEntity)) return
        slew(blockEntity, now)

        val facing = blockState.getValue(BlockStateProperties.HORIZONTAL_FACING)
        // The gun's swing, positive to the gunner's right.
        val swing = blockEntity.barrelSwingShown.toDouble()
        poseStack.pushPose()
        if (!shadowPass && changing(blockEntity, now)) setBack(poseStack)
        if (drawn == CannonSim.WHOLE) {
            val frontLight = blockEntity.level?.let { LevelRenderer.getLightColor(it, blockEntity.blockPos.relative(facing)) }
                ?: packedLight
            drawCarriage(facing, swing, poseStack, buffers, packedLight, frontLight)
        }
        if (withBarrel) drawBarrel(facing, swing, blockEntity.barrelPitchShown, poseStack, buffers, packedLight)
        poseStack.popPose()
    }

    private fun drawBarrel(
        facing: net.minecraft.core.Direction,
        swing: Double,
        pitch: Float,
        poseStack: PoseStack,
        buffers: MultiBufferSource,
        packedLight: Int
    ) {
        poseStack.pushPose()
        // Turn the barrel to the gun's facing about the block's vertical axis -- the same yaw the
        // blockstate applies to the carriage. The model's muzzle points -z, so north is zero and the
        // blockstate's clockwise "y" degrees are toYRot + 180; pose-stack rotation counts the other way.
        poseStack.translate(0.5, 0.0, 0.5)
        poseStack.mulPose(
            scratchRotation.setAngleAxis(
                (-(facing.toYRot() + 180.0 + swing) * Math.PI / 180.0).toFloat(),
                0.0f, 1.0f, 0.0f
            )
        )
        // To the trunnion, the axle the barrel pitches about: rear-local (0.5, 1.0, 0.3125), the
        // [8, 16, 5] the old baked models rotated their barrel elements around. The -0.1875 folds in
        // the -0.5 that undoes the yaw pivot above.
        poseStack.translate(0.0, 1.0, -0.1875)
        // Pitch to the drawn elevation. Same sign convention as element rotation: positive is muzzle up.
        poseStack.mulPose(
            scratchRotation.setAngleAxis((pitch * Math.PI / 180.0).toFloat(), 1.0f, 0.0f, 0.0f)
        )
        // Undo the trunnion, and half a block more on z: the barrel model is authored shifted +8 units
        // backward so the muzzle swell stays inside vanilla's [-16, 32] element range.
        poseStack.translate(-0.5, -1.0, -0.8125)
        // Pre-baked quads, not renderSingleBlock: a broadside of guns re-traversing the barrel model per
        // frame was ~11% of the render thread. See VirtualBlockRenderCache.
        VirtualBlockRenderCache.submit(buffers, poseStack, EurekaBlocks.CANNON_BARREL.get().defaultBlockState(), packedLight)
        poseStack.popPose()
    }

    /**
     * (0.1.4) The carriage of a gun that is all simulated, both halves: turned with the barrel on the rear block's vertical axis
     * -- the block the cart stands on, the barrel's own yaw pivot -- or left square to the deck when
     * cannonTraverseWholeGun is off. The front half stands a block ahead along the gun, the model's -z, lit by its own
     * block, as its baked half was.
     */
    private fun drawCarriage(
        facing: net.minecraft.core.Direction,
        traverse: Double,
        poseStack: PoseStack,
        buffers: MultiBufferSource,
        packedLight: Int,
        frontLight: Int
    ) {
        val turn = if (EurekaConfig.CLIENT.cannonTraverseWholeGun) traverse else 0.0
        poseStack.pushPose()
        poseStack.translate(0.5, 0.0, 0.5)
        poseStack.mulPose(
            scratchRotation.setAngleAxis((-(facing.toYRot() + 180.0 + turn) * Math.PI / 180.0).toFloat(), 0.0f, 1.0f, 0.0f)
        )
        poseStack.translate(-0.5, 0.0, -0.5)
        VirtualBlockRenderCache.submit(buffers, poseStack, EurekaBlocks.CANNON_CARRIAGE_REAR.get().defaultBlockState(), packedLight)
        poseStack.translate(0.0, 0.0, -1.0)
        VirtualBlockRenderCache.submit(buffers, poseStack, EurekaBlocks.CANNON_CARRIAGE_FRONT.get().defaultBlockState(), frontLight)
        poseStack.popPose()
    }

    private companion object {
        /**
         * How far behind the camera plane a gun must sit before it is dropped, in blocks.
         *
         * Covers the barrel reaching past the breech this position was taken from, plus a little slack,
         * so a gun whose muzzle is still just in shot is never the one that vanishes.
         */
        const val CULL_MARGIN = 6.0

        /** The least [getViewDistance] answers, whatever the config says: vanilla's own. */
        const val MIN_VIEW_DISTANCE = 64

        /** How long a gun goes on being drawn once it is blocks again, while its chunk is rebuilt. */
        const val LINGER_NANOS = 500_000_000L

        /** How much further off [setBack] puts a gun: 5 mm at 5 blocks, half a block at 500. */
        const val SET_BACK = 1.001f

        /** An order to swing this much further at once, in degrees, is a crew's and is drawn at once. */
        const val CREW_SWING = 12.0f

        /** How far off a drawn carriage still casts a shadow under a shader pack, in blocks. Few packs' maps reach so far. */
        const val SHADOW_DISTANCE = 256.0
    }
}
