#version 330 core

uniform sampler2D uSource;
uniform sampler2D uScene;
uniform vec2 uStep;
uniform int uMode;
uniform float uBlur;
uniform float uGlow;
uniform float uExposure;

in vec2 vUv;
out vec4 color;

vec4 sampleSource(vec2 uv) {
    vec2 halfTexel = 0.5 / vec2(textureSize(uSource, 0));
    return texture(uSource, clamp(uv, halfTexel, vec2(1.0) - halfTexel));
}

vec4 gaussian() {
    vec2 nearOffset = uStep * 1.384615;
    vec2 farOffset = uStep * 3.230769;
    return sampleSource(vUv) * 0.227027
        + (sampleSource(vUv - nearOffset) + sampleSource(vUv + nearOffset)) * 0.316216
        + (sampleSource(vUv - farOffset) + sampleSource(vUv + farOffset)) * 0.070270;
}

void main() {
    if (uMode == 0) {
        color = gaussian();
        return;
    }

    vec4 scene = texture(uScene, vUv);
    if (uMode == 2) {
        color = vec4(min(scene.rgb * uExposure, vec3(scene.a)), scene.a);
        return;
    }

    vec4 blurred = gaussian();
    vec4 base = uBlur > 0.0 ? blurred : scene;
    vec3 glowColor = blurred.rgb / max(blurred.a, 0.0001);
    float luminance = dot(glowColor, vec3(0.2126, 0.7152, 0.0722));
    float haloAlpha = clamp(blurred.a - scene.a * 0.75, 0.0, 1.0)
        * clamp(uGlow, 0.0, 1.0) * smoothstep(0.12, 0.45, luminance);
    vec3 highlight = glowColor * haloAlpha * uGlow;
    float alpha = base.a + haloAlpha * (1.0 - base.a);
    vec3 rgb = (base.rgb + highlight * (1.0 - base.a)) * uExposure;
    color = vec4(min(rgb, vec3(alpha)), alpha);
}
