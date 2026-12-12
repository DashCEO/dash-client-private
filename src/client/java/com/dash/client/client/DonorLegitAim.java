package com.dash.client.client;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.Supplier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.util.Mth;

/** Legit rotation algorithm adapted from the supplied System implementation. */
final class DonorLegitAim extends DonorAimMode {
    private final Supplier<AimAssist.Options> options;
    private final SecureRandom secureRandom = new SecureRandom();
    private int phaseIndex;
    private double phaseProgress;
    private long phaseStarted;
    private long seed;
    private final double[] phaseCoefficients = new double[15];
    private final float[] recentFactors = new float[5];
    private int recentIndex;
    private float lastFactor;
    private long lastFactorAt;

    DonorLegitAim(Supplier<AimAssist.Options> options) { this.options = options; }

   private float getFloatByFloat(float value) {
      if (!options.get().legit().randomize()) {
         return value < 20.0F ? 1.0F : (value > 90.0F ? 0.95F : 0.97F);
      } else {
         return value < 20.0F
            ? 0.95F + this.secureRandom.nextFloat() * 0.1F
            : (value > 90.0F ? 0.8F + this.secureRandom.nextFloat() * 0.3F : 0.85F + this.secureRandom.nextFloat() * 0.25F);
      }
   }

   private void update3() {
      for (int i = 0; i < 5; i++) {
         int j = i * 3;
         long k = this.seed + i * 7919L;
         this.phaseCoefficients[j] = this.getDoubleByLongDoubleDouble(k, 0.3, 0.7);
         this.phaseCoefficients[j + 1] = this.getDoubleByLongDoubleDouble(k + 1L, 0.2, 0.9);
         this.phaseCoefficients[j + 2] = this.getDoubleByLongDoubleDouble(k + 2L, 0.1, 0.8);
      }
   }

   @Override
   public double speed() {
      return options.get().legit().speed();
   }

   @Override
   public void acquired() {
      this.update4();
   }

   @Override
   public void reset() {
      this.phaseIndex = 0;
      this.phaseProgress = 0.0;
      this.phaseStarted = System.currentTimeMillis();
      this.seed = System.nanoTime();
      this.lastFactor = 0.0F;
      this.lastFactorAt = System.currentTimeMillis();
      this.recentIndex = 0;
      Arrays.fill(this.recentFactors, 0.0F);
      this.update3();
   }

   private float getFloatByFloat2(float value2) {
      boolean flag = options.get().legit().randomize();
      long i = System.currentTimeMillis() - this.lastFactorAt;
      float f1;
      if (flag) {
         f1 = switch (this.phaseIndex) {
            case 0 -> 0.6F + this.secureRandom.nextFloat() * 0.4F;
            case 1 -> 0.8F + this.secureRandom.nextFloat() * 0.3F;
            case 2 -> 0.5F + this.secureRandom.nextFloat() * 0.3F;
            case 3 -> 0.7F + this.secureRandom.nextFloat() * 0.5F;
            case 4 -> 0.4F + this.secureRandom.nextFloat() * 0.4F;
            case 5 -> 0.9F + this.secureRandom.nextFloat() * 0.2F;
            default -> 0.7F + this.secureRandom.nextFloat() * 0.4F;
         } * (0.9F + this.secureRandom.nextFloat() * 0.3F);
         if (i < 45L) {
            f1 *= 0.7F + this.secureRandom.nextFloat() * 0.4F;
         } else if (i > 300L) {
            f1 *= 1.1F + this.secureRandom.nextFloat() * 0.4F;
         }

         if (value2 > 120.0F) {
            f1 *= 1.3F;
         } else if (value2 < 15.0F) {
            f1 *= 0.5F + this.secureRandom.nextFloat() * 0.4F;
         }

         if (this.lastFactor > 0.0F) {
            float f = f1 - this.lastFactor;
            if (Math.abs(f) > 0.35F) {
               f1 = this.lastFactor + (f > 0.0F ? 0.35F : -0.35F);
            }
         }
      } else {
         f1 = 1.0F;
         if (value2 > 120.0F) {
            f1 *= 1.3F;
         } else if (value2 < 15.0F) {
            f1 *= 0.7F;
         }
      }

      float f2 = Mth.clamp(f1, 0.15F, 1.8F);
      this.lastFactor = f2;
      this.lastFactorAt = System.currentTimeMillis();
      return f2;
   }

   private float getFloat() {
      float f = 0.0F;
      int i = 0;

      for (float f1 : this.recentFactors) {
         if (f1 > 0.0F) {
            f += f1;
            i++;
         }
      }

      return i > 0 ? f / i : (this.lastFactor > 0.0F ? this.lastFactor : 1.0F);
   }

   private double getDoubleByLongDoubleDouble(long time, double value, double value2) {
      double d0 = Math.abs(Math.sin(time * 0.001)) % 1.0;
      return value + d0 * (value2 - value);
   }

   private void setLong(long time2) {
      long i = time2 - this.phaseStarted;
      double d0 = 3000.0 + this.phaseCoefficients[0] * 2000.0;
      this.phaseProgress = i / d0;
      if (this.phaseProgress >= 1.0) {
         this.phaseIndex = (this.phaseIndex + 1) % 5;
         this.phaseProgress = 0.0;
         this.phaseStarted = time2;
      }
   }


   private void update4() {
      this.seed = System.nanoTime();
      this.phaseIndex = 0;
      this.phaseProgress = 0.0;
      this.phaseStarted = System.currentTimeMillis();
      this.lastFactor = 0.0F;
      this.lastFactorAt = System.currentTimeMillis();
      this.recentIndex = 0;
      Arrays.fill(this.recentFactors, 0.0F);
      this.update3();
   }

   @Override
   public void advance(double value, long time, Entity entity2) {
      this.setLong(time);
   }

   @Override
   public double heightOffset() {
      return 0.0;
   }

   @Override
   public double[] offset(Entity entity2) {
      return new double[]{0.0, 0.0, 0.0};
   }

   @Override
   public double[] step(
      double value, long time, double value2, double value4, double value5, double value6, double value7, long time2, Player playerEntity, double value8
   ) {
      float f = (float)value5;
      float f1 = this.getFloatByFloat2(f);
      this.recentFactors[this.recentIndex] = f1;
      this.recentIndex = (this.recentIndex + 1) % this.recentFactors.length;
      float f2 = this.getFloat();
      float f3 = this.getFloatByFloat(f);
      double d0 = options.get().legit().smoothing();
      double d1 = value8 / 3.0 * value7 / d0;
      double d2 = options.get().legit().minLerp();
      double d3 = options.get().legit().maxLerp();
      if (d2 > d3) {
         d2 = d3;
      }

      double d4 = Mth.clamp(d1 * f2 * f3, d2, d3);
      double d5 = value * d4;
      double d6 = 0.0;
      double d7 = DonorAimMode.mouseStep();
      d5 = DonorAimMode.quantize(d7, d5);
      d6 = DonorAimMode.quantize(d7, d6);
      return new double[]{d5, d6, d5, d6};
   }
}
