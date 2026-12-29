package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.core.CombatAttackFilters;
import com.dash.client.client.core.DashCombat;
import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.DashRotationController.Owner;
import com.dash.client.client.core.DashRotationController.RotationStyle;
import com.dash.client.client.core.RwAttempts;
import com.dash.client.client.mixin.LocalPlayerSprintAccessor;
import com.dash.client.client.mixin.MinecraftAttackInvoker;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

public final class TriggerBot {
    static final double MIN_RANGE = 1.0;
    static final double MAX_RANGE = 6.0;
    static final int MAX_ATTACK_INTERVAL_MS = 1000;
    static final int ATTACK_INTERVAL_STEP_MS = 50;
    static final int MIN_HIT_CHANCE = 50;
    static final int MAX_HIT_CHANCE = 100;
    private static final int SMART_GROUNDED_TICKS = 5;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Settings DEFAULTS = new Settings(false, RotationStyle.SPOOKY_TIME, true,
            DashCombat.SortMode.NEAREST, 2.9, 180.0, true, false, false, false, true, true, true, false,
            CombatAttackFilters.DEFAULTS, true, 0, false);
    private static Settings config = DEFAULTS;
    private static boolean settingsDirty;
    private static KeyMapping toggleKey;
    private static boolean enabled;
    private static LivingEntity rotationTarget;
    private static final RwAttempts rwAttempts = new RwAttempts();
    private static boolean outsideView;
    private static int performedTick = Integer.MIN_VALUE;
    private static int dispatchedAttacks;
    private static RwIntent pendingRw;
    private static int correctedTick = Integer.MIN_VALUE;

    /** One candidate, valid only for this player's current movement update. */
    private record RwIntent(LocalPlayer player, int tick, LivingEntity target, Settings settings,
                            int slot, ItemStack hand, boolean air) {
        boolean matches(LocalPlayer current) {
            if (current != player || current.tickCount != tick || target != rotationTarget || config != settings
                    || current.getInventory().getSelectedSlot() != slot || current.getMainHandItem() != hand) return false;
            var last = (LocalPlayerSprintAccessor) current;
            return current.getYRot() == last.dash$lastMovementYaw()
                    && current.getXRot() == last.dash$lastMovementPitch();
        }
    }
    private static LocalPlayer attackTimerPlayer;
    private static long lastAttackNanos;
    private static int groundedTicks;
    private static int lastGroundedPlayerTick = Integer.MIN_VALUE;

    private TriggerBot() {}

    record Settings(boolean rotationEnabled, RotationStyle rotationStyle, boolean silentRotation,
                    DashCombat.SortMode priority, double range, double fov, boolean players,
                    boolean hostile, boolean neutral, boolean passive, boolean ignoreFriends,
                    boolean onlyCrits, boolean sprintReset, boolean shieldBreaker, CombatAttackFilters attackFilters,
                    boolean smartCriticals, int minAttackIntervalMs, boolean weaponOnly, int hitChance) {
        Settings(boolean rotationEnabled, RotationStyle rotationStyle, boolean silentRotation,
                 DashCombat.SortMode priority, double range, double fov, boolean players,
                 boolean hostile, boolean neutral, boolean passive, boolean ignoreFriends,
                 boolean onlyCrits, boolean sprintReset, boolean shieldBreaker, CombatAttackFilters attackFilters,
                 boolean smartCriticals, int minAttackIntervalMs, boolean weaponOnly) {
            this(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    players, hostile, neutral, passive, ignoreFriends, onlyCrits, sprintReset, shieldBreaker,
                    attackFilters, smartCriticals, minAttackIntervalMs, weaponOnly, MAX_HIT_CHANCE);
        }
        AttackMode attackMode() {
            if (!onlyCrits) return AttackMode.NORMAL;
            return smartCriticals ? AttackMode.SMART : AttackMode.CRITICALS;
        }
        Settings withAttackMode(AttackMode mode) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    players, hostile, neutral, passive, ignoreFriends, mode != AttackMode.NORMAL, sprintReset, shieldBreaker,
                    attackFilters, mode == AttackMode.SMART, minAttackIntervalMs, weaponOnly, hitChance);
        }
        Settings withHitChance(int value) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    players, hostile, neutral, passive, ignoreFriends, onlyCrits, sprintReset, shieldBreaker,
                    attackFilters, smartCriticals, minAttackIntervalMs, weaponOnly, value);
        }
        Settings withWeaponOnly(boolean value) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    players, hostile, neutral, passive, ignoreFriends, onlyCrits, sprintReset, shieldBreaker,
                    attackFilters, smartCriticals, minAttackIntervalMs, value, hitChance);
        }
        Settings withRange(double value) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, value, fov,
                    players, hostile, neutral, passive, ignoreFriends, onlyCrits, sprintReset, shieldBreaker,
                    attackFilters, smartCriticals, minAttackIntervalMs, weaponOnly, hitChance);
        }
        Settings withTarget(TargetType type) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    type == TargetType.PLAYERS ? !players : players,
                    type == TargetType.HOSTILE ? !hostile : hostile,
                    type == TargetType.NEUTRAL ? !neutral : neutral,
                    type == TargetType.PASSIVE ? !passive : passive,
                    ignoreFriends, onlyCrits, sprintReset, shieldBreaker, attackFilters, smartCriticals, minAttackIntervalMs,
                    weaponOnly, hitChance);
        }
        Settings withAttackFilters(CombatAttackFilters filters) {
            return new Settings(rotationEnabled, rotationStyle, silentRotation, priority, range, fov,
                    players, hostile, neutral, passive, ignoreFriends, onlyCrits, sprintReset, shieldBreaker,
                    filters, smartCriticals, minAttackIntervalMs, weaponOnly, hitChance);
        }
    }

    enum AttackMode {
        NORMAL, SMART, CRITICALS;

        String label() {
            return switch (this) {
                case NORMAL -> text("Звичайний", "Обычный", "Normal");
                case SMART -> text("Розумний", "Умный", "Smart");
                case CRITICALS -> text("Лише крити", "Только криты", "Criticals only");
            };
        }
    }

    static void register() {
        loadSettings();
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.dash-client.trigger_bot",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, KeyMapping.Category.MISC));
    }
    static boolean isEnabled() { return enabled; }
    /** Read-only HUD source. A retained off-screen opponent is not the current HUD target. */
    static LivingEntity activeHudTarget() {
        LivingEntity target = rotationTarget;
        Minecraft client = Minecraft.getInstance();
        if (!enabled || !config.rotationEnabled() || outsideView || target == null
                || client.player == null || target.level() != client.level || !target.isAlive()
                || target.isRemoved()) return null;
        return target;
    }

    static boolean usesRw() {
        return enabled && config.rotationEnabled() && config.rotationStyle() == RotationStyle.RW;
    }
    static void toggle() {
        if (enabled) disable();
        else if (!SaveMode.isPaused()) enabled = true;
    }
    static void disable() {
        enabled = false;
        resetAttackTimer(null);
        resetRotations(Minecraft.getInstance());
    }
    static Settings settings() { return config; }
    static double range() { return config.range(); }
    static void setRange(double value) {
        double selected = normalizeRange(value);
        if (selected != config.range()) {
            config = config.withRange(selected);
            settingsDirty = true;
        }
    }
    static boolean targets(TargetType type) {
        return type != null && switch (type) {
            case PLAYERS -> config.players();
            case HOSTILE -> config.hostile();
            case NEUTRAL -> config.neutral();
            case PASSIVE -> config.passive();
        };
    }
    static void toggleTarget(TargetType type) {
        config = config.withTarget(type);
        settingsDirty = true;
    }
    static boolean update(Settings next) {
        if (next == null || next.rotationStyle() == null || next.priority() == null || next.attackFilters() == null
                || !Double.isFinite(next.range()) || next.range() < MIN_RANGE || next.range() > MAX_RANGE
                || next.minAttackIntervalMs() < 0 || next.minAttackIntervalMs() > MAX_ATTACK_INTERVAL_MS
                || next.hitChance() < MIN_HIT_CHANCE || next.hitChance() > MAX_HIT_CHANCE
                || !Double.isFinite(next.fov()) || next.fov() < 1 || next.fov() > 360) return false;
        Settings previous = config;
        boolean wasDirty = settingsDirty;
        config = next.withRange(normalizeRange(next.range()));
        settingsDirty = true;
        if (!writeSettings()) {
            config = previous;
            settingsDirty = wasDirty;
            return false;
        }
        if (previous.hitChance() != config.hitChance() || previous.rotationStyle() != config.rotationStyle()
                || previous.rotationEnabled() != config.rotationEnabled()) rwAttempts.reset();
        resetRotations(Minecraft.getInstance());
        return true;
    }
    private static double normalizeRange(double value) {
        if (!Double.isFinite(value)) return DEFAULTS.range();
        return Math.round(Mth.clamp(value, MIN_RANGE, MAX_RANGE) * 10.0) / 10.0;
    }

    static void loadSettings() {
        rwAttempts.reset();
        config = DEFAULTS;
        settingsDirty = false;
        Path path = settingsFile();
        if (!Files.isRegularFile(path)) return;
        Properties values = new Properties();
        try (var input = Files.newBufferedReader(path)) {
            values.load(input);
            config = new Settings(bool(values, "rotationEnabled", DEFAULTS.rotationEnabled()),
                    enumValue(values, "rotationStyle", RotationStyle.class, DEFAULTS.rotationStyle()),
                    bool(values, "silentRotation", DEFAULTS.silentRotation()),
                    enumValue(values, "priority", DashCombat.SortMode.class, DEFAULTS.priority()),
                    normalizeRange(number(values, "range", DEFAULTS.range())),
                    Math.clamp(number(values, "fov", DEFAULTS.fov()), 1, 360),
                    bool(values, "players", DEFAULTS.players()), bool(values, "hostile", DEFAULTS.hostile()),
                    bool(values, "neutral", DEFAULTS.neutral()), bool(values, "passive", DEFAULTS.passive()),
                    bool(values, "ignoreFriends", DEFAULTS.ignoreFriends()),
                    bool(values, "onlyCrits", false), bool(values, "sprintReset", DEFAULTS.sprintReset()),
                    bool(values, "shieldBreaker", DEFAULTS.shieldBreaker()),
                    new CombatAttackFilters(integer(values, "attackSkipMask", DEFAULTS.attackFilters().skipMask()),
                            integer(values, "attackTargetMask", DEFAULTS.attackFilters().targetMask())),
                    bool(values, "smartCriticals", false),
                    Math.clamp(integer(values, "minAttackIntervalMs", DEFAULTS.minAttackIntervalMs()),
                            0, MAX_ATTACK_INTERVAL_MS),
                    bool(values, "weaponOnly", DEFAULTS.weaponOnly()),
                    Math.clamp(integer(values, "hitChance", DEFAULTS.hitChance()), MIN_HIT_CHANCE, MAX_HIT_CHANCE));
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read Trigger Bot settings", exception);
        }
    }
    private static boolean bool(Properties values, String name, boolean fallback) {
        String value = values.getProperty(name);
        return "true".equalsIgnoreCase(value) ? true : "false".equalsIgnoreCase(value) ? false : fallback;
    }
    private static double number(Properties values, String name, double fallback) {
        try {
            double value = Double.parseDouble(values.getProperty(name, Double.toString(fallback)));
            return Double.isFinite(value) ? value : fallback;
        } catch (NumberFormatException ignored) { return fallback; }
    }
    private static int integer(Properties values, String name, int fallback) {
        try { return Integer.parseInt(values.getProperty(name, Integer.toString(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }
    private static <E extends Enum<E>> E enumValue(Properties values, String name, Class<E> type, E fallback) {
        try { return Enum.valueOf(type, values.getProperty(name, fallback.name())); }
        catch (IllegalArgumentException ignored) { return fallback; }
    }
    static void saveSettings() { writeSettings(); }
    private static boolean writeSettings() {
        if (!settingsDirty) return true;
        Properties values = new Properties();
        values.setProperty("range", Double.toString(config.range()));
        for (TargetType type : TargetType.values()) values.setProperty(type.key, Boolean.toString(targets(type)));
        values.setProperty("rotationEnabled", Boolean.toString(config.rotationEnabled()));
        values.setProperty("rotationStyle", config.rotationStyle().name());
        values.setProperty("silentRotation", Boolean.toString(config.silentRotation()));
        values.setProperty("priority", config.priority().name());
        values.setProperty("fov", Double.toString(config.fov()));
        values.setProperty("ignoreFriends", Boolean.toString(config.ignoreFriends()));
        values.setProperty("onlyCrits", Boolean.toString(config.onlyCrits()));
        values.setProperty("sprintReset", Boolean.toString(config.sprintReset()));
        values.setProperty("shieldBreaker", Boolean.toString(config.shieldBreaker()));
        values.setProperty("smartCriticals", Boolean.toString(config.smartCriticals()));
        values.setProperty("minAttackIntervalMs", Integer.toString(config.minAttackIntervalMs()));
        values.setProperty("weaponOnly", Boolean.toString(config.weaponOnly()));
        values.setProperty("hitChance", Integer.toString(config.hitChance()));
        values.setProperty("attackSkipMask", Integer.toString(config.attackFilters().skipMask()));
        values.setProperty("attackTargetMask", Integer.toString(config.attackFilters().targetMask()));
        Path path = DashConfigSession.fileForSave(FILE_NAME);
        if (path == null) return false;
        Path temporary = null;
        try {
            temporary = Files.createTempFile(path.getParent(), "dash-trigger-bot-", ".tmp");
            try (var output = Files.newBufferedWriter(temporary)) { values.store(output, "Dash Client Trigger Bot"); }
            DashConfigSession.checkWrite();
            try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException exception) { Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING); }
            settingsDirty = false;
            return true;
        } catch (IOException exception) {
            LOGGER.warn("Could not save Trigger Bot settings", exception);
            return false;
        } finally {
            if (temporary != null) {
                try { DashConfigSession.discardTemporary(temporary); }
                catch (IOException exception) { LOGGER.debug("Could not remove temporary Trigger Bot settings", exception); }
            }
        }
    }
    private static final String FILE_NAME = "dash-trigger-bot.properties";
    private static Path settingsFile() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }
    static void handleInput(Minecraft client) {
        while (toggleKey.consumeClick()) if (canInteract(client)) toggle();
    }
    static void resetRotations(Minecraft client) {
        DashRotationController.reset(client, Owner.TRIGGER_BOT);
        rotationTarget = null;
        pendingRw = null;
        outsideView = false;
        dispatchedAttacks = 0;
    }
    private static void resetAttackTimer(LocalPlayer player) {
        if (attackTimerPlayer == player) return;
        attackTimerPlayer = player;
        pendingRw = null;
        correctedTick = Integer.MIN_VALUE;
        rwAttempts.reset();
        performedTick = Integer.MIN_VALUE;
        lastAttackNanos = 0;
        clearGrounding();
    }
    static void cleanupIfInactive(Minecraft client, boolean allowed) {
        resetAttackTimer(enabled ? client.player : null);
        if (!allowed || !enabled || !readyContext(client)) {
            clearGrounding();
            resetRotations(client);
        }
    }

    public static void afterCorrection(Minecraft client, ClientboundPlayerPositionPacket packet) {
        if (!usesRw() || client.player == null) return;
        resetAttackTimer(client.player);
        correctedTick = client.player.tickCount;
        DashRotationController.reconcileRwView(client, packet);
        resetRotations(client);
        clearGrounding();
    }

    /** Run after local physics and before the game's own movement update. No attacks here. */
    public static void prepareRw(Minecraft client, LocalPlayer player) {
        if (!usesRw() || player != client.player) return;
        pendingRw = null;
        if (!readyContext(client)) {
            clearGrounding();
            resetRotations(client);
            return;
        }
        resetAttackTimer(player);
        if (performedTick == player.tickCount || correctedTick == player.tickCount) return;
        // Observe the first complete physics tick after a correction. It counts toward
        // grounding and alignment, but cannot dispatch a hit or reuse a previous ray.
        boolean reacquiring = correctedTick != Integer.MIN_VALUE && player.tickCount - correctedTick == 1;
        updateGrounding(player);
        LivingEntity selected = null;
        // Keep the target across a manual look away, but never keep a prepared attack.
        if (rotationTarget != null && eligible(player, rotationTarget)) {
            double reach = Math.min(config.range(), player.entityInteractionRange());
            AABB box = rotationTarget.getBoundingBox();
            if (box.distanceToSqr(player.getEyePosition(1)) <= reach * reach) {
                if (!RwView.inFrame(player, box)) {
                    outsideView = true;
                    DashRotationController.reset(client, Owner.TRIGGER_BOT);
                    return;
                }
                if ((outsideView || rwAttempts.pendingMiss())
                        && DashRotationController.fovTo(player, rotationTarget) <= config.fov() * .5
                        && visiblePart(player, rotationTarget, player.getEyePosition(1))) selected = rotationTarget;
            }
        }
        outsideView = false;
        if (selected == null) selected = selectTarget(client, player);
        if (selected == null) {
            resetRotations(client);
            return;
        }
        rotationTarget = selected;
        boolean ready = !reacquiring && rwOpportunity(client, player, selected);
        boolean air = ready && rwAttempts.nextMiss(config.hitChance());
        DashRotationController.updateTarget(client, Owner.TRIGGER_BOT, selected, RotationStyle.RW,
                config.silentRotation(), ready, (float) config.range(), dispatchedAttacks, config.attackFilters(), air);
        DashRotationController.tick(client, Owner.TRIGGER_BOT);
        if (ready && (air ? DashRotationController.rwAirReady(player, selected)
                : DashRotationController.rwReady(player, selected))) {
            pendingRw = new RwIntent(player, player.tickCount, selected, config,
                    player.getInventory().getSelectedSlot(), player.getMainHandItem(), air);
        }
    }

    private static boolean rwOpportunity(Minecraft client, LocalPlayer player, LivingEntity target) {
        // A charged hand and a damageable target are different conditions, notably with fast weapons.
        return client.missTime <= 0 && target.hurtTime <= 0 && readyToStrike(player)
                && player.getMainHandItem().isItemEnabled(client.level.enabledFeatures())
                && player.isWithinAttackRange(target.getBoundingBox(), 0.0)
                && target.getBoundingBox().distanceToSqr(player.getEyePosition(1)) <= config.range() * config.range();
    }

    private static boolean rwRay(LocalPlayer player, LivingEntity target) {
        // An interpolated model can trail the last known position. Require a clear, in-range
        // ray against BOTH boxes. Never widen them or increase reach to compensate.
        var eye = player.getEyePosition(1);
        double reach = Math.min(config.range(), Math.min(player.entityInteractionRange(),
                player.entityAttackRange().effectiveMaxRange(player)));
        var end = eye.add(player.getViewVector(1).scale(reach));
        AABB box = target.getBoundingBox();
        if (!clearIntersection(player, box, eye, end)) return false;
        if (!target.isInterpolating()) return true;
        AABB latest = box.move(target.getInterpolation().position().subtract(target.position()));
        return player.isWithinAttackRange(latest, 0) && clearIntersection(player, latest, eye, end);
    }

    private static boolean clearIntersection(LocalPlayer player, AABB box, Vec3 eye, Vec3 end) {
        if (box.contains(eye)) return true;
        Vec3 hit = box.clip(eye, end).orElse(null);
        return hit != null && config.attackFilters().hasClearPath(player, eye, hit);
    }

    static void tick(Minecraft client) {
        RwIntent intent = pendingRw;
        pendingRw = null;
        if (!enabled || !readyContext(client)) {
            clearGrounding();
            resetRotations(client);
            return;
        }
        LocalPlayer player = client.player;
        resetAttackTimer(player);
        boolean rw = usesRw();
        LivingEntity selected = null;
        if (rw) {
            if (performedTick == player.tickCount) return;
            if (DashRotationController.owns(Owner.TRIGGER_BOT)) client.gameRenderer.pick(1.0F);
            if (intent == null || !intent.matches(player)) return;
            selected = intent.target();
            if (!eligible(player, selected) || !RwView.inFrame(player, selected.getBoundingBox())
                    || DashRotationController.fovTo(player, selected) > config.fov() * .5
                    || !rwOpportunity(client, player, selected)) return;
            if (intent.air()) {
                tryAirSwing(client, player, selected);
                return;
            }
            if (!DashRotationController.rwReady(player, selected) || !rwRay(player, selected)) return;
        } else {
            updateGrounding(player);
            boolean ready = readyToStrike(player);
            if (config.rotationEnabled()) {
                selected = selectTarget(client, player);
                if (selected == null) {
                    resetRotations(client);
                    return;
                }
                rotationTarget = selected;
                DashRotationController.updateTarget(client, Owner.TRIGGER_BOT, selected, config.rotationStyle(),
                        config.silentRotation(), ready, (float) config.range(), dispatchedAttacks, config.attackFilters());
                DashRotationController.tick(client, Owner.TRIGGER_BOT);
                client.gameRenderer.pick(1.0F);
            } else {
                resetRotations(client);
            }
            if (!ready) return;
        }
        if (!(config.attackFilters().pick(player, config.range()) instanceof EntityHitResult hit)
                || !(hit.getEntity() instanceof LivingEntity target) || !eligible(player, target)
                || selected != null && selected != target) return;
        if (player.getEyePosition(1.0F).distanceToSqr(hit.getLocation()) > config.range() * config.range()
                || !player.isWithinAttackRange(target.getBoundingBox(), 0.0)) return;

        int oldSlot = player.getInventory().getSelectedSlot();
        boolean changedSlot = false;
        try {
            if (config.shieldBreaker() && !config.attackFilters().requiresSword()
                    && target instanceof Player targetPlayer && targetPlayer.isBlocking()) {
                for (int slot = 0; slot < 9; slot++) {
                    if (player.getInventory().getItem(slot).is(ItemTags.AXES)) {
                        if (slot != oldSlot) { player.getInventory().setSelectedSlot(slot); changedSlot = true; }
                        break;
                    }
                }
            }
            if (!player.isWithinAttackRange(target.getBoundingBox(), 0.0)) return;
            boolean resetSprint = config.sprintReset() && player.isSprinting();
            if (resetSprint) {
                player.setSprinting(false);
                ((LocalPlayerSprintAccessor) player).dash$syncSprinting();
            }
            // Capture readiness before vanilla consumes the cooldown. Do not report a cancelled attack.
            boolean criticalReady = HudSettings.hitFeedback() && AimCritTiming.isReady(player);
            if (!rw) ManualHitFeedback.recordTriggerBot(client, hit, criticalReady);
            client.gameMode.attack(player, target);
            if (rw) {
                // Fabric can cancel attack(). Vanilla resets the cooldown only on dispatch.
                if (player.getAttackStrengthScale(0) != 0) {
                    if (resetSprint && client.player == player && player.isAlive()) player.setSprinting(true);
                    return;
                }
                ManualHitFeedback.recordTriggerBot(client, hit, criticalReady);
                performedTick = player.tickCount;
                rwAttempts.performed();
            }
            lastAttackNanos = System.nanoTime();
            player.swing(InteractionHand.MAIN_HAND);
            dispatchedAttacks++;
        } finally {
            if (changedSlot) player.getInventory().setSelectedSlot(oldSlot);
        }
    }
    private static void tryAirSwing(Minecraft client, LocalPlayer player, LivingEntity target) {
        if (!DashRotationController.rwAirReady(player, target) || !eligible(player, target)
                || !player.isWithinAttackRange(target.getBoundingBox(), 0.0)
                || !RwView.inFrame(player, target.getBoundingBox()) || !visiblePart(player, target, player.getEyePosition(1))
                || !player.getMainHandItem().isItemEnabled(client.level.enabledFeatures())) return;
        // A third player can mask the selected target while the empty lane beside it stays clear.
        // Only discharge a pending miss when both the subject and that lane are unobstructed.
        Vec3 eye = player.getEyePosition(1);
        Vec3 center = target.getBoundingBox().getCenter();
        Vec3 segment = center.subtract(eye);
        var subject = ProjectileUtil.getEntityHitResult(player, eye, center,
                player.getBoundingBox().expandTowards(segment).inflate(1),
                EntitySelector.CAN_BE_PICKED, segment.lengthSqr());
        if (subject == null || subject.getEntity() != target) return;
        if (target.isInterpolating()) {
            var latest = target.getBoundingBox().move(target.getInterpolation().position().subtract(target.position()));
            if (latest.contains(eye) || latest.clip(eye, eye.add(player.getViewVector(1)
                    .scale(player.entityInteractionRange()))).isPresent()) return;
        }
        // Never turn a planned miss into block breaking, a hit on another player, or a grass exception.
        if (client.hitResult == null || client.hitResult.getType() != HitResult.Type.MISS
                || player.raycastHitResult(1, player).getType() != HitResult.Type.MISS) {
            DashRotationController.rwBlockedMiss(player, target);
            return;
        }
        // Vanilla startAttack returns false for a MISS, including a successful one. A cancelled
        // action won't reset the cooldown. Count only a real, newly discharged swing.
        if (player.getMainHandItem().has(DataComponents.PIERCING_WEAPON)) {
            // Vanilla routes piercing weapons to an area attack even on MISS. Apply only
            // the ordinary MISS cooldown and hand swing, never a piercing attack.
            if (client.gameMode.hasMissTime()) client.missTime = 10;
            player.resetAttackStrengthTicker();
            player.swing(InteractionHand.MAIN_HAND);
        } else {
            ((MinecraftAttackInvoker) client).dash$startAttack();
        }
        if (player.getAttackStrengthScale(0) != 0) return;
        rwAttempts.performed();
        performedTick = player.tickCount;
        lastAttackNanos = System.nanoTime();
    }

    private static boolean readyToStrike(LocalPlayer player) {
        if (player.getAttackStrengthScale(.5F) < 1.0F || player.cannotAttackWithItem(player.getMainHandItem(), 0)) return false;
        if (config.minAttackIntervalMs() > 0 && lastAttackNanos != 0
                && System.nanoTime() - lastAttackNanos < config.minAttackIntervalMs() * 1_000_000L) return false;
        AttackMode mode = config.attackMode();
        if (mode == AttackMode.SMART) {
            return (!player.onGround() || groundedTicks >= SMART_GROUNDED_TICKS)
                    && DashCombat.smartCriticalReady(player, config.sprintReset());
        }
        boolean jumping = !player.onGround() && !player.isInWater() && !player.isInLava()
                && !player.onClimbable() && !player.isPassenger() && !player.getAbilities().flying
                && !player.isFallFlying() && !player.isMobilityRestricted();
        if (jumping && (player.getDeltaMovement().y >= 0 || player.fallDistance <= 0)) return false;
        return mode != AttackMode.CRITICALS || jumping && (!player.isSprinting() || config.sprintReset());
    }
    private static void updateGrounding(LocalPlayer player) {
        if (!player.onGround()) {
            clearGrounding();
            return;
        }
        int tick = player.tickCount;
        if (tick == lastGroundedPlayerTick) return;
        groundedTicks = tick - lastGroundedPlayerTick == 1
                ? Math.min(SMART_GROUNDED_TICKS, groundedTicks + 1) : 1;
        lastGroundedPlayerTick = tick;
    }
    private static void clearGrounding() {
        groundedTicks = 0;
        lastGroundedPlayerTick = Integer.MIN_VALUE;
    }
    private static boolean visiblePart(LocalPlayer player, LivingEntity target, Vec3 eye) {
        CombatAttackFilters filters = config.attackFilters();
        if (filters.hasClearPath(player, eye, target.getEyePosition(1))) return true;
        if (!usesRw()) return false;
        AABB b = target.getBoundingBox();
        Vec3 mid = b.getCenter();
        return filters.hasClearPath(player, eye, mid)
                || filters.hasClearPath(player, eye, mid.add(0, -.32 * b.getYsize(), 0));
    }

    private static LivingEntity selectTarget(Minecraft client, LocalPlayer player) {
        LivingEntity best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        double retainedAngle = Double.POSITIVE_INFINITY;
        Vec3 eye = player.getEyePosition(1.0F);
        double reach = Math.min(config.range(), player.entityInteractionRange());
        for (Entity entity : client.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !eligible(player, living)) continue;
            double distance = distanceToBox(eye, living.getBoundingBox());
            if (distance > reach * reach || (usesRw() && !RwView.inFrame(player, living.getBoundingBox()))
                    || !visiblePart(player, living, eye)) continue;
            double angle = DashRotationController.fovTo(player, living);
            if (angle > config.fov() * .5) continue;
            double score = switch (config.priority()) {
                case NEAREST -> distance;
                case HEALTH -> living.getHealth() + living.getAbsorptionAmount();
                case FOV -> angle;
            };
            if (living == rotationTarget) retainedAngle = angle;
            if (score < bestScore) { bestScore = score; best = living; }
        }
        // A sub-step difference between two visible FOV candidates should not throw
        // away both alignment samples on every tick. Never widen the selected FOV.
        if (usesRw() && best != null && best != rotationTarget && config.priority() == DashCombat.SortMode.FOV
                && retainedAngle - bestScore <= DashRotationController.sensitivityStep(client.options.sensitivity().get())) {
            return rotationTarget;
        }
        // Retention only: never displace a valid in-range target or extend the attack ray.
        if (best == null && config.rotationStyle() == RotationStyle.RW && rotationTarget != null
                && eligible(player, rotationTarget)) {
            double focus = reach + DashRotationController.rwFocus(rotationTarget);
            if (distanceToBox(eye, rotationTarget.getBoundingBox()) <= focus * focus
                    && withinTrackingFov(player, rotationTarget)
                    && RwView.inFrame(player, rotationTarget.getBoundingBox()) && visiblePart(player, rotationTarget, eye))
                return rotationTarget;
        }
        return best;
    }
    private static boolean withinTrackingFov(LocalPlayer player, LivingEntity previous) {
        // Retain only an already visible target. At end tick the actual current angle
        // must still be inside the configured FOV before any attack is permitted.
        double halfFov = config.fov() * .5;
        if (DashRotationController.fovTo(player, previous) <= halfFov) return true;
        if (!previous.isInterpolating()) return false;
        Vec3 latest = previous.getInterpolation().position();
        return previous.position().distanceToSqr(latest) <= 1.5 * 1.5
                && DashRotationController.fovTo(player, latest) <= halfFov;
    }

    private static double distanceToBox(Vec3 eye, AABB box) {
        return eye.distanceToSqr(new Vec3(Mth.clamp(eye.x, box.minX, box.maxX),
                Mth.clamp(eye.y, box.minY, box.maxY), Mth.clamp(eye.z, box.minZ, box.maxZ)));
    }
    private static boolean eligible(LocalPlayer player, LivingEntity target) {
        return target != player && target.level() == player.level() && target.isAlive() && !target.isRemoved()
                && !target.isSpectator() && target.isAttackable() && targets(targetType(target))
                && config.attackFilters().allowsTarget(target)
                && !DashClientClient.blocksFriendlyAttack(target)
                && (!config.ignoreFriends() || !Friends.isFriendPlayer(target));
    }
    private static boolean readyContext(Minecraft client) {
        return canInteract(client) && (!usesRw() || (!WardenModule.isRunning() && !WardenTeach.active()
                && !client.options.getCameraType().isMirrored()
                && !client.player.isPassenger() && !client.player.isSleeping()
                && !client.player.isFallFlying() && !client.player.isSwimming())) && client.player.isAlive() && !client.player.isSpectator()
                && allowsHeldItem(client.player.getMainHandItem(), config.weaponOnly())
                && !config.attackFilters().blocksAttack(client.player) && !client.player.isHandsBusy()
                && !InventoryBindSupport.busy(client) && client.getCameraEntity() == client.player
                && client.mouseHandler.isMouseGrabbed() && !client.gameMode.isDestroying() && !Freelook.isActive(client);
    }
    static boolean allowsHeldItem(ItemStack held, boolean weaponOnly) {
        if (held.getItem() instanceof CrossbowItem) return false;
        return !weaponOnly || held.is(ItemTags.SWORDS) || held.is(ItemTags.AXES)
                || held.is(ItemTags.SPEARS) || held.is(Items.MACE) || held.is(Items.TRIDENT);
    }
    private static boolean canInteract(Minecraft client) {
        return client.player != null && client.level != null && client.gameMode != null
                && client.screen == null && client.getOverlay() == null && !client.isPaused()
                && client.isWindowActive() && !SaveMode.isPaused();
    }
    private static TargetType targetType(LivingEntity target) {
        if (target instanceof Player) return TargetType.PLAYERS;
        if (!(target instanceof Mob)) return null;
        if (target instanceof NeutralMob) return TargetType.NEUTRAL;
        return target instanceof Enemy ? TargetType.HOSTILE : TargetType.PASSIVE;
    }
    enum TargetType {
        PLAYERS("players", "Гравці"), HOSTILE("hostile", "Ворожі"),
        NEUTRAL("neutral", "Нейтральні"), PASSIVE("passive", "Мирні");
        final String key;
        final String label;
        TargetType(String key, String label) { this.key = key; this.label = label; }
    }
}
