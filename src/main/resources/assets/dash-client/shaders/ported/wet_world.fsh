#version 150
// Adapted from the provided wet_world.fsh. Dash supplies the actual render matrices.
// Sampler0 is the resolved scene, Sampler1 the matching (unfiltered) world depth.
uniform mat4 uInvProjection;
uniform mat4 uProjection;
uniform mat4 uViewRot;
uniform vec4 uCameraPos;     // periodic origin and local skylight
uniform vec2 uScreen;
uniform vec4 uParams;        // reflection, wet darkening, seconds, fog limit
uniform vec2 uQualityParams; // geometry budget and precipitation
uniform vec4 uSky;           // celestial direction and the two atmosphere weights
uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

in vec2 texCoord;
out vec4 fragColor;

float getDither(vec2 coord) {
    return fract(52.9829189 * fract(dot(coord, vec2(0.06711056, 0.00583715))));
}

float hash21(vec2 p) {
    p = mod(p, 256.0);
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i), hash21(i + vec2(1.0, 0.0)), f.x),
        mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), f.x),
        f.y
    );
}

vec3 getViewPosFromRawDepth(vec2 uv, float d) {
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 clip = vec4(ndc, d * 2.0 - 1.0, 1.0);
    vec4 v = uInvProjection * clip;
    return v.xyz / max(abs(v.w), 0.00001);
}

float getViewZFromDepth(float d) {
    float clipZ = d * 2.0 - 1.0;
    float vz = uInvProjection[2][2] * clipZ + uInvProjection[3][2];
    float vw = uInvProjection[2][3] * clipZ + uInvProjection[3][3];
    return vz / max(abs(vw), 0.00001);
}

vec3 getNormalFromDepth(vec2 uv, vec3 viewPos, out float continuity) {
    vec2 texel = 1.0 / max(uScreen.xy, vec2(1.0));

    float dL = texture(Sampler1, clamp(uv - vec2(texel.x, 0.0), vec2(0.0001), vec2(0.9999))).r;
    float dR = texture(Sampler1, clamp(uv + vec2(texel.x, 0.0), vec2(0.0001), vec2(0.9999))).r;
    float dD = texture(Sampler1, clamp(uv - vec2(0.0, texel.y), vec2(0.0001), vec2(0.9999))).r;
    float dU = texture(Sampler1, clamp(uv + vec2(0.0, texel.y), vec2(0.0001), vec2(0.9999))).r;

    vec3 pL = getViewPosFromRawDepth(uv - vec2(texel.x, 0.0), dL);
    vec3 pR = getViewPosFromRawDepth(uv + vec2(texel.x, 0.0), dR);
    vec3 pD = getViewPosFromRawDepth(uv - vec2(0.0, texel.y), dD);
    vec3 pU = getViewPosFromRawDepth(uv + vec2(0.0, texel.y), dU);

    vec3 vL = viewPos - pL;
    vec3 vR = pR - viewPos;
    vec3 vD = viewPos - pD;
    vec3 vU = pU - viewPos;

    // A depth discontinuity is not a reflective plane. Use the four samples already
    // needed for the normal so alpha cutouts and leaf silhouettes do not sparkle.
    float pixelSize = max(0.0001, 2.0 * abs(viewPos.z * uInvProjection[1][1]) * texel.y);
    // At a step (path next to stone) a one-sided derivative is still valid.
    // Discard only isolated fragments that have no trustworthy neighbour on an axis.
    float gap = max(min(abs(vL.z), abs(vR.z)), min(abs(vU.z), abs(vD.z)));
    continuity = 1.0 - smoothstep(7.0, 18.0, gap / pixelSize);

    vec3 dX = (abs(vL.z) < abs(vR.z)) ? vL : vR;
    vec3 dY = (abs(vD.z) < abs(vU.z)) ? vD : vU;

    vec3 N = cross(dX, dY);
    float nLen = length(N);
    if (nLen > 1e-6) {
        N /= nLen;
    } else {
        N = normalize(-viewPos);
    }

    if (dot(N, viewPos) > 0.0) {
        N = -N;
    }
    return N;
}

vec2 getWaterWaves(vec2 p, float time, float speed, float quality) {
    float t = time * speed;
    vec2 dN = vec2(0.0);

    float w1 = sin(p.x * 2.5 + p.y * 1.8 + t * 3.2);
    float w2 = cos(p.x * -2.2 + p.y * 3.1 - t * 2.6);
    dN += vec2(w1 + w2, -w1 + w2) * 0.025;

    vec2 grid = fract(p * 2.5) - 0.5;
    vec2 id = floor(p * 2.5);
    float dropRand = hash21(id);
    float dropTime = fract(t * 1.5625 + dropRand);
    float dropDist = length(grid);
    float ring = sin(dropDist * 32.0 - dropTime * 16.0) * exp(-dropDist * 4.5) * (1.0 - dropTime);
    dN += (grid / max(dropDist, 0.001)) * ring * 0.030;

    if (quality >= 2.0) {
        float w3 = sin(p.x * 6.5 - p.y * 4.8 + t * 4.2);
        float w4 = cos(p.x * 5.8 + p.y * 7.2 - t * 3.5);
        dN += vec2(w3, w4) * 0.012;
    }
    return dN;
}


void main() {
    vec4 originalColor = texture(Sampler0, texCoord);
    fragColor = originalColor;
    float depthVal = texture(Sampler1, texCoord).r;
    if (depthVal >= 0.99999 || depthVal <= 0.0) return;

    vec3 viewPos = getViewPosFromRawDepth(texCoord, depthVal);
    float dist = length(viewPos);
    float fogEnd = uParams.w;
    if (dist >= fogEnd || -viewPos.z < 0.66) return;
    vec3 V_dir = viewPos / max(dist, 0.001);
    float continuity;
    vec3 N_view = getNormalFromDepth(texCoord, viewPos, continuity);
    if (continuity <= 0.001) return;
    vec3 N_world = normalize(mat3(uViewRot) * N_view);
    float ground = smoothstep(0.75, 0.96, N_world.y);
    float wall = smoothstep(0.955, 0.998, max(abs(N_world.x), abs(N_world.z)));
    if (ground + wall < 0.01) return;

    vec3 worldPos = uCameraPos.xyz + mat3(uViewRot) * viewPos;
    // Likely top faces (including slabs and paths). Reduce the response on vegetation,
    // near depth edges and away from the block grid. Keep vertical surfaces matte.
    float plane = abs(fract(worldPos.y * 16.0 + 0.5) - 0.5);
    float aligned = 1.0 - smoothstep(0.10, 0.32, plane);
    // The pack displaces the water plane below vanilla's 8/9 surface. Preserve its
    // reflection down to the wave troughs while keeping 15/16 dirt paths reflective.
    float y = fract(worldPos.y);
    float fluidPlane = smoothstep(0.782, 0.813, y) * (1.0 - smoothstep(0.900, 0.925, y));
    vec3 albedo = originalColor.rgb;
    vec3 hue = albedo / max(0.12, max(albedo.g, albedo.r));
    float leaf = smoothstep(0.07, 0.38, hue.g - hue.b) * smoothstep(-0.16, 0.08, hue.g - hue.r);
    float wetness = (0.22 * wall + ground * (0.25 + 0.75 * aligned) * (1.0 - fluidPlane))
                    * (1.0 - 0.72 * leaf) * continuity;
    float fade = (1.0 - smoothstep(fogEnd * 0.44, fogEnd, dist)) * smoothstep(0.66, 1.12, -viewPos.z);
    float strength = wetness * fade;
    if (strength < 0.003) return;
    float rain = clamp(uQualityParams.y, 0.0, 1.0);
    float qualityIdx = uQualityParams.x;
    if (wall > 0.0) {
        // Damp vertical masonry darkens, but does not hold a mirror-like puddle.
        fragColor.rgb = albedo * (1.0 - uParams.y * strength * 0.82);
        return;
    }
    vec2 tile = worldPos.xz;
    float patches = noise(tile * 2.0) * 0.73 + noise(tile * 7.0) * 0.27;
    float pool = smoothstep(0.25, 0.78, patches + rain * 0.09) * ground;
    vec3 perturbedN_view = N_view;
    if (ground > 0.05) {
        vec2 dN = vec2(noise(tile * 14.0), noise(tile.yx * 13.0 + 8.0)) - 0.5;
        dN *= mix(0.034, 0.007, pool);
        if (rain > 0.01 && pool > 0.02)
            dN += getWaterWaves(tile, uParams.z, 1.0, qualityIdx) * rain * pool * 0.48;
        vec3 perturbed = normalize(N_world + vec3(dN.x, 0.0, dN.y));
        perturbedN_view = normalize(transpose(mat3(uViewRot)) * perturbed);
    }
    vec3 R_view = reflect(V_dir, perturbedN_view);
    float NdotV = clamp(dot(-V_dir, perturbedN_view), 0.0, 1.0);
    float fresnel = 0.075 + 0.925 * pow(1.0 - NdotV, 3.5);
    float reflectivity = min(0.46, uParams.x * (fresnel * 0.85 + 0.10 * pool) * strength * (0.36 + 0.64 * pool));
    vec3 darkened = albedo * (1.0 - uParams.y * strength * (0.65 + 0.35 * patches));
    fragColor.rgb = darkened;
    if (reflectivity < 0.007) return;

    // Keep the ray budget bounded and concentrate samples near the reflecting block.
    int maxSteps = qualityIdx < 0.5 ? 10 : (qualityIdx < 1.5 ? 16 : (qualityIdx < 2.5 ? 24 : 32));
    int binarySteps = qualityIdx < 1.5 ? 3 : 4;
    float maxDist = min(fogEnd, 8.0 + 4.0 * qualityIdx);
    float stepSize = 0.13;
    float dither = getDither(gl_FragCoord.xy);

    vec3 hitColor = vec3(0.0);
    float hitAlpha = 0.0;

    vec3 rayOrigin = viewPos + perturbedN_view * 0.03;

    if (ground > 0.05 && reflectivity > 0.035 && R_view.z < 0.05) {
        float hitT = 0.0;
        vec2 finalHitUV = vec2(-1.0);
        bool foundHit = false;

        for (int i = 0; i < maxSteps; i++) {
            float lane = float(i) + dither + 0.5;
            float growth = (maxDist - 0.13 * float(maxSteps)) / float(maxSteps * maxSteps);
            float t = lane * (0.13 + growth * lane);
            stepSize = 0.13 + growth * (2.0 * lane - 1.0);
            if (t > maxDist) break;

            vec3 P_ray = rayOrigin + R_view * t;
            vec4 pClip = uProjection * vec4(P_ray, 1.0);
            if (pClip.w <= 0.001) break;

            vec3 pNdc = pClip.xyz / pClip.w;
            vec2 sUV = pNdc.xy * 0.5 + 0.5;

            if (sUV.x < 0.001 || sUV.x > 0.999 || sUV.y < 0.001 || sUV.y > 0.999 || pNdc.z < -1.0 || pNdc.z > 1.0) {
                break;
            }

            float dSamp = texture(Sampler1, sUV).r;
            if (dSamp >= 0.99999) {
                continue;
            }

            float sceneZ = getViewZFromDepth(dSamp);
            float depthDelta = sceneZ - P_ray.z;
            float dynamicThickness = max(stepSize * 1.5, 0.06 + 0.015 * t);

            if (depthDelta >= 0.0 && depthDelta < dynamicThickness) {
                float tMin = max(0.0, t - stepSize);
                float tMax = t;
                vec2 refinedUV = sUV;
                float lastSamp = dSamp;

                for (int b = 0; b < binarySteps; b++) {
                    float tMid = (tMin + tMax) * 0.5;
                    vec3 pMid = rayOrigin + R_view * tMid;
                    vec4 mClip = uProjection * vec4(pMid, 1.0);
                    if (mClip.w <= 0.001) break;

                    vec2 mUV = (mClip.xyz / mClip.w).xy * 0.5 + 0.5;
                    if (mUV.x < 0.001 || mUV.x > 0.999 || mUV.y < 0.001 || mUV.y > 0.999) break;

                    float mSamp = texture(Sampler1, mUV).r;
                    if (mSamp >= 0.99999) {
                        tMin = tMid;
                        continue;
                    }

                    float mSceneZ = getViewZFromDepth(mSamp);
                    float mDelta = mSceneZ - pMid.z;

                    if (mDelta >= 0.0) {
                        tMax = tMid;
                        refinedUV = mUV;
                        lastSamp = mSamp;
                    } else {
                        tMin = tMid;
                    }
                }

                vec3 hitViewPos = getViewPosFromRawDepth(refinedUV, lastSamp);
                vec3 hitRayPos = rayOrigin + R_view * tMax;
                float finalDelta = hitViewPos.z - hitRayPos.z;

                if (finalDelta >= -0.03 && finalDelta < dynamicThickness) {
                    vec2 uvDiff = abs(refinedUV - texCoord) * uScreen.xy;
                    if (length(uvDiff) < 3.5 && tMax < stepSize * 2.5) {
                        continue;
                    }

                    float hitContinuity;
                    vec3 hitNormal = getNormalFromDepth(refinedUV, hitViewPos, hitContinuity);
                    if (dot(hitNormal, R_view) >= -0.05 || hitContinuity < 0.08) {
                        continue;
                    }

                    finalHitUV = refinedUV;
                    hitT = tMax;
                    foundHit = true;
                    break;
                }
            }
        }

        if (foundHit && finalHitUV.x >= 0.0) {
            vec2 rough = vec2(0.94, 0.64) * (1.1 - pool) * min(3.5, hitT) / uScreen;
            vec2 side = vec2(rough.x, -rough.y);
            hitColor = texture(Sampler0, finalHitUV).rgb * 0.32
                     + (texture(Sampler0, finalHitUV - rough).rgb + texture(Sampler0, finalHitUV + rough).rgb
                     +  texture(Sampler0, finalHitUV - side).rgb + texture(Sampler0, finalHitUV + side).rgb) * 0.17;

            float screenFade = smoothstep(0.0, 0.10, finalHitUV.x) * (1.0 - smoothstep(0.90, 1.0, finalHitUV.x)) *
                               smoothstep(0.0, 0.10, finalHitUV.y) * (1.0 - smoothstep(0.90, 1.0, finalHitUV.y));
            float rayDistFade = 1.0 - smoothstep(maxDist * 0.65, maxDist, hitT);
            float facingFade = 1.0 - smoothstep(-0.25, 0.05, R_view.z);

            hitAlpha = screenFade * rayDistFade * facingFade;
        }
    }

    // Sky for rays leaving the frame. The scene itself already contains the active fog.
    vec3 R_world = normalize(mat3(uViewRot) * R_view);
    vec2 sun = mix(uSky.xy, vec2(0.99756, 0.06976), uSky.z);
    float day = smoothstep(-0.13, 0.18, sun.y) * (1.0 - uSky.w);
    float height = sqrt(clamp(R_world.y, 0.0, 1.0));
    vec3 horizon = mix(vec3(0.105, 0.150, 0.270), vec3(0.73, 0.81, 0.88), day);
    horizon = mix(horizon, vec3(1.00, 0.73, 0.52), uSky.z);
    vec3 zenith = mix(vec3(0.036, 0.052, 0.14), vec3(0.32, 0.56, 0.82), day);
    vec3 environment = mix(horizon, zenith, height);
    float direct = pow(max(dot(R_world, vec3(sun, 0.0)), 0.0), 88.0);
    environment += vec3(1.0, 0.84, 0.63) * direct * ground * day;
    environment *= mix(0.68, 1.0, 1.0 - rain);
    environment = mix(darkened, environment, smoothstep(0.08, 0.92, uCameraPos.w));
    vec3 reflected = mix(environment, hitColor, hitAlpha);
    fragColor = vec4(mix(darkened, reflected, reflectivity), originalColor.a);
}
