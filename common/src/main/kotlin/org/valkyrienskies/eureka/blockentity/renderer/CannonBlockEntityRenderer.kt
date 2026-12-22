package org.valkyrienskies.eureka.blockentity.renderer

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.state.CameraRenderState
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
 * Only the rear half hosts the block entity, so exactly one barrel is submitted per gun.
 *
 * The drawn angles are not the ordered ones: they slew toward them at the config's
 * `cannonBarrelSlewDegreesPerSecond`, so an order visibly lays and (0.1.5) swings the gun (zero snaps it). The
 * bookkeeping lives on the block entity ([CannonBlockEntity.barrelPitchShown]), advanced here per frame off the wall
 * clock -- a gun that goes unrendered simply arrives at its target, which is also what a freshly loaded gun does (NaN
 * sentinel). Ballistics never look at any of this: CannonFire reads the pose itself, so a shot mid-slew flies at the
 * ordered angle. Orders are the truth; the gun is catching up to them.
 */
class CannonBlockEntityRenderer(ctx: BlockEntityRendererProvider.Context) :
    BlockEntityRenderer<CannonBlockEntity, CannonBlockEntityRenderer.CannonRenderState> {

    class CannonRenderState : BlockEntityRenderState() {
        /** (0.1.5) How much of the gun is drawn, and the angles it is drawn at, all worked out in extract. */
        @JvmField
        var drawn: CannonSim = CannonSim.NONE

        @JvmField
        var barrelPitch: Float = 0f

        /** Positive to the gunner's right, in degrees. */
        @JvmField
        var barrelSwing: Float = 0f

        /** Set in extract when the gun is behind the viewer; submit then emits nothing. */
        @JvmField
        var behindCamera: Boolean = false

        /** (0.1.5) Its blocks may be showing in the same place ([changing]). */
        @JvmField
        var changing: Boolean = false

        /** (0.1.4) Light at the block ahead of the breech, for the front half of a carriage drawn here. */
        @JvmField
        var frontLight: Int = 0
    }

    override fun createRenderState(): CannonRenderState = CannonRenderState()

    // The barrel spans a block past the breech the block entity sits on; without this the whole gun
    // barrel vanishes whenever the breech's own chunk section leaves the frustum while the muzzle's
    // section is still in view.
    override fun shouldRenderOffScreen(): Boolean = true

    // (0.1.5) Vanilla's is 64 blocks, past which a ship showed no barrels. This is the one hook every path honours: vanilla
    // ashore, and VS2's own distance check for a gun on a ship, which never asks shouldRender on 1.21.11.
    override fun getViewDistance(): Int = EurekaConfig.CLIENT.cannonRenderDistance.coerceAtLeast(MIN_VIEW_DISTANCE)

    override fun shouldRender(blockEntity: CannonBlockEntity, cameraPos: Vec3): Boolean =
        (CannonSim.of(blockEntity.blockState) != CannonSim.NONE || blockEntity.simulationShown != CannonSim.NONE) &&
            super.shouldRender(blockEntity, cameraPos)

    // Reused across submits (render thread only), same idiom as the helm's wheel.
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
     * A HALF-SPACE test rather than a cone, which is what makes it safe to do at all: anything behind the
     * plane through the camera cannot appear on screen at any field of view, so there is no angle to tune
     * and nothing to pop at the edge of vision as the ship swings. [CULL_MARGIN] then holds the plane a
     * few blocks back, which covers the barrel's own length and the fact that the position tested is the
     * breech rather than the muzzle.
     *
     * Asked in EXTRACT rather than in submit, where this branch belongs on this version: extract is handed
     * the camera position outright, and a gun ruled out here costs nothing further down the pipeline.
     *
     * Ship guns live in the shipyard, so the render transform is applied first -- the same conversion
     * VS2's own block entity distance check performs. Off a ship the two spaces are one.
     */
    private fun behindTheCamera(blockEntity: CannonBlockEntity, cameraPos: Vec3): Boolean {
        if (!EurekaConfig.CLIENT.cannonBarrelCullBehindCamera) return false
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        if (!camera.isInitialized) return false
        val away = fromCamera(blockEntity, cameraPos) ?: return false
        // forwardVector() on this branch; the backports spell the same thing getLookVector().
        val look = camera.forwardVector()
        return away.x * look.x() + away.y * look.y() + away.z * look.z() < -CULL_MARGIN
    }

    /** Where this gun stands in the world, from the camera. */
    private fun fromCamera(blockEntity: CannonBlockEntity, cameraPos: Vec3): Vector3d? {
        val level = blockEntity.level ?: return null
        val pos = blockEntity.blockPos
        scratchPos.set(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        (level.getLoadedShipManagingPos(pos) as? ClientShip)
            ?.renderTransform?.shipToWorld?.transformPosition(scratchPos)
        return scratchPos.sub(cameraPos.x, cameraPos.y, cameraPos.z)
    }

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

    override fun extractRenderState(
        blockEntity: CannonBlockEntity,
        state: CannonRenderState,
        partialTick: Float,
        cameraPos: Vec3,
        crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay?
    ) {
        super.extractRenderState(blockEntity, state, partialTick, cameraPos, crumblingOverlay)
        val now = System.nanoTime()
        // Asked here as well as in shouldRender, which VS2 does not consult for a gun on a ship.
        state.drawn = drawnOf(blockEntity, now)
        if (state.drawn == CannonSim.NONE) return
        slew(blockEntity, now)
        state.barrelPitch = blockEntity.barrelPitchShown
        state.barrelSwing = blockEntity.barrelSwingShown

        // A carriage is drawn in submit, its front half lit by its own block, as its baked half is.
        val blockState = blockEntity.blockState
        state.frontLight = state.lightCoords
        if (state.drawn == CannonSim.WHOLE && blockState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            val facing = blockState.getValue(BlockStateProperties.HORIZONTAL_FACING)
            blockEntity.level?.let { state.frontLight = LevelRenderer.getLightColor(it, blockEntity.blockPos.relative(facing)) }
        }
        state.behindCamera = behindTheCamera(blockEntity, cameraPos)
        state.changing = changing(blockEntity, now)
    }

    override fun submit(
        state: CannonRenderState,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        cameraState: CameraRenderState
    ) {
        if (state.drawn == CannonSim.NONE || !state.blockState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return
        // Iris draws the world twice and a barrel is a block entity, so every gun is tessellated
        // once for the camera and once for the sun. Asked HERE and not in extract, which is the whole
        // point: extract runs once a frame, before either pass, so it cannot tell them apart -- submit is
        // called per pass and can. Measured on 1.20.1 at 12.4% of the render thread under BLS, on top of the
        // 12.7% the main pass costs. See [IrisShadowPass] for what this gives up, which is only the muzzle.
        // A carriage that is drawn here still casts its shadow ashore, as the one made of blocks does -- from behind the
        // viewer too, where a shadow can still fall into view. Aboard a ship it casts none on this version: VS2 submits
        // a ship's block entities where Iris's shadow pass does not come by.
        val shadowPass = IrisShadowPass.active()
        val withBarrel = !shadowPass || EurekaConfig.CLIENT.cannonBarrelCastsShadows
        if (!shadowPass && state.behindCamera) return
        val facing = state.blockState.getValue(BlockStateProperties.HORIZONTAL_FACING)
        val swing = state.barrelSwing.toDouble()
        poseStack.pushPose()
        if (!shadowPass && state.changing) setBack(poseStack)
        if (state.drawn == CannonSim.WHOLE) {
            drawCarriage(facing, swing, poseStack, collector, state.lightCoords, state.frontLight)
        }
        if (withBarrel) drawBarrel(facing, swing, state.barrelPitch, poseStack, collector, state.lightCoords)
        poseStack.popPose()
    }

    private fun drawBarrel(
        facing: net.minecraft.core.Direction,
        swing: Double,
        pitch: Float,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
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
        // Pre-baked quads, not submitBlock: a broadside of guns re-traversing the barrel model per frame
        // was ~11% of the render thread. See VirtualBlockRenderCache.
        VirtualBlockRenderCache.submit(collector, poseStack, EurekaBlocks.CANNON_BARREL.get().defaultBlockState(), packedLight)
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
        collector: SubmitNodeCollector,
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
        VirtualBlockRenderCache.submit(collector, poseStack, EurekaBlocks.CANNON_CARRIAGE_REAR.get().defaultBlockState(), packedLight)
        poseStack.translate(0.0, 0.0, -1.0)
        VirtualBlockRenderCache.submit(collector, poseStack, EurekaBlocks.CANNON_CARRIAGE_FRONT.get().defaultBlockState(), frontLight)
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
    }
}
