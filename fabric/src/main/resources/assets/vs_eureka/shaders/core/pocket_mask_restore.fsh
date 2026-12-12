#version 330

// Shaderpack path (see ArmadaPocketOccluder, "the mask"): after the world's translucent layer drew, give every
// masked pixel its real depth back. The tests are those of pocket_mask.fsh, read from the same textures, so the
// pixels put back are the pixels it wrote. A pixel where something translucent landed IN FRONT of the pocket
// keeps what that draw wrote.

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
    // The same tests as pocket_mask.fsh: only pixels it wrote are put back.
    bool own = ownBack > 0.0
        && (saved <= ownBack + SLACK || (level > 0.0 && level <= ownBack + SLACK));
    bool other = back > 0.0 && front < saved
        && (saved <= back + SLACK
            || (level > 0.0 && level >= front - SLACK && level <= back + SLACK));
    if (!own && !other) {
        discard;
    }
    // What the mask wrote here.
    float entry = own ? 0.0 : front;
    float current = texelFetch(CurrentDepth, px, 0).r;
    if (current < entry - 1e-6) {
        discard; // something drew in front of the pocket: its depth stands
    }
    gl_FragDepth = saved;
    fragColor = vec4(0.0);
}
