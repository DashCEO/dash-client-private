package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;
import com.dash.client.client.render.PackWorldOverlays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Direction.Axis;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult.Type;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Port of ItemRadius with camera transforms and render state owned by Minecraft. */
final class ItemRadius {
   private static final Pattern pattern = Pattern.compile("бульдозер\\s*(iii|ii|i|\\d+)?", 66);
   private static final List<String> list = List.of(
      TrackedItem.ENDER_EYE.text,
      TrackedItem.SUGAR.text,
      TrackedItem.FIRE_CHARGE.text,
      TrackedItem.BOZHA_AURA.text,
      TrackedItem.NETHERITE_SCRAP.text,
      TrackedItem.DRIED_KELP.text,
      "Бульдозер"
   );

   private static final String[] keys = {"ender_eye", "sugar", "fire_charge", "phantom_membrane", "trap", "wall", "bulldozer"};
   private static final int[] colors = {-16755456, -6710887, -11206656, -16737895, -7650029, -13421773, -1};
   private static final int SEGMENTS = 72;
   private static final double[] unitX = new double[SEGMENTS];
   private static final double[] unitZ = new double[SEGMENTS];
   static {
      for (int segment = 0; segment < SEGMENTS; ++segment) {
         double angle = Math.toRadians(segment * 5.0);
         unitX[segment] = Math.sin(angle);
         unitZ[segment] = -Math.cos(angle);
      }
   }

   private static final ItemRadius renderer = new ItemRadius();
   private static final ItemModuleValues options = new ItemModuleValues("radius", "dash-radius-visualizer.properties", renderer::reset);
   private static boolean registered;

   private ItemRadius() {}

   static boolean isEnabled() { return options.enabled(); }
   static void toggle() { options.set("enabled", !isEnabled()); }
   static void disable() {
      if (isEnabled() && !SaveMode.isPaused()) options.set("enabled", false);
      renderer.reset();
   }
   static void capture(Properties profile) { options.capture(profile); }
   static boolean apply(Properties profile) { return options.apply(profile); }

   private int fillColor;
   private int lineColor;
   private float blend;
   private boolean inside;
   private static Measurement lastMeasurement;
   record Measurement(int item, Vec3 center, int vertices, double minimum, double maximum, double verticalError,
                      Vec3 north, Vec3 east, Vec3 south, Vec3 west) {}
   static Measurement measurement() { return options.active() ? lastMeasurement : null; }
   private int currentType = -1;

   static void register() {
      if (registered) return;
      registered = true;
      options.load();
      for (int i = 0; i < keys.length; i++) {
         String key = keys[i] + ".";
         options.fallback(key + "show", true);
         if (i < 4) options.fallback(key + "scale", 1.0); // Preserve historical profiles without scaling donor geometry.
         options.fallback(key + "color", colors[i]);
         options.fallback(key + "opacity", 85 / 255.0);
         options.fallback(key + "thickness", .5);
      }
      options.fallback("dragon", false);
      options.fallback("fill", true);
      options.fallback("highlight", true);
      options.fallback("hitColor", -16711800);
      options.fallback("measure", false);
      WorldRenderEvents.AFTER_ENTITIES.register(context -> renderer.renderWorld(Minecraft.getInstance()));
   }

   static void controls(List<DashModuleSettings.Control> out) {
      for (int i = 0; i < keys.length; i++) {
         String key = keys[i] + ".";
         String name = list.get(i);
         out.add(options.toggle(key + "show", name, text("Показувати зону", "Показывать зону", "Show preview"), true));
         if (shown(i)) {
            out.add(options.color(key + "color", name + " · " + text("Колір", "Цвет", "Color"), "", colors[i]));
            out.add(DashModuleSettings.slider("radius." + key + "opacity", name + " · " + text("Заливка", "Заливка", "Fill"),
               "", () -> options.number(key + "opacity", 85 / 255.0, 0, 1), n -> options.set(key + "opacity", n), 0, 1, .01));
            out.add(DashModuleSettings.slider("radius." + key + "thickness", name + " · " + text("Контур", "Контур", "Stroke"),
               "", () -> options.number(key + "thickness", .5, .5, 6), n -> options.set(key + "thickness", n), .5, 6, .1));
         }
      }
      out.add(options.toggle("highlight", text("Підсвічувати гравців у зоні", "Подсветка попадания", "Highlight occupied area"), "", true));
      if (options.flag("highlight", true))
         out.add(options.color("hitColor", text("Колір підсвічування", "Цвет подсветки", "Highlight color"), "", -16711800));
      out.add(options.toggle("fill", text("Заливка фігур", "Заполнение фигур", "Fill shapes"), "", true));
      out.add(options.toggle("dragon", text("Скін дракона", "Скин дракона", "Dragon skin"), "Трапка / Пласт", false));
      out.add(DashModuleSettings.toggle("radius.detect", text("Визначити скін", "Определить скин", "Detect skin"),
          text("З опису трапки в інвентарі", "По описанию трапки в инвентаре", "Read inventory trap lore"), () -> false, ignored -> detectSkin()));
      out.add(options.toggle("measure", text("Виміряти радіус", "Измерить радиус", "Measure radius"), "", false));
   }

   private static boolean detectSkin() {
      Player player = Minecraft.getInstance().player;
      ItemStack trap = player == null ? null : findTrap(player);
      if (trap == null) {
         DashHudLayout.notify("ItemRadius", text("Трапку не знайдено", "Трапка не найдена", "No trap found"));
         return false;
      }
      boolean success = options.set("dragon", hasDragonLore(trap));
      if (success) DashHudLayout.notify("ItemRadius", dragonSkin() ? "Dragon" : "Default");
      return success;
   }

   private static boolean shown(int index) { return options.flag(keys[index] + ".show", true); }
   private static boolean fill() { return options.flag("fill", true); }
   static boolean dragonSkin() { return options.flag("dragon", false); }
   private static int color(int index) { return options.integer(keys[index] + ".color", colors[index]); }
   private float thickness() { return (float)options.number(keys[currentType] + ".thickness", .5, .5, 6); }

   private void renderWorld(Minecraft client) {
      lastMeasurement = null;
      Player player = client.player;
      if (!options.active() || player == null || client.level == null || client.options.hideGui ||
          !client.gameRenderer.getMainCamera().isInitialized()) {
         reset();
         return;
      }
      int item = select(player.getMainHandItem(), player.getOffhandItem());
      if (item < 0) { reset(); return; }
      float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(player));
      try (var ignored = PackWorldOverlays.collect(client)) {
         switch (item) {
            case 0, 1, 2, 3 -> drawRadius(color(item), item, radius(item), partial, player);
            case 4 -> render(partial, player);
            case 5 -> drawWall(partial, player);
            case 6 -> drawBulldozer(partial, player);
         }
      }
   }

   private static boolean skipPlayer(Player playerEntity, Player playerEntity2) {
      return playerEntity2 == playerEntity || !playerEntity2.isAlive() || playerEntity2.isSpectator() || playerEntity2.isInvisible() || playerEntity2.isInvisibleTo(playerEntity);
   }

   private static int pickaxeLevel(ItemStack itemStack) {
      if (itemStack != null && !itemStack.isEmpty() && itemStack.is(ItemTags.PICKAXES)) {
         int i = 0;
         ItemLore lorecomponent = (ItemLore)itemStack.get(DataComponents.LORE);
         if (lorecomponent != null) {
            for (Component text : lorecomponent.lines()) {
               i = Math.max(i, bulldozerLevel(text.getString()));
            }
         }

         Component text1 = (Component)itemStack.get(DataComponents.CUSTOM_NAME);
         if (text1 != null) {
            i = Math.max(i, bulldozerLevel(text1.getString()));
         }

         return i;
      } else {
         return 0;
      }
   }

   private boolean hasClearPath(Player playerEntity, Player playerEntity2) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         Vec3 vec3d = playerEntity2.getEyePosition();
         AABB box = playerEntity.getBoundingBox();
         Vec3[] avec3d = new Vec3[]{
            playerEntity.getEyePosition(), box.getCenter(), new Vec3(box.minX, box.getCenter().y, box.minZ), new Vec3(box.maxX, box.getCenter().y, box.maxZ)
         };

         for (Vec3 vec3d1 : avec3d) {
            BlockHitResult blockhitresult = Minecraft.getInstance().level.clip(new ClipContext(vec3d, vec3d1, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, playerEntity2));
            if (blockhitresult.getType() == Type.MISS) {
               return true;
            }
         }

         return false;
      }
   }

   static Vec3 interpolatedCenter(Player playerEntity, float value) {
      return new Vec3(
         Mth.lerp(value, playerEntity.xo, playerEntity.getX()), Mth.lerp(value, playerEntity.yo, playerEntity.getY()), Mth.lerp(value, playerEntity.zo, playerEntity.getZ())
      );
   }

   private boolean playerInFootprint(Player playerEntity, List<BlockPos> list) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         for (Player playerentity : Minecraft.getInstance().level.players()) {
            if (!skipPlayer(playerEntity, playerentity)) {
               BlockPos blockpos = playerentity.blockPosition();

               for (BlockPos blockpos1 : list) {
                  if (blockpos1.equals(blockpos)) {
                     return true;
                  }
               }
            }
         }

         return false;
      }
   }

   private static int blendColor(float value, int count, int count2) {
      int i = count2 >> 24 & 0xFF;
      int j = count2 >> 16 & 0xFF;
      int k = count2 >> 8 & 0xFF;
      int l = count2 & 0xFF;
      int i1 = count >> 24 & 0xFF;
      int j1 = count >> 16 & 0xFF;
      int k1 = count >> 8 & 0xFF;
      int l1 = count & 0xFF;
      return (int)(i + (i1 - i) * value) << 24 | (int)(j + (j1 - j) * value) << 16 | (int)(k + (k1 - k) * value) << 8 | (int)(l + (l1 - l) * value);
   }

   private static int withAlpha(int count, int count2) {
      return count << 24 | count2 & 16777215;
   }

   private boolean playerInRadius(double value, Vec3 vec3d, Player playerEntity) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         double d0 = value * value;

         for (Player playerentity : Minecraft.getInstance().level.players()) {
            if (!skipPlayer(playerEntity, playerentity)
               && playerentity.position().distanceToSqr(vec3d) <= d0
               && this.hasClearPath(playerentity, playerEntity)) {
               return true;
            }
         }

         return false;
      }
   }

   private boolean playerInBox(Player playerEntity, AABB box) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         for (Player playerentity : Minecraft.getInstance().level.players()) {
            if (!skipPlayer(playerEntity, playerentity)
               && playerentity.getBoundingBox().intersects(box)
               && this.hasClearPath(playerentity, playerEntity)) {
               return true;
            }
         }

         return false;
      }
   }

   private void drawShape(int count, List<BlockPos> list, int count2) {
      VoxelShape voxelshape = Shapes.empty();

      for (BlockPos blockpos : list) {
         voxelshape = Shapes.or(voxelshape, Shapes.create(new AABB(blockpos)));
      }

      for (AABB box : voxelshape.optimize().toAabbs()) {
         this.drawBox(count2, count, box);
      }
   }

   private static float wrapYaw(float value) {
      float f = Mth.wrapDegrees(value);
      return f < 0.0F ? f + 360.0F : f;
   }

   private static Integer diagonalAngle(float value) {
      for (int i : new int[]{45, 135, 225, 315}) {
         if (Math.abs(value - i) < 22.0F) {
            return i;
         }
      }

      return null;
   }

   private static ItemStack findTrap(Player playerEntity) {
      for (int i = 0; i < playerEntity.getInventory().getContainerSize(); i++) {
         ItemStack itemstack = playerEntity.getInventory().getItem(i);
         TrackedItem trackeditem = TrackedItem.NETHERITE_SCRAP;
         if (matchesLore(trackeditem, itemstack)) {
            return itemstack;
         }
      }

      return null;
   }

   private static boolean hasDragonLore(ItemStack itemStack) {
      Component text = (Component)itemStack.get(DataComponents.CUSTOM_NAME);
      if (text != null && text.getString().toLowerCase(Locale.ROOT).contains("дракон")) {
         return true;
      } else {
         ItemLore lorecomponent = (ItemLore)itemStack.get(DataComponents.LORE);
         if (lorecomponent != null) {
            for (Component text1 : lorecomponent.lines()) {
               if (text1.getString().toLowerCase(Locale.ROOT).contains("дракон")) {
                  return true;
               }
            }
         }

         return false;
      }
   }

   static double radius(int item) {
      return switch (item) {
         case 0, 1, 2 -> 10.0;
         case 3 -> 2.0;
         default -> throw new IllegalArgumentException("No circle for item " + item);
      };
   }

   static Vec3[] ring(Vec3 center, double radius) {
      Vec3[] vertices = new Vec3[SEGMENTS + 2];
      vertices[0] = center;
      for (int j = 0; j < SEGMENTS; j++) vertices[j + 1] = center.add(unitX[j] * radius, 0, unitZ[j] * radius);
      vertices[SEGMENTS + 1] = vertices[1];
      return vertices;
   }

   private void drawRadius(int count, int count2, double value, float value2, Player playerEntity) {
      Vec3 vec3d = interpolatedCenter(playerEntity, value2);
      Vec3 vec3d1 = new Vec3(vec3d.x, vec3d.y + playerEntity.getBbHeight() - 1.4, vec3d.z);
      boolean flagx = this.playerInRadius(value, vec3d1, playerEntity);
      this.updateHighlight(count2, value2, flagx, count);
      int i = this.lineColor;
      Gizmos.addGizmo(new Circle(count2, ring(vec3d1, value), GizmoStyle.strokeAndFill(i, thickness(), fill() ? fillColor : 0)));
   }

   private record Circle(int item, Vec3[] points, GizmoStyle style) implements Gizmo {
      @Override public void emit(GizmoPrimitives primitives, float alpha) {
         if (!options.active()) return;
         if (style.hasFill()) primitives.addTriangleFan(points, style.multipliedFill(alpha));
         for (int i = 1; i <= SEGMENTS; i++)
            primitives.addLine(points[i], points[i + 1], style.multipliedStroke(alpha), style.strokeWidth());
         if (options.flag("measure", false)) {
            double min = Double.POSITIVE_INFINITY, max = 0, vertical = 0;
            Vec3 center = points[0];
            for (int i = 1; i <= SEGMENTS; i++) {
               double distance = Math.hypot(points[i].x - center.x, points[i].z - center.z);
               min = Math.min(min, distance);
               max = Math.max(max, distance);
               vertical = Math.max(vertical, Math.abs(points[i].y - center.y));
            }
            lastMeasurement = new Measurement(item, center, SEGMENTS, min, max, vertical, points[1],
                points[1 + SEGMENTS / 4], points[1 + SEGMENTS / 2], points[1 + 3 * SEGMENTS / 4]);
            int marker = 0xffffdf57;
            primitives.addPoint(points[0], marker, 7);
            for (int i = 1; i <= SEGMENTS; i += SEGMENTS / 4) {
               primitives.addPoint(points[i], marker, 5);
               primitives.addLine(points[0], points[i], marker, 1.5f);
               primitives.addText(points[0].lerp(points[i], .5).add(0, .25, 0),
                   String.format(Locale.ROOT, "R %.3f", points[0].distanceTo(points[i])),
                   TextGizmo.Style.forColorAndCentered(marker).withScale(.48f));
            }
         }
      }
   }

   private void drawBox(int stroke, int shade, AABB box) {
      Gizmos.cuboid(box, GizmoStyle.strokeAndFill(stroke, thickness(), fill() ? shade : 0));
   }

   private void render(float value, Player playerEntity) {
      AABB box = this.trapBox(playerEntity);
      int l = color(4);
      boolean flagx = this.playerInBox(playerEntity, box);
      int i = l;
      byte b0 = 4;
      this.updateHighlight(b0, value, flagx, i);
      int k = this.fillColor;
      int j = this.lineColor;
      this.drawBox(j, k, box);
   }

   private AABB trapBox(Player playerEntity) {
      BlockPos blockpos = playerEntity.blockPosition();
      boolean flagx = dragonSkin();
      return flagx
         ? new AABB(blockpos.getX() - 2.0, blockpos.getY(), blockpos.getZ() - 2.0, blockpos.getX() + 3.0, blockpos.getY() + 5.0, blockpos.getZ() + 3.0)
         : new AABB(blockpos.getX() - 1.0, blockpos.getY(), blockpos.getZ() - 1.0, blockpos.getX() + 2.0, blockpos.getY() + 3.0, blockpos.getZ() + 2.0);
   }

   private void drawWall(float value, Player playerEntity) {
      boolean flagx = dragonSkin();
      BlockPos blockpos = playerEntity.blockPosition();
      float f = playerEntity.getXRot();
      float f1 = wrapYaw(playerEntity.getYRot());
      if (Math.abs(f) <= 45.0F) {
         Integer integer = diagonalAngle(f1);
         if (integer != null) {
            int i = integer;
            List<BlockPos> listx = diagonalWall(blockpos, flagx, i);
            int i1 = color(5);
            boolean flag1 = this.playerInFootprint(playerEntity, listx);
            int j = i1;
            byte b0 = 5;
            this.updateHighlight(b0, value, flag1, j);
            int l = this.fillColor;
            int k = this.lineColor;
            this.drawShape(l, listx, k);
            return;
         }

         AABB box = horizontalWall(flagx, f1, blockpos);
         this.render(box, value, playerEntity);
      } else if (f < -45.0F) {
         AABB box1 = overheadWall(blockpos, flagx);
         this.render(box1, value, playerEntity);
      } else {
         AABB box2 = lowerWall(flagx, blockpos);
         this.render(box2, value, playerEntity);
      }
   }

   private void reset() {
      lastMeasurement = null;
      this.currentType = -1;
      this.blend = 0.0F;
      this.inside = false;
   }

   static int select(ItemStack itemstack, ItemStack offhand) {
      int i = pickaxeLevel(itemstack);
      if (i > 0 && shown(6)) {
         return 6;
      } else {
         int j = matchItem(itemstack);
         return j != -1 ? j : matchItem(offhand);
      }
   }

   private static int matchItem(ItemStack itemStack) {
      if (itemStack != null && !itemStack.isEmpty()) {
         TrackedItem trackeditem = TrackedItem.ENDER_EYE;
         if (matchesLore(trackeditem, itemStack) && shown(0)) {
            return 0;
         } else {
            TrackedItem trackeditem1 = TrackedItem.SUGAR;
            if (matchesLore(trackeditem1, itemStack) && shown(1)) {
               return 1;
            } else {
               TrackedItem trackeditem2 = TrackedItem.FIRE_CHARGE;
               if (matchesLore(trackeditem2, itemStack) && shown(2)) {
                  return 2;
               } else {
                  TrackedItem trackeditem3 = TrackedItem.BOZHA_AURA;
                  if (matchesLore(trackeditem3, itemStack) && shown(3)) {
                     return 3;
                  } else {
                     TrackedItem trackeditem4 = TrackedItem.NETHERITE_SCRAP;
                     if (matchesLore(trackeditem4, itemStack) && shown(4)) {
                        return 4;
                     } else {
                        TrackedItem trackeditem5 = TrackedItem.DRIED_KELP;
                        return matchesLore(trackeditem5, itemStack) && shown(5) ? 5 : -1;
                     }
                  }
               }
            }
         }
      } else {
         return -1;
      }
   }

   private static boolean matchesLore(TrackedItem trackedItem, ItemStack itemStack) {
      if (itemStack.getItem() != trackedItem.item) {
         return false;
      } else if (trackedItem.text5 == null) {
         return true;
      } else {
         String s = trackedItem.text5;
         return TrackedItem.isStringItemStack(s, itemStack);
      }
   }

   private void drawBulldozer(float value, Player playerEntity) {
      Minecraft minecraftclient = Minecraft.getInstance();
      if (minecraftclient != null && minecraftclient.hitResult instanceof BlockHitResult blockhitresult) {
         if (blockhitresult.getType() == Type.BLOCK) {
            int l1 = pickaxeLevel(playerEntity.getMainHandItem());
            if (l1 > 0) {
               int i = l1 >= 2 ? 2 : 1;
               Axis axis = blockhitresult.getDirection().getAxis();
               Direction direction = blockhitresult.getDirection().getOpposite();
               BlockPos blockpos = blockhitresult.getBlockPos();
               int i2 = color(6);
               boolean flagx = false;
               int i1 = i2;
               byte b0 = 6;
               this.updateHighlight(b0, value, flagx, i1);

               for (int j = 0; j < i; j++) {
                  BlockPos blockpos1 = blockpos.relative(direction, j);

                  for (int k = -1; k <= 1; k++) {
                     for (int l = -1; l <= 1; l++) {
                        BlockPos blockpos2 = bulldozerOffset(k, blockpos1, axis, l);
                        AABB box = new AABB(blockpos2);
                        int j2 = this.lineColor;
                        int k1 = fill() ? this.fillColor : 0;
                        int j1 = j2;
                        this.drawBox(j1, k1, box);
                     }
                  }
               }
            }
         }
      }
   }

   static BlockPos bulldozerOffset(int count, BlockPos blockPos, Axis axis, int count2) {
      return switch (axis) {
         case Y -> blockPos.offset(count, 0, count2);
         case X -> blockPos.offset(0, count, count2);
         case Z -> blockPos.offset(count, count2, 0);
      };
   }

   static int bulldozerLevel(String text2) {
      java.util.regex.Matcher matcher = pattern.matcher(text2);
      if (!matcher.find()) {
         return 0;
      }

      String s = matcher.group(1);
      if (s == null || s.isEmpty()) {
         return 1;
      }

      switch (s.toLowerCase(java.util.Locale.ROOT)) {
         case "i":
            return 1;
         case "ii":
            return 2;
         case "iii":
            return 3;
         default:
            try {
               return Integer.parseInt(s);
            } catch (NumberFormatException numberformatexception) {
               return 0;
            }
      }
   }

   private void updateHighlight(int count, float value, boolean flag2, int count2) {
      if (this.currentType != count) {
         this.currentType = count;
         this.inside = false;
         this.blend = 0.0F;
         int b0 = (int)Math.round(255 * options.number(keys[count] + ".opacity", 85 / 255.0, 0, 1));
         this.fillColor = withAlpha(b0, count2);
         short short1 = 255;
         this.lineColor = withAlpha(short1, count2);
      }

      boolean flagx = options.flag("highlight", true) && flag2;
      int i = options.flag("highlight", true) ? options.integer("hitColor", -16711800) : count2;
      if (flagx != this.inside) {
         this.blend = 0.0F;
         this.inside = flagx;
      }

      int l1 = flagx ? i : count2;
      int b1 = (int)Math.round(255 * options.number(keys[count] + ".opacity", 85 / 255.0, 0, 1));
      int l = l1;
      int j = withAlpha(b1, l);
      l1 = flagx ? i : count2;
      short short2 = 255;
      int i1 = l1;
      int k = withAlpha(short2, i1);
      this.blend = Math.min(this.blend + value / 0.5F, 1.0F);
      float f = this.blend;
      int j1 = this.fillColor;
      this.fillColor = blendColor(f, j, j1);
      float f1 = this.blend;
      int k1 = this.lineColor;
      this.lineColor = blendColor(f1, k, k1);
   }

   private void render(AABB box2, float value, Player playerEntity) {
      AABB box = box2.contract(0.01, 0.01, 0.01);
      int l = color(5);
      boolean flagx = this.playerInBox(playerEntity, box2);
      int i = l;
      byte b0 = 5;
      this.updateHighlight(b0, value, flagx, i);
      int k = this.fillColor;
      int j = this.lineColor;
      this.drawBox(j, k, box);
   }

   static AABB horizontalWall(boolean flag, float value, BlockPos blockPos) {
      double d0 = flag ? -3.0 : -2.0;
      double d1 = flag ? 4.0 : 3.0;
      double d2 = flag ? 6.0 : 4.0;
      if (value >= 315.0F || value < 45.0F) {
         return new AABB(blockPos.getX() + d0, blockPos.getY() - 1, blockPos.getZ() + 2.0, blockPos.getX() + d1, blockPos.getY() + d2, blockPos.getZ() + 4.0);
      } else if (value < 135.0F) {
         return new AABB(blockPos.getX() - 3.0, blockPos.getY() - 1, blockPos.getZ() + d0, blockPos.getX() - 1.0, blockPos.getY() + d2, blockPos.getZ() + d1);
      } else {
         return value < 225.0F
            ? new AABB(blockPos.getX() + d0, blockPos.getY() - 1, blockPos.getZ() - 3.0, blockPos.getX() + d1, blockPos.getY() + d2, blockPos.getZ() - 1.0)
            : new AABB(blockPos.getX() + 2.0, blockPos.getY() - 1, blockPos.getZ() + d0, blockPos.getX() + 4.0, blockPos.getY() + d2, blockPos.getZ() + d1);
      }
   }

   static AABB overheadWall(BlockPos blockPos, boolean flag) {
      double d0 = flag ? -3.0 : -2.0;
      double d1 = flag ? 4.0 : 3.0;
      double d2 = 3.0;
      double d3 = flag ? 7.0 : 5.0;
      return new AABB(blockPos.getX() + d0, blockPos.getY() + d2, blockPos.getZ() + d0, blockPos.getX() + d1, blockPos.getY() + d3, blockPos.getZ() + d1);
   }

   static List<BlockPos> diagonalWall(BlockPos blockPos, boolean flag, int count) {
      byte b0;
      byte b1;
      boolean flagx;
      switch (count) {
         case 45:
            b0 = -3;
            b1 = 2;
            flagx = false;
            break;
         case 135:
            b0 = -3;
            b1 = -2;
            flagx = true;
            break;
         case 225:
            b0 = 2;
            b1 = -2;
            flagx = false;
            break;
         default:
            b0 = 2;
            b1 = 2;
            flagx = true;
      }

      BlockPos blockpos = blockPos.offset(b0, -1, b1);
      int i = flag ? -3 : -2;
      int j = flag ? 3 : 2;
      int k = flag ? 7 : 5;
      ArrayList<BlockPos> arraylist = new ArrayList<>((j - i + 1) * k * 2);

      for (int l = i; l <= j; l++) {
         int i1 = flagx ? -l : l;

         for (int j1 = 0; j1 < k; j1++) {
            arraylist.add(blockpos.offset(l, j1, i1));
            arraylist.add(blockpos.offset(l + 1, j1, i1));
         }
      }

      return arraylist;
   }

   static AABB lowerWall(boolean flag, BlockPos blockPos) {
      double d0 = flag ? -3.0 : -2.0;
      double d1 = flag ? 4.0 : 3.0;
      double d2 = -3.0;
      return new AABB(blockPos.getX() + d0, blockPos.getY() + d2, blockPos.getZ() + d0, blockPos.getX() + d1, blockPos.getY() + 1, blockPos.getZ() + d1);
   }

}
