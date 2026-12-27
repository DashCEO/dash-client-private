package com.dash.client.client;

import com.dash.client.client.render.ShaderPackDefaults;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.EntityHitResult;
import static org.lwjgl.opengl.GL33C.*;

/** QA-only. The same unmodified retail JAR runs this fixture with and without a shader pack. */
public final class OverlaySmoke {
    private static final boolean PACK = Boolean.getBoolean("dash.wet.iris");
    private static final boolean BASELINE = Boolean.getBoolean("dash.overlay.before");
    private static final String[] SEQUENCE = {
        "BASE", "CRYSTAL", "CUBE", "CIRCLE", "RING", "TRIANGLE", "LIGHTNING", "HELIX", "ORBIT",
        "EMBERS", "RUNES", "PULSE", "SHADOW", "AIM", "WALL", "RESTORE", "HIDDEN", "OFF",
        "HAT", "HATOFF", "ORE", "OREOFF", "MIXED", "CLEAN"
    };
    private static String pending;
    private static int[] prior, result;
    private static float[] zBefore, zAfter;
    private static boolean sampled;
    private static int failures;

    private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(245);
    private Zombie target;
    private int ticks, index, initial;
    private boolean started, done;
    private BlockPos base;

    private static void require(boolean ok, String why) {
        if (!ok) throw new AssertionError("Overlay QA: " + why);
    }

    void start() { ClientTickEvents.END_CLIENT_TICK.register(this::tick); }

    private void tick(Minecraft c) {
        if (done) return;
        require(System.nanoTime() < deadline, "timeout at stage " + index);
        if (!started && c.getOverlay() == null) {
            started = true;
            if (Boolean.getBoolean("dash.atmosphere.restart")) {
                require(!TargetEsp.isEnabled() && TargetEsp.settings().style() == TargetEsp.Style.RING, "Settings");
                System.out.println("OVERLAY RESTART PASS");
                done = true;
                c.stop();
                return;
            }
            c.options.pauseOnLostFocus = false;
            c.options.enableVsync().set(false);
            c.options.framerateLimit().set(144);
            c.getFramerateLimitTracker().setFramerateLimit(144);
            c.options.renderDistance().set(6);
            c.options.simulationDistance().set(5);
            c.options.guiScale().set(2);
            c.options.hideGui = false;
            c.getTutorial().setStep(TutorialSteps.NONE);
            c.createWorldOpenFlows().createFreshLevel("overlay-" + System.nanoTime(),
                    new LevelSettings("Dash graphics test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                            true, new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(20261227L, false, false), WorldPresets::createFlatWorldDimensions,
                    c.screen == null ? new TitleScreen() : c.screen);
            return;
        }
        if (c.player == null || c.level == null || c.getOverlay() != null || c.screen != null) return;
        require(c.getSingleplayerServer() != null && !c.getSingleplayerServer().isPublished()
                && c.getConnection() != null && c.getConnection().getConnection().isMemoryConnection(), "isolated local world required");
        if (target == null) {
            if (!c.player.onGround() || ++initial < 22) return;
            require(PACK == ShaderPackDefaults.active(), "shader state");
            if (TargetEsp.isEnabled()) TargetEsp.toggle();
            if (ChinaHat.isEnabled()) ChinaHat.toggle();
            if (OreHighlight.isEnabled()) OreHighlight.toggle();
            Atmosphere.setCommandMode(0);
            Atmosphere.setWetWorld(false);
            base = c.player.blockPosition();
            target = new Zombie(c.level);
            target.setNoAi(true);
            target.setInvulnerable(true);
            target.setPos(c.player.getX(), c.player.getY(), c.player.getZ() + 3.7);
            target.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            c.level.addEntity(target);
        }
        require(target.isAlive(), "test subject missing");
        target.setRemainingFireTicks(0);
        c.player.setYRot(0F);
        c.player.setXRot(8F);
        c.player.yRotO = 0F;
        c.player.xRotO = 8F;
        if (index >= SEQUENCE.length) {
            if (++ticks >= 10) {
                done = true;
                require(failures == 0, failures + " pixel checks failed");
                System.out.println("OVERLAY SUCCESS stages=" + index + " shader=" + PACK + " baseline=" + BASELINE);
                c.stop();
            }
            return;
        }
        String stage = SEQUENCE[index];
        if (ticks == 0) {
            sampled = false;
            configure(c, stage);
        }
        ++ticks;
        int wait = switch (stage) {
            case "BASE", "MIXED", "CLEAN" -> 33;
            case "ORE" -> 48;
            case "OFF", "HIDDEN", "HATOFF", "OREOFF" -> 6;
            default -> 16;
        };
        if (ticks == wait) {
            if (stage.equals("AIM")) require(c.hitResult instanceof EntityHitResult h && h.getEntity() == target, "crosshair");
            if (stage.equals("WALL")) require(!c.player.hasLineOfSight(target), "wall placement");
            if (stage.equals("ORE")) {
                try {
                    var f = OreHighlight.class.getDeclaredField("faces");
                    f.setAccessible(true);
                    require(!((java.util.List<?>) f.get(null)).isEmpty(), "visible ore fixture");
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            }
            pending = stage;
        }
        if (sampled) { ticks = 0; index++; }
    }

    private void block(Minecraft c, boolean wall) {
        for (int x = -1; x <= 1; x++) for (int y = 0; y <= 3; y++) {
            c.level.setBlock(base.offset(x, y, 2), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 3);
        }
    }

    private void configure(Minecraft c, String stage) {
        switch (stage) {
            case "BASE" -> { return; }
            case "WALL" -> block(c, true);
            case "RESTORE" -> block(c, false);
            case "HIDDEN" -> c.options.hideGui = true;
            case "OFF", "CLEAN" -> {
                c.options.hideGui = false;
                if (TargetEsp.isEnabled()) TargetEsp.toggle();
                if (ChinaHat.isEnabled()) ChinaHat.toggle();
                Atmosphere.setCommandMode(0);
                Atmosphere.setWetWorld(false);
                c.options.setCameraType(CameraType.FIRST_PERSON);
                return;
            }
            case "HAT", "HATOFF" -> {
                c.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                ChinaHat.toggle();
                return;
            }
            case "ORE", "OREOFF" -> {
                c.options.setCameraType(CameraType.FIRST_PERSON);
                for (int x = 1; x < 3; x++) for (int y = 0; y <= 1; y++) {
                    c.level.setBlock(base.offset(x, y, 4), (stage.equals("ORE") ? Blocks.DIAMOND_ORE : Blocks.AIR).defaultBlockState(), 3);
                }
                OreHighlight.toggle();
                return;
            }
            case "MIXED" -> {
                // The player's back occludes the target when they share the same X in third person.
                target.setPos(c.player.getX() + 1.8, c.player.getY(), c.player.getZ() + 3.4);
                c.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                ChinaHat.toggle();
                Atmosphere.setCommandMode(5);
                Atmosphere.setWetWorld(true);
            }
        }
        TargetEsp.Style style = switch (stage) {
            case "AIM", "WALL", "RESTORE", "HIDDEN", "SHADOW", "MIXED" -> TargetEsp.Style.RING;
            default -> TargetEsp.Style.valueOf(stage);
        };
        boolean aim = stage.equals("AIM");
        require(TargetEsp.update(new TargetEsp.Settings(style, aim ? TargetEsp.Trigger.AIM_OR_ATTACK :
                TargetEsp.Trigger.ATTACK_ONLY, 100, 100, stage.equals("SHADOW") ? 0xFF070808 : 0xFFFF00E0,
                .7, 3, .17, .7, 220, 6, 1.2)), "configure " + stage);
        if (!TargetEsp.isEnabled()) TargetEsp.toggle();
        if (!aim) {
            var result = AttackEntityCallback.EVENT.invoker().interact(c.player, c.level, InteractionHand.MAIN_HAND,
                    target, new EntityHitResult(target));
            require(result != InteractionResult.FAIL, "fixture event " + stage);
        }
    }

    // One paired same-frame readback per stage, only in this test mod.
    public static void sample(boolean second) {
        if (pending == null) return;
        Minecraft c = Minecraft.getInstance();
        var target = c.getMainRenderTarget();
        int w = target.width, h = target.height;
        int pixels = w * h;
        if (prior == null || prior.length != pixels) {
            prior = new int[pixels];
            result = new int[pixels];
            zBefore = new float[pixels];
            zAfter = new float[pixels];
        }
        var device = (GlDevice)RenderSystem.getDevice();
        var color = (GlTextureView)target.getColorTextureView();
        int old = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, color.getFbo(device.directStateAccess(), target.getDepthTexture()));
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, second ? result : prior);
            glReadPixels(0, 0, w, h, GL_DEPTH_COMPONENT, GL_FLOAT, second ? zAfter : zBefore);
        } finally { glBindFramebuffer(GL_READ_FRAMEBUFFER, old); }
        if (!second) return;
        int changed = 0, depth = 0, outside = 0, tinted = 0, hat = 0;
        for (int i = 0; i < pixels; i++) {
            if (zBefore[i] != zAfter[i]) depth++;
            int v = result[i], red = v & 255, green = (v >> 8) & 255, blue = (v >> 16) & 255;
            int x = i % w, y = i / w;
            boolean modified = ((prior[i] ^ v) & 0xffffff) != 0;
            // Limit the color probe to the target region. Warm highlights at the horizon
            // also have high red, but the magenta fixture is strong in both red and blue.
            if (x >= w / 3 && x < 2 * w / 3 && y > h / 6 && y < 5 * h / 6 &&
                    (!PACK || BASELINE || modified) && red > 150 && blue > 120 &&
                    Math.min(red, blue) > green + 48) tinted++;
            if (!modified) continue;
            changed++;
            if (Math.abs(x - w / 2) < w / 20 && y > h / 2 && y < h * 2 / 3) hat++;
            if (x < w / 5 || x > w * 4 / 5 || y < h / 12 || y > h * 11 / 12) outside++;
        }
        boolean visible = switch (pending) {
            case "BASE", "WALL", "HIDDEN", "OFF", "HATOFF", "OREOFF", "CLEAN" -> false;
            default -> true;
        };
        if (PACK && !BASELINE && ((visible ? changed < 18 : changed != 0) || depth != 0 ||
                !pending.equals("ORE") && outside > 0)) failures++;
        if (!BASELINE) {
            boolean needsRing = switch (pending) {
                case "RING", "AIM", "RESTORE", "MIXED" -> true;
                default -> false;
            };
            if ((needsRing && tinted < 18) || (!visible && tinted > 0)) failures++;
            if (PACK && pending.equals("MIXED") && hat < 18) failures++;
        }
        System.out.println("OVERLAY " + pending + " color=" + changed + " depth=" + depth +
                " outside=" + outside + " magenta=" + tinted + " expect=" + visible + " hatRegion=" + hat);
        Screenshot.grab(c.gameDirectory, "ESP-" + pending + ".png", target, 1, msg -> {});
        pending = null;
        sampled = true;
    }
}
