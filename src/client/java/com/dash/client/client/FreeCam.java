package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.render.PackWorldOverlays;
import java.util.List;
import java.util.Properties;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

/** FreeCam, FreeCamEntity, MouseState and the cubic return curve from the supplied source. */
public final class FreeCam {
    private static final ActionOptions CONFIG = new ActionOptions("dash-freecam.properties", FreeCam::capture);
    private static float speed = .5F;
    private static float returnMillis = 300;
    private static boolean disableOnDamage = true;
    private static int highlight = 1073807206;
    private static FreeCamEntity camera;
    private static LocalPlayer owner;
    private static float health;
    private static long startTime;
    private static long duration;
    private static Vec3 returnStart;
    private static float returnYaw;
    private static float returnPitch;

    private FreeCam() {}

    static void register() {
        if (!CONFIG.register(FreeCam::apply)) return;
        ClientTickEvents.END_CLIENT_TICK.register(FreeCam::onTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> disable());
        WorldRenderEvents.AFTER_ENTITIES.register(context -> render(Minecraft.getInstance()));
    }

    static boolean isEnabled() { return isActive() && returnStart == null; }
    public static boolean isActive() { return camera != null && !SaveMode.isPaused(); }
    public static boolean controlsPlayer(LocalPlayer player) {
        return isActive() && player == owner && Minecraft.getInstance().getCameraEntity() == camera;
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(DashModuleSettings.slider("freeCam.speed", text("Швидкість", "Скорость", "Speed"),
                "", () -> speed, n -> { speed = n.floatValue(); return CONFIG.save(); }, .1, 5, .05));
        out.add(DashModuleSettings.slider("freeCam.returnMillis", text("Повернення (мс)", "Анимация возврата (мс)", "Return animation (ms)"),
                text("0 для миттєвого повернення", "0 для мгновенного возврата", "Set 0 for instant return"),
                () -> returnMillis, n -> { returnMillis = n.floatValue(); return CONFIG.save(); }, 0, 1500, 25));
        out.add(DashModuleSettings.toggle("freeCam.disableOnDamage", text("Вимкнути при пораненні", "Отключать при уроне", "Disable on damage"),
                "", () -> disableOnDamage, v -> { disableOnDamage = v; return CONFIG.save(); }));
        out.add(new DashModuleSettings.Control("freeCam.highlight", DashModuleSettings.Kind.COLOR,
                text("Колір підсвічування", "Цвет подсветки", "Highlight color"), "", () -> highlight | 0xff000000,
                v -> { highlight = highlight & 0xff000000 | ((Number) v).intValue() & 0xffffff; return CONFIG.save(); },
                List.of(), 0, 0, 0));
        out.add(DashModuleSettings.slider("freeCam.opacity", text("Непрозорість (%)", "Непрозрачность (%)", "Opacity (%)"),
                "", () -> Math.round((highlight >>> 24) * (100F / 255)),
                v -> { highlight = Math.round(v.floatValue() * 2.55F) << 24 | highlight & 0xffffff; return CONFIG.save(); }, 0, 100, 1));
    }

    static void capture(Properties p) {
        p.setProperty("freeCam.speed", Float.toString(speed));
        p.setProperty("freeCam.returnMillis", Float.toString(returnMillis));
        p.setProperty("freeCam.disableOnDamage", Boolean.toString(disableOnDamage));
        p.setProperty("freeCam.highlight", Integer.toString(highlight));
    }

    static boolean apply(Properties p) {
        try {
            float nextSpeed = ActionOptions.number(p, "freeCam.speed", speed, .1F, 5);
            float nextDuration = ActionOptions.number(p, "freeCam.returnMillis", returnMillis, 0, 1500);
            boolean nextDisable = ActionOptions.flag(p, "freeCam.disableOnDamage", disableOnDamage);
            int color = Integer.parseInt(p.getProperty("freeCam.highlight", Integer.toString(highlight)));
            speed = nextSpeed;
            returnMillis = nextDuration;
            disableOnDamage = nextDisable;
            highlight = color;
            return CONFIG.save();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static void toggle() {
        Minecraft client = Minecraft.getInstance();
        if (isEnabled()) {
            if (returnMillis <= 0) disable();
            else beginReturn();
        } else if (isActive()) {
            returnStart = null;
        } else if (!SaveMode.isPaused() && client.player != null && client.level != null
                && client.player.isAlive() && client.getCameraEntity() == client.player && !WardenModule.isRunning()) {
            owner = client.player;
            health = owner.getHealth();
            Freelook.reset();
            camera = new FreeCamEntity(owner);
            client.setCameraEntity(camera);
        }
    }

    static void disable() {
        if (camera != null) {
            Minecraft client = Minecraft.getInstance();
            if (client.getCameraEntity() == camera) client.setCameraEntity(client.player);
            camera.discard();
        }
        owner = null;
        camera = null;
        returnStart = null;
    }

    public static boolean turn(Minecraft client, double yaw, double pitch) {
        if (!isActive() || client.getCameraEntity() != camera) return false;
        // Minecraft has already applied mouse sensitivity and inversion to these deltas.
        if (returnStart == null && client.screen == null) camera.turn(yaw, pitch);
        return true;
    }

    private static void beginReturn() {
        returnStart = camera.position();
        returnYaw = camera.getYRot();
        returnPitch = camera.getXRot();
        startTime = System.nanoTime();
        duration = (long) (returnMillis * 1_000_000.0);
    }

    static float ease(float t) {
        float f = 1F - t;
        return 1F - f * f * f;
    }

    private static void onTick(Minecraft client) {
        if (camera == null) return;
        if (SaveMode.isPaused() || client.player != owner || client.level != camera.level() || !owner.isAlive()
                || client.getCameraEntity() != camera || WardenModule.isRunning()) {
            disable();
            return;
        }
        camera.setOldPosAndRot();
        if (returnStart != null) {
            long elapsed = System.nanoTime() - startTime;
            if (elapsed >= duration) {
                disable();
                return;
            }
            float t = ease((float) elapsed / duration);
            camera.setPos(returnStart.lerp(owner.position(), t));
            camera.setYRot(returnYaw + Mth.wrapDegrees(owner.getYRot() - returnYaw) * t);
            camera.setXRot(Mth.lerp(t, returnPitch, owner.getXRot()));
            return;
        }
        if (client.screen == null && client.getOverlay() == null && !client.isPaused()
                && client.isWindowActive() && client.mouseHandler.isMouseGrabbed()) camera.update(client);
        if (disableOnDamage && owner.getHealth() < health) {
            toggle();
            return;
        }
        health = owner.getHealth();
    }

    private static void render(Minecraft client) {
        if (!isActive() || client.player != owner || client.level != camera.level() || (highlight >>> 24) == 0) return;
        float t = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 offset = owner.getPosition(t).subtract(owner.position());
        try (var ignored = PackWorldOverlays.collect(client)) {
            Gizmos.cuboid(owner.getBoundingBox().move(offset), GizmoStyle.fill(highlight)).setAlwaysOnTop();
        }
    }

    /** The camera marker is client-only. Keeping it out of the level prevents duplicate movement ticks. */
    private static final class FreeCamEntity extends Marker {
        private final EntityDimensions dimensions;

        FreeCamEntity(LocalPlayer player) {
            super(EntityType.MARKER, player.level());
            noPhysics = true;
            setInvisible(true);
            dimensions = EntityDimensions.fixed(0F, 0F).withEyeHeight(player.getEyeHeight());
            refreshDimensions();
            setPos(player.position());
            setYRot(player.getYRot());
            setXRot(player.getXRot());
            setOldPosAndRot();
        }

        @Override public EntityDimensions getDimensions(Pose pose) {
            return dimensions == null ? super.getDimensions(pose) : dimensions;
        }

        void update(Minecraft client) {
            var keys = client.options;
            int forward = (keys.keyUp.isDown() ? 1 : 0) - (keys.keyDown.isDown() ? 1 : 0);
            int left = (keys.keyLeft.isDown() ? 1 : 0) - (keys.keyRight.isDown() ? 1 : 0);
            int up = (keys.keyJump.isDown() ? 1 : 0) - (keys.keyShift.isDown() ? 1 : 0);
            if (forward == 0 && left == 0 && up == 0) return;
            setPos(position().add(step(getYRot(), getXRot(), speed, forward, left, up)));
        }
    }

    static Vec3 step(float yaw, float pitch, float amount, int forward, int left, int up) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        Vec3 view = new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
        Vec3 side = new Vec3(Math.cos(y), 0.0, Math.sin(y));
        return view.scale(amount * forward).add(side.scale(amount * left)).add(0, amount * up, 0);
    }
}
