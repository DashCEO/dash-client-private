#version 330 core

in vec2 vUv;
out vec4 FragColor;

uniform mat4 uInverseProjection;
uniform mat4 uInverseView;
uniform vec3 uSunDirection;
uniform float uCameraHeight;
uniform float uTime;
uniform sampler2D uCloudTexture;
uniform int uHasClouds;
uniform int uStars;
uniform int uAtmosphereSteps;
uniform float uHaze;
uniform float uExposure;
uniform float uRain;
uniform vec3 uAtmosphere;
uniform float uLightning;
uniform float uOpacity;

const float PI = 3.14159265;
// Lengths are in kilometres. These coefficients are spectral, per kilometre.
const float PLANET = 6360.0;
const float ATMOSPHERE = 6460.0;
const vec3 RAYLEIGH = vec3(0.005802, 0.013558, 0.033100);
const vec3 OZONES = vec3(0.00065, 0.00188, 0.000085);
const float MOLECULE_HEIGHT = 8.0;
const float AEROSOL_HEIGHT = 1.25;

vec3 viewRay() {
    vec3 view = (uInverseProjection * vec4(vUv * 2.0 - 1.0, 1.0, 1.0)).xyz;
    return normalize(mat3(uInverseView) * normalize(view));
}

float upperExit(vec3 origin, vec3 ray) {
    float b = dot(origin, ray);
    return -b + sqrt(max(0.0, b * b + ATMOSPHERE * ATMOSPHERE - dot(origin, origin)));
}

float chapman(float scale, float height, float mu) {
    float curvature = 2.0 * scale / (PLANET + height);
    return 2.0 * scale / max(0.0001, mu + sqrt(mu * mu + curvature));
}

float phaseMie(float g, float mu) {
    float d = max(1.0 + g * g - 2.0 * g * mu, 0.004);
    return (1.0 - g * g) / (4.0 * PI * d * sqrt(d));
}

vec3 opticalExtinction(float molecules, float aerosols, float ozone, float haze) {
    return RAYLEIGH * molecules + vec3(mix(0.0023, 0.0092, haze)) * aerosols + OZONES * ozone;
}

float hash2(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float starField(vec2 u, vec2 grid, float threshold, float twinkle) {
    vec2 samplePos = u * grid;
    vec2 cell = floor(samplePos);
    float random = hash2(cell);
    vec2 offset = vec2(hash2(cell + 19.0), hash2(cell + 43.0)) * 0.52 - 0.26;
    vec2 local = fract(samplePos) - 0.5 - offset;
    float radius = mix(0.035, 0.090, pow(random, 6.0));
    float feather = clamp(length(fwidth(samplePos)) * 0.48, 0.03, 0.26);
    float brightness = smoothstep(threshold, 1.0, random);
    float pulse = 0.88 + 0.12 * sin(twinkle + random * 28.0);
    return (1.0 - smoothstep(radius, radius + feather, length(local))) * brightness * pulse;
}

vec3 rainySky(vec3 clear, float daylight, float dayHorizon) {
    float gray = dot(clear, vec3(0.22, 0.68, 0.10));
    vec3 rainy = mix(vec3(gray) * vec3(0.72, 0.78, 0.86),
            vec3(0.16, 0.18, 0.22) * (0.14 + 0.72 * daylight), 0.45 + 0.20 * dayHorizon);
    return mix(clear, rainy, clamp(uRain, 0.0, 1.0) * 0.83);
}

vec3 atmosphere(vec3 ray) {
    float rise = ray.y;
    vec3 airRay = normalize(vec3(ray.x, max(ray.y, 0.0001), ray.z));
    float mu = dot(airRay, uSunDirection);
    float daylight = smoothstep(-0.15, 0.22, uSunDirection.y);
    float twilight = exp(-abs(uSunDirection.y) * 4.9);
    float sunSide = 0.25 + 0.75 * pow(max(0.0, mu), 3.0);
    vec3 groundFog = mix(vec3(0.014, 0.018, 0.038), vec3(0.23, 0.30, 0.39), daylight);
    groundFog += vec3(0.11, 0.035, 0.008) * twilight * sunSide;
    // The lower hemisphere is fog, so it does not need the atmosphere integration.
    if (rise <= -0.32) return rainySky(groundFog, daylight, 1.0);

    float observerHeight = clamp(0.07 + (uCameraHeight - 64.0) * 0.0025, 0.012, 3.5);
    vec3 observer = vec3(0.0, PLANET + observerHeight, 0.0);
    float pathLength = upperExit(observer, airRay);
    int steps = clamp(uAtmosphereSteps, 2, 14);
    float viewMol = 0.0;
    float viewAir = 0.0;
    float viewOzone = 0.0;
    vec3 scatteredR = vec3(0.0);
    vec3 scatteredM = vec3(0.0);
    float rayleighPhase = 3.0 * (1.0 + mu * mu) / (16.0 * PI);
    float miePhase = phaseMie(0.76, mu);
    float haze = clamp(uHaze, 0.0, 1.0);

    // Quadratic sample spacing resolves the dense lower atmosphere at small step counts.
    for (int i = 0; i < 14; ++i) {
        if (i >= steps) break;
        float edge = float(i) / float(steps);
        float next = float(i + 1) / float(steps);
        float delta = (next * next - edge * edge) * pathLength;
        vec3 point = observer + airRay * (edge * edge * pathLength + delta * 0.5);
        float radius = length(point);
        float h = max(0.0, radius - PLANET);
        float mol = exp(-h / MOLECULE_HEIGHT);
        float air = exp(-h / AEROSOL_HEIGHT);
        float ozone = max(0.0, 1.0 - abs(h - 24.0) / 15.0);
        viewMol += mol * delta * 0.5;
        viewAir += air * delta * 0.5;
        viewOzone += ozone * delta * 0.5;

        float sunMu = dot(point / radius, uSunDirection);
        float horizon = sqrt(max(0.0, 1.0 - PLANET * PLANET / (radius * radius)));
        float light = smoothstep(-horizon - 0.012, -horizon + 0.012, sunMu);
        if (light > 0.001) {
            float sunAltitude = max(-0.018, sunMu);
            float sunMol = mol * chapman(MOLECULE_HEIGHT, h, sunAltitude);
            float sunAir = air * chapman(AEROSOL_HEIGHT, h, sunAltitude);
            float sunOzone = 13.0 / max(0.22, sunMu + 0.25);
            vec3 attenuation = exp(-opticalExtinction(viewMol + sunMol, viewAir + sunAir,
                    viewOzone + sunOzone, haze)) * light;
            scatteredR += attenuation * (mol * delta);
            scatteredM += attenuation * (air * delta);
        }
        viewMol += mol * delta * 0.5;
        viewAir += air * delta * 0.5;
        viewOzone += ozone * delta * 0.5;
    }

    vec3 color = 11.0 * (RAYLEIGH * rayleighPhase * scatteredR
            + mix(0.0020, 0.0076, haze) * miePhase * scatteredM);
    float dayHorizon = exp(-max(rise, 0.0) * mix(8.0, 3.2, haze));
    color += mix(vec3(0.003, 0.007, 0.019), vec3(0.053, 0.087, 0.149), daylight);
    color += vec3(0.25, 0.075, 0.018) * twilight * dayHorizon * sunSide;
    color += vec3(0.076, 0.106, 0.141) * dayHorizon * daylight * (0.50 + haze);
    color *= mix(vec3(1.0), vec3(0.73, 0.91, 1.15), daylight * smoothstep(0.05, 0.65, rise));

    float solarHeight = uSunDirection.y;
    float sunVisible = smoothstep(-0.051, 0.015, solarHeight) * smoothstep(-0.023, 0.016, rise);
    float disk = smoothstep(cos(0.0145), cos(0.0090), dot(ray, uSunDirection));
    vec3 solarColor = mix(vec3(1.0, 0.32, 0.072), vec3(1.0, 0.93, 0.77),
            smoothstep(-0.03, 0.28, solarHeight));
    color += (disk * 3.3 + pow(max(0.0, mu), 48.0) * 0.19) * solarColor * sunVisible;

    if ((uStars != 0 || uAtmosphere.y > 0.001) && (solarHeight < 0.04 || uAtmosphere.y > 0.001) && rise > 0.0) {
        vec2 angular = vec2(atan(ray.z, ray.x) / (2.0 * PI) + 0.5,
                asin(clamp(ray.y, -1.0, 1.0)) / PI + 0.5);
        float stars = starField(angular, vec2(780.0, 390.0), 0.970, uTime * 0.87)
                + starField(angular + vec2(0.17, 0.0), vec2(410.0, 205.0), 0.992, uTime * 0.61) * 1.80;
        float darkness = max(uAtmosphere.y, 1.0 - smoothstep(-0.17, 0.04, solarHeight)) * smoothstep(0.02, 0.18, rise);
        color += vec3(0.72, 0.84, 1.0) * stars * darkness * 0.72;
    }

    // Preserve the horizon fog color at sea level and soften the lower sky hemisphere.
    return rainySky(mix(groundFog, color, smoothstep(-0.32, 0.015, rise)), daylight, dayHorizon);
}

void main() {
    vec3 ray = viewRay();
    vec3 color = atmosphere(ray);
    if (uAtmosphere.y > 0.001) {
        float horizon = exp(-abs(ray.y) * 3.0);
        vec3 cosmic = mix(vec3(0.018, 0.011, 0.070), vec3(0.15, 0.034, 0.23), horizon);
        float nebula = pow(max(0.0, sin(ray.x * 4.0 + sin(ray.z * 3.0) + ray.y * 5.0)), 5.0);
        cosmic += nebula * vec3(0.075, 0.031, 0.16) * smoothstep(-0.2, 0.6, ray.y);
        // Keep the same angular stars in the cosmic palette, including during daytime.
        vec2 angular = vec2(atan(ray.z, ray.x) / (2.0 * PI) + 0.5,
                asin(clamp(ray.y, -1.0, 1.0)) / PI + 0.5);
        float stars = starField(angular, vec2(780.0, 390.0), 0.970, uTime * 0.87)
                + starField(angular + vec2(0.17, 0.0), vec2(410.0, 205.0), 0.992, uTime * 0.61) * 1.8;
        cosmic += vec3(0.72, 0.84, 1.0) * stars * smoothstep(0.02, 0.18, ray.y) * 0.72;
        color = mix(color, cosmic, uAtmosphere.y);
    }
    vec3 storm = mix(color * vec3(0.55, 0.67, 0.86), vec3(0.09, 0.12, 0.18), 0.34);
    storm += uLightning * vec3(0.65, 0.80, 1.0);
    color = mix(color, storm, uAtmosphere.x * 0.72);
    if (uHasClouds != 0) {
        vec4 cloud = texture(uCloudTexture, vUv);
        color = cloud.rgb + color * (1.0 - cloud.a);
    }
    // The scene target expects display-encoded RGB. Tonemap both light paths together.
    color = 1.0 - exp(-max(color, vec3(0.0)) * max(uExposure, 0.05));
    FragColor = vec4(pow(color, vec3(1.0 / 2.2)), uOpacity);
}
