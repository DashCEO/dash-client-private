package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;
import com.dash.client.DashClient;
import com.google.common.net.HostAndPort;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Local observation of entity use, throws, status and the paired trap/wall sound cues. */
public final class ItemTracker {
   private static final ItemStack itemStack = new ItemStack(Items.CROSSBOW);
   private static final ItemStack itemStack2 = getItemStack();
   private static final ItemStack itemStack3 = new ItemStack(TrackedItem.NETHERITE_SCRAP.item);
   private static final ItemStack itemStack4 = itemStack3;
   private static final ItemStack itemStack5 = itemStack3;
   private static final ItemStack itemStack6 = new ItemStack(TrackedItem.DRIED_KELP.item);
   private final Map<Integer, DroppedItemEntry> flyingPotions;
   private final Map<UUID, ItemCount> itemUse;
   private final Map<UUID, ItemStack> heldTotems;
   private final Map<UUID, ItemStack> heldPotions;
   private final Set<UUID> chargedPlayers;
   private final Set<UUID> nearby;
   private final Set<Integer> livePotions;
   private final Set<Integer> seenPearls;
   private final Map<UUID, ItemUseRecord> recentUse;
   final List<ItemTrackEntry> timers;
   private final Map<ItemTrackEntry, Float> timerScales;
   private long time;
   private final Set<MobEffect> recentEffects;
   private Vec3 vec3d;
   private long time2;
   private Vec3 vec3d2;
   private long time3;


   private record Notice(ItemStack icon, String message, long until) {}
   private final ArrayDeque<Notice> notices = new ArrayDeque<>();
   private ClientLevel level;
   private boolean holyWorld;

   private static final ItemTracker tracker = new ItemTracker();
   private static final ItemModuleValues options = new ItemModuleValues("itemTracker", "dash-item-tracker.properties", tracker::reset);
   private static boolean registered;

   ItemTracker() {
      this.flyingPotions = new HashMap<>();
      this.itemUse = new HashMap<>();
      this.heldTotems = new HashMap<>();
      this.heldPotions = new HashMap<>();
      this.chargedPlayers = new HashSet<>();
      this.nearby = new HashSet<>();
      this.livePotions = new HashSet<>();
      this.seenPearls = new HashSet<>();
      this.recentUse = new HashMap<>();
      this.timers = new ArrayList<>();
      this.timerScales = new HashMap<>();
      this.time = System.currentTimeMillis();
      this.recentEffects = ConcurrentHashMap.newKeySet();
      this.vec3d = null;
      this.time2 = 0L;
      this.vec3d2 = null;
      this.time3 = 0L;
   }

   static boolean isEnabled() { return options.enabled(); }
   static void toggle() { options.set("enabled", !isEnabled()); }
   static void disable() {
      if (isEnabled() && !SaveMode.isPaused()) options.set("enabled", false);
      tracker.reset();
   }
   static void capture(Properties profile) { options.capture(profile); }
   static boolean apply(Properties profile) { return options.apply(profile); }

   static void register() {
      if (registered) return;
      registered = true;
      options.load();
      for (String key : List.of("potions", "pearls", "use", "totems", "cooldowns", "timers", "friends")) options.fallback(key, true);
      options.fallback("self", false);
      options.fallback("radius", 50);
      options.fallback("scale", .3);
      ClientTickEvents.END_CLIENT_TICK.register(tracker::tick);
      HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR, DashClient.id("item_tracker"), tracker::drawHud);
      AttackEntityCallback.EVENT.register((player, world, hand, target, hit) -> {
         if (world.isClientSide() && player == Minecraft.getInstance().player && !player.isSpectator()
            && tracker.active() && options.flag("cooldowns", true) && target instanceof Player other
            && other != player && other.isAlive()) {
            if (!other.getUUID().equals(CooldownTracker.getUUID())) tracker.recentEffects.clear();
            CooldownTracker.removePlayer(other);
         }
         return InteractionResult.PASS;
      });
   }

   static void controls(List<DashModuleSettings.Control> out) {
      out.add(DashModuleSettings.slider("itemTracker.radius", text("Радіус", "Радиус", "Radius"),
          text("Дальність відстеження", "Дистанция отслеживания", "Tracking range"),
          () -> options.number("radius", 50, 10, 100), v -> options.set("radius", v), 10, 100, 1));
      out.add(options.toggle("potions", text("Кидки зіль", "Метание зелий", "Thrown potions"), "", true));
      out.add(options.toggle("pearls", text("Кидки перлин", "Бросок перлов", "Ender pearl throws"), "", true));
      out.add(options.toggle("use", text("Використання предметів", "Использование", "Item use"), "", true));
      out.add(options.toggle("totems", text("Втрата тотемів", "Потеря тотемов", "Totem pops"), "", true));
      out.add(options.toggle("cooldowns", text("Перезарядка суперника", "Кулдауны противников", "Target cooldowns"),
          text("Остання ціль", "Последняя цель", "Last target"), true));
      out.add(options.toggle("timers", text("Таймери пастки та пласта", "Таймеры трапки/пласта", "Trap and wall timers"), "", true));
      if (options.flag("timers", true))
         out.add(DashModuleSettings.slider("itemTracker.scale", text("Масштаб таймера", "Масштаб плашки", "Timer scale"), "",
            () -> options.number("scale", .3, .1, 1), v -> options.set("scale", v), .1, 1, .1));
      out.add(options.toggle("self", text("Враховувати себе", "Себя тоже", "Include self"), "", false));
      out.add(options.toggle("friends", text("Ігнорувати друзів", "Игнорировать друзей", "Ignore friends"), "", true));
   }

   private static boolean notInGame() {
      Minecraft client = Minecraft.getInstance();
      return client.level == null || client.player == null;
   }

   private boolean active() {
      if (!options.active() || notInGame()) {
         if (level != null) reset();
         return false;
      }
      Minecraft client = Minecraft.getInstance();
      if (client.level != level) {
         reset();
         level = client.level;
         var server = client.getCurrentServer();
         if (server != null && server.ip != null) {
            try {
               String host = HostAndPort.fromString(server.ip.strip()).getHost().toLowerCase(Locale.ROOT);
               holyWorld = host.equals("holyworld.ru") || host.endsWith(".holyworld.ru") ||
                           host.equals("holyworld.me") || host.endsWith(".holyworld.me");
            } catch (IllegalArgumentException malformedAddress) { holyWorld = false; }
         }
      }
      return true;
   }

   private void notifyUse(ItemStack icon, String message) {
      if (notices.size() == 5) notices.removeFirst();
      notices.addLast(new Notice(icon.copy(), message, System.currentTimeMillis() + 3500));
   }

   private double rangeSquared() {
      double distance = options.number("radius", 50, 10, 100);
      return distance * distance;
   }

   public static void observe(Packet<?> packet) {
      if (!registered || !tracker.active()) return;
      if (packet instanceof ClientboundEntityEventPacket status && status.getEventId() == 35) tracker.totem(status);
      else if (packet instanceof ClientboundSoundPacket sound && options.flag("timers", true)) tracker.sound(sound);
      else if (packet instanceof ClientboundAnimatePacket event) tracker.swing(event);
      else if (options.flag("cooldowns", true)) {
         if (packet instanceof ClientboundUpdateMobEffectPacket added) tracker.effect(added);
         if (packet instanceof ClientboundRemoveMobEffectPacket removed && removed.entityId() == Minecraft.getInstance().player.getId())
            tracker.recentEffects.remove(removed.effect().value());
      }
   }

   private void trackCrossbows(double value) {
      LocalPlayer clientplayerentity = Minecraft.getInstance().player;
      this.nearby.clear();

      for (Player playerentity : Minecraft.getInstance().level.players()) {
         if (!(clientplayerentity.distanceToSqr(playerentity) > value)) {
            UUID uuid = playerentity.getUUID();
            this.nearby.add(uuid);
            boolean flag = isPlayer(playerentity);
            boolean flag1 = this.chargedPlayers.contains(uuid);
            if (flag && !flag1) {
               this.chargedPlayers.add(uuid);
            } else if (!flag && flag1) {
               this.chargedPlayers.remove(uuid);
               if (isPlayer2(playerentity) && this.isLivingEntity(playerentity)) {
                  notifyUse(itemStack, getStringByLivingEntity(playerentity) + " выстрелил из арбалета");
               }
            }
         }
      }

      this.chargedPlayers.retainAll(this.nearby);
   }

   private boolean isLivingEntity(LivingEntity livingEntity) {
      return !options.flag("self", false) && livingEntity == Minecraft.getInstance().player ? false : !options.flag("friends", true) || !Friends.isFriendPlayer(livingEntity);
   }

   private static void onItemStack(ItemStack itemStack) {
      Item item = itemStack.getItem();
      if (item == Items.ENCHANTED_GOLDEN_APPLE) {
         CooldownTracker.onCooldownItem(CooldownItem.ENCHANTED_GOLDEN_APPLE);
      } else if (item == Items.GOLDEN_APPLE) {
         CooldownTracker.onCooldownItem(CooldownItem.GOLDEN_APPLE);
      } else if (item == Items.CHORUS_FRUIT) {
         CooldownTracker.onCooldownItem(CooldownItem.CHORUS_FRUIT);
      } else if (item == Items.POTION) {
         PotionContents potioncontentscomponent = (PotionContents)itemStack.get(DataComponents.POTION_CONTENTS);
         if (potioncontentscomponent != null) {
            for (MobEffectInstance statuseffectinstance : potioncontentscomponent.getAllEffects()) {
               MobEffect statuseffect = (MobEffect)statuseffectinstance.getEffect().value();
               if (statuseffect == MobEffects.INSTANT_HEALTH.value()) {
                  CooldownTracker.onCooldownItem(CooldownItem.HEALING_POTION);
               } else if (statuseffect == MobEffects.NAUSEA.value()) {
                  CooldownTracker.onCooldownItem(CooldownItem.NAUSEA);
               }
            }
         }
      }
   }

   private static ItemStack getItemStackByLivingEntity(LivingEntity livingEntity) {
      return getItemStackByLivingEntityPredicate(livingEntity, ItemTracker::isItemStack4);
   }

   private static boolean isTrackedItem(TrackedItem trackedItem) {
      return trackedItem.text2 != null || trackedItem.text3 != null || trackedItem.value != -1 || trackedItem.value2 != -1;
   }

   private static boolean isPlayer(Player playerEntity) {
      return !getItemStackByLivingEntityPredicate(playerEntity, ItemTracker::isItemStack3).isEmpty();
   }

   private void trackPearls(double value) {
      LocalPlayer clientplayerentity = Minecraft.getInstance().player;
      HashSet<Integer> hashset = new HashSet<>();

      for (Entity entity : Minecraft.getInstance().level.entitiesForRendering()) {
         if (entity instanceof ThrownEnderpearl enderpearlentity) {
            int i = enderpearlentity.getId();
            hashset.add(i);
            if (!this.seenPearls.contains(i)) {
               this.seenPearls.add(i);
               if (!(clientplayerentity.distanceToSqr(enderpearlentity) > value)
                  && enderpearlentity.getOwner() instanceof LivingEntity livingentity
                  && this.isLivingEntity(livingentity)) {
                  notifyUse(new ItemStack(Items.ENDER_PEARL), getStringByLivingEntity(livingentity) + " бросил перл");
               }
            }
         }
      }

      this.seenPearls.retainAll(hashset);
   }

   private static String getStringByItemStack(ItemStack itemStack) {
      TrackedItem trackeditem = TrackedItem.getTrackedItemByItemStack(itemStack);
      return trackeditem != null ? trackeditem.text : "тотем";
   }

   private static boolean isItemStack(ItemStack itemStack) {
      return itemStack.getItem() == Items.TOTEM_OF_UNDYING;
   }

   private void tick(Minecraft client) {
      if (active()) {
         long now = System.currentTimeMillis();
         while (!notices.isEmpty() && notices.getFirst().until <= now) notices.removeFirst();
         timers.removeIf(timer -> expired(now, timer));
         timerScales.keySet().retainAll(timers);
         recentUse.entrySet().removeIf(entry -> now - entry.getValue().time() >= 1000L);
         if (client.player.tickCount % 20 == 0) CooldownTracker.prune();
         double d0 = rangeSquared();
         if (options.flag("potions", true)) {
            this.rememberPotions(d0);
            this.trackPotions(d0);
         }

         if (options.flag("pearls", true)) {
            this.trackPearls(d0);
         }

         if (options.flag("use", true) || options.flag("cooldowns", true)) {
            this.trackUse(d0);
         }

         if (options.flag("use", true)) {
            this.trackCrossbows(d0);
         }

         if (options.flag("totems", true)) {
            this.rememberTotems(d0);
         }
      }
   }

   private static boolean isItemStack2(ItemStack itemStack) {
      return itemStack.getItem() instanceof CrossbowItem;
   }

   private void rememberPotions(double value) {
      Map<UUID, ItemStack> map1 = this.heldPotions;
      Function<LivingEntity, ItemStack> function = ItemTracker::getItemStackByLivingEntity;
      Map<UUID, ItemStack> mapx = map1;
      this.rememberHeld(function, value, mapx);
   }

   private static boolean isPlayer2(Player playerEntity) {
      return !getItemStackByLivingEntityPredicate(playerEntity, ItemTracker::isItemStack2).isEmpty();
   }

   private static boolean isLivingEntity2(LivingEntity livingEntity) {
      return livingEntity instanceof Player;
   }

   private void rememberTotems(double value) {
      Map<UUID, ItemStack> map1 = this.heldTotems;
      Function<LivingEntity, ItemStack> function = ItemTracker::getItemStackByLivingEntity2;
      Map<UUID, ItemStack> mapx = map1;
      this.rememberHeld(function, value, mapx);
   }

   private static boolean isItemStack3(ItemStack itemStack) {
      return itemStack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(itemStack);
   }

   private void trackUse(double value3) {
      LocalPlayer clientplayerentity = Minecraft.getInstance().player;
      this.nearby.clear();
      boolean flag = options.flag("use", true);
      UUID uuid = options.flag("cooldowns", true) ? CooldownTracker.getUUID() : null;

      for (Player playerentity : Minecraft.getInstance().level.players()) {
         UUID uuid1 = playerentity.getUUID();
         boolean flag1 = uuid1.equals(uuid);
         if (flag1 || !(clientplayerentity.distanceToSqr(playerentity) > value3)) {
            this.nearby.add(uuid1);
            boolean flag2 = playerentity.isUsingItem();
            ItemStack itemstack = flag2 ? playerentity.getUseItem() : ItemStack.EMPTY;
            ItemCount itemcount = this.itemUse.get(uuid1);
            if (flag2 && !itemstack.isEmpty()) {
               int i = playerentity.getTicksUsingItem();
               if (itemcount != null && itemcount.item == itemstack.getItem()) {
                  itemcount.value2 = i;
               } else {
                  this.itemUse.put(uuid1, new ItemCount(itemstack.copy(), itemstack.getUseDuration(playerentity), i));
                  if (flag1) {
                     onItemStack2(itemstack);
                  }
               }
            } else if (itemcount != null) {
               if (itemcount.value2 + 2 >= itemcount.value) {
                  if (flag && this.isLivingEntity(playerentity)) {
                     ItemStack itemstack1 = itemcount.itemStack;
                     this.notifyCompletion(itemstack1, playerentity);
                  }

                  if (flag1) {
                     onItemStack(itemcount.itemStack);
                  }
               }

               this.itemUse.remove(uuid1);
            }
         }
      }

      this.itemUse.keySet().retainAll(this.nearby);
   }

   private static boolean expired(long time3, ItemTrackEntry itemTrackEntry) {
      return time3 - itemTrackEntry.time > itemTrackEntry.time2;
   }

   private void notifyCompletion(ItemStack itemStack, Player playerEntity) {
      if (!itemStack.isEmpty()) {
         String s = itemStack.getHoverName().getString();
         TrackedItem trackeditem = getTrackedItemByItemStack(itemStack);
         String s1 = getStringByItemStackTrackedItem(itemStack, trackeditem);
         if (s1 != null) {
            String s2 = trackeditem != null ? trackeditem.text : getStringByString(s);
            ItemStack itemstack = itemStack.getItem() instanceof CrossbowItem ? itemStack2 : itemStack;
            notifyUse(itemstack, getStringByLivingEntity(playerEntity) + " " + s1 + " " + s2);
         }
      }
   }

   private static String getStringByItemStackTrackedItem(ItemStack itemStack, TrackedItem trackedItem) {
      Item item = itemStack.getItem();
      if (item instanceof CrossbowItem) {
         return "натянул";
      } else if (item == Items.POTION || item == Items.SPLASH_POTION || item == Items.LINGERING_POTION) {
         return "выпил";
      } else if (item == Items.MILK_BUCKET) {
         return "выпил";
      } else if (item == Items.GOLDEN_APPLE || item == Items.ENCHANTED_GOLDEN_APPLE) {
         return "съел";
      } else if (item == Items.CHORUS_FRUIT) {
         return "съел";
      } else if (item == Items.GOLDEN_CARROT) {
         return "съел";
      } else {
         return trackedItem != null && trackedItem.item != Items.CROSSBOW ? "использовал" : null;
      }
   }

   private static String getStringByLivingEntity(LivingEntity livingEntity) {
      return NameProtect.mask(livingEntity.getName()).getString();
   }

   private void rememberHeld(Function<LivingEntity, ItemStack> function2, double value, Map<UUID, ItemStack> items) {
      LocalPlayer clientplayerentity = Minecraft.getInstance().player;
      this.nearby.clear();

      for (Entity entity : Minecraft.getInstance().level.entitiesForRendering()) {
         if (entity instanceof LivingEntity livingentity && !(clientplayerentity.distanceToSqr(entity) > value)) {
            UUID uuid = livingentity.getUUID();
            this.nearby.add(uuid);
            ItemStack itemstack = (ItemStack)function2.apply(livingentity);
            if (!itemstack.isEmpty()) {
               items.put(uuid, itemstack.copy());
            }
         }
      }

      items.keySet().retainAll(this.nearby);
   }

   private static ItemStack getItemStackByLivingEntityPredicate(LivingEntity livingEntity, Predicate<ItemStack> predicate) {
      ItemStack itemstack = livingEntity.getMainHandItem();
      if (predicate.test(itemstack)) {
         return itemstack;
      } else {
         ItemStack itemstack1 = livingEntity.getOffhandItem();
         return predicate.test(itemstack1) ? itemstack1 : ItemStack.EMPTY;
      }
   }

   private static boolean isItemStack4(ItemStack itemStack) {
      Item item = itemStack.getItem();
      return item == Items.SPLASH_POTION || item == Items.LINGERING_POTION;
   }

   public static TrackedItem getTrackedItemByItemStack(ItemStack itemStack) {
      if (itemStack != null && !itemStack.isEmpty()) {
         TrackedItem trackeditem = null;

         for (TrackedItem trackeditem1 : TrackedItem.values()) {
            if (isTrackedItem(trackeditem1)) {
               if (TrackedItem.isTrackedItemItemStack4(trackeditem1, itemStack)) {
                  return trackeditem1;
               }
            } else if (trackeditem == null && trackeditem1.item == itemStack.getItem()) {
               trackeditem = trackeditem1;
            }
         }

         return trackeditem;
      } else {
         return null;
      }
   }

   public static String getStringByString(String text) {
      return text == null ? "" : text.replaceAll("(?i)§[0-9a-fk-or]", "").replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim();
   }

   private static ItemStack getItemStackByLivingEntity2(LivingEntity livingEntity) {
      return getItemStackByLivingEntityPredicate(livingEntity, ItemTracker::isItemStack);
   }

   private void removeLivingEntity(LivingEntity livingEntity) {
      ItemStack itemstack = this.heldTotems.remove(livingEntity.getUUID());
      if (itemstack == null) {
         itemstack = new ItemStack(Items.TOTEM_OF_UNDYING);
      }

      notifyUse(itemstack, getStringByLivingEntity(livingEntity) + " потерял " + getStringByItemStack(itemstack));
   }

   private static ItemStack getItemStack() {
      ItemStack itemstack = new ItemStack(Items.CROSSBOW);
      itemstack.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.of(new ItemStack(Items.ARROW)));
      return itemstack;
   }

   private boolean isLivingEntity3(LivingEntity livingEntity) {
      UUID uuid = CooldownTracker.getUUID();
      return uuid != null && uuid.equals(livingEntity.getUUID());
   }

   private boolean isTrackedItemUUID(TrackedItem trackedItem, UUID uUID) {
      long i = System.currentTimeMillis();
      ItemUseRecord itemuserecord = this.recentUse.get(uUID);
      if (itemuserecord != null && itemuserecord.entry() == trackedItem && i - itemuserecord.time() < 1000L) {
         return false;
      } else {
         this.recentUse.put(uUID, new ItemUseRecord(trackedItem, i));
         return true;
      }
   }

   private void effect(ClientboundUpdateMobEffectPacket entityMobEffectS2CPacket) {
      if (!notInGame() && CooldownTracker.getUUID() != null) {
         if (entityMobEffectS2CPacket.getEntityId() == Minecraft.getInstance().player.getId()) {
            MobEffect statuseffect = (MobEffect)entityMobEffectS2CPacket.getEffect().value();
            int i = entityMobEffectS2CPacket.getEffectAmplifier();
            boolean flag = statuseffect == MobEffects.WITHER.value() && i == 1
               || statuseffect == MobEffects.SLOWNESS.value() && i == 4
               || statuseffect == MobEffects.MINING_FATIGUE.value() && i == 4;
            if (flag) {
               this.recentEffects.add(statuseffect);
               if (this.recentEffects.size() >= 3) {
                  CooldownTracker.onCooldownItem(CooldownItem.NAUSEA);
                  this.recentEffects.clear();
               }
            }
         }
      }
   }

   private void sound(ClientboundSoundPacket playSoundS2CPacket) {
      String s = playSoundS2CPacket.getSound().value().location().getPath();
      float f = playSoundS2CPacket.getPitch();
      float f1 = playSoundS2CPacket.getVolume();
      Vec3 vec3dx = new Vec3(playSoundS2CPacket.getX(), playSoundS2CPacket.getY(), playSoundS2CPacket.getZ());
      acceptSound(s, f, f1, vec3dx, System.currentTimeMillis());
   }

   void acceptSound(String s, float f, float f1, Vec3 vec3dx, long i) {
      if (s.equals("block.piston.extend")) {
         float f3 = 0.7F;
         float f2 = 0.5F;
         if (matchesSound(f3, f, f1, f2)) {
            long k = ItemRadius.dragonSkin() ? 30000L : 15000L;
            String s4 = TrackedItem.NETHERITE_SCRAP.text;
            if (!this.suppressExpiredCue(vec3dx, i, s4)) {
               this.timers.add(new ItemTrackEntry(vec3dx, i, k, itemStack3, s4));
            }

            return;
         }
      }

      if (s.equals("block.anvil.place")) {
         float f5 = 0.7F;
         float f4 = 1.1F;
         if (matchesSound(f5, f, f1, f4)) {
            long j = this.isVec3(vec3dx) ? 20000L : 60000L;
            String s1 = TrackedItem.DRIED_KELP.text;
            if (!this.suppressExpiredCue(vec3dx, i, s1)) {
               this.timers.add(new ItemTrackEntry(vec3dx, i, j, itemStack6, s1));
            }

            return;
         }
      }

      if (s.equals("entity.evoker_fangs.attack")) {
         this.vec3d = vec3dx;
         this.time2 = i;
      } else if (s.equals("ui.toast.challenge_complete") && this.vec3d != null && i - this.time2 <= 500L && this.vec3d.distanceToSqr(vec3dx) < 0.5) {
         Vec3 vec3d1 = this.vec3d;
         String s2 = "Драконка";
         if (!this.suppressExpiredCue(vec3d1, i, s2)) {
            this.timers.add(new ItemTrackEntry(this.vec3d, i, 30000L, itemStack4, "Драконка"));
         }

         this.vec3d = null;
         this.time2 = 0L;
      } else if (s.equals("entity.wither.break_block")) {
         this.vec3d2 = vec3dx;
         this.time3 = i;
      } else {
         if (s.equals("entity.ender_dragon.hurt") && this.vec3d2 != null && i - this.time3 <= 500L && this.vec3d2.distanceToSqr(vec3dx) < 0.5) {
            Vec3 vec3d2x = this.vec3d2;
            String s3 = "Неизбежка";
            if (!this.suppressExpiredCue(vec3d2x, i, s3)) {
               this.timers.add(new ItemTrackEntry(this.vec3d2, i, 15000L, itemStack5, "Неизбежка"));
            }

            this.vec3d2 = null;
            this.time3 = 0L;
         }
      }
   }

   private boolean suppressExpiredCue(Vec3 vec3d2, long time3, String text2) {
      for (ItemTrackEntry itemtrackentry : this.timers) {
         if (itemtrackentry.text.equals(text2)) {
            long i = itemtrackentry.time2 - (time3 - itemtrackentry.time);
            if (i <= 3000L) {
               double d0 = itemtrackentry.vec3d.distanceToSqr(vec3d2);
               if (!(d0 < 0.0625) && d0 <= 25.0) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   void reset() {
      this.flyingPotions.clear();
      this.itemUse.clear();
      this.heldTotems.clear();
      this.heldPotions.clear();
      this.chargedPlayers.clear();
      this.nearby.clear();
      this.livePotions.clear();
      this.notices.clear();
      this.level = null;
      this.holyWorld = false;
      this.recentUse.clear();
      this.timers.clear();
      this.timerScales.clear();
      this.seenPearls.clear();
      this.recentEffects.clear();
      CooldownTracker.update();
      this.vec3d = null;
      this.time2 = 0L;
      this.vec3d2 = null;
      this.time3 = 0L;
   }

   private void totem(ClientboundEntityEventPacket entityStatusS2CPacket) {
      if (!notInGame()) {
         if (entityStatusS2CPacket.getEntity(Minecraft.getInstance().level) instanceof LivingEntity livingentity) {
            if (options.flag("cooldowns", true) && this.isLivingEntity3(livingentity)) {
               CooldownTracker.onCooldownItem(CooldownItem.TOTEM);
            }

            if (options.flag("totems", true) && this.isLivingEntity(livingentity)) {
               this.removeLivingEntity(livingentity);
            }
         }
      }
   }

   private void swing(ClientboundAnimatePacket entityAnimationS2CPacket) {
      int i = entityAnimationS2CPacket.getAction();
      if (i == 0 || i == 3) {
         if (!notInGame()) {
            if (Minecraft.getInstance().level.getEntity(entityAnimationS2CPacket.getId()) instanceof Player playerentity) {
               ItemStack itemstack = i == 0 ? playerentity.getMainHandItem() : playerentity.getOffhandItem();
               TrackedItem trackeditem = getTrackedItemByItemStack(itemstack);
               if (trackeditem != null && isTrackedItem2(trackeditem)) {
                  if (options.flag("cooldowns", true) && this.isLivingEntity3(playerentity)) {
                     onItemStack2(itemstack);
                  }

                  if (options.flag("use", true) && this.isLivingEntity(playerentity)) {
                     double d0 = rangeSquared();
                     if (!(Minecraft.getInstance().player.distanceToSqr(playerentity) > d0)) {
                        UUID uuid = playerentity.getUUID();
                        if (this.isTrackedItemUUID(trackeditem, uuid)) {
                           notifyUse(itemstack, getStringByLivingEntity(playerentity) + " использовал " + trackeditem.text);
                        }
                     }
                  }
               }
            }
         }
      }
   }

   private static boolean isTrackedItem2(TrackedItem trackedItem) {
      return switch (trackedItem.serverFlag) {
         case NONE -> false;
         case ANY -> true;
         case FT -> !tracker.holyWorld;
         case HW -> tracker.holyWorld;
      };
   }

   private static String remainingText(double value) {
      return value < 10.0 ? String.format(Locale.ROOT, "%.1fc", value) : (int)value + "c";
   }

   private void trackPotions(double value) {
      LocalPlayer clientplayerentity = Minecraft.getInstance().player;
      this.livePotions.clear();

      for (Entity entity : Minecraft.getInstance().level.entitiesForRendering()) {
         if (entity instanceof AbstractThrownPotion potionentity) {
            int i = entity.getId();
            DroppedItemEntry droppeditementry = this.flyingPotions.get(i);
            if (droppeditementry == null) {
               if (clientplayerentity.distanceToSqr(entity) > value) {
                  continue;
               }

               this.flyingPotions.put(i, new DroppedItemEntry(this.getItemStackByAbstractThrownPotion(potionentity).copy(), entity.position()));
            } else {
               droppeditementry.vec3d = entity.position();
            }

            this.livePotions.add(i);
         }
      }

      Iterator<Entry<Integer,DroppedItemEntry>> iterator = this.flyingPotions.entrySet().iterator();

      while (iterator.hasNext()) {
         Entry<Integer,DroppedItemEntry> entry = iterator.next();
         if (!this.livePotions.contains(entry.getKey())) {
            iterator.remove();
            this.onDroppedItemEntry((DroppedItemEntry)entry.getValue());
         }
      }
   }

   private ItemStack getItemStackByAbstractThrownPotion(AbstractThrownPotion potionEntity) {
      Entity entity = potionEntity.getOwner();
      if (entity != null) {
         ItemStack itemstack = this.heldPotions.get(entity.getUUID());
         if (itemstack != null && !itemstack.isEmpty()) {
            return itemstack;
         }
      }

      return potionEntity.getItem();
   }

   private void onDroppedItemEntry(DroppedItemEntry droppedItemEntry) {
      Vec3 vec3dx = droppedItemEntry.vec3d;
      AABB box = new AABB(vec3dx.x - 4.0, vec3dx.y - 2.0, vec3dx.z - 4.0, vec3dx.x + 4.0, vec3dx.y + 2.0, vec3dx.z + 4.0);
      String s = getStringByItemStack2(droppedItemEntry.itemStack);

      for (LivingEntity livingentity : Minecraft.getInstance().level.getEntitiesOfClass(LivingEntity.class, box, ItemTracker::isLivingEntity2)) {
         double d0 = livingentity.getX() - vec3dx.x;
         double d1 = livingentity.getZ() - vec3dx.z;
         if (!(Math.sqrt(d0 * d0 + d1 * d1) > 4.0) && this.isLivingEntity(livingentity)) {
            notifyUse(droppedItemEntry.itemStack, getStringByLivingEntity(livingentity) + " получил " + s);
         }
      }
   }

   private static String getStringByItemStack2(ItemStack itemStack) {
      PotionContents potioncontentscomponent = (PotionContents)itemStack.get(DataComponents.POTION_CONTENTS);
      if (potioncontentscomponent != null && potioncontentscomponent.customColor().isPresent()) {
         TrackedItem trackeditem = TrackedItem.getTrackedItemByInt2((Integer)potioncontentscomponent.customColor().get());
         if (trackeditem != null) {
            return trackeditem.text;
         }
      }

      String s = getStringByString(itemStack.getHoverName().getString());
      TrackedItem trackeditem1 = getTrackedItemByItemStack(itemStack);
      if (trackeditem1 != null) {
         return trackeditem1.text;
      } else {
         return s.isEmpty() ? "зелье" : s;
      }
   }

   private static void onItemStack2(ItemStack itemStack) {
      Item item = itemStack.getItem();
      if (item == TrackedItem.ENDER_EYE.item) {
         CooldownTracker.onCooldownItem(CooldownItem.NAUSEA);
      } else if (item == TrackedItem.DRIED_KELP.item) {
         CooldownTracker.onCooldownItem(CooldownItem.DRIED_KELP);
      } else if (item == TrackedItem.NETHERITE_SCRAP.item) {
         CooldownTracker.onCooldownItem(CooldownItem.NETHERITE_SCRAP);
      }
   }

   private boolean isVec3(Vec3 vec3d) {
      if (notInGame()) {
         return false;
      } else {
         Player playerentity = null;
         double d0 = 64.0;

         for (Player playerentity1 : Minecraft.getInstance().level.players()) {
            if (isPlayer3(playerentity1)) {
               double d1 = playerentity1.position().distanceToSqr(vec3d);
               if (d1 < d0) {
                  d0 = d1;
                  playerentity = playerentity1;
               }
            }
         }

         return playerentity == null ? false : Math.abs(playerentity.getXRot()) < 45.0F;
      }
   }

   private static boolean isPlayer3(Player playerEntity) {
      return playerEntity.getMainHandItem().getItem() == TrackedItem.DRIED_KELP.item || playerEntity.getOffhandItem().getItem() == TrackedItem.DRIED_KELP.item;
   }

   static boolean matchesSound(float value, float value2, float value3, float value4) {
      return Math.abs(value2 - value4) < 0.01F && Math.abs(value3 - value) < 0.01F;
   }


   private void drawHud(GuiGraphics graphics, DeltaTracker ticks) {
      Minecraft client = Minecraft.getInstance();
      if (!options.active() || client.options.hideGui || client.level != level || notInGame()) return;
      var camera = client.gameRenderer.getMainCamera();
      if (!camera.isInitialized()) return;
      long now = System.currentTimeMillis();
      float elapsed = Math.clamp((now - time) / 1000F, 0F, .1F);
      time = now;
      var up = camera.upVector();
      for (ItemTrackEntry entry : timers) {
         long remaining = entry.time2 - (now - entry.time);
         if (remaining <= 0) continue;
         Vec3 anchor = entry.vec3d.add(0, 1, 0);
         Vec3 projected = DashWaypoints.projectAnchor(client, camera, anchor);
         if (projected == null) continue;
         double distance = entry.vec3d.distanceTo(camera.position());
         float target = (float)Math.clamp(distance * .0025F, .02F, .1F) * (float)options.number("scale", .3, .1, 1);
         float previous = timerScales.getOrDefault(entry, target);
         float smooth = previous + (target - previous) * Math.min(1, elapsed * 10);
         timerScales.put(entry, smooth);
         Vec3 elevated = client.gameRenderer.projectPointToScreen(anchor.add(up.x(), up.y(), up.z()));
         float scale = (float)Math.abs((elevated.y - projected.y) * graphics.guiHeight() * .5) * smooth;
         if (!Float.isFinite(scale) || scale <= 0) continue;
         float x = (float)((1 + projected.x) * graphics.guiWidth() * .5);
         float y = (float)((1 - projected.y) * graphics.guiHeight() * .5);
         drawLabel(graphics, client, x, y, scale, entry.itemStack, entry.text + " " + remainingText(remaining / 1000.0));
      }

      int row = graphics.guiHeight() / 2;
      for (Notice notice : notices) {
         if (notice.until <= now) continue;
         String label = client.font.plainSubstrByWidth(notice.message, Math.max(24, graphics.guiWidth() / 2 - 20));
         float width = 42 + client.font.width(label) * 14F / 9F;
         drawLabel(graphics, client, graphics.guiWidth() - 6 - width * .32F, row, .64F, notice.icon, label);
         row += 19;
      }
      if (options.flag("cooldowns", true) && CooldownTracker.getUUID() != null) {
         row = graphics.guiHeight() / 2;
         for (CooldownItem item : CooldownTracker.getCooldownItemArray()) {
            long remaining = CooldownTracker.getLongByCooldownItem(item);
            if (remaining <= 0) continue;
            String label = CooldownTracker.getText() + " · " + item.text + " " + remainingText(remaining / 1000.0);
            float width = 42 + client.font.width(label) * 14F / 9F;
            drawLabel(graphics, client, 6 + width * .32F, row, .64F, item.itemStack, label);
            row += 19;
         }
      }
   }

   private static void drawLabel(GuiGraphics graphics, Minecraft client, float x, float y, float scale, ItemStack icon, String text) {
      var font = DashTypography.font(client.font);
      int width = (int)Math.ceil(font.width(text) * 14F / 9F + 42);
      int left = -width / 2;
      graphics.pose().pushMatrix();
      try {
         graphics.pose().translate(x, y).scale(scale);
         DashShape.fill(graphics, left, -13, left + width, 13, 8, DashAppearance.panel(DashAppearance.background()));
         graphics.renderItem(icon, left + 10, -8);
         graphics.pose().translate(left + 32F, -7F).scale(14F / 9F);
         graphics.drawString(font, text, 0, 0, 0xffffffff, false);
      } finally {
         graphics.pose().popMatrix();
      }
   }

   private static final class CooldownTracker {
      private static final long time = 1000L;
      private static final CooldownItem[] cooldownItemArray = CooldownItem.values();
      private static final Map<UUID, Map<CooldownItem, Long>> map = new ConcurrentHashMap<>();
      private static final Map<CooldownItem, Long> map2 = new ConcurrentHashMap<>();
      private static UUID uUID;
      private static String text;

      private CooldownTracker() {
      }

      public static String getText() {
         return text;
      }

      public static void update() {
         map2.clear();
         map.clear();
         uUID = null;
         text = null;
      }

      private static void onMap(Map<?, Long> map) {
         long i = System.currentTimeMillis();
         map.entrySet().removeIf(var2 -> (Long)var2.getValue() <= i);
      }

      public static UUID getUUID() {
         return uUID;
      }

      public static void removePlayer(Player playerEntity) {
         if (playerEntity != null) {
            UUID uuid = playerEntity.getUUID();
            if (!uuid.equals(uUID)) {
               UUID uuid1 = uUID;
               if (uuid1 != null) {
                  var concurrenthashmap = new ConcurrentHashMap<>(map2);
                  onMap(concurrenthashmap);
                  if (concurrenthashmap.isEmpty()) {
                     map.remove(uuid1);
                  } else {
                     map.put(uuid1, concurrenthashmap);
                  }
               }

               uUID = uuid;
               text = NameProtect.mask(playerEntity.getName()).getString();
               map2.clear();
               var mapx = map.remove(uuid);
               if (mapx != null) {
                  onMap(mapx);
                  map2.putAll(mapx);
               }
            }
         }
      }

      public static void onCooldownItem(CooldownItem cooldownItem) {
         if (uUID != null) {
            long i = System.currentTimeMillis() + cooldownItem.time;
            Long olong = map2.get(cooldownItem);
            if (olong == null || Math.abs(olong - i) >= 1000L) {
               map2.put(cooldownItem, i);
            }
         }
      }

      public static long getLongByCooldownItem(CooldownItem cooldownItem) {
         Long olong = map2.get(cooldownItem);
         if (olong == null) {
            return 0L;
         } else {
            long i = olong - System.currentTimeMillis();
            if (i > 0L) {
               return i;
            } else {
               map2.remove(cooldownItem);
               return 0L;
            }
         }
      }

      public static CooldownItem[] getCooldownItemArray() {
         return cooldownItemArray;
      }
      static void prune() {
         onMap(map2);
         map.values().removeIf(items -> {
            onMap(items);
            return items.isEmpty();
         });
      }
   }

   private enum CooldownItem {
      ENCHANTED_GOLDEN_APPLE("Чарка", 150, Items.ENCHANTED_GOLDEN_APPLE),
      NAUSEA("Дезка", 60, Items.ENDER_EYE),
      TOTEM("Тотем", 60, Items.TOTEM_OF_UNDYING),
      GOLDEN_APPLE("Гэпл", 30, Items.GOLDEN_APPLE),
      DRIED_KELP("Пласт", 30, Items.DRIED_KELP),
      HEALING_POTION("Исцеление", 20, Items.POTION),
      CHORUS_FRUIT("Хорус", 20, Items.CHORUS_FRUIT),
      NETHERITE_SCRAP("Трапка", 10, Items.NETHERITE_SCRAP);

      public final String text;
      public final long time;
      public final ItemStack itemStack;
      private static final CooldownItem[] cooldownItemArray = getCooldownItemArray();

      private CooldownItem(String text2, int count, Item item2) {
         this.text = text2;
         this.time = count * 1000L;
         this.itemStack = new ItemStack(item2);
         if (item2 == Items.POTION) {
            this.itemStack.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.HEALING));
         }
      }

      private static CooldownItem[] getCooldownItemArray() {
         return new CooldownItem[]{ENCHANTED_GOLDEN_APPLE, NAUSEA, TOTEM, GOLDEN_APPLE, DRIED_KELP, HEALING_POTION, CHORUS_FRUIT, NETHERITE_SCRAP};
      }

      public static CooldownItem getCooldownItemByString(String text) {
         return Enum.valueOf(CooldownItem.class, text);
      }
   }

   private record ItemUseRecord(TrackedItem entry, long time) {
      public long getTime() {
         return this.time;
      }

      public TrackedItem getEntry() {
         return this.entry;
      }
   }

   private static final class ItemCount {
      public final ItemStack itemStack;
      public final Item item;
      public final int value;
      public int value2;

      public ItemCount(ItemStack itemStack2, int count, int count2) {
         this.itemStack = itemStack2;
         this.item = itemStack2.getItem();
         this.value = count;
         this.value2 = count2;
      }
   }

   static final class ItemTrackEntry {
      public final Vec3 vec3d;
      public final long time;
      public final long time2;
      public final ItemStack itemStack;
      public final String text;

      public ItemTrackEntry(Vec3 vec3d2, long time3, long time4, ItemStack itemStack2, String text2) {
         this.vec3d = vec3d2;
         this.time = time3;
         this.time2 = time4;
         this.itemStack = itemStack2;
         this.text = text2;
      }
   }

   private static final class DroppedItemEntry {
      public final ItemStack itemStack;
      public Vec3 vec3d;

      public DroppedItemEntry(ItemStack itemStack2, Vec3 vec3d2) {
         this.itemStack = itemStack2;
         this.vec3d = vec3d2;
      }
   }
}
