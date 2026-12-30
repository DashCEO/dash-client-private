#version 150

// Dash fullscreen triangle uses the sky pass's empty vertex array.

out vec2 vScreen;

void main() {
    vec3 Position = vec3(vec2((gl_VertexID << 1) & 2, gl_VertexID & 2) * 2.0 - 1.0, 1.0);
    gl_Position = vec4(Position.xy, 1.0, 1.0);
    vScreen = Position.xy;
}
