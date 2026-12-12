#version 330

// (N45/N46) Full-screen pass for the hull fog and the sub surface fog (see HullFogClient). The quad is already in
// clip space; nothing to transform.

in vec3 Position;

void main() {
    gl_Position = vec4(Position, 1.0);
}
