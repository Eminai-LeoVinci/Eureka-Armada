package org.valkyrienskies.eureka.fabric.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import net.caffeinemc.mods.sodium.client.render.model.MutableQuadViewImpl;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4dc;
import org.joml.Vector3d;
import org.joml.primitives.AABBdc;
import org.joml.primitives.AABBic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ChunkClaim;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaBlocks;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.block.SubAirBlock;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.config.VSGameConfig;
import org.valkyrienskies.mod.common.render.ShipTerrainMeshCache;

/**
 * (0.1.5) The shader fog's hull light: under an Iris shaderpack, while a sub is dived, the faces of her blocks that look
 * out into the sea are meshed with the sea's sky light at her instead of her shipyard's open sky. Render-only, and
 * nothing at all without a shaderpack.
 *
 * <p>Under a pack a ship's blocks are lit from where they really are, the shipyard, where every open cell has sky light
 * 15: the pack lit and sky-reflected a sub's hull deep down as if she lay in the open air (her hull glowing bright cyan
 * far below the light, the open sky reflected on her sides). The world around her, the sea, has the sky light the
 * water lets down: 15 at the surface, one less a block down, none from about 15 blocks down. So, for a dived sub, every
 * cell of her chunk claim that is sea to her (the shipyard's open air around her, plain or flooded air in her, a block
 * or fixture beside those) is meshed with its sky light held to the world's at her shell's centre, and the cells of her
 * dry air (and a fixture beside them, a pane or a door in her wall) keep theirs, so her cabin and the inner faces of her
 * walls look exactly as before. A full block's face takes the light of the cell it looks into (Sodium's flat light) or
 * of the cells around it (smooth light), so outer faces go to the sea's light and inner faces keep the cabin's.
 *
 * <p>(Fixtures in her wall) A face set into its block (a door's or trapdoor's, a slab's or stair's step, a pane's) is
 * lit by its own cell instead, wholly or in part, so a fixture that stands between her dry air and the sea (a door or
 * trapdoor in her wall, a slab or stair roof over her cabin, a pane in a wall one block thick) would keep her shipyard's
 * open sky on its sea side, the cell's one light word serving both its faces. Its faces are decided one by one as they
 * are meshed instead ({@link #fixture} and {@link #face}, MixinNonTerrainBlockRenderContextHullLight, the head of
 * Sodium's {@code NonTerrainBlockRenderContext.bufferQuad}): a face whose light side looks out into the sea (open air,
 * flooded air, water) has its sky light held to her level, one that looks into her dry air or another block of hers
 * keeps its light.
 *
 * <p>On 1.21.11 VS2 meshes a ship's sections itself, on the render thread, and keeps them (its
 * {@code ShipTerrainMeshCache}); each block's model goes through the Fabric renderer, which is Sodium's, and is lit by
 * the same cells as the world's terrain. So the hook is the end of Sodium's {@code LightDataAccess.compute}
 * ({@code MixinLightDataAccessHullLight}), where Sodium's own build threads come by too, for the world's terrain: one
 * volatile read of an immutable snapshot (the registered subs' claims, each one's level, the dry airs), and nothing more
 * while it is null. This side, the render thread at the head of every frame ({@link #tick}, before that frame's sections
 * are built), decides which subs are registered and at what level, publishes the snapshot and then asks VS2 to build her
 * sections again ({@link #remesh}). The snapshot is published before her sections are asked for, so their builds see it.
 * A section keeps drawing its old mesh until VS2 has built the new one, a few a frame and only those in view, so a new
 * level takes about a second to go over a big hull, and reaches a part of her out of view when it is next seen. A block
 * of fluid aboard her is not lit by it: VS2 draws those with the game's own fluid renderer, which reads no such cell.
 *
 * <p>Dived is the overlay's own margin on her whole block box ({@link #boxTop}: one level lights every block of hers,
 * so a balloon or a mast above her dry air counts): her box's top at least half a block under her water plane, her
 * plane known (or, with none, the camera dived in her own sub air, as mode 1 takes it), and she holds sub air, held for
 * a second before her meshes change; she stops being dived at once when her top comes within a quarter block of the
 * plane, her sub air is gone or her plane has been unknown for a second, so her top is never left dark in the open air.
 * Her level is the world's sky light at her shell's centre, the point mode 3 lights her redrawn glass by (her redrawn
 * glass, dived and swimming, takes this very level while she is registered). A step of two levels or more is applied
 * on the next look, one level only once it has held for {@value #STEP_HOLD_MS} ms, and her meshes are rebuilt at most
 * once a second, so the sea's small changes never rebuild her every frame. Ships are looked at four times a second
 * (the gates every frame), out to the render distance ({@value #RANGE} blocks at most), and one ship's sub air is read
 * on by a slice a look, the nearest whose read is under way or due, so subs near a camera that is not in the water get
 * read too.
 *
 * <p>Off without a shaderpack, with shaderFogHullLight or shaderFog off, or without Sodium: switching any of those
 * gives her back her shipyard's light (her sections asked for again) on the next frame. Another world drops it all (its
 * sections are built afresh). A failure turns it off until the game restarts, with one WARN, her meshes rebuilt with
 * their own light. /vs sub-status tells which subs are lit by the sea and at what level, the rebuilds asked for, the
 * cells and fixture faces lowered, and, for a sub registered for {@value #NOT_REACHED_MS} ms with no cell ever lowered,
 * that the hook is not reached. Off by default (shaderFogHullLight): it changes how every pack lights her hull, the
 * packs that drew her well before included. Render thread only, but for {@link #light}, {@link #fixture} and
 * {@link #face}.
 */
@Environment(EnvType.CLIENT)
public final class ShaderFogHullLight {

    private ShaderFogHullLight() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ShaderFogOverlay");

    private static final boolean SODIUM_LOADED = FabricLoader.getInstance().isModLoaded("sodium");

    /** Ships are looked at every this many milliseconds (the gates every frame). */
    private static final long LOOK_MS = 250L;
    /** Ships this far out at most, in blocks from the camera to her block box, and the render distance. */
    private static final double RANGE = 256.0;
    /** A ship already registered (or diving) keeps her entry this many blocks farther out. */
    private static final double RANGE_KEEP = 16.0;
    /** Dived this long, without a break, before her meshes change. */
    private static final long DIVED_HOLD_MS = 1_000L;
    /** Her shell's top closer than this under her plane: no longer dived, at once. */
    private static final double UNDIVED_MARGIN = 0.25;
    /** Her plane unknown this long (not the camera's own sub): no longer dived. */
    private static final long PLANE_LOST_MS = 1_000L;
    /** A change of one level is applied once it has held this long; two or more on the next look. */
    private static final long STEP_HOLD_MS = 3_000L;
    /** Her meshes rebuilt for a new level at most once in this long (going back to her own light is never held). */
    private static final long REMESH_EVERY_MS = 1_000L;
    /** A sub registered this long with no cell ever lowered: the hook is not reached. */
    private static final long NOT_REACHED_MS = 10_000L;
    /** The status line tells a look this recent, or none. */
    private static final long STATUS_FRESH_MS = 2_000L;
    /** Not registered: her shipyard's own light. */
    private static final int NONE = -1;

    // The packed word's sky light (Sodium's packSL / unpackSL): bits 4 to 7.
    private static final int SKY_SHIFT = 4;
    private static final int SKY_MASK = 15 << SKY_SHIFT;

    private static final String REASON_OFF = "switched off";
    private static final String REASON_FOG_OFF = "shaderFog is off";
    private static final String REASON_NO_SODIUM = "Sodium is not loaded";
    private static final String REASON_NO_PACK = "no shaderpack in use: nothing changes without one";
    private static final String REASON_NO_LEVEL = "no world";

    /**
     * What the mesh builds read: the registered subs' chunk claims (in blocks, inclusive) and each one's level, and the
     * dry airs, taken on the render thread so no worker touches a registry. Immutable; replaced whole.
     */
    private static final class Snapshot {
        private final int count;
        private final int[] x0;
        private final int[] x1;
        private final int[] z0;
        private final int[] z1;
        private final int[] cap;
        private final Block subAir;
        private final Block hullAir;
        private final BooleanProperty flooded;

        private Snapshot(final int count, final int[] x0, final int[] x1, final int[] z0, final int[] z1,
            final int[] cap, final Block subAir, final Block hullAir, final BooleanProperty flooded) {
            this.count = count;
            this.x0 = x0;
            this.x1 = x1;
            this.z0 = z0;
            this.z1 = z1;
            this.cap = cap;
            this.subAir = subAir;
            this.hullAir = hullAir;
            this.flooded = flooded;
        }
    }

    // The mesh builds' side: the snapshot (null: nothing to do), the cells and the fixtures' faces lowered since the
    // game started (counted per build, for the status line), a failure (off until the game restarts) and its once-only
    // WARN.
    private static volatile Snapshot snapshot = null;
    private static final LongAdder CLAMPED = new LongAdder();
    private static final LongAdder FACES = new LongAdder();
    private static volatile boolean broken = false;
    private static volatile String brokenReason = null;
    private static final AtomicBoolean BROKEN_LOGGED = new AtomicBoolean(false);
    private static final ThreadLocal<BlockPos.MutableBlockPos> CELL =
        ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);
    private static final Direction[] DIRECTIONS = Direction.values();

    /** One ship near, as the render thread keeps her. */
    private static final class Entry {
        private final long id;
        // Her chunk claim, in blocks (inclusive), and her block box as last seen (max inclusive).
        private int claimX0;
        private int claimX1;
        private int claimZ0;
        private int claimZ1;
        private int minX;
        private int minY;
        private int minZ;
        private int maxX;
        private int maxY;
        private int maxZ;
        // Dived (held a second), since when her dived test has held, since when her plane has been unknown.
        private boolean dived = false;
        private long divedSince = 0L;
        private long planeLostSince = 0L;
        // The world's sky light at her shell's centre, last look; the level her meshes were asked to take (NONE: her
        // own); the level she is heading for and since when; when her meshes were last asked to be rebuilt; when she
        // was registered; and this look's bookkeeping.
        private int world = 15;
        private int applied = NONE;
        private int pending = NONE;
        private long pendingSince = 0L;
        private long lastRemeshMs = 0L;
        private long registeredMs = 0L;
        private boolean seen = false;
        private boolean loaded = false;
        private boolean dirty = false;

        private Entry(final long id) {
            this.id = id;
        }

        private void claim(final ChunkClaim claim) {
            claimX0 = claim.getXStart() << 4;
            claimX1 = (claim.getXEnd() << 4) + 15;
            claimZ0 = claim.getZStart() << 4;
            claimZ1 = (claim.getZEnd() << 4) + 15;
        }

        private void box(final AABBic vox) {
            minX = vox.minX();
            minY = vox.minY();
            minZ = vox.minZ();
            maxX = vox.maxX();
            maxY = vox.maxY();
            maxZ = vox.maxZ();
        }
    }

    // The render thread's side: the ships near (by id), the ones to rebuild after a look that let go of them, the
    // world it was for, when it last looked, and whether the next frame looks whatever the time.
    private static final Long2ObjectOpenHashMap<Entry> ENTRIES = new Long2ObjectOpenHashMap<>();
    private static final List<Entry> GONE = new ArrayList<>();
    private static WeakReference<ClientLevel> tickLevel = new WeakReference<>(null);
    private static long lastLookMs = 0L;
    private static boolean forced = true;

    // For the status line and the log: why it is not in use (null: it is), when the gates were last asked, the last
    // look's ships near, being read, not dived, and diving (dived, not yet held a second); the rebuilds asked for
    // (each a ship's box), the last one and its sections; the hook not reached; and the log's once-only lines.
    private static String offReason = REASON_NO_LEVEL;
    private static long frameMs = 0L;
    private static int lookNear = 0;
    private static int lookReading = 0;
    private static int lookNotDived = 0;
    private static int lookDiving = 0;
    private static long remeshes = 0L;
    private static long lastRemeshMs = 0L;
    private static int lastRemeshSections = 0;
    private static int lookSections = 0;
    private static boolean notReached = false;
    private static boolean notReachedLogged = false;
    private static boolean registeredLogged = false;

    // Scratch: the render thread alone.
    private static final Vector3d CENTRE = new Vector3d();
    private static final BlockPos.MutableBlockPos SCRATCH_POS = new BlockPos.MutableBlockPos();

    // region the mesh builds

    /**
     * The end of Sodium's {@code LightDataAccess.compute}: the packed light {@code word} of the cell at x, y, z, read
     * from {@code access}'s level (the world itself for a ship's block, a build's own copy of it for the world's
     * terrain), with its sky light lowered to her level where the cell is in a registered sub's claim, is lit brighter
     * than that, and is sea to her ({@link #seaSide}). Any thread.
     * Cheapest first: no sub registered is one volatile read; a cell outside every claim (all of the world's terrain)
     * stops at a compare or two; a cell of hers already that dark (her opaque blocks are 0) stops at its sky light.
     */
    public static int light(final int word, final HullLightLevelDuck access, final int x, final int y, final int z) {
        final Snapshot s = snapshot;
        if (s == null) {
            return word;
        }
        for (int i = 0; i < s.count; i++) {
            if (x < s.x0[i] || x > s.x1[i] || z < s.z0[i] || z > s.z1[i]) {
                continue;
            }
            // Claims never overlap: this is hers or no one's.
            final int cap = s.cap[i];
            if (((word >>> SKY_SHIFT) & 15) <= cap) {
                return word;
            }
            try {
                if (!seaSide(s, around(access.getLevel()), x, y, z)) {
                    return word;
                }
            } catch (final Throwable t) {
                fail("could not read a cell of hers", t);
                return word;
            }
            CLAMPED.increment();
            // The shade bits (12 to 27) stay set, so the word is never the light caches' 0 ("not worked out").
            return (word & ~SKY_MASK) | (cap << SKY_SHIFT);
        }
        return word;
    }

    /**
     * Where the blocks around a cell are read from: {@code level}, but for a block a piston is moving. The game hands
     * that one to the renderer in a view that holds the block alone with open air all round it, which would be the sea
     * in the middle of her cabin, so the world behind that view is asked instead.
     */
    private static BlockAndTintGetter around(final BlockAndTintGetter level) {
        return level instanceof final MovingBlockRenderState moving ? moving.level : level;
    }

    /**
     * Whether a cell of her claim is sea to her: her dry air never is (her cabin keeps her shipyard's light); any other
     * air is (the shipyard's open air around her, plain or flooded air in her); a block or fixture is when one of its
     * six neighbours is open air or holds a fluid and none is her dry air (a pane, door or slab in her wall, between the
     * cabin and the sea, goes with the cabin). Any thread, reading only {@code level}.
     */
    private static boolean seaSide(final Snapshot s, final BlockAndTintGetter level, final int x, final int y,
        final int z) {
        final BlockPos.MutableBlockPos cell = CELL.get();
        final BlockState state = level.getBlockState(cell.set(x, y, z));
        final Block block = state.getBlock();
        if (block == s.subAir || block == s.hullAir) {
            // Dry: hers. Flooded (a hull going down without a wheel): the sea's.
            return state.getValue(s.flooded);
        }
        if (state.isAir()) {
            return true;
        }
        boolean open = !state.getFluidState().isEmpty();
        for (final Direction d : DIRECTIONS) {
            final BlockState next = level.getBlockState(cell.set(x + d.getStepX(), y + d.getStepY(), z + d.getStepZ()));
            final Block nextBlock = next.getBlock();
            if (nextBlock == s.subAir || nextBlock == s.hullAir) {
                if (!next.getValue(s.flooded)) {
                    return false;
                }
                open = true;
            } else if (!open && (next.isAir() || !next.getFluidState().isEmpty())) {
                open = true;
            }
        }
        return open;
    }

    /**
     * The head of a block's mesh build (Sodium's {@code NonTerrainBlockRenderContext.renderModel},
     * MixinNonTerrainBlockRenderContextHullLight): where the block at x, y, z is in a registered sub's claim and is a
     * fixture between her dry air and the sea (one of its six neighbours her dry air, another open air, flooded air or
     * a fluid), the word its faces are decided with one by one ({@link #face}): her level, 0 to 14, in the low four
     * bits, and above them a bit for each side that is the sea's ({@link #seaBit}). Else 0, its faces left to the
     * cells' light. Any thread, reading only {@code level}. Cheapest first, as {@link #light}: no sub registered is one
     * volatile read, a block outside every claim a compare or two.
     */
    public static int fixture(final BlockAndTintGetter level, final BlockState state, final int x, final int y,
        final int z) {
        final Snapshot s = snapshot;
        if (s == null || level == null || state == null) {
            return 0;
        }
        for (int i = 0; i < s.count; i++) {
            if (x < s.x0[i] || x > s.x1[i] || z < s.z0[i] || z > s.z1[i]) {
                continue;
            }
            // Claims never overlap: this is hers or no one's.
            try {
                final int sides = seaSides(s, around(level), state, x, y, z);
                return sides == 0 ? 0 : sides | s.cap[i];
            } catch (final Throwable t) {
                fail("could not read a fixture of hers", t);
                return 0;
            }
        }
        return 0;
    }

    /**
     * The sides ({@link #seaBit}) of a block of her claim that are the sea's, where another is her dry air; 0 where it
     * does not stand between the two ({@link #fixture}). Any thread.
     */
    private static int seaSides(final Snapshot s, final BlockAndTintGetter level, final BlockState state, final int x,
        final int y, final int z) {
        final Block block = state.getBlock();
        if (block == s.subAir || block == s.hullAir || state.isAir()) {
            return 0;
        }
        boolean dry = false;
        int sea = 0;
        final BlockPos.MutableBlockPos cell = CELL.get();
        for (final Direction d : DIRECTIONS) {
            final int kind = kind(s,
                level.getBlockState(cell.set(x + d.getStepX(), y + d.getStepY(), z + d.getStepZ())));
            if (kind == KIND_DRY) {
                dry = true;
            } else if (kind == KIND_SEA) {
                sea |= seaBit(d);
            }
        }
        return dry ? sea : 0;
    }

    /** A side's bit in {@link #fixture}'s word, above her level's four. */
    private static int seaBit(final Direction side) {
        return 16 << side.get3DDataValue();
    }

    // What a cell is to her, for a fixture's faces: her dry air, the sea (open air, flooded air, a fluid), or a block.
    private static final int KIND_BLOCK = 0;
    private static final int KIND_DRY = 1;
    private static final int KIND_SEA = 2;

    private static int kind(final Snapshot s, final BlockState state) {
        final Block block = state.getBlock();
        if (block == s.subAir || block == s.hullAir) {
            // Flooded (a hull going down without a wheel): the sea's.
            return state.getValue(s.flooded) ? KIND_SEA : KIND_DRY;
        }
        return state.isAir() || !state.getFluidState().isEmpty() ? KIND_SEA : KIND_BLOCK;
    }

    /**
     * A face of a block {@link #fixture} picked ({@code fixture}: the word it gave), as Sodium is about to buffer it
     * with its light worked out (the head of {@code NonTerrainBlockRenderContext.bufferQuad}): where the cell its light
     * side looks into (its light face) is sea to her, the sky light of its four corners is held to her level; a face
     * into her dry air or into another block keeps its light. The quad is taken as Sodium's own class: since Sodium 0.8
     * it is not a Fabric renderer quad itself, only wrapped by one, so a test for one would let every face go by. Any
     * thread.
     */
    public static void face(final MutableQuadViewImpl quad, final int fixture) {
        try {
            final Direction side = quad.getLightFace();
            if (side == null || (fixture & seaBit(side)) == 0) {
                return;
            }
            // The packed light's upper half is its sky light times 16 (smooth light's in between): held to hers.
            final int most = (fixture & 15) << 4;
            boolean lowered = false;
            for (int corner = 0; corner < 4; corner++) {
                final int light = quad.getLight(corner);
                if (light >>> 16 > most) {
                    quad.setLight(corner, light & 0xFFFF | most << 16);
                    lowered = true;
                }
            }
            if (lowered) {
                FACES.increment();
            }
        } catch (final Throwable t) {
            fail("could not light a face of hers", t);
        }
    }

    // endregion

    // region the render thread

    /**
     * The head of GameRenderer.renderLevel, before this frame's sections are built: the gates every frame, and four
     * times a second a look at the ships near ({@link #look}). Never throws: a failure turns it off until the game
     * restarts, with one WARN, and gives her meshes back their own light.
     */
    public static void tick() {
        try {
            step(System.currentTimeMillis());
        } catch (final Throwable t) {
            fail("could not look at the ships near", t);
        }
    }

    /** A setting changed (the command): the next frame looks at once. */
    public static void settingsChanged() {
        forced = true;
    }

    /**
     * The level a ship's sea-facing faces are meshed with while she is registered, 0 to 14, or -1 when her meshes have
     * her own light: the redrawn glass's sea-facing faces take it, dived (mode 1) and swimming (mode 3), so her glass and
     * her hull step together. Render thread.
     */
    static int appliedSky(final long shipId) {
        final Entry e = ENTRIES.get(shipId);
        return e != null && e.applied != NONE && snapshot != null ? e.applied : -1;
    }

    private static void step(final long now) {
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        frameMs = now;
        if (level != tickLevel.get()) {
            // Another world, or none: its sections are all built afresh, so nothing of the last one's is asked for.
            snapshot = null;
            ENTRIES.clear();
            GONE.clear();
            tickLevel = new WeakReference<>(level);
            forced = true;
        }
        if (level == null) {
            offReason = REASON_NO_LEVEL;
            return;
        }
        if (broken) {
            // The snapshot went with the failure; her meshes are given back their own light once.
            if (!ENTRIES.isEmpty()) {
                standAll(level, now);
            }
            return;
        }
        final String off = offReason();
        if (off != null) {
            offReason = off;
            if (!ENTRIES.isEmpty() || snapshot != null) {
                standAll(level, now);
            }
            return;
        }
        offReason = null;
        if (!forced && now - lastLookMs < LOOK_MS) {
            return;
        }
        forced = false;
        lastLookMs = now;
        look(mc, level, now);
    }

    /** Why it is not in use this frame, cheapest first; null when it is. */
    private static String offReason() {
        if (!EurekaConfig.CLIENT.getShaderFogHullLight()) {
            return REASON_OFF;
        }
        if (!EurekaConfig.CLIENT.getShaderFog()) {
            return REASON_FOG_OFF;
        }
        if (!SODIUM_LOADED) {
            return REASON_NO_SODIUM;
        }
        if (!SubAirClient.shaderPackInUse()) {
            return REASON_NO_PACK;
        }
        return null;
    }

    /**
     * Everything let go: the snapshot first (so the rebuilds asked for read none), then every registered ship still
     * loaded rebuilt with her own light.
     */
    private static void standAll(final ClientLevel level, final long now) {
        snapshot = null;
        // Let go before anything is asked of VS2, so a failure there is never asked again every frame.
        final List<Entry> lit = new ArrayList<>();
        for (final Entry e : ENTRIES.values()) {
            if (e.applied != NONE) {
                lit.add(e);
            }
        }
        ENTRIES.clear();
        GONE.clear();
        lookSections = 0;
        final var ships = VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips();
        for (final Entry e : lit) {
            if (ships.getById(e.id) != null) {
                remesh(e, now);
            }
        }
        if (lookSections > 0) {
            lastRemeshSections = lookSections;
        }
    }

    /**
     * One look at the ships near: each one's dived state and level worked out and decided on ({@link #decide}), one
     * census read on by a slice, the ships gone out of range or unloaded let go; then, if anything changed, the new
     * snapshot published and the changed ships' sections asked for again.
     */
    private static void look(final Minecraft mc, final ClientLevel level, final long now) {
        SubFogClient.sweep(level, now);
        if (mc.gameRenderer == null) {
            return;
        }
        final Vec3 cam = ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        if (cam == null) {
            return;
        }
        final double range = Math.min(mc.gameRenderer.getRenderDistance(), RANGE);
        // Mode 1's own: the camera dived in her sub air counts her dived with no plane known.
        final LoadedShip own = SubAirClient.cameraSubmergedInPocket() ? SubFogClient.subAirShipAt(level, cam) : null;
        for (final Entry e : ENTRIES.values()) {
            e.seen = false;
            e.loaded = false;
        }
        int near = 0;
        int reading = 0;
        int notDived = 0;
        int diving = 0;
        LoadedShip read = null;
        int readPriority = 0;
        double readDistance = Double.POSITIVE_INFINITY;
        boolean changed = false;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final long id = ship.getId();
            Entry e = ENTRIES.get(id);
            if (e != null) {
                e.loaded = true;
            }
            final double distance = boxDistance(ship, cam);
            if (distance > range + (e != null ? RANGE_KEEP : 0.0)) {
                continue;
            }
            final AABBic vox = ship.getShipAABB();
            final ChunkClaim claim = ship.getChunkClaim();
            if (vox == null || claim == null) {
                // Her box not known for a moment: left as she is.
                if (e != null) {
                    e.seen = true;
                }
                continue;
            }
            near++;
            // The census read on this look: the nearest one under way, else the nearest one due.
            final int readState = SubFogClient.censusReadState(ship, now);
            if (readState != SubFogClient.CENSUS_IDLE) {
                final int priority = readState == SubFogClient.CENSUS_UNDER_WAY ? 2 : 1;
                if (priority > readPriority || priority == readPriority && distance < readDistance) {
                    read = ship;
                    readPriority = priority;
                    readDistance = distance;
                }
            }
            // The camera's own sub, the camera in her dry air: a read of her that found none is stale, and due again within
            // a second.
            final SubFogClient.Census census = SubFogClient.census(level, ship, now, false, own != null && own.getId() == id);
            final ShipTransform xf = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
            // Dived (on), no longer dived (off), or in between (as she was).
            boolean on = false;
            boolean off = true;
            boolean planeLost = false;
            if (census == null) {
                reading++;
            } else if (census.cells > 0) {
                final double plane = SubFogClient.waterPlane(level, ship, now);
                if (Double.isNaN(plane)) {
                    if (own != null && own.getId() == id) {
                        on = true;
                        off = false;
                    } else {
                        planeLost = true;
                        off = false;
                    }
                } else {
                    final double top = boxTop(xf.getShipToWorld(), vox);
                    on = top <= plane - ShaderFogOverlay.DIVED_MARGIN;
                    off = top > plane - UNDIVED_MARGIN;
                }
            }
            if (e == null) {
                if (!on) {
                    if (census != null && census.cells > 0) {
                        notDived++;
                    }
                    continue;
                }
                e = new Entry(id);
                e.loaded = true;
                ENTRIES.put(id, e);
            }
            e.seen = true;
            e.claim(claim);
            e.box(vox);
            if (planeLost) {
                if (e.planeLostSince == 0L) {
                    e.planeLostSince = now;
                }
                off = now - e.planeLostSince >= PLANE_LOST_MS;
            } else {
                e.planeLostSince = 0L;
            }
            if (off) {
                e.dived = false;
                e.divedSince = 0L;
            } else if (on) {
                if (e.divedSince == 0L) {
                    e.divedSince = now;
                }
                if (now - e.divedSince >= DIVED_HOLD_MS) {
                    e.dived = true;
                }
            }
            if (census != null && census.cells > 0) {
                // Her shell's centre (her dry cells' box grown by a block), where mode 3 reads the sea's light too.
                xf.getShipToWorld().transformPosition((census.minX + census.maxX + 1) * 0.5,
                    (census.minY + census.maxY + 1) * 0.5, (census.minZ + census.maxZ + 1) * 0.5, CENTRE);
                e.world = level.getBrightness(LightLayer.SKY,
                    SCRATCH_POS.set(Mth.floor(CENTRE.x), Mth.floor(CENTRE.y), Mth.floor(CENTRE.z)));
            }
            // The world's 15 at her is her own light already: nothing to lower.
            if (decide(e, e.dived && e.world < 15 ? e.world : NONE, now)) {
                changed = true;
            }
            if (!e.dived) {
                if (e.divedSince != 0L) {
                    diving++;
                } else {
                    notDived++;
                    if (e.applied == NONE && e.planeLostSince == 0L) {
                        // Not dived, not diving, nothing of hers lowered: nothing to keep (let go below).
                        e.seen = false;
                    }
                }
            }
        }
        if (read != null) {
            SubFogClient.census(level, read, now, true, false);
        }
        // Out of range, or unloaded: let go (rebuilt with her own light only if she is still loaded).
        final Iterator<Entry> each = ENTRIES.values().iterator();
        while (each.hasNext()) {
            final Entry e = each.next();
            if (e.seen) {
                continue;
            }
            each.remove();
            // Lit by the sea, or just given her own light back on this look (dirty): rebuilt all the same.
            if (e.applied != NONE || e.dirty) {
                changed = true;
                if (e.loaded) {
                    GONE.add(e);
                }
            }
        }
        lookNear = near;
        lookReading = reading;
        lookNotDived = notDived;
        lookDiving = diving;
        if (changed) {
            // First the snapshot, then her sections: the builds asked for see the new levels.
            publish();
            lookSections = 0;
            for (final Entry e : ENTRIES.values()) {
                if (e.dirty) {
                    remesh(e, now);
                }
            }
            for (final Entry e : GONE) {
                remesh(e, now);
            }
            GONE.clear();
            if (lookSections > 0) {
                lastRemeshSections = lookSections;
            }
        }
        notReachedCheck(now);
    }

    /**
     * Whether her meshes change on this look: {@code want} is the level she should take (NONE: her own light). Back to
     * her own light at once; a first level at once (her dived test has held a second already); a new level two or more
     * away at once, one away once it has held {@value #STEP_HOLD_MS} ms; and never twice within
     * {@value #REMESH_EVERY_MS} ms but for going back to her own light.
     */
    private static boolean decide(final Entry e, final int want, final long now) {
        if (want == e.applied) {
            e.pending = want;
            return false;
        }
        if (want == NONE) {
            e.applied = NONE;
            e.pending = NONE;
            e.dirty = true;
            return true;
        }
        if (e.pending != want) {
            e.pending = want;
            e.pendingSince = now;
        }
        if (now - e.lastRemeshMs < REMESH_EVERY_MS) {
            return false;
        }
        if (e.applied != NONE && Math.abs(want - e.applied) < 2 && now - e.pendingSince < STEP_HOLD_MS) {
            return false;
        }
        if (e.applied == NONE) {
            e.registeredMs = now;
            if (!registeredLogged) {
                registeredLogged = true;
                LOGGER.info(String.format(Locale.ROOT, "Shader fog hull light is on: ship %d is dived, and her faces "
                    + "that look out into the sea are meshed with the sea's sky light at her, %d (her shipyard's is "
                    + "15); faces into her dry air keep theirs", e.id, want));
            }
        }
        e.applied = want;
        e.dirty = true;
        return true;
    }

    /** The registered subs, taken into a new snapshot (null: none), published whole. */
    private static void publish() {
        int count = 0;
        for (final Entry e : ENTRIES.values()) {
            if (e.applied != NONE) {
                count++;
            }
        }
        if (count == 0) {
            snapshot = null;
            return;
        }
        final int[] x0 = new int[count];
        final int[] x1 = new int[count];
        final int[] z0 = new int[count];
        final int[] z1 = new int[count];
        final int[] cap = new int[count];
        int i = 0;
        for (final Entry e : ENTRIES.values()) {
            if (e.applied == NONE) {
                continue;
            }
            x0[i] = e.claimX0;
            x1[i] = e.claimX1;
            z0[i] = e.claimZ0;
            z1[i] = e.claimZ1;
            cap[i] = Mth.clamp(e.applied, 0, 14);
            i++;
        }
        snapshot = new Snapshot(count, x0, x1, z0, z1, cap, EurekaBlocks.INSTANCE.getSUB_AIR().get(),
            EurekaBlocks.INSTANCE.getHULL_AIR().get(), SubAirBlock.FLOODED);
    }

    /**
     * Her sections asked to be built again: her block box grown by a block, in whole sections, straight from VS2's mesh
     * cache (under Sodium, {@code LevelRenderer.setBlocksDirty} reaches the world's sections alone). They are asked for
     * as a change of light: a section keeps drawing its old mesh until VS2 has built the new one in its place, those in
     * view at most its shipLightRebakesPerFrame a frame, the others once they are seen. With that setting at 0 VS2
     * never does it, so her sections are dropped and built afresh instead, which blinks. One VS2 does not hold needs
     * nothing: it is built with the new light when she is next drawn. Render thread.
     */
    private static void remesh(final Entry e, final long now) {
        final boolean lightOnly = VSGameConfig.CLIENT.getShipLightRebakesPerFrame() > 0;
        for (int sx = (e.minX - 1) >> 4; sx <= (e.maxX + 1) >> 4; sx++) {
            for (int sy = (e.minY - 1) >> 4; sy <= (e.maxY + 1) >> 4; sy++) {
                for (int sz = (e.minZ - 1) >> 4; sz <= (e.maxZ + 1) >> 4; sz++) {
                    ShipTerrainMeshCache.INSTANCE.invalidateSection(sx, sy, sz, lightOnly);
                }
            }
        }
        e.dirty = false;
        e.lastRemeshMs = now;
        remeshes++;
        lastRemeshMs = now;
        lookSections += (((e.maxX + 1) >> 4) - ((e.minX - 1) >> 4) + 1) * (((e.maxY + 1) >> 4) - ((e.minY - 1) >> 4) + 1)
            * (((e.maxZ + 1) >> 4) - ((e.minZ - 1) >> 4) + 1);
    }

    /**
     * A sub registered for {@value #NOT_REACHED_MS} ms and no cell ever lowered: the hook on Sodium's
     * {@code LightDataAccess.compute} is not reached (another Sodium build, or a mod that replaces it), or her sections
     * were never built again, as while none of them has been in view. Told in the status line, and one WARN.
     */
    private static void notReachedCheck(final long now) {
        notReached = false;
        if (CLAMPED.sum() > 0L) {
            return;
        }
        for (final Entry e : ENTRIES.values()) {
            if (e.applied != NONE && now - e.registeredMs >= NOT_REACHED_MS) {
                notReached = true;
                break;
            }
        }
        if (notReached && !notReachedLogged) {
            notReachedLogged = true;
            LOGGER.warn("Shader fog hull light: a dived sub has been registered for " + NOT_REACHED_MS / 1000 + " s "
                + "and no cell of hers was ever lit by the sea. The hook on Sodium's LightDataAccess.compute is not "
                + "reached (another Sodium build, or a mod that replaces it), or her sections were not built again "
                + "(those out of view wait until they are seen, so this can be passed over if you were looking away "
                + "from her); her hull keeps her shipyard's light while that lasts.");
        }
    }

    /**
     * The highest world height of her whole block box's corners (its max taken as inclusive, so grown by one), by
     * {@code shipToWorld}: the hull light's dived test. Her whole box, not her dry shell as the overlay's modes take it:
     * every block of hers is lit by the one level, so a balloon, a mast or a tower above her dry air that still stands
     * in the open air must never be darkened with the rest of her. Render thread only.
     */
    private static double boxTop(final Matrix4dc shipToWorld, final AABBic vox) {
        double top = Double.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            shipToWorld.transformPosition((corner & 1) == 0 ? vox.minX() : vox.maxX() + 1.0,
                (corner & 2) == 0 ? vox.minY() : vox.maxY() + 1.0, (corner & 4) == 0 ? vox.minZ() : vox.maxZ() + 1.0,
                CENTRE);
            top = Math.max(top, CENTRE.y);
        }
        return top;
    }

    /** How far {@code cam} lies from a ship's block box (her render box in the world), in blocks: 0 inside it. */
    private static double boxDistance(final LoadedShip ship, final Vec3 cam) {
        final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
        final double dx = Math.max(0.0, Math.max(box.minX() - cam.x, cam.x - box.maxX()));
        final double dy = Math.max(0.0, Math.max(box.minY() - cam.y, cam.y - box.maxY()));
        final double dz = Math.max(0.0, Math.max(box.minZ() - cam.z, cam.z - box.maxZ()));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * A failure, on any thread: the snapshot dropped at once (nothing more is lowered), off until the game restarts,
     * with one WARN; the render thread's next frame rebuilds her meshes with their own light.
     */
    private static void fail(final String what, final Throwable t) {
        snapshot = null;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        if (!broken) {
            brokenReason = what + ": " + message;
        }
        broken = true;
        if (BROKEN_LOGGED.compareAndSet(false, true)) {
            LOGGER.warn("Shader fog hull light " + what + ": " + message + ". It stays off until the game restarts; "
                + "her hull keeps her shipyard's light.", t);
        }
    }

    // endregion

    // region status

    /**
     * One line for /vs sub-status: the switch, the pack, which subs are lit by the sea and at what level (and the
     * world's at her, and a new level waiting), why none is, the rebuilds asked for, and the cells and fixture faces
     * lowered. Whether it is in use is asked as things stand now (the switches and the pack), not as the last frame left
     * it, so the line a command prints right after switching it says what the switch did.
     */
    public static String describe() {
        final StringBuilder out = new StringBuilder();
        final boolean on = EurekaConfig.CLIENT.getShaderFogHullLight();
        out.append(on ? "on" : "off").append(", shaderpack ")
            .append(SubAirClient.shaderPackInUse() ? "active" : "not active");
        final long now = System.currentTimeMillis();
        final String off = broken ? null : offReason();
        int lit = 0;
        for (final Entry e : ENTRIES.values()) {
            if (e.applied != NONE) {
                lit++;
            }
        }
        if (broken) {
            out.append(" | BROKEN (").append(brokenReason).append("): off until the game restarts, her hull keeps "
                + "her shipyard's light");
        } else if (off != null) {
            out.append(" | not in use (").append(off).append(')');
            if (lit > 0 || snapshot != null) {
                // Switched off since the last frame: that frame's subs are still lit by the sea until the next one.
                out.append(": her meshes go back to her own light on the next frame");
            }
        } else if (now - frameMs > STATUS_FRESH_MS) {
            out.append(" | not in use (its frame hook has not run lately: no world drawn)");
        } else if (offReason != null) {
            // Switched on (or the pack, or shaderFog) since the last frame: nothing looked at yet.
            out.append(" | just switched on: the ships near are looked at on the next frame, a dived sub lit by the "
                + "sea once dived a second");
        } else {
            final StringBuilder subs = new StringBuilder();
            int registered = 0;
            for (final Entry e : ENTRIES.values()) {
                if (e.applied == NONE) {
                    continue;
                }
                registered++;
                if (subs.length() > 0) {
                    subs.append(", ");
                }
                subs.append(String.format(Locale.ROOT, "ship %d sky %d (world %d", e.id, e.applied, e.world));
                if (e.pending != NONE && e.pending != e.applied) {
                    subs.append(String.format(Locale.ROOT, ", %d waiting %.1f s", e.pending,
                        (now - e.pendingSince) / 1000.0));
                }
                subs.append(')');
            }
            if (registered > 0) {
                out.append(String.format(Locale.ROOT, " | %d dived sub%s lit by the sea: ", registered,
                    registered == 1 ? "" : "s")).append(subs);
            } else {
                out.append(String.format(Locale.ROOT, " | no dived sub near (%d ship%s near, %d being read, %d with "
                    + "sub air not dived", lookNear, lookNear == 1 ? "" : "s", lookReading, lookNotDived));
                if (lookDiving > 0) {
                    out.append(String.format(Locale.ROOT, ", %d diving: lit by the sea once dived a second",
                        lookDiving));
                }
                out.append(')');
            }
            if (notReached) {
                out.append(" | HOOK NOT REACHED: a sub registered for ").append(NOT_REACHED_MS / 1000)
                    .append(" s and no cell of hers ever lit by the sea (another mod may replace Sodium's "
                        + "LightDataAccess.compute, or her sections were not built again: those out of view wait until "
                        + "they are seen)");
            }
        }
        if (remeshes > 0) {
            out.append(String.format(Locale.ROOT, " | rebuilds asked %d, last %.1f s ago (%d sections)", remeshes,
                (now - lastRemeshMs) / 1000.0, lastRemeshSections));
        }
        out.append(String.format(Locale.ROOT, " | %d cell lights lowered, %d faces of fixtures between her dry air and "
            + "the sea (doors, trapdoors, slabs, stairs, panes)", CLAMPED.sum(), FACES.sum()));
        return out.toString();
    }

    // endregion
}
