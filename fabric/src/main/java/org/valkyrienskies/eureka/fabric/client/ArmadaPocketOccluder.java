package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaBlocks;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.armada.SubAir;
import org.valkyrienskies.mod.common.VSClientGameUtils;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.mixinducks.client.world.ClientChunkCacheDuck;

/**
 * Removes the world's water from inside a hull's dry pocket -- a submarine's sub air, a boat's hull air -- and
 * only from inside it.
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
 *       any ray FRONT..BACK is the span of the pocket. The faces drawn into BACK are those of the pocket's
 *       shell, the pocket grown by one cell in every direction: a slab, a stair, a trapdoor or the wheel is no
 *       dry air, so the pocket itself ends at that cell's face, and the sea's surface standing in the part of
 *       the cell the block does not fill would lie just beyond it. FRONT stays the pocket's own. A pocket the
 *       camera itself is inside of has no near side to draw: its far side goes into a third texture, OWN BACK,
 *       and its span runs from the eye to that. The other pockets on screen share one FRONT..BACK of their own,
 *       so the sea in front of another boat stays when the view is from inside a cabin.</li>
 *   <li>The world's translucent terrain draws exactly as it normally would. Nothing of ours is in the live
 *       depth buffer.</li>
 *   <li>{@link #endWorldTranslucent}: copy the live depth to CURRENT and run one full-screen pass. A pixel
 *       whose CURRENT is nearer than SAVED had translucent geometry land on it; if that depth lies within
 *       FRONT..BACK, or between the eye and OWN BACK, the fragment was inside a pocket, and the pixel gets
 *       SAVED colour and SAVED depth back. Every other pixel is untouched.</li>
 * </ol>
 * Water outside a pocket's span is never affected, in any direction, so a hull can be looked through from
 * outside and the surface above a shallow submerged roof stays. The one loss is the water BEHIND an in-pocket
 * fragment along the same ray (the sea surface beyond the far wall, seen through the interior plane): its
 * contribution was blended under the interior fragment and the restore removes both. The old pass lost that
 * too.
 *
 * <p>The pocket mesh is the exterior boundary of the ship's dry air (sub air or hull air that has not been
 * switched off), in ship space, and the shell is built beside it at every build, shaderpack or none. The ship's
 * blocks are read again on a slow cadence, the read spread over frames, and the two meshes are rebuilt only
 * when a read finds a different set of dry cells: a read that finds the same pocket changes nothing. Neither
 * depends on where the water is, so a bobbing hull never re-meshes, and the read is only started once the
 * ship's shipyard chunks have arrived (a missing chunk reads as air and would pass for "no dry air" until the
 * next read). A ship new to the client is read again every second for a while whatever the first read found:
 * the server fills her dry air a moment after she appears. Per frame the work is two copies, three boundary
 * passes and one full-screen pass, and only while some pocket actually straddles the water's surface -- a hull
 * riding above the sea or fully under it costs nothing. The camera counts as inside a hull in a dry cell and
 * also in the cell of a fitting that stands against her dry air (a ladder, a slab, the wheel).
 *
 * <h2>Where the two halves run</h2>
 * The first half runs at the head of {@code LevelRenderer.renderSectionLayer} for the translucent layer, with
 * that call's own matrices and camera position: the method the world's water is drawn by, with Sodium (which
 * replaces its body) and without. The second half has to run after the world's water and BEFORE the ship's own
 * translucent blocks, or a window's glass would sit between the water and the restore. Without Sodium VS2 draws
 * the ship's sections once {@code renderSectionLayer} has returned, so the return of that call is the place.
 * With Sodium VS2 draws them inside Sodium's own layer call, right after the world's lists, so the restore is
 * hooked in there between the two (see {@link #endWorldTranslucent} and {@link #endOfLayerCall}).
 *
 * <p>The drawing itself is in {@link ArmadaPocketGl}: plain GL calls, with every piece of state they touch read
 * first and put back after.
 *
 * <h2>Under a shaderpack: the mask</h2>
 * The colour target is then the pack's own set of buffers, which a single-attachment restore cannot put back,
 * so no colour is touched there. The same spans are drawn, and for the length of the world's translucent layer
 * the live DEPTH is pushed forward to the pocket's entry on every pixel where the opaque scene ends inside a
 * pocket or on its far side, or where the sea's surface crosses the pixel's ray inside the pocket; the layer
 * draws through the pack as usual and cannot land water there, and the real depth goes back before anything
 * else reads it (see {@link #beginMaskInner}). The water cannot be read back under a pack, so where the surface
 * crosses a ray is predicted from the water's level beside the ship: a thin slab at that height is drawn into
 * a depth texture of its own, LEVEL. A pack that moves its waves further than the slab is thick still shows
 * them in a room whose walls the view runs on through.
 *
 * <p>Under Fabulous graphics the translucent layer is drawn into a target of its own; the occluder stands down
 * there, and the sea shows inside the hull at the waterline. Non-convex pockets along a ray (an L-shaped hull)
 * are treated as their convex span, which can remove water in the gap between two arms; two hulls the camera is
 * outside of, standing in line on a ray, are one span as well, so the sea between them can go where both are
 * see-through; and the shell makes every span one cell deeper. That is accepted.
 *
 * <h2>The kelp pass (0.1.4)</h2>
 * When the server's kelp mower is set to OCCLUDE ({@code kelpMower}, known here through {@link KelpMowerClient}),
 * ships no longer cut the kelp and seagrass they pass through, and the client hides what stands inside a hull's
 * dry air instead. Kelp, kelp_plant, seagrass, tall seagrass and sea pickles are all CUTOUT blocks of the world's
 * chunk mesh, so the same per-pixel restore is run a second time each frame, around the world's cutout layer:
 * <ol>
 *   <li>{@link #beginWorldCutout}: right before the world's cutout terrain draws, SAVED takes the colour and
 *       depth as they stand (the world's solid terrain, and the ship's solid blocks too unless Voxy holds
 *       them back to the end of the layer), and FRONT, BACK and OWN BACK are drawn exactly as for the
 *       water.</li>
 *   <li>The world's cutout terrain draws as it normally would.</li>
 *   <li>{@link #endWorldCutout}: the same full-screen restore. A pixel where a world cutout fragment landed
 *       inside a pocket's span gets SAVED colour and depth back; every other pixel is left as it is.</li>
 * </ol>
 * The ship's OWN cutout blocks (ladders, lanterns, the wheel, a trapdoor) are never in the way: VS2 draws a
 * ship's sections for a layer only after the world's lists for that layer. Without Sodium that is once
 * {@code renderSectionLayer} has returned for the cutout layer, where the restore runs (the RETURN of that call);
 * with Sodium it is at the command list's flush inside {@code RenderSectionManager.renderLayer}, which comes after
 * the hook right behind the world's {@code ChunkRenderer.render}, and under Voxy at the end of the whole layer call.
 * Either way the ship's cutout blocks draw after the restore, on top of the put-back pixels, and depth-test
 * against them as they would have without the pass.
 *
 * <p>Where the first half runs. Without Sodium: the head of {@code renderSectionLayer} for
 * {@code RenderType.cutout()}, with that call's own matrices and camera (vanilla's cutout_mipped layer, which
 * holds grass blocks and leaves, has drawn before it and is not touched). With Sodium: the solid layer call
 * draws Sodium's SOLID pass and then its CUTOUT pass (cutout and cutout_mipped together) as two
 * {@code renderLayer} calls, and the first half runs right before the world's {@code ChunkRenderer.render} of the
 * CUTOUT one ({@link #beforeSodiumPass}), with the matrices of that solid layer call
 * ({@link #solidLayerStarts}) and the camera {@code renderLayer} was given.
 *
 * <p>Gate and cost. The pass only runs in OCCLUDE, with {@code submarineOccluder} on, without a shaderpack (and
 * never in Iris's shadow pass), and only on frames where some ship's pocket reaches into a chunk section whose
 * palette holds one of those plants ({@link #nearPlants}): a palette lookup per section, no block reads. A frame
 * that passes the gate costs what a water frame costs: two copies, three boundary passes over meshes that already
 * exist, one full-screen pass. No chunk is rebuilt, and the pass follows the ship's rendered pose exactly, bob
 * and roll included. Under a shaderpack it stands down and the plants stay visible inside the hull: the colour
 * there is the pack's own set of buffers, which this restore cannot put back. Fabulous graphics does not stop it:
 * the cutout layer is drawn into the main target there too.
 *
 * <p>What it costs in looks. For the frame it runs, every world cutout block inside a pocket's span goes, not only
 * the plants: coral, or grass and flowers inside a hull beached among kelp. A plant outside the hull seen through
 * a window right behind one inside goes with it. Sodium's CUTOUT pass also holds cutout_mipped (leaves), which the
 * vanilla path leaves alone. All accepted: the span is the hull's dry interior.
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
     * Ships with no dry air at all are re-checked less often: the scan walks the whole block AABB, and a
     * harbour full of hulls that carry none should not pay for the ones that do.
     */
    private static final long EMPTY_REBUILD_INTERVAL_MS = 10_000L;
    /**
     * How long a ship counts as new to the client. In that time a read that finds no pocket, or no block box
     * at all, is not believed for long: the server fills a hull's dry air a moment after she appears (a bottle
     * let go, an assembly), and the first read can come before the fill, or before her box.
     */
    private static final long NEW_SHIP_MS = 20_000L;
    /** How soon such a read is repeated for a ship that is still new. */
    private static final long NEW_SHIP_RETRY_MS = 1_000L;
    /** How soon a read is retried when one of the ship's shipyard chunks has not arrived on the client yet. */
    private static final long CHUNK_RETRY_MS = 1_000L;
    /**
     * Blocks read per frame. A read that needs more carries on next frame, from where it stopped: a warship's
     * box is millions of blocks, and reading it in one frame was a visible hitch every 30 s per big ship.
     */
    private static final int SCAN_BUDGET = 16_384;
    /** How long a read waits for a ship's shipyard chunks before reading whatever has arrived. */
    private static final long CHUNK_WAIT_MAX_MS = 5_000L;
    /**
     * Ceilings on the shell mesh (see {@link ShipMesh#shell}): the cells of a pocket grown by one, and the faces
     * drawn for them. A pocket of scattered cells grows to many times its size; past either the ship has no
     * shell and is measured against her exact boundary.
     */
    private static final int MAX_SHELL_CELLS = 4 * MAX_VOXELS;
    private static final int MAX_SHELL_FACES = 4 * MAX_VOXELS;
    /** How far the water's surface may sit outside the pocket's world extent and still count as inside it. */
    private static final double SURFACE_MARGIN = 0.5;
    /**
     * How thick the slab is that stands for the sea's surface under the shaderpack mask: from this far below
     * the water's level up to the level itself. Vanilla water lies at the level; a pack may draw it a few
     * centimetres lower.
     */
    private static final double LEVEL_BAND = 0.08;
    /**
     * How far that slab reaches past the pocket's world footprint on every side: past the shell at any roll,
     * and far enough that a ray running inside the slab leaves it through a side that lies outside the hull.
     */
    private static final double LEVEL_REACH = 3.0;
    /** Two ships whose water levels are no further apart than this share one level, and one LEVEL texture. */
    private static final double LEVEL_SAME = 0.02;
    /**
     * Whether Sodium draws the chunk layers. It decides where the restore runs: see {@link #endOfLayerCall}.
     */
    private static final boolean SODIUM_LOADED = FabricLoader.getInstance().isModLoaded("sodium");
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
    /**
     * Set on the first failure of the shaderpack mask. On a latch of its own: the mask has programs and passes
     * the restore does not, and losing them must not cost the restore that runs once the pack is switched off.
     */
    private static boolean maskBroken = false;
    /** Set on the first failure of the pocket scan; separate from {@link #broken}. */
    private static boolean tickBroken = false;

    private static final Map<Long, ShipMesh> MESHES = new HashMap<>();
    private static ClientLevel lastLevel = null;

    // Per-frame state between begin and end. The pockets at the surface this frame, by the pass that draws them:
    // FRONT and BACK take the hulls the camera is outside of, OWN BACK the hull(s) it is inside of.
    private static final List<ArmadaPocketGl.Mesh> FRAME_FRONT = new ArrayList<>();
    private static final List<ArmadaPocketGl.Mesh> FRAME_BACK = new ArrayList<>();
    private static final List<ArmadaPocketGl.Mesh> FRAME_OWN_BACK = new ArrayList<>();
    /** The slabs of sea level beside those pockets, for the shaderpack mask; empty on the path without a pack. */
    private static final List<ArmadaPocketGl.Mesh> FRAME_LEVEL = new ArrayList<>();
    /** The ships behind this frame's pockets, while the frame's one water level is being chosen. */
    private static final List<ShipMesh> FRAME_SHIPS = new ArrayList<>();
    private static boolean frameActive = false;
    private static boolean frameCameraInside = false;
    /** This frame's translucent layer is drawing behind the shaderpack depth mask (endMaskInner takes it out). */
    private static boolean frameMask = false;
    // The main target as the first half found it. The second half only restores into that same target.
    private static int frameFramebuffer;
    private static int frameWidth;
    private static int frameHeight;
    private static long framesDrawn = 0;
    private static long framesMasked = 0;
    /** Masked frames in which at least one slab of sea level was drawn. */
    private static long framesLevel = 0;
    /** The water level this frame's slabs are drawn at; NaN when it draws none. */
    private static double lastLevelY = Double.NaN;
    private static long framesRestored = 0;
    /** Frames whose second half did not run in its place: with Sodium, its layer hook did not fire. */
    private static long framesMissedEnd = 0;
    /** Frames skipped because the translucent layer was not being drawn into the main target. */
    private static long framesForeignTarget = 0;
    private static int lastActiveShips = 0;
    private static boolean warnedMissedEnd = false;
    // GL reports its errors only when asked. Each half of each path asks once, after its first run.
    private static boolean beginErrorsChecked = false;
    private static boolean endErrorsChecked = false;
    private static boolean maskBeginErrorsChecked = false;
    private static boolean maskEndErrorsChecked = false;

    // (0.1.4) The kelp pass (see "The kelp pass" in the class comment). It shares the meshes, the scratch textures
    // and the main-target fields above with the water's restore, which only starts once it has finished, but keeps
    // its own frame flag, latch and counters.
    /** Set on the first failure of the kelp pass; on a latch of its own, so the water's restore carries on. */
    private static boolean kelpBroken = false;
    /** This frame's world cutout layer is drawing inside the kelp pass's bracket (endWorldCutout closes it). */
    private static boolean cutoutFrameActive = false;
    private static boolean kelpBeginErrorsChecked = false;
    private static boolean kelpEndErrorsChecked = false;
    private static long kelpFramesDrawn = 0;
    private static long kelpFramesRestored = 0;
    /** Kelp frames whose second half did not run in its place (with Sodium: the end hook did not fire). */
    private static long kelpFramesMissedEnd = 0;
    /** Solid layer calls in OCCLUDE in which Sodium's cutout pass was never seen by the first-half hook. */
    private static long kelpHookMissing = 0;
    private static int lastKelpShips = 0;
    private static boolean warnedKelpMissedEnd = false;
    private static boolean warnedKelpHook = false;
    // With Sodium: the matrices of this frame's solid layer call, which draws Sodium's cutout pass as well, kept
    // for the first half; whether they are this frame's; and whether its cutout pass reached the first-half hook.
    private static final Matrix4f SODIUM_MODEL_VIEW = new Matrix4f();
    private static final Matrix4f SODIUM_PROJECTION = new Matrix4f();
    private static boolean sodiumMatricesValid = false;
    private static boolean sodiumCutoutSeen = false;
    /** Sodium's {@code DefaultTerrainRenderPasses.CUTOUT}, looked up once by name (no compile-time Sodium). */
    private static Object sodiumCutoutPass = null;
    private static boolean sodiumCutoutLookedUp = false;

    private static final class ShipMesh {
        /** The boundary on the GPU; null while the ship has no dry air, or has not been read yet. */
        private ArmadaPocketGl.Mesh boundary;
        /**
         * The boundary of the pocket grown by one cell in every direction, diagonals included: what a pocket's
         * far side is taken from, with a shaderpack and without, so that a wall which does not fill its cell (a
         * slab deck, stairs, a chest) still lies on the near side of it. Built with the boundary at every
         * build; null only for a pocket too scattered to grow, which is then measured against its boundary.
         */
        private ArmadaPocketGl.Mesh shell;
        /** A unit cube, placed each masked frame as this ship's slab of sea level; made when first needed. */
        private ArmadaPocketGl.Mesh level;
        /**
         * What the dry cells of the read behind these meshes came to: the sum and the xor of a 64-bit mix of
         * every cell's packed position. With the count and the corner it tells a read that found the same
         * pocket from one that did not.
         */
        private long sigSum;
        private long sigXor;
        // What the surface test last found for this ship: the water's level beside her, and her pocket's own
        // box in the world (the centre in all three axes, the footprint in x and z).
        private double surfaceY;
        private double centreX;
        private double centreY;
        private double centreZ;
        private double footMinX;
        private double footMaxX;
        private double footMinZ;
        private double footMaxZ;
        /** When the scan first had this ship in view. */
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

        private ShipMesh(final long firstSeenMs) {
            this.firstSeenMs = firstSeenMs;
        }

        private void close() {
            if (boundary != null) {
                boundary.delete();
                boundary = null;
            }
            if (shell != null) {
                shell.delete();
                shell = null;
            }
            if (level != null) {
                level.delete();
                level = null;
            }
            voxels = 0;
            faces = 0;
        }
    }

    /** One time-sliced read of a ship's shipyard box: what has been found so far, and where to resume. */
    private static final class Scan {
        private final LongOpenHashSet voxels = new LongOpenHashSet();
        /** The signature of the dry cells collected so far (see {@link ShipMesh#sigSum}). */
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
            if (m.boundary != null) {
                withGeometry++;
                faces += m.faces;
                voxels += m.voxels;
            }
            if (m.shell != null) {
                withShell++;
            }
        }
        final boolean shaderPack = SubAirClient.shaderPackInUse();
        return "occluder=" + (broken ? "BROKEN" : EurekaConfig.CLIENT.getSubmarineOccluder())
            + " debug=" + debug + " shaderpack=" + shaderPack + " sodium=" + SODIUM_LOADED
            + " ships=" + MESHES.size() + " withPocket=" + withGeometry + " withShell=" + withShell
            + " pocketVoxels=" + voxels + " boundaryFaces=" + faces
            + " activeAtSurface=" + lastActiveShips + " cameraInside=" + frameCameraInside
            + " framesDrawn=" + framesDrawn + " framesMasked=" + framesMasked
            + " framesLevel=" + framesLevel
            + " level=" + (Double.isNaN(lastLevelY) ? "none" : String.format(Locale.ROOT, "%.3f", lastLevelY))
            + " framesRestored=" + framesRestored
            + " framesMissedEnd=" + framesMissedEnd + " framesForeignTarget=" + framesForeignTarget
            + " shaderMask=" + (maskBroken ? "BROKEN" : EurekaConfig.CLIENT.getSubmarineShaderMask())
            + " kelpHide=" + kelpState(shaderPack) + " kelpActive=" + lastKelpShips
            + " kelpFramesDrawn=" + kelpFramesDrawn + " kelpFramesRestored=" + kelpFramesRestored
            + " kelpMissedEnd=" + kelpFramesMissedEnd + " kelpHookMissing=" + kelpHookMissing
            + statusNote(shaderPack, withGeometry);
    }

    /** (0.1.4) What the kelp pass is doing, for {@code /vs sub-status}. */
    private static String kelpState(final boolean shaderPack) {
        if (kelpBroken) {
            return "BROKEN";
        }
        if (!KelpMowerClient.getOcclude()) {
            return "off(server " + KelpMowerClient.getMode() + ")";
        }
        return shaderPack ? "standsDown(shaderpack)" : "on";
    }

    /** Why nothing is being restored right now, if nothing is. */
    private static String statusNote(final boolean shaderPack, final int withGeometry) {
        if (broken || !EurekaConfig.CLIENT.getSubmarineOccluder()) {
            return "";
        }
        if (shaderPack && maskBroken) {
            return " (stands down under a shaderpack: its depth mask failed and is off for this session)";
        }
        if (shaderPack && !EurekaConfig.CLIENT.getSubmarineShaderMask()) {
            return " (stands down under a shaderpack: its depth mask is switched off)";
        }
        if (Minecraft.useShaderTransparency()) {
            return " (stands down under Fabulous graphics)";
        }
        if (framesMissedEnd > 0) {
            return " (the hook inside Sodium's translucent layer is not firing: frames without it are dropped,"
                + " or under a shaderpack unmasked late)";
        }
        if (withGeometry == 0) {
            return " (no sub air or hull air in any loaded ship)";
        }
        return lastActiveShips == 0 ? " (no pocket straddles the water's surface right now)" : "";
    }

    public static void register() {
        LOGGER.info("Pocket occluder armed (enabled={} in the client config, sodium={})",
            EurekaConfig.CLIENT.getSubmarineOccluder(), SODIUM_LOADED);
    }

    // endregion

    // region frame hooks

    /**
     * Right before the world's translucent chunk layer draws. {@code modelView} and {@code projection} are the
     * matrices that layer is drawn with and {@code camX}, {@code camY}, {@code camZ} the camera position its
     * sections are offset by: the arguments of {@code LevelRenderer.renderSectionLayer} itself.
     */
    public static void beginWorldTranslucent(final Matrix4f modelView, final Matrix4f projection,
        final double camX, final double camY, final double camZ) {
        frameActive = false;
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
        // Standing down, nothing consumes the pocket meshes, so the ships are not read either; the scans resume
        // the moment something does. (0.1.4) Under Fabulous graphics the kelp pass can still use them, and then
        // reads the ships itself (beginWorldCutout).
        final boolean shaderPack = SubAirClient.shaderPackInUse();
        if (!occluderLive(shaderPack)) {
            return;
        }
        // On its own latch: a failure while reading a ship's blocks stops the reads, and the meshes already
        // built stay in use.
        if (!tickBroken) {
            try {
                tickPockets(level);
            } catch (final Throwable t) {
                tickBroken = true;
                LOGGER.error("Pocket scan failed and has been disabled for this session", t);
            }
        }
        try {
            if (shaderPack) {
                beginMaskInner(level, modelView, projection, camX, camY, camZ);
            } else {
                beginInner(level, modelView, projection, camX, camY, camZ, false);
            }
        } catch (final Throwable t) {
            fail(t, shaderPack);
        }
    }

    /**
     * Whether the occluder draws this frame: on, not broken, and not Fabulous graphics (the translucent layer
     * is drawn into the level renderer's own target then, not the main one). Under a shaderpack the colour
     * restore never runs (the colour target is then the pack's own MRT set, which a one-attachment restore
     * cannot put back consistently); what draws there is the depth mask, which has a switch of its own.
     */
    private static boolean occluderLive(final boolean shaderPack) {
        // Fabulous graphics: the translucent layer is drawn into the level renderer's own translucent
        // target, not the main one. A restore of the main target would undo nothing and still count a frame.
        return !broken && EurekaConfig.CLIENT.getSubmarineOccluder() && !Minecraft.useShaderTransparency()
            && (!shaderPack || maskLive());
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
        return occluderLive(true);
    }

    /** Whether the shaderpack mask may draw: switched on, and not failed. */
    private static boolean maskLive() {
        return EurekaConfig.CLIENT.getSubmarineShaderMask() && !maskBroken;
    }

    /**
     * Keep every loaded ship's pocket mesh current (a slice of one ship's blocks per frame) and drop the meshes
     * of ships that are gone.
     */
    private static void tickPockets(final ClientLevel level) {
        final long now = System.currentTimeMillis();
        final LongOpenHashSet seen = new LongOpenHashSet();
        // At most one ship is read per frame, and never more than SCAN_BUDGET blocks of it. A read under way is
        // carried on before another starts; otherwise the ship that has been due the longest goes, so that big
        // hulls read again every second while they are new cannot keep the ships after them waiting.
        LoadedShip dueShip = null;
        ShipMesh dueMesh = null;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            seen.add(ship.getId());
            final ShipMesh mesh = MESHES.computeIfAbsent(ship.getId(), id -> new ShipMesh(now));
            if (dueMesh != null && dueMesh.scan != null) {
                continue;
            }
            if (mesh.scan != null
                || (now >= mesh.nextScanMs && (dueMesh == null || mesh.nextScanMs < dueMesh.nextScanMs))) {
                dueShip = ship;
                dueMesh = mesh;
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
     * Right after the world's translucent chunk layer drew, and before VS2 draws the ship's own translucent
     * blocks. With Sodium this is called from inside its layer call, for every layer it draws; only the one the
     * first half ran for has a frame open.
     */
    public static void endWorldTranslucent() {
        if (!frameActive) {
            return;
        }
        frameActive = false;
        final boolean mask = frameMask;
        try {
            if (mask) {
                endMaskInner();
            } else {
                endInner(false);
            }
        } catch (final Throwable t) {
            fail(t, mask);
        }
    }

    /**
     * {@code LevelRenderer.renderSectionLayer} has returned for the translucent layer. Without Sodium that is
     * the moment between the world's water and the ship's own sections, and the restore runs here. With Sodium
     * the restore has already run inside the layer call; a frame still open means that hook never fired (a
     * Sodium build that draws the layer differently), so the frame is dropped and counted, and nothing is
     * restored after the ship's glass has drawn. A frame behind the shaderpack mask is not dropped: the mask is
     * in the live depth buffer and has to come out, late as it is (the ship's own glass has then drawn behind
     * it, and is missing wherever her dry air was masked).
     */
    public static void endOfLayerCall() {
        if (!SODIUM_LOADED) {
            endWorldTranslucent();
            return;
        }
        if (frameActive) {
            framesMissedEnd++;
            if (!warnedMissedEnd) {
                warnedMissedEnd = true;
                LOGGER.warn("Pocket occluder: the hook inside Sodium's translucent layer did not fire, so the "
                    + "sea inside a hull is not being removed as it should (see /vs sub-status)");
            }
            if (frameMask) {
                endWorldTranslucent();
            } else {
                frameActive = false;
            }
        }
    }

    /** A pass failed: {@code mask} says whether it was the shaderpack mask's, which has a latch of its own. */
    private static void fail(final Throwable t, final boolean mask) {
        if (mask) {
            maskBroken = true;
        } else {
            broken = true;
        }
        clear();
        LOGGER.error(mask
            ? "Pocket occluder's shaderpack mask failed and has been disabled for this session"
            : "Pocket occluder failed and has been disabled for this session", t);
    }

    // region kelp pass hooks (0.1.4)

    /**
     * (0.1.4) The head of {@code LevelRenderer.renderSectionLayer} for the solid layer. With Sodium that one call
     * draws Sodium's SOLID pass and then its CUTOUT pass, with these matrices; they are kept for
     * {@link #beforeSodiumPass}, which has only the camera to hand. Without Sodium nothing happens here.
     */
    public static void solidLayerStarts(final Matrix4f modelView, final Matrix4f projection) {
        if (!SODIUM_LOADED) {
            return;
        }
        SODIUM_MODEL_VIEW.set(modelView);
        SODIUM_PROJECTION.set(projection);
        sodiumMatricesValid = true;
        sodiumCutoutSeen = false;
    }

    /**
     * (0.1.4) With Sodium: right before {@code RenderSectionManager.renderLayer} draws the world's lists for one
     * pass ({@code pass} is its {@code TerrainRenderPass}, the camera its arguments). For the CUTOUT pass of this
     * frame's solid layer call, the kelp pass's first half runs here: after the world's solid terrain (and the
     * ship's, which VS2 drew at the SOLID pass's flush), before the world's cutout terrain.
     */
    public static void beforeSodiumPass(final Object pass, final double camX, final double camY, final double camZ) {
        if (!sodiumMatricesValid || pass == null || pass != sodiumCutoutPass()) {
            return;
        }
        sodiumCutoutSeen = true;
        beginWorldCutout(SODIUM_MODEL_VIEW, SODIUM_PROJECTION, camX, camY, camZ);
    }

    /**
     * (0.1.4) {@code renderSectionLayer} has returned for the solid layer. With Sodium the kelp pass's frame is
     * over by now: a frame still open means the end hook never fired, so it is dropped and counted (nothing is
     * restored after the ship's own cutout blocks have drawn). In OCCLUDE, a call in which Sodium's cutout pass
     * never reached the first-half hook is counted too: a Sodium build that draws its layers differently, and
     * the kelp inside a hull is then not hidden.
     */
    public static void solidLayerEnds() {
        if (!SODIUM_LOADED) {
            return;
        }
        sodiumMatricesValid = false;
        if (cutoutFrameActive) {
            cutoutFrameActive = false;
            kelpFramesMissedEnd++;
            if (!warnedKelpMissedEnd) {
                warnedKelpMissedEnd = true;
                LOGGER.warn("Pocket occluder: the hook after Sodium's world cutout lists did not fire, so the kelp "
                    + "inside a hull is not being hidden (see /vs sub-status)");
            }
        }
        if (!sodiumCutoutSeen && KelpMowerClient.getOcclude() && !kelpBroken) {
            kelpHookMissing++;
            if (!warnedKelpHook) {
                warnedKelpHook = true;
                LOGGER.warn("Pocket occluder: Sodium's cutout pass did not reach the kelp pass's hook, so the kelp "
                    + "inside a hull is not being hidden with this Sodium (see /vs sub-status)");
            }
        }
    }

    /** (0.1.4) The head of {@code renderSectionLayer} for the cutout layer: the first half without Sodium. */
    public static void cutoutLayerStarts(final Matrix4f modelView, final Matrix4f projection,
        final double camX, final double camY, final double camZ) {
        if (!SODIUM_LOADED) {
            beginWorldCutout(modelView, projection, camX, camY, camZ);
        }
    }

    /**
     * (0.1.4) {@code renderSectionLayer} has returned for the cutout layer. Without Sodium that is the moment
     * between the world's cutout terrain and the ship's own cutout sections, and the restore runs here. With
     * Sodium the layer call drew nothing (its cutout pass ran inside the solid one).
     */
    public static void cutoutLayerEnds() {
        if (!SODIUM_LOADED) {
            endWorldCutout();
        }
    }

    /**
     * (0.1.4) Right before the world's cutout terrain draws: the first half of the kelp pass (see the class
     * comment). {@code modelView} and {@code projection} are the matrices that layer is drawn with and
     * {@code camX}, {@code camY}, {@code camZ} the camera position its sections are offset by.
     */
    public static void beginWorldCutout(final Matrix4f modelView, final Matrix4f projection,
        final double camX, final double camY, final double camZ) {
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
                tickPockets(level);
            } catch (final Throwable t) {
                tickBroken = true;
                LOGGER.error("Pocket scan failed and has been disabled for this session", t);
            }
        }
        try {
            beginInner(level, modelView, projection, camX, camY, camZ, true);
        } catch (final Throwable t) {
            failKelp(t);
        }
    }

    /**
     * (0.1.4) Right after the world's cutout terrain drew, and before VS2 draws the ship's own cutout blocks: the
     * kelp pass's restore. With Sodium this is called after the world's lists of every pass; only the one the
     * first half ran for has a frame open.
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
     * (0.1.4) The kelp pass failed: it is off for the session, on its own latch. The scratch textures go too
     * (they are rebuilt the next time the water's restore needs them), so that whatever state the failure left
     * them in cannot carry over into that pass; the pocket meshes stay.
     */
    private static void failKelp(final Throwable t) {
        kelpBroken = true;
        cutoutFrameActive = false;
        lastKelpShips = 0;
        try {
            ArmadaPocketGl.releaseScratch();
        } catch (final Throwable ignored) {
            // already failing; the water's pass rebuilds or fails on its own
        }
        LOGGER.error("Pocket occluder's kelp pass failed and has been disabled for this session", t);
    }

    /**
     * (0.1.4) Sodium's {@code DefaultTerrainRenderPasses.CUTOUT}, looked up by name the first time it is asked
     * for (only ever from the Sodium hook, so Sodium is there); null if this Sodium has none.
     */
    private static Object sodiumCutoutPass() {
        if (!sodiumCutoutLookedUp) {
            sodiumCutoutLookedUp = true;
            try {
                sodiumCutoutPass = Class.forName(
                        "net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses")
                    .getField("CUTOUT").get(null);
            } catch (final Throwable t) {
                LOGGER.warn("Pocket occluder: Sodium's cutout pass was not found, so the kelp inside a hull is not "
                    + "hidden with this Sodium", t);
            }
        }
        return sodiumCutoutPass;
    }

    // endregion

    /**
     * Which pockets straddle the surface this frame, where each is drawn, and which of them the camera is
     * inside of. {@code mask} is the shaderpack path, which also needs the slabs of sea level beside them.
     * (0.1.4) {@code plants} is the kelp pass: the pockets taken are then those that reach into a chunk section
     * holding kelp, seagrass or sea pickles ({@link #nearPlants}), whether the surface passes through them or not
     * (a dived submarine in a kelp forest), and the water's own status fields are left alone. False = nothing to
     * do.
     */
    private static boolean prepareFrame(final ClientLevel level, final Matrix4f modelView,
        final Matrix4f projection, final double camX, final double camY, final double camZ, final boolean mask,
        final boolean plants) {
        FRAME_FRONT.clear();
        FRAME_BACK.clear();
        FRAME_OWN_BACK.clear();
        FRAME_LEVEL.clear();
        FRAME_SHIPS.clear();
        // The ship the frame's one water level is taken from: the hull the camera is in, else the nearest.
        ShipMesh levelShip = null;
        boolean levelShipOwn = false;
        double levelShipDistance = 0.0;
        final Vector3d scratch = new Vector3d();
        final Matrix4f pose = new Matrix4f();
        final Matrix4f modelViewProj = new Matrix4f();
        final BlockPos.MutableBlockPos camCursor = new BlockPos.MutableBlockPos();
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final ShipMesh mesh = MESHES.get(ship.getId()); // kept current by tickPockets
            if (mesh == null || mesh.boundary == null) {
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
            // camera against a wall or the roof that was enough to put the pocket in the wrong pass for a
            // frame -- the interior plane flashed in a moving sub with the third-person camera.
            xform.getWorldToShip().transformPosition(camX, camY, camZ, scratch);
            camCursor.set((int) Math.floor(scratch.x), (int) Math.floor(scratch.y), (int) Math.floor(scratch.z));
            final boolean cameraHere = cameraInHull(level, camCursor);
            // The mesh is stored relative to its own minimum corner and the offset is restored HERE, through
            // the double-precision path. Shipyard coordinates run to ~28 million, where a float model matrix
            // has lost whole blocks of precision -- baking world-space vertices would visibly wobble.
            // This is the call VS2 poses the ship's own sections with, there with the ship's centre as the
            // offset: model-view * translate(-camera) * shipToWorld * translate(offset), composed in doubles.
            // Same render transform, same camera, so the boundary lands where the hull is drawn.
            pose.set(modelView);
            VSClientGameUtils.transformRenderWithShip(
                xform, pose, mesh.minX, mesh.minY, mesh.minZ, camX, camY, camZ);
            projection.mul(pose, modelViewProj);
            mesh.boundary.place(modelViewProj);
            // The far side: the pocket's shell, with a shaderpack and without, or the boundary itself for a
            // ship that has none. The shell shares the boundary's corner, so the one matrix places both.
            ArmadaPocketGl.Mesh far = mesh.boundary;
            if (mesh.shell != null) {
                mesh.shell.place(modelViewProj);
                far = mesh.shell;
            }
            // The camera inside this pocket: its span starts at the eye, so it has no near side to draw and its
            // far side is kept apart from the others'. That also covers the water line crossing the voxel the
            // camera stands in, where no pocket face lies between eye and plane. A pocket seen from outside
            // keeps its own near side, whatever the camera is standing in.
            if (cameraHere) {
                FRAME_OWN_BACK.add(far);
            } else {
                FRAME_FRONT.add(mesh.boundary);
                FRAME_BACK.add(far);
            }
            if (mask) {
                // One level a frame: LEVEL holds one depth per pixel, and slabs at two heights would hide each
                // other. The hull the camera is in decides, else the one whose pocket's centre is nearest the
                // camera; of two that tie, the one met first.
                final double dx = mesh.centreX - camX;
                final double dy = mesh.centreY - camY;
                final double dz = mesh.centreZ - camZ;
                final double distance = dx * dx + dy * dy + dz * dz;
                if (levelShip == null || (cameraHere && !levelShipOwn)
                    || (cameraHere == levelShipOwn && distance < levelShipDistance)) {
                    levelShip = mesh;
                    levelShipOwn = cameraHere;
                    levelShipDistance = distance;
                }
                FRAME_SHIPS.add(mesh);
            }
        }
        if (plants) {
            // (0.1.4) The kelp pass keeps its own count; mask is never set for it, so there are no slabs.
            lastKelpShips = FRAME_BACK.size() + FRAME_OWN_BACK.size();
            return lastKelpShips != 0;
        }
        lastActiveShips = FRAME_BACK.size() + FRAME_OWN_BACK.size();
        if (lastActiveShips == 0) {
            return false;
        }
        frameCameraInside = !FRAME_OWN_BACK.isEmpty();
        if (levelShip != null) {
            // The sea's surface beside each of those ships, as a thin closed slab under the frame's level: a
            // unit cube stretched over her footprint and a margin. It is drawn with the matrices the world's
            // water is drawn with, the camera taken off in doubles as for the boundary. A ship whose own water
            // stands at another height gets none this frame.
            final double levelY = levelShip.surfaceY;
            for (final ShipMesh mesh : FRAME_SHIPS) {
                if (Math.abs(mesh.surfaceY - levelY) > LEVEL_SAME) {
                    continue;
                }
                if (mesh.level == null) {
                    mesh.level = unitCube();
                    if (mesh.level == null) {
                        continue;
                    }
                }
                pose.set(modelView)
                    .translate((float) (mesh.footMinX - LEVEL_REACH - camX),
                        (float) (levelY - LEVEL_BAND - camY), (float) (mesh.footMinZ - LEVEL_REACH - camZ))
                    .scale((float) (mesh.footMaxX - mesh.footMinX + 2.0 * LEVEL_REACH), (float) LEVEL_BAND,
                        (float) (mesh.footMaxZ - mesh.footMinZ + 2.0 * LEVEL_REACH));
                projection.mul(pose, modelViewProj);
                mesh.level.place(modelViewProj);
                FRAME_LEVEL.add(mesh.level);
            }
            lastLevelY = levelY;
            FRAME_SHIPS.clear();
        }
        return true;
    }

    /**
     * Is the camera inside this hull as she is drawn? {@code cell} is the camera's cell in her render pose. Yes
     * in a dry cell. Yes in the cell of a block that touches a dry cell, by a face, an edge or a corner: that
     * cell lies inside her shell, which is where her span ends, so the span has to start at the eye there too
     * (on a ladder, with the eye in a slab's, a stair's or the wheel's cell). Yes where {@link SubAir#dryKindAt}
     * counts the cell as dry, which adds the cells further along a closed ladder well. Plain air beside a
     * pocket is outside her. Leaves {@code cell} where it was.
     */
    private static boolean cameraInHull(final ClientLevel level, final BlockPos.MutableBlockPos cell) {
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
        boolean touches = false;
        for (int dx = -1; dx <= 1 && !touches; dx++) {
            for (int dy = -1; dy <= 1 && !touches; dy++) {
                for (int dz = -1; dz <= 1 && !touches; dz++) {
                    touches = (dx | dy | dz) != 0
                        && SubAir.isDry(level.getBlockState(cell.set(x + dx, y + dy, z + dz)));
                }
            }
        }
        cell.set(x, y, z);
        return touches || SubAir.dryKindAt(level, cell) != null;
    }

    /**
     * The first half of the per-pixel colour + depth restore described in the class comment. (0.1.4)
     * {@code plants}: the kelp pass's first half, before the world's cutout layer, with its own gate, frame flag,
     * error check and counters; the passes themselves are the same.
     */
    private static void beginInner(final ClientLevel level, final Matrix4f modelView, final Matrix4f projection,
        final double camX, final double camY, final double camZ, final boolean plants) {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        final int width = main.width;
        final int height = main.height;
        if (!main.useDepth || width <= 0 || height <= 0) {
            return;
        }
        if (!prepareFrame(level, modelView, projection, camX, camY, camZ, false, plants)) {
            return;
        }
        // What is saved and put back is the main target. If this layer is being drawn into anything else (some
        // other mod rendering the world into a target of its own), the frame is left alone.
        if (ArmadaPocketGl.boundDrawFramebuffer() != main.frameBufferId) {
            framesForeignTarget++;
            return;
        }
        final boolean checkErrors = plants ? !kelpBeginErrorsChecked : !beginErrorsChecked;
        if (checkErrors) {
            ArmadaPocketGl.drainErrors();
        }
        ArmadaPocketGl.init();
        ArmadaPocketGl.saveState();
        try {
            ArmadaPocketGl.ensureScratch(main.getColorTextureId(), main.getDepthTextureId(), width, height);
            // 1. Remember colour and depth as they stand before the world's water draws (the kelp pass: before
            //    the world's cutout terrain draws).
            ArmadaPocketGl.snapshot(main.frameBufferId);
            // 2. The pocket spans per pixel: nearest boundary face into FRONT and the far side into BACK for
            //    the hulls the camera is outside of, the far side into OWN BACK for the one it is inside of.
            ArmadaPocketGl.drawFront(FRAME_FRONT);
            ArmadaPocketGl.drawBack(FRAME_BACK);
            ArmadaPocketGl.drawOwnBack(FRAME_OWN_BACK);
        } finally {
            ArmadaPocketGl.restoreState();
        }
        if (checkErrors) {
            // A driver that refuses the depth copy (the two formats did not come out identical) says so only
            // here. SAVED would then hold nothing worth putting back, so this is a failure, not a skipped frame.
            if (plants) {
                kelpBeginErrorsChecked = true;
            } else {
                beginErrorsChecked = true;
            }
            final int error = ArmadaPocketGl.takeError();
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error)
                    + " in the first pocket span passes" + (plants ? " of the kelp pass" : "")
                    + " (" + width + "x" + height + ")");
            }
        }
        frameFramebuffer = main.frameBufferId;
        frameWidth = width;
        frameHeight = height;
        if (plants) {
            cutoutFrameActive = true;
            kelpFramesDrawn++;
        } else {
            frameActive = true;
            framesDrawn++;
        }
    }

    /** The second half: the restore. (0.1.4) {@code plants}: the kelp pass's, after the world's cutout layer. */
    private static void endInner(final boolean plants) {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        // The main target was rebuilt between the two halves (a resize): what was saved no longer fits it.
        if (main.frameBufferId != frameFramebuffer || main.width != frameWidth || main.height != frameHeight) {
            return;
        }
        final boolean checkErrors = plants ? !kelpEndErrorsChecked : !endErrorsChecked;
        if (checkErrors) {
            ArmadaPocketGl.drainErrors();
        }
        ArmadaPocketGl.saveState();
        try {
            // The depth as the translucent pass (the kelp pass: the cutout layer) left it. Sampled by the restore
            // shader, which cannot read the attachment it is writing.
            ArmadaPocketGl.copyCurrentDepth(frameFramebuffer);
            ArmadaPocketGl.restore(frameFramebuffer, debug);
        } finally {
            ArmadaPocketGl.restoreState();
        }
        if (checkErrors) {
            if (plants) {
                kelpEndErrorsChecked = true;
            } else {
                endErrorsChecked = true;
            }
            final int error = ArmadaPocketGl.takeError();
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error)
                    + " in the first pocket restore pass" + (plants ? " of the kelp pass" : "")
                    + " (" + frameWidth + "x" + frameHeight + ")");
            }
        }
        if (plants) {
            kelpFramesRestored++;
        } else {
            framesRestored++;
        }
    }

    /**
     * Under a shaderpack, the mask: nothing is drawn twice and no colour is touched. The pockets' spans per
     * pixel go into FRONT, BACK and OWN BACK as without a pack: the far side comes from the shell (the pocket
     * grown by one cell), so that the surface of a wall which does not fill its cell counts as the pocket's far
     * side and not as a view running on past it. Then the live depth is pushed forward to the pocket's entry
     * (the eye, for the pocket the camera is in) on every pixel where a visible pocket is entered in front of
     * the opaque scene and either that scene ends inside it or on its far side, or the sea's surface crosses
     * the pixel's ray inside it. The world's translucent layer then draws through the pack as usual and simply
     * cannot land water there. {@link #endMaskInner} puts the real depth back before anything else reads it,
     * so the pack composites a scene in which that water was never drawn.
     *
     * <p>The second case is what keeps the surface out of a room with glass walls, which a pack draws after the
     * water, and out of the view through an open hatch. Where the surface crosses a ray is taken from LEVEL: the
     * depth at which the ray leaves a thin closed slab, {@link #LEVEL_BAND} deep under the water's level beside
     * the ship and reaching {@link #LEVEL_REACH} past her pocket's footprint. Measuring to where the ray LEAVES
     * the slab puts every error on the safe side: the sea outside the hull is never taken away. All the slabs
     * of a frame stand at one level (see {@link #prepareFrame}). On a pixel masked for the surface alone,
     * nothing of the world's translucent layer draws behind the pocket's entry for that frame.
     *
     * <p>Still left: where the view runs on past the pocket and the surface is not crossed inside it, nothing
     * is masked, since the sea beyond has to draw; and waves that a pack moves out of the slab show as before.
     *
     * <p>The depth that is masked is the MAIN target's, whatever framebuffer is bound when the layer starts:
     * under Iris that is one of the pack's own, and every one of those that carries depth is built on the main
     * target's depth texture, so the layer's depth test reads what is written here.
     */
    private static void beginMaskInner(final ClientLevel level, final Matrix4f modelView,
        final Matrix4f projection, final double camX, final double camY, final double camZ) {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        final int width = main.width;
        final int height = main.height;
        if (!main.useDepth || width <= 0 || height <= 0) {
            return;
        }
        if (!prepareFrame(level, modelView, projection, camX, camY, camZ, true, false)) {
            return;
        }
        final boolean checkErrors = !maskBeginErrorsChecked;
        if (checkErrors) {
            ArmadaPocketGl.drainErrors();
        }
        ArmadaPocketGl.initMask();
        int error = 0;
        ArmadaPocketGl.saveState();
        try {
            ArmadaPocketGl.ensureScratch(main.getColorTextureId(), main.getDepthTextureId(), width, height);
            // 1. Remember the depth as it stands before the world's water draws.
            ArmadaPocketGl.snapshotDepth(main.frameBufferId);
            // 2. The pocket spans per pixel, as without a pack.
            ArmadaPocketGl.drawFront(FRAME_FRONT);
            ArmadaPocketGl.drawBack(FRAME_BACK);
            ArmadaPocketGl.drawOwnBack(FRAME_OWN_BACK);
            // The sea's level beside those pockets. Drawn, or at least cleared, on every masked frame: the
            // mask and its restore both read it.
            ArmadaPocketGl.drawLevel(FRAME_LEVEL);
            // Asked before the live depth is touched: a depth copy the driver refused leaves SAVED holding
            // nothing a mask could be made from, or taken out with.
            if (checkErrors) {
                error = ArmadaPocketGl.takeError();
            }
            if (error == 0) {
                // 3. The mask itself, into the live depth.
                ArmadaPocketGl.mask(main.frameBufferId);
                if (checkErrors) {
                    error = ArmadaPocketGl.takeError();
                    if (error != 0) {
                        ArmadaPocketGl.revertDepth(main.frameBufferId);
                    }
                }
            }
        } finally {
            ArmadaPocketGl.restoreState();
        }
        if (checkErrors) {
            // Both questions were put inside the bracket, so that a failure never leaves here with the mask
            // still in the live depth.
            maskBeginErrorsChecked = true;
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error)
                    + " in the first pocket mask passes (" + width + "x" + height + ")");
            }
        }
        frameFramebuffer = main.frameBufferId;
        frameWidth = width;
        frameHeight = height;
        frameMask = true;
        frameActive = true;
        framesMasked++;
        if (!FRAME_LEVEL.isEmpty()) {
            framesLevel++;
        }
    }

    private static void endMaskInner() {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        // The main target was rebuilt between the two halves (a resize): the mask went with its old depth.
        if (main.frameBufferId != frameFramebuffer || main.width != frameWidth || main.height != frameHeight) {
            return;
        }
        final boolean checkErrors = !maskEndErrorsChecked;
        if (checkErrors) {
            ArmadaPocketGl.drainErrors();
        }
        int error = 0;
        ArmadaPocketGl.saveState();
        try {
            // The depth as the translucent pass left it. Sampled by the pass below, which cannot read the
            // attachment it is writing.
            ArmadaPocketGl.copyCurrentDepth(frameFramebuffer);
            ArmadaPocketGl.unmask(frameFramebuffer);
            if (checkErrors) {
                error = ArmadaPocketGl.takeError();
                if (error != 0) {
                    ArmadaPocketGl.revertDepth(frameFramebuffer);
                }
            }
        } finally {
            ArmadaPocketGl.restoreState();
        }
        if (checkErrors) {
            maskEndErrorsChecked = true;
            if (error == 0) {
                error = ArmadaPocketGl.takeError();
            }
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error)
                    + " in the first pocket mask restore pass (" + frameWidth + "x" + frameHeight + ")");
            }
        }
        framesRestored++;
    }

    // endregion

    // region the surface test

    /**
     * Does the water's surface pass through this pocket's world-space extent? The eight corners of the pocket's
     * ship-space box give its world extent (conservative for a rolled hull). A ship with a shell is tested with
     * that box grown by one cell on every side, since that is how far her far side reaches: the surface standing
     * in the cell of a carpet or a trapdoor under the pocket counts. The surface height is read in the column
     * under the pocket's centre, or failing that under a quarter point of its footprint ({@link #waterSurface});
     * centre and footprint are the pocket's own box, not the grown one. No water there at all -- a hull in the
     * air, or on land -- answers no. What was found is kept on the mesh: the shaderpack mask draws the sea's
     * level from it.
     */
    private static boolean straddlesSurface(final ClientLevel level, final Matrix4dc shipToWorld,
        final ShipMesh mesh, final Vector3d scratch) {
        final int grow = mesh.shell != null ? 1 : 0;
        double minX = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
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
            minX = Math.min(minX, scratch.x);
            maxX = Math.max(maxX, scratch.x);
            minZ = Math.min(minZ, scratch.z);
            maxZ = Math.max(maxZ, scratch.z);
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
        final double surface = waterSurface(level, sumX / 8.0, sumZ / 8.0, minX, maxX, minZ, maxZ, maxY, minY);
        if (Double.isNaN(surface)) {
            return false;
        }
        mesh.surfaceY = surface;
        mesh.centreX = sumX / 8.0;
        mesh.centreY = sumY / 8.0;
        mesh.centreZ = sumZ / 8.0;
        mesh.footMinX = minX;
        mesh.footMaxX = maxX;
        mesh.footMinZ = minZ;
        mesh.footMaxZ = maxZ;
        return surface > minY - SURFACE_MARGIN && surface < maxY + SURFACE_MARGIN;
    }

    /**
     * The height of the water's surface beside a pocket, or NaN if there is none. Read in the column at the
     * centre of the pocket's world footprint. A sandbar or a pier's post under the middle of the hull leaves
     * that column without water in range; the columns at the four quarter points of the footprint are then
     * tried, low x and low z first, then high x and low z, low x and high z, high x and high z, and the first
     * that finds water answers.
     */
    private static double waterSurface(final ClientLevel level, final double centreX, final double centreZ,
        final double minX, final double maxX, final double minZ, final double maxZ, final double highY,
        final double lowY) {
        double surface = columnSurface(level, centreX, centreZ, highY, lowY);
        for (int quarter = 0; quarter < 4 && Double.isNaN(surface); quarter++) {
            surface = columnSurface(level,
                minX + (maxX - minX) * ((quarter & 1) == 0 ? 0.25 : 0.75),
                minZ + (maxZ - minZ) * ((quarter & 2) == 0 ? 0.25 : 0.75), highY, lowY);
        }
        return surface;
    }

    /**
     * The height of the water's surface in one column, or NaN if there is no water between {@code lowY} and a
     * good way above {@code highY}. Starts at the pocket's top: in water, walk up to the surface; in air, walk
     * down to the water. Either way the answer is the top of the water body nearest the pocket.
     */
    private static double columnSurface(final ClientLevel level, final double x, final double z,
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
        final int grow = mesh.shell != null ? 1 : 0;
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
        // Section coordinates; the world's sections run from getMinSection() up to getMaxSection(), exclusive
        // (1.21.11 renames these to getMinSectionY()/getMaxSectionY(), inclusive).
        final int sectionX0 = Mth.floor(minX) >> 4;
        final int sectionX1 = Mth.floor(maxX) >> 4;
        final int sectionZ0 = Mth.floor(minZ) >> 4;
        final int sectionZ1 = Mth.floor(maxZ) >> 4;
        final int sectionY0 = Math.max(level.getMinSection(), Mth.floor(minY) >> 4);
        final int sectionY1 = Math.min(level.getMaxSection() - 1, Mth.floor(maxY) >> 4);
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

    // region mesh

    /**
     * Read up to {@link #SCAN_BUDGET} more blocks of a ship's shipyard box -- starting a read if none is in
     * progress -- and turn a finished read into the pocket's exterior boundary, in ship space.
     */
    private static void scan(final ClientLevel level, final LoadedShip ship, final ShipMesh mesh, final long now) {
        if (mesh.scan == null) {
            final var aabb = ship.getShipAABB();
            if (aabb == null) {
                mesh.close();
                mesh.nextScanMs = now + emptyRetryMs(mesh, now, false);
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

        // Pass 1, a slice at a time: which voxels are dry air. Packed BlockPos longs: the set is what makes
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
                // Each cell is met once in a read, so the sum and the xor of the mixed positions depend on
                // the set alone, not on the order it was read in.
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
     * How long until a ship that showed no pocket is read again. One still new to the client is not believed
     * for longer than a second. After that a ship carrying dry air that is switched off is read as often as one
     * with a pocket, since the switch may come back on, and a ship with none at all waits the longest.
     */
    private static long emptyRetryMs(final ShipMesh mesh, final long now, final boolean dryAirSeen) {
        if (now - mesh.firstSeenMs < NEW_SHIP_MS) {
            return NEW_SHIP_RETRY_MS;
        }
        return dryAirSeen ? REBUILD_INTERVAL_MS : EMPTY_REBUILD_INTERVAL_MS;
    }

    /**
     * A finished read becomes the boundary mesh and its shell -- or nothing, for a ship without a pocket, and
     * nothing new for a ship whose pocket is the one her meshes were built from.
     */
    private static void finish(final ClientLevel level, final LoadedShip ship, final ShipMesh mesh, final Scan s,
        final long now) {
        if (s.voxels.isEmpty()) {
            mesh.close();
            mesh.nextScanMs = now + emptyRetryMs(mesh, now, s.dryAirSeen);
            if (debug) {
                LOGGER.info("Pocket occluder: ship {} scanned [{},{},{}]..[{},{},{}] and found no dry air{}",
                    ship.getId(), s.x0, s.y0, s.z0, s.x1, s.y1, s.z1,
                    s.dryAirSeen ? " that is switched on" : "");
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
        // The same dry cells as the meshes in use were built from: nothing is closed, built or uploaded. Both
        // meshes follow from the cells alone, so the same cells mean the same boundary and the same shell (or
        // the same lack of one). The count catches cells only added or only taken away, the sum a cell that
        // moved, and the corner is what the vertices are relative to.
        if (mesh.boundary != null && mesh.voxels == s.voxels.size() && mesh.sigSum == s.sigSum
            && mesh.sigXor == s.sigXor && mesh.minX == s.minX && mesh.minY == s.minY && mesh.minZ == s.minZ) {
            return;
        }

        // Pass 2: one quad per voxel face that borders something other than dry air. That is the pocket's
        // boundary, and nothing else: interior faces would only add candidates that can never be the nearest
        // or farthest along a ray.
        final ArmadaPocketGl.Mesh boundary = boundaryMesh(s.voxels, s.minX, s.minY, s.minZ, Integer.MAX_VALUE);
        if (boundary == null) {
            mesh.close();
            return;
        }
        // The shell (see ShipMesh.shell): the same walk over the pocket grown by one cell, relative to the same
        // corner. Built at every build: the restore and the shaderpack mask both take the far side from it.
        ArmadaPocketGl.Mesh shell = null;
        try {
            final LongOpenHashSet grown = grow(s.voxels);
            if (grown != null) {
                trimOpenCells(level, s.voxels, grown);
                shell = boundaryMesh(grown, s.minX, s.minY, s.minZ, MAX_SHELL_FACES);
            }
        } catch (final RuntimeException | Error e) {
            boundary.delete();
            throw e;
        }
        if (shell == null) {
            LOGGER.debug("Pocket occluder: ship {}'s pocket is too scattered for a shell", ship.getId());
        }
        // The new buffers exist before the old ones are released, and the mesh changes hands in one step: the
        // vertices are relative to the minimum corner, so the two always go together.
        mesh.close();
        mesh.boundary = boundary;
        mesh.shell = shell;
        mesh.sigSum = s.sigSum;
        mesh.sigXor = s.sigXor;
        mesh.minX = s.minX;
        mesh.minY = s.minY;
        mesh.minZ = s.minZ;
        mesh.maxX = s.maxX + 1;
        mesh.maxY = s.maxY + 1;
        mesh.maxZ = s.maxZ + 1;
        mesh.voxels = s.voxels.size();
        mesh.faces = boundary.faces();
        LOGGER.debug("Pocket occluder: ship {} has {} dry-air voxels, {} boundary faces",
            ship.getId(), s.voxels.size(), mesh.faces);
    }

    /**
     * The exterior faces of a set of cells, uploaded: one quad per cell face that borders a cell outside the
     * set, with vertices relative to the given corner. Null when there is nothing to draw, or more than
     * {@code maxFaces} of it.
     */
    private static ArmadaPocketGl.Mesh boundaryMesh(final LongOpenHashSet cells,
        final int originX, final int originY, final int originZ, final int maxFaces) {
        try (ByteBufferBuilder byteBuilder = new ByteBufferBuilder(4096)) {
            final BufferBuilder builder =
                new BufferBuilder(byteBuilder, VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION);
            int faces = 0;
            final var it = cells.iterator();
            while (it.hasNext()) {
                final long packed = it.nextLong();
                final int x = BlockPos.getX(packed);
                final int y = BlockPos.getY(packed);
                final int z = BlockPos.getZ(packed);
                faces += emitExteriorFaces(builder, cells, x, y, z, x - originX, y - originY, z - originZ);
                if (faces > maxFaces) {
                    return null;
                }
            }
            final MeshData data = builder.build();
            if (data == null) {
                return null;
            }
            try (data) {
                return ArmadaPocketGl.uploadMesh(data.vertexBuffer(), data.drawState().vertexCount());
            }
        }
    }

    /** One cell at the origin as a mesh: the cube a ship's slab of sea level is stretched from each frame. */
    private static ArmadaPocketGl.Mesh unitCube() {
        final LongOpenHashSet one = new LongOpenHashSet();
        one.add(BlockPos.asLong(0, 0, 0));
        return boundaryMesh(one, 0, 0, 0, Integer.MAX_VALUE);
    }

    /**
     * A pocket grown by one cell in every direction, diagonals included: one axis at a time, each pass adding
     * the two neighbours along it to everything the passes before it left. Null when that comes to more than
     * {@link #MAX_SHELL_CELLS}.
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

    private static LongOpenHashSet grow(final LongOpenHashSet voxels) {
        LongOpenHashSet cells = voxels;
        for (int axis = 0; axis < 3; axis++) {
            final int dx = axis == 0 ? 1 : 0;
            final int dy = axis == 1 ? 1 : 0;
            final int dz = axis == 2 ? 1 : 0;
            final LongOpenHashSet grown = new LongOpenHashSet(cells);
            final var it = cells.iterator();
            while (it.hasNext()) {
                final long packed = it.nextLong();
                grown.add(BlockPos.offset(packed, dx, dy, dz));
                grown.add(BlockPos.offset(packed, -dx, -dy, -dz));
            }
            if (grown.size() > MAX_SHELL_CELLS) {
                return null;
            }
            cells = grown;
        }
        return cells;
    }

    /** The faces of one voxel whose neighbour is not in the set, at mesh-local coordinates. Returns how many. */
    private static int emitExteriorFaces(final BufferBuilder b, final LongOpenHashSet voxels,
        final int wx, final int wy, final int wz, final int x, final int y, final int z) {
        final float x0 = x;
        final float y0 = y;
        final float z0 = z;
        final float x1 = x + 1.0f;
        final float y1 = y + 1.0f;
        final float z1 = z + 1.0f;
        int faces = 0;
        if (!voxels.contains(BlockPos.asLong(wx, wy - 1, wz))) {
            quad(b, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy + 1, wz))) {
            quad(b, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy, wz - 1))) {
            quad(b, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx, wy, wz + 1))) {
            quad(b, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx - 1, wy, wz))) {
            quad(b, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1);
            faces++;
        }
        if (!voxels.contains(BlockPos.asLong(wx + 1, wy, wz))) {
            quad(b, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
            faces++;
        }
        return faces;
    }

    /** One face as two triangles, (a, b, c) and (a, c, d): the mesh is drawn without an index buffer. */
    private static void quad(final BufferBuilder b,
        final float ax, final float ay, final float az, final float bx, final float by, final float bz,
        final float cx, final float cy, final float cz, final float dx, final float dy, final float dz) {
        b.addVertex(ax, ay, az);
        b.addVertex(bx, by, bz);
        b.addVertex(cx, cy, cz);
        b.addVertex(ax, ay, az);
        b.addVertex(cx, cy, cz);
        b.addVertex(dx, dy, dz);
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
        // The meshes and the scratch textures are GL objects, which only the render thread may release.
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(ArmadaPocketOccluder::clear);
            return;
        }
        for (final ShipMesh m : MESHES.values()) {
            m.close();
        }
        MESHES.clear();
        FRAME_FRONT.clear();
        FRAME_BACK.clear();
        FRAME_OWN_BACK.clear();
        FRAME_LEVEL.clear();
        FRAME_SHIPS.clear();
        frameActive = false;
        frameMask = false;
        lastActiveShips = 0;
        lastLevelY = Double.NaN;
        // (0.1.4) The kelp pass's frame goes with them (its counters and latch stay for /vs sub-status).
        cutoutFrameActive = false;
        lastKelpShips = 0;
        ArmadaPocketGl.releaseScratch();
        lastLevel = null;
    }
}
