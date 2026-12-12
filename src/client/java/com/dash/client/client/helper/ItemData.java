package com.dash.client.client.helper;

import java.util.List;

/** Immutable client-observable item information. NaN means that the server did not supply a value. */
public record ItemData(ItemRegistry.Kind kind, String name, String itemId, String confidence,
                         List<Property> properties, List<String> lore, double radius, double duration,
                         String availability) {
    public ItemData {
        properties = List.copyOf(properties);
        lore = List.copyOf(lore);
    }

    public record Property(String label, String value, String source) {}

    public boolean recognized() {
        return kind != ItemRegistry.Kind.UNKNOWN;
    }

    public static ItemData empty() {
        return new ItemData(ItemRegistry.Kind.UNKNOWN, "", "minecraft:air", "Unknown", List.of(),
                List.of(), Double.NaN, Double.NaN, "Unknown");
    }
}
