package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.Items;
import java.util.LinkedHashMap;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

/** Auction display only. Slot stacks and lore are never mutated by tooltip decoration. */
public final class AuctionHelper {
   private Slot slot;
   private Slot slot2;
   private boolean dirty;
   private ContainerScreen genericContainerScreen;
   private final Map<Integer, Integer> map = new HashMap<>();
   private int slotHash;
   private int ticksSinceRefresh;

   private static final AuctionHelper helper = new AuctionHelper();
   private static final ItemModuleValues options = new ItemModuleValues("auctionHelper", "dash-auction-helper.properties", helper::reset);
   private static boolean registered;

   private AuctionHelper() {}

   static boolean isEnabled() { return options.enabled(); }
   static void toggle() { options.set("enabled", !isEnabled()); }
   static void disable() {
      if (isEnabled() && !SaveMode.isPaused()) options.set("enabled", false);
      helper.reset();
   }
   static void capture(Properties profile) { options.capture(profile); }
   static boolean apply(Properties profile) { return options.apply(profile); }

   private static final FilterMenuSetting filtryBroni = new FilterMenuSetting("armor", EnchantmentNames.getList2(), 7, 8);
   private static final FilterMenuSetting filtryMecha = new FilterMenuSetting("sword", EnchantmentNames.getList(), 7, 8);

   static void register() {
      if (registered) return;
      registered = true;
      options.load();
      options.fallback("blink", true);
      options.fallback("cheapest", -11796661);
      options.fallback("bestValue", -11830273);
      options.fallback("durability", 0);
      for (String key : List.of("unitPrice", "health", "strength", "pickaxe", "mace")) options.fallback(key, false);
      for (var filter : List.of(filtryBroni, filtryMecha)) {
         options.fallback(filter.prefix, false);
         options.fallback(filter.prefix + ".required", filter.required);
         options.fallback(filter.prefix + ".excluded", filter.excluded);
      }
      ClientTickEvents.END_CLIENT_TICK.register(client -> {
         if (options.active() && client.player != null && client.level != null) helper.update8();
         else if (helper.genericContainerScreen != null) helper.reset();
      });
      ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
         if (screen instanceof ContainerScreen) {
            ScreenEvents.afterRender(screen).register((current, gui, x, y, partial) -> {
               if (options.active() && client.player != null && client.level != null && current == client.screen)
                  helper.draw(gui);
            });
            ScreenEvents.remove(screen).register(closed -> {
               if (helper.genericContainerScreen == closed) helper.reset();
            });
         }
      });
      ItemTooltipCallback.EVENT.register((stack, context, flags, lines) -> {
         if (options.active() && options.flag("unitPrice", false) && stack.getCount() > 1
            && Minecraft.getInstance().screen instanceof ContainerScreen container && helper.isContainerScreen(container)) {
            addItemStack(lines, stack.getCount());
         }
      });
   }

   public static void slotsChanged(int containerId) {
      if (options.active() && Minecraft.getInstance().screen instanceof ContainerScreen screen
            && screen.getMenu().containerId == containerId && helper.isContainerScreen(screen)) helper.dirty = true;
   }

   static void controls(List<DashModuleSettings.Control> out) {
      out.add(DashModuleSettings.choice("auctionHelper.blink", text("Підсвічування", "Подсветка", "Highlight"), "",
          () -> options.flag("blink", true) ? 1 : 0, index -> options.set("blink", index == 1),
          List.of(text("Статичне", "Статик", "Static"), text("Блимання", "Мигать", "Blink"))));
      out.add(options.toggle("unitPrice", text("Ціна за одиницю", "Цена за 1 предмет", "Unit price"), "", false));
      out.add(options.toggle("health", text("Зцілення II та регенерація", "Исцеление II и регенерация", "Healing II + regeneration"), "", false));
      out.add(options.toggle("strength", text("Сила III та швидкість III", "Сила III и скорость III", "Strength III + speed III"), "", false));
      out.add(options.toggle("pickaxe", text("Кирка з Бульдозером", "Кирка с Бульдозером", "Bulldozer pickaxe"), "Efficiency V+", false));
      out.add(options.toggle("mace", text("Булава із чарами", "Булава с чарами", "Enchanted mace"), "Sharpness VII + Breach III", false));
      out.add(options.color("cheapest", text("Найдешевший лот", "Дешёвый предмет", "Cheapest lot"), "", -11796661));
      out.add(options.color("bestValue", text("Найкраща ціна за одиницю", "Выгодный предмет", "Best unit price"), "", -11830273));
      out.add(DashModuleSettings.slider("auctionHelper.durability", text("Мін. міцність, %", "Мин. прочность, %", "Min. durability, %"),
          "", () -> options.integer("durability", 0), n -> options.set("durability", n.intValue()), 0, 100, 1));
      filtryBroni.controls(out, text("Броня", "Броня", "Armor"));
      filtryMecha.controls(out, text("Меч", "Меч", "Sword"));
   }

   private record FilterMenuSetting(String prefix, List<String> labels, int required, int excluded) {
      boolean enabled() { return options.flag(prefix, false); }

      void controls(List<DashModuleSettings.Control> out, String name) {
         out.add(options.toggle(prefix, name, text("Фільтри чарів", "Фильтры чар", "Enchantment filters"), false));
         if (enabled()) {
            out.add(options.selection(prefix + ".required", name + " · " + text("Обов'язкові", "Обязательные", "Required"), "", labels, required));
            out.add(options.selection(prefix + ".excluded", name + " · " + text("Заборонені", "Исключённые", "Excluded"), "", labels, excluded));
         }
      }

      List<String> selected(boolean positive) {
         int mask = options.integer(prefix + (positive ? ".required" : ".excluded"), positive ? required : excluded);
         ArrayList<String> selected = new ArrayList<>();
         for (int i = 0; i < labels.size(); i++) if ((mask & 1 << i) != 0) selected.add(labels.get(i));
         return selected;
      }
   }

   // Called on the generated tooltip so a hover cannot change the auction's actual slot data.
   static void addItemStack(List<Component> lines, int count) {
      if (count <= 1) return;
      for (Component line : lines) if (line.getString().contains("за 1 шт")) return;
      int price = PriceParser.fromTooltip(lines);
      if (price <= 0) return;
      Component label = Component.literal("§a$ §fЦена за 1 шт: §a$" + PriceParser.getStringByLong(price / count));
      for (int i = 1; i < lines.size(); ++i) {
         String line = lines.get(i).getString().toLowerCase(Locale.ROOT);
         if (PriceParser.isString(line)) { lines.add(i + 1, label); return; }
      }
      lines.add(label);
   }

   private static boolean isItemStack(ItemStack itemStack) {
      if (itemStack.getItem() != Items.POTION) {
         return false;
      } else {
         PotionContents potioncontentscomponent = (PotionContents)itemStack.get(DataComponents.POTION_CONTENTS);
         if (potioncontentscomponent == null) {
            return false;
         } else {
            boolean flagx = false;
            boolean flag1 = false;
            if (potioncontentscomponent.potion().isPresent()) {
               for (MobEffectInstance statuseffectinstance : potioncontentscomponent.potion().get().value().getEffects()) {
                  if (statuseffectinstance.getEffect() == MobEffects.STRENGTH && statuseffectinstance.getAmplifier() >= 2) {
                     flagx = true;
                  }

                  if (statuseffectinstance.getEffect() == MobEffects.SPEED && statuseffectinstance.getAmplifier() >= 2) {
                     flag1 = true;
                  }
               }
            }

            for (MobEffectInstance statuseffectinstance1 : potioncontentscomponent.customEffects()) {
               if (statuseffectinstance1.getEffect() == MobEffects.STRENGTH && statuseffectinstance1.getAmplifier() >= 2) {
                  flagx = true;
               }

               if (statuseffectinstance1.getEffect() == MobEffects.SPEED && statuseffectinstance1.getAmplifier() >= 2) {
                  flag1 = true;
               }
            }

            return flagx && flag1;
         }
      }
   }

   private boolean isItem(Item item2) {
      return item2 == Items.NETHERITE_HELMET
         || item2 == Items.DIAMOND_HELMET
         || item2 == Items.NETHERITE_CHESTPLATE
         || item2 == Items.DIAMOND_CHESTPLATE
         || item2 == Items.NETHERITE_LEGGINGS
         || item2 == Items.DIAMOND_LEGGINGS
         || item2 == Items.NETHERITE_BOOTS
         || item2 == Items.DIAMOND_BOOTS
         || item2 == Items.IRON_HELMET
         || item2 == Items.IRON_CHESTPLATE
         || item2 == Items.IRON_LEGGINGS
         || item2 == Items.IRON_BOOTS;
   }

   private boolean isItemStack2(ItemStack itemStack) {
      if (!isItemStack3(itemStack)) {
         return false;
      } else if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         Registry<Enchantment> registry = Minecraft.getInstance().level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
         ResourceKey<Enchantment> registrykey = Enchantments.EFFICIENCY;
         return this.getIntByItemStackRegistryResourceKey(itemStack, registry, registrykey) >= 5;
      }
   }

   private boolean isItem2(Item item2) {
      return item2 == Items.NETHERITE_SWORD
         || item2 == Items.DIAMOND_SWORD
         || item2 == Items.IRON_SWORD
         || item2 == Items.GOLDEN_SWORD
         || item2 == Items.STONE_SWORD
         || item2 == Items.WOODEN_SWORD;
   }

   private static boolean isItemStack3(ItemStack itemStack) {
      ItemLore lorecomponent = (ItemLore)itemStack.get(DataComponents.LORE);
      if (lorecomponent == null) {
         return false;
      } else {
         for (Component text : lorecomponent.lines()) {
            if (text != null) {
               String s = ChatFormatting.stripFormatting(text.getString());
               if (s != null && s.toLowerCase().contains("бульдозер")) {
                  return true;
               }
            }
         }

         return false;
      }
   }

   private static boolean isItemStack4(ItemStack itemStack) {
      Item item = itemStack.getItem();
      return item == Items.GRAY_DYE || item == Items.LIGHT_GRAY_DYE || item == Items.BARRIER || item == Items.STRUCTURE_VOID;
   }

   private static boolean isItemStack5(ItemStack itemStack) {
      if (itemStack.getItem() != Items.POTION) {
         return false;
      } else {
         PotionContents potioncontentscomponent = (PotionContents)itemStack.get(DataComponents.POTION_CONTENTS);
         if (potioncontentscomponent == null) {
            return false;
         } else {
            boolean flagx = false;
            boolean flag1 = false;
            if (potioncontentscomponent.potion().isPresent()) {
               for (MobEffectInstance statuseffectinstance : potioncontentscomponent.potion().get().value().getEffects()) {
                  if (statuseffectinstance.getEffect() == MobEffects.INSTANT_HEALTH && statuseffectinstance.getAmplifier() >= 1) {
                     flagx = true;
                  }

                  if (statuseffectinstance.getEffect() == MobEffects.REGENERATION) {
                     flag1 = true;
                  }
               }
            }

            for (MobEffectInstance statuseffectinstance1 : potioncontentscomponent.customEffects()) {
               if (statuseffectinstance1.getEffect() == MobEffects.INSTANT_HEALTH && statuseffectinstance1.getAmplifier() >= 1) {
                  flagx = true;
               }

               if (statuseffectinstance1.getEffect() == MobEffects.REGENERATION) {
                  flag1 = true;
               }
            }

            return flagx && flag1;
         }
      }
   }

   private int getIntByItemStackRegistryResourceKey(ItemStack itemStack, Registry<Enchantment> registry2, ResourceKey<Enchantment> registryKey) {
      Holder<Enchantment> registryentry = registry2.get(registryKey).orElse(null);
      return registryentry == null ? 0 : EnchantmentHelper.getItemEnchantmentLevel(registryentry, itemStack);
   }

   private int getIntByEnchantmentNames(EnchantmentNames enchantmentNames) {
      return Math.max(1, enchantmentNames.getValue());
   }

   private boolean isResourceKeyItemStackRegistry(ResourceKey<Enchantment> registryKey, ItemStack itemStack, Registry<Enchantment> registry2) {
      Holder<Enchantment> registryentry = registry2.get(registryKey).orElse(null);
      if (registryentry == null) {
         return false;
      } else {
         try {
            return ((Enchantment)registryentry.value()).isSupportedItem(itemStack);
         } catch (RuntimeException throwable) {
            return true;
         }
      }
   }

   private boolean isFilterMenuSettingItemStack(FilterMenuSetting filterMenuSetting, ItemStack itemStack) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         Registry<Enchantment> registry = Minecraft.getInstance().level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);

         for (String s : filterMenuSetting.selected(true)) {
            EnchantmentNames enchantmentnames = EnchantmentNames.getEnchantmentNamesByString(s);
            if (enchantmentnames != null) {
               ResourceKey<Enchantment> registrykey = enchantmentnames.getResourceKey();
               if (this.isResourceKeyItemStackRegistry(registrykey, itemStack, registry)) {
                  ResourceKey<Enchantment> registrykey1 = enchantmentnames.getResourceKey();
                  if (this.getIntByItemStackRegistryResourceKey(itemStack, registry, registrykey1) < this.getIntByEnchantmentNames(enchantmentnames)) {
                     return false;
                  }
               }
            }
         }

         for (String s1 : filterMenuSetting.selected(false)) {
            EnchantmentNames enchantmentnames1 = EnchantmentNames.getEnchantmentNamesByString(s1);
            if (enchantmentnames1 != null) {
               ResourceKey<Enchantment> registrykey2 = enchantmentnames1.getResourceKey();
               if (this.isResourceKeyItemStackRegistry(registrykey2, itemStack, registry)) {
                  ResourceKey<Enchantment> registrykey3 = enchantmentnames1.getResourceKey();
                  if (this.getIntByItemStackRegistryResourceKey(itemStack, registry, registrykey3) >= this.getIntByEnchantmentNames(enchantmentnames1)) {
                     return false;
                  }
               }
            }
         }

         return true;
      }
   }

   private void reset() {
      this.slot = null;
      this.slot2 = null;
      this.dirty = false;
      this.genericContainerScreen = null;
      this.map.clear();
      this.slotHash = 0;
      this.ticksSinceRefresh = 0;
   }

   private boolean isContainerScreen(ContainerScreen genericContainerScreen) {
      String[] astring = new String[]{"аукцион", "auction", "маркет", "поиск", ":"};
      return PriceParser.isStringArrayContainerScreen(astring, genericContainerScreen);
   }

   private int[] getIntArrayByContainerScreen(ContainerScreen genericContainerScreen) {
      int i = genericContainerScreen.getMenu().getRowCount();
      int j = i * 18 + 17 + 96;
      return new int[]{(genericContainerScreen.width - 176) / 2, (genericContainerScreen.height - j) / 2};
   }

   private void onSlotIntGuiGraphicsIntInt(Slot slot2, int count, GuiGraphics drawContext, int count2, int count3) {
      int i = count2 + slot2.x;
      int j = count3 + slot2.y;
      drawContext.fill(i, j, i + 16, j + 16, count);
   }

   private int getIntByInt(int count) {
      float f = (float)Math.abs(Math.sin(System.currentTimeMillis() / 3.0 * Math.PI / 180.0));
      int i = (int)((count >> 24 & 0xFF) * f);
      return i << 24 | count & 16777215;
   }

   private boolean isBooleanBooleanItemStack(boolean flag, boolean flag2, ItemStack itemStack) {
      int i = Math.clamp(options.integer("durability", 0), 0, 100);
      if (i > 0 && itemStack.getMaxDamage() > 0 && getIntByItemStack(itemStack) < i) {
         return false;
      } else {
         if (flag && this.isItem(itemStack.getItem())) {
            FilterMenuSetting filtermenusetting = filtryBroni;
            if (!this.isFilterMenuSettingItemStack(filtermenusetting, itemStack)) {
               return false;
            }
         }

         if (flag2 && this.isItem2(itemStack.getItem())) {
            FilterMenuSetting filtermenusetting1 = filtryMecha;
            if (!this.isFilterMenuSettingItemStack(filtermenusetting1, itemStack)) {
               return false;
            }
         }

         if (options.flag("health", false) && isItemStackHolder(itemStack, MobEffects.INSTANT_HEALTH) && !isItemStack5(itemStack)) {
            return false;
         } else if (options.flag("strength", false) && isItemStackHolder(itemStack, MobEffects.STRENGTH) && !isItemStack(itemStack)) {
            return false;
         } else {
            return options.flag("pickaxe", false) && isItem3(itemStack.getItem()) && !this.isItemStack2(itemStack)
               ? false
               : !options.flag("mace", false) || itemStack.getItem() != Items.MACE || this.isItemStack6(itemStack);
         }
      }
   }

   private void setContainerScreen(ContainerScreen genericContainerScreen) {
      if (Minecraft.getInstance().player == null) {
         this.reset();
      } else {
         List<Slot> defaultedlist = genericContainerScreen.getMenu().slots;
         this.map.clear();

         for (Slot slotx : defaultedlist) {
            if (this.isSlot(slotx)) {
               this.map.put(slotx.index, PriceParser.getIntByItemStack(slotx.getItem()));
            }
         }

         this.setList(defaultedlist);
         this.dirty = false;
      }
   }

   private void setList(List<Slot> list) {
      boolean flagx = filtryBroni.enabled();
      boolean flag1 = filtryMecha.enabled();
      Slot slotx = null;
      int i = Integer.MAX_VALUE;
      Slot slot1 = null;
      double d0 = Double.MAX_VALUE;

      for (Slot slot2x : list) {
         if (this.isSlot(slot2x)) {
            int j = this.map.getOrDefault(slot2x.index, -1);
            if (j >= 0) {
               ItemStack itemstack = slot2x.getItem();
               if (this.isBooleanBooleanItemStack(flagx, flag1, itemstack)) {
                  if (j < i) {
                     i = j;
                     slotx = slot2x;
                  }

                  int k = slot2x.getItem().getCount();
                  double d1 = k > 0 ? (double)j / k : j;
                  if (d1 < d0) {
                     d0 = d1;
                     slot1 = slot2x;
                  }
               }
            }
         }
      }

      this.slot = slotx;
      this.slot2 = slot1;
   }

   private static boolean isItem3(Item item2) {
      return item2 == Items.NETHERITE_PICKAXE
         || item2 == Items.DIAMOND_PICKAXE
         || item2 == Items.IRON_PICKAXE
         || item2 == Items.GOLDEN_PICKAXE
         || item2 == Items.STONE_PICKAXE
         || item2 == Items.WOODEN_PICKAXE;
   }

   private boolean isItemStack6(ItemStack itemStack) {
      if (Minecraft.getInstance().level == null) {
         return false;
      } else {
         Registry<Enchantment> registry = Minecraft.getInstance().level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
         ResourceKey<Enchantment> registrykey = Enchantments.SHARPNESS;
         if (this.getIntByItemStackRegistryResourceKey(itemStack, registry, registrykey) >= 7) {
            ResourceKey<Enchantment> registrykey1 = Enchantments.BREACH;
            if (this.getIntByItemStackRegistryResourceKey(itemStack, registry, registrykey1) >= 3) {
               return true;
            }
         }

         return false;
      }
   }

   private boolean isSlot(Slot slot2) {
      ItemStack itemstack = slot2.getItem();
      if (itemstack.isEmpty()) {
         return false;
      } else {
         return slot2.container == Minecraft.getInstance().player.getInventory() ? false : !isItemStack4(itemstack);
      }
   }

   private static int getIntByItemStack(ItemStack itemStack) {
      int i = itemStack.getMaxDamage();
      if (i <= 0) {
         return 100;
      } else {
         int j = i - itemStack.getDamageValue();
         return j <= 0 ? 0 : (int)Math.floor(j * 100.0 / i);
      }
   }

   private int getIntByList(List<Slot> list) {
      int i = 0;

      for (Slot slotx : list) {
         ItemStack itemstack = slotx.getItem();
         if (!itemstack.isEmpty() && slotx.container != Minecraft.getInstance().player.getInventory()) {
            i = i * 31 + itemstack.getItem().hashCode();
            i = i * 31 + itemstack.getCount();
            i = i * 31 + itemstack.getComponents().hashCode();
         }
      }

      return i;
   }

   private static boolean isItemStackHolder(ItemStack itemStack, Holder<MobEffect> registryEntry) {
      if (itemStack.getItem() != Items.POTION) {
         return false;
      } else {
         PotionContents potioncontentscomponent = (PotionContents)itemStack.get(DataComponents.POTION_CONTENTS);
         if (potioncontentscomponent == null) {
            return false;
         } else {
            if (potioncontentscomponent.potion().isPresent()) {
               for (MobEffectInstance statuseffectinstance : potioncontentscomponent.potion().get().value().getEffects()) {
                  if (statuseffectinstance.getEffect() == registryEntry) {
                     return true;
                  }
               }
            }

            for (MobEffectInstance statuseffectinstance1 : potioncontentscomponent.customEffects()) {
               if (statuseffectinstance1.getEffect() == registryEntry) {
                  return true;
               }
            }

            return false;
         }
      }
   }

   private void draw(GuiGraphics graphics) {
      if (Minecraft.getInstance().screen instanceof ContainerScreen genericcontainerscreen && this.isContainerScreen(genericcontainerscreen)) {
         if (this.genericContainerScreen != genericcontainerscreen) {
            this.genericContainerScreen = genericcontainerscreen;
            this.dirty = true;
         }

         if (this.dirty) {
            this.setContainerScreen(genericcontainerscreen);
         }

         if (this.slot != null && !this.isSlot(this.slot)) {
            this.slot = null;
         }

         if (this.slot2 != null && !this.isSlot(this.slot2)) {
            this.slot2 = null;
         }

         if (this.slot != null || this.slot2 != null) {
            int[] aint = this.getIntArrayByContainerScreen(genericcontainerscreen);
            boolean flagx = options.flag("blink", true);
            if (this.slot != null) {
               int i = options.integer("cheapest", -11796661);
               GuiGraphics drawcontext3 = graphics;
               int k2 = aint[0];
               int l2 = aint[1];
               int l = flagx ? this.getIntByInt(i) : i;
               Slot slotx = this.slot;
               int k = l2;
               int j = k2;
               GuiGraphics drawcontext = drawcontext3;
               this.onSlotIntGuiGraphicsIntInt(slotx, l, drawcontext, j, k);
            }

            if (this.slot2 != null && this.slot2 != this.slot) {
               int l1 = options.integer("bestValue", -11830273);
               GuiGraphics drawcontext2 = graphics;
               int i2 = aint[0];
               int j2 = aint[1];
               int k1 = flagx ? this.getIntByInt(l1) : l1;
               Slot slot1 = this.slot2;
               int j1 = j2;
               int i1 = i2;
               GuiGraphics drawcontext1 = drawcontext2;
               this.onSlotIntGuiGraphicsIntInt(slot1, k1, drawcontext1, i1, j1);
            }
         }

      } else {
         this.reset();
      }
   }

   public void update8() {
      if (Minecraft.getInstance().screen instanceof ContainerScreen genericcontainerscreen && this.isContainerScreen(genericcontainerscreen)) {
         if (++this.ticksSinceRefresh >= 20) {
            this.ticksSinceRefresh = 0;
            this.dirty = true;
         }

         int i = this.getIntByList(genericcontainerscreen.getMenu().slots);
         if (i != this.slotHash) {
            this.slotHash = i;
            this.dirty = true;
         }

         if (this.dirty) {
            this.setContainerScreen(genericcontainerscreen);
         }
      } else {
         this.reset();
      }
   }

   static final class PriceParser {
      private static final Pattern pattern = Pattern.compile("(\\d{1,3}(?:[\\s ,._]\\d{3})+|\\d+)");

      private PriceParser() {
      }

      private static long getLongByString(String text2) {
         long i = 0L;

         for (int j = 0; j < text2.length(); j++) {
            char c0 = text2.charAt(j);
            if (c0 >= '0' && c0 <= '9') {
               i = i * 10L + (c0 - '0');
            }
         }

         return i;
      }

      public static String getStringByLong(long time) {
         StringBuilder stringbuilder = new StringBuilder();
         String s = String.valueOf(time);
         int i = 0;

         for (int j = s.length() - 1; j >= 0; j--) {
            if (i > 0 && i % 3 == 0) {
               stringbuilder.insert(0, '.');
            }

            stringbuilder.insert(0, s.charAt(j));
            i++;
         }

         return stringbuilder.toString();
      }

      public static boolean isStringArrayContainerScreen(String[] textArray, ContainerScreen genericContainerScreen) {
         if (genericContainerScreen != null && genericContainerScreen.getTitle() != null) {
            String s = ChatFormatting.stripFormatting(genericContainerScreen.getTitle().getString());
            if (s == null) {
               return false;
            } else {
               String s1 = s.toLowerCase(Locale.ROOT);

               for (String s2 : textArray) {
                  if (s1.contains(s2)) {
                     return true;
                  }
               }

               return false;
            }
         } else {
            return false;
         }
      }

      public static int getIntByString(String text2) {
         if (text2 != null && !text2.isEmpty()) {
            int i = -1;
            Matcher matcher = pattern.matcher(text2);

            while (matcher.find()) {
               long j = getLongByString(matcher.group(1));
               if (j > 0L && j <= 2147483647L) {
                  i = (int)j;
               }
            }

            return i;
         } else {
            return -1;
         }
      }

      public static boolean isString(String text2) {
         return !text2.contains("цена") && !text2.contains("price") && !text2.contains("стоимость") && !text2.contains("cost") && !text2.contains("¤")
            ? text2.matches(".*\\$\\s*[\\d\\s ,._]+.*")
            : true;
      }

      public static int getIntByItemStack(ItemStack itemStack) {
         try {
            return fromTooltip(itemStack.getTooltipLines(Item.TooltipContext.EMPTY, Minecraft.getInstance().player, TooltipFlag.NORMAL));
         } catch (RuntimeException malformedTooltip) {
            return -1;
         }
      }

      static int fromTooltip(List<Component> list) {
            if (list != null && !list.isEmpty()) {
               for (int i = list.size() - 1; i >= 1; i--) {
                  Component text = (Component)list.get(i);
                  if (text != null) {
                     String s = ChatFormatting.stripFormatting(text.getString());
                     if (s != null && !s.isEmpty()) {
                        String s1 = s.toLowerCase(Locale.ROOT);
                        if (!s1.contains("за 1 шт") && isString(s1)) {
                           int j = getIntByString(s);
                           if (j > 0) {
                              return j;
                           }
                        }
                     }
                  }
               }

               return -1;
            } else {
               return -1;
            }
      }
   }

   private static final class EnchantmentNames {
      private static final String[] stringArray = new String[]{"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
      private static final Map<String, EnchantmentNames> map = new LinkedHashMap<>();
      private final ResourceKey<Enchantment> registryKey;
      private final int value;
      private final String text;
      private final String text2;
      private static final List<EnchantmentNames> list = new ArrayList<>();
      private static final List<EnchantmentNames> list2 = new ArrayList<>();

      private EnchantmentNames(ResourceKey<Enchantment> registryKey2, int count, String text3) {
         this.registryKey = registryKey2;
         this.value = count;
         this.text = count > 0 ? text3 + " " + stringArray[Math.min(count, stringArray.length - 1)] : text3;
         this.text2 = registryKey2.identifier() + "@" + count;
      }

      static {
         String s = "Защита";
         byte b0 = 5;
         ResourceKey<Enchantment> registrykey = Enchantments.PROTECTION;
         List<EnchantmentNames> listx = list;
         onIntResourceKeyStringList(b0, registrykey, s, listx);
         String s1 = "Прочность";
         byte b1 = 5;
         ResourceKey<Enchantment> registrykey1 = Enchantments.UNBREAKING;
         List<EnchantmentNames> list1 = list;
         onIntResourceKeyStringList(b1, registrykey1, s1, list1);
         String s2 = "Починка";
         byte b2 = 0;
         ResourceKey<Enchantment> registrykey2 = Enchantments.MENDING;
         List<EnchantmentNames> list2x = list;
         onIntResourceKeyStringList(b2, registrykey2, s2, list2x);
         String s3 = "Шипы";
         byte b3 = 0;
         ResourceKey<Enchantment> registrykey3 = Enchantments.THORNS;
         List<EnchantmentNames> list3 = list;
         onIntResourceKeyStringList(b3, registrykey3, s3, list3);
         String s4 = "Невесомость";
         byte b4 = 4;
         ResourceKey<Enchantment> registrykey4 = Enchantments.FEATHER_FALLING;
         List<EnchantmentNames> list4 = list;
         onIntResourceKeyStringList(b4, registrykey4, s4, list4);
         String s5 = "Подводная ходьба";
         byte b5 = 3;
         ResourceKey<Enchantment> registrykey5 = Enchantments.DEPTH_STRIDER;
         List<EnchantmentNames> list5 = list;
         onIntResourceKeyStringList(b5, registrykey5, s5, list5);
         String s6 = "Острота";
         byte b6 = 7;
         ResourceKey<Enchantment> registrykey6 = Enchantments.SHARPNESS;
         List<EnchantmentNames> list6 = list2;
         onIntResourceKeyStringList(b6, registrykey6, s6, list6);
         String s7 = "Прочность";
         byte b7 = 5;
         ResourceKey<Enchantment> registrykey7 = Enchantments.UNBREAKING;
         List<EnchantmentNames> list7 = list2;
         onIntResourceKeyStringList(b7, registrykey7, s7, list7);
         String s8 = "Заговор огня";
         byte b8 = 2;
         ResourceKey<Enchantment> registrykey8 = Enchantments.FIRE_ASPECT;
         List<EnchantmentNames> list8 = list2;
         onIntResourceKeyStringList(b8, registrykey8, s8, list8);
         String s9 = "Отдача";
         byte b9 = 2;
         ResourceKey<Enchantment> registrykey9 = Enchantments.KNOCKBACK;
         List<EnchantmentNames> list9 = list2;
         onIntResourceKeyStringList(b9, registrykey9, s9, list9);
         String s10 = "Добыча";
         byte b10 = 3;
         ResourceKey<Enchantment> registrykey10 = Enchantments.LOOTING;
         List<EnchantmentNames> list10 = list2;
         onIntResourceKeyStringList(b10, registrykey10, s10, list10);
         String s11 = "Починка";
         byte b11 = 0;
         ResourceKey<Enchantment> registrykey11 = Enchantments.MENDING;
         List<EnchantmentNames> list11 = list2;
         onIntResourceKeyStringList(b11, registrykey11, s11, list11);
      }

      public String getComponent2() {
         return this.text2;
      }

      public static List<String> getList() {
         return getListByList(list2);
      }

      public int getValue() {
         return this.value;
      }

      public String getComponent() {
         return this.text;
      }

      private static void onIntResourceKeyStringList(int count, ResourceKey<Enchantment> registryKey, String text2, List<EnchantmentNames> list) {
         EnchantmentNames enchantmentnames = new EnchantmentNames(registryKey, count, text2);
         map.put(enchantmentnames.text, enchantmentnames);
         list.add(enchantmentnames);
      }

      public static EnchantmentNames getEnchantmentNamesByString(String text) {
         return map.get(text);
      }

      private static List<String> getListByList(List<EnchantmentNames> list) {
         ArrayList<String> arraylist = new ArrayList<>(list.size());

         for (EnchantmentNames enchantmentnames : list) {
            arraylist.add(enchantmentnames.text);
         }

         return arraylist;
      }

      public static List<String> getList2() {
         return getListByList(list);
      }

      public ResourceKey<Enchantment> getResourceKey() {
         return this.registryKey;
      }
   }
}
