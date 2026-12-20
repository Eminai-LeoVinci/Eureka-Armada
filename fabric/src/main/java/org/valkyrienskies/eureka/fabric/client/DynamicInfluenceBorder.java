package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShapeRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.primitives.AABBic;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.ship.ShipInfluence;
import org.valkyrienskies.mod.client.ShipDebugRender;
import org.valkyrienskies.mod.common.VSClientGameUtils;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.config.VSClientConfig;
import org.valkyrienskies.mod.common.util.ShipInfluenceOrientation;

/**
 * (0.1.4) The influence-border wireframe ({@code /vs influence-border true}, the VS2 port's switch) with each ship's own
 * dynamic border ({@link ShipInfluence#faceShift}). Drawn in place of the port's renderer while dynamicInfluence is on
 * (MixinShipInfluenceBorderRenderer), from inside that renderer's AFTER_ENTITIES callback.
 *
 * <p>The box is exactly the one ShipInfluence.insideBorder and the port's carry test use: the ship-space voxel box
 * grown per face, Front/Back/Left/Right following the helm (ShipInfluenceOrientation), the four sides and the top
 * shifted by her dynamic border, the bottom as configured. It is drawn under the ship's render transform so it turns
 * and tilts with the hull. Ported from 1.20.1's InfluenceBorder.render onto the line pipeline the port's own renderer
 * uses: on 1.21.11 that is ShapeRenderer.renderShape into RenderTypes.lines(), from Fabric's world-render context
 * (rendering.v1.world), with the port's colour and line width.
 *
 * <p>Java rather than Kotlin: the VS2 fabric jar this module builds against carries no Kotlin metadata, so its
 * extension properties (level.shipObjectWorld) are only reachable the Java way, as in ArmadaPocketOccluder.
 */
@Environment(EnvType.CLIENT)
public final class DynamicInfluenceBorder {

    // Slightly cyan blue, the port's own colour and line width (ARGB 0xFF0073FF), so the two views look alike.
    private static final int BORDER_COLOR_ARGB = 0xFF0073FF;
    private static final float LINE_WIDTH = 1.0f;

    private DynamicInfluenceBorder() {
    }

    public static void render(final WorldRenderContext context) {
        if (!ShipDebugRender.influenceBorder) return;

        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null) return;
        final PoseStack poseStack = context.matrices();
        final MultiBufferSource consumers = context.consumers();
        if (poseStack == null || consumers == null) return;
        final VertexConsumer consumer = consumers.getBuffer(RenderTypes.lines());

        // matrices() is camera-relative.
        final Vec3 cam = mc.gameRenderer.getMainCamera().position();

        // Read live each frame, so a command or a config edit shows at once.
        final VSClientConfig.Client cfg = VSClientConfig.CLIENT;

        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final AABBic box = ship.getShipAABB();
            if (box == null) continue;
            final double shift = ShipInfluence.faceShift(ship);

            // Same box as ShipInfluence.insideBorder; it can be lopsided, so it is centred on its own middle.
            final double[] h = ShipInfluenceOrientation.INSTANCE.horizontalExtents(
                ShipInfluenceOrientation.INSTANCE.forwardFor(ship.getId()),
                cfg.getInfluenceExtendFront() + shift, cfg.getInfluenceExtendBack() + shift,
                cfg.getInfluenceExtendLeft() + shift, cfg.getInfluenceExtendRight() + shift
            );
            final double minX = box.minX() - h[0];
            final double maxX = box.maxX() + h[1];
            final double minY = box.minY() - cfg.getInfluenceExtendBottom();
            final double maxY = box.maxY() + cfg.getInfluenceExtendTop() + shift;
            final double minZ = box.minZ() - h[2];
            final double maxZ = box.maxZ() + h[3];

            // Build the box around the origin (shipyard coordinates are huge, and floats lose precision there) and put
            // the centre back through the ship's render transform.
            final double cx = (minX + maxX) * 0.5;
            final double cy = (minY + maxY) * 0.5;
            final double cz = (minZ + maxZ) * 0.5;

            final ShipTransform xform = (ship instanceof final ClientShip cs) ? cs.getRenderTransform() : ship.getTransform();
            poseStack.pushPose();
            VSClientGameUtils.transformRenderWithShip(xform, poseStack, cx, cy, cz, cam.x, cam.y, cam.z);
            ShapeRenderer.renderShape(
                poseStack, consumer,
                Shapes.create(new AABB(minX - cx, minY - cy, minZ - cz, maxX - cx, maxY - cy, maxZ - cz)),
                0.0, 0.0, 0.0, BORDER_COLOR_ARGB, LINE_WIDTH
            );
            poseStack.popPose();
        }
    }
}
