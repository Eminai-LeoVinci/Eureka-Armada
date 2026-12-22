package org.valkyrienskies.eureka.fabric.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * (0.1.5) Voxy's distant terrain for the shader fog. Under a pack with Voxy support Voxy draws its terrain into the
 * pack's own targets and keeps its depth to itself, so vanilla's depth says "sky" there. This finds that depth: Voxy's
 * opaque depth texture (no water in it), the matrix it was drawn with, and how far out Voxy draws. All of it by
 * reflection, so Armada loads and runs without Voxy and with a Voxy that has moved things: then nothing is found and the
 * fog is what it is without (vanilla's depth alone, the sea full by the render distance). Checked every frame: the
 * texture is taken only when it is the main target's size and was drawn with this frame's own camera. Render thread only.
 */
@Environment(EnvType.CLIENT)
final class ShaderFogVoxy {
    private static final Logger LOGGER = LoggerFactory.getLogger("vs_eureka_armada");

    /** No Voxy, or no renderer of its up. */
    static final int NONE = 0;
    /** Its own depth is read. */
    static final int READ = 1;
    /** The pack has (or Voxy's plain pipeline puts) its terrain in vanilla's depth: read there already. */
    static final int IN_VANILLA_DEPTH = 2;
    /** It draws nothing this frame (its plain pipeline skips its blit inside a fog this near). */
    static final int NOT_DRAWN = 3;
    /** Its depth is not the main target's size (a pack that renders below full size). */
    static final int OTHER_SIZE = 4;
    /** Its depth was not drawn with this frame's camera. */
    static final int NOT_THIS_FRAME = 5;
    /** A depth layout this does not know (reversed, or zero to one). */
    static final int OTHER_DEPTH = 6;
    /** Something of its is not where it was: off until the game restarts. */
    static final int BROKEN = 7;

    /** Blocks out per unit of Voxy's section render distance: 16 sections of 32 (its traverser's own cull). */
    private static final double SECTION_DISTANCE_BLOCKS = 512.0;
    /** How far the two cameras may lie apart, in blocks, and their matrices, as a share of the matrix's own size. */
    private static final double CAMERA_SLACK = 1.0e-3;
    private static final double MATRIX_SLACK = 1.0e-3;

    private static final Matrix4d SCRATCH = new Matrix4d();
    private static final Matrix4f SCRATCH_FLOAT = new Matrix4f();

    private static boolean broken = false;
    private static Class<?> rendererClass = null;
    private static Method getRenderSystem = null;
    private static Field sectionDistance = null;
    private static Field settings = null;

    private static Class<?> systemClass = null;
    private static Method getViewport = null;
    private static Field pipelineField = null;
    private static Method capturedFogEnd = null;

    private static Class<?> viewportClass = null;
    private static Field cameraX = null;
    private static Field cameraY = null;
    private static Field cameraZ = null;
    private static Field viewportMvp = null;
    private static Field viewportFog = null;

    // Of the pipeline up now: a pack with Voxy support has one class of it, everything else another.
    private static Class<?> pipelineClass = null;
    private static boolean packPipeline = false;
    private static Field opaqueBuffer = null;
    private static Method getDepthTexture = null;
    private static Field textureId = null;
    private static Method textureWidth = null;
    private static Method textureHeight = null;
    private static Field dataField = null;
    private static Field toVanillaDepth = null;
    private static Field properties = null;

    private static int state = NONE;
    private static int loggedStates = 1 << NONE;
    private static double reach = 0.0;

    private ShaderFogVoxy() {
    }

    /**
     * This frame's Voxy terrain into the frame: its opaque depth texture (0 when there is none to read), the inverse of
     * the matrix it was drawn with, and how far out it stands in blocks (0 when there is none, or it is not known).
     * {@code projection} and {@code modelView} are the layer's, {@code width} and {@code height} the main target's.
     * Called at the capture: Voxy has drawn by then (at the end of the solid layer) and only reads its depth afterwards.
     */
    static void read(final Object levelRenderer, final Matrix4fc projection, final Matrix4fc modelView,
        final int width, final int height, final double camX, final double camY, final double camZ,
        final double renderDistance, final ShaderFogGl.Frame frame) {
        frame.voxyDepthTexture = 0;
        frame.voxyInDepth = false;
        frame.voxyReach = 0.0F;
        reach = 0.0;
        if (broken || levelRenderer == null) {
            state = broken ? BROKEN : NONE;
            return;
        }
        try {
            state = find(levelRenderer, projection, modelView, width, height, camX, camY, camZ, renderDistance, frame);
            if ((state == READ || state == IN_VANILLA_DEPTH) && sectionDistance != null) {
                final Object config = settings.get(null);
                reach = config == null ? 0.0 : Math.max(0.0, sectionDistance.getFloat(config) * SECTION_DISTANCE_BLOCKS);
                if (state == IN_VANILLA_DEPTH) {
                    // Farther terrain stands at the game's far plane in that depth.
                    reach = Math.min(reach, Minecraft.getInstance().gameRenderer.getDepthFar());
                }
                frame.voxyReach = (float) reach;
            }
        } catch (final Throwable t) {
            broken = true;
            state = BROKEN;
            frame.voxyDepthTexture = 0;
            LOGGER.warn("Voxy's distant terrain could not be read; the shader fogs take it for open sea, full by the "
                + "render distance, until the game restarts", t);
            return;
        }
        frame.voxyInDepth = state == IN_VANILLA_DEPTH;
        if ((loggedStates & 1 << state) == 0) {
            loggedStates |= 1 << state;
            LOGGER.info("Shader fog and Voxy: {}", describe());
        }
    }

    /** Nothing of Voxy's this frame. */
    static void none(final ShaderFogGl.Frame frame) {
        frame.voxyDepthTexture = 0;
        frame.voxyInDepth = false;
        frame.voxyReach = 0.0F;
    }

    private static int find(final Object levelRenderer, final Matrix4fc projection, final Matrix4fc modelView,
        final int width, final int height, final double camX, final double camY, final double camZ,
        final double renderDistance, final ShaderFogGl.Frame frame) throws ReflectiveOperationException {
        if (rendererClass != levelRenderer.getClass()) {
            rendererClass = levelRenderer.getClass();
            getRenderSystem = optionalMethod(rendererClass, "voxy$getRenderSystem");
        }
        final Object system = getRenderSystem == null ? null : getRenderSystem.invoke(levelRenderer);
        if (system == null) {
            return NONE;
        }
        if (systemClass != system.getClass()) {
            resolveSystem(system.getClass());
        }
        final Object pipeline = pipelineField.get(system);
        final Object viewport = getViewport.invoke(system);
        if (pipeline == null || viewport == null) {
            return NONE;
        }
        if (viewportClass != viewport.getClass()) {
            resolveViewport(viewport.getClass());
        }
        if (pipelineClass != pipeline.getClass()) {
            resolvePipeline(pipeline.getClass());
        }
        if (!packPipeline) {
            // Voxy's plain pipeline blits its terrain, depth and all, into the framebuffer the pack has bound; but not
            // while the fog it was given ends inside the render distance.
            return fogEnd(system, viewport) < renderDistance ? NOT_DRAWN : IN_VANILLA_DEPTH;
        }
        final Object data = dataField == null ? null : dataField.get(pipeline);
        if (data != null && toVanillaDepth == null) {
            toVanillaDepth = optionalField(data.getClass(), "renderToVanillaDepth");
        }
        final Object texture = getDepthTexture(pipeline);
        if (texture == null) {
            return NONE;
        }
        final boolean sameSize = (Integer) textureWidth.invoke(texture) == width
            && (Integer) textureHeight.invoke(texture) == height;
        if (data != null && toVanillaDepth != null && toVanillaDepth.getBoolean(data) && sameSize) {
            return IN_VANILLA_DEPTH;
        }
        if (!sameSize) {
            return OTHER_SIZE;
        }
        if (otherDepth(pipeline)) {
            return OTHER_DEPTH;
        }
        // This frame's: the same camera, and the same view. Voxy's projection is the layer's own with its near and far
        // planes changed, which stand in the third row alone, so the other three rows must be the layer's.
        final Matrix4fc mvp = (Matrix4fc) viewportMvp.get(viewport);
        if (Math.abs(cameraX.getDouble(viewport) - camX) > CAMERA_SLACK
            || Math.abs(cameraY.getDouble(viewport) - camY) > CAMERA_SLACK
            || Math.abs(cameraZ.getDouble(viewport) - camZ) > CAMERA_SLACK
            || !sameView(mvp, SCRATCH.set(projection).mul(new Matrix4d(modelView)))) {
            return NOT_THIS_FRAME;
        }
        SCRATCH.set(mvp).invert();
        if (!SCRATCH.isFinite()) {
            return NOT_THIS_FRAME;
        }
        SCRATCH_FLOAT.set(SCRATCH).get(frame.invVoxyProjView, 0);
        frame.voxyDepthTexture = textureId.getInt(texture);
        return READ;
    }

    private static boolean sameView(final Matrix4fc voxy, final Matrix4d layer) {
        double largest = 0.0;
        double off = 0.0;
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                if (row != 2) {
                    final double want = layer.get(column, row);
                    largest = Math.max(largest, Math.abs(want));
                    off = Math.max(off, Math.abs(voxy.get(column, row) - want));
                }
            }
        }
        return off <= MATRIX_SLACK * Math.max(1.0, largest);
    }

    private static Object getDepthTexture(final Object pipeline) throws ReflectiveOperationException {
        final Object buffer = opaqueBuffer.get(pipeline);
        final Object texture = getDepthTexture.invoke(buffer);
        if (texture != null && textureId == null) {
            textureId = open(texture.getClass().getField("id"));
            textureWidth = open(texture.getClass().getMethod("getWidth"));
            textureHeight = open(texture.getClass().getMethod("getHeight"));
        }
        return texture;
    }

    private static double fogEnd(final Object system, final Object viewport) throws ReflectiveOperationException {
        if (capturedFogEnd != null) {
            return (Float) capturedFogEnd.invoke(system);                      // Voxy 0.2.14 on Minecraft 1.21.1
        }
        final Object fog = viewportFog == null ? null : viewportFog.get(viewport); // 0.2.16 on 1.21.11
        final Method end = fog == null ? null : optionalMethod(fog.getClass(), "environmentalEnd");
        return end == null ? Double.POSITIVE_INFINITY : (Float) end.invoke(fog);
    }

    /** Voxy 0.2.16's RenderProperties: never reversed nor zero to one as it ships; read so a later one that is stays out. */
    private static boolean otherDepth(final Object pipeline) throws ReflectiveOperationException {
        final Object held = properties == null ? null : properties.get(pipeline);
        if (held == null) {
            return false;
        }
        final Method reversed = optionalMethod(held.getClass(), "isReverseZ");
        final Method zeroToOne = optionalMethod(held.getClass(), "isZero2One");
        return reversed != null && (Boolean) reversed.invoke(held) || zeroToOne != null && (Boolean) zeroToOne.invoke(held);
    }

    private static void resolveSystem(final Class<?> type) throws ReflectiveOperationException {
        getViewport = open(type.getMethod("getViewport"));
        pipelineField = open(type.getDeclaredField("pipeline"));
        capturedFogEnd = optionalMethod(type, "getCapturedFogEnd");
        sectionDistance = null;
        try {
            final Class<?> config =
                Class.forName("me.cortex.voxy.client.config.VoxyConfig", true, type.getClassLoader());
            settings = open(config.getField("CONFIG"));
            sectionDistance = optionalField(config, "sectionRenderDistance");
        } catch (final ReflectiveOperationException | LinkageError e) {
            LOGGER.warn("Voxy's render distance could not be read; the shader fogs stay full by the game's own", e);
        }
        systemClass = type;
    }

    private static void resolveViewport(final Class<?> type) throws ReflectiveOperationException {
        cameraX = open(type.getField("cameraX"));
        cameraY = open(type.getField("cameraY"));
        cameraZ = open(type.getField("cameraZ"));
        viewportMvp = open(type.getField("MVP"));
        viewportFog = optionalField(type, "fogParameters");
        viewportClass = type;
    }

    private static void resolvePipeline(final Class<?> type) throws ReflectiveOperationException {
        opaqueBuffer = open(type.getField("fb"));
        // Only the pipeline a pack's Voxy support makes keeps its translucents' depth apart from its opaque depth.
        packPipeline = optionalField(type, "fbTranslucent") != null;
        getDepthTexture = open(opaqueBuffer.getType().getMethod("getDepthTex"));
        properties = optionalField(type, "properties");
        dataField = null;
        toVanillaDepth = null;
        if (packPipeline) {
            try {
                dataField = open(type.getDeclaredField("data"));
            } catch (final NoSuchFieldException e) {
                dataField = null;
            }
        }
        pipelineClass = type;
    }

    private static Field open(final Field field) {
        field.setAccessible(true);
        return field;
    }

    private static Method open(final Method method) {
        method.setAccessible(true);
        return method;
    }

    private static Field optionalField(final Class<?> owner, final String name) {
        try {
            return open(owner.getField(name));
        } catch (final NoSuchFieldException e) {
            return null;
        }
    }

    private static Method optionalMethod(final Class<?> owner, final String name) {
        try {
            return open(owner.getMethod(name));
        } catch (final NoSuchMethodException e) {
            return null;
        }
    }

    /** For the status lines: what the last captured frame had of Voxy's distant terrain. */
    static String describe() {
        return switch (state) {
            case READ -> String.format(Locale.ROOT, "Voxy's distant terrain is fogged by its own depth, out to %.0f "
                + "blocks", reach);
            case IN_VANILLA_DEPTH -> String.format(Locale.ROOT, "Voxy's distant terrain is in the game's depth, out to "
                + "%.0f blocks", reach);
            case NOT_DRAWN -> "Voxy draws no distant terrain inside this fog";
            case OTHER_SIZE -> "Voxy's distant terrain is not read (the pack renders below full size)";
            case NOT_THIS_FRAME -> "Voxy's distant terrain is not read (its view is not this frame's)";
            case OTHER_DEPTH -> "Voxy's distant terrain is not read (a depth layout this version does not know)";
            case BROKEN -> "Voxy's distant terrain could not be read (see the log)";
            default -> "no distant terrain of Voxy's";
        };
    }
}
