#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV;
layout(location = 3) in float Occlusion;

uniform mat4 Model;
uniform mat4 ViewProjection;
uniform mat3 NormalModel;
uniform float DepthBias;

out vec3 WorldPosition;
out vec3 SurfaceNormal;
out vec2 TexCoord;
out float AmbientVisibility;

void main() {
    vec4 world = Model * vec4(Position, 1.0);
    WorldPosition = world.xyz;
    SurfaceNormal = NormalModel * Normal;
    TexCoord = UV;
    AmbientVisibility = Occlusion;
    gl_Position = ViewProjection * world;
    gl_Position.z += DepthBias * gl_Position.w;
}
