package com.dash.client.client;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;

/** A reusable pose buffer. Sampling never changes the player or allocates model parts. */
final class DancePose {
    final Joint root = new Joint();
    final Joint head = new Joint();
    final Joint body = new Joint();
    final Joint leftArm = new Joint();
    final Joint rightArm = new Joint();
    final Joint leftLeg = new Joint();
    final Joint rightLeg = new Joint();
    float lift;

    void sample(Dance.Style style, double seconds) {
        root.clear();
        head.clear();
        body.clear();
        leftArm.clear();
        rightArm.clear();
        leftLeg.clear();
        rightLeg.clear();
        lift = 0;
        float phase = (float) ((seconds % style.period()) * Math.PI * 2 / style.period());
        float beat = (float) Math.sin(phase);
        float opposite = (float) Math.cos(phase);
        switch (style) {
            case DEFAULT -> {
                root.z = beat * .10F;
                lift = -.7F * (1 - opposite);
                body.y = beat * .22F;
                head.x = opposite * .09F;
                leftArm.x = -.6F - opposite * .55F;
                rightArm.x = -.6F + opposite * .55F;
                leftArm.z = -.65F + beat * .45F;
                rightArm.z = .65F + beat * .45F;
                leftLeg.x = Math.max(beat, 0) * .48F;
                rightLeg.x = Math.max(-beat, 0) * .48F;
                leftLeg.z = -.10F;
                rightLeg.z = .10F;
            }
            case ROBOT -> {
                float step = smoothStep(beat);
                float turn = smoothStep(opposite);
                body.y = step * .42F;
                head.y = -turn * .34F;
                leftArm.x = -1.05F + step * .4F;
                rightArm.x = -1.05F - step * .4F;
                leftArm.z = -.9F - turn * .32F;
                rightArm.z = .9F - turn * .32F;
                leftArm.y = turn * .55F;
                rightArm.y = -turn * .55F;
                leftLeg.x = .16F + step * .22F;
                rightLeg.x = .16F - step * .22F;
                lift = -.35F * (1 - (float) Math.cos(phase * 2));
            }
            case SHUFFLE -> {
                float doubleBeat = (float) Math.sin(phase * 2);
                root.y = beat * .16F;
                lift = -1.1F * Math.abs(doubleBeat);
                leftLeg.x = .74F * beat;
                rightLeg.x = -.74F * beat;
                leftLeg.y = -.24F * opposite;
                rightLeg.y = -.24F * opposite;
                leftLeg.z = -.11F;
                rightLeg.z = .11F;
                leftArm.x = -.25F - beat * .6F;
                rightArm.x = -.25F + beat * .6F;
                leftArm.z = -.26F;
                rightArm.z = .26F;
                body.x = .10F;
                head.x = -.08F;
            }
            case GROOVE -> {
                root.z = beat * .16F;
                root.y = opposite * .20F;
                lift = -.55F * (1 - (float) Math.cos(phase * 2));
                body.y = beat * .35F;
                head.z = -beat * .12F;
                leftArm.z = -1.0F + opposite * .45F;
                rightArm.z = 1.0F + opposite * .45F;
                leftArm.x = -.5F + (float) Math.sin(phase + .7F) * .5F;
                rightArm.x = -.5F + (float) Math.sin(phase - .7F) * .5F;
                leftLeg.x = .22F * opposite;
                rightLeg.x = -.22F * opposite;
                leftLeg.z = -.2F;
                rightLeg.z = .2F;
            }
            case BREAKDANCE -> {
                root.z = -1.08F + beat * .12F;
                root.y = wrap(phase);
                lift = 12;
                head.z = .18F;
                body.x = -.18F;
                leftArm.z = -2.10F;
                leftArm.x = -.18F;
                rightArm.z = .85F + opposite * .35F;
                rightArm.x = -.35F;
                leftLeg.x = .65F + beat * .42F;
                rightLeg.x = -.65F - beat * .42F;
                leftLeg.z = -.55F;
                rightLeg.z = .55F;
            }
        }
    }

    void apply(HumanoidModel<?> model, float amount) {
        root.add(model.root(), amount);
        model.root().y += lift * amount;
        head.blend(model.head, amount);
        body.blend(model.body, amount);
        leftArm.blend(model.leftArm, amount);
        rightArm.blend(model.rightArm, amount);
        leftLeg.blend(model.leftLeg, amount);
        rightLeg.blend(model.rightLeg, amount);
    }

    private static float smoothStep(float value) {
        float t = Math.clamp(value / 1.2F + .5F, 0, 1);
        return (t * t * (3 - 2 * t)) * 2 - 1;
    }

    private static float wrap(float angle) {
        return (float) Math.atan2(Math.sin(angle), Math.cos(angle));
    }

    static final class Joint {
        float x, y, z;

        void clear() { x = y = z = 0; }

        void add(ModelPart part, float amount) {
            part.xRot += x * amount;
            part.yRot += y * amount;
            part.zRot += z * amount;
        }

        void blend(ModelPart part, float amount) {
            part.xRot += wrap(x - part.xRot) * amount;
            part.yRot += wrap(y - part.yRot) * amount;
            part.zRot += wrap(z - part.zRot) * amount;
        }
    }
}
