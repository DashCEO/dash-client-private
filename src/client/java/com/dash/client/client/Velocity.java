package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.core.DashRotationController;
import java.util.List;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** The two donor event types are dispatched separately to avoid casting an unrelated packet. */
public final class Velocity {
    private enum Mode { NORMAL, LEGIT }
    private static final ActionOptions CONFIG = new ActionOptions("dash-velocity.properties", Velocity::capture);
    private static boolean enabled;
    private static Mode mode = Mode.LEGIT;
    private static boolean jump = true;
    private static boolean respectForward = true;
    private static Vec3 motion = Vec3.ZERO;
    private static int tickTimer;
    private static LocalPlayer damaged;
    private static ClientPacketListener fallbackConnection;

    private Velocity() {}

    static void register() { CONFIG.register(Velocity::apply); }
    static boolean isEnabled() { return enabled && !SaveMode.isPaused(); }
    public static boolean isActive() { return isEnabled(); }

    static void toggle() {
        if (SaveMode.isPaused()) return;
        enabled = !enabled;
        resetConnection();
        CONFIG.save();
    }

    static void disable() {
        enabled = false;
        resetConnection();
    }

    static void reset() {
        motion = Vec3.ZERO;
        tickTimer = 0;
        damaged = null;
    }

    private static void resetConnection() {
        reset();
        fallbackConnection = null;
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(DashModuleSettings.choice("velocity.mode", text("Режим відкидання", "Режим анти-отбрасывания", "Knockback mode"),
                "", () -> mode.ordinal(), i -> { mode = Mode.values()[i]; reset(); return CONFIG.save(); },
                List.of(text("Звичайний", "Обычный", "Normal"), text("Легітний", "Легитный", "Legit"))));
        if (mode == Mode.LEGIT) {
            out.add(DashModuleSettings.toggle("velocity.jump", text("Стрибати", "Прыгать в легит", "Jump when grounded"),
                    "", () -> jump, v -> { jump = v; return CONFIG.save(); }));
            out.add(DashModuleSettings.toggle("velocity.forward", text("Легітний", "Легитный", "Legit"),
                    text("Зберігати рух уперед", "Сохранять движение вперёд", "Keep forward input"),
                    () -> respectForward, v -> { respectForward = v; return CONFIG.save(); }));
        }
    }

    static void capture(Properties p) {
        p.setProperty("module.Velocity", Boolean.toString(enabled));
        p.setProperty("velocity.mode", mode.name());
        p.setProperty("velocity.jump", Boolean.toString(jump));
        p.setProperty("velocity.forward", Boolean.toString(respectForward));
    }

    static boolean apply(Properties p) {
        try {
            boolean active = ActionOptions.flag(p, "module.Velocity", enabled);
            Mode next = mode;
            if (p.containsKey("velocity.mode")) next = Mode.valueOf(p.getProperty("velocity.mode"));
            else if (p.containsKey("velocity.force")) {
                // Only the former zero-force value maps to complete local cancellation.
                float old = ActionOptions.number(p, "velocity.force", 1, 0, 1);
                next = old == 0 ? Mode.NORMAL : Mode.LEGIT;
                if (old == 1) active = false;
            }
            boolean nextJump = ActionOptions.flag(p, "velocity.jump", jump);
            boolean nextForward = ActionOptions.flag(p, "velocity.forward", respectForward);
            enabled = active;
            mode = next;
            jump = nextJump;
            respectForward = nextForward;
            reset();
            return CONFIG.save();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static void onDamage(ClientboundDamageEventPacket packet) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (!isActive() || player == null || packet.entityId() != player.getId()) return;
        if (packet.getSource(player.level()).getEntity() instanceof Player) {
            damaged = player;
            tickTimer = player.tickCount;
        } else {
            reset();
        }
    }

    /** Run from the existing local motion hook. A server position correction always wins. */
    public static boolean onMotion(Entity entity, Vec3 received) {
        Minecraft client = Minecraft.getInstance();
        if (!isActive() || entity != client.player || client.getConnection() == fallbackConnection) return false;
        if (mode == Mode.NORMAL) return true;
        motion = new Vec3(received.x, 0.0, received.z);
        return false;
    }

    public static void onPositionCorrection(ClientboundPlayerPositionPacket packet) {
        if (isActive() && mode == Mode.NORMAL) fallbackConnection = Minecraft.getInstance().getConnection();
        reset();
    }

    public static Input onInput(Input input) {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (!isActive() || mode != Mode.LEGIT || player == null || damaged != player || player.hurtTime <= 0) {
            reset();
            return input;
        }
        int ticks = player.tickCount - tickTimer;
        if (ticks < 0 || ticks > 10 || motion.lengthSqr() == 0.0 || client.screen != null
                || client.getCameraEntity() != player || WardenModule.isRunning()) return input;
        double angle = Mth.wrapDegrees((Math.toDegrees(Math.atan2(-motion.z, -motion.x)) - 90.0)
                - DashRotationController.viewYaw(player, player.getYRot()));
        return counterInput(input, angle, respectForward, jump, player.onGround());
    }

    static Input counterInput(Input input, double angle, boolean preserve, boolean shouldJump, boolean grounded) {
        if (preserve && input.forward() && Math.abs(angle) >= 140.0) return input;
        float forward;
        float strafe;
        if (angle <= -45.0 || angle >= 45.0) {
            forward = (angle > 135.0 || angle < -135.0) ? -1.0F : 0.0F;
        } else {
            forward = 1.0F;
        }
        if (angle < 45.0 || angle > 135.0) {
            strafe = (angle > -45.0 || angle < -135.0) ? 0.0F : 1.0F;
        } else {
            strafe = -1.0F;
        }
        return new Input(forward > 0, forward < 0, strafe > 0, strafe < 0,
                input.jump() || shouldJump && grounded, input.shift(), input.sprint());
    }
}
