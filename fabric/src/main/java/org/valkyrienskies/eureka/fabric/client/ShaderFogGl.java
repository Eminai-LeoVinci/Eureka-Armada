package org.valkyrienskies.eureka.fabric.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.lwjgl.opengl.ARBBlendFuncExtended;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * (0.1.5) The OpenGL half of the shader fog ({@link ShaderFogOverlay}): under an Iris shaderpack, one full-screen pass
 * of Armada's own once the pack has finished its frame, that fogs the sea seen from inside a submerged hull by how much
 * sea lies along each pixel's ray, whatever the pack. What it reads: a copy of the main depth taken right before the
 * world's translucent layer ({@link #captureDepth}: copy A, the opaque world, her solids and the solid hand, with no
 * water and no glass), a copy of the pack's finished colour, and the live main depth. What it writes: the fogged colour
 * over the main colour texture, through a framebuffer that holds that texture alone, red, green and blue, with blending
 * off.
 *
 * <p>Plain GL calls, read and put back, as in {@link HullFogGl}, whose patterns this copies without sharing any of its
 * state, so the vanilla pass stays exactly as it was. Iris skips binds it takes for redundant, and GlStateManager
 * tracks texture units 0 to 11 only, so every piece of state changed here, units 12 to 19 included, is read first and
 * put back exactly, also when something throws. Never a glClear: GlStateManager caches the clear colour. Nothing above
 * OpenGL 3.3 core; sampler objects are used where the context has them. Render thread only.
 *
 * <p>Copy A is taken every frame. Copy B is taken for the frames from over the plane; otherwise copy A is bound in its
 * place, as it is for Voxy's own depth when there is none, so every sampler the shader declares has a texture.
 *
 * <p>(The glass redraw) Dived, the fog replaces the pack's finished pixel, her glass included, by how much sea lies behind
 * it: where that is thick her panes went to flat sea colour. So right after the fog, into the same target, her
 * translucent blocks ({@link ShaderFogGlass}'s mesh) are drawn again with vanilla's look. While the pack is kept from
 * drawing her glass ({@link ShaderFogHide}: the frame then holds none of it) they are blended by the texture's alpha
 * alone, plain alpha blending over the fogged frame, as the vanilla sub fog draws glass over its fog; glass that stands
 * beyond her shell is fogged by the sea between it and the camera first. When the pack's glass could not be kept out,
 * her shell's glass alone is drawn, weighed per channel by the texture's alpha times one less the same transmittance
 * the fog took for that pixel: the vanilla sub fog's look where the sea behind is thick, the pack's own glass where it
 * is thin. The fog's GLSL is one shared chunk with two main()s, so the two passes can never disagree on a pixel's
 * transmittance. Those weights are per channel, which takes dual-source blending (core OpenGL 3.3, or the
 * GL_ARB_blend_func_extended extension); without it, one weight for all three by the transmittance's luminance.
 * Whether the context is 3.3 is asked of the context itself (GL_MAJOR_VERSION, GL_MINOR_VERSION): LWJGL's OpenGL33 flag
 * is false on a context Minecraft made, which is not forward compatible, whatever its version. In every mode and either
 * way of blending, her faces are drawn back to front from the camera (ShaderFogGlass's index list, in an element
 * buffer of the glass's own vertex array), so a near pane's frame lines lie over a far pane's, as vanilla draws them.
 * Under the plane (mode 2) as dived: the glass's own sea, like the fog's there, ends at the water's surface.
 *
 * <p>(Mode 3, the swimmer) Seen from outside, from the sea, a dived sub's glass is drawn again too, and nothing else:
 * the pack already fogs a swimmer's whole view, so the full-screen fog pass is not run. Her glass is drawn by plain
 * alpha (the pack kept from drawing hers), fogged toward the sea colour by the swimmer's own curve over its whole
 * distance from the camera, and its faces that look out into the sea lit with their sky light held to the world's at
 * her (the sea's light, not the shipyard's open sky). While the pack's glass of hers can not be kept out, nothing is
 * drawn: her glass is left to the pack.
 *
 * <p>(The fog colour) Now and then, while the camera swims, the pack's own underwater colour is measured off its
 * finished frame ({@link #measure}), before anything of Armada's is drawn over it: a 32 by 18 grid of samples, each
 * kept only where nothing opaque stands within most of the render distance (copy A, and the live depth where sampler
 * objects let it be read plainly) and the view runs about level (not up at the surface and its window), each written
 * linear with a count of one into a small RGBA16F target, then averaged into one texel by a second tiny pass. That
 * texel is read back through a pixel pack buffer and a fence, never waited for: {@link #pollMeasurement} maps the
 * buffer only once the fence has signalled, and gives a readback up after a few frames. The colour itself reaches the
 * fog and the glass through SeaColour, worked out from what was measured by {@link ShaderFogOverlay}.
 */
@Environment(EnvType.CLIENT)
final class ShaderFogGl {

    private ShaderFogGl() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ShaderFogOverlay");

    /** Frame.mode for the swimmer: her glass alone, no fog pass. ShaderFogOverlay's MODE_SWIMMER. */
    static final int MODE_SWIMMER = 3;

    /** Copy A's slot: the main depth right before the world's translucent layer. */
    static final int SLOT_A = 0;
    /**
     * Copy B's slot: the main depth right after the world's translucent layer, before the ships' glass. Taken only for a
     * frame whose camera is over the water's plane (Frame.worldDepth).
     */
    static final int SLOT_B = 1;
    /** Depth copies kept. */
    private static final int SLOTS = 2;
    /** Ships the shader takes at most: the length of its arrays. */
    static final int MAX_SHIPS = 4;

    /** One triangle that covers the screen, from the vertex index alone: no buffer, nothing to transform. */
    private static final String FULLSCREEN_VERTEX = """
        #version 150

        void main() {
            vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
            gl_Position = vec4(p, 0.0, 1.0);
        }
        """;

    /** Every fragment shader here begins with this line; the glass's adds its define after it. */
    private static final String GLSL_VERSION = "#version 150\n\n";

    /**
     * The fog's uniforms and functions, shared by the fog's main() ({@link #FOG_MAIN}) and the glass's
     * ({@link #GLASS_MAIN}): both work out a pixel's transmittance with this one tapT() and crossT(), so the glass is
     * weighed by exactly the fog its pixel took.
     */
    private static final String FOG_COMMON = """
        // Eureka Armada shader-fog overlay (1.21.1). One full-screen triangle, drawn after Iris's final pass
        // (GameRenderer.renderLevel, after the LevelRenderer.renderLevel call), into an FBO holding ONLY the main colour
        // texture. Blending off: the pack's finished frame is read from SceneColour (a copy) and the result written, RGB only.
        // Then, dived, the glass pass: her translucent blocks drawn again into the same FBO, blended over the fog by their
        // alpha (the pack's glass kept out) or by the same transmittance (GLASS_MAIN). This chunk is shared by both
        // programs' fragment shaders. Mode 3 (a swimmer, her glass seen from outside) runs the glass pass alone.
        //
        //   DepthOpaque  A: copy of the main depth at HEAD of renderSectionLayer(translucent), taken BEFORE the pocket
        //                   occluder: opaque world, ship solids/cutouts, entities, Iris's solid hand. No water, no ship glass.
        //   DepthWorldTr B: copy after the world's translucent lists and the occluder's restore, before VS2's ship
        //                   translucents. Taken only with the camera over the water's
        //                   plane; A is bound here otherwise.
        //   DepthFull    C: the live main depth (not attached to the target FBO): everything, ship glass included.
        // All three hold identical bits where nothing nearer was drawn in between, so plain compares are exact.

        uniform sampler2D SceneColour;
        uniform sampler2D DepthOpaque;
        uniform sampler2D DepthWorldTr;
        uniform sampler2D DepthFull;
        uniform sampler2D DepthVoxy;      // Voxy's opaque distant terrain, its own depth (no water in it); A when there is none
        uniform mat4 InvVoxyProjView;     // inverse(the matrix Voxy drew it with): NDC -> camera-relative
        uniform int VoxyDepth;            // Voxy's distant terrain: 1 in DepthVoxy, 2 in vanilla's own depth (water and all), 0 none

        uniform mat4 InvProjView;         // inverse(projection * modelView) of the translucent layer: NDC -> camera-relative
        uniform vec2 ScreenSize;
        uniform int Mode;                 // 1 dived (cases A, B, D), 2 her shell reaches above the water (C), 3 swimmer (E: glass only)
        uniform float PlaneHeight;        // water plane less camera Y (mode 2: under 0, the camera is over it); 1e9 = none
        uniform vec3 Extinction;          // per block (modes 1, 2): (0.392389, 0.108329, 0.0660636) x 24 / FogLength
        uniform float FogStart;           // modes 1, 2: blocks of sea, nearest first, kept clear (shaderSubFogStart)
        uniform float FogLength;          // modes 1, 2: the full sea colour by this much of the plain sea past them
        uniform vec3 SphereCentre[4];     // modes 1, 2: each ship's clarity sphere: centre, camera-relative (her dry air's middle)
        uniform float SphereRadius[4];    // modes 1, 2: its radius in blocks; 0 = no sphere (mode 3 always)
        uniform vec2 SphereStrength[4];   // the sea's strength at its centre and its edge, shares of the plain sea's
        uniform float SphereEase[4];      // blocks past its edge over which the sea is the plain sea again (over 0)
        uniform float ShipPlane[4];       // mode 2 over the plane: each ship's own water plane less camera Y (0: PlaneHeight's)
        uniform float Dived;              // modes 1, 2 under the plane: 0 her shell just under it (or over), 1 well under
        uniform vec2 WorldEdge;           // modes 1, 2: the sea fades to its colour from x to y blocks out (what is drawn)
        uniform float WaterReach;         // the render distance: how near a section of the world must come to be drawn
        uniform vec3 CamInSection;        // the camera's place in its own 16-block section
        uniform vec3 SwimExtinction;      // mode 3: vec3(3 / SwimEnd), the pack's underwater fog stood in for
        uniform float SwimEnd;            // mode 3: blocks of sea to the full colour (shaderFogSwimEnd)
        uniform vec3 SeaColour;           // linear: the pack's measured underwater colour at this depth, or the model's
        uniform int ShipCount;            // 0..4, the camera's own ship first
        uniform mat4 CamToShip[4];        // camera-relative world -> ship blocks less the ship's reference corner (built in doubles)
        uniform vec3 DryMin[4];           // her dry air's cells grown by one (the shell), same space
        uniform vec3 DryMax[4];
        uniform vec3 HullMin[4];          // her whole block box, same space
        uniform vec3 HullMax[4];
        uniform float HandGuard;          // blocks: a live-depth hit nearer than this (a translucent held item) is left alone
        uniform int GlassWaiting;         // 1: the first ship's glass is not drawn again (still being read, or too much of it)
        uniform int LinearBlend;          // 1: mix on sRGB-decoded colour
        uniform float Dither;             // 1 / 255
        uniform int DebugView;            // 0 off, 1 T as grey, 2 depth classes, 3 mode tint

        const float FAR = 1.0e9;
        const float BOX_PAD = 0.05;

        vec3 worldAt(float depth, vec2 frag) {
            vec2 ndc = frag / ScreenSize * 2.0 - 1.0;
            vec4 v = InvProjView * vec4(ndc, depth * 2.0 - 1.0, 1.0);
            return v.xyz / v.w;
        }

        float depthAt(sampler2D tex, vec2 frag) {
            ivec2 p = clamp(ivec2(frag), ivec2(0), ivec2(ScreenSize) - 1);
            return texelFetch(tex, p, 0).r;
        }

        // The same for a texel of Voxy's depth, drawn with Voxy's own near and far planes.
        vec3 voxyAt(float depth, vec2 frag) {
            vec2 ndc = frag / ScreenSize * 2.0 - 1.0;
            vec4 v = InvVoxyProjView * vec4(ndc, depth * 2.0 - 1.0, 1.0);
            return v.xyz / v.w;
        }

        // Voxy's distant terrain where vanilla's depth has nothing: its depth, or 1 where it has none either (sky, the gap
        // before its terrain is built, no Voxy). Under the world's own terrain Voxy leaves 1, or 0 with a pack that asks it to.
        float voxyDepthAt(vec2 frag) {
            if (VoxyDepth != 1) {
                return 1.0;
            }
            float d = depthAt(DepthVoxy, frag);
            return d > 0.0 ? d : 1.0;
        }

        // The ray from the camera (origin) along unit dir through ship i's box [lo, hi]: [tIn, tOut] in world blocks.
        vec2 boxSpan(int i, vec3 dir, vec3 lo, vec3 hi) {
            vec3 o = CamToShip[i][3].xyz;
            vec3 d = mat3(CamToShip[i]) * dir;
            vec3 safe = mix(d, vec3(1.0e-8), lessThan(abs(d), vec3(1.0e-8)));
            vec3 inv = vec3(1.0) / safe;
            vec3 t0 = (lo - vec3(BOX_PAD) - o) * inv;
            vec3 t1 = (hi + vec3(BOX_PAD) - o) * inv;
            vec3 tn = min(t0, t1);
            vec3 tf = max(t0, t1);
            return vec2(max(max(max(tn.x, tn.y), tn.z), 0.0), min(min(tf.x, tf.y), tf.z));
        }

        bool inShipBox(int i, vec3 p, vec3 lo, vec3 hi, float pad) {
            vec3 q = (CamToShip[i] * vec4(p, 1.0)).xyz;
            return all(greaterThanEqual(q, lo - vec3(pad))) && all(lessThanEqual(q, hi + vec3(pad)));
        }

        bool inAnyHull(vec3 p) {
            for (int i = 0; i < 4; i++) {
                if (i >= ShipCount) {
                    break;
                }
                if (inShipBox(i, p, HullMin[i], HullMax[i], BOX_PAD)) {
                    return true;
                }
            }
            return false;
        }

        // Whether p is the first ship's: in her block box, and not in another's dry shell while out of hers (two hulls side by
        // side, one's box over the other). In both shells it is the smaller one's (a hull lying in a dock's, a catamaran's).
        bool firstShips(vec3 p) {
            if (!inShipBox(0, p, HullMin[0], HullMax[0], BOX_PAD)) {
                return false;
            }
            for (int i = 1; i < 4; i++) {
                if (i >= ShipCount) {
                    break;
                }
                if (inShipBox(i, p, DryMin[i], DryMax[i], BOX_PAD)) {
                    vec3 hers = DryMax[0] - DryMin[0];
                    vec3 its = DryMax[i] - DryMin[i];
                    return inShipBox(0, p, DryMin[0], DryMax[0], BOX_PAD) && hers.x * hers.y * hers.z <= its.x * its.y * its.z;
                }
            }
            return true;
        }

        bool inAnyDry(vec3 p, float pad) {
            for (int i = 0; i < 4; i++) {
                if (i >= ShipCount) {
                    break;
                }
                if (inShipBox(i, p, DryMin[i], DryMax[i], pad)) {
                    return true;
                }
            }
            return false;
        }

        // Every ship's dry shell that the ray crosses within [a, b], clipped to it, sorted by entry and merged into a
        // union (spans that overlap or touch become one): into sp, nearest first, and how many (at most 4) returned.
        int drySpans(float a, float b, vec3 dir, out vec2 sp[4]) {
            int n = 0;
            for (int i = 0; i < 4; i++) {
                if (i >= ShipCount) {
                    break;
                }
                vec2 s = boxSpan(i, dir, DryMin[i], DryMax[i]);
                s = vec2(max(s.x, a), min(s.y, b));
                if (s.y > s.x) {
                    sp[n] = s;
                    n++;
                }
            }
            // Insertion sort by entry (n <= 4).
            for (int i = 1; i < 4; i++) {
                if (i >= n) {
                    break;
                }
                vec2 key = sp[i];
                int j = i - 1;
                while (j >= 0 && sp[j].x > key.x) {
                    sp[j + 1] = sp[j];
                    j--;
                }
                sp[j + 1] = key;
            }
            // Merged in place, in order: a span that starts inside the one being built stretches it. That one is kept in
            // a plain variable and written back whole: NVIDIA's compiler refuses a write to one component of an array
            // element picked by a computed index (sp[m - 1].y = ..., error C5025), and with it the whole program.
            int m = 0;
            vec2 run = vec2(0.0);
            for (int i = 0; i < 4; i++) {
                if (i >= n) {
                    break;
                }
                vec2 next = sp[i];
                if (i == 0) {
                    run = next;
                } else if (next.x <= run.y) {
                    run = vec2(run.x, max(run.y, next.y));
                } else {
                    sp[m] = run;
                    m++;
                    run = next;
                }
            }
            if (n > 0) {
                sp[m] = run;
                m++;
            }
            return m;
        }

        // The part of [a, b] along the ray that lies outside every ship's dry shell: the sea, its plain length.
        float seaLength(float a, float b, vec3 dir) {
            if (b <= a) {
                return 0.0;
            }
            vec2 sp[4];
            int n = drySpans(a, b, dir, sp);
            float covered = 0.0;
            for (int i = 0; i < 4; i++) {
                if (i >= n) {
                    break;
                }
                covered += sp[i].y - sp[i].x;
            }
            return max(b - a - covered, 0.0);
        }

        // (The clarity sphere) The sea's strength at a point, as a share of the plain sea's: SubFogSphere's rho, from the
        // centre's to the edge's in a straight line, then over SphereEase blocks back to the plain sea. s: whose sphere, the
        // ship the ray goes under the water through.
        float strengthAt(int s, vec3 p) {
            if (SphereRadius[s] <= 0.0) {
                return 1.0;
            }
            float x = length(p - SphereCentre[s]);
            float inside = mix(SphereStrength[s].x, SphereStrength[s].y, min(x / SphereRadius[s], 1.0));
            return mix(inside, 1.0, smoothstep(0.0, SphereEase[s], x - SphereRadius[s]));
        }

        // What s blocks of the plain sea leave of green, the channel the sphere is reckoned by: transmittance()'s.
        float greenLeft(float s) {
            return s >= FogLength ? 0.0 : exp(-Extinction.g * s) * (1.0 - smoothstep(0.5 * FogLength, FogLength, s));
        }

        // The blocks of plain sea that fog as much as d blocks do at a point where the sea has this share of its strength.
        // As vanilla's sub fog has it (SubFogSphere), a point is fogged that share as much as in the plain sea at the same
        // distance: 1 - greenLeft(s) = share * (1 - greenLeft(d)). A strength by the point, not added up along the ray:
        // added up, a bigger sphere hardly saw farther. All three channels then take s, so every colour stays on the
        // approved curve, and at a share of 1 it is that curve itself, s = d. Up to half the length that is a logarithm;
        // past it, where the curve is faded out, it is halved in on (10 steps: within a 2000th of the length).
        float thinned(float d, float share) {
            if (d <= 0.0 || share >= 1.0) {
                return d;
            }
            float left = 1.0 - share * (1.0 - greenLeft(d));
            float lo = 0.5 * FogLength;
            float s = -log(left) / Extinction.g;
            if (s <= lo) {
                return s;
            }
            float hi = min(d, FogLength);
            for (int i = 0; i < 10; i++) {
                float mid = 0.5 * (lo + hi);
                if (greenLeft(mid) > left) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            return 0.5 * (lo + hi);
        }

        // The owner-approved look-test curve (armadaGlassTransmittance): per-channel Beer-Lambert, faded to 0 from end/2.
        // Modes 1 and 2 take it over the sea thinned by her sphere, with end = FogLength (seaT).
        vec3 transmittance(float s, vec3 k, float end) {
            if (s <= 0.0) {
                return vec3(1.0);
            }
            if (s >= end) {
                return vec3(0.0);
            }
            return exp(-k * s) * (1.0 - smoothstep(0.5 * end, end, s));
        }

        // (The world's edge) Past the farthest thing drawn the depths hold nothing, which reads as sky, the full sea
        // colour. So in modes 1 and 2 the sea goes wholly to its colour by that edge (the render distance, or how far out
        // Voxy draws in a frame whose depth holds its terrain), as vanilla's own fog does there: its ramp (WorldEdge, a
        // tenth of that distance, 4 to 64 blocks, set on the CPU), its smoothstep and its cylinder (the larger of the
        // distance across and the height). A clear sea (a clarity sphere, a long end, a large start) then fades out
        // before the loaded world ends instead of showing the seabed up to its edge and stopping there in a line. t is
        // where the sea along the ray ends. (Voxy's terrain is not faded where it stops for good, in waters no one has been
        // to: what is left of it there at the defaults is little, and a guess at where it stops showed in worse ways.)
        vec3 edgeFade(vec3 T, float t, vec3 dir) {
            float d = t * max(length(dir.xz), abs(dir.y));
            return T * (1.0 - smoothstep(WorldEdge.x, WorldEdge.y, d));
        }

        // Modes 1 and 2: what is left of a point b out along the ray, the sea beginning at a: the sea between (outside
        // every dry shell) less the clear start, thinned by the sphere where that point stands, and the world's edge.
        // With no sphere (or 100 at its centre) and no start it is the approved look's curve over the sea's plain length.
        // s: whose sphere.
        vec3 seaT(int s, float a, float b, vec3 dir) {
            float d = max(seaLength(a, b, dir) - FogStart, 0.0);
            return edgeFade(transmittance(thinned(d, strengthAt(s, dir * b)), Extinction, FogLength), b, dir);
        }

        // Whether the world draws its water at p, a point of the sea's surface: Sodium draws a section whole while its nearest
        // point is within the render distance, across, and up or down (OcclusionCuller.isWithinRenderDistance). Up to
        // there the occluder cuts the surface out of her, and past it there is no hole to fog.
        bool waterDrawn(vec3 p) {
            vec3 lo = floor((p - vec3(0.0, 0.01, 0.0) + CamInSection) / 16.0) * 16.0 - CamInSection;
            vec3 near = max(max(lo, -(lo + 16.0)), vec3(0.0));
            return length(near.xz) < WaterReach && near.y < WaterReach;
        }

        // The same with the camera under the plane: the sea ends where the ray comes up through its surface, if it does
        // before b. That is the look while she lies at the surface. Well under it (Dived 1) what shows past the surface is
        // wholly the sea colour, her own parts there aside, as wholly dived it was approved. Dived goes from the one to the
        // other as she goes down, so nothing steps when her shell goes under.
        vec3 underT(float b, vec3 dir, bool hers) {
            float up = dir.y > 1.0e-6 ? PlaneHeight / dir.y : FAR;
            if (up >= b) {
                return seaT(0, 0.0, b, dir);
            }
            vec3 T = seaT(0, 0.0, up, dir);
            if (Dived <= 0.0) {
                return T;
            }
            return mix(T, hers ? seaT(0, 0.0, b, dir) : vec3(0.0), Dived);
        }

        vec3 tapT(vec2 frag) {
            float dA = depthAt(DepthOpaque, frag);
            bool sky = dA >= 1.0;   // nothing opaque of the world's: sky, clouds, Voxy's distant terrain
            // Voxy's distant terrain is a hit like any other, read from its own depth; its water is not in there.
            float dV = sky ? voxyDepthAt(frag) : 1.0;
            bool distant = dV < 1.0;
            // An open pixel's point serves for its direction alone, so it is taken far out (about 100 blocks): near the eye
            // the view bobbing, a shift of up to 0.1 block, would tilt it by up to 45 degrees.
            vec3 pA = distant ? voxyAt(dV, frag) : worldAt(sky ? 0.9995 : dA, frag);
            sky = sky && !distant;
            float tA = length(pA);
            vec3 dir = pA / max(tA, 1.0e-6);
            float tHit = sky ? FAR : tA;

            float dB = depthAt(DepthWorldTr, frag);
            // A world translucent (the sea's surface) landed in front of the opaque hit. The hair's slack is for a depth
            // the occluder put back a rounding off.
            bool waterFace = dB < dA - 1.0e-6;
            float tB = waterFace ? length(worldAt(dB, frag)) : FAR;
            float h = PlaneHeight;

            if (Mode != 3) {
                if (h < 0.0) {
                    // C, the camera over the plane (mode 2). The pack fogs the sea behind its own water surface; what it can
                    // not is the sea seen through her hull, where the pocket occluder took that surface out. So: a ray that
                    // goes down, with no world translucent in front of the hit (one there, whichever and wherever, says this
                    // pixel still has the pack's surface: a moonpool, the notch of an L, the sea beside a tapered bow, waves
                    // moved off the plane), and that passes the plane inside her dry shell. From there on it is under the
                    // water: outside her shell, sea, up to the hit; with no hit (sky), all the way.
                    if (waterFace || dir.y >= -1.0e-6) {
                        return vec3(1.0);
                    }
                    // Each ship's own plane inside her own shell (a lake above the sea, two hulls side by side): the first
                    // of them the ray meets, whose sphere then thins the sea past it.
                    float a = FAR;
                    int s = 0;
                    for (int i = 0; i < 4; i++) {
                        if (i >= ShipCount) {
                            break;
                        }
                        float t = ShipPlane[i] / dir.y;
                        if (t > 0.0 && t < a && inShipBox(i, dir * t, DryMin[i], DryMax[i], BOX_PAD)) {
                            a = t;
                            s = i;
                        }
                    }
                    // Where the world draws no water of its own, none there says nothing: left alone.
                    // And with no sea on the ray (her own dry floor under the plane) there is none to fade to at the edge.
                    if (a >= tHit || !waterDrawn(dir * a) || seaLength(a, tHit, dir) <= 0.001) {
                        return vec3(1.0);
                    }
                    return seaT(s, a, tHit, dir);
                }
                // The camera dry and under the plane, dived (mode 1: cases A, B, D) or in a surfaced sub's lower deck or a
                // hold (mode 2). Everything outside her dry shell up to the opaque hit is sea: through the glass (A), through
                // the open door (B), up to the surface or all the way, no farther than the first world translucent (A is
                // bound for B here, so none ends it). No hit: the full sea colour (D).
                // Voxy's distant water, where it stands in vanilla's depth, is the surface from below: no hit.
                bool farSurface = VoxyDepth == 2 && !sky && pA.y > h - 1.5
                    && max(length(pA.xz), abs(pA.y)) >= WaterReach;
                float b = farSurface ? FAR : min(tHit, tB);
                return underT(b, dir, !sky && inAnyHull(pA));
            }

            // Mode 3, E: camera in the sea. The pack fogged up to its first translucent. Only behind a SHIP translucent on a
            // dry shell (drawn after the world's layer: C nearer than both B and A) is the rest of the ray left unfogged.
            // (Not drawn today: mode 3 runs the glass pass alone, which fogs by transmittance(dist, SwimExtinction,
            // SwimEnd), and never calls this. Kept for a later full-screen swimmer pass.)
            float dC = depthAt(DepthFull, frag);
            if (!(dC < dB) || !(dC < dA)) {
                return vec3(1.0);
            }
            vec3 pC = worldAt(dC, frag);
            if (!inAnyDry(pC, 0.6)) {
                return vec3(1.0);
            }
            float b = min(tHit, tB);
            if (dir.y > 1.0e-6 && h < 1.0e8 && h > 0.0) {
                b = min(b, h / dir.y);
            }
            return transmittance(seaLength(length(pC), b, dir), SwimExtinction, SwimEnd);
        }

        vec3 srgbToLinear(vec3 c) {
            return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
        }

        vec3 linearToSrgb(vec3 c) {
            c = max(c, vec3(0.0));
            return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
        }

        float ign(vec2 p) {
            return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
        }

        // The sea colour things are fogged toward, linear. The fog pass and the glass pass both take it from here. It is
        // worked out on the CPU from what was measured of the pack (ShaderFogOverlay): measured, read back, kept by sky
        // light, and followed smoothly there, so it is one number a frame here.
        vec3 seaNow() {
            return SeaColour;
        }

        // The pack jitters its geometry up to half a pixel a frame for TAA but shows a resolved image: weigh the fog
        // amount over a cross instead of one texel, so window frames do not shimmer. The glass pass weighs its glass by
        // this same cross, so the two agree on every pixel.
        vec3 crossT(vec2 f) {
            return 0.5 * tapT(f) + 0.125 * (tapT(f + vec2(1.0, 0.0)) + tapT(f - vec2(1.0, 0.0))
                + tapT(f + vec2(0.0, 1.0)) + tapT(f - vec2(0.0, 1.0)));
        }
        """;

    /** The fog's own main(): the pack's finished pixel mixed toward the sea colour by the transmittance. */
    private static final String FOG_MAIN = """

        out vec4 fragColor;

        void main() {
            vec2 f = gl_FragCoord.xy;
            if (DebugView == 2) {
                // Which depth said what: red = a world water face in front (B < A), green = something drawn after the world's
                // water in front (C < B: ship glass, particles), blue = nothing opaque (A = 1). Settles the depth questions.
                float a = depthAt(DepthOpaque, f);
                float b = depthAt(DepthWorldTr, f);
                float c = depthAt(DepthFull, f);
                // (Half blue where Voxy's distant terrain is read there.)
                fragColor = vec4(b < a ? 1.0 : 0.0, c < b ? 1.0 : 0.0,
                    a >= 1.0 ? voxyDepthAt(f) < 1.0 ? 0.5 : 1.0 : 0.0, 1.0);
                return;
            }
            if (HandGuard > 0.0) {
                float dC = depthAt(DepthFull, f);
                if (dC < 1.0 && length(worldAt(dC, f)) < HandGuard) {
                    discard;
                }
            }
            // (The other ships) One ship's glass is drawn again, the first's. Whatever else stands before the sea there, another's
            // pane or smoke, would go to flat sea colour: left as the pack drew it.
            if (HandGuard > 0.0 && Mode == 2 && PlaneHeight < 0.0 && (ShipCount > 1 || GlassWaiting != 0)) {
                float dC = depthAt(DepthFull, f);
                if (dC < depthAt(DepthOpaque, f) && dC < depthAt(DepthWorldTr, f)) {
                    vec3 pC = worldAt(dC, f);
                    if (GlassWaiting != 0 || !firstShips(pC)) {
                        discard;
                    }
                }
            }
            vec3 T = crossT(f);
            if (DebugView == 1) {
                fragColor = vec4(T, 1.0);
                return;
            }
            if (all(greaterThanEqual(T, vec3(0.9999)))) {
                discard;
            }
            vec3 c = texelFetch(SceneColour, ivec2(f), 0).rgb;
            vec3 sea = seaNow();
            vec3 o;
            if (LinearBlend != 0) {
                o = linearToSrgb(srgbToLinear(c) * T + sea * (vec3(1.0) - T));
            } else {
                o = c * T + linearToSrgb(sea) * (vec3(1.0) - T);
            }
            if (DebugView == 3) {
                // Modes 1 and 2 only: mode 3 runs no fog pass, and a debug view leaves a swimmer's frame as the pack drew it.
                o = mix(o, Mode == 1 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 1.0, 0.0), 0.25);
            }
            o += (ign(f) - 0.5) * Dither;
            fragColor = vec4(o, 1.0);
        }
        """;

    /**
     * The glass's vertices ({@link ShaderFogGlass}'s layout): her blocks less the mesh's origin, so small numbers. The
     * camera-relative position goes on to the fragment shader for its depth tests; the lightmap coordinates are
     * vanilla's (minecraft_sample_lightmap), the sky light of a face that looks out into the sea held to GlassSkyMax
     * first (15 in modes 1 and 2, which changes nothing; in mode 3 the world's sky light at her, as her shipyard's is
     * always 15; in modes 1 and 3, while the hull light has her meshes lit by the sea, the level it took). A face that
     * looks into her dry air has ShaderFogGlass.INNER added to its sky light: taken off, and its sky light left as it is
     * in every mode, as the pack lights her inside walls beside it by her shipyard's.
     */
    private static final String GLASS_VERTEX = "#version 150\n\n#define INNER " + ShaderFogGlass.INNER + ".0\n" + """

        in vec3 Position;   // her blocks less the mesh's origin
        in vec2 UV0;        // the block atlas
        in vec4 Color;      // shade x tint x the quad's own colour
        in vec2 UV2;        // packed light: block light x 16, sky light x 16 (+ INNER for a face into her dry air)

        uniform mat4 ShipToClip;   // projection * model-view * ShipToCam, composed in doubles
        uniform mat4 ShipToCam;    // her blocks less the mesh's origin -> camera-relative world
        uniform float GlassSkyMax; // sea-facing faces' sky light at most, 0..15: 15, or the sea's at her (modes 1, 3)

        out vec3 camPos;
        out vec2 texUv;
        out vec4 vertexColour;
        out vec2 lightUv;

        void main() {
            camPos = (ShipToCam * vec4(Position, 1.0)).xyz;
            texUv = UV0;
            vertexColour = Color;
            float sky = UV2.y >= INNER ? UV2.y - INNER : min(UV2.y, GlassSkyMax * 16.0);
            vec2 light = vec2(UV2.x, sky);
            lightUv = clamp(light / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
            gl_Position = ShipToClip * vec4(Position, 1.0);
        }
        """;

    /**
     * The glass's main(), after the shared chunk: vanilla's translucent look (the atlas times the vertex colour times
     * the lightmap). With the pack's glass kept out (GlassHidden), it is blended by its alpha alone, the frame under it
     * taking dst * (1 - a) + glass * a, and glass beyond her shell is first fogged by the sea between it and the camera,
     * by the fog pass's own curve, clear start, clarity sphere, world's edge and colour, mixed as that pass mixes them,
     * so glass and fog match. Over the pack's glass, only her shell's glass is
     * drawn (what the mesh held before it took her whole box), weighed per channel by its alpha times one less the
     * fog's own transmittance for this pixel, so the fogged frame under it takes dst * (1 - w) + glass * w. With
     * DUAL_SOURCE defined that is two outputs, the glass already weighed and the weight left for the frame; without, one
     * weight by the transmittance's luminance in alpha. The target has no depth: the depth copy A (her walls, engines,
     * the seabed) and the live depth (a nearer translucent, a pane in the hand) are tested here instead, by distance from
     * the camera. In mode 2 that sea is the part of the ray under the water's plane, as the fog pass's own mode 2 takes
     * it: glass above the water, and the part of a ray above it, take no sea fog. In mode 3 (a
     * swimmer, always with the pack's glass kept out) the whole way from the camera to the glass is sea: it is fogged by
     * the swimmer's curve over its full distance toward seaNow(), mixed the same way.
     */
    private static final String GLASS_MAIN = """

        uniform sampler2D BlockAtlas;
        uniform sampler2D LightMap;
        uniform float GlassBrightness;    // a multiplier on the vanilla-lit colour
        uniform float GlassBehind;        // blocks: glass farther than copy A's hit by more than this is behind it
        uniform float GlassFront;         // blocks: a live-depth hit nearer than the glass by more than this hides it
        uniform int GlassHidden;          // 1: the pack drew none of her glass this frame (ShaderFogHide): plain alpha

        in vec3 camPos;
        in vec2 texUv;
        in vec4 vertexColour;
        in vec2 lightUv;

        #ifdef DUAL_SOURCE
        out vec4 fragColor;     // index 0: the glass, weighed (GlassHidden: the glass, its alpha)
        out vec4 fragWeight;    // index 1: what is left of the fogged frame under it, per channel (GlassHidden: unused)
        #else
        out vec4 fragColor;     // the glass, its one weight in alpha
        #endif

        void main() {
            // The atlas first, while every fragment of the quad still runs (its mip level takes derivatives).
            vec4 tex = texture(BlockAtlas, texUv);
            vec2 f = gl_FragCoord.xy;
            float dist = length(camPos);
            float dA = depthAt(DepthOpaque, f);
            if (dA < 1.0 && dist > length(worldAt(dA, f)) + GlassBehind) {
                discard;
            }
            // (One look a pane) Over the pack's glass with her shell reaching above the water (mode 2), a pane with no sea
            // before it keeps the pack's own pixel: only what is behind it is fogged. Below, once that is known.
            bool kept = GlassHidden == 0 && Mode == 2;
            float a = tex.a * vertexColour.a;
            bool before = false;   // something of another's stands before this pane
            float dC = depthAt(DepthFull, f);
            if (dC < 1.0) {
                vec3 pC = worldAt(dC, f);
                float tC = length(pC);
                // Kept, a nearer pane of hers does not hide this one: the pack's reflections write depth over the clear part
                // of a pane too, and her floor's frame lines behind her roof went missing in the fogged part.
                if (tC < dist - GlassFront
                    && !(kept && tC >= HandGuard && inShipBox(0, pC, HullMin[0], HullMax[0], BOX_PAD))) {
                    // Before a texel of hers that covers what is behind it, a particle or another ship's pane is in the pack's
                    // own pixel, put back whole below. Before anything else of hers it hides it.
                    before = true;
                    if (!kept || tC < HandGuard || a < 0.95) {
                        discard;
                    }
                }
            }
            // Over the pack's glass, her shell's glass alone: the pack draws the rest, fogged by the fog pass already.
            // Kept, also what stands past her shell, as long as there is no sea before it.
            bool shellGlass = inShipBox(0, camPos, DryMin[0], DryMax[0], BOX_PAD);
            if (GlassHidden == 0 && !shellGlass && !kept) {
                discard;
            }
            if (a < 0.004) {
                discard;
            }
            vec3 lit = tex.rgb * vertexColour.rgb * textureLod(LightMap, lightUv, 0.0).rgb;
            vec3 g = min(lit * GlassBrightness, vec3(1.0));
            // Glass beyond her shell (an outer dome, a fin's window) is seen through the sea between: fogged by it as the
            // fog pass fogs a pixel (seaT and underT are both passes'), toward the same colour, mixed the same way. Her
            // shell's own glass has no sea in front of it (Tg = 1). With the camera over the plane (mode 2) the sea begins
            // where the ray goes down through it, so her glass above the water is not fogged. Mode 3, a swimmer
            // outside her: all of the way to the glass is sea, so it fogs over its whole distance by the swimmer's
            // curve, as the pack fogs what lies around her. (Her dry inside seen through the glass is fogged by the
            // pack as if it were sea too, a little more than it should be; that comes from the pack and is left as it
            // is.)
            vec3 dir = camPos / max(dist, 1.0e-6);
            vec3 Tg = vec3(1.0);
            if (Mode == 3) {
                Tg = transmittance(dist, SwimExtinction, SwimEnd);
            } else if (PlaneHeight >= 0.0) {
                Tg = underT(dist, dir, true);
            } else if (dir.y < -1.0e-6 && PlaneHeight / dir.y < dist
                && seaLength(PlaneHeight / dir.y, dist, dir) > 0.001) {  // else over the plane, or on her dry side: no sea
                Tg = seaT(0, PlaneHeight / dir.y, dist, dir);
            }
            if (any(lessThan(Tg, vec3(0.9999)))) {
                if (kept && (!shellGlass || before)) {
                    discard;
                }
                kept = false;
                vec3 sea = seaNow();
                if (LinearBlend != 0) {
                    g = linearToSrgb(srgbToLinear(g) * Tg + sea * (vec3(1.0) - Tg));
                } else {
                    g = g * Tg + linearToSrgb(sea) * (vec3(1.0) - Tg);
                }
            }
            if (GlassHidden != 0) {
                // The frame holds none of the pack's glass of hers: plain alpha blending, as vanilla draws glass.
                fragColor = vec4(g, a);
        #ifdef DUAL_SOURCE
                fragWeight = vec4(vec3(1.0 - a), 1.0);
        #endif
                return;
            }
            vec3 T = crossT(f);
            float whole = 0.0;
            if (kept) {
                if (all(greaterThanEqual(T, vec3(0.9999)))) {
                    discard;    // no fog on this pixel: it is the pack's as it stands
                }
                // An opaque texel (a frame line, a streak) covers what is behind it, so the pack's finished pixel is that
                // texel alone, in the pack's own light: put back as it is, whole, whatever the fog behind it. A part-clear
                // one (stained, tinted) holds the unfogged view behind it as well: it is laid over the fog by its alpha, in
                // vanilla's light, and never brighter than the pack's pixel can have it (that pixel over its alpha).
                vec3 own = texelFetch(SceneColour, ivec2(f), 0).rgb;
                whole = smoothstep(0.8, 0.95, a);
                g = mix(min(min(lit, vec3(1.0)), linearToSrgb(srgbToLinear(own) / a)), own, whole);
            }
        #ifdef DUAL_SOURCE
            vec3 w = a * mix(vec3(1.0) - T, vec3(1.0), whole);
            fragColor = vec4(g * w, 0.0);
            fragWeight = vec4(vec3(1.0) - w, 1.0);
        #else
            fragColor = vec4(g, a * mix(1.0 - dot(T, vec3(0.2126, 0.7152, 0.0722)), 1.0, whole));
        #endif
        }
        """;

    // (The fog colour) The measurement's grid, cells across and down: one sample of the pack's finished frame a cell.
    static final int MEASURE_WIDTH = 32;
    static final int MEASURE_HEIGHT = 18;
    static final int MEASURE_CELLS = MEASURE_WIDTH * MEASURE_HEIGHT;

    /** The grid's size for both of the measurement's programs, after the version line. */
    private static final String MEASURE_DEFINES = "#define MEASURE_WIDTH " + MEASURE_WIDTH + "\n#define MEASURE_HEIGHT "
        + MEASURE_HEIGHT + "\n\n";

    /**
     * The measurement's main(), after the shared chunk (for its depth and colour helpers), drawn into the grid's own
     * target, one fragment a cell: the pack's finished pixel at the cell's middle, linear, with a count of one, where
     * that pixel looks out to the open sea, else nothing. Open sea is no opaque hit within FarDistance in copy A (the
     * world, ships, mobs and the solid hand, no water) nor, where it can be read plainly, in the live depth (her glass
     * and the world's water faces, the surface seen from below, a translucent hand), and a view about level: not down
     * past DirYMin, not up past DirYMax, where the surface and its window are.
     */
    private static final String MEASURE_MAIN = """

        uniform float FarDistance;    // blocks: an opaque hit farther than this still counts as open sea
        uniform float DirYMin;        // the view's height kept: from slightly down
        uniform float DirYMax;        // to slightly up (above it: the surface, Snell's window)
        uniform int UseFull;          // 1: the live depth is tested too (read through a sampler object, plainly)

        out vec4 fragColor;

        bool openAt(float depth, vec2 f) {
            return depth >= 1.0 || length(worldAt(depth, f)) > FarDistance;
        }

        void main() {
            vec2 cell = floor(gl_FragCoord.xy);
            vec2 f = floor((cell + 0.5) * ScreenSize / vec2(MEASURE_WIDTH, MEASURE_HEIGHT)) + 0.5;
            float dA = depthAt(DepthOpaque, f);
            vec3 pA = worldAt(dA >= 1.0 ? 0.5 : dA, f);
            vec3 dir = pA / max(length(pA), 1.0e-6);
            bool open = openAt(dA, f) && dir.y >= DirYMin && dir.y <= DirYMax;
            if (open && UseFull != 0) {
                open = openAt(depthAt(DepthFull, f), f);
            }
            fragColor = open ? vec4(srgbToLinear(texelFetch(SceneColour, ivec2(f), 0).rgb), 1.0) : vec4(0.0);
        }
        """;

    /**
     * The grid averaged into one texel: the open cells' mean colour, linear, and in alpha how many there were (exact in
     * a half float up to 2048); nothing at all where there were none.
     */
    private static final String REDUCE_MAIN = """
        uniform sampler2D MeasureGrid;

        out vec4 fragColor;

        void main() {
            vec4 sum = vec4(0.0);
            for (int y = 0; y < MEASURE_HEIGHT; y++) {
                for (int x = 0; x < MEASURE_WIDTH; x++) {
                    sum += texelFetch(MeasureGrid, ivec2(x, y), 0);
                }
            }
            fragColor = sum.a > 0.5 ? vec4(sum.rgb / sum.a, sum.a) : vec4(0.0);
        }
        """;

    // The texture units, past GlStateManager's 0 to 11, each read and put back. They never meet the occluder's (12 to 18)
    // or VS2's per-pixel Voxy pass (13 to 15): those run inside LevelRenderer.renderLevel, this after it.
    /** SceneColour: the copy of the pack's finished colour. */
    private static final int UNIT_SCENE = 12;
    /** DepthOpaque: copy A. */
    private static final int UNIT_OPAQUE = 13;
    /** DepthWorldTr: copy B in a frame that took one (the camera over the plane), else copy A. */
    private static final int UNIT_WORLD_TRANSLUCENT = 14;
    /** DepthFull: the live main depth. */
    private static final int UNIT_FULL = 15;
    /** MeasureGrid: the measurement's grid in its second pass. */
    private static final int UNIT_MASK = 16;
    /** DepthVoxy: Voxy's own opaque depth in a frame that has it, else copy A. */
    private static final int UNIT_VOXY = 17;
    /** BlockAtlas: the glass pass's block atlas. */
    private static final int UNIT_ATLAS = 18;
    /** LightMap: the glass pass's vanilla lightmap. */
    private static final int UNIT_LIGHTMAP = 19;
    private static final int FIRST_UNIT = UNIT_SCENE;
    /** Units 12 to 19, saved and put back on every draw, the glass's two included whether it draws or not. */
    private static final int UNIT_COUNT = 8;

    // The glass's vertex attributes, bound to these locations before its program links.
    private static final int ATTRIBUTE_POSITION = 0;
    private static final int ATTRIBUTE_UV = 1;
    private static final int ATTRIBUTE_COLOUR = 2;
    private static final int ATTRIBUTE_LIGHT = 3;
    /** Glass farther than copy A's hit by more than this, in blocks, is behind her walls and not drawn. */
    private static final float GLASS_BEHIND = 0.05F;
    /** A live-depth hit nearer than the glass by more than this, in blocks (a pane in the hand), hides the glass. */
    private static final float GLASS_FRONT = 0.3F;
    /** The same test switched off: without sampler objects the live depth is read with whatever parameters it carries. */
    private static final float GLASS_FRONT_OFF = 1.0e9F;

    /** A live-depth hit nearer than this, in blocks (a translucent held item), is left as the pack drew it. */
    private static final float HAND_GUARD = 0.2F;
    /** The dither's amplitude: one step of an 8-bit channel. */
    private static final float DITHER = 1.0F / 255.0F;

    /**
     * One frame's numbers for the pass, worked out at the capture (where the layer's matrices are) and drawn once the
     * pack has finished: camera-relative world space, the camera at the origin. Owned by {@link ShaderFogOverlay}, one
     * instance, refilled every frame.
     */
    static final class Frame {
        /** inverse(projection * model-view) of the translucent layer, column-major. */
        final float[] invProjView = new float[16];
        /** Voxy's opaque depth texture this frame, 0 for none ({@link ShaderFogVoxy}); never drawn to, never kept. */
        int voxyDepthTexture;
        /** The inverse of the matrix Voxy drew it with, camera-relative too, its own near and far planes. */
        final float[] invVoxyProjView = new float[16];
        /** Its distant terrain stands in vanilla's own depth this frame, its water too: nothing of its own is read. */
        boolean voxyInDepth;
        /** How far out Voxy draws its distant terrain, in blocks; 0 when it draws none or that is not known. */
        float voxyReach;
        /** 1 dived, 2 her shell reaching above the water, 3 the swimmer ({@link #MODE_SWIMMER}: glass alone). */
        int mode;
        /** The water's plane less the camera's height, in blocks: under 0 in mode 2 with the camera over it; 1e9 for none. */
        float planeHeight;
        /** Copy B was taken this frame ({@link #SLOT_B}): bound for it, where copy A stands in otherwise. */
        boolean worldDepth;
        /** Per block of the plain sea, red, green, blue (modes 1 and 2): from the shader sub fog's start and end. */
        final float[] extinction = new float[3];
        /** Blocks of sea along a ray, nearest first, that stay clear (modes 1 and 2): shaderSubFogStart. */
        float fogStart;
        /** Blocks of the plain sea past those by which the view is fully the sea colour: the end less the start. */
        float fogLength;
        /**
         * (Modes 1 and 2) Her clarity sphere: its centre, camera-relative (the middle of her dry air), its radius in
         * blocks (0: no sphere, as in mode 3), the sea's strength at its centre and at its edge, as shares of the plain
         * sea's (1: the plain sea), and the blocks past its edge over which the sea is the plain sea again.
         */
        final float[] sphereCentre = new float[3 * MAX_SHIPS];
        final float[] sphereRadius = new float[MAX_SHIPS];
        final float[] sphereStrength = new float[2 * MAX_SHIPS];
        /**
         * (Mode 2 over the plane) Per ship: her own water's plane less the camera's height, in blocks, under 0. The first
         * is {@link #planeHeight}, which the glass and every other mode go by.
         */
        final float[] shipPlane = new float[MAX_SHIPS];
        final float[] sphereEase = {1.0F, 1.0F, 1.0F, 1.0F};
        /** (Modes 1 and 2, under the plane) 0 with her shell just under the water or over it, 1 well under it. */
        float dived;
        /**
         * (Modes 1 and 2) The world's edge: from the first of these, in blocks out along a ray (vanilla's cylinder),
         * the sea fades to wholly its colour by the second, the farthest anything is drawn, as vanilla's own fog does
         * at the render distance.
         */
        final float[] worldEdge = new float[2];
        /** The render distance in blocks, set in every mode: a section of the world nearer than this is drawn whole. */
        float waterReach;
        /** The camera's place in its own 16-block section, for which sections those are. */
        final float[] camInSection = new float[3];
        final float[] swimExtinction = new float[3];
        float swimEnd;
        /** The sea colour, linear: the pack's measured underwater colour at this depth, or the model's. */
        final float[] seaColour = new float[3];
        int shipCount;
        /** Per ship: camera-relative world to her blocks less her box's corner, column-major. */
        final float[] camToShip = new float[16 * MAX_SHIPS];
        /** Per ship, in that space: her dry air's cells grown by a block (the shell), and her whole block box. */
        final float[] dryMin = new float[3 * MAX_SHIPS];
        final float[] dryMax = new float[3 * MAX_SHIPS];
        final float[] hullMin = new float[3 * MAX_SHIPS];
        final float[] hullMax = new float[3 * MAX_SHIPS];
        boolean linearBlend;
        int debugView;
        /**
         * The glass redraw this frame (any mode, switched on, a mesh with faces, no debug view; in mode 3 it is drawn
         * only with the pack's glass kept out).
         */
        boolean glass;
        /**
         * The pack drew none of her glass this frame (her translucent call was skipped, {@link ShaderFogHide}): the
         * glass is blended by its alpha alone. Set at the draw, once the translucent pass is over.
         */
        boolean glassHidden;
        /** Her glass is to be drawn again but is not this frame (still being read, or too much of it): the pack's stays. */
        boolean glassWaiting;
        /** The glass mesh: its vertex data (position 0, limit its bytes), its version, and the vertices to draw. */
        ByteBuffer glassData;
        int glassVersion;
        int glassVertices;
        /**
         * The mesh's faces back to front from the camera: its index list (position 0, limit its ints, one a vertex),
         * the list's version, and the mesh version it was sorted for. Null, or sorted for another mesh version, and
         * the mesh is drawn in the order it was built.
         */
        IntBuffer glassOrder;
        int glassOrderVersion;
        int glassOrderFor;
        /** projection * model-view * shipToCam, column-major, composed in doubles: the mesh to clip space. */
        final float[] shipToClip = new float[16];
        /** The mesh (her blocks less its origin) to camera-relative world, column-major: camToShip's inverse there. */
        final float[] shipToCam = new float[16];
        /** A multiplier on the redrawn glass's vanilla-lit colour. */
        float glassBrightness;
        /**
         * The redrawn glass's sky light at most, 0 to 15: 15 in modes 1 and 2 (as is); mode 3 the world's at her; modes
         * 1 and 3 the hull light's level while it has her meshes lit by the sea.
         */
        float glassSkyMax = 15.0F;
        /** The block atlas's texture, and vanilla's lightmap's. */
        int atlasTexture;
        int lightTexture;
    }

    private static boolean ready = false;
    /** Sampler objects are OpenGL 3.3 (see ArmadaPocketGl): with none there is none to save, bind or put back. */
    private static boolean samplerObjects = false;
    /** The context's own version, major * 100 + minor, asked once at {@link #init}. */
    private static int contextVersion = 0;

    /**
     * Where one program keeps the uniforms the shared chunk ({@link #FOG_COMMON}) declares, and their upload: the fog's
     * program and the glass's each hold one, so both take exactly the same numbers. A uniform a program never reads is
     * dropped by its compiler; its location is then -1, which GL ignores.
     */
    private static final class Shared {
        private int sceneColour;
        private int depthOpaque;
        private int depthWorldTr;
        private int depthFull;
        private int depthVoxy;
        private int invVoxyProjView;
        private int voxyDepth;
        private int shipPlane;
        private int invProjView;
        private int screenSize;
        private int mode;
        private int planeHeight;
        private int extinction;
        private int fogStart;
        private int fogLength;
        private int sphereCentre;
        private int sphereRadius;
        private int sphereStrength;
        private int sphereEase;
        private int dived;
        private int worldEdge;
        private int waterReach;
        private int camInSection;
        private int swimExtinction;
        private int swimEnd;
        private int seaColour;
        private int shipCount;
        private int camToShip;
        private int dryMin;
        private int dryMax;
        private int hullMin;
        private int hullMax;
        private int handGuard;
        private int glassWaiting;
        private int linearBlend;
        private int dither;
        private int debugView;

        private void find(final int linked) {
            sceneColour = GL33C.glGetUniformLocation(linked, "SceneColour");
            depthOpaque = GL33C.glGetUniformLocation(linked, "DepthOpaque");
            depthWorldTr = GL33C.glGetUniformLocation(linked, "DepthWorldTr");
            depthFull = GL33C.glGetUniformLocation(linked, "DepthFull");
            depthVoxy = GL33C.glGetUniformLocation(linked, "DepthVoxy");
            invVoxyProjView = GL33C.glGetUniformLocation(linked, "InvVoxyProjView");
            voxyDepth = GL33C.glGetUniformLocation(linked, "VoxyDepth");
            shipPlane = GL33C.glGetUniformLocation(linked, "ShipPlane");
            invProjView = GL33C.glGetUniformLocation(linked, "InvProjView");
            screenSize = GL33C.glGetUniformLocation(linked, "ScreenSize");
            mode = GL33C.glGetUniformLocation(linked, "Mode");
            planeHeight = GL33C.glGetUniformLocation(linked, "PlaneHeight");
            extinction = GL33C.glGetUniformLocation(linked, "Extinction");
            fogStart = GL33C.glGetUniformLocation(linked, "FogStart");
            fogLength = GL33C.glGetUniformLocation(linked, "FogLength");
            sphereCentre = GL33C.glGetUniformLocation(linked, "SphereCentre");
            sphereRadius = GL33C.glGetUniformLocation(linked, "SphereRadius");
            sphereStrength = GL33C.glGetUniformLocation(linked, "SphereStrength");
            sphereEase = GL33C.glGetUniformLocation(linked, "SphereEase");
            dived = GL33C.glGetUniformLocation(linked, "Dived");
            worldEdge = GL33C.glGetUniformLocation(linked, "WorldEdge");
            waterReach = GL33C.glGetUniformLocation(linked, "WaterReach");
            camInSection = GL33C.glGetUniformLocation(linked, "CamInSection");
            swimExtinction = GL33C.glGetUniformLocation(linked, "SwimExtinction");
            swimEnd = GL33C.glGetUniformLocation(linked, "SwimEnd");
            seaColour = GL33C.glGetUniformLocation(linked, "SeaColour");
            shipCount = GL33C.glGetUniformLocation(linked, "ShipCount");
            // An array's first element answers to its plain name.
            camToShip = GL33C.glGetUniformLocation(linked, "CamToShip");
            dryMin = GL33C.glGetUniformLocation(linked, "DryMin");
            dryMax = GL33C.glGetUniformLocation(linked, "DryMax");
            hullMin = GL33C.glGetUniformLocation(linked, "HullMin");
            hullMax = GL33C.glGetUniformLocation(linked, "HullMax");
            handGuard = GL33C.glGetUniformLocation(linked, "HandGuard");
            glassWaiting = GL33C.glGetUniformLocation(linked, "GlassWaiting");
            linearBlend = GL33C.glGetUniformLocation(linked, "LinearBlend");
            dither = GL33C.glGetUniformLocation(linked, "Dither");
            debugView = GL33C.glGetUniformLocation(linked, "DebugView");
        }

        /** This frame's numbers into the program in use, which must be this one's. */
        private void upload(final Frame frame, final int width, final int height) {
            GL33C.glUniform1i(sceneColour, UNIT_SCENE);
            GL33C.glUniform1i(depthOpaque, UNIT_OPAQUE);
            GL33C.glUniform1i(depthWorldTr, UNIT_WORLD_TRANSLUCENT);
            GL33C.glUniform1i(depthFull, UNIT_FULL);
            GL33C.glUniform1i(depthVoxy, UNIT_VOXY);
            GL33C.glUniformMatrix4fv(invVoxyProjView, false, frame.invVoxyProjView);
            GL33C.glUniform1i(voxyDepth, voxyRead(frame) ? 1 : frame.voxyInDepth ? 2 : 0);
            GL33C.glUniformMatrix4fv(invProjView, false, frame.invProjView);
            GL33C.glUniform2f(screenSize, width, height);
            GL33C.glUniform1i(mode, frame.mode);
            GL33C.glUniform1f(planeHeight, frame.planeHeight);
            GL33C.glUniform3f(extinction, frame.extinction[0], frame.extinction[1], frame.extinction[2]);
            GL33C.glUniform1f(fogStart, frame.fogStart);
            GL33C.glUniform1f(fogLength, frame.fogLength);
            GL33C.glUniform3fv(sphereCentre, frame.sphereCentre);
            GL33C.glUniform1fv(sphereRadius, frame.sphereRadius);
            GL33C.glUniform2fv(sphereStrength, frame.sphereStrength);
            GL33C.glUniform1fv(sphereEase, frame.sphereEase);
            GL33C.glUniform1fv(shipPlane, frame.shipPlane);
            GL33C.glUniform1f(dived, frame.dived);
            GL33C.glUniform2f(worldEdge, frame.worldEdge[0], frame.worldEdge[1]);
            GL33C.glUniform1f(waterReach, frame.waterReach);
            GL33C.glUniform3f(camInSection, frame.camInSection[0], frame.camInSection[1], frame.camInSection[2]);
            GL33C.glUniform3f(swimExtinction, frame.swimExtinction[0], frame.swimExtinction[1],
                frame.swimExtinction[2]);
            GL33C.glUniform1f(swimEnd, frame.swimEnd);
            GL33C.glUniform3f(seaColour, frame.seaColour[0], frame.seaColour[1], frame.seaColour[2]);
            GL33C.glUniform1i(shipCount, frame.shipCount);
            GL33C.glUniformMatrix4fv(camToShip, false, frame.camToShip);
            GL33C.glUniform3fv(dryMin, frame.dryMin);
            GL33C.glUniform3fv(dryMax, frame.dryMax);
            GL33C.glUniform3fv(hullMin, frame.hullMin);
            GL33C.glUniform3fv(hullMax, frame.hullMax);
            // Without sampler objects the live depth is read with whatever parameters it carries: not for the guard.
            GL33C.glUniform1f(handGuard, samplerObjects ? HAND_GUARD : 0.0F);
            GL33C.glUniform1i(glassWaiting, frame.glassWaiting ? 1 : 0);
            GL33C.glUniform1i(linearBlend, frame.linearBlend ? 1 : 0);
            GL33C.glUniform1f(dither, DITHER);
            GL33C.glUniform1i(debugView, frame.debugView);
        }
    }

    private static int program;
    private static final Shared FOG = new Shared();
    /** A vertex array with nothing in it: core profile will not draw without one bound. */
    private static int vao;

    // The glass pass: its program (compiled the first time the glass draws), the shared chunk's uniforms in it and its
    // own, whether it blends per channel (dual source), its atlas sampler, and the mesh's vertex array and buffer with
    // the mesh version last uploaded into it; its element buffer (the faces' order, back to front, part of that vertex
    // array's own state) with the order's version last uploaded into it; and whether the last glass draw went back to
    // front.
    private static boolean glassReady = false;
    private static int glassProgram;
    private static final Shared GLASS = new Shared();
    private static int uBlockAtlas;
    private static int uLightMap;
    private static int uShipToClip;
    private static int uShipToCam;
    private static int uGlassBrightness;
    private static int uGlassBehind;
    private static int uGlassFront;
    private static int uGlassHidden;
    private static int uGlassSkyMax;
    private static boolean glassDualSource = false;
    /** Where dual-source blending came from (core OpenGL 3.3, or the extension); null when it is not used. */
    private static String glassDualPath = null;
    /** Why the glass blends by one weight (no way to dual source, or the program's error); null when it does not. */
    private static String glassDualFailure = null;
    /** The status line's cut of that reason, in characters. */
    private static final int GLASS_REASON_CHARS = 160;
    /** NEAREST_MIPMAP_LINEAR down, NEAREST up, clamped: vanilla's filtering of the block atlas. 0 without samplers. */
    private static int samplerAtlas;
    private static int glassVao;
    private static int glassBuffer;
    private static int glassUploadedVersion = Integer.MIN_VALUE;
    private static int glassIndexBuffer;
    private static int glassUploadedOrder = Integer.MIN_VALUE;
    private static boolean glassSorted = false;
    // The glass part's outcome in the last draw, taken by ShaderFogOverlay: an error the fog's part raised that the
    // glass's check took off the queue first, the glass's own first error, and a throwable it raised.
    private static int errorBeforeGlass = 0;
    private static int glassError = 0;
    private static Throwable glassFailure = null;
    // NEAREST, clamped, no depth compare (every depth and the colour copy: the live depth is then read the same
    // whatever parameters Iris or vanilla left on it), and LINEAR, clamped (the sea's mask, to come). 0 without
    // sampler objects.
    private static int samplerNearest;
    private static int samplerLinear;

    // The depth copies, one texture and framebuffer a slot, each sized and formatted like the live depth.
    private static final int[] DEPTH_TEXTURE = new int[SLOTS];
    private static final int[] DEPTH_FRAMEBUFFER = new int[SLOTS];
    private static final int[] DEPTH_WIDTH = new int[SLOTS];
    private static final int[] DEPTH_HEIGHT = new int[SLOTS];
    private static final int[] DEPTH_FORMAT = new int[SLOTS];
    // The colour copy, in the main colour's own format, in a framebuffer of its own.
    private static int colourTexture;
    private static int colourFramebuffer;
    private static int colourWidth;
    private static int colourHeight;
    private static int colourFormat;
    // The target: a framebuffer holding the main colour texture alone, no depth (the live depth is sampled, so it must
    // not be attached), rebuilt when that texture or its size changes.
    private static int targetFramebuffer;
    private static int targetTexture;
    private static int targetWidth;
    private static int targetHeight;

    // (The fog colour) The measurement: its two programs (made the first time it measures) and their uniforms, the
    // grid's RGBA16F target and the one texel's, each in a framebuffer of its own, the pixel pack buffer the texel is
    // read back into, and the readback in flight (its fence, 0 for none, and how often it has been asked after).
    /**
     * The view's height a sample is kept between: from slightly down to slightly up, about evenly about the horizon
     * (about 9 degrees down to 6 up), so a pack whose water darkens looking down is measured at its level colour, not
     * skewed dark (a level view still keeps three or four rows of the grid, a hundred samples or so).
     */
    private static final float MEASURE_DIR_Y_MIN = -0.15F;
    private static final float MEASURE_DIR_Y_MAX = 0.1F;
    /** A readback whose fence has not signalled after this many polls (one a frame) is given up. */
    private static final int MEASURE_GIVE_UP_POLLS = 8;
    /** The texel read back: red, green, blue and the count, four floats. */
    private static final int MEASURE_BYTES = 16;
    /** {@link #pollMeasurement}: nothing has come back yet (or nothing is in flight). */
    static final int MEASURE_WAITING = 0;
    /** {@link #pollMeasurement}: the readback came back, into its array. */
    static final int MEASURE_READY = 1;
    /** {@link #pollMeasurement}: the readback was given up (its fence never signalled in time, or failed). */
    static final int MEASURE_LOST = 2;
    private static boolean measureReady = false;
    private static int measureProgram;
    private static int uMeasureScene;
    private static int uMeasureOpaque;
    private static int uMeasureFull;
    private static int uMeasureInvProjView;
    private static int uMeasureScreenSize;
    private static int uMeasureFar;
    private static int uMeasureDirYMin;
    private static int uMeasureDirYMax;
    private static int uMeasureUseFull;
    private static int reduceProgram;
    private static int uReduceGrid;
    private static int measureGridTexture;
    private static int measureGridFramebuffer;
    private static int measureOneTexture;
    private static int measureOneFramebuffer;
    private static int measureBuffer;
    private static long measureFence = 0L;
    private static int measurePolls = 0;

    // region program

    /** Compile the program, once. Throws if it does not compile or link, and leaves nothing half made behind. */
    private static void init() {
        if (ready) {
            return;
        }
        final GLCapabilities capabilities = GL.getCapabilities();
        contextVersion = queryContextVersion();
        // 3.3 by the context's own answer (LWJGL's OpenGL33 flag is false on Minecraft's context), and the entry points
        // there: a driver that left them out is a driver without sampler objects.
        samplerObjects = (contextVersion >= 303 || capabilities.OpenGL33 || capabilities.GL_ARB_sampler_objects)
            && capabilities.glGenSamplers != 0L && capabilities.glBindSampler != 0L
            && capabilities.glSamplerParameteri != 0L;
        final int linked = link(FULLSCREEN_VERTEX, GLSL_VERSION + FOG_COMMON + FOG_MAIN, OUTPUT_ONE);
        program = linked;
        FOG.find(linked);
        vao = GL33C.glGenVertexArrays();
        if (samplerObjects) {
            samplerNearest = sampler(GL33C.GL_NEAREST);
            samplerLinear = sampler(GL33C.GL_LINEAR);
        }
        ready = true;
    }

    private static int sampler(final int filter) {
        final int made = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(made, GL33C.GL_TEXTURE_MIN_FILTER, filter);
        GL33C.glSamplerParameteri(made, GL33C.GL_TEXTURE_MAG_FILTER, filter);
        GL33C.glSamplerParameteri(made, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(made, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(made, GL33C.GL_TEXTURE_COMPARE_MODE, GL33C.GL_NONE);
        return made;
    }

    /**
     * The context's version, major * 100 + minor, by its own answer: GL_MAJOR_VERSION and GL_MINOR_VERSION (OpenGL
     * 3.0 and up, which every context Minecraft runs on is). LWJGL's OpenGL33 flag is no answer to this: it also asks
     * for 3.3's compatibility-only entry points unless its capabilities were made forward compatible, which
     * Minecraft's are not, and a core context leaves those out. Should the query not be there (an older context, which
     * raises GL_INVALID_ENUM for it, taken off the queue here), the version string's first two numbers.
     */
    private static int queryContextVersion() {
        final int major = GL33C.glGetInteger(GL33C.GL_MAJOR_VERSION);
        final int minor = GL33C.glGetInteger(GL33C.GL_MINOR_VERSION);
        if (major > 0) {
            return major * 100 + Math.max(0, Math.min(99, minor));
        }
        HullFogGl.drainErrors();
        final String text = GL33C.glGetString(GL33C.GL_VERSION);
        if (text == null) {
            return 0;
        }
        int parsedMajor = 0;
        int parsedMinor = 0;
        int part = 0;
        for (int i = 0; i < text.length() && part < 2; i++) {
            final char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                if (part == 0) {
                    parsedMajor = Math.min(99, parsedMajor * 10 + (c - '0'));
                } else {
                    parsedMinor = Math.min(99, parsedMinor * 10 + (c - '0'));
                }
            } else if (c == '.') {
                part++;
            } else {
                break;
            }
        }
        return parsedMajor * 100 + parsedMinor;
    }

    /**
     * The glass's program, once: per-channel blending (dual source) where the context has it and it links, else one
     * weight in alpha; the atlas sampler; the mesh's vertex array and buffer. Dual source is core in OpenGL 3.3, which
     * is decided by the context's own version ({@link #queryContextVersion}), never by LWJGL's OpenGL33 flag: on a 3.3
     * context GLSL 1.50 takes the second output bound with glBindFragDataLocationIndexed as it is, no extension asked
     * for. On an older context it comes with GL_ARB_blend_func_extended, and GLSL 1.50 then has to ask for that
     * extension; that variant is kept only when it compiles and links (NVIDIA, for one, refuses the #extension line in a
     * core context: "extension ARB_blend_func_extended not supported"). Else one weight. Which one it came to is logged
     * once. Throws if no variant compiles and links; what was made is then left for {@link #releaseGlass} (the glass
     * stays off after a failure). The pack's glass kept out, the program blends by plain alpha whichever variant it is.
     */
    private static void initGlass() {
        if (glassReady) {
            return;
        }
        final GLCapabilities capabilities = GL.getCapabilities();
        int linked = 0;
        boolean dual = false;
        String path = null;
        RuntimeException dualFailure = null;
        final String version = (contextVersion / 100) + "." + (contextVersion % 100);
        // Why it fell back, kept for the log line and /vs sub-status: the look alone would never tell.
        String dualReason = "the context is OpenGL " + version + " and has no GL_ARB_blend_func_extended";
        final boolean core = contextVersion >= 303 && capabilities.glBindFragDataLocationIndexed != 0L;
        final boolean extension = !core && capabilities.GL_ARB_blend_func_extended;
        if (core || extension) {
            try {
                linked = link(GLASS_VERTEX, GLSL_VERSION
                        + (core ? "" : "#extension GL_ARB_blend_func_extended : require\n")
                        + "#define DUAL_SOURCE\n\n" + FOG_COMMON + GLASS_MAIN,
                    core ? OUTPUT_DUAL_SOURCE : OUTPUT_DUAL_SOURCE_ARB);
                dual = true;
                path = core ? "core OpenGL 3.3, the context is " + version
                    : "GL_ARB_blend_func_extended on OpenGL " + version;
            } catch (final RuntimeException e) {
                dualFailure = e;
                dualReason = (core ? "on OpenGL " + version + ", " : "with GL_ARB_blend_func_extended on OpenGL "
                    + version + ", ") + (e.getMessage() != null ? e.getMessage().trim() : e.getClass().getSimpleName());
            }
        } else if (contextVersion >= 303) {
            dualReason = "the context is OpenGL " + version + " but its glBindFragDataLocationIndexed is missing";
        }
        if (!dual) {
            try {
                linked = link(GLASS_VERTEX, GLSL_VERSION + FOG_COMMON + GLASS_MAIN, OUTPUT_ONE);
            } catch (final RuntimeException e) {
                if (dualFailure != null) {
                    e.addSuppressed(dualFailure);
                }
                throw e;
            }
        }
        glassProgram = linked;
        glassDualSource = dual;
        glassDualPath = dual ? path : null;
        glassDualFailure = dual ? null : dualReason;
        if (dual) {
            LOGGER.info("Shader fog glass: per-channel blending over the pack's glass, by dual source through " + path);
        } else {
            LOGGER.info("Shader fog glass: single-weight blending over the pack's glass (dual source: " + dualReason
                + "). With the pack's glass kept out it blends by plain alpha, which this does not touch.");
        }
        GLASS.find(linked);
        uBlockAtlas = GL33C.glGetUniformLocation(linked, "BlockAtlas");
        uLightMap = GL33C.glGetUniformLocation(linked, "LightMap");
        uShipToClip = GL33C.glGetUniformLocation(linked, "ShipToClip");
        uShipToCam = GL33C.glGetUniformLocation(linked, "ShipToCam");
        uGlassBrightness = GL33C.glGetUniformLocation(linked, "GlassBrightness");
        uGlassBehind = GL33C.glGetUniformLocation(linked, "GlassBehind");
        uGlassFront = GL33C.glGetUniformLocation(linked, "GlassFront");
        uGlassHidden = GL33C.glGetUniformLocation(linked, "GlassHidden");
        uGlassSkyMax = GL33C.glGetUniformLocation(linked, "GlassSkyMax");
        if (samplerObjects) {
            samplerAtlas = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(samplerAtlas, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_NEAREST_MIPMAP_LINEAR);
            GL33C.glSamplerParameteri(samplerAtlas, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_NEAREST);
            GL33C.glSamplerParameteri(samplerAtlas, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(samplerAtlas, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(samplerAtlas, GL33C.GL_TEXTURE_COMPARE_MODE, GL33C.GL_NONE);
        }
        glassReady = true;
    }

    // What a program's fragment shader writes: one colour (fragColor), or the glass's two for dual-source blending,
    // bound through core OpenGL 3.3 or through the extension's entry point (one and the same function where both are).
    private static final int OUTPUT_ONE = 0;
    private static final int OUTPUT_DUAL_SOURCE = 1;
    private static final int OUTPUT_DUAL_SOURCE_ARB = 2;

    private static int link(final String vertexSource, final String fragmentSource, final int outputs) {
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
        // GLSL 1.50 has no layout(location = ...) nor layout(index = ...): the outputs, and the glass's vertex
        // attributes, are fixed here, before linking. Names a shader does not have are ignored.
        if (outputs == OUTPUT_DUAL_SOURCE) {
            GL33C.glBindFragDataLocationIndexed(linked, 0, 0, "fragColor");
            GL33C.glBindFragDataLocationIndexed(linked, 0, 1, "fragWeight");
        } else if (outputs == OUTPUT_DUAL_SOURCE_ARB) {
            ARBBlendFuncExtended.glBindFragDataLocationIndexed(linked, 0, 0, "fragColor");
            ARBBlendFuncExtended.glBindFragDataLocationIndexed(linked, 0, 1, "fragWeight");
        } else {
            GL33C.glBindFragDataLocation(linked, 0, "fragColor");
        }
        GL33C.glBindAttribLocation(linked, ATTRIBUTE_POSITION, "Position");
        GL33C.glBindAttribLocation(linked, ATTRIBUTE_UV, "UV0");
        GL33C.glBindAttribLocation(linked, ATTRIBUTE_COLOUR, "Color");
        GL33C.glBindAttribLocation(linked, ATTRIBUTE_LIGHT, "UV2");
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

    // region GL state: read everything a step changes, put it back exactly

    // The capture's: it blits depth and binds textures on copy A's unit, nothing else.
    private static int capturedDrawFramebuffer;
    private static int capturedReadFramebuffer;
    private static int capturedActiveTexture;
    private static int capturedTexture;
    private static final int[] CAPTURED_VIEWPORT = new int[4];
    private static final int[] CAPTURED_COLOR_MASK = new int[4];
    private static boolean capturedDepthMask;
    private static boolean capturedScissorTest;

    private static void saveCapture() {
        capturedDrawFramebuffer = GL33C.glGetInteger(GL33C.GL_DRAW_FRAMEBUFFER_BINDING);
        capturedReadFramebuffer = GL33C.glGetInteger(GL33C.GL_READ_FRAMEBUFFER_BINDING);
        GL33C.glGetIntegerv(GL33C.GL_VIEWPORT, CAPTURED_VIEWPORT);
        capturedScissorTest = GL33C.glIsEnabled(GL33C.GL_SCISSOR_TEST);
        GL33C.glGetIntegerv(GL33C.GL_COLOR_WRITEMASK, CAPTURED_COLOR_MASK);
        capturedDepthMask = GL33C.glGetBoolean(GL33C.GL_DEPTH_WRITEMASK);
        // The texture binding is per unit and can only be read off the active one.
        capturedActiveTexture = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT_OPAQUE);
        capturedTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
        GL33C.glActiveTexture(capturedActiveTexture);
    }

    /** The framebuffers and the viewport go back last. */
    private static void restoreCapture() {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT_OPAQUE);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, capturedTexture);
        GL33C.glActiveTexture(capturedActiveTexture);
        GL33C.glColorMask(CAPTURED_COLOR_MASK[0] != 0, CAPTURED_COLOR_MASK[1] != 0, CAPTURED_COLOR_MASK[2] != 0,
            CAPTURED_COLOR_MASK[3] != 0);
        GL33C.glDepthMask(capturedDepthMask);
        setEnabled(GL33C.GL_SCISSOR_TEST, capturedScissorTest);
        GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, capturedDrawFramebuffer);
        GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, capturedReadFramebuffer);
        GL33C.glViewport(CAPTURED_VIEWPORT[0], CAPTURED_VIEWPORT[1], CAPTURED_VIEWPORT[2], CAPTURED_VIEWPORT[3]);
    }

    // The draw's.
    private static int savedDrawFramebuffer;
    private static int savedReadFramebuffer;
    private static int savedProgram;
    private static int savedVao;
    private static int savedActiveTexture;
    private static final int[] SAVED_TEXTURES = new int[UNIT_COUNT];
    private static final int[] SAVED_SAMPLERS = new int[UNIT_COUNT];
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
    // (The glass) Which faces are culled and which way round is the front, and the array buffer, which is not part of
    // a vertex array's state: the glass's upload binds it. The element buffer binding is a vertex array's own state:
    // the glass binds its element buffer only while its own vertex array is bound, so the vertex array put back
    // (savedVao) brings back its own element buffer with it, and none is saved apart.
    private static int savedCullMode;
    private static int savedFrontFace;
    private static int savedArrayBuffer;
    private static boolean savedStencilTest;
    private static boolean savedScissorTest;

    private static void saveDraw() {
        savedDrawFramebuffer = GL33C.glGetInteger(GL33C.GL_DRAW_FRAMEBUFFER_BINDING);
        savedReadFramebuffer = GL33C.glGetInteger(GL33C.GL_READ_FRAMEBUFFER_BINDING);
        savedProgram = GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM);
        savedVao = GL33C.glGetInteger(GL33C.GL_VERTEX_ARRAY_BINDING);
        savedArrayBuffer = GL33C.glGetInteger(GL33C.GL_ARRAY_BUFFER_BINDING);
        savedCullMode = GL33C.glGetInteger(GL33C.GL_CULL_FACE_MODE);
        savedFrontFace = GL33C.glGetInteger(GL33C.GL_FRONT_FACE);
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
        for (int i = 0; i < UNIT_COUNT; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            SAVED_TEXTURES[i] = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
            SAVED_SAMPLERS[i] = samplerObjects ? GL33C.glGetInteger(GL33C.GL_SAMPLER_BINDING) : 0;
        }
        GL33C.glActiveTexture(savedActiveTexture);
    }

    /** The framebuffers and the viewport go back last, once nothing else can draw. */
    private static void restoreDraw() {
        for (int i = 0; i < UNIT_COUNT; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, SAVED_TEXTURES[i]);
            if (samplerObjects) {
                GL33C.glBindSampler(FIRST_UNIT + i, SAVED_SAMPLERS[i]);
            }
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
        GL33C.glCullFace(savedCullMode);
        GL33C.glFrontFace(savedFrontFace);
        setEnabled(GL33C.GL_STENCIL_TEST, savedStencilTest);
        setEnabled(GL33C.GL_SCISSOR_TEST, savedScissorTest);
        GL33C.glUseProgram(savedProgram);
        GL33C.glBindVertexArray(savedVao);
        GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER, savedArrayBuffer);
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

    // endregion

    // region scratch

    /**
     * A depth copy's texture, sized and formatted like the live depth (a depth blit needs both formats identical), in a
     * depth-only framebuffer; rebuilt when either changes. Inside the capture's bracket: it binds textures on copy A's
     * unit, and framebuffers.
     */
    private static void ensureDepthScratch(final int slot, final int liveDepthTexture, final int width,
        final int height) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT_OPAQUE);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, liveDepthTexture);
        final int depthFormat =
            GL33C.glGetTexLevelParameteri(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_TEXTURE_INTERNAL_FORMAT);
        if (DEPTH_FRAMEBUFFER[slot] != 0 && width == DEPTH_WIDTH[slot] && height == DEPTH_HEIGHT[slot]
            && depthFormat == DEPTH_FORMAT[slot]) {
            return;
        }
        releaseDepth(slot);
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
            DEPTH_TEXTURE[slot] = GL33C.glGenTextures();
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, DEPTH_TEXTURE[slot]);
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
        DEPTH_FRAMEBUFFER[slot] = GL33C.glGenFramebuffers();
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, DEPTH_FRAMEBUFFER[slot]);
        GL33C.glDrawBuffer(GL33C.GL_NONE);
        GL33C.glReadBuffer(GL33C.GL_NONE);
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, attachment, GL33C.GL_TEXTURE_2D, DEPTH_TEXTURE[slot], 0);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("its depth copy's framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ")");
        }
        DEPTH_WIDTH[slot] = width;
        DEPTH_HEIGHT[slot] = height;
        DEPTH_FORMAT[slot] = depthFormat;
    }

    /** Delete a depth copy's texture and framebuffer. Neither is bound outside a bracket. */
    private static void releaseDepth(final int slot) {
        if (DEPTH_FRAMEBUFFER[slot] != 0) {
            GL33C.glDeleteFramebuffers(DEPTH_FRAMEBUFFER[slot]);
            DEPTH_FRAMEBUFFER[slot] = 0;
        }
        if (DEPTH_TEXTURE[slot] != 0) {
            GL33C.glDeleteTextures(DEPTH_TEXTURE[slot]);
            DEPTH_TEXTURE[slot] = 0;
        }
        DEPTH_WIDTH[slot] = 0;
        DEPTH_HEIGHT[slot] = 0;
        DEPTH_FORMAT[slot] = 0;
    }

    /**
     * The colour copy's texture, in the main colour's own internal format (RGBA8 in practice), NEAREST and clamped, in a
     * framebuffer of its own; rebuilt when the format or the size changes. Inside the draw's bracket: it binds textures
     * on the scene colour's unit, and framebuffers.
     */
    private static void ensureColourScratch(final int liveColourTexture, final int width, final int height) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT_SCENE);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, liveColourTexture);
        final int format = GL33C.glGetTexLevelParameteri(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_TEXTURE_INTERNAL_FORMAT);
        if (colourFramebuffer != 0 && width == colourWidth && height == colourHeight && format == colourFormat) {
            return;
        }
        releaseColour();
        final int previousUnpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            colourTexture = GL33C.glGenTextures();
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, colourTexture);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_NEAREST);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_NEAREST);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, format, width, height, 0, GL33C.GL_RGBA,
                GL33C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
        }
        colourFramebuffer = GL33C.glGenFramebuffers();
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, colourFramebuffer);
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D,
            colourTexture, 0);
        GL33C.glDrawBuffer(GL33C.GL_COLOR_ATTACHMENT0);
        GL33C.glReadBuffer(GL33C.GL_NONE);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("its colour copy's framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ", format 0x" + Integer.toHexString(format) + ")");
        }
        colourWidth = width;
        colourHeight = height;
        colourFormat = format;
    }

    /** Delete the colour copy's texture and framebuffer. Neither is bound outside a bracket. */
    private static void releaseColour() {
        if (colourFramebuffer != 0) {
            GL33C.glDeleteFramebuffers(colourFramebuffer);
            colourFramebuffer = 0;
        }
        if (colourTexture != 0) {
            GL33C.glDeleteTextures(colourTexture);
            colourTexture = 0;
        }
        colourWidth = 0;
        colourHeight = 0;
        colourFormat = 0;
    }

    /**
     * The target framebuffer: the main colour texture as its only attachment (colour attachment 0, drawn to, nothing
     * read), no depth. Its completeness is checked when the texture or the size changes; the texture is attached on
     * every call all the same, which costs nothing, and taken off again after the draw ({@link #draw}), so between draws
     * the target holds nothing: a main target deleted or rebuilt meanwhile, at the same size under a reused texture name
     * or not, is never kept alive in it. Inside the draw's bracket: it binds framebuffers.
     */
    private static void ensureTarget(final int liveColourTexture, final int width, final int height) {
        final boolean changed = targetFramebuffer == 0 || liveColourTexture != targetTexture || width != targetWidth
            || height != targetHeight;
        if (targetFramebuffer == 0) {
            targetFramebuffer = GL33C.glGenFramebuffers();
        }
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, targetFramebuffer);
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D,
            liveColourTexture, 0);
        if (!changed) {
            return;
        }
        GL33C.glDrawBuffer(GL33C.GL_COLOR_ATTACHMENT0);
        GL33C.glReadBuffer(GL33C.GL_NONE);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            targetTexture = 0;
            GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D, 0, 0);
            throw new IllegalStateException("its target framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ")");
        }
        targetTexture = liveColourTexture;
        targetWidth = width;
        targetHeight = height;
    }

    // endregion

    // region the passes

    /**
     * Copy the live depth into a slot ({@link #SLOT_A}: right before the world's translucent layer; {@link #SLOT_B}: right
     * after it), by a blit from
     * the live framebuffer by its id, whatever framebuffer is bound. A blit honours the scissor box, and the write masks
     * are opened for it, as HullFogGl's copy does. Every piece of GL state it changes is put back, also when it throws.
     */
    static void captureDepth(final int slot, final int liveFramebuffer, final int liveDepthTexture, final int width,
        final int height) {
        saveCapture();
        try {
            ensureDepthScratch(slot, liveDepthTexture, width, height);
            GL33C.glViewport(0, 0, width, height);
            GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            GL33C.glColorMask(true, true, true, true);
            GL33C.glDepthMask(true);
            GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
            GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, DEPTH_FRAMEBUFFER[slot]);
            GL33C.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL33C.GL_DEPTH_BUFFER_BIT,
                GL33C.GL_NEAREST);
        } finally {
            restoreCapture();
        }
    }

    /**
     * The fog, over the live colour: copy the pack's finished frame, then one full-screen triangle into the target
     * framebuffer (the main colour texture alone) that writes the fogged colour, red, green and blue, with no blending,
     * no depth test and no depth write. {@code liveFramebuffer}, {@code liveColourTexture} and {@code liveDepthTexture}
     * are the main target's; {@code frame} this frame's numbers. Copy A must have been taken this frame. Every piece of
     * GL state it changes is put back, also when it throws.
     *
     * <p>Then, with {@code frame.glass}, the glass ({@link #drawGlass}) into the same target. Its failure is kept apart
     * ({@link #takeGlassFailure}, {@link #takeGlassError}): it turns the glass off, not the fog. With
     * {@code checkGlassErrors} the GL error queue is read right before the glass (the fog's own first error, if any, kept
     * for {@link #takeErrorBeforeGlass}) and right after it.
     *
     * <p>Mode 3 ({@link #MODE_SWIMMER}) draws no fog and copies no colour: the pack fogs a swimmer's view itself. Only her
     * glass is drawn, and only while the pack drew none of it ({@code frame.glassHidden}); otherwise her glass is left
     * to the pack and nothing is drawn at all, the glass's program made all the same (so a glass that can not compile
     * turns off before the pack is ever kept from drawing hers).
     */
    static void draw(final int liveFramebuffer, final int liveColourTexture, final int liveDepthTexture,
        final int width, final int height, final Frame frame, final boolean checkGlassErrors) {
        errorBeforeGlass = 0;
        glassError = 0;
        glassFailure = null;
        init();
        final int copyA = DEPTH_TEXTURE[SLOT_A];
        if (copyA == 0) {
            throw new IllegalStateException("there is no depth copy to draw from");
        }
        final boolean fog = frame.mode != MODE_SWIMMER;
        if (!fog && !(frame.glass && frame.glassHidden)) {
            if (frame.glass) {
                if (checkGlassErrors) {
                    errorBeforeGlass = GL33C.glGetError();
                    HullFogGl.drainErrors();
                }
                try {
                    initGlass();
                } catch (final Throwable t) {
                    glassFailure = t;
                }
                if (checkGlassErrors) {
                    glassError = GL33C.glGetError();
                    if (glassError != GL33C.GL_NO_ERROR) {
                        HullFogGl.drainErrors();
                    }
                }
            }
            return;
        }
        saveDraw();
        try {
            if (fog) {
                ensureColourScratch(liveColourTexture, width, height);
            }
            ensureTarget(liveColourTexture, width, height);
            GL33C.glViewport(0, 0, width, height);
            GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            if (fog) {
                // 1. The pack's finished frame, copied: never sampled from the texture being drawn. The live
                //    framebuffer's read buffer is set for the blit only if it has to be, and put back while it is still
                //    the one read.
                GL33C.glColorMask(true, true, true, true);
                GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, liveFramebuffer);
                final int previousReadBuffer = GL33C.glGetInteger(GL33C.GL_READ_BUFFER);
                if (previousReadBuffer != GL33C.GL_COLOR_ATTACHMENT0) {
                    GL33C.glReadBuffer(GL33C.GL_COLOR_ATTACHMENT0);
                }
                GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, colourFramebuffer);
                GL33C.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL33C.GL_COLOR_BUFFER_BIT,
                    GL33C.GL_NEAREST);
                if (previousReadBuffer != GL33C.GL_COLOR_ATTACHMENT0) {
                    GL33C.glReadBuffer(previousReadBuffer);
                }
            }
            // 2. The fog into the target: no depth test (which also means no depth write), depth mask off all the same,
            //    alpha left as it is, no blending (the shader mixes from the copy itself). In mode 3 the same state for
            //    the glass alone, and no fog.
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, targetFramebuffer);
            GL33C.glDisable(GL33C.GL_DEPTH_TEST);
            GL33C.glDepthMask(false);
            GL33C.glColorMask(true, true, true, false);
            GL33C.glDisable(GL33C.GL_CULL_FACE);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_BLEND);
            // Mode 3 makes no colour copy and its glass never reads one: copy A stands in, so every sampler has a texture.
            bind(UNIT_SCENE, fog ? colourTexture : copyA, samplerNearest);
            bind(UNIT_OPAQUE, copyA, samplerNearest);
            // Copy B only in a frame that took it: copy A stands in otherwise, so nothing is ever in front of the hit. (Debug
            // view 2 then shows no red, and its green is every translucent in front, the world's water, the surface seen
            // from below, as much as her glass.)
            bind(UNIT_WORLD_TRANSLUCENT, frame.worldDepth && DEPTH_TEXTURE[SLOT_B] != 0 ? DEPTH_TEXTURE[SLOT_B] : copyA,
                samplerNearest);
            bind(UNIT_FULL, liveDepthTexture, samplerNearest);
            // Voxy's own depth, read and nothing else (a sampler of ours over whatever parameters it carries); without
            // sampler objects it is not read at all. Gone since the capture (Voxy rebuilt itself): copy A, and no terrain.
            if (frame.voxyDepthTexture != 0 && !GL33C.glIsTexture(frame.voxyDepthTexture)) {
                frame.voxyDepthTexture = 0;
            }
            bind(UNIT_VOXY, voxyRead(frame) ? frame.voxyDepthTexture : copyA, samplerNearest);
            if (fog) {
                GL33C.glUseProgram(program);
                FOG.upload(frame, width, height);
                GL33C.glBindVertexArray(vao);
                GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
            }
            // 3. The glass over the fog, into the same target while the main colour is still attached. Whatever it
            //    raises is kept for the overlay, and the rest of the bracket runs on regardless.
            if (frame.glass) {
                if (checkGlassErrors) {
                    errorBeforeGlass = GL33C.glGetError();
                    HullFogGl.drainErrors();
                }
                try {
                    drawGlass(frame, width, height);
                } catch (final Throwable t) {
                    glassFailure = t;
                }
                if (checkGlassErrors) {
                    glassError = GL33C.glGetError();
                    if (glassError != GL33C.GL_NO_ERROR) {
                        HullFogGl.drainErrors();
                    }
                }
            }
            // The main colour off the target again while it is still bound: a texture deleted (a resize, Iris rebuilding
            // its targets) while attached to a framebuffer that is not bound stays alive in it until the attachment
            // changes. ensureTarget attaches it again on every call.
            GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D, 0, 0);
        } finally {
            restoreDraw();
        }
    }

    /**
     * Her glass again, over the fog just drawn, inside the draw's bracket with the target bound and the fog's textures
     * still on their units: the mesh uploaded if its version changed, back faces culled as vanilla culls terrain (from
     * inside, the outer face of a pane faces away), alpha left as it is. With the pack's glass kept out
     * ({@code frame.glassHidden}) it is plain alpha blending, out = glass * a + fogged * (1 - a), exact in any variant;
     * else blended per channel by w = alpha * (1 - T): out = glass * w + fogged * (1 - w) (one w by the luminance of T
     * without dual source). No depth test: the shader tests copy A and the live depth itself, and nothing writes depth
     * (the target has none), so what lies over what is the draw's order alone: her faces are drawn back to front from
     * the camera through the mesh's element buffer (ShaderFogGlass's index list), a near pane's frame lines over a far
     * pane's, as vanilla draws its sorted translucent quads. Without an order that fits this mesh version (none sorted
     * yet) the mesh is drawn as it was built, in the order it was read.
     */
    private static void drawGlass(final Frame frame, final int width, final int height) {
        initGlass();
        glassSorted = false;
        if (frame.glassVertices <= 0 || frame.glassData == null) {
            return;
        }
        final boolean sorted = uploadGlass(frame);
        GL33C.glEnable(GL33C.GL_CULL_FACE);
        GL33C.glCullFace(GL33C.GL_BACK);
        GL33C.glFrontFace(GL33C.GL_CCW);
        GL33C.glEnable(GL33C.GL_BLEND);
        GL33C.glBlendEquationSeparate(GL33C.GL_FUNC_ADD, GL33C.GL_FUNC_ADD);
        if (glassDualSource && !frame.glassHidden) {
            GL33C.glBlendFuncSeparate(GL33C.GL_ONE, GL33C.GL_SRC1_COLOR, GL33C.GL_ZERO, GL33C.GL_ONE);
        } else {
            GL33C.glBlendFuncSeparate(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE_MINUS_SRC_ALPHA, GL33C.GL_ZERO, GL33C.GL_ONE);
        }
        bind(UNIT_ATLAS, frame.atlasTexture, samplerAtlas);
        bind(UNIT_LIGHTMAP, frame.lightTexture, samplerLinear);
        GL33C.glUseProgram(glassProgram);
        GLASS.upload(frame, width, height);
        GL33C.glUniform1i(uBlockAtlas, UNIT_ATLAS);
        GL33C.glUniform1i(uLightMap, UNIT_LIGHTMAP);
        GL33C.glUniformMatrix4fv(uShipToClip, false, frame.shipToClip);
        GL33C.glUniformMatrix4fv(uShipToCam, false, frame.shipToCam);
        GL33C.glUniform1f(uGlassBrightness, frame.glassBrightness);
        GL33C.glUniform1f(uGlassBehind, GLASS_BEHIND);
        GL33C.glUniform1f(uGlassFront, samplerObjects ? GLASS_FRONT : GLASS_FRONT_OFF);
        GL33C.glUniform1i(uGlassHidden, frame.glassHidden ? 1 : 0);
        GL33C.glUniform1f(uGlassSkyMax, frame.glassSkyMax);
        if (sorted) {
            GL33C.glDrawElements(GL33C.GL_TRIANGLES, frame.glassVertices, GL33C.GL_UNSIGNED_INT, 0L);
        } else {
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, frame.glassVertices);
        }
        glassSorted = sorted;
    }

    /**
     * The mesh's vertex array bound, made the first time with its attributes ({@link ShaderFogGlass}'s layout) and its
     * element buffer, its vertex buffer filled again when the mesh's version changed, and its element buffer when the
     * faces' order changed. True when the order fits this mesh version (sorted for it, one index a vertex), so the draw
     * goes by it. Binds the array buffer: inside the draw's bracket, which puts it back. The element buffer is bound
     * only here, with the glass's own vertex array bound, and so only ever into that vertex array's state: the
     * bracket's vertex array, put back, brings its own element buffer back with it.
     */
    private static boolean uploadGlass(final Frame frame) {
        if (glassVao == 0) {
            glassBuffer = GL33C.glGenBuffers();
            glassIndexBuffer = GL33C.glGenBuffers();
            glassVao = GL33C.glGenVertexArrays();
            glassUploadedVersion = Integer.MIN_VALUE;
            glassUploadedOrder = Integer.MIN_VALUE;
            GL33C.glBindVertexArray(glassVao);
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER, glassBuffer);
            // Into the vertex array's own state, for good: each later bind of the vertex array brings it back.
            GL33C.glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER, glassIndexBuffer);
            final int stride = ShaderFogGlass.VERTEX_BYTES;
            GL33C.glVertexAttribPointer(ATTRIBUTE_POSITION, 3, GL33C.GL_FLOAT, false, stride, 0L);
            GL33C.glVertexAttribPointer(ATTRIBUTE_UV, 2, GL33C.GL_FLOAT, false, stride, ShaderFogGlass.OFFSET_UV);
            GL33C.glVertexAttribPointer(ATTRIBUTE_COLOUR, 4, GL33C.GL_UNSIGNED_BYTE, true, stride,
                ShaderFogGlass.OFFSET_COLOUR);
            GL33C.glVertexAttribPointer(ATTRIBUTE_LIGHT, 2, GL33C.GL_UNSIGNED_SHORT, false, stride,
                ShaderFogGlass.OFFSET_LIGHT);
            GL33C.glEnableVertexAttribArray(ATTRIBUTE_POSITION);
            GL33C.glEnableVertexAttribArray(ATTRIBUTE_UV);
            GL33C.glEnableVertexAttribArray(ATTRIBUTE_COLOUR);
            GL33C.glEnableVertexAttribArray(ATTRIBUTE_LIGHT);
        } else {
            GL33C.glBindVertexArray(glassVao);
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER, glassBuffer);
        }
        if (frame.glassVersion != glassUploadedVersion) {
            GL33C.glBufferData(GL33C.GL_ARRAY_BUFFER, frame.glassData, GL33C.GL_DYNAMIC_DRAW);
            glassUploadedVersion = frame.glassVersion;
        }
        final IntBuffer order = frame.glassOrder;
        if (order == null || frame.glassOrderFor != frame.glassVersion || order.position() != 0
            || order.limit() != frame.glassVertices) {
            return false;
        }
        if (frame.glassOrderVersion != glassUploadedOrder) {
            // The glass's own vertex array is bound: this fills its element buffer and nothing else's.
            GL33C.glBufferData(GL33C.GL_ELEMENT_ARRAY_BUFFER, order, GL33C.GL_DYNAMIC_DRAW);
            glassUploadedOrder = frame.glassOrderVersion;
        }
        return true;
    }

    /**
     * Delete the glass mesh's vertex array and buffers (a new world, long unused, a failure); the program and sampler
     * stay. Outside a bracket, where none is bound: the draw's restore never leaves them bound. The vertex array goes
     * first, so its element buffer is no longer held in it when that buffer is deleted.
     */
    static void releaseGlass() {
        if (glassVao != 0) {
            GL33C.glDeleteVertexArrays(glassVao);
            glassVao = 0;
        }
        if (glassBuffer != 0) {
            GL33C.glDeleteBuffers(glassBuffer);
            glassBuffer = 0;
        }
        if (glassIndexBuffer != 0) {
            GL33C.glDeleteBuffers(glassIndexBuffer);
            glassIndexBuffer = 0;
        }
        glassUploadedVersion = Integer.MIN_VALUE;
        glassUploadedOrder = Integer.MIN_VALUE;
        glassSorted = false;
    }

    /** Whether the glass mesh holds GL buffers now. */
    static boolean glassAllocated() {
        return glassVao != 0 || glassBuffer != 0 || glassIndexBuffer != 0;
    }

    /** Whether the last glass draw went back to front (by the faces' order), for the status line. */
    static boolean glassDrawnSorted() {
        return glassSorted;
    }

    /**
     * How the glass blends over the pack's glass, for the log and /vs sub-status: per channel (dual source, and where it
     * came from), or by one weight and why dual source was not used. With {@code full} the reason is whole (a shader's
     * info log can run to many lines), else its first line, cut short. Null until the glass's program exists. (With
     * the pack's glass kept out it is plain alpha blending in every variant.)
     */
    static String glassBlending(final boolean full) {
        if (!glassReady) {
            return null;
        }
        if (glassDualSource) {
            return "per-channel (dual source, " + glassDualPath + ")";
        }
        String reason = glassDualFailure != null ? glassDualFailure : "unknown";
        if (!full) {
            final int lineEnd = reason.indexOf('\n');
            if (lineEnd >= 0) {
                reason = reason.substring(0, lineEnd).trim() + " ...";
            }
            if (reason.length() > GLASS_REASON_CHARS) {
                reason = reason.substring(0, GLASS_REASON_CHARS) + " ...";
            }
        }
        return "single-weight (dual source: " + reason + ")";
    }

    /** The fog's own first GL error of the last draw, if the glass's check took it off the queue; 0 for none. */
    static int takeErrorBeforeGlass() {
        final int error = errorBeforeGlass;
        errorBeforeGlass = 0;
        return error;
    }

    /** The glass's first GL error of the last draw, when it was asked to check; 0 for none. */
    static int takeGlassError() {
        final int error = glassError;
        glassError = 0;
        return error;
    }

    /** What the glass threw in the last draw, or null. */
    static Throwable takeGlassFailure() {
        final Throwable failure = glassFailure;
        glassFailure = null;
        return failure;
    }

    /** Whether Voxy's own depth is read this draw. */
    private static boolean voxyRead(final Frame frame) {
        return samplerObjects && frame.voxyDepthTexture != 0;
    }

    /** A texture and, where there are sampler objects, a sampler on a unit. Inside the draw's bracket. */
    private static void bind(final int unit, final int texture, final int sampler) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + unit);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, texture);
        if (samplerObjects) {
            GL33C.glBindSampler(unit, sampler);
        }
    }

    // endregion

    // region the measurement (the fog colour)

    /**
     * Measure the pack's own underwater colour off its finished frame, with nothing of Armada's drawn over it yet: the
     * grid pass ({@link #MEASURE_MAIN}) over the live colour, copy A and the live depth into the grid's target, the
     * second pass ({@link #REDUCE_MAIN}) into the one texel, and that texel read into the pixel pack buffer with a fence
     * set behind it, nothing waited for. {@code invProjView} is the frame's (taken at the capture), {@code far} the
     * distance in blocks past which an opaque hit still counts as open sea. Copy A must have been taken this frame.
     * False, and nothing done, while a readback is still in flight. Every piece of GL state it changes is put back,
     * also when it throws, the pixel pack buffer and the pack parameters included.
     */
    static boolean measure(final int liveColourTexture, final int liveDepthTexture, final int width, final int height,
        final float[] invProjView, final float far) {
        if (measureFence != 0L) {
            return false;
        }
        init();
        final int copyA = DEPTH_TEXTURE[SLOT_A];
        if (copyA == 0) {
            throw new IllegalStateException("there is no depth copy to measure from");
        }
        if (GL.getCapabilities().glFenceSync == 0L) {
            throw new IllegalStateException("the context has no sync objects (glFenceSync)");
        }
        saveDraw();
        final int previousPackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_PACK_BUFFER_BINDING);
        final int previousAlignment = GL33C.glGetInteger(GL33C.GL_PACK_ALIGNMENT);
        final int previousRowLength = GL33C.glGetInteger(GL33C.GL_PACK_ROW_LENGTH);
        final int previousSkipPixels = GL33C.glGetInteger(GL33C.GL_PACK_SKIP_PIXELS);
        final int previousSkipRows = GL33C.glGetInteger(GL33C.GL_PACK_SKIP_ROWS);
        try {
            initMeasure();
            GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            GL33C.glDisable(GL33C.GL_DEPTH_TEST);
            GL33C.glDepthMask(false);
            GL33C.glColorMask(true, true, true, true);
            GL33C.glDisable(GL33C.GL_CULL_FACE);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_BLEND);
            // 1. The grid: a sample of the pack's frame a cell, kept where it looks out to the open sea. The live colour
            //    is only read here, never drawn to: the grid has a target of its own.
            bind(UNIT_SCENE, liveColourTexture, samplerNearest);
            bind(UNIT_OPAQUE, copyA, samplerNearest);
            bind(UNIT_FULL, liveDepthTexture, samplerNearest);
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, measureGridFramebuffer);
            GL33C.glViewport(0, 0, MEASURE_WIDTH, MEASURE_HEIGHT);
            GL33C.glUseProgram(measureProgram);
            GL33C.glUniform1i(uMeasureScene, UNIT_SCENE);
            GL33C.glUniform1i(uMeasureOpaque, UNIT_OPAQUE);
            GL33C.glUniform1i(uMeasureFull, UNIT_FULL);
            GL33C.glUniformMatrix4fv(uMeasureInvProjView, false, invProjView);
            GL33C.glUniform2f(uMeasureScreenSize, width, height);
            GL33C.glUniform1f(uMeasureFar, far);
            GL33C.glUniform1f(uMeasureDirYMin, MEASURE_DIR_Y_MIN);
            GL33C.glUniform1f(uMeasureDirYMax, MEASURE_DIR_Y_MAX);
            // Without sampler objects the live depth is read with whatever parameters it carries: copy A alone then.
            GL33C.glUniform1i(uMeasureUseFull, samplerObjects ? 1 : 0);
            GL33C.glBindVertexArray(vao);
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
            // 2. The grid averaged into one texel.
            bind(UNIT_MASK, measureGridTexture, samplerNearest);
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, measureOneFramebuffer);
            GL33C.glViewport(0, 0, 1, 1);
            GL33C.glUseProgram(reduceProgram);
            GL33C.glUniform1i(uReduceGrid, UNIT_MASK);
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
            // 3. The texel into the pixel pack buffer (the one texel's framebuffer is the read one now), and a fence
            //    behind it. Nothing waits here: pollMeasurement maps the buffer once the fence has signalled.
            GL33C.glBindBuffer(GL33C.GL_PIXEL_PACK_BUFFER, measureBuffer);
            GL33C.glPixelStorei(GL33C.GL_PACK_ALIGNMENT, 4);
            GL33C.glPixelStorei(GL33C.GL_PACK_ROW_LENGTH, 0);
            GL33C.glPixelStorei(GL33C.GL_PACK_SKIP_PIXELS, 0);
            GL33C.glPixelStorei(GL33C.GL_PACK_SKIP_ROWS, 0);
            GL33C.glReadPixels(0, 0, 1, 1, GL33C.GL_RGBA, GL33C.GL_FLOAT, 0L);
            measureFence = GL33C.glFenceSync(GL33C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            measurePolls = 0;
        } finally {
            GL33C.glPixelStorei(GL33C.GL_PACK_ALIGNMENT, previousAlignment);
            GL33C.glPixelStorei(GL33C.GL_PACK_ROW_LENGTH, previousRowLength);
            GL33C.glPixelStorei(GL33C.GL_PACK_SKIP_PIXELS, previousSkipPixels);
            GL33C.glPixelStorei(GL33C.GL_PACK_SKIP_ROWS, previousSkipRows);
            GL33C.glBindBuffer(GL33C.GL_PIXEL_PACK_BUFFER, previousPackBuffer);
            restoreDraw();
        }
        return measureFence != 0L;
    }

    /**
     * The measurement's programs, targets and buffer, once. Inside the measurement's bracket: it binds textures on the
     * mask's unit (12 to 19 are put back), framebuffers and the pixel pack buffer. Throws if a program does not compile
     * or link or a target is incomplete; what was made is then left for {@link #releaseMeasure}.
     */
    private static void initMeasure() {
        if (measureReady) {
            return;
        }
        measureProgram = link(FULLSCREEN_VERTEX, GLSL_VERSION + MEASURE_DEFINES + FOG_COMMON + MEASURE_MAIN, OUTPUT_ONE);
        uMeasureScene = GL33C.glGetUniformLocation(measureProgram, "SceneColour");
        uMeasureOpaque = GL33C.glGetUniformLocation(measureProgram, "DepthOpaque");
        uMeasureFull = GL33C.glGetUniformLocation(measureProgram, "DepthFull");
        uMeasureInvProjView = GL33C.glGetUniformLocation(measureProgram, "InvProjView");
        uMeasureScreenSize = GL33C.glGetUniformLocation(measureProgram, "ScreenSize");
        uMeasureFar = GL33C.glGetUniformLocation(measureProgram, "FarDistance");
        uMeasureDirYMin = GL33C.glGetUniformLocation(measureProgram, "DirYMin");
        uMeasureDirYMax = GL33C.glGetUniformLocation(measureProgram, "DirYMax");
        uMeasureUseFull = GL33C.glGetUniformLocation(measureProgram, "UseFull");
        reduceProgram = link(FULLSCREEN_VERTEX, GLSL_VERSION + MEASURE_DEFINES + REDUCE_MAIN, OUTPUT_ONE);
        uReduceGrid = GL33C.glGetUniformLocation(reduceProgram, "MeasureGrid");
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + UNIT_MASK);
        // Allocated without data: with a pixel unpack buffer bound, "no data" would be read as offset 0 into it.
        final int previousUnpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            measureGridTexture = floatTexture(MEASURE_WIDTH, MEASURE_HEIGHT);
            measureOneTexture = floatTexture(1, 1);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
        }
        measureGridFramebuffer = floatFramebuffer(measureGridTexture);
        measureOneFramebuffer = floatFramebuffer(measureOneTexture);
        measureBuffer = GL33C.glGenBuffers();
        GL33C.glBindBuffer(GL33C.GL_PIXEL_PACK_BUFFER, measureBuffer);
        GL33C.glBufferData(GL33C.GL_PIXEL_PACK_BUFFER, MEASURE_BYTES, GL33C.GL_STREAM_READ);
        measureReady = true;
    }

    /** An RGBA16F texture, NEAREST and clamped, no mip levels, on the active unit. */
    private static int floatTexture(final int width, final int height) {
        final int made = GL33C.glGenTextures();
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, made);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_NEAREST);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_NEAREST);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAX_LEVEL, 0);
        GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_RGBA16F, width, height, 0, GL33C.GL_RGBA, GL33C.GL_FLOAT,
            (ByteBuffer) null);
        return made;
    }

    /** A framebuffer holding {@code texture} alone, drawn to and read from; checked complete. */
    private static int floatFramebuffer(final int texture) {
        final int made = GL33C.glGenFramebuffers();
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, made);
        GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D, texture, 0);
        GL33C.glDrawBuffer(GL33C.GL_COLOR_ATTACHMENT0);
        GL33C.glReadBuffer(GL33C.GL_COLOR_ATTACHMENT0);
        final int status = GL33C.glCheckFramebufferStatus(GL33C.GL_FRAMEBUFFER);
        if (status != GL33C.GL_FRAMEBUFFER_COMPLETE) {
            GL33C.glDeleteFramebuffers(made);
            throw new IllegalStateException("its measurement's framebuffer is incomplete (status 0x"
                + Integer.toHexString(status) + ")");
        }
        return made;
    }

    /** Whether a measurement's readback is in flight (its fence not yet seen signalled, nor given up). */
    static boolean measurePending() {
        return measureFence != 0L;
    }

    /**
     * The readback in flight, asked after once a frame and never waited on: its fence is polled with no timeout, and
     * only once it has signalled is the pixel pack buffer mapped (the copy into it is done by then, so nothing stalls)
     * and its four floats taken into {@code out}: the open cells' mean colour, linear, and their count. After
     * {@value #MEASURE_GIVE_UP_POLLS} polls without, or a failed wait, it is given up. The pixel pack buffer's binding is
     * put back. {@link #MEASURE_READY}, {@link #MEASURE_LOST} or {@link #MEASURE_WAITING}.
     */
    static int pollMeasurement(final float[] out) {
        if (measureFence == 0L) {
            return MEASURE_WAITING;
        }
        final int status = GL33C.glClientWaitSync(measureFence, 0, 0L);
        if (status == GL33C.GL_ALREADY_SIGNALED || status == GL33C.GL_CONDITION_SATISFIED) {
            GL33C.glDeleteSync(measureFence);
            measureFence = 0L;
            return readMeasurement(out) ? MEASURE_READY : MEASURE_LOST;
        }
        if (status == GL33C.GL_WAIT_FAILED || ++measurePolls >= MEASURE_GIVE_UP_POLLS) {
            GL33C.glDeleteSync(measureFence);
            measureFence = 0L;
            return MEASURE_LOST;
        }
        return MEASURE_WAITING;
    }

    /** The pixel pack buffer's four floats into {@code out}, mapped for reading; false if it would not map. */
    private static boolean readMeasurement(final float[] out) {
        final int previousPackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_PACK_BUFFER_BINDING);
        GL33C.glBindBuffer(GL33C.GL_PIXEL_PACK_BUFFER, measureBuffer);
        try {
            final ByteBuffer mapped = GL33C.glMapBufferRange(GL33C.GL_PIXEL_PACK_BUFFER, 0L, MEASURE_BYTES,
                GL33C.GL_MAP_READ_BIT);
            if (mapped == null) {
                return false;
            }
            mapped.order(ByteOrder.nativeOrder());
            for (int i = 0; i < 4; i++) {
                out[i] = mapped.getFloat(i * Float.BYTES);
            }
            // False: the buffer's contents were lost while it was mapped (a mode switch, say).
            return GL33C.glUnmapBuffer(GL33C.GL_PIXEL_PACK_BUFFER);
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_PACK_BUFFER, previousPackBuffer);
        }
    }

    /**
     * Delete everything of the measurement's (its fence, buffer, targets and programs): after a failure of its own or
     * of the overlay's. Outside a bracket, where none of it is bound: the measurement's restore never leaves any of it
     * bound.
     */
    static void releaseMeasure() {
        if (measureFence != 0L) {
            GL33C.glDeleteSync(measureFence);
            measureFence = 0L;
        }
        if (measureBuffer != 0) {
            GL33C.glDeleteBuffers(measureBuffer);
            measureBuffer = 0;
        }
        if (measureGridFramebuffer != 0) {
            GL33C.glDeleteFramebuffers(measureGridFramebuffer);
            measureGridFramebuffer = 0;
        }
        if (measureOneFramebuffer != 0) {
            GL33C.glDeleteFramebuffers(measureOneFramebuffer);
            measureOneFramebuffer = 0;
        }
        if (measureGridTexture != 0) {
            GL33C.glDeleteTextures(measureGridTexture);
            measureGridTexture = 0;
        }
        if (measureOneTexture != 0) {
            GL33C.glDeleteTextures(measureOneTexture);
            measureOneTexture = 0;
        }
        if (measureProgram != 0) {
            GL33C.glDeleteProgram(measureProgram);
            measureProgram = 0;
        }
        if (reduceProgram != 0) {
            GL33C.glDeleteProgram(reduceProgram);
            reduceProgram = 0;
        }
        measureReady = false;
    }

    // endregion
}
