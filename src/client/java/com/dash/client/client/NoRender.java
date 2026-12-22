package com.dash.client.client;

import com.google.common.collect.Collections2;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Util;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

/** Client-side presentation policy. Never change an effect instance or the player's effect map. */
public final class NoRender {
    public enum Effect {
        DARKNESS, SLOWNESS, NAUSEA, BLINDNESS, MINING_FATIGUE, WEAKNESS, WITHER;

        final String key = "noRender." + name().toLowerCase(Locale.ROOT);
    }

    private static final Map<Holder<MobEffect>, Effect> EFFECTS = Map.of(
            MobEffects.DARKNESS, Effect.DARKNESS,
            MobEffects.SLOWNESS, Effect.SLOWNESS,
            MobEffects.NAUSEA, Effect.NAUSEA,
            MobEffects.BLINDNESS, Effect.BLINDNESS,
            MobEffects.MINING_FATIGUE, Effect.MINING_FATIGUE,
            MobEffects.WEAKNESS, Effect.WEAKNESS,
            MobEffects.WITHER, Effect.WITHER);
    private static boolean enabled;
    private static EnumSet<Effect> selected = EnumSet.noneOf(Effect.class);
    private static CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);
    private static Collection<MobEffectInstance> source, visible;

    private NoRender() {}

    public static void initialize() {
        finishSaving();
        try {
            Properties stored = InventoryBindSupport.load(config());
            EnumSet<Effect> next = parse(stored, EnumSet.noneOf(Effect.class));
            enabled = Boolean.parseBoolean(stored.getProperty("enabled", "false"));
            selected = next;
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load No Render settings", error);
        }
    }

    public static boolean isEnabled() { return enabled && !SaveMode.isPaused(); }
    public static boolean selected(Effect effect) { return selected.contains(effect); }

    public static boolean setEnabled(boolean value) {
        if (SaveMode.isPaused()) return false;
        if (enabled != value) {
            enabled = value;
            save();
        }
        return true;
    }

    public static boolean setSelected(Effect effect, boolean value) {
        if (SaveMode.isPaused() || effect == null) return false;
        if (value ? selected.add(effect) : selected.remove(effect)) save();
        return true;
    }

    public static boolean hides(Holder<MobEffect> effect) {
        return isEnabled() && effect != null && selected.contains(EFFECTS.get(effect));
    }

    // Minecraft exposes a live values() view. Reuse a filtered view for all three UI renderers.
    public static Collection<MobEffectInstance> visibleEffects(Collection<MobEffectInstance> active) {
        if (!isEnabled() || selected.isEmpty() || active.isEmpty()) return active;
        if (source != active) {
            source = active;
            visible = Collections2.filter(active, entry -> !hides(entry.getEffect()));
        }
        return visible;
    }

    static void clearView() {
        source = null;
        visible = null;
    }

    /** ENTITY_EFFECT carries color, not an effect ID. Keep ambiguous colors and unknown particles. */
    public static boolean hidesParticle(ColorParticleOption particle, Collection<MobEffectInstance> active) {
        if (particle.getType() != ParticleTypes.ENTITY_EFFECT || !isEnabled() || selected.isEmpty()) return false;
        int rgb = Math.round(particle.getRed() * 255) << 16
                | Math.round(particle.getGreen() * 255) << 8 | Math.round(particle.getBlue() * 255);
        boolean match = false;
        for (MobEffectInstance entry : active) {
            if (!entry.isVisible() || (entry.getEffect().value().getColor() & 0xffffff) != rgb) continue;
            if (!hides(entry.getEffect())) return false;
            match = true;
        }
        return match;
    }

    static void capture(Properties target) {
        for (Effect effect : Effect.values()) target.setProperty(effect.key, Boolean.toString(selected(effect)));
    }

    static boolean apply(Properties profile) {
        try {
            EnumSet<Effect> next = parse(profile, selected.clone());
            if (next.equals(selected)) return true;
            if (SaveMode.isPaused()) return false;
            selected = next;
            save();
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static EnumSet<Effect> parse(Properties input, EnumSet<Effect> result) {
        for (Effect effect : Effect.values()) {
            String value = input.getProperty(effect.key);
            if (value == null) continue;
            switch (value) {
                case "true" -> result.add(effect);
                case "false" -> result.remove(effect);
                default -> throw new IllegalArgumentException("Invalid boolean for " + effect.key);
            }
        }
        return result;
    }

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-no-render.properties");
    }

    private static void save() {
        // Snapshot on the client thread and order atomic writes on Minecraft's existing I/O pool.
        Properties stored = new Properties();
        stored.setProperty("enabled", Boolean.toString(enabled));
        capture(stored);
        writes = writes.thenRunAsync(() -> {
            try {
                InventoryBindSupport.save(config(), stored, "Dash Client No Render");
            } catch (IOException error) {
                LogUtils.getLogger().warn("Could not save No Render settings", error);
            }
        }, Util.ioPool()).exceptionally(error -> {
            LogUtils.getLogger().warn("Could not queue No Render settings", error);
            return null;
        });
    }

    static void finishSaving() { writes.join(); }
}
