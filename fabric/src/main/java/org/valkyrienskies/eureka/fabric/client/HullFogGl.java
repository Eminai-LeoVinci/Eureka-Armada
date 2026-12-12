package org.valkyrienskies.eureka.fabric.client;

import java.nio.ByteBuffer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;

/**
 * (N45) The OpenGL half of the hull fog and (N46) the sub surface fog ({@link SubFogClient#surfaceFog}): one
 * full-screen pass, right before the world's translucent layer, that lays the sea's fog over everything already drawn
 * under the water's surface, as a camera in the sea would see it. One small program, one scratch depth texture in a
 * framebuffer of its own.
 *
 * <p>Plain GL calls, read and put back, for the reason {@link ArmadaPocketGl} gives: three caches describe the GL
 * state at that point (GlStateManager, the ShaderInstance last applied, Sodium's tracker), and a pass through any of
 * them would leave the others wrong. {@link #draw} READS every piece of state it changes first and puts it back
 * exactly after, the blend function and equation included (the occluder's passes never blend; this one does). Apart
 * from the occluder's own: it runs first, in the same hook, and shares nothing with it.
 *
 * <p>The pass writes colour and nothing else: no depth, no alpha. The live depth is copied to the scratch texture
 * first and sampled from there, never from the attachment being drawn. Nothing above OpenGL 3.3 core; the sampler
 * object binding is skipped on a context without them. Render thread only.
 *
 * <p>(N45/N46 round 2) A second texture, on a unit of its own and put back like the first: the sea's mask around the
 * camera ({@link SubFogClient}'s), one byte a column, so that from above the water only what lies under water is
 * fogged. It goes up inside the bracket, the unpack settings it needs read first and put back.
 */
@Environment(EnvType.CLIENT)
final class HullFogGl {

    private HullFogGl() {
    }

    /** One triangle that covers the screen, from the vertex index alone: no buffer, nothing to transform. */
    private static final String FULLSCREEN_VERTEX = """
        #version 150

        void main() {
            vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
            gl_Position = vec4(p, 0.0, 1.0);
        }
        """;

    private static final String FOG_FRAGMENT = """
        #version 150

        // (N45/N46) The sea's fog over what lies under its surface, seen from the air. Per pixel: the scene's point
        // from its depth, the length of the ray to it that runs under the water's plane past the fog's start, and
        // the sub fog's smoothstep over that length. The scene already carries the open air's fog at that point,
        // so only the part of the sea's fog it lacks is blended in.
        //   SceneDepth     -- the depth as it stands before the world's water (a copy, not the live attachment)
        //   InvProjView    -- inverse(projection * model-view): NDC to camera-relative world-axis positions
        //   PlaneHeight    -- the water's surface less the camera's height, in blocks
        //   FogStart/End   -- the clarity sphere's fog, in blocks from the camera
        //   SceneFog*      -- the terrain fog the scene was drawn with (start, end, shape 0 sphere / 1 cylinder)
        //   WaterMask      -- (round 2) the sea around the camera at the plane's height: 1 water, 0 land or unread
        //   Mask           -- xy the camera's world x and z less the mask's corner, z one over its width in blocks
        //   BoxMin/BoxMax  -- (round 2) her render box less the camera's position; an empty one (min > max) from
        //                     inside it

        uniform sampler2D SceneDepth;
        uniform mat4 InvProjView;
        uniform vec2 ScreenSize;
        uniform float PlaneHeight;
        uniform float FogStart;
        uniform float FogEnd;
        uniform vec3 WaterColor;
        uniform float SceneFogStart;
        uniform float SceneFogEnd;
        uniform int SceneFogShape;
        uniform sampler2D WaterMask;
        uniform vec3 Mask;
        uniform vec3 BoxMin;
        uniform vec3 BoxMax;

        out vec4 fragColor;

        void main() {
            float depth = texelFetch(SceneDepth, ivec2(gl_FragCoord.xy), 0).r;
            vec2 ndc = gl_FragCoord.xy / ScreenSize * 2.0 - 1.0;
            vec4 v = InvProjView * vec4(ndc, depth * 2.0 - 1.0, 1.0);
            vec3 p = v.xyz / v.w;
            float d = length(p);
            vec3 dir = p / max(d, 1.0e-6);
            bool sky = depth >= 1.0;
            // (round 2) Her own volume stays clear for a camera outside her box: her hold seen down a hatch is air.
            // (round 3) Grown by the depth's own error, so her outer faces, lying on the box, count as inside.
            vec3 boxPad = vec3(0.02 + 4.0e-6 * d * d);
            if (!sky && all(greaterThanEqual(p, BoxMin - boxPad)) && all(lessThanEqual(p, BoxMax + boxPad))) {
                discard;
            }
            float h = PlaneHeight;
            float run;
            float wet = 1.0;
            if (h < 0.0) {
                // The camera above the water: only what lies under it, from where the ray goes in. A hair under the
                // plane, so the sea's own surface (Voxy blits its distant one into depth) stays out of the fog; (round
                // 2) a wider hair the farther and higher, as the depth's precision falls off.
                if (sky || p.y >= h - (0.25 + 2.0e-6 * abs(h) * d)) {
                    discard;
                }
                float entry = h / dir.y;
                // (round 2) Only where the ray goes into water: dry land below the plane (a lake's shore falling
                // away) is not the sea. The mask's level 0 only (no mipmaps), so no derivatives are needed here.
                vec2 uv = (dir.xz * entry + Mask.xy) * Mask.z;
                if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) {
                    discard;
                }
                wet = textureLod(WaterMask, uv, 0.0).r;
                if (wet < 0.01) {
                    discard;
                }
                run = d - max(entry, FogStart);
            } else if (sky) {
                // The camera under the water and nothing drawn: up to the surface, or all the way down.
                run = dir.y > 0.0 ? h / dir.y - FogStart : 1.0e9;
            } else if (p.y < h) {
                run = d - FogStart;
            } else {
                run = (dir.y > 1.0e-6 ? min(h / dir.y, d) : d) - FogStart;
            }
            if (run <= 0.0) {
                discard;
            }
            float u = clamp(run / max(FogEnd - FogStart, 1.0e-3), 0.0, 1.0);
            float f = u * u * (3.0 - 2.0 * u);
            // The open air's fog the scene already carries here, as 1.21.1's fog.glsl draws it. Nothing on the sky,
            // which is not drawn with the terrain fog.
            float fa = 0.0;
            if (!sky) {
                float dist = SceneFogShape == 0 ? d : max(length(p.xz), abs(p.y));
                if (dist > SceneFogStart) {
                    fa = dist < SceneFogEnd ? smoothstep(SceneFogStart, SceneFogEnd, dist) : 1.0;
                }
            }
            // A full sea fog is the sea's colour whatever the scene carried.
            float g = f >= 1.0 ? 1.0 : clamp((f - fa) / max(1.0 - fa, 1.0e-4), 0.0, 1.0);
            // (round 2) Soft along a shore, where the mask runs from water to land.
            g *= wet;
            if (g <= 0.0) {
                discard;
            }
            fragColor = vec4(WaterColor, g);
        }
        """;

    /** The scratch depth texture's unit. GlStateManager tracks units 0 to 11 only; what was here is put back. */
    private static final int UNIT = 12;
    /** (N45/N46 round 2) The sea's mask's unit: past GlStateManager's too, and put back the same way. */
    private static final int MASK_UNIT = 13;

    private static boolean ready = false;
    /** Sampler objects are OpenGL 3.3 (see ArmadaPocketGl): with none there is none to save, clear or put back. */
    private static boolean samplerObjects = false;

    private static int program;
    private static int uSceneDepth;
    private static int uInvProjView;
    private static int uScreenSize;
    private static int uPlaneHeight;
    private static int uFogStart;
    private static int uFogEnd;
    private static int uWaterColor;
    private static int uSceneFogStart;
    private static int uSceneFogEnd;
    private static int uSceneFogShape;
    private static int uWaterMask;
    private static int uMask;
    private static int uBoxMin;
    private static int uBoxMax;
    /** A vertex array with nothing in it: core profile will not draw without one bound. */
    private static int vao;

    private static int depthTexture;
    private static int depthFramebuffer;
    private static int scratchWidth;
    private static int scratchHeight;
    private static int scratchDepthFormat;
    // (N45/N46 round 2) The sea's mask's texture and the width it was made at (0: not yet).
    private static int maskTexture;
    private static int maskTextureSize;

    private static final float[] INV_PROJ_VIEW = new float[16];
    private static final Matrix4d SCRATCH_MATRIX = new Matrix4d();
    private static final Matrix4d SCRATCH_VIEW = new Matrix4d();

    // region program

    /** Compile the program, once. Throws if it does not compile or link, and leaves nothing half made behind. */
    private static void init() {
        if (ready) {
            return;
        }
        final GLCapabilities capabilities = GL.getCapabilities();
        samplerObjects = capabilities.OpenGL33 || capabilities.GL_ARB_sampler_objects;
        final int linked = link(FULLSCREEN_VERTEX, FOG_FRAGMENT);
        program = linked;
        uSceneDepth = GL33C.glGetUniformLocation(linked, "SceneDepth");
        uInvProjView = GL33C.glGetUniformLocation(linked, "InvProjView");
        uScreenSize = GL33C.glGetUniformLocation(linked, "ScreenSize");
        uPlaneHeight = GL33C.glGetUniformLocation(linked, "PlaneHeight");
        uFogStart = GL33C.glGetUniformLocation(linked, "FogStart");
        uFogEnd = GL33C.glGetUniformLocation(linked, "FogEnd");
        uWaterColor = GL33C.glGetUniformLocation(linked, "WaterColor");
        uSceneFogStart = GL33C.glGetUniformLocation(linked, "SceneFogStart");
        uSceneFogEnd = GL33C.glGetUniformLocation(linked, "SceneFogEnd");
        uSceneFogShape = GL33C.glGetUniformLocation(linked, "SceneFogShape");
        uWaterMask = GL33C.glGetUniformLocation(linked, "WaterMask");
        uMask = GL33C.glGetUniformLocation(linked, "Mask");
        uBoxMin = GL33C.glGetUniformLocation(linked, "BoxMin");
        uBoxMax = GL33C.glGetUniformLocation(linked, "BoxMax");
        vao = GL33C.glGenVertexArrays();
        ready = true;
    }

    private static int link(final String vertexSource, final String fragmentSource) {
        final int vertex = compile(GL33C.GL_VERTEX_SHADER, vertexSource);
        final int fragment;
        try {
            fragment = compile(GL33C.GL_FRAGMENT_SHADER, fragmentSource);
        } catch (final RuntimeException e) {
            GL33C.glDeleteShader(vertex);
            throw e;
        }
        final int linked = GL33C.glCreateProgram();
        GL33C.glAttachShader(linked, vertex);
        GL33C.glAttachShader(linked, fragment);
        // GLSL 1.50 has no layout(location = ...): the colour output is fixed here, before linking.
        GL33C.glBindFragDataLocation(linked, 0, "fragColor");
        GL33C.glLinkProgram(linked);
        GL33C.glDeleteShader(vertex);
        GL33C.glDeleteShader(fragment);
        if (GL33C.glGetProgrami(linked, GL33C.GL_LINK_STATUS) == GL33C.GL_FALSE) {
            final String log = GL33C.glGetProgramInfoLog(linked);
            GL33C.glDeleteProgram(linked);
            throw new IllegalStateException("its program did not link: " + log);
        }
        return linked;
    }

    private static int compile(final int type, final String source) {
        final int shader = GL33C.glCreateShader(type);
        GL33C.glShaderSource(shader, source);
        GL33C.glCompileShader(shader);
        if (GL33C.glGetShaderi(shader, GL33C.GL_COMPILE_STATUS) == GL33C.GL_FALSE) {
            final String log = GL33C.glGetShaderInfoLog(shader);
            GL33C.glDeleteShader(shader);
            throw new IllegalStateException("its " + (type == GL33C.GL_VERTEX_SHADER ? "vertex" : "fragment")
                + " shader did not compile: " + log);
        }
        return shader;
    }

    // endregion

    // region GL state: read everything the pass changes, put it back exactly

    private static int savedDrawFramebuffer;
    private static int savedReadFramebuffer;
    private static int savedProgram;
    private static int savedVao;
    private static int savedActiveTexture;
    private static int savedTexture;
    private static int savedSampler;
    private static int savedMaskTexture;
    private static int savedMaskSampler;
    private static final int[] SAVED_VIEWPORT = new int[4];
    private static final int[] SAVED_COLOR_MASK = new int[4];
    private static boolean savedDepthMask;
    private static int savedDepthFunc;
    private static boolean savedDepthTest;
    private static boolean savedBlend;
    private static int savedBlendSrcRgb;
    private static int savedBlendDstRgb;
    private static int savedBlendSrcAlpha;
    private static int savedBlendDstAlpha;
    private static int savedBlendEquationRgb;
    private static int savedBlendEquationAlpha;
    private static boolean savedCull;
    private static boolean savedStencilTest;
    private static boolean savedScissorTest;

    private static void saveState() {
        savedDrawFramebuffer = GL33C.glGetInteger(GL33C.GL_DRAW_FRAMEBUFFER_BINDING);
        savedReadFramebuffer = GL33C.glGetInteger(GL33C.GL_READ_FRAMEBUFFER_BINDING);
        savedProgram = GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM);
        savedVao = GL33C.glGetInteger(GL33C.GL_VERTEX_ARRAY_BINDING);
        GL33C.glGetIntegerv(GL33C.GL_VIEWPORT, SAVED_VIEWPORT);
        GL33C.glGetIntegerv(GL33C.GL_COLOR_WRITEMASK, SAVED_COLOR_MASK);
        savedDepthMask = GL33C.glGetBoolean(GL33C.GL_DEPTH_WRITEMASK);
        savedDepthFunc = GL33C.glGetInteger(GL33C.GL_DEPTH_FUNC);
        savedDepthTest = GL33C.glIsEnabled(GL33C.GL_DEPTH_TEST);
        savedBlend = GL33C.glIsEnabled(GL33C.GL_BLEND);
        savedBlendSrcRgb = GL33C.glGetInteger(GL33C.GL_BLEND_SRC_RGB);
        savedBlendDstRgb = GL33C.glGetInteger(GL33C.GL_BLEND_DST_RGB);
        savedBlendSrcAlpha = GL33C.glGetInteger(GL33C.GL_BLEND_SRC_ALPHA);
        savedBlendDstAlpha = GL33C.glGetInteger(GL33C.GL_BLEND_DST_ALPHA);
        savedBlendEquationRgb = GL33C.glGetInteger(GL33C.GL_BLEND_EQUATION_RGB);
        savedBlendEquationAlpha = GL33C.glGetInteger(GL33C.GL_BLEND_EQUATION_ALPHA);
        savedCull = GL33C.glIsEnabled(GL33C.GL_CULL_FACE);
        savedStencilTest = GL33C.glIsEnabled(GL33C.GL_STENCIL_TEST);
        savedScissorTest = GL33C.glIsEnabled(GL33C.GL_SCISSOR_TEST);
        // The texture and sampler bindings are per unit and can only be read off the active one.
        savedActiveTexture = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT);
        savedTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
        savedSampler = samplerObjects ? GL33C.glGetInteger(GL33C.GL_SAMPLER_BINDING) : 0;
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + MASK_UNIT);
        savedMaskTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
        savedMaskSampler = samplerObjects ? GL33C.glGetInteger(GL33C.GL_SAMPLER_BINDING) : 0;
        GL33C.glActiveTexture(savedActiveTexture);
    }

    /** The framebuffers and the viewport go back last, once nothing else can draw. */
    private static void restoreState() {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, savedTexture);
        if (samplerObjects) {
            GL33C.glBindSampler(UNIT, savedSampler);
        }
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + MASK_UNIT);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, savedMaskTexture);
        if (samplerObjects) {
            GL33C.glBindSampler(MASK_UNIT, savedMaskSampler);
        }
        GL33C.glActiveTexture(savedActiveTexture);
        GL33C.glColorMask(SAVED_COLOR_MASK[0] != 0, SAVED_COLOR_MASK[1] != 0, SAVED_COLOR_MASK[2] != 0,
            SAVED_COLOR_MASK[3] != 0);
        GL33C.glDepthMask(savedDepthMask);
        GL33C.glDepthFunc(savedDepthFunc);
        setEnabled(GL33C.GL_DEPTH_TEST, savedDepthTest);
        setEnabled(GL33C.GL_BLEND, savedBlend);
        GL33C.glBlendFuncSeparate(savedBlendSrcRgb, savedBlendDstRgb, savedBlendSrcAlpha, savedBlendDstAlpha);
        GL33C.glBlendEquationSeparate(savedBlendEquationRgb, savedBlendEquationAlpha);
        setEnabled(GL33C.GL_CULL_FACE, savedCull);
        setEnabled(GL33C.GL_STENCIL_TEST, savedStencilTest);
        setEnabled(GL33C.GL_SCISSOR_TEST, savedScissorTest);
        GL33C.glUseProgram(savedProgram);
        GL33C.glBindVertexArray(savedVao);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, savedDrawFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, savedReadFramebuffer);
        GL33C.glViewport(SAVED_VIEWPORT[0], SAVED_VIEWPORT[1], SAVED_VIEWPORT[2], SAVED_VIEWPORT[3]);
    }

    private static void setEnabled(final int capability, final boolean on) {
        if (on) {
            GL33C.glEnable(capability);
        } else {
            GL33C.glDisable(capability);
        }
    }

    /** The framebuffer draws currently go to. */
    static int boundDrawFramebuffer() {
        return GL33C.glGetInteger(GL33C.GL_DRAW_FRAMEBUFFER_BINDING);
    }

    /** Throw away GL errors other code left behind, so that {@link #takeError} reports only our own. */
    static void drainErrors() {
        int guard = 16;
        while (guard-- > 0 && GL33C.glGetError() != GL33C.GL_NO_ERROR) {
            // drained
        }
    }

    /** The oldest pending GL error, or 0. */
    static int takeError() {
        return GL33C.glGetError();
    }

    // endregion

    // region scratch

    /**
     * The scratch depth texture, sized and formatted like the live one (a depth blit needs both formats identical);
     * rebuilt when either changes. Inside the bracket: it binds textures on our unit, and framebuffers.
     */
    private static void ensureScratch(final int liveDepthTexture, final int width, final int height) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, liveDepthTexture);
        final int depthFormat =
            GL33C.glGetTexLevelParameteri(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_TEXTURE_INTERNAL_FORMAT);
        if (depthFramebuffer != 0 && width == scratchWidth && height == scratchHeight
            && depthFormat == scratchDepthFormat) {
            return;
        }
        release();
        final boolean withStencil = depthFormat == GL33C.GL_DEPTH_STENCIL
            || depthFormat == GL33C.GL_DEPTH24_STENCIL8 || depthFormat == GL33C.GL_DEPTH32F_STENCIL8;
        final int pixelFormat = withStencil ? GL33C.GL_DEPTH_STENCIL : GL33C.GL_DEPTH_COMPONENT;
        final int pixelType = depthFormat == GL33C.GL_DEPTH32F_STENCIL8
            ? GL33C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
            : withStencil ? GL33C.GL_UNSIGNED_INT_24_8 : GL33C.GL_FLOAT;
        final int attachment = withStencil ? GL33C.GL_DEPTH_STENCIL_ATTACHMENT : GL33C.GL_DEPTH_ATTACHMENT;
        // Allocated without data: with a pixel unpack buffer bound, "no data" would be read as offset 0 into it.
        final int previousUnpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            depthTexture = GL33C.glGenTextures();
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, depthTexture);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_NEAREST);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_NEAREST);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_COMPARE_MODE, GL33C.GL_NONE);
            GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, depthFormat, width, height, 0, pixelFormat, pixelType,
                (ByteBuffer) null);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
        }
        depthFramebuffer = GL33C.glGenFramebuffers();
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, depthFramebuffer);
        GL33C.glDrawBuffer(GL33C.GL_NONE);
        GL33C.glReadBuffer(GL33C.GL_NONE);
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, attachment, GL33C.GL_TEXTURE_2D, depthTexture, 0);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("its depth copy's framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ")");
        }
        scratchWidth = width;
        scratchHeight = height;
        scratchDepthFormat = depthFormat;
    }

    /** Delete the scratch texture and its framebuffer. Neither is bound outside the bracket. */
    private static void release() {
        if (depthFramebuffer != 0) {
            GL33C.glDeleteFramebuffers(depthFramebuffer);
            depthFramebuffer = 0;
        }
        if (depthTexture != 0) {
            GL33C.glDeleteTextures(depthTexture);
            depthTexture = 0;
        }
        scratchWidth = 0;
        scratchHeight = 0;
        scratchDepthFormat = 0;
    }

    /**
     * (N45/N46 round 2) The sea's mask into its texture: [size] x [size] bytes from [data], row by row (255 water, 0
     * not), filtered linearly and clamped at its edges. Inside the bracket: it binds its texture on the mask's unit,
     * which goes back with the rest. The pixel unpack buffer and the unpack settings it changes are read first and put
     * back here.
     */
    private static void uploadMask(final ByteBuffer data, final int size) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + MASK_UNIT);
        final int previousUnpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        final int previousAlignment = GL33C.glGetInteger(GL33C.GL_UNPACK_ALIGNMENT);
        final int previousRowLength = GL33C.glGetInteger(GL33C.GL_UNPACK_ROW_LENGTH);
        final int previousSkipRows = GL33C.glGetInteger(GL33C.GL_UNPACK_SKIP_ROWS);
        final int previousSkipPixels = GL33C.glGetInteger(GL33C.GL_UNPACK_SKIP_PIXELS);
        // From our own memory, rows of single bytes packed tight: any width, no unpack buffer in the way.
        GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
        GL33C.glPixelStorei(GL33C.GL_UNPACK_ALIGNMENT, 1);
        GL33C.glPixelStorei(GL33C.GL_UNPACK_ROW_LENGTH, 0);
        GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_ROWS, 0);
        GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_PIXELS, 0);
        try {
            data.position(0).limit(size * size);
            if (maskTexture == 0) {
                maskTexture = GL33C.glGenTextures();
                maskTextureSize = 0;
            }
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, maskTexture);
            if (size != maskTextureSize) {
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_BASE_LEVEL, 0);
                GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAX_LEVEL, 0);
                GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_R8, size, size, 0, GL33C.GL_RED,
                    GL33C.GL_UNSIGNED_BYTE, data);
                maskTextureSize = size;
            } else {
                GL33C.glTexSubImage2D(GL33C.GL_TEXTURE_2D, 0, 0, 0, size, size, GL33C.GL_RED, GL33C.GL_UNSIGNED_BYTE,
                    data);
            }
        } finally {
            data.clear();
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ALIGNMENT, previousAlignment);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ROW_LENGTH, previousRowLength);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_ROWS, previousSkipRows);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
        }
    }

    // endregion

    // region the pass

    /**
     * The fog, into the live target: copy its depth to scratch, then one full-screen triangle that blends the sea's
     * colour in by the fragment shader's amount (SRC_ALPHA / ONE_MINUS_SRC_ALPHA), red, green and blue only, with no
     * depth test and no depth write. {@code modelView} and {@code projection} are the layer's own and are only read.
     * {@code planeHeight} is the water's surface less the camera's height; {@code start} and {@code end} the sphere's
     * fog; {@code sceneStart}, {@code sceneEnd} and {@code sceneShape} the terrain fog the scene was drawn with.
     * (N45/N46 round 2) {@code maskUpload}, when not null, is a new sea's mask of {@code maskSize} a side to put up
     * first; {@code mask} is the one in use's numbers (the camera's x and z less its corner, one over its width in
     * blocks); {@code box} her render box less the camera (min x, y, z, then max), or an empty one.
     * Every piece of GL state it changes is put back, also when it throws.
     */
    static void draw(final int liveFramebuffer, final int liveDepthTexture, final int width, final int height,
        final Matrix4fc modelView, final Matrix4fc projection, final float planeHeight, final float start,
        final float end, final float[] colour, final float sceneStart, final float sceneEnd, final int sceneShape,
        final ByteBuffer maskUpload, final int maskSize, final float[] mask, final float[] box) {
        init();
        // inverse(projection * model-view), worked in doubles from copies: the layer's matrices are shared.
        SCRATCH_MATRIX.set(projection).mul(SCRATCH_VIEW.set(modelView)).invert();
        new Matrix4f(SCRATCH_MATRIX).get(INV_PROJ_VIEW);
        saveState();
        try {
            if (maskUpload != null) {
                uploadMask(maskUpload, maskSize);
            }
            ensureScratch(liveDepthTexture, width, height);
            // 1. The depth as it stands, copied: never sampled from the attachment being drawn. A blit honours the
            //    scissor box, and the write masks are opened for it, as the occluder's copies do.
            GL33C.glViewport(0, 0, width, height);
            GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            GL33C.glColorMask(true, true, true, true);
            GL33C.glDepthMask(true);
            GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
            GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, depthFramebuffer);
            GL33C.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL33C.GL_DEPTH_BUFFER_BIT,
                GL33C.GL_NEAREST);
            // 2. The fog over the live colour: no depth test (which also means no depth write), depth mask off all
            //    the same, alpha left as it is.
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, liveFramebuffer);
            GL33C.glDisable(GL33C.GL_DEPTH_TEST);
            GL33C.glDepthMask(false);
            GL33C.glColorMask(true, true, true, false);
            GL33C.glDisable(GL33C.GL_CULL_FACE);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glEnable(GL33C.GL_BLEND);
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            GL33C.glBlendFunc(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE_MINUS_SRC_ALPHA);
            GL33C.glUseProgram(program);
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + MASK_UNIT);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, maskTexture);
            if (samplerObjects) {
                GL33C.glBindSampler(MASK_UNIT, 0);
            }
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, depthTexture);
            if (samplerObjects) {
                GL33C.glBindSampler(UNIT, 0);
            }
            GL33C.glUniform1i(uSceneDepth, UNIT);
            GL33C.glUniform1i(uWaterMask, MASK_UNIT);
            GL33C.glUniform3f(uMask, mask[0], mask[1], mask[2]);
            GL33C.glUniform3f(uBoxMin, box[0], box[1], box[2]);
            GL33C.glUniform3f(uBoxMax, box[3], box[4], box[5]);
            GL33C.glUniformMatrix4fv(uInvProjView, false, INV_PROJ_VIEW);
            GL33C.glUniform2f(uScreenSize, width, height);
            GL33C.glUniform1f(uPlaneHeight, planeHeight);
            GL33C.glUniform1f(uFogStart, start);
            GL33C.glUniform1f(uFogEnd, end);
            GL33C.glUniform3f(uWaterColor, colour[0], colour[1], colour[2]);
            GL33C.glUniform1f(uSceneFogStart, sceneStart);
            GL33C.glUniform1f(uSceneFogEnd, sceneEnd);
            GL33C.glUniform1i(uSceneFogShape, sceneShape);
            GL33C.glBindVertexArray(vao);
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
        } finally {
            restoreState();
        }
    }

    // endregion
}
