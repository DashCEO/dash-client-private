#version 330 core

in vec4 vRelativeClip;
out vec4 FragColor;

uniform mat4 uInverseTerrainClip;
uniform sampler2D uDepth;
uniform sampler2D uShadowMap;
uniform vec2 uMapOffset;
uniform float uInverseSpan;
uniform float uSunSlope;
uniform float uCloudBase;
uniform float uCloudThickness;
uniform float uStrength;

void main() {
    // Sky, HUD and the hand have no opaque-terrain depth in this render phase.
    float depth = texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r;
    if (depth >= 1.0) discard;

    vec4 clip = vRelativeClip + uInverseTerrainClip[2] * (2.0 * depth - 1.0);
    if (clip.w <= 0.0) discard;
    vec3 relative = clip.xyz / clip.w;
    float distanceSquared = dot(relative.xz, relative.xz);
    float cloudHeight = relative.y - uCloudBase;
    if (distanceSquared >= 96100.0 || cloudHeight >= uCloudThickness * 0.25) discard;

    // Every height samples the same volume in sun-sheared map space.
    vec2 uv = (relative.xz - vec2(relative.y * uSunSlope, 0.0) + uMapOffset) * uInverseSpan;
    vec2 fromCenter = abs(uv - 0.5);
    float edge = max(fromCenter.x, fromCenter.y);
    float fade = (1.0 - smoothstep(50625.0, 96100.0, distanceSquared))
            * (1.0 - smoothstep(0.41, 0.50, edge))
            * (1.0 - smoothstep(0.0, uCloudThickness * 0.25, cloudHeight));
    float shadow = texture(uShadowMap, uv).r * fade * uStrength;
    FragColor = vec4(0.0, 0.0, 0.0, shadow);
}
