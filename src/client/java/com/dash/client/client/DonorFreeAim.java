package com.dash.client.client;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Mth;

/** Free rotation algorithm adapted from the supplied System implementation. */
final class DonorFreeAim extends DonorAimMode {
    private final Supplier<AimAssist.Options> options;
    private double yawPhase, pitchPhase, yawPhaseRate, pitchPhaseRate, verticalOffset;
    private double entryBlend, gainVariation, outsideBlend, outsideTime;
    private boolean fastTurning;
    private double fastTurnMultiplier, fastPhaseRate, fastNoise, fastPhase;

    DonorFreeAim(Supplier<AimAssist.Options> options) {
        this.options = options;
    }

    @Override
    public double speed() { return options.get().free().speed(); }

   @Override
   public void acquired() {
      ThreadLocalRandom threadlocalrandom = ThreadLocalRandom.current();
      this.yawPhase = threadlocalrandom.nextDouble(Math.PI * 2);
      this.pitchPhase = threadlocalrandom.nextDouble(Math.PI * 2);
      this.yawPhaseRate = threadlocalrandom.nextDouble(0.06, 0.18);
      this.pitchPhaseRate = threadlocalrandom.nextDouble(0.04, 0.14);
      this.verticalOffset = threadlocalrandom.nextDouble(-0.08, 0.08);
      this.entryBlend = 0.0;
      this.gainVariation = threadlocalrandom.nextDouble(0.85, 1.15);
      this.outsideBlend = 0.0;
      this.outsideTime = 0.0;
      this.fastTurning = false;
      this.fastPhase = 0.0;
   }


   @Override
   public void reset() {
      this.yawPhase = 0.0;
      this.pitchPhase = 0.0;
      this.yawPhaseRate = 0.0;
      this.pitchPhaseRate = 0.0;
      this.verticalOffset = 0.0;
      this.entryBlend = 0.0;
      this.gainVariation = 1.0;
      this.outsideBlend = 0.0;
      this.outsideTime = 0.0;
      this.fastTurning = false;
      this.fastPhase = 0.0;
   }

   private boolean behavior(int flag) {
      return (options.get().free().behaviors() & flag) != 0;
   }


   @Override
   public double[] step(
      double value, long time, double value4, double value5, double value6, double value15, double value16, long time2, Player playerEntity, double value17
   ) {
      ThreadLocalRandom threadlocalrandom = ThreadLocalRandom.current();
      boolean flagx = this.isDoublePlayer(value6, playerEntity);
      double d0 = flagx ? 0.0 : 1.0;
      if (!flagx) {
         this.outsideTime = Math.min(this.outsideTime + 0.06 * value17, 3.0);
      } else {
         this.outsideTime = this.outsideTime * Math.max(0.0, 1.0 - 0.15 * value17);
      }

      double d1 = flagx ? 0.08 : 0.08 + this.outsideTime * 0.04;
      this.outsideBlend = this.outsideBlend + (d0 - this.outsideBlend) * d1 * value17;
      this.outsideBlend = Mth.clamp(this.outsideBlend, 0.0, 1.0);
      double d2 = options.get().free().correction() * this.entryBlend * this.gainVariation;
      double d3 = 1.0;
      if (behavior(AimAssist.SENSITIVITY)) {
         double d4 = Minecraft.getInstance().options.sensitivity().get();
         d3 = Mth.clamp(d4 * 2.0, 0.3, 3.0);
      }

      double d21 = Mth.clamp((time2 - time) / (450.0 + threadlocalrandom.nextDouble(150.0)), 0.0, 1.0);
      double d5 = d21 * d21 * (3.0 - 2.0 * d21);
      double d6 = value16 * d2 * d3 * d5;
      if (behavior(AimAssist.NEAR_SLOWDOWN)) {
         double d7 = options.get().free().slowdownAngle();
         if (value6 < d7) {
            double d8 = Math.max(0.2, value6 / d7);
            d6 *= d8;
         }
      }

      double d22 = this.getDoubleByDouble(value6);
      d6 *= d22;
      d6 *= 1.0 + this.outsideTime * 0.5;
      if (value6 > 80.0 && !this.fastTurning) {
         this.fastTurning = true;
         this.fastTurnMultiplier = threadlocalrandom.nextDouble(2.0, 3.5);
         this.fastPhaseRate = threadlocalrandom.nextDouble(5.0, 12.0);
         this.fastNoise = threadlocalrandom.nextDouble(0.15, 0.4);
         this.fastPhase = threadlocalrandom.nextDouble(Math.PI * 2);
      }

      if (value6 < 6.0 && this.fastTurning) {
         this.fastTurning = false;
      }

      if (this.fastTurning) {
         double d23 = Math.sin(this.fastPhase) * this.fastNoise;
         d6 *= this.fastTurnMultiplier * (1.0 + d23);
      }

      double d24 = value16 / 15.0;
      double d9 = threadlocalrandom.nextDouble(-0.002, 0.002);
      double d10 = Mth.clamp(d6 * 0.03 * d24 + d9, 0.003, 0.85);
      double d11 = value * d10;
      double d12 = value5 * d10 * (0.85 + threadlocalrandom.nextDouble(0.3));
      if (behavior(AimAssist.AIM_NOISE)) {
         double d13 = 0.05 + threadlocalrandom.nextDouble(0.07);
         d11 += Math.sin(this.yawPhase) * d13 * (0.5 + threadlocalrandom.nextDouble(0.6));
         d12 += Math.cos(this.pitchPhase) * d13 * 0.45 * (0.4 + threadlocalrandom.nextDouble(0.5));
      }

      if (this.outsideTime > 0.3 && !flagx) {
         double d25 = Mth.clamp(this.outsideTime * 0.07, 0.02, 0.2);
         double d14 = value * d25;
         double d15 = value5 * d25 * 0.85;
         if (Math.abs(d11) < Math.abs(d14)) {
            d11 = d14;
         }

         if (Math.abs(d12) < Math.abs(d15)) {
            d12 = d15;
         }
      }

      double d26 = d11 * this.outsideBlend;
      double d27 = d12 * this.outsideBlend;
      double d28 = 1.0 + Math.min(value6 / 30.0, 4.0) * d24;
      if (this.fastTurning) {
         d28 *= 2.0 + threadlocalrandom.nextDouble(1.5);
      }

      double d16 = (1.8 + threadlocalrandom.nextDouble(1.2)) * value17 * d28;
      double d17 = (1.3 + threadlocalrandom.nextDouble(0.8)) * value17 * d28;
      double d18 = d26 - value4;
      double d19 = d27 - value15;
      if (Math.abs(d18) > d16) {
         d26 = value4 + Math.signum(d18) * d16;
      }

      if (Math.abs(d19) > d17) {
         d27 = value15 + Math.signum(d19) * d17;
      }

      double d20 = DonorAimMode.mouseStep();
      d26 = DonorAimMode.quantize(d20, d26);
      d27 = DonorAimMode.quantize(d20, d27);
      return new double[]{d26, d27, d26, d27};
   }

   @Override
   public double[] offset(Entity entity2) {
      return new double[]{0.0, 0.0, 0.0};
   }

   @Override
   public double heightOffset() {
      return this.verticalOffset;
   }

   @Override
   public void advance(double value, long time, Entity entity2) {
      ThreadLocalRandom threadlocalrandom = ThreadLocalRandom.current();
      this.yawPhase = this.yawPhase + this.yawPhaseRate * value;
      this.pitchPhase = this.pitchPhase + this.pitchPhaseRate * value;
      if (behavior(AimAssist.SMOOTH_ENTRY)) {
         this.entryBlend = Math.min(1.0, this.entryBlend + 0.035 * value);
      } else {
         this.entryBlend = 1.0;
      }

      if (threadlocalrandom.nextDouble() < 0.02) {
         this.gainVariation = threadlocalrandom.nextDouble(0.8, 1.2);
      }

      if (threadlocalrandom.nextDouble() < 0.015) {
         this.verticalOffset = this.verticalOffset + threadlocalrandom.nextDouble(-0.04, 0.04);
         this.verticalOffset = Mth.clamp(this.verticalOffset, -0.15, 0.1);
      }

      if (this.fastTurning) {
         this.fastPhase = this.fastPhase + this.fastPhaseRate * value * 0.02;
      }
   }



   private boolean isDoublePlayer(double value2, Player playerEntity) {
      if (value2 > 45.0) {
         return false;
      } else if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         Vec3 vec3d = playerEntity.getEyePosition();
         Vec3 vec3d1 = playerEntity.getViewVector(1.0F);
         double d0 = 6.0;
         Vec3 vec3d2 = vec3d.add(vec3d1.scale(d0));

         for (Entity entity : Minecraft.getInstance().level.entitiesForRendering()) {
            if (entity != playerEntity && entity.isAlive() && !(playerEntity.distanceToSqr(entity) > d0 * d0)) {
               AABB box = entity.getBoundingBox();
               double d1 = options.get().free().lowerFreedom();
               if (d1 != 0.0) {
                  box = new AABB(box.minX, box.minY - d1, box.minZ, box.maxX, box.maxY, box.maxZ);
               }

               if (box.clip(vec3d, vec3d2).isPresent() || box.contains(vec3d2)) {
                  return true;
               }
            }
         }

         return false;
      }
   }

   private double getDoubleByDouble(double value) {
      if (value < 1.5) {
         return 0.12 + value * 0.12;
      } else if (value < 8.0) {
         double d3 = (value - 1.5) / 6.5;
         return 0.3 + d3 * 0.4;
      } else if (value < 40.0) {
         double d2 = (value - 8.0) / 32.0;
         double d1 = d2 * d2 * (3.0 - 2.0 * d2);
         return 0.7 + d1 * 1.8;
      } else {
         double d0 = Math.min((value - 40.0) / 140.0, 1.0);
         return 2.5 + d0 * 2.5;
      }
   }
}
