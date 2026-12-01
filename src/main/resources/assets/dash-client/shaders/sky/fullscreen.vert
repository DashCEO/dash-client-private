#version 330 core

out vec2 vUv;

void main() {
    // The oversized triangle covers the viewport with a single primitive.
    vUv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
}
