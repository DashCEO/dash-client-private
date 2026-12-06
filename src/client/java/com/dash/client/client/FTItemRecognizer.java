package com.dash.client.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/** Reads synchronized ItemStack data; classification does not assert that a server mechanic is enabled. */
public final class FTItemRecognizer {
    private static final int MAX_LORE_LINES = 48;
    private static final int MAX_PROPERTIES = 96;
    private static final Pattern RADIUS = Pattern.compile(
            "^(?:радиус(?: действия)?|радіус(?: дії)?|(?:effect )?radius)\\s*[:=]\\s*([0-9]+(?:[.,][0-9]+)?)\\s*(?:блок(?:а|ов|ів|и)?|blocks?|м|m)\\s*[.!]?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DURATION = Pattern.compile(
            "^(?:длительность(?: действия)?|продолжительность|тривалість(?: дії)?|duration)\\s*[:=]\\s*([0-9]+(?:[.,][0-9]+)?)\\s*(сек(?:унд[аы]?)?\\.?|с|s|seconds?|хв(?:илин[аи]?)?\\.?|мин(?:ут[аы]?)?\\.?|m|minutes?)\\s*[.!]?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DIMENSIONS = Pattern.compile(
            "^(?:размер\\s*\\(ш[xх×]в[xх×]г\\)|розмір\\s*\\(ш[xх×]в[xх×]г\\)|(?:dimensions|size)\\s*\\(w[xх×]h[xх×]d\\))\\s*[:=]\\s*([0-9]+)\\s*[xх×]\\s*([0-9]+)\\s*[xх×]\\s*([0-9]+)\\s*(?:блок(?:а|ов|ів|и)?|blocks?)?\\s*[.!]?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern ENCHANTMENT_LINE = Pattern.compile(
            "^([\\p{L}][\\p{L} '\\-’]{2,64})\\s+(I|II|III|IV|V|VI|VII|VIII|IX|X|[1-9][0-9]?)(?:\\s*[:—–-]\\s*(.{1,160}))?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX = Pattern.compile("^[•◆◇★☆»›|\\s]+|[•◆◇|\\s]+$");
    private static final List<Hint> HINTS = List.of(
            hint(FTItemRegistry.Kind.TRAP, "трапка|трапки|ловушка|пастка|trap"),
            hint(FTItemRegistry.Kind.SLAB, "пласт|slab"),
            hint(FTItemRegistry.Kind.REVEALING_DUST, "явная пыль|явна пиль|revealing dust"),
            hint(FTItemRegistry.Kind.DISORIENTATION, "дезориентация|дизориентация|дезорієнтація|disorientation"),
            hint(FTItemRegistry.Kind.GODS_AURA, "божья аура|божа аура|god's aura|gods aura"),
            hint(FTItemRegistry.Kind.FREEZE_SNOWBALL, "снежок[- ]заморозка|сніжок[- ]заморозка|freeze snowball|freezing snowball"),
            hint(FTItemRegistry.Kind.FIREBALL, "огненный шар|огненный смерч|вогняна куля|fireball"),
            hint(FTItemRegistry.Kind.TALISMAN, "талисман|талісман|talisman"),
            hint(FTItemRegistry.Kind.SPHERE, "сфера|sphere"),
            hint(FTItemRegistry.Kind.KEY, "ключ|key"),
            hint(FTItemRegistry.Kind.MODIFIER, "модификатор|модифікатор|modifier"),
            hint(FTItemRegistry.Kind.MINE, "шахта|рудник|mine"),
            hint(FTItemRegistry.Kind.DUNGEON, "данж|подземелье|підземелля|dungeon"),
            hint(FTItemRegistry.Kind.CHEST, "мистический сундук|містична скриня|специальный сундук|special chest"),
            hint(FTItemRegistry.Kind.EVENT, "ивент|событие|івент|подія|сезонный|сезонний|event|seasonal")
    );

    private FTItemRecognizer() {}

    public static FTItemInfo inspect(ItemStack stack) {
        return inspect(stack, FTItemRegistry.mode());
    }

    public static FTItemInfo inspect(ItemStack stack, String mode) {
        if (stack == null || stack.isEmpty()) return FTItemInfo.empty();
        String name = clean(stack.getHoverName().getString());
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        var lore = new ArrayList<String>();
        var componentLore = stack.get(DataComponents.LORE);
        if (componentLore != null) {
            for (var line : componentLore.lines()) {
                if (lore.size() == MAX_LORE_LINES) break;
                String value = clean(line.getString());
                if (!value.isBlank()) lore.add(value);
            }
        }
        var properties = new ArrayList<FTItemInfo.Property>();
        CompoundTag data = null;
        var custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom != null && !custom.isEmpty()) {
            data = custom.copyTag();
            if (data.sizeInBytes() > 32768) {
                data = null;
                add(properties, "Custom data", "Too large to inspect (limit 32 KiB)", "Component");
            }
        }
        var modifiers = stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        var enchantments = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        var storedEnchantments = stack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
        boolean customEnchant = false;
        boolean enchantmentLore = false;
        for (var entry : modifiers.modifiers()) {
            if (properties.size() >= 32) break;
            var m = entry.modifier();
            double amount = m.amount();
            String value = (amount >= 0 ? "+" : "") + String.format(Locale.ROOT, "%.3f", amount)
                    + " " + m.operation().name() + " [" + entry.slot().getSerializedName() + "]";
            add(properties, Component.translatable(entry.attribute().value().getDescriptionId()).getString(), value, "Attribute: " + m.id());
        }
        for (var component : List.of(enchantments, storedEnchantments)) {
            for (var entry : component.entrySet()) {
                String key = entry.getKey().getRegisteredName();
                customEnchant |= !key.startsWith("minecraft:");
                add(properties, clean(entry.getKey().value().description().getString()), Integer.toString(entry.getIntValue()),
                        "Enchantment component: " + key);
                if (!key.startsWith("minecraft:")) add(properties, "Enchantment properties", "Unknown", "Server description not supplied: " + key);
            }
        }
        var model = stack.get(DataComponents.ITEM_MODEL);
        var customModel = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        if (model != null) add(properties, "Item model", model.toString(), "Component");
        if (customModel != null) {
            add(properties, "Custom model", "floats=" + limited(customModel.floats()) + "; strings="
                    + limited(customModel.strings()) + "; flags=" + limited(customModel.flags())
                    + "; colors=" + limited(customModel.colors()), "Component");
        }

        double radius = Double.NaN;
        double duration = Double.NaN;
        boolean radiusConflict = false;
        boolean durationConflict = false;
        String[] dimensionsValue = null;
        boolean dimensionsConflict = false;
        for (String line : lore) {
            String plain = PREFIX.matcher(line).replaceAll("");
            var r = RADIUS.matcher(plain);
            if (r.matches()) {
                double number = positive(r.group(1), 512);
                if (Double.isFinite(radius) && radius != number) radiusConflict = true;
                if (Double.isFinite(number)) radius = number;
            }
            var d = DURATION.matcher(plain);
            if (d.matches()) {
                String unit = d.group(2).toLowerCase(Locale.ROOT);
                double number = positive(d.group(1), 86400);
                if (unit.startsWith("мин") || unit.startsWith("хв") || unit.equals("m") || unit.startsWith("minute")) number *= 60;
                if (number > 86400) number = Double.NaN;
                if (Double.isFinite(duration) && duration != number) durationConflict = true;
                if (Double.isFinite(number)) duration = number;
            }
            var dimensions = DIMENSIONS.matcher(plain);
            if (dimensions.matches()) {
                boolean valid = true;
                for (int i = 1; i <= 3; i++) valid &= Double.isFinite(positive(dimensions.group(i), 128));
                if (valid) {
                    String[] next = {dimensions.group(1), dimensions.group(2), dimensions.group(3)};
                    if (dimensionsValue != null && !java.util.Arrays.equals(dimensionsValue, next)) dimensionsConflict = true;
                    dimensionsValue = next;
                }
            }
            var enchant = ENCHANTMENT_LINE.matcher(plain);
            if (enchant.matches()) {
                enchantmentLore = true;
                add(properties, "Lore enchantment: " + enchant.group(1), enchant.group(2)
                        + (enchant.group(3) == null ? " — Unknown" : " — " + enchant.group(3)), "Lore");
            }
            if (FTItemRegistry.normalize(plain).matches("(?:скин|skin)\\s*:.*")) {
                add(properties, "Trap Skin", plain.substring(plain.indexOf(':') + 1).strip(), "Lore");
            }
            add(properties, "Lore", line, "Item description");
        }
        if (radiusConflict) radius = Double.NaN;
        if (durationConflict) duration = Double.NaN;
        if (dimensionsValue != null && !dimensionsConflict) {
            String[] axes = {"width", "height", "depth"};
            for (int i = 0; i < 3; i++) add(properties, axes[i], dimensionsValue[i], "Lore (explicit W×H×D axes)");
        }
        var rule = FTItemRegistry.match(itemId, name, lore, data);
        FTItemRegistry.Kind kind = FTItemRegistry.Kind.UNKNOWN;
        String confidence = "Unknown";
        String availability = "Unknown";
        boolean hasAdditionalEvidence = !lore.isEmpty() || data != null || customModel != null
                || !modifiers.equals(stack.getPrototype().get(DataComponents.ATTRIBUTE_MODIFIERS))
                    && !modifiers.modifiers().isEmpty()
                || !enchantments.isEmpty() || !storedEnchantments.isEmpty();
        if (rule != null) {
            kind = rule.kind();
            confidence = "Local registry: " + rule.id();
            for (var property : rule.properties()) add(properties, property.label(), property.value(), "Local registry: " + property.source());
            if (!Double.isFinite(radius) && !radiusConflict) radius = rule.radius();
            if (!Double.isFinite(duration) && !durationConflict) duration = rule.duration();
            if (Double.isFinite(rule.radius()) || Double.isFinite(rule.duration())) {
                add(properties, "Registry source", rule.source(), "Local definition");
            }
            String selectedMode = FTItemRegistry.normalize(mode);
            if (!selectedMode.isBlank() && rule.disabledModes().contains(selectedMode)) {
                availability = "Disabled in mode " + FTItemRegistry.bounded(mode, 64) + " (local registry)";
            }
        } else if (hasAdditionalEvidence) {
            for (var hint : HINTS) {
                if (hint.name().matcher(FTItemRegistry.normalize(name)).find()) {
                    kind = hint.kind();
                    confidence = "Candidate: name + item metadata";
                    break;
                }
            }
            if (kind == FTItemRegistry.Kind.UNKNOWN && (customEnchant || enchantmentLore)) {
                kind = FTItemRegistry.Kind.ENCHANTMENT;
                confidence = customEnchant ? "Custom enchantment component" : "Candidate: enchantment lore";
            }
        }
        for (String line : lore) {
            String normalized = FTItemRegistry.normalize(line);
            if (normalized.matches(".*(?:недоступен|недоступно|отключен|запрещен|disabled|unavailable) (?:на этом режиме|в этом режиме|in this mode).*")) {
                availability = "Disabled (item lore)";
            }
        }
        if (radiusConflict) add(properties, "Radius", "Unknown (conflicting item values)", "Lore");
        else if (Double.isFinite(radius)) add(properties, "Radius", Double.toString(radius), "Explicit lore or documented registry");
        if (durationConflict) add(properties, "Duration", "Unknown (conflicting item values)", "Lore");
        else if (Double.isFinite(duration)) add(properties, "Duration", duration + " s", "Explicit lore or documented registry");
        if (data != null) appendDataKeys(data, "", properties, 0, new int[]{24});
        return new FTItemInfo(kind, name, itemId, confidence, properties, lore, radius, duration, availability);
    }

    private static void appendDataKeys(CompoundTag data, String prefix, List<FTItemInfo.Property> out, int depth, int[] budget) {
        if (depth > 4) return;
        for (var entry : data.entrySet()) {
            if (budget[0]-- <= 0) return;
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            Tag value = entry.getValue();
            if (value instanceof CompoundTag nested) appendDataKeys(nested, path, out, depth + 1, budget);
            else {
                String text = value.asString().orElseGet(() -> value.asNumber().map(Object::toString).orElse("type=" + value.getId()));
                add(out, FTItemRegistry.bounded(path, 160), FTItemRegistry.bounded(text, 160), "Custom data (raw, semantics Unknown)");
            }
        }
    }

    private static void add(List<FTItemInfo.Property> out, String label, String value, String source) {
        if (out.size() < MAX_PROPERTIES) out.add(new FTItemInfo.Property(FTItemRegistry.bounded(label, 160),
                FTItemRegistry.bounded(value, 256), FTItemRegistry.bounded(source, 512)));
    }

    private static String limited(List<?> values) {
        return FTItemRegistry.bounded(values.subList(0, Math.min(8, values.size())).toString(), 96);
    }

    private static String clean(String value) {
        return FTItemRegistry.bounded(FunTimeAuction.plain(value), 256);
    }

    private static double positive(String value, double max) {
        try {
            double number = Double.parseDouble(value.replace(',', '.'));
            return Double.isFinite(number) && number > 0 && number <= max ? number : Double.NaN;
        } catch (NumberFormatException exception) {
            return Double.NaN;
        }
    }

    private static Hint hint(FTItemRegistry.Kind kind, String words) {
        return new Hint(kind, Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + words + ")(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    private record Hint(FTItemRegistry.Kind kind, Pattern name) {}
}
