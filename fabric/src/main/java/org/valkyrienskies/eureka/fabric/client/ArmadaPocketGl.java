package org.valkyrienskies.eureka.fabric.client;

import java.nio.ByteBuffer;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The OpenGL half of {@link ArmadaPocketOccluder}: four small programs, seven scratch textures in framebuffers
 * of their own, the per-ship boundary buffers, and the passes the occluder strings together each frame.
 *
 * <h2>Why plain GL calls</h2>
 * The passes run in the middle of the chunk renderer's translucent layer. Three caches describe the GL state at
 * that point -- Minecraft's GlStateManager, its ShaderInstance (the program last applied) and, under Sodium,
 * Sodium's own state tracker -- and a pass that went through any one of them would leave the other two wrong.
 * So nothing here goes through any of them. {@link #saveState} READS every piece of GL state the passes touch
 * and {@link #restoreState} puts it back exactly: whatever each cache believed before a bracket is still true
 * after it, without this class knowing what any of them holds.
 *
 * <h2>Rules the passes keep</h2>
 * <ul>
 *   <li>Nothing above OpenGL 3.3 core. Every call is made through {@link GL33C}, which has nothing newer in it,
 *       and the one 3.3 feature used (sampler objects) is skipped on a context that does not have them.</li>
 *   <li>Samplers sit on texture units 12 to 18. GlStateManager tracks units 0 to 11 only, so a binding up here
 *       cannot disagree with its cache; what was bound there is put back all the same.</li>
 *   <li>Copies are framebuffer blits from the live target into a framebuffer of our own. A depth blit needs
 *       both depth formats to be identical, so the scratch textures are created with the internal format read
 *       off the live ones (Minecraft's depth is the unsized GL_DEPTH_COMPONENT, whatever the driver made of
 *       it).</li>
 *   <li>A texture is never sampled while it is attached to the framebuffer being drawn: the live depth is
 *       copied to SAVED before the mask reads it, and to CURRENT before either restore pass does.</li>
 *   <li>Depth is cleared with glClearBufferfv, which takes its value as an argument and leaves the context's
 *       clear depth alone.</li>
 * </ul>
 *
 * <p>Left alone, and so not saved: blend function, clear colour and depth, stencil function and mask, depth
 * range, front face, line width, and the element array binding (it belongs to the vertex array, and ours have
 * none).
 *
 * <p>Everything here runs on the render thread. {@link #ensureScratch} and the passes ({@link #snapshot},
 * {@link #snapshotDepth}, {@link #drawFront}, {@link #drawBack}, {@link #drawOwnBack}, {@link #drawLevel},
 * {@link #copyCurrentDepth}, {@link #restore}, {@link #mask}, {@link #unmask}, {@link #revertDepth}) must be
 * called between {@link #saveState} and {@link #restoreState}; {@link #uploadMesh} brackets the two bindings it
 * touches itself.
 */
@Environment(EnvType.CLIENT)
final class ArmadaPocketGl {

    private ArmadaPocketGl() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ArmadaPocketOccluder");

    // region shader sources

    /** The boundary faces: a position and one matrix. */
    private static final String BOUNDARY_VERTEX = """
        #version 150

        in vec3 Position;

        uniform mat4 ModelViewProj;

        void main() {
            gl_Position = ModelViewProj * vec4(Position, 1.0);
        }
        """;

    /** The boundary passes write depth and nothing else. */
    private static final String BOUNDARY_FRAGMENT = """
        #version 150

        void main() {
        }
        """;

    /** One triangle that covers the screen, from the vertex index alone: no buffer, nothing to transform. */
    private static final String FULLSCREEN_VERTEX = """
        #version 150

        void main() {
            vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
            gl_Position = vec4(p, 0.0, 1.0);
        }
        """;

    private static final String RESTORE_FRAGMENT = """
        #version 150

        // Puts the pre-water colour and depth back on every pixel where the world's translucent pass landed a
        // fragment INSIDE a hull's dry pocket. See ArmadaPocketOccluder:
        //   SavedColor / SavedDepth  -- the frame before the world's translucent pass
        //   CurrentDepth             -- the depth after it
        //   FrontDepth / BackDepth   -- the span, along this pixel's ray, of the pockets the camera is outside of:
        //                               the nearest boundary face, and the far side of the pocket grown by one
        //                               cell, so that water standing in the empty part of a slab's, a stair's or
        //                               the wheel's cell counts as inside (BackDepth is 0 wherever none covers
        //                               the pixel)
        //   OwnBackDepth             -- that far side for the pocket(s) the camera itself is inside of, whose
        //                               span starts at the eye; 0 wherever there is none
        // Anything that drew nearer than a pocket, or beyond that far side, is left exactly as it is.

        uniform sampler2D SavedColor;
        uniform sampler2D SavedDepth;
        uniform sampler2D CurrentDepth;
        uniform sampler2D FrontDepth;
        uniform sampler2D BackDepth;
        uniform sampler2D OwnBackDepth;
        // Debug view: the pixels put back are painted bright green instead of the saved colour.
        uniform int Debug;

        out vec4 fragColor;

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            float current = texelFetch(CurrentDepth, px, 0).r;
            float saved = texelFetch(SavedDepth, px, 0).r;
            if (current >= saved) {
                discard; // nothing translucent landed nearer than the scene here
            }
            float front = texelFetch(FrontDepth, px, 0).r;
            float back = texelFetch(BackDepth, px, 0).r;
            float ownBack = texelFetch(OwnBackDepth, px, 0).r;
            // A hair of slack: the water's plane meets the boundary exactly where it enters a wall, and the two
            // depths come from different geometry.
            const float slack = 1.0e-6;
            // In the pocket the camera stands in: anywhere from the eye out to its far side.
            bool inOwn = ownBack > 0.0 && current <= ownBack + slack;
            // In a pocket seen from outside: between its near side and its far side.
            bool inOther = back > 0.0 && current >= front - slack && current <= back + slack;
            if (!inOwn && !inOther) {
                discard; // no pocket on this pixel, or the translucent fragment is outside it
            }
            gl_FragDepth = saved;
            fragColor = (Debug != 0) ? vec4(0.0, 1.0, 0.0, 1.0) : texelFetch(SavedColor, px, 0);
        }
        """;

    private static final String MASK_FRAGMENT = """
        #version 150

        // Under a shaderpack (see ArmadaPocketOccluder, "the mask"): before the world's translucent layer draws,
        // push the live depth forward to the pocket's ENTRY on every pixel where water would land inside a
        // visible pocket, so that it cannot. Colour is never touched: under a shaderpack that is the pack's
        // business.
        //
        // A pixel is masked when the opaque scene ends inside the pocket or on its far side (a wall, the floor,
        // something standing in the room), or when the sea's surface crosses the pixel's ray inside the pocket,
        // whatever lies behind (glass, which a pack draws after the water, or an open hatch). Where the view
        // carries on past the pocket and the surface is not crossed inside it, nothing is masked, because the
        // sea beyond must still draw.
        //   SavedDepth               -- the scene before the world's translucent pass
        //   FrontDepth / BackDepth   -- the pockets the camera is outside of: the nearest boundary face, and the
        //                               far side of the pocket grown by one cell (0 wherever none covers the pixel)
        //   OwnBackDepth             -- that far side for the pocket(s) the camera itself is inside of, which
        //                               are entered at the eye; 0 wherever there is none

        uniform sampler2D SavedDepth;
        uniform sampler2D FrontDepth;
        uniform sampler2D BackDepth;
        uniform sampler2D OwnBackDepth;
        //   LevelDepth               -- where this pixel's ray leaves the thin slab the sea's surface lies in
        //                               beside a hull at the surface; 0 wherever there is none
        uniform sampler2D LevelDepth;

        out vec4 fragColor;

        // A hair of slack on the far side: a surface lying exactly on it comes from different geometry.
        const float SLACK = 1e-5;

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            float saved = texelFetch(SavedDepth, px, 0).r;
            float front = texelFetch(FrontDepth, px, 0).r;
            float back = texelFetch(BackDepth, px, 0).r;
            float ownBack = texelFetch(OwnBackDepth, px, 0).r;
            float level = texelFetch(LevelDepth, px, 0).r;
            // The pocket the camera stands in: the scene ends inside it or on its far side, or the sea's surface
            // crosses this ray inside it (whatever lies behind: through glass walls the scene ends far beyond).
            bool own = ownBack > 0.0
                && (saved <= ownBack + SLACK || (level > 0.0 && level <= ownBack + SLACK));
            // A pocket seen from outside, nearer than the scene: the same two cases.
            bool other = back > 0.0 && front < saved
                && (saved <= back + SLACK
                    || (level > 0.0 && level >= front - SLACK && level <= back + SLACK));
            if (!own && !other) {
                discard; // no pocket here, or it is hidden behind the scene, or nothing ends or crosses inside it
            }
            gl_FragDepth = own ? 0.0 : front;
            fragColor = vec4(0.0);
        }
        """;

    private static final String MASK_RESTORE_FRAGMENT = """
        #version 150

        // Under a shaderpack (see ArmadaPocketOccluder, "the mask"): after the world's translucent layer drew,
        // give every masked pixel its real depth back. A pixel where something translucent landed IN FRONT of the
        // pocket keeps what that draw wrote.

        uniform sampler2D SavedDepth;
        uniform sampler2D FrontDepth;
        uniform sampler2D BackDepth;
        uniform sampler2D OwnBackDepth;
        uniform sampler2D LevelDepth;
        uniform sampler2D CurrentDepth;

        out vec4 fragColor;

        const float SLACK = 1e-5;

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            float saved = texelFetch(SavedDepth, px, 0).r;
            float front = texelFetch(FrontDepth, px, 0).r;
            float back = texelFetch(BackDepth, px, 0).r;
            float ownBack = texelFetch(OwnBackDepth, px, 0).r;
            float level = texelFetch(LevelDepth, px, 0).r;
            // The same tests as the mask: only the pixels it wrote are put back.
            bool own = ownBack > 0.0
                && (saved <= ownBack + SLACK || (level > 0.0 && level <= ownBack + SLACK));
            bool other = back > 0.0 && front < saved
                && (saved <= back + SLACK
                    || (level > 0.0 && level >= front - SLACK && level <= back + SLACK));
            if (!own && !other) {
                discard;
            }
            float entry = own ? 0.0 : front;
            float current = texelFetch(CurrentDepth, px, 0).r;
            if (current < entry - 1e-6) {
                discard; // something drew in front of the pocket: its depth stands
            }
            gl_FragDepth = saved;
            fragColor = vec4(0.0);
        }
        """;

    // endregion

    /** The boundary program's only vertex attribute, bound to this location before linking. */
    private static final int POSITION_ATTRIBUTE = 0;
    /** A boundary vertex is three floats, tightly packed. */
    private static final int POSITION_STRIDE = 3 * Float.BYTES;

    // The full-screen passes' samplers, as offsets from FIRST_UNIT.
    private static final int FIRST_UNIT = 12;
    private static final int UNIT_SAVED_COLOR = 0;
    private static final int UNIT_SAVED_DEPTH = 1;
    private static final int UNIT_CURRENT_DEPTH = 2;
    private static final int UNIT_FRONT_DEPTH = 3;
    private static final int UNIT_BACK_DEPTH = 4;
    private static final int UNIT_OWN_BACK_DEPTH = 5;
    private static final int UNIT_LEVEL_DEPTH = 6;
    private static final int UNITS = 7;

    private static boolean ready = false;
    /** The two mask programs are compiled apart from the rest, the first time a shaderpack needs them. */
    private static boolean maskReady = false;
    /**
     * Sampler objects are OpenGL 3.3. Minecraft asks for a 3.2 context and some drivers hand back exactly that,
     * with sampler objects as an extension; with neither there is none to save, clear or put back.
     */
    private static boolean samplerObjects = false;

    private static int boundaryProgram;
    private static int boundaryModelViewProj;
    private static int restoreProgram;
    private static int restoreSavedColor;
    private static int restoreSavedDepth;
    private static int restoreCurrentDepth;
    private static int restoreFrontDepth;
    private static int restoreBackDepth;
    private static int restoreOwnBackDepth;
    private static int restoreDebug;
    private static int maskProgram;
    private static int maskSavedDepth;
    private static int maskFrontDepth;
    private static int maskBackDepth;
    private static int maskOwnBackDepth;
    private static int maskLevelDepth;
    private static int unmaskProgram;
    private static int unmaskSavedDepth;
    private static int unmaskFrontDepth;
    private static int unmaskBackDepth;
    private static int unmaskOwnBackDepth;
    private static int unmaskCurrentDepth;
    private static int unmaskLevelDepth;
    /** A vertex array with nothing in it: core profile will not draw without one bound. */
    private static int fullscreenVao;

    // Scratch textures, sized and formatted like the live targets: SAVED colour + depth (before the translucent
    // pass), CURRENT depth (after it), FRONT and BACK (the span per pixel of the pockets the camera is outside
    // of), OWN BACK (the far side of the pocket the camera is inside of) and LEVEL (where the sea's surface
    // crosses each pixel's ray beside a hull; the mask's alone). Each framebuffer holds only our own textures, so
    // a resize of the live target leaves nothing stale attached anywhere.
    private static int savedColorTexture;
    private static int savedDepthTexture;
    private static int currentDepthTexture;
    private static int frontDepthTexture;
    private static int backDepthTexture;
    private static int ownBackDepthTexture;
    private static int levelDepthTexture;
    private static int savedFramebuffer;
    private static int currentFramebuffer;
    private static int frontFramebuffer;
    private static int backFramebuffer;
    private static int ownBackFramebuffer;
    private static int levelFramebuffer;
    private static int scratchWidth;
    private static int scratchHeight;
    private static int scratchColorFormat;
    private static int scratchDepthFormat;

    private static final float[] CLEAR_DEPTH = new float[1];

    /**
     * One ship's pocket boundary on the GPU: a vertex buffer of positions in a vertex array of its own, drawn
     * as plain triangles, and the matrix it is drawn with this frame.
     */
    static final class Mesh {
        private int vao;
        private int vbo;
        private final int vertexCount;
        private final float[] modelViewProj = new float[16];

        private Mesh(final int vao, final int vbo, final int vertexCount) {
            this.vao = vao;
            this.vbo = vbo;
            this.vertexCount = vertexCount;
        }

        /** Where the boundary is drawn this frame: projection * model-view * ship pose, mesh space to clip. */
        void place(final Matrix4fc matrix) {
            matrix.get(this.modelViewProj);
        }

        /** How many faces the mesh holds: two triangles each. */
        int faces() {
            return this.vertexCount / 6;
        }

        void delete() {
            if (this.vao != 0) {
                GL33C.glDeleteVertexArrays(this.vao);
                this.vao = 0;
            }
            if (this.vbo != 0) {
                GL33C.glDeleteBuffers(this.vbo);
                this.vbo = 0;
            }
        }
    }

    // region programs

    /**
     * Compile the boundary and restore programs, once. Changes no binding: the programs are only ever put in use
     * inside a bracket. Throws if a shader does not compile or link, and leaves nothing half made behind.
     */
    static void init() {
        if (ready) {
            return;
        }
        final GLCapabilities capabilities = GL.getCapabilities();
        samplerObjects = capabilities.OpenGL33 || capabilities.GL_ARB_sampler_objects;
        final int boundary = link("boundary", BOUNDARY_VERTEX, BOUNDARY_FRAGMENT);
        final int restore;
        try {
            restore = link("restore", FULLSCREEN_VERTEX, RESTORE_FRAGMENT);
        } catch (final RuntimeException e) {
            GL33C.glDeleteProgram(boundary);
            throw e;
        }
        boundaryProgram = boundary;
        boundaryModelViewProj = GL33C.glGetUniformLocation(boundary, "ModelViewProj");
        restoreProgram = restore;
        restoreSavedColor = GL33C.glGetUniformLocation(restore, "SavedColor");
        restoreSavedDepth = GL33C.glGetUniformLocation(restore, "SavedDepth");
        restoreCurrentDepth = GL33C.glGetUniformLocation(restore, "CurrentDepth");
        restoreFrontDepth = GL33C.glGetUniformLocation(restore, "FrontDepth");
        restoreBackDepth = GL33C.glGetUniformLocation(restore, "BackDepth");
        restoreOwnBackDepth = GL33C.glGetUniformLocation(restore, "OwnBackDepth");
        restoreDebug = GL33C.glGetUniformLocation(restore, "Debug");
        fullscreenVao = GL33C.glGenVertexArrays();
        ready = true;
    }

    /**
     * Compile the two programs of the shaderpack mask, once, on top of {@link #init}. Kept apart so that a
     * driver which will not take them costs the mask and not the restore that runs without a pack.
     */
    static void initMask() {
        if (maskReady) {
            return;
        }
        init();
        final int mask = link("mask", FULLSCREEN_VERTEX, MASK_FRAGMENT);
        final int unmask;
        try {
            unmask = link("mask restore", FULLSCREEN_VERTEX, MASK_RESTORE_FRAGMENT);
        } catch (final RuntimeException e) {
            GL33C.glDeleteProgram(mask);
            throw e;
        }
        maskProgram = mask;
        maskSavedDepth = GL33C.glGetUniformLocation(mask, "SavedDepth");
        maskFrontDepth = GL33C.glGetUniformLocation(mask, "FrontDepth");
        maskBackDepth = GL33C.glGetUniformLocation(mask, "BackDepth");
        maskOwnBackDepth = GL33C.glGetUniformLocation(mask, "OwnBackDepth");
        maskLevelDepth = GL33C.glGetUniformLocation(mask, "LevelDepth");
        unmaskProgram = unmask;
        unmaskSavedDepth = GL33C.glGetUniformLocation(unmask, "SavedDepth");
        unmaskFrontDepth = GL33C.glGetUniformLocation(unmask, "FrontDepth");
        unmaskBackDepth = GL33C.glGetUniformLocation(unmask, "BackDepth");
        unmaskOwnBackDepth = GL33C.glGetUniformLocation(unmask, "OwnBackDepth");
        unmaskCurrentDepth = GL33C.glGetUniformLocation(unmask, "CurrentDepth");
        unmaskLevelDepth = GL33C.glGetUniformLocation(unmask, "LevelDepth");
        maskReady = true;
    }

    private static int link(final String name, final String vertexSource, final String fragmentSource) {
        final int vertex = compile(name, GL33C.GL_VERTEX_SHADER, vertexSource);
        final int fragment;
        try {
            fragment = compile(name, GL33C.GL_FRAGMENT_SHADER, fragmentSource);
        } catch (final RuntimeException e) {
            GL33C.glDeleteShader(vertex);
            throw e;
        }
        final int program = GL33C.glCreateProgram();
        GL33C.glAttachShader(program, vertex);
        GL33C.glAttachShader(program, fragment);
        // GLSL 1.50 has no layout(location = ...), so the two locations that matter are fixed here, before
        // linking. A name a program does not declare is simply ignored.
        GL33C.glBindAttribLocation(program, POSITION_ATTRIBUTE, "Position");
        GL33C.glBindFragDataLocation(program, 0, "fragColor");
        GL33C.glLinkProgram(program);
        GL33C.glDeleteShader(vertex);
        GL33C.glDeleteShader(fragment);
        if (GL33C.glGetProgrami(program, GL33C.GL_LINK_STATUS) == GL33C.GL_FALSE) {
            final String log = GL33C.glGetProgramInfoLog(program);
            GL33C.glDeleteProgram(program);
            throw new IllegalStateException("pocket " + name + " program did not link: " + log);
        }
        return program;
    }

    private static int compile(final String name, final int type, final String source) {
        final int shader = GL33C.glCreateShader(type);
        GL33C.glShaderSource(shader, source);
        GL33C.glCompileShader(shader);
        if (GL33C.glGetShaderi(shader, GL33C.GL_COMPILE_STATUS) == GL33C.GL_FALSE) {
            final String log = GL33C.glGetShaderInfoLog(shader);
            GL33C.glDeleteShader(shader);
            throw new IllegalStateException("pocket " + name
                + (type == GL33C.GL_VERTEX_SHADER ? " vertex" : " fragment") + " shader did not compile: " + log);
        }
        return shader;
    }

    // endregion

    // region boundary meshes

    /**
     * A new boundary mesh from tightly packed xyz floats, three vertices a triangle. Run outside the brackets
     * (the pocket scan finishes a mesh before any pass is set up), so the two bindings it needs are read and
     * put back here: the vertex array, and the array buffer, which is context state and not part of it.
     */
    static Mesh uploadMesh(final ByteBuffer positions, final int vertexCount) {
        final int previousVao = GL33C.glGetInteger(GL33C.GL_VERTEX_ARRAY_BINDING);
        final int previousArrayBuffer = GL33C.glGetInteger(GL33C.GL_ARRAY_BUFFER_BINDING);
        final int vao = GL33C.glGenVertexArrays();
        final int vbo = GL33C.glGenBuffers();
        try {
            GL33C.glBindVertexArray(vao);
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER, vbo);
            GL33C.glBufferData(GL33C.GL_ARRAY_BUFFER, positions, GL33C.GL_STATIC_DRAW);
            GL33C.glEnableVertexAttribArray(POSITION_ATTRIBUTE);
            GL33C.glVertexAttribPointer(POSITION_ATTRIBUTE, 3, GL33C.GL_FLOAT, false, POSITION_STRIDE, 0L);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER, previousArrayBuffer);
            GL33C.glBindVertexArray(previousVao);
        }
        return new Mesh(vao, vbo, vertexCount);
    }

    // endregion

    // region GL state: read everything the passes touch, put it back exactly

    private static int savedDrawFramebuffer;
    private static int savedReadFramebuffer;
    private static int savedProgram;
    private static int savedVao;
    private static int savedActiveTexture;
    private static final int[] SAVED_TEXTURE = new int[UNITS];
    private static final int[] SAVED_SAMPLER = new int[UNITS];
    private static final int[] SAVED_VIEWPORT = new int[4];
    private static final int[] SAVED_COLOR_MASK = new int[4];
    private static boolean savedDepthMask;
    private static int savedDepthFunc;
    private static boolean savedDepthTest;
    private static boolean savedBlend;
    private static boolean savedCull;
    private static boolean savedStencilTest;
    private static boolean savedScissorTest;
    private static boolean savedPolygonOffsetFill;

    /** Opens a bracket: reads the state {@link #restoreState} puts back. Changes nothing. */
    static void saveState() {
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
        savedCull = GL33C.glIsEnabled(GL33C.GL_CULL_FACE);
        savedStencilTest = GL33C.glIsEnabled(GL33C.GL_STENCIL_TEST);
        savedScissorTest = GL33C.glIsEnabled(GL33C.GL_SCISSOR_TEST);
        savedPolygonOffsetFill = GL33C.glIsEnabled(GL33C.GL_POLYGON_OFFSET_FILL);
        // The texture and sampler bindings are per unit and can only be read off the active one.
        savedActiveTexture = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < UNITS; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            SAVED_TEXTURE[i] = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
            SAVED_SAMPLER[i] = samplerObjects ? GL33C.glGetInteger(GL33C.GL_SAMPLER_BINDING) : 0;
        }
        GL33C.glActiveTexture(savedActiveTexture);
    }

    /** Closes a bracket. The framebuffers and the viewport go back last, once nothing else can draw. */
    static void restoreState() {
        for (int i = 0; i < UNITS; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, SAVED_TEXTURE[i]);
            if (samplerObjects) {
                GL33C.glBindSampler(FIRST_UNIT + i, SAVED_SAMPLER[i]);
            }
        }
        GL33C.glActiveTexture(savedActiveTexture);
        GL33C.glColorMask(SAVED_COLOR_MASK[0] != 0, SAVED_COLOR_MASK[1] != 0, SAVED_COLOR_MASK[2] != 0,
            SAVED_COLOR_MASK[3] != 0);
        GL33C.glDepthMask(savedDepthMask);
        GL33C.glDepthFunc(savedDepthFunc);
        setEnabled(GL33C.GL_DEPTH_TEST, savedDepthTest);
        setEnabled(GL33C.GL_BLEND, savedBlend);
        setEnabled(GL33C.GL_CULL_FACE, savedCull);
        setEnabled(GL33C.GL_STENCIL_TEST, savedStencilTest);
        setEnabled(GL33C.GL_SCISSOR_TEST, savedScissorTest);
        setEnabled(GL33C.GL_POLYGON_OFFSET_FILL, savedPolygonOffsetFill);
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

    /**
     * What every pass starts from: the whole target, nothing blended, culled, stencilled, scissored or biased,
     * depth tested and written. glClearBufferfv honours the scissor box and the write masks, and a blit the
     * scissor box at least, so the copies and clears are set up the same way and open the masks they write
     * through. Each pass then sets its own colour mask and depth function.
     */
    private static void commonState() {
        GL33C.glViewport(0, 0, scratchWidth, scratchHeight);
        GL33C.glDisable(GL33C.GL_BLEND);
        GL33C.glDisable(GL33C.GL_CULL_FACE);
        GL33C.glDisable(GL33C.GL_STENCIL_TEST);
        GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
        GL33C.glDisable(GL33C.GL_POLYGON_OFFSET_FILL);
        GL33C.glEnable(GL33C.GL_DEPTH_TEST);
        GL33C.glDepthMask(true);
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
     * Scratch textures sized and formatted like the live ones; rebuilt when either changes. The live target
     * gets new textures on a resize, so its two formats are read afresh every frame. Call inside a bracket: it
     * binds textures on our first unit, and framebuffers. Throws if a framebuffer comes out incomplete.
     */
    static void ensureScratch(final int liveColorTexture, final int liveDepthTexture,
        final int width, final int height) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, liveDepthTexture);
        final int depthFormat =
            GL33C.glGetTexLevelParameteri(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_TEXTURE_INTERNAL_FORMAT);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, liveColorTexture);
        final int colorFormat =
            GL33C.glGetTexLevelParameteri(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_TEXTURE_INTERNAL_FORMAT);
        if (savedFramebuffer != 0 && width == scratchWidth && height == scratchHeight
            && colorFormat == scratchColorFormat && depthFormat == scratchDepthFormat) {
            return;
        }
        releaseScratch();

        // A depth texture that carries stencil has its own pixel format and attachment point.
        final boolean withStencil = depthFormat == GL33C.GL_DEPTH_STENCIL
            || depthFormat == GL33C.GL_DEPTH24_STENCIL8 || depthFormat == GL33C.GL_DEPTH32F_STENCIL8;
        final int depthPixelFormat = withStencil ? GL33C.GL_DEPTH_STENCIL : GL33C.GL_DEPTH_COMPONENT;
        final int depthPixelType = depthFormat == GL33C.GL_DEPTH32F_STENCIL8
            ? GL33C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
            : withStencil ? GL33C.GL_UNSIGNED_INT_24_8 : GL33C.GL_FLOAT;
        final int depthAttachment = withStencil ? GL33C.GL_DEPTH_STENCIL_ATTACHMENT : GL33C.GL_DEPTH_ATTACHMENT;

        // The textures are allocated without data. With a pixel unpack buffer bound, "no data" would be read
        // as offset 0 into that buffer instead.
        final int previousUnpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            savedColorTexture = createTexture(colorFormat, width, height, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE);
            savedDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
            currentDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
            frontDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
            backDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
            ownBackDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
            levelDepthTexture = createTexture(depthFormat, width, height, depthPixelFormat, depthPixelType);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
        }

        savedFramebuffer = createFramebuffer(savedColorTexture, savedDepthTexture, depthAttachment);
        currentFramebuffer = createFramebuffer(0, currentDepthTexture, depthAttachment);
        frontFramebuffer = createFramebuffer(0, frontDepthTexture, depthAttachment);
        backFramebuffer = createFramebuffer(0, backDepthTexture, depthAttachment);
        ownBackFramebuffer = createFramebuffer(0, ownBackDepthTexture, depthAttachment);
        levelFramebuffer = createFramebuffer(0, levelDepthTexture, depthAttachment);
        requireComplete("saved", savedFramebuffer);
        requireComplete("current", currentFramebuffer);
        requireComplete("front", frontFramebuffer);
        requireComplete("back", backFramebuffer);
        requireComplete("own back", ownBackFramebuffer);
        requireComplete("level", levelFramebuffer);

        scratchWidth = width;
        scratchHeight = height;
        scratchColorFormat = colorFormat;
        scratchDepthFormat = depthFormat;
        LOGGER.info("Pocket occluder scratch {}x{} (colour 0x{}, depth 0x{})", width, height,
            Integer.toHexString(colorFormat), Integer.toHexString(depthFormat));
    }

    /** A texture on the active unit: nearest, clamped, and read as plain values (no depth comparison). */
    private static int createTexture(final int internalFormat, final int width, final int height,
        final int pixelFormat, final int pixelType) {
        final int texture = GL33C.glGenTextures();
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, texture);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_NEAREST);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_NEAREST);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_COMPARE_MODE, GL33C.GL_NONE);
        GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, internalFormat, width, height, 0, pixelFormat, pixelType,
            (ByteBuffer) null);
        return texture;
    }

    /** A framebuffer of our own textures. Without a colour texture it is depth only: no draw or read buffer. */
    private static int createFramebuffer(final int colorTexture, final int depthTexture,
        final int depthAttachment) {
        final int framebuffer = GL33C.glGenFramebuffers();
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
        if (colorTexture != 0) {
            GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D,
                colorTexture, 0);
        } else {
            GL33C.glDrawBuffer(GL33C.GL_NONE);
            GL33C.glReadBuffer(GL33C.GL_NONE);
        }
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, depthAttachment, GL33C.GL_TEXTURE_2D, depthTexture, 0);
        return framebuffer;
    }

    private static void requireComplete(final String name, final int framebuffer) {
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("pocket " + name + " framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ")");
        }
    }

    /** Delete the scratch textures and their framebuffers. None of them is bound outside a bracket. */
    static void releaseScratch() {
        savedFramebuffer = deleteFramebuffer(savedFramebuffer);
        currentFramebuffer = deleteFramebuffer(currentFramebuffer);
        frontFramebuffer = deleteFramebuffer(frontFramebuffer);
        backFramebuffer = deleteFramebuffer(backFramebuffer);
        ownBackFramebuffer = deleteFramebuffer(ownBackFramebuffer);
        levelFramebuffer = deleteFramebuffer(levelFramebuffer);
        savedColorTexture = deleteTexture(savedColorTexture);
        savedDepthTexture = deleteTexture(savedDepthTexture);
        currentDepthTexture = deleteTexture(currentDepthTexture);
        frontDepthTexture = deleteTexture(frontDepthTexture);
        backDepthTexture = deleteTexture(backDepthTexture);
        ownBackDepthTexture = deleteTexture(ownBackDepthTexture);
        levelDepthTexture = deleteTexture(levelDepthTexture);
        scratchWidth = 0;
        scratchHeight = 0;
        scratchColorFormat = 0;
        scratchDepthFormat = 0;
    }

    private static int deleteFramebuffer(final int framebuffer) {
        if (framebuffer != 0) {
            GL33C.glDeleteFramebuffers(framebuffer);
        }
        return 0;
    }

    private static int deleteTexture(final int texture) {
        if (texture != 0) {
            GL33C.glDeleteTextures(texture);
        }
        return 0;
    }

    // endregion

    // region passes

    /** Copy the live colour and depth to SAVED: the frame as it stands before the world's water draws. */
    static void snapshot(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(true, true, true, true);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, savedFramebuffer);
        GL33C.glBlitFramebuffer(0, 0, scratchWidth, scratchHeight, 0, 0, scratchWidth, scratchHeight,
            GL33C.GL_COLOR_BUFFER_BIT | GL33C.GL_DEPTH_BUFFER_BIT, GL33C.GL_NEAREST);
    }

    /**
     * Copy the live depth alone to SAVED: the scene as it stands before the world's water draws. The mask's
     * snapshot; under a shaderpack the colour is the pack's own set of buffers and none of ours to keep.
     */
    static void snapshotDepth(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(true, true, true, true);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, savedFramebuffer);
        GL33C.glBlitFramebuffer(0, 0, scratchWidth, scratchHeight, 0, 0, scratchWidth, scratchHeight,
            GL33C.GL_DEPTH_BUFFER_BIT, GL33C.GL_NEAREST);
    }

    /**
     * FRONT: the nearest boundary face per pixel of the pockets the camera is outside of, LESS into a buffer
     * cleared to far. A pocket the camera stands in is entered at the eye and has no near side to draw.
     */
    static void drawFront(final List<Mesh> meshes) {
        drawSpan(frontFramebuffer, 1.0f, GL33C.GL_LESS, meshes);
    }

    /**
     * BACK: the far side per pixel of those same pockets, GREATER into a buffer cleared to near. The meshes are
     * their shells (the pocket grown by one cell), or the boundary itself for a ship that has none.
     */
    static void drawBack(final List<Mesh> meshes) {
        drawSpan(backFramebuffer, 0.0f, GL33C.GL_GREATER, meshes);
    }

    /**
     * OWN BACK: the far side per pixel of the pocket(s) the camera is inside of, from the same meshes as BACK
     * takes, kept apart from it because their span starts at the eye and the others' at their own near side. 0
     * where there is none.
     */
    static void drawOwnBack(final List<Mesh> meshes) {
        drawSpan(ownBackFramebuffer, 0.0f, GL33C.GL_GREATER, meshes);
    }

    /**
     * LEVEL, for the mask alone: per pixel, where the ray leaves the thin horizontal slab the sea's surface
     * lies in beside each hull at the surface -- every face of each slab, GREATER into a buffer cleared to
     * near, so the farthest one is kept and 0 means no surface passes a hull on that pixel. An empty list still
     * clears. Never drawn into the live depth: {@link #mask} and {@link #unmask} only read it.
     */
    static void drawLevel(final List<Mesh> meshes) {
        drawSpan(levelFramebuffer, 0.0f, GL33C.GL_GREATER, meshes);
    }

    /**
     * Depth-only write of a set of meshes into a private depth texture. No culling, so the faces turned away
     * take part as well: with LESS the nearest one wins (FRONT), with GREATER the farthest (BACK, OWN BACK,
     * LEVEL). No bias -- these never compete with the water in the live buffer, they only bound its depth.
     */
    private static void drawSpan(final int framebuffer, final float clearDepth, final int depthFunc,
        final List<Mesh> meshes) {
        commonState();
        GL33C.glColorMask(false, false, false, false);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
        CLEAR_DEPTH[0] = clearDepth;
        GL33C.glClearBufferfv(GL33C.GL_DEPTH, 0, CLEAR_DEPTH);
        if (meshes.isEmpty()) {
            return;
        }
        GL33C.glDepthFunc(depthFunc);
        GL33C.glUseProgram(boundaryProgram);
        for (final Mesh mesh : meshes) {
            GL33C.glUniformMatrix4fv(boundaryModelViewProj, false, mesh.modelViewProj);
            GL33C.glBindVertexArray(mesh.vao);
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, mesh.vertexCount);
        }
    }

    /**
     * Copy the live depth to CURRENT: the depth as the translucent pass left it. Sampled by the restore shader,
     * which cannot read the attachment it is writing.
     */
    static void copyCurrentDepth(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(true, true, true, true);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, currentFramebuffer);
        GL33C.glBlitFramebuffer(0, 0, scratchWidth, scratchHeight, 0, 0, scratchWidth, scratchHeight,
            GL33C.GL_DEPTH_BUFFER_BIT, GL33C.GL_NEAREST);
    }

    /**
     * The full-screen restore, into the live target. The fragment shader decides per pixel and writes SAVED
     * depth through gl_FragDepth; the depth test is on, with ALWAYS, because a disabled test also disables
     * depth writes. No blending: the saved colour REPLACES what the water blended.
     */
    static void restore(final int liveFramebuffer, final boolean debug) {
        commonState();
        GL33C.glColorMask(true, true, true, true);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, liveFramebuffer);
        GL33C.glDepthFunc(GL33C.GL_ALWAYS);
        GL33C.glUseProgram(restoreProgram);
        bindUnit(UNIT_SAVED_COLOR, savedColorTexture);
        bindUnit(UNIT_SAVED_DEPTH, savedDepthTexture);
        bindUnit(UNIT_CURRENT_DEPTH, currentDepthTexture);
        bindUnit(UNIT_FRONT_DEPTH, frontDepthTexture);
        bindUnit(UNIT_BACK_DEPTH, backDepthTexture);
        bindUnit(UNIT_OWN_BACK_DEPTH, ownBackDepthTexture);
        GL33C.glUniform1i(restoreSavedColor, FIRST_UNIT + UNIT_SAVED_COLOR);
        GL33C.glUniform1i(restoreSavedDepth, FIRST_UNIT + UNIT_SAVED_DEPTH);
        GL33C.glUniform1i(restoreCurrentDepth, FIRST_UNIT + UNIT_CURRENT_DEPTH);
        GL33C.glUniform1i(restoreFrontDepth, FIRST_UNIT + UNIT_FRONT_DEPTH);
        GL33C.glUniform1i(restoreBackDepth, FIRST_UNIT + UNIT_BACK_DEPTH);
        GL33C.glUniform1i(restoreOwnBackDepth, FIRST_UNIT + UNIT_OWN_BACK_DEPTH);
        GL33C.glUniform1i(restoreDebug, debug ? 1 : 0);
        GL33C.glBindVertexArray(fullscreenVao);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    /**
     * The mask, into the live target's depth and nothing else: colour writes are off, and there is no clear, so
     * a pixel the fragment shader discards keeps the scene's own depth. The pixels it claims take the pocket's
     * entry through gl_FragDepth; the depth test is on, with ALWAYS, because a disabled test also disables
     * depth writes. Reads SAVED, which {@link #snapshotDepth} must have filled from this same target, and LEVEL,
     * which {@link #drawLevel} must have cleared or drawn this frame.
     */
    static void mask(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(false, false, false, false);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, liveFramebuffer);
        GL33C.glDepthFunc(GL33C.GL_ALWAYS);
        GL33C.glUseProgram(maskProgram);
        bindUnit(UNIT_SAVED_DEPTH, savedDepthTexture);
        bindUnit(UNIT_FRONT_DEPTH, frontDepthTexture);
        bindUnit(UNIT_BACK_DEPTH, backDepthTexture);
        bindUnit(UNIT_OWN_BACK_DEPTH, ownBackDepthTexture);
        GL33C.glUniform1i(maskSavedDepth, FIRST_UNIT + UNIT_SAVED_DEPTH);
        GL33C.glUniform1i(maskFrontDepth, FIRST_UNIT + UNIT_FRONT_DEPTH);
        GL33C.glUniform1i(maskBackDepth, FIRST_UNIT + UNIT_BACK_DEPTH);
        GL33C.glUniform1i(maskOwnBackDepth, FIRST_UNIT + UNIT_OWN_BACK_DEPTH);
        bindUnit(UNIT_LEVEL_DEPTH, levelDepthTexture);
        GL33C.glUniform1i(maskLevelDepth, FIRST_UNIT + UNIT_LEVEL_DEPTH);
        GL33C.glBindVertexArray(fullscreenVao);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    /**
     * The mask's other half, into the live target's depth: every pixel {@link #mask} claimed gets SAVED depth
     * back unless something drew nearer than the pocket's entry meanwhile (read off CURRENT, which
     * {@link #copyCurrentDepth} must have filled). Everything else is discarded and keeps what it has. Reads the
     * spans and LEVEL as the first half left them, so the two halves pick the same pixels.
     */
    static void unmask(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(false, false, false, false);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, liveFramebuffer);
        GL33C.glDepthFunc(GL33C.GL_ALWAYS);
        GL33C.glUseProgram(unmaskProgram);
        bindUnit(UNIT_SAVED_DEPTH, savedDepthTexture);
        bindUnit(UNIT_CURRENT_DEPTH, currentDepthTexture);
        bindUnit(UNIT_FRONT_DEPTH, frontDepthTexture);
        bindUnit(UNIT_BACK_DEPTH, backDepthTexture);
        bindUnit(UNIT_OWN_BACK_DEPTH, ownBackDepthTexture);
        GL33C.glUniform1i(unmaskSavedDepth, FIRST_UNIT + UNIT_SAVED_DEPTH);
        GL33C.glUniform1i(unmaskCurrentDepth, FIRST_UNIT + UNIT_CURRENT_DEPTH);
        GL33C.glUniform1i(unmaskFrontDepth, FIRST_UNIT + UNIT_FRONT_DEPTH);
        GL33C.glUniform1i(unmaskBackDepth, FIRST_UNIT + UNIT_BACK_DEPTH);
        GL33C.glUniform1i(unmaskOwnBackDepth, FIRST_UNIT + UNIT_OWN_BACK_DEPTH);
        bindUnit(UNIT_LEVEL_DEPTH, levelDepthTexture);
        GL33C.glUniform1i(unmaskLevelDepth, FIRST_UNIT + UNIT_LEVEL_DEPTH);
        GL33C.glBindVertexArray(fullscreenVao);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    /**
     * Copy SAVED depth back over the live depth, whole. Only for a mask pass that went wrong: the live depth
     * must not be left holding a mask nothing will take out again.
     */
    static void revertDepth(final int liveFramebuffer) {
        commonState();
        GL33C.glColorMask(true, true, true, true);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, savedFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, liveFramebuffer);
        GL33C.glBlitFramebuffer(0, 0, scratchWidth, scratchHeight, 0, 0, scratchWidth, scratchHeight,
            GL33C.GL_DEPTH_BUFFER_BIT, GL33C.GL_NEAREST);
    }

    /** Bind a texture on one of our units, with no sampler object overriding the texture's own parameters. */
    private static void bindUnit(final int unit, final int texture) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + unit);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, texture);
        if (samplerObjects) {
            GL33C.glBindSampler(FIRST_UNIT + unit, 0);
        }
    }

    // endregion
}
