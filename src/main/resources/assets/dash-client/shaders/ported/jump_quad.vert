#version 330
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 uOrigin;
uniform float uRadius;
out vec2 uv;
void main() {
    vec2 quad = vec2((gl_VertexID & 1) == 0 ? -1.0 : 1.0, (gl_VertexID & 2) == 0 ? -1.0 : 1.0);
    uv = quad * 0.5 + 0.5;
    gl_Position = ProjMat * ModelViewMat * vec4(uOrigin + vec3(quad.x * uRadius, 0.0, quad.y * uRadius), 1.0);
}
