package com.dash.client.client.core;

import com.dash.client.client.Friends;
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
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import org.slf4j.Logger;

/** The AttackAura portion of the supplied combat suite, isolated from its other modules. */
public final class DashCombat {
    public enum SortMode {
        NEAREST("Найближчий"), HEALTH("Мін. HP"), FOV("Приціл (FOV)");
        public final String display;
        SortMode(String display) { this.display = display; }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("dash-core-combat.json");

    public static DashRotationController.RotationStyle rotationStyle = DashRotationController.RotationStyle.SPOOKY_TIME;
    public static boolean silentRotation = true;
    public static SortMode sortMode = SortMode.NEAREST;
    public static double auraRange = DashCombatSettings.DEFAULT_RANGE;
    public static double auraFov = DashCombatSettings.DEFAULT_FOV;
    public static boolean auraPlayers = true;
    public static boolean auraMobs;
    public static boolean auraIgnoreFriends = true;
    public static boolean auraOnlyCrits = true;
    public static boolean auraSprintReset = true;
    public static boolean auraShieldBreaker = true;

    private static LocalPlayer owner;
    private static LivingEntity currentTarget;
    private static int auraCooldownTicks;
    // This counts dispatched attacks, not server-confirmed damage.
    private static int successfulAttacks;
    private static Consumer<LivingEntity> attackObserver;

    private DashCombat() {}

    public static void setAttackObserver(Consumer<LivingEntity> observer) {
        attackObserver = observer;
    }

    public static LivingEntity currentTarget() {
        if (currentTarget != null && (!currentTarget.isAlive() || currentTarget.isRemoved())) currentTarget = null;
        return currentTarget;
    }

    public static void validateSettings() {
        auraRange = DashCombatSettings.range(auraRange);
        auraFov = DashCombatSettings.fov(auraFov);
        if (rotationStyle == null) rotationStyle = DashRotationController.RotationStyle.SPOOKY_TIME;
        if (sortMode == null) sortMode = SortMode.NEAREST;
    }

    public static void load() {
        if (!Files.isRegularFile(CONFIG_PATH)) return;
        try {
            Data d = GSON.fromJson(readConfig(), Data.class);
            if (d == null) return;
            try { rotationStyle = DashRotationController.RotationStyle.valueOf(d.rotationStyle); }
            catch (IllegalArgumentException | NullPointerException e) {
                LOGGER.warn("[Dash Combat] Unknown rotation style {}; using default", d.rotationStyle);
                rotationStyle = DashRotationController.RotationStyle.SPOOKY_TIME;
            }
            try { sortMode = SortMode.valueOf(d.sortMode); }
            catch (IllegalArgumentException | NullPointerException e) {
                LOGGER.warn("[Dash Combat] Unknown target priority {}; using default", d.sortMode);
                sortMode = SortMode.NEAREST;
            }
            silentRotation = d.silentRotation;
            auraRange = d.auraRange;
            auraFov = d.auraFov;
            auraPlayers = d.auraPlayers;
            auraMobs = d.auraMobs;
            auraIgnoreFriends = d.auraIgnoreFriends;
            auraOnlyCrits = d.auraOnlyCrits;
            auraSprintReset = d.auraSprintReset;
            auraShieldBreaker = d.auraShieldBreaker;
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
        DashRotationController.reset(client, DashRotationController.Owner.KILL_AURA);
        owner = null;
        currentTarget = null;
        auraCooldownTicks = 0;
        successfulAttacks = 0;
    }

    /** Cleanup-only hook, also called while module callbacks are suppressed by Pause. */
    public static void cleanupIfInactive(Minecraft client, boolean moduleEnabled) {
        if (!moduleEnabled || SaveMode.isPaused() || client.player == null || client.level == null
                || (owner != null && (owner != client.player || owner.level() != client.level))) {
            reset(client);
        }
    }

    public static void tick(Minecraft client, boolean moduleEnabled) {
        cleanupIfInactive(client, moduleEnabled);
        LocalPlayer player = client.player;
        if (!moduleEnabled || SaveMode.isPaused() || player == null || client.level == null || client.gameMode == null) return;
        owner = player;
        validateSettings();
        if (auraCooldownTicks > 0) auraCooldownTicks--;
        tickAttackAura(client, player);
        DashRotationController.tick(client, DashRotationController.Owner.KILL_AURA);
    }

    private static void tickAttackAura(Minecraft client, LocalPlayer player) {
        boolean trackVisibly = DashRotationController.usesVisibleTrackingWhileMoving(client, rotationStyle, silentRotation);
        LivingEntity best = findTarget(client, player, trackVisibly);
        currentTarget = best;
        if (best == null) {
            DashRotationController.reset(client, DashRotationController.Owner.KILL_AURA);
            return;
        }
        boolean inFluid = player.isInWater() || player.isInLava() || player.onClimbable() || player.isFallFlying();
        boolean critOk = !auraOnlyCrits || inFluid || (player.fallDistance > 0.05F && !player.onGround());
        boolean attackReady = !player.isUsingItem() && auraCooldownTicks == 0
                && player.getAttackStrengthScale(0.5F) >= 0.92F && critOk;
        DashRotationController.updateTarget(client, DashRotationController.Owner.KILL_AURA, best, rotationStyle, silentRotation, attackReady,
                (float) auraRange, successfulAttacks);
        if (!attackReady) return;
        if (trackVisibly && (!(player.raycastHitResult(1.0F, player) instanceof EntityHitResult hit)
                || hit.getEntity() != best || !player.isWithinAttackRange(best.getBoundingBox(), 0.0))) return;

        int prevSlot = -1;
        Inventory inv = player.getInventory();
        if (auraShieldBreaker && best instanceof Player targetPlayer && targetPlayer.isBlocking()) {
            int axeSlot = findHotbarAxe(inv);
            if (axeSlot != -1 && axeSlot != inv.getSelectedSlot()) {
                prevSlot = inv.getSelectedSlot();
                inv.setSelectedSlot(axeSlot);
            }
        }
        try {
            if (auraSprintReset && player.isSprinting()) player.setSprinting(false);
            client.gameMode.attack(player, best);
            player.swing(InteractionHand.MAIN_HAND);
            if (attackObserver != null) {
                try { attackObserver.accept(best); }
                catch (RuntimeException e) { LOGGER.error("[Dash Combat] Attack feedback failed", e); }
            }
            successfulAttacks++;
            auraCooldownTicks = 2;
        } finally {
            if (prevSlot != -1) inv.setSelectedSlot(prevSlot);
        }
    }

    private static LivingEntity findTarget(Minecraft client, LocalPlayer player, boolean trackVisibly) {
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        double rangeSq = auraRange * auraRange;
        for (Entity e : client.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity living)) continue;
            if (living == player || !living.isAlive() || living.isRemoved()) continue;
            if (living instanceof Player p) {
                if (!auraPlayers || p.isSpectator() || p.isCreative()) continue;
                if (auraIgnoreFriends && Friends.isFriend(p.getGameProfile().name())) continue;
            } else if (living instanceof Enemy) {
                if (!auraMobs) continue;
            } else continue;
            double distSq = player.distanceToSqr(living);
            if (distSq > rangeSq) continue;
            if (trackVisibly && (!living.isAttackable() || !player.hasLineOfSight(living)
                    || !player.isWithinAttackRange(living.getBoundingBox(), 0.0))) continue;
            double fov = DashRotationController.fovTo(player, living);
            if (fov > auraFov * 0.5) continue;
            double score = switch (sortMode) {
                case NEAREST -> distSq;
                case HEALTH -> living.getHealth() + living.getAbsorptionAmount();
                case FOV -> fov;
            };
            if (score < bestScore) { bestScore = score; best = living; }
        }
        return best;
    }

    private static int findHotbarAxe(Inventory inv) {
        for (int i = 0; i < 9; i++) if (inv.getItem(i).is(ItemTags.AXES)) return i;
        return -1;
    }

    private static final class Data {
        String rotationStyle = "SPOOKY_TIME";
        String sortMode = "NEAREST";
        boolean silentRotation = true;
        double auraRange = DashCombatSettings.DEFAULT_RANGE;
        double auraFov = DashCombatSettings.DEFAULT_FOV;
        boolean auraPlayers = true;
        boolean auraMobs;
        boolean auraIgnoreFriends = true;
        boolean auraOnlyCrits = true;
        boolean auraSprintReset = true;
        boolean auraShieldBreaker = true;
    }
}
