#version 330

#moj_import <minecraft:fog.glsl>

// (N45) The hull fog and (N46) the sub surface fog: the sea seen from aboard a ship, fogged as a submarine's sphere
// fogs it from inside her, with the camera in air. See HullFogClient. Drawn right before the world's water, over the
// scene as it stands then (the world's opaque and cutout blocks, the ship's own, entities, Voxy's distant terrain);
// the world's water, stained glass and the ship's glass blend over it afterwards.
//
// Each pixel's point comes from the scene's depth. How much of its ray runs under the water plane, less the fog's
// start, is how much sea it looks through, and the fog runs linearly from start to end over that, as vanilla's water
// fog does over the distance from an eye under water. With the camera under the plane and everything under water
// that is exactly the sub's water fog. Nothing above the plane is fogged, nor dry ground below it seen from above
// (the water mask), nor her own room seen from outside her box. The scene already carries the air's own fog (the
// Fog block: the render distance's), so only what the water adds over it is laid on.

uniform sampler2D SceneDepth;
// Where the sea lies around the camera at the plane's height: 1 over water, 0 over land and unloaded ground.
uniform sampler2D WaterMask;

layout(std140) uniform HullFogInfo {
    // Clip space to the camera-relative position on world axes: the inverse of this frame's projection times the
    // camera's rotation.
    mat4 InvProjView;
    // The sea's fog colour, as vanilla gives it with the eye under water.
    vec4 WaterColor;
    // x: the water plane's height over the camera (negative: the plane lies below it), y: the fog's start, z: its end.
    vec4 Plane;
    // xy: the target's size in pixels.
    vec4 Screen;
    // The water mask's place. xy: the camera's world x and z less the mask's corner, z: one over its width in blocks.
    vec4 Mask;
    // Her own box, relative to the camera, for a camera outside it (else empty: min over max). Nothing in it is fogged.
    vec4 BoxMin;
    vec4 BoxMax;
};

out vec4 fragColor;

void main() {
    float depth = texelFetch(SceneDepth, ivec2(gl_FragCoord.xy), 0).r;
    vec2 ndc = gl_FragCoord.xy / Screen.xy * 2.0 - 1.0;
    vec4 v = InvProjView * vec4(ndc, depth * 2.0 - 1.0, 1.0);
    vec3 p = v.xyz / v.w;
    float d = length(p);
    vec3 dir = p / max(d, 1e-6);
    // Nothing drawn here: the sky.
    bool sky = depth >= 1.0;
    // (N45) Seen from a camera outside her box, her own room stays clear, whatever lies under the plane in it.
    // Grown by the depth's own error, so her outer faces, which lie on the box, count as inside it.
    vec3 boxPad = vec3(0.02 + 4.0e-6 * d * d);
    if (!sky && all(greaterThanEqual(p, BoxMin.xyz - boxPad)) && all(lessThanEqual(p, BoxMax.xyz + boxPad))) {
        discard;
    }
    float hRel = Plane.x;
    float start = Plane.y;
    float end = Plane.z;
    float sea;
    // How much of the plane's crossing is over water (soft at a shore); 1 for a camera at or under the plane.
    float wet = 1.0;
    if (hRel < 0.0) {
        // The camera above the water: only what lies under the plane, and never the sky. The quarter block of margin
        // keeps Voxy's water surface, which it writes into the depth, out of the fog; it grows with the depth's own
        // error, which grows with the camera's height over the water and the distance.
        float margin = 0.25 + 2e-6 * abs(hRel) * d;
        if (sky || p.y >= hRel - margin) {
            discard;
        }
        // (N45) Only a ray that goes into water where it crosses the plane looks through sea: dry land below the
        // plane's height (a valley past a lake's shore, a dry pit) is not fogged.
        vec2 uv = (dir.xz * (hRel / dir.y) + Mask.xy) * Mask.z;
        if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) {
            discard;
        }
        // Its one level, read straight: past a discard the screen-space slopes a plain lookup leans on are not sure.
        wet = textureLod(WaterMask, uv, 0.0).r;
        if (wet < 0.01) {
            discard;
        }
        sea = d - max(hRel / dir.y, start);
    } else if (sky) {
        // At or under the plane with nothing drawn: sea all the way, unless the ray climbs out through the surface.
        sea = dir.y > 0.0 ? hRel / dir.y - start : 1e9;
    } else if (p.y < hRel) {
        sea = d - start;
    } else {
        // The point stands above the plane: the ray's sea ends where it crosses the surface.
        sea = min(dir.y > 1e-6 ? hRel / dir.y : 0.0, d) - start;
    }
    if (sea <= 0.0) {
        discard;
    }
    float f = clamp(sea / max(end - start, 1e-3), 0.0, 1.0);
    // The fog the scene already carries there, in the air's colour. The sky takes none of the terrain's.
    float fa = sky ? 0.0 : total_fog_value(d, fog_cylindrical_distance(p), FogEnvironmentalStart,
        FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd) * FogColor.a;
    // What the water adds over it, so that the blend comes to vanilla's mix of the bare scene and the water colour.
    // Full water fog is full whatever the air's (the limit of the same sum, kept off its rounding near fa = 1). At a
    // shore it thins out with the water under the crossing.
    float g = (f >= 1.0 ? 1.0 : clamp((f - fa) / max(1.0 - fa, 1e-4), 0.0, 1.0)) * wet;
    if (g <= 0.0) {
        discard;
    }
    fragColor = vec4(WaterColor.rgb, g);
}
