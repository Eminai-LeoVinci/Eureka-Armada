package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Predicate;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaBlocks;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.EurekaMod;
import org.valkyrienskies.eureka.armada.SubAir;
import org.valkyrienskies.mod.common.VSClientGameUtils;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.render.ShipRenderHooks;
import org.valkyrienskies.mod.mixinducks.client.world.ClientChunkCacheDuck;

/**
 * Removes the world's water from inside a submarine's dry pocket -- and only from inside it.
 *
 * <h2>The problem</h2>
 * The sea surface that cuts through a hull at the waterline lives in the world's chunk mesh, which does not
 * re-bake as a ship moves through it, so it cannot be culled at bake time, and every chunk pipeline (vanilla,
 * Sodium, Iris) draws it. From inside the cabin that is a sheet of water at knee height.
 *
 * <h2>Why not a depth pre-pass</h2>
 * The first builds of this (after m3t4f1v3's {@code ShipPocketWorldWaterOccluder}) wrote near depth for every
 * submerged pocket voxel before the translucent pass so water inside the pocket z-failed. Depth is one value per
 * pixel, so that culled EVERYTHING behind a pocket face along the ray: the sea beyond the far wall from
 * inside, the surface above the roof of a shallow submerged hull, the sea past a hull looked through from
 * outside. It also had to decide per voxel whether it was "submerged", and that set flickered as the hull
 * bobbed across voxel boundaries.
 *
 * <h2>What this does instead: undo the water, per pixel, only where it landed inside the pocket</h2>
 * <ol>
 *   <li>{@link #beginWorldTranslucent}: copy the live colour and depth to SAVED. Draw the pocket's exterior
 *       faces (all of them, no culling) into two private depth textures: FRONT keeps the nearest face per pixel
 *       (LESS into a buffer cleared to far), BACK the farthest (GREATER into a buffer cleared to near). Along
 *       any ray FRONT..BACK is the span of the pocket. BACK is drawn from the pocket grown by one cell (the
 *       shell, see {@link #buildShell}): any block is a wall to the fill, and a wall that does not fill its
 *       cell -- a slab, a stair, a trapdoor, the wheel -- leaves room in that cell for the sea's surface,
 *       which has to count as inside. FRONT stays the pocket itself, so the sea in front of a hull is never
 *       touched. A hull the camera itself stands in is kept out of both: its span starts at the eye, so only
 *       its far side is drawn, into a third texture of its own, and the other hulls on screen share one
 *       FRONT..BACK of their own.</li>
 *   <li>The world's translucent terrain draws exactly as it normally would. Nothing of ours is in the live
 *       depth buffer.</li>
 *   <li>{@link #endWorldTranslucent}: copy the live depth to CURRENT and run one full-screen pass. A pixel
 *       whose CURRENT is nearer than SAVED had translucent geometry land on it; if that depth lies within
 *       FRONT..BACK, or between the eye and the far side of the hull the camera is in, the fragment was inside
 *       a pocket, and the pixel gets SAVED colour and SAVED depth back. Every other pixel is untouched.</li>
 * </ol>
 * Water outside the pocket and the one cell around it is never affected, in any direction, so a hull can be
 * looked through from outside and the surface above a shallow submerged roof stays. The one loss is the water
 * BEHIND an in-pocket fragment along the same ray (the sea surface beyond the far wall, seen through the
 * interior plane): its contribution was blended under the interior fragment and the restore removes both. The
 * old pass lost that too.
 *
 * <p>The pocket mesh is the exterior boundary of the ship's dry air, in ship space, and the shell is the same
 * for the pocket grown by one cell. Every ship with a pocket has both, with or without a shaderpack; only a
 * pocket too scattered for a shell goes without one, and is measured against the pocket itself. They are kept
 * current by a read of the ship's blocks on a slow cadence, spread over frames, and a read that finds the same
 * dry cells the meshes in use were built from changes nothing: only a pocket that really changed is meshed
 * again. Neither mesh depends on where the water is, so a bobbing hull never re-meshes, and the read is only
 * started once the ship's shipyard chunks have arrived (a missing chunk reads as air and would pass for "no
 * sub air"). A ship that has only just come into view is read again every second for a while, since her dry
 * air is laid a moment after she is made and reaches the client later still. Per frame the work is two copies,
 * three boundary draws and one full-screen pass, and only while the water's surface actually passes through
 * some pocket or the cell around it -- a hull riding above the sea or fully under it costs nothing.
 *
 * <p>Under a shaderpack the colour target is the pack's own set of buffers, which a single-attachment restore
 * cannot put back; there the same FRONT/EXIT bookkeeping steers the world's water into two draws instead --
 * beyond the pockets, then in front of them -- so nothing lands inside one to begin with (see
 * {@link #beginShaderInner}), or, by default, the live depth is pushed forward for that one draw wherever the
 * opaque scene ends inside a pocket or the sea's surface crosses the ray inside one, so the water cannot land
 * there (see {@link #beginMaskInner}). Non-convex pockets along a ray (an L-shaped hull) are treated as their
 * convex span, which can remove water in the gap between two arms; two hulls the camera is outside of, standing
 * in line on a ray, are one span as well, so the sea between them can go where both are see-through; and under
 * the double draw, while the camera is inside one pocket a second pocket on screen starts its span at the eye
 * too. All three are accepted.
 *
 * <h2>The kelp pass (0.1.4)</h2>
 * When the server's kelp mower is set to OCCLUDE ({@code kelpMower}, known here through {@link KelpMowerClient}),
 * ships no longer cut the kelp and seagrass they pass through, and the client hides what stands inside a hull's
 * dry air instead. Kelp, kelp_plant, seagrass, tall seagrass and sea pickles are all CUTOUT blocks of the world's
 * chunk mesh, so the same per-pixel restore is run a second time each frame, around the world's cutout terrain:
 * <ol>
 *   <li>{@link #beginWorldCutout}: right before the world's cutout terrain draws, SAVED takes the colour and
 *       depth as they stand (the sky and the world's solid terrain), and FRONT, BACK and OWN BACK are drawn
 *       exactly as for the water.</li>
 *   <li>The world's cutout terrain draws as it normally would.</li>
 *   <li>{@link #endWorldCutout}: the same full-screen restore. A pixel where a world cutout fragment landed
 *       inside a pocket's span gets SAVED colour and depth back; every other pixel is left as it is.</li>
 * </ol>
 * 1.21.11 (Sodium 0.8): {@code SodiumWorldRenderer.drawChunkLayer} draws the OPAQUE group as two
 * {@code RenderSectionManager.renderLayer} calls, Sodium's SOLID pass and then its CUTOUT pass (vanilla 1.21.11 has
 * no separate mipped cutout layer), and the pass wraps the CUTOUT call ({@code MixinSodiumWorldRendererPocket}).
 * The ship's OWN blocks (ladders, lanterns, the wheel, a trapdoor) are never in the way: VS2 draws a ship's terrain
 * through its own mesh cache at the tail of {@code LevelRenderer.submitBlockEntities}, after the whole OPAQUE group,
 * so they draw on top of the put-back pixels and depth-test against them as they would have without the pass.
 *
 * <p>Gate and cost. The pass only runs in OCCLUDE, with {@code submarineOccluder} on, without a shaderpack (and
 * never in Iris's shadow pass), and only on frames where some ship's pocket reaches into a chunk section whose
 * palette holds one of those plants ({@link #nearPlants}): a palette lookup per section, no block reads. A frame
 * that passes the gate costs what a water frame costs: two copies, three boundary passes over meshes that already
 * exist, one full-screen pass. No chunk is rebuilt, and the pass follows the ship's rendered pose exactly, bob
 * and roll included. Under a shaderpack it stands down and the plants stay visible inside the hull: the colour
 * there is the pack's own set of buffers, which this restore cannot put back. Fabulous graphics does not stop it:
 * the OPAQUE group is drawn into the main target there too.
 *
 * <p>What it costs in looks. For the frame it runs, every world cutout block inside a pocket's span goes, not only
 * the plants: coral, or grass and flowers inside a hull beached among kelp. A plant outside the hull seen through
 * a window right behind one inside goes with it. All accepted: the span is the hull's dry interior.
 *
 * <p>Ported ideas from LGPL-3.0 Valkyrien Skies 2 into this GPL-3.0 project, which the LGPL expressly permits.
 */
@Environment(EnvType.CLIENT)
public final class ArmadaPocketOccluder {

    private ArmadaPocketOccluder() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ArmadaPocketOccluder");
    private static final int MAX_VOXELS = 131_072;
    /** How often a ship's pocket boundary is re-read from its blocks. Movement never triggers a rebuild. */
    private static final long REBUILD_INTERVAL_MS = 3_000L;
    /**
     * Ships with no dry air at all are re-checked less often: the scan walks the whole block AABB, and a harbour
     * full of bare hulls should not pay for the ones with a hold to keep dry.
     */
    private static final long EMPTY_REBUILD_INTERVAL_MS = 10_000L;
    /**
     * How long a ship counts as newly seen. Her dry air is laid a moment after she is made (assembled, let out
     * of a bottle) and the client may not even know her block box yet, so the first read of a new ship is the one
     * most likely to find nothing where there is about to be something.
     */
    private static final long NEW_SHIP_WINDOW_MS = 20_000L;
    /** How soon a newly seen ship is read again after a read that found no pocket, or no block box. */
    private static final long NEW_SHIP_RETRY_MS = 1_000L;
    /**
     * Ceilings on a shell mesh (see {@link #buildShell}): the cells of the pocket grown by one, and the faces
     * drawn for them. A compact pocket grows by a fraction; only a huge, sheet-thin or scattered one could pass
     * either, and it then goes without a shell and is measured against the pocket itself.
     */
    private static final int SHELL_MAX_CELLS = 4 * MAX_VOXELS;
    private static final int SHELL_MAX_FACES = 4 * MAX_VOXELS;
    /** How soon a read is retried when one of the ship's shipyard chunks has not arrived on the client yet. */
    private static final long CHUNK_RETRY_MS = 1_000L;
    /**
     * Blocks read per frame. A read that needs more carries on next frame, from where it stopped: a warship's
     * box is millions of blocks, and reading it in one frame was a visible hitch every 30 s per big ship.
     */
    private static final int SCAN_BUDGET = 16_384;
    /** Floor between two window relights of one ship (see relightOnDepthChange). */
    private static final long RELIGHT_MIN_MS = 250L;
    /** How long a read waits for a ship's shipyard chunks before reading whatever has arrived. */
    private static final long CHUNK_WAIT_MAX_MS = 5_000L;
    /** How far the water's surface may sit outside the pocket's world extent and still count as inside it. */
    private static final double SURFACE_MARGIN = 0.5;
    /**
     * The shaderpack mask's picture of the sea's surface beside a hull: a closed slab from this far under the
     * water level up to it. Vanilla draws the surface at the level and a pack may draw it a few centimetres
     * lower; a ray is taken to cross the surface where it leaves the slab.
     */
    private static final double LEVEL_BAND = 0.08;
    /**
     * How far that slab reaches past the pocket's world footprint on every side: past the shell at any roll,
     * and then far enough that a ray running along inside the slab leaves it through a side outside the hull.
     */
    private static final double LEVEL_REACH = 3.0;
    /** A ship whose water level is further than this from the frame's gets no slab that frame. */
    private static final double LEVEL_SAME = 0.02;
    /**
     * (0.1.4) The kelp pass's ceiling on the chunk sections it asks per ship per frame (see {@link #nearPlants}).
     * A pocket whose world box reaches more non-empty sections than this is taken to have plants about her: the
     * pass then draws, rather than a long walk running every frame. 512 sections is a box some 128 blocks wide,
     * long and deep, well past any hull's dry interior.
     */
    private static final int MAX_PLANT_SECTIONS = 512;
    /**
     * (0.1.4) The world blocks the kelp pass is for: kelp, kelp_plant, seagrass, tall seagrass and sea pickles,
     * modded subclasses included. All of them are cutout blocks (ItemBlockRenderTypes). Asked of section palettes
     * only, never of single blocks.
     */
    private static final Predicate<BlockState> HIDDEN_PLANT = state -> {
        final Block block = state.getBlock();
        return block instanceof KelpBlock || block instanceof KelpPlantBlock || block instanceof SeagrassBlock
            || block instanceof TallSeagrassBlock || block instanceof SeaPickleBlock;
    };

    /** Debug view: the restore pass paints the pixels it puts back bright green instead of the saved colour. */
    private static boolean debug = false;
    /** Set on the first failure; a broken occluder must never take the frame (or the launch) down. */
    private static boolean broken = false;
    /** Set on the first failure of the pocket scan (no GL involved); separate from {@link #broken}. */
    private static boolean tickBroken = false;

    private static RenderPipeline frontPipeline;
    private static RenderPipeline backPipeline;
    private static RenderPipeline restorePipeline;
    private static RenderPipeline restoreDebugPipeline;
    // The shaderpack path's pipelines (see beginShaderInner).
    private static RenderPipeline exitPipeline;
    private static RenderPipeline seedAPipeline;
    private static RenderPipeline seedBPipeline;
    private static RenderPipeline restoreBPipeline;
    private static RenderPipeline maskPipeline;
    private static RenderPipeline maskRestorePipeline;

    private static final Map<Long, ShipMesh> MESHES = new HashMap<>();
    private static ClientLevel lastLevel = null;

    // Scratch textures, sized like the live targets: SAVED colour + depth (before the translucent pass),
    // CURRENT depth (after it), FRONT and BACK (the pocket span per pixel).
    private static GpuTexture savedColor;
    private static GpuTextureView savedColorView;
    private static GpuTexture savedDepth;
    private static GpuTextureView savedDepthView;
    private static GpuTexture currentDepth;
    private static GpuTextureView currentDepthView;
    private static GpuTexture frontDepth;
    private static GpuTextureView frontDepthView;
    private static GpuTexture backDepth;
    private static GpuTextureView backDepthView;
    // The shaderpack double draw's EXIT (the nearest face a ray leaves a pocket through) and AFTER_A (the depth
    // once the "beyond" draw is done). The other two paths have no EXIT, and keep in its texture the far side of
    // the hull the camera stands in (OWN BACK; see drawBoundary). Only the double draw has an AFTER_A; the mask
    // keeps in its texture where each ray leaves the sea's surface slab (LEVEL; see drawLevel).
    private static GpuTexture exitDepth;
    private static GpuTextureView exitDepthView;
    private static GpuTexture afterADepth;
    private static GpuTextureView afterADepthView;
    /**
     * The live depth texture the scratch was built against. SAVED colour's view carries the framebuffers Blaze3D
     * makes for it, one per depth texture and keyed by that texture's GL id; a main target rebuilt at the same
     * size can hand its new depth texture the old id, and the framebuffer found under it would still hold the
     * deleted one. So a different live depth texture, same id or not, means a fresh scratch.
     */
    private static GpuTexture scratchLiveDepth;

    /** The full-screen quad the restore pass draws, in clip space. Built once. */
    private static GpuBuffer quadBuffer;
    /** A unit cube in the boundary's vertex format: the sea's surface slab, placed per ship. Built once. */
    private static GpuBuffer levelCubeBuffer;
    /** The index count of that cube: six quads. */
    private static final int LEVEL_CUBE_INDICES = 36;

    // Per-frame state between begin and end.
    private static final List<ShipMesh> FRAME_MESHES = new ArrayList<>();
    /** Which of FRAME_MESHES, by index, are hulls the camera stands in this frame. */
    private static final BitSet FRAME_CAMERA_IN = new BitSet();
    /** One transform per frame hull, then one per surface slab ({@link #frameLevelCount} of them). */
    private static GpuBufferSlice[] frameTransforms;
    /** How many surface slabs this frame draws; only the mask has any. */
    private static int frameLevelCount = 0;
    private static GpuBuffer frameIndexBuffer;
    private static VertexFormat.IndexType frameIndexType;
    private static boolean frameActive = false;
    private static boolean frameCameraInside = false;
    /** This frame took the shaderpack path (endShaderInner rather than endInner). */
    private static boolean frameShader = false;
    /** This frame's translucent layer is drawing behind the shaderpack depth mask. */
    private static boolean frameMask = false;
    /** The shaderpack path is inside its own, second draw of the world's translucent layer. */
    private static boolean reentrant = false;
    /** That second draw is running: the depth test is turned to GREATER for it (see the Sodium mixin). */
    private static boolean beyondPass = false;
    private static long framesDrawn = 0;
    private static long framesRestored = 0;
    private static long framesShader = 0;
    private static long framesMasked = 0;
    /** Masked frames in which at least one surface slab was drawn. */
    private static long framesLevel = 0;
    /** The water level the last frame's slabs stood at; NaN when it drew none. */
    private static double lastLevelY = Double.NaN;
    private static int lastActiveShips = 0;

    // (0.1.4) The kelp pass (see "The kelp pass" in the class comment). It shares the meshes, the scratch textures
    // and the per-frame fields above with the water's restore, which only starts once it has finished, but keeps
    // its own frame flag, latch and counters.
    /** Set on the first failure of the kelp pass; on a latch of its own, so the water's restore carries on. */
    private static boolean kelpBroken = false;
    /** This frame's world cutout terrain is drawing inside the kelp pass's bracket (endWorldCutout closes it). */
    private static boolean cutoutFrameActive = false;
    /** The OPAQUE group is drawing, and whether its CUTOUT pass reached the kelp pass's hook. */
    private static boolean opaqueGroupOpen = false;
    private static boolean cutoutPassSeen = false;
    private static long kelpFramesDrawn = 0;
    private static long kelpFramesRestored = 0;
    /** OPAQUE group draws in OCCLUDE in which Sodium's CUTOUT pass never reached the kelp pass's hook. */
    private static long kelpHookMissing = 0;
    private static int lastKelpShips = 0;
    private static boolean warnedKelpHook = false;

    private static final class ShipMesh {
        private GpuBuffer vertexBuffer;
        private int indexCount;
        /**
         * The boundary of the pocket grown by one cell in every direction, in the same local coordinates: the
         * far side of the pocket on every path. Built with the boundary at every mesh build; null only for a
         * pocket past the shell's ceilings (see {@link #buildShell}). Lives and dies with {@link #vertexBuffer}.
         */
        private GpuBuffer shellVertexBuffer;
        private int shellIndexCount;
        /** What the meshes were built from: the signature of the read's dry cells (see {@link Scan#sigSum}). */
        private long sigSum;
        private long sigXor;
        // This frame's answers of the surface test, kept for the mask's surface slab: the water level read
        // beside the pocket, the world footprint of the pocket's box and that box's centre.
        private double surfaceY;
        private double footMinX;
        private double footMaxX;
        private double footMinZ;
        private double footMaxZ;
        private double centreX;
        private double centreY;
        private double centreZ;
        /** When this ship was first seen; a new ship's empty reads are retried sooner (NEW_SHIP_WINDOW_MS). */
        private final long firstSeenMs;
        // Shipyard corner the vertices are stored relative to (float precision would wobble at 28 million).
        private int minX;
        private int minY;
        private int minZ;
        // The pocket's extent in ship space, exclusive maximum: [minX, maxX) etc. Drives the per-frame test.
        private int maxX;
        private int maxY;
        private int maxZ;
        /** When this ship's blocks are next read; 0 = as soon as possible. */
        private long nextScanMs = 0L;
        /** A read in progress across frames; null when idle. The mesh in use stays up until it completes. */
        private Scan scan;
        /** The pocket's top and bottom below the surface when its windows were last relit (NaN = never). */
        private double relitTop = Double.NaN;
        private double relitBottom = Double.NaN;
        private long lastRelightMs;
        /** When a read first found a shipyard chunk missing; 0 = not waiting. Bounds the wait. */
        private long chunkWaitSince;
        private boolean warnedTruncated;
        private int voxels;
        // (0.1.5) For the shader fog, from the last read: whether any of her dry air is sub air (a submarine, else a boat),
        // whether she has windows (glass of any kind, panes), and the middle of her dry cells. And the frame the
        // water was last taken out of her in ({@link #cutFrame}).
        private boolean sub;
        private boolean windows;
        private double middleX;
        private double middleY;
        private double middleZ;
        private long cutIn = -1L;
        private int faces;

        private ShipMesh(final long now) {
            this.firstSeenMs = now;
        }

        private void close() {
            if (vertexBuffer != null) {
                vertexBuffer.close();
                vertexBuffer = null;
            }
            if (shellVertexBuffer != null) {
                shellVertexBuffer.close();
                shellVertexBuffer = null;
            }
            indexCount = 0;
            shellIndexCount = 0;
            voxels = 0;
            faces = 0;
        }
    }

    /** One time-sliced read of a ship's shipyard box: what has been found so far, and where to resume. */
    private static final class Scan {
        private final LongOpenHashSet voxels = new LongOpenHashSet();
        /**
         * A signature of {@link #voxels}: the sum and the xor of a 64-bit mix of each cell's packed position.
         * With the count and the minimum corner it tells whether two reads found the same pocket, without
         * keeping the earlier set.
         */
        private long sigSum;
        private long sigXor;
        /** The ship carries sub air or hull air, switched on or not. */
        private boolean dryAirSeen = false;
        /** (0.1.5) Some of her dry air is sub air; she has windows; the sums of her dry cells' middles. */
        private boolean sub = false;
        private boolean windows = false;
        private double sumX = 0.0;
        private double sumY = 0.0;
        private double sumZ = 0.0;
        private final int x0;
        private final int y0;
        private final int z0;
        private final int x1;
        private final int y1;
        private final int z1;
        private int x;
        private int y;
        private int z;
        private int minX = Integer.MAX_VALUE;
        private int minY = Integer.MAX_VALUE;
        private int minZ = Integer.MAX_VALUE;
        private int maxX = Integer.MIN_VALUE;
        private int maxY = Integer.MIN_VALUE;
        private int maxZ = Integer.MIN_VALUE;

        private Scan(final int x0, final int y0, final int z0, final int x1, final int y1, final int z1) {
            this.x0 = x0;
            this.y0 = y0;
            this.z0 = z0;
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
            this.x = x0;
            this.y = y0;
            this.z = z0;
        }

        private boolean done() {
            return x > x1;
        }
    }

    // region switches + status

    public static boolean isEnabled() {
        return EurekaConfig.CLIENT.getSubmarineOccluder() && !broken;
    }

    public static void setDebug(final boolean value) {
        debug = value;
        if (value) {
            EurekaConfig.CLIENT.setSubmarineOccluder(true);
        }
    }

    public static boolean isDebug() {
        return debug;
    }

    /** One line for {@code /vs sub-status}. */
    public static String describe() {
        int withGeometry = 0;
        int withShell = 0;
        int faces = 0;
        int voxels = 0;
        for (final ShipMesh m : MESHES.values()) {
            if (m.indexCount > 0) {
                withGeometry++;
                faces += m.faces;
                voxels += m.voxels;
            }
            if (m.shellIndexCount > 0) {
                withShell++;
            }
        }
        return "occluder=" + (broken ? "BROKEN" : EurekaConfig.CLIENT.getSubmarineOccluder())
            + " debug=" + debug + " shaderpack=" + SubAirClient.shaderPackInUse()
            + " ships=" + MESHES.size() + " withPocket=" + withGeometry + " withShell=" + withShell
            + " pocketVoxels=" + voxels + " boundaryFaces=" + faces
            + " activeAtSurface=" + lastActiveShips + " cameraInside=" + frameCameraInside
            + " framesDrawn=" + framesDrawn + " framesShader=" + framesShader + " framesMasked=" + framesMasked
            + " framesLevel=" + framesLevel
            + " level=" + (Double.isNaN(lastLevelY) ? "none" : String.format(Locale.ROOT, "%.3f", lastLevelY))
            + " framesRestored=" + framesRestored
            + " shaderMask=" + EurekaConfig.CLIENT.getSubmarineShaderMask()
            + " kelpHide=" + kelpState() + " kelpActive=" + lastKelpShips
            + " kelpFramesDrawn=" + kelpFramesDrawn + " kelpFramesRestored=" + kelpFramesRestored
            + " kelpHookMissing=" + kelpHookMissing
            + (withGeometry == 0 ? " (no sub air or hull air in any loaded ship)"
                : lastActiveShips == 0 ? " (no pocket straddles the water's surface right now)" : "");
    }

    /** (0.1.4) What the kelp pass is doing, for {@code /vs sub-status}. */
    private static String kelpState() {
        if (kelpBroken) {
            return "BROKEN";
        }
        if (!KelpMowerClient.getOcclude()) {
            return "off(server " + KelpMowerClient.getMode() + ")";
        }
        return SubAirClient.shaderPackInUse() ? "standsDown(shaderpack)" : "on";
    }

    public static void register() {
        LOGGER.info("Pocket occluder armed (enabled={} in the client config)",
            EurekaConfig.CLIENT.getSubmarineOccluder());
    }

    // endregion

    // region frame hooks

    /**
     * Right before the world's translucent chunk layer draws. {@code renderer}, {@code matrices} and
     * {@code sampler} are Sodium's {@code SodiumWorldRenderer}, {@code ChunkRenderMatrices} and the layer's
     * sampler, typed loosely so this class never names Sodium in a signature: under a shaderpack the occluder
     * draws the layer a second time itself with them.
     */
    public static void beginWorldTranslucent(final Object renderer, final Object matrices,
        final double x, final double y, final double z, final Object sampler) {
        if (reentrant) {
            return; // our own second draw of the layer: not a new frame
        }
        frameActive = false;
        frameShader = false;
        frameMask = false;
        lastActiveShips = 0;
        lastLevelY = Double.NaN;
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (lastLevel != level) {
            clear();
            lastLevel = level;
        }
        // Iris draws the world's translucent layer a second time for its shadow map; nothing here belongs in it.
        if (SubAirClient.renderingShadowPass()) {
            return;
        }
        cutFrame++;
        // Every frame, every pipeline: the pocket meshes and, under a shaderpack, the windows' light. On its own
        // latch: a GL failure in the occluder must not take the scan, which needs no GL, down with it.
        if (!tickBroken) {
            try {
                tickPockets(level, false);
            } catch (final Throwable t) {
                tickBroken = true;
                LOGGER.error("Pocket scan failed and has been disabled for this session", t);
            }
        }
        if (!occluderLive()) {
            return;
        }
        try {
            if (SubAirClient.shaderPackInUse()) {
                // Experimental under a pack: the double draw is its own switch (see EurekaConfig).
                if (EurekaConfig.CLIENT.getSubmarineShaderOccluder()) {
                    beginShaderInner(level, renderer, matrices, x, y, z, sampler);
                } else if (EurekaConfig.CLIENT.getSubmarineShaderMask()) {
                    beginMaskInner(level);
                }
            } else {
                beginInner(level, false);
            }
        } catch (final Throwable t) {
            fail(t);
        }
    }

    /** (0.1.5) The world's translucent passes so far, shadow passes left out, whether or not the occluder drew in them. */
    private static long cutFrame = 0L;

    /**
     * (0.1.5) A pocket the world's water was taken out of, for the shader fog: a hole in the pack's sea. The box of her dry
     * cells grown by one (the shell), in her shipyard, max exclusive; the middle of those cells; the water's height
     * beside her; whether any of her dry air is sub air; and whether she has windows at all.
     */
    record Hole(boolean sub, boolean windows, double surfaceY, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        double middleX, double middleY, double middleZ) {
    }

    /**
     * (0.1.5) The ship's hole in the last main pass's water, or null when none was cut: no dry air (or not read yet), her
     * dry air not across the surface, no water found beside her, or the occluder standing down. Asked at the shader fog's
     * capture, which runs ahead of this class in a frame, so the answer is the frame before's; that a pixel really lost its
     * water is copy B's to say. Reads nothing of the world.
     */
    static Hole hole(final long ship) {
        final ShipMesh mesh = MESHES.get(ship);
        return mesh == null || mesh.cutIn != cutFrame || mesh.voxels == 0 ? null
            : new Hole(mesh.sub, mesh.windows, mesh.surfaceY, mesh.minX - 1, mesh.minY - 1, mesh.minZ - 1, mesh.maxX + 1,
                mesh.maxY + 1, mesh.maxZ + 1, mesh.middleX, mesh.middleY, mesh.middleZ);
    }

    /**
     * (0.1.5) Whether, under a shaderpack, the world's water is being kept out of a hull's dry air at all: the shader fog
     * asks (ShaderFogOverlay), since from above the water it fogs only the sea seen where that water was taken out.
     */
    static boolean keepsSeaOut() {
        return occluderLive() && (EurekaConfig.CLIENT.getSubmarineShaderMask()
            || EurekaConfig.CLIENT.getSubmarineShaderOccluder());
    }

    /**
     * Whether the occluder itself draws this frame: on, not broken, no shaderpack (the colour target is then
     * the pack's own MRT set, which a one-attachment restore cannot put back consistently) and not Fabulous
     * graphics (Sodium draws the translucent layer into the level renderer's own target then, not the main one).
     */
    private static boolean occluderLive() {
        // Fabulous graphics: Sodium draws the translucent layer into the level renderer's own translucent
        // target, not the main one. A restore of the main target would undo nothing and still count a frame.
        return !broken && EurekaConfig.CLIENT.getSubmarineOccluder() && !Minecraft.useShaderTransparency();
    }

    /** Whether the camera stands in some hull's sub air this frame (the ticked pose; a frame's lag at a hatch). */
    private static boolean cameraInPocket(final ClientLevel level) {
        final Vec3 cam =
            ((CameraPositionDuck) Minecraft.getInstance().gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        return cam != null && SubAirClient.cameraInSubAir(level, cam);
    }

    /**
     * Keep every loaded ship's pocket mesh current (a slice of one ship's blocks per frame), drop the meshes of
     * ships that are gone, and -- while a shaderpack shows a hull's windows as the sea's edge -- have VS2 relight
     * those windows when the hull has moved a block up or down. (0.1.4) {@code kelp}: asked by the kelp pass, which
     * still runs under Fabulous graphics where the water's restore stands down, so the meshes are read for it.
     */
    private static void tickPockets(final ClientLevel level, final boolean kelp) {
        final boolean windowWater = SubAirWindowHook.active();
        // The window sheets show only from inside a hull's dry air: from the sea a window is plain glass.
        SubAirWindowHook.setCameraInside(windowWater && cameraInPocket(level));
        if (!windowWater && !kelp && !occluderLive()) {
            return; // nothing consumes the meshes right now; the scans resume the moment something does
        }
        final long now = System.currentTimeMillis();
        final Vector3d scratch = new Vector3d();
        final LongOpenHashSet seen = new LongOpenHashSet();
        // At most one ship is read per frame, and never more than SCAN_BUDGET blocks of it. A read under way is
        // carried on before another starts; otherwise the ship that has been due the longest goes, so that big
        // hulls read again every second while they are new cannot keep the ships after them waiting.
        LoadedShip dueShip = null;
        ShipMesh dueMesh = null;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            seen.add(ship.getId());
            final ShipMesh mesh = MESHES.computeIfAbsent(ship.getId(), id -> new ShipMesh(now));
            if ((dueMesh == null || dueMesh.scan == null) && (mesh.scan != null
                || (now >= mesh.nextScanMs && (dueMesh == null || mesh.nextScanMs < dueMesh.nextScanMs)))) {
                dueShip = ship;
                dueMesh = mesh;
            }
            if (windowWater && mesh.indexCount > 0) {
                relightOnDepthChange(level, ship, mesh, now, scratch);
            }
        }
        if (dueMesh != null) {
            scan(level, dueShip, dueMesh, now);
        }
        // Ships that are gone (unloaded, bottled, sunk) take their buffers with them.
        if (MESHES.size() > seen.size()) {
            final var it = MESHES.entrySet().iterator();
            while (it.hasNext()) {
                final Map.Entry<Long, ShipMesh> entry = it.next();
                if (!seen.contains(entry.getKey().longValue())) {
                    entry.getValue().close();
                    it.remove();
                }
            }
        }
    }

    /**
     * Under a shaderpack a window's inner face is baked as water lit by the sea at the window's depth (see
     * {@link SubAirWindowHook}). That light is baked, so once the pocket sits a block higher or lower than
     * when its sections were last baked, VS2 is asked to re-bake the ship's hooked sections in place. The
     * block of hysteresis and the floor between requests keep a hull bobbing on a swell from re-baking every
     * wave; a diving sub relights once per block of depth.
     */
    private static void relightOnDepthChange(final ClientLevel level, final LoadedShip ship, final ShipMesh mesh,
        final long now, final Vector3d scratch) {
        if (now - mesh.lastRelightMs < RELIGHT_MIN_MS) {
            return;
        }
        // The floor applies to every path out of here, so a hull nowhere near water is probed 4x a second, not
        // every frame.
        mesh.lastRelightMs = now;
        final ShipTransform xform = (ship instanceof final ClientShip cs)
            ? cs.getRenderTransform() : ship.getTransform();
        // The pocket's world extent from its eight ship-space corners: both its top and its bottom are watched,
        // so a hull that pitches (bow windows deeper, stern windows shallower) relights too, not only one that
        // moves as a whole.
        final Matrix4dc shipToWorld = xform.getShipToWorld();
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double sumX = 0.0;
        double sumZ = 0.0;
        for (int corner = 0; corner < 8; corner++) {
            shipToWorld.transformPosition(
                (corner & 1) == 0 ? mesh.minX : mesh.maxX,
                (corner & 2) == 0 ? mesh.minY : mesh.maxY,
                (corner & 4) == 0 ? mesh.minZ : mesh.maxZ, scratch);
            minY = Math.min(minY, scratch.y);
            maxY = Math.max(maxY, scratch.y);
            sumX += scratch.x;
            sumZ += scratch.z;
        }
        final double surface = waterSurface(level, sumX / 8.0, sumZ / 8.0, maxY + 1.0, minY - 1.0);
        if (Double.isNaN(surface)) {
            return;
        }
        final double top = surface - maxY;
        final double bottom = surface - minY;
        if (!Double.isNaN(mesh.relitTop)
            && Math.abs(top - mesh.relitTop) < 1.0 && Math.abs(bottom - mesh.relitBottom) < 1.0) {
            return;
        }
        final var aabb = ship.getShipAABB();
        if (aabb == null) {
            return;
        }
        final int relit = ShipRenderHooks.relightHooked(
            aabb.minX(), aabb.minY(), aabb.minZ(), aabb.maxX(), aabb.maxY(), aabb.maxZ());
        if (relit == 0) {
            return; // nothing baked with a window answer yet (or no windows at all): ask again after the floor
        }
        mesh.relitTop = top;
        mesh.relitBottom = bottom;
        LOGGER.debug("Pocket depth: ship {} spans {}..{} blocks under the surface; {} window sections relit",
            ship.getId(), String.format("%.1f", top), String.format("%.1f", bottom), relit);
    }

    /** Right after the world's translucent chunk layer drew. */
    public static void endWorldTranslucent() {
        if (reentrant || !frameActive) {
            return;
        }
        frameActive = false;
        try {
            if (frameMask) {
                endMaskInner();
            } else if (frameShader) {
                endShaderInner();
            } else {
                endInner(false);
            }
        } catch (final Throwable t) {
            fail(t);
        }
    }

    /** Whether the occluder's own "beyond" draw of the translucent layer is running (the Sodium mixin asks). */
    public static boolean beyondPassActive() {
        return beyondPass;
    }

    private static void fail(final Throwable t) {
        broken = true;
        clear();
        LOGGER.error("Pocket occluder failed and has been disabled for this session", t);
    }

    // region kelp pass hooks (0.1.4)

    /**
     * (0.1.4) The head of Sodium's {@code drawChunkLayer} for the OPAQUE group, which draws its SOLID pass and then
     * its CUTOUT pass. Only bookkeeping: whether the CUTOUT pass reaches {@link #beginWorldCutout} this call.
     */
    public static void opaqueGroupStarts() {
        opaqueGroupOpen = true;
        cutoutPassSeen = false;
    }

    /**
     * (0.1.4) Sodium's {@code drawChunkLayer} has returned for the OPAQUE group. The wrap has restored by now; a kelp
     * frame still open would be one whose restore never ran, and is dropped. In OCCLUDE, a call in which the CUTOUT
     * pass never reached the wrap is counted: a Sodium build that draws its layers differently, and the kelp inside a
     * hull is then not hidden.
     */
    public static void opaqueGroupEnds() {
        if (!opaqueGroupOpen) {
            return;
        }
        opaqueGroupOpen = false;
        cutoutFrameActive = false;
        if (!cutoutPassSeen && KelpMowerClient.getOcclude() && !kelpBroken && !SubAirClient.renderingShadowPass()) {
            kelpHookMissing++;
            if (!warnedKelpHook) {
                warnedKelpHook = true;
                LOGGER.warn("Pocket occluder: Sodium's cutout pass did not reach the kelp pass's hook, so the kelp "
                    + "inside a hull is not being hidden with this Sodium (see /vs sub-status)");
            }
        }
    }

    /**
     * (0.1.4) Right before the world's cutout terrain draws (Sodium's CUTOUT pass of the OPAQUE group): the first half
     * of the kelp pass (see the class comment). The matrices are the frame's own, as for the water: the camera
     * rotation on RenderSystem's model-view stack and the camera position from the main camera.
     */
    public static void beginWorldCutout() {
        cutoutPassSeen = true;
        cutoutFrameActive = false;
        lastKelpShips = 0;
        // Cheapest first: outside OCCLUDE (the usual case) this is one volatile read.
        if (!KelpMowerClient.getOcclude() || kelpBroken || broken || !EurekaConfig.CLIENT.getSubmarineOccluder()) {
            return;
        }
        final ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        if (lastLevel != level) {
            clear();
            lastLevel = level;
        }
        // Under a shaderpack the colour is the pack's own set of buffers: stand down, and the plants stay visible.
        // Iris's shadow pass only exists with a pack, but is asked anyway: nothing here belongs in a shadow map.
        if (SubAirClient.shaderPackInUse() || SubAirClient.renderingShadowPass()) {
            return;
        }
        // The water's first half reads the ships' blocks every frame, a slice at a time. It stands down under
        // Fabulous graphics, where this pass still runs, so here alone the reads are carried on (never twice a
        // frame: the water's half then returns before its own reads).
        if (Minecraft.useShaderTransparency() && !tickBroken) {
            try {
                tickPockets(level, true);
            } catch (final Throwable t) {
                tickBroken = true;
                LOGGER.error("Pocket scan failed and has been disabled for this session", t);
            }
        }
        try {
            beginInner(level, true);
        } catch (final Throwable t) {
            failKelp(t);
        }
    }

    /**
     * (0.1.4) Right after the world's cutout terrain drew, and before VS2 draws the ship's own blocks (at the tail of
     * {@code submitBlockEntities}, after the whole OPAQUE group): the kelp pass's restore.
     */
    public static void endWorldCutout() {
        if (!cutoutFrameActive) {
            return;
        }
        cutoutFrameActive = false;
        try {
            endInner(true);
        } catch (final Throwable t) {
            failKelp(t);
        }
    }

    /**
     * (0.1.4) The kelp pass failed: it is off for the session, on its own latch. The scratch textures go too (they
     * are rebuilt the next time the water's restore needs them), so that whatever state the failure left them in
     * cannot carry over into that pass; the pocket meshes stay.
     */
    private static void failKelp(final Throwable t) {
        kelpBroken = true;
        cutoutFrameActive = false;
        lastKelpShips = 0;
        try {
            closeScratch();
        } catch (final Throwable ignored) {
            // already failing; the water's pass rebuilds or fails on its own
        }
        LOGGER.error("Pocket occluder's kelp pass failed and has been disabled for this session", t);
    }

    // endregion

    /**
     * The part every path shares: which pockets straddle the surface this frame, their transforms, the scratch
     * textures, the boundary index buffer and whether the camera is inside one. {@code levels} is the mask's
     * path, which also places the sea's surface slabs (see {@link #drawLevel}). (0.1.4) {@code plants} is the kelp
     * pass: the pockets taken are then those that reach into a chunk section holding kelp, seagrass or sea pickles
     * ({@link #nearPlants}), whether the surface passes through them or not (a dived submarine in a kelp forest),
     * and the water's own status fields are left alone. False = nothing to do.
     */
    private static boolean prepareFrame(final ClientLevel level, final boolean levels, final boolean plants) {
        frameLevelCount = 0;
        final Vec3 cam =
            ((CameraPositionDuck) Minecraft.getInstance().gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        if (cam == null) {
            return false;
        }
        final PoseStack poseStack = new PoseStack();
        // The camera ROTATION for this frame. On 1.21.11 it is not on any pose stack handed around: the level
        // pass pushes it onto RenderSystem's model-view stack, and every world draw composes it in front of its
        // own pose (VS2's ship mesh cache does exactly this).
        final Matrix4f camModelView = new Matrix4f(RenderSystem.getModelViewMatrix());

        FRAME_MESHES.clear();
        FRAME_CAMERA_IN.clear();
        final List<Matrix4f> modelViews = new ArrayList<>();
        boolean cameraInside = false;
        final Vector3d scratch = new Vector3d();
        final BlockPos.MutableBlockPos camCursor = new BlockPos.MutableBlockPos();
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final ShipMesh mesh = MESHES.get(ship.getId()); // kept current by tickPockets
            if (mesh == null || mesh.vertexBuffer == null || mesh.indexCount <= 0) {
                continue;
            }
            // Only a pocket the water's surface actually passes through has anything to undo. A hull riding
            // above the sea, or fully under it, is skipped -- and costs nothing.
            final ShipTransform xform = (ship instanceof final ClientShip cs)
                ? cs.getRenderTransform() : ship.getTransform();
            // (0.1.4) For the kelp pass: only a pocket with those plants about her has anything to undo.
            if (plants ? !nearPlants(level, xform.getShipToWorld(), mesh, scratch)
                : !straddlesSurface(level, xform.getShipToWorld(), mesh, scratch)) {
                continue;
            }
            if (!plants) {
                mesh.cutIn = cutFrame;
            }
            // Is the camera inside THIS pocket? Decided in the render pose the faces are drawn in. The ticked
            // physics pose (what SubAir.isShielded reads) trails it by up to a tick of movement, and with the
            // camera against a wall or the roof that was enough to flip FRONT's clear value against the faces
            // for a frame -- the interior plane flashed in a moving sub with the third-person camera.
            // Kept per hull: only the hull the camera stands in has its span start at the eye. The other
            // hulls on screen keep a FRONT..BACK of their own, or the sea in front of them would go with it.
            // Inside means inside what is drawn, which is the shell, or in a cell that counts as her dry air
            // (deeper in a closed ladder well): with the eye in a ladder's or the wheel's own cell her nearest
            // face would otherwise lie beyond the eye, and the surface between the two would stay.
            xform.getWorldToShip().transformPosition(cam.x, cam.y, cam.z, scratch);
            camCursor.set((int) Math.floor(scratch.x), (int) Math.floor(scratch.y), (int) Math.floor(scratch.z));
            final boolean cameraHere =
                inDrawnPocket(level, camCursor) || SubAir.dryKindAt(level, camCursor) != null;
            if (cameraHere) {
                cameraInside = true;
            }
            poseStack.pushPose();
            try {
                // The mesh is stored relative to its own minimum corner and the offset is restored HERE, through
                // the double-precision path. Shipyard coordinates run to ~28 million, where a float model matrix
                // has lost whole blocks of precision -- baking world-space vertices would visibly wobble.
                VSClientGameUtils.transformRenderWithShip(
                    xform, poseStack, mesh.minX, mesh.minY, mesh.minZ, cam.x, cam.y, cam.z);
                modelViews.add(new Matrix4f(camModelView).mul(poseStack.last().pose()));
                FRAME_CAMERA_IN.set(FRAME_MESHES.size(), cameraHere);
                FRAME_MESHES.add(mesh);
            } finally {
                poseStack.popPose();
            }
        }
        if (plants) {
            // (0.1.4) The kelp pass keeps its own count; levels is never set for it, so there are no slabs.
            lastKelpShips = FRAME_MESHES.size();
        } else {
            lastActiveShips = FRAME_MESHES.size();
        }
        if (FRAME_MESHES.isEmpty()) {
            return false;
        }

        final GpuTextureView depth = liveDepth();
        final GpuTextureView color = liveColor();
        if (depth == null || color == null) {
            return false;
        }
        if (!ensureScratch(depth, color)) {
            return false;
        }
        ensureQuad();

        // The mask's surface slabs: the unit cube stretched, in world space about the camera, into a box from
        // LEVEL_BAND under the frame's water level up to it over each pocket's footprint and LEVEL_REACH
        // around. The camera is taken off in doubles before the cast, as for the boundary. All of a frame's
        // slabs stand at one level, and a ship whose sea stands at another gets none.
        final List<Matrix4f> levelViews = new ArrayList<>();
        if (levels) {
            ensureLevelCube();
            final double levelY = FRAME_MESHES.get(frameLevelHull(cam)).surfaceY;
            for (final ShipMesh m : FRAME_MESHES) {
                if (Math.abs(m.surfaceY - levelY) > LEVEL_SAME) {
                    continue;
                }
                levelViews.add(new Matrix4f(camModelView)
                    .translate((float) (m.footMinX - LEVEL_REACH - cam.x), (float) (levelY - LEVEL_BAND - cam.y),
                        (float) (m.footMinZ - LEVEL_REACH - cam.z))
                    .scale((float) (m.footMaxX - m.footMinX + 2.0 * LEVEL_REACH), (float) LEVEL_BAND,
                        (float) (m.footMaxZ - m.footMinZ + 2.0 * LEVEL_REACH)));
            }
            lastLevelY = levelY;
        }

        // One write for the hulls and the slabs together: the slabs' transforms follow the hulls'.
        final int hulls = FRAME_MESHES.size();
        final DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
        final DynamicUniforms.Transform[] transforms = new DynamicUniforms.Transform[hulls + levelViews.size()];
        for (int i = 0; i < transforms.length; i++) {
            transforms[i] = new DynamicUniforms.Transform(i < hulls ? modelViews.get(i) : levelViews.get(i - hulls),
                new Vector4f(1.0f, 1.0f, 1.0f, 1.0f), new Vector3f(), new Matrix4f());
        }
        frameTransforms = uniforms.writeTransforms(transforms);
        frameLevelCount = levelViews.size();

        int maxIndexCount = LEVEL_CUBE_INDICES;
        for (final ShipMesh m : FRAME_MESHES) {
            // One index buffer serves every boundary draw, a shell's and a slab's included.
            maxIndexCount = Math.max(maxIndexCount, Math.max(m.indexCount, m.shellIndexCount));
        }
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        frameIndexBuffer = seq.getBuffer(maxIndexCount);
        frameIndexType = seq.type();

        // Camera inside a pocket: that hull's span starts at the eye, which handles the water line crossing the
        // voxel the camera stands in, where no pocket face lies between eye and plane. The restore and the mask
        // do it per hull (FRAME_CAMERA_IN); the double draw still does it for the whole frame, leaving FRONT at
        // 0 (nothing passes LESS against 0).
        frameCameraInside = cameraInside;
        return true;
    }

    /**
     * In this hull's pocket as it is drawn: a dry cell, or the cell of a block that touches one, edge and
     * corner neighbours included -- a cell of the shell with a block in it. Plain air next to a pocket stays
     * outside: that is the deck above the cap, or the sea. Leaves {@code cell} where it was.
     */
    private static boolean inDrawnPocket(final ClientLevel level, final BlockPos.MutableBlockPos cell) {
        final BlockState state = level.getBlockState(cell);
        if (SubAir.isDry(state)) {
            return true;
        }
        if (state.isAir()) {
            return false; // plain air, or dry air that is switched off
        }
        final int x = cell.getX();
        final int y = cell.getY();
        final int z = cell.getZ();
        boolean found = false;
        for (int dx = -1; dx <= 1 && !found; dx++) {
            for (int dy = -1; dy <= 1 && !found; dy++) {
                for (int dz = -1; dz <= 1 && !found; dz++) {
                    found = (dx | dy | dz) != 0
                        && SubAir.isDry(level.getBlockState(cell.set(x + dx, y + dy, z + dz)));
                }
            }
        }
        cell.set(x, y, z);
        return found;
    }

    /**
     * The frame hull whose water level the frame's surface slabs stand at: the hull the camera is in, else the
     * one whose pocket box centre is nearest the camera (of two as near, the first). One level a frame, since
     * LEVEL holds one depth a pixel and slabs at two heights would hide each other.
     */
    private static int frameLevelHull(final Vec3 cam) {
        int pick = 0;
        boolean pickOwn = false;
        double pickDistance = Double.MAX_VALUE;
        for (int i = 0; i < FRAME_MESHES.size(); i++) {
            final boolean own = FRAME_CAMERA_IN.get(i);
            if (pickOwn && !own) {
                continue;
            }
            final ShipMesh m = FRAME_MESHES.get(i);
            final double dx = m.centreX - cam.x;
            final double dy = m.centreY - cam.y;
            final double dz = m.centreZ - cam.z;
            final double distance = dx * dx + dy * dy + dz * dz;
            if ((own && !pickOwn) || distance < pickDistance) {
                pick = i;
                pickOwn = own;
                pickDistance = distance;
            }
        }
        return pick;
    }

    /**
     * No shaderpack: the per-pixel colour + depth restore described in the class comment. (0.1.4) {@code plants}:
     * the kelp pass's first half, before the world's cutout terrain, with its own gate, frame flag and counters; the
     * passes themselves are the same.
     */
    private static void beginInner(final ClientLevel level, final boolean plants) {
        if (!prepareFrame(level, false, plants)) {
            return;
        }
        final GpuTextureView depth = liveDepth();
        final GpuTextureView color = liveColor();
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        // 1. Remember colour and depth as they stand before the world's water draws (the kelp pass: before the
        //    world's cutout terrain draws).
        copyTexture(encoder, color.texture(), savedColor);
        copyTexture(encoder, depth.texture(), savedDepth);
        // 2. The pocket span per pixel: nearest boundary face into FRONT, farthest into BACK. Colour writes are
        //    off in these pipelines and there is no colour clear, so the colour attachment is never touched;
        //    SAVED colour is bound rather than the live target because Blaze3D caches one framebuffer per depth
        //    texture ON THE COLOUR VIEW, keyed by the depth texture's GL id, and frees it only with that view.
        //    Cached on the live view, a FRONT/BACK texture recreated after a level change could inherit the id
        //    of the one just deleted and land every boundary draw in a stale framebuffer -- the occluder went
        //    quietly inert. SAVED colour lives and dies with FRONT and BACK.
        //    A hull the camera stands in goes into neither: its span starts at the eye, so its farthest face
        //    alone is kept, in OWN BACK. With the camera in no hull that pass only clears, and FRONT and BACK
        //    hold every pocket.
        //    Both far sides are drawn from the shell where the ship has one, FRONT from the pocket itself: a
        //    wall that does not fill its cell (a slab floor, a trapdoor, the wheel) lets the surface stand in
        //    that cell, a cell beyond the pocket's own far face.
        drawBoundary(encoder, "armada_pocket_front", savedColorView, frontDepthView, 1.0, frontPipeline(),
            HULLS_OTHER, false);
        drawBoundary(encoder, "armada_pocket_back", savedColorView, backDepthView, 0.0, backPipeline(),
            HULLS_OTHER, true);
        drawBoundary(encoder, "armada_pocket_own_back", savedColorView, exitDepthView, 0.0, backPipeline(),
            HULLS_CAMERA, true);
        if (plants) {
            cutoutFrameActive = true;
            kelpFramesDrawn++;
        } else {
            frameActive = true;
            framesDrawn++;
        }
    }

    /** The second half: the restore. (0.1.4) {@code plants}: the kelp pass's, after the world's cutout terrain. */
    private static void endInner(final boolean plants) {
        final GpuTextureView depth = liveDepth();
        final GpuTextureView color = liveColor();
        if (depth == null || color == null) {
            return;
        }
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        // The depth as the translucent pass (the kelp pass: the cutout terrain) left it. Sampled by the restore
        // shader, which cannot read the attachment it is writing.
        copyTexture(encoder, depth.texture(), currentDepth);
        // Fetched afresh, and before the pass opens (growing the shared buffer maps it, which an open pass
        // forbids): the handle taken before the world's water drew is not worth carrying across that draw.
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_restore", color, OptionalInt.empty(),
            depth, OptionalDouble.empty())) {
            pass.setPipeline(debug ? restoreDebugPipeline() : restorePipeline());
            final GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("SavedColor", savedColorView, sampler);
            pass.bindTexture("SavedDepth", savedDepthView, sampler);
            pass.bindTexture("CurrentDepth", currentDepthView, sampler);
            pass.bindTexture("FrontDepth", frontDepthView, sampler);
            pass.bindTexture("BackDepth", backDepthView, sampler);
            pass.bindTexture("OwnBackDepth", exitDepthView, sampler);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        if (plants) {
            kelpFramesRestored++;
        } else {
            framesRestored++;
        }
    }

    /**
     * Shaderpack path. The pack's colour targets are its own -- several of them, in its own framebuffer -- so
     * no colour is put back here. Instead the world's translucent layer is drawn TWICE, with the depth buffer
     * steering each draw so that nothing ever lands inside a pocket:
     * <ol>
     *   <li>FRONT (nearest boundary face, as always) and EXIT (nearest face a ray LEAVES a pocket through: the
     *       boundary quads face inward, so that is the nearest front-facing one) into their own textures.</li>
     *   <li>Seed the live depth to EXIT on every pixel that looks out of a pocket (its exit before the opaque
     *       scene), 1.0 everywhere else, and draw the layer with a GREATER test: only the sea BEYOND the pocket
     *       -- the surface past a window -- can pass, and it is blended into the pack's targets normally.</li>
     *   <li>Seed the live depth to the pocket's ENTRY on pocket pixels (0 with the camera inside) and the saved
     *       depth elsewhere, then let Sodium's own draw run: only water in front of the pocket can pass.</li>
     *   <li>After it (endShaderInner): pocket pixels the second draw left at the seed take the first draw's
     *       depth (or the scene's); every other pixel keeps the second draw's.</li>
     * </ol>
     * The pack then composites a scene in which the water inside the hull was simply never drawn. Known limits:
     * the first draw keeps the FARTHEST fragment beyond an exit (two surfaces stacked beyond a window blend in
     * draw order, and a surface hidden behind opaque terrain beyond the window is not hidden from it), and a
     * second pocket beyond a gap along the same ray is not cleared.
     */
    private static void beginShaderInner(final ClientLevel level, final Object renderer, final Object matrices,
        final double x, final double y, final double z, final Object sampler) {
        if (!prepareFrame(level, false, false)) {
            return;
        }
        final GpuTextureView depth = liveDepth();
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        final GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();

        copyTexture(encoder, depth.texture(), savedDepth);
        drawBoundary(encoder, "armada_pocket_front", savedColorView, frontDepthView,
            frameCameraInside ? 0.0 : 1.0, frontPipeline(), HULLS_ALL, false);
        drawBoundary(encoder, "armada_pocket_exit", savedColorView, exitDepthView, 1.0, exitPipeline(),
            HULLS_ALL, false);

        // Seed for the "beyond" draw.
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_seed_a", savedColorView,
            OptionalInt.empty(), depth, OptionalDouble.of(1.0))) {
            pass.setPipeline(seedAPipeline());
            pass.bindTexture("SavedDepth", savedDepthView, nearest);
            pass.bindTexture("ExitDepth", exitDepthView, nearest);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        // The "beyond" draw: the layer again, through Sodium (and Iris) exactly as the real one, with the depth
        // test turned to GREATER by MixinShaderChunkRendererPocketDepth once Sodium has set its state.
        beyondPass = true;
        reentrant = true;
        try {
            ((SodiumWorldRenderer) renderer).drawChunkLayer(ChunkSectionLayerGroup.TRANSLUCENT,
                (ChunkRenderMatrices) matrices, x, y, z, (GpuSampler) sampler);
        } finally {
            reentrant = false;
            beyondPass = false;
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
        }
        copyTexture(encoder, depth.texture(), afterADepth);

        // Seed for Sodium's own draw, which follows this hook.
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_seed_b", savedColorView,
            OptionalInt.empty(), depth, OptionalDouble.of(1.0))) {
            pass.setPipeline(seedBPipeline());
            pass.bindTexture("SavedDepth", savedDepthView, nearest);
            pass.bindTexture("FrontDepth", frontDepthView, nearest);
            pass.bindTexture("ExitDepth", exitDepthView, nearest);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        frameShader = true;
        frameActive = true;
        framesShader++;
    }

    private static void endShaderInner() {
        final GpuTextureView depth = liveDepth();
        if (depth == null) {
            return;
        }
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        copyTexture(encoder, depth.texture(), currentDepth);
        final GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_restore_b", savedColorView,
            OptionalInt.empty(), depth, OptionalDouble.of(1.0))) {
            pass.setPipeline(restoreBPipeline());
            pass.bindTexture("SavedDepth", savedDepthView, nearest);
            pass.bindTexture("FrontDepth", frontDepthView, nearest);
            pass.bindTexture("ExitDepth", exitDepthView, nearest);
            pass.bindTexture("AfterADepth", afterADepthView, nearest);
            pass.bindTexture("CurrentDepth", currentDepthView, nearest);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        framesRestored++;
    }

    /**
     * Under a shaderpack, the mask: nothing is drawn twice and no colour is touched. The pocket's span per pixel
     * goes into FRONT and BACK as without a pack; then the live depth is pushed forward to the pocket's entry (0
     * for the hull the camera stands in) on every pixel where a visible pocket has the opaque scene ending
     * inside it or on its far side, or has the sea's surface crossing the pixel's ray inside it. The world's
     * translucent layer then draws through the pack as usual and simply cannot land water there.
     * {@link #endMaskInner} puts the real depth back before anything else reads it, so the pack composites a
     * scene in which that water was never drawn.
     *
     * <p>The second case is what a hull of glass needs. A ship's glass is drawn after the world's water, so
     * through it the opaque scene is the sea bed, far beyond the pocket, and the first case never holds; the
     * same goes for an open hatch seen from below, or the holes of a trapdoor. The water cannot be read back
     * under a pack, so where it will land is predicted from the water level beside the hull (see
     * {@link #drawLevel}), allowing for the few centimetres a pack may lower the surface by. Waves a pack moves
     * further than that are not covered, and on a pixel masked this way no translucent block of the world
     * beyond the entry is drawn either.
     *
     * <p>Where the view runs on past the pocket and the surface does not cross the ray inside it, nothing is
     * masked: the sea beyond has to draw, and one depth value cannot let it through while holding back water in
     * the room.
     *
     * <p>"On its far side" is measured against the pocket grown by one cell (the shell mesh), not the pocket
     * itself, as on the path without a pack. Any block is a wall to the fill, and a wall that is not a full cube
     * -- a slab deck, a stair-built bilge, a chest, a trapdoor -- shows its surface somewhere inside its own
     * cell, beyond the pocket's boundary face; against the exact boundary those pixels read as "the view runs
     * on" and kept their water. FRONT stays exact: where the water may start again is the pocket's own near face.
     */
    private static void beginMaskInner(final ClientLevel level) {
        if (!prepareFrame(level, true, false)) {
            return;
        }
        final GpuTextureView depth = liveDepth();
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        final GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();

        copyTexture(encoder, depth.texture(), savedDepth);
        // The spans as for the restore (see beginInner): the hulls the camera is outside of into FRONT and BACK,
        // the far side of the one it stands in into OWN BACK. Both far sides come from the shell meshes.
        drawBoundary(encoder, "armada_pocket_front", savedColorView, frontDepthView, 1.0, frontPipeline(),
            HULLS_OTHER, false);
        drawBoundary(encoder, "armada_pocket_back", savedColorView, backDepthView, 0.0, backPipeline(),
            HULLS_OTHER, true);
        drawBoundary(encoder, "armada_pocket_own_back", savedColorView, exitDepthView, 0.0, backPipeline(),
            HULLS_CAMERA, true);
        // Where each ray leaves the sea's surface, into LEVEL. Like the three above it is a texture of ours:
        // the live depth is only ever written by the full-screen pass below.
        drawLevel(encoder);

        // No clear: every pixel the shader does not write keeps the scene's own depth.
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_mask", savedColorView,
            OptionalInt.empty(), depth, OptionalDouble.empty())) {
            pass.setPipeline(maskPipeline());
            pass.bindTexture("SavedDepth", savedDepthView, nearest);
            pass.bindTexture("FrontDepth", frontDepthView, nearest);
            pass.bindTexture("BackDepth", backDepthView, nearest);
            pass.bindTexture("OwnBackDepth", exitDepthView, nearest);
            pass.bindTexture("LevelDepth", afterADepthView, nearest);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        frameMask = true;
        frameActive = true;
        framesMasked++;
        if (frameLevelCount > 0) {
            framesLevel++;
        }
    }

    private static void endMaskInner() {
        final GpuTextureView depth = liveDepth();
        if (depth == null) {
            return;
        }
        final CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        copyTexture(encoder, depth.texture(), currentDepth);
        final GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        final RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        final GpuBuffer quadIndices = seq.getBuffer(6);
        final VertexFormat.IndexType quadIndexType = seq.type();
        // The mirror of the mask: the same tests on the same textures (LEVEL has not been written since), so
        // exactly the pixels it pushed forward get the scene's depth back.
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_mask_restore", savedColorView,
            OptionalInt.empty(), depth, OptionalDouble.empty())) {
            pass.setPipeline(maskRestorePipeline());
            pass.bindTexture("SavedDepth", savedDepthView, nearest);
            pass.bindTexture("FrontDepth", frontDepthView, nearest);
            pass.bindTexture("BackDepth", backDepthView, nearest);
            pass.bindTexture("OwnBackDepth", exitDepthView, nearest);
            pass.bindTexture("LevelDepth", afterADepthView, nearest);
            pass.bindTexture("CurrentDepth", currentDepthView, nearest);
            pass.setVertexBuffer(0, quadBuffer);
            pass.setIndexBuffer(quadIndices, quadIndexType);
            pass.drawIndexed(0, 0, 6, 1);
        }
        framesRestored++;
    }

    /** Which of the frame's hulls a boundary draw takes: all of them, those the camera stands in, or the rest. */
    private static final int HULLS_ALL = 0;
    private static final int HULLS_CAMERA = 1;
    private static final int HULLS_OTHER = 2;

    /**
     * Clear {@code depth} to {@code clearDepth}, then draw into it the boundary of the frame's hulls that
     * {@code hulls} names. The clear happens as the pass opens, so a pass that finds no hull to draw still leaves
     * the texture cleared. {@code shell} draws each pocket grown by one cell where the ship has that mesh, and
     * the pocket itself where it has not: every far side is drawn that way, every near side from the pocket.
     */
    private static void drawBoundary(final CommandEncoder encoder, final String label, final GpuTextureView color,
        final GpuTextureView depth, final double clearDepth, final RenderPipeline pipeline, final int hulls,
        final boolean shell) {
        try (RenderPass pass = encoder.createRenderPass(() -> label, color, OptionalInt.empty(), depth,
            OptionalDouble.of(clearDepth))) {
            pass.setPipeline(pipeline);
            RenderSystem.bindDefaultUniforms(pass);
            for (int i = 0; i < FRAME_MESHES.size(); i++) {
                if (hulls != HULLS_ALL && FRAME_CAMERA_IN.get(i) != (hulls == HULLS_CAMERA)) {
                    continue;
                }
                final ShipMesh mesh = FRAME_MESHES.get(i);
                final boolean grown = shell && mesh.shellVertexBuffer != null && mesh.shellIndexCount > 0;
                pass.setUniform("DynamicTransforms", frameTransforms[i]);
                pass.setVertexBuffer(0, grown ? mesh.shellVertexBuffer : mesh.vertexBuffer);
                pass.setIndexBuffer(frameIndexBuffer, frameIndexType);
                pass.drawIndexed(0, 0, grown ? mesh.shellIndexCount : mesh.indexCount, 1);
            }
        }
    }

    /**
     * LEVEL, for the mask alone: where each pixel's ray leaves the thin band the sea's surface lies in beside
     * a hull at the surface. The band is a closed slab -- top, bottom and four sides -- from LEVEL_BAND under
     * the water level up to it, over the pocket's world footprint and LEVEL_REACH around. It is drawn like
     * BACK, with the same pipeline: GREATER into a texture cleared to near, so the farthest face on a pixel is
     * kept and 0 means no slab is there. A ray that crosses the surface inside the hull leaves the slab through
     * its top or bottom inside her; one that runs along inside the band leaves through a side beyond her, which
     * the mask reads as outside the span. Two bare faces would not do: near the footprint's edge only one of
     * them is on the pixel. Slabs at one height combine exactly, which is why a frame has one level.
     *
     * <p>The texture is AFTER_A's, which no pass of the mask's path uses otherwise. A frame without a slab
     * still clears it, as the pass opens.
     */
    private static void drawLevel(final CommandEncoder encoder) {
        try (RenderPass pass = encoder.createRenderPass(() -> "armada_pocket_level", savedColorView,
            OptionalInt.empty(), afterADepthView, OptionalDouble.of(0.0))) {
            pass.setPipeline(backPipeline());
            RenderSystem.bindDefaultUniforms(pass);
            final int first = FRAME_MESHES.size();
            for (int i = 0; i < frameLevelCount; i++) {
                pass.setUniform("DynamicTransforms", frameTransforms[first + i]);
                pass.setVertexBuffer(0, levelCubeBuffer);
                pass.setIndexBuffer(frameIndexBuffer, frameIndexType);
                pass.drawIndexed(0, 0, LEVEL_CUBE_INDICES, 1);
            }
        }
    }

    // endregion

    // region the surface test

    /**
     * Does the water's surface pass through this pocket's world-space extent? The eight corners of the pocket's
     * ship-space box give its world extent (conservative for a rolled hull). A ship with a shell is tested
     * with that box grown by one cell on every side first: the far side of her pocket lies a cell beyond it,
     * and the surface standing in that cell (over a carpet, under a trapdoor) has to bring her into the frame.
     *
     * <p>The surface height is read in the column under the pocket's centre. Where that column holds no water
     * in range (a reef or a pier post under her middle) the columns at the four quarter points of the pocket's
     * world footprint are tried, low X low Z, high X low Z, low X high Z, high X high Z, and the first that
     * finds water decides. No water in any of them -- a hull in the air, or on land -- answers no.
     *
     * <p>A yes leaves the level, the footprint and the centre of the pocket's box on the mesh for this frame.
     */
    private static boolean straddlesSurface(final ClientLevel level, final Matrix4dc shipToWorld,
        final ShipMesh mesh, final Vector3d scratch) {
        final int grow = mesh.shellVertexBuffer != null && mesh.shellIndexCount > 0 ? 1 : 0;
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double footMinX = Double.MAX_VALUE;
        double footMaxX = -Double.MAX_VALUE;
        double footMinZ = Double.MAX_VALUE;
        double footMaxZ = -Double.MAX_VALUE;
        double sumX = 0.0;
        double sumY = 0.0;
        double sumZ = 0.0;
        for (int corner = 0; corner < 8; corner++) {
            final boolean highX = (corner & 1) != 0;
            final boolean highY = (corner & 2) != 0;
            final boolean highZ = (corner & 4) != 0;
            // The pocket's own box: its footprint and its centre.
            shipToWorld.transformPosition(
                highX ? mesh.maxX : mesh.minX,
                highY ? mesh.maxY : mesh.minY,
                highZ ? mesh.maxZ : mesh.minZ, scratch);
            footMinX = Math.min(footMinX, scratch.x);
            footMaxX = Math.max(footMaxX, scratch.x);
            footMinZ = Math.min(footMinZ, scratch.z);
            footMaxZ = Math.max(footMaxZ, scratch.z);
            sumX += scratch.x;
            sumY += scratch.y;
            sumZ += scratch.z;
            // The box the surface is tested against: a cell larger where she has a shell.
            if (grow != 0) {
                shipToWorld.transformPosition(
                    highX ? mesh.maxX + grow : mesh.minX - grow,
                    highY ? mesh.maxY + grow : mesh.minY - grow,
                    highZ ? mesh.maxZ + grow : mesh.minZ - grow, scratch);
            }
            minY = Math.min(minY, scratch.y);
            maxY = Math.max(maxY, scratch.y);
        }
        double surface = waterSurface(level, sumX / 8.0, sumZ / 8.0, maxY, minY);
        for (int quarter = 0; quarter < 4 && Double.isNaN(surface); quarter++) {
            surface = waterSurface(level,
                footMinX + (footMaxX - footMinX) * ((quarter & 1) == 0 ? 0.25 : 0.75),
                footMinZ + (footMaxZ - footMinZ) * ((quarter & 2) == 0 ? 0.25 : 0.75), maxY, minY);
        }
        if (Double.isNaN(surface)) {
            return false;
        }
        if (surface <= minY - SURFACE_MARGIN || surface >= maxY + SURFACE_MARGIN) {
            return false;
        }
        mesh.surfaceY = surface;
        mesh.footMinX = footMinX;
        mesh.footMaxX = footMaxX;
        mesh.footMinZ = footMinZ;
        mesh.footMaxZ = footMaxZ;
        mesh.centreX = sumX / 8.0;
        mesh.centreY = sumY / 8.0;
        mesh.centreZ = sumZ / 8.0;
        return true;
    }

    /**
     * The height of the water's surface in one column, or NaN if there is no water between {@code lowY} and a
     * good way above {@code highY}. Starts at the pocket's top: in water, walk up to the surface; in air, walk
     * down to the water. Either way the answer is the top of the water body nearest the pocket.
     */
    private static double waterSurface(final ClientLevel level, final double x, final double z,
        final double highY, final double lowY) {
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final int bx = (int) Math.floor(x);
        final int bz = (int) Math.floor(z);
        int y = (int) Math.floor(highY);
        cursor.set(bx, y, bz);
        if (level.getFluidState(cursor).is(FluidTags.WATER)) {
            // Under water: climb until the column turns to something else; the last water block is the top.
            for (int step = 0; step < 64; step++) {
                cursor.set(bx, y + 1, bz);
                if (!level.getFluidState(cursor).is(FluidTags.WATER)) {
                    break;
                }
                y++;
            }
            cursor.set(bx, y, bz);
            final FluidState top = level.getFluidState(cursor);
            return y + top.getHeight(level, cursor);
        }
        // In air: descend to the water, but not much past the pocket's bottom.
        final int floor = (int) Math.floor(lowY) - 1;
        for (; y >= floor; y--) {
            cursor.set(bx, y, bz);
            final FluidState fluid = level.getFluidState(cursor);
            if (fluid.is(FluidTags.WATER)) {
                return y + fluid.getHeight(level, cursor);
            }
        }
        return Double.NaN;
    }

    /**
     * (0.1.4) The kelp pass's gate: does this pocket reach into a world chunk section that holds kelp, seagrass
     * or sea pickles ({@link #HIDDEN_PLANT})? The box is the pocket's ship-space box, grown by one cell where she
     * has a shell (her span reaches that far), through her render pose: the world box of its eight corners,
     * conservative for a rolled hull. Each section under it is asked through its palette
     * ({@code LevelChunkSection.maybeHas}): no block is read, and a palette can only over-answer (a state taken
     * away stays in it until the section is rewritten), which costs a pass that restores nothing, never a plant
     * left showing. Sections all air, and chunks this client does not have, are passed over; nothing is loaded.
     * Past {@link #MAX_PLANT_SECTIONS} sections that hold anything the answer is yes without looking further.
     * Asked per ship per frame, so a fast ship never outruns it.
     */
    private static boolean nearPlants(final ClientLevel level, final Matrix4dc shipToWorld, final ShipMesh mesh,
        final Vector3d scratch) {
        final int grow = mesh.shellVertexBuffer != null && mesh.shellIndexCount > 0 ? 1 : 0;
        double minX = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int corner = 0; corner < 8; corner++) {
            shipToWorld.transformPosition(
                (corner & 1) != 0 ? mesh.maxX + grow : mesh.minX - grow,
                (corner & 2) != 0 ? mesh.maxY + grow : mesh.minY - grow,
                (corner & 4) != 0 ? mesh.maxZ + grow : mesh.minZ - grow, scratch);
            minX = Math.min(minX, scratch.x);
            maxX = Math.max(maxX, scratch.x);
            minY = Math.min(minY, scratch.y);
            maxY = Math.max(maxY, scratch.y);
            minZ = Math.min(minZ, scratch.z);
            maxZ = Math.max(maxZ, scratch.z);
        }
        // Section coordinates; the world's sections run from getMinSectionY() up to getMaxSectionY(), inclusive on
        // 1.21.11 (1.21.1's getMaxSection() is exclusive).
        final int sectionX0 = Mth.floor(minX) >> 4;
        final int sectionX1 = Mth.floor(maxX) >> 4;
        final int sectionZ0 = Mth.floor(minZ) >> 4;
        final int sectionZ1 = Mth.floor(maxZ) >> 4;
        final int sectionY0 = Math.max(level.getMinSectionY(), Mth.floor(minY) >> 4);
        final int sectionY1 = Math.min(level.getMaxSectionY(), Mth.floor(maxY) >> 4);
        if (sectionY0 > sectionY1) {
            return false;
        }
        // The same ceiling on the chunk columns walked, so a vast box cannot make the walk itself long.
        if ((long) (sectionX1 - sectionX0 + 1) * (sectionZ1 - sectionZ0 + 1) > MAX_PLANT_SECTIONS) {
            return true;
        }
        int asked = 0;
        for (int sectionX = sectionX0; sectionX <= sectionX1; sectionX++) {
            for (int sectionZ = sectionZ0; sectionZ <= sectionZ1; sectionZ++) {
                final LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
                if (chunk == null) {
                    continue;
                }
                for (int sectionY = sectionY0; sectionY <= sectionY1; sectionY++) {
                    final LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
                    if (section.hasOnlyAir()) {
                        continue;
                    }
                    if (++asked > MAX_PLANT_SECTIONS || section.maybeHas(HIDDEN_PLANT)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // endregion

    // region targets + scratch

    /** Honour the target overrides exactly as vanilla does. */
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

    /**
     * Scratch textures sized and formatted like the live ones; rebuilt when either changes, and whenever the live
     * depth texture is a different object than the one they were built against (see {@link #scratchLiveDepth}).
     */
    private static boolean ensureScratch(final GpuTextureView depth, final GpuTextureView color) {
        final GpuTexture liveDepthTex = depth.texture();
        final GpuTexture liveColorTex = color.texture();
        final int w = liveDepthTex.getWidth(0);
        final int h = liveDepthTex.getHeight(0);
        if (w <= 0 || h <= 0 || liveColorTex.getWidth(0) != w || liveColorTex.getHeight(0) != h) {
            return false;
        }
        if (savedDepth != null && scratchLiveDepth == liveDepthTex
            && savedDepth.getWidth(0) == w && savedDepth.getHeight(0) == h
            && savedDepth.getFormat() == liveDepthTex.getFormat()
            && savedColor != null && savedColor.getFormat() == liveColorTex.getFormat()) {
            return true;
        }
        closeScratch();
        scratchLiveDepth = liveDepthTex;
        final int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_RENDER_ATTACHMENT;
        savedColor = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_saved_color", usage, liveColorTex.getFormat(), w, h, 1, 1);
        savedColorView = RenderSystem.getDevice().createTextureView(savedColor);
        savedDepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_saved_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        savedDepthView = RenderSystem.getDevice().createTextureView(savedDepth);
        currentDepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_current_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        currentDepthView = RenderSystem.getDevice().createTextureView(currentDepth);
        frontDepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_front_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        frontDepthView = RenderSystem.getDevice().createTextureView(frontDepth);
        backDepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_back_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        backDepthView = RenderSystem.getDevice().createTextureView(backDepth);
        exitDepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_exit_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        exitDepthView = RenderSystem.getDevice().createTextureView(exitDepth);
        afterADepth = RenderSystem.getDevice().createTexture(
            () -> "armada_pocket_after_a_depth", usage, liveDepthTex.getFormat(), w, h, 1, 1);
        afterADepthView = RenderSystem.getDevice().createTextureView(afterADepth);
        LOGGER.info("Pocket occluder scratch {}x{} (colour {}, depth {})", w, h,
            liveColorTex.getFormat(), liveDepthTex.getFormat());
        return true;
    }

    private static void copyTexture(final CommandEncoder encoder, final GpuTexture from, final GpuTexture to) {
        encoder.copyTextureToTexture(from, to, 0, 0, 0, 0, 0, from.getWidth(0), from.getHeight(0));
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
                    () -> "armada_pocket_restore_quad", GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
            }
        }
    }

    /** The unit cube the surface slabs are stretched from: the six faces of one cell, as the boundary's quads. */
    private static void ensureLevelCube() {
        if (levelCubeBuffer != null) {
            return;
        }
        final LongOpenHashSet cell = new LongOpenHashSet();
        cell.add(BlockPos.asLong(0, 0, 0));
        try (ByteBufferBuilder byteBuilder = new ByteBufferBuilder(512)) {
            final BufferBuilder builder =
                new BufferBuilder(byteBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            emitExteriorFaces(builder, cell, 0, 0, 0, 0, 0, 0);
            try (MeshData data = builder.buildOrThrow()) {
                levelCubeBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "armada_pocket_level_cube", GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
            }
        }
    }

    private static void closeScratch() {
        savedColorView = closeView(savedColorView);
        savedColor = closeTexture(savedColor);
        savedDepthView = closeView(savedDepthView);
        savedDepth = closeTexture(savedDepth);
        currentDepthView = closeView(currentDepthView);
        currentDepth = closeTexture(currentDepth);
        frontDepthView = closeView(frontDepthView);
        frontDepth = closeTexture(frontDepth);
        backDepthView = closeView(backDepthView);
        backDepth = closeTexture(backDepth);
        exitDepthView = closeView(exitDepthView);
        exitDepth = closeTexture(exitDepth);
        afterADepthView = closeView(afterADepthView);
        afterADepth = closeTexture(afterADepth);
        scratchLiveDepth = null;
    }

    private static GpuTextureView closeView(final GpuTextureView view) {
        if (view != null) {
            view.close();
        }
        return null;
    }

    private static GpuTexture closeTexture(final GpuTexture texture) {
        if (texture != null) {
            texture.close();
        }
        return null;
    }

    // endregion

    // region mesh

    /**
     * Read up to {@link #SCAN_BUDGET} more blocks of a ship's shipyard box -- starting a read if none is in
     * progress -- and turn a finished read into the pocket's exterior boundary, in ship space.
     */
    private static void scan(final ClientLevel level, final LoadedShip ship, final ShipMesh mesh, final long now) {
        if (mesh.scan == null) {
            final var aabb = ship.getShipAABB();
            if (aabb == null) {
                // No block box (yet: a ship just made has none on the client for a moment).
                mesh.close();
                mesh.nextScanMs = now + emptyRescanDelay(mesh, now, false);
                return;
            }
            // Every shipyard chunk under the box should have arrived. On the client a chunk that has not reads
            // as air (VS2 hands out an empty placeholder, and ClientLevel.hasChunk answers true for anything), and
            // one read like that used to stamp a freshly loaded submarine "no sub air" for 30 s: the sea in the
            // cabin right after logging in, teleporting or assembling. So the chunks are checked against VS2's
            // own store of received ship chunks -- for a bounded while: a corner chunk the server never sends
            // must not hold the scan up for good.
            if (now - mesh.chunkWaitSince < CHUNK_WAIT_MAX_MS || mesh.chunkWaitSince == 0L) {
                final var shipChunks = ((ClientChunkCacheDuck) level.getChunkSource()).vs$getShipChunks();
                for (int cx = aabb.minX() >> 4; cx <= aabb.maxX() >> 4; cx++) {
                    for (int cz = aabb.minZ() >> 4; cz <= aabb.maxZ() >> 4; cz++) {
                        if (!shipChunks.containsKey(ChunkPos.asLong(cx, cz))) {
                            if (mesh.chunkWaitSince == 0L) {
                                mesh.chunkWaitSince = now;
                            }
                            mesh.nextScanMs = now + CHUNK_RETRY_MS;
                            return;
                        }
                    }
                }
            }
            mesh.chunkWaitSince = 0L;
            mesh.scan = new Scan(aabb.minX(), aabb.minY(), aabb.minZ(), aabb.maxX(), aabb.maxY(), aabb.maxZ());
        }

        // Pass 1, a slice at a time: which voxels are sub air. Packed BlockPos longs: the set is what makes
        // "exterior" cheap in pass 2.
        final Scan s = mesh.scan;
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int budget = SCAN_BUDGET; budget > 0 && !s.done(); budget--) {
            cursor.set(s.x, s.y, s.z);
            final BlockState state = level.getBlockState(cursor);
            // Dry air that has been switched off (a hull going down) is no pocket, but it marks a ship worth
            // reading again soon: the switch may come back on.
            if (SubAir.isDryAir(state.getBlock())) {
                s.dryAirSeen = true;
            }
            if (SubAir.isDry(state)) {
                s.sub |= state.getBlock() == EurekaBlocks.INSTANCE.getSUB_AIR().get();
                s.sumX += s.x + 0.5;
                s.sumY += s.y + 0.5;
                s.sumZ += s.z + 0.5;
                final long packed = BlockPos.asLong(s.x, s.y, s.z);
                s.voxels.add(packed);
                // A bijective mix, so swapping one cell for another always changes the sum.
                final long mixed = HashCommon.murmurHash3(packed);
                s.sigSum += mixed;
                s.sigXor ^= mixed;
                s.minX = Math.min(s.minX, s.x);
                s.minY = Math.min(s.minY, s.y);
                s.minZ = Math.min(s.minZ, s.z);
                s.maxX = Math.max(s.maxX, s.x);
                s.maxY = Math.max(s.maxY, s.y);
                s.maxZ = Math.max(s.maxZ, s.z);
                if (s.voxels.size() >= MAX_VOXELS) {
                    if (!mesh.warnedTruncated) {
                        mesh.warnedTruncated = true;
                        LOGGER.warn("Ship {} has more than {} pocket voxels; occluder mesh truncated",
                            ship.getId(), MAX_VOXELS);
                    }
                    s.x = s.x1 + 1;
                    break;
                }
            } else if (!s.windows && (state.getBlock() instanceof HalfTransparentBlock
                || state.getBlock() instanceof IronBarsBlock)) {
                s.windows = true;
            }
            if (++s.z > s.z1) {
                s.z = s.z0;
                if (++s.y > s.y1) {
                    s.y = s.y0;
                    s.x++;
                }
            }
        }
        if (!s.done()) {
            return; // the rest next frame; the mesh in use stays up meanwhile
        }
        mesh.scan = null;
        finish(level, ship, mesh, s, now);
    }

    /**
     * How long until a ship that just read as having no pocket is read again. A newly seen ship soon: the server
     * lays her dry air a moment after she is made, and a read that came first would otherwise leave the sea in
     * her hold until the slow cadence came round. After that, a ship carrying dry air that is switched off is
     * read as often as one with a pocket (the switch may come back on), and one with none at all seldom.
     */
    private static long emptyRescanDelay(final ShipMesh mesh, final long now, final boolean dryAirSeen) {
        if (now - mesh.firstSeenMs < NEW_SHIP_WINDOW_MS) {
            return NEW_SHIP_RETRY_MS;
        }
        return dryAirSeen ? REBUILD_INTERVAL_MS : EMPTY_REBUILD_INTERVAL_MS;
    }

    /**
     * A finished read becomes the boundary mesh and its shell -- or nothing, for a ship without sub air. A read
     * that found the very pocket the meshes in use were built from leaves them alone.
     */
    private static void finish(final ClientLevel level, final LoadedShip ship, final ShipMesh mesh, final Scan s,
        final long now) {
        if (s.voxels.isEmpty()) {
            mesh.close();
            mesh.nextScanMs = now + emptyRescanDelay(mesh, now, s.dryAirSeen);
            if (debug) {
                LOGGER.info("Pocket occluder: ship {} scanned [{},{},{}]..[{},{},{}] and found no sub air",
                    ship.getId(), s.x0, s.y0, s.z0, s.x1, s.y1, s.z1);
            }
            return;
        }
        mesh.nextScanMs = now + REBUILD_INTERVAL_MS;
        // (0.1.5) What the shader fog asks of her, taken at every read: a window can come or go without her dry cells changing.
        mesh.sub = s.sub;
        mesh.windows = s.windows;
        mesh.middleX = s.sumX / s.voxels.size();
        mesh.middleY = s.sumY / s.voxels.size();
        mesh.middleZ = s.sumZ / s.voxels.size();
        // The same dry cells as last time, by count, corner and signature: the boundary and the shell follow
        // from the cells alone, so both are what a rebuild would make again. Most reads end here; a mesh that
        // was closed for any reason has a count of 0 and never matches.
        if (mesh.vertexBuffer != null && mesh.indexCount > 0 && mesh.voxels == s.voxels.size()
            && mesh.sigSum == s.sigSum && mesh.sigXor == s.sigXor
            && mesh.minX == s.minX && mesh.minY == s.minY && mesh.minZ == s.minZ) {
            return;
        }
        mesh.close();
        mesh.minX = s.minX;
        mesh.minY = s.minY;
        mesh.minZ = s.minZ;
        mesh.maxX = s.maxX + 1;
        mesh.maxY = s.maxY + 1;
        mesh.maxZ = s.maxZ + 1;

        // Pass 2: one quad per voxel face that borders something other than sub air. That is the pocket's
        // boundary, and nothing else: interior faces would only add candidates that can never be the nearest
        // or farthest along a ray.
        int faces = 0;
        try (ByteBufferBuilder byteBuilder = new ByteBufferBuilder(4096)) {
            final BufferBuilder builder =
                new BufferBuilder(byteBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            final var it = s.voxels.iterator();
            while (it.hasNext()) {
                final long packed = it.nextLong();
                final int x = BlockPos.getX(packed);
                final int y = BlockPos.getY(packed);
                final int z = BlockPos.getZ(packed);
                faces += emitExteriorFaces(builder, s.voxels, x, y, z, x - s.minX, y - s.minY, z - s.minZ);
            }
            final MeshData data = builder.build();
            if (data == null) {
                return;
            }
            try (data) {
                mesh.vertexBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "armada_pocket_boundary_verts", GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
                mesh.indexCount = data.drawState().indexCount();
                mesh.voxels = s.voxels.size();
                mesh.faces = faces;
                mesh.sigSum = s.sigSum;
                mesh.sigXor = s.sigXor;
                LOGGER.debug("Pocket occluder: ship {} has {} sub-air voxels, {} boundary faces",
                    ship.getId(), s.voxels.size(), faces);
            }
        }
        // The shell goes with every boundary, with or without a shaderpack: the restore and the mask both take
        // the pocket's far side from it.
        if (mesh.vertexBuffer != null) {
            buildShell(level, mesh, s);
        }
    }

    /**
     * The second mesh of a ship with a pocket: the boundary of the pocket grown by one cell in every direction,
     * edge and corner neighbours included, in the pocket mesh's own local coordinates. "The far side of the
     * pocket" is measured against it on every path, so the cell of a wall that does not fill it still lies on
     * the near side of that far side from any angle (see {@link #beginInner} and {@link #beginMaskInner}). A
     * pocket past either ceiling ({@link #SHELL_MAX_CELLS}, {@link #SHELL_MAX_FACES}) gets no shell.
     */
private static final Direction[] SIDES = Direction.values();

    /**
     * Takes out of a grown shell every cell beside the pocket that is open to the outside: plain air with plain air
     * beside it, or a block that leaves a face open toward plain air -- a bottom slab in a rail, a pane in a wall, a
     * top slab under the hull. The shell is there so that the sea standing in the empty part of a wall INSIDE the
     * hull (a slab deck, stairs, a chest) is still taken away. The empty part of a cell that opens onto the outside is
     * the sea's own, and taking the sea out there cut a hole through it to whatever lay beyond: a rail slab at the
     * waterline showed the hull of the next ship under the water through its empty top half. A block whose face
     * toward the outside is whole (a full block, a bottom slab's underside) keeps its cell.
     */
    private static void trimOpenCells(final ClientLevel level, final LongOpenHashSet pocket,
        final LongOpenHashSet shell) {
        final BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos side = new BlockPos.MutableBlockPos();
        final var it = shell.iterator();
        while (it.hasNext()) {
            final long packed = it.nextLong();
            if (pocket.contains(packed)) {
                continue;
            }
            cell.set(packed);
            final BlockState state = level.getBlockState(cell);
            for (final Direction d : SIDES) {
                side.setWithOffset(cell, d);
                if (pocket.contains(side.asLong())) {
                    continue;
                }
                final BlockState beside = level.getBlockState(side);
                if (!beside.isAir() || SubAir.isDry(beside)) {
                    continue; // a block, or dry air: not the outside
                }
                if (state.isAir() || !state.isFaceSturdy(level, cell, d)) {
                    it.remove();
                    break;
                }
            }
        }
    }

    private static void buildShell(final ClientLevel level, final ShipMesh mesh, final Scan s) {
        final LongOpenHashSet shell = new LongOpenHashSet(s.voxels);
        // One axis at a time. Growing by a cell along X, then what that gave along Y, then along Z, reaches
        // all 26 neighbours of every voxel while adding little more than the pocket's own surface.
        for (int axis = 0; axis < 3; axis++) {
            final int dx = axis == 0 ? 1 : 0;
            final int dy = axis == 1 ? 1 : 0;
            final int dz = axis == 2 ? 1 : 0;
            for (final long packed : shell.toLongArray()) {
                final int x = BlockPos.getX(packed);
                final int y = BlockPos.getY(packed);
                final int z = BlockPos.getZ(packed);
                shell.add(BlockPos.asLong(x - dx, y - dy, z - dz));
                shell.add(BlockPos.asLong(x + dx, y + dy, z + dz));
            }
            if (shell.size() > SHELL_MAX_CELLS) {
                return; // this ship is then measured against her pocket itself
            }
        }
        trimOpenCells(level, s.voxels, shell);
        try (ByteBufferBuilder byteBuilder = new ByteBufferBuilder(4096)) {
            final BufferBuilder builder =
                new BufferBuilder(byteBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            int faces = 0;
            final var it = shell.iterator();
            while (it.hasNext()) {
                final long packed = it.nextLong();
                final int x = BlockPos.getX(packed);
                final int y = BlockPos.getY(packed);
                final int z = BlockPos.getZ(packed);
                faces += emitExteriorFaces(builder, shell, x, y, z, x - s.minX, y - s.minY, z - s.minZ);
                if (faces > SHELL_MAX_FACES) {
                    return; // too scattered a pocket: no shell, as past the cell ceiling
                }
            }
            final MeshData data = builder.build();
            if (data == null) {
                return;
            }
            try (data) {
                mesh.shellVertexBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "armada_pocket_shell_verts", GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
                mesh.shellIndexCount = data.drawState().indexCount();
            }
        }
    }

    /** The faces of one voxel whose neighbour is not sub air, at mesh-local coordinates. Returns how many. */
    private static int emitExteriorFaces(final BufferBuilder b, final LongOpenHashSet voxels,
        final int wx, final int wy, final int wz, final int x, final int y, final int z) {
        final float x0 = x;
        final float y0 = y;
        final float z0 = z;
        final float x1 = x + 1.0f;
        final float y1 = y + 1.0f;
        final float z1 = z + 1.0f;
        final int argb = 0xFFFFFFFF;
        int faces = 0;
        if (!voxels.contains(BlockPos.asLong(wx, wy - 1, wz))) {
            quad(b, argb, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy + 1, wz))) {
            quad(b, argb, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy, wz - 1))) {
            quad(b, argb, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy, wz + 1))) {
            quad(b, argb, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx - 1, wy, wz))) {
            quad(b, argb, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx + 1, wy, wz))) {
            quad(b, argb, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
            faces++;
        }
        return faces;
    }

    private static void quad(final BufferBuilder b, final int argb,
        final float ax, final float ay, final float az, final float bx, final float by, final float bz,
        final float cx, final float cy, final float cz, final float dx, final float dy, final float dz) {
        b.addVertex(ax, ay, az).setColor(argb);
        b.addVertex(bx, by, bz).setColor(argb);
        b.addVertex(cx, cy, cz).setColor(argb);
        b.addVertex(dx, dy, dz).setColor(argb);
    }

    // endregion

    // region pipelines

    private static RenderPipeline frontPipeline() {
        if (frontPipeline == null) {
            frontPipeline = buildBoundaryPipeline("armada/pocket_front", DepthTestFunction.LESS_DEPTH_TEST);
        }
        return frontPipeline;
    }

    private static RenderPipeline backPipeline() {
        if (backPipeline == null) {
            backPipeline = buildBoundaryPipeline("armada/pocket_back", DepthTestFunction.GREATER_DEPTH_TEST);
        }
        return backPipeline;
    }

    private static RenderPipeline restorePipeline() {
        if (restorePipeline == null) {
            restorePipeline = buildRestorePipeline("armada/pocket_restore", false);
        }
        return restorePipeline;
    }

    private static RenderPipeline restoreDebugPipeline() {
        if (restoreDebugPipeline == null) {
            restoreDebugPipeline = buildRestorePipeline("armada/pocket_restore_debug", true);
        }
        return restoreDebugPipeline;
    }

    private static RenderPipeline exitPipeline() {
        if (exitPipeline == null) {
            exitPipeline = buildBoundaryPipeline("armada/pocket_exit", DepthTestFunction.LESS_DEPTH_TEST,
                Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/pocket_exit"));
        }
        return exitPipeline;
    }

    private static RenderPipeline seedAPipeline() {
        if (seedAPipeline == null) {
            seedAPipeline = buildDepthPassPipeline("armada/pocket_seed_a", "core/pocket_seed_a",
                "SavedDepth", "ExitDepth");
        }
        return seedAPipeline;
    }

    private static RenderPipeline seedBPipeline() {
        if (seedBPipeline == null) {
            seedBPipeline = buildDepthPassPipeline("armada/pocket_seed_b", "core/pocket_seed_b",
                "SavedDepth", "FrontDepth", "ExitDepth");
        }
        return seedBPipeline;
    }

    private static RenderPipeline restoreBPipeline() {
        if (restoreBPipeline == null) {
            restoreBPipeline = buildDepthPassPipeline("armada/pocket_restore_b", "core/pocket_restore_b",
                "SavedDepth", "FrontDepth", "ExitDepth", "AfterADepth", "CurrentDepth");
        }
        return restoreBPipeline;
    }

    // The mask writes a depth NEARER than the one in the buffer and its restore a FARTHER one, so LESS and
    // GREATER pass exactly the pixels each shader writes while keeping depth writes on. Every sampler named
    // here is bound by the pass that uses the pipeline: one left unbound would read whatever texture is on its
    // unit.
    private static RenderPipeline maskPipeline() {
        if (maskPipeline == null) {
            maskPipeline = buildDepthPassPipeline("armada/pocket_mask", "core/pocket_mask",
                DepthTestFunction.LESS_DEPTH_TEST, "SavedDepth", "FrontDepth", "BackDepth", "OwnBackDepth",
                "LevelDepth");
        }
        return maskPipeline;
    }

    private static RenderPipeline maskRestorePipeline() {
        if (maskRestorePipeline == null) {
            maskRestorePipeline = buildDepthPassPipeline("armada/pocket_mask_restore", "core/pocket_mask_restore",
                DepthTestFunction.GREATER_DEPTH_TEST, "SavedDepth", "FrontDepth", "BackDepth", "OwnBackDepth",
                "LevelDepth", "CurrentDepth");
        }
        return maskRestorePipeline;
    }

    /**
     * Depth-only write of the boundary into a private depth texture. No culling, so both faces of the boundary
     * take part: with LESS the nearest one wins (FRONT), with GREATER the farthest (BACK). No bias -- these
     * never compete with the water in the live buffer, they only bound its depth.
     */
    private static RenderPipeline buildBoundaryPipeline(final String location, final DepthTestFunction test) {
        return buildBoundaryPipeline(location, test, null);
    }

    /** As above, with an own fragment shader (the EXIT pass keeps only the faces turned toward the camera). */
    private static RenderPipeline buildBoundaryPipeline(final String location, final DepthTestFunction test,
        final Identifier fragmentShader) {
        final RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(location)
            .withVertexShader("core/position_color");
        if (fragmentShader == null) {
            builder.withFragmentShader("core/position_color");
        } else {
            builder.withFragmentShader(fragmentShader);
        }
        return builder
            .withUniform("Projection", UniformType.UNIFORM_BUFFER)
            .withUniform("Fog", UniformType.UNIFORM_BUFFER)
            .withUniform("DynamicTransforms", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(test)
            .withCull(false)
            .withColorWrite(false)
            .withDepthWrite(true)
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS)
            .build();
    }

    /**
     * The full-screen restore. The fragment shader decides per pixel and writes SAVED depth through
     * gl_FragDepth; GREATER (SAVED is never nearer than what the water left) is the depth test that both lets
     * that write through and keeps depth writes on at all -- NO_DEPTH_TEST turns them off. No blending: the
     * saved colour REPLACES what the water blended.
     */
    private static RenderPipeline buildRestorePipeline(final String location, final boolean debugTint) {
        final RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(location)
            .withVertexShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/pocket_restore"))
            .withFragmentShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/pocket_restore"))
            .withSampler("SavedColor")
            .withSampler("SavedDepth")
            .withSampler("CurrentDepth")
            .withSampler("FrontDepth")
            .withSampler("BackDepth")
            .withSampler("OwnBackDepth")
            .withDepthTestFunction(DepthTestFunction.GREATER_DEPTH_TEST)
            .withCull(false)
            .withColorWrite(true)
            .withDepthWrite(true)
            .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.QUADS);
        if (debugTint) {
            builder.withShaderDefine("POCKET_DEBUG");
        }
        return builder.build();
    }

    /**
     * A full-screen depth-only pass of the shaderpack path: its fragment shader decides the depth per pixel and
     * writes it through gl_FragDepth. The pass clears the target to 1.0 first, so LESS lets every value below
     * 1.0 through (and keeps depth writes on -- NO_DEPTH_TEST turns them off); a pixel that should hold 1.0
     * simply discards. Colour writes are off: under a shaderpack the colour is the pack's business.
     */
    private static RenderPipeline buildDepthPassPipeline(final String location, final String fragmentShader,
        final String... samplers) {
        return buildDepthPassPipeline(location, fragmentShader, DepthTestFunction.LESS_DEPTH_TEST, samplers);
    }

    /** As above with the depth test named: the mask's passes do not clear, so the test has to suit what they write. */
    private static RenderPipeline buildDepthPassPipeline(final String location, final String fragmentShader,
        final DepthTestFunction test, final String... samplers) {
        final RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(location)
            .withVertexShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, "core/pocket_restore"))
            .withFragmentShader(Identifier.fromNamespaceAndPath(EurekaMod.MOD_ID, fragmentShader));
        for (final String sampler : samplers) {
            builder.withSampler(sampler);
        }
        return builder
            .withDepthTestFunction(test)
            .withCull(false)
            .withColorWrite(false)
            .withDepthWrite(true)
            .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.QUADS)
            .build();
    }

    // endregion

    /** Client tick: once the world is gone, let go of its level and of every GL object built for it. */
    public static void releaseIfWorldGone(final Minecraft mc) {
        if (mc.level == null && lastLevel != null) {
            clear();
        }
    }

    /** Drop every cached mesh and scratch texture (level change, or after a failure). */
    public static void clear() {
        for (final ShipMesh m : MESHES.values()) {
            m.close();
        }
        MESHES.clear();
        FRAME_MESHES.clear();
        FRAME_CAMERA_IN.clear();
        frameLevelCount = 0;
        frameActive = false;
        frameShader = false;
        frameMask = false;
        reentrant = false;
        beyondPass = false;
        lastActiveShips = 0;
        lastLevelY = Double.NaN;
        // (0.1.4) The kelp pass's frame goes with them (its counters and latch stay for /vs sub-status).
        cutoutFrameActive = false;
        lastKelpShips = 0;
        closeScratch();
        if (quadBuffer != null) {
            quadBuffer.close();
            quadBuffer = null;
        }
        if (levelCubeBuffer != null) {
            levelCubeBuffer.close();
            levelCubeBuffer = null;
        }
        lastLevel = null;
    }
}
