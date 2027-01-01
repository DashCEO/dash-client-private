package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashHudLayout.Widget;
import com.dash.client.client.render.sky.DashSkyRenderer;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import com.dash.client.client.render.PackWorldOverlays;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public class DashClientClient implements ClientModInitializer {

    public static final String PLAYER_NAME = "DashVisuals";

    private static KeyMapping openMenuKey;

    private static boolean hudEnabled = true;
    private static boolean fpsEnabled = true;
    private static boolean keysEnabled = true;

    private static boolean targetHudEnabled = true;
    private static boolean hitParticlesEnabled = true;
    private static final int MAX_PENDING_HITS = 16;
    private static final long HIT_CONFIRMATION_NANOS = 750_000_000L;
    private static final ArrayDeque<PendingHit> pendingHits = new ArrayDeque<>();
    private static boolean totemCounterEnabled = true;
    private static boolean potionHudEnabled = true;
    private static boolean armorHudEnabled = true;
    private static boolean noFireEnabled = false;
    private static boolean targetRenderEnabled = true;

    private static boolean nightVisionEnabled = false;
    private static MobEffectInstance dashNightVisionEffect;


    // ==================== GETTERS ====================

    public static boolean isNoFireEnabled() {
        return noFireEnabled && !SaveMode.isPaused();
    }

    public static boolean isNightVisionEnabled() {
        return nightVisionEnabled && !SaveMode.isPaused();
    }

    // ==================== NIGHT VISION ====================

    private static void tickNightVision(Minecraft client) {
        LocalPlayer player = client.player;

        if (player == null) {
            dashNightVisionEffect = null;
            return;
        }

        MobEffectInstance current = player.getEffect(MobEffects.NIGHT_VISION);
        if (!isNightVisionEnabled()) {
            if (current != null && current == dashNightVisionEffect
                    && current.getAmplifier() == 0 && !current.isVisible() && !current.showIcon()) {
                player.removeEffect(MobEffects.NIGHT_VISION);
            }
            dashNightVisionEffect = null;
            return;
        }

        if (current == null || (current == dashNightVisionEffect && current.getDuration() < 40)) {
            player.addEffect(new MobEffectInstance(
                    MobEffects.NIGHT_VISION,
                    1000000,
                    0,
                    false,
                    false,
                    false
            ));
            dashNightVisionEffect = player.getEffect(MobEffects.NIGHT_VISION);
        }
    }

    static void onPause(Minecraft client) {
        PauseManager.step("Target HUD", TargetActivity::reset);
        PauseManager.step("Target ESP", TargetEsp::clear);
        PauseManager.step("Jump Circles", JumpCircles::reset);
        PauseManager.step("Motion Blur", MotionBlur::reset);
        PauseManager.step("Freelook", Freelook::reset);
        PauseManager.step("Zoom", Zoom::reset);
        PauseManager.step("FT Helper", com.dash.client.client.helper.FTHelper::pause);
        PauseManager.step("TNT Timer", TntTimer::reset);
        pendingHits.clear();
        PauseManager.step("Hit Feedback", ManualHitFeedback::clear);
        PauseManager.step("Night Vision", () -> tickNightVision(client));
        PauseManager.step("Auto Chunk Reload", AutoChunkReload::reset);
        PauseManager.step("Ore Highlight", OreHighlight::reset);
    }

    private static void renderIndicators(MultiBufferSource consumers) {
        TargetEsp.render(consumers, Minecraft.getInstance());
        ChinaHat.render(consumers);
        OreHighlight.render(consumers);
    }

    private static void registerModuleTick(ClientTickEvents.EndTick callback) {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!SaveMode.isPaused()) callback.onEndTick(client);
        });
    }

    static Map<String, Boolean> profileModules() {
        Map<String, Boolean> states = new LinkedHashMap<>();
        for (var tab : Tab.values()) {
            for (var module : tab.modules) {
                if (isProfileModule(module.label())) states.put(module.label(), module.isEnabled());
            }
        }
        return states;
    }

    record DashboardModule(String id, String category, Supplier<String> label, BooleanSupplier enabled,
                           Runnable toggle, Runnable configure) {}

    static List<DashboardModule> dashboardModules() {
        return DashboardModules.ALL;
    }

    private static final class DashboardModules {
        private static final List<DashboardModule> ALL = collect();

        private static List<DashboardModule> collect() {
            List<DashboardModule> choices = new ArrayList<>();
            for (var tab : Tab.values()) {
                for (var module : tab.modules) {
                    String id = module.label();
                    String category = switch (tab) {
                        case VISUALS -> switch (id) {
                            case "Auto Chunk Reload", "Ore Highlight", "Night Vision", "Background Blur", "No Render" -> "Render";
                            default -> "Visuals";
                        };
                        case COSMETICS -> "Cosmetics";
                        case HUD -> "HUD";
                        case FT_HELPER -> "FT Helper";
                    };
                    choices.add(new DashboardModule(id, category, module::displayName, module.enabledState(),
                            module.activate(), module.configure()));
                }
            }
            return List.copyOf(choices);
        }
    }

    static boolean dashboardKey(KeyEvent event) {
        return openMenuKey != null && openMenuKey.matches(event);
    }

    static boolean hudWidgetFeatureEnabled(DashHudLayout.Widget widget) {
        return switch (widget) {
            case WATERMARK -> hudEnabled;
            case FPS -> fpsEnabled;
            case KEYSTROKES -> keysEnabled;
            case ARMOR -> armorHudEnabled;
            case POTIONS -> potionHudEnabled;
            case TARGET -> targetHudEnabled;
            case TOTEMS -> totemCounterEnabled;
            case HELPER -> com.dash.client.client.helper.HelperConfig.get().hud();
            case HIT_FEEDBACK -> HudSettings.hitFeedback();
            default -> false;
        };
    }

    static void setHudWidgetEnabled(DashHudLayout.Widget widget, boolean enabled) {
        switch (widget) {
            case WATERMARK -> hudEnabled = enabled;
            case FPS -> fpsEnabled = enabled;
            case KEYSTROKES -> keysEnabled = enabled;
            case ARMOR -> armorHudEnabled = enabled;
            case POTIONS -> potionHudEnabled = enabled;
            case TARGET -> targetHudEnabled = enabled;
            case TOTEMS -> totemCounterEnabled = enabled;
            case HELPER -> com.dash.client.client.helper.HelperConfig.set("hud", enabled);
            case HIT_FEEDBACK -> {
                if (HudSettings.hitFeedback() != enabled) HudSettings.toggleHitFeedback();
            }
        }
    }

    static void applyProfileModules(Map<String, Boolean> states) {
        for (var tab : Tab.values()) {
            for (var module : tab.modules) {
                Boolean enabled = states.get(module.label());
                if (enabled != null && isProfileModule(module.label()) && enabled != module.isEnabled()) {
                    module.activate().run();
                }
            }
        }
    }

    private static boolean isProfileModule(String label) {
        return switch (label) {
            case "Auto Chunk Reload", "Cosmic Sky", "Background Blur" -> false;
            default -> true;
        };
    }
    // ==================== INIT ====================

    @Override
    public void onInitializeClient() {
        DashRenderManager.register();
        DashConfigSession.capture();
        HudSettings.load();
        NoRender.initialize();
        Atmosphere.initialize();
        Atmosphere.registerCommands();
        TargetEsp.load();
        com.dash.client.client.helper.FTHelper.register();
        TntTimer.register();
        RadiusVisualizer.register();
        Freelook.register();
        Zoom.register();
        JumpCircles.register();
        MotionBlur.register();
        Wings.register();
        DashAppearance.load();
        DashHudLayout.load();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> NoRender.finishSaving());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            Freelook.reset();
            Zoom.reset();
            TntTimer.reset();
            NoRender.clearView();
            ManualHitFeedback.clear();
            TargetEsp.clear();
            DashHudLayout.clearTransient();
            DashTelemetry.reset();
            pendingHits.clear();
            dashNightVisionEffect = null;
        });
        DashProfiles.register();
        DashModuleBindings.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            ManualHitFeedback.clear();
            DashConfigSession.saveOnExit("HUD", HudSettings::save);
            DashConfigSession.saveOnExit("appearance", DashAppearance::save);
            DashConfigSession.saveOnExit("HUD layout", DashHudLayout::save);
            DashConfigSession.saveOnExit("Target ESP", TargetEsp::save);
        });
        AttackEntityCallback.EVENT.register((player, level, hand, target, hitResult) -> {
            var client = Minecraft.getInstance();
            if (!SaveMode.isPaused() && level.isClientSide() && level == client.level && player == client.player && !player.isSpectator()) {
                if (target != player && target instanceof LivingEntity living) {
                    TargetEsp.recordAttack(living);
                }
            }
            recordLocalAttack(player, level, target);
            return InteractionResult.PASS;
        });

        openMenuKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping(
                        "key.dash-visuals.open_menu",
                        InputConstants.Type.KEYSYM,
                        GLFW.GLFW_KEY_RIGHT_SHIFT,
                        KeyMapping.Category.MISC
                )
        );

        registerModuleTick(DashBindInput::tick);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (SaveMode.isPaused()) {
                DashHudLayout.clearTransient();
                DashTelemetry.reset();
                PauseManager.discardBindingInput();
                return;
            }
            DashHudLayout.tick(client);
            DashTelemetry.tick(client,DashHudLayout.enabled(Widget.COOLDOWNS));
            ManualHitFeedback.tick(client);
            if (!hitParticlesEnabled || client.player == null || client.level == null) {
                pendingHits.clear();
            } else if (!pendingHits.isEmpty()) {
                expirePendingHits(System.nanoTime());
            }
            if (targetHudEnabled) {
                TargetActivity.tick(client);
            } else {
                TargetActivity.reset();
            }
            while (openMenuKey.consumeClick()) {
                if (client.screen instanceof DashDashboardScreen dashboard) {
                    dashboard.onClose();
                } else if (client.screen == null) {
                    client.setScreen(new DashDashboardScreen());
                }
            }

            tickNightVision(client);
        });
        registerModuleTick(TerrainVisuals::refresh);
        WorldRenderEvents.BEFORE_ENTITIES.register(context -> DashSkyRenderer.renderCloudShadows());
        WorldRenderEvents.AFTER_ENTITIES.register(Atmosphere::render);
        registerModuleTick(client -> TargetEsp.tick(client, TargetEsp.aimTrackingEnabled() ? getAimedTarget(client) : null));
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            if (TargetEsp.isEnabled() || ChinaHat.isEnabled() || OreHighlight.isEnabled()) {
                PackWorldOverlays.indicators(context.consumers(), DashClientClient::renderIndicators);
            }
        });
        registerModuleTick(AutoChunkReload::tick);
        registerModuleTick(OreHighlight::tick);

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("dash-client", "hud"),
                (graphics, tickCounterObj) -> {

                    Minecraft client = Minecraft.getInstance();

                    DashHud.drawWatermark(graphics, client);
                    if (client.player == null || client.level == null || client.options.hideGui) {
                        return;
                    }
                    if (client.screen instanceof DashDashboardScreen || client.screen instanceof DashHudEditor) return;
                    boolean paused = SaveMode.isPaused();
                    boolean showActiveStatus = !paused && client.screen == null && isMultiplayerWorld(client);
                    if (showActiveStatus && !hudEnabled) drawActiveStatus(graphics, client);
                    if (paused) return;

                    if (targetRenderEnabled) {
                        LivingEntity target = getAimedTarget(client);

                        if (target != null
                                && client.player.distanceTo(target) <= 3.0F) {

                            int centerX = client.getWindow().getGuiScaledWidth() / 2;
                            int centerY = client.getWindow().getGuiScaledHeight() / 2;

                            float time = (System.currentTimeMillis() % 2000) / 2000.0F;
                            float angleOffset = time * (float) Math.PI * 2;
                            float radius = 30.0F;
                            int segments = 20;
                            int ringColor = TargetEsp.isEnabled() ? 0xFFC0EDFF : 0xFFBB86FC;

                            int x1 = (int) (centerX + Math.cos(angleOffset) * radius);
                            int y1 = (int) (centerY + Math.sin(angleOffset) * radius);
                            for (int i = 1; i <= segments; i++) {
                                float angle = angleOffset + (float) (i * Math.PI * 2 / segments);
                                int x2 = (int) (centerX + Math.cos(angle) * radius);
                                int y2 = (int) (centerY + Math.sin(angle) * radius);

                                drawLine(graphics, x1, y1, x2, y2, ringColor);
                                x1 = x2;
                                y1 = y2;
                            }
                        }
                    }

                    drawHud(graphics, client, showActiveStatus);
                }
        );
        com.dash.client.client.runtime.LoaderRuntimeBridge.register();
    }

    static boolean isMultiplayerWorld(Minecraft client) {
        var listener = client.getConnection();
        if (listener == null || !listener.getConnection().isConnected()) return false;
        // The LAN host still uses the integrated server's memory connection.
        var server = client.getSingleplayerServer();
        return !listener.getConnection().isMemoryConnection() || (server != null && server.isPublished());
    }

    private static void drawActiveStatus(GuiGraphics graphics, Minecraft client) {
        String label = "DashVisuals · ACTIVE";
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(5, 3).scale(0.75F);
            graphics.fill(0, 0, client.font.width(label) + 6, 12, 0x40000000);
            graphics.drawString(client.font, label, 3, 2, 0xFFBFBFBF, true);
        } finally {
            pose.popMatrix();
        }
    }

    private static void drawHud(GuiGraphics graphics, Minecraft client, boolean reserveStatusSpace) {
        DashHud.drawPanels(graphics,client,reserveStatusSpace);
        HelperHUD.render(graphics,client);
        if (targetHudEnabled) DashHud.drawTarget(graphics,client,getAimedTarget(client));
        DashHudLayout.drawExtras(graphics,client);
    }

    // ==================== RENDER LINE ====================

    private static void drawLine(
            GuiGraphics graphics,
            int x1,
            int y1,
            int x2,
            int y2,
            int color
    ) {
        int dx = Math.abs(x2 - x1);
        int dy = Math.abs(y2 - y1);

        int sx = x1 < x2 ? 1 : -1;
        int sy = y1 < y2 ? 1 : -1;

        int err = dx - dy;
        boolean horizontalRuns = dx >= dy;
        int startX = x1;
        int startY = y1;

        while (x1 != x2 || y1 != y2) {
            int previousX = x1;
            int previousY = y1;
            int e2 = 2 * err;
            if (e2 > -dy) {
                err -= dy;
                x1 += sx;
            }
            if (e2 < dx) {
                err += dx;
                y1 += sy;
            }

            if (horizontalRuns ? y1 != previousY : x1 != previousX) {
                fillLineRun(graphics, startX, startY, previousX, previousY, color);
                startX = x1;
                startY = y1;
            }
        }
        fillLineRun(graphics, startX, startY, x1, y1, color);
    }

    private static void fillLineRun(GuiGraphics graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
    }

    private static LivingEntity getAimedTarget(Minecraft client) {
        if (client.player == null || client.hitResult == null) {
            return null;
        }

        if (client.hitResult instanceof EntityHitResult hit
                && hit.getEntity() instanceof LivingEntity target
                && target != client.player
                && target.isAlive()) {
            return target;
        }

        return null;
    }


    // ==================== HIT PARTICLES ====================

    private static void recordLocalAttack(Player player, Level level, Entity entity) {
        if (!level.isClientSide()) return;

        Minecraft client = Minecraft.getInstance();
        if (!hitParticlesEnabled || SaveMode.isPaused() || level != client.level
                || player != client.player || player.isSpectator() || entity == player
                || !(entity instanceof LivingEntity target) || !target.isAlive()) {
            return;
        }

        long now = System.nanoTime();
        expirePendingHits(now);
        pendingHits.removeIf(hit -> hit.player() == player && hit.target() == target);
        if (pendingHits.size() >= MAX_PENDING_HITS) pendingHits.removeFirst();
        pendingHits.addLast(new PendingHit(player, target, now));
    }

    private static void expirePendingHits(long now) {
        while (!pendingHits.isEmpty() && now - pendingHits.getFirst().time() > HIT_CONFIRMATION_NANOS) {
            pendingHits.removeFirst();
        }
    }

    public static void onDamageEvent(ClientboundDamageEventPacket packet) {
        Minecraft client = Minecraft.getInstance();
        if (SaveMode.isPaused() || !hitParticlesEnabled || client.player == null || client.level == null
                || !(client.level.getEntity(packet.entityId()) instanceof LivingEntity target)
                || target == client.player || client.player.distanceToSqr(target) > 144.0) {
            return;
        }

        int localId = client.player.getId();
        boolean explicitLocalHit = packet.sourceCauseId() == localId && packet.sourceDirectId() == localId;
        // Legacy protocol translation can omit both attacker IDs for an ordinary hit.
        boolean anonymousHit = packet.sourceCauseId() == -1 && packet.sourceDirectId() == -1
                && packet.sourceType().is(DamageTypes.GENERIC) && packet.sourcePosition().isEmpty();
        if (!explicitLocalHit && !anonymousHit) return;

        expirePendingHits(System.nanoTime());
        boolean recentLocalAttack = pendingHits.removeIf(hit -> hit.player() == client.player && hit.target() == target);
        if (!explicitLocalHit && !recentLocalAttack) return;

        if (target instanceof Player player && DashSparkParticle.spawn(client, player)) {
            return;
        }

        RandomSource random = client.level.random;
        double radius = Math.min(target.getBbWidth() * .55, .65);
        for (int i = 0; i < 5; i++) {
            double angle = random.nextDouble() * Math.TAU;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            double y = target.getY() + target.getBbHeight() * (.42 + random.nextDouble() * .25);
            if (client.particleEngine.createParticle(ParticleTypes.CRIT,
                    target.getX() + dx * radius, y, target.getZ() + dz * radius,
                    dx * .46, .27 + random.nextDouble() * .20, dz * .46) instanceof SingleQuadParticle spark) {
                spark.setColor(.75F + random.nextFloat() * .22F, .28F, 1.0F);
            }
        }
    }

    private record PendingHit(Player player, LivingEntity target, long time) {}

        private record Module(String label, String ukrainian, String russian,
                              BooleanSupplier enabledState, Runnable activate, Runnable configure) {
            Module(String label, String ukrainian, String russian, BooleanSupplier enabled, Runnable toggle) {
                this(label, ukrainian, russian, enabled, toggle, null);
            }

            String displayName() {
                return label.equals("RadiusVisualizer") ? "Radius" : text(ukrainian, russian, label);
            }
            boolean isEnabled() {
                return enabledState.getAsBoolean();
            }
        }

        private enum Tab {
            VISUALS(
                    new Module("Jump Circles", "Кола стрибка", "Круги прыжка", JumpCircles::isEnabled, JumpCircles::toggle),
                    new Module("Motion Blur", "Розмиття руху", "Размытие движения", MotionBlur::isEnabled, MotionBlur::toggle),
                    new Module("Auto Chunk Reload", "Автооновлення чанків", "Обновление чанков",
                            HudSettings::autoChunkReload, HudSettings::toggleAutoChunkReload),
                    new Module("Atmosphere", "Атмосфера", "Атмосфера", Atmosphere::isEnabled, Atmosphere::toggle, () -> {
                        Minecraft client = Minecraft.getInstance();
                        client.setScreen(new AtmosphereScreen(client.screen));
                    }),
                    new Module("Cosmic Sky", "Космічне небо", "Космическое небо", CosmicSky::isEnabled, CosmicSky::toggle),
                    new Module("No Fire", "Приховати вогонь", "Скрыть огонь", () -> noFireEnabled, () -> noFireEnabled = !noFireEnabled),
                    new Module("No Render", "No Render", "No Render", NoRender::isEnabled,
                            () -> NoRender.setEnabled(!NoRender.isEnabled())),
                    new Module("Target ESP", "Контур цілі", "Контур цели", TargetEsp::isEnabled, TargetEsp::toggle, () -> {
                        Minecraft client = Minecraft.getInstance();
                        client.setScreen(new TargetEspScreen(client.screen));
                    }),
                    new Module("Ore Highlight", "Підсвітка руд", "Подсветка руд", OreHighlight::isEnabled, OreHighlight::toggle),
                    new Module("Target Render", "Позначка цілі", "Метка цели",
                            () -> targetRenderEnabled, () -> targetRenderEnabled = !targetRenderEnabled),
                    new Module("Hit Particles", "Іскри від удару", "Искры от удара",
                            () -> hitParticlesEnabled, () -> hitParticlesEnabled = !hitParticlesEnabled),
                    new Module("Night Vision", "Нічне бачення", "Ночное зрение",
                            () -> nightVisionEnabled, () -> nightVisionEnabled = !nightVisionEnabled),
                    new Module("Background Blur", "Розмиття фону", "Размытие фона", HudSettings::blur, HudSettings::toggleBlur),
                    new Module("Zoom", "Наближення", "Приближение", Zoom::isEnabled, Zoom::toggle),
                    new Module("Freelook", "Вільний огляд", "Свободный обзор", Freelook::isEnabled, Freelook::toggle)),
        COSMETICS(
                    new Module("China Hat", "Конусний капелюх", "Коническая шляпа", ChinaHat::isEnabled, ChinaHat::toggle),
                    new Module("Wings", "Крила", "Крылья", Wings::isEnabled, Wings::toggle),
                    new Module("Goth Skin", "Готичний скін", "Готический скин", GothSkin::isEnabled, GothSkin::toggle)),
            FT_HELPER(
                new Module("FTHelper", "FT Helper", "FT Helper", com.dash.client.client.helper.FTHelper::isEnabled,
                        com.dash.client.client.helper.FTHelper::toggle),
                new Module("RadiusVisualizer", "Radius", "Radius", RadiusVisualizer::isEnabled, RadiusVisualizer::toggle),
                new Module("TNT Timer", "Таймер TNT", "Таймер TNT", TntTimer::isEnabled, TntTimer::toggle)),
        HUD(
                    new Module("Watermark", "Логотип Dash", "Логотип Dash", () -> hudEnabled,
                            () -> DashHudLayout.toggle(Widget.WATERMARK), () -> {
                        Minecraft client = Minecraft.getInstance();
                        client.setScreen(new DashWatermarkScreen(client.screen));
                    }),
                    new Module("Target HUD", "Панель цілі", "Панель цели", () -> targetHudEnabled, () -> targetHudEnabled = !targetHudEnabled),
                    new Module("FPS Counter", "Лічильник FPS", "Счётчик FPS", () -> fpsEnabled, () -> fpsEnabled = !fpsEnabled),
                    new Module("Keystrokes", "Натискання клавіш", "Нажатия клавиш", () -> keysEnabled, () -> keysEnabled = !keysEnabled),
                    new Module("Totem Counter", "Лічильник тотемів", "Счётчик тотемов",
                            () -> totemCounterEnabled, () -> totemCounterEnabled = !totemCounterEnabled),
                    new Module("Potion HUD", "Ефекти зілля", "Эффекты зелий", () -> potionHudEnabled, () -> potionHudEnabled = !potionHudEnabled),
                    new Module("Armor HUD", "Стан броні", "Состояние брони", () -> armorHudEnabled, () -> armorHudEnabled = !armorHudEnabled),
                    new Module("Hit Feedback", "Останній удар", "Последний удар", HudSettings::hitFeedback, HudSettings::toggleHitFeedback));
            private final Module[] modules;

            Tab(Module... modules) {
                this.modules = modules;
            }
        }
}
