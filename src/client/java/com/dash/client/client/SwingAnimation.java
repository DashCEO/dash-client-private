package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;

/** Five donor poses and separate hand histories, driven by the vanilla attack transform. */
public final class SwingAnimation {
    private enum SwingMode { SMOOTH, PUNCH, SLIDE, SWAG, SELF_BACK }

    private static final ActionOptions CONFIG = new ActionOptions("dash-swing-animation.properties", SwingAnimation::capture);
    private static boolean enabled;
    private static SwingMode mode = SwingMode.SMOOTH;
    private static float strengthVzmaha = 1;
    private static boolean onlyVGlavnoyRuke = true;
    private static float smooth = 2;
    private static boolean onlyCTriggerbot;
    private static final float[] floatArray = new float[2];
    private static final long[] timeArray = new long[2];

    private SwingAnimation() {}

    static void register() { CONFIG.register(SwingAnimation::apply); }
    static boolean isEnabled() { return enabled && !SaveMode.isPaused(); }
    static void toggle() {
        if (SaveMode.isPaused()) return;
        enabled = !enabled;
        reset();
        CONFIG.save();
    }
    static void disable() { enabled = false; reset(); }
    private static void reset() {
        Arrays.fill(floatArray, 0.0F);
        Arrays.fill(timeArray, 0L);
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(DashModuleSettings.choice("swing.mode", text("Режим", "Режим", "Mode"), "",
                () -> mode.ordinal(), i -> { mode = SwingMode.values()[i]; reset(); return CONFIG.save(); },
                List.of(text("Плавна", "Плавная", "Smooth"), text("Панч", "Панч", "Punch"),
                        text("Слайд", "Слайд", "Slide"), text("Свег", "Свэговая", "Swag"),
                        text("До себе", "В себя", "Self Back"))));
        out.add(DashModuleSettings.slider("swing.strength", text("Сила змаху", "Сила взмаха", "Swing strength"),
                "", () -> strengthVzmaha, v -> { strengthVzmaha = v.floatValue(); return CONFIG.save(); }, 0, 15, 1));
        out.add(DashModuleSettings.toggle("swing.mainOnly", text("Лише основна рука", "Только в главной руке", "Main hand only"),
                "", () -> onlyVGlavnoyRuke, v -> { onlyVGlavnoyRuke = v; reset(); return CONFIG.save(); }));
        out.add(DashModuleSettings.slider("swing.smooth", text("Плавність", "Плавность", "Smoothness"),
                "", () -> smooth, v -> { smooth = v.floatValue(); return CONFIG.save(); }, 1, 3, .1));
        out.add(DashModuleSettings.toggle("swing.triggerOnly", text("Лише з Trigger Bot", "Только с Trigger Bot", "Only with Trigger Bot"),
                "", () -> onlyCTriggerbot, v -> { onlyCTriggerbot = v; reset(); return CONFIG.save(); }));
    }

    static void capture(Properties p) {
        p.setProperty("module.SwingAnimation", Boolean.toString(enabled));
        p.setProperty("swing.mode", mode.name());
        p.setProperty("swing.strength", Float.toString(strengthVzmaha));
        p.setProperty("swing.mainOnly", Boolean.toString(onlyVGlavnoyRuke));
        p.setProperty("swing.smooth", Float.toString(smooth));
        p.setProperty("swing.triggerOnly", Boolean.toString(onlyCTriggerbot));
    }

    static boolean apply(Properties p) {
        try {
            boolean active = ActionOptions.flag(p, "module.SwingAnimation", enabled);
            SwingMode next = SwingMode.valueOf(p.getProperty("swing.mode", mode.name()));
            float power = ActionOptions.number(p, "swing.strength", strengthVzmaha, 0, 15);
            boolean main = ActionOptions.flag(p, "swing.mainOnly", onlyVGlavnoyRuke);
            float speed = ActionOptions.number(p, "swing.smooth", smooth, 1, 3);
            boolean trigger = ActionOptions.flag(p, "swing.triggerOnly", onlyCTriggerbot);
            enabled = active;
            mode = next;
            strengthVzmaha = power;
            onlyVGlavnoyRuke = main;
            smooth = speed;
            onlyCTriggerbot = trigger;
            reset();
            return CONFIG.save();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean applies(HumanoidArm arm) {
        if (!isEnabled() || onlyCTriggerbot && !TriggerBot.isEnabled()) return false;
        var player = Minecraft.getInstance().player;
        return player != null && (!onlyVGlavnoyRuke || arm == player.getMainArm());
    }

    private static void smoothSwing(float value, HumanoidArm arm, float value2, PoseStack matrixStack) {
        int i = arm == HumanoidArm.RIGHT ? 1 : -1;
        float f = Mth.sin(value * value * (float) Math.PI);
        matrixStack.mulPose(Axis.YP.rotationDegrees(i * (45.0F + f * -20.0F * value2)));
        float f1 = Mth.sin(Mth.sqrt(value) * (float) Math.PI);
        matrixStack.mulPose(Axis.ZP.rotationDegrees(i * f1 * -20.0F * value2));
        matrixStack.mulPose(Axis.XP.rotationDegrees(f1 * -80.0F * value2));
        matrixStack.mulPose(Axis.YP.rotationDegrees(i * -45.0F));
    }

    private static float getDelta(int count) {
        long i = System.nanoTime();
        long j = timeArray[count];
        timeArray[count] = i;
        if (j == 0L) {
            return 0.0F;
        } else {
            float f = (float)(i - j) / 1.0E9F;
            return f <= 0.0F ? 0.0F : Math.min(f, 0.25F);
        }
    }

    public static void transform(float value, HumanoidArm arm, PoseStack matrixStack) {
        int i = arm == HumanoidArm.RIGHT ? 1 : -1;
        int j = arm == HumanoidArm.RIGHT ? 0 : 1;
        float f = floatArray[j];
        float f8 = getDelta(j);
        if (value >= f) {
            f = value;
        } else if (f > 0.0F) {
            f += f8 / Math.max(0.05F, 0.3F * (smooth / 2.0F));
            if (f >= 1.0F) {
                f = 0.0F;
            }
        }

        floatArray[j] = f;
        value = f;
        float f2 = strengthVzmaha / 20.0F;
        SwingMode swingmode = mode;
        switch (swingmode) {
            case SMOOTH:
                smoothSwing(value, arm, f2, matrixStack);
                break;
            case PUNCH:
                float f7 = (float)Math.sin(value * (Math.PI / 2) * 2.0);
                matrixStack.translate(0.0F, 0.02F, -(f7 * 0.002 * f2));
                matrixStack.scale(1.0F, 1.0F, f7 * f2 * 0.5F + 1.0F);
                matrixStack.mulPose(Axis.XP.rotationDegrees(-90.0F * f7 * f2));
                break;
            case SLIDE:
                float f6 = (float)Math.sin(value * (Math.PI / 2) * 2.0);
                matrixStack.translate(i * 0.19F, 0.17F, -0.28F);
                matrixStack.mulPose(Axis.YP.rotationDegrees(i * 90));
                matrixStack.mulPose(Axis.ZP.rotationDegrees(i * -60));
                matrixStack.mulPose(Axis.XP.rotationDegrees(-90.0F - f2 * 50.0F * f6));
                break;
            case SWAG:
                float f5 = Mth.sin(value * (float) Math.PI);
                matrixStack.translate(i * 0.0F, 0.2F, 0.0F);
                matrixStack.translate(0.0F, 0.0F, -1.5F * f5 / 5.0F * f2);
                matrixStack.mulPose(Axis.YP.rotationDegrees(80.0F));
                matrixStack.mulPose(Axis.ZN.rotationDegrees(45.0F));
                matrixStack.mulPose(Axis.YP.rotationDegrees(-10.0F));
                matrixStack.translate(0.0F, 0.0F, -0.4F * f5 * f2);
                matrixStack.mulPose(Axis.XN.rotationDegrees(f5 * -100.0F * f2));
                matrixStack.mulPose(Axis.XP.rotationDegrees(f5 * -180.0F * f2));
                matrixStack.mulPose(Axis.XP.rotationDegrees(-70.0F));
                break;
            case SELF_BACK:
                float f3 = (float)Math.sin(value * (Math.PI / 2) * 2.0);
                matrixStack.mulPose(Axis.YP.rotationDegrees(90 * i));
                matrixStack.mulPose(Axis.ZP.rotationDegrees(-70 * i));
                matrixStack.mulPose(Axis.XP.rotationDegrees((-100.0F - 60.0F * f3) * f2));
        }
    }
}
