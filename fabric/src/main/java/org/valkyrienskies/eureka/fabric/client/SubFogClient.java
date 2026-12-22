package org.valkyrienskies.eureka.fabric.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBdc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.core.api.ships.LoadedShip;
import org.valkyrienskies.core.api.ships.properties.ShipTransform;
import org.valkyrienskies.eureka.EurekaBlocks;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.armada.SubAir;
import org.valkyrienskies.eureka.armada.SubFogSphere;
import org.valkyrienskies.eureka.ship.ShipInfluence;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider;
import org.valkyrienskies.mod.mixinducks.client.world.ClientChunkCacheDuck;

/**
 * (N41) The client half of a submarine's clarity sphere (the model and the fit are {@link SubFogSphere}'s): whose
 * sphere the camera is under this frame, where its centre is, and the fog start and end it comes to. Vanilla
 * rendering only -- under a shaderpack the fog hooks keep the plain start and end, from inside the pocket, as before.
 *
 * <p>The sphere is that of the submarine whose sub air holds the camera; failing that, of the one whose sub air
 * holds the player, eye or feet (a third-person camera swung out into the sea), or of the one she sits on (a seat,
 * the wheel) if that one has sub air. With none of those -- a swimmer, however near a sub -- the sea stays vanilla's.
 *
 * <p>Each such submarine's sub air is read here, a slice of her block box per call, like the pocket occluder's read
 * but apart from it (that one stands down with its own switch and under Fabulous): the mean of its cells' centres is
 * the sphere's centre, in her shipyard, and the farthest of them from it is her interior's reach. A read is redone
 * every 3 s, so a pocket grown or flooded moves the centre within that; the centre is carried into the world by her
 * RENDER pose at every call, so it moves with her hull exactly.
 *
 * <p>(N45/N46) It also finds and measures the ship the player is aboard ({@link #aboard}) for the hull fog and the
 * sub surface fog: a boat's hull air is read the same way, in reads of its own. {@link HullFogClient} draws those
 * fogs with the camera in air; a camera in the sea while the player is aboard gets her sphere here, by her radius.
 */
@Environment(EnvType.CLIENT)
public final class SubFogClient {

    private SubFogClient() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("SubFogClient");

    /** Blocks read per call: a 50 x 20 x 15 hull is read in two frames. */
    private static final int READ_BUDGET = 16_384;
    /** How often a ship's sub air is read again. */
    private static final long READ_INTERVAL_MS = 3_000L;
    /** The same for a ship that had none (a boat's seat, a sub whose air is switched off). */
    private static final long EMPTY_READ_INTERVAL_MS = 10_000L;
    // (N41 review) How soon a read that found no dry sub air is redone while the camera, eye or feet stands in hers:
    // it is stale.
    private static final long STALE_EMPTY_RETRY_MS = 1_000L;
    /** A retry after her block box was missing, or a chunk under it had not arrived. */
    private static final long RETRY_MS = 250L;
    /** The longest a read waits for her chunks: a corner chunk the server never sends must not hold it up. */
    private static final long CHUNK_WAIT_MAX_MS = 5_000L;
    /** Cells kept for the interior's reach; past this the box around them stands in (a bound, a little long). */
    private static final int MAX_CELLS = 524_288;
    /** A ship's read is dropped after this long unused. */
    private static final long FORGET_MS = 30_000L;
    /** (N41 round 3) 1.21.11's fog shader fades linearly from start to end: the shape SubFogSphere.fit fits. */
    private static final boolean SMOOTHSTEP_FOG = false;

    private static final String NOTE_UNREAD = "the plain start/end: her sub air is still being read";
    private static final String NOTE_NO_SHIP = "the plain start/end: no ship's sub air found at the camera";
    private static final String NOTE_EMPTY = "the plain start/end: no dry sub air found in her";
    // (N45/N46) A camera in the sea while the player is aboard a ship whose sub fog does not apply: her own radius.
    private static final String NOTE_HULL_FOG = "the hull fog's radius: the camera is in the sea while aboard her";
    private static final String NOTE_SURFACE_FOG =
        "the sub surface fog's radius: the camera is in the sea while aboard her";
    // (N41 round 3) What brought the end in short of the sphere's own, for the status line: nothing, the render
    // distance (an LOD mod wiped the fog and would draw its terrain bare past it, unless Armada's hook fogs that
    // terrain: N41 round 6), or Voxy's LOD fog reach.
    private static final int CUT_NONE = 0;
    private static final int CUT_RENDER_DISTANCE = 1;
    private static final int CUT_VOXY_REACH = 2;
    /** A cut is told only when it took a block or more off: the two whole numbers the note prints differ then. */
    private static final double CUT_MIN = 1.0;
    /** Voxy pushes vanilla's render-distance fog out to 1e9 blocks every frame its renderer is up. */
    private static final float VOXY_PUSHED_OUT = 1.0E8F;
    /** (N41 round 6) Sphere set-ups in a row that drove Voxy's LOD fog with no proof back before that is logged. */
    private static final int LOD_FOG_PATIENCE = 600;
    private static final String NOTE_INTERIOR = "end at or past the render distance: her interior reaches within a "
        + "block and a half of it, or past it, and is never fogged";
    // (N41 round 6) What lifts a cut once Armada has fogged Voxy's distant terrain itself: a fresh proof that it does.
    private static final String NEXT_FRAME_LIFT = "the cut lifts once Voxy's distant terrain takes this fog again";

    private static final Long2ObjectOpenHashMap<Census> CENSUS = new Long2ObjectOpenHashMap<>();
    /** (N45) The same reads of a boat's dry hull air: a map of its own, as a ship's id names one read in each. */
    private static final Long2ObjectOpenHashMap<Census> HULL_CENSUS = new Long2ObjectOpenHashMap<>();
    private static WeakReference<ClientLevel> censusLevel = new WeakReference<>(null);
    private static long lastSweepMs = 0L;

    /**
     * This fog set-up's numbers, from the hook that worked them out to the one after it (see {@link #take()}): start,
     * end, and the floor under the start (her interior's, from inside her pocket; 0 elsewhere).
     */
    private static float[] pending = null;

    // Scratch for subAirShipAt: fog is set up on the render thread alone.
    private static final Vector3d SCAN_LOCAL = new Vector3d();
    private static final BlockPos.MutableBlockPos SCAN_CURSOR = new BlockPos.MutableBlockPos();

    // What the last fog set-up came to, for /vs sub-status.
    private static long statusMs = 0L;
    private static long statusShip = -1L;
    private static double statusRadius = 0.0;
    private static double statusCamera = 0.0;
    private static double statusInterior = 0.0;
    private static double statusStart = 0.0;
    private static double statusEnd = 0.0;
    private static double statusFloor = 0.0;
    private static String statusNote = null;
    private static int statusCut = CUT_NONE;
    private static double statusUncut = 0.0;
    // (N41 round 4) The cap's edge in that set-up (the render distance, or Voxy's reach; infinity for none), for the
    // status line's end.
    private static double statusEdge = Double.POSITIVE_INFINITY;
    // (N41 round 6) Voxy's distant terrain was fogged by that set-up's fog, which stood whole for it, and drawn: the
    // end reached the render distance, where Voxy's gate lets its blit run.
    private static boolean statusLods = false;
    // (N41 review) Bumped by every /vs vanilla-sub-fog change; the status keeps the count its frame was set up under,
    // so the line never passes a frame set up under the old settings off as the new ones'.
    private static int settingsSeq = 0;
    private static int statusSeq = 0;

    /**
     * The water fog's start and end for this fog set-up, or null to leave vanilla's. Called by the water-fog hooks
     * with the fog type WATER and no shaderpack active. [cameraInPocket] is the fog renderer's own answer (the camera
     * in a submarine's sub air with the sea around it). [maxEnd] caps the end: the render distance less a block where
     * nothing past it is drawn with this fog, infinity where something is. [advanceRead] moves a census read under
     * way on by a slice: true at one fog set-up a frame only (1.21.1 sets the fog up twice, sky and terrain).
     */
    public static float[] waterFog(final boolean cameraInPocket, final float maxEnd, final boolean advanceRead) {
        pending = null;
        if (!EurekaConfig.CLIENT.getSubmarineExteriorFog()) {
            // (N45/N46) The sub fog's switch is not the aboard fogs': each of those has its own.
            return aboardWaterFog(maxEnd, advanceRead, Long.MIN_VALUE, true);
        }
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.gameRenderer == null) {
            return null;
        }
        final Vec3 cam = ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        if (cam == null) {
            return null;
        }
        final long now = System.currentTimeMillis();
        sweep(level, now);
        final double plainStart = EurekaConfig.CLIENT.getSubmarineFogStart();
        final double plainEnd = EurekaConfig.CLIENT.getSubmarineFogEnd();
        LoadedShip ship = subAirShipAt(level, cam);
        final boolean inPocket = cameraInPocket && ship != null;
        if (ship == null && mc.player != null) {
            ship = subAirShipAt(level, mc.player.getEyePosition());
            if (ship == null) {
                ship = subAirShipAt(level, mc.player.position());
            }
        }
        // (N41 round 3) Camera, eye or feet in her dry sub air: the proof that a read of her that found none is stale.
        // A seat is no such proof.
        final boolean inHerAir = ship != null;
        if (ship == null && mc.player != null) {
            ship = VSGameUtilsKt.getShipMountedTo(mc.player);
        }
        final Census census = ship == null ? null : census(level, ship, now, advanceRead, inHerAir);
        if (census == null || census.cells == 0) {
            // No submarine of hers about (a swimmer, a seat on a boat): vanilla's sea. From inside a pocket whose sub
            // air has not been read yet -- her first frames in view -- the plain start and end.
            if (!cameraInPocket) {
                // (N45/N46) No sub's sphere: the ship the player is aboard may fog the sea by her own radius. Her
                // sub air was read a slice already if she is the ship just asked about.
                return aboardWaterFog(maxEnd, advanceRead, ship == null ? Long.MIN_VALUE : ship.getId(), false);
            }
            final double[] plain =
                SubFogSphere.fit(0.0, 0.0, 0.0, 0, 100.0, 100.0, plainStart, plainEnd, false, maxEnd, SMOOTHSTEP_FOG);
            final String note = ship == null ? NOTE_NO_SHIP : census == null ? NOTE_UNREAD : NOTE_EMPTY;
            return keep(plain, 0.0, ship == null ? -1L : ship.getId(), 0.0, 0.0, 0.0, maxEnd, note);
        }
        final ShipTransform xform = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
        final Vector3d centre =
            xform.getShipToWorld().transformPosition(census.cx, census.cy, census.cz, new Vector3d());
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        final double hull = hullReach(ship, census) * scale;
        final double interior = census.reach * scale;
        final double camera = centre.distance(cam.x, cam.y, cam.z);
        final int chunks = EurekaConfig.CLIENT.getSubmarineFogClarityChunks();
        final double[] fog = SubFogSphere.fit(camera, hull, interior, chunks,
            EurekaConfig.CLIENT.getSubmarineFogCenterStrength(), EurekaConfig.CLIENT.getSubmarineFogEdgeStrength(),
            plainStart, plainEnd, inPocket, maxEnd, SMOOTHSTEP_FOG);
        return keep(fog, inPocket ? camera + interior : 0.0, ship.getId(),
            chunks > 0 ? SubFogSphere.radius(hull, chunks) : 0.0, camera, interior, maxEnd, null);
    }

    /**
     * (N45/N46) The water fog of a camera in the sea while the player is aboard a ship whose sub fog does not apply
     * (a third-person camera dipped over the side): the hull fog's sphere for a boat, the sub surface fog's for a
     * submarine, each behind its own switch. Null leaves vanilla's sea, as before. [advanced] is the ship whose sub
     * air waterFog has just read a slice of (MIN_VALUE for none), so that read is not moved on twice in a frame.
     * [subFogOff]: the sub fog is switched off. A player in a submarine's sub air or at her seat is then still hers,
     * and keeps vanilla's sea, as before: the sub surface fog is for a sub whose sub fog does not apply.
     */
    private static float[] aboardWaterFog(final float maxEnd, final boolean advanceRead, final long advanced,
        final boolean subFogOff) {
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.gameRenderer == null) {
            return null;
        }
        final Vec3 cam = ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        if (cam == null) {
            return null;
        }
        final long now = System.currentTimeMillis();
        sweep(level, now);
        final Aboard aboard = aboard(mc, level, now, advanceRead, advanced);
        if (aboard.flavour == ABOARD_NONE || !aboardOn(aboard.flavour)) {
            return null;
        }
        if (subFogOff && aboard.flavour == ABOARD_SUB && mc.player != null) {
            final long id = aboard.ship.getId();
            final LoadedShip air = subAirShipAt(level, mc.player.getEyePosition());
            final LoadedShip feet = air != null ? air : subAirShipAt(level, mc.player.position());
            final LoadedShip seat = VSGameUtilsKt.getShipMountedTo(mc.player);
            if ((feet != null && feet.getId() == id) || (seat != null && seat.getId() == id)) {
                return null;
            }
        }
        final double camera = aboard.centre.distance(cam.x, cam.y, cam.z);
        final int chunks = aboardChunks(aboard.flavour);
        // The camera is out in the sea, not in her: nothing holds the start past her interior.
        final double[] fog = aboardFit(aboard, camera, false, maxEnd);
        aboardWaterMs = now;
        aboardWaterFlavour = aboard.flavour;
        return keep(fog, 0.0, aboard.ship.getId(), chunks > 0 ? SubFogSphere.radius(aboard.hull, chunks) : 0.0,
            camera, aboard.interior, maxEnd, aboard.flavour == ABOARD_HULL ? NOTE_HULL_FOG : NOTE_SURFACE_FOG);
    }

    /** This fog set-up's numbers, once: the hook that worked them out hands them to the one after it. */
    public static float[] take() {
        final float[] out = pending;
        pending = null;
        return out;
    }

    /**
     * After every other hook on the fog data, right before it is uploaded (MixinFogRendererSubFogSphere). Voxy, with
     * its "environmental fog" option off, sets the environmental fog out to 1e8 blocks there whenever it ends 10 or
     * more out, so that its distant terrain is drawn with no fog at all -- which took the sphere (and every
     * swimmer's water fog) with it, LODs bare to the horizon. The sphere goes back. (N43) So does a swimmer's water
     * fog ({@link #swimmerAfterLods}).
     *
     * <p>(N41 round 6) Where Voxy fogged its distant terrain by the sphere, unheld, in the frame just drawn
     * (MixinVoxyPipelineSubFog; its proof is {@link #voxyLodFogRan}), the sphere stands whole: the world and every LOD
     * fade out by the same fog, past the render distance and Voxy's reach alike, and the clouds with them. The sky
     * alone keeps the end held as below: its discs are drawn at made-up distances, 512 blocks at most, so a far end
     * would leave them bare -- the open sky through the water, black below the horizon wherever neither the world
     * nor Voxy draws. A sphere's first frame has no proof yet and is held as below, Voxy's pipeline proving itself in
     * it all the same; so is every frame in which Voxy draws its terrain and that proof is missing (a Voxy version
     * Armada does not know). Without Voxy, or with its rendering off, nothing here changes the fog, as before.
     *
     * <p>Held, its end stands a block inside the render distance: Voxy leaves its terrain out whenever that fog ends
     * short of the render distance, so nothing past the sphere's fog shows bare, and the world drawn inside the
     * render distance fades out before its edge.
     *
     * <p>(N41 round 3) With the option on, Voxy keeps this fog and fogs its own terrain by it, but only out to its
     * reach ({@link #voxyReach}): every LOD past that is drawn as fogged as one at the reach, so a sphere ending
     * farther out left the far LODs, past her sphere, half seen. The end is held a block inside the reach then,
     * which fogs every LOD past it in full. Her interior is never fogged all the same ({@link SubFogSphere#limit}):
     * near the cap it holds the end just short of the render distance or the reach, and only where it comes within a
     * block and a half of them does the end reach them, Voxy's terrain showing past them then.
     */
    public static void afterLods(final FogData data, final float renderDistance) {
        // (N41 round 6) The proof: Voxy fogged its distant terrain by the sphere, unheld, since the last set-up.
        final boolean proven = lodFogFrame == fogFrame;
        // (N43) Armada's hook on Voxy's blit gate ran in the frame just drawn.
        final boolean gateLive = lodGateFrame == fogFrame;
        fogFrame++;
        lodGateShut = false;
        final boolean swimmer = swimParked;
        swimParked = false;
        // [start, end, floor] as keep() handed them on (not fit()'s [start, end, uncut end]).
        final float[] kept = take();
        // Voxy's own hook at this spot pushes the render-distance fog out to 1e9 in every frame it draws its terrain.
        lodFogDriven = kept != null && data.renderDistanceEnd >= VOXY_PUSHED_OUT;
        if (kept == null) {
            if (swimmer) {
                swimmerAfterLods(data, renderDistance, gateLive);
            }
            return;
        }
        // Every LOD is fogged by this fog, as the world is: the sphere stands whole, the sky's end alone held (below).
        final boolean whole = lodFogDriven && proven;
        if (whole) {
            // Voxy skips its blit while the end is short of GameRenderer's render distance, the same float as
            // renderDistance: the status names its terrain only where it is drawn.
            statusLods = kept[1] >= renderDistance;
            lodFogUnproven = 0;
        } else if (lodFogDriven && lodFogUnproven < LOD_FOG_PATIENCE && voxyFogSwitch() == 0
            && ++lodFogUnproven == LOD_FOG_PATIENCE) {
            // Counted with Voxy's own fog option off only: with it on, a sphere inside Voxy's reach is not cut.
            LOGGER.warn("Voxy draws its distant terrain, but Armada's hook into Voxy's fog has not answered in {} "
                + "frames in a row (a Voxy version it does not know?); the sub fog stays cut as before",
                LOD_FOG_PATIENCE);
        }
        final double cap;
        final int cut;
        if (data.environmentalStart != kept[0] || data.environmentalEnd != kept[1]) {
            cap = renderDistance - 1.0;
            cut = CUT_RENDER_DISTANCE;
        } else if (data.renderDistanceEnd >= VOXY_PUSHED_OUT && voxyFogsItsTerrain()) {
            cap = voxyReach(renderDistance) - 1.0;
            cut = CUT_VOXY_REACH;
        } else {
            return;
        }
        final double[] held = SubFogSphere.limit(kept[0], kept[1], cap, kept[2]);
        if (whole) {
            // (N41 round 6) The whole sphere for the world, the LODs and the clouds; the sky's end as held before.
            data.environmentalStart = kept[0];
            data.environmentalEnd = kept[1];
            if (!(cut == CUT_VOXY_REACH && held[1] >= kept[1])) {
                data.skyEnd = (float) held[1];
            }
            data.cloudEnd = kept[1];
            return;
        }
        // (N41 round 4) The cap's edge: the render distance, or Voxy's reach. The end drawn (a float) reaches it only
        // where her interior comes within a block and a half of it (SubFogSphere.limit).
        final double edge = cap + 1.0;
        statusEdge = edge;
        if (cut == CUT_VOXY_REACH && held[1] >= kept[1]) {
            // Inside Voxy's reach already, so it fogs every LOD past the end in full; or her interior holds it out.
            if (kept[1] >= edge) {
                statusNote = NOTE_INTERIOR;
            }
            return;
        }
        data.environmentalStart = (float) held[0];
        data.environmentalEnd = (float) held[1];
        data.skyEnd = (float) held[1];
        data.cloudEnd = (float) held[1];
        statusStart = held[0];
        statusEnd = held[1];
        if (data.environmentalEnd >= edge) {
            statusNote = NOTE_INTERIOR;
        } else if (kept[1] - held[1] >= CUT_MIN) {
            // Only where the end was brought in by a block or more: a small sphere ends inside the cap anyway, and the
            // note's two whole numbers differ then.
            statusCut = cut;
            statusUncut = kept[1];
        }
    }

    /**
     * (N41 round 3) How far out, in blocks, Voxy 0.2.16 fogs its distant terrain by the environmental fog: its
     * NormalRenderPipeline.finish holds that fog at its value at max(render distance, 20 chunks) * sqrt(3), in these
     * same float sums. [renderDistance] is the setupFog render distance times 16 -- what GameRenderer's
     * getRenderDistance(), Voxy's reading, holds this frame too (both are Options.getEffectiveRenderDistance()).
     */
    private static float voxyReach(final float renderDistance) {
        return Math.max(renderDistance, 320.0F) * (float) Math.sqrt(3.0);
    }

    // region Voxy

    private static boolean voxyResolved = false;
    private static Field voxyConfig = null;
    private static Field voxyFog = null;
    private static Method voxyRendering = null;
    private static Method voxyRenderer = null;
    // (N41 round 6) Voxy's section render distance, for how far out it draws its terrain; null if it has none.
    private static Field voxyDistance = null;

    /**
     * (N41 round 3) True when Voxy draws its distant terrain this frame and fogs it by the environmental fog:
     * rendering on, a renderer up, and its "Enable environmental fog" option (useEnvironmentalFog) on. Voxy reads
     * that option into its render pipeline when it builds it, and its menu rebuilds the pipeline whenever the option
     * changes, so the two agree (its config file is read at start-up alone). Read reflectively (Voxy is not a
     * dependency); false without Voxy, and for good, logged once, if its fields have moved.
     */
    private static boolean voxyFogsItsTerrain() {
        return voxyFogSwitch() == 1 && voxyDrawsItsTerrain();
    }

    /** (N41 round 3) Voxy's rendering on and a renderer up; after {@link #voxyFogSwitch}, which finds its fields. */
    private static boolean voxyDrawsItsTerrain() {
        if (voxyConfig == null) {
            return false;
        }
        try {
            final Object config = voxyConfig.get(null);
            return config != null && (Boolean) voxyRendering.invoke(config) && voxyRenderer.invoke(null) != null;
        } catch (final Throwable t) {
            LOGGER.warn("Voxy's renderer could not be read; the sub fog is not held at Voxy's LOD fog reach", t);
            voxyConfig = null;
            return false;
        }
    }

    /** Voxy's "Enable environmental fog" option: 1 on, 0 off, -1 without Voxy (or when it cannot be read). */
    private static int voxyFogSwitch() {
        if (!voxyResolved) {
            voxyResolved = true;
            if (FabricLoader.getInstance().isModLoaded("voxy")) {
                try {
                    final Class<?> config = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
                    voxyConfig = config.getField("CONFIG");
                    voxyFog = config.getField("useEnvironmentalFog");
                    voxyRendering = config.getMethod("isRenderingEnabled");
                    voxyRenderer = Class.forName("me.cortex.voxy.client.core.IGetVoxyRenderSystem")
                        .getMethod("getNullable");
                    voxyDistance = optionalField(config, "sectionRenderDistance");
                } catch (final Throwable t) {
                    LOGGER.warn("Voxy is installed but its fog switch could not be read; the sub fog is not held at "
                        + "Voxy's LOD fog reach", t);
                    voxyConfig = null;
                }
            }
        }
        if (voxyConfig == null) {
            return -1;
        }
        try {
            final Object config = voxyConfig.get(null);
            return config == null ? -1 : voxyFog.getBoolean(config) ? 1 : 0;
        } catch (final Throwable t) {
            LOGGER.warn("Voxy's fog switch could not be read; the sub fog is not held at Voxy's LOD fog reach", t);
            voxyConfig = null;
            return -1;
        }
    }

    // endregion

    // region Voxy LOD fog (N41 round 6)

    // MixinVoxyPipelineSubFog fogs Voxy's distant terrain by the sphere; here is when it may, and the proof it did.
    /** Fog set-ups so far: 1.21.11 sets the fog up once a frame, and afterLods counts them. */
    private static long fogFrame = 0L;
    /** This frame's fog is the sphere's and Voxy's own fog hook ran (its 1e9): Voxy's LODs take the sphere's fog. */
    private static boolean lodFogDriven = false;
    /** The set-up in whose frame Voxy last fogged its distant terrain by the sphere, unheld; MIN_VALUE for never. */
    private static long lodFogFrame = Long.MIN_VALUE;
    /** Sphere set-ups in a row that drove Voxy's LOD fog with no proof back, counted up to the one warning. */
    private static int lodFogUnproven = 0;

    /**
     * True while this frame's fog is the sphere's and Voxy draws its distant terrain: MixinVoxyPipelineSubFog then
     * fogs that terrain by it (with Voxy's own fog option off too) and lifts Voxy's reach.
     */
    public static boolean voxyLodFogDriven() {
        return lodFogDriven;
    }

    /** From MixinVoxyPipelineSubFog: Voxy has fogged its distant terrain by the sphere's fog, unheld, this frame. */
    public static void voxyLodFogRan() {
        if (!lodFogDriven) {
            return;
        }
        if (lodFogFrame == Long.MIN_VALUE) {
            LOGGER.info("Voxy fogs its distant terrain by the sub fog sphere");
        }
        lodFogFrame = fogFrame;
    }

    // endregion

    // region Swimmers under Voxy (N43)

    /** How Voxy's distant terrain was left out of a swimmer's last frame, for the status line. */
    private static final int SWIM_VOXY_GATE = 1;
    private static final int SWIM_ARMADA_GATE = 2;
    private static final int SWIM_HELD = 3;
    /** A swimmer's set-up waits for afterLods: vanilla's water fog, parked by the water-fog hook. */
    private static boolean swimParked = false;
    private static float swimStart = 0.0F;
    private static float swimEnd = 0.0F;
    /** The set-up in whose frame Armada's hook on Voxy's blit gate last ran. MIN_VALUE means never. */
    private static long lodGateFrame = Long.MIN_VALUE;
    /** Voxy leaves its distant terrain out of this frame. Only a swimmer's frame sets it. */
    private static boolean lodGateShut = false;
    /** Held swimmer set-ups since the gate hook last answered, counted up to the one warning. */
    private static int lodGateUnanswered = 0;
    // What the last swimmer set-up that Voxy had wiped came to, for /vs sub-status.
    private static long swimMs = 0L;
    private static int swimHow = 0;
    private static float swimShownStart = 0.0F;
    private static float swimShownEnd = 0.0F;
    private static float swimVanillaEnd = 0.0F;
    private static float swimRenderStart = 0.0F;
    private static float swimRenderEnd = 0.0F;

    /**
     * From the water-fog hook, in a set-up that is not a sub's: a swimmer, a boat seat, a camera dipped into the sea,
     * or the sub fog switched off. It parks vanilla's water fog for afterLods, which puts it back if Voxy wipes it.
     */
    public static void plainWaterFog(final float start, final float end) {
        swimParked = true;
        swimStart = start;
        swimEnd = end;
    }

    /**
     * From MixinVoxyPipelineSubFog at Voxy's blit gate, in every finish. It marks the frame, so afterLods knows the
     * hook runs. True leaves Voxy's distant terrain out of this frame. The first call logs one line. The hook can be
     * left out without a word, so that line is the proof it runs.
     */
    public static boolean voxyLodBlitShut() {
        if (lodGateFrame == Long.MIN_VALUE) {
            LOGGER.info("Armada's hook on Voxy's blit gate runs. It keeps Voxy's distant terrain out of a swimmer's "
                + "water fog.");
        }
        lodGateFrame = fogFrame;
        return lodGateShut;
    }

    /**
     * A swimmer's water fog, after Voxy's hook (called from afterLods).
     *
     * <p>With "Enable environmental fog" off, Voxy pushes the water fog out to 1e8 blocks and the render-distance fog
     * out to 1e9. A swimmer then saw the world and Voxy's distant terrain with no fog at all. Here both fogs go back
     * as vanilla set them, and Voxy's distant terrain is left out, as it is without Voxy.
     *
     * <p>Voxy's own gate leaves its terrain out while the water fog ends short of the render distance. A swimmer's
     * always does from 7 chunks up, because it ends at 96 blocks at most. Nearer, the end can reach the render
     * distance. Then Armada's hook on that gate shuts it, if the hook was seen running in the frame before. If not,
     * the end is held a block inside the render distance, which shuts Voxy's own gate.
     *
     * <p>With Voxy's option on, its rendering off, or no Voxy, nothing here changes the fog.
     */
    private static void swimmerAfterLods(final FogData data, final float renderDistance, final boolean gateLive) {
        final float start = swimStart;
        final float end = swimEnd;
        // Only Voxy's wipe is undone. Its 1e9 says its hook ran, and a moved water fog says its option is off.
        if (data.renderDistanceEnd < VOXY_PUSHED_OUT
            || data.environmentalStart == start && data.environmentalEnd == end) {
            return;
        }
        if (gateLive) {
            lodGateUnanswered = 0;
        }
        data.environmentalStart = start;
        // FogRenderer.setupFog's own render-distance fog, which Voxy's hook wrote over.
        data.renderDistanceStart = renderDistance - Mth.clamp(renderDistance / 10.0F, 4.0F, 64.0F);
        data.renderDistanceEnd = renderDistance;
        if (end < renderDistance) {
            data.environmentalEnd = end;
            swimHow = SWIM_VOXY_GATE;
        } else if (gateLive) {
            data.environmentalEnd = end;
            lodGateShut = true;
            swimHow = SWIM_ARMADA_GATE;
        } else {
            data.environmentalEnd = renderDistance - 1.0F;
            swimHow = SWIM_HELD;
            if (lodGateUnanswered < LOD_FOG_PATIENCE && ++lodGateUnanswered == LOD_FOG_PATIENCE) {
                LOGGER.warn("Armada's hook on Voxy's blit gate has not answered in {} frames in a row. This may be a "
                    + "Voxy version it does not know. A swimmer's water fog is held a block inside the render "
                    + "distance.", LOD_FOG_PATIENCE);
            }
        }
        swimMs = System.currentTimeMillis();
        swimShownStart = start;
        swimShownEnd = data.environmentalEnd;
        swimVanillaEnd = end;
        swimRenderStart = data.renderDistanceStart;
        swimRenderEnd = data.renderDistanceEnd;
    }

    /** One line for /vs sub-status: a swimmer's water fog, put back after Voxy wiped it. */
    public static String describeSwimmer() {
        if (System.currentTimeMillis() - swimMs > 2_000L) {
            return "not in use";
        }
        final String fogs = String.format(Locale.ROOT, "put back after Voxy, water fog %.1f..%.1f%s, render distance "
            + "fog %.1f..%.1f.", swimShownStart, swimShownEnd, swimHow == SWIM_HELD
            ? String.format(Locale.ROOT, " (held from %.1f)", swimVanillaEnd) : "", swimRenderStart, swimRenderEnd);
        return fogs + switch (swimHow) {
            case SWIM_VOXY_GATE -> " Voxy's distant terrain is left out by its own gate.";
            case SWIM_ARMADA_GATE -> " Voxy's distant terrain is left out by Armada's hook on its gate.";
            default -> " Voxy's distant terrain is left out by its own gate. Armada's hook on that gate has not "
                + "answered, so the end is held a block inside the render distance.";
        };
    }

    // endregion

    /**
     * (N41 round 6) The status clause while Voxy's distant terrain takes this fog, and where Voxy stops drawing it
     * when the fog ends farther out: past there the sea shows no land at all, however thin the fog.
     */
    private static String lodsNote() {
        final double horizon = voxyHorizon();
        if (horizon > 0.0 && statusEnd > horizon) {
            return String.format(Locale.ROOT, " (Voxy's distant terrain fogged by it; Voxy draws none past about %.0f "
                + "blocks)", horizon);
        }
        return " (Voxy's distant terrain fogged by it)";
    }

    /**
     * (N41 round 6) How far out Voxy draws its distant terrain, in blocks: its section render distance times 512, as
     * its occlusion traverser culls (0.2.14 and 0.2.16 alike); 0 when that cannot be read.
     */
    static double voxyHorizon() {
        if (voxyFogSwitch() < 0 || voxyDistance == null) {
            return 0.0;
        }
        try {
            final Object config = voxyConfig.get(null);
            return config == null ? 0.0 : voxyDistance.getFloat(config) * 512.0;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return 0.0;
        }
    }

    /** A public field of Voxy's that may not be there: null then. */
    private static Field optionalField(final Class<?> owner, final String name) {
        try {
            return owner.getField(name);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * (N41 review) A /vs vanilla-sub-fog command changed the settings: the status line waits for a frame set up under
     * them. (N45/N46) The vanilla-hull-fog and vanilla-sub-fog2 commands too: those fogs share the strengths and the
     * plain start and end.
     */
    public static void settingsChanged() {
        settingsSeq++;
    }

    /** (N45/N46) The count of settings changes, for HullFogClient's status, which keeps it the same way. */
    static int settingsSeq() {
        return settingsSeq;
    }

    /** One line for /vs sub-status: the settings, and what the last fog set-up came to. */
    public static String describe() {
        final StringBuilder out = new StringBuilder()
            .append("radius ").append(EurekaConfig.CLIENT.getSubmarineFogClarityChunks()).append(" chunks, strength ")
            .append(EurekaConfig.CLIENT.getSubmarineFogCenterStrength()).append(" at the centre / ")
            .append(EurekaConfig.CLIENT.getSubmarineFogEdgeStrength()).append(" at the edge (vanilla rendering)");
        if (System.currentTimeMillis() - statusMs > 2_000L) {
            return out.append(" | not in use").toString();
        }
        if (statusShip < 0L) {
            out.append(" | no ship");
        } else {
            out.append(" | ship ").append(statusShip);
        }
        if (statusSeq != settingsSeq) {
            // The last frame was set up before the change: its numbers are the old settings'.
            return out.append(": changed, they apply from the next frame (run /vs sub-status again to see them)")
                .toString();
        }
        if (statusRadius > 0.0) {
            out.append(String.format(Locale.ROOT, ": sphere %.0f blocks, camera %.1f from its centre, interior %.1f",
                statusRadius, statusCamera, statusInterior));
        } else if (statusInterior > 0.0) {
            // (N41 round 3) No sphere, but her interior can still hold the start out: say why it stands where it does.
            // Held only where the floor is the start: a small pocket's floor can lie inside the plain start.
            // Dev's afterLods hands the start on through a float: allow its rounding (a float ulp past 32 blocks).
            final boolean heldByFloor = statusFloor > 0.0
                && statusFloor >= statusStart - Math.max(1.0E-6, Math.ulp((float) statusStart));
            out.append(String.format(Locale.ROOT, ": no sphere, camera %.1f from her centre, interior %.1f%s",
                statusCamera, statusInterior, heldByFloor ? " (the start held past it)" : ""));
        }
        // (N41 round 4) An end just short of the cap's edge (her interior near it) reads to two places, so it never
        // shows as the edge itself.
        final boolean nearEdge = statusEnd < statusEdge && statusEnd > statusEdge - 0.1;
        out.append(String.format(Locale.ROOT, nearEdge ? " -> fog %.1f..%.2f" : " -> fog %.1f..%.1f", statusStart,
            statusEnd));
        if (statusNote != null) {
            out.append(" (").append(statusNote).append(')');
        }
        if (statusCut != CUT_NONE) {
            out.append(" (").append(cutNote()).append(')');
        }
        if (statusLods) {
            out.append(lodsNote());
        }
        return out.toString();
    }

    /**
     * (N41 round 3) What cut the end short in the last fog set-up, and what lifts the cut. Voxy's option is named
     * only while Voxy draws its terrain and (N41 round 6) Armada has never fogged it itself: with Voxy's rendering
     * off, turning the option on lifts nothing, and once Armada's hook has run a cut lasts a frame. The end rounds
     * half up, so one held just short of the render distance (her interior near it) reads as the render distance in
     * blocks, never past it. Voxy's reach is no whole number of blocks, so an end cut there reads no farther out than
     * the reach rounded down.
     */
    private static String cutNote() {
        final boolean lodFogKnown = lodFogFrame != Long.MIN_VALUE;
        if (statusCut == CUT_VOXY_REACH) {
            return String.format(Locale.ROOT, "%s cut to %.0f blocks, from %.0f: %s",
                statusRadius > 0.0 ? "sphere" : "fog", Math.min(statusEnd, Math.floor(statusEdge)), statusUncut,
                lodFogKnown ? NEXT_FRAME_LIFT : "Voxy fogs its distant terrain no farther out than 1.73 times the "
                    + "larger of the render distance and 20 chunks, so only a higher render distance, past 20 chunks, "
                    + "moves it out");
        }
        final int voxyFog = voxyFogSwitch(); // finds Voxy's fields for voxyDrawsItsTerrain
        final String lift = !voxyDrawsItsTerrain() ? "a higher render distance moves it out"
            : lodFogKnown ? NEXT_FRAME_LIFT
            : voxyFog == 0 ? "Armada could not fog Voxy's distant terrain: turn on Voxy's \"Enable environmental "
                + "fog\" to move it out"
            : "a higher render distance moves it out";
        return String.format(Locale.ROOT, "%s cut to %.0f blocks by the render distance (%d chunks), from %.0f: %s",
            statusRadius > 0.0 ? "sphere" : "fog", statusEnd,
            Minecraft.getInstance().options.getEffectiveRenderDistance(), statusUncut, lift);
    }

    private static float[] keep(final double[] fog, final double floor, final long ship, final double radius,
        final double camera, final double interior, final float maxEnd, final String note) {
        // fog is fit()'s [start, end, uncut end]; what is handed on (take()) is [start, end, floor].
        final float[] out = {(float) fog[0], (float) fog[1], (float) floor};
        pending = out;
        statusMs = System.currentTimeMillis();
        statusSeq = settingsSeq;
        statusShip = ship;
        statusRadius = radius;
        statusCamera = camera;
        statusInterior = interior;
        statusFloor = floor;
        statusStart = fog[0];
        statusEnd = fog[1];
        // (N41 round 4) The end drawn (a float) reaches the render distance, maxEnd + 1, only where her interior comes
        // within a block and a half of it (SubFogSphere.limit). Short of it, a cut of a block or more is told: the
        // note's two whole numbers differ then.
        statusEdge = maxEnd + 1.0F;
        statusNote = note != null ? note : out[1] >= maxEnd + 1.0F ? NOTE_INTERIOR : null;
        statusCut = out[1] < maxEnd + 1.0F && fog[2] - fog[1] >= CUT_MIN ? CUT_RENDER_DISTANCE : CUT_NONE;
        statusUncut = fog[2];
        // (N41 round 6) afterLods sets it once Voxy's distant terrain is proven fogged by this fog, and drawn.
        statusLods = false;
        return out;
    }

    /**
     * The ship whose sub air holds this world position, judged in each ship's RENDER pose, or null. The same test as
     * {@link SubAirClient#cameraDryAir} (the cell of a fitting standing in sub air counts), returning the ship.
     * (0.1.5) Package-private, as are the census, the water plane, the effect test and the sweep: the shader fog
     * ({@link ShaderFogOverlay}) asks them too, under a pack, where nothing here runs for it.
     */
    static LoadedShip subAirShipAt(final ClientLevel level, final Vec3 pos) {
        final Block subAir = EurekaBlocks.INSTANCE.getSUB_AIR().get();
        final Vector3d local = SCAN_LOCAL;
        final BlockPos.MutableBlockPos cursor = SCAN_CURSOR;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final ShipTransform xform;
            if (ship instanceof final ClientShip cs) {
                final AABBdc box = cs.getRenderAABB();
                if (pos.x < box.minX() - 1.0 || pos.x > box.maxX() + 1.0 || pos.y < box.minY() - 1.0
                    || pos.y > box.maxY() + 1.0 || pos.z < box.minZ() - 1.0 || pos.z > box.maxZ() + 1.0) {
                    continue;
                }
                xform = cs.getRenderTransform();
            } else {
                xform = ship.getTransform();
            }
            xform.getWorldToShip().transformPosition(pos.x, pos.y, pos.z, local);
            cursor.set((int) Math.floor(local.x), (int) Math.floor(local.y), (int) Math.floor(local.z));
            if (SubAir.dryKindAt(level, cursor) == subAir) {
                return ship;
            }
        }
        return null;
    }

    /**
     * (0.1.5) The census of the dry air of a ship nobody need be aboard, for the shader fog's surface fogs seen from
     * outside: her sub air ({@code sub}), else her hull air, moved on a slice; null until a first read has finished.
     */
    static Census airCensus(final ClientLevel level, final LoadedShip ship, final boolean sub, final long now) {
        return census(sub ? CENSUS : HULL_CENSUS, (sub ? EurekaBlocks.INSTANCE.getSUB_AIR()
            : EurekaBlocks.INSTANCE.getHULL_AIR()).get(), level, ship, now, true, false);
    }

    /**
     * (0.1.5) {@link #claritySphere(LoadedShip, Census, ShipTransform, int, Vector3d)} for a ship known by her hole alone
     * ({@link ArmadaPocketOccluder#hole}): the same sphere, from the same cells.
     */
    static double claritySphere(final LoadedShip ship, final ArmadaPocketOccluder.Hole hole, final ShipTransform xform,
        final int chunks, final Vector3d centre) {
        final var box = ship.getShipAABB();
        if (chunks <= 0 || box == null) {
            return 0.0;
        }
        double far = 0.0;
        for (int corner = 0; corner < 8; corner++) {
            final double dx = ((corner & 1) == 0 ? box.minX() : box.maxX() + 1) - hole.middleX();
            final double dy = ((corner & 2) == 0 ? box.minY() : box.maxY() + 1) - hole.middleY();
            final double dz = ((corner & 4) == 0 ? box.minZ() : box.maxZ() + 1) - hole.middleZ();
            far = Math.max(far, dx * dx + dy * dy + dz * dz);
        }
        xform.getShipToWorld().transformPosition(hole.middleX(), hole.middleY(), hole.middleZ(), centre);
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        return SubFogSphere.radius(Math.sqrt(far) * scale, chunks);
    }

    /** The farthest corner of her block box from the sphere's centre, in her shipyard; at least her interior's. */
    private static double hullReach(final LoadedShip ship, final Census census) {
        final var box = ship.getShipAABB();
        if (box == null) {
            return census.reach;
        }
        double far = 0.0;
        for (int corner = 0; corner < 8; corner++) {
            final double dx = ((corner & 1) == 0 ? box.minX() : box.maxX() + 1) - census.cx;
            final double dy = ((corner & 2) == 0 ? box.minY() : box.maxY() + 1) - census.cy;
            final double dz = ((corner & 4) == 0 ? box.minZ() : box.maxZ() + 1) - census.cz;
            far = Math.max(far, dx * dx + dy * dy + dz * dz);
        }
        return Math.max(Math.sqrt(far), census.reach);
    }

    /**
     * (0.1.5) The shader sub fog's clarity sphere for her ({@link ShaderFogOverlay}, dived under a shaderpack): the
     * very sphere this sub fog takes for the camera's own sub, centred on the middle of her sub air and reaching her
     * hull's farthest corner from there plus 16 blocks a chunk ({@link SubFogSphere#radius}). Its centre, carried into
     * the world by {@code xform} (her render pose, as here), goes into {@code centre}; its radius in world blocks is
     * returned, or 0 for no sphere: no chunks, or no dry sub air read in her (and then {@code centre} is left as it
     * was).
     */
    static double claritySphere(final LoadedShip ship, final Census census, final ShipTransform xform,
        final int chunks, final Vector3d centre) {
        if (chunks <= 0 || census == null || census.cells == 0) {
            return 0.0;
        }
        xform.getShipToWorld().transformPosition(census.cx, census.cy, census.cz, centre);
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        return SubFogSphere.radius(hullReach(ship, census) * scale, chunks);
    }

    /** Blindness and Darkness outrank water in vanilla's fog: with either on, the effect's own fog stands. */
    static boolean effectFog(final Camera camera) {
        return camera.entity() instanceof final LivingEntity living
            && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
    }

    /** (0.1.5) The world height of the sea the ship floats in, or NaN: {@link HullFogClient#waterPlane}'s, kept there. */
    static double waterPlane(final ClientLevel level, final LoadedShip ship, final long now) {
        return HullFogClient.waterPlane(level, ship, now);
    }

    /** (0.1.5) The height that water last ended at air at, or NaN: {@link HullFogClient#openPlane}. */
    static double openPlane(final LoadedShip ship) {
        return HullFogClient.openPlane(ship);
    }

    // region aboard (N45 hull fog, N46 sub surface fog)

    /** Which aboard fog a ship takes: none, the hull fog (dry hull air), or the sub surface fog (dry sub air). */
    static final int ABOARD_NONE = 0;
    static final int ABOARD_HULL = 1;
    static final int ABOARD_SUB = 2;

    // Why there is no aboard fog, for /vs sub-status, in plain words.
    static final String WHY_NOT_ABOARD = "not aboard a ship";
    static final String WHY_SWIMMING = "not aboard a ship: in the sea";
    static final String WHY_UNREAD = "she is still being read";
    static final String WHY_NO_AIR = "she has no dry air";

    // The last fog set-up that gave a camera in the sea an aboard ship's radius (aboardWaterFog), for the status.
    private static long aboardWaterMs = 0L;
    private static int aboardWaterFlavour = ABOARD_NONE;

    /** The ship the player is aboard this frame, which aboard fog is hers, and her measure (see {@link #aboard}). */
    static final class Aboard {
        /** Null: aboard no ship ({@link #why} says why). */
        LoadedShip ship = null;
        /** ABOARD_NONE with a ship: she is still being read, or has no dry air ({@link #why}). */
        int flavour = ABOARD_NONE;
        String why = WHY_NOT_ABOARD;
        /** Her dry cells of the kind that decided her flavour. */
        int cells = 0;
        /** (0.1.5) Her census of that air, for the shader fog (its cells' box, her sea glass); null without a flavour. */
        Census census = null;
        /** (0.1.5) Whether the camera itself (not the player's eye or feet) is in her dry air. */
        boolean cameraIn = false;
        /** The farthest corner of her block box from the centre, in world blocks. */
        double hull = 0.0;
        /** Her dry air's reach from the centre, plus one, in world blocks. */
        double interior = 0.0;
        /** The middle of her dry air, carried into the world by her render pose. */
        final Vector3d centre = new Vector3d();
    }

    /**
     * The ship the player is aboard: none for a spectator, or a player in the sea (a swimmer gets vanilla's sea,
     * however near a hull); else the ship whose dry air, sub or hull, holds the eye, or failing that the feet; else
     * the one she sits on (a seat, the wheel); else the one she last stood on, while still inside that ship's
     * influence border (on the deck, a ladder, a jump). A ship with dry sub air is a submarine (the sub surface fog),
     * one with dry hull air alone a boat (the hull fog): fillHull gives a ship only one kind. Her sub air is read
     * first, and her hull air only once that read found none. [advance] moves those reads on by a slice, except the
     * sub air read of the ship [advanced] (MIN_VALUE for none), which the caller has moved on already this frame.
     */
    static Aboard aboard(final Minecraft mc, final ClientLevel level, final long now, final boolean advance,
        final long advanced) {
        final Aboard out = new Aboard();
        final LocalPlayer player = mc.player;
        if (player == null || player.isSpectator()) {
            return out;
        }
        final Block subAir = EurekaBlocks.INSTANCE.getSUB_AIR().get();
        final Block hullAir = EurekaBlocks.INSTANCE.getHULL_AIR().get();
        // (N45/N46) Camera, eye or feet in her dry air come first, in the water or not: a ladder's or a trapdoor's cell
        // in a moonpool counts as her dry air for the camera (vanilla's water fog is off there), so her fog must hold.
        final Vec3 camPos = mc.gameRenderer == null ? null
            : ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        LoadedShip ship = camPos == null ? null : dryAirShipAt(level, camPos);
        out.cameraIn = ship != null;
        if (ship == null) {
            ship = dryAirShipAt(level, player.getEyePosition());
        }
        if (ship == null) {
            ship = dryAirShipAt(level, player.position());
        }
        // Eye or feet in her dry air of this kind: the proof that a read of hers that found none is stale.
        final Block inAir = ship == null ? null : scanKind;
        if (ship == null && player.isInWater()) {
            out.why = WHY_SWIMMING;
            return out;
        }
        if (ship == null) {
            ship = VSGameUtilsKt.getShipMountedTo(player);
        }
        if (ship == null) {
            final Long stood = ((IEntityDraggingInformationProvider) player).getDraggingInformation()
                .getLastShipStoodOn();
            if (stood != null) {
                final LoadedShip last = VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips().getById(stood);
                if (last != null && ShipInfluence.insideBorder(last, player.getX(), player.getY(), player.getZ())) {
                    ship = last;
                }
            }
        }
        if (ship == null) {
            return out;
        }
        out.ship = ship;
        Census census = census(level, ship, now, advance && ship.getId() != advanced, inAir == subAir);
        int flavour = ABOARD_SUB;
        if (census != null && census.cells == 0) {
            census = census(HULL_CENSUS, hullAir, level, ship, now, advance, inAir == hullAir);
            flavour = ABOARD_HULL;
        }
        if (census == null) {
            out.why = WHY_UNREAD;
            return out;
        }
        if (census.cells == 0) {
            out.why = WHY_NO_AIR;
            return out;
        }
        out.flavour = flavour;
        out.why = null;
        out.cells = census.cells;
        out.census = census;
        final ShipTransform xform = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
        xform.getShipToWorld().transformPosition(census.cx, census.cy, census.cz, out.centre);
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        out.hull = hullReach(ship, census) * scale;
        out.interior = census.reach * scale;
        return out;
    }

    /**
     * The fog of an aboard ship, as [start, end, uncut end]: her sphere by her flavour's radius, with the sub fog's
     * strengths and plain start and end. [cameraInPocket] holds the start past her interior.
     */
    static double[] aboardFit(final Aboard aboard, final double camera, final boolean cameraInPocket,
        final double maxEnd) {
        return SubFogSphere.fit(camera, aboard.hull, aboard.interior, aboardChunks(aboard.flavour),
            EurekaConfig.CLIENT.getSubmarineFogCenterStrength(), EurekaConfig.CLIENT.getSubmarineFogEdgeStrength(),
            EurekaConfig.CLIENT.getSubmarineFogStart(), EurekaConfig.CLIENT.getSubmarineFogEnd(), cameraInPocket,
            maxEnd, SMOOTHSTEP_FOG);
    }

    /** That flavour's radius, in chunks, held to what the sphere takes (a hand-edited config can hold anything). */
    static int aboardChunks(final int flavour) {
        final int chunks = flavour == ABOARD_HULL ? EurekaConfig.CLIENT.getHullFogClarityChunks()
            : EurekaConfig.CLIENT.getSubmarineSurfaceFogClarityChunks();
        return Math.max(0, Math.min(SubFogSphere.MAX_CLARITY_CHUNKS, chunks));
    }

    /** That flavour's own switch. */
    static boolean aboardOn(final int flavour) {
        return flavour == ABOARD_HULL ? EurekaConfig.CLIENT.getHullFog()
            : flavour == ABOARD_SUB && EurekaConfig.CLIENT.getSubmarineSurfaceFog();
    }

    /** The flavour the water fog gave a camera in the sea in the last 2 s, or ABOARD_NONE. */
    static int aboardWaterFlavour(final long now) {
        return now - aboardWaterMs > 2_000L ? ABOARD_NONE : aboardWaterFlavour;
    }

    /**
     * For HullFogClient's pass, and (0.1.5) for the shader fog's surface fogs under a shaderpack, where that pass stands
     * down before it asks: the census forgets old ships and a new world here too.
     */
    static Aboard aboardForPass(final Minecraft mc, final ClientLevel level, final long now) {
        sweep(level, now);
        return aboard(mc, level, now, true, Long.MIN_VALUE);
    }

    /** The kind of dry air the last {@link #dryAirShipAt} found. */
    private static Block scanKind = null;

    /**
     * The ship whose dry air, sub or hull, holds this world position, judged in each ship's RENDER pose, or null;
     * the kind it found is left in {@link #scanKind}. The same test as {@link SubAirClient#cameraDryAir}: sub air
     * wins, in one ship and across ships.
     */
    static LoadedShip dryAirShipAt(final ClientLevel level, final Vec3 pos) {
        final Block subAir = EurekaBlocks.INSTANCE.getSUB_AIR().get();
        final Vector3d local = SCAN_LOCAL;
        final BlockPos.MutableBlockPos cursor = SCAN_CURSOR;
        LoadedShip hullShip = null;
        Block hullKind = null;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final ShipTransform xform;
            if (ship instanceof final ClientShip cs) {
                final AABBdc box = cs.getRenderAABB();
                if (pos.x < box.minX() - 1.0 || pos.x > box.maxX() + 1.0 || pos.y < box.minY() - 1.0
                    || pos.y > box.maxY() + 1.0 || pos.z < box.minZ() - 1.0 || pos.z > box.maxZ() + 1.0) {
                    continue;
                }
                xform = cs.getRenderTransform();
            } else {
                xform = ship.getTransform();
            }
            xform.getWorldToShip().transformPosition(pos.x, pos.y, pos.z, local);
            cursor.set((int) Math.floor(local.x), (int) Math.floor(local.y), (int) Math.floor(local.z));
            final Block kind = SubAir.dryKindAt(level, cursor);
            if (kind == subAir) {
                scanKind = kind;
                return ship;
            }
            if (kind != null && hullShip == null) {
                hullShip = ship;
                hullKind = kind;
            }
        }
        scanKind = hullKind;
        return hullShip;
    }

    // endregion

    // region census

    /** One ship's sub air, as last read: where its middle is and how far it reaches. */
    static final class Census {
        private long nextReadMs = 0L;
        private long emptyAtMs = 0L;
        private boolean staleRetried = false;
        private long chunkWaitSince = 0L;
        private Read read = null;
        boolean known = false;
        int cells = 0;
        private double cx;
        private double cy;
        private double cz;
        private double reach;
        private long usedMs;
        // (0.1.5) The box of her dry cells, in her shipyard, max inclusive: the shader fog's shell. Set by a read that
        // found some (cells > 0).
        int minX;
        int minY;
        int minZ;
        int maxX;
        int maxY;
        int maxZ;
        // (0.1.5) Her sea glass, as that same read found it (ShaderFogGlass.seaGlass): its cells, or none kept with too
        // many of them, and their box, max inclusive (empty, min over max, without any).
        private LongArrayList glass = null;
        private int glassMinX = Integer.MAX_VALUE;
        private int glassMinY = Integer.MAX_VALUE;
        private int glassMinZ = Integer.MAX_VALUE;
        private int glassMaxX = Integer.MIN_VALUE;
        private int glassMaxY = Integer.MIN_VALUE;
        private int glassMaxZ = Integer.MIN_VALUE;
    }

    /** (0.1.5) Sea glass cells kept a ship at most: past this their box alone stands for them ({@link #lowestGlass}). */
    private static final int MAX_SEA_GLASS = 4_096;

    /**
     * (0.1.5) The lowest world height any of her sea glass reaches, carried by {@code shipToWorld}; +infinity for none.
     * Her glass's box is asked first, eight numbers: when even that lies at {@code enough} or over it, that is the
     * answer (never above the true one), which is what a ship whose windows are all above the water costs a frame.
     */
    static double lowestGlass(final Census census, final Matrix4dc shipToWorld, final double enough) {
        if (census == null || census.glassMaxX < census.glassMinX) {
            return Double.POSITIVE_INFINITY;
        }
        final double x = shipToWorld.m01();
        final double y = shipToWorld.m11();
        final double z = shipToWorld.m21();
        // A cell's own lowest corner less its first one, and the matrix's own height.
        final double low = Math.min(x, 0.0) + Math.min(y, 0.0) + Math.min(z, 0.0) + shipToWorld.m31();
        final double box = x * (x < 0.0 ? census.glassMaxX : census.glassMinX)
            + y * (y < 0.0 ? census.glassMaxY : census.glassMinY)
            + z * (z < 0.0 ? census.glassMaxZ : census.glassMinZ) + low;
        if (box >= enough || census.glass == null) {
            return box;
        }
        double lowest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < census.glass.size(); i++) {
            final long cell = census.glass.getLong(i);
            lowest = Math.min(lowest, x * BlockPos.getX(cell) + y * BlockPos.getY(cell) + z * BlockPos.getZ(cell));
        }
        return lowest + low;
    }

    /** A read of a ship's block box under way, a slice per call. */
    private static final class Read {
        private final int x0;
        private final int y0;
        private final int z0;
        private final int x1;
        private final int y1;
        private final int z1;
        private int x;
        private int y;
        private int z;
        private final LongArrayList cells = new LongArrayList();
        private boolean overflow = false;
        private long count = 0L;
        private double sumX = 0.0;
        private double sumY = 0.0;
        private double sumZ = 0.0;
        private int minX = Integer.MAX_VALUE;
        private int minY = Integer.MAX_VALUE;
        private int minZ = Integer.MAX_VALUE;
        private int maxX = Integer.MIN_VALUE;
        private int maxY = Integer.MIN_VALUE;
        private int maxZ = Integer.MIN_VALUE;
        // (0.1.5) Her sea glass so far: null once there was more of it than is kept (then its box alone).
        private LongArrayList glass = new LongArrayList();
        private int glassMinX = Integer.MAX_VALUE;
        private int glassMinY = Integer.MAX_VALUE;
        private int glassMinZ = Integer.MAX_VALUE;
        private int glassMaxX = Integer.MIN_VALUE;
        private int glassMaxY = Integer.MIN_VALUE;
        private int glassMaxZ = Integer.MIN_VALUE;

        private Read(final int x0, final int y0, final int z0, final int x1, final int y1, final int z1) {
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

        private void add(final int cellX, final int cellY, final int cellZ) {
            count++;
            sumX += cellX + 0.5;
            sumY += cellY + 0.5;
            sumZ += cellZ + 0.5;
            minX = Math.min(minX, cellX);
            minY = Math.min(minY, cellY);
            minZ = Math.min(minZ, cellZ);
            maxX = Math.max(maxX, cellX);
            maxY = Math.max(maxY, cellY);
            maxZ = Math.max(maxZ, cellZ);
            if (overflow) {
                return;
            }
            if (cells.size() < MAX_CELLS) {
                cells.add(BlockPos.asLong(cellX, cellY, cellZ));
            } else {
                overflow = true;
                cells.clear();
                cells.trim();
            }
        }

        private void addGlass(final int cellX, final int cellY, final int cellZ) {
            glassMinX = Math.min(glassMinX, cellX);
            glassMinY = Math.min(glassMinY, cellY);
            glassMinZ = Math.min(glassMinZ, cellZ);
            glassMaxX = Math.max(glassMaxX, cellX);
            glassMaxY = Math.max(glassMaxY, cellY);
            glassMaxZ = Math.max(glassMaxZ, cellZ);
            if (glass != null) {
                if (glass.size() < MAX_SEA_GLASS) {
                    glass.add(BlockPos.asLong(cellX, cellY, cellZ));
                } else {
                    glass = null;
                }
            }
        }
    }

    /** The ship's census, its read advanced by a slice if [advance]; null until a first read has finished. */
    static Census census(final ClientLevel level, final LoadedShip ship, final long now,
        final boolean advance, final boolean inHerAir) {
        return census(CENSUS, EurekaBlocks.INSTANCE.getSUB_AIR().get(), level, ship, now, advance, inHerAir);
    }

    /** [censusReadState]: a read of her sub air would read nothing now (her last one is recent). */
    static final int CENSUS_IDLE = 0;
    /** [censusReadState]: a read of her sub air would begin now (never read, or her next read's time has come). */
    static final int CENSUS_DUE = 1;
    /** [censusReadState]: a read of her sub air is under way, a slice a call. */
    static final int CENSUS_UNDER_WAY = 2;

    /**
     * (0.1.5) Whether the ship's sub air census would read this frame if advanced, asked without reading: the shader
     * fog's swimmer looks at every ship near and reads one at a time, so several ships' reads never fall on one frame.
     * A ship not asked after yet is due. The waits the read itself keeps (a missing box, her chunks not arrived) set her
     * next read's time, so they count as due when that comes.
     */
    static int censusReadState(final LoadedShip ship, final long now) {
        final Census census = CENSUS.get(ship.getId());
        if (census == null) {
            return CENSUS_DUE;
        }
        if (census.read != null) {
            return CENSUS_UNDER_WAY;
        }
        return now >= census.nextReadMs ? CENSUS_DUE : CENSUS_IDLE;
    }

    /** (N45) The same for either dry air: [map] holds that kind's reads, [kind] is the block they count. */
    static Census census(final Long2ObjectOpenHashMap<Census> map, final Block kind, final ClientLevel level,
        final LoadedShip ship, final long now, final boolean advance, final boolean inHerAir) {
        Census census = map.get(ship.getId());
        if (census == null) {
            census = new Census();
            map.put(ship.getId(), census);
        }
        census.usedMs = now;
        // (N41 review) The camera, eye or feet stands in her dry sub air, so a read that found none is stale -- she was
        // read flooded, or before her dry state arrived: read her again within a second, not the empty hull's 10 s.
        // (N41 round 3) Once for each empty read, so that read()'s own spacing holds while it waits on her chunks.
        if (inHerAir && census.known && census.cells == 0 && census.read == null && !census.staleRetried) {
            census.nextReadMs = Math.min(census.nextReadMs, census.emptyAtMs + STALE_EMPTY_RETRY_MS);
            census.staleRetried = true;
        }
        if (advance) {
            read(level, ship, census, now, kind);
        }
        return census.known ? census : null;
    }

    private static void read(final ClientLevel level, final LoadedShip ship, final Census census, final long now,
        final Block kind) {
        if (census.read == null) {
            if (now < census.nextReadMs) {
                return;
            }
            final var box = ship.getShipAABB();
            if (box == null) {
                census.nextReadMs = now + RETRY_MS;
                return;
            }
            // Every shipyard chunk under the box should have arrived: one that has not reads as air on the client,
            // and would put the centre in the wrong place for 3 s (the pocket occluder's lesson). Bounded, as there.
            if (census.chunkWaitSince == 0L || now - census.chunkWaitSince < CHUNK_WAIT_MAX_MS) {
                final var shipChunks = ((ClientChunkCacheDuck) level.getChunkSource()).vs$getShipChunks();
                for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
                    for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                        if (!shipChunks.containsKey(ChunkPos.asLong(cx, cz))) {
                            if (census.chunkWaitSince == 0L) {
                                census.chunkWaitSince = now;
                            }
                            census.nextReadMs = now + RETRY_MS;
                            return;
                        }
                    }
                }
            }
            census.chunkWaitSince = 0L;
            census.read = new Read(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        }
        final Read r = census.read;
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int budget = READ_BUDGET; budget > 0 && r.x <= r.x1; budget--) {
            final BlockState state = level.getBlockState(cursor.set(r.x, r.y, r.z));
            // Sub air that is doing its job: a hull going down keeps its blocks but lets the sea in (SubAir.isDry).
            // (N45) Hull air the same, in a boat's read.
            if (state.getBlock() == kind && SubAir.isDry(state)) {
                r.add(r.x, r.y, r.z);
            } else if (!state.isAir() && ShaderFogGlass.seaGlass(level, cursor, state)) {
                r.addGlass(r.x, r.y, r.z);
            }
            if (++r.z > r.z1) {
                r.z = r.z0;
                if (++r.y > r.y1) {
                    r.y = r.y0;
                    r.x++;
                }
            }
        }
        if (r.x <= r.x1) {
            return; // the rest next call; the last read's numbers stand meanwhile
        }
        census.read = null;
        finish(census, r, now);
    }

    private static void finish(final Census census, final Read r, final long now) {
        census.known = true;
        census.staleRetried = false;
        census.cells = (int) Math.min(Integer.MAX_VALUE, r.count);
        if (r.count == 0L) {
            census.nextReadMs = now + EMPTY_READ_INTERVAL_MS;
            census.emptyAtMs = now;
            return;
        }
        census.nextReadMs = now + READ_INTERVAL_MS;
        census.minX = r.minX;
        census.minY = r.minY;
        census.minZ = r.minZ;
        census.maxX = r.maxX;
        census.maxY = r.maxY;
        census.maxZ = r.maxZ;
        census.glass = r.glass;
        census.glassMinX = r.glassMinX;
        census.glassMinY = r.glassMinY;
        census.glassMinZ = r.glassMinZ;
        census.glassMaxX = r.glassMaxX;
        census.glassMaxY = r.glassMaxY;
        census.glassMaxZ = r.glassMaxZ;
        census.cx = r.sumX / r.count;
        census.cy = r.sumY / r.count;
        census.cz = r.sumZ / r.count;
        double far = 0.0;
        if (!r.overflow) {
            for (int i = 0; i < r.cells.size(); i++) {
                final long cell = r.cells.getLong(i);
                final double dx = BlockPos.getX(cell) + 0.5 - census.cx;
                final double dy = BlockPos.getY(cell) + 0.5 - census.cy;
                final double dz = BlockPos.getZ(cell) + 0.5 - census.cz;
                far = Math.max(far, dx * dx + dy * dy + dz * dz);
            }
        } else {
            // Too many cells to keep: the corners of the box of their centres bound them.
            for (int corner = 0; corner < 8; corner++) {
                final double dx = ((corner & 1) == 0 ? r.minX : r.maxX) + 0.5 - census.cx;
                final double dy = ((corner & 2) == 0 ? r.minY : r.maxY) + 0.5 - census.cy;
                final double dz = ((corner & 4) == 0 ? r.minZ : r.maxZ) + 0.5 - census.cz;
                far = Math.max(far, dx * dx + dy * dy + dz * dz);
            }
        }
        // Plus one: the half-diagonal of the farthest cell, and the wall or glass just past it.
        census.reach = Math.sqrt(far) + 1.0;
    }

    /** A new world drops every read; now and then a ship out of use is dropped too. */
    static void sweep(final ClientLevel level, final long now) {
        if (censusLevel.get() != level) {
            CENSUS.clear();
            HULL_CENSUS.clear();
            censusLevel = new WeakReference<>(level);
        }
        if (now - lastSweepMs < 10_000L) {
            return;
        }
        lastSweepMs = now;
        CENSUS.values().removeIf(c -> now - c.usedMs > FORGET_MS);
        HULL_CENSUS.values().removeIf(c -> now - c.usedMs > FORGET_MS);
        HullFogClient.sweepPlanes(now, FORGET_MS);
    }

    // endregion
}
