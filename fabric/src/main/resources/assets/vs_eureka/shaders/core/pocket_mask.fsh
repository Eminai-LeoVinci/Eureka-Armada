#version 330

// Shaderpack path (see ArmadaPocketOccluder, "the mask"): before the world's translucent layer draws, push the
// live depth forward to the pocket's ENTRY on every pixel where the sea would otherwise land inside a visible
// pocket. Colour is never touched: under a shaderpack that is the pack's business.
//
// A pixel is masked when a pocket's span covers it, the span's entry is nearer than the opaque scene, and either
// the opaque scene ends inside the span (a wall, the floor, something standing in the room) or the sea's surface
// crosses the pixel's ray inside the span, whatever lies behind it (glass, a window, an open hatch). Where the
// view carries on past the pocket and no surface crosses it inside, nothing is masked: the sea beyond must draw.
//
// Two spans per pixel. FrontDepth..BackDepth is that of the pockets the camera is outside of. OwnBackDepth is the
// far side of the hull the camera itself stands in, whose span starts at the eye (0 where it does not cover the
// pixel). Both far sides are those of the pocket grown by one cell, so a wall that does not fill its cell -- a
// slab, a stair, a chest -- still counts as the far side wherever in that cell its surface lies.
//
// LevelDepth is where the pixel's ray leaves the thin band the sea's surface lies in beside a hull at the
// surface: the far side of a closed slab drawn just under the water level, 0 where there is none on the pixel.

uniform sampler2D SavedDepth;
uniform sampler2D FrontDepth;
uniform sampler2D BackDepth;
uniform sampler2D OwnBackDepth;
uniform sampler2D LevelDepth;

out vec4 fragColor;

// The hull's inner faces and the pocket's boundary are the same planes drawn by two different programs.
const float SLACK = 1e-5;

void main() {
    ivec2 px = ivec2(gl_FragCoord.xy);
    float saved = texelFetch(SavedDepth, px, 0).r;
    float front = texelFetch(FrontDepth, px, 0).r;
    float back = texelFetch(BackDepth, px, 0).r;
    float ownBack = texelFetch(OwnBackDepth, px, 0).r;
    float level = texelFetch(LevelDepth, px, 0).r;
    // The camera's own hull: the scene ends in it or on its far side, or the sea's surface crosses the ray
    // before that far side.
    bool own = ownBack > 0.0
        && (saved <= ownBack + SLACK || (level > 0.0 && level <= ownBack + SLACK));
    // Another pocket: it is on this pixel and not hidden behind the scene, and the scene ends in it or on its
    // far side, or the sea's surface crosses the ray between its near and far side.
    bool other = back > 0.0 && front < saved
        && (saved <= back + SLACK
            || (level > 0.0 && level >= front - SLACK && level <= back + SLACK));
    if (!own && !other) {
        discard;
    }
    // From the eye for the camera's own hull; for any other, the sea in front of it must still draw.
    gl_FragDepth = own ? 0.0 : front;
    fragColor = vec4(0.0);
}
