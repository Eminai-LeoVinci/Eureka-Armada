package org.valkyrienskies.eureka.fabric.client;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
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
import org.valkyrienskies.eureka.armada.SubFogSphere;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

/**
 * (0.1.5) The shader fog: under an Iris shaderpack, the sea seen from inside a submerged hull, or through a hull from
 * over the water, aboard her or from outside, fogged by Armada itself,
 * in any pack and with nothing needed from the pack. The vanilla fogs ({@link SubFogClient},
 * {@link HullFogClient}) stand down under a pack and are left exactly as they are; this is their counterpart there,
 * drawn over the pack's finished frame by {@link ShaderFogGl}.
 *
 * <p>A frame of it comes from three hooks. {@link #frameBegins}, at the head of GameRenderer.renderLevel, drops the
 * last frame's capture. {@link #captureBeforeTranslucent}, right before the world's translucent layer (first in
 * MixinSodiumWorldRendererPocket, before the pocket occluder masks the live depth), decides whether and how this frame
 * is fogged and copies the depth as it stands: copy A, the opaque world, her solids and the solid hand, with no water
 * and no glass. {@link #drawAfterLevel}, once LevelRenderer.renderLevel has returned and Iris has drawn its final pass
 * into the main target, draws.
 *
 * <p>(The glass route) Copy A holds no glass because VS2 draws the ships' glass after the world's water under a pack.
 * While that route of its is off (its renderShipTranslucentViaShaderpack switched off, or given up after a failure) the
 * glass is drawn before the capture and writes depth: copy A would take a window for a wall and the fog would end at
 * it. So every mode stands down then ({@link ShaderFogHide#routeOff}), and the camera in a sub's air is left to the
 * pack's own underwater look where nothing else makes her windows read as sea ({@link #standsIn}, which
 * MixinCameraSubAir asks).
 *
 * <p>The fog goes by distance and her own geometry only, never by what the pack drew or how it lit a pane. Along each
 * pixel's ray, the part that lies outside the box of her dry air grown by a block (her glass shell), up to the opaque
 * hit, is sea, and fogs by per-channel Beer-Lambert toward the sea colour. Her glass, an open door and the far view
 * (the sky, distant terrain, the surface seen from below) are one rule. Voxy's distant terrain is a hit like any other,
 * by its own depth ({@link ShaderFogVoxy}). While she lies at the surface the sea ends at its surface; once she is well
 * under, an opaque hit above the water's plane outside every hull, an island through the surface, is wholly fogged, and
 * her own parts above the water are spared through her whole block box.
 *
 * <p>(The shader sub fog, /vs shader-sub-fog) Its range and strength mirror the vanilla sub fog's command, with saved
 * values of their own. The first shaderSubFogStart blocks of sea along a ray, nearest first, stay clear; past them it
 * is wholly the sea colour by shaderSubFogEnd less shaderSubFogStart blocks of sea, and the plain sea's absorption per
 * block is the approved look's (0.25 of the base, over 96 blocks) scaled by 96 over that length, so start 0 and end
 * 96 are that look exactly and a nearer end is murkier. Her clarity sphere, the vanilla sub fog's sphere (so many chunks
 * past her hull, centred on the middle of her sub air), thins it as the vanilla fogs' does: a point is fogged a share as
 * much as in the plain sea at the same distance, shaderSubFogCenterStrength percent at the sphere's centre, rising in a
 * straight line to shaderSubFogEdgeStrength at its edge and past it to the plain sea. All three colours then take the
 * depth of plain sea that fogs green that much, so they stay on the approved curve. One rule on both sides of the plane
 * and through the dive ({@link #diveShare}): at the surface the shader sub fog 2's radius and shaderFogColor by day, going
 * over into the shader sub fog's radius and the sea's colour at that depth as she goes under, past the same
 * start. In both, a sea clearer than the approved look's is wholly its colour by where drawing ends, the render distance
 * or the end of Voxy's distant terrain, faded in over vanilla's own ramp there (a tenth of it, 4 to 64 blocks): a clear
 * sea never shows the seabed up to the loaded world's edge and stops there in a line. shaderSubFog off stands both down whole: no fog, no glass redraw, the pack's glass not
 * kept out, the pack's own look (the hull light, ShaderFogHullLight, keeps its own switch), as the vanilla sub fog
 * switched off leaves its place to no other fog.
 *
 * <p>Stage 1 is the camera dived in her sub air: it reads no fluid and the world at it is water. Mode 1 while her shell
 * is wholly under the water (with shaderSubFog on). Mode 2 while her shell reaches above it (a surfaced sub's
 * lower deck): the shader's camera-under-the-plane branch, which fogs up to the surface and needs nothing past copy A.
 * A camera that rises just out of the water in her air keeps mode 2 while it is under {@value #UNDER_PLANE_KEEP} over
 * her plane, or higher for under {@value #UNDER_PLANE_HOLD_MS} ms, so a bob at the waterline never flickers her glass
 * between the pack's and Armada's. A swimmer's fog is the pack's own; mode 3 draws a dived sub's glass for the swimmer,
 * and no fog.
 *
 * <p>(The surface fogs: the shader sub fog 2, /vs shader-sub-fog2, and the shader hull fog, /vs shader-hull-fog) Seen
 * from outside, up to four ships at once, the nearest hole in the water first ({@link #seeHoles}), or aboard her with the camera not under water in her sub air, as the vanilla sub surface fog and hull fog take it (the ship by
 * {@link SubFogClient#aboardForPass}): a submarine's rooms above the surface, her bridge and her deck, or a boat with
 * hull air, in her hold under the waterline, in her cabins and on her deck. Each has its own switch and its own clarity
 * sphere's radius; the start, the end and the strengths are the shader sub fog's. Both are mode 2 (a sub wholly under
 * the water, the camera in a dry patch of the world inside her: mode 1). With the camera under the plane, in her dry
 * shell, that is the branch above. With the camera over the plane only the sea seen through her is fogged: a ray that
 * goes under the plane inside her dry shell, where the pocket occluder took the pack's water surface out, from there on
 * to what it hits. Copy B, the depth right after the world's translucent layer ({@link #afterWorldTranslucent}), tells
 * those pixels from the ones that still have the pack's surface (over her side, a moonpool), which are left to the pack.
 * So a frame from above needs the occluder's mask and that copy, and stands down without either, as it does where no ray
 * could pass (her shell wholly over or wholly under the plane), or with the camera at the edge of the loaded chunks,
 * where VS2 can have Voxy draw alone and the world has no water to go by. While they can draw, a camera rising through the plane
 * in her sub air goes from the one fog to the other without a step: the plane's height reaches the shader with its sign,
 * and her sphere and the sea's colour are the same on both sides of it. So the hold above is not needed; with the shader sub fog 2 off, it is as it was. Her glass is drawn again for
 * these two only where it is needed ({@link #hideWanted}): with the camera under the plane a ship whose glass is all
 * above the water keeps the pack's; from over it all of the glass that looks onto the sea is read and drawn again, over
 * the pack's own. One ship's is: the panes of the others in view are left as the pack drew them.
 *
 * <p>With no pack it costs two reflective Iris calls a frame (the shadow pass, the pack) and does no GL. A failure
 * turns it off until the game restarts, with one WARN; /vs sub-status tells what its last frame came to. Render
 * thread only.
 *
 * <p>(The glass redraw) The fog replaces the pack's finished pixel by how much sea lies behind it, so dived, where the
 * sea behind a pane is thick (the sky through her roof, the open sea ahead), her glass went to flat sea colour. In modes
 * 1 and 2 her translucent blocks (clear glass and panes among them) are drawn again over the fog
 * ({@link ShaderFogGlass} keeps the mesh, {@link ShaderFogGl} draws it), back to front from the camera (re-sorted as
 * the camera moves in her space), so a far pane's frame lines never lie over a near pane's. Under the plane (mode 2,
 * her top above the water) as dived: without it the fog took the pack's glass lines below the waterline into the sea
 * colour, and the glass's own sea ends at the surface there, as the fog's does. Blended over the pack's own glass by
 * the fog amount, the glass in the frame switched between two renderings of the same pane along whatever stood behind
 * it (a near kelp showed light through a window bar that was dark over the far sea), and the pack's sky reflections
 * stayed on her floor glass, since an overlay can not take the pack's glass back out of a finished frame. So, whenever
 * the redraw can stand in for everything of hers in the translucent pass, the pack is kept from drawing it at all
 * ({@link ShaderFogHide}: her blocks are taken out of VS2's draw of the ships' glass) and her glass is drawn by plain
 * alpha over the fogged frame, as the vanilla sub fog draws it. That takes: her whole block box meshed and current,
 * nothing in it the mesh can not draw (water, a translucent block that is not a model), and the last captured frame's
 * glass drawn (so a draw hook that stops landing never leaves her without glass). Otherwise her shell's glass is
 * blended over the pack's by the fog amount, as before, and /vs sub-status says why. shaderFogGlass switches the redraw
 * and the keeping out together, shaderFogGlassBrightness brightens it. Dived, while the hull light has her meshes lit
 * by the sea ({@link ShaderFogHullLight}), the redrawn glass's faces that look out into the sea take its level, as her
 * hull's do; under the plane it has none of her. A failure of the glass turns the glass alone off until the game
 * restarts, with one WARN; the fog goes on.
 *
 * <p>(Mode 3, the swimmer) Seen from the sea, a dived sub's glass was a mirror in the pack: her shipyard blocks carry
 * sky light 15, so the pack lit her glass as open sky and gave it its sky and cloud reflections (a bright sky over a
 * wavy horizon on her sides, the dark seabed under it), and what stood behind her glass looked wrong through it. With
 * the camera in the water (the pack's own underwater look fogs the whole view, so no fog pass is drawn), the nearest
 * dived sub with sub air whose block box lies within the render distance (160 blocks at most) has her glass drawn again
 * by Armada, the pack kept from drawing hers under exactly mode 1's conditions: plain alpha, fogged toward the sea
 * colour ({@link #swimFogColour}) by the swimmer's curve (shaderFogSwimEnd) over its whole distance from the camera,
 * and its faces that look out into the sea lit with their sky light held to the world's at her shell's centre (the
 * sea's light, not her shipyard's open sky; while the hull light has her meshes lit by the sea,
 * {@link ShaderFogHullLight}, the level it took); faces that look into her dry air keep her shipyard's, as the pack
 * lights her inside walls beside them.
 * Her opaque hull keeps the pack's lighting. Swimming in through her door goes from mode 3 to mode 1 on the same ship
 * and mesh, the pack's glass kept out through it. Her dry inside seen through the glass is fogged by the pack as if it
 * were sea, a little more than it should be; that is the pack's, and left as it is. While the pack's glass of hers can
 * not be kept out, nothing is drawn: her glass is the pack's, as before, and /vs sub-status says why.
 *
 * <p>(The fog colour) The sea colour follows the depth and the pack. While the camera swims under a pack (near a sub or
 * not), at least {@value #MEASURE_MIN_DEPTH} blocks under the surface over it, every {@value #MEASURE_EVERY} frames or
 * so the pack's own underwater colour is measured off its finished frame where the view looks out level to the open sea
 * ({@link ShaderFogGl#measure}, read back without a wait), and kept for the session by the world's sky light at the
 * camera, 0 to 15 (the light that reaches the water there: 15 at the surface, one less a block down, 0 from about 15
 * blocks down; packs darken their water by it as well). Each measurement is divided by the day's brightening when it
 * was taken (the curve shaderFogDayBrightness drives, at the level's own depth, 15 less its sky light), so the table
 * holds the night's colour, folded in smoothly, and reading it multiplies by the day's brightening now at that same
 * depth. Dived (mode 1) the world's sky light at the camera (the world there is the sea) picks the colour: measured
 * there, between the nearest measured levels on either side, or the nearest one on one side carried over by the
 * model's depth term. Swimming (mode 3) her glass fogs toward the latest measurements, read the same way. With nothing
 * measured, the model: shaderFogColor, brightened by day, times mix(shaderFogDepthMin, 1, sky light / 15).
 * shaderFogMeasure off is the model alone. Her shell reaching above the water (mode 2, the surface fogs with it) the
 * colour is shaderFogColor brightened by day, going over into the depth's own as she goes under ({@link #diveColour}).
 * The table is one world's and one load of one pack's: another world, another pack or a reload empties it.
 */
@Environment(EnvType.CLIENT)
public final class ShaderFogOverlay {

    private ShaderFogOverlay() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ShaderFogOverlay");

    private static final int MODE_OFF = 0;
    /** Mode 1: the camera dived in her sub air, her shell wholly under the water. */
    private static final int MODE_DIVED = 1;
    /**
     * Mode 2: her shell reaches above the water. The camera dived in her sub air, or (the surface fogs) aboard her, under
     * the plane or over it.
     */
    private static final int MODE_UNDER_PLANE = 2;
    /** Mode 3, the swimmer: the camera in the sea near a dived sub, her glass seen from outside and drawn alone. */
    private static final int MODE_SWIMMER = ShaderFogGl.MODE_SWIMMER;

    // Which fog a frame is: the mode says how its rays are worked out, this whose switch, sphere and status line it goes
    // by. None in mode 3 (her glass alone).
    private static final int FOG_NONE = 0;
    private static final int FOG_SUB = 1;
    /** The shader sub fog 2: aboard a submarine, the camera not under water in her sub air, or seen from outside. */
    private static final int FOG_SUB2 = 2;
    /** The shader hull fog: aboard a boat with hull air, or seen from outside. */
    private static final int FOG_HULL = 3;

    /** A swimmer's sub is looked for this far out at most, in blocks from the camera to her block box. */
    private static final double SWIM_RANGE = 160.0;
    /** The sub a swimmer had last frame keeps her until another is this many blocks nearer: no flipping between two. */
    private static final double SWIM_STICKY = 8.0;
    /** The swimmer's extinction per block is this over shaderFogSwimEnd, all three channels alike. */
    private static final double SWIM_EXTINCTION = 3.0;
    /** Her glass's sky light follows the world's at her with this time constant, in seconds, so a step never pops. */
    private static final double SKY_SECONDS = 0.5;

    // The base absorption per block of sea, red, green and blue (the look test's Water_Absorb). The plain sea takes it
    // times APPROVED_STRENGTH x APPROVED_LENGTH over the shader sub fog's length (its end less its start): the approved
    // look's strength (0.25) over its length (96 blocks) exactly at start 0, end 96, murkier for a nearer end.
    private static final double ABSORB_RED = 0.392389;
    private static final double ABSORB_GREEN = 0.108329;
    private static final double ABSORB_BLUE = 0.0660636;
    private static final double APPROVED_STRENGTH = 0.25;
    private static final double APPROVED_LENGTH = 96.0;
    /** The shader sub fog's length (end less start) is held to this at least, in blocks (a hand-edited config). */
    private static final double MIN_FOG_LENGTH = 1.0;
    private static final String DEFAULT_COLOUR = "1D3554";
    /** Her shell's top this far under the plane, or farther, counts as wholly under the water (the hull light too). */
    static final double DIVED_MARGIN = 0.5;
    // (The world's edge) Vanilla's own fog at the render distance (FogRenderer.setupFog, its render distance start and
    // end): it starts this share of the distance short of it, held to these blocks. The distance is taken as this much
    // at least.
    private static final double EDGE_RAMP_SHARE = 0.1;
    private static final double EDGE_RAMP_MIN = 4.0;
    private static final double EDGE_RAMP_MAX = 64.0;
    private static final double EDGE_MIN_DISTANCE = 32.0;
    // Where that ramp goes when it is not to apply ({@link #edgeFades}): past anything drawn, so it takes nothing off.
    private static final float NO_EDGE_FROM = 1.0e8F;
    private static final float NO_EDGE_TO = 2.0e8F;
    /**
     * (The shader sub fog, mode 2) With the shader sub fog 2 not there to go on with, the plane less the camera's height
     * is held at least this, so the shader takes its camera-under-the-plane branch.
     */
    private static final double MIN_PLANE_HEIGHT = 0.01;
    /**
     * (Mode 2's hold) Under the plane, a camera risen out of the water's top block in her sub air stays in mode 2 while
     * it is less than this over her water plane: the block test steps at that block's top, the plane does not.
     */
    private static final double UNDER_PLANE_KEEP = 0.3;
    /** (Mode 2's hold) And for this long once it is higher, before the frame stands down. */
    private static final long UNDER_PLANE_HOLD_MS = 250L;
    /** (The surface fogs) Sodium takes a section to be this much larger each way when it asks how near it is. */
    private static final double SECTION_PAD = 1.0;
    /** How far the top of a still sea lies under its level, in blocks. */
    private static final double SURFACE_DROP = 1.0 / 9.0;
    /** (The pack's own light) How far to each side of the eye the light at the surface is looked for, in blocks. */
    private static final double EYE_LIGHT_REACH = 4.0;
    /** The plane's height for no plane at all. */
    private static final float NO_PLANE = 1.0e9F;
    /**
     * (The surface fogs) With the camera under the plane, her glass is meshed and drawn again once some of it is less than
     * this over it, in blocks.
     */
    private static final double GLASS_NEAR = 2.0;
    /** (The surface fogs) The eye still counts as in her dry air, for whose her glass is, this little over it or beside it. */
    private static final double HATCH_KEEP = 0.6;
    private static final double DOOR_KEEP = 0.4;
    /** (The surface fogs) The pack's glass comes back once nothing has kept it out for this long. */
    private static final long HIDE_HOLD_MS = 250L;
    /** (The surface fogs) And for this long while the camera is still in her dry air: longer than a wave keeps it up. */
    private static final long HIDE_HOLD_DRY_MS = 5_000L;
    /**
     * (The surface fogs) With none of her glass near the water, the pack's stays out only while the camera is less than
     * this over the plane, in blocks: a bob at the waterline never swaps it, a climb to her upper rooms gives it back.
     */
    private static final double HIDE_CAMERA_KEEP = 1.0;
    /**
     * (The dive) Surfaced she has the shader sub fog 2's sphere and shaderFogColor by day, whichever side of the plane the
     * camera is on; wholly under the water the shader sub fog's sphere and the sea's colour at that depth. The one goes
     * over into the other by how far her shell's top has gone under, over this many blocks: what the sky's light takes to
     * run out in the sea.
     */
    private static final double DIVE_BLOCKS = 16.0;
    /** (The dive) The sea's own colour takes this many: the seabed under her stays lit long after her shell has gone under. */
    private static final double DIVE_COLOUR_BLOCKS = 48.0;
    /** (The dive) That share follows with this time constant, in seconds: a wave, or a plane read anew, never steps it. */
    private static final double DIVE_SECONDS = 1.0;
    /** The clarity sphere's edge: past it the sea is the plain sea again over this share of the fog's length or its radius. */
    private static final double SPHERE_EASE_SHARE = 0.5;
    /** The sea colour follows a change of light or depth with this time constant, in seconds. */
    private static final double COLOUR_SECONDS = 1.0;
    /** After this long without a capture the colour snaps to where it should be instead. */
    private static final long COLOUR_SNAP_MS = 1_000L;
    // The day's brightening: the share of it still there deep down, and the depth over which it falls to that share.
    private static final double DEEP_DAY_SHARE = 0.35;
    private static final double DAY_FADE_BLOCKS = 24.0;
    /** The game's own sky light factor at night, clear, rain or thunder: the day is taken from there up to 1. */
    private static final double NIGHT_SKY_FACTOR = 0.24;
    /** The game's own sky light level at night and by day, in clear weather. A lightning flash does not change it. */
    private static final double NIGHT_SKY_LEVEL = 4.0;
    private static final double DAY_SKY_LEVEL = 15.0;
    /** The factor's day this far above the level's is a lightning flash: without one it is never above it. */
    private static final double FLASH_MARGIN = 0.02;
    /** The day may rise this much a second at most, so a flash at dusk or dawn does not blink the sea either. */
    private static final double DAY_RISE_PER_SECOND = 0.5;

    // (The fog colour) The pack's own underwater colour, measured while swimming.
    /** Sky light levels, 0 to 15: the measured table's entries. */
    private static final int SKY_LEVELS = 16;
    /** A measurement is begun at most every this many frames (one at a time: the last one's readback is awaited). */
    private static final int MEASURE_EVERY = 10;
    /** The camera at least this many blocks under the water's surface over it, or nothing is measured. */
    private static final double MEASURE_MIN_DEPTH = 4.0;
    /** The water over the camera is counted this many blocks up at most. */
    private static final int MEASURE_SCAN_BLOCKS = 64;
    /** An opaque hit farther than this share of the render distance still counts as open sea. */
    private static final double MEASURE_FAR_SHARE = 0.85;
    /** Open-sea samples of the grid's at least, or the measurement is dropped. */
    private static final int MEASURE_MIN_SAMPLES = 32;
    /** Each measurement moves its sky light's entry this share of the way to it (the first one sets it). */
    private static final double MEASURE_SMOOTHING = 0.2;
    /** The model's depth term is taken as at least this when it divides (carrying a measured level over to another). */
    private static final double MIN_DEPTH_TERM = 0.05;

    // Where the sea colour came from (the status line): the model (nothing measured that applies, or measuring off),
    // measured at the camera's sky light, between two measured levels, or the nearest measured level carried over by
    // the model's depth term (each smoothed, mode 3 the latest: colourLatest); or, under the plane (mode 2, a surfaced
    // sub's lower deck), shaderFogColor brightened by day alone, as before the colour followed the depth.
    private static final int SOURCE_MODEL = 0;
    private static final int SOURCE_MODEL_OFF = 1;
    private static final int SOURCE_MEASURED = 2;
    private static final int SOURCE_BETWEEN = 4;
    private static final int SOURCE_CARRIED = 5;
    private static final int SOURCE_PLAIN = 6;
    /** Captures in a row never drawn before the draw hook counts as missing. */
    private static final int MISSED_DRAW_WARN = 120;
    /** The status line tells a frame this recent, or none. */
    private static final long STATUS_FRESH_MS = 2_000L;

    private static final String REASON_OFF = "switched off";
    private static final String REASON_NO_PACK = "no shaderpack in use (the vanilla fogs have it)";
    private static final String REASON_FABULOUS = "Fabulous graphics";
    private static final String REASON_NO_LEVEL = "no world";
    private static final String REASON_GLASS_ROUTE = "VS2 draws ships' glass before the world's water (its "
        + "after-the-water glass route is off): the pack's own look has it";
    private static final String REASON_EFFECT = "Blindness or Darkness";
    private static final String REASON_CAMERA_IN_FLUID = "the camera is in lava or powder snow";
    // The camera reads water (mode 3's place): why her glass is not drawn for a swimmer this frame.
    private static final String REASON_SWIM_GLASS_OFF = "swimming, and shaderFogGlass is off: the pack's own underwater "
        + "look has it, her glass included";
    private static final String REASON_SWIM_LEGACY = "the camera reads water in a sub's air (the legacy underwater "
        + "look): the pack's own underwater look has it";
    private static final String REASON_SWIM_NONE = "swimming, with no sub that has sub air near (within the render "
        + "distance, 160 blocks at most): the pack's own underwater look has it";
    private static final String REASON_SWIM_READING = "swimming, and the ships near are still being read";
    private static final String REASON_SWIM_NOT_DIVED = "swimming, and no sub near is dived (each one's shell reaches "
        + "above the water, or she is not in it): the pack's own underwater look has it";
    // The swimmer's sub found, and her glass can not be kept from the pack for a lasting reason: nothing of hers is read,
    // meshed or captured for it, since mode 3 would draw nothing (describe() adds the details).
    private static final String REASON_SWIM_GLASS_BROKEN = "swimming near a dived sub, and the glass redraw is broken: "
        + "her glass is the pack's";
    private static final String REASON_SWIM_UNAVAILABLE = "swimming near a dived sub, and the pack can not be kept from "
        + "drawing her glass: her glass is the pack's";
    private static final String REASON_SWIM_OVER_CAP = "swimming near a dived sub whose block box is over the cap of "
        + ShaderFogGlass.MAX_BOX_CELLS + " cells, so the pack can not be kept from drawing her glass: her glass is the "
        + "pack's";
    private static final String REASON_SWIM_OVER_FACES = "swimming near a dived sub whose block box's glass is over "
        + ShaderFogGlass.MAX_FACES + " faces, so the pack can not be kept from drawing her glass: her glass is the "
        + "pack's (her whole box is tried again every minute)";
    private static final String REASON_SUB_FOG_OFF = "the camera is under water in a sub's air, and shaderSubFog is off "
        + "(/vs shader-sub-fog false): the pack's own look (but for the hull light, /vs shader-fog hull-light, which "
        + "keeps its own switch)";
    // (The surface fogs) Why neither has the frame, besides SubFogClient's own answer to who is aboard what.
    private static final String REASON_SUB2_OFF = "aboard a submarine, and shaderSubFog2 is off (/vs shader-sub-fog2 "
        + "false): the pack's own look";
    private static final String REASON_HULL_OFF = "aboard a boat with hull air, and shaderHullFog is off (/vs "
        + "shader-hull-fog false): the pack's own look";
    private static final String REASON_DRY = "she is not in water";
    private static final String REASON_NO_WORLD_DEPTH = "the camera is above the water, and the depth right after the "
        + "world's water can not be taken (its hook in Sodium's draw is not reached: see the log)";
    private static final String REASON_NO_MASK = "the camera is above the water, and the pack's water is not kept out of "
        + "her (the pocket occluder or its shaderpack mask is off or has failed, see the Pocket occluder line: /vs "
        + "sub-occluder on, /vs sub-occluder mask true)";
    private static final String REASON_NOT_LOADED = "the camera is above the water, at or past the edge of the loaded "
        + "chunks";
    private static final String REASON_NOTHING_THROUGH = "no sea can be seen through her from here (her dry air is all "
        + "above the water, or all under it with the camera over it)";
    private static final String REASON_OUTSIDE_HER = "the camera is lower than the water and not in her dry air";
    private static final String REASON_NO_HOLE = "aboard no ship, and none in view has dry air across the water's surface "
        + "with its fog on";
    private static final String REASON_NOT_DIVED = "the camera is not under water in a sub's air, and the shader sub fog 2 "
        + "and the shader hull fog are off";
    private static final String REASON_NO_SHIP = "no ship's sub air at the camera";
    private static final String REASON_NO_BOX = "her block box is not known yet";
    private static final String REASON_NO_DEPTH = "the main target has no colour or no depth to read";
    private static final String REASON_TARGET_CHANGED = "the main target changed between the capture and the draw";

    // Why the glass redraw was not drawn in a captured frame (null: it was). Every mode draws it: under the plane (mode
    // 2) as dived.
    private static final String GLASS_OFF = "switched off";
    private static final String GLASS_DEBUG = "a debug view is on";
    private static final String GLASS_NO_CENSUS = "her dry air is not read yet";
    private static final String GLASS_TOO_LARGE = "her block box and shell are too large";
    private static final String GLASS_WAITING = "her blocks are being read";
    private static final String GLASS_EMPTY = "no glass aboard";
    private static final String GLASS_NOT_NEEDED = "none of her glass is under the water or near it: hers is the pack's";
    private static final String GLASS_TOO_MANY = "her glass has over " + ShaderFogGlass.MAX_FACES + " faces";
    /** The glass mesh and its GL buffers are let go after this long unused (the glass off, no sub near). */
    private static final long GLASS_IDLE_MS = 30_000L;

    // Whether, and if not why not, a frame keeps the pack's glass of hers out (ShaderFogHide): a code, worked into text
    // only for the status line and the log.
    private static final int HIDE_ON = 0;
    private static final int HIDE_NO_GLASS = 1;
    private static final int HIDE_UNAVAILABLE = 2;
    private static final int HIDE_OVER_CAP = 3;
    private static final int HIDE_MESH = 4;
    private static final int HIDE_UNMESHABLE = 5;
    private static final int HIDE_NOT_LANDED = 6;
    private static final int HIDE_NOT_SKIPPED = 7;
    private static final int HIDE_DRAW_SKIPPED = 8;
    private static final int HIDE_OVER_FACES = 9;
    private static final int HIDE_OUT_OF_VIEW = 10;
    private static final int HIDE_NOT_WANTED = 11;
    /** Armed frames in a row in which VS2's draw of the ships' glass never came to the hook before one WARN. */
    private static final int NOT_SKIPPED_WARN = 120;

    // A failure anywhere: off until the game restarts. The first-time GL error checks: copy A, the fog pass (modes 1 and
    // 2), and mode 3's glass-alone bracket, each counted as done only once the step it guards has run.
    private static boolean broken = false;
    private static String brokenReason = null;
    private static boolean captureErrorsChecked = false;
    private static boolean drawErrorsChecked = false;
    private static boolean swimErrorsChecked = false;

    // This frame: copy A taken and the numbers worked out, not yet drawn; and the target it was taken from, by its
    // textures (the objects, let go at the head of the next frame).
    private static boolean captured = false;
    // Copy B: the main pass's translucent layer has begun and the hook after it is still to come (layerOpen); whether
    // that hook came last frame, its first miss's log line, whether this frame wants the copy (the camera over the
    // plane), its own first-time GL error check, and how many frames wanted it and had none.
    private static boolean layerOpen = false;
    private static boolean worldHookSeen = false;
    private static boolean worldHookLogged = false;
    private static boolean worldWanted = false;
    // (The surface fogs) The ship the last frame was drawn aboard with the camera over the plane (-1: none).
    private static long abovePlaneShip = -1L;
    private static boolean worldErrorsChecked = false;
    private static long worldMissed = 0L;
    private static GpuTexture capturedColour = null;
    private static GpuTexture capturedDepth = null;
    private static int capturedWidth;
    private static int capturedHeight;
    private static final ShaderFogGl.Frame FRAME = new ShaderFogGl.Frame();
    /** Whether this overlay stands in for the pack's underwater look this frame: settled once, in frameBegins. */
    private static boolean standsIn = false;

    /** /vs shader-fog debug: 0 off, 1 the fog amount as grey, 2 which depth said what, 3 a tint by mode. Not saved. */
    private static int debugView = 0;

    // The sea colour, linear and smoothed, and when it last moved; and where it is going this frame.
    private static final double[] SEA = new double[3];
    private static long seaMs = 0L;
    private static boolean seaSet = false;
    private static final double[] SEA_TARGET = new double[3];
    // Where the last captured frame's sea colour came from (a SOURCE_ code), whether from the latest measurements (mode
    // 3) rather than the smoothed ones, the camera's world sky light it was for, and the measured levels it came from
    // (-1: none).
    private static int colourSource = SOURCE_MODEL;
    private static boolean colourLatest = false;
    private static int colourSky = -1;
    private static int colourFrom = -1;
    private static int colourTo = -1;
    // The day, 0 at night to 1, as this frame has it (dayFrame), whether lightning lights the sky in it, when it was
    // last worked out and in which world.
    private static double day = 0.0;
    private static boolean dayFlash = false;
    private static long dayMs = 0L;
    private static WeakReference<ClientLevel> dayLevel = new WeakReference<>(null);

    // (The fog colour) The measured table, by the world's sky light at the camera: the pack's open-sea colour under
    // water, linear, divided by the day's brightening when it was measured (so as at night), smoothed and the latest
    // alone, and how many measurements went into it. Session only, and one world's and one load of one pack's: the
    // world and the pack it was measured in (by identity, held weakly), and a change of either empties it
    // (tableOwner). Its generation is bumped whenever it is emptied, so a readback begun before is dropped.
    private static final double[][] MEASURED = new double[SKY_LEVELS][3];
    private static final double[][] LATEST = new double[SKY_LEVELS][3];
    private static final int[] MEASURED_COUNT = new int[SKY_LEVELS];
    private static int measureGeneration = 0;
    private static WeakReference<ClientLevel> measureLevel = new WeakReference<>(null);
    private static WeakReference<Object> measurePack = new WeakReference<>(null);
    // The measurement: a failure of its own (off until the game restarts, the fog going on with the model), its first
    // pass's GL error check, frames since the last one was due, whether this frame is to measure (settled in the
    // capture) and whether its copy A and matrices were taken for it, and its numbers from the capture: the sky light,
    // the day's brightening and the open-sea distance.
    private static boolean measureBroken = false;
    private static String measureBrokenReason = null;
    private static boolean measureErrorsChecked = false;
    private static int framesSinceMeasure = MEASURE_EVERY;
    private static boolean measureWanted = false;
    private static boolean measureCaptured = false;
    private static int measureSky = 0;
    private static double measureGain = 1.0;
    private static float measureFar = 0.0F;
    // The readback in flight: its sky light, day's brightening and table generation; and where it comes back to.
    private static int pendingSky = 0;
    private static double pendingGain = 1.0;
    private static int pendingGeneration = 0;
    private static final float[] MEASURE_OUT = new float[4];
    // For the status line and the log: measurements begun, taken into the table, dropped for too few open-sea samples,
    // readbacks given up, tables emptied for another world or another load of the pack; the last one taken (when, at
    // which sky light, its samples); why the last one due was not taken (null: it was); and the first one's log line.
    private static long measuresBegun = 0L;
    private static long measuresTaken = 0L;
    private static long measuresFew = 0L;
    private static long measuresLost = 0L;
    private static long tablesEmptied = 0L;
    private static long lastMeasureMs = 0L;
    private static int lastMeasureSky = -1;
    private static int lastMeasureSamples = 0;
    private static String measureSkip = null;
    private static boolean measureLogged = false;
    // shaderFogColor decoded: the text it came from, its linear colour, and whether that text was a colour at all.
    private static String referenceText = null;
    private static final double[] REFERENCE = new double[3];
    private static boolean referenceValid = true;

    // Counters for the status line, and the draw hook's watch.
    private static long framesCaptured = 0L;
    private static long framesDrawn = 0L;
    private static long missedDraws = 0L;
    private static long skippedDraws = 0L;
    private static int missedInARow = 0;
    private static boolean hookMissing = false;
    private static boolean hookMissingLogged = false;
    // A bit per fog and mode: the first frame of each has its line.
    private static int fogLogged = 0;
    private static boolean swimmerLogged = false;

    // What the last frame came to, for /vs sub-status: why it stood down (null: it captured), the mode, the ship, her
    // shell (her dry air's, or her whole box until her air is read) and its size, the plane and the camera's height.
    private static long statusMs = 0L;
    private static String statusReason = null;
    private static int statusMode = MODE_OFF;
    private static int statusFog = FOG_NONE;
    private static int statusCells = 0;
    private static long statusShip = -1L;
    private static boolean statusDryShell = false;
    private static int statusShellX = 0;
    private static int statusShellY = 0;
    private static int statusShellZ = 0;
    private static double statusPlane = Double.NaN;
    private static double statusCameraY = 0.0;
    // (The shader sub fog) The last captured frame's clarity sphere: the radius it was set to in chunks, its radius in
    // blocks (0: none drawn) and the camera's distance from its centre.
    private static int statusSphereChunks = 0;
    private static double statusSphereRadius = 0.0;
    // (The dive) How far she has gone from the surfaced look to the dived one, whose and as of when.
    private static double diveShare = 0.0;
    private static double diveColour = 0.0;
    private static long diveShip = -1L;
    private static long diveMs = 0L;
    private static double statusSphereCamera = 0.0;
    // (The shader fog's commands) Bumped by every /vs shader-fog and /vs shader-sub-fog command (settingsChanged), and
    // the count the last frame was captured or stood down under: the status line, printed by the command itself, then
    // tells a frame under the old settings instead of describing it.
    private static int settingsSeq = 0;
    private static int statusSeq = 0;
    // (Mode 2's hold) The ship the shader sub fog's last frame was under the plane in (-1: none), since when a held camera has
    // been UNDER_PLANE_KEEP or more over her plane (0: not), and whether the last captured frame was held.
    private static long underPlaneShip = -1L;
    private static long underPlaneHighSince = 0L;
    private static boolean statusHeld = false;
    // Mode 3's: how far the swimmer was from her block box, and the world's sky light at her shell's centre; and, when
    // it stood down for a lasting reason (REASON_SWIM_ the glass broken, the hook unavailable, over a cap), which ship
    // and her block box's cells.
    private static double statusSwimDistance = 0.0;
    private static int statusSkyLight = 15;
    private static long statusLastingShip = -1L;
    private static long statusLastingCells = 0L;

    // The swimmer's sub (mode 3): the one picked last frame (-1: none), kept while no other is SWIM_STICKY blocks
    // nearer; this frame's pick's census, water plane and distance; and why there was none.
    private static long swimShip = -1L;
    private static SubFogClient.Census swimCensus = null;
    private static double swimPlane = Double.NaN;
    private static double swimDistance = 0.0;
    private static String swimNoneReason = REASON_SWIM_NONE;
    // Her glass's sky light in mode 3, followed smoothly: the level now, for which ship, and when it last moved.
    private static double skyLevel = 15.0;
    private static long skyShip = -1L;
    private static long skyMs = 0L;

    // The glass redraw: a failure of its own (off until the game restarts, the fog going on), its first draw's GL error
    // check and log line, why the last captured frame did not draw it (null: it did) and its faces, frames it was drawn
    // in, and when and in which world its mesh was last kept up (to let it go when unused).
    private static boolean glassBroken = false;
    private static String glassBrokenReason = null;
    private static boolean glassErrorsChecked = false;
    private static boolean glassLogged = false;
    private static String glassReason = GLASS_OFF;
    private static int glassFaces = 0;
    private static long framesGlass = 0L;
    private static long glassUsedMs = 0L;
    private static WeakReference<ClientLevel> glassLevel = new WeakReference<>(null);

    // Keeping the pack's glass out: whether the last captured frame's glass was drawn (it waits for that), whether this
    // frame is armed and why not, whether the last drawn frame had it out and why not, frames drawn with it out, armed
    // frames in which her glass was out of view (the hook saw VS2's draw of the ships' glass, and nothing of hers in
    // it), armed frames in which that draw never reached the hook (in a row, for the WARN), and the log's once-only
    // lines (the first hidden frame in each mode, a bit per mode; the lasting reasons for not keeping it out each once,
    // a bit per HIDE_ code).
    private static boolean glassLanded = false;
    private static boolean hideArmed = false;
    private static int hideCode = HIDE_NO_GLASS;
    private static boolean statusHidden = false;
    private static int statusHideCode = HIDE_NO_GLASS;
    private static long framesHidden = 0L;
    private static long hideOutOfView = 0L;
    private static long hideNotSkipped = 0L;
    private static int notSkippedInARow = 0;
    private static int hideLoggedModes = 0;
    private static boolean notSkippedLogged = false;
    private static int notHiddenLogged = 0;
    // (The surface fogs) The ship whose glass is kept from the pack (-1: none), and when the camera was last in her dry
    // air: hideWanted.
    private static long hideShip = -1L;
    private static long hideDryMs = 0L;

    // Scratch: the render thread alone.
    private static final Matrix4d SCRATCH_PROJECTION = new Matrix4d();
    private static final Matrix4d SCRATCH_VIEW = new Matrix4d();
    private static final Matrix4d SCRATCH_SHIP = new Matrix4d();
    private static final Matrix4d SCRATCH_GLASS = new Matrix4d();
    private static final Matrix4d SCRATCH_CLIP = new Matrix4d();
    private static final Matrix4f SCRATCH_FLOAT = new Matrix4f();
    private static final Vector3d SCRATCH_CORNER = new Vector3d();
    private static final Vector3d SCRATCH_SPHERE = new Vector3d();
    private static final Vector3d SCRATCH_EYE = new Vector3d();
    private static final BlockPos.MutableBlockPos SCRATCH_POS = new BlockPos.MutableBlockPos();
    private static final FrustumIntersection VIEW = new FrustumIntersection();

    // (The surface fogs from outside) The ships whose holes in the pack's water this frame fogs besides the first one, or
    // with nobody aboard all of them: nearest first ({@link #seeHoles}).
    /** A ship drawn last frame counts this many blocks nearer, so two about as far never take turns. */
    private static final double HOLE_STICKY = 8.0;
    /** One with no windows comes after every one with some: a wooden hull shows no sea but through an open bottom. */
    private static final double HOLE_NO_WINDOW = 1.0e6;

    /** One ship the camera sees a hole of, and what its fog takes. */
    private static final class Seen {
        private LoadedShip ship;
        private ArmadaPocketOccluder.Hole hole;
        private double plane;
        private int fog;
        private double rank;
        private boolean inView;
        /** The camera itself is in her dry air. */
        private boolean dry;

        private void take(final Seen from) {
            ship = from.ship;
            hole = from.hole;
            plane = from.plane;
            fog = from.fog;
            rank = from.rank;
            inView = from.inView;
            dry = from.dry;
        }
    }

    private static final Seen[] SEEN = new Seen[ShaderFogGl.MAX_SHIPS];
    private static final Seen SEEN_NOW = new Seen();
    /** The ships of last frame's slots, the first one's first; -1 for none. */
    private static final long[] SLOT_SHIPS = new long[ShaderFogGl.MAX_SHIPS];

    static {
        for (int i = 0; i < SEEN.length; i++) {
            SEEN[i] = new Seen();
            SLOT_SHIPS[i] = -1L;
        }
    }

    private static int seenCount = 0;
    /** Whether the last captured frame's first ship was picked from outside, for the status line, and how many were drawn. */
    private static boolean statusOutside = false;
    private static int statusHoles = 0;

    // (The pack's own light) What a pack is told of the sky's light at an eye in a dived sub's air (eyeSkyLight).
    private static final int EYE_SKY_UNASKED = -2;
    private static final int EYE_SKY_OWN = -1;
    private static int eyeSky = EYE_SKY_UNASKED;
    /** Whether Iris has ever asked: without the hook the packs go on taking a dived sub for a cave. */
    private static boolean eyeSkyAsked = false;
    private static boolean eyeSkyBroken = false;

    // region frame

    /**
     * Head of GameRenderer.renderLevel: the last frame's capture is dropped, so a stale one never draws. One that was
     * never drawn is counted; {@value #MISSED_DRAW_WARN} in a row and the draw hook counts as missing, with one WARN.
     * A measurement's readback in flight is asked after here, once a frame, without a wait. Last, whether this overlay
     * stands in for the pack's underwater look is settled for the frame ({@link #standsIn}).
     */
    public static void frameBegins() {
        eyeSky = EYE_SKY_UNASKED;
        // Nothing of the last frame's keeping out carries over: a capture arms it again for its own frame.
        ShaderFogHide.frameBegins();
        hideArmed = false;
        if (framesSinceMeasure < MEASURE_EVERY) {
            framesSinceMeasure++;
        }
        // Before a readback is taken in: one begun in another world or under another load of the pack is dropped.
        if (measureHeld()) {
            tableOwner();
        }
        pollMeasurement();
        if (captured || measureCaptured) {
            // Its glass was never drawn: the pack's glass is not kept out until a draw lands again.
            glassLanded = false;
            missedDraws++;
            if (++missedInARow >= MISSED_DRAW_WARN && !hookMissing) {
                hookMissing = true;
                if (!hookMissingLogged) {
                    hookMissingLogged = true;
                    LOGGER.warn("Shader fog draw hook missing: " + MISSED_DRAW_WARN + " frames in a row were captured "
                        + "and never drawn. Another mod may redirect or wrap GameRenderer's call to "
                        + "LevelRenderer.renderLevel; the shader fog draws nothing while that lasts.");
                }
            }
        }
        captured = false;
        measureCaptured = false;
        worldWanted = false;
        if (layerOpen) {
            // The last frame's translucent layer began and the hook after it never came.
            layerOpen = false;
            worldHookSeen = false;
            if (!worldHookLogged && SubAirClient.shaderPackInUse()) {
                worldHookLogged = true;
                LOGGER.warn("Shader fog: the hook right after the world's translucent layer was not reached (another "
                    + "Sodium build, or a mod that replaces its draw). While that lasts, the shader sub fog 2 and the "
                    + "shader hull fog draw nothing with the camera above the water.");
            }
        }
        capturedColour = null;
        capturedDepth = null;
        // The glass mesh and its buffers go once unused for a while, or once the world they were built in is gone.
        if (ShaderFogGlass.held() || ShaderFogGl.glassAllocated()) {
            if (glassLevel.get() != Minecraft.getInstance().level
                || System.currentTimeMillis() - glassUsedMs > GLASS_IDLE_MS) {
                releaseGlass();
            }
        }
        // Once a frame, so the camera never changes its answer inside one: VS2's glass route is learned in the middle
        // of the frame, and a single frame of water read in her air starts a pack's slow "entered the water" fade.
        standsIn = EurekaConfig.CLIENT.getShaderFog() && !broken && !hookMissing && !ShaderFogHide.routeOff();
    }

    /**
     * Whether this overlay stands in for the pack's underwater look this frame: switched on, working, its draw hook
     * landing, and VS2's after-the-water glass route not off. MixinCameraSubAir asks: while it does, a camera in a
     * sub's air reads as air whether or not anything else makes her windows read as sea.
     */
    public static boolean standsIn() {
        return standsIn;
    }

    /** Whether this frame was captured and is still to be drawn: SubAirWindowHook keeps its window sheets hidden. */
    static boolean capturedThisFrame() {
        return captured;
    }

    /**
     * Right before the world's translucent layer draws (MixinSodiumWorldRendererPocket, first, ahead of the hull fog
     * and the pocket occluder, and never for the occluder's own second draw of the layer), with that layer's matrices
     * and the camera position its sections are offset by: whether this frame is fogged and how, worked out here where
     * the matrices are, and copy A taken. It stands down, saying why in /vs sub-status, when switched off, with no
     * shaderpack, under Fabulous graphics, while VS2's after-the-water glass route is off, with Blindness or Darkness,
     * with the camera in lava or powder snow or not dived in a sub's air, while her block box is unknown, and dived
     * (mode 1) with shaderSubFog off. With the camera in water (mode 3) it captures only for a dived sub's glass near
     * the swimmer, and stands down with shaderFogGlass off, under the legacy underwater look (water read in a sub's
     * air), with no dived sub near, and for a sub whose glass can not be kept from the pack for a lasting reason. A
     * swimmer's frame that is to measure the pack's underwater colour takes copy A and the matrices for that whether or
     * not her glass is drawn. Nothing at all in Iris's shadow pass, which is asked first.
     */
    public static void captureBeforeTranslucent(final Matrix4fc modelView, final Matrix4fc projection,
        final double camX, final double camY, final double camZ) {
        if (broken) {
            return;
        }
        try {
            capture(modelView, projection, camX, camY, camZ);
        } catch (final Throwable t) {
            fail("could not capture", t);
        }
    }

    /**
     * What a pack is told of the sky's light at the eye, 0 to 15 (MixinIrisEyeLightSubAir), or -1 to leave it the world's.
     * In a sub's dry air under the water packs are told the eye is dry (MixinCameraSubAir), and from about 15 blocks down
     * the world's sky light there is 0: a dry eye with no sky is a cave to them. They lay cave fog over the seabed, a haze
     * that comes in seconds after the dive, and take the sun off it. So while the shader sub fog stands in for the sea
     * between, they are told of the light at the sea's surface over the camera instead (shaderFogEyeLight at most, 0: the
     * world's own), so the look goes on from the surface into the dive; under a cave's roof it is dark there too, and
     * stays so. Worked out once a frame, at the first ask: Iris asks for every program.
     */
    public static int eyeSkyLight() {
        if (eyeSky == EYE_SKY_UNASKED) {
            eyeSkyAsked = true;
            eyeSky = EYE_SKY_OWN;
            if (!eyeSkyBroken) {
                try {
                    eyeSky = workOutEyeSky();
                } catch (final Throwable t) {
                    // The light alone: the fog goes on without it.
                    eyeSkyBroken = true;
                    LOGGER.warn("The light at the eye in a dived sub could not be worked out: packs go by the world's own, "
                        + "and may take her for a cave, until the game restarts", t);
                }
            }
        }
        return eyeSky;
    }

    /**
     * The height a pack is told the eye is at (MixinIrisEyeHeightSubAir): the sea's surface over it while it is told of the
     * light there ({@link #eyeSkyLight}), its {@code own} otherwise. A pack may take a dry eye's height in the light for the
     * water's surface once that eye goes in, as the Eclipse packs do: swimming out of a deep sub the sea around was then
     * lit as if its surface were at her door.
     */
    public static double eyeAltitude(final double own) {
        final ClientLevel level = Minecraft.getInstance().level;
        if (eyeSkyLight() < 0 || level == null) {
            return own;
        }
        // With no plane known lately the sea is taken to be open, as for the light.
        final boolean known = !Double.isNaN(statusPlane) && System.currentTimeMillis() - statusMs <= COLOUR_SNAP_MS;
        return Math.max(own, known ? statusPlane : level.getSeaLevel() - SURFACE_DROP);
    }

    private static int workOutEyeSky() {
        final int most = eyeLight();
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (most <= 0 || level == null || !level.dimensionType().hasSkyLight() || !standsIn
            || !EurekaConfig.CLIENT.getShaderSubFog() || EurekaConfig.CLIENT.getSubmarineShaderLegacyUnderwater()
            || !SubAirClient.cameraSubmergedInPocket()) {
            return EYE_SKY_OWN;
        }
        final Vec3 cam = ((CameraPositionDuck) mc.gameRenderer.getMainCamera()).vs_eureka$cameraPosition();
        // Her water's plane as the last captured frame had it; with none known lately the sea is taken to be open.
        final boolean known = !Double.isNaN(statusPlane) && System.currentTimeMillis() - statusMs <= COLOUR_SNAP_MS;
        if (!known || cam == null) {
            return most;
        }
        // The brightest of five columns: a narrow thing at the surface (a pier, a floe, a broken roof) is no cave.
        int sky = 0;
        for (int i = 0; i < 5; i++) {
            sky = Math.max(sky, skyLightAt(level, cam.x + (i == 1 ? EYE_LIGHT_REACH : i == 2 ? -EYE_LIGHT_REACH : 0.0),
                statusPlane + 1.0, cam.z + (i == 3 ? EYE_LIGHT_REACH : i == 4 ? -EYE_LIGHT_REACH : 0.0)));
        }
        return Math.min(most, sky);
    }

    private static int eyeLight() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderFogEyeLight(), 0, 15);
    }

    private static void capture(final Matrix4fc modelView, final Matrix4fc projection, final double camX,
        final double camY, final double camZ) {
        // First of all: Iris draws the translucent layer a second time for its shadow map, before the main pass. That
        // is not this frame's view, nothing here may touch it, and the main pass's own call says what this frame came
        // to.
        if (SubAirClient.renderingShadowPass()) {
            return;
        }
        layerOpen = true;
        worldWanted = false;
        FRAME.worldDepth = false;
        measureWanted = false;
        captureFrame(modelView, projection, camX, camY, camZ);
        // (The fog colour) A swimmer's frame due to measure: a captured frame has copy A and the matrices already, one
        // that stood down takes them for the measurement alone.
        if (measureWanted) {
            if (captured) {
                measureCaptured = true;
            } else {
                measureCapture(modelView, projection);
            }
        }
    }

    /**
     * Right after the world's translucent layer has drawn and the pocket occluder has put the depth back, before VS2 draws
     * the ships' glass (the restore's own hook, MixinSodiumWorldRendererPocket, never for the occluder's own second
     * draw of the layer): copy B, where this frame's capture asked for it. Nothing for any
     * pass but the one the capture opened.
     */
    public static void afterWorldTranslucent() {
        if (!layerOpen) {
            return;
        }
        layerOpen = false;
        worldHookSeen = true;
        if (!worldWanted || !captured || broken) {
            return;
        }
        try {
            copyB();
        } catch (final Throwable t) {
            fail("could not capture", t);
        }
    }

    /**
     * (The surface fogs) Why a camera over the water's plane can be shown nothing, or null when it can: copy B's hook must
     * have been reached, and the pack's water be kept out of her, since what is fogged from there is the sea seen where
     * that water was taken out.
     */
    private static String noSeaFromAbove() {
        return !worldHookSeen ? REASON_NO_WORLD_DEPTH : !ArmadaPocketOccluder.keepsSeaOut() ? REASON_NO_MASK : null;
    }

    /** (The surface fogs) The same with the chunks around the camera asked first: one out to go on, two to begin. */
    private static String cantSeeDown(final ClientLevel level, final double x, final double z) {
        return !loadedAround(level, x, z, abovePlaneShip >= 0L ? 1 : 2) ? REASON_NOT_LOADED : noSeaFromAbove();
    }

    /**
     * (The surface fogs, over the plane) Whether the chunks around the camera are loaded: two out each way to begin, one to
     * go on, as VS2 has it. It can have Voxy draw alone (the world's own water with everything else left out, and then no
     * water in front of the sea says nothing) from where one out is missing until two out are there again.
     */
    private static boolean loadedAround(final ClientLevel level, final double x, final double z, final int out) {
        final int chunkX = Mth.floor(x) >> 4;
        final int chunkZ = Mth.floor(z) >> 4;
        for (int dx = -out; dx <= out; dx++) {
            for (int dz = -out; dz <= out; dz++) {
                if (!level.getChunkSource().hasChunk(chunkX + dx, chunkZ + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void captureFrame(final Matrix4fc modelView, final Matrix4fc projection, final double camX,
        final double camY, final double camZ) {
        final long now = System.currentTimeMillis();
        if (!EurekaConfig.CLIENT.getShaderFog()) {
            stands(now, REASON_OFF);
            return;
        }
        if (!SubAirClient.shaderPackInUse()) {
            stands(now, REASON_NO_PACK);
            return;
        }
        if (Minecraft.useShaderTransparency()) {
            stands(now, REASON_FABULOUS);
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.gameRenderer == null) {
            stands(now, REASON_NO_LEVEL);
            return;
        }
        // (The glass route) Asked before the camera's fluid: with the route off the camera reads water in a sub's air,
        // and the legacy look would be named for it.
        if (ShaderFogHide.routeOff()) {
            stands(now, REASON_GLASS_ROUTE);
            return;
        }
        final Camera camera = mc.gameRenderer.getMainCamera();
        // Once a frame, whatever the frame comes to: every colour of it, and a measurement, goes by the same day.
        dayFrame(level, camera, mc.getDeltaTracker().getGameTimeDeltaPartialTick(false), now);
        if (SubFogClient.effectFog(camera)) {
            stands(now, REASON_EFFECT);
            return;
        }
        // The camera's fluid (MixinCameraSubAir): NONE in hull air, and in sub air while this overlay stands in, unless
        // the legacy underwater look is on; WATER for a swimmer.
        final FogType fluid = camera.getFluidInCamera();
        if (fluid == FogType.LAVA || fluid == FogType.POWDER_SNOW) {
            stands(now, REASON_CAMERA_IN_FLUID);
            return;
        }
        final Vec3 cam = ((CameraPositionDuck) camera).vs_eureka$cameraPosition();
        final boolean swimmer = fluid != FogType.NONE;
        LoadedShip ship = null;
        SubFogClient.Census census = null;
        double plane = Double.NaN;
        int fog = FOG_NONE;
        boolean held = false;
        // Whether the camera itself is in her dry air.
        boolean cameraDry = false;
        // (The surface fogs from outside) Her hole, where she was picked by it and nobody need be aboard her.
        ArmadaPocketOccluder.Hole hole = null;
        if (swimmer) {
            // (Mode 3) The camera in the sea: the pack's own underwater look fogs the view, and is left to. What is drawn
            // is a dived sub's glass seen from outside, the pack kept from drawing hers (its sky reflections made it a
            // mirror). Nothing of the fog's own switches but shaderFog and shaderFogGlass: it is glass, not fog.
            if (cam == null) {
                stands(now, REASON_SWIM_NONE);
                return;
            }
            // Water read in a sub's dry air is the legacy underwater look, asked for (or the camera's answer in the one
            // frame before this overlay stands in again): the pack's look everywhere, as before, and nothing of it is
            // measured (what the pack shows there is not the open sea's colour).
            final boolean legacy = SubFogClient.subAirShipAt(level, cam) != null;
            // (The fog colour) Whether this frame measures the pack's underwater colour, near a sub or not: settled
            // ahead of her glass's stand-downs, since it takes this frame's copy A either way (capture).
            measureWanted = !legacy && measureDue(level, camera, cam);
            if (!EurekaConfig.CLIENT.getShaderFogGlass()) {
                stands(now, REASON_SWIM_GLASS_OFF);
                return;
            }
            if (legacy) {
                stands(now, REASON_SWIM_LEGACY);
                return;
            }
            SubFogClient.sweep(level, now);
            ship = swimmerShip(mc, level, cam, now);
            if (ship == null) {
                stands(now, swimNoneReason);
                return;
            }
            // Read, known to hold sub air and her plane known: the pick's own.
            census = swimCensus;
            plane = swimPlane;
        } else if (SubAirClient.cameraSubmergedInPocket()) {
            // (The shader sub fog) Its place, whatever its switch says, as the vanilla one's is: switched off, no other fog
            // steps in. (The vanilla sub fog's own switch, submarineExteriorFog, is vanilla rendering's alone.)
            if (!EurekaConfig.CLIENT.getShaderSubFog()) {
                stands(now, REASON_SUB_FOG_OFF);
                return;
            }
            ship = cam == null ? null : SubFogClient.subAirShipAt(level, cam);
            if (ship == null) {
                stands(now, REASON_NO_SHIP);
                return;
            }
            underPlaneHighSince = 0L;
            // Her sub air, read a slice a frame while a read is under way (null until the first one is done), and the
            // water's plane (NaN: none).
            SubFogClient.sweep(level, now);
            census = SubFogClient.census(level, ship, now, true, true);
            plane = SubFogClient.waterPlane(level, ship, now);
            fog = FOG_SUB;
            cameraDry = true;
        } else {
            String why = REASON_NOT_DIVED;
            long read = -1L;
            // (The surface fogs) Why a camera over the water can be shown nothing at all, or null.
            final String blind = cantSeeDown(level, camX, camZ);
            // (The surface fogs) The ship the player is aboard, by the vanilla two's own rule, and which of the two is hers.
            if (EurekaConfig.CLIENT.getShaderSubFog2() || EurekaConfig.CLIENT.getShaderHullFog()) {
                final SubFogClient.Aboard aboard = SubFogClient.aboardForPass(mc, level, now);
                why = aboard.why;
                read = aboard.ship == null ? -1L : aboard.ship.getId();
                if (aboard.flavour != SubFogClient.ABOARD_NONE) {
                    final int hers = aboard.flavour == SubFogClient.ABOARD_HULL ? FOG_HULL : FOG_SUB2;
                    final double water = SubFogClient.waterPlane(level, aboard.ship, now);
                    why = !fogOn(hers) ? hers == FOG_HULL ? REASON_HULL_OFF : REASON_SUB2_OFF
                        : Double.isNaN(water) ? REASON_DRY : camY <= water ? null : blind != null ? blind
                            : ArmadaPocketOccluder.hole(read) == null && hideShip != read ? REASON_NOTHING_THROUGH : null;
                    if (why == null) {
                        ship = aboard.ship;
                        census = aboard.census;
                        plane = water;
                        fog = hers;
                        cameraDry = aboard.cameraIn;
                    }
                }
            }
            // (Mode 2's hold) With no surface fog to go on with, a camera that has just risen out of the water's top block
            // in her sub air, under the plane a moment ago (a bob, a wave, an eye at the top of the surface block), stays in
            // the shader sub fog's mode 2 a little: the block test steps where her plane does not, and every step would
            // switch her whole glass between the pack's and Armada's, each way back in beginning with a frame of both.
            if (fog == FOG_NONE && underPlaneShip >= 0L && EurekaConfig.CLIENT.getShaderSubFog()) {
                final LoadedShip in = cam == null ? null : SubFogClient.subAirShipAt(level, cam);
                if (underPlaneHeld(level, in, cam, now)) {
                    SubFogClient.sweep(level, now);
                    ship = in;
                    // Her read has been moved on already this frame if she is the one asked about above.
                    census = SubFogClient.census(level, in, now, in.getId() != read, true);
                    plane = SubFogClient.waterPlane(level, in, now);
                    fog = FOG_SUB;
                    held = true;
                    cameraDry = true;
                }
            }
            // (The surface fogs from outside) Aboard no ship, or one with nothing to fog: the pocket occluder cuts the pack's
            // water out of every hull across the surface, whoever is aboard, and the sea seen there is as bare from the
            // air, a dock, another deck. So the nearest such hole takes the frame, with the ship's own fog.
            if (fog == FOG_NONE && cam != null
                && (EurekaConfig.CLIENT.getShaderSubFog2() || EurekaConfig.CLIENT.getShaderHullFog())) {
                final Seen first = blind == null ? firstHole(mc, level, cam, modelView, projection, camX, camY, camZ, now)
                    : null;
                if (first != null) {
                    ship = first.ship;
                    hole = first.hole;
                    plane = first.plane;
                    fog = first.fog;
                    census = SubFogClient.airCensus(level, ship, hole.sub(), now);
                    cameraDry = first.dry;
                } else if (read < 0L) {
                    why = blind != null ? blind : REASON_NO_HOLE;
                }
            }
            if (fog == FOG_NONE) {
                stands(now, why);
                return;
            }
        }
        final AABBic vox = ship.getShipAABB();
        if (vox == null) {
            stands(now, REASON_NO_BOX);
            return;
        }
        if (swimmer) {
            final String lasting = swimLasting(level, ship, vox, now);
            if (lasting != null) {
                stands(now, lasting);
                return;
            }
        }
        final RenderTarget main = mc.getMainRenderTarget();
        if (!targetReadable(main)) {
            stands(now, REASON_NO_DEPTH);
            return;
        }

        // inverse(projection * model-view), worked in doubles from copies: the layer's matrices are shared. Only their
        // product is used, here and for the glass: the view bobbing is in the one or in the other (Iris moves it), and
        // together they take camera-relative world positions to the screen, so this takes the screen back to those.
        SCRATCH_PROJECTION.set(projection).mul(SCRATCH_VIEW.set(modelView)).invert();
        SCRATCH_FLOAT.set(SCRATCH_PROJECTION).get(FRAME.invProjView, 0);

        // Her space, less the corner of her block box: camera-relative world to her blocks. Worked in doubles, so the
        // numbers that reach the shader's floats are small (her shipyard lies millions of blocks out).
        final ShipTransform xf = ship instanceof final ClientShip cs ? cs.getRenderTransform() : ship.getTransform();
        final double rx = vox.minX();
        final double ry = vox.minY();
        final double rz = vox.minZ();
        SCRATCH_SHIP.translation(-rx, -ry, -rz).mul(xf.getWorldToShip()).translate(camX, camY, camZ);
        SCRATCH_FLOAT.set(SCRATCH_SHIP).get(FRAME.camToShip, 0);
        // Her whole block box, grown by one at the top: its max may be inclusive.
        final double hullMaxX = vox.maxX() - rx + 1.0;
        final double hullMaxY = vox.maxY() - ry + 1.0;
        final double hullMaxZ = vox.maxZ() - rz + 1.0;
        set(FRAME.hullMin, 0.0, 0.0, 0.0);
        set(FRAME.hullMax, hullMaxX, hullMaxY, hullMaxZ);
        // Her dry air's cells grown by one: the shell her glass stands in. Until her air has been read, her whole box,
        // which never fogs her cabin.
        final boolean dryShell = census != null && census.cells > 0;
        final double dryMinX;
        final double dryMinY;
        final double dryMinZ;
        final double dryMaxX;
        final double dryMaxY;
        final double dryMaxZ;
        if (dryShell) {
            dryMinX = census.minX - 1 - rx;
            dryMinY = census.minY - 1 - ry;
            dryMinZ = census.minZ - 1 - rz;
            dryMaxX = census.maxX + 2 - rx;
            dryMaxY = census.maxY + 2 - ry;
            dryMaxZ = census.maxZ + 2 - rz;
        } else if (hole != null) {
            dryMinX = hole.minX() - rx;
            dryMinY = hole.minY() - ry;
            dryMinZ = hole.minZ() - rz;
            dryMaxX = hole.maxX() - rx;
            dryMaxY = hole.maxY() - ry;
            dryMaxZ = hole.maxZ() - rz;
        } else {
            dryMinX = 0.0;
            dryMinY = 0.0;
            dryMinZ = 0.0;
            dryMaxX = hullMaxX;
            dryMaxY = hullMaxY;
            dryMaxZ = hullMaxZ;
        }
        set(FRAME.dryMin, dryMinX, dryMinY, dryMinZ);
        set(FRAME.dryMax, dryMaxX, dryMaxY, dryMaxZ);
        FRAME.shipCount = 1;

        // Wholly under the water, or her shell reaching above it: the highest of its corners in the world, and the lowest.
        final Matrix4dc shipToWorld = xf.getShipToWorld();
        double shellTop = Double.NEGATIVE_INFINITY;
        double shellBottom = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            shipToWorld.transformPosition(rx + ((corner & 1) == 0 ? dryMinX : dryMaxX),
                ry + ((corner & 2) == 0 ? dryMinY : dryMaxY), rz + ((corner & 4) == 0 ? dryMinZ : dryMaxZ),
                SCRATCH_CORNER);
            shellTop = Math.max(shellTop, SCRATCH_CORNER.y);
            shellBottom = Math.min(shellBottom, SCRATCH_CORNER.y);
        }
        final int mode;
        // The camera in her space: whether it is in her dry shell.
        SCRATCH_SHIP.transformPosition(0.0, 0.0, 0.0, SCRATCH_EYE);
        final boolean inShell = SCRATCH_EYE.x >= dryMinX && SCRATCH_EYE.x <= dryMaxX && SCRATCH_EYE.y >= dryMinY
            && SCRATCH_EYE.y <= dryMaxY && SCRATCH_EYE.z >= dryMinZ && SCRATCH_EYE.z <= dryMaxZ;
        final double open = SubFogClient.openPlane(ship);
        if (open > plane) {
            // Her water was followed up to a roof (a cave, a ledge, ice) or not all the way up a deep sea: taken for its
            // surface that would give her the surface's look, and a pack the dark there. The last surface she had air over
            // stands in, asked before the dived test: her top may lie at that roof.
            plane = open;
        } else if (plane != open && (swimmer || fog == FOG_SUB)) {
            // None seen yet (in under a roof from the start), and the camera is in the water she lies in: the sea's own.
            plane = Math.max(plane, level.getSeaLevel() - SURFACE_DROP);
        }
        final boolean dived = Double.isNaN(plane) || shellTop <= plane - DIVED_MARGIN;
        if (swimmer) {
            // Picked only dived (swimmerShip: this same test, her plane known), so her shell is wholly under it.
            mode = MODE_SWIMMER;
            FRAME.planeHeight = (float) (plane - camY);
        } else if (dived && (fog == FOG_SUB || fog == FOG_SUB2 && inShell && camY < plane)) {
            mode = MODE_DIVED;
            FRAME.planeHeight = Double.isNaN(plane) ? NO_PLANE : (float) Math.max(plane - camY, MIN_PLANE_HEIGHT);
        } else if (fog == FOG_SUB && (held || !fogOn(FOG_SUB2) || noSeaFromAbove() != null)) {
            // A surfaced sub's lower deck: the camera is held under the plane, so the shader fogs up to the surface.
            mode = MODE_UNDER_PLANE;
            FRAME.planeHeight = (float) Math.max(plane - camY, MIN_PLANE_HEIGHT);
        } else {
            // The same deck with the shader sub fog 2 to go on with once the camera is over the plane (the block test holds
            // a little past it), and the surface fogs themselves: the plane's height as it is, whichever side it is on.
            mode = MODE_UNDER_PLANE;
            FRAME.planeHeight = (float) (plane - camY);
        }
        if (fog == FOG_SUB2 || fog == FOG_HULL) {
            // Over the plane, no ray passes it inside a shell that does not lie across it: nothing would be fogged. But not
            // while her glass is kept from the pack (hideWanted): standing down would give all of it back on every bob, and
            // once her glass is clear of the water it is let go and this stands down. Under the plane, the sea begins at
            // her shell only for a camera in it: anywhere else that low and dry (a cave, a dock) there is air around it.
            if (camY >= plane ? hole == null && hideShip != ship.getId() && (shellBottom >= plane || shellTop <= plane)
                : !inShell) {
                stands(now, camY >= plane ? REASON_NOTHING_THROUGH : REASON_OUTSIDE_HER);
                return;
            }
        }
        FRAME.mode = mode;
        // (Mode 2's hold) Only the shader sub fog's own frame under the plane is held over into the next.
        underPlaneShip = fog == FOG_SUB && mode == MODE_UNDER_PLANE ? ship.getId() : -1L;
        statusHeld = held && mode == MODE_UNDER_PLANE;

        // (The shader sub fog) The plain sea's absorption from its range (the approved look's at start 0, end 96), its
        // clear start and its length; then her clarity sphere, the same on both sides of the plane and through the dive
        // (diveShare). Modes 1 and 2 read these; mode 3 fogs her glass by the swimmer's own numbers below.
        final double fogStart = subFogStart();
        final double fogLength = subFogLength();
        final double absorb = APPROVED_STRENGTH * APPROVED_LENGTH / fogLength;
        set(FRAME.extinction, absorb * ABSORB_RED, absorb * ABSORB_GREEN, absorb * ABSORB_BLUE);
        FRAME.fogStart = (float) fogStart;
        FRAME.fogLength = (float) fogLength;
        // (The dive) A submarine's alone: a boat's hold has the surfaced look, and a swimmer sees her from outside.
        final double dive = swimmer ? 1.0 : fog == FOG_HULL ? 0.0
            : diveShare(ship.getId(), plane - DIVED_MARGIN - shellTop, now);
        FRAME.dived = (float) dive;
        final int surfaced = fog == FOG_SUB && !fogOn(FOG_SUB2) ? fogChunks(FOG_SUB) : fogChunks(fog == FOG_SUB ? FOG_SUB2 : fog);
        final double clear = sphereFrame(ship, census, hole, xf, surfaced,
            fog == FOG_SUB2 ? fogChunks(FOG_SUB) : fogChunks(fog), dive, fogLength, camX, camY, camZ);
        final double renderDistance = worldEdge(mc);
        FRAME.waterReach = (float) renderDistance;
        FRAME.camInSection[0] = (float) (camX - Math.floor(camX / 16.0) * 16.0);
        FRAME.camInSection[1] = (float) (camY - Math.floor(camY / 16.0) * 16.0);
        FRAME.camInSection[2] = (float) (camZ - Math.floor(camZ / 16.0) * 16.0);
        // (The surface fogs from above) The other ships' holes in view, each with her own plane, shell and sphere.
        FRAME.shipPlane[0] = FRAME.planeHeight;
        double clearest = clear;
        if (mode == MODE_UNDER_PLANE && FRAME.planeHeight < 0.0F && fog != FOG_SUB) {
            otherHoles(mc, level, cam, ship, modelView, projection, camX, camY, camZ, fogLength, now);
            clearest = anotherSphere() ? 1.0 : clear;
        }
        rememberSlots(ship);
        // (Voxy's distant terrain) This frame's, if there is any: its own depth, which the fog then reads where vanilla's
        // has nothing, and how far out it goes. The world then does not end at the render distance, so the sea need not be
        // full there: the ramp moves out to where that terrain ends. The world's own water still ends at the render distance.
        // A swimmer's frame draws her glass alone and reads none.
        if (swimmer) {
            ShaderFogVoxy.none(FRAME);
        } else {
            ShaderFogVoxy.read(mc.levelRenderer, projection, modelView, main.width, main.height, camX, camY, camZ,
                renderDistance, FRAME);
        }
        // (The world's edge) How far out anything is drawn, and vanilla's own fog ramp short of it: a sea clearer than
        // the approved look's goes wholly to its colour there in modes 1 and 2. The approved look has no such ramp, so
        // 100 percent throughout draws exactly it (set in every mode, so the uniform always holds a ramp).
        if (edgeFades(clearest > 0.0)) {
            final double edge = Math.max(renderDistance, FRAME.voxyReach);
            // Where only her sphere asks for it and it goes with the dive, the ramp goes far out with it.
            final double in = edgeFades(false) ? 1.0 : Math.max(clearest, 1.0e-6);
            FRAME.worldEdge[0] = (float) ((edge - edgeRamp(edge)) / in);
            FRAME.worldEdge[1] = (float) (edge / in);
        } else {
            FRAME.worldEdge[0] = NO_EDGE_FROM;
            FRAME.worldEdge[1] = NO_EDGE_TO;
        }
        // The world's sky light at the camera picks the sea colour: in her sub air the world there is the sea, and a
        // swimmer is in it.
        final int sky = skyLightAt(level, camX, camY, camZ);
        if (swimmer) {
            // Her glass fogs as the pack's underwater fog stands in for: one curve for all three channels, wholly the
            // sea colour by shaderFogSwimEnd blocks.
            final double swimEnd = swimEnd();
            final double k = SWIM_EXTINCTION / swimEnd;
            set(FRAME.swimExtinction, k, k, k);
            FRAME.swimEnd = (float) swimEnd;
            swimFogColour(level, plane, camY, sky, now);
            // Her outer faces are lit by the sea, not the open sky her shipyard has: the world's sky light at her
            // shell's centre holds the redrawn glass's, on the faces that look out into the sea (ShaderFogGlass marks
            // the ones that look into her dry air, which keep her shipyard's light, as her inside walls do).
            shipToWorld.transformPosition(rx + (dryMinX + dryMaxX) * 0.5, ry + (dryMinY + dryMaxY) * 0.5,
                rz + (dryMinZ + dryMaxZ) * 0.5, SCRATCH_CORNER);
            FRAME.glassSkyMax = swimSkyLight(level, ship.getId(), now);
            // While the hull light has her meshes lit by the sea (ShaderFogHullLight), her redrawn glass takes the very
            // level her hull was meshed with, so the two step together instead of one following the world smoothly.
            final int hullSky = ShaderFogHullLight.appliedSky(ship.getId());
            if (hullSky >= 0) {
                FRAME.glassSkyMax = hullSky;
            }
        } else {
            // The swimmer's numbers are mode 3's: not read in modes 1 and 2. The glass's sky light is left as it is, but
            // dived (mode 1) while the hull light has her meshes lit by the sea: then the pack lights her hull's sea-
            // facing faces at that level, and her redrawn glass's sea-facing faces (a dome, a tower's or a fin's
            // windows outside her dry shell) take it too, as in mode 3. Faces into her dry air keep her shipyard's.
            // Under the plane her top is above the water, so the hull light has none of her.
            set(FRAME.swimExtinction, 0.0, 0.0, 0.0);
            FRAME.swimEnd = 1.0F;
            seaColour(level, plane, camY, sky, mode, fog == FOG_HULL ? 0.0 : diveColour, now);
            FRAME.glassSkyMax = 15.0F;
            if (mode == MODE_DIVED) {
                final int hullSky = ShaderFogHullLight.appliedSky(ship.getId());
                if (hullSky >= 0) {
                    FRAME.glassSkyMax = hullSky;
                }
            }
        }
        FRAME.linearBlend = EurekaConfig.CLIENT.getShaderFogLinearBlend();
        FRAME.debugView = debugView;
        // The glass redraw's share of the frame: its mesh kept up, and its matrices where the layer's are. Then whether
        // the pack is kept from drawing her glass this frame: decided here, before VS2 draws the ships' glass (after
        // the world's water). Then her faces put back to front for the camera, where any are to be drawn.
        // (The surface fogs) Both only where they are needed: with the camera under the plane, her glass near it or under it.
        final boolean always = swimmer || fog == FOG_SUB;
        final double lowestGlass = always ? Double.NEGATIVE_INFINITY
            : SubFogClient.lowestGlass(census, shipToWorld, plane + GLASS_NEAR);
        // (The hatch, a doorway) Once kept out, her glass stays so while the eye is just out of her dry air: a sway there
        // never swaps it.
        final boolean dry = cameraDry || hideShip == ship.getId() && cam != null && nearDryAir(level, ship, cam);
        final boolean hide = hideWanted(ship.getId(), always, dry, lowestGlass < plane,
            lowestGlass < plane + GLASS_NEAR || camY < plane + HIDE_CAMERA_KEEP, now);
        glassFrame(level, ship, census, vox, xf, mode, modelView, projection, camX, camY, camZ, now,
            hide || lowestGlass < plane + GLASS_NEAR || camY > plane && lowestGlass < Double.POSITIVE_INFINITY);
        hideFrame(level, ship, vox, hide);
        glassOrder(xf, mode, camX, camY, camZ);

        copyA(main);
        captured = true;
        // Copy B, once the world's translucent layer has drawn: only for a camera over the plane. In every other frame copy
        // A stands in for it, and nothing of what they show depends on it.
        worldWanted = mode == MODE_UNDER_PLANE && FRAME.planeHeight < 0.0F;
        abovePlaneShip = worldWanted ? ship.getId() : -1L;
        framesCaptured++;

        statusMs = now;
        statusSeq = settingsSeq;
        statusReason = null;
        statusMode = mode;
        statusFog = fog;
        statusCells = census == null ? 0 : census.cells;
        statusShip = ship.getId();
        statusDryShell = dryShell;
        statusShellX = (int) Math.round(dryMaxX - dryMinX);
        statusShellY = (int) Math.round(dryMaxY - dryMinY);
        statusShellZ = (int) Math.round(dryMaxZ - dryMinZ);
        statusPlane = plane;
        statusCameraY = camY;
        statusSwimDistance = swimmer ? swimDistance : 0.0;
        statusOutside = hole != null;
        statusHoles = FRAME.shipCount;
    }

    /**
     * (The surface fogs from outside) The ship whose hole takes the frame with nobody aboard one of her own: the hull the
     * camera itself is dry in (a spectator in a boat's hold), else the nearest ({@link #seeHoles}). Null with none in view.
     */
    private static Seen firstHole(final Minecraft mc, final ClientLevel level, final Vec3 cam, final Matrix4fc modelView,
        final Matrix4fc projection, final double camX, final double camY, final double camZ, final long now) {
        final LoadedShip in = SubFogClient.dryAirShipAt(level, cam);
        if (in != null && seen(level, in, cam, true, now)) {
            SEEN[0].take(SEEN_NOW);
            return SEEN[0];
        }
        seeHoles(mc, level, cam, null, 1, modelView, projection, camX, camY, camZ, now);
        return seenCount > 0 ? SEEN[0] : null;
    }

    /**
     * (The surface fogs from outside) Up to {@code most} ships whose holes in the pack's water the camera is over, into SEEN,
     * lowest rank first: how far the camera is from her box, {@value #HOLE_STICKY} blocks less for one drawn last frame (for
     * the first slot: for the one that was first), those with no windows after all the others. Each with her own
     * fog switched on, her sea's plane known and under the camera, and her box within the render distance, past which the
     * world draws no water. Asked for one ({@code first} null), the nearest wins in view or not, so that turning round
     * never swaps whose glass is drawn again, but none is given with no hole in view at all; asked for the others, only
     * those in view count. Reads no block of any ship: the holes are the occluder's, the planes kept 200 ms.
     */
    private static void seeHoles(final Minecraft mc, final ClientLevel level, final Vec3 cam, final LoadedShip first,
        final int most, final Matrix4fc modelView, final Matrix4fc projection, final double camX, final double camY,
        final double camZ, final long now) {
        seenCount = 0;
        VIEW.set(SCRATCH_FLOAT.set(SCRATCH_CLIP.set(projection).mul(SCRATCH_VIEW.set(modelView))));
        final double reach = worldEdge(mc);
        boolean any = false;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            if (first != null && ship.getId() == first.getId() || !seen(level, ship, cam, false, now)) {
                continue;
            }
            if (!waterDrawn(ship, cam, reach)) {
                continue;
            }
            final double distance = boxDistance(ship, cam);
            final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
            SEEN_NOW.inView = VIEW.testAab((float) (box.minX() - camX), (float) (box.minY() - camY),
                (float) (box.minZ() - camZ), (float) (box.maxX() - camX), (float) (box.maxY() - camY),
                (float) (box.maxZ() - camZ));
            any |= SEEN_NOW.inView;
            if (first != null && !SEEN_NOW.inView) {
                continue;
            }
            SEEN_NOW.rank = distance + (SEEN_NOW.hole.windows() ? 0.0 : HOLE_NO_WINDOW)
                - (drawnLast(ship.getId(), first == null) ? HOLE_STICKY : 0.0);
            if (seenCount == most && SEEN_NOW.rank >= SEEN[most - 1].rank) {
                continue;
            }
            int at = seenCount < most ? seenCount++ : most - 1;
            while (at > 0 && SEEN[at - 1].rank > SEEN_NOW.rank) {
                SEEN[at].take(SEEN[at - 1]);
                at--;
            }
            SEEN[at].take(SEEN_NOW);
        }
        if (!any) {
            seenCount = 0;
        }
    }

    /**
     * Whether the ship has a hole to fog, into SEEN_NOW: cut in the last frame drawn, her own fog on, her sea's plane known
     * and under the camera ({@code dry}: the camera is in her dry air, and may be under it).
     */
    private static boolean seen(final ClientLevel level, final LoadedShip ship, final Vec3 cam, final boolean dry,
        final long now) {
        final ArmadaPocketOccluder.Hole hole = ArmadaPocketOccluder.hole(ship.getId());
        if (hole == null) {
            return false;
        }
        final int fog = hole.sub() ? FOG_SUB2 : FOG_HULL;
        if (!fogOn(fog) || !dry && cam.y <= hole.surfaceY()) {
            return false;
        }
        final double plane = SubFogClient.waterPlane(level, ship, now);
        if (Double.isNaN(plane) || !dry && cam.y <= plane) {
            return false;
        }
        SEEN_NOW.ship = ship;
        SEEN_NOW.hole = hole;
        SEEN_NOW.plane = plane;
        SEEN_NOW.fog = fog;
        SEEN_NOW.dry = dry;
        return true;
    }

    /** Whether the ship was one of last frame's slots, or ({@code first}) the first of them. */
    private static boolean drawnLast(final long ship, final boolean first) {
        for (int i = 0; i < (first ? 1 : SLOT_SHIPS.length); i++) {
            if (SLOT_SHIPS[i] == ship) {
                return true;
            }
        }
        return false;
    }

    /** This frame's slots, for the next one's stickiness: {@code ship} first, then the others SEEN holds. */
    private static void rememberSlots(final LoadedShip ship) {
        SLOT_SHIPS[0] = ship.getId();
        for (int i = 1; i < SLOT_SHIPS.length; i++) {
            SLOT_SHIPS[i] = i < FRAME.shipCount ? SEEN[i - 1].ship.getId() : -1L;
        }
    }

    /**
     * (The surface fogs from above) The other slots of the frame, after {@code first} in slot 0: the other ships' holes in view,
     * nearest first, each with her pose, her shell, her own sea's plane and her own fog's clarity sphere. The camera is over
     * the plane; in every other mode slot 0 stands alone. Her glass is the pack's (one ship's is drawn again, the first's).
     */
    private static void otherHoles(final Minecraft mc, final ClientLevel level, final Vec3 cam, final LoadedShip first,
        final Matrix4fc modelView, final Matrix4fc projection, final double camX, final double camY, final double camZ,
        final double fogLength, final long now) {
        if (cam == null) {
            return;
        }
        seeHoles(mc, level, cam, first, SEEN.length - 1, modelView, projection, camX, camY, camZ, now);
        final double centreSet = subFogCenterStrength() / 100.0;
        final double edgeSet = Math.max(centreSet, subFogEdgeStrength() / 100.0);
        for (int i = 0; i < seenCount; i++) {
            final Seen seen = SEEN[i];
            final AABBic vox = seen.ship.getShipAABB();
            if (vox == null) {
                continue;
            }
            final int slot = FRAME.shipCount;
            // rememberSlots goes by SEEN's order: keep the ones that got a slot together.
            if (slot - 1 != i) {
                SEEN[slot - 1].take(seen);
            }
            final ShipTransform xf = seen.ship instanceof final ClientShip cs ? cs.getRenderTransform()
                : seen.ship.getTransform();
            final double rx = vox.minX();
            final double ry = vox.minY();
            final double rz = vox.minZ();
            SCRATCH_SHIP.translation(-rx, -ry, -rz).mul(xf.getWorldToShip()).translate(camX, camY, camZ);
            SCRATCH_FLOAT.set(SCRATCH_SHIP).get(FRAME.camToShip, 16 * slot);
            final ArmadaPocketOccluder.Hole hole = seen.hole;
            set(FRAME.dryMin, slot, hole.minX() - rx, hole.minY() - ry, hole.minZ() - rz);
            set(FRAME.dryMax, slot, hole.maxX() - rx, hole.maxY() - ry, hole.maxZ() - rz);
            set(FRAME.hullMin, slot, 0.0, 0.0, 0.0);
            set(FRAME.hullMax, slot, vox.maxX() - rx + 1.0, vox.maxY() - ry + 1.0, vox.maxZ() - rz + 1.0);
            FRAME.shipPlane[slot] = (float) (seen.plane - camY);
            // The first one's rules for the sphere: she lies at the surface, so her surfaced radius.
            final double radius = centreSet < 1.0
                ? SubFogClient.claritySphere(seen.ship, hole, xf, fogChunks(seen.fog), SCRATCH_SPHERE) : 0.0;
            FRAME.sphereRadius[slot] = (float) radius;
            FRAME.sphereStrength[2 * slot] = (float) centreSet;
            FRAME.sphereStrength[2 * slot + 1] = (float) edgeSet;
            FRAME.sphereEase[slot] = (float) (SPHERE_EASE_SHARE * Math.max(fogLength, radius));
            if (radius > 0.0) {
                set(FRAME.sphereCentre, slot, SCRATCH_SPHERE.x - camX, SCRATCH_SPHERE.y - camY, SCRATCH_SPHERE.z - camZ);
            } else {
                set(FRAME.sphereCentre, slot, 0.0, 0.0, 0.0);
            }
            FRAME.shipCount++;
        }
    }

    /** Whether any of the frame's ships but the first has a clarity sphere. */
    private static boolean anotherSphere() {
        for (int i = 1; i < FRAME.shipCount; i++) {
            if (FRAME.sphereRadius[i] > 0.0F) {
                return true;
            }
        }
        return false;
    }

    /** 0 to 1 without a corner at either end. */
    private static double smooth(final double x) {
        final double t = Mth.clamp(x, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    /**
     * (The dive) How far she has gone from the surfaced look (0) to the dived one (1), {@code under} blocks after her
     * shell's top went under by the dived test's margin (NaN, no plane known: wholly), followed over
     * {@value #DIVE_SECONDS} s, snapped for another ship or after a second without. 0 all the while she lies at the
     * surface, so the swell never pulses it. The sea's colour goes the same way over more blocks ({@link #diveColour}).
     */
    private static double diveShare(final long ship, final double under, final long now) {
        final double to = Double.isNaN(under) ? 1.0 : smooth(under / DIVE_BLOCKS);
        final double toColour = Double.isNaN(under) ? 1.0 : smooth(under / DIVE_COLOUR_BLOCKS);
        final boolean snap = diveShip != ship || now - diveMs > COLOUR_SNAP_MS;
        final double rate = snap ? 1.0 : 1.0 - Math.exp(-(now - diveMs) / 1000.0 / DIVE_SECONDS);
        diveShare += (to - diveShare) * rate;
        diveColour += (toColour - diveColour) * rate;
        diveShip = ship;
        diveMs = now;
        return diveShare;
    }

    /**
     * (The shader sub fog) Her clarity sphere into the frame, {@code surfaced} chunks past her hull while she lies at the
     * surface and {@code deep} once she is well under, the one going over into the other by {@code dive}: the vanilla
     * fogs' sphere ({@link SubFogClient#claritySphere}: the middle of her dry air, her hull's reach plus 16 blocks a
     * chunk), its centre camera-relative (the layer's camera, as the fog's rays are), its radius in blocks, and the
     * strengths as shares of the plain sea's, the edge's never below the centre's (as SubFogSphere.fit takes them). Where
     * one of the two has no sphere (0 chunks) the other's radius stands and its strengths go to the plain sea's. None,
     * radius 0, with both at 0, with her dry air not read yet, and at 100 at the centre (then 100 to the edge as well: the
     * plain sea throughout, drawn exactly as with none). Back comes how much of the sphere's clearness is there, 0 to 1.
     */
    private static double sphereFrame(final LoadedShip ship, final SubFogClient.Census census,
        final ArmadaPocketOccluder.Hole hole, final ShipTransform xf, final int surfaced, final int deep, final double dive,
        final double fogLength, final double camX, final double camY, final double camZ) {
        final double centreSet = subFogCenterStrength() / 100.0;
        final double edgeSet = Math.max(centreSet, subFogEdgeStrength() / 100.0);
        final double from = centreSet < 1.0 ? sphereOf(ship, census, hole, xf, surfaced) : 0.0;
        final double to = centreSet < 1.0 ? sphereOf(ship, census, hole, xf, deep) : 0.0;
        final double clear = (from > 0.0 ? 1.0 - dive : 0.0) + (to > 0.0 ? dive : 0.0);
        final double radius = clear <= 0.0 ? 0.0 : from <= 0.0 ? to : to <= 0.0 ? from : from + (to - from) * dive;
        statusSphereChunks = dive < 0.5 ? surfaced : deep;
        FRAME.sphereRadius[0] = (float) radius;
        FRAME.sphereStrength[0] = (float) (1.0 - (1.0 - centreSet) * clear);
        FRAME.sphereStrength[1] = (float) (1.0 - (1.0 - edgeSet) * clear);
        FRAME.sphereEase[0] = (float) (SPHERE_EASE_SHARE * Math.max(fogLength, radius));
        if (radius > 0.0) {
            set(FRAME.sphereCentre, SCRATCH_SPHERE.x - camX, SCRATCH_SPHERE.y - camY, SCRATCH_SPHERE.z - camZ);
            statusSphereCamera = SCRATCH_SPHERE.distance(camX, camY, camZ);
        } else {
            set(FRAME.sphereCentre, 0.0, 0.0, 0.0);
            statusSphereCamera = 0.0;
        }
        statusSphereRadius = radius;
        return clear;
    }

    /** Her clarity sphere so many chunks past her hull; from outside her census may not be read yet: her hole has the same cells. */
    private static double sphereOf(final LoadedShip ship, final SubFogClient.Census census,
        final ArmadaPocketOccluder.Hole hole, final ShipTransform xf, final int chunks) {
        return hole != null && (census == null || census.cells == 0)
            ? SubFogClient.claritySphere(ship, hole, xf, chunks, SCRATCH_SPHERE)
            : SubFogClient.claritySphere(ship, census, xf, chunks, SCRATCH_SPHERE);
    }

    /**
     * Whether the main target is one this can work with: a size, and a colour and a depth texture (only a target made
     * without depth has none).
     */
    private static boolean targetReadable(final RenderTarget main) {
        return main.useDepth && main.width > 0 && main.height > 0 && main.getColorTexture() != null
            && main.getDepthTexture() != null;
    }

    /**
     * Whether the main target is no longer the one copy A was taken from: its textures, or its size. By the texture
     * objects, which a resize replaces, not by their GL ids, which are given out again.
     */
    private static boolean targetChanged(final RenderTarget main) {
        return main.getColorTexture() != capturedColour || main.getDepthTexture() != capturedDepth
            || main.width != capturedWidth || main.height != capturedHeight;
    }

    /** A texture's GL id ({@link ShaderFogGl} draws in GL itself, and leaves the game's own state as it found it). */
    private static int glId(final GpuTexture texture) {
        return ((GlTexture) texture).glId();
    }

    /**
     * Copy A, off the main target's depth texture whatever is bound (under a pack, one of its own framebuffers, all
     * built on that texture), and the target it came from, which the draw checks it still has. A driver that refuses
     * the copy (the two formats did not come out identical) says so only through glGetError, asked after the first one.
     */
    private static void copyA(final RenderTarget main) {
        final boolean checkErrors = !captureErrorsChecked;
        if (checkErrors) {
            ShaderFogGl.drainErrors();
        }
        ShaderFogGl.captureDepth(ShaderFogGl.SLOT_A, glId(main.getDepthTexture()), main.width, main.height);
        if (checkErrors) {
            captureErrorsChecked = true;
            final int error = ShaderFogGl.takeError();
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error) + " in its first depth copy ("
                    + main.width + "x" + main.height + ")");
            }
        }
        capturedColour = main.getColorTexture();
        capturedDepth = main.getDepthTexture();
        capturedWidth = main.width;
        capturedHeight = main.height;
    }

    /**
     * Copy B, off the same main target as copy A, unless that has changed since: then none, and the draw goes without. Its
     * first one has a GL error check of its own.
     */
    private static void copyB() {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (!targetReadable(main) || targetChanged(main)) {
            return;
        }
        final boolean checkErrors = !worldErrorsChecked;
        if (checkErrors) {
            ShaderFogGl.drainErrors();
        }
        ShaderFogGl.captureDepth(ShaderFogGl.SLOT_B, glId(main.getDepthTexture()), main.width, main.height);
        if (checkErrors) {
            worldErrorsChecked = true;
            final int error = ShaderFogGl.takeError();
            if (error != 0) {
                throw new IllegalStateException("GL error 0x" + Integer.toHexString(error) + " in its first depth copy "
                    + "after the world's water (" + main.width + "x" + main.height + ")");
            }
        }
        FRAME.worldDepth = true;
    }

    /**
     * (Mode 3) The swimmer's sub: the nearest ship whose block box (her render box in the world) lies within the render
     * distance, {@value #SWIM_RANGE} blocks at most, that holds dry sub air (her census read, with cells) and is dived by
     * mode 1's own test (her dry shell's highest corner at least {@value #DIVED_MARGIN} under her water plane), or null.
     * Her plane must be known: with none she is not in the sea, and from the sea her glass is nothing of this. The one
     * picked last frame counts {@value #SWIM_STICKY} blocks nearer than she is, so two subs about as far never take turns
     * (each turn would read and mesh her afresh). Censuses are only looked at here; one ship's at most is then read on by
     * a slice ({@link #swimRead}), so the reads of several ships near (a fleet, all first seen together and so due
     * together) fall on different frames. The pick's census, plane and distance are left in swimCensus, swimPlane and
     * swimDistance; with none, why in swimNoneReason.
     */
    private static LoadedShip swimmerShip(final Minecraft mc, final ClientLevel level, final Vec3 cam, final long now) {
        swimCensus = null;
        swimPlane = Double.NaN;
        swimDistance = 0.0;
        final double range = Math.min(mc.gameRenderer.getRenderDistance(), SWIM_RANGE);
        LoadedShip best = null;
        double bestRank = Double.POSITIVE_INFINITY;
        boolean reading = false;
        boolean notDived = false;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final double distance = boxDistance(ship, cam);
            if (distance > range) {
                continue;
            }
            final double rank = ship.getId() == swimShip ? distance - SWIM_STICKY : distance;
            if (rank >= bestRank) {
                continue;
            }
            final SubFogClient.Census census = SubFogClient.census(level, ship, now, false, false);
            if (census == null) {
                reading = true;
                continue;
            }
            if (census.cells <= 0 || ship.getShipAABB() == null) {
                continue;
            }
            final double plane = SubFogClient.waterPlane(level, ship, now);
            final ShipTransform xf = ship instanceof final ClientShip rs ? rs.getRenderTransform() : ship.getTransform();
            if (Double.isNaN(plane) || shellTop(xf.getShipToWorld(), census) > plane - DIVED_MARGIN) {
                notDived = true;
                continue;
            }
            best = ship;
            bestRank = rank;
            swimCensus = census;
            swimPlane = plane;
            swimDistance = distance;
        }
        // Still last frame's pick in swimShip, which swimRead puts first.
        swimRead(level, cam, range, best, bestRank, now);
        swimShip = best == null ? -1L : best.getId();
        swimNoneReason = reading ? REASON_SWIM_READING : notDived ? REASON_SWIM_NOT_DIVED : REASON_SWIM_NONE;
        return best;
    }

    /**
     * (Mode 3) One ship's census read on by a slice this frame, at most, so the reads of the ships near fall on
     * different frames: of the ships that could still be the pick (in range and ranked nearer than this frame's pick
     * {@code best}, or the pick herself), last frame's pick while her read is under way or due (her shell kept current),
     * else the nearest with a read under way (finished before another is begun), else the nearest whose read is due
     * (never read, or her next read's time come). A ship read a moment ago reads nothing until her next read is due.
     */
    private static void swimRead(final ClientLevel level, final Vec3 cam, final double range, final LoadedShip best,
        final double bestRank, final long now) {
        LoadedShip pick = null;
        int pickPriority = 0;
        double pickRank = Double.POSITIVE_INFINITY;
        for (final LoadedShip ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips()) {
            final double distance = boxDistance(ship, cam);
            if (distance > range) {
                continue;
            }
            final boolean last = ship.getId() == swimShip;
            final double rank = last ? distance - SWIM_STICKY : distance;
            if (rank >= bestRank && (best == null || ship.getId() != best.getId())) {
                continue;
            }
            final int state = SubFogClient.censusReadState(ship, now);
            if (state == SubFogClient.CENSUS_IDLE) {
                continue;
            }
            final int priority = last ? 3 : state == SubFogClient.CENSUS_UNDER_WAY ? 2 : 1;
            if (priority > pickPriority || priority == pickPriority && rank < pickRank) {
                pick = ship;
                pickPriority = priority;
                pickRank = rank;
            }
        }
        if (pick != null) {
            SubFogClient.census(level, pick, now, true, false);
        }
    }

    /** How far {@code cam} lies from a ship's block box (her render box in the world), in blocks: 0 inside it. */
    /** Whether her dry air is just under the eye or beside it (HATCH_KEEP, DOOR_KEEP). */
    private static boolean nearDryAir(final ClientLevel level, final LoadedShip ship, final Vec3 cam) {
        for (int i = 0; i < 5; i++) {
            final double x = i == 1 ? DOOR_KEEP : i == 2 ? -DOOR_KEEP : 0.0;
            final double z = i == 3 ? DOOR_KEEP : i == 4 ? -DOOR_KEEP : 0.0;
            final LoadedShip in = SubFogClient.dryAirShipAt(level, cam.subtract(x, i == 0 ? HATCH_KEEP : 0.0, z));
            if (in != null && in.getId() == ship.getId()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the world draws any of its water at her: a section of it is drawn while its nearest point is within the
     * render distance, across, and up or down (the shader's waterDrawn asks it for each pixel). The occluder cuts her
     * out of that water however far off she is.
     */
    private static boolean waterDrawn(final LoadedShip ship, final Vec3 cam, final double reach) {
        final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
        final double dx = sectionsAway(box.minX(), box.maxX(), cam.x);
        final double dy = sectionsAway(box.minY(), box.maxY(), cam.y);
        final double dz = sectionsAway(box.minZ(), box.maxZ(), cam.z);
        return Math.hypot(dx, dz) < reach && dy < reach;
    }

    /** How far the sections from one height or side to another stand from the camera's, 0 with it among them. */
    private static double sectionsAway(final double from, final double to, final double at) {
        return Math.max(0.0, Math.max(Math.floor(from / 16.0) * 16.0 - SECTION_PAD - at,
            at - Math.floor(to / 16.0) * 16.0 - 16.0 - SECTION_PAD));
    }

    private static double boxDistance(final LoadedShip ship, final Vec3 cam) {
        final AABBdc box = ship instanceof final ClientShip cs ? cs.getRenderAABB() : ship.getWorldAABB();
        final double dx = Math.max(0.0, Math.max(box.minX() - cam.x, cam.x - box.maxX()));
        final double dy = Math.max(0.0, Math.max(box.minY() - cam.y, cam.y - box.maxY()));
        final double dz = Math.max(0.0, Math.max(box.minZ() - cam.z, cam.z - box.maxZ()));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * (Mode 3) Why the pack can not be kept from drawing the swimmer's sub's glass, for a lasting reason that is cheap
     * to know before anything of hers is read, meshed or captured, or null. Mode 3 draws nothing while the pack has her
     * glass, so all of that would buy nothing: the glass redraw broken, the hook on VS2's glass draw failed, her block
     * box unknown or over the cap of cells it is meshed whole at ({@value ShaderFogGlass#MAX_BOX_CELLS}), or her whole
     * box's glass last built over the face cap with its retry not yet due (the mesh's memory of that kept from going
     * idle meanwhile, so it is not read and built afresh before then). The status line's ship and cells are left in
     * statusLastingShip and statusLastingCells. Mode 1 stands in the same place for each of these (its glass blends
     * over the pack's), so swimming in through her door leaves her glass drawn throughout.
     */
    private static String swimLasting(final ClientLevel level, final LoadedShip ship, final AABBic vox, final long now) {
        statusLastingShip = ship.getId();
        if (glassBroken) {
            return REASON_SWIM_GLASS_BROKEN;
        }
        if (!ShaderFogHide.available()) {
            return REASON_SWIM_UNAVAILABLE;
        }
        if (vox.maxX() < vox.minX() || vox.maxY() < vox.minY() || vox.maxZ() < vox.minZ()) {
            return REASON_NO_BOX;
        }
        final long cells = (long) (vox.maxX() - vox.minX() + 1) * (vox.maxY() - vox.minY() + 1)
            * (vox.maxZ() - vox.minZ() + 1);
        statusLastingCells = cells;
        if (cells > ShaderFogGlass.MAX_BOX_CELLS) {
            return REASON_SWIM_OVER_CAP;
        }
        if (ShaderFogGlass.wholeOverFaces(ship.getId(), level, vox)
            && !ShaderFogGlass.wholeRetryDue(ship.getId(), level, now)) {
            glassUsedMs = now;
            return REASON_SWIM_OVER_FACES;
        }
        return null;
    }

    /**
     * The highest world height of her dry shell's corners (her dry cells' box grown by a block, as the capture takes
     * it), by {@code shipToWorld}: mode 1's dived test, for a ship the camera is not in.
     */
    private static double shellTop(final Matrix4dc shipToWorld, final SubFogClient.Census census) {
        double top = Double.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            shipToWorld.transformPosition((corner & 1) == 0 ? census.minX - 1.0 : census.maxX + 2.0,
                (corner & 2) == 0 ? census.minY - 1.0 : census.maxY + 2.0,
                (corner & 4) == 0 ? census.minZ - 1.0 : census.maxZ + 2.0, SCRATCH_CORNER);
            top = Math.max(top, SCRATCH_CORNER.y);
        }
        return top;
    }

    /**
     * (Mode 3) The sky light at most of the redrawn glass's sea-facing faces: the world's sky light at SCRATCH_CORNER
     * (her shell's centre in the world, where the sea is), followed over {@value #SKY_SECONDS} s so a step from one
     * level to the next never pops, snapped for a new ship or after a second without. Her shipyard's sky light is
     * always 15, and the pack lit her glass as open sky by it.
     */
    private static float swimSkyLight(final ClientLevel level, final long shipId, final long now) {
        final int sky = level.getBrightness(LightLayer.SKY,
            SCRATCH_POS.set(Mth.floor(SCRATCH_CORNER.x), Mth.floor(SCRATCH_CORNER.y), Mth.floor(SCRATCH_CORNER.z)));
        final boolean snap = skyShip != shipId || now - skyMs > COLOUR_SNAP_MS;
        final double rate = snap ? 1.0 : 1.0 - Math.exp(-(now - skyMs) / 1000.0 / SKY_SECONDS);
        skyLevel += (sky - skyLevel) * rate;
        skyShip = shipId;
        skyMs = now;
        statusSkyLight = sky;
        return (float) Mth.clamp(skyLevel, 0.0, 15.0);
    }

    /**
     * After GameRenderer's one call to LevelRenderer.renderLevel: Iris has drawn its translucent hand, its composites
     * and its final pass into the main target, and the depth clear and vanilla's hand are still to come. This frame's
     * capture, if any, is drawn over the main colour now, unless the main target changed since (a resize between the
     * two), when it is skipped and counted. A frame that is to measure the pack's underwater colour measures it first,
     * off the pack's frame as it stands, before anything of Armada's is drawn over it.
     */
    public static void drawAfterLevel() {
        // Called at all, the draw hook works, captured or not: the camera goes by that too (standsIn), and with it
        // counted as missing there might be no capture left to find it back.
        missedInARow = 0;
        hookMissing = false;
        // The translucent pass is over: whether the hook saw VS2's draw of the ships' glass, whether her blocks were
        // taken out of it, and nothing more is this frame.
        final boolean seen = ShaderFogHide.translucentSeen();
        final boolean skipped = ShaderFogHide.takeSkipped();
        final boolean armed = hideArmed;
        hideArmed = false;
        final boolean measuring = measureCaptured;
        measureCaptured = false;
        if (!captured && !measuring) {
            // Nothing captured this frame, so nothing armed.
            ShaderFogHide.standDown();
            return;
        }
        final boolean drawing = captured;
        captured = false;
        if (drawing) {
            // Set again below once this frame's glass has drawn.
            glassLanded = false;
            statusHidden = false;
        }
        if (broken) {
            return;
        }
        if (measuring) {
            // (The fog colour) First, off the pack's frame as it stands: her glass drawn over it would be measured too.
            measureNow();
        }
        if (!drawing) {
            return;
        }
        // Her glass is drawn alone only if the pack in fact drew none of it. Armed but not skipped is, nearly always, her
        // glass out of view that frame (the hook saw VS2's draw of the ships' glass, and it held nothing of hers); only
        // with that draw never at the hook is it a hook not reached (a VS2 that draws the ships' glass some other way),
        // which has its own count and WARN. Either way, dived, her shell's glass blends over the pack's as before;
        // swimming, nothing is drawn.
        FRAME.glassHidden = FRAME.glass && armed && skipped;
        if (armed && !skipped) {
            if (seen) {
                hideOutOfView++;
                notSkippedInARow = 0;
                statusHideCode = HIDE_OUT_OF_VIEW;
            } else {
                notSkipped();
                statusHideCode = HIDE_NOT_SKIPPED;
            }
        } else {
            if (armed) {
                notSkippedInARow = 0;
            }
            statusHideCode = hideCode;
        }
        try {
            final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            if (targetChanged(main)) {
                skippedDraws++;
                statusReason = REASON_TARGET_CHANGED;
                statusHideCode = HIDE_DRAW_SKIPPED;
                return;
            }
            final boolean swimming = FRAME.mode == MODE_SWIMMER;
            if (swimming && !FRAME.glass) {
                // Mode 3 draws her glass and nothing else, and there is none to draw this frame (glassReason says why):
                // the pack has her glass, and the frame is left exactly as it drew it.
                framesDrawn++;
                return;
            }
            if (worldWanted && !FRAME.worldDepth) {
                // A frame from above the water without copy B: which pixels have the pack's surface is not known, so none is
                // fogged (a plane out of any ray's reach). Her glass is drawn all the same: the pack may have been kept from
                // drawing hers this frame.
                FRAME.planeHeight = -NO_PLANE;
                Arrays.fill(FRAME.shipPlane, -NO_PLANE);
                worldMissed++;
            }
            // What this frame draws: the fog pass (modes 1 and 2), and her glass over it; mode 3 her glass alone, and
            // only while the pack drew none of it (else nothing at all, the glass's program made all the same). A
            // first-time GL error check counts as done only once the step it guards has drawn: the fog pass, mode 3's
            // glass-alone bracket, and the glass's first real draw each have their own, and a mode 3 frame that draws
            // nothing checks nothing (so the first hidden glass draw, and the first fog pass after swimming, are still
            // checked, and a draw that raises an error still turns the glass, or the overlay, off).
            final boolean glassDraws = FRAME.glass && (!swimming || FRAME.glassHidden);
            final boolean checkErrors = (!swimming || glassDraws)
                && !(swimming ? swimErrorsChecked : drawErrorsChecked);
            if (checkErrors) {
                ShaderFogGl.drainErrors();
            }
            final boolean checkGlassErrors = glassDraws && !glassErrorsChecked;
            ShaderFogGl.draw(glId(main.getColorTexture()), glId(main.getDepthTexture()), capturedWidth, capturedHeight,
                FRAME, checkGlassErrors);
            if (checkErrors) {
                if (swimming) {
                    swimErrorsChecked = true;
                } else {
                    drawErrorsChecked = true;
                }
                // The fog's own first error, if the glass's check took it off the queue before the glass drew.
                int error = ShaderFogGl.takeErrorBeforeGlass();
                if (error == 0) {
                    error = ShaderFogGl.takeError();
                }
                if (error != 0) {
                    throw new IllegalStateException("GL error 0x" + Integer.toHexString(error) + " in its first pass ("
                        + capturedWidth + "x" + capturedHeight + ")");
                }
            }
            glassDrawn(checkGlassErrors);
            // A glass that failed has FRAME.glass taken off by now.
            glassLanded = FRAME.glass;
            statusHidden = FRAME.glass && FRAME.glassHidden;
            if (!statusHidden && statusHideCode == HIDE_ON) {
                // Armed and skipped, and then the glass did not draw (it failed): the frame had no glass of hers.
                statusHideCode = HIDE_DRAW_SKIPPED;
            }
            if (statusHidden) {
                framesHidden++;
                // Once a mode: dived, under the plane (her top above the water), and swimming each have their line.
                if ((hideLoggedModes & 1 << FRAME.mode) == 0) {
                    hideLoggedModes |= 1 << FRAME.mode;
                    LOGGER.info(String.format(Locale.ROOT, "Shader fog glass: pack glass hidden (%s), the pack is kept "
                        + "from drawing ship %d's translucent blocks and Armada draws her glass alone, %s (%d faces, "
                        + "her block box %d cells)", modeText(FRAME.mode), statusShip, orderText(), glassFaces,
                        ShaderFogGlass.boxCells()));
                }
            } else if (glassLanded) {
                notHidden(statusHideCode);
            }
            framesDrawn++;
            if (swimming) {
                if (!swimmerLogged) {
                    swimmerLogged = true;
                    LOGGER.info(String.format(Locale.ROOT, "Shader fog overlay is on (swimming, a dived sub's glass "
                        + "seen from outside): ship %d, %.1f blocks away, shell %dx%dx%d, swim end %.0f, sky light at "
                        + "her %d", statusShip, statusSwimDistance, statusShellX, statusShellY, statusShellZ, swimEnd(),
                        statusSkyLight));
                }
            } else {
                // Once a fog and mode.
                final int line = 1 << statusFog * 4 + FRAME.mode;
                if ((fogLogged & line) == 0) {
                    fogLogged |= line;
                    LOGGER.info(String.format(Locale.ROOT, "Shader fog overlay is on (%s): ship %d, shell %dx%dx%d, "
                        + "shader sub fog start %.0f, end %.0f, %s", modeText(FRAME.mode), statusShip, statusShellX,
                        statusShellY, statusShellZ, subFogStart(), subFogEnd(), sphereText()));
                }
            }
        } catch (final Throwable t) {
            fail("could not draw", t);
        }
    }

    /**
     * The overlay could not capture or draw: off until the game restarts, with one WARN, and the glass's buffers go
     * (and with them any keeping out of the pack's glass).
     */
    private static void fail(final String what, final Throwable t) {
        broken = true;
        captured = false;
        capturedColour = null;
        capturedDepth = null;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        brokenReason = what + ": " + message;
        LOGGER.warn("Shader fog overlay " + what + ": " + message + ". It stays off until the game restarts.", t);
        releaseGlass();
        measureCaptured = false;
        releaseMeasure();
    }

    /**
     * This frame's status where it stood down: nothing captured, and why. The pack's glass is not kept out again until
     * a captured frame's glass has drawn.
     */
    private static void stands(final long now, final String reason) {
        statusMs = now;
        statusSeq = settingsSeq;
        statusReason = reason;
        statusMode = MODE_OFF;
        statusFog = FOG_NONE;
        abovePlaneShip = -1L;
        hideShip = -1L;
        glassLanded = false;
        hideArmed = false;
        Arrays.fill(SLOT_SHIPS, -1L);
        ShaderFogHide.standDown();
        underPlaneShip = -1L;
        underPlaneHighSince = 0L;
        statusHeld = false;
    }

    /**
     * (Mode 2's hold) Whether a camera in her sub air that no longer reads water at its block is still taken as under
     * the plane: the last captured frame was the shader sub fog's mode 2 in this same ship ({@code ship}: the one whose sub air the camera is
     * in), her plane is known, and the camera is less than {@value #UNDER_PLANE_KEEP} over it, or has been higher for
     * less than {@value #UNDER_PLANE_HOLD_MS} ms. Climbing out of her sub air, or surfacing for good, stands down as
     * before.
     */
    private static boolean underPlaneHeld(final ClientLevel level, final LoadedShip ship, final Vec3 cam,
        final long now) {
        if (ship == null || cam == null || ship.getId() != underPlaneShip) {
            return false;
        }
        final double plane = SubFogClient.waterPlane(level, ship, now);
        if (Double.isNaN(plane)) {
            return false;
        }
        if (cam.y < plane + UNDER_PLANE_KEEP) {
            underPlaneHighSince = 0L;
            return true;
        }
        if (underPlaneHighSince == 0L) {
            underPlaneHighSince = now;
        }
        return now - underPlaneHighSince < UNDER_PLANE_HOLD_MS;
    }

    private static void set(final float[] to, final double x, final double y, final double z) {
        set(to, 0, x, y, z);
    }

    /** The same into a ship's slot of a uniform array of three a ship. */
    private static void set(final float[] to, final int slot, final double x, final double y, final double z) {
        to[3 * slot] = (float) x;
        to[3 * slot + 1] = (float) y;
        to[3 * slot + 2] = (float) z;
    }

    // endregion

    // region glass

    /**
     * The glass redraw's share of a captured frame: whether it draws, and what with. Every mode (dived, under the plane
     * with her top above the water, and a dived sub seen by a swimmer), switched on, outside the debug views, once her
     * sub air and her blocks have been read and she holds glass. Its mesh is kept up here ({@link ShaderFogGlass}): one
     * ship's, so going from mode 3 to mode 1 on the same ship (swimming in through her door), or between modes 1 and 2
     * (diving and surfacing), keeps it, and the pack's glass stays kept out through it. The mesh's matrices are worked
     * out in doubles from the layer's own: shipToCam takes the mesh (her blocks less the corner of her block box it was
     * built at) to camera-relative world, camToShip's inverse there, straight from her render pose; shipToClip is
     * projection * model-view * shipToCam. Not {@code wanted} (a surface fog, and none of her glass near the water with
     * the camera under it, or none that looks onto the sea), it is left to the pack and nothing of hers is read. A failure here turns the glass alone off.
     */
    private static void glassFrame(final ClientLevel level, final LoadedShip ship, final SubFogClient.Census census,
        final AABBic vox, final ShipTransform xf, final int mode, final Matrix4fc modelView, final Matrix4fc projection,
        final double camX, final double camY, final double camZ, final long now, final boolean wanted) {
        FRAME.glass = false;
        FRAME.glassData = null;
        FRAME.glassVertices = 0;
        FRAME.glassOrder = null;
        // From over the water, panes that are not drawn again are left as the pack drew them, not painted over.
        FRAME.glassWaiting = glassBroken;
        if (glassBroken) {
            return;
        }
        if (!EurekaConfig.CLIENT.getShaderFogGlass()) {
            glassReason = GLASS_OFF;
            return;
        }
        if (!wanted) {
            // (The surface fogs) Before anything of hers is read for it: the mesh, if there is one, goes once idle.
            glassReason = GLASS_NOT_NEEDED;
            FRAME.glassWaiting = census == null;
            return;
        }
        try {
            // Mode 3 meshes her whole box or nothing: her shell's mesh is for blending over the pack's glass, which a
            // swimmer never does (swimLasting has stood down already where her whole box can not be meshed).
            final int state = ShaderFogGlass.step(level, ship, census, vox, now, mode == MODE_SWIMMER);
            glassUsedMs = now;
            if (glassLevel.get() != level) {
                glassLevel = new WeakReference<>(level);
            }
            if (state != ShaderFogGlass.READY) {
                FRAME.glassWaiting = state != ShaderFogGlass.EMPTY;
                glassReason = switch (state) {
                    case ShaderFogGlass.NO_CENSUS -> GLASS_NO_CENSUS;
                    case ShaderFogGlass.TOO_LARGE -> GLASS_TOO_LARGE;
                    case ShaderFogGlass.EMPTY -> GLASS_EMPTY;
                    case ShaderFogGlass.TOO_MANY_FACES -> GLASS_TOO_MANY;
                    default -> GLASS_WAITING;
                };
                return;
            }
            if (debugView != 0) {
                glassReason = GLASS_DEBUG;
                return;
            }
            SCRATCH_GLASS.translation(-camX, -camY, -camZ).mul(xf.getShipToWorld())
                .translate(ShaderFogGlass.originX(), ShaderFogGlass.originY(), ShaderFogGlass.originZ());
            SCRATCH_FLOAT.set(SCRATCH_GLASS).get(FRAME.shipToCam, 0);
            SCRATCH_CLIP.set(projection).mul(SCRATCH_VIEW.set(modelView)).mul(SCRATCH_GLASS);
            SCRATCH_FLOAT.set(SCRATCH_CLIP).get(FRAME.shipToClip, 0);
            final Minecraft mc = Minecraft.getInstance();
            FRAME.atlasTexture = glId(mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTexture());
            FRAME.lightTexture = glId(mc.gameRenderer.lightTexture().getTextureView().texture());
            FRAME.glassBrightness = (float) glassBrightness();
            FRAME.glassData = ShaderFogGlass.data();
            FRAME.glassVersion = ShaderFogGlass.version();
            FRAME.glassVertices = ShaderFogGlass.vertices();
            FRAME.glass = true;
            glassReason = null;
            glassFaces = ShaderFogGlass.faces();
        } catch (final Throwable t) {
            glassFail("could not build its mesh", t);
        }
    }

    /**
     * Whether the pack's glass of hers is to be kept out this frame. {@code always}, for the shader sub fog and a swimmer,
     * as ever. In a surface fog, once the camera is in her dry air ({@code cameraDry}) and some of her glass is under the
     * water ({@code glassUnder}): there the fog would paint over the pack's glass, and its reflections of the sky lie on a
     * floor that looks into the sea. From then on for as long as the camera stays in her dry air and there is still a
     * reason near ({@code stays}: her lowest glass or the camera itself close to the water), and {@value #HIDE_HOLD_DRY_MS}
     * ms after ({@value #HIDE_HOLD_MS} once the camera is out of her dry air), so a pane that dips in and out with the swell, a doorway or a ladder's top never switches all of her glass
     * back and forth. On her deck, and in a ship whose glass is all above the water, the glass is
     * the pack's (blended over where the sea behind it is fogged). Once a captured frame.
     */
    private static boolean hideWanted(final long ship, final boolean always, final boolean cameraDry,
        final boolean glassUnder, final boolean stays, final long now) {
        if (always || cameraDry && (glassUnder || stays && hideShip == ship)) {
            hideShip = ship;
            hideDryMs = now;
            return true;
        }
        if (hideShip == ship && now - hideDryMs < (cameraDry ? HIDE_HOLD_DRY_MS : HIDE_HOLD_MS)) {
            return true;
        }
        hideShip = -1L;
        return false;
    }

    /**
     * Whether this frame keeps the pack from drawing her glass ({@link ShaderFogHide}), decided at the capture, the head
     * of the main pass's translucent layer, which comes before VS2 draws the ships' glass (at the head of the tripwire
     * layer, right after it; the ships' glass is never in Iris's shadow pass). Armed only while the glass is drawn this
     * frame (any mode, switched on, not broken, a mesh with faces, no debug view), the hook has not failed, the mesh is
     * complete and current for her whole block box, nothing in that box is something the mesh can not draw, and the
     * last captured frame's glass was drawn: hidden only while draws are landing, so her glass never vanishes for more
     * than the one frame a draw might be missed in. Otherwise the glass blends over the pack's as before.
     */
    private static void hideFrame(final ClientLevel level, final LoadedShip ship, final AABBic vox,
        final boolean wanted) {
        hideArmed = false;
        if (!FRAME.glass) {
            hideCode = HIDE_NO_GLASS;
            return;
        }
        if (!wanted) {
            hideCode = HIDE_NOT_WANTED;
            return;
        }
        if (!ShaderFogHide.available()) {
            hideCode = HIDE_UNAVAILABLE;
            return;
        }
        if (ShaderFogGlass.boxCells() > ShaderFogGlass.MAX_BOX_CELLS) {
            hideCode = HIDE_OVER_CAP;
            return;
        }
        if (ShaderFogGlass.wholeOverFaces(ship.getId(), level, vox)) {
            hideCode = HIDE_OVER_FACES;
            return;
        }
        if (!ShaderFogGlass.coversWholeBox(ship, level, vox)) {
            hideCode = HIDE_MESH;
            return;
        }
        if (ShaderFogGlass.unmeshableWater() > 0 || ShaderFogGlass.unmeshableOther() > 0) {
            hideCode = HIDE_UNMESHABLE;
            return;
        }
        if (!glassLanded) {
            hideCode = HIDE_NOT_LANDED;
            return;
        }
        ShaderFogHide.arm(ship.getId());
        hideArmed = ShaderFogHide.armed();
        hideCode = hideArmed ? HIDE_ON : HIDE_UNAVAILABLE;
    }

    /**
     * (The order) Her faces put back to front for this frame's camera ({@link ShaderFogGlass#sort}), where any are to
     * be drawn: the glass on, and in mode 3 the pack's glass of hers to be kept out (else nothing of hers is drawn, and
     * no order is worth working out). The camera in the mesh's space is the world's camera through her render pose's
     * world-to-ship, less the mesh's origin: the inverse of the mesh's shipToCam, in doubles. Sorted again only when the
     * mesh changed or that point has moved since the last sort, so a still camera in a still sub costs nothing. A
     * failure turns the glass alone off (and with it the keeping out armed a moment ago).
     */
    private static void glassOrder(final ShipTransform xf, final int mode, final double camX, final double camY,
        final double camZ) {
        FRAME.glassOrder = null;
        if (!FRAME.glass || mode == MODE_SWIMMER && !hideArmed) {
            return;
        }
        try {
            xf.getWorldToShip().transformPosition(camX, camY, camZ, SCRATCH_EYE);
            if (ShaderFogGlass.sort(SCRATCH_EYE.x - ShaderFogGlass.originX(), SCRATCH_EYE.y - ShaderFogGlass.originY(),
                SCRATCH_EYE.z - ShaderFogGlass.originZ())) {
                FRAME.glassOrder = ShaderFogGlass.order();
                FRAME.glassOrderVersion = ShaderFogGlass.orderVersion();
                FRAME.glassOrderFor = ShaderFogGlass.orderFor();
            }
        } catch (final Throwable t) {
            glassFail("could not put her glass in order", t);
        }
    }

    /**
     * Armed, and VS2's draw of the ships' glass never came to the hook, though VS2 runs it every frame, with something
     * to draw or not: counted, and after {@value #NOT_SKIPPED_WARN} frames in a row one WARN. A run of them is a VS2
     * the hook does not reach. (Her glass merely out of view, that draw seen and nothing of hers in it, is counted
     * apart and is no fault.)
     */
    private static void notSkipped() {
        hideNotSkipped++;
        if (++notSkippedInARow >= NOT_SKIPPED_WARN && !notSkippedLogged) {
            notSkippedLogged = true;
            LOGGER.warn("Shader fog glass: " + NOT_SKIPPED_WARN + " frames in a row were set to keep the pack from "
                + "drawing a dived sub's glass, and no translucent draw at all reached the hook on VS2's "
                + "ShipTerrainMeshCache.flushDeferredTranslucentGpu (another VS2 build, or a mod that changes how it "
                + "draws ships). The redraw blends over the pack's glass instead while that lasts (swimming, her glass "
                + "is left to the pack).");
        }
    }

    /** A captured frame's mode in words, for the log's glass lines. */
    private static String modeText(final int mode) {
        return switch (mode) {
            case MODE_DIVED -> "dived";
            case MODE_UNDER_PLANE -> switch (statusFog) {
                case FOG_SUB2 -> statusOutside ? "a submarine at the surface, seen from outside"
                    : "aboard a submarine, the camera not under water in her air";
                case FOG_HULL -> statusOutside ? "a boat with hull air, seen from outside" : "aboard a boat with hull air";
                default -> "dived, her shell above the water";
            };
            case MODE_SWIMMER -> "swimming, seen from outside";
            default -> "mode " + mode;
        };
    }

    /** How the last glass draw put her faces, for the status line and the log. */
    private static String orderText() {
        return ShaderFogGl.glassDrawnSorted() ? "back to front" : "in the order she was read (not sorted)";
    }

    /** Why a frame did not keep the pack's glass out ({@code code}: a HIDE_ code), for the status line and the log. */
    private static String hideText(final int code) {
        return switch (code) {
            case HIDE_ON -> "hidden";
            case HIDE_NO_GLASS -> "her glass is not redrawn";
            case HIDE_UNAVAILABLE -> {
                final String why = ShaderFogHide.unavailableReason();
                yield why != null ? why : "its hook is not available";
            }
            case HIDE_OVER_CAP -> String.format(Locale.ROOT, "her block box is %d cells, over the cap of %d",
                ShaderFogGlass.boxCells(), ShaderFogGlass.MAX_BOX_CELLS);
            case HIDE_MESH -> "her mesh does not cover her whole block box yet";
            case HIDE_UNMESHABLE -> {
                final Block example = ShaderFogGlass.unmeshableExample();
                yield String.format(Locale.ROOT, "her box holds what the redraw can not draw: %d water cell(s), %d "
                    + "other translucent block(s) that are not models%s", ShaderFogGlass.unmeshableWater(),
                    ShaderFogGlass.unmeshableOther(), example != null ? ", e.g. "
                        + BuiltInRegistries.BLOCK.getKey(example) : "");
            }
            case HIDE_NOT_LANDED -> "waiting for a glass draw to land first";
            case HIDE_NOT_SKIPPED -> "no translucent draw at all reached the hook on VS2's glass draw "
                + "(ShipTerrainMeshCache.flushDeferredTranslucentGpu)";
            case HIDE_OUT_OF_VIEW -> "her glass was out of view (no translucent draw for her)";
            case HIDE_DRAW_SKIPPED -> "the last draw did not go through";
            case HIDE_NOT_WANTED -> "the camera is not in her dry air, or none of her glass is under the water";
            case HIDE_OVER_FACES -> "her block box's glass is over " + ShaderFogGlass.MAX_FACES + " faces, so her "
                + "shell's alone is drawn (her whole box is tried again every minute)";
            default -> "unknown";
        };
    }

    /**
     * A frame whose glass drew over the pack's: the reason, logged once per reason when it is a lasting one (no hook,
     * her box over a cap, what the mesh can not draw). The passing ones (the first frame waiting for a draw to
     * land, a mesh catching up with her box, one frame that missed the hook, one draw that did not go through) are left
     * to /vs sub-status; a run of missed frames has its own WARN.
     */
    private static void notHidden(final int code) {
        final boolean lasting = code == HIDE_UNAVAILABLE || code == HIDE_OVER_CAP || code == HIDE_OVER_FACES
            || code == HIDE_UNMESHABLE;
        if (!lasting || (notHiddenLogged & 1 << code) != 0) {
            return;
        }
        notHiddenLogged |= 1 << code;
        LOGGER.info(String.format(Locale.ROOT, "Shader fog glass: ship %d's glass is %s, not hidden: %s", statusShip,
            FRAME.mode == MODE_SWIMMER ? "left to the pack (swimming: nothing is drawn over it)"
                : "blended over the pack's glass", hideText(code)));
    }

    /**
     * After a draw: the glass's outcome. A throwable, or a GL error in its first draw, turns the glass off; a first draw
     * that went through is logged once.
     */
    private static void glassDrawn(final boolean checked) {
        final Throwable failure = ShaderFogGl.takeGlassFailure();
        final int error = ShaderFogGl.takeGlassError();
        if (failure != null) {
            glassFail("could not draw", failure);
            return;
        }
        if (checked) {
            glassErrorsChecked = true;
            if (error != 0) {
                glassFail("could not draw", new IllegalStateException("GL error 0x" + Integer.toHexString(error)
                    + " in its first pass"));
                return;
            }
        }
        if (!FRAME.glass) {
            return;
        }
        if (FRAME.mode == MODE_SWIMMER && !FRAME.glassHidden) {
            // Swimming with her glass left to the pack: its program was made, nothing drawn.
            return;
        }
        framesGlass++;
        if (!glassLogged) {
            glassLogged = true;
            // Not whether the pack's glass is hidden: never on this first frame (it waits for a draw to land), so that
            // has lines of its own once it settles (drawAfterLevel, notHidden).
            LOGGER.info(String.format(Locale.ROOT, "Shader fog glass redraw is on (%s): ship %d, %d faces, shell "
                + "%dx%dx%d, drawn %s", modeText(FRAME.mode), statusShip, glassFaces, statusShellX, statusShellY,
                statusShellZ, orderText()));
        }
    }

    /** The glass could not build or draw: the glass alone off until the game restarts, with one WARN. */
    private static void glassFail(final String what, final Throwable t) {
        glassBroken = true;
        FRAME.glass = false;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        glassBrokenReason = what + ": " + message;
        LOGGER.warn("Shader fog glass redraw " + what + ": " + message + ". It stays off until the game restarts; the "
            + "fog itself goes on.", t);
        releaseGlass();
    }

    /**
     * The glass mesh and its GL buffers let go, and the frame's hold on the mesh's data with them (else a capture that
     * stands down before the glass's share keeps it alive). Render thread, never between a capture and its draw.
     */
    private static void releaseGlass() {
        FRAME.glass = false;
        FRAME.glassData = null;
        FRAME.glassVertices = 0;
        FRAME.glassOrder = null;
        // No mesh, no keeping out: the pack draws her glass until a mesh stands and draws again.
        ShaderFogHide.standDown();
        hideArmed = false;
        glassLanded = false;
        ShaderFogGlass.drop();
        try {
            ShaderFogGl.releaseGlass();
        } catch (final Throwable t) {
            // Deleting two buffers cannot hurt the frame; a context that refuses even that has failed already.
            LOGGER.debug("Shader fog glass buffers could not be deleted", t);
        }
    }

    // endregion

    // region colour and settings

    /**
     * The sea colour for this frame, linear, into FRAME.seaColour, followed smoothly. Dived (mode 1): where the world's
     * sky light at the camera ({@code sky}) puts it ({@link #seaTarget}: the pack's measured colour there, or the
     * model's). Swimming (mode 3, F for her glass): the same from the latest measurements. Her shell reaching above the
     * water (mode 2: a surfaced sub's lower deck, and the surface fogs): shaderFogColor brightened by day, as it was before
     * the colour followed the depth; its camera is a block or two under the surface, at sky light 12 to 14, which is never
     * measured, or over it, in the open. Going under she goes from that to the depth's own by {@code dive}
     * ({@link #diveColour}), so the look she had at the surface goes on into the dive. The model's day brightening goes by
     * the plane's (or, with none, the sea level's) height over the camera.
     */
    private static void seaColour(final ClientLevel level, final double plane, final double camY, final int sky,
        final int mode, final double dive, final long now) {
        final double depth = Math.max(0.0, (Double.isNaN(plane) ? level.getSeaLevel() : plane) - camY);
        if (dive > 0.0) {
            seaTarget(sky, depth, mode == MODE_SWIMMER);
        } else {
            colourSource = SOURCE_PLAIN;
            colourLatest = false;
            colourSky = Mth.clamp(sky, 0, SKY_LEVELS - 1);
            colourFrom = -1;
            colourTo = -1;
        }
        if (dive < 1.0) {
            decodeReference();
            final double gain = dayGain(depth);
            for (int i = 0; i < 3; i++) {
                final double surfaced = Mth.clamp(REFERENCE[i] * gain, 0.0, 1.0);
                SEA_TARGET[i] = dive > 0.0 ? surfaced + (SEA_TARGET[i] - surfaced) * dive : surfaced;
            }
        }
        final boolean snap = !seaSet || now - seaMs > COLOUR_SNAP_MS;
        final double rate = snap ? 1.0 : 1.0 - Math.exp(-(now - seaMs) / 1000.0 / COLOUR_SECONDS);
        for (int i = 0; i < 3; i++) {
            SEA[i] += (SEA_TARGET[i] - SEA[i]) * rate;
            FRAME.seaColour[i] = (float) SEA[i];
        }
        seaSet = true;
        seaMs = now;
    }

    /**
     * (Mode 3) The colour her glass fogs toward for a swimmer, F, linear, into FRAME.seaColour: the latest measurement
     * of the pack's own underwater colour at the camera's sky light ({@code sky}), else the latest ones nearest it
     * (between them, or carried over from one side by the model's depth term: within a few blocks of the surface, at sky
     * light 12 to 15, which is never measured, the deeper ones carried up), else the model there. The one place mode 3's
     * fog colour comes from. It shares the sea colour's smoothing, so swimming in through her door to mode 1 (which
     * reads the smoothed table the same way) changes nothing at once.
     */
    private static void swimFogColour(final ClientLevel level, final double plane, final double camY, final int sky,
        final long now) {
        seaColour(level, plane, camY, sky, MODE_SWIMMER, 1.0, now);
    }

    /**
     * The day for this frame, 0 at night to 1 by day, rain and thunder included: the sky light factor the game's own
     * light map goes by, from its night's value ({@value #NIGHT_SKY_FACTOR}) up. A lightning flash takes that factor to
     * 1, and a storm called down on a ship flashes for seconds on end, so the day is never above the one the sky light
     * level gives: no flash is in that, and without one it is the higher of the two at any time and in any weather (its
     * dusk is later and its dawn earlier). It falls at once and rises by {@value #DAY_RISE_PER_SECOND} a second at most.
     * Taken as it is in another world, or after a second without a frame of this.
     */
    private static void dayFrame(final ClientLevel level, final Camera camera, final float partialTick,
        final long now) {
        final float sky = camera.attributeProbe().getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, partialTick);
        final float lightLevel = camera.attributeProbe().getValue(EnvironmentAttributes.SKY_LIGHT_LEVEL, partialTick);
        final double byFactor = Mth.clamp((sky - NIGHT_SKY_FACTOR) / (1.0 - NIGHT_SKY_FACTOR), 0.0, 1.0);
        final double byLevel = Mth.clamp((lightLevel - NIGHT_SKY_LEVEL) / (DAY_SKY_LEVEL - NIGHT_SKY_LEVEL), 0.0, 1.0);
        final double target = Math.min(byFactor, byLevel);
        dayFlash = byFactor > byLevel + FLASH_MARGIN;
        final boolean otherLevel = dayLevel.get() != level;
        if (otherLevel) {
            dayLevel = new WeakReference<>(level);
        }
        day = otherLevel || now - dayMs > COLOUR_SNAP_MS ? target
            : Math.min(target, day + DAY_RISE_PER_SECOND * Math.max(0L, now - dayMs) / 1000.0);
        dayMs = now;
    }

    /**
     * The day's brightening of the sea colour, the curve shaderFogDayBrightness drives: 1 at night, up to that near the
     * surface at noon, and a share of it {@code depth} blocks down (falling to {@value #DEEP_DAY_SHARE} of it over about
     * {@value #DAY_FADE_BLOCKS} blocks). The day is this frame's ({@link #dayFrame}). A measurement is divided by it
     * when it is taken, and the table multiplied by it when read, both at the measured level's own depth
     * ({@link #tableDepth}), so only the time of day moves a measured colour.
     */
    private static double dayGain(final double depth) {
        final double share = DEEP_DAY_SHARE + (1.0 - DEEP_DAY_SHARE) * Math.exp(-Math.max(0.0, depth) / DAY_FADE_BLOCKS);
        return 1.0 + day * (dayBrightness() - 1.0) * share;
    }

    /**
     * The depth the day's brightening of a sky light level's table entry goes by, when it is stored and when it is read
     * alike: the blocks of water the sky's light has come down through to that level, 15 less it (sky light 0, which
     * covers every depth from about 15 blocks down, at 15). One depth per level, so at the same time of day a measured
     * colour comes back exactly as it was measured, however deep it is read (in a sub at Y -34 as much as 15 blocks
     * down), as the sky light it is kept by decides the pack's colour.
     */
    private static double tableDepth(final int sky) {
        return SKY_LEVELS - 1 - Mth.clamp(sky, 0, SKY_LEVELS - 1);
    }

    /**
     * The model's darkening by depth: mix(shaderFogDepthMin, 1, sky light / 15), the full colour where the sky's whole
     * light reaches the water and shaderFogDepthMin of it where none does.
     */
    private static double depthTerm(final int sky) {
        final double min = depthMin();
        return min + (1.0 - min) * Mth.clamp(sky, 0, 15) / 15.0;
    }

    /**
     * Where the sea colour is going, linear, into SEA_TARGET, for the world's sky light {@code sky} at the camera, and
     * where it came from (colourSource, for the status line). Out of the smoothed table, or with {@code latestOnly}
     * (mode 3) the latest measurements. Measured at that sky light: its entry. Else between the nearest measured levels
     * on either side, by the sky light; or, with measured levels on one side only, the nearest carried over by the
     * model's depth term (its share at this sky light over its share there). Each is brightened by the day at this
     * level's table depth ({@link #tableDepth}). With nothing measured, or measuring off: the model, shaderFogColor
     * brightened by the day at the camera's {@code depth} under the plane, times the depth term.
     */
    private static void seaTarget(final int sky, final double depth, final boolean latestOnly) {
        decodeReference();
        final int at = Mth.clamp(sky, 0, SKY_LEVELS - 1);
        colourSky = at;
        colourFrom = -1;
        colourTo = -1;
        colourLatest = latestOnly;
        final boolean measuring = EurekaConfig.CLIENT.getShaderFogMeasure() && !measureBroken;
        final double[][] table = latestOnly ? LATEST : MEASURED;
        int below = -1;
        int above = -1;
        if (measuring && MEASURED_COUNT[at] == 0) {
            for (int s = at - 1; s >= 0 && below < 0; s--) {
                if (MEASURED_COUNT[s] > 0) {
                    below = s;
                }
            }
            for (int s = at + 1; s < SKY_LEVELS && above < 0; s++) {
                if (MEASURED_COUNT[s] > 0) {
                    above = s;
                }
            }
        }
        if (measuring && (MEASURED_COUNT[at] > 0 || below >= 0 || above >= 0)) {
            final double gain = dayGain(tableDepth(at));
            if (MEASURED_COUNT[at] > 0) {
                for (int i = 0; i < 3; i++) {
                    SEA_TARGET[i] = table[at][i] * gain;
                }
                colourSource = SOURCE_MEASURED;
            } else if (below >= 0 && above >= 0) {
                final double t = (double) (at - below) / (above - below);
                for (int i = 0; i < 3; i++) {
                    SEA_TARGET[i] = (table[below][i] + (table[above][i] - table[below][i]) * t) * gain;
                }
                colourSource = SOURCE_BETWEEN;
                colourFrom = below;
                colourTo = above;
            } else {
                final int nearest = below >= 0 ? below : above;
                final double carry = depthTerm(at) / Math.max(depthTerm(nearest), MIN_DEPTH_TERM);
                for (int i = 0; i < 3; i++) {
                    SEA_TARGET[i] = table[nearest][i] * carry * gain;
                }
                colourSource = SOURCE_CARRIED;
                colourFrom = nearest;
            }
        } else {
            final double gain = dayGain(depth);
            final double term = depthTerm(at);
            for (int i = 0; i < 3; i++) {
                SEA_TARGET[i] = REFERENCE[i] * gain * term;
            }
            colourSource = measuring ? SOURCE_MODEL : SOURCE_MODEL_OFF;
            colourLatest = false;
        }
        for (int i = 0; i < 3; i++) {
            SEA_TARGET[i] = Mth.clamp(SEA_TARGET[i], 0.0, 1.0);
        }
    }

    /** The world's sky light, 0 to 15, at a world position (the block it lies in). */
    private static int skyLightAt(final ClientLevel level, final double x, final double y, final double z) {
        return Mth.clamp(level.getBrightness(LightLayer.SKY, SCRATCH_POS.set(Mth.floor(x), Mth.floor(y),
            Mth.floor(z))), 0, 15);
    }

    /** shaderFogColor as a linear colour, decoded again only when the text changes; not a colour, the default's. */
    private static void decodeReference() {
        final String text = EurekaConfig.CLIENT.getShaderFogColor();
        if (referenceText != null && referenceText.equals(text)) {
            return;
        }
        referenceText = text;
        int rgb = parseColour(text);
        referenceValid = rgb >= 0;
        if (rgb < 0) {
            rgb = parseColour(DEFAULT_COLOUR);
        }
        REFERENCE[0] = srgbToLinear(((rgb >> 16) & 0xFF) / 255.0);
        REFERENCE[1] = srgbToLinear(((rgb >> 8) & 0xFF) / 255.0);
        REFERENCE[2] = srgbToLinear((rgb & 0xFF) / 255.0);
    }

    /** An sRGB hex colour, six hex digits with a leading # allowed, as 0xRRGGBB; -1 when the text is not one. */
    public static int parseColour(final String text) {
        if (text == null) {
            return -1;
        }
        String digits = text.trim();
        if (digits.startsWith("#")) {
            digits = digits.substring(1);
        }
        if (digits.length() != 6) {
            return -1;
        }
        int rgb = 0;
        for (int i = 0; i < 6; i++) {
            final char c = digits.charAt(i);
            final int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10
                : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
            if (digit < 0) {
                return -1;
            }
            rgb = rgb << 4 | digit;
        }
        return rgb;
    }

    private static double srgbToLinear(final double c) {
        return c < 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double linearToSrgb(final double c) {
        final double v = Math.max(c, 0.0);
        return v < 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055;
    }

    // The settings, held to what the commands take (a hand-edited config can hold anything).

    /** The shader sub fog's clear start, in blocks of sea: 0 or more. */
    private static double subFogStart() {
        return Math.max(0.0, EurekaConfig.CLIENT.getShaderSubFogStart());
    }

    /** Its end, in blocks of sea: held {@value #MIN_FOG_LENGTH} past the start at least (the command keeps it past). */
    private static double subFogEnd() {
        return Math.max(EurekaConfig.CLIENT.getShaderSubFogEnd(), subFogStart() + MIN_FOG_LENGTH);
    }

    /** Its length: the end less the start, the blocks of weighed sea from the start's edge to the full sea colour. */
    private static double subFogLength() {
        return subFogEnd() - subFogStart();
    }

    /** Its clarity sphere's chunks past her hull: 0 (none) to the vanilla sub fog's cap. */
    private static int subFogChunks() {
        final int chunks = EurekaConfig.CLIENT.getShaderSubFogClarityChunks();
        return Math.max(0, Math.min(SubFogSphere.MAX_CLARITY_CHUNKS, chunks));
    }

    /** Whether that fog (a FOG_ code) is switched on. */
    private static boolean fogOn(final int fog) {
        return switch (fog) {
            case FOG_SUB -> EurekaConfig.CLIENT.getShaderSubFog();
            case FOG_SUB2 -> EurekaConfig.CLIENT.getShaderSubFog2();
            case FOG_HULL -> EurekaConfig.CLIENT.getShaderHullFog();
            default -> false;
        };
    }

    /** That fog's clarity sphere past her hull, in chunks, held to what the sphere takes; 0 for no fog (mode 3). */
    private static int fogChunks(final int fog) {
        final int chunks = switch (fog) {
            case FOG_SUB -> subFogChunks();
            case FOG_SUB2 -> EurekaConfig.CLIENT.getShaderSubFog2ClarityChunks();
            case FOG_HULL -> EurekaConfig.CLIENT.getShaderHullFogClarityChunks();
            default -> 0;
        };
        return Math.max(0, Math.min(SubFogSphere.MAX_CLARITY_CHUNKS, chunks));
    }

    /** The sea's strength at that sphere's centre, in percent of the plain sea's: 1 to 100. */
    private static double subFogCenterStrength() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderSubFogCenterStrength(), 1.0, 100.0);
    }

    /** And at its edge, 1 to 100 (read as the centre's where it is lower: {@link #sphereFrame}). */
    private static double subFogEdgeStrength() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderSubFogEdgeStrength(), 1.0, 100.0);
    }

    private static double dayBrightness() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderFogDayBrightness(), 1.0, 10.0);
    }

    private static double glassBrightness() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderFogGlassBrightness(), 0.0, 4.0);
    }

    private static double swimEnd() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderFogSwimEnd(), 4.0, 256.0);
    }

    private static double depthMin() {
        return Mth.clamp(EurekaConfig.CLIENT.getShaderFogDepthMin(), 0.0, 1.0);
    }

    /** /vs shader-fog debug: 0 off, 1 the fog amount as grey, 2 which depth said what, 3 a tint by mode. Not saved. */
    public static void setDebugView(final int view) {
        debugView = Math.max(0, Math.min(3, view));
    }

    /**
     * A /vs shader-fog or /vs shader-sub-fog command changed the settings: the status line it prints waits for a frame
     * under them (as SubFogClient's does for the vanilla fogs' commands).
     */
    public static void settingsChanged() {
        settingsSeq++;
    }

    /**
     * (The world's edge) The render distance in blocks, where vanilla's own fog is full: {@value #EDGE_MIN_DISTANCE} at
     * least.
     */
    private static double worldEdge(final Minecraft mc) {
        return Math.max(mc.gameRenderer.getRenderDistance(), EDGE_MIN_DISTANCE);
    }

    /**
     * Whether the sea is taken to its colour by that edge: only a sea clearer somewhere than the approved look (a clear
     * start, a length over {@value #APPROVED_LENGTH} blocks, or a clarity sphere).
     */
    private static boolean edgeFades(final boolean sphere) {
        return sphere || subFogStart() > 0.0 || subFogLength() > APPROVED_LENGTH;
    }

    /** And vanilla's ramp short of it: a tenth of it, {@value #EDGE_RAMP_MIN} to {@value #EDGE_RAMP_MAX} blocks. */
    private static double edgeRamp(final double edge) {
        return Mth.clamp(edge * EDGE_RAMP_SHARE, EDGE_RAMP_MIN, EDGE_RAMP_MAX);
    }

    // endregion

    // region measurement (the fog colour)

    /**
     * In a swimmer's capture (the legacy underwater look aside): whether this frame measures the pack's underwater
     * colour, and if so its numbers, taken now (measureSky, measureGain, measureFar). Due every {@value #MEASURE_EVERY}
     * frames with no readback in flight, while switched on and working; then the frame measures unless Night Vision or
     * Conduit Power is on or lightning lights the sky (the pack may brighten its view by them) or the camera is less than
     * {@value #MEASURE_MIN_DEPTH} blocks under the water's surface over it (the surface and its window fill the level
     * view there). Either way the next one is due {@value #MEASURE_EVERY} frames on, so the water over the camera is
     * counted that seldom too.
     */
    private static boolean measureDue(final ClientLevel level, final Camera camera, final Vec3 cam) {
        if (measureBroken || !EurekaConfig.CLIENT.getShaderFogMeasure() || framesSinceMeasure < MEASURE_EVERY
            || ShaderFogGl.measurePending()) {
            return false;
        }
        framesSinceMeasure = 0;
        if (camera.entity() instanceof final LivingEntity living
            && (living.hasEffect(MobEffects.NIGHT_VISION) || living.hasEffect(MobEffects.CONDUIT_POWER))) {
            measureSkip = "Night Vision or Conduit Power is on (the pack may brighten its view by them)";
            return false;
        }
        if (dayFlash) {
            measureSkip = "lightning lights the sky (the pack may brighten its view by it)";
            return false;
        }
        final double depth = waterOver(level, cam);
        if (depth < MEASURE_MIN_DEPTH) {
            measureSkip = String.format(Locale.ROOT, "the camera is %.1f blocks under the surface, under %.0f",
                Math.max(0.0, depth), MEASURE_MIN_DEPTH);
            return false;
        }
        measureSky = skyLightAt(level, cam.x, cam.y, cam.z);
        // The day's brightening at the level's own table depth, not the camera's: read back at that same depth, so it
        // cancels at the same time of day however deep the entry is read.
        measureGain = dayGain(tableDepth(measureSky));
        measureFar = (float) (Minecraft.getInstance().gameRenderer.getRenderDistance() * MEASURE_FAR_SHARE);
        return true;
    }

    /**
     * How far the camera is under the water's surface over it, in blocks: up from the camera's block through water (a
     * waterlogged block's included) to the first block that holds none, at most {@value #MEASURE_SCAN_BLOCKS}. Not in
     * water at all: 0 or less.
     */
    private static double waterOver(final ClientLevel level, final Vec3 cam) {
        final int x = Mth.floor(cam.x);
        final int y = Mth.floor(cam.y);
        final int z = Mth.floor(cam.z);
        for (int up = 0; up < MEASURE_SCAN_BLOCKS; up++) {
            if (!level.getFluidState(SCRATCH_POS.set(x, y + up, z)).is(FluidTags.WATER)) {
                return y + up - cam.y;
            }
        }
        return MEASURE_SCAN_BLOCKS;
    }

    /**
     * A swimmer's frame due to measure whose capture stood down (no dived sub near, her glass switched off): copy A and
     * this frame's inverse projection-view taken for the measurement alone. Nothing without a depth to copy.
     */
    private static void measureCapture(final Matrix4fc modelView, final Matrix4fc projection) {
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (!targetReadable(main)) {
            return;
        }
        SCRATCH_PROJECTION.set(projection).mul(SCRATCH_VIEW.set(modelView)).invert();
        SCRATCH_FLOAT.set(SCRATCH_PROJECTION).get(FRAME.invProjView, 0);
        copyA(main);
        measureCaptured = true;
    }

    /**
     * At the draw, before anything of Armada's: the measurement begun ({@link ShaderFogGl#measure}) off the pack's frame
     * as it stands, with the numbers its capture took, unless the main target changed since. Its readback comes back in
     * a later frame ({@link #pollMeasurement}). A failure, or a GL error in its first pass, turns the measurement alone
     * off until the game restarts, with one WARN; the colour goes on by the model.
     */
    private static void measureNow() {
        if (measureBroken) {
            return;
        }
        final RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (targetChanged(main)) {
            measureSkip = "the main target changed between the capture and the draw";
            return;
        }
        try {
            // The table is this world's and this load of the pack's from here on (emptied first if it was another's).
            tableOwner();
            final boolean checkErrors = !measureErrorsChecked;
            if (checkErrors) {
                ShaderFogGl.drainErrors();
            }
            final boolean begun = ShaderFogGl.measure(glId(main.getColorTexture()), glId(main.getDepthTexture()),
                capturedWidth, capturedHeight, FRAME.invProjView, measureFar);
            if (checkErrors) {
                measureErrorsChecked = true;
                final int error = ShaderFogGl.takeError();
                if (error != 0) {
                    throw new IllegalStateException("GL error 0x" + Integer.toHexString(error) + " in its first "
                        + "measurement (" + capturedWidth + "x" + capturedHeight + ")");
                }
            }
            if (begun) {
                pendingSky = measureSky;
                pendingGain = measureGain;
                pendingGeneration = measureGeneration;
                measuresBegun++;
                measureSkip = null;
            }
        } catch (final Throwable t) {
            measureFail("could not measure", t);
        }
    }

    /**
     * Head of each frame: the measurement's readback, if one is in flight, asked after without a wait; one that came back
     * goes into the table ({@link #measured}), one given up is counted. A failure turns the measurement off.
     */
    private static void pollMeasurement() {
        if (measureBroken || !ShaderFogGl.measurePending()) {
            return;
        }
        try {
            final int got = ShaderFogGl.pollMeasurement(MEASURE_OUT);
            if (got == ShaderFogGl.MEASURE_READY) {
                measured(MEASURE_OUT);
            } else if (got == ShaderFogGl.MEASURE_LOST) {
                measuresLost++;
            }
        } catch (final Throwable t) {
            measureFail("could not read its measurement back", t);
        }
    }

    /**
     * A measurement come back ({@code got}: the open-sea samples' mean colour, linear, and their count): into the table
     * at the sky light it was taken at, divided by the day's brightening then, as its latest and folded into its
     * smoothed entry ({@value #MEASURE_SMOOTHING} of the way; the first sets it). Dropped when a measure-reset came
     * since it was begun, or with fewer than {@value #MEASURE_MIN_SAMPLES} open-sea samples (the view was mostly seabed,
     * hull or surface). The first one taken is logged.
     */
    private static void measured(final float[] got) {
        if (pendingGeneration != measureGeneration) {
            return;
        }
        final float samples = got[3];
        if (!(samples >= MEASURE_MIN_SAMPLES) || !Float.isFinite(got[0]) || !Float.isFinite(got[1])
            || !Float.isFinite(got[2])) {
            measuresFew++;
            measureSkip = String.format(Locale.ROOT, "too few open-sea samples (%d of %d, %d wanted): the view held "
                + "mostly seabed, hull or surface", Float.isFinite(samples) ? Math.round(samples) : 0,
                ShaderFogGl.MEASURE_CELLS, MEASURE_MIN_SAMPLES);
            return;
        }
        final int sky = Mth.clamp(pendingSky, 0, SKY_LEVELS - 1);
        final double gain = Math.max(pendingGain, 1.0e-3);
        final boolean first = MEASURED_COUNT[sky] == 0;
        for (int i = 0; i < 3; i++) {
            final double c = Math.max(0.0, got[i]) / gain;
            LATEST[sky][i] = c;
            MEASURED[sky][i] = first ? c : MEASURED[sky][i] + (c - MEASURED[sky][i]) * MEASURE_SMOOTHING;
        }
        MEASURED_COUNT[sky]++;
        measuresTaken++;
        lastMeasureMs = System.currentTimeMillis();
        lastMeasureSky = sky;
        lastMeasureSamples = Math.round(samples);
        measureSkip = null;
        if (!measureLogged) {
            measureLogged = true;
            LOGGER.info(String.format(Locale.ROOT, "Shader fog colour: first measurement of the pack's underwater "
                + "colour: #%s at sky light %d (%d open-sea samples of %d), #%s as at night (day brightening x%.2f)",
                hex(got[0], got[1], got[2]), sky, lastMeasureSamples, ShaderFogGl.MEASURE_CELLS,
                hex(MEASURED[sky][0], MEASURED[sky][1], MEASURED[sky][2]), gain));
        }
    }

    /** The measurement could not run: off until the game restarts, with one WARN; the colour goes on by the model. */
    private static void measureFail(final String what, final Throwable t) {
        measureBroken = true;
        measureCaptured = false;
        final String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        measureBrokenReason = what + ": " + message;
        LOGGER.warn("Shader fog colour measurement " + what + ": " + message + ". It stays off until the game "
            + "restarts; the sea colour goes on by shaderFogColor, shaderFogDayBrightness and shaderFogDepthMin.", t);
        releaseMeasure();
    }

    /** The measurement's GL objects let go. Render thread, outside the draw's bracket. */
    private static void releaseMeasure() {
        try {
            ShaderFogGl.releaseMeasure();
        } catch (final Throwable t) {
            // Deleting a few small objects cannot hurt the frame; a context that refuses even that has failed already.
            LOGGER.debug("Shader fog measurement objects could not be deleted", t);
        }
    }

    /**
     * /vs shader-fog measure-reset: the measured table emptied, so the sea colour goes back to the model until the next
     * measurements (a readback in flight is dropped when it comes back). The settings are left as they are.
     */
    public static void resetMeasurements() {
        clearTable();
        measuresBegun = 0L;
        measuresTaken = 0L;
        measuresFew = 0L;
        measuresLost = 0L;
        lastMeasureMs = 0L;
        lastMeasureSky = -1;
        lastMeasureSamples = 0;
        measureSkip = null;
    }

    /** The measured table emptied, and a readback in flight dropped when it comes back (its generation is old). */
    private static void clearTable() {
        for (int s = 0; s < SKY_LEVELS; s++) {
            MEASURED_COUNT[s] = 0;
            for (int i = 0; i < 3; i++) {
                MEASURED[s][i] = 0.0;
                LATEST[s][i] = 0.0;
            }
        }
        measureGeneration++;
    }

    /** Whether anything is measured or a readback is in flight: then whose the table is matters (tableOwner). */
    private static boolean measureHeld() {
        return anyMeasured() || ShaderFogGl.measurePending();
    }

    /** Whether any sky light level of the table holds a measurement. */
    private static boolean anyMeasured() {
        for (int s = 0; s < SKY_LEVELS; s++) {
            if (MEASURED_COUNT[s] > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * The measured table belongs to the world and the load of the shaderpack it was measured in: the pack's water may
     * look otherwise in another world or dimension, and another pack, a reload or a change of the pack's options (each a
     * new load: {@link SubAirClient#currentShaderPack}) is another colour altogether, which the smoothing would take
     * many measurements to reach, and never for a sky light not swum at again (deep down, dived only). So a change of
     * either empties it, once, logged, the measuring counters left as they are; then it is the new one's. Asked once a
     * frame while anything is measured or in flight, and as a measurement is begun.
     */
    private static void tableOwner() {
        final ClientLevel level = Minecraft.getInstance().level;
        final Object pack = SubAirClient.currentShaderPack();
        if (measureLevel.get() == level && measurePack.get() == pack) {
            return;
        }
        final boolean entries = anyMeasured();
        if (entries || ShaderFogGl.measurePending()) {
            clearTable();
        }
        if (entries) {
            final boolean otherWorld = measureLevel.get() != level;
            tablesEmptied++;
            LOGGER.info("Shader fog colour: the measured table was emptied ({}); the sea colour goes by the model until "
                + "the pack's underwater colour is measured again", otherWorld ? "another world or dimension"
                : "another shaderpack, or the pack reloaded or its options changed");
        }
        measureLevel = new WeakReference<>(level);
        measurePack = new WeakReference<>(pack);
    }

    /** A linear colour as sRGB hex digits, RRGGBB. */
    private static String hex(final double red, final double green, final double blue) {
        return String.format(Locale.ROOT, "%02X%02X%02X", toByte(linearToSrgb(red)), toByte(linearToSrgb(green)),
            toByte(linearToSrgb(blue)));
    }

    // endregion

    // region status

    /** One line for /vs sub-status: the switch, the pack, and what the last frame came to. */
    public static String describe() {
        final StringBuilder out = new StringBuilder();
        final boolean on = EurekaConfig.CLIENT.getShaderFog();
        out.append(on ? "on" : "off").append(", shaderpack ")
            .append(SubAirClient.shaderPackInUse() ? "active" : "not active");
        if (broken) {
            out.append(" | BROKEN (").append(brokenReason).append("): off until the game restarts");
        } else if (!on) {
            out.append(" | not in use (").append(REASON_OFF).append(")");
        } else if (System.currentTimeMillis() - statusMs > STATUS_FRESH_MS) {
            // Every main-pass call of the hook leaves a status, a capture or a stand-down: this is the hook not running.
            out.append(" | not in use (its hook has not run lately: no world drawn)");
        } else if (statusSeq != settingsSeq) {
            // A command a moment ago (it prints this line): the last frame was drawn under the old settings.
            out.append(" | changed, they apply from the next frame (run /vs sub-status again to see them)");
        } else if (statusReason != null) {
            out.append(" | not drawing (").append(statusReason);
            // A swimmer's sub whose glass can not be kept from the pack for a lasting reason: which, and the details.
            if (REASON_SWIM_GLASS_BROKEN.equals(statusReason) || REASON_SWIM_UNAVAILABLE.equals(statusReason)
                || REASON_SWIM_OVER_CAP.equals(statusReason) || REASON_SWIM_OVER_FACES.equals(statusReason)) {
                out.append("; ship ").append(statusLastingShip);
                if (REASON_SWIM_UNAVAILABLE.equals(statusReason)) {
                    final String why = ShaderFogHide.unavailableReason();
                    out.append(": ").append(why != null ? why : "its hook is not available");
                } else if (REASON_SWIM_OVER_CAP.equals(statusReason)) {
                    out.append(String.format(Locale.ROOT, ", her block box %d cells", statusLastingCells));
                }
            }
            out.append(")");
        } else if (statusMode == MODE_SWIMMER) {
            out.append(String.format(Locale.ROOT, " | mode 3 (swimming: a dived sub's glass seen from outside, no fog "
                + "drawn, the pack's own underwater look fogs the view), ship %d, %.1f blocks away, shell %dx%dx%d, "
                + "plane Y %.2f, camera Y %.1f, world sky light at her %d", statusShip, statusSwimDistance,
                statusShellX, statusShellY, statusShellZ, statusPlane, statusCameraY, statusSkyLight));
        } else {
            out.append(String.format(Locale.ROOT, " | mode %d (%s), ship %d, shell %dx%dx%d (%s), %s, camera Y %.1f",
                statusMode, modeText(statusMode), statusShip,
                statusShellX, statusShellY, statusShellZ, statusDryShell ? "her dry air" : "her whole box until her air "
                    + "is read", Double.isNaN(statusPlane) ? "no water plane" : String.format(Locale.ROOT,
                    "plane Y %.2f", statusPlane), statusCameraY));
            if (statusHeld) {
                out.append(", held under the plane (the camera has just risen out of the water in her air)");
            }
        }
        if (hookMissing) {
            out.append(" | draw hook missing (captures are not being drawn: see the log)");
        }
        // The glass redraw: its switch, and what the last captured frame came to for it while the fog is drawing (and
        // that frame was under the settings as they stand).
        final boolean drawing = !broken && on && System.currentTimeMillis() - statusMs <= STATUS_FRESH_MS
            && statusReason == null && statusSeq == settingsSeq;
        out.append(" | glass ");
        if (glassBroken) {
            out.append("BROKEN (").append(glassBrokenReason).append("): off until the game restarts");
        } else if (!EurekaConfig.CLIENT.getShaderFogGlass()) {
            out.append("off");
        } else if (!drawing) {
            out.append("on");
        } else if (glassReason == null) {
            out.append(String.format(Locale.ROOT, "on, %d faces", glassFaces));
            if (statusMode == MODE_SWIMMER) {
                if (statusHidden) {
                    out.append(", pack glass hidden (her glass drawn by Armada alone, ").append(orderText())
                        .append(", plain alpha, fogged by the swim fog, its sea-facing faces lit by the sea's sky "
                            + "light)");
                } else {
                    out.append(", left to the pack this frame (not hidden: ").append(hideText(statusHideCode))
                        .append("; nothing is drawn over it)");
                }
            } else if (statusHidden) {
                out.append(", pack glass hidden (her glass drawn by Armada alone, ").append(orderText())
                    .append(", plain alpha blending)");
            } else {
                out.append(", blended over the pack's glass ").append(orderText()).append(" (not hidden: ")
                    .append(hideText(statusHideCode)).append("), one weight for red, green and blue");
            }
        } else if (GLASS_TOO_LARGE.equals(glassReason)) {
            out.append(String.format(Locale.ROOT, "skipped (her block box is %d cells and her shell %d, over the caps "
                + "of %d and %d)", ShaderFogGlass.boxCells(), ShaderFogGlass.shellCells(),
                ShaderFogGlass.MAX_BOX_CELLS, ShaderFogGlass.MAX_SHELL_CELLS));
        } else {
            out.append(GLASS_WAITING.equals(glassReason) ? "waiting (" : "skipped (").append(glassReason).append(')');
        }
        out.append(String.format(Locale.ROOT, ", brightness %.2f", glassBrightness()));
        // The settings as they stand: a change made a moment ago shows here before it reaches a frame.
        out.append(String.format(Locale.ROOT, " | sea %s", EurekaConfig.CLIENT.getShaderFogColor()));
        if (!referenceValid) {
            out.append(" (not a hex colour: ").append(DEFAULT_COLOUR).append(" stands)");
        }
        if (seaSet) {
            out.append(", now #").append(hex(SEA[0], SEA[1], SEA[2])).append(" (").append(colourSourceText());
            if (colourSource == SOURCE_MEASURED || colourSource == SOURCE_BETWEEN || colourSource == SOURCE_CARRIED) {
                out.append(statusMode != MODE_SWIMMER && diveColour < 1.0
                    ? "; shaderFogColor is still mixed in, less the deeper she goes"
                    : "; shaderFogColor is not used while measured: /vs shader-fog measure false");
            }
            out.append(')');
        }
        // (The shader sub fog's range, sphere and strengths have their own line: describeSubFog.)
        out.append(String.format(Locale.ROOT, ", day x%.2f, depth-min %.2f, linear blend %s, swim end %.0f",
            dayBrightness(), depthMin(), EurekaConfig.CLIENT.getShaderFogLinearBlend(), swimEnd()));
        out.append(", eye light ").append(eyeLight());
        if (!eyeSkyAsked && SubAirClient.shaderPackInUse()) {
            out.append(" (never asked for: this Iris is not one Armada knows, so packs may take a dived sub for a cave)");
        } else if (eyeSkyBroken) {
            out.append(" (BROKEN: off until the game restarts)");
        } else if (eyeSky >= 0) {
            out.append(String.format(Locale.ROOT, " (the pack is told %d at the eye now)", eyeSky));
        }
        out.append(String.format(Locale.ROOT, " | frames captured %d, drawn %d (with glass %d, pack glass hidden %d), "
            + "missed-draw %d, skipped %d", framesCaptured, framesDrawn, framesGlass, framesHidden, missedDraws,
            skippedDraws));
        if (hideOutOfView > 0) {
            out.append(String.format(Locale.ROOT, ", her glass out of view (no translucent draw for her) %d",
                hideOutOfView));
        }
        if (hideNotSkipped > 0) {
            out.append(String.format(Locale.ROOT, ", no translucent draw at all reached the hook on VS2's glass draw "
                + "%d", hideNotSkipped));
        }
        if (debugView != 0) {
            out.append(" | debug view ").append(debugView);
        }
        return out.toString();
    }

    /**
     * (The shader sub fog) A line for /vs sub-status: /vs shader-sub-fog's switch, start and end, the plain sea's
     * absorption they come to, the clarity sphere's radius and strengths, the world's edge the sea is full by, and what
     * the last captured frame drew of them (once a frame has been drawn under the settings as they stand).
     */
    public static String describeSubFog() {
        final double absorb = APPROVED_STRENGTH * APPROVED_LENGTH / subFogLength();
        final StringBuilder out = new StringBuilder();
        if (EurekaConfig.CLIENT.getShaderSubFog()) {
            out.append("on");
        } else {
            // The hull light is not this switch's: while it is on, a dived sub's hull keeps the sea's light.
            out.append("off (the camera under water in her sub air: the pack's own look").append(EurekaConfig.CLIENT.getShaderFogHullLight()
                ? ", but for the hull light, which keeps its own switch)" : ")");
        }
        out.append(String.format(Locale.ROOT, ", start %.0f, end %.0f (the plain sea's absorption per block %.4f red, "
            + "%.4f green, %.4f blue: the base times %.3f, that is 0.25 x 96 / %.0f), radius %d chunks, strength "
            + "%.0f at the centre / %.0f at the edge", subFogStart(), subFogEnd(), absorb * ABSORB_RED,
            absorb * ABSORB_GREEN, absorb * ABSORB_BLUE, absorb, subFogLength(), subFogChunks(),
            subFogCenterStrength(), Math.max(subFogCenterStrength(), subFogEdgeStrength())));
        if (subFogEdgeStrength() < subFogCenterStrength()) {
            out.append(" (an edge set below the centre's reads as the centre's)");
        }
        if (subFogChunks() > 0 && subFogCenterStrength() >= 100.0) {
            out.append(" (the radius does nothing until the centre is under 100: /vs shader-sub-fog strength 10 100)");
        } else if (subFogChunks() == 0 && subFogCenterStrength() < 100.0) {
            out.append(" (this fog has no sphere until its radius is over 0: /vs shader-sub-fog radius 8; shader-sub-fog2 "
                + "and shader-hull-fog use the strengths with a radius of their own)");
        }
        // (The world's edge) As the next frame will take it.
        final Minecraft mc = Minecraft.getInstance();
        if (!edgeFades(subFogChunks() > 0 && subFogCenterStrength() < 100.0)) {
            out.append(", no fade at the render distance (no clearer than the default look)");
        } else if (mc.gameRenderer != null) {
            final double near = worldEdge(mc);
            final double edge = Math.max(near, FRAME.voxyReach);
            out.append(String.format(Locale.ROOT, ", wholly the sea colour by %s (from %.0f to %.0f blocks out)",
                edge > near ? "the end of Voxy's distant terrain" : "the render distance: no setting sees past it",
                edge - edgeRamp(edge), edge));
        }
        out.append(" | ").append(ShaderFogVoxy.describe());
        final boolean fresh = !broken && EurekaConfig.CLIENT.getShaderFog()
            && System.currentTimeMillis() - statusMs <= STATUS_FRESH_MS;
        final boolean drawing = fresh && statusReason == null && statusSeq == settingsSeq;
        if (broken) {
            out.append(" | NOT DRAWN: the shader fog is broken until the game restarts (see the Shader fog line)");
        } else if (!EurekaConfig.CLIENT.getShaderFog()) {
            out.append(" | not drawn: /vs shader-fog is off");
        } else if (!SubAirClient.shaderPackInUse()) {
            out.append(" | not drawn: no shaderpack in use");
        } else if (fresh && statusSeq != settingsSeq) {
            // A command a moment ago (it prints this line): the last frame's sphere was the old settings'.
            out.append(" | changed, they apply from the next frame (run /vs sub-status again to see them)");
        } else if (drawing && statusFog == FOG_SUB && statusMode == MODE_DIVED) {
            out.append(" | dived now: ").append(sphereText());
        } else if (drawing && statusFog == FOG_SUB) {
            out.append(" | under the plane now, her top above the water: ").append(sphereText());
        } else if (drawing && statusFog != FOG_NONE) {
            out.append(" | not drawn now (the camera is not under water in her sub air: see Shader ")
                .append(statusFog == FOG_HULL ? "hull fog)" : "sub fog 2)");
        } else if (fresh && statusReason != null) {
            out.append(" | not drawn now (").append(statusReason).append(')');
        }
        return out.toString();
    }

    /** (The surface fogs) A line for /vs sub-status: the shader sub fog 2's switch and radius, and what it drew last. */
    public static String describeSubFog2() {
        return describeSurface(FOG_SUB2);
    }

    /** (The surface fogs) A line for /vs sub-status: the shader hull fog's switch and radius, and what it drew last. */
    public static String describeHullFog() {
        return describeSurface(FOG_HULL);
    }

    private static String describeSurface(final int fog) {
        final int chunks = fogChunks(fog);
        final StringBuilder out = new StringBuilder(String.format(Locale.ROOT, "%s, radius %d chunks",
            fogOn(fog) ? "on" : "off", chunks));
        if (chunks > 0 && subFogCenterStrength() >= 100.0) {
            out.append(" (it does nothing while shader-sub-fog's strength is 100 at the centre)");
        }
        out.append(String.format(Locale.ROOT, ", with shader-sub-fog's start %.0f, end %.0f and strengths %.0f / %.0f",
            subFogStart(), subFogEnd(), subFogCenterStrength(), Math.max(subFogCenterStrength(), subFogEdgeStrength())));
        if (subFogStart() > 0.0) {
            out.append(String.format(Locale.ROOT, " (the first %.0f blocks of sea past her hull stay clear: over a seabed "
                + "nearer than that there is no fog to see)", subFogStart()));
        }
        final boolean fresh = !broken && EurekaConfig.CLIENT.getShaderFog()
            && System.currentTimeMillis() - statusMs <= STATUS_FRESH_MS;
        if (broken) {
            out.append(" | NOT DRAWN: the shader fog is broken until the game restarts (see the Shader fog line)");
        } else if (!EurekaConfig.CLIENT.getShaderFog()) {
            out.append(" | not drawn: /vs shader-fog is off");
        } else if (!SubAirClient.shaderPackInUse()) {
            out.append(" | not drawn: no shaderpack in use (see Vanilla ").append(fog == FOG_HULL ? "hull fog)"
                : "sub surface fog)");
        } else if (fresh && statusSeq != settingsSeq) {
            out.append(" | changed, it applies from the next frame (run /vs sub-status again to see it)");
        } else if (!fogOn(fog) || !fresh) {
            // Nothing more to say: it is off, or no world has been drawn lately.
            return out.toString();
        } else if (statusReason != null) {
            out.append(" | not drawn now (").append(statusReason).append(')');
        } else if (statusFog == fog) {
            final double above = statusCameraY - statusPlane;
            out.append(String.format(Locale.ROOT, " | on now, ship %d (%d cells of %s), camera %.1f blocks %s, %s",
                statusShip, statusCells, fog == FOG_HULL ? "hull air" : "sub air", Math.abs(above), above >= 0.0
                ? "above the water (only the sea seen through her is fogged)" : "below the water's level",
                sphereText()));
            if (statusOutside) {
                out.append(", seen from outside (nobody aboard need be)");
            }
            if (statusHoles > 1) {
                out.append(String.format(Locale.ROOT, ", and %d more ship(s) in view", statusHoles - 1));
            }
            if (worldMissed > 0) {
                out.append(String.format(Locale.ROOT, ", %d frame(s) left unfogged for want of the depth after the "
                    + "world's water", worldMissed));
            }
        } else if (statusMode == MODE_SWIMMER) {
            out.append(" | not drawn now (the camera is in the sea: the pack's own underwater look has it)");
        } else {
            out.append(" | not drawn now (").append(switch (statusFog) {
                case FOG_SUB -> "the camera is under water in a sub's air: that is the shader sub fog's";
                case FOG_HULL -> "a boat with hull air has the frame: see Shader hull fog";
                default -> "a submarine at the surface has the frame: see Shader sub fog 2";
            }).append(')');
        }
        return out.toString();
    }

    /** The last captured frame's clarity sphere in words, or why it drew none. */
    private static String sphereText() {
        if (statusSphereRadius > 0.0) {
            final String sphere = String.format(Locale.ROOT, "sphere %.0f blocks, camera %.1f from its centre",
                statusSphereRadius, statusSphereCamera);
            return diveShare <= 0.0 || diveShare >= 1.0 || statusFog == FOG_HULL ? sphere : sphere + String.format(
                Locale.ROOT, " (%.0f percent of the way from shader-sub-fog2's radius to shader-sub-fog's by her depth)",
                diveShare * 100.0);
        }
        if (statusSphereChunks == 0) {
            return "no sphere (radius 0 chunks: the plain sea)";
        }
        if (subFogCenterStrength() >= 100.0) {
            return "no sphere drawn (100 at the centre: the plain sea throughout)";
        }
        return "no sphere yet (her dry air is still being read)";
    }

    private static int toByte(final double c) {
        return (int) Math.round(Mth.clamp(c, 0.0, 1.0) * 255.0);
    }

    /** Where the last captured frame's sea colour came from, for the status line. */
    private static String colourSourceText() {
        final String measured = colourLatest ? "the latest measurement" : "measured";
        return switch (colourSource) {
            case SOURCE_MEASURED -> String.format(Locale.ROOT, "%s at sky light %d", measured, colourSky);
            case SOURCE_BETWEEN -> String.format(Locale.ROOT, "%s, between sky light %d and %d, for %d",
                colourLatest ? "the latest measurements" : "measured", colourFrom, colourTo, colourSky);
            case SOURCE_CARRIED -> String.format(Locale.ROOT, "%s at sky light %d, carried to %d by the model's "
                + "depth term (depth-min %.2f)", measured, colourFrom, colourSky, depthMin());
            case SOURCE_PLAIN -> "shaderFogColor brightened by day (her shell above the water: no depth or measurement)";
            case SOURCE_MODEL_OFF -> String.format(Locale.ROOT, "the model at sky light %d: measuring is off",
                colourSky);
            default -> String.format(Locale.ROOT, "the model at sky light %d: nothing measured that applies",
                colourSky);
        };
    }

    /**
     * A second line for /vs sub-status: the measurement of the pack's underwater colour, its switch, the table in
     * short (each measured sky light's colour as at night, and how many measurements went into it), the last one, and
     * why the last one due was not taken.
     */
    public static String describeColour() {
        final StringBuilder out = new StringBuilder();
        if (measureBroken) {
            out.append("measuring BROKEN (").append(measureBrokenReason).append("): off until the game restarts, the "
                + "model alone");
        } else if (!EurekaConfig.CLIENT.getShaderFogMeasure()) {
            out.append("measuring off (the model alone: shaderFogColor, brightened by day, darkened by depth to "
                + "depth-min)");
        } else {
            out.append(String.format(Locale.ROOT, "measuring on (every %d frames while swimming under a shaderpack, "
                + "at least %.0f blocks under the surface, looking out level to the open sea)", MEASURE_EVERY,
                MEASURE_MIN_DEPTH));
        }
        final StringBuilder table = new StringBuilder();
        for (int s = 0; s < SKY_LEVELS; s++) {
            if (MEASURED_COUNT[s] > 0) {
                if (table.length() > 0) {
                    table.append(", ");
                }
                table.append(s).append(" #").append(hex(MEASURED[s][0], MEASURED[s][1], MEASURED[s][2])).append(" x")
                    .append(MEASURED_COUNT[s]);
            }
        }
        if (table.length() == 0) {
            out.append(" | nothing measured yet");
        } else {
            out.append(" | measured, as at night, by sky light: ").append(table);
        }
        if (lastMeasureSky >= 0) {
            out.append(String.format(Locale.ROOT, " | last %.1f s ago at sky light %d, %d open-sea samples of %d",
                (System.currentTimeMillis() - lastMeasureMs) / 1000.0, lastMeasureSky, lastMeasureSamples,
                ShaderFogGl.MEASURE_CELLS));
        }
        if (measureSkip != null) {
            out.append(" | last one not taken: ").append(measureSkip);
        }
        out.append(String.format(Locale.ROOT, " | begun %d, taken %d, too few samples %d, readbacks given up %d, "
            + "emptied for another world or pack load %d", measuresBegun, measuresTaken, measuresFew, measuresLost,
            tablesEmptied));
        return out.toString();
    }

    // endregion
}
