package com.dash.client.client.render;

import com.dash.client.DashClient;
import com.dash.client.client.DashConfigSession;
import com.dash.client.client.SaveMode;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;

/** Persists local rendering preferences and publishes snapshots for the render passes. */
public final class DashGraphicsSettings {
    private static final String FILE_NAME = "dash-client-graphics.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long MAX_BYTES = 16 * 1024L;
    private static volatile Values values = new Values();
    private static boolean dirty;

    private DashGraphicsSettings() {}

    public enum Preset { LOW, MEDIUM, HIGH, ULTRA, CUSTOM }

    public enum Formation { CUMULUS, LAYERED, STORM }

    public enum Quality {
        LOW(.55F, 30), MEDIUM(.75F, 60), HIGH(1.0F, 90), ULTRA(1.25F, 120);

        private final float resolutionScale;
        private final int frameRate;

        Quality(float resolutionScale, int frameRate) {
            this.resolutionScale = resolutionScale;
            this.frameRate = frameRate;
        }

        public float resolutionScale() {
            return resolutionScale;
        }

        public int frameRate() {
            return frameRate;
        }
    }

    public enum Flag {
        SKY, CLOUDS, CLOUD_SHADOWS, STARS, POST_PROCESSING, BLOOM;

        public boolean enabled(Values value) {
            return switch (this) {
                case SKY -> value.sky;
                case CLOUDS -> value.clouds;
                case CLOUD_SHADOWS -> value.shadows;
                case STARS -> value.stars;
                case POST_PROCESSING -> value.postProcessing;
                case BLOOM -> value.bloom;
            };
        }
    }

    public enum Tuning {
        DENSITY(0, 1, .65F), COVERAGE(0, 1, .48F), SPEED(0, 2.5F, .90F),
        ALTITUDE(90, 350, 180), SCALE(.5F, 2.5F, 1),
        RESOLUTION(.25F, 1, .60F), HAZE(0, 1, .45F);

        private final float minimum;
        private final float maximum;
        private final float initial;

        Tuning(float minimum, float maximum, float initial) {
            this.minimum = minimum;
            this.maximum = maximum;
            this.initial = initial;
        }

        public float value(Values values) {
            return switch (this) {
                case DENSITY -> values.density;
                case COVERAGE -> values.coverage;
                case SPEED -> values.speed;
                case ALTITUDE -> values.altitude;
                case SCALE -> values.scale;
                case RESOLUTION -> values.resolution;
                case HAZE -> values.haze;
            };
        }

        public double position(Values values) {
            return (value(values) - minimum) / (maximum - minimum);
        }

        private float constrain(float value) {
            return Float.isFinite(value) ? Math.clamp(value, minimum, maximum) : initial;
        }
    }

    public static final class Values implements Cloneable {
        private boolean sky = true;
        private boolean clouds = true;
        private boolean shadows = true;
        private boolean stars = true;
        private boolean bloom = true;
        private boolean postProcessing = true;
        private Preset preset = Preset.HIGH;
        private Formation formation = Formation.CUMULUS;
        private Quality cloudQuality = Quality.HIGH;
        private Quality scattering = Quality.HIGH;
        private Quality geometryQuality = Quality.HIGH;
        private float density = Tuning.DENSITY.initial;
        private float coverage = Tuning.COVERAGE.initial;
        private float speed = Tuning.SPEED.initial;
        private float altitude = Tuning.ALTITUDE.initial;
        private float scale = Tuning.SCALE.initial;
        private float resolution = Tuning.RESOLUTION.initial;
        private float haze = Tuning.HAZE.initial;

        private Values() {}

        public boolean sky() { return sky; }
        public boolean clouds() { return clouds; }
        public boolean shadows() { return shadows; }
        public boolean stars() { return stars; }
        public boolean bloom() { return bloom; }
        public boolean postProcessing() { return postProcessing; }
        public Preset preset() { return preset; }
        public Formation formation() { return formation; }
        public Quality cloudQuality() { return cloudQuality; }
        public Quality scattering() { return scattering; }
        public Quality geometryQuality() { return geometryQuality; }
        public float density() { return density; }
        public float coverage() { return coverage; }
        public float speed() { return speed; }
        public float altitude() { return altitude; }
        public float scale() { return scale; }
        public float resolution() { return resolution; }
        public float haze() { return haze; }

        private Values copy() {
            // A shallow copy suffices because all members are primitives or enums.
            try {
                return (Values) clone();
            } catch (CloneNotSupportedException error) {
                throw new AssertionError(error);
            }
        }

        private void sanitize() {
            if (preset == null) preset = Preset.CUSTOM;
            if (formation == null) formation = Formation.CUMULUS;
            if (cloudQuality == null) cloudQuality = Quality.HIGH;
            if (scattering == null) scattering = Quality.HIGH;
            if (geometryQuality == null) geometryQuality = Quality.HIGH;
            density = Tuning.DENSITY.constrain(density);
            coverage = Tuning.COVERAGE.constrain(coverage);
            speed = Tuning.SPEED.constrain(speed);
            altitude = Tuning.ALTITUDE.constrain(altitude);
            scale = Tuning.SCALE.constrain(scale);
            resolution = Tuning.RESOLUTION.constrain(resolution);
            haze = Tuning.HAZE.constrain(haze);
        }
    }

    public static Values current() {
        return values;
    }

    public static void toggle(Flag flag) {
        change(next -> {
            switch (flag) {
                case SKY -> next.sky = !next.sky;
                case CLOUDS -> next.clouds = !next.clouds;
                case CLOUD_SHADOWS -> next.shadows = !next.shadows;
                case STARS -> next.stars = !next.stars;
                case POST_PROCESSING -> next.postProcessing = !next.postProcessing;
                case BLOOM -> next.bloom = !next.bloom;
            }
        }, flag == Flag.BLOOM || flag == Flag.POST_PROCESSING);
    }

    public static void adjust(Tuning field, double position) {
        float value = (float) (field.minimum + Math.clamp(position, 0, 1) * (field.maximum - field.minimum));
        value = field.constrain(field == Tuning.ALTITUDE ? Math.round(value) : Math.round(value * 100) / 100F);
        if (field.value(values) == value) {
            return;
        }
        float adjusted = value;
        change(next -> {
            switch (field) {
                case DENSITY -> next.density = adjusted;
                case COVERAGE -> next.coverage = adjusted;
                case SPEED -> next.speed = adjusted;
                case ALTITUDE -> next.altitude = adjusted;
                case SCALE -> next.scale = adjusted;
                case RESOLUTION -> next.resolution = adjusted;
                case HAZE -> next.haze = adjusted;
            }
        }, true);
    }

    public static void setFormation(Formation formation) {
        change(next -> next.formation = formation, true);
    }

    public static void setCloudQuality(Quality quality) {
        change(next -> next.cloudQuality = quality, true);
    }

    public static void setScattering(Quality quality) {
        change(next -> next.scattering = quality, true);
    }

    public static void setGeometryQuality(Quality quality) {
        change(next -> next.geometryQuality = quality, true);
    }

    public static void applyPreset(Preset preset) {
        change(next -> {
            next.preset = preset;
            if (preset == Preset.CUSTOM) {
                return;
            }
            Quality quality = Quality.valueOf(preset.name());
            next.cloudQuality = quality;
            next.scattering = quality;
            next.geometryQuality = quality;
            next.resolution = switch (preset) {
                case LOW -> .30F;
                case MEDIUM -> .45F;
                case HIGH -> .60F;
                case ULTRA -> .80F;
                case CUSTOM -> next.resolution;
            };
            next.postProcessing = preset != Preset.LOW;
            next.bloom = preset == Preset.HIGH || preset == Preset.ULTRA;
        }, false);
    }

    private static void change(Consumer<Values> editor, boolean custom) {
        Values next = values.copy();
        editor.accept(next);
        if (custom) {
            next.preset = Preset.CUSTOM;
        }
        values = next;
        dirty = true;
    }

    public static void load() {
        try {
            Path file = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
            if (!Files.isRegularFile(file)) {
                return;
            }
            if (Files.size(file) > MAX_BYTES) {
                throw new IOException("Graphics settings exceed the size limit");
            }
            try (var reader = Files.newBufferedReader(file)) {
                Values loaded = GSON.fromJson(reader, Values.class);
                if (loaded != null) {
                    loaded.sanitize();
                    values = loaded;
                }
            }
            dirty = false;
        } catch (IOException | RuntimeException error) {
            DashClient.LOGGER.warn("Could not read Dash graphics settings", error);
        }
    }

    public static void save() {
        if (!dirty) {
            return;
        }
        Path temporary = null;
        try {
            Path target = DashConfigSession.fileForSave(FILE_NAME);
            if (target == null) {
                return;
            }
            if (!SaveMode.isPaused()) {
                Files.createDirectories(target.getParent());
            }
            temporary = Files.createTempFile(target.getParent(), "dash-graphics-", ".tmp");
            try (var writer = Files.newBufferedWriter(temporary)) {
                GSON.toJson(values, writer);
            }
            DashConfigSession.checkWrite();
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException | RuntimeException error) {
            DashClient.LOGGER.warn("Could not save Dash graphics settings", error);
        } finally {
            if (temporary != null) {
                try {
                    DashConfigSession.discardTemporary(temporary);
                } catch (IOException | SecurityException error) {
                    DashClient.LOGGER.debug("Could not remove temporary graphics settings", error);
                }
            }
        }
    }
}
