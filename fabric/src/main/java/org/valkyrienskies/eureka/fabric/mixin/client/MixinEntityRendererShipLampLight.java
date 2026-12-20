package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.QueryableShipData;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

/**
 * (0.1.4) Ship lamps light the mobs around her: a fish, squid or drowned swimming beside a lit submarine, or a mob
 * walking past a lantern-hung hull, is drawn lit (the client setting shipLampsLightMobs).
 *
 * <p>A ship's lamps live in the shipyard with the rest of her blocks, so the world around her never sees their light.
 * Armada's MixinEntityRendererShipLight (common; official VS2 2.4.11 has no entity_ship_light of its own, javap) fixes
 * that for whatever stands INSIDE her world box: it samples BLOCK light at the entity's shipyard cell and keeps the brighter of world and ship. Its test is a
 * point in her box, so a fish a block outside her hull got nothing. Here the box is grown by the farthest a block light
 * reaches (15 of her blocks) and the same sample is taken: the light a lamp spreads into the shipyard air around her
 * hull (the shipyard holds no water) is what the mob takes, so it fades with distance and her hull shades it exactly as
 * it shades her deck, while her glass lets it out. Entities only: the seabed, kelp and every other world block stay
 * dark (a dynamic-lights system would be needed for those), and nothing but the drawing changes (spawning and growth
 * still read the world).
 *
 * <p>Same sample as that hook's, for the same reason: the probe at partial tick 1.0 (this tick's logical position)
 * through her ticked transform, both "this tick", so a mob standing still relative to a moving ship reads the same
 * cell every frame instead of flickering by the sub-tick render-vs-physics gap. A ship-seat rider is left to that
 * hook, which reads the seat's frame-stable mount cell; run through the transform here he would flicker again.
 *
 * <p>Runs after that hook (priority 1500 against its default 1000), though either order gives the same answer:
 * both take the maximum. Cost per drawn entity: nothing past the switch while no ship is loaded or the entity is
 * already at full block light (on fire, a glowing renderer that calls up); else a box test per loaded ship, and one
 * transform and one light read per ship within reach -- no list or box built per call, unlike that hook's lookup. The
 * ship-seat test runs only once some ship is within reach.
 * Renderers that override getBlockLightLevel without calling up (glow squid, blaze, vex, allay: full bright anyway)
 * are not reached, as with that hook. 1.20.1: same target and descriptor, getBlockLightLevel(Entity, BlockPos)I, and
 * the same VS2 calls (getShipObjectWorld(ClientLevel).getLoadedShips(), getShipMountedToData, getDimensionId), javap'd
 * on the merged 1.20.1 jar and official VS2 2.4.11 / vs-core 1.1.0.
 */
@Mixin(value = EntityRenderer.class, priority = 1500)
public abstract class MixinEntityRendererShipLampLight {

    /** How far past her block box a lamp's light can reach: a light level falls by one per block from at most 15. */
    @Unique
    private static final double VS_EUREKA_LAMP_REACH = 15.0;

    @ModifyReturnValue(method = "getBlockLightLevel", at = @At("RETURN"))
    private int vs_eureka$shipLampLight(final int original, final Entity entity, final BlockPos worldPos) {
        if (original >= 15 || !EurekaConfig.CLIENT.getShipLampsLightMobs()) return original;
        final Level level = entity.level();
        if (!(level instanceof final ClientLevel clientLevel)) return original;
        final QueryableShipData<ClientShip> ships = VSGameUtilsKt.getShipObjectWorld(clientLevel).getLoadedShips();
        if (ships.isEmpty()) return original;

        final Vec3 probe = entity.getLightProbePosition(1.0F);
        String dimension = null;
        Vector3d local = null;
        BlockPos.MutableBlockPos cell = null;
        int best = original;
        for (final ClientShip ship : ships) {
            final ShipTransform xform = ship.getTransform();
            // The reach is 15 of HER blocks: a ship drawn larger than life throws her light farther in the world.
            final Vector3dc scaling = xform.getShipToWorldScaling();
            final double r = VS_EUREKA_LAMP_REACH
                * Math.max(1.0, Math.max(scaling.x(), Math.max(scaling.y(), scaling.z())));
            final AABBdc box = ship.getWorldAABB();
            if (probe.x < box.minX() - r || probe.x > box.maxX() + r || probe.y < box.minY() - r
                || probe.y > box.maxY() + r || probe.z < box.minZ() - r || probe.z > box.maxZ() + r) {
                continue;
            }
            if (local == null) {
                // First ship within reach. A ship-seat rider (the helm, a gunner's seat) is left to the inside hook,
                // which lights him at his seat; getShipMountedToData is non-null only for a ship mount, so a world boat
                // or horse returns null and its rider is lit like anyone.
                if (entity.getVehicle() != null && VSGameUtilsKt.getShipMountedToData(entity, null) != null) {
                    return original;
                }
                dimension = VSGameUtilsKt.getDimensionId(level);
                local = new Vector3d();
                cell = new BlockPos.MutableBlockPos();
            }
            // Same dimension filter as VS2's own lookup (allShips.getIntersecting(box, dimensionId)).
            if (!dimension.equals(ship.getChunkClaimDimension())) continue;
            xform.getWorldToShip().transformPosition(probe.x, probe.y, probe.z, local);
            cell.set(Mth.floor(local.x), Mth.floor(local.y), Mth.floor(local.z));
            final int lamp = level.getBrightness(LightLayer.BLOCK, cell);
            if (lamp > best) {
                best = lamp;
                if (best >= 15) break;
            }
        }
        return best;
    }
}
