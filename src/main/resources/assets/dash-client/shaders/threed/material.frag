#version 330 core

in vec3 WorldPosition;
in vec3 SurfaceNormal;
in vec2 TexCoord;
in float AmbientVisibility;

uniform vec3 Eye;
uniform vec3 Albedo;
uniform float Opacity;
uniform float Reflectivity;
uniform float Gloss;
uniform float Emission;
uniform int Unlit;
uniform vec3 LightDirection;
uniform vec3 LightColor;
uniform float Ambient;
uniform vec3 FogColor;
uniform vec2 FogRange;
uniform sampler2D NormalMap;
uniform float NormalStrength;

out vec4 FragColor;

vec3 normalAtSurface() {
    float lengthSquared = dot(SurfaceNormal, SurfaceNormal);
    vec3 normal = lengthSquared > 1e-10 ? SurfaceNormal * inversesqrt(lengthSquared) : vec3(0.0, 0.0, 1.0);
    if (!gl_FrontFacing) {
        normal = -normal;
    }
    if (NormalStrength <= 0.0) {
        return normal;
    }

    vec3 positionDx = dFdx(WorldPosition);
    vec3 positionDy = dFdy(WorldPosition);
    vec2 uvDx = dFdx(TexCoord);
    vec2 uvDy = dFdy(TexCoord);
    float determinant = uvDx.x * uvDy.y - uvDy.x * uvDx.y;
    if (abs(determinant) < 1e-9) {
        return normal;
    }
    vec3 tangent = (positionDx * uvDy.y - positionDy * uvDx.y) / determinant;
    vec3 bitangent = (positionDy * uvDx.x - positionDx * uvDy.x) / determinant;
    tangent -= normal * dot(normal, tangent);
    if (dot(tangent, tangent) < 1e-10) {
        return normal;
    }
    tangent = normalize(tangent);
    vec3 orthogonal = cross(normal, tangent);
    bitangent = orthogonal * (dot(orthogonal, bitangent) < 0.0 ? -1.0 : 1.0);
    vec3 mapped = texture(NormalMap, TexCoord).xyz * 2.0 - 1.0;
    mapped.xy *= NormalStrength;
    return normalize(mat3(tangent, bitangent, normal) * mapped);
}

void main() {
    vec3 lit = Albedo;
    if (Unlit == 0) {
        vec3 normal = normalAtSurface();
        vec3 viewDirection = normalize(Eye - WorldPosition);
        float diffuse = max(dot(normal, LightDirection), 0.0);
        vec3 halfVector = normalize(LightDirection + viewDirection);
        float specular = diffuse > 0.0 ? pow(max(dot(normal, halfVector), 0.0), Gloss) : 0.0;
        float occlusion = clamp(AmbientVisibility, 0.0, 1.0);
        lit = Albedo * (Ambient * occlusion + diffuse * LightColor + Emission)
            + specular * Reflectivity * LightColor;
    }
    float fog = smoothstep(FogRange.x, FogRange.y, distance(Eye, WorldPosition));
    vec3 color = mix(lit, FogColor, fog);
    FragColor = vec4(color * Opacity, Opacity);
}
