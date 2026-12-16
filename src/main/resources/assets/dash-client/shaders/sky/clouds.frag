#version 330 core

in vec2 vUv;
out vec4 FragColor;

uniform mat4 uInverseProjection;
uniform mat4 uInverseView;
uniform vec3 uSunDirection;
uniform vec2 uCameraXZ;
uniform float uCameraHeight;
uniform float uTime;
uniform float uCloudAltitude;
uniform float uCloudThickness;
uniform float uDensity;
uniform float uCoverage;
uniform float uSpeed;
uniform float uScale;
uniform float uRain;
uniform int uFormation;
uniform int uPreviousFormation;
uniform float uFormationMix;
uniform int uCloudSteps;
uniform int uLightSteps;
uniform vec3 uAtmosphere;
uniform vec4 uCloudPresets; // dawn, night, dawn warmth, cloud visibility
uniform float uLightning;

#ifdef DASH_CLOUD_SHADOW_MAP
uniform vec2 uShadowOrigin;
uniform float uShadowSpan;
uniform vec2 uSunSlope;
#endif

const float PI = 3.14159265;
const float MAX_DISTANCE = 2700.0;

vec3 viewRay() {
    vec3 view = (uInverseProjection * vec4(vUv * 2.0 - 1.0, 1.0, 1.0)).xyz;
    return normalize(mat3(uInverseView) * normalize(view));
}

float hash(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.x + p.y) * p.z);
}

float noise3(vec3 p) {
    vec3 grid = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = mix(hash(grid), hash(grid + vec3(1, 0, 0)), f.x);
    float b = mix(hash(grid + vec3(0, 1, 0)), hash(grid + vec3(1, 1, 0)), f.x);
    float c = mix(hash(grid + vec3(0, 0, 1)), hash(grid + vec3(1, 0, 1)), f.x);
    float d = mix(hash(grid + vec3(0, 1, 1)), hash(grid + vec3(1, 1, 1)), f.x);
    return mix(mix(a, b, f.y), mix(c, d, f.y), f.z);
}

vec2 formationWeights(int formation) {
    return vec2(formation == 1 ? 1.0 : 0.0, formation == 2 ? 1.0 : 0.0);
}

float densityAt(vec3 position, float bottom, float thickness, vec2 wind,
                vec3 frequency, vec2 forms, bool detail) {
    float h = (position.y - bottom) / thickness;
    if (h <= 0.0 || h >= 1.0) return 0.0;

    vec3 p = vec3(position.x - wind.x, position.y - bottom, position.z - wind.y) * frequency;
    float field = noise3(p * 0.66 + vec3(9.7, 16.1, 3.8));
    float threshold = mix(0.76, 0.31, uCoverage) - dot(forms, vec2(0.035, 0.055)) - uRain * 0.064;
    if (field < threshold - 0.27) return 0.0;

    // Independent octaves shape individual towers and erode the cloud boundary.
    float body = noise3(p * 1.80 + vec3(4.1, 8.2, 12.4));
    float lumps = noise3(p * 4.30 - vec3(14.2, 3.5, 10.7));
    float core = 0.41 * field + 0.38 * body + 0.21 * lumps;
    float top = mix(mix(0.48, 1.08, field), 0.68, forms.x);
    float profile = smoothstep(0.0, 0.16, h) * (1.0 - smoothstep(top - 0.27, top, h));
    float density = smoothstep(threshold - 0.026, threshold + 0.19, core) * profile;
    if (detail && density > 0.004) {
        float erosion = noise3(p * 9.10 + vec3(5.7, 11.8, 21.6));
        // The large masses survive, while fine gaps remain on their exposed edges.
        density = max(0.0, density - (1.0 - density) * erosion * 0.20);
    }
    return density;
}

float phaseHG(float g, float mu) {
    float d = max(1.0 + g * g - 2.0 * g * mu, 0.02);
    return (1.0 - g * g) / (4.0 * PI * d * sqrt(d));
}

float lightThroughCloud(vec3 position, float bottom, float thickness, vec2 wind,
                        vec3 frequency, vec2 forms, int samples, float extinction,
                        float density, float grazing) {
    if (samples == 0) return 1.0;
    float stride = thickness * 0.35;
    float depth = 0.0;
    if (grazing > 0.0) {
        // Near sunrise the light path runs almost parallel to the layer. Integrate
        // a local linear density profile along the light axis instead of marching
        // the same long, nearly horizontal column at every camera-ray sample.
        float path = min(stride * float(samples), (bottom + thickness - position.y) / max(0.001, uSunDirection.y));
        float probe = min(stride, path * 0.5);
        float nextDensity = densityAt(position + uSunDirection * probe, bottom, thickness, wind, frequency, forms, false);
        float tail = clamp(2.0 * nextDensity - density, 0.0, 1.0);
        depth = 0.5 * (probe * (density + nextDensity) + (path - probe) * (nextDensity + tail));
    }
    if (grazing < 1.0) {
        float marched = 0.0;
        for (int i = 0; i < 5; ++i) {
            if (i >= samples) break;
            position += uSunDirection * stride;
            if (position.y >= bottom + thickness || position.y <= bottom) break;
            marched += densityAt(position, bottom, thickness, wind, frequency, forms, false) * stride;
        }
        depth = mix(marched, depth, grazing);
    }
    // A small diffuse term models light returning from nearby parts of the cloud.
    return mix(0.17, 1.0, exp(-depth * extinction));
}

vec2 activeFormations() {
    return mix(formationWeights(uPreviousFormation), formationWeights(uFormation),
            clamp(uFormationMix, 0.0, 1.0));
}

float volumeThickness(vec2 forms) {
    return max(uCloudThickness, 4.0) * (1.0 + dot(forms, vec2(-0.45, 0.35)));
}

vec3 volumeFrequency(vec2 forms) {
    float scale = max(uScale, 0.15);
    return (vec3(0.0057, 0.017, 0.0057) / scale)
            * (vec3(1.0) - forms.x * vec3(0.28, 0.38, 0.14) - forms.y * vec3(0.31, 0.17, 0.27));
}

float volumeExtinction(vec2 forms) {
    return uDensity * mix(0.122, 0.145, max(forms.y, uRain * 0.7));
}

#ifdef DASH_CLOUD_SHADOW_MAP
void main() {
    vec2 forms = activeFormations();
    float thickness = volumeThickness(forms);
    vec3 frequency = volumeFrequency(forms);
    vec2 wind = vec2(5.1, 2.4) * (uTime * uSpeed);
    // This map is defined on the cloud's bottom plane. Each texel integrates the
    // same volume used by the sky, along the path a sun ray takes to that point.
    vec2 base = uShadowOrigin + vUv * uShadowSpan;
    const int samples = 12;
    float stride = thickness / float(samples);
    float opticalDepth = 0.0;
    for (int i = 0; i < samples; ++i) {
        float h = (float(i) + 0.5) * stride;
        vec2 xz = base + uSunSlope * h;
        vec3 point = vec3(xz.x, uCloudAltitude + h, xz.y);
        opticalDepth += densityAt(point, uCloudAltitude, thickness, wind, frequency, forms, false);
    }
    float rayStride = stride * sqrt(1.0 + dot(uSunSlope, uSunSlope));
    float opacity = 1.0 - exp(-opticalDepth * volumeExtinction(forms) * rayStride);
    FragColor = vec4(opacity, 0.0, 0.0, 1.0);
}
#else
void main() {
    vec3 ray = viewRay();
    vec2 forms = activeFormations();
    float thickness = volumeThickness(forms);
    float bottom = uCloudAltitude;

    float start = 0.0;
    float finish = MAX_DISTANCE;
    if (abs(ray.y) < 0.0001) {
        if (uCameraHeight <= bottom || uCameraHeight >= bottom + thickness) {
            FragColor = vec4(0.0);
            return;
        }
    } else {
        float lower = (bottom - uCameraHeight) / ray.y;
        float upper = (bottom + thickness - uCameraHeight) / ray.y;
        start = max(start, min(lower, upper));
        finish = min(finish, max(lower, upper));
    }
    if (finish <= start || uDensity <= 0.0 || uCoverage <= 0.0) {
        FragColor = vec4(0.0);
        return;
    }

    vec3 frequency = volumeFrequency(forms);
    vec2 wind = vec2(5.1, 2.4) * (uTime * uSpeed);
    vec3 origin = vec3(uCameraXZ.x, uCameraHeight, uCameraXZ.y);
    int steps = clamp(uCloudSteps, 4, 64);
    int lights = clamp(uLightSteps, 0, 5);
    float stride = (finish - start) / float(steps);
    // Direction-space jitter suppresses fixed march layers without changing per frame.
    float t = start + stride * mix(0.38, 0.62, hash(floor(ray * 512.0)));
    float extinction = volumeExtinction(forms);
    float day = smoothstep(-0.13, 0.20, uSunDirection.y);
    float solar = smoothstep(-0.085, 0.13, uSunDirection.y) * mix(1.0, 0.30, uRain);
    float grazing = smoothstep(0.24, 0.82, uCloudPresets.x) * (1.0 - smoothstep(0.09, 0.20, uSunDirection.y));
    float warm = 1.0 - smoothstep(-0.01, 0.32, uSunDirection.y);
    float mu = dot(ray, uSunDirection);
    float phase = min(1.45, 0.57 + 2.0 * phaseHG(0.64, mu) + 0.26 * phaseHG(-0.32, mu));
    vec3 sunlight = mix(vec3(1.16, 1.10, 0.99), vec3(1.52, 0.69, 0.29), warm);
    vec3 skyLight = mix(vec3(0.040, 0.056, 0.103), vec3(0.58, 0.65, 0.79), day * mix(1.0, 0.63, uRain));
    sunlight *= mix(vec3(1.0), vec3(0.22, 0.19, 0.55), uAtmosphere.y);
    skyLight = mix(skyLight, vec3(0.07, 0.045, 0.16), uAtmosphere.y);
    skyLight += uLightning * uAtmosphere.x * vec3(0.6, 0.75, 1.0);
    float sunsetLight = warm * smoothstep(-0.15, 0.025, uSunDirection.y);
    skyLight = mix(skyLight, vec3(0.52, 0.28, 0.16) * mix(0.37, 1.0, day), sunsetLight * 0.76);
    if (uCloudPresets.x + uCloudPresets.y > 0.0) {
        vec3 rose = mix(vec3(0.235, 0.196, 0.20), vec3(0.355, 0.155, 0.145), uCloudPresets.z);
        vec3 gold = mix(vec3(0.36, 0.32, 0.27), vec3(0.80, 0.37, 0.15), uCloudPresets.z);
        float base = max(0.0, 1.0 - uCloudPresets.x - uCloudPresets.y);
        skyLight = skyLight * base + rose * uCloudPresets.x * (1.0 - 0.56 * uRain)
                + vec3(0.004, 0.011, 0.053) * uCloudPresets.y;
        sunlight = sunlight * base + gold * uCloudPresets.x;
    }
    vec3 accumulated = vec3(0.0);
    float transmittance = 1.0;
    bool details = steps > 12;
    for (int i = 0; i < 64; ++i) {
        if (i >= steps || transmittance < 0.015) break;
        vec3 point = origin + ray * t;
        float density = densityAt(point, bottom, thickness, wind, frequency, forms, details);
        float distanceFade = 1.0 - smoothstep(1400.0, MAX_DISTANCE, t);
        if (density > 0.001 && distanceFade > 0.001) {
            float height = clamp((point.y - bottom) / thickness, 0.0, 1.0);
            float shadow = solar > 0.01
                    ? lightThroughCloud(point, bottom, thickness, wind, frequency, forms, lights, extinction,
                                        density, grazing)
                    : 0.0;
            vec3 lit = skyLight * (0.43 + 0.67 * height)
                    + sunlight * (0.84 * phase * shadow * solar);
            lit *= mix(1.0, mix(0.64, 0.89, height), forms.y);
            float alpha = 1.0 - exp(-density * extinction * stride * distanceFade);
            accumulated += transmittance * alpha * lit;
            transmittance *= 1.0 - alpha;
        }
        t += stride;
    }
    float visibility = uCloudPresets.x + uCloudPresets.y > 0.0 ? uCloudPresets.w : 1.0;
    // In clear weather, forward scattering washes out cloud edges near the rising sun.
    visibility *= 1.0 - uCloudPresets.x * (1.0 - uRain) * (0.23 + 0.68 * smoothstep(0.5, 1.0, mu));
    FragColor = vec4(accumulated, 1.0 - transmittance) * visibility;
}
#endif
