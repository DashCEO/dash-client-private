package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.DashClient;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;

/** Local model animation, deliberately independent of movement and combat packets. */
public final class Dance {
    public enum Style {
        DEFAULT("Default Dance", 1.35), ROBOT("Robot Dance", 1.8),
        SHUFFLE("Shuffle Dance", 1.05), GROOVE("Groove Dance", 1.65),
        BREAKDANCE("Breakdance", 2.6);

        private final String label;
        private final double period;

        Style(String label, double period) {
            this.label = label;
            this.period = period;
        }

        public String label() { return label; }
        double period() { return period; }
    }

    public enum State { IDLE, COUNTDOWN, DANCING, STOPPING }

    private static final long COUNTDOWN_NANOS = 5_000_000_000L;
    private static final long FADE_NANOS = 220_000_000L;
    private static final DancePose POSE = new DancePose();
    private static Style style = Style.DEFAULT;
    private static State state = State.IDLE;
    private static LocalPlayer owner;
    private static long countdownStarted;
    private static long danceStarted;
    private static long stoppedAt;
    private static double stoppedSeconds;
    private static float stoppedWeight;

    private Dance() {}

    public static Style style() { return style; }
    public static State state() { return state; }
    public static boolean isEnabled() { return state == State.COUNTDOWN || state == State.DANCING; }

    public static void toggle() {
        if (isEnabled()) {
            stop();
        } else {
            start(Minecraft.getInstance());
        }
    }

    public static void start(Minecraft client) {
        if (isEnabled() || SaveMode.isPaused() || client.level == null || client.player == null || !ready(client)) {
            return;
        }
        owner = client.player;
        countdownStarted = System.nanoTime();
        state = State.COUNTDOWN;
    }

    public static void stop() {
        if (state == State.DANCING) {
            long now = System.nanoTime();
            stoppedWeight = weight(now);
            stoppedSeconds = (now - danceStarted) * 1e-9;
            stoppedAt = now;
            state = State.STOPPING;
        } else {
            reset();
        }
    }

    private static void reset() {
        state = State.IDLE;
        owner = null;
    }

    public static void tick(Minecraft client) {
        if (state == State.IDLE) return;
        if (SaveMode.isPaused() || client.level == null || client.player == null || client.player != owner) {
            reset();
            return;
        }
        if (!ready(client)) {
            reset();
            return;
        }
        long now = System.nanoTime();
        if (state == State.COUNTDOWN && now - countdownStarted >= COUNTDOWN_NANOS) {
            danceStarted = now;
            state = State.DANCING;
        } else if (state == State.STOPPING && now - stoppedAt >= FADE_NANOS) {
            reset();
        }
    }

    private static boolean ready(Minecraft client) {
        LocalPlayer player = client.player;
        return player != null && player.isAlive() && player.onGround()
                && !player.isSpectator() && !player.isPassenger() && !player.isCrouching()
                && !player.isInWater() && !player.isFallFlying() && !player.isUsingItem()
                && player.hurtTime == 0 && !player.swinging
                && player.getDeltaMovement().horizontalDistanceSqr() < .0004
                && !client.options.keyUp.isDown() && !client.options.keyDown.isDown()
                && !client.options.keyLeft.isDown() && !client.options.keyRight.isDown()
                && !client.options.keyJump.isDown() && !client.options.keyShift.isDown()
                && !client.options.keyAttack.isDown() && !client.options.keyUse.isDown();
    }

    public static void applyPose(HumanoidModel<?> model, HumanoidRenderState renderState) {
        Minecraft client = Minecraft.getInstance();
        if (SaveMode.isPaused() || owner == null || owner != client.player || !ready(client)
                || !(renderState instanceof AvatarRenderState avatar) || avatar.id != owner.getId()
                || avatar.isSpectator || avatar.isInvisible
                || state != State.DANCING && state != State.STOPPING) {
            return;
        }
        long now = System.nanoTime();
        double seconds = state == State.STOPPING ? stoppedSeconds : (now - danceStarted) * 1e-9;
        POSE.sample(style, seconds);
        POSE.apply(model, weight(now));
    }

    private static float weight(long now) {
        float value = state == State.STOPPING
                ? stoppedWeight * (1 - Math.clamp((float) (now - stoppedAt) / FADE_NANOS, 0, 1))
                : Math.clamp((float) (now - danceStarted) / FADE_NANOS, 0, 1);
        return value * value * (3 - 2 * value);
    }

    public static int secondsRemaining() {
        return state == State.COUNTDOWN
                ? Math.max(1, (int) Math.ceil((COUNTDOWN_NANOS - (System.nanoTime() - countdownStarted)) * 1e-9)) : 0;
    }

    public static void renderHud(GuiGraphics graphics) {
        Minecraft client = Minecraft.getInstance();
        if (SaveMode.isPaused() || owner == null || owner != client.player || client.options.hideGui) return;
        long now = System.nanoTime();
        boolean counting = state == State.COUNTDOWN;
        if (!counting && (state != State.DANCING || now - danceStarted > 900_000_000L)) return;
        float alpha = counting ? Math.clamp((float) (now - countdownStarted) / 180_000_000L, 0, 1)
                : 1 - Math.clamp((float) (now - danceStarted - 350_000_000L) / 550_000_000L, 0, 1);
        var font = DashTypography.font(client.font);
        String label = text("ТАНЕЦЬ ЗА ", "ТАНЕЦ ЧЕРЕЗ ", "DANCE STARTING IN ");
        String message = counting ? label + secondsRemaining()
                : text("ТАНЕЦЬ РОЗПОЧАТО", "ТАНЕЦ НАЧАЛСЯ", "DANCE STARTED");
        int w = Math.max(154, DashUIRenderer.width(font, message) + 24);
        int x = (graphics.guiWidth() - w) / 2;
        int y = graphics.guiHeight() / 3;
        DashShape.frame(graphics, x, y, x + w, y + 42, 9, tint(0x775D8FF2, alpha), tint(0xE7101524, alpha));
        if (counting) {
            int remaining = secondsRemaining();
            int labelX = (graphics.guiWidth() - DashUIRenderer.width(font, message)) / 2;
            int numberX = labelX + DashUIRenderer.width(font, label);
            float second = (now - countdownStarted) % 1_000_000_000L / 1_000_000_000F;
            float mix = remaining == 5 ? 1 : Math.clamp(second / .18F, 0, 1);
            mix = mix * mix * (3 - 2 * mix);
            DashUIRenderer.drawString(graphics, font, label, labelX, y + 9, tint(0xFFF0F4FF, alpha), false);
            if (mix < 1) {
                DashUIRenderer.drawString(graphics, font, Integer.toString(remaining + 1), numberX,
                        y + 9 - Math.round(mix * 6), tint(0xFF94B8FF, alpha * (1 - mix)), false);
            }
            DashUIRenderer.drawString(graphics, font, Integer.toString(remaining), numberX,
                    y + 9 + Math.round((1 - mix) * 6), tint(0xFFF0F4FF, alpha * mix), false);
        } else {
            DashUIRenderer.drawCenteredString(graphics, font, message, graphics.guiWidth() / 2, y + 9,
                    tint(0xFFF0F4FF, alpha));
        }
        DashUIRenderer.drawCenteredString(graphics, font, style.label(), graphics.guiWidth() / 2, y + 23,
                tint(0xFF94B8FF, alpha));
        float progress = counting ? Math.clamp((float) (now - countdownStarted) / COUNTDOWN_NANOS, 0, 1) : 1;
        DashShape.fill(graphics, x + 10, y + 36, x + w - 10, y + 38, 1, tint(0x55456388, alpha));
        DashShape.fill(graphics, x + 10, y + 36, x + 10 + Math.round((w - 20) * progress), y + 38, 1,
                tint(0xFF739BFF, alpha));
    }

    private static int tint(int argb, float amount) {
        return argb & 0xFFFFFF | Math.round((argb >>> 24) * amount) << 24;
    }

    public static void setStyle(Style selected) {
        if (selected == null || selected == style) return;
        reset();
        style = selected;
        save();
    }

    public static void load() {
        Path file = file();
        if (!Files.isRegularFile(file)) return;
        Properties values = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            values.load(reader);
            style = Style.valueOf(values.getProperty("style", "DEFAULT"));
        } catch (IOException | IllegalArgumentException error) {
            DashClient.LOGGER.warn("Could not read Dance settings", error);
        }
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-dance.properties");
    }

    private static void save() {
        Path file = file();
        Path temporary = null;
        try {
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), "dash-dance-", ".tmp");
            Properties values = new Properties();
            values.setProperty("style", style.name());
            try (var writer = Files.newBufferedWriter(temporary)) {
                values.store(writer, "Dash Dance");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            DashClient.LOGGER.warn("Could not save Dance settings", error);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException error) { DashClient.LOGGER.debug("Could not clean Dance settings temp file", error); }
            }
        }
    }
}
