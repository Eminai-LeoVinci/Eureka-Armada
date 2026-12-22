package org.valkyrienskies.eureka.fabric.client;

import java.lang.reflect.Method;
import java.util.Iterator;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.properties.ChunkClaim;

/**
 * (0.1.5) The shader fog's hold on the pack's glass: while {@link ShaderFogOverlay} draws a dived sub's glass itself
 * (the camera's own sub, or, for a swimmer, the dived sub near her seen from outside), Sodium's draw of her translucent
 * lists is skipped, so the pack never draws her glass at all and the glass in the frame is Armada's alone. An overlay can not take the pack's glass back out of a finished frame: where it showed
 * through the redraw, the two renderings of the same pane met along whatever stood behind it (a kelp's outline across a
 * window bar), and the pack's sky and cloud reflections stayed on her floor glass.
 *
 * <p>The hook is the head of Sodium's {@code DefaultChunkRenderer.render}
 * ({@code MixinDefaultChunkRendererShaderFog}), the one call that draws a set of render lists for one pass, the world's
 * and every ship's alike: VS2 draws each ship's lists for a pass with its own call at the layer's flush. A call is
 * skipped when it is armed for this frame, its pass is Sodium's TRANSLUCENT pass (by identity with
 * {@code DefaultTerrainRenderPasses.TRANSLUCENT}), and every region in its lists lies inside her shipyard chunk claim.
 * The world's lists never hold a region of her claim (VS2 keeps shipyard sections out of them), and another ship's lie
 * in another claim, so only her own call matches. The head is the safe point: the call binds its program and the pass's
 * state itself and unbinds them at its end, and nothing of it has run yet there. In Iris's shadow pass only by the
 * shadow hold below.
 *
 * <p>Armed by the overlay's capture (the head of the main pass's translucent layer, which comes before Sodium draws the
 * translucent lists) only when the redraw can stand in for everything of hers in that pass; disarmed at the frame's
 * start and at the overlay's draw, which asks whether her call was in fact skipped ({@link #takeSkipped}) and blends
 * over the pack's glass as before when it was not, and whether the hook saw a translucent call at all
 * ({@link #translucentSeen}), which tells her glass out of view apart from a hook that is not reached.
 *
 * <p>No Sodium class is named in code: the pass and the lists come in as plain objects and are read through
 * reflection looked up the first time the hook asks (so only with Sodium there). Verified against Sodium 0.6.13 with
 * javap: {@code ChunkRenderListIterable.iterator(boolean)} returns a {@code java.util.Iterator} of
 * {@code ChunkRenderList}, which {@code getRegion()} takes to its {@code RenderRegion}, whose {@code getChunkX()} and
 * {@code getChunkZ()} are chunk coordinates (region coordinates shifted by 3) and which spans {@code REGION_WIDTH} by
 * {@code REGION_LENGTH} (8 by 8) chunks. A claim is 256 by 256 chunks on a 256 grid, so a region is wholly in one claim
 * or wholly out; both corners are checked all the same. A failure of the lookup or of a read turns the hold off until
 * the game restarts, with one WARN; the redraw then blends over the pack's glass as before. Render thread only.
 *
 * <p>(The shadow hold) Iris draws the translucent lists a second time for the pack's shadow map, in its shadow pass,
 * which comes before the main pass's translucent layer in the same frame. A pack that lights its light shafts by the
 * translucent caster nearest the sun (Complementary: a flat bright glass colour, brighter than open light) then drew a
 * strong white shaft out of a deep sub's glass wherever the sea's surface above her was out of its shadow map, which
 * deep down and with the sun low is most of the time: her glass was the only light-shaft caster in the deep sea. So,
 * while the main pass keeps the pack from drawing her glass and she is dived (modes 1 and 3, never under the plane,
 * where her glass above the water casts its shadow as it should), her translucent call in the shadow pass is skipped
 * too. It goes by the frame before's arming (the shadow pass of this frame comes before this frame's arming): armed
 * in one frame, held out of the next frame's shadow pass, so it never outlasts the hide by more than that one frame.
 * Latched on arming, not on a skip, so her glass out of view in the main pass (its shaft can be in view when her glass
 * is not) still stays out of the shadow map. Her opaque blocks always cast their shadows (TRANSLUCENT pass only); the
 * same claim test as the main pass's, so only her own call matches. What goes with it while the hold is on: the
 * shadows and coloured light her glass and stained glass cast in the pack. Nothing of the main pass's accounting
 * (armed, skipped, translucentSeen) is touched by the shadow pass.
 */
@Environment(EnvType.CLIENT)
public final class ShaderFogHide {

    private ShaderFogHide() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ShaderFogOverlay");

    private static final boolean SODIUM_LOADED = FabricLoader.getInstance().isModLoaded("sodium");

    // This frame: armed for her claim (chunk coordinates, inclusive), whether her translucent call was skipped, and
    // whether the hook saw any main-pass translucent call at all while armed (the world's comes every frame, so one
    // seen and hers not skipped means her glass was out of view, not that the hook missed).
    private static boolean armed = false;
    private static int claimX0;
    private static int claimX1;
    private static int claimZ0;
    private static int claimZ1;
    private static boolean skipped = false;
    private static boolean translucentSeen = false;
    /** Calls skipped since the game started, for the status line. */
    private static long skippedCalls = 0L;

    // (The shadow hold) Frames begun (frameBegins), and the latch the main pass's arming leaves for the next frame's
    // shadow pass: whether it is on, the claim (chunk coordinates, inclusive) and the frame it was armed in. Shadow-
    // pass calls skipped since the game started, when the last one was, and the log's once-only line.
    private static long frame = 0L;
    private static boolean shadowLatched = false;
    private static long shadowFrame = -1L;
    private static int shadowX0;
    private static int shadowX1;
    private static int shadowZ0;
    private static int shadowZ1;
    private static long shadowSkippedCalls = 0L;
    private static long shadowLastMs = 0L;
    private static boolean shadowLogged = false;

    // A failure of the reflection: off until the game restarts.
    private static boolean broken = false;
    private static String brokenReason = null;

    // Sodium, by reflection: looked up the first time the hook asks.
    private static boolean lookedUp = false;
    private static Object translucentPass = null;
    private static Method iterator = null;
    private static Method getRegion = null;
    private static Method getChunkX = null;
    private static Method getChunkZ = null;
    private static int regionWidth = 0;
    private static int regionLength = 0;

    /** Whether her translucent call can be skipped at all: Sodium is loaded and the hold has not failed. */
    static boolean available() {
        return SODIUM_LOADED && !broken;
    }

    /** Why the hold is not available, for the status line; null when it is. */
    static String unavailableReason() {
        if (!SODIUM_LOADED) {
            return "Sodium is not loaded";
        }
        if (broken) {
            return "its Sodium hook failed (" + brokenReason + "): off until the game restarts";
        }
        return null;
    }

    /**
     * Armed for this frame's main pass: her translucent call, in the chunks of this claim, is to be skipped. With
     * {@code holdShadow} (she is dived: modes 1 and 3) her call in the next frame's shadow pass is latched to be
     * skipped too; without it (under the plane) the latch is let go.
     */
    static void arm(final ChunkClaim claim, final boolean holdShadow) {
        if (!available() || claim == null) {
            standDown();
            return;
        }
        claimX0 = claim.getXStart();
        claimX1 = claim.getXEnd();
        claimZ0 = claim.getZStart();
        claimZ1 = claim.getZEnd();
        armed = true;
        skipped = false;
        translucentSeen = false;
        if (holdShadow) {
            shadowX0 = claimX0;
            shadowX1 = claimX1;
            shadowZ0 = claimZ0;
            shadowZ1 = claimZ1;
            shadowFrame = frame;
            shadowLatched = true;
        } else {
            shadowLatched = false;
        }
    }

    /**
     * The head of a frame (ShaderFogOverlay.frameBegins, before Iris's shadow pass): one more frame, and the main pass
     * disarmed until a capture arms it again. The shadow latch stays: this frame's shadow pass goes by the last one's.
     */
    static void frameBegins() {
        frame++;
        disarm();
    }

    /** Nothing is skipped in the main pass until armed again (the frame's start, the draw asking). The latch stays. */
    static void disarm() {
        armed = false;
        skipped = false;
        translucentSeen = false;
    }

    /**
     * Nothing is skipped at all until armed again, in the main pass or the shadow pass: the overlay standing down, its
     * glass let go, a failure.
     */
    static void standDown() {
        disarm();
        shadowLatched = false;
    }

    /**
     * Whether, since this frame's arming, the hook saw a main-pass call for Sodium's translucent pass at all. Sodium
     * draws the world's translucent lists with one such call every frame, empty or not, so while armed this is true
     * whenever the hook works: armed, seen, and her call not skipped is her glass out of view that frame (VS2 made no
     * translucent call for her, or one with no regions); armed and not seen is the hook not being reached. Ask it
     * before {@link #takeSkipped}, which disarms and clears it.
     */
    static boolean translucentSeen() {
        return translucentSeen;
    }

    /**
     * Whether her translucent call was skipped this frame; disarms. The overlay's draw asks. It is set only while armed,
     * and only the frame's start, an arming or this clear it, so a failure later in the same frame (another ship's call
     * after hers) still answers true: her call was skipped, and the frame holds none of the pack's glass of hers.
     */
    static boolean takeSkipped() {
        final boolean was = skipped;
        disarm();
        return was;
    }

    static boolean armed() {
        return armed;
    }

    static long skippedCalls() {
        return skippedCalls;
    }

    /** (The shadow hold) Shadow-pass calls skipped since the game started, for the status line. */
    static long shadowSkippedCalls() {
        return shadowSkippedCalls;
    }

    /** (The shadow hold) Whether a shadow-pass call of hers was skipped within the last {@code ms} milliseconds. */
    static boolean shadowHeldWithin(final long ms) {
        return shadowSkippedCalls > 0 && System.currentTimeMillis() - shadowLastMs <= ms;
    }

    /**
     * The head of Sodium's {@code DefaultChunkRenderer.render}, with its pass and its render lists: true when this call
     * is to be skipped. Cheapest first: unarmed and unlatched (the usual case) is two field reads, and the world's
     * call, which holds no region of her claim, stops at its first region. In Iris's shadow pass only the latch from
     * the frame before counts (the shadow hold), and nothing of the main pass's is touched.
     */
    public static boolean skips(final Object pass, final Object lists) {
        if ((!armed && !shadowLatched) || pass == null || lists == null) {
            return false;
        }
        try {
            if (!lookUp() || pass != translucentPass) {
                return false;
            }
            if (SubAirClient.renderingShadowPass()) {
                // (The shadow hold) The shadow pass comes before this frame's arming: the frame before's latch.
                if (!shadowLatched || shadowFrame != frame - 1
                    || !allIn(lists, shadowX0, shadowX1, shadowZ0, shadowZ1)) {
                    return false;
                }
                shadowSkippedCalls++;
                shadowLastMs = System.currentTimeMillis();
                if (!shadowLogged) {
                    shadowLogged = true;
                    LOGGER.info("Shader fog glass: a dived sub's glass is kept out of the pack's shadow map too while "
                        + "the pack is kept from drawing it, so it casts no light shaft of its own (nor its glass "
                        + "shadows) meanwhile; her hull casts its shadows as before");
                }
                return true;
            }
            if (!armed) {
                return false;
            }
            translucentSeen = true;
            if (!allIn(lists, claimX0, claimX1, claimZ0, claimZ1)) {
                return false;
            }
            skipped = true;
            skippedCalls++;
            return true;
        } catch (final Throwable t) {
            fail(t);
            return false;
        }
    }

    /**
     * Whether a call's render lists hold at least one region and every one of them lies wholly inside the claim
     * (chunk coordinates, inclusive).
     */
    private static boolean allIn(final Object lists, final int x0, final int x1, final int z0, final int z1)
        throws ReflectiveOperationException {
        final Iterator<?> each = (Iterator<?>) iterator.invoke(lists, Boolean.FALSE);
        int regions = 0;
        while (each.hasNext()) {
            final Object list = each.next();
            if (list == null) {
                return false;
            }
            final Object region = getRegion.invoke(list);
            if (region == null) {
                return false;
            }
            final int chunkX = (Integer) getChunkX.invoke(region);
            final int chunkZ = (Integer) getChunkZ.invoke(region);
            if (chunkX < x0 || chunkX + regionWidth - 1 > x1 || chunkZ < z0 || chunkZ + regionLength - 1 > z1) {
                return false;
            }
            regions++;
        }
        return regions > 0;
    }

    /** Sodium's pass and readers, looked up once; false (and the hold off) when this Sodium does not have them. */
    private static boolean lookUp() throws ReflectiveOperationException {
        if (lookedUp) {
            return translucentPass != null;
        }
        lookedUp = true;
        final Class<?> passes = Class.forName(
            "net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses");
        final Class<?> iterable = Class.forName(
            "net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable");
        final Class<?> list = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList");
        final Class<?> region = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion");
        iterator = iterable.getMethod("iterator", boolean.class);
        getRegion = list.getMethod("getRegion");
        getChunkX = region.getMethod("getChunkX");
        getChunkZ = region.getMethod("getChunkZ");
        regionWidth = region.getField("REGION_WIDTH").getInt(null);
        regionLength = region.getField("REGION_LENGTH").getInt(null);
        if (regionWidth <= 0 || regionLength <= 0) {
            throw new IllegalStateException("RenderRegion is " + regionWidth + " by " + regionLength + " chunks");
        }
        // Last: the hook skips nothing until every reader above is there.
        translucentPass = passes.getField("TRANSLUCENT").get(null);
        return translucentPass != null;
    }

    private static void fail(final Throwable t) {
        broken = true;
        // Nothing more is skipped, but what was skipped this frame stays told (takeSkipped): her call may already have
        // been skipped before this one threw. The shadow hold goes with it.
        armed = false;
        shadowLatched = false;
        translucentPass = null;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        brokenReason = message;
        LOGGER.warn("Shader fog glass: the hook that keeps the pack from drawing a dived sub's glass failed (" + message
            + "). It stays off until the game restarts; the redraw blends over the pack's glass instead.", t);
    }
}
