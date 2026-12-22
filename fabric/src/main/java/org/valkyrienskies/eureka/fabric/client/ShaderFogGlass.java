package org.valkyrienskies.eureka.fabric.client;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.joml.primitives.AABBic;
import org.lwjgl.BufferUtils;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.eureka.armada.SubAir;

/**
 * (0.1.5) The shader fog's glass: a mesh of one sub's translucent blocks (the camera's sub, the nearest ship
 * whose sea is seen from outside, or the dived sub a swimmer is near, mode 3), for {@link ShaderFogGl} to draw again over the fog. Dived, the fog of a pixel is how much sea lies behind it, and it replaces the pack's finished pixel, her
 * glass included: where the sea behind a pane is thick (the sky through her roof, the open sea ahead) the pane went to
 * flat sea colour, frames and streaks and all. Drawn again over the fog her glass looks as the vanilla sub fog shows it:
 * alone, with the pack kept from drawing it ({@link ShaderFogHide}), or, when it can not be, weighed by the fog amount
 * over the pack's own.
 *
 * <p>What is meshed is her whole block box (her ship AABB) while it is no more than {@value #MAX_BOX_CELLS} cells: the
 * pack's glass can only be kept out when everything of hers that the pack would draw in its translucent pass is in this
 * mesh. A box over that, or one whose glass ran over {@value #MAX_FACES} faces (tried again every
 * {@value #WHOLE_RETRY_MS} ms), falls back to her shell, the box of her dry sub air grown by a block (the census's,
 * {@link SubFogClient.Census}), which is all the redraw over the pack's glass ever draws (the shader leaves out what lies
 * outside the shell then, from either mesh). Every block there in Sodium's translucent pass (the translucent layer and
 * the tripwire layer, as {@code ItemBlockRenderTypes} answers, so a pack's own layer overrides count) is meshed as
 * vanilla's flat renderer meshes it: the faces
 * {@code Block.shouldRenderFace} shows plus the unculled ones, shaded by face with vanilla's own shades (worked out
 * here, since Iris flattens the level's under most packs), tinted, lit as vanilla lights a flat face. No ambient
 * occlusion. Positions are kept less the corner of her block box, so the floats stay small (her shipyard lies millions
 * of blocks out).
 *
 * <p>The read also counts what lies in her translucent pass that this mesh can not draw: water (a waterlogged block, a
 * source block aboard; any fluid whose layer is translucent) and translucent-pass blocks whose shape is not a model.
 * One of either anywhere in her box and the pack's glass is not kept out for her ({@link #unmeshableWater},
 * {@link #unmeshableOther}).
 *
 * <p>The box is read a slice a frame ({@value #SCAN_BUDGET} cells), once every {@value #SCAN_INTERVAL_MS} ms, into a
 * hash of every state in it (and a ring of one more block, whose states decide which faces show) and the list of its
 * translucent cells. The mesh is built again from that list when the hash or the box changes, and at most every
 * {@value #REBUILD_MS} ms anyway, so a change of light (a lamp, a torch) reaches it too, except for a mesh that ran over
 * the face cap, which would only run over it again. A build is a slice a frame as well ({@value #BUILD_BUDGET} cells or
 * {@value #BUILD_FACE_BUDGET} faces, whichever comes first), so a sub with thousands of panes never stalls a frame; the
 * GL side uploads the mesh only when its bytes changed. A mesh stands while the next read and build are under way, so a
 * pane placed or broken inside her box shows in the redraw up to a read and a build late (about a second), also while
 * the pack's glass is kept out; a change of her box itself stops the keeping out until the mesh has caught up. Render
 * thread only.
 *
 * <p>(The order) The mesh is laid out in the order its cells were read, and the redraw blends with no depth, so faces
 * drawn in that order laid a far pane's frame lines over a near pane's: from outside looking in, her far wall's inner
 * faces over her near wall's outer ones; from inside, one layer of her glass over another. So its faces are drawn back
 * to front from the camera, as vanilla sorts its translucent quads (by the distance of each quad's centre), through an
 * index list of whole faces ({@link #sort}): the vertex data stays as it was built and uploaded, only the list is
 * worked out again, when the mesh changes or the camera has moved in her space (by {@value #SORT_MOVE_SMALL} of a
 * block for a mesh of up to {@value #SORT_SMALL_FACES} faces, by {@value #SORT_MOVE} for a larger one). A radix sort on
 * the squared distances: measured standalone, a sort of a thousand faces takes about 0.05 ms, of
 * {@value #SORT_SMALL_FACES} about 0.15 ms, of {@value #MAX_FACES} about 1.4 ms (with about 0.8 ms more for the faces'
 * centres, once a mesh version).
 */
@Environment(EnvType.CLIENT)
final class ShaderFogGlass {

    private ShaderFogGlass() {
    }

    // The vertex layout ShaderFogGl draws: position (3 floats, her blocks less the mesh's origin), the atlas uv (2
    // floats), the colour (4 unsigned bytes: shade times tint times the quad's own colour, alpha 255) and the packed
    // light (2 unsigned shorts: block light times 16, sky light times 16, vanilla's UV2; the sky light's has INNER added
    // for a face that looks into her dry air).
    static final int VERTEX_BYTES = 28;
    static final int OFFSET_UV = 12;
    static final int OFFSET_COLOUR = 20;
    static final int OFFSET_LIGHT = 24;
    /** Vertices a face is drawn with: two triangles of its own (the index list only puts whole faces in order). */
    static final int VERTICES_PER_FACE = 6;
    private static final int FACE_BYTES = VERTEX_BYTES * VERTICES_PER_FACE;
    /**
     * Added to a vertex's sky light short (0 to 240 otherwise) for a face that looks into her dry air (sub air or hull
     * air that is dry): lit by her inside, the shipyard's, which the shader leaves as it is, where a face that looks out
     * into the sea has its sky light held to the world's in mode 3 (GlassSkyMax). The shader takes it off again.
     */
    static final int INNER = 4096;

    private static final Direction[] SIDES = Direction.values();
    /** {@link #seaGlass}'s scratch. */
    private static final BlockPos.MutableBlockPos SEA_SIDE = new BlockPos.MutableBlockPos();

    /**
     * Her whole block box's cells at most for it to be meshed (and the pack's glass kept out): past this her shell
     * alone is meshed, and the redraw blends over the pack's glass.
     */
    static final int MAX_BOX_CELLS = 262_144;
    /** Her shell's cells at most: past this the glass is not drawn (a hull that big is no sub's pocket). */
    static final int MAX_SHELL_CELLS = 131_072;
    /**
     * Faces at most: past this her whole box falls back to her shell, and a shell past it is not drawn, rather than
     * drawn in part.
     */
    static final int MAX_FACES = 65_536;
    /** Cells read a frame while a read is under way. */
    private static final int SCAN_BUDGET = 16_384;
    /** A read is begun this long after the last one finished. */
    private static final long SCAN_INTERVAL_MS = 500L;
    /**
     * (Mode 3) While her whole box's mesh holds what it can not draw (water, a translucent block that is not a model),
     * a read is begun this long after the last one finished instead, and no build follows one that finds the same: from
     * outside nothing of hers is drawn then (the pack keeps her glass), so the read is only there to notice it gone.
     */
    private static final long UNMESHABLE_SCAN_MS = 2_000L;
    /** The mesh is built again at most this long apart even with nothing changed, for the light. */
    private static final long REBUILD_MS = 2_000L;
    /** After her whole box's glass ran over the face cap, her whole box is tried again this long after. */
    private static final long WHOLE_RETRY_MS = 60_000L;
    /** Translucent cells meshed a frame while a build is under way. */
    private static final int BUILD_BUDGET = 1_024;
    /** Faces written a frame while a build is under way: the slice ends with the first cell that passes this. */
    private static final int BUILD_FACE_BUDGET = 4_096;
    /** (The order) A mesh of up to this many faces is sorted again whenever the camera has moved in her space at all. */
    static final int SORT_SMALL_FACES = 8_192;
    /** (The order) What counts as having moved at all, in blocks of her space (she moving counts as much). */
    static final double SORT_MOVE_SMALL = 0.02;
    /** (The order) A larger mesh is sorted again once the camera has moved this far in her space, in blocks. */
    static final double SORT_MOVE = 0.25;

    /** {@link #step}: a mesh for this ship stands, with faces in it. */
    static final int READY = 0;
    /** {@link #step}: her sub air has not been read yet, or found none. */
    static final int NO_CENSUS = 1;
    /** {@link #step}: her box is over {@value #MAX_BOX_CELLS} cells and her shell over {@value #MAX_SHELL_CELLS}. */
    static final int TOO_LARGE = 2;
    /** {@link #step}: the first read of her box (or shell) is still under way. */
    static final int WAITING = 3;
    /** {@link #step}: there is no translucent block in her box (or shell). */
    static final int EMPTY = 4;
    /** {@link #step}: her shell's glass has more than {@value #MAX_FACES} faces. */
    static final int TOO_MANY_FACES = 5;

    private static final Direction[] DIRECTIONS = Direction.values();
    // A face's two triangles out of its four corners, wound as the quad is (counter-clockwise from the front).
    private static final int[] CORNERS = {0, 1, 2, 0, 2, 3};
    // (The order) Which of a face's six vertices are its four corners, 0 to 3, once each (CORNERS read the other way).
    private static final int[] FACE_CORNERS = {0, 1, 2, 5};

    // The read under way: the ship, the world, what it reads (inclusive, in her shipyard: her whole box, or her shell
    // when her box or its glass is over a cap) and which of the two, the cursor over that grown by one, the hash so far,
    // the translucent cells found, and what it found that the mesh can not draw (water, other translucent-pass blocks
    // that are not models, and the first such block, for the status line).
    private static boolean scanning = false;
    private static long scanShip;
    private static WeakReference<ClientLevel> scanLevel = new WeakReference<>(null);
    private static int scanX0;
    private static int scanY0;
    private static int scanZ0;
    private static int scanX1;
    private static int scanY1;
    private static int scanZ1;
    private static boolean scanWhole;
    private static int cursorX;
    private static int cursorY;
    private static int cursorZ;
    private static long scanHash;
    private static final LongArrayList FOUND = new LongArrayList();
    private static int scanWater;
    private static int scanOther;
    private static Block scanExample;
    private static long scanDoneMs = 0L;

    // The build under way, a slice a frame over the finished read's translucent cells (so for the read's ship, world,
    // shell and hash; no read begins until it is done): the next cell, the corner of her block box its positions are
    // less (taken when it began), and whether it ran over the face cap. It writes into building.
    private static boolean buildingMesh = false;
    private static int buildIndex;
    private static int buildX;
    private static int buildY;
    private static int buildZ;
    private static boolean buildTooMany;

    // The mesh: the ship, world and cells it was built for (her whole box or her shell, and which), the hash of the
    // read it came from and what that read found the mesh can not draw, when, the corner of her block box its positions
    // are less, its data (position 0, limit its bytes), the buffer the next build writes into, its faces, and a version
    // bumped whenever its bytes change.
    private static boolean meshValid = false;
    private static long meshShip;
    private static WeakReference<ClientLevel> meshLevel = new WeakReference<>(null);
    private static int meshX0;
    private static int meshY0;
    private static int meshZ0;
    private static int meshX1;
    private static int meshY1;
    private static int meshZ1;
    private static boolean meshWhole;
    private static long meshHash;
    private static int meshWater;
    private static int meshOther;
    private static Block meshExample;
    private static long meshBuiltMs;
    private static int originX;
    private static int originY;
    private static int originZ;
    private static ByteBuffer meshData = null;
    private static ByteBuffer building = null;
    private static int meshFaces = 0;
    private static boolean meshTooMany = false;
    private static int version = 0;

    // A build of her whole box that ran over the face cap: for which ship, world and box, and when her whole box is
    // tried again. While it stands her shell is meshed instead, and the pack's glass is not kept out. Cleared by a build
    // of that whole box that fits, and by drop().
    private static boolean wholeOver = false;
    private static long wholeOverShip;
    private static WeakReference<ClientLevel> wholeOverLevel = new WeakReference<>(null);
    private static int wholeOverX0;
    private static int wholeOverY0;
    private static int wholeOverZ0;
    private static int wholeOverX1;
    private static int wholeOverY1;
    private static int wholeOverZ1;
    private static long wholeRetryMs;

    // The last step's numbers, for the status line.
    private static int shellCells = 0;
    private static long boxCells = 0L;

    // (The order) The faces' centres (three floats a face, in the mesh's space) and the mesh version they were taken
    // from; the sort's keys and faces and their spares (a radix sort's passes go back and forth between the two); the
    // index list (position 0, limit its ints: VERTICES_PER_FACE a face, back to front) and the same as an array to fill
    // it from; whether it stands, the mesh version it was sorted for, where the camera was (in the mesh's space) when it
    // was, and a version bumped whenever it changes, so the GL side uploads it only then.
    private static float[] centres = null;
    private static boolean centresValid = false;
    private static int centresFor;
    private static int[] sortKeys = null;
    private static int[] sortFaces = null;
    private static int[] spareKeys = null;
    private static int[] spareFaces = null;
    private static final int[] HISTOGRAM = new int[256];
    private static int[] orderInts = null;
    private static IntBuffer order = null;
    private static boolean orderValid = false;
    private static int orderFor;
    private static double orderX;
    private static double orderY;
    private static double orderZ;
    private static int orderVersion = 0;

    // Scratch: the render thread alone.
    private static final BlockPos.MutableBlockPos CURSOR = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos BLOCK = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos NEIGHBOUR = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos FACING = new BlockPos.MutableBlockPos();
    private static final RandomSource RANDOM = RandomSource.create();

    /**
     * This frame's step for the camera's sub: what is meshed (her whole block box, or her shell from her census when
     * the box is over {@value #MAX_BOX_CELLS} cells or its glass over {@value #MAX_FACES} faces), then a slice of its
     * read or of the mesh's build, never both in one frame. What it came to ({@link #READY} when there is a mesh for her
     * with faces in it). Her census is asked for either way: the glass is drawn only once her sub air has been read, as
     * before. With {@code wholeOnly} (mode 3, a swimmer: nothing is drawn unless the pack's glass is kept out, which
     * takes her whole box's mesh), a whole mesh that holds what it can not draw is read again only every
     * {@value #UNMESHABLE_SCAN_MS} ms, and not built again while the reads find the same; the caller has stood down
     * already where her whole box can not be meshed at all (over the cell cap, or its glass over the face cap until the
     * retry).
     */
    static int step(final ClientLevel level, final LoadedShip ship, final SubFogClient.Census census,
        final AABBic vox, final long now, final boolean wholeOnly) {
        if (census == null || census.cells <= 0) {
            scanning = false;
            buildingMesh = false;
            shellCells = 0;
            boxCells = 0L;
            return NO_CENSUS;
        }
        final long shell = (long) (census.maxX - census.minX + 3) * (census.maxY - census.minY + 3)
            * (census.maxZ - census.minZ + 3);
        shellCells = (int) Math.min(Integer.MAX_VALUE, shell);
        final boolean boxKnown = vox.maxX() >= vox.minX() && vox.maxY() >= vox.minY() && vox.maxZ() >= vox.minZ();
        boxCells = boxKnown ? (long) (vox.maxX() - vox.minX() + 1) * (vox.maxY() - vox.minY() + 1)
            * (vox.maxZ() - vox.minZ() + 1) : 0L;
        final long id = ship.getId();
        // Her whole box's glass ran over the face cap: her shell is meshed instead, as the redraw over the pack's glass
        // always meshed it, and every WHOLE_RETRY_MS her whole box is tried again (glass may have come off her), the
        // shell's mesh standing while that read and build are under way. A read or build already under way finishes in
        // the scope it began in: a whole one then is that retry.
        final boolean overFaces = boxKnown && wholeOverFaces(id, level, vox);
        final boolean underWayForHer = (scanning || buildingMesh) && scanShip == id && scanLevel.get() == level;
        final boolean retryWhole = overFaces && (underWayForHer ? scanWhole : now >= wholeRetryMs);
        // Her box's max is read as inclusive: if it is not, the read takes one layer of her shipyard's air more.
        final boolean whole = boxKnown && boxCells <= MAX_BOX_CELLS && (!overFaces || retryWhole);
        final int x0;
        final int y0;
        final int z0;
        final int x1;
        final int y1;
        final int z1;
        if (whole) {
            x0 = vox.minX();
            y0 = vox.minY();
            z0 = vox.minZ();
            x1 = vox.maxX();
            y1 = vox.maxY();
            z1 = vox.maxZ();
        } else {
            if (shell > MAX_SHELL_CELLS) {
                scanning = false;
                buildingMesh = false;
                return TOO_LARGE;
            }
            x0 = census.minX - 1;
            y0 = census.minY - 1;
            z0 = census.minZ - 1;
            x1 = census.maxX + 1;
            y1 = census.maxY + 1;
            z1 = census.maxZ + 1;
        }
        // A read, or the build from one, begun for another ship, world or set of cells is begun again.
        if ((scanning || buildingMesh) && (scanShip != id || scanLevel.get() != level || whole != scanWhole
            || x0 != scanX0 || y0 != scanY0 || z0 != scanZ0 || x1 != scanX1 || y1 != scanY1 || z1 != scanZ1)) {
            scanning = false;
            buildingMesh = false;
        }
        final boolean meshHers = meshValid && meshShip == id && meshLevel.get() == level;
        final boolean meshCurrent = meshHers && whole == meshWhole && x0 == meshX0 && y0 == meshY0 && z0 == meshZ0
            && x1 == meshX1 && y1 == meshY1 && z1 == meshZ1;
        // (Mode 3) Her whole box's mesh, current, holds what it can not draw: the pack keeps her glass from outside.
        final boolean unmeshableIdle = wholeOnly && meshCurrent && whole && (meshWater > 0 || meshOther > 0);
        final long interval = unmeshableIdle ? UNMESHABLE_SCAN_MS : SCAN_INTERVAL_MS;
        if (!scanning && !buildingMesh && (!meshCurrent || now - scanDoneMs >= interval)) {
            begin(level, id, whole, x0, y0, z0, x1, y1, z1);
        }
        if (scanning) {
            if (advance(level)) {
                scanning = false;
                scanDoneMs = now;
                if (unmeshableIdle && (scanWater > 0 || scanOther > 0)) {
                    // Still there: no build, which would buy nothing from outside. Its counts are kept current for the
                    // status line (still above zero, so the pack goes on drawing her glass); the hash is left as the
                    // mesh's, so mode 1 (swimming in through her door) builds afresh at its next read if anything
                    // changed.
                    meshWater = scanWater;
                    meshOther = scanOther;
                    meshExample = scanExample;
                } else if (!meshCurrent || scanHash != meshHash
                    || (!meshTooMany && now - meshBuiltMs >= REBUILD_MS)) {
                    // Built again for new cells (her box or shell changed) or a changed state, and now and then for the
                    // light; never for the light alone when the last build ran over the face cap: it would only run
                    // over it again.
                    beginBuild(vox);
                }
            }
        } else if (buildingMesh && build(level, now)) {
            buildingMesh = false;
        }
        // Her mesh stands while the next read and build are under way, even for cells that have changed since (the
        // pack's glass is not kept out on such a mesh: coversWholeBox).
        if (!(meshValid && meshShip == id && meshLevel.get() == level)) {
            return WAITING;
        }
        if (meshTooMany) {
            return TOO_MANY_FACES;
        }
        return meshFaces == 0 ? EMPTY : READY;
    }

    private static void begin(final ClientLevel level, final long id, final boolean whole, final int x0,
        final int y0, final int z0, final int x1, final int y1, final int z1) {
        scanning = true;
        scanShip = id;
        if (scanLevel.get() != level) {
            scanLevel = new WeakReference<>(level);
        }
        scanWhole = whole;
        scanX0 = x0;
        scanY0 = y0;
        scanZ0 = z0;
        scanX1 = x1;
        scanY1 = y1;
        scanZ1 = z1;
        // The ring of one more block is read for the hash only: its states decide which of the cells' faces show.
        cursorX = x0 - 1;
        cursorY = y0 - 1;
        cursorZ = z0 - 1;
        scanHash = 0xCBF29CE484222325L;
        FOUND.clear();
        scanWater = 0;
        scanOther = 0;
        scanExample = null;
    }

    /**
     * A slice of the read under way; true when it is done. In the cells read (not the ring), what lies in the
     * translucent pass is sorted: translucent-pass models into the list to mesh, and what the mesh can not draw
     * counted (water and any other fluid whose layer is translucent, a waterlogged block's included; translucent-pass
     * blocks drawn some other way than as a model).
     */
    private static boolean advance(final ClientLevel level) {
        final RenderType translucent = RenderType.translucent();
        final RenderType tripwire = RenderType.tripwire();
        final BlockPos.MutableBlockPos cursor = CURSOR;
        for (int budget = SCAN_BUDGET; budget > 0 && cursorX <= scanX1 + 1; budget--) {
            final BlockState state = level.getBlockState(cursor.set(cursorX, cursorY, cursorZ));
            scanHash = (scanHash ^ (Block.getId(state) + 1L)) * 0x100000001B3L;
            if (cursorX >= scanX0 && cursorX <= scanX1 && cursorY >= scanY0 && cursorY <= scanY1
                && cursorZ >= scanZ0 && cursorZ <= scanZ1 && !state.isAir()) {
                if (inTranslucentPass(ItemBlockRenderTypes.getChunkRenderType(state), translucent, tripwire)) {
                    if (state.getRenderShape() == RenderShape.MODEL) {
                        FOUND.add(BlockPos.asLong(cursorX, cursorY, cursorZ));
                    } else {
                        scanOther++;
                        if (scanExample == null) {
                            scanExample = state.getBlock();
                        }
                    }
                }
                final FluidState fluid = state.getFluidState();
                if (!fluid.isEmpty() && ItemBlockRenderTypes.getRenderLayer(fluid) == translucent) {
                    scanWater++;
                    if (scanExample == null) {
                        scanExample = state.getBlock();
                    }
                }
            }
            if (++cursorZ > scanZ1 + 1) {
                cursorZ = scanZ0 - 1;
                if (++cursorY > scanY1 + 1) {
                    cursorY = scanY0 - 1;
                    cursorX++;
                }
            }
        }
        return cursorX > scanX1 + 1;
    }

    /**
     * Whether a block layer is one Sodium puts in its TRANSLUCENT pass, the pass whose draw for her is skipped while the
     * pack's glass is kept out: the translucent layer, and the tripwire layer (string), whose material Sodium builds on
     * that pass too (DefaultMaterials.TRIPWIRE, javap of Sodium 0.6.13). Sodium moves the string's quads to its CUTOUT
     * pass when the sprite has no part-clear pixels (vanilla's string; Iris keeps a quad where it is only for a pack's
     * layer override, which changes the layer itself), and then the pack draws the string as well and this mesh's
     * full-alpha string lies over it. It is meshed all the same: a resource pack's part-clear string, or Sodium's Intel
     * depth workaround, keeps it in the translucent pass, and it would vanish while the pack's glass is kept out.
     */
    private static boolean inTranslucentPass(final RenderType layer, final RenderType translucent,
        final RenderType tripwire) {
        return layer == translucent || layer == tripwire;
    }

    private static boolean meshable(final BlockState state, final RenderType translucent, final RenderType tripwire) {
        return !state.isAir() && state.getRenderShape() == RenderShape.MODEL
            && inTranslucentPass(ItemBlockRenderTypes.getChunkRenderType(state), translucent, tripwire);
    }

    /**
     * (The surface fogs) Whether a block of hers is sea glass: a translucent block with a model that has the outside, plain
     * air or a fluid and not her dry air, on a side of it, so that some of the sea is seen through it once it lies under
     * the water. A fitting on that side (a trapdoor, bars, a fence, another pane) does not close the view: the cell past it
     * is asked then. Asked of every block by her census's read (SubFogClient), so the ordinary ones, which hide what is
     * behind them, are let go first. Stained glass inside a hold, a lantern, a string never count.
     */
    static boolean seaGlass(final ClientLevel level, final BlockPos pos, final BlockState state) {
        if (state.canOcclude() || state.getRenderShape() != RenderShape.MODEL
            || ItemBlockRenderTypes.getChunkRenderType(state) != RenderType.translucent()) {
            return false;
        }
        for (final Direction side : SIDES) {
            BlockState there = level.getBlockState(SEA_SIDE.setWithOffset(pos, side));
            if (!there.isAir() && there.getFluidState().isEmpty()
                && !(there.canOcclude() && (there.isFaceSturdy(level, SEA_SIDE, side)
                    || there.isFaceSturdy(level, SEA_SIDE, side.getOpposite())))) {
                there = level.getBlockState(SEA_SIDE.move(side));
            }
            if (!there.getFluidState().isEmpty() || there.isAir() && !SubAir.isDry(there)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A build begun from the read just done: the corner of her block box its positions will be less is taken now and
     * its buffer emptied. Its slices follow in the next frames ({@link #build}).
     */
    private static void beginBuild(final AABBic vox) {
        buildingMesh = true;
        buildIndex = 0;
        buildX = vox.minX();
        buildY = vox.minY();
        buildZ = vox.minZ();
        buildTooMany = false;
        if (building == null) {
            building = BufferUtils.createByteBuffer(FACE_BYTES * 256);
        }
        building.clear();
    }

    /**
     * A slice of the build under way, out of the read's translucent cells, laid out as vanilla's flat block renderer
     * lays them (ModelBlockRenderer.tesselateWithoutAO): per direction, its quads with the random seeded by the state's
     * seed, when the face shows, lit by the cell it looks into; then the unculled quads, lit as renderModelFaceFlat
     * lights them ({@link #litByNeighbour}). Each state is read again, so a block changed since the read is meshed as it
     * now stands, or left out. True when the build is done and its mesh stands in place of the last one.
     */
    private static boolean build(final ClientLevel level, final long now) {
        final Minecraft mc = Minecraft.getInstance();
        final BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        final BlockColors colours = mc.getBlockColors();
        final RenderType translucent = RenderType.translucent();
        final RenderType tripwire = RenderType.tripwire();
        final boolean constantLight = level.effects().constantAmbientLight();
        final BlockPos.MutableBlockPos pos = BLOCK;
        final BlockPos.MutableBlockPos neighbour = NEIGHBOUR;
        // Faces are counted by the bytes written, so a quad face() passes over never puts the count out of step.
        ByteBuffer out = building;
        final int sliceStart = out.position();
        for (int budget = BUILD_BUDGET; budget > 0 && buildIndex < FOUND.size() && !buildTooMany
            && out.position() - sliceStart < FACE_BYTES * BUILD_FACE_BUDGET; budget--) {
            final long cell = FOUND.getLong(buildIndex++);
            pos.set(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell));
            final BlockState state = level.getBlockState(pos);
            if (!meshable(state, translucent, tripwire)) {
                continue;
            }
            final BakedModel model = dispatcher.getBlockModel(state);
            final long seed = state.getSeed(pos);
            double offX = 0.0;
            double offY = 0.0;
            double offZ = 0.0;
            if (state.hasOffsetFunction()) {
                final Vec3 offset = state.getOffset(level, pos);
                offX = offset.x;
                offY = offset.y;
                offZ = offset.z;
            }
            final float bx = (float) (pos.getX() - buildX + offX);
            final float by = (float) (pos.getY() - buildY + offY);
            final float bz = (float) (pos.getZ() - buildZ + offZ);
            for (final Direction direction : DIRECTIONS) {
                RANDOM.setSeed(seed);
                final List<BakedQuad> quads = model.getQuads(state, direction, RANDOM);
                if (quads.isEmpty()) {
                    continue;
                }
                neighbour.setWithOffset(pos, direction);
                if (!Block.shouldRenderFace(state, level, pos, direction, neighbour)) {
                    continue;
                }
                final int light = LevelRenderer.getLightColor(level, state, neighbour);
                final boolean inner = dryAir(level, neighbour);
                for (final BakedQuad quad : quads) {
                    if (out.position() >= FACE_BYTES * MAX_FACES) {
                        buildTooMany = true;
                        break;
                    }
                    out = face(out, quad, level, colours, state, pos, bx, by, bz, light, inner, constantLight);
                }
                if (buildTooMany) {
                    break;
                }
            }
            if (buildTooMany) {
                break;
            }
            RANDOM.setSeed(seed);
            for (final BakedQuad quad : model.getQuads(state, null, RANDOM)) {
                if (out.position() >= FACE_BYTES * MAX_FACES) {
                    buildTooMany = true;
                    break;
                }
                final BlockPos lit = litByNeighbour(quad, state, level, pos)
                    ? neighbour.setWithOffset(pos, quad.getDirection()) : pos;
                final int light = LevelRenderer.getLightColor(level, state, lit);
                // Which side it faces is the cell in its direction, whatever lights it: a pane's two broad faces are
                // both lit by the pane's own cell, one looking into her air and one out to the sea.
                final boolean inner = dryAir(level, FACING.setWithOffset(pos, quad.getDirection()));
                out = face(out, quad, level, colours, state, pos, bx, by, bz, light, inner, constantLight);
            }
        }
        building = out;
        if (buildIndex < FOUND.size() && !buildTooMany) {
            return false;
        }
        out.flip();
        if (buildTooMany && scanWhole) {
            // Her whole box's glass is over the face cap: remembered for this ship, world and box, so the next read
            // takes her shell, whose glass may well fit (the redraw over the pack's glass never meshed more). The mesh
            // standing stays until that one is built (a whole one of hers no longer counts for keeping the pack's
            // glass out: coversWholeBox), and the over-cap bytes go.
            wholeOver = true;
            wholeOverShip = scanShip;
            if (wholeOverLevel.get() != level) {
                wholeOverLevel = new WeakReference<>(level);
            }
            wholeOverX0 = scanX0;
            wholeOverY0 = scanY0;
            wholeOverZ0 = scanZ0;
            wholeOverX1 = scanX1;
            wholeOverY1 = scanY1;
            wholeOverZ1 = scanZ1;
            wholeRetryMs = now + WHOLE_RETRY_MS;
            building = null;
            buildTooMany = false;
            return true;
        }
        if (scanWhole && wholeOver && wholeOverShip == scanShip && wholeOverLevel.get() == level
            && wholeOverX0 == scanX0 && wholeOverY0 == scanY0 && wholeOverZ0 == scanZ0 && wholeOverX1 == scanX1
            && wholeOverY1 == scanY1 && wholeOverZ1 == scanZ1) {
            // A retry of her whole box fitted: glass came off her.
            wholeOver = false;
        }
        if (buildTooMany) {
            // Over the cap the glass is not drawn at all, so none of it is kept: a new version with no data.
            meshData = null;
            building = null;
            version++;
        } else {
            // Only a mesh whose bytes changed (or whose origin moved) is a new version, so an unchanged rebuild uploads
            // nothing; its buffer then stays the one the next build writes into.
            final boolean same = meshData != null && buildX == originX && buildY == originY && buildZ == originZ
                && out.equals(meshData);
            if (!same) {
                building = meshData;
                meshData = out;
                version++;
            }
        }
        meshValid = true;
        meshShip = scanShip;
        if (meshLevel.get() != level) {
            meshLevel = new WeakReference<>(level);
        }
        meshX0 = scanX0;
        meshY0 = scanY0;
        meshZ0 = scanZ0;
        meshX1 = scanX1;
        meshY1 = scanY1;
        meshZ1 = scanZ1;
        meshWhole = scanWhole;
        meshHash = scanHash;
        // What the read found the mesh can not draw. A later read with the same hash found the same states, so this
        // stands for it as well.
        meshWater = scanWater;
        meshOther = scanOther;
        meshExample = scanExample;
        meshBuiltMs = now;
        originX = buildX;
        originY = buildY;
        originZ = buildZ;
        meshFaces = meshData == null ? 0 : meshData.limit() / FACE_BYTES;
        meshTooMany = buildTooMany;
        return true;
    }

    /**
     * Whether vanilla lights an unculled quad by the cell it faces rather than by its own (renderModelFaceFlat with
     * repackLight, calculateShape's first flag): the quad lies flat in one plane across its direction, and that plane is
     * the block's side, or the block's collision shape is a full cube. The up and down caps of a pane's post are such
     * quads.
     */
    private static boolean litByNeighbour(final BakedQuad quad, final BlockState state, final ClientLevel level,
        final BlockPos pos) {
        final int[] v = quad.getVertices();
        if (v.length < 32) {
            return false;
        }
        final Direction direction = quad.getDirection();
        // The corner's int that holds the coordinate along the quad's direction: x, y or z.
        final int along = switch (direction.getAxis()) {
            case X -> 0;
            case Y -> 1;
            case Z -> 2;
        };
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            final float c = Float.intBitsToFloat(v[corner * 8 + along]);
            min = Math.min(min, c);
            max = Math.max(max, c);
        }
        if (min != max) {
            return false;
        }
        final boolean onSide = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? max > 0.9999F
            : min < 1.0E-4F;
        return onSide || state.isCollisionShapeFullBlock(level, pos);
    }

    /**
     * Whether a cell is her dry air (sub air or hull air doing its job, as the census counts it): a face that looks into
     * it is lit by her inside (INNER), not by the sea outside her.
     */
    private static boolean dryAir(final ClientLevel level, final BlockPos cell) {
        return SubAir.isDry(level.getBlockState(cell));
    }

    /**
     * Vanilla's shade of a face (ClientLevel.getShade, 1.21.1), worked out here rather than asked of the level: under a
     * shaderpack Iris forces getShade's shade argument off, every face 1.0, unless the pack asks for oldLighting, and
     * this mesh is drawn only under a pack, to show her glass as the vanilla sub fog shows it (her roof seen from inside
     * is its down face, half as bright).
     */
    private static float shade(final Direction direction, final boolean shaded, final boolean constantLight) {
        if (!shaded) {
            return constantLight ? 0.9F : 1.0F;
        }
        return switch (direction) {
            case DOWN -> constantLight ? 0.9F : 0.5F;
            case UP -> constantLight ? 0.9F : 1.0F;
            case NORTH, SOUTH -> 0.8F;
            case WEST, EAST -> 0.6F;
        };
    }

    /**
     * One quad's two triangles into the buffer (grown when full, the buffer returned). BakedQuad's vertices are
     * DefaultVertexFormat.BLOCK's, eight ints a corner: x, y, z as floats, the colour as bytes red, green, blue, alpha
     * in memory order, u, v as floats, light, normal. The colour is vanilla's for flat blocks: the quad's own red, green
     * and blue times the face's shade ({@link #shade}) times the tint, alpha full (VertexConsumer.putBulkData reading the
     * colour back). {@code inner}: the face looks into her dry air, its sky light marked with {@link #INNER}.
     */
    private static ByteBuffer face(final ByteBuffer buffer, final BakedQuad quad, final ClientLevel level,
        final BlockColors colours, final BlockState state, final BlockPos pos, final float bx, final float by,
        final float bz, final int light, final boolean inner, final boolean constantLight) {
        final int[] v = quad.getVertices();
        ByteBuffer out = buffer;
        if (v.length < 32) {
            return out;
        }
        if (out.remaining() < VERTEX_BYTES * VERTICES_PER_FACE) {
            final ByteBuffer grown = BufferUtils.createByteBuffer(out.capacity() * 2);
            out.flip();
            grown.put(out);
            out = grown;
        }
        final float shade = shade(quad.getDirection(), quad.isShade(), constantLight);
        float red = shade;
        float green = shade;
        float blue = shade;
        if (quad.isTinted()) {
            final int tint = colours.getColor(state, level, pos, quad.getTintIndex());
            red *= (tint >> 16 & 0xFF) / 255.0F;
            green *= (tint >> 8 & 0xFF) / 255.0F;
            blue *= (tint & 0xFF) / 255.0F;
        }
        final short blockLight = (short) (light & 0xFFFF);
        final short skyLight = (short) ((light >>> 16 & 0xFFFF) + (inner ? INNER : 0));
        for (final int corner : CORNERS) {
            final int base = corner * 8;
            final int colour = v[base + 3];
            out.putFloat(Float.intBitsToFloat(v[base]) + bx);
            out.putFloat(Float.intBitsToFloat(v[base + 1]) + by);
            out.putFloat(Float.intBitsToFloat(v[base + 2]) + bz);
            out.putFloat(Float.intBitsToFloat(v[base + 4]));
            out.putFloat(Float.intBitsToFloat(v[base + 5]));
            out.put(toByte((colour & 0xFF) * red));
            out.put(toByte((colour >> 8 & 0xFF) * green));
            out.put(toByte((colour >> 16 & 0xFF) * blue));
            out.put((byte) 0xFF);
            out.putShort(blockLight);
            out.putShort(skyLight);
        }
        return out;
    }

    private static byte toByte(final float value) {
        return (byte) Math.max(0, Math.min(255, (int) value));
    }

    /**
     * (The order) The standing mesh's faces put back to front from the camera at {@code x}, {@code y}, {@code z} in
     * the mesh's space (her blocks less its origin, where the camera stands relative to her), into the index list
     * ({@link #order}): the face whose centre lies farthest first, as vanilla sorts its translucent quads. Done again
     * only when the mesh changed since the last sort (a new version) or the camera has moved in her space since, by
     * {@value #SORT_MOVE_SMALL} of a block for a mesh of up to {@value #SORT_SMALL_FACES} faces and {@value #SORT_MOVE}
     * for a larger one (her own motion moves the camera in her space as much as the camera's does). The keys are the
     * squared distances' float bits, which order as the distances do (never negative), put in order by a stable radix
     * sort of four 8-bit passes, a pass whose digit is the same for every face skipped: a few passes over the faces,
     * however they lie. False when there is no mesh with faces to put in order.
     */
    static boolean sort(final double x, final double y, final double z) {
        final ByteBuffer data = meshData;
        final int faces = meshFaces;
        if (!meshValid || data == null || faces <= 0 || data.limit() < faces * FACE_BYTES) {
            return false;
        }
        if (orderValid && orderFor == version) {
            final double dx = x - orderX;
            final double dy = y - orderY;
            final double dz = z - orderZ;
            final double move = faces <= SORT_SMALL_FACES ? SORT_MOVE_SMALL : SORT_MOVE;
            if (dx * dx + dy * dy + dz * dz < move * move) {
                return true;
            }
        }
        if (!centresValid || centresFor != version) {
            centresOf(data, faces);
        }
        if (sortKeys == null || sortKeys.length < faces) {
            sortKeys = new int[faces];
            sortFaces = new int[faces];
            spareKeys = new int[faces];
            spareFaces = new int[faces];
        }
        int[] keys = sortKeys;
        int[] ids = sortFaces;
        int[] keysTo = spareKeys;
        int[] idsTo = spareFaces;
        final float[] c = centres;
        final float cx = (float) x;
        final float cy = (float) y;
        final float cz = (float) z;
        for (int f = 0; f < faces; f++) {
            final float dx = c[3 * f] - cx;
            final float dy = c[3 * f + 1] - cy;
            final float dz = c[3 * f + 2] - cz;
            keys[f] = Float.floatToIntBits(dx * dx + dy * dy + dz * dz);
            ids[f] = f;
        }
        final int[] count = HISTOGRAM;
        for (int shift = 0; shift < Integer.SIZE; shift += 8) {
            Arrays.fill(count, 0);
            for (int i = 0; i < faces; i++) {
                count[keys[i] >>> shift & 0xFF]++;
            }
            if (count[keys[0] >>> shift & 0xFF] == faces) {
                // Every face has the same digit here: this pass would leave the order as it is.
                continue;
            }
            int sum = 0;
            for (int b = 0; b < count.length; b++) {
                final int n = count[b];
                count[b] = sum;
                sum += n;
            }
            for (int i = 0; i < faces; i++) {
                final int key = keys[i];
                final int to = count[key >>> shift & 0xFF]++;
                keysTo[to] = key;
                idsTo[to] = ids[i];
            }
            final int[] keysFrom = keys;
            keys = keysTo;
            keysTo = keysFrom;
            final int[] idsFrom = ids;
            ids = idsTo;
            idsTo = idsFrom;
        }
        sortKeys = keys;
        sortFaces = ids;
        spareKeys = keysTo;
        spareFaces = idsTo;
        // Nearest first now: the list takes them from the far end, each face's six vertices as they lie. Filled as an
        // array and put into the buffer in one go, several times quicker than an int at a time.
        final int ints = faces * VERTICES_PER_FACE;
        if (orderInts == null || orderInts.length < ints) {
            orderInts = new int[ints];
        }
        if (order == null || order.capacity() < ints) {
            order = BufferUtils.createIntBuffer(ints);
        }
        final int[] list = orderInts;
        int at = 0;
        for (int rank = faces - 1; rank >= 0; rank--) {
            final int first = ids[rank] * VERTICES_PER_FACE;
            for (int vertex = 0; vertex < VERTICES_PER_FACE; vertex++) {
                list[at++] = first + vertex;
            }
        }
        order.clear();
        order.put(list, 0, ints);
        order.flip();
        orderValid = true;
        orderFor = version;
        orderX = x;
        orderY = y;
        orderZ = z;
        orderVersion++;
        return true;
    }

    /**
     * (The order) Each face's centre, the mean of its four corners, into centres: once a mesh version, as its bytes
     * never change under one.
     */
    private static void centresOf(final ByteBuffer data, final int faces) {
        if (centres == null || centres.length < faces * 3) {
            centres = new float[faces * 3];
        }
        final float[] c = centres;
        for (int f = 0; f < faces; f++) {
            final int base = f * FACE_BYTES;
            float sx = 0.0F;
            float sy = 0.0F;
            float sz = 0.0F;
            for (final int vertex : FACE_CORNERS) {
                final int at = base + vertex * VERTEX_BYTES;
                sx += data.getFloat(at);
                sy += data.getFloat(at + Float.BYTES);
                sz += data.getFloat(at + 2 * Float.BYTES);
            }
            c[3 * f] = sx * 0.25F;
            c[3 * f + 1] = sy * 0.25F;
            c[3 * f + 2] = sz * 0.25F;
        }
        centresValid = true;
        centresFor = version;
    }

    /** The mesh's data (position 0, limit its bytes); null before the first build. */
    static ByteBuffer data() {
        return meshData;
    }

    /** Bumped whenever the mesh's bytes change: the GL side uploads it again then. */
    static int version() {
        return version;
    }

    static int faces() {
        return meshFaces;
    }

    static int vertices() {
        return meshFaces * VERTICES_PER_FACE;
    }

    /**
     * (The order) The index list from the last {@link #sort} (position 0, limit its ints: back to front, six a face),
     * or null before the first. It fits only the mesh version it was sorted for ({@link #orderFor}).
     */
    static IntBuffer order() {
        return orderValid ? order : null;
    }

    /** Bumped whenever the index list changes: the GL side uploads it again then. */
    static int orderVersion() {
        return orderVersion;
    }

    /** The mesh version the index list was sorted for. */
    static int orderFor() {
        return orderFor;
    }

    // The corner of her block box the mesh's positions are less, in her shipyard.
    static int originX() {
        return originX;
    }

    static int originY() {
        return originY;
    }

    static int originZ() {
        return originZ;
    }

    /** Her shell's cells as the last step found them (for the status line: the size of a shell over the cap). */
    static int shellCells() {
        return shellCells;
    }

    /** Her block box's cells as the last step found them (for the status line: the size of a box over the cap). */
    static long boxCells() {
        return boxCells;
    }

    /**
     * Whether the mesh standing is this ship's, in this world, built from a read of her whole block box as it is now
     * ({@code vox}), and complete (not over the face cap, nor a whole box whose latest build ran over it): the first
     * thing the pack's glass can be kept out on.
     */
    static boolean coversWholeBox(final LoadedShip ship, final ClientLevel level, final AABBic vox) {
        return meshValid && meshWhole && !meshTooMany && meshShip == ship.getId() && meshLevel.get() == level
            && meshX0 == vox.minX() && meshY0 == vox.minY() && meshZ0 == vox.minZ() && meshX1 == vox.maxX()
            && meshY1 == vox.maxY() && meshZ1 == vox.maxZ() && !wholeOverFaces(ship.getId(), level, vox);
    }

    /**
     * Whether her whole block box as it is now ({@code vox}) was last built over {@value #MAX_FACES} faces, so her shell
     * is meshed instead (and the pack's glass not kept out) until a retry fits.
     */
    static boolean wholeOverFaces(final long id, final ClientLevel level, final AABBic vox) {
        return wholeOver && wholeOverShip == id && wholeOverLevel.get() == level && wholeOverX0 == vox.minX()
            && wholeOverY0 == vox.minY() && wholeOverZ0 == vox.minZ() && wholeOverX1 == vox.maxX()
            && wholeOverY1 == vox.maxY() && wholeOverZ1 == vox.maxZ();
    }

    /**
     * (Mode 3) Whether, her whole box's glass having run over the face cap ({@link #wholeOverFaces}), it is time to try
     * her whole box again: a whole read or build of hers is under way, or {@value #WHOLE_RETRY_MS} ms have passed since.
     * Until then a swimmer reads and meshes nothing of hers. A shell read of hers left under way finishes first once
     * {@link #step} runs again, as it always does.
     */
    static boolean wholeRetryDue(final long id, final ClientLevel level, final long now) {
        final boolean underWayForHer = (scanning || buildingMesh) && scanShip == id && scanLevel.get() == level;
        return underWayForHer && scanWhole || now >= wholeRetryMs;
    }

    /** Cells holding water (or another fluid drawn in the translucent pass) in what the standing mesh was read from. */
    static int unmeshableWater() {
        return meshValid ? meshWater : 0;
    }

    /** Translucent-layer blocks that are not models in what the standing mesh was read from. */
    static int unmeshableOther() {
        return meshValid ? meshOther : 0;
    }

    /** The first block either count found, for the status line; null for none. */
    static Block unmeshableExample() {
        return meshValid ? meshExample : null;
    }

    /** Whether a mesh, a read or a build is kept at all. */
    static boolean held() {
        return meshValid || meshData != null || building != null || scanning || buildingMesh || !FOUND.isEmpty()
            || order != null || centres != null;
    }

    /** Drop the mesh and any read or build under way, and let their buffers go: a new world, or long unused. */
    static void drop() {
        scanning = false;
        buildingMesh = false;
        buildTooMany = false;
        FOUND.clear();
        FOUND.trim();
        meshValid = false;
        meshData = null;
        building = null;
        meshFaces = 0;
        meshTooMany = false;
        meshWhole = false;
        meshWater = 0;
        meshOther = 0;
        meshExample = null;
        scanExample = null;
        wholeOver = false;
        scanLevel = new WeakReference<>(null);
        meshLevel = new WeakReference<>(null);
        wholeOverLevel = new WeakReference<>(null);
        // The order's buffers go with the mesh; the next one is sorted afresh.
        centres = null;
        centresValid = false;
        sortKeys = null;
        sortFaces = null;
        spareKeys = null;
        spareFaces = null;
        orderInts = null;
        order = null;
        orderValid = false;
        orderVersion++;
        // A new mesh is always a new version, also one that happens to match bytes uploaded before the drop.
        version++;
    }
}
