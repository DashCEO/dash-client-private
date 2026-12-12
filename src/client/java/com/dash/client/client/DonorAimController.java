package com.dash.client.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ClipContext;

/** Target selection and frame steering adapted from the supplied AimAssist implementation. */
final class DonorAimController {
   private static final String PRIORITY_DISTANCE = "distance", PRIORITY_HEALTH = "health", PRIORITY_ANGLE = "angle";
   private static final EquipmentSlot[] ARMOR = {
      EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
   };
   private final Supplier<AimAssist.Options> options;
   private final Runnable disable;
   private final DonorAimMode free;
   private final DonorAimMode legit;
   private final Map<UUID, Sample> samples = new HashMap<>();
   private Entity selected, lastHit;
   private long selectedAt, lastHitAt, frameAt;
   private double previousYawStep, previousPitchStep, motionAccumulator;
   private ResourceKey<Level> dimension;
   private Vec3 targetPreviousPosition, playerPreviousPosition;

   DonorAimController(Supplier<AimAssist.Options> options, Runnable disable) {
      this.options = options;
      this.disable = disable;
      free = new DonorFreeAim(options);
      legit = new DonorLegitAim(options);
   }

   LivingEntity target() { return selected instanceof LivingEntity living ? living : null; }
   private LocalPlayer player() { return Minecraft.getInstance().player; }
   private ClientLevel world() { return Minecraft.getInstance().level; }
   private ClientLevel clientWorld() { return Minecraft.getInstance().level; }
   private Screen currentScreen() { return Minecraft.getInstance().screen; }
   private boolean notInGame() { return player() == null || world() == null; }
   private boolean isFriend(Player player) { return Friends.isFriendPlayer(player); }

   private boolean crossbowInEitherHand() {
      return player().getMainHandItem().is(Items.CROSSBOW) || player().getOffhandItem().is(Items.CROSSBOW);
   }

   private static boolean weapon(ItemStack stack) {
      return stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES) || stack.is(Items.TRIDENT) || stack.is(Items.MACE);
   }

   private static boolean armored(LivingEntity entity) {
      for (EquipmentSlot slot : ARMOR) if (!entity.getItemBySlot(slot).isEmpty()) return true;
      return false;
   }

   private boolean blocked(Vec3 point, Vec3 eye) {
      return point.distanceToSqr(eye) >= 1.0E-4
            && world().clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE, player())).getType() != HitResult.Type.MISS;
   }

   private double frameScale() {
      long now = System.nanoTime();
      double elapsed = frameAt == 0 ? 1 : (now - frameAt) / 1.66666667E7;
      frameAt = now;
      return Mth.clamp(elapsed, .05, 3);
   }

   private static final class Sample {
      Vec3 position;
      long sampledAt, blockedUntil;
   }


   private static boolean acceptCandidate(LivingEntity livingEntity) {
      return true;
   }

   private static Sample newSample(UUID uUID) {
      return new Sample();
   }

   private boolean chargedCrossbow() {
      return this.player() != null && crossbowInEitherHand() ? CrossbowItem.isCharged(this.player().getMainHandItem()) : false;
   }

   private boolean consuming() {
      if (this.player() != null && this.player().isUsingItem()) {
         ItemUseAnimation useaction = this.player().getUseItem().getUseAnimation();
         return useaction == ItemUseAnimation.EAT || useaction == ItemUseAnimation.DRINK;
      } else {
         return false;
      }
   }



   private static double wrapAngle(double value) {
      value %= 360.0;
      if (value > 180.0) value -= 360.0;
      if (value < -180.0) value += 360.0;
      return value;
   }

   void recordAttack(LivingEntity entity3) {
      boolean flag5 = options.get().target(AimAssist.PLAYERS_ONLY);
      boolean flag6 = options.get().target(AimAssist.INVISIBLE);
      boolean flag7 = options.get().target(AimAssist.ARMORED_ONLY);
      boolean flag8 = options.get().target(AimAssist.NETHERITE_ONLY);
      boolean flag4 = options.get().target(AimAssist.UNARMORED);
      boolean flag3 = flag8;
      boolean flag2 = flag7;
      boolean flag1 = flag6;
      boolean flag = flag5;
      if (this.allowedTarget(flag4, flag, flag1, entity3, flag2, flag3)) {
         if (options.get().holdSeconds() > 0L || options.get().onlyLastHit()) {
            this.lastHit = entity3;
            this.lastHitAt = System.currentTimeMillis();
         }
      }
   }


   private boolean allowedTarget(boolean flag2, boolean flag3, boolean flag4, Entity entity2, boolean flag5, boolean flag6) {
      if (entity2 instanceof LivingEntity livingentity) {
         if (entity2 instanceof ArmorStand) {
            return false;
         } else if (entity2 instanceof Player playerentity && this.isFriend(playerentity)) {
            return false;
         } else if (flag3 && !(entity2 instanceof Player)) {
            return false;
         } else if (!flag4 && livingentity.isInvisible()) {
            return false;
         } else {
            boolean flag = armored(livingentity);
            if (flag6 && !this.hasNetherite(livingentity)) {
               return false;
            } else {
               return flag5 && !flag ? false : flag2 || flag;
            }
         }
      } else {
         return false;
      }
   }

   private static boolean expiredSample(long time2, Entry<UUID, Sample> entry) {
      return time2 - entry.getValue().sampledAt > 2000L;
   }

   void reset() {
      this.selected = null;
      this.selectedAt = 0L;
      frameAt = 0;
      this.previousYawStep = 0.0;
      this.previousPitchStep = 0.0;
      this.dimension = null;
      this.targetPreviousPosition = null;
      this.playerPreviousPosition = null;
      this.lastHit = null;
      this.lastHitAt = 0L;
      this.motionAccumulator = 0.0;
      this.samples.clear();
      this.getAimMode().reset();
   }


   private static Vec3 lookDirection(float value, float value2) {
      float f = (float)Math.toRadians(value);
      float f1 = (float)Math.toRadians(value2);
      double d0 = -Mth.sin(f) * Mth.cos(f1);
      double d1 = -Mth.sin(f1);
      double d2 = Mth.cos(f) * Mth.cos(f1);
      return new Vec3(d0, d1, d2).normalize();
   }

   private double[] targetAngles(Entity entity2, DonorAimMode aimMode) {
      Vec3 vec3dx = this.player().getEyePosition();
      double d0 = 0.78;
      double d1 = d0 + aimMode.heightOffset();
      double[] adouble = aimMode.offset(entity2);
      double d2 = adouble[0];
      double d3 = adouble[1];
      double d4 = adouble[2];
      double d5 = Mth.clamp(d1 + d3, 0.05, 0.95);
      Vec3 vec3d1 = entity2.position().add(d2, entity2.getBbHeight() * d5, d4);
      double d6 = vec3d1.x - vec3dx.x;
      double d7 = vec3d1.y - vec3dx.y;
      double d8 = vec3d1.z - vec3dx.z;
      double d9 = Math.sqrt(d6 * d6 + d8 * d8);
      double d10;
      if (d9 < 0.001) {
         d10 = this.player().getYRot();
      } else {
         d10 = Math.toDegrees(Math.atan2(-d6, d8));
      }

      double d11 = Math.sqrt(d6 * d6 + d7 * d7 + d8 * d8);
      double d12;
      if (d11 < 0.001) {
         d12 = this.player().getXRot();
      } else {
         d12 = -Math.toDegrees(Math.asin(Mth.clamp(d7 / d11, -1.0, 1.0)));
      }

      return new double[]{d10, d12};
   }

   private Vec3 crossbowPoint(Entity entity2) {
      Vec3 vec3dx = this.player().getEyePosition();
      Vec3 vec3d1 = entity2.position();
      double d0 = vec3d1.x - vec3dx.x;
      double d1 = vec3d1.z - vec3dx.z;
      double d2 = Math.sqrt(d0 * d0 + d1 * d1);
      double d3;
      if (d2 <= 4.0) {
         d3 = 0.55;
      } else if (d2 <= 12.0) {
         double d4 = (d2 - 4.0) / 8.0;
         d3 = 0.55 + d4 * 0.29999999999999993;
      } else {
         double d6 = Mth.clamp((d2 - 12.0) / 13.0, 0.0, 1.0);
         d3 = 0.85 + d6 * 0.20000000000000007;
      }

      double d7 = vec3d1.y + entity2.getBbHeight() * 0.5 - vec3dx.y;
      if (d2 > 0.5) {
         double d5 = d7 / d2;
         d3 -= Mth.clamp(d5 * 0.15, -0.15, 0.15);
      }

      d3 = Mth.clamp(d3, 0.2, 1.15);
      return vec3d1.add(0.0, entity2.getBbHeight() * d3, 0.0);
   }

   private void steerCrossbow(double value, Entity entity2) {
      Vec3 vec3dx = this.player().getEyePosition();
      Vec3 vec3d1 = this.crossbowPoint(entity2);
      double d0 = vec3d1.x - vec3dx.x;
      double d1 = vec3d1.y - vec3dx.y;
      double d2 = vec3d1.z - vec3dx.z;
      double d3 = Math.sqrt(d0 * d0 + d2 * d2);
      double d4 = Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
      if (!(d4 < 0.001)) {
         double d5 = Math.toDegrees(Math.atan2(-d0, d2));
         double d6 = -Math.toDegrees(Math.asin(Mth.clamp(d1 / d4, -1.0, 1.0)));
         if (d3 < 0.001) {
            d5 = this.player().getYRot();
         }

         float f = this.player().getYRot();
         float f1 = this.player().getXRot();
         double d7 = wrapAngle(d5 - f);
         double d8 = d6 - f1;
         double d9 = 1.0 - Math.pow(0.72, Math.max(value, 0.01));
         double d10 = d7 * d9;
         double d11 = d8 * d9;
         if (Math.abs(d7) < 0.02) {
            d10 = d7;
         }

         if (Math.abs(d8) < 0.02) {
            d11 = d8;
         }

         float f2 = f + (float)d10;
         float f3 = Mth.clamp(f1 + (float)d11, -90.0F, 90.0F);
         this.player().setYRot(f2);
         this.player().setXRot(f3);
      }
   }

   private Vec3 modePoint(DonorAimMode aimMode, Entity entity2) {
      double d0 = 0.78;
      double d1 = d0 + aimMode.heightOffset();
      double[] adouble = aimMode.offset(entity2);
      double d2 = Mth.clamp(d1 + adouble[1], 0.05, 0.95);
      return entity2.position().add(adouble[0], entity2.getBbHeight() * d2, adouble[2]);
   }

   private double targetAlignment(Vec3 vec3d, Vec3 vec3d2, Entity entity2) {
      Vec3 vec3dx = entity2.position();
      double d0 = vec3dx.x - vec3d2.x;
      double d1 = vec3dx.y + entity2.getBbHeight() * 0.78 - vec3d2.y;
      double d2 = vec3dx.z - vec3d2.z;
      double d3 = d0 * d0 + d1 * d1 + d2 * d2;
      if (d3 < 1.0E-6) {
         return 1.0;
      } else {
         double d4 = 1.0 / Math.sqrt(d3);
         return vec3d.x * d0 * d4 + vec3d.y * d1 * d4 + vec3d.z * d2 * d4;
      }
   }

   private boolean hasNetherite(LivingEntity entity) {
      for (EquipmentSlot slot : ARMOR) {
         ItemStack item = entity.getItemBySlot(slot);
         if (item.is(Items.NETHERITE_HELMET) || item.is(Items.NETHERITE_CHESTPLATE)
               || item.is(Items.NETHERITE_LEGGINGS) || item.is(Items.NETHERITE_BOOTS)) return true;
      }
      return false;
   }

   private Entity selectTarget() {
      if (this.notInGame()) {
         return null;
      } else {
         boolean flag = options.get().crossbowAim() && this.chargedCrossbow();
         double d0 = flag ? options.get().crossbowRange() : options.get().range();
         double d1 = flag ? 45.0 : options.get().fov() / 2.0;
         double d2 = Math.cos(Math.toRadians(d1));
         String s = flag ? PRIORITY_ANGLE : switch (options.get().priority()) {
            case NEAREST -> PRIORITY_DISTANCE;
            case CROSSHAIR -> PRIORITY_ANGLE;
            case LOWEST_HEALTH -> PRIORITY_HEALTH;
         };
         LivingEntity livingentity = null;
         double d3 = Double.MAX_VALUE;
         boolean flag1 = options.get().target(AimAssist.PLAYERS_ONLY);
         boolean flag2 = options.get().target(AimAssist.INVISIBLE);
         boolean flag3 = options.get().target(AimAssist.ARMORED_ONLY);
         boolean flag4 = options.get().target(AimAssist.NETHERITE_ONLY);
         boolean flag5 = options.get().target(AimAssist.UNARMORED);
         boolean flag6 = options.get().condition(AimAssist.CHECK_WALLS);
         Vec3 vec3dx = this.player().getEyePosition();
         float f = this.player().getYRot();
         float f1 = this.player().getXRot();
         Vec3 vec3d1 = lookDirection(f, f1);
         DonorAimMode aimmode = this.getAimMode();
         long i = System.currentTimeMillis();
         this.samples.entrySet().removeIf(p0 -> DonorAimController.expiredSample(i, p0));
         if (options.get().onlyLastHit()) {
            Entity entity1 = this.lastHit;
            if (!this.allowedTarget(flag5, flag1, flag2, entity1, flag3, flag4)) {
               this.lastHit = null;
               return null;
            } else if (this.lastHit instanceof LivingEntity livingentity3 && livingentity3.isAlive() && livingentity3.getHealth() > 0.0F) {
               double d8 = this.player().distanceTo(this.lastHit);
               if (d8 <= d0 && d8 >= 0.5) {
                  Entity entity2x = this.lastHit;
                  double d9 = this.targetAlignment(vec3d1, vec3dx, entity2x);
                  if (d9 >= d2) {
                     if (!flag6) {
                        return this.lastHit;
                     }

                     Entity entity3 = this.lastHit;
                     Vec3 vec3d3 = this.modePoint(aimmode, entity3);
                     if (!blocked(vec3d3, vec3dx)) {
                        return this.lastHit;
                     }
                  }
               }

               return null;
            } else {
               this.lastHit = null;
               return null;
            }
         } else {
            long j = options.get().holdSeconds() * 1000L;
            Entity entityx = null;
            if (j > 0L) {
               if (this.lastHit != null && this.lastHitAt > 0L && i - this.lastHitAt < j) {
                  entityx = this.lastHit;
               } else if (this.selected != null && this.selectedAt > 0L && i - this.selectedAt < j) {
                  entityx = this.selected;
               }
            }

            if (entityx != null) {
               if (!this.allowedTarget(flag5, flag1, flag2, entityx, flag3, flag4)) {
                  if (entityx == this.lastHit) {
                     this.lastHit = null;
                     this.lastHitAt = 0L;
                  }
               } else {
                  if (entityx instanceof LivingEntity livingentity1 && livingentity1.isAlive() && livingentity1.getHealth() > 0.0F) {
                     double d10 = this.player().distanceTo(entityx);
                     if (d10 <= d0 && d10 >= 0.5) {
                        Sample sample = this.samples.get(entityx.getUUID());
                        boolean flag11 = sample != null && i < sample.blockedUntil;
                        if (!flag11) {
                           double d12 = this.targetAlignment(vec3d1, vec3dx, entityx);
                           if (d12 >= d2) {
                              boolean flag14;
                              label207: {
                                 if (flag6) {
                                    Vec3 vec3d4 = this.modePoint(aimmode, entityx);
                                    if (blocked(vec3d4, vec3dx)) {
                                       flag14 = false;
                                       break label207;
                                    }
                                 }

                                 flag14 = true;
                              }

                              boolean flag12 = flag14;
                              if (flag12) {
                                 return entityx;
                              }
                           }
                        }
                     }

                     return null;
                  }

                  if (entityx == this.lastHit) {
                     this.lastHit = null;
                     this.lastHitAt = 0L;
                  }
               }
            }

            AABB box = this.player().getBoundingBox().inflate(d0);

            for (LivingEntity livingentity2 : this.clientWorld().getEntitiesOfClass(LivingEntity.class, box, DonorAimController::acceptCandidate)) {
               if (livingentity2 != this.player()
                  && livingentity2.isAlive()
                  && !(livingentity2.getHealth() <= 0.0F)
                  && !(livingentity2 instanceof ArmorStand)
                  && !livingentity2.isSpectator()
                  && livingentity2.isPickable()
                  && (!flag1 || livingentity2 instanceof Player)
                  && !(livingentity2 instanceof Player playerentity && this.isFriend(playerentity))
                  && (flag2 || !livingentity2.isInvisible())) {
                  boolean flag10 = armored(livingentity2);
                  if ((!flag4 || this.hasNetherite(livingentity2)) && (!flag3 || flag10) && (flag5 || flag10)) {
                     double d4 = this.player().distanceTo(livingentity2);
                     if (!(d4 > d0) && !(d4 < 0.5)) {
                        Vec3 vec3d2x = livingentity2.position();
                        Sample sample = this.samples.computeIfAbsent(livingentity2.getUUID(), DonorAimController::newSample);
                        if (sample.position != null) {
                           double d5 = vec3d2x.distanceTo(sample.position);
                           double d6 = Math.max(1L, i - sample.sampledAt);
                           double d7 = d5 / (d6 / 1000.0);
                           if (d5 > 12.0 || d7 > 60.0) {
                              sample.blockedUntil = i + 200L;
                           }
                        }

                        sample.position = vec3d2x;
                        sample.sampledAt = i;
                        if (i >= sample.blockedUntil) {
                           if (flag6) {
                              Vec3 vec3d6 = this.modePoint(aimmode, livingentity2);
                              if (blocked(vec3d6, vec3dx)) {
                                 continue;
                              }
                           }

                           double d14 = this.targetAlignment(vec3d1, vec3dx, livingentity2);
                           if (!(d14 < d2)) {
                              double d15;
                              if (PRIORITY_HEALTH.equals(s)) {
                                 d15 = livingentity2.getHealth();
                              } else if (PRIORITY_ANGLE.equals(s)) {
                                 d15 = Math.toDegrees(Math.acos(Mth.clamp(d14, -1.0, 1.0)));
                              } else {
                                 d15 = d4;
                              }

                              if (d15 < d3) {
                                 d3 = d15;
                                 livingentity = livingentity2;
                              }
                           }
                        }
                     }
                  }
               }
            }

            if (this.selected != null
               && livingentity != null
               && livingentity != this.selected
               && this.selected instanceof LivingEntity livingentity4
               && livingentity4.isAlive()
               && livingentity4.getHealth() > 0.0F) {
               Entity entity4 = this.selected;
               if (this.allowedTarget(flag5, flag1, flag2, entity4, flag3, flag4)) {
                  boolean flag7;
                  boolean flag8;
                  double d11;
                  double d13;
                  boolean flag13;
                  boolean flag15;
                  label229: {
                     Sample sample = this.samples.get(this.selected.getUUID());
                     flag7 = sample != null && i < sample.blockedUntil;
                     d11 = this.player().distanceTo(this.selected);
                     flag8 = d11 <= d0 && d11 >= 0.5;
                     Entity entity5 = this.selected;
                     d13 = this.targetAlignment(vec3d1, vec3dx, entity5);
                     flag13 = d13 >= d2;
                     if (flag6) {
                        Entity entity6 = this.selected;
                        Vec3 vec3d5 = this.modePoint(aimmode, entity6);
                        if (blocked(vec3d5, vec3dx)) {
                           flag15 = false;
                           break label229;
                        }
                     }

                     flag15 = true;
                  }

                  boolean flag9 = flag15;
                  if (!flag7 && flag8 && flag13 && flag9) {
                     double d16;
                     if (PRIORITY_HEALTH.equals(s)) {
                        d16 = livingentity4.getHealth();
                     } else if (PRIORITY_ANGLE.equals(s)) {
                        d16 = Math.toDegrees(Math.acos(Mth.clamp(d13, -1.0, 1.0)));
                     } else {
                        d16 = d11;
                     }

                     double d17 = PRIORITY_ANGLE.equals(s) ? 8.0 : (PRIORITY_HEALTH.equals(s) ? 4.0 : 0.75);
                     if (d3 > d16 - d17) {
                        return this.selected;
                     }
                  }
               }
            }

            return livingentity;
         }
      }
   }

   private boolean hasWeapon() {
      return this.player() == null ? false : weapon(this.player().getMainHandItem());
   }

   private DonorAimMode getAimMode() {
      return options.get().rotation() == AimAssist.Rotation.FREE ? free : legit;
   }

   void frame() {
      if (!this.notInGame() && this.player() != null) {
         if (Freelook.isActive(Minecraft.getInstance())) {
            if (this.selected != null) {
               this.reset();
            }
         } else {
            ResourceKey<Level> registrykey = this.world().dimension();
            if (this.dimension == null) {
               this.dimension = registrykey;
            } else if (!this.dimension.equals(registrykey)) {
               if (options.get().condition(AimAssist.DISABLE_ON_WORLD_CHANGE)) {
                  disable.run();
                  return;
               }

               this.dimension = registrykey;
               this.reset();
               this.dimension = registrykey;
               return;
            }

            Vec3 vec3dx = this.player().position();
            if (this.playerPreviousPosition != null && vec3dx.distanceToSqr(this.playerPreviousPosition) > 64.0) {
               this.reset();
               this.playerPreviousPosition = vec3dx;
            } else {
               this.playerPreviousPosition = vec3dx;
               boolean flag = options.get().crossbowAim() && this.chargedCrossbow();
               if (!options.get().condition(AimAssist.WEAPON_ONLY) || this.hasWeapon() || flag) {
                  if (!options.get().condition(AimAssist.SKIP_INVENTORY) || !(this.currentScreen() instanceof AbstractContainerScreen<?>)) {
                     if (!options.get().condition(AimAssist.SKIP_EATING) || !this.consuming()) {
                        double d0 = frameScale();
                        Entity entityx = this.selectTarget();
                        if (entityx == null) {
                           long k = options.get().holdSeconds() * 1000L;
                           long l = System.currentTimeMillis();
                           boolean flag2 = k > 0L
                              && (this.lastHit != null && this.lastHitAt > 0L && l - this.lastHitAt < k || this.selected != null && this.selectedAt > 0L && l - this.selectedAt < k);
                           if (!flag2 && this.selected != null) {
                              this.reset();
                           }
                        } else {
                           Vec3 vec3d1 = entityx.position();
                           if (entityx == this.selected && this.targetPreviousPosition != null) {
                              double d1 = vec3d1.distanceTo(this.targetPreviousPosition);
                              double d2 = d1 / Math.max(d0, 0.1);
                              if (d2 > 3.0) {
                                 this.motionAccumulator += d2 - 3.0;
                              } else {
                                 this.motionAccumulator = Math.max(0.0, this.motionAccumulator - 3.0 * d0);
                              }

                              if (d1 > 12.0 || this.motionAccumulator > 20.0) {
                                 Sample sample = this.samples.computeIfAbsent(entityx.getUUID(), DonorAimController::newSample);
                                 sample.blockedUntil = System.currentTimeMillis() + 250L;
                                 this.motionAccumulator = 0.0;
                                 this.targetPreviousPosition = vec3d1;
                                 return;
                              }
                           } else {
                              this.motionAccumulator = 0.0;
                           }

                           this.targetPreviousPosition = vec3d1;
                           DonorAimMode aimmode = this.getAimMode();
                           if (entityx != this.selected) {
                              this.selected = entityx;
                              this.selectedAt = System.currentTimeMillis();
                              this.targetPreviousPosition = vec3d1;
                              this.previousYawStep = 0.0;
                              this.previousPitchStep = 0.0;
                              aimmode.acquired();
                           }

                           long i = System.currentTimeMillis();
                           aimmode.advance(d0, i, entityx);
                           if (flag) {
                              this.steerCrossbow(d0, entityx);
                           } else {
                              double[] adouble = this.targetAngles(entityx, aimmode);
                              float f = this.player().getYRot();
                              float f1 = this.player().getXRot();
                              boolean flag1 = options.get().condition(AimAssist.HORIZONTAL_ONLY) && !flag;
                              double d3 = wrapAngle(adouble[0] - f);
                              double d4 = adouble[1] - f1;
                              double d5;
                              if (flag1) {
                                 ThreadLocalRandom threadlocalrandom = ThreadLocalRandom.current();
                                 double d6 = 8.0 + threadlocalrandom.nextDouble(4.0);
                                 double d8 = Math.abs(d4);
                                 if (d8 > d6) {
                                    double d9 = 0.06 + threadlocalrandom.nextDouble(0.06);
                                    d5 = (d4 - Math.signum(d4) * d6) * d9;
                                 } else {
                                    d5 = 0.0;
                                 }
                              } else {
                                 d5 = d4;
                              }

                              double d15 = flag1 ? Math.abs(d3) : Math.sqrt(d3 * d3 + d5 * d5);
                              if (!(d15 < 0.05)) {
                                 double d7 = aimmode.speed();
                                 long i1 = this.selectedAt;
                                 Player playerentity1 = this.player();
                                 double d14 = this.previousPitchStep;
                                 double d13 = this.previousYawStep;
                                 Player playerentity = playerentity1;
                                 long j = i1;
                                 double[] adouble1 = aimmode.step(
                                    d3, j, d13, d5, d15, d14, d7, i, playerentity, d0
                                 );
                                 double d16 = adouble1[0];
                                 double d10 = adouble1[1];
                                 this.previousYawStep = adouble1[2];
                                 this.previousPitchStep = adouble1[3];
                                 double d11 = this.player().distanceTo(entityx);
                                 if (d11 < 1.5) {
                                    double d12 = Mth.clamp(d11 - 0.5, 0.05, 1.0);
                                    d16 *= d12;
                                    d10 *= d12;
                                    this.previousYawStep = adouble1[2] * d12;
                                    this.previousPitchStep = adouble1[3] * d12;
                                 }

                                 if (!(Math.abs(d16) < 0.003) || !(Math.abs(d10) < 0.003)) {
                                    float f3 = f + (float)d16;
                                    float f2 = Mth.clamp(f1 + (float)d10, -90.0F, 90.0F);
                                    this.player().setYRot(f3);
                                    this.player().setXRot(f2);
                                 }
                              }
                           }
                        }
                     }
                  }
               }
            }
         }
      }
   }


}
