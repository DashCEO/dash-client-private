package com.dash.client.client.core;

import com.dash.client.client.SaveMode;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;

/** Settings and lifecycle adapter for AttackAura. TriggerBot keeps its own legacy SortMode. */
public final class DashCombat {
    public enum RotationMode {
        ADVANCED("Advanced"), VULCAN("Vulcan");
        public final String display;
        RotationMode(String name) { display = name; }
    }
    public enum Priority { DISTANCE, HEALTH, FOV, SINGLE }
    public enum SortMode {
        NEAREST("Найближчий"), HEALTH("Мін. HP"), FOV("Приціл (FOV)");
        public final String display;
        SortMode(String display) { this.display = display; }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("dash-core-combat.json");

    public static RotationMode rotationStyle = RotationMode.ADVANCED;
    public static boolean silentRotation = true;
    public static Priority sortMode = Priority.DISTANCE;
    public static double auraRange = DashCombatSettings.DEFAULT_RANGE;
    public static double auraFov = DashCombatSettings.DEFAULT_FOV;
    public static boolean auraPlayers = true;
    public static boolean auraMobs;
    public static boolean auraIgnoreFriends = true;
    public static boolean auraOnlyCrits;
    public static boolean auraSprintReset = true;
    public static boolean auraShieldBreaker = true;
    public static boolean auraSmartCriticals;
    public static boolean npcBots;
    public static boolean noCritsIfObsidian;
    public static boolean spaceOnly;
    public static boolean shieldDesync;
    public static boolean weaponOnly;
    public static boolean targetHud = true;
    public static boolean targetEsp;
    public static boolean auraPassiveMobs;
    public static boolean auraRequireAim;
    public static double auraTrackingExtra = 1;
    public static CombatAttackFilters attackFilters = CombatAttackFilters.DEFAULTS;

    private static final AttackAura AURA = new AttackAura();
    private static Consumer<LivingEntity> attackObserver;

    private DashCombat() {}

    public static void setAttackObserver(Consumer<LivingEntity> observer) {
        attackObserver = observer;
    }

    public static LivingEntity currentTarget() {
        return AURA.target();
    }

    public static void render(Minecraft mc, net.minecraft.client.renderer.MultiBufferSource source, int accent) {
        if (!SaveMode.isPaused()) AURA.onRender(mc, source, accent);
    }

    static void recordAttack(LivingEntity target) {
        if (attackObserver == null) return;
        try { attackObserver.accept(target); }
        catch (RuntimeException e) { LOGGER.error("[Dash Combat] Attack feedback failed", e); }
    }

    public static void validateSettings() {
        auraRange = DashCombatSettings.range(auraRange);
        auraFov = DashCombatSettings.fov(auraFov);
        auraTrackingExtra = DashCombatSettings.trackingExtra(auraTrackingExtra);
        if (rotationStyle == null) rotationStyle = RotationMode.ADVANCED;
        if (sortMode == null) sortMode = Priority.DISTANCE;
    }

    public static void load() {
        if (!Files.isRegularFile(CONFIG_PATH)) return;
        try {
            Data d = GSON.fromJson(readConfig(), Data.class);
            if (d == null) return;
            rotationStyle = "VULCAN".equalsIgnoreCase(d.rotationStyle) ? RotationMode.VULCAN : RotationMode.ADVANCED;
            try { sortMode = Priority.valueOf(d.sortMode); }
            catch (IllegalArgumentException | NullPointerException ignored) { sortMode = Priority.DISTANCE; }
            if (d.auraLockTarget) sortMode = Priority.SINGLE;
            silentRotation = d.silentRotation;
            auraRange = d.auraRange;
            auraFov = d.auraFov;
            auraPlayers = d.auraPlayers;
            auraMobs = d.auraMobs;
            auraIgnoreFriends = d.auraIgnoreFriends;
            auraOnlyCrits = d.auraOnlyCrits;
            auraSprintReset = d.auraSprintReset;
            auraShieldBreaker = d.auraShieldBreaker;
            auraSmartCriticals = d.auraSmartCriticals;
            npcBots = d.npcBots;
            noCritsIfObsidian = d.noCritsIfObsidian;
            spaceOnly = d.spaceOnly;
            shieldDesync = d.shieldDesync;
            weaponOnly = d.weaponOnly;
            targetHud = d.targetHud;
            targetEsp = d.targetEsp;
            auraPassiveMobs = d.auraPassiveMobs;
            auraRequireAim = d.auraRequireAim;
            auraTrackingExtra = d.auraTrackingExtra;
            attackFilters = new CombatAttackFilters(d.attackSkipMask, d.attackTargetMask);
            validateSettings();
        } catch (IOException | JsonParseException | IllegalStateException e) {
            LOGGER.error("[Dash Combat] Could not load aura settings from {}", CONFIG_PATH, e);
        }
    }

    public static boolean save() {
        validateSettings();
        Path tmp = CONFIG_PATH.resolveSibling(CONFIG_PATH.getFileName() + ".tmp");
        try {
            // Preserve settings for unrelated modules present in the source suite's shared file.
            JsonObject json = Files.isRegularFile(CONFIG_PATH) ? readConfig() : new JsonObject();
            json.addProperty("rotationStyle", rotationStyle.name());
            json.addProperty("sortMode", sortMode.name());
            json.addProperty("silentRotation", silentRotation);
            json.addProperty("auraRange", auraRange);
            json.addProperty("auraFov", auraFov);
            json.addProperty("auraPlayers", auraPlayers);
            json.addProperty("auraMobs", auraMobs);
            json.addProperty("auraIgnoreFriends", auraIgnoreFriends);
            json.addProperty("auraOnlyCrits", auraOnlyCrits);
            json.addProperty("auraSprintReset", auraSprintReset);
            json.addProperty("auraShieldBreaker", auraShieldBreaker);
            json.addProperty("auraSmartCriticals", auraSmartCriticals);
            json.remove("auraLockTarget");
            json.addProperty("npcBots", npcBots);
            json.addProperty("noCritsIfObsidian", noCritsIfObsidian);
            json.addProperty("spaceOnly", spaceOnly);
            json.addProperty("shieldDesync", shieldDesync);
            json.addProperty("weaponOnly", weaponOnly);
            json.addProperty("targetHud", targetHud);
            json.addProperty("targetEsp", targetEsp);
            json.addProperty("auraPassiveMobs", auraPassiveMobs);
            json.addProperty("auraRequireAim", auraRequireAim);
            json.addProperty("auraTrackingExtra", auraTrackingExtra);
            json.addProperty("attackSkipMask", attackFilters.skipMask());
            json.addProperty("attackTargetMask", attackFilters.targetMask());
            Files.createDirectories(CONFIG_PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(tmp)) { GSON.toJson(json, writer); }
            try {
                Files.move(tmp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            LOGGER.error("[Dash Combat] Could not save aura settings to {}", CONFIG_PATH, e);
            return false;
        }
    }

    private static JsonObject readConfig() throws IOException {
        try (Reader reader = Files.newBufferedReader(CONFIG_PATH)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    public static void reset(Minecraft client) {
        AURA.onDisable(client);
    }

    public static void cleanupIfInactive(Minecraft client, boolean moduleEnabled) {
        if (!moduleEnabled || SaveMode.isPaused() || client.player == null || client.level == null
                || client.gameMode == null || AURA.changedOwner(client)) reset(client);
    }

    public static void tick(Minecraft client, boolean moduleEnabled) {
        cleanupIfInactive(client, moduleEnabled);
        if (!moduleEnabled || SaveMode.isPaused() || client.player == null || client.level == null || client.gameMode == null) return;
        AURA.onUpdate(client, client.player);
    }

    public static boolean smartCriticalReady(LocalPlayer player, boolean sprintReset) {
        if (player.isInWater() || player.isInLava() || player.onClimbable() || player.isPassenger()
                || player.isFallFlying() || player.getAbilities().flying || player.isMobilityRestricted()
                || player.hasEffect(MobEffects.LEVITATION)) return true;

        if (player.onGround()) return !player.input.keyPresses.jump();
        return player.fallDistance > 0.0 && player.getDeltaMovement().y < 0.0
                && (!player.isSprinting() || sprintReset);
    }

    private static final class Data {
        String rotationStyle = "ADVANCED";
        String sortMode = "DISTANCE";
        boolean silentRotation = true;
        double auraRange = DashCombatSettings.DEFAULT_RANGE;
        double auraFov = DashCombatSettings.DEFAULT_FOV;
        boolean auraPlayers = true;
        boolean auraMobs;
        boolean auraIgnoreFriends = true;
        boolean auraOnlyCrits;
        boolean auraSprintReset = true;
        boolean auraShieldBreaker = true;
        boolean auraSmartCriticals;
        boolean auraLockTarget; // prior profile format
        boolean npcBots;
        boolean noCritsIfObsidian;
        boolean spaceOnly;
        boolean shieldDesync;
        boolean weaponOnly;
        boolean targetHud = true;
        boolean targetEsp;
        boolean auraPassiveMobs;
        boolean auraRequireAim;
        double auraTrackingExtra = 1;
        int attackSkipMask = CombatAttackFilters.DEFAULTS.skipMask();
        int attackTargetMask = CombatAttackFilters.DEFAULTS.targetMask();
    }
}
