package com.dash.client.client.helper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/** Local data definitions only: registration cannot run code, download data or use an item. */
public final class ItemRegistry {
    public enum Kind {
        UNKNOWN, TRAP, SLAB, REVEALING_DUST, DISORIENTATION, GODS_AURA, FREEZE_SNOWBALL,
        FIREBALL, TALISMAN, SPHERE, ENCHANTMENT, EVENT, KEY, MODIFIER, MINE, DUNGEON, CHEST
    }

    /** All supplied selectors must match. Contains selectors are literal, case-insensitive text. */
    public record Rule(String id, Kind kind, String itemId, List<String> nameContains,
                       List<String> loreContains, String customDataKey, String customDataValue,
                       double radius, double duration, String source,
                       List<ItemData.Property> properties, Set<String> disabledModes) {
        public Rule {
            id = bounded(id, 96);
            if (id.isBlank() || kind == null || kind == Kind.UNKNOWN) throw new IllegalArgumentException("Rule ID and kind required");
            itemId = bounded(itemId, 160);
            if (!itemId.isBlank() && Identifier.tryParse(itemId) == null) throw new IllegalArgumentException("Invalid base item ID");
            nameContains = tokens(nameContains);
            loreContains = tokens(loreContains);
            customDataKey = bounded(customDataKey, 256);
            customDataValue = bounded(customDataValue, 256);
            source = bounded(source, 512);
            if (customDataKey.isBlank() != customDataValue.isBlank()) throw new IllegalArgumentException("Custom data key and value required together");
            if (nameContains.isEmpty() && itemId.isBlank() && customDataKey.isBlank()) throw new IllegalArgumentException("Identity selector required");
            // A renamed vanilla item must never become a confirmed server item through its name alone.
            if (loreContains.isEmpty() && customDataKey.isBlank()) throw new IllegalArgumentException("Lore or exact custom data evidence required");
            radius = measured(radius, 512);
            duration = measured(duration, 86400);
            if ((Double.isFinite(radius) || Double.isFinite(duration) || !properties.isEmpty() || !disabledModes.isEmpty()) && source.isBlank()) {
                throw new IllegalArgumentException("Mechanic values require a documented source");
            }
            if (properties.size() > 32 || disabledModes.size() > 128) throw new IllegalArgumentException("Too many rule values");
            final String documentedSource = source;
            properties = properties.stream().map(p -> new ItemData.Property(bounded(p.label(), 96),
                    bounded(p.value(), 256), bounded(p.source().isBlank() ? documentedSource : p.source(), 512))).toList();
            var modes = new LinkedHashSet<String>();
            for (String mode : disabledModes) modes.add(normalize(bounded(mode, 64)));
            disabledModes = Set.copyOf(modes);
        }

        boolean matches(String baseItem, String name, List<String> lore, CompoundTag data) {
            if (!itemId.isBlank() && !itemId.equals(baseItem)) return false;
            String n = normalize(name);
            if (nameContains.stream().anyMatch(token -> !n.contains(token))) return false;
            for (String token : loreContains) {
                if (lore.stream().noneMatch(line -> normalize(line).contains(token))) return false;
            }
            return customDataKey.isBlank() || customValue(data, customDataKey).equals(customDataValue);
        }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_RULES = 128;
    private static volatile List<Rule> fileRules = List.of();
    private static volatile List<Rule> registeredRules = List.of();
    private static final AtomicLong revision = new AtomicLong();
    private static volatile String currentMode = "";
    private static volatile String loadStatus = "No local registry loaded";

    private ItemRegistry() {}

    public static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-ft-items.json");
    }

    public static synchronized void reload() {
        Path file = file();
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            fileRules = List.of();
            loadStatus = "Built-in classification; no local registry";
            revision.incrementAndGet();
            return;
        }
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 262144) {
                throw new IOException("Registry must be a regular file of at most 256 KiB");
            }
            JsonObject json;
            try (var reader = Files.newBufferedReader(file)) {
                json = JsonParser.parseReader(reader).getAsJsonObject();
            }
            if (json.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unsupported registry version");
            JsonArray entries = json.getAsJsonArray("rules");
            if (entries == null || entries.size() > MAX_RULES) throw new IllegalArgumentException("Invalid rule count");
            Map<String, Rule> checked = new LinkedHashMap<>();
            for (var element : entries) {
                JsonObject value = element.getAsJsonObject();
                List<ItemData.Property> properties = new ArrayList<>();
                if (value.has("properties")) {
                    JsonArray list = value.getAsJsonArray("properties");
                    if (list.size() > 32) throw new IllegalArgumentException("Too many properties");
                    for (var entry : list) {
                        var p = entry.getAsJsonObject();
                        properties.add(new ItemData.Property(string(p, "label"), string(p, "value"), string(p, "source")));
                    }
                }
                Rule rule = new Rule(string(value, "id"), Kind.valueOf(string(value, "kind").toUpperCase(Locale.ROOT)),
                        string(value, "itemId"), strings(value, "nameContains"), strings(value, "loreContains"),
                        string(value, "customDataKey"), string(value, "customDataValue"),
                        number(value, "radius"), number(value, "duration"), string(value, "source"), properties,
                        Set.copyOf(strings(value, "disabledModes")));
                if (checked.put(rule.id(), rule) != null) throw new IllegalArgumentException("Duplicate rule ID");
            }
            fileRules = List.copyOf(checked.values());
            loadStatus = "Loaded " + fileRules.size() + " local rule(s)";
            revision.incrementAndGet();
        } catch (IOException | RuntimeException exception) {
            // Keep the last good definitions and the original file. Invalid edits cannot erase a working registry.
            loadStatus = "Registry error: " + exception.getClass().getSimpleName() + "; previous rules retained";
            LOGGER.warn("FT Helper could not load local item registry; previous rules retained", exception);
        }
    }

    public static synchronized void register(Rule rule) {
        var next = new LinkedHashMap<String, Rule>();
        for (var old : registeredRules) next.put(old.id(), old);
        next.put(rule.id(), rule);
        if (next.size() > MAX_RULES) throw new IllegalArgumentException("Too many registered rules");
        registeredRules = List.copyOf(next.values());
        revision.incrementAndGet();
    }

    public static List<Rule> rules() {
        var result = new ArrayList<>(registeredRules);
        result.addAll(fileRules);
        return List.copyOf(result);
    }

    public static Rule match(String itemId, String name, List<String> lore, CompoundTag data) {
        for (var rule : registeredRules) if (rule.matches(itemId, name, lore, data)) return rule;
        for (var rule : fileRules) if (rule.matches(itemId, name, lore, data)) return rule;
        return null;
    }

    public static void setMode(String mode) {
        String next = normalize(bounded(mode, 64));
        if (!next.equals(currentMode)) {
            currentMode = next;
            revision.incrementAndGet();
        }
    }

    public static String mode() { return currentMode; }
    public static long revision() { return revision.get(); }
    public static String loadStatus() { return loadStatus; }

    static String customValue(CompoundTag data, String path) {
        if (data == null || path.isBlank()) return "";
        String[] parts = path.split("\\.", -1);
        if (parts.length > 8) return "";
        Tag current = data;
        for (String part : parts) {
            if (part.isEmpty() || !(current instanceof CompoundTag compound)) return "";
            current = compound.get(part);
            if (current == null) return "";
        }
        return current.asString().orElseGet(() -> currentNumber(data, path));
    }

    private static String currentNumber(CompoundTag data, String path) {
        Tag current = data;
        for (String part : path.split("\\.")) current = ((CompoundTag) current).get(part);
        return current.asNumber().map(Object::toString).orElse("");
    }

    public static String normalize(String value) {
        return ItemRegistry.plain(value == null ? "" : value).toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    public static String bounded(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cc}&&[^\\n\\t]]", "").strip();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    public static String plain(String value) {
        return value == null ? "" : value.replaceAll("(?i)§[0-9A-FK-ORX]", "");
    }

    private static List<String> tokens(List<String> values) {
        if (values.size() > 16) throw new IllegalArgumentException("Too many selector tokens");
        return values.stream().map(v -> normalize(bounded(v, 160))).filter(v -> !v.isBlank()).toList();
    }

    private static double measured(double value, double max) {
        if (Double.isNaN(value)) return Double.NaN;
        if (!Double.isFinite(value) || value <= 0 || value > max) throw new IllegalArgumentException("Invalid mechanic value");
        return value;
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static double number(JsonObject object, String key) {
        return !object.has(key) || object.get(key).isJsonNull() ? Double.NaN : object.get(key).getAsDouble();
    }

    private static List<String> strings(JsonObject object, String key) {
        if (!object.has(key)) return List.of();
        JsonArray values = object.getAsJsonArray(key);
        if (values.size() > 128) throw new IllegalArgumentException("Too many registry entries");
        var result = new ArrayList<String>();
        for (var value : values) result.add(value.getAsString());
        return result;
    }
}
