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
uniform vec2 uDawnDirection;
uniform vec4 uSkyPresets; // sunrise/night weights, sunrise/night colour saturation
uniform vec3 uHazeStars;  // sunrise haze, night haze, night star intensity
uniform float uLightning;
uniform vec3 uBolt;
uniform vec4 uBoltLines[22];
uniform vec2 uBoltShape[22];
uniform float uOpacity;
uniform int uPackLayer;
uniform vec3 uPackClouds; // sunrise and night colour strength, sunrise warmth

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

float starField(vec2 u, vec2 grid, float threshold, float twinkle, float glowScale) {
    vec2 samplePos = u * grid;
    vec2 cell = floor(samplePos);
    float random = hash2(cell);
    float feather = clamp(length(fwidth(samplePos)) * 0.48, 0.012, 0.26);
    if (random < threshold) return 0.0;
    vec2 offset = vec2(hash2(cell + 19.0), hash2(cell + 43.0)) * 0.52 - 0.26;
    vec2 local = fract(samplePos) - 0.5 - offset;
    float radius = glowScale > 0.0 ? mix(0.010, 0.043, hash2(cell + 6.1)) * glowScale
                                   : mix(0.035, 0.090, pow(random, 6.0));
    float brightness = smoothstep(threshold, 1.0, random);
    float pulse = 0.88 + 0.12 * sin(twinkle + random * 28.0);
    float r = length(local);
    float core = 1.0 - smoothstep(radius, radius + feather, r);
    // Keep each halo inside the jittered cell so adjacent stars never leave tile seams.
    float halo = glowScale > 0.0 ? 0.16 * (1.0 - smoothstep(0.0, 0.235 * glowScale, r)) : 0.0;
    return (core + halo * halo * 6.0) * brightness * pulse;
}

float angularStars(vec3 ray) {
    vec2 angular = vec2(atan(ray.z, ray.x) / (2.0 * PI) + 0.5,
            asin(clamp(ray.y, -1.0, 1.0)) / PI + 0.5);
    return starField(angular, vec2(780.0, 390.0), 0.970, uTime * 0.87, 0.0)
            + starField(angular + vec2(0.17, 0.0), vec2(410.0, 205.0), 0.992, uTime * 0.61, 0.0) * 1.80;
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
        float stars = angularStars(ray);
        float darkness = max(uAtmosphere.y, 1.0 - smoothstep(-0.17, 0.04, solarHeight)) * smoothstep(0.02, 0.18, rise);
        color += vec3(0.72, 0.84, 1.0) * stars * darkness * 0.72;
    }

    // Preserve the horizon fog color at sea level and soften the lower sky hemisphere.
    return rainySky(mix(groundFog, color, smoothstep(-0.32, 0.015, rise)), daylight, dayHorizon);
}

vec3 originalSky(vec3 ray) {
    vec3 color = atmosphere(ray);
    if (uAtmosphere.y > 0.001) {
        float horizon = exp(-abs(ray.y) * 3.0);
        vec3 cosmic = mix(vec3(0.018, 0.011, 0.070), vec3(0.15, 0.034, 0.23), horizon);
        float nebula = pow(max(0.0, sin(ray.x * 4.0 + sin(ray.z * 3.0) + ray.y * 5.0)), 5.0);
        cosmic += nebula * vec3(0.075, 0.031, 0.16) * smoothstep(-0.2, 0.6, ray.y);
        // Keep the same angular stars in the cosmic palette, including during daytime.
        float stars = angularStars(ray);
        cosmic += vec3(0.72, 0.84, 1.0) * stars * smoothstep(0.02, 0.18, ray.y) * 0.72;
        color = mix(color, cosmic, uAtmosphere.y);
    }
    vec3 storm = mix(color * vec3(0.55, 0.67, 0.86), vec3(0.09, 0.12, 0.18), 0.34);
    storm += uLightning * vec3(0.65, 0.80, 1.0);
    return mix(color, storm, uAtmosphere.x * 0.72);
}

// These are linear radiances, calibrated for the shared exposure curve below.
vec3 saturation(vec3 radiance, float amount) {
    float neutral = 1.0 - amount;
    return mix(radiance, vec3(dot(radiance, vec3(0.2126, 0.7152, 0.0722))), neutral * neutral);
}

vec3 sunriseSky(vec3 ray) {
    float y = max(0.0, ray.y);
    float mu = clamp(dot(ray.xy, uDawnDirection), -1.0, 1.0);
    float horizon = exp(-y * mix(10.0, 4.0, uHazeStars.x));
    float east = clamp(ray.x * inversesqrt(max(0.20, 1.0 - y * y)), 0.0, 1.0);
    float glow = pow(east, 9.0);
    vec3 zenith = mix(vec3(0.085, 0.060, 0.065), vec3(0.138, 0.085, 0.065), glow);
    vec3 haze = mix(vec3(0.92, 0.662, 0.79), vec3(1.18, 0.70, 0.27), sqrt(glow));
    vec3 gradient = mix(zenith, haze, horizon);
    // Two scattering lobes around the eastern sun, and a small, soft solar disc.
    float aureole = phaseMie(0.80, mu) * 0.285 + phaseMie(0.93, mu) * 0.078;
    float disk = smoothstep(cos(0.017), cos(0.0038), mu);
    float transmission = smoothstep(-0.095, -0.005, ray.y) * (1.0 - uRain * 0.94);
    vec3 sun = vec3(1.23, 0.279, 0.042) * aureole;
    sun += vec3(1.41, 0.21, 0.008) * exp(-y * 17.0) * glow;
    sun += vec3(2.6, 1.25, 0.36) * disk;
    gradient += sun * transmission;
    gradient = mix(haze, gradient, smoothstep(-0.16, 0.0, ray.y));
    return rainySky(saturation(gradient, uSkyPresets.z), 0.65, horizon);
}

vec3 midnightSky(vec3 ray) {
    float y = max(0.0, ray.y);
    float horizon = exp(-y * mix(25.0, 10.0, uHazeStars.y));
    vec3 sky = mix(vec3(0.000005, 0.00009, 0.01195), vec3(0.00015, 0.0034, 0.068), exp(-y * 3.4));
    sky = mix(sky, vec3(0.0041, 0.0181, 0.182), horizon);
    sky += vec3(0.00003, 0.00005, 0.003) * (0.5 + ray.z * 0.5) * (1.0 - horizon);
    sky = mix(vec3(0.006, 0.028, 0.234), sky, smoothstep(-0.075, 0.01, ray.y));
    sky = saturation(sky, uSkyPresets.w);
    if (uHazeStars.z > 0.0 && uRain < 0.999) {
        // Stereographic projection keeps the star discs round right down to
        // the horizon. Scale their radii by the same local projection factor.
        float scale = 1.0 / (1.0 + y);
        vec2 disk = ray.xz * scale;
        float faint = starField(disk, vec2(176.0), 0.9965, 0.47 * uTime, 0.0);
        float bright = starField(disk + vec2(0.21, 0.43), vec2(62.0), 0.992, 0.59 * uTime, scale);
        float beacon = starField(disk - vec2(0.1, 0.61), vec2(23.0), 0.956, 0.72 * uTime, scale);
        vec3 stars = vec3(0.28, 0.38, 0.60) * (faint * 0.16 + bright * 1.6);
        stars += vec3(1.65, 2.05, 1.21) * beacon * (0.30 + 1.32 * exp(-y * 5.5));
        sky += stars * uHazeStars.z * (1.0 - uRain) * smoothstep(-0.012, 0.046, ray.y);
    }
    return rainySky(sky, 0.0, horizon);
}

// Project the existing world-space lightning path onto the sky. The near geometry
// has already been depth-tested by the far-plane pass, including in shader packs.
vec3 boltLight(vec3 ray) {
    const float elevation = 0.47;
    vec3 facing = vec3(uBolt.x * cos(elevation), sin(elevation), uBolt.y * cos(elevation));
    vec3 side = vec3(uBolt.y, 0.0, -uBolt.x);
    float depth = dot(ray, facing);
    if (depth < 0.65) return vec3(0);
    vec2 p = vec2(dot(ray, side), dot(ray, cross(facing, side))) / depth;
    if (abs(p.y) > 0.40 || abs(p.x) > 0.75) return vec3(0);
    vec2 bloom = (p - vec2(0.0, 0.07)) / vec2(0.36, 0.17);
    vec3 light = vec3(0.07, 0.10, 0.22) * max(0.0, 1.0 - dot(bloom,bloom));
    float filament = 0.0;
    float halo = 0.0;
    for (int i = 0; i < 22; ++i) {
        vec2 delta = uBoltLines[i].zw - uBoltLines[i].xy;
        vec2 rel = p - uBoltLines[i].xy;
        float along = clamp(dot(rel, delta) / max(dot(delta, delta), 1e-9), 0.0, 1.0);
        float d = length(rel - delta * along) / uBoltShape[i].y;
        filament = max(filament, (1.0 - smoothstep(0.4, 1.85, d)) * uBoltShape[i].x);
        halo = max(halo, (1.0 - smoothstep(0.0, 6.5, d)) * uBoltShape[i].x);
    }
    return uBolt.z * (light + vec3(4.6, 5.5, 6.6) * filament + vec3(0.22, 0.49, 1.4) * halo);
}

// Iris already supplied sky radiance, cloud shapes, weather and celestial bodies.
// Output only the incremental light and bounded extinction. Blending computes
// out = dst * (1 - extinction) + light * (1 - dst), retaining the pack's highlights.
vec4 packAtmosphere(vec3 ray) {
    float altitude = max(0.0, ray.y);
    float horizon = exp(-altitude * 5.0);
    float clear = 1.0 - 0.72 * uRain;
    float above = smoothstep(-0.10, 0.08, ray.y);
    vec3 light = vec3(0.0);
    float extinction = 0.0;
    if (uSkyPresets.x > 0.0) {
        // Broad, directional scatter only. The solar disc and shafts come from Iris.
        float east = 0.5 + 0.5 * ray.x;
        float veil = mix(0.44, 1.0, horizon) * (0.62 + 0.38 * east);
        vec3 peach = mix(vec3(0.13, 0.036, 0.075), vec3(0.255, 0.105, 0.018),
                east * (0.5 + 0.5 * uPackClouds.z));
        light += uSkyPresets.x * clear * (peach * veil * uSkyPresets.z * (0.74 + 0.40 * uPackClouds.x)
                + vec3(0.042, 0.031, 0.037) * horizon * uHazeStars.x);
    }
    if (uSkyPresets.y > 0.0) {
        vec3 navy = mix(vec3(0.005, 0.010, 0.061), vec3(0.021, 0.038, 0.12), horizon);
        light += uSkyPresets.y * clear * (navy * uSkyPresets.w * (0.77 + 0.45 * uPackClouds.y)
                + vec3(0.011, 0.022, 0.06) * horizon * uHazeStars.y);
        extinction += 0.036 * uSkyPresets.y * uSkyPresets.w;
    }
    if (uAtmosphere.y > 0.0) {
        float band = sin(ray.x * 4.0 + sin(ray.z * 3.0) + ray.y * 5.0);
        float nebula = pow(max(0.0, band), 5.0) * above;
        light += uAtmosphere.y * clear * (vec3(0.038, 0.008, 0.085)
                + vec3(0.095, 0.011, 0.107) * (nebula + horizon));
    }
    float stars = uSkyPresets.y * uHazeStars.z + uAtmosphere.y * 0.78;
    if (stars > 0.0 && ray.y > 0.0 && uRain < 0.999) {
        float sparkle = 1.0 - exp(-angularStars(ray) * 1.65);
        light += vec3(0.54, 0.72, 1.0) * sparkle * stars * above * (1.0 - uRain);
    }
    light += uAtmosphere.z * clear * mix(vec3(0.082, 0.018, 0.099),
            vec3(0.235, 0.067, 0.018), horizon * (0.66 - 0.34 * ray.x));
    light += uAtmosphere.x * vec3(0.012, 0.024, 0.054);
    extinction += uAtmosphere.x * 0.10;
    light += vec3(0.38, 0.54, 0.81) * uLightning;
    if (uBolt.z > 0.0) light += 1.0 - exp(-boltLight(ray));
    return vec4(clamp(light, 0.0, 1.0), extinction);
}

void main() {
    vec3 ray = viewRay();
    if (uPackLayer != 0) {
        FragColor = packAtmosphere(ray);
        return;
    }
    float base = max(0.0, 1.0 - uSkyPresets.x - uSkyPresets.y);
    vec3 color = vec3(0.0);
    if (base > 0.00001) color += originalSky(ray) * base;
    if (uSkyPresets.x > 0.0) color += sunriseSky(ray) * uSkyPresets.x;
    if (uSkyPresets.y > 0.0) color += midnightSky(ray) * uSkyPresets.y;
    if (uHasClouds != 0) {
        vec4 cloud = texture(uCloudTexture, vUv);
        color = cloud.rgb + color * (1.0 - cloud.a);
    }
    if (uBolt.z > 0.0) color += boltLight(ray);
    // The scene target expects display-encoded RGB. Tonemap both light paths together.
    color = 1.0 - exp(-max(color, vec3(0.0)) * max(uExposure, 0.05));
    FragColor = vec4(pow(color, vec3(1.0 / 2.2)), uOpacity);
}
