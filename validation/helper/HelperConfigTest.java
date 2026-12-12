package com.dash.client.client.helper;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Set;

/** Validates production config and rule constructors without writing user settings. */
public final class HelperConfigTest {
    private static int checks;
    private static final Gson JSON = new Gson();

    private static void require(boolean condition, String detail) {
        checks++;
        if (!condition) throw new AssertionError(detail);
    }

    private static void rejected(Runnable action, String detail) {
        boolean rejected = false;
        try { action.run(); } catch (RuntimeException expected) { rejected = true; }
        require(rejected, detail);
    }

    private static void invalidField(String field, Object value) {
        JsonObject json = JSON.toJsonTree(HelperConfig.defaults(false)).getAsJsonObject();
        json.add(field, JSON.toJsonTree(value));
        rejected(() -> HelperConfig.decode(json.toString()), "Reject invalid " + field);
    }

    public static void main(String[] args) {
        var defaults = HelperConfig.defaults(false);
        require(!defaults.enabled(), "No unsolicited helper activation");
        require(!defaults.trap().geometryKnown() && !defaults.slab().geometryKnown(), "Unknown server geometry must have no defaults");
        require(defaults.trap().cooldownSeconds() == 0 && defaults.slab().cooldownSeconds() == 0, "No invented server cooldowns");
        String encoded = JSON.toJson(defaults);
        require(HelperConfig.decode(encoded).equals(defaults), "All settings round-trip in a profile");
        invalidField("version", 2);
        invalidField("opacity", .81);
        invalidField("thickness", 0);
        invalidField("renderDistance", 129);
        invalidField("hudScale", 0);
        invalidField("hudOpacity", -1);
        invalidField("hudX", 1.1);
        invalidField("hudY", -.1);
        rejected(() -> HelperConfig.decode(" ".repeat(65537)), "Bound profile size before parsing");
        rejected(() -> new HelperConfig.Mechanic(Double.NaN, 0, 0, 0, HelperConfig.Anchor.PLAYER, HelperConfig.Shape.CIRCLE,
                "test evidence", 0, ""), "Reject NaN geometry");
        rejected(() -> new HelperConfig.Mechanic(65, 0, 0, 0, HelperConfig.Anchor.PLAYER, HelperConfig.Shape.CIRCLE,
                "test evidence", 0, ""), "Reject unbounded geometry");
        var undocumented = new HelperConfig.Mechanic(4, 0, 0, 0, HelperConfig.Anchor.PLAYER, HelperConfig.Shape.CIRCLE, "", 0, "");
        require(!undocumented.geometryKnown(), "Unsourced geometry cannot render");
        var unknownAnchor = new HelperConfig.Mechanic(4, 0, 0, 0, HelperConfig.Anchor.UNKNOWN, HelperConfig.Shape.CIRCLE, "synthetic test evidence", 0, "");
        require(!unknownAnchor.geometryKnown(), "An unknown center cannot be guessed");
        var verified = new HelperConfig.Mechanic(4, 0, 0, 0, HelperConfig.Anchor.PLAYER, HelperConfig.Shape.CIRCLE, "synthetic test evidence", 0, "");
        require(verified.geometryKnown(), "Explicit sourced geometry is usable");
        var box = new HelperConfig.Mechanic(0, 5, 5, 0, HelperConfig.Anchor.TARGET_BLOCK, HelperConfig.Shape.BOX, "synthetic test evidence", 0, "");
        require(box.geometryKnown(), "A confirmed footprint need not fabricate an unknown height");
        rejected(() -> new ItemRegistry.Rule("name-only", ItemRegistry.Kind.TRAP, "", List.of("trap"), List.of(),
                "", "", Double.NaN, Double.NaN, "", List.of(), Set.of()), "A renamed vanilla item cannot be identified by name alone");
        rejected(() -> new ItemRegistry.Rule("unsourced", ItemRegistry.Kind.TRAP, "", List.of("trap"), List.of("description"),
                "", "", 4, Double.NaN, "", List.of(), Set.of()), "Rule mechanics require a documented source");
        var rule = new ItemRegistry.Rule("test-rule", ItemRegistry.Kind.TRAP, "minecraft:tripwire_hook", List.of("trap"), List.of("description"),
                "", "", Double.NaN, Double.NaN, "synthetic test evidence", List.of(), Set.of("Disabled Test Mode"));
        require(rule.matches("minecraft:tripwire_hook", "Custom Trap", List.of("Description"), null), "All supplied identity evidence matches");
        require(!rule.matches("minecraft:stone", "Custom Trap", List.of("Description"), null), "Wrong base item must fail");
        require(!rule.matches("minecraft:tripwire_hook", "Custom Trap", List.of("Other lore"), null), "Missing required lore must fail");
        require(rule.disabledModes().contains("disabled test mode"), "Mode exclusions normalize safely");
        require(ItemRegistry.normalize("§bЁЖ").equals("еж"), "Registry matching normalizes formatting and Cyrillic");
        System.out.println("HelperConfig and ItemRegistry: " + checks + " assertions passed");
    }
}
