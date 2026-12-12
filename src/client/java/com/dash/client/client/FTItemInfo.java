package com.dash.client.client;

import java.util.List;

/** Immutable client-observable item information. NaN means that the server did not supply a value. */
public record FTItemInfo(FTItemRegistry.Kind kind, String name, String itemId, String confidence,
                         List<Property> properties, List<String> lore, double radius, double duration,
                         String availability) {
    public FTItemInfo {
        properties = List.copyOf(properties);
        lore = List.copyOf(lore);
    }

    public record Property(String label, String value, String source) {}

    public boolean recognized() {
        return kind != FTItemRegistry.Kind.UNKNOWN;
    }

    static FTItemInfo empty() {
        return new FTItemInfo(FTItemRegistry.Kind.UNKNOWN, "", "minecraft:air", "Unknown", List.of(),
                List.of(), Double.NaN, Double.NaN, "Unknown");
    }
}
