package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Properties;
import org.slf4j.Logger;

final class CombatSuiteSettings {
    enum Feature {
        AUTO_ARMOR, AUTO_GAPPLE, AUTO_POTION, FAST_BOW, NO_FRIEND_DAMAGE, TAPE_MOUSE, AUTO_EXPLOSION
    }

    enum Option {
        ARMOR_STATIONARY("armorStationary", 1, 0, 1),
        APPLE_HEALTH("appleHealth", 16, 4, 20),
        POTION_EFFECTS("potionEffects", 0, 0, 15),
        POTION_HEALTH("potionHealth", 12, 1, 20),
        TOTEM_HEALTH_HALVES("totemHealthHalves", 8, 2, 40),
        TOTEM_RESTORE("totemRestore", 0, 0, 1),
        TOTEM_PREFER_PLAIN("totemPreferPlain", 0, 0, 1),
        TOTEM_SKIP_FOOD("totemSkipFood", 0, 0, 1),
        TOTEM_HAND("totemHand", 0, 0, 1),
        TOTEM_ABSORPTION("totemAbsorption", 0, 0, 1),
        TOTEM_SKIP_COOLDOWN("totemSkipCooldown", 1, 0, 1),
        TOTEM_KEEP_FIREWORK("totemKeepFirework", 0, 0, 1),
        TOTEM_FALL("totemFall", 1, 0, 1),
        TOTEM_ELYTRA("totemElytra", 0, 0, 1),
        TOTEM_ELYTRA_HEALTH_HALVES("totemElytraHealthHalves", 20, 0, 40),
        TOTEM_HAZARDS("totemHazards", 0, 0, 7),
        TOTEM_TNT_RANGE_HALVES("totemTntRangeHalves", 12, 2, 32),
        BOW_CHARGE_TICKS("bowChargeTicks", 20, 3, 20),
        CLICK_INTERVAL_MS("clickIntervalMs", 1000, 200, 5000),
        CLICK_BUTTON("clickButton", 0, 0, 1),
        CLICK_SKIP_WHILE_USING("clickSkipWhileUsing", 1, 0, 1);

        final String key;
        final int initial;
        final int min;
        final int max;

        Option(String key, int initial, int min, int max) {
            this.key = key;
            this.initial = initial;
            this.min = min;
            this.max = max;
        }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final EnumMap<Option, Integer> options = new EnumMap<>(Option.class);
    private static final EnumSet<Feature> enabled = EnumSet.noneOf(Feature.class);

    private CombatSuiteSettings() {}

    static boolean enabled(Feature feature) {
        return enabled.contains(feature);
    }

    static boolean active(Feature feature) {
        return enabled(feature) && !SaveMode.isPaused();
    }

    static void toggle(Feature feature) {
        if (!SaveMode.isPaused() && !enabled.remove(feature)) enabled.add(feature);
    }

    static boolean on(Option option) {
        return get(option) != 0;
    }

    static int get(Option option) {
        return options.getOrDefault(option, option.initial);
    }

    static boolean set(Option option, int value) {
        if (SaveMode.isPaused() || value < option.min || value > option.max) return false;
        int previous = get(option);
        if (value == previous) return true;
        options.put(option, value);
        if (save()) return true;
        options.put(option, previous);
        return false;
    }

    static void load() {
        options.clear();
        Path file = InventoryBindSupport.configFile("dash-combat-suite.properties");
        if (!Files.isRegularFile(file)) return;
        try (var reader = Files.newBufferedReader(file)) {
            Properties data = new Properties();
            data.load(reader);
            for (Option option : Option.values()) {
                String raw = data.getProperty(option.key);
                if (raw == null) continue;
                try {
                    options.put(option, Math.clamp(Integer.parseInt(raw), option.min, option.max));
                } catch (NumberFormatException exception) {
                    LOGGER.warn("Invalid Dash combat setting {}; using default", option.key);
                }
            }
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read Dash combat settings", exception);
        }
    }

    private static boolean save() {
        Path file = InventoryBindSupport.configFile("dash-combat-suite.properties");
        Path temporary = null;
        try {
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), "dash-combat-suite-", ".tmp");
            Properties data = new Properties();
            for (Option option : Option.values()) data.setProperty(option.key, Integer.toString(get(option)));
            try (var writer = Files.newBufferedWriter(temporary)) {
                data.store(writer, "Dash combat settings");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            LOGGER.warn("Could not save Dash combat settings", exception);
            return false;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.debug("Could not remove temporary Dash combat settings", exception);
                }
            }
        }
    }
}
