package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.primitives.AABBdc;
import org.joml.primitives.AABBic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.EurekaMod;
import org.valkyrienskies.eureka.armada.SubFogSphere;

/**
 * (N45) The hull fog, and (N46) the sub surface fog: from aboard a ship, the sea seen past her hull is fogged as a
 * submarine's sphere fogs it from inside her, with the camera in air -- below the waterline in a hold, or above it
 * on a deck, however high. Vanilla rendering only.
 *
 * <p>Vanilla fogs the sea only for an eye under water, so a camera in a boat's hull air, on her deck, or in a surfaced
 * sub's air saw the sea past the glass with no fog at all. Here it is laid on after the fact: one full-screen pass
 * right before the world's water draws (MixinSodiumWorldRendererPocket, ahead of the pocket occluder, which keeps the
 * colour it puts back from there), reading the scene's depth. How much of each pixel's ray runs under the water
 * plane, less the start, is how much sea it looks through, and that much of it is fogged as vanilla's water fog
 * would be, by the sphere's start and end. The world's water, stained glass and the ship's glass draw over it after,
 * as they do over the sea. Nothing is drawn into the depth. From above the plane only a ray that crosses it over
 * water is fogged (the water mask, read around the camera), and from outside her box her own room is kept clear.
 *
 * <p>Which ship, and her measure: {@link SubFogClient#aboard}. A boat (dry hull air) takes the hull fog's radius, a
 * submarine (dry sub air) the sub surface fog's; the strengths and the plain start and end are the sub fog's. A
 * camera under water in a sub's air keeps her own sub fog, as before, and a camera in the sea itself gets the same
 * sphere through the water fog (SubFogClient.waterFog). A swimmer gets vanilla's sea.
 */
@Environment(EnvType.CLIENT)
public final class HullFogClient {

    private HullFogClient() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("HullFogClient");

    /** How long a ship's water plane is kept before her columns are read again. */
    private static final long PLANE_MS = 200L;
    /** The most blocks a column is climbed when the top of her box is under water already. */
    private static final int PLANE_CLIMB = 64;
    /** The pass's own uniform block: InvProjView, WaterColor, Plane, Screen, Mask, BoxMin, BoxMax (hull_fog.fsh). */
    private static final int UBO_SIZE = new Std140SizeCalculator().putMat4f().putVec4().putVec4().putVec4().putVec4()
        .putVec4().putVec4().get();
    /** (N45) The water mask's most texels a side. */
    private static final int MASK_MAX = 192;
    /** The most of its texels read in one frame. */
    private static final int MASK_SLICE = 4096;
    /** How long a water mask stands before the sea around the camera is read again. */
    private static final long MASK_MS = 1000L;
    /** Her box for a camera on her or in her: empty (min over max), so the shader keeps nothing of hers clear. */
    private static final float[] NO_BOX = {1.0e9f, 1.0e9f, 1.0e9f, -1.0e9f, -1.0e9f, -1.0e9f};

    // Why the pass stood down, for /vs sub-status, in plain words (the ship's own reasons are SubFogClient's).
    private static final String WHY_OFF = "switched off";
    private static final String WHY_BROKEN = "it could not draw, and stays off until the game restarts";
    private static final String WHY_SHADERPACK = "a shaderpack is in use";
    private static final String WHY_FABULOUS = "Fabulous graphics";
    private static final String WHY_IN_WATER = "the camera is in the water";
    private static final String WHY_IN_FLUID = "the camera is in lava or powder snow";
    private static final String WHY_SUB_FOG = "the camera is under water in her air: that is the sub fog's";
    private static final String WHY_BLIND = "Blindness or Darkness";
    private static final String WHY_DRY = "she is not in water";
    private static final String WHY_NO_TARGET = "the frame's colour and depth could not be read";
    private static final String WHY_MASK = "the sea around her is still being read";

    /** Set on the first failure; a broken pass must never take the frame down. */
    private static boolean broken = false;
    // The first frame each fog draws is logged, once a game.
    private static boolean loggedHull = false;
    private static boolean loggedSub = false;

    private static RenderPipeline pipeline;
    /** The full-screen quad, in clip space. Built once. */
    private static GpuBuffer quadBuffer;
    private static MappableRingBuffer ubo;

    // Each ship's water plane, kept PLANE_MS: its height, or NaN for none, and when it was read (ms). (0.1.5) By ship:
    // the shader fog asks after every submarine near in one frame, and one entry for all would be read again each time.
    private static final Long2ObjectOpenHashMap<double[]> PLANES = new Long2ObjectOpenHashMap<>();
    private static WeakReference<ClientLevel> planeLevel = new WeakReference<>(null);

    // (N45) The water mask: where the world holds water at the plane's height around the camera, one texel to a
    // square of blocks out to the render distance. Read into MASK_BYTES a slice a frame, then written to the texture
    // whole; until then the last one written stands, by its own place.
    private static final ByteBuffer MASK_BYTES = ByteBuffer.allocateDirect(MASK_MAX * MASK_MAX);
    private static WeakReference<ClientLevel> maskLevel = new WeakReference<>(null);
    private static GpuTexture maskTexture;
    private static GpuTextureView maskView;
    // The mask in the texture: texels a side, blocks a texel, its corner, the plane and the camera it was read for,
    // and when it was written.
    private static int maskN = 0;
    private static int maskS = 1;
    private static int maskX = 0;
    private static int maskZ = 0;
    private static double maskPlane = Double.NaN;
    private static double maskCamX = 0.0;
    private static double maskCamZ = 0.0;
    private static long maskMs = 0L;
    // The mask being read: the same, the block height it reads at, and how many texels are read.
    private static boolean reading = false;
    private static int readN = 0;
    private static int readS = 1;
    private static int readX = 0;
    private static int readZ = 0;
    private static int readY = 0;
    private static double readPlane = Double.NaN;
    private static double readCamX = 0.0;
    private static double readCamZ = 0.0;
    private static int readDone = 0;

    // What the last frame came to, for /vs sub-status.
    private static long statusMs = 0L;
    private static int statusSeq = 0;
    /** Null: the pass drew. */
    private static String statusWhy = null;
    private static int statusFlavour = SubFogClient.ABOARD_NONE;
    private static long statusShip = -1L;
    private static int statusCells = 0;
    private static double statusAbove = 0.0;
    private static int statusChunks = 0;
    private static double statusRadius = 0.0;
    private static double statusStart = 0.0;
    private static double statusEnd = 0.0;

    /**
     * Right before the world's translucent chunk layer draws (MixinSodiumWorldRendererPocket, TRANSLUCENT only, ahead
     * of the pocket occluder). [projection] and [modelView] are this frame's level matrices as Sodium has them, the
     * game renderer's own: read, never changed. [x], [y], [z] is the camera.
     */
    public static void beforeWorldTranslucent(final Matrix4fc projection, final Matrix4fc modelView,
        final double x, final double y, final double z) {
        // Iris draws the translucent layer a second time for its shadow map; nothing here belongs in it.
        if (SubAirClient.renderingShadowPass()) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.gameRenderer == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (!EurekaConfig.CLIENT.getHullFog() && !EurekaConfig.CLIENT.getSubmarineSurfaceFog()) {
            stand(now, WHY_OFF, SubFogClient.ABOARD_NONE);
            return;
        }
        if (broken) {
            stand(now, WHY_BROKEN, SubFogClient.ABOARD_NONE);
            return;
        }
        if (SubAirClient.shaderPackInUse()) {
            stand(now, WHY_SHADERPACK, SubFogClient.ABOARD_NONE);
            return;
        }
        // Fabulous graphics: the translucent layer, item entities and particles go into targets of their own and are
        // put together with the main one later, past this pass. Stand down, as the pocket occluder does.
        if (Minecraft.useShaderTransparency()) {
            stand(now, WHY_FABULOUS, SubFogClient.ABOARD_NONE);
            return;
        }
        // Everything from here on runs inside the guard: whatever goes wrong turns the pass off for the session,
        // logged once, and never reaches the frame.
        try {
            frame(mc, level, now, projection, modelView, x, y, z);
        } catch (final Throwable t) {
            fail(SubFogClient.ABOARD_NONE, t.getMessage() != null ? t.getMessage() : t.toString(), t);
            stand(now, WHY_BROKEN, SubFogClient.ABOARD_NONE);
        }
    }

    /** This frame's pass past the switches: who is aboard, her water plane, the fit, the mask and the draw. */
    private static void frame(final Minecraft mc, final ClientLevel level, final long now, final Matrix4fc projection,
        final Matrix4fc modelView, final double x, final double y, final double z) {
        final Camera camera = mc.gameRenderer.getMainCamera();
        // A camera in the sea has vanilla's water fog (or her sphere, SubFogClient.waterFog) already.
        final FogType fluid = camera.getFluidInCamera();
        if (fluid != FogType.NONE) {
            stand(now, fluid == FogType.WATER ? WHY_IN_WATER : WHY_IN_FLUID, SubFogClient.ABOARD_NONE);
            return;
        }
        // The sub fog is steered this frame: the camera is under water in her sub air, and her sphere is the fog.
        // (N46) With the sub fog switched off that case stays its own all the same: no fog here either.
        if (SubAirClient.fogPocket() || SubAirClient.cameraSubmergedInPocket()) {
            stand(now, WHY_SUB_FOG, SubFogClient.ABOARD_NONE);
            return;
        }
        if (SubFogClient.effectFog(camera)) {
            stand(now, WHY_BLIND, SubFogClient.ABOARD_NONE);
            return;
        }
        final SubFogClient.Aboard aboard = SubFogClient.aboardForPass(mc, level, now);
        if (aboard.flavour == SubFogClient.ABOARD_NONE) {
            stand(now, aboard.why, SubFogClient.ABOARD_NONE);
            return;
        }
        if (!SubFogClient.aboardOn(aboard.flavour)) {
            stand(now, WHY_OFF, aboard.flavour);
            return;
        }
        final double plane = waterPlane(level, aboard.ship, now);
        if (Double.isNaN(plane)) {
            stand(now, WHY_DRY, aboard.flavour);
            return;
        }
        // From on her or in her (her box grown by a block) the start is held past her interior, so nothing in her
        // is fogged; from farther out, a third-person camera, it is not.
        final AABBdc box = aboard.ship instanceof final ClientShip cs ? cs.getRenderAABB()
            : aboard.ship.getWorldAABB();
        final boolean inPocket = x >= box.minX() - 1.0 && x <= box.maxX() + 1.0 && y >= box.minY() - 1.0
            && y <= box.maxY() + 1.0 && z >= box.minZ() - 1.0 && z <= box.maxZ() + 1.0;
        final double cameraDistance = aboard.centre.distance(x, y, z);
        final int chunks = SubFogClient.aboardChunks(aboard.flavour);
        // No cap on the end: the pass fogs whatever the depth holds, out to the horizon and Voxy's terrain.
        final double[] fog = SubFogClient.aboardFit(aboard, cameraDistance, inPocket, Double.POSITIVE_INFINITY);
        final float[] water = waterColor(mc, level, camera, y);
        // (N45) For that third-person camera her box, relative to it, is kept clear in the shader instead (the fit is
        // left as it is, so the sea's fog is too); from on her or in her the box is empty and changes nothing.
        final float[] own = inPocket ? NO_BOX : new float[] {(float) (box.minX() - x), (float) (box.minY() - y),
            (float) (box.minZ() - z), (float) (box.maxX() - x), (float) (box.maxY() - y), (float) (box.maxZ() - z)};
        try {
            if (!waterMask(mc, level, x, z, plane, now)) {
                stand(now, WHY_MASK, aboard.flavour);
                return;
            }
            final String why = draw(projection, modelView, water, plane - y, fog[0], fog[1], x - maskX, z - maskZ,
                own);
            if (why != null) {
                stand(now, why, aboard.flavour);
                return;
            }
        } catch (final Throwable t) {
            fail(aboard.flavour, t.getMessage() != null ? t.getMessage() : t.toString(), t);
            stand(now, WHY_BROKEN, aboard.flavour);
            return;
        }
        statusMs = now;
        statusSeq = SubFogClient.settingsSeq();
        statusWhy = null;
        statusFlavour = aboard.flavour;
        statusShip = aboard.ship.getId();
        statusCells = aboard.cells;
        statusAbove = y - plane;
        statusChunks = chunks;
        statusRadius = chunks > 0 ? SubFogSphere.radius(aboard.hull, chunks) : 0.0;
        statusStart = fog[0];
        statusEnd = fog[1];
        final boolean hull = aboard.flavour == SubFogClient.ABOARD_HULL;
        if (hull ? !loggedHull : !loggedSub) {
            if (hull) {
                loggedHull = true;
            } else {
                loggedSub = true;
            }
            LOGGER.info("{} is on: aboard ship {} the sea is fogged from {} to {} blocks (radius {} chunks).",
                hull ? "Hull fog" : "Sub surface fog", statusShip, Math.round(fog[0]), Math.round(fog[1]), chunks);
        }
    }

    /** The frame stood down, and why; [flavour] is the aboard ship's, if she was found. */
    private static void stand(final long now, final String why, final int flavour) {
        statusMs = now;
        statusSeq = SubFogClient.settingsSeq();
        statusWhy = why;
        statusFlavour = flavour;
    }

    private static void fail(final int flavour, final String what, final Throwable t) {
        broken = true;
        LOGGER.warn("{} could not draw: {}. It stays off until the game restarts.",
            flavour == SubFogClient.ABOARD_HULL ? "Hull fog" : flavour == SubFogClient.ABOARD_SUB ? "Sub surface fog"
                : "Hull fog and sub surface fog", what, t);
    }

    /**
     * The pass itself, colour only, over the live target: no depth attachment, so the live depth is read as a
     * texture and nothing writes it. RGB blends the water colour in by the pixel's fog; alpha is left alone. Each
     * Blaze3D pass sets the state it needs itself, Sodium's draw next included. [maskU], [maskV] is the camera's
     * place on the water mask in blocks (from its corner); [own] her box relative to the camera, min then max, kept
     * clear. Returns why it did not draw, or null.
     */
    private static String draw(final Matrix4fc projection, final Matrix4fc modelView, final float[] water,
        final double hRel, final double start, final double end, final double maskU, final double maskV,
        final float[] own) {
        final GpuTextureView depth = liveDepth();
        final GpuTextureView color = liveColor();
        if (depth == null || color == null) {
            return WHY_NO_TARGET;
        }
        final int w = color.texture().getWidth(0);
        final int h = color.texture().getHeight(0);
        if (w <= 0 || h <= 0 || depth.texture().getWidth(0) != w || depth.texture().getHeight(0) != h) {
            return WHY_NO_TARGET;
        }
        final RenderPipeline pipe = pipeline();
        // Compiled once and kept by the device (again after a resource reload): a shader that did not compile
        // would leave every draw a silent no-op.
        if (!RenderSystem.getDevice().precompilePipeline(pipe).isValid()) {
            throw new IllegalStateException("its shader did not compile (see the error above)");
        }
        ensureQuad();
        if (ubo == null) {
            ubo = new MappableRingBuffer(() -> "armada_hull_fog_info",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, UBO_SIZE);
        }
        // Copies first: the matrices are the game renderer's own. The model-view is the camera's rotation alone, so
        // the inverse takes clip space straight to the camera-relative position on world axes.
        final Matrix4f inverse = new Matrix4f(new Matrix4d(projection).mul(new Matrix4d(modelView)).invert());
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        try (GpuBuffer.MappedView view = encoder.mapBuffer(ubo.currentBuffer(), false, true)) {
            Std140Builder.intoBuffer(view.data())
                .putMat4f(inverse)
                .putVec4(water[0], water[1], water[2], 1.0f)
                .putVec4((float) hRel, (float) start, (float) end, 0.0f)
                .putVec4(w, h, 0.0f, 0.0f)
                .putVec4((float) maskU, (float) maskV, (float) (1.0 / ((double) maskN * maskS)), 0.0f)
                .putVec4(own[0], own[1], own[2], 0.0f)
                .putVec4(own[3], own[4], own[5], 0.0f);
        }
        // Fetched before the pass opens: growing the shared buffer maps it, which an open pass forbids.
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_hull_fog", color, OptionalInt.empty(), null,
            OptionalDouble.empty())) {
            pass.setPipeline(pipe);
            // The frame's Fog block among them: the air's fog the scene was drawn with.
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("HullFogInfo", ubo.currentBuffer());
            pass.bindTexture("SceneDepth", depth, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            // Linear: a shore comes out soft, not in blocks of the mask's texels.
            pass.bindTexture("WaterMask", maskView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        ubo.rotate();
        return null;
    }

    /**
     * The sea's fog colour as vanilla's fog renderer works it out for an eye under water, worked out here for a camera
     * in air (vanilla's own is the air's then): the biome blend of the water fog colour around the camera, darkened
     * near the void and by a boss's darkening. No water-vision brightening: the eye is not in water.
     */
    private static float[] waterColor(final Minecraft mc, final ClientLevel level, final Camera camera,
        final double camY) {
        final float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        final int argb = camera.attributeProbe().getValue(EnvironmentAttributes.WATER_FOG_COLOR, partial);
        float r = ARGB.redFloat(argb);
        float g = ARGB.greenFloat(argb);
        float b = ARGB.blueFloat(argb);
        final float onset = level.getLevelData().voidDarknessOnsetRange();
        final float dark = Mth.clamp((onset + level.getMinY() - (float) camY) / onset, 0.0F, 1.0F);
        if (dark > 0.0F) {
            final float keep = Mth.square(1.0F - dark);
            r *= keep;
            g *= keep;
            b *= keep;
        }
        // GameRenderer hands the fog renderer this amount at its own partial tick.
        final float darken =
            mc.gameRenderer.getDarkenWorldAmount(mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
        if (darken > 0.0F) {
            r = Mth.lerp(darken, r, r * 0.7F);
            g = Mth.lerp(darken, g, g * 0.6F);
            b = Mth.lerp(darken, b, b * 0.6F);
        }
        return new float[] {r, g, b};
    }

    /**
     * The world height of the sea's surface the ship floats in, or NaN when she is not in water. Read off the WORLD
     * columns at the middle and the edges (half a block in) of her render box, 3 x 3 of them, as SubAir.findWaterline
     * does on the server: from a block over her top down to a block under her keel, the first water found gives the
     * surface; a column already in water at her top climbs to the last water block. (N45) Only water she floats in
     * counts: see {@link #columnSurface}. The highest surface wins, so a dry spot under her (an assembly's bubble)
     * does not pull it down. A ship's own blocks are in the shipyard, so only the sea is seen. Kept PLANE_MS for her.
     * (0.1.5) Package-private: the shader fog asks for it under a pack ({@link SubFogClient#waterPlane}).
     */
    static double waterPlane(final ClientLevel level, final LoadedShip ship, final long now) {
        if (planeLevel.get() != level) {
            planeLevel = new WeakReference<>(level);
            PLANES.clear();
        }
        double[] plane = PLANES.get(ship.getId());
        if (plane != null && now - (long) plane[1] < PLANE_MS) {
            return plane[0];
        }
        final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
        final int top = (int) Math.ceil(box.maxY()) + 1;
        final int bottom = (int) Math.floor(box.minY()) - 1;
        // Her keel: the middle of her lowest voxel layer in the render pose, not the heeled box's lowest
        // corner (her voxel box's max is exclusive). Where she is afloat it is the block her keel is in, however near
        // its top she rides, so a lone source a block over the sea is never hers. Where she rests on something it
        // takes six tenths of slack, and water at her keel's height must then be two deep (no bucket on the beach).
        final AABBic vox = ship.getShipAABB();
        final int keel;
        final boolean keelWet;
        if (vox != null) {
            final ShipTransform xf = ship instanceof final ClientShip c ? c.getRenderTransform() : ship.getTransform();
            final Vector3d k = xf.getShipToWorld().transformPosition((vox.minX() + vox.maxX()) * 0.5, vox.minY(),
                (vox.minZ() + vox.maxZ()) * 0.5, new Vector3d());
            final BlockPos lo = BlockPos.containing(k.x, k.y, k.z);
            if (seaBlock(level, lo)) {
                // Afloat: her keel's own block is open sea water, and that block is her keel's, however near its top
                // she rides.
                keel = lo.getY();
                keelWet = true;
            } else {
                // Resting on something (the seabed, the ground, a slab): six tenths of slack for contact and slab
                // keels.
                keel = (int) Math.floor(k.y + 0.6);
                keelWet = seaBlock(level, BlockPos.containing(k.x, keel, k.z));
            }
        } else {
            keel = (int) Math.floor(box.minY());
            keelWet = true;
        }
        final int[] xs = {(int) Math.floor((box.minX() + box.maxX()) * 0.5), (int) Math.floor(box.minX() + 0.5),
            (int) Math.floor(box.maxX() - 0.5)};
        final int[] zs = {(int) Math.floor((box.minZ() + box.maxZ()) * 0.5), (int) Math.floor(box.minZ() + 0.5),
            (int) Math.floor(box.maxZ() - 0.5)};
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        double best = Double.NaN;
        // (0.1.5) Whether that surface has air over it (openPlane).
        boolean open = false;
        for (final int x : xs) {
            for (final int z : zs) {
                final double surface = columnSurface(level, cursor, x, z, top, bottom, keel, keelWet);
                if (!Double.isNaN(surface) && (Double.isNaN(best) || surface > best)) {
                    best = surface;
                    open = false;
                }
                open |= surface == best
                    && level.getBlockState(cursor.set(x, (int) Math.floor(surface + 0.5), z)).isAir();
            }
        }
        if (plane == null) {
            plane = new double[] {Double.NaN, 0.0, Double.NaN};
            PLANES.put(ship.getId(), plane);
        }
        plane[0] = best;
        plane[1] = now;
        if (open || Double.isNaN(best)) {
            plane[2] = best;
        }
        return best;
    }

    /**
     * (0.1.5) The height her water last ended at air at, NaN when it has not since she was last in any: her plane itself
     * ({@link #waterPlane}), but where that was followed up to a roof (a cave, a ledge, ice) or not all the way up a deep
     * sea. The shader fog's alone.
     */
    static double openPlane(final LoadedShip ship) {
        final double[] plane = PLANES.get(ship.getId());
        return plane == null ? Double.NaN : plane[2];
    }

    /** (0.1.5) Drops the water planes not read for {@code forgetMs} ({@link SubFogClient#sweep}). */
    static void sweepPlanes(final long now, final long forgetMs) {
        PLANES.values().removeIf(plane -> now - (long) plane[1] > forgetMs);
    }

    /**
     * One column's water surface between [top] and [bottom], or NaN (see {@link #waterPlane}). (N45) The surface is
     * source water: running water (a waterfall, its lip, a flowing strip on the sea) is passed over and never climbed.
     * And the source water must run down from there unbroken to her keel block [keel] (two deep where it all lies
     * under her keel), so a lone waterlogged block, a pond up a cliff or a river stepping down beside her is not taken
     * for the sea; the sea under her or around her is.
     */
    private static double columnSurface(final ClientLevel level, final BlockPos.MutableBlockPos cursor, final int x,
        final int z, final int top, final int bottom, final int keel, final boolean keelWet) {
        cursor.set(x, top, z);
        if (!level.hasChunkAt(cursor)) {
            return Double.NaN;
        }
        int surface = Integer.MIN_VALUE;
        if (stillWater(level.getFluidState(cursor))) {
            // Under water at her top already: climb to the last still water block.
            int y = top;
            for (int step = 0; step < PLANE_CLIMB; step++) {
                cursor.set(x, y + 1, z);
                if (!stillWater(level.getFluidState(cursor))) {
                    break;
                }
                y++;
            }
            surface = y;
        } else {
            for (int y = top - 1; y >= bottom; y--) {
                cursor.set(x, y, z);
                if (stillWater(level.getFluidState(cursor))) {
                    surface = y;
                    break;
                }
            }
            if (surface == Integer.MIN_VALUE) {
                return Double.NaN;
            }
        }
        // Down from the surface (from her top, past a climb) while it is source water: it must reach her keel.
        int low = Math.min(surface, top);
        while (low > keel) {
            cursor.set(x, low - 1, z);
            if (!stillWater(level.getFluidState(cursor))) {
                break;
            }
            low--;
        }
        if (low > keel) {
            return Double.NaN;
        }
        if (surface < keel || (surface == keel && !keelWet)) {
            // Water at or under the keel of a ship not afloat in it (a hull on land over a waterlogged block): it
            // must be two deep at least.
            cursor.set(x, surface - 1, z);
            if (!stillWater(level.getFluidState(cursor))) {
                return Double.NaN;
            }
        }
        cursor.set(x, surface, z);
        return surface + level.getFluidState(cursor).getHeight(level, cursor);
    }

    /** Standing water: a source (the sea, a lake, river water, a waterlogged block, kelp, a bubble column). */
    private static boolean stillWater(final FluidState fluid) {
        return fluid.is(FluidTags.WATER) && fluid.isSource();
    }

    /**
     * (N45/N46 round 6) Open sea water at [p]: standing water in a block with nothing to collide with, and more of it
     * beside or under it. A lone source (a poured bucket, a waterlogged sign on a beach, a puddle under a hull on land)
     * does not vouch for itself, and a waterlogged slab, stair, trapdoor or leaves block (a dock) is not open sea.
     */
    private static boolean seaBlock(final ClientLevel level, final BlockPos p) {
        if (!stillWater(level.getFluidState(p)) || !level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
            return false;
        }
        return stillWater(level.getFluidState(p.below())) || stillWater(level.getFluidState(p.north()))
            || stillWater(level.getFluidState(p.south())) || stillWater(level.getFluidState(p.east()))
            || stillWater(level.getFluidState(p.west()));
    }

    /**
     * (N45) Moves the water mask on by a slice, and returns whether there is one to draw with. A new one is started
     * when the camera has gone two texels from the middle of the last, the plane has moved more than a tenth of a
     * block, or the last is MASK_MS old; a finished one is written to the texture. Runs with no render pass open.
     */
    private static boolean waterMask(final Minecraft mc, final ClientLevel level, final double camX, final double camZ,
        final double plane, final long now) {
        if (maskLevel.get() != level) {
            // A new world: the old mask, and one half read, are of another place.
            freeMask();
            reading = false;
            maskLevel = new WeakReference<>(level);
        }
        if (!reading && (maskView == null || Math.hypot(camX - maskCamX, camZ - maskCamZ) >= 2.0 * maskS
            || Math.abs(plane - maskPlane) > 0.1 || now - maskMs >= MASK_MS)) {
            // Centred on the camera, out to the render distance, at most MASK_MAX texels a side; the corner on whole
            // texels.
            final int half = mc.options.getEffectiveRenderDistance() * 16;
            readS = Math.max(1, Mth.ceil(2.0 * half / MASK_MAX));
            readN = Math.min(MASK_MAX, Mth.ceil(2.0 * half / readS));
            readX = Math.floorDiv(Mth.floor(camX) - half, readS) * readS;
            readZ = Math.floorDiv(Mth.floor(camZ) - half, readS) * readS;
            readY = Mth.floor(plane - 0.5);
            readPlane = plane;
            readCamX = camX;
            readCamZ = camZ;
            readDone = 0;
            reading = true;
        }
        if (reading) {
            readMask(level);
            if (readDone >= readN * readN) {
                writeMask(now);
                reading = false;
            }
        }
        return maskView != null;
    }

    /**
     * The next MASK_SLICE texels of the mask being read: 255 where the world holds water at the plane's height in the
     * texel's middle column, 0 over land and unloaded ground. Read off each chunk, not through the level per block.
     */
    private static void readMask(final ClientLevel level) {
        final int last = Math.min(readN * readN, readDone + MASK_SLICE);
        final int middle = readS >> 1;
        LevelChunk chunk = null;
        int chunkX = Integer.MIN_VALUE;
        int chunkZ = Integer.MIN_VALUE;
        for (int i = readDone; i < last; i++) {
            final int bx = readX + (i % readN) * readS + middle;
            final int bz = readZ + (i / readN) * readS + middle;
            if ((bx >> 4) != chunkX || (bz >> 4) != chunkZ) {
                chunkX = bx >> 4;
                chunkZ = bz >> 4;
                chunk = level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
            }
            final boolean wet = chunk != null && chunk.getFluidState(bx, readY, bz).is(FluidTags.WATER);
            MASK_BYTES.put(i, wet ? (byte) 255 : (byte) 0);
        }
        readDone = last;
    }

    /** Writes the finished mask to the texture (made anew when its size changed) and draws with it from now on. */
    private static void writeMask(final long now) {
        final GpuDevice device = RenderSystem.getDevice();
        if (maskView == null || maskN != readN) {
            freeMask();
            maskTexture = device.createTexture(() -> "armada_hull_fog_mask",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST, TextureFormat.RED8, readN, readN, 1, 1);
            maskView = device.createTextureView(maskTexture);
        }
        MASK_BYTES.clear();
        device.createCommandEncoder().writeToTexture(maskTexture, MASK_BYTES, NativeImage.Format.LUMINANCE, 0, 0, 0, 0,
            readN, readN);
        maskN = readN;
        maskS = readS;
        maskX = readX;
        maskZ = readZ;
        maskPlane = readPlane;
        maskCamX = readCamX;
        maskCamZ = readCamZ;
        maskMs = now;
    }

    /** Closes the mask's texture: for a new world, or before one of another size. */
    private static void freeMask() {
        if (maskTexture != null) {
            maskTexture.close();
            maskTexture = null;
        }
        if (maskView != null) {
            maskView.close();
            maskView = null;
        }
        maskN = 0;
    }

    /** Honour the target overrides exactly as vanilla does (as the pocket occluder does). */
    private static GpuTextureView liveDepth() {
        final RenderTarget target = OutputTarget.MAIN_TARGET.getRenderTarget();
        if (RenderSystem.outputDepthTextureOverride != null) {
            return RenderSystem.outputDepthTextureOverride;
        }
        return target.useDepth ? target.getDepthTextureView() : null;
    }

    private static GpuTextureView liveColor() {
        final RenderTarget target = OutputTarget.MAIN_TARGET.getRenderTarget();
        return RenderSystem.outputColorTextureOverride != null
            ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
    }

    private static void ensureQuad() {
        if (quadBuffer != null) {
            return;
        }
        try (ByteBufferBuilder byteBuilder = new ByteBufferBuilder(256)) {
            final BufferBuilder builder =
                new BufferBuilder(byteBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
            builder.addVertex(-1.0f, -1.0f, 0.0f);
            builder.addVertex(1.0f, -1.0f, 0.0f);
            builder.addVertex(1.0f, 1.0f, 0.0f);
            builder.addVertex(-1.0f, 1.0f, 0.0f);
            try (MeshData data = builder.buildOrThrow()) {
                quadBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "armada_hull_fog_quad", GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
            }
        }
    }

    /**
     * The full-screen fog. No depth test and no depth write: the depth is only read, as a texture. RGB blends by the
     * fragment's alpha, which is the fog the water adds there; the target's alpha is not written.
     */
    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            pipeline = RenderPipeline.builder()
                .withLocation("armada/hull_fog")
                .withVertexShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/hull_fog"))
                .withFragmentShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/hull_fog"))
                .withSampler("SceneDepth")
                .withSampler("WaterMask")
                .withUniform("Fog", UniformType.UNIFORM_BUFFER)
                .withUniform("HullFogInfo", UniformType.UNIFORM_BUFFER)
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withDepthWrite(false)
                .withCull(false)
                .withBlend(BlendFunction.TRANSLUCENT)
                .withColorWrite(true, false)
                .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.QUADS)
                .build();
        }
        return pipeline;
    }

    /** One line for /vs sub-status: the hull fog's ([hull]) or the sub surface fog's state in the last frame. */
    public static String describe(final boolean hull) {
        final int flavour = hull ? SubFogClient.ABOARD_HULL : SubFogClient.ABOARD_SUB;
        if (!SubFogClient.aboardOn(flavour)) {
            return "not in use (" + WHY_OFF + ").";
        }
        if (broken) {
            return "not in use (" + WHY_BROKEN + ").";
        }
        // (0.1.5) Under a shaderpack it never draws, whatever was just set: its counterpart there is the one to look at.
        if (SubAirClient.shaderPackInUse()) {
            return "not in use (a shaderpack is in use: see Shader " + (hull ? "hull fog" : "sub fog 2") + ").";
        }
        final long now = System.currentTimeMillis();
        if (now - statusMs > 2_000L) {
            return "not in use (no frame drawn lately).";
        }
        if (statusSeq != SubFogClient.settingsSeq()) {
            // The last frame was set up before the change: its numbers are the old settings'.
            return "changed, it applies from the next frame (run /vs sub-status again to see it).";
        }
        if (statusWhy == null && statusFlavour == flavour) {
            final double above = statusAbove;
            return String.format(Locale.ROOT, "on, ship %d (%d cells of %s), camera %.1f blocks %s the water, "
                + "radius %d chunks (%s), fog %.1f..%.1f.", statusShip, statusCells, hull ? "hull air" : "sub air",
                Math.abs(above), above >= 0.0 ? "above" : "below", statusChunks, statusChunks > 0
                ? String.format(Locale.ROOT, "%.0f blocks", statusRadius) : "the plain sea", statusStart, statusEnd);
        }
        if (WHY_IN_WATER.equals(statusWhy) && SubFogClient.aboardWaterFlavour(now) == flavour) {
            return "in the water fog: the camera is in the sea while aboard her (see Vanilla fog sphere).";
        }
        if (statusFlavour != SubFogClient.ABOARD_NONE && statusFlavour != flavour) {
            return hull ? "not in use (aboard a submarine: the sub surface fog is hers)."
                : "not in use (aboard a boat: the hull fog is hers).";
        }
        return "not in use (" + statusWhy + ").";
    }
}
