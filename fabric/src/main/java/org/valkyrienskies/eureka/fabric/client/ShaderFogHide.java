package org.valkyrienskies.eureka.fabric.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.renderer.v1.render.BlockVertexConsumerProvider;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.mod.common.render.ShipTerrainMeshCache;

/**
 * (0.1.5) The shader fog's hold on the pack's glass: while {@link ShaderFogOverlay} draws a dived sub's glass itself
 * (the camera's own sub, or, for a swimmer, the dived sub near her seen from outside), her translucent blocks are left
 * out of what VS2 draws through the pack, so the pack never draws her glass at all and the glass in the frame is
 * Armada's alone. An overlay can not take the pack's glass back out of a finished frame: where it showed through the
 * redraw, the two renderings of the same pane met along whatever stood behind it (a kelp's outline across a window bar),
 * and the pack's sky and cloud reflections stayed on her floor glass.
 *
 * <p>Under a pack VS2 draws every ship's translucent blocks in one place, {@code
 * ShipTerrainMeshCache.flushDeferredTranslucentGpu}, once a frame just after the world's water: a list of sections, each
 * with its ship's id, handed to its {@code drawItems}. {@code MixinShipTerrainMeshCacheShaderFog} asks here on the way:
 * {@link #hold} gives back the list without her sections. Only that list changes. The method itself must run and VS2's
 * own queue must stay as it is, because VS2 gives the route up for the session after three frames of a queue left
 * undrawn. Her solid and cutout blocks, string, water sheets and every other ship are not in question. The pack's shadow
 * map needs nothing: ships' translucent blocks are never drawn into it.
 *
 * <p>Armed by the overlay's capture (the head of the main pass's translucent layer, before VS2's draw) only when the
 * redraw can stand in for everything of hers in that draw; disarmed at the frame's start and at the overlay's draw,
 * which asks whether her sections were in fact left out ({@link #takeSkipped}) and blends over the pack's glass as
 * before when they were not, and whether VS2's draw was reached at all ({@link #translucentSeen}), which tells her glass
 * out of view apart from a hook that is not reached.
 *
 * <p>(The route) That draw exists only while VS2's route for it is on. With it off (VS2's
 * {@code renderShipTranslucentViaShaderpack}, a pack its pipeline can not serve, a failure it sits out) her glass goes
 * out with the features, before the world's water and before the overlay's depth copy, which then takes her windows for
 * walls. {@link #routeOff} tells the overlay, which stands down for as long as that lasts.
 *
 * <p>(Redstone dust) 1.21.11 has moved dust to the translucent layer too, so VS2 bakes it into the same meshes as her
 * glass and it would be held back with it, then drawn by Armada over the finished frame, bright and without the pack's
 * shading. It has no part-clear pixels to need that layer. So under a pack a ship's dust is baked with her hull instead
 * ({@link #bakeLayers}), drawn by the pack whatever her glass does, as on 1.21.1, and {@link ShaderFogGlass} leaves it
 * out. From far off it thins out sooner than blended dust would, as cutout textures do.
 *
 * <p>VS2's list items are a private record of its class, so the ship's id is read through a method handle looked up from
 * the first item seen. A failure of the lookup or of a read turns the hold off until the game restarts, with one WARN;
 * the redraw then blends over the pack's glass. Render thread only.
 */
@Environment(EnvType.CLIENT)
public final class ShaderFogHide {

    private ShaderFogHide() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ShaderFogOverlay");

    // This frame: armed for her (her ship's id), whether sections of hers were left out, and whether VS2's draw of the
    // ships' translucent blocks was reached while armed (it comes every frame its route is on, so seen and nothing of
    // hers left out means her glass was out of view, not that the hook missed).
    private static boolean armed = false;
    private static long armedShip;
    private static boolean skipped = false;
    private static boolean translucentSeen = false;
    /** Draws her sections were left out of since the game started, for the status line. */
    private static long skippedCalls = 0L;

    // (The route) What VS2's draw last said of its route, under a pack.
    private static final int ROUTE_UNKNOWN = 0;
    private static final int ROUTE_ON = 1;
    private static final int ROUTE_OFF = 2;
    private static int route = ROUTE_UNKNOWN;
    /** (The route) Whether VS2's mesh cache was sitting out a failure when this frame began. */
    private static boolean cacheOut = false;
    /** (The route) This VS2 has no such mesh cache: it is not asked again. */
    private static boolean cacheMissing = false;

    // A failure of the read: off until the game restarts.
    private static boolean broken = false;
    private static String brokenReason = null;

    /** (Object)long: the ship's id of one of VS2's list items. Looked up from the first item's class. */
    private static MethodHandle shipIdOf = null;

    /** (Redstone dust) VS2's bake asks {@link #bakeLayers}: known from the first ship block it bakes. */
    private static boolean dustWithHull = false;

    /** Whether her glass can be held back at all: the hold has not failed. Whether VS2's route is on is asked apart. */
    static boolean available() {
        return !broken;
    }

    /** Why the hold is not available, for the status line; null when it is. */
    static String unavailableReason() {
        if (broken) {
            return "its hook in VS2's glass draw failed (" + brokenReason + "): off until the game restarts";
        }
        return null;
    }

    /** Armed for this frame: this ship's translucent sections are to be left out of VS2's draw. */
    static void arm(final long shipId) {
        if (!available()) {
            standDown();
            return;
        }
        armedShip = shipId;
        armed = true;
        skipped = false;
        translucentSeen = false;
    }

    /** The head of a frame (ShaderFogOverlay.frameBegins): disarmed until a capture arms it again. */
    static void frameBegins() {
        disarm();
        cacheOut = cacheDisabled();
    }

    /** Nothing is left out until armed again (the frame's start, the draw asking). */
    static void disarm() {
        armed = false;
        skipped = false;
        translucentSeen = false;
    }

    /** Nothing is left out until armed again: the overlay standing down, its glass let go, a failure. */
    static void standDown() {
        disarm();
    }

    /**
     * Whether, since this frame's arming, VS2's draw of the ships' translucent blocks was reached with its route on. It
     * comes every frame, with something to draw or not, so while armed this is true whenever the hook works. Armed, seen
     * and nothing of hers left out is her glass out of view that frame (or VS2 holding her back behind far terrain).
     * Armed and not seen is the hook not being reached. Ask it before {@link #takeSkipped}, which disarms and clears
     * it.
     */
    static boolean translucentSeen() {
        return translucentSeen;
    }

    /**
     * Whether sections of hers were left out this frame; disarms. The overlay's draw asks. It is set only while armed,
     * and only the frame's start, an arming or this clear it.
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

    /**
     * (The route) The head of VS2's draw of the ships' translucent blocks, every frame, armed or not: whether its route
     * after the world's water is on.
     */
    public static void routeSeen(final boolean on) {
        if (on) {
            route = ROUTE_ON;
            if (armed) {
                translucentSeen = true;
            }
        } else {
            // It is off without a pack as well, which says nothing of the route under one.
            route = SubAirClient.shaderPackInUse() ? ROUTE_OFF : ROUTE_UNKNOWN;
        }
    }

    /**
     * (The route) Whether it is known to be off: the last draw said so, or VS2's mesh cache sits out a failure, when it
     * draws every block early and its route flag is left as it was. Not known (another VS2, no frame under a pack yet)
     * counts as on: her glass is then blended over. The cache is asked now and as the frame began, since it counts its
     * last such frame off before it draws it.
     */
    static boolean routeOff() {
        return route == ROUTE_OFF || cacheOut || cacheDisabled();
    }

    private static boolean cacheDisabled() {
        if (cacheMissing) {
            return false;
        }
        try {
            return ShipTerrainMeshCache.INSTANCE.isDisabled();
        } catch (final LinkageError e) {
            cacheMissing = true;
            return false;
        }
    }

    /**
     * VS2's list of the ships' translucent sections on its way to its draw: without hers while armed, else as it is.
     * Cheapest first: unarmed (the usual case) is one field read. An empty list draws nothing.
     */
    public static List<?> hold(final List<?> items) {
        if (!armed || broken || items.isEmpty()) {
            return items;
        }
        try {
            if (shipIdOf == null) {
                shipIdOf = lookUp(items.get(0).getClass());
            }
            final List<Object> kept = new ArrayList<>(items.size());
            for (final Object item : items) {
                if ((long) shipIdOf.invokeExact(item) != armedShip) {
                    kept.add(item);
                }
            }
            if (kept.size() == items.size()) {
                return items;
            }
            skipped = true;
            skippedCalls++;
            return kept;
        } catch (final Throwable t) {
            fail(t);
            return items;
        }
    }

    /**
     * (Redstone dust) VS2's bake of one ship block, on its way to the block renderer with the buffers its quads go into,
     * a buffer a layer: under a pack, dust is given the cutout layer's for the translucent one's. Any other block gets
     * them as they came. VS2 bakes every ship again when a pack is switched on or off, so no old bake outlasts the
     * answer.
     */
    public static BlockVertexConsumerProvider bakeLayers(final BlockState state,
        final BlockVertexConsumerProvider layers) {
        dustWithHull = true;
        if (!state.is(Blocks.REDSTONE_WIRE) || !SubAirClient.shaderPackInUse()) {
            return layers;
        }
        return layer -> layers.getBuffer(layer == ChunkSectionLayer.TRANSLUCENT ? ChunkSectionLayer.CUTOUT : layer);
    }

    /** (Redstone dust) Whether a ship's dust is baked with her hull under a pack: false for a VS2 the hook misses. */
    static boolean dustWithHull() {
        return dustWithHull;
    }

    /** The item's own {@code shipId()}: a public method of a private record, so it takes a lookup inside the record. */
    private static MethodHandle lookUp(final Class<?> item) throws ReflectiveOperationException {
        return MethodHandles.privateLookupIn(item, MethodHandles.lookup())
            .findVirtual(item, "shipId", MethodType.methodType(long.class))
            .asType(MethodType.methodType(long.class, Object.class));
    }

    private static void fail(final Throwable t) {
        broken = true;
        armed = false;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        brokenReason = message;
        LOGGER.warn("Shader fog glass: the hook that keeps the pack from drawing a dived sub's glass failed (" + message
            + "). It stays off until the game restarts; the redraw blends over the pack's glass instead.", t);
    }
}
