#version 330

in vec2 uv;

uniform sampler2D SceneSampler;

uniform float uProgress;
uniform float uStrength;
uniform float uFade;
uniform vec3 uCrestColor;

out vec4 fragColor;

const float RING_WIDTH = 0.30;

void main() {
    vec2 centered = (uv - 0.5) * 2.0;
    float dist = length(centered);
    if (dist > 1.0) {
        discard;
    }

    float edge = dist - uProgress;
    float band = (1.0 - smoothstep(0.0, RING_WIDTH, abs(edge)));
    band *= band;

    float inside = (1.0 - smoothstep(0.82, 1.0, dist));

    float coverage = max(inside, band);
    if (coverage <= 0.001) {
        discard;
    }

    vec2 dir = dist > 0.0001 ? centered / dist : vec2(0.0);

    vec2 screenSize = vec2(textureSize(SceneSampler, 0));
    vec2 screenUv = gl_FragCoord.xy / screenSize;

    float ripple = sin(dist * 38.0 - uProgress * 26.0) * 0.5 + 0.5;
    float crest = band * mix(0.7, 1.3, ripple);

    float innerDistort = inside * mix(0.55, 1.0, dist);
    float offsetAmount = uStrength * uFade * 0.05 * (innerDistort + crest * 1.6);

    vec2 baseOffset = dir * offsetAmount;
    vec3 refracted = texture(SceneSampler, clamp(screenUv + baseOffset, vec2(0.0), vec2(1.0))).rgb;

    float crestHighlight = pow(band, 1.5) * uFade * 0.5;
    float sheen = inside * uFade * 0.06;
    vec3 crestTint = uCrestColor * pow(band, 1.2) * uFade * 0.55;
    vec3 color = refracted + vec3(crestHighlight + sheen) + crestTint;

    float alpha = max(inside, band) * uFade;
    fragColor = vec4(color, alpha);
}
