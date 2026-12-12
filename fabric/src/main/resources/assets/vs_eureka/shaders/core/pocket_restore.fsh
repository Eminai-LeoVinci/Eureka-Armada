#version 330

// Puts the pre-water colour and depth back on every pixel where the world's translucent pass landed a
// fragment INSIDE a submarine's dry pocket. See ArmadaPocketOccluder:
//   SavedColor / SavedDepth  -- the frame before the world's translucent pass
//   CurrentDepth             -- the depth after it
//   FrontDepth / BackDepth   -- the span, along this pixel's ray, of the pockets the camera is outside of:
//                               the nearest face of the pocket itself, and the farthest face of the pocket
//                               grown by one cell (BackDepth is 0 wherever none of them covers the pixel)
//   OwnBackDepth             -- the far side, grown by one cell likewise, of the hull the camera itself
//                               stands in, whose span starts at the eye (0 wherever it does not cover the
//                               pixel, and everywhere while the camera is in no hull)
// The far sides are a cell beyond the pocket because a wall that does not fill its cell (a slab, a stair, a
// trapdoor, the wheel) leaves room in that cell for the sea's surface to show. Anything that drew nearer than
// the pocket, or beyond that cell, is left exactly as it is.

uniform sampler2D SavedColor;
uniform sampler2D SavedDepth;
uniform sampler2D CurrentDepth;
uniform sampler2D FrontDepth;
uniform sampler2D BackDepth;
uniform sampler2D OwnBackDepth;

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
    // Inside the hull the camera stands in: anywhere from the eye to its far side.
    bool inOwn = ownBack > 0.0 && current <= ownBack + slack;
    // Inside some other pocket: between its near and far side. The sea in front of it stays.
    bool inOther = back > 0.0 && current >= front - slack && current <= back + slack;
    if (!inOwn && !inOther) {
        discard; // no pocket on this pixel, or the translucent fragment is outside it
    }
    gl_FragDepth = saved;
#ifdef POCKET_DEBUG
    fragColor = vec4(0.0, 1.0, 0.0, 1.0);
#else
    fragColor = texelFetch(SavedColor, px, 0);
#endif
}
