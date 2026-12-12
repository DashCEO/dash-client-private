package com.dash.client.client;

/** Animated target geometry in entity-local coordinates. */
final class TargetEspEffects {
    private static final float PI = (float) Math.PI;
    private static final float TURN = 2.0f * PI;
    private static final int BOLT_POINTS = 15;
    private static final int ORBIT_POINTS = 56;
    private static final float MIN_OPACITY = 1.0f / 255.0f;

    // Called synchronously from the world render callback. No geometry needs to survive a draw.
    private static final float[] SAMPLES = new float[BOLT_POINTS * 4];

    interface Sink {
        void point(float x, float y, float z, float radius, float opacity);

        void segment(float ax, float ay, float az, float bx, float by, float bz,
                     float width, float fromOpacity, float toOpacity);

        default float visibility(float progress) {
            return 1.0f;
        }
    }

    private TargetEspEffects() {
    }

    static void render(TargetEsp.Style style, Sink sink, float time, float radius, float height,
                       float thickness, int density, int tail) {
        switch (style) {
            case RING -> band(sink, time, radius, height, thickness, density, tail, false);
            case TRIANGLE -> band(sink, time, radius, height, thickness, density, tail, true);
            case LIGHTNING -> lightning(sink, time, radius, height, thickness);
            case HELIX -> helix(sink, time, radius, height, thickness, density);
            case ORBIT -> orbits(sink, time, radius, height, thickness, tail);
            case EMBERS -> embers(sink, time, radius, height, thickness, density);
            case RUNES -> runes(sink, time, radius, thickness, density);
            case PULSE -> pulse(sink, time, radius, height, thickness, density);
            default -> { }
        }
    }

    private static void band(Sink sink, float time, float radius, float height, float thickness,
                             int density, int tail, boolean triangle) {
        int layers = tail == 0 ? 1 : Math.min(10, tail + 2);
        int sideSamples = Math.max(4, density / 3);
        int samples = triangle ? 3 * sideSamples : density;
        float peak = triangle ? 0.85f : 0.90f;
        for (int layer = 0; layer < layers; layer++) {
            float phase = layers == 1 ? time : time - 0.009f * tail * layer / (layers - 1);
            float oscillation = phase + 0.05f * noise(triangle ? 21 : 11, 0.7f * phase);
            float rotation = triangle ? 2.2f * TURN * phase + 0.65f * noise(22, 0.9f * phase)
                    : 3.0f * phase + 3.0f * noise(12, 0.6f * phase);
            int offset = layer * 4;
            SAMPLES[offset] = height * (0.5f - 0.5f * cos(TURN * oscillation));
            SAMPLES[offset + 1] = cos(rotation);
            SAMPLES[offset + 2] = sin(rotation);
        }

        float oldReferenceX = 0F;
        float oldReferenceY = 0F;
        float oldReferenceZ = 0F;
        for (int layer = 0; layer < layers; layer++) {
            int offset = layer * 4;
            float x = triangle ? radius * SAMPLES[offset + 1]
                    : radius * (1F + .045F * SAMPLES[offset + 2]);
            float y = SAMPLES[offset];
            float z = triangle ? radius * SAMPLES[offset + 2] : 0F;
            float spacingFactor = 1F;
            if (layer > 0) {
                float dx = x - oldReferenceX;
                float dy = y - oldReferenceY;
                float dz = z - oldReferenceZ;
                spacingFactor = Math.min(1F, (float) Math.sqrt(dx * dx + dy * dy + dz * dz) / (.3F * thickness));
            }
            float falloff = 1F - (float) layer / layers;
            SAMPLES[offset + 3] = peak * falloff * falloff * spacingFactor;
            oldReferenceX = x;
            oldReferenceY = y;
            oldReferenceZ = z;
        }

        for (int sample = 0; sample < samples; sample++) {
            float progress = (float) sample / samples;
            float opacity = peak * sink.visibility(progress);
            if (opacity < MIN_OPACITY) {
                continue;
            }

            float angle = triangle ? TURN * (sample / sideSamples) / 3.0f : TURN * progress;
            float cosAngle = cos(angle);
            float sinAngle = sin(angle);
            float cosDouble = cosAngle * cosAngle - sinAngle * sinAngle;
            float sinDouble = 2.0f * cosAngle * sinAngle;
            float sideFraction = (float) (sample % sideSamples) / sideSamples;
            float sideX = 1.0f - 1.5f * sideFraction;
            float sideZ = 0.8660254f * sideFraction;
            float localX = cosAngle * sideX - sinAngle * sideZ;
            float localZ = sinAngle * sideX + cosAngle * sideZ;
            float oldX = 0.0f;
            float oldY = 0.0f;
            float oldZ = 0.0f;
            float oldOpacity = opacity;

            for (int layer = 0; layer < layers; layer++) {
                int offset = layer * 4;
                float cosPhase = SAMPLES[offset + 1];
                float sinPhase = SAMPLES[offset + 2];
                float y = SAMPLES[offset];
                float x;
                float z;
                if (triangle) {
                    x = radius * (localX * cosPhase - localZ * sinPhase);
                    z = radius * (localX * sinPhase + localZ * cosPhase);
                } else {
                    float waveRadius = radius * (1.0f + 0.045f * (sinDouble * cosPhase + cosDouble * sinPhase));
                    x = waveRadius * cosAngle;
                    z = waveRadius * sinAngle;
                }

                if (layer == 0) {
                    sink.point(x, y, z, thickness * 0.5f, opacity);
                } else {
                    float dx = x - oldX;
                    float dy = y - oldY;
                    float dz = z - oldZ;
                    float spacing = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                    float nextOpacity = SAMPLES[offset + 3] * sink.visibility(progress);
                    if (spacing > 0.00001f && (oldOpacity >= MIN_OPACITY || nextOpacity >= MIN_OPACITY)) {
                        sink.segment(oldX, oldY, oldZ, x, y, z, thickness * 0.40f, oldOpacity, nextOpacity);
                    }
                    oldOpacity = nextOpacity;
                }
                oldX = x;
                oldY = y;
                oldZ = z;
            }
        }
    }

    private static void lightning(Sink sink, float time, float radius, float height, float thickness) {
        for (int arc = 0; arc < 6; arc++) {
            float clock = 8.0f * time + random(7717 * arc);
            int frame = (int) Math.floor(clock);
            float life = clock - frame;
            int seed = frame * 7919 + arc * 104729;
            float elevation = 0.1f + 0.8f * random(seed);
            float azimuth = TURN * random(seed + 3) + 0.5f * life;
            float direction = random(seed + 5) < 0.5f ? -1.0f : 1.0f;
            float span = direction * (1.6f + 2.0f * random(seed + 7));
            float flicker = (0.35f + 0.65f * sin(PI * life)) * sink.visibility(elevation);
            if (flicker < MIN_OPACITY) {
                continue;
            }

            for (int point = 0; point < BOLT_POINTS; point++) {
                float progress = (float) point / (BOLT_POINTS - 1);
                float angle = azimuth + span * progress + 0.32f * jitter(seed, point, 53, 191);
                float extent = radius * (0.90f + 0.42f * jitter(seed, point, 97, 313)
                        + 0.06f * noise(seed + point, 55.0f * time));
                int offset = point * 4;
                SAMPLES[offset] = extent * cos(angle);
                SAMPLES[offset + 1] = height * (elevation + 0.20f * jitter(seed, point, 17, 421)
                        + 0.025f * noise(seed + point * 5, 45.0f * time));
                SAMPLES[offset + 2] = extent * sin(angle);
                SAMPLES[offset + 3] = flicker * (0.25f + 0.75f * sin(PI * progress));
            }

            for (int point = 1; point < BOLT_POINTS; point++) {
                int from = (point - 1) * 4;
                int to = point * 4;
                boltSegment(sink, from, to, thickness * 0.575f, 0.20f);
                boltSegment(sink, from, to, thickness * 0.17f, 0.85f);
            }
            lightningBranch(sink, seed, radius, height, thickness, flicker);
        }
    }

    private static void boltSegment(Sink sink, int from, int to, float width, float brightness) {
        sink.segment(SAMPLES[from], SAMPLES[from + 1], SAMPLES[from + 2],
                SAMPLES[to], SAMPLES[to + 1], SAMPLES[to + 2], width,
                brightness * SAMPLES[from + 3], brightness * SAMPLES[to + 3]);
    }

    private static void lightningBranch(Sink sink, int seed, float radius, float height, float thickness,
                                        float flicker) {
        int junction = (3 + (int) (9.0f * random(seed + 13))) * 4;
        float originX = SAMPLES[junction];
        float originY = SAMPLES[junction + 1];
        float originZ = SAMPLES[junction + 2];
        float dx = originX - SAMPLES[junction - 4];
        float dz = originZ - SAMPLES[junction - 2];
        float length = (float) Math.sqrt(dx * dx + dz * dz);
        if (length < 0.00001f) {
            return;
        }

        float deflection = random(seed + 19) < 0.5f ? -0.9f : 0.9f;
        float sinTurn = sin(deflection);
        float cosTurn = cos(deflection);
        float directionX = (dx * cosTurn - dz * sinTurn) / length;
        float directionZ = (dx * sinTurn + dz * cosTurn) / length;
        float oldX = originX + radius * .20f * (random(seed) - .5f);
        float oldY = originY;
        float oldZ = originZ + radius * .20f * (random(seed) - .5f);
        float oldOpacity = 0.5f * flicker;
        for (int point = 1; point <= 3; point++) {
            float progress = point / 3.0f;
            float x = originX + radius * (0.85f * progress * directionX + 0.20f * (random(seed + point * 71) - 0.5f));
            float y = originY - 0.14f * progress * height;
            float z = originZ + radius * (0.85f * progress * directionZ + 0.20f * (random(seed + point * 83) - 0.5f));
            float opacity = 0.5f * flicker * (1.0f - progress);
            sink.segment(oldX, oldY, oldZ, x, y, z, thickness * 0.14f, oldOpacity, opacity);
            oldX = x;
            oldY = y;
            oldZ = z;
            oldOpacity = opacity;
        }
    }

    private static void helix(Sink sink, float time, float radius, float height, float thickness, int density) {
        int samples = Math.max(28, density / 4);
        float rotation = 0.90f * TURN * time + 0.55f * noise(31, 0.8f * time);
        float oldX = 0.0f;
        float oldY = 0.0f;
        float oldZ = 0.0f;
        float oldOpacity = 0.0f;
        for (int point = 0; point < samples; point++) {
            float progress = (float) point / (samples - 1);
            float extent = radius * (1.0f - 0.12f * progress + 0.09f * noise(32, 1.1f * time + 3.0f * progress));
            float angle = rotation + 2.2f * TURN * progress;
            float x = cos(angle) * extent;
            float y = progress * height;
            float z = sin(angle) * extent;
            float opacity = 0.8f * (0.45f + 0.55f * sin(PI * progress)) * sink.visibility(progress);
            if (point > 0 && (opacity >= MIN_OPACITY || oldOpacity >= MIN_OPACITY)) {
                sink.segment(oldX, oldY, oldZ, x, y, z, thickness * 0.30f, oldOpacity, opacity);
                sink.segment(-oldX, oldY, -oldZ, -x, y, -z, thickness * 0.30f, oldOpacity, opacity);
            }
            oldX = x;
            oldY = y;
            oldZ = z;
            oldOpacity = opacity;
        }
    }

    private static void orbits(Sink sink, float time, float radius, float height, float thickness, int tail) {
        float extent = 1.2f * radius;
        float centerY = 0.55f * height;
        int trailSamples = 3 * (tail + 4);
        for (int ring = 0; ring < 3; ring++) {
            float opacity = sink.visibility((ring + 0.9f) / 3.0f);
            if (opacity < MIN_OPACITY) {
                continue;
            }

            float azimuth = ring * PI / 3.0f + 0.30f * noise(41 + ring, 0.5f * time);
            float tilt = 1.0f + 0.22f * noise(51 + ring, 0.45f * time);
            float axisX = extent * cos(azimuth);
            float axisZ = extent * sin(azimuth);
            float normalX = -axisZ * cos(tilt);
            float normalY = -extent * sin(tilt);
            float normalZ = axisX * cos(tilt);
            float oldX = axisX;
            float oldY = centerY;
            float oldZ = axisZ;
            for (int point = 1; point <= ORBIT_POINTS; point++) {
                float angle = TURN * point / ORBIT_POINTS;
                float cosine = cos(angle);
                float sine = sin(angle);
                float x = axisX * cosine + normalX * sine;
                float y = centerY + normalY * sine;
                float z = axisZ * cosine + normalZ * sine;
                sink.segment(oldX, oldY, oldZ, x, y, z, thickness * 0.14f, opacity * 0.20f, opacity * 0.20f);
                oldX = x;
                oldY = y;
                oldZ = z;
            }

            float lead = TURN * time * (1.1f + 0.17f * ring) + 2.1f * ring + 0.9f * noise(61 + ring, 0.7f * time);
            for (int point = 0; point < trailSamples; point++) {
                float angle = lead - 0.032f * point;
                float cosine = cos(angle);
                float sine = sin(angle);
                float fade = 1.0f - (float) point / trailSamples;
                float glow = 0.35f * opacity * fade * fade;
                if (glow >= MIN_OPACITY) {
                    sink.point(axisX * cosine + normalX * sine, centerY + normalY * sine,
                            axisZ * cosine + normalZ * sine, thickness * (0.25f + 0.35f * fade), glow);
                }
            }
        }
    }

    private static void embers(Sink sink, float time, float radius, float height, float thickness, int density) {
        for (int point = 0; point < density; point++) {
            float life = fraction(0.35f * time + random(7919 * point));
            float opacity = 0.75f * sin(PI * life) * sink.visibility(life);
            if (opacity < MIN_OPACITY) {
                continue;
            }
            float angle = TURN * random(104729 * point) + 0.7f * life + 0.5f * noise(13 * point, 0.6f * time);
            float extent = radius * (0.25f + 0.8f * random(15486 * point)) + 0.07f * noise(29 * point, 0.9f * time + 2.0f * life);
            float size = thickness * (0.225f + 0.325f * random(32452 * point));
            sink.point(extent * cos(angle), 1.25f * life * height, extent * sin(angle), size, opacity);
        }
    }

    private static void runes(Sink sink, float time, float radius, float thickness, int density) {
        int arcSamples = Math.max(3, density / 24);
        float outerRotation = 0.30f * TURN * time + 0.35f * noise(71, 0.50f * time);
        float innerRotation = -0.45f * TURN * time + 0.30f * noise(72, 0.55f * time);
        runeRing(sink, arcSamples, 12, radius * 1.25f, thickness * 0.5f, outerRotation, 0.55f, 0.75f);
        runeRing(sink, arcSamples, 7, radius * 0.80f, thickness * 0.425f, innerRotation, 0.45f, 0.60f);
        int dots = Math.max(24, density / 2);
        for (int point = 0; point < dots; point++) {
            float progress = (float) point / dots;
            floorPoint(sink, radius, thickness * 0.275f, TURN * progress, 0.18f * sink.visibility(progress));
        }
    }

    private static void runeRing(Sink sink, int samples, int arcs, float radius, float size, float rotation,
                                 float coverage, float peak) {
        float step = TURN / arcs;
        for (int arc = 0; arc < arcs; arc++) {
            float opacity = peak * sink.visibility((float) arc / arcs);
            if (opacity < MIN_OPACITY) {
                continue;
            }
            float base = rotation + arc * step;
            for (int point = 0; point <= samples; point++) {
                floorPoint(sink, radius, size, base + step * coverage * point / samples, opacity);
            }
        }
    }

    private static void floorPoint(Sink sink, float radius, float size, float angle, float opacity) {
        if (opacity >= MIN_OPACITY) {
            sink.point(radius * cos(angle), 0.03f, radius * sin(angle), size, opacity);
        }
    }

    private static void pulse(Sink sink, float time, float radius, float height, float thickness, int density) {
        int samples = Math.max(24, density);
        for (int ring = 0; ring < 3; ring++) {
            float life = fraction(0.85f * time + ring / 3.0f + 0.05f * noise(91 + ring, 0.5f * time));
            float fade = 1.0f - life;
            float opacity = 0.80f * fade * fade * Math.min(1.0f, life * 5.0f) * sink.visibility(life);
            if (opacity < MIN_OPACITY) {
                continue;
            }
            float extent = radius * (0.30f + 1.60f * life);
            float y = 0.03f + 0.15f * life * height;
            float size = thickness * (0.50f - 0.175f * life);
            for (int point = 0; point < samples; point++) {
                float angle = TURN * point / samples;
                sink.point(extent * cos(angle), y, extent * sin(angle), size, opacity);
            }
        }
    }

    private static float jitter(int seed, int sample, int coarse, int fine) {
        return random(seed + sample * coarse) - 0.5f + 0.45f * (random(seed + sample * fine) - 0.5f);
    }

    private static float noise(int seed, float time) {
        int step = (int) Math.floor(time);
        float blend = time - step;
        blend *= blend * (3.0f - 2.0f * blend);
        float start = random(seed + step * 8191);
        float end = random(seed + (step + 1) * 8191);
        return 2.0f * (start + blend * (end - start)) - 1.0f;
    }

    private static float random(int seed) {
        int bits = seed ^ (seed >>> 16);
        bits *= 0x7feb352d;
        bits ^= bits >>> 15;
        bits *= 0x846ca68b;
        bits ^= bits >>> 16;
        return (bits >>> 8) * 0x1.0p-24f;
    }

    private static float fraction(float value) {
        return value - (float) Math.floor(value);
    }

    private static float cos(float angle) {
        return (float) Math.cos(angle);
    }

    private static float sin(float angle) {
        return (float) Math.sin(angle);
    }
}
