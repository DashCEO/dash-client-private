#version 330 core

out vec4 vRelativeClip;
uniform mat4 uInverseTerrainClip;

void main() {
    vec2 ndc = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2) * 2.0 - 1.0;
    // The part independent of depth is affine across the full-screen triangle.
    vRelativeClip = uInverseTerrainClip * vec4(ndc, 0.0, 1.0);
    gl_Position = vec4(ndc, 1.0, 1.0);
}
