package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashDashboardScreen.Icon;
import com.dash.client.client.DashHudLayout.Widget;
import net.minecraft.client.gui.Gui;
import com.mojang.blaze3d.opengl.GlTexture;
import net.glintwein.ui.render.command.DrawTextureBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.StringDecomposer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

final class DashHud {
    static final int MUTED = HudCanvas.MUTED;
    static final int TARGET_WIDTH = 136;
    static final int TARGET_HEIGHT = 32;
    static final int PANEL_WIDTH = 112;
    static final int LIST_TOP = 25;
    private static final int WIDTH = 104;
    private static final int ROW_HEIGHT = 13;
    private static final String BRAND = "DashClient";
    private static final EquipmentSlot[] TARGET_ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final String[] KEY_TEXT = {"W","A","S","D"};
    private static final String[] ROMAN = {"", " II", " III", " IV", " V", " VI", " VII", " VIII", " IX", " X"};
    private static final int INVENTORY_W = 9 * 18 + 4;
    private static final int INVENTORY_H = 3 * 18 + 4;
    private static final String[] durability = new String[4];
    private static final int[] sampledDurability = {-1,-1,-1,-1};
    private static final String[] potionName = new String[7];
    private static final String[] potionTime = new String[7];
    private static final Identifier[] potionIcon = new Identifier[7];
    private static final int[] potionSeconds = new int[7];
    private static final int[] potionAmplifier = new int[7];
    private static int potionCount;
    private static String potionLocale;
    private static final String[] values = new String[4];
    private static final Icon[] symbols = {Icon.RENDER, Icon.MOVE, Icon.CLIENT, Icon.FULL};
    private static final String[] units = {"FPS","ms","TPS","CPS"};
    private static final int[] valueWidths = new int[4];
    private static final int[] unitWidths = new int[4];
    private static int sampledFps = -1, sampledPing = -1, sampledClicks = -1, totems, sampledHp = -1;
    private static String hpText = "", totemText = "0";
    private static String fpsText = "", pingText = "", clicksText = "";
    private static String sampledTps;
    private static int stripWidth, stripMask = -1;
    private static Font stripFont;
    private static boolean stripReady;
    private static long watermarkTime;
    private static float watermarkFade;
    private static ItemStack recent = ItemStack.EMPTY;
    private static int observedId = -1;
    private static long recentTime;

    private DashHud() {}

    static float scale(int width, int height) {
        // Keep the same visual proportions when the Minecraft GUI scale changes.
        // The user's HUD scale still multiplies the responsive base at every resolution.
        float base = Math.min(.9F, Math.min(width / 1068F, height / 588F));
        return Math.max(.05F, base * HudSettings.scale() / .75F);
    }

    static float stripScale(int width, int height) {
        return Math.min(scale(width,height) * .88F, width / 345F);
    }

    static float panelScale(int width, int height) {
        return Math.min(scale(width,height), width / 810F);
    }

    static int rowHeight() { return 11 + Math.min(5, DashAppearance.hudSpacing()); }
    static int listHeight(int rows) { return LIST_TOP + rowHeight() * Math.max(1, rows); }

    static void panel(GuiGraphics graphics, int x, int y, int right, int bottom) {
        DashShape.frame(graphics, x, y, right, bottom, 5,
                HudSettings.color(0x3daac1df), HudSettings.color(0xa917253c));
    }

    static int mutedColor() { return MUTED; }
    static int textColor() { return HudCanvas.WHITE; }
    static int valueColor(int color) {
        return color == MUTED ? MUTED : HudSettings.isObsidian() && color == HudSettings.secondary() ? textColor() : color;
    }

    static void drawBrand(GuiGraphics g, Font font, int x, int y) {
        var b = HudCanvas.begin(g, DashTypography.font(font), x, y, WIDTH, 18, 1);
        b.surface(x, y, WIDTH, 18);
        b.icon(Icon.DASH,x+6,y+4,b.accent());
        b.text(BRAND, x+20, y+5, HudCanvas.WHITE, true);
        b.flush();
    }

    static void clear() {
        recent = ItemStack.EMPTY;
        recentTime = 0;
        observedId = -1;
        potionCount = 0;
        stripMask = -1;
        watermarkFade = 0;
        watermarkTime = 0;
        java.util.Arrays.fill(clipSource, null);
        java.util.Arrays.fill(clipResult, null);
        TargetActivity.reset();
    }

    // Labels and texture IDs change at game-tick frequency or slower, never once per frame.
    static void sample(Minecraft mc) {
        var p = mc.player;
        if (p == null || mc.level == null || SaveMode.isPaused()) return;
        if (DashHudLayout.enabled(Widget.TOTEMS)) {
            int count = p.getInventory().countItem(net.minecraft.world.item.Items.TOTEM_OF_UNDYING);
            if (totems != count) totemText = Integer.toString(totems = count);
        }
        if (DashHudLayout.enabled(Widget.ARMOR)) {
            for (int i = 0; i < 4; i++) {
                ItemStack item = p.getItemBySlot(TARGET_ARMOR[i]);
                int left = item.isEmpty() ? -1 : !item.isDamageableItem() ? -2 : item.getMaxDamage() - item.getDamageValue();
                if (left != sampledDurability[i] || durability[i] == null) {
                    sampledDurability[i] = left;
                    durability[i] = left == -1 ? "–" : left == -2 ? "OK" : Integer.toString(left);
                }
            }
        }
        potionCount = 0;
        if (!DashHudLayout.enabled(Widget.POTIONS)) return;
        String locale = mc.getLanguageManager().getSelected();
        boolean languageChanged = !locale.equals(potionLocale);
        potionLocale = locale;
        for (var effect : p.getActiveEffects()) {
            if (NoRender.hides(effect.getEffect())) continue;
            int i = potionCount++;
            Identifier sprite = Gui.getMobEffectSprite(effect.getEffect());
            int amp = effect.getAmplifier();
            if (languageChanged || !sprite.equals(potionIcon[i]) || amp != potionAmplifier[i]) {
                potionIcon[i] = sprite;
                potionAmplifier[i] = amp;
                String suffix = amp >= 0 && amp < ROMAN.length ? ROMAN[amp] : " " + (amp + 1);
                potionName[i] = effect.getEffect().value().getDisplayName().getString() + suffix;
            }
            int time = effect.isInfiniteDuration() ? -1 : Math.max(0, effect.getDuration() / 20);
            if (time != potionSeconds[i] || potionTime[i] == null) {
                potionSeconds[i] = time;
                potionTime[i] = time < 0 ? "∞" : time / 60 + (time % 60 < 10 ? ":0" : ":") + time % 60;
            }
            if (potionCount == potionName.length) break;
        }
    }

    private static boolean inStrip(Widget w) {
        if (!DashHudLayout.enabled(Widget.WATERMARK) || DashHudLayout.detached(w) || !DashHudLayout.enabled(w)) return false;
        return switch (w) {
            case PING -> HudSettings.watermarkPing();
            case FPS -> HudSettings.watermarkFps();
            case SERVER_TPS, CPS -> true;
            default -> false;
        };
    }

    static void drawWatermark(GuiGraphics g, Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.options.hideGui || SaveMode.isPaused()) {
            if (watermarkTime != 0) clear();
            return;
        }
        long now = System.nanoTime();
        float dt = watermarkTime == 0 ? .016F : Math.min(.1F, (now - watermarkTime) * 1.0e-9F);
        watermarkTime = now;
        watermarkFade += ((DashHudLayout.enabled(Widget.WATERMARK) ? 1 : 0) - watermarkFade)
                * (1 - (float)Math.exp(-dt * 17));
        if (watermarkFade < .005F) return;
        Font font = DashTypography.font(mc.font);
        int fps = Math.max(0, mc.getFps());
        int ping = DashTelemetry.latency(mc);
        int clicks = DashHudLayout.cps();
        String tps = DashTelemetry.tps(mc);
        int mask = (inStrip(Widget.FPS) ? 1 : 0) | (inStrip(Widget.PING) ? 2 : 0)
                | (inStrip(Widget.SERVER_TPS) ? 4 : 0) | (inStrip(Widget.CPS) ? 8 : 0);
        if (stripMask != mask || stripFont != font || stripReady != DashRenderManager.ready()
                || sampledFps != fps || sampledPing != ping || sampledClicks != clicks || !tps.equals(sampledTps)) {
            stripFont = font;
            stripReady = DashRenderManager.ready();
            stripMask = mask;
            if (fps != sampledFps) fpsText = Integer.toString(sampledFps = fps);
            if (ping != sampledPing || pingText.isEmpty()) {
                sampledPing = ping;
                pingText = ping < 0 ? "–" : Integer.toString(ping);
            }
            if (clicks != sampledClicks) clicksText = Integer.toString(sampledClicks = clicks);
            sampledTps = tps;
            values[0] = fpsText; values[1] = pingText; values[2] = tps; values[3] = clicksText;
            stripWidth = 29 + DashUIRenderer.width(font, BRAND);
            for (int i = 0; i < values.length; i++) {
                if ((mask & (1 << i)) == 0) continue;
                valueWidths[i] = DashUIRenderer.width(font, values[i]);
                unitWidths[i] = DashUIRenderer.width(font, units[i]);
                stripWidth += 26 + valueWidths[i] + unitWidths[i];
            }
        }
        DashHudLayout.beginWatermark(g, stripWidth, 18, scale(g.guiWidth(), g.guiHeight()));
        try {
            var b = HudCanvas.begin(g, font, 0, 0, stripWidth, 18, watermarkFade);
            b.surface(0,0,stripWidth,18);
            b.icon(Icon.DASH,6,4,DashClientClient.isMultiplayerWorld(mc) ? HudCanvas.GREEN : b.accent());
            b.text(BRAND,19,5,HudCanvas.WHITE,true);
            int x = stripWidth - 7;
            for (int i = values.length - 1; i >= 0; i--) {
                if ((mask & (1 << i)) == 0) continue;
                x -= unitWidths[i];
                b.text(units[i], x, 5, MUTED);
                x -= valueWidths[i] + 2;
                b.text(values[i], x, 5, HudCanvas.WHITE, true);
                b.icon(symbols[i],x-12,4,b.accent());
                b.rect(x-18,5,1,8,0,0x458a9cb9,0);
                x -= 24;
            }
            b.flush();
        } finally { DashHudLayout.end(g); }
    }

    static void drawMetric(GuiGraphics g, Font vanilla, int x, int y, String label, String value, int tint) {
        Font font = DashTypography.font(vanilla);
        var b = HudCanvas.begin(g,font,x,y,WIDTH,ROW_HEIGHT,1);
        b.surface(x,y,WIDTH,ROW_HEIGHT);
        String compact = fit(font,value,61);
        int at = x + WIDTH - 6 - b.measure(compact);
        b.text(fit(font,label,at-x-10),x+6,y+3,MUTED);
        b.text(compact,at,y+3,valueColor(tint),true);
        b.flush();
    }

    static void drawKeys(GuiGraphics g, Minecraft mc, int x, int y) {
        var b = HudCanvas.begin(g,DashTypography.font(mc.font),x,y,WIDTH,ROW_HEIGHT,1);
        b.surface(x,y,WIDTH,ROW_HEIGHT);
        b.icon(Icon.MOVE,x+5,y+2,b.accent());
        for (int i=0; i<4; i++) {
            var key = switch (i) {
                case 0 -> mc.options.keyUp;
                case 1 -> mc.options.keyLeft;
                case 2 -> mc.options.keyDown;
                default -> mc.options.keyRight;
            };
            boolean down = key.isDown() || MirrorSession.held(key);
            int k = x+20+i*20;
            b.rect(k,y+1,18,11,3,down ? 0xa0000000 | b.accent() & 0xffffff : 0x45101829,0);
            b.text(KEY_TEXT[i],k+(18-b.measure(KEY_TEXT[i]))/2,y+3,down ? 0xff101b2d : HudCanvas.WHITE,true);
        }
        b.flush();
    }

    /** Standard anchors are relative to the viewport. Custom coordinates remain authoritative. */
    static void drawPanels(GuiGraphics g, Minecraft mc, boolean reserved) {
        int w = g.guiWidth(), h = g.guiHeight();
        float scale = scale(w,h);
        float left = 5, margin = 5;
        int gap = Math.min(9, DashAppearance.hudSpacing());
        float top = reserved ? 17 : 6;
        Font font = DashTypography.font(mc.font);
        if (!inStrip(Widget.FPS) && DashHudLayout.beginProjected(g,Widget.FPS,left,top,WIDTH,13,scale)) {
            try { drawMetric(g,mc.font,0,0,"FPS",Integer.toString(mc.getFps()),HudSettings.secondary()); }
            finally { DashHudLayout.end(g); }
            top += (13+gap)*scale;
        }
        if (DashHudLayout.beginProjected(g,Widget.KEYSTROKES,left,top,WIDTH,13,scale)) {
            try { drawKeys(g,mc,0,0); } finally { DashHudLayout.end(g); }
            top += (13+gap)*scale;
        }
        if ((totems>0 || !HudSettings.hideEmpty()) && DashHudLayout.beginProjected(g,Widget.TOTEMS,left,top,WIDTH,13,scale)) {
            try { drawMetric(g, mc.font,0,0,text("ТОТЕМИ","ТОТЕМЫ","TOTEMS"),totemText,HudSettings.accent()); }
            finally { DashHudLayout.end(g); }
            top += (13+gap)*scale;
        }
        if (DashHudLayout.beginProjected(g,Widget.HIT_FEEDBACK,left,top,WIDTH,45,scale)) {
            try { ManualHitFeedback.draw(g,mc,0,0); } finally { DashHudLayout.end(g); }
        }

        float right = w - WIDTH*scale - margin;
        float ry = mc.player.getActiveEffects().isEmpty() ? 6 : 52;
        if (!inStrip(Widget.PING) && DashHudLayout.beginProjected(g,Widget.PING,right,ry,WIDTH,13,scale)) {
            try { DashTelemetry.drawPing(g,mc,0,0); } finally { DashHudLayout.end(g); }
            ry += (13+gap)*scale;
        }
        if (!inStrip(Widget.SERVER_TPS) && DashHudLayout.beginProjected(g,Widget.SERVER_TPS,right,ry,WIDTH,13,scale)) {
            try { DashTelemetry.drawTps(g,mc,0,0); } finally { DashHudLayout.end(g); }
            ry += (13+gap)*scale;
        }
        if (DashHudLayout.beginProjected(g,Widget.RADAR,right,ry,WIDTH,31,scale)) {
            try { DashTelemetry.drawRadar(g,mc,0,0); } finally { DashHudLayout.end(g); }
            ry += (31+gap)*scale;
        }
        if (DashHudLayout.beginProjected(g,Widget.STAFF,right,ry,WIDTH,StaffList.height(),scale)) {
            try { StaffList.draw(g,mc,0,0); } finally { DashHudLayout.end(g); }
        }
        scale = panelScale(w,h);
        int lines = DashTelemetry.keyCount();
        float keyX = Math.max(PANEL_WIDTH*scale + 10, .144F*w);
        float keyY = Math.max(8,h*.204F);
        if ((lines > 0 || !HudSettings.hideEmpty())
                && DashHudLayout.beginProjected(g,Widget.KEYBINDS,keyX,keyY,PANEL_WIDTH,listHeight(lines),scale)) {
            try { DashTelemetry.drawKeybinds(g,mc,0,0); } finally { DashHudLayout.end(g); }
        }
        int cd = DashTelemetry.cooldownCount();
        float cdX = keyX + (PANEL_WIDTH+9)*scale;
        if ((cd>0 || !HudSettings.hideEmpty()) && DashHudLayout.beginProjected(g,Widget.COOLDOWNS,
                cdX,keyY,PANEL_WIDTH,listHeight(cd),scale)) {
            try { DashTelemetry.drawCooldowns(g,mc,0,0); } finally { DashHudLayout.end(g); }
        }
        if ((potionCount>0 || !HudSettings.hideEmpty()) && DashHudLayout.beginProjected(g,Widget.POTIONS,left,
                h*.365F,PANEL_WIDTH,listHeight(potionCount),scale)) {
            try {
                var b = HudCanvas.begin(g,font,0,0,PANEL_WIDTH,listHeight(potionCount),1);
                b.header(text("Ефекти","Эффекты","Potions"),Icon.VISUAL,0,0,PANEL_WIDTH,rowHeight()*Math.max(1,potionCount));
                if (potionCount==0) b.text(text("Немає","Нет","None"),7,LIST_TOP,MUTED);
                for (int i=0;i<potionCount;i++) {
                    b.row(0,LIST_TOP+i*rowHeight(),PANEL_WIDTH,potionName[i],potionTime[i],MUTED,true);
                }
                b.flush();
                for (int i=0;i<potionCount;i++)
                    g.blitSprite(RenderPipelines.GUI_TEXTURED,potionIcon[i],5,LIST_TOP-1+i*rowHeight(),9,9,HudSettings.color(0xffffffff));
            } finally { DashHudLayout.end(g); }
        }
        scale = scale(w,h);
        if (!(mc.screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>))
            drawInventory(g,mc,scale);
        drawArmor(g,mc,scale);
    }

    static boolean docked(Widget widget) { return inStrip(widget); }
    static float inventoryY(int height, float scale) {
        return Math.min(height - 54 - scale * INVENTORY_H, height * .728F);
    }

    private static void drawInventory(GuiGraphics g, Minecraft mc, float scale) {
        if (!DashHudLayout.enabled(Widget.INVENTORY)) return;
        var inventory = mc.player.getInventory();
        if (HudSettings.hideEmpty()) {
            int i = 9;
            while (i < 36 && inventory.getItem(i).isEmpty()) i++;
            if (i == 36) return;
        }
        scale *= DashHudLayout.size(Widget.INVENTORY);
        if (!DashHudLayout.beginProjected(g, Widget.INVENTORY, (g.guiWidth()-INVENTORY_W*scale)/2,
                inventoryY(g.guiHeight(),scale), INVENTORY_W,INVENTORY_H,scale)) return;
        try {
            var b = HudCanvas.begin(g,DashTypography.font(mc.font),0,0,INVENTORY_W,INVENTORY_H,1);
            b.rect(0,0,INVENTORY_W,INVENTORY_H,5,0x50121d32,0x26789abe);
            for (int i=0;i<27;i++) {
                if (inventory.getItem(i+9).isEmpty()) continue;
                b.rect(2+(i%9)*18,2+(i/9)*18,17,17,3,0x47111a2a,0);
            }
            b.flush();
            for (int i=0;i<27;i++) {
                var stack = inventory.getItem(i+9);
                if (stack.isEmpty()) continue;
                int x = 3+(i%9)*18, y = 3+(i/9)*18;
                g.renderItem(stack,x,y);
                g.renderItemDecorations(mc.font,stack,x,y);
            }
        } finally { DashHudLayout.end(g); }
    }

    private static void drawArmor(GuiGraphics g, Minecraft mc, float scale) {
        if (!DashHudLayout.enabled(Widget.ARMOR)) return;
        if (HudSettings.hideEmpty() && sampledDurability[0]==-1 && sampledDurability[1]==-1
                && sampledDurability[2]==-1 && sampledDurability[3]==-1) return;
        scale *= DashHudLayout.size(Widget.ARMOR);
        boolean split = !DashHudLayout.detached(Widget.ARMOR) && g.guiWidth() >= 258 + 88 * scale;
        // Keep the two columns clear of the vanilla hotbar, including its off-hand slot.
        int width = split ? 88 + (int)Math.ceil(246 / scale) : 92;
        int height = 34;
        if (!DashHudLayout.beginProjected(g,Widget.ARMOR,(g.guiWidth()-width*scale)/2,
                g.guiHeight()-height*scale-(split?6:55),width,height,scale)) return;
        try {
            var font = DashTypography.font(mc.font);
            var b = HudCanvas.begin(g,font,0,0,width,height,1);
            for (int i=0;i<4;i++) {
                boolean right = i>=2;
                int x = right ? width-44 : 0, y = (i%2)*18;
                if (sampledDurability[i]==-1 && HudSettings.hideEmpty()) continue;
                b.rect(x,y,44,16,4,0x75162339,0x1fbcd5e8);
                String number = durability[i]==null ? "–" : durability[i];
                b.text(number,x+(right ? 26-b.measure(number) : 18),y+4,
                        sampledDurability[i]>=0 && sampledDurability[i]<30 ? 0xffffaf90 : HudCanvas.WHITE,true);
            }
            b.flush();
            for (int i=0;i<4;i++) {
                var stack = mc.player.getItemBySlot(TARGET_ARMOR[i]);
                if (!stack.isEmpty()) g.renderItem(stack,i>=2?width-16:0,(i%2)*18);
            }
        } finally { DashHudLayout.end(g); }
    }

    static void drawTarget(GuiGraphics graphics, Minecraft client, LivingEntity target) {
        if (client.screen instanceof DashHudEditor) {
            TargetActivity.reset();
            return; // The editor draws its own scaled preview.
        }
        boolean preview = client.screen instanceof ChatScreen;
        if (preview) {
            TargetActivity.reset();
            target = client.player;
        } else {
            TargetActivity.update(target, System.nanoTime());
            target = TargetActivity.current();
        }
        if (target == null || target.level() != client.level || !DashHudLayout.beginTarget(graphics)) return;
        try {
            drawTargetCard(graphics, client, target, preview, 1);
        } finally {
            DashHudLayout.end(graphics);
        }
    }

    /** The preview uses the same local coordinates as the live card, without changing target history. */
    static void drawTargetPreview(GuiGraphics graphics, Minecraft client, float opacity) {
        if (client.player != null) drawTargetCard(graphics, client, client.player, true, opacity);
    }

    private static void drawTargetCard(GuiGraphics g, Minecraft mc, LivingEntity target, boolean preview, float opacity) {
        float visibility = preview ? 1 : TargetActivity.opacity();
        float alpha = visibility * opacity;
        if (alpha <= .003F) return;
        Font font = DashTypography.font(mc.font);
        boolean known = !target.isInvisibleTo(mc.player) && Float.isFinite(target.getHealth());
        int tenths = Math.round(Math.max(0, target.getHealth()) * 10);
        if (tenths != sampledHp) {
            sampledHp = tenths;
            hpText = tenths%10 == 0 ? Integer.toString(tenths/10) : Float.toString(tenths/10F);
        }
        String hp = known ? hpText : "?";
        String name = StringDecomposer.getPlainText(NameProtect.mask(target.getName()));
        if (!preview && Dash2DRenderer.backdropBlur(HudSettings.blur())) blurTargetPanel(g,mc,alpha);
        var b = HudCanvas.begin(g,font,0,0,TARGET_WIDTH,TARGET_HEIGHT,alpha);
        b.surface(0,0,31,31);
        b.surface(34,0,TARGET_WIDTH-34,31);
        int hpX = TARGET_WIDTH-6-b.measure(hp);
        b.text(fit(font,name,hpX-51),39,4,HudCanvas.WHITE,true);
        b.text(hp,hpX,4,HudCanvas.GREEN,true);
        b.rect(hpX-6,6,3,3,1,HudCanvas.GREEN,0);
        for (int i=0;i<4;i++) {
            b.rect(39+i*11,14,10,10,2,0x50091220,0);
        }
        b.rect(110,14,10,10,2,0x50091220,0);
        b.rect(121,14,10,10,2,0x50091220,0);
        float fraction = preview ? TargetActivity.fraction(target) : TargetActivity.health();
        int fill = known ? Math.round(92*fraction) : 0;
        b.rect(39,26,92,2,1,0x33ffffff,0);
        if (fill>0) b.rect(39,26,fill,2,1,b.accent(),0);
        b.flush();
        drawPortrait(g, mc, target, alpha * (preview ? 1 : TargetActivity.faceOpacity()));
        for (int i=0;i<4;i++) drawTargetItem(g,target,target.getItemBySlot(TARGET_ARMOR[i]),40+i*11,visibility);
        drawTargetItem(g,target,target.getMainHandItem(),111,visibility);
        drawTargetItem(g,target,target.getOffhandItem(),122,visibility);
        // Track only the displayed entity, never scan the whole player list each tick.
        long now = System.nanoTime();
        if (target.getId()!=observedId || preview) {
            observedId = target.getId();
            recent = ItemStack.EMPTY;
        }
        if (!preview && target.isUsingItem()) {
            ItemStack active = target.getUseItem();
            if (!ItemStack.isSameItemSameComponents(recent, active)) recent = active.copyWithCount(1);
            recentTime = now;
        }
        if (!recent.isEmpty() && now - recentTime < 2_500_000_000L)
            drawTargetItem(g,target,recent,93,visibility);
    }

    static int fade(int color, float alpha) {
        return Math.round((color >>> 24) * alpha) << 24 | (color & 0xFFFFFF);
    }

    // Read the world only in the small rounded card area. Glintwein draws into its existing
    // off-screen GUI atlas before Minecraft composites the HUD; no framebuffer copies are needed.
    private static void blurTargetPanel(GuiGraphics graphics, Minecraft client, float alpha) {
        if (!(client.getMainRenderTarget().getColorTexture() instanceof GlTexture color) || color.isClosed()) return;
        var window = client.getWindow();
        if (window.getWidth() <= 0 || window.getHeight() <= 0) return;
        float dx = (float) window.getGuiScale() / window.getWidth();
        float dy = (float) window.getGuiScale() / window.getHeight();
        var matrix = graphics.pose();
        float u = matrix.m20() * dx;
        float v = 1 - matrix.m21() * dy;
        float w = TARGET_WIDTH * matrix.m00() * dx;
        float h = TARGET_HEIGHT * matrix.m11() * dy;
        int tint = fade(HudSettings.color(0x38FFFFFF), alpha);
        DashRenderManager.submit(graphics, 0, 0, TARGET_WIDTH, TARGET_HEIGHT, context -> {
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    float a = u + x * dx;
                    float b = v + y * dy;
                    context.drawTexture(DrawTextureBuilder.fromXYWH(0, 0, TARGET_WIDTH, TARGET_HEIGHT)
                            .texture(color.glId()).uv(a, b, a + w, b - h).radius(6).color(tint));
                }
            }
        });
    }

    private static void drawPortrait(GuiGraphics graphics, Minecraft client, LivingEntity target, float alpha) {
        if (alpha <= .003F) return;
        if (!(target instanceof AbstractClientPlayer player)) {
            // Mob UV layouts differ from the player skin atlas. In 1.21.11 entity previews
            // use absolute GUI bounds rather than the matrix used by blit/renderItem.
            var matrix = graphics.pose();
            int left = Math.round(matrix.m20() + 2 * matrix.m00());
            int top = Math.round(matrix.m21() + 2 * matrix.m11());
            int right = Math.max(left + 1, Math.round(matrix.m20() + 29 * matrix.m00()));
            int bottom = Math.max(top + 1, Math.round(matrix.m21() + 29 * matrix.m11()));
            float extent = Math.max(.75F, Math.max(target.getBbWidth(), target.getBbHeight()));
            int size = Math.max(1, Math.round(.9F * Math.min(right - left, bottom - top) * alpha / extent));
            InventoryScreen.renderEntityInInventoryFollowsMouse(graphics, left, top, right, bottom, size, 0,
                    (left + right) * .5F, (top + bottom) * .5F, target);
            return;
        }
        var skin = player == client.player && NameProtect.isEnabled() ? DefaultPlayerSkin.getDefaultSkin() : player.getSkin();
        float dt = client.getDeltaTracker().getGameTimeDeltaPartialTick(!player.level().tickRateManager().isEntityFrozen(player));
        int value = 255 - Math.round(115 * Mth.clamp((player.hurtTime - dt) / 10, 0, 1));
        int tint = fade(HudSettings.color(0xFFFF0000 | value << 8 | value), alpha);
        // Vanilla samples the pixel-art face with nearest filtering. Avoid sampling the skin in a second atlas.
        PlayerFaceRenderer.draw(graphics, skin, 2, 2, 27, tint);
    }

    private static void drawTargetItem(GuiGraphics graphics, LivingEntity target, ItemStack stack, int x, float visibility) {
        if (stack.isEmpty() || visibility < .08F) return;
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            // The vanilla item renderer has no per-item alpha. Scale about the slot centre during the fade.
            float margin = 4 * (1 - visibility);
            pose.translate(x + margin, 15 + margin).scale(.5F * visibility);
            graphics.renderItem(target, stack, 0, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }

    // Small, bounded cache for widths that would otherwise split the same string every frame.
    private static final String[] clipSource = new String[256], clipResult = new String[256];
    private static final int[] clipWidth = new int[256];
    private static Font clipFont;
    private static boolean clipReady;

    static String fit(Font font, String text, int width) {
        if (width <= 0 || text.isEmpty()) return "";
        boolean ready = DashRenderManager.ready();
        if (font != clipFont || ready != clipReady) {
            java.util.Arrays.fill(clipSource,null);
            clipFont = font;
            clipReady = ready;
        }
        int slot = (text.hashCode()*31 + width) & 255;
        if (clipWidth[slot] == width && text.equals(clipSource[slot])) return clipResult[slot];
        String result = ellipsize(font,text,width);
        if (text.length() <= 128) {
            clipSource[slot] = text;
            clipWidth[slot] = width;
            clipResult[slot] = result;
        }
        return result;
    }

    private static String ellipsize(Font font, String text, int width) {
        if (DashUIRenderer.width(font, text) <= width) return text;
        if (DashUIRenderer.width(font, "…") > width) return "";
        int lower = 0;
        int upper = text.codePointCount(0, text.length());
        while (lower < upper) {
            int count = (lower + upper + 1) >>> 1;
            int end = text.offsetByCodePoints(0, count);
            if (DashUIRenderer.width(font, text.substring(0, end) + "…") <= width) {
                lower = count;
            } else {
                upper = count - 1;
            }
        }
        return text.substring(0, text.offsetByCodePoints(0, lower)) + "…";
    }
}
