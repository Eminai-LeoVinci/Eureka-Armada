package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBdc;
import org.joml.primitives.AABBic;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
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
 * the wheel) if that one has sub air. With none of those -- a swimmer, however near a sub -- the sea stays vanilla's,
 * and (N43) Voxy's distant terrain stays out of it, as without Voxy ({@link #holdVoxyUnderWater}).
 *
 * <p>Each such submarine's sub air is read here, a slice of her block box per call, like the pocket occluder's read
 * but apart from it (that one stands down with its own switch and under Fabulous): the mean of its cells' centres is
 * the sphere's centre, in her shipyard, and the farthest of them from it is her interior's reach. A read is redone
 * every 3 s, so a pocket grown or flooded moves the centre within that; the centre is carried into the world by her
 * RENDER pose at every call, so it moves with her hull exactly.
 *
 * <p>(N45) The hull fog and (N46) the sub surface fog are the same sphere for the ship the player stands aboard
 * ({@link #surfaceFog}): a boat with hull air, or a submarine whose sub air does not hold the camera under water, each
 * with a radius of its own. With the camera in the open air, a pass right before the world's water fogs what lies under
 * the sea's surface ({@link HullFogGl}); with the camera out in the sea, waterFog takes them where it has no sub of its
 * own. Her hull air is read here too, apart from the sub air. (N45/N46 round 2) So is the sea around the camera at the
 * water's height, a slice a frame, so that from above only what lies under water is fogged.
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
    /** (N41 round 3) 1.21.1's fog shader smoothsteps from start to end: the shape SubFogSphere.fit fits. */
    private static final boolean SMOOTHSTEP_FOG = true;

    private static final String NOTE_UNREAD = "the plain start/end: her sub air is still being read";
    private static final String NOTE_NO_SHIP = "the plain start/end: no ship's sub air found at the camera";
    private static final String NOTE_EMPTY = "the plain start/end: no dry sub air found in her";
    // (N41 round 3) What brought the end in short of the sphere's own, for the status line: nothing, or the render
    // distance (nothing past it is drawn with this fog, and Voxy would draw its terrain bare past it unless Armada's
    // hook fogs that terrain: N41 round 6).
    private static final int CUT_NONE = 0;
    private static final int CUT_RENDER_DISTANCE = 1;
    /** A cut is told only when it took a block or more off: the two whole numbers the note prints differ then. */
    private static final double CUT_MIN = 1.0;
    private static final String NOTE_INTERIOR = "end at or past the render distance: her interior reaches within a "
        + "block and a half of it, or past it, and is never fogged";
    // (N41 round 6) What lifts a cut once Armada has fogged Voxy's distant terrain itself: a fresh proof that it does.
    private static final String NEXT_FRAME_LIFT = "the cut lifts once Voxy's distant terrain takes this fog again";

    private static final Long2ObjectOpenHashMap<Census> CENSUS = new Long2ObjectOpenHashMap<>();
    // (N45) The same for each ship's hull air, read the same way: a boat's, for the hull fog.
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
    // (N41 round 4) The cap's edge in that set-up (the render distance; infinity for none), for the status line's end.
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
            // (N45/N46) The sub fog's switch is not theirs: the ship the player stands aboard may still have hers.
            return aboardWaterFog(maxEnd, advanceRead, null, true);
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
                // (N45/N46) Or the hull fog or the sub surface fog of the ship the player stands aboard.
                return aboardWaterFog(maxEnd, advanceRead, ship, false);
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

    /** This fog set-up's numbers, once: the hook that worked them out hands them to the one after it. */
    public static float[] take() {
        final float[] out = pending;
        pending = null;
        return out;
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
     * True when Voxy draws its distant terrain this frame AND fogs it: rendering on, a renderer up, and its "Enable
     * render fog" option (renderVoxyFog) on. Voxy's tail hook on setupFog copies the terrain fog for that terrain; it
     * draws the terrain only while the copy ends at or past the render distance, and with its fog option off draws it
     * bare. So the sphere's end may only pass the render distance when this answers true, or (N41 round 6) when
     * Armada's hook in Voxy's blit fogs that terrain by the sphere ({@link #voxyLodFogLive}). (N41 round 3) Voxy 0.2.14
     * fogs that terrain by smoothstep(start, end) with no reach of its own, so at its default fog intensity (1) every
     * LOD past the end is fully fogged and nothing more is held here. Read reflectively (Voxy is not a dependency);
     * false without Voxy, and for good if its fields have moved.
     */
    public static boolean voxyFogsItsTerrain() {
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
            LOGGER.warn("Voxy's renderer could not be read; the sub fog stays inside the render distance", t);
            voxyConfig = null;
            return false;
        }
    }

    /** (N41 round 3) Voxy's "Enable render fog" option: 1 on, 0 off, -1 without Voxy (or when it cannot be read). */
    private static int voxyFogSwitch() {
        if (!voxyResolved) {
            voxyResolved = true;
            if (FabricLoader.getInstance().isModLoaded("voxy")) {
                try {
                    final Class<?> config = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
                    voxyConfig = config.getField("CONFIG");
                    voxyFog = config.getField("renderVoxyFog");
                    voxyRendering = config.getMethod("isRenderingEnabled");
                    voxyRenderer = Class.forName("me.cortex.voxy.client.core.IGetVoxyRenderSystem")
                        .getMethod("getNullable");
                    voxyDistance = optionalField(config, "sectionRenderDistance");
                } catch (final Throwable t) {
                    LOGGER.warn("Voxy is installed but its fog switch could not be read; the sub fog stays inside "
                        + "the render distance", t);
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
            LOGGER.warn("Voxy's fog switch could not be read; the sub fog stays inside the render distance", t);
            voxyConfig = null;
            return -1;
        }
    }

    // endregion

    // region Voxy LOD fog (N41 round 6)

    // MixinVoxyBlitSubFog fogs Voxy's distant terrain by the sphere: this frame's terrain fog for it, and the proof,
    // from the last finish of Voxy's pipeline, that the hook ran (Voxy's gate may skip that frame's blit).
    /** How long a finish's proof stands: a frame slower than this is held inside the render distance once. */
    private static final long VOXY_PROOF_NS = 1_000_000_000L;
    /** Terrain set-ups in a row that drove Voxy's blit with no proof back before that is logged. */
    private static final int VOXY_PATIENCE = 600;
    /** Voxy copies no terrain fog that ends nearer than this (its setupFog tail hook); its blit keeps the last one. */
    private static final float VOXY_COPIES_FROM = 10.0F;
    private static boolean voxyDriven = false;
    /** voxyLodFogLive's answer, worked out once at the head of each terrain set-up. */
    private static boolean voxyLive = false;
    /** Voxy's last copy of the terrain fog is the sphere's: no fog it copies has been set up since a sphere's. */
    private static boolean voxyCopyIsSphere = false;
    private static float voxyStart = 0.0F;
    private static float voxyEnd = 0.0F;
    private static final float[] VOXY_COLOUR = new float[3];
    private static boolean voxyLastBlitSphere = false;
    private static long voxyLastBlitNs = 0L;
    /** A finish has taken the sphere's fog at least once: Armada's hook in Voxy works. */
    private static boolean voxyLodFogEver = false;
    private static int voxyUnproven = 0;
    /** The last uniform layout check logged: 0 none yet, 1 it fit, -1 it did not. */
    private static int voxyLayoutLogged = 0;

    /**
     * MixinFogRendererSubAir, at the head of each terrain fog set-up: the sphere has not set this frame's yet, and
     * whether the last finish proved the hook ({@link #voxyLodFogLive}) is read once, for the whole set-up. (N43) A
     * hold left from a set-up that never reached its tail is dropped ({@link #holdVoxyUnderWater}).
     */
    public static void terrainFogBegins() {
        voxyDriven = false;
        voxyWaterEnd = Float.NaN;
        voxyLive = voxyLastBlitSphere && System.nanoTime() - voxyLastBlitNs < VOXY_PROOF_NS && voxyFogSwitch() >= 0
            && voxyDrawsItsTerrain();
    }

    /** MixinFogRendererSubAir: the sphere set this frame's terrain fog to these, which Voxy copies as well. */
    public static void driveVoxy(final float start, final float end, final float[] colour) {
        handVoxy(start, end, colour);
        voxyCopyIsSphere = true;
        if (voxyLive) {
            voxyUnproven = 0;
        } else if (voxyFogSwitch() == 0 && voxyDrawsItsTerrain() && voxyUnproven < VOXY_PATIENCE
            && ++voxyUnproven == VOXY_PATIENCE) {
            LOGGER.warn("Voxy draws its distant terrain, but Armada's hook into Voxy's blit has not answered in {} "
                + "fog set-ups in a row (a Voxy build it does not know?); the sub fog stays cut as before",
                VOXY_PATIENCE);
        }
    }

    /**
     * (N41 round 6 review) MixinFogRendererSubAir: a terrain set-up whose fog is not the sphere's (Blindness or
     * Darkness aboard, powder snow, lava, the open air). Voxy copies none that ends nearer than 10 blocks and keeps
     * blitting its terrain by its last copy: after the sphere's, which may end past the render distance, that terrain
     * would show bare behind this close fog. So its blit takes this fog then, the terrain going under it with the
     * world. Any fog Voxy copies leaves its blit to Voxy again.
     */
    public static void otherTerrainFog(final float start, final float end, final float[] colour) {
        if (!(end < VOXY_COPIES_FROM)) {
            voxyCopyIsSphere = false;
        } else if (voxyCopyIsSphere) {
            handVoxy(start, end, colour);
        }
    }

    /** This terrain set-up's fog, for MixinVoxyBlitSubFog to write into Voxy's blit. */
    private static void handVoxy(final float start, final float end, final float[] colour) {
        voxyDriven = true;
        voxyStart = start;
        voxyEnd = end;
        System.arraycopy(colour, 0, VOXY_COLOUR, 0, 3);
    }

    /** For MixinVoxyBlitSubFog: its blit takes this frame's terrain fog, the sphere's or a close one after it. */
    public static boolean voxyDriven() {
        return voxyDriven;
    }

    /**
     * From MixinVoxyBlitSubFog, at every finish of Voxy's pipeline (its gate may skip the blit): whether it took
     * Armada's fog (see {@link #voxyDriven}).
     */
    public static void voxyBlitDone(final boolean sphere) {
        if (sphere && !voxyLodFogEver) {
            voxyLodFogEver = true;
            LOGGER.info("Voxy fogs its distant terrain by the sub fog sphere");
        }
        voxyLastBlitSphere = sphere;
        voxyLastBlitNs = System.nanoTime();
    }

    /**
     * True while Voxy draws its distant terrain and the last finish of its pipeline, under a second ago, took the
     * sphere's fog: the sphere's end may pass the render distance then, in the terrain set-up
     * (MixinFogRendererSubAir). A sphere's first frame has no such finish yet and is held inside the render distance.
     * Voxy's gate skips that frame's blit, but its finish proves the hook for the next. As read at the head of this
     * terrain set-up ({@link #terrainFogBegins}).
     */
    public static boolean voxyLodFogLive() {
        return voxyLive;
    }

    /**
     * For MixinVoxyBlitSubFog, once per pipeline, with its blit program bound: the fog uniforms are where the hook
     * writes them (Voxy 0.2.14's blit_texture_depth_cutout.frag: fogParams 4, fogColor 5, fogShape 6, fogIntensity
     * 7, fogDensity 8). Logged whenever the answer changes.
     */
    public static boolean voxyBlitFogLayout() {
        final int program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        final boolean fits = program != 0 && GL20C.glGetUniformLocation(program, "fogParams") == 4
            && GL20C.glGetUniformLocation(program, "fogColor") == 5
            && GL20C.glGetUniformLocation(program, "fogShape") == 6
            && GL20C.glGetUniformLocation(program, "fogIntensity") == 7
            && GL20C.glGetUniformLocation(program, "fogDensity") == 8;
        if (voxyLayoutLogged != (fits ? 1 : -1)) {
            voxyLayoutLogged = fits ? 1 : -1;
            if (fits) {
                LOGGER.info("Voxy's LOD blit can take the sub fog sphere's fog (its fog uniforms at 4 to 8)");
            } else {
                LOGGER.warn("Voxy's LOD blit has no fog uniforms where Armada expects them (another Voxy build, or "
                    + "a shader override?); Armada cannot fog Voxy's distant terrain, so the sub fog stays inside the "
                    + "render distance unless Voxy's \"Enable render fog\" is on");
            }
        }
        return fits;
    }

    /** For MixinVoxyBlitSubFog: this frame's fog into the bound blit program -- spherical, full, no curve. */
    public static void voxyBlitFog() {
        GL20C.glUniform2f(4, voxyStart, voxyEnd);
        GL20C.glUniform4f(5, VOXY_COLOUR[0], VOXY_COLOUR[1], VOXY_COLOUR[2], 1.0F);
        GL20C.glUniform1i(6, FogShape.SPHERE.getIndex());
        GL20C.glUniform1f(7, 1.0F);
        GL20C.glUniform1f(8, 0.0F);
    }

    /** For MixinVoxyBlitSubFog: Voxy's own "no fog" back (its values with the fog off, the program's at link). */
    public static void voxyBlitNoFog() {
        GL20C.glUniform2f(4, 0.0F, 0.0F);
        GL20C.glUniform4f(5, 0.0F, 0.0F, 0.0F, 0.0F);
        GL20C.glUniform1i(6, 0);
        GL20C.glUniform1f(7, 0.0F);
        GL20C.glUniform1f(8, 0.0F);
    }

    // endregion

    // region Voxy under water (N43)

    // A fog set-up under water whose copy for Voxy is held: vanilla's end (NaN: none held), the end Voxy copies, and
    // whether the set-up is the world's own (not Sodium's for the clouds).
    private static float voxyWaterEnd = Float.NaN;
    private static float voxyWaterHeld = Float.NaN;
    private static boolean voxyWaterWorld = false;
    private static boolean voxyWaterLogged = false;
    // The world's last held set-up, for /vs sub-status: when, its start and end, the render distance, and whether the
    // tail put vanilla's end back.
    private static long swimMs = 0L;
    private static float swimStart = 0.0F;
    private static float swimEnd = 0.0F;
    private static float swimGate = 0.0F;
    private static boolean swimBack = false;

    /**
     * (N43) MixinFogRendererSubAir, a terrain set-up under water that is not the sphere's, before Voxy's tail hook
     * copies its fog: the end to write for that copy, or NaN to leave vanilla's. Voxy 0.2.14 blits its distant terrain
     * once its copy ends at or past GameRenderer's render distance (its gate in finish), bare with its "Enable render
     * fog" off. In the world's set-up vanilla's water fog (and an effect's under water) never ends past the render
     * distance, and nothing past it is drawn. Its end reaches the render distance 2.8 s into a dive at render distance
     * 2, 4.2 s at 3, 9.2 s at 4, 19.6 s at 5 and 30 s at 6, never from 7 (the water fog ends at 96 blocks at most).
     * Voxy copies no fog that ends under 10 blocks (Blindness's) and keeps its last copy, the open air's say. In both
     * cases, with Voxy drawing, the end Voxy copies is held a float step inside the gate, and Voxy leaves its terrain
     * out, as vanilla draws nothing there. A close fog after the sphere's is not held: Armada's hook in Voxy's blit
     * fogs that terrain by it ({@link #otherTerrainFog}). With Voxy's option on, a fog that reaches the gate is not
     * held: Voxy fogs that terrain by it. A close one still is, as Voxy's copy is then an older fog's.
     *
     * <p>Sodium's cloud set-up (clouds on) is a terrain set-up too, with a far plane of its own (8 times its cloud
     * distance), and its end can pass the render distance. It is held the same way, so Voxy never keeps a copy past its
     * gate under water, and its end goes back at the tail before the clouds are drawn. The status and the log line are
     * the world's set-up's only. It is told by its far plane: LevelRenderer's is the render distance, at least 32.
     */
    public static float holdVoxyUnderWater(final float start, final float end, final float far) {
        voxyWaterEnd = Float.NaN;
        final float gate = Minecraft.getInstance().gameRenderer.getRenderDistance();
        final boolean close = end < VOXY_COPIES_FROM && !voxyCopyIsSphere;
        final int voxyFog = voxyFogSwitch();
        // A fog that reaches the gate is held only with Voxy's option off. A close one is held with it on too:
        // Voxy never copies it, so its copy is an older fog's.
        if (!(close ? voxyFog >= 0 : end >= gate && voxyFog == 0) || !voxyDrawsItsTerrain()) {
            return Float.NaN;
        }
        voxyWaterEnd = end;
        voxyWaterHeld = Math.nextDown(gate);
        voxyWaterWorld = far == Math.max(gate, 32.0F);
        if (voxyWaterWorld) {
            swimMs = System.currentTimeMillis();
            swimStart = start;
            swimEnd = end;
            swimGate = gate;
            swimBack = false;
            if (!voxyWaterLogged) {
                voxyWaterLogged = true;
                LOGGER.info(String.format(Locale.ROOT, "Under water the fog ends at %.1f blocks, with a render "
                    + "distance of %.0f blocks. Armada holds the end Voxy copies just inside Voxy's gate, so Voxy "
                    + "should leave its distant terrain out. Logged once.", end, gate));
            }
        }
        return voxyWaterHeld;
    }

    /**
     * (N43) MixinFogRendererSubAir, at the tail of every fog set-up, after Voxy's copy: vanilla's end to write back
     * where this set-up's was held, or NaN. Only while the end is still the held one: a hook that wrote its own since
     * keeps it.
     */
    public static float releaseVoxyUnderWater(final float current) {
        final float end = voxyWaterEnd;
        voxyWaterEnd = Float.NaN;
        if (Float.isNaN(end) || current != voxyWaterHeld) {
            return Float.NaN;
        }
        if (voxyWaterWorld) {
            swimBack = true;
        }
        return end;
    }

    /**
     * (N43) One line for /vs sub-status: the world's fog set-up under water whose copy for Voxy was held in the last
     * 2 s. A swimmer's, or an effect's fog under water or in her pocket.
     */
    public static String describeSwimmer() {
        if (System.currentTimeMillis() - swimMs > 2_000L) {
            return "not in use";
        }
        final String fog = String.format(Locale.ROOT, "%.1f..%.1f (render distance %.0f blocks, %d chunks)", swimStart,
            swimEnd, swimGate, (int) (swimGate / 16.0F));
        if (!swimBack) {
            return "Voxy's distant terrain left out (its copy held just inside its gate), but vanilla's fog " + fog
                + " was not put back: another hook wrote its own end after Voxy";
        }
        return "vanilla's underwater fog kept, " + fog + "; Voxy's distant terrain left out (its copy held just inside "
            + "its gate)";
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
     * blocks, never past it.
     */
    private static String cutNote() {
        final int voxyFog = voxyFogSwitch(); // finds Voxy's fields for voxyDrawsItsTerrain
        final String lift = !voxyDrawsItsTerrain() ? "a higher render distance moves it out"
            : voxyLodFogEver ? NEXT_FRAME_LIFT
            : voxyFog == 0 ? "Armada could not fog Voxy's distant terrain: turn on Voxy's \"Enable render fog\" to "
                + "lift it"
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
        // (N41 round 6) The end was let past the render distance for Armada's fog on Voxy's distant terrain, and Voxy
        // draws that terrain: it skips its blit while its copy of this end is short of GameRenderer's render distance
        // (the same float compare).
        statusLods = maxEnd == Float.POSITIVE_INFINITY && voxyLodFogLive()
            && out[1] >= Minecraft.getInstance().gameRenderer.getRenderDistance();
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

    // region hull fog and sub surface fog (N45, N46)

    // The fog the ship the player stands aboard gets: none, the hull fog (a boat: her dry air is hull air), or the sub
    // surface fog (a submarine: on the client, a ship with dry sub air).
    private static final int AIR_NONE = 0;
    private static final int AIR_HULL = 1;
    private static final int AIR_SUB = 2;
    // (0.1.5) The same three for the shader fog's surface fogs ({@link ShaderFogOverlay}): {@link Aboard#flavour}.
    static final int ABOARD_NONE = AIR_NONE;
    static final int ABOARD_HULL = AIR_HULL;
    static final int ABOARD_SUB = AIR_SUB;
    /** How long a ship's water plane stands before it is looked for again. */
    private static final long PLANE_MS = 200L;
    /** The water colour's blend from one biome's to the next: vanilla's (FogRenderer.setupColor). */
    private static final float COLOUR_BLEND_MS = 5_000.0F;
    /** After this long without the pass the colour snaps to the biome's, as vanilla's does on going into water. */
    private static final long COLOUR_SNAP_MS = 1_000L;
    /** (N45/N46 round 2) How far a water plane is climbed to its top, at most. */
    private static final int PLANE_CLIMB = 64;
    // (N45/N46 round 2) The sea's mask: at most this many texels a side, this many read a frame, and a new one begun
    // after this long, or once the plane has moved this far.
    private static final int MASK_MAX = 192;
    private static final int MASK_READ_BUDGET = 4_096;
    private static final long MASK_MS = 1_000L;
    private static final double MASK_PLANE_MOVE = 0.1;

    private static final String NOTE_HULL_SEA = "hull fog: aboard her, a boat with hull air, at the hull fog's radius";
    private static final String NOTE_SUB_SEA = "sub surface fog: aboard her, not in her sub air, at the sub surface "
        + "fog's radius";
    private static final String REASON_OFF = "switched off";
    private static final String REASON_SHADERPACK = "a shaderpack is in use";
    private static final String REASON_FABULOUS = "Fabulous graphics";
    private static final String REASON_CAMERA_IN_WATER = "the camera is in the water";
    private static final String REASON_CAMERA_IN_FLUID = "the camera is in lava or powder snow";
    private static final String REASON_SUB_FOG = "the sub fog is on (camera under water in her air)";
    // (N45/N46 round 2) The same place with the sub fog switched off: still the sub fog's, never this one's.
    private static final String REASON_SUB_FOG_PLACE = "the camera is under water in her air: that is the sub fog's";
    private static final String REASON_EFFECT = "Blindness or Darkness";
    private static final String REASON_NOT_ABOARD = "not aboard a ship";
    private static final String REASON_SWIMMING = "not aboard a ship (in the water)";
    private static final String REASON_UNREAD = "she is still being read";
    private static final String REASON_NO_AIR = "she has no dry hull air or sub air";
    private static final String REASON_DRY = "she is not in water";
    private static final String REASON_ELSEWHERE = "the world is being drawn into another target";
    private static final String REASON_MASK = "the sea around her is still being read";

    // aboard()'s answer besides the flavour: the ship, her census of that air, and why there is none.
    private static LoadedShip aboardShip = null;
    private static Census aboardCensus = null;
    private static String aboardReason = null;
    // (0.1.5) And whether the camera itself (not the player's eye or feet) is in her dry air.
    private static boolean aboardCameraIn = false;
    // dryAirShipAt's answer besides the ship: the kind of dry air it found.
    private static Block scanKind = null;

    /** Each ship's water plane: the surface's height in the world (NaN for none), and when it was looked for. */
    private static final Long2ObjectOpenHashMap<double[]> PLANES = new Long2ObjectOpenHashMap<>();

    // (N45/N46 round 2) The sea's mask. The one in use (up on the GPU, or going up this frame: maskPending): its
    // corner in blocks, its texel size and width in texels, the camera and plane it was begun at, and when.
    private static boolean maskReady = false;
    private static boolean maskPending = false;
    private static int maskOriginX;
    private static int maskOriginZ;
    private static int maskScale;
    private static int maskSize;
    private static double maskCentreX;
    private static double maskCentreZ;
    private static double maskPlane;
    private static long maskBegunMs;
    // The one being read, into maskData (one byte a texel, row by row), up to texel buildIndex so far.
    private static ByteBuffer maskData = null;
    private static boolean building = false;
    private static int buildIndex;
    private static int buildOriginX;
    private static int buildOriginZ;
    private static int buildScale;
    private static int buildSize;
    private static int buildY;
    private static double buildCentreX;
    private static double buildCentreZ;
    private static double buildPlane;
    private static long buildBegunMs;
    // The pass's numbers for the mask in use and her box, a frame at a time.
    private static final float[] MASK_UNIFORM = new float[3];
    private static final float[] BOX_UNIFORM = new float[6];

    // The pass's own copy of vanilla's water colour blend (FogRenderer's statics are left alone).
    private static int colourTarget = -1;
    private static int colourPrevious = -1;
    private static long colourChangedMs = -1L;
    private static long colourLastMs = 0L;
    private static final float[] WATER_COLOUR = new float[3];

    // What the pass's last frame came to, for /vs sub-status: the flavour (if one was found), why it stood down (null:
    // it drew), the ship, her cells of that air, the camera's height over the water, the radius and the fog.
    private static long surfaceMs = 0L;
    private static int surfaceSeq = 0;
    private static int surfaceFlavour = AIR_NONE;
    private static String surfaceReason = null;
    private static long surfaceShip = -1L;
    private static int surfaceCells = 0;
    private static double surfaceAbove = 0.0;
    private static int surfaceChunks = 0;
    private static double surfaceRadius = 0.0;
    private static double surfaceStart = 0.0;
    private static double surfaceEnd = 0.0;
    // The same for the camera out in the sea (waterFog's share).
    private static long seaMs = 0L;
    private static int seaSeq = 0;
    private static int seaFlavour = AIR_NONE;
    private static long seaShip = -1L;
    private static int seaCells = 0;
    private static int seaChunks = 0;
    private static double seaRadius = 0.0;
    private static double seaStart = 0.0;
    private static double seaEnd = 0.0;
    /** The pass could not be built or drawn: it stays off until the game restarts. */
    private static boolean surfaceBroken = false;
    private static boolean surfaceErrorsChecked = false;
    private static boolean hullFogLogged = false;
    private static boolean subSurfaceFogLogged = false;

    /**
     * (N45/N46) Right before the world's translucent layer draws (MixinLevelRendererPocket, ahead of the pocket
     * occluder), with that layer's matrices and the camera position its sections are offset by: this frame's hull fog
     * or sub surface fog, for a camera in the open air -- a hold below or above the waterline, a sub's air above the
     * surface, the deck -- while the player stands aboard a ship in the water. Everything under the sea's surface is
     * fogged by her sphere as the sub fog would fog it from her air ({@link HullFogGl}). It stands down, and says why
     * in /vs sub-status, under a shaderpack or Fabulous graphics, with the camera in a fluid (vanilla's fog or waterFog
     * has it), the sub fog steered (the camera under water in her sub air), Blindness or Darkness, or when there is no
     * ship aboard, she is unread, has no dry air, is switched off or is not in water. (N45/N46 round 2) Also with the
     * camera under water in her sub air while the sub fog is switched off (still its place), and until the sea around
     * the camera has been read once.
     */
    public static void surfaceFog(final Matrix4f modelView, final Matrix4f projection, final double camX,
        final double camY, final double camZ) {
        // Iris draws the translucent layer a second time for its shadow map; nothing of this belongs in it.
        if (surfaceBroken || SubAirClient.renderingShadowPass()) {
            return;
        }
        try {
            surfaceFrame(modelView, projection, camX, camY, camZ);
        } catch (final Throwable t) {
            surfaceBroken = true;
            final String what = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            LOGGER.warn((surfaceFlavour == AIR_SUB ? "Sub surface fog" : "Hull fog") + " could not draw: " + what
                + ". It stays off until the game restarts.", t);
        }
    }

    private static void surfaceFrame(final Matrix4f modelView, final Matrix4f projection, final double camX,
        final double camY, final double camZ) {
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.gameRenderer == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (!EurekaConfig.CLIENT.getHullFog() && !EurekaConfig.CLIENT.getSubmarineSurfaceFog()) {
            surfaceStands(now, AIR_NONE, REASON_OFF);
            return;
        }
        if (SubAirClient.shaderPackInUse()) {
            surfaceStands(now, AIR_NONE, REASON_SHADERPACK);
            return;
        }
        // Fabulous graphics: the world's water goes into the level renderer's own target, not the main one.
        if (Minecraft.useShaderTransparency()) {
            surfaceStands(now, AIR_NONE, REASON_FABULOUS);
            return;
        }
        final Camera camera = mc.gameRenderer.getMainCamera();
        final FogType fluid = camera.getFluidInCamera();
        if (fluid != FogType.NONE) {
            surfaceStands(now, AIR_NONE, fluid == FogType.WATER ? REASON_CAMERA_IN_WATER : REASON_CAMERA_IN_FLUID);
            return;
        }
        // This frame's terrain fog took the sub fog's water branch: that one wins.
        if (SubAirClient.fogPocket()) {
            surfaceStands(now, AIR_NONE, REASON_SUB_FOG);
            return;
        }
        // (N45/N46 round 2) With the sub fog switched off that place is still its own: switched off means no fog there.
        if (SubAirClient.cameraSubmergedInPocket()) {
            surfaceStands(now, AIR_NONE, REASON_SUB_FOG_PLACE);
            return;
        }
        if (effectFog(camera)) {
            surfaceStands(now, AIR_NONE, REASON_EFFECT);
            return;
        }
        sweep(level, now);
        final int flavour = aboard(mc, level, now, true, null);
        if (flavour == AIR_NONE) {
            surfaceStands(now, AIR_NONE, aboardReason);
            return;
        }
        if (!flavourOn(flavour)) {
            surfaceStands(now, flavour, REASON_OFF);
            return;
        }
        final LoadedShip ship = aboardShip;
        final Census census = aboardCensus;
        final double plane = waterPlane(level, ship, now);
        if (Double.isNaN(plane)) {
            surfaceStands(now, flavour, REASON_DRY);
            return;
        }
        // What is fogged is the main target. If this layer is being drawn into anything else, the frame is left alone.
        final RenderTarget main = mc.getMainRenderTarget();
        if (!main.useDepth || main.width <= 0 || main.height <= 0
            || HullFogGl.boundDrawFramebuffer() != main.frameBufferId) {
            surfaceStands(now, flavour, REASON_ELSEWHERE);
            return;
        }
        // (N45/N46 round 2) The sea around the camera, a slice a frame: until it has been read once, nothing is drawn.
        // Nothing below stands down, so a mask read whole this frame goes up with this frame's pass.
        maskStep(mc, level, camX, camZ, plane, now);
        if (!maskReady) {
            surfaceStands(now, flavour, REASON_MASK);
            return;
        }
        final ShipTransform xform = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
        final Vector3d centre =
            xform.getShipToWorld().transformPosition(census.cx, census.cy, census.cz, new Vector3d());
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        final double hull = hullReach(ship, census) * scale;
        final double interior = census.reach * scale;
        final double cameraDistance = centre.distance(camX, camY, camZ);
        // Her inside stays clear: with the camera within her box (a block's grace) the start is held past her air.
        final AABBdc box = ship instanceof final ClientShip rs ? rs.getRenderAABB() : ship.getWorldAABB();
        final boolean inBox = camX >= box.minX() - 1.0 && camX <= box.maxX() + 1.0 && camY >= box.minY() - 1.0
            && camY <= box.maxY() + 1.0 && camZ >= box.minZ() - 1.0 && camZ <= box.maxZ() + 1.0;
        final int chunks = flavourChunks(flavour);
        // Nothing past the render distance is cut here: the pass fogs whatever is drawn, Voxy's terrain included.
        final double[] fog = SubFogSphere.fit(cameraDistance, hull, interior, chunks,
            EurekaConfig.CLIENT.getSubmarineFogCenterStrength(), EurekaConfig.CLIENT.getSubmarineFogEdgeStrength(),
            EurekaConfig.CLIENT.getSubmarineFogStart(), EurekaConfig.CLIENT.getSubmarineFogEnd(), inBox,
            Double.POSITIVE_INFINITY, SMOOTHSTEP_FOG);
        final double radius = chunks > 0 ? SubFogSphere.radius(hull, chunks) : 0.0;
        waterColour(mc, level, camX, camY, camZ, mc.getTimer().getGameTimeDeltaPartialTick(false));
        // (N45/N46 round 2) The mask in use, from the camera: its corner and its width in blocks.
        MASK_UNIFORM[0] = (float) (camX - maskOriginX);
        MASK_UNIFORM[1] = (float) (camZ - maskOriginZ);
        MASK_UNIFORM[2] = (float) (1.0 / ((double) maskSize * maskScale));
        // (N45/N46 round 2) A camera outside her box (third person, ship view) keeps her own volume clear: her hold
        // seen down a hatch is air. From inside it the start already holds past her air: an empty box, as before.
        if (inBox) {
            BOX_UNIFORM[0] = BOX_UNIFORM[1] = BOX_UNIFORM[2] = 1.0F;
            BOX_UNIFORM[3] = BOX_UNIFORM[4] = BOX_UNIFORM[5] = -1.0F;
        } else {
            BOX_UNIFORM[0] = (float) (box.minX() - camX);
            BOX_UNIFORM[1] = (float) (box.minY() - camY);
            BOX_UNIFORM[2] = (float) (box.minZ() - camZ);
            BOX_UNIFORM[3] = (float) (box.maxX() - camX);
            BOX_UNIFORM[4] = (float) (box.maxY() - camY);
            BOX_UNIFORM[5] = (float) (box.maxZ() - camZ);
        }
        surfaceFlavour = flavour; // a failure below names this fog
        final boolean checkErrors = !surfaceErrorsChecked;
        if (checkErrors) {
            HullFogGl.drainErrors();
        }
        // The scene's own fog, for what it already carries: the terrain fog this layer is drawn with.
        HullFogGl.draw(main.frameBufferId, main.getDepthTextureId(), main.width, main.height, modelView, projection,
            (float) (plane - camY), (float) fog[0], (float) fog[1], WATER_COLOUR, RenderSystem.getShaderFogStart(),
            RenderSystem.getShaderFogEnd(), RenderSystem.getShaderFogShape().getIndex(),
            maskPending ? maskData : null, maskSize, MASK_UNIFORM, BOX_UNIFORM);
        maskPending = false;
        if (checkErrors) {
            // A driver that refuses the depth copy (the two formats did not come out identical) says so only here.
            surfaceErrorsChecked = true;
            final int error = HullFogGl.takeError();
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error) + " in its first pass ("
                    + main.width + "x" + main.height + ")");
            }
        }
        surfaceStands(now, flavour, null);
        surfaceShip = ship.getId();
        surfaceCells = census.cells;
        surfaceAbove = camY - plane;
        surfaceChunks = chunks;
        surfaceRadius = radius;
        surfaceStart = fog[0];
        surfaceEnd = fog[1];
        if (flavour == AIR_HULL ? !hullFogLogged : !subSurfaceFogLogged) {
            if (flavour == AIR_HULL) {
                hullFogLogged = true;
            } else {
                subSurfaceFogLogged = true;
            }
            LOGGER.info(String.format(Locale.ROOT, "%s is on: aboard ship %d the sea is fogged from %.0f to %.0f "
                + "blocks (radius %d chunks).", flavour == AIR_HULL ? "Hull fog" : "Sub surface fog", ship.getId(),
                fog[0], fog[1], chunks));
        }
    }

    /** The pass's status for this frame: the flavour found (if any) and why it stood down, or null where it drew. */
    private static void surfaceStands(final long now, final int flavour, final String reason) {
        surfaceMs = now;
        surfaceSeq = settingsSeq;
        surfaceFlavour = flavour;
        surfaceReason = reason;
    }

    /**
     * (N45/N46) waterFog's answer where it has no sub of its own and the camera is not in a pocket -- the camera out
     * in the sea (third person) while the player stands aboard: a boat with hull air gets the hull fog, a submarine
     * the sub surface fog, each on its own switch (not the sub fog's) and radius, fitted as from outside her pocket.
     * [readShip] is the ship whose sub air census waterFog has already moved on in this call, or null. Null: vanilla's
     * sea. [subFogOff]: the sub fog is switched off. A player in a submarine's sub air or at her seat is then still
     * hers, and keeps vanilla's sea, as before: the sub surface fog is for a sub whose sub fog does not apply.
     */
    private static float[] aboardWaterFog(final float maxEnd, final boolean advanceRead, final LoadedShip readShip,
        final boolean subFogOff) {
        if (!EurekaConfig.CLIENT.getHullFog() && !EurekaConfig.CLIENT.getSubmarineSurfaceFog()) {
            return null;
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
        final int flavour = aboard(mc, level, now, advanceRead, readShip);
        if (flavour == AIR_NONE || !flavourOn(flavour)) {
            return null;
        }
        final LoadedShip ship = aboardShip;
        final Census census = aboardCensus;
        if (subFogOff && flavour == AIR_SUB && mc.player != null) {
            final LoadedShip air = subAirShipAt(level, mc.player.getEyePosition());
            final LoadedShip feet = air != null ? air : subAirShipAt(level, mc.player.position());
            final LoadedShip seat = VSGameUtilsKt.getShipMountedTo(mc.player);
            if ((feet != null && feet.getId() == ship.getId()) || (seat != null && seat.getId() == ship.getId())) {
                return null;
            }
        }
        final ShipTransform xform = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
        final Vector3d centre =
            xform.getShipToWorld().transformPosition(census.cx, census.cy, census.cz, new Vector3d());
        final Vector3dc scaling = xform.getShipToWorldScaling();
        final double scale = Math.max(Math.abs(scaling.x()), Math.max(Math.abs(scaling.y()), Math.abs(scaling.z())));
        final double hull = hullReach(ship, census) * scale;
        final double interior = census.reach * scale;
        final double camera = centre.distance(cam.x, cam.y, cam.z);
        final int chunks = flavourChunks(flavour);
        final double[] fog = SubFogSphere.fit(camera, hull, interior, chunks,
            EurekaConfig.CLIENT.getSubmarineFogCenterStrength(), EurekaConfig.CLIENT.getSubmarineFogEdgeStrength(),
            EurekaConfig.CLIENT.getSubmarineFogStart(), EurekaConfig.CLIENT.getSubmarineFogEnd(), false, maxEnd,
            SMOOTHSTEP_FOG);
        final double radius = chunks > 0 ? SubFogSphere.radius(hull, chunks) : 0.0;
        final float[] out = keep(fog, 0.0, ship.getId(), radius, camera, interior, maxEnd,
            flavour == AIR_HULL ? NOTE_HULL_SEA : NOTE_SUB_SEA);
        seaMs = statusMs;
        seaSeq = settingsSeq;
        seaFlavour = flavour;
        seaShip = ship.getId();
        seaCells = census.cells;
        seaChunks = chunks;
        seaRadius = radius;
        seaStart = out[0];
        seaEnd = out[1];
        return out;
    }

    /**
     * (N45/N46) The ship the player stands aboard and the fog she gets, for both fogs: none without a player, for a
     * spectator, or for a player in the water (a swimmer gets vanilla's sea). Aboard is, in order: her dry air (sub air
     * or hull air, in her RENDER pose) holding the player's eye, else feet; her seat; the ship last stood on, while the
     * player is inside her influence border. With dry sub air she is a submarine (AIR_SUB), else with dry hull air a
     * boat (AIR_HULL); each census is read here, a slice a call when [advance] ([readShip]: one whose sub air waterFog
     * has already moved on in this call). The ship, her census of that air, and the reason for none are left in
     * aboardShip, aboardCensus and aboardReason.
     */
    private static int aboard(final Minecraft mc, final ClientLevel level, final long now, final boolean advance,
        final LoadedShip readShip) {
        aboardShip = null;
        aboardCensus = null;
        aboardReason = REASON_NOT_ABOARD;
        aboardCameraIn = false;
        final LocalPlayer player = mc.player;
        if (player == null || player.isSpectator()) {
            return AIR_NONE;
        }
        // (N45/N46) Camera, eye or feet in her dry air come first, in the water or not: a ladder's or a trapdoor's cell
        // in a moonpool counts as her dry air for the camera (vanilla's water fog is off there), so her fog must hold.
        final Vec3 camPos = mc.gameRenderer == null ? null
            : ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        LoadedShip ship = camPos == null ? null : dryAirShipAt(level, camPos);
        aboardCameraIn = ship != null;
        if (ship == null) {
            ship = dryAirShipAt(level, player.getEyePosition());
        }
        if (ship == null) {
            ship = dryAirShipAt(level, player.position());
        }
        final Block airAt = ship == null ? null : scanKind;
        if (ship == null && player.isInWater()) {
            aboardReason = REASON_SWIMMING;
            return AIR_NONE;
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
            return AIR_NONE;
        }
        aboardShip = ship;
        final Block subAir = EurekaBlocks.INSTANCE.getSUB_AIR().get();
        final Block hullAir = EurekaBlocks.INSTANCE.getHULL_AIR().get();
        final boolean readSub = advance && (readShip == null || readShip.getId() != ship.getId());
        final Census sub = census(CENSUS, subAir, level, ship, now, readSub, airAt == subAir);
        if (sub == null) {
            aboardReason = REASON_UNREAD;
            return AIR_NONE;
        }
        if (sub.cells > 0) {
            aboardCensus = sub;
            aboardReason = null;
            return AIR_SUB;
        }
        final Census hull = census(HULL_CENSUS, hullAir, level, ship, now, advance, airAt == hullAir);
        if (hull == null) {
            aboardReason = REASON_UNREAD;
            return AIR_NONE;
        }
        if (hull.cells == 0) {
            aboardReason = REASON_NO_AIR;
            return AIR_NONE;
        }
        aboardCensus = hull;
        aboardReason = null;
        return AIR_HULL;
    }

    /** (0.1.5) {@link #aboardForPass}'s answer: the ship the player is aboard, and which surface fog is hers. */
    static final class Aboard {
        /** Null: aboard no ship ({@link #why} says why). */
        LoadedShip ship = null;
        /** ABOARD_NONE with a ship: she is still being read, or has no dry air ({@link #why}). */
        int flavour = ABOARD_NONE;
        String why = null;
        /** Her census of the dry air that decided her flavour, cells and all; null without a flavour. */
        Census census = null;
        /** Whether the camera itself (not the player's eye or feet) is in her dry air. */
        boolean cameraIn = false;
    }

    /**
     * (0.1.5) {@link #aboard}, for the shader fog's surface fogs: this fog's own pass stands down under a shaderpack
     * before it asks, so her reads are moved on here, once a frame. The census forgets old ships and a new world too.
     */
    static Aboard aboardForPass(final Minecraft mc, final ClientLevel level, final long now) {
        sweep(level, now);
        final Aboard out = new Aboard();
        out.flavour = aboard(mc, level, now, true, null);
        out.ship = aboardShip;
        out.why = aboardReason;
        out.census = aboardCensus;
        out.cameraIn = aboardCameraIn;
        return out;
    }

    /**
     * The ship whose dry air -- sub air or hull air -- holds this world position, judged in each ship's RENDER pose,
     * or null; sub air wins where two answer. The same test as {@link #subAirShipAt}, with the kind found left in
     * scanKind.
     */
    static LoadedShip dryAirShipAt(final ClientLevel level, final Vec3 pos) {
        final Block subAir = EurekaBlocks.INSTANCE.getSUB_AIR().get();
        final Vector3d local = SCAN_LOCAL;
        final BlockPos.MutableBlockPos cursor = SCAN_CURSOR;
        LoadedShip hullShip = null;
        Block hullKind = null;
        scanKind = null;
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

    private static boolean flavourOn(final int flavour) {
        return flavour == AIR_HULL ? EurekaConfig.CLIENT.getHullFog() : EurekaConfig.CLIENT.getSubmarineSurfaceFog();
    }

    /** The flavour's radius in chunks, held to what the sphere takes (a hand-edited config can hold anything). */
    private static int flavourChunks(final int flavour) {
        final int chunks = flavour == AIR_HULL ? EurekaConfig.CLIENT.getHullFogClarityChunks()
            : EurekaConfig.CLIENT.getSubmarineSurfaceFogClarityChunks();
        return Math.max(0, Math.min(SubFogSphere.MAX_CLARITY_CHUNKS, chunks));
    }

    /** Blindness and Darkness outrank water in vanilla's fog: with either on, the effect's own fog stands. */
    static boolean effectFog(final Camera camera) {
        return camera.getEntity() instanceof final LivingEntity living
            && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
    }

    /**
     * (N45/N46) The height in the world of the sea's surface she floats in, or NaN when she is not in water: the
     * server's waterline scan (SubAir.findWaterline), on the client. Nine columns over her RENDER box -- its middle and
     * its sides, half a block in -- each read down from a block over her top to a block under her keel: the first
     * water from the top is the surface there, climbed to its top (64 blocks at most) where her top is under water
     * already. The highest of them is hers, so a dry patch an assembly left under her middle does not count. Looked
     * for again every 200 ms.
     *
     * <p>(N45/N46 round 2) Only water she actually floats in: a fall of water is passed over and never climbed, and a
     * column counts only where its water runs on down to her keel's block. A lone waterlogged block, a pond on a cliff,
     * a waterfall or a step of a river in one of her columns is not the sea; with no column left, no plane.
     */
    static double waterPlane(final ClientLevel level, final LoadedShip ship, final long now) {
        double[] plane = PLANES.get(ship.getId());
        if (plane != null && now - (long) plane[1] < PLANE_MS) {
            return plane[0];
        }
        final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
        final int top = (int) Math.ceil(box.maxY()) + 1;
        final int bottom = (int) Math.floor(box.minY()) - 1;
        // (N45/N46 round 3) Her keel: the middle of her lowest voxel layer in the render pose, not the heeled box's
        // lowest corner (her voxel box's max is exclusive). Where she is afloat it is the block her keel is in, however
        // near its top she rides, so a lone source a block over the sea is never hers. Where she rests on something
        // it takes six tenths of slack, and water at her keel's height must then be two deep (no bucket on the beach).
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
        final int[] xs = {(int) Math.floor(box.minX() + 0.5), (int) Math.floor((box.minX() + box.maxX()) * 0.5),
            (int) Math.floor(box.maxX() - 0.5)};
        final int[] zs = {(int) Math.floor(box.minZ() + 0.5), (int) Math.floor((box.minZ() + box.maxZ()) * 0.5),
            (int) Math.floor(box.maxZ() - 0.5)};
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        double best = Double.NaN;
        // (0.1.5) Whether that surface has air over it (openPlane).
        boolean open = false;
        for (final int x : xs) {
            for (final int z : zs) {
                for (int y = top; y >= bottom; y--) {
                    FluidState fluid = level.getFluidState(cursor.set(x, y, z));
                    // (N45/N46 round 2) A fall of water (a waterfall through her column) is no surface: read on under.
                    if (!stillWater(fluid)) {
                        continue;
                    }
                    int surfaceY = y;
                    if (y == top) {
                        // Her top is under water: climb to the last water block, (N45/N46 round 2) never up a fall.
                        for (int step = 0; step < PLANE_CLIMB; step++) {
                            if (!stillWater(level.getFluidState(cursor.set(x, surfaceY + 1, z)))) {
                                break;
                            }
                            surfaceY++;
                        }
                        fluid = level.getFluidState(cursor.set(x, surfaceY, z));
                    }
                    // (N45/N46 round 2) The sea she floats in runs down to her keel's block at least. Water that stops
                    // short of it (a lone waterlogged block, a pond on a cliff) is not hers: the column does not count.
                    boolean reaches = true;
                    for (int below = surfaceY - 1; below >= keel; below--) {
                        if (!stillWater(level.getFluidState(cursor.set(x, below, z)))) {
                            reaches = false;
                            break;
                        }
                    }
                    if (reaches && (surfaceY < keel || (surfaceY == keel && !keelWet))
                        && !stillWater(level.getFluidState(cursor.set(x, surfaceY - 1, z)))) {
                        // (round 3) Water at or under the keel of a ship not afloat in it (a hull on land over a
                        // waterlogged block): two deep at least.
                        reaches = false;
                    }
                    if (reaches) {
                        cursor.set(x, surfaceY, z);
                        final double surface = surfaceY + fluid.getHeight(level, cursor);
                        if (Double.isNaN(best) || surface > best) {
                            best = surface;
                            open = false;
                        }
                        open |= surface == best && level.getBlockState(cursor.set(x, surfaceY + 1, z)).isAir();
                    }
                    break;
                }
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

    /** (N45/N46 round 3) Standing water: a source (the sea, a lake, river water, a waterlogged block, kelp). */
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
     * (N45/N46 round 2) The sea around the camera at the plane's height, for the pass: one texel for s x s columns,
     * read at its middle one, 255 where the world holds water at floor(plane - 0.5), 0 for land or a chunk not loaded.
     * Centred on the camera out to the render distance, at most 192 texels a side; read chunk by chunk, 4096 texels a
     * frame, into maskData. Once read whole it becomes the one in use and goes up with this frame's pass (maskPending).
     * A new read is begun when the camera has moved two texels from the one in use's centre, the plane has moved more
     * than a tenth of a block, a second has passed, or the render distance has changed; the one in use stays meanwhile.
     */
    private static void maskStep(final Minecraft mc, final ClientLevel level, final double camX, final double camZ,
        final double plane, final long now) {
        if (maskPending) {
            return; // read whole, and still to go up
        }
        final int half = mc.options.getEffectiveRenderDistance() * 16;
        final int scale = Math.max(1, (2 * half + MASK_MAX - 1) / MASK_MAX);
        final int size = (2 * half + scale - 1) / scale;
        // A read begun under another render distance or plane is begun again.
        if (building && (scale != buildScale || size != buildSize || Math.abs(plane - buildPlane) > MASK_PLANE_MOVE)) {
            building = false;
        }
        if (!building) {
            final boolean due = !maskReady || scale != maskScale || size != maskSize
                || Math.hypot(camX - maskCentreX, camZ - maskCentreZ) >= 2.0 * maskScale
                || Math.abs(plane - maskPlane) > MASK_PLANE_MOVE || now - maskBegunMs >= MASK_MS;
            if (!due) {
                return;
            }
            if (maskData == null) {
                maskData = BufferUtils.createByteBuffer(MASK_MAX * MASK_MAX);
            }
            building = true;
            buildIndex = 0;
            buildScale = scale;
            buildSize = size;
            // Its corner on whole texels, so that a texel always covers the same columns.
            buildOriginX = Math.floorDiv(Mth.floor(camX) - half, scale) * scale;
            buildOriginZ = Math.floorDiv(Mth.floor(camZ) - half, scale) * scale;
            buildY = Mth.floor(plane - 0.5);
            buildCentreX = camX;
            buildCentreZ = camZ;
            buildPlane = plane;
            buildBegunMs = now;
        }
        final ByteBuffer data = maskData;
        final int total = buildSize * buildSize;
        final int end = Math.min(total, buildIndex + MASK_READ_BUDGET);
        final var chunks = level.getChunkSource();
        int chunkX = Integer.MIN_VALUE;
        int chunkZ = Integer.MIN_VALUE;
        LevelChunk chunk = null;
        for (int texel = buildIndex; texel < end; texel++) {
            // The column at the texel's middle; row by row along z, each row along x.
            final int x = buildOriginX + (texel % buildSize) * buildScale + buildScale / 2;
            final int z = buildOriginZ + (texel / buildSize) * buildScale + buildScale / 2;
            if (x >> 4 != chunkX || z >> 4 != chunkZ) {
                chunkX = x >> 4;
                chunkZ = z >> 4;
                chunk = chunks.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
            }
            final boolean water = chunk != null && chunk.getFluidState(x, buildY, z).is(FluidTags.WATER);
            data.put(texel, water ? (byte) 0xFF : (byte) 0);
        }
        buildIndex = end;
        if (end < total) {
            return; // the rest next frame; the one in use stands meanwhile
        }
        building = false;
        maskPending = true;
        maskReady = true;
        maskOriginX = buildOriginX;
        maskOriginZ = buildOriginZ;
        maskScale = buildScale;
        maskSize = buildSize;
        maskCentreX = buildCentreX;
        maskCentreZ = buildCentreZ;
        maskPlane = buildPlane;
        maskBegunMs = buildBegunMs;
    }

    /**
     * (N45/N46) The sea's fog colour into WATER_COLOUR, as vanilla's FogRenderer.setupColor works it out for a camera
     * in water, without calling it (that rewrites the fog colour the sky and clouds take, and its biome blend): the
     * water fog colour of the biome at the camera, blended over 5 s from the last by the pass's own copy of vanilla's
     * blend (snapped after a second without the pass, as vanilla's snaps on going into water), darkened near the
     * bottom of the world and by a boss's darkening. No water vision: the eye is in the air.
     */
    private static void waterColour(final Minecraft mc, final ClientLevel level, final double camX, final double camY,
        final double camZ, final float partialTick) {
        final long now = Util.getMillis();
        if (now - colourLastMs > COLOUR_SNAP_MS) {
            colourChangedMs = -1L;
        }
        colourLastMs = now;
        final int biome = level.getBiome(BlockPos.containing(camX, camY, camZ)).value().getWaterFogColor();
        if (colourChangedMs < 0L) {
            colourTarget = biome;
            colourPrevious = biome;
            colourChangedMs = now;
        }
        final float blend = Mth.clamp((now - colourChangedMs) / COLOUR_BLEND_MS, 0.0F, 1.0F);
        final float r = Mth.lerp(blend, colourPrevious >> 16 & 0xFF, colourTarget >> 16 & 0xFF);
        final float g = Mth.lerp(blend, colourPrevious >> 8 & 0xFF, colourTarget >> 8 & 0xFF);
        final float b = Mth.lerp(blend, colourPrevious & 0xFF, colourTarget & 0xFF);
        float red = r / 255.0F;
        float green = g / 255.0F;
        float blue = b / 255.0F;
        if (colourTarget != biome) {
            colourTarget = biome;
            colourPrevious = Mth.floor(r) << 16 | Mth.floor(g) << 8 | Mth.floor(b);
            colourChangedMs = now;
        }
        float depth = ((float) camY - level.getMinBuildHeight()) * level.getLevelData().getClearColorScale();
        if (depth < 1.0F) {
            depth = Math.max(depth, 0.0F);
            depth *= depth;
            red *= depth;
            green *= depth;
            blue *= depth;
        }
        final float darken = mc.gameRenderer.getDarkenWorldAmount(partialTick);
        if (darken > 0.0F) {
            red = red * (1.0F - darken) + red * 0.7F * darken;
            green = green * (1.0F - darken) + green * 0.6F * darken;
            blue = blue * (1.0F - darken) + blue * 0.6F * darken;
        }
        WATER_COLOUR[0] = red;
        WATER_COLOUR[1] = green;
        WATER_COLOUR[2] = blue;
    }

    /** (N45) One line for /vs sub-status: what the hull fog's last frame came to. */
    public static String describeHull() {
        return describeAboard(AIR_HULL);
    }

    /** (N46) One line for /vs sub-status: what the sub surface fog's last frame came to. */
    public static String describeSurface() {
        return describeAboard(AIR_SUB);
    }

    private static String describeAboard(final int flavour) {
        if (!flavourOn(flavour)) {
            return "not in use (" + REASON_OFF + ").";
        }
        // (0.1.5) Under a shaderpack it never draws, whatever was just set: its counterpart there is the one to look at.
        if (SubAirClient.shaderPackInUse()) {
            return "not in use (a shaderpack is in use: see Shader " + (flavour == AIR_HULL ? "hull fog" : "sub fog 2")
                + ").";
        }
        final String air = flavour == AIR_HULL ? "hull air" : "sub air";
        final long now = System.currentTimeMillis();
        final boolean passRecent = now - surfaceMs <= 2_000L;
        final boolean drawn = passRecent && surfaceReason == null && surfaceFlavour == flavour;
        // The camera out in the sea: waterFog carried it, and the pass stood down for that.
        if (!drawn && now - seaMs <= 2_000L && seaFlavour == flavour) {
            if (seaSeq != settingsSeq) {
                return "changed, it applies from the next frame (run /vs sub-status again to see it).";
            }
            return String.format(Locale.ROOT, "on, ship %d (%d cells of %s), the camera out in the sea (the water fog "
                + "carries it), %s, fog %.1f..%.1f.", seaShip, seaCells, air, radiusText(seaChunks, seaRadius),
                seaStart, seaEnd);
        }
        if (surfaceBroken) {
            return "not in use (it could not draw: off until the game restarts).";
        }
        if (!passRecent) {
            return "not in use (nothing drawn lately).";
        }
        if (surfaceSeq != settingsSeq) {
            return "changed, it applies from the next frame (run /vs sub-status again to see it).";
        }
        if (drawn) {
            return String.format(Locale.ROOT, "on, ship %d (%d cells of %s), camera %.1f blocks %s the water, %s, fog "
                + "%.1f..%.1f.", surfaceShip, surfaceCells, air, Math.abs(surfaceAbove),
                surfaceAbove >= 0.0 ? "above" : "below", radiusText(surfaceChunks, surfaceRadius), surfaceStart,
                surfaceEnd);
        }
        if (surfaceFlavour != AIR_NONE && surfaceFlavour != flavour) {
            return flavour == AIR_HULL ? "not in use (she is a submarine: see Vanilla sub surface fog)."
                : "not in use (she is a boat with hull air: see Vanilla hull fog).";
        }
        return "not in use (" + surfaceReason + ").";
    }

    private static String radiusText(final int chunks, final double radius) {
        return chunks > 0 ? String.format(Locale.ROOT, "radius %d chunks (%.0f blocks)", chunks, radius)
            : "radius 0 chunks (the plain sea fog)";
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

    /**
     * (N45) The same for one kind of dry air, [kind], kept in [map]: sub air in CENSUS, hull air in HULL_CENSUS.
     * [inHerAir]: the camera, eye or feet stands in her dry air of that kind.
     */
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
            // Sub air (or, N45, hull air) that is doing its job: a hull going down keeps its blocks but lets the sea in
            // (SubAir.isDry).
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
            PLANES.clear();
            // (N45/N46 round 2) And the last world's ship aboard, and its sea's mask: none until the new one is read.
            aboardShip = null;
            aboardCensus = null;
            maskReady = false;
            maskPending = false;
            building = false;
            censusLevel = new WeakReference<>(level);
        }
        if (now - lastSweepMs < 10_000L) {
            return;
        }
        lastSweepMs = now;
        CENSUS.values().removeIf(c -> now - c.usedMs > FORGET_MS);
        HULL_CENSUS.values().removeIf(c -> now - c.usedMs > FORGET_MS);
        PLANES.values().removeIf(p -> now - (long) p[1] > FORGET_MS);
    }

    // endregion
}
