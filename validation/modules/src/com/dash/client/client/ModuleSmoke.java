package com.dash.client.client;

import com.dash.client.client.core.DashCombat;
import net.minecraft.world.effect.MobEffects;

import com.dash.client.client.render.ShaderPackDefaults;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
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

/** Only loaded from a separate test JAR in a fresh, offline game directory. */
public final class ModuleSmoke implements ClientModInitializer {
    private static final Map<String, List<String>> CATEGORIES = Map.of(
            "Render", List.of("RadiusVisualizer", "ItemTracker", "WardenESP", "PearlTracer", "PlayerChams", "AuctionHelper"),
            "Visual", List.of("SkyShader", "SwingAnimation"), "Movement", List.of("No Slow"),
            "Combat", List.of("Velocity"), "Player", List.of("FreeCam", "ElytraSwap"));
    private static final BlockPos CHEST = new BlockPos(-2000, -58, -2000);
    private static final boolean IRIS = "Iris".equals(System.getProperty("dash.module.case"));
    private static final boolean RELOAD = "reload".equals(System.getProperty("dash.module.run"));
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(6);
    private boolean started, finished;
    private int ticks;
    private EmbeddedChannel dummy;
    private boolean sawPearl;

    @Override public void onInitializeClient() {
        require(System.getProperty("dash.module.test") != null, "isolated directory");
        if (java.util.Set.of("host", "viewer").contains(System.getProperty("dash.module.run", ""))) {
            new MirrorSmoke().run();
            return;
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void pass(String name) { System.out.println("MODULE_SMOKE PASS " + name); }

    private static DashClientClient.DashboardModule module(String id) {
        var results = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals(id)).toList();
        require(results.size() == 1, "registration " + id);
        return results.getFirst();
    }

    private static DashModuleSettings.Control option(String module, String key) {
        return DashModuleSettings.controls(module(module)).stream().filter(c -> c.id().equals(key))
                .findFirst().orElseThrow(() -> new AssertionError(key));
    }

    private static void toggle(String id, boolean want) {
        var mod = module(id);
        if (mod.enabled().getAsBoolean() != want) mod.toggle().run();
        require(mod.enabled().getAsBoolean() == want, "toggle " + id + "=" + want);
    }

    private static void press(Button button) { button.onPress(new KeyEvent(257, 0, 0)); }

    private void panel(Minecraft mc) throws Exception {
        var menu = new JoinMultiplayerScreen(mc.screen);
        mc.setScreen(menu);
        var open = menu.children().stream().filter(c -> c instanceof Button b
                && b.getMessage().getString().equals("Double Session")).map(c -> (Button)c).toList();
        require(open.size() == 1 && open.getFirst().getX() < 12, "top-left button");
        press(open.getFirst());
        require(mc.screen instanceof DoubleSessionScreen, "panel");
        var field = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .findFirst().orElseThrow();
        var buttons = mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
        require(buttons.size() == 4, "toggle/save/cancel/LAN");
        field.setValue("test.invalid:99999");
        press(buttons.get(0));
        press(buttons.get(1));
        require(mc.screen instanceof DoubleSessionScreen && !DoubleSession.selection().enabled(), "bad address");
        field.setValue("test.invalid");
        press(buttons.get(1));
        require(mc.screen == menu && DoubleSession.selection().matches("TEST.invalid:25565"), "saved server");
        long now = System.nanoTime();
        var yes = DoubleSession.Support.SUPPORTED;
        var no = DoubleSession.Support.UNSUPPORTED;
        var unknown = DoubleSession.Support.UNKNOWN;
        require(DoubleSession.status("test.invalid", now) == unknown, "no assumed confirmation");
        require(!DoubleSession.remember("different.invalid", yes, now), "other server reply");
        require(DoubleSession.remember("test.invalid", no, now) && DoubleSession.status("test.invalid", now) == no, "denial");
        require(DoubleSession.remember("test.invalid", yes, now) && DoubleSession.status("test.invalid", now) == yes,
                "explicit permission");
        require(DoubleSession.status("test.invalid:2", now) == unknown &&
                DoubleSession.status("test.invalid", now + TimeUnit.MINUTES.toNanos(6)) == unknown, "scope/expiry");
        DoubleSession.save(new DoubleSession.Selection("test.invalid", false));
        require(!DoubleSession.remember("test.invalid", yes, now), "opt-out");
        DoubleSession.save(new DoubleSession.Selection("test.invalid", true));
        mc.setScreen(new TitleScreen());
        pass("Multiplayer button, panel, validation, save, simulated declarations, expiry and disable");
    }

    private void start(Minecraft mc) throws Exception {
        require(mc.gameDirectory.getCanonicalFile().equals(new File(System.getProperty("dash.module.test")).getCanonicalFile()),
                "wrong game directory");
        started = true;
        if (RELOAD) {
            require(DoubleSession.selection().matches("test.invalid"), "selection after restart");
            require(DoubleSession.status("test.invalid", System.nanoTime()) == DoubleSession.Support.UNKNOWN,
                    "server declarations must expire across sessions");
            require(Math.abs(SkyShader.opacity(true) - .7) < .001 && Math.abs(SkyShader.opacity(false) - .7) < .001,
                    "manual opacity must take precedence");
            pass("reload saved address, opt-in and manual opacity without stale confirmation");
            finish(mc, true);
            return;
        }
        panel(mc);
        mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
        mc.options.pauseOnLostFocus = false;
        var rules = new GameRules(FeatureFlags.DEFAULT_FLAGS);
        rules.set(GameRules.SPAWN_MOBS, false, null);
        mc.createWorldOpenFlows().createFreshLevel("modules-" + System.nanoTime(),
                new LevelSettings("Modules Test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                        true, rules, WorldDataConfiguration.DEFAULT),
                new WorldOptions(1810L, false, false), WorldPresets::createFlatWorldDimensions, mc.screen);
    }

    private void verifyRegistry(Minecraft mc) {
        for (var entry : CATEGORIES.entrySet()) for (String id : entry.getValue()) {
            var m = module(id);
            require(m.category().equals(entry.getKey()), "category of " + id);
            require(DashModuleBindings.bindingFor(m) != null, "binding " + id);
            var controls = DashModuleSettings.controls(m);
            if (!Set.of("PlayerChams", "WardenESP").contains(id)) require(!controls.isEmpty(), "settings " + id);
            require(controls.stream().map(DashModuleSettings.Control::id).distinct().count() == controls.size(),
                    "duplicate settings for " + id);
            for (var c : controls) require(c.value().get() != null, "missing value " + c.id());
            toggle(id, true);
            if (id.equals("FreeCam")) require(mc.getCameraEntity() != mc.player, "detached");
            toggle(id, false);
        }
        pass("all 12 categories, bindings, controls and toggles");
        require(ShaderPackDefaults.active() == IRIS, "Iris pipeline");
        require(option("SkyShader", "skyShader.opacity").number() == (IRIS ? .5 : 1), "initial opacity");
        pass("pack=" + IRIS + " default opacity=" + SkyShader.opacity(IRIS));
    }

    private void spawn(Minecraft mc) throws Exception {
        var server = mc.getSingleplayerServer();
        UUID uuid = mc.player.getUUID();
        server.submit(() -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayer(uuid);
            player.teleportTo(level, -1999.5, -58, -2006, Set.of(), 0, -14, false);
            level.setBlockAndUpdate(CHEST, Blocks.CHEST.defaultBlockState());
            level.setBlockAndUpdate(CHEST.east(3), Blocks.TRAPPED_CHEST.defaultBlockState());
            var stand = new ArmorStand(level, -1999.5, -57, -1999.5);
            stand.setCustomName(Component.literal("01:23"));
            stand.setNoGravity(true);
            level.addFreshEntity(stand);
            var profile = new GameProfile(UUID.randomUUID(), "ModuleTarget");
            var cookie = CommonListenerCookie.createInitial(profile, false);
            var connection = new Connection(PacketFlow.SERVERBOUND);
            dummy = new EmbeddedChannel(connection);
            var target = new ServerPlayer(server, level, profile, cookie.clientInformation());
            server.getPlayerList().placeNewPlayer(connection, target, cookie);
            other = target;
            target.setPos(-2001, -58, -2002);
            target.setNoGravity(true);
            var pearl = new ThrownEnderpearl(level, target, new ItemStack(Items.ENDER_PEARL));
            pearl.setDeltaMovement(.04, .65, .1);
            level.addFreshEntity(pearl);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE_SWORD));
            player.getInventory().setItem(4, new ItemStack(Items.ELYTRA));
            player.getInventory().setItem(15, new ItemStack(Items.IRON_CHESTPLATE));
            player.inventoryMenu.broadcastFullState();
        }).get(30, TimeUnit.SECONDS);
    }

    private void checkPayload(Minecraft mc) {
        for (byte[] bytes : List.of(new byte[]{1}, new byte[]{0}, new byte[]{2}, new byte[]{1,1}, new byte[0])) {
            var buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), mc.level.registryAccess());
            try {
                var expected = bytes.length != 1 || bytes[0] > 1 ? DoubleSession.Support.UNKNOWN
                        : bytes[0] == 1 ? DoubleSession.Support.SUPPORTED : DoubleSession.Support.UNSUPPORTED;
                require(DoubleSession.Declaration.CODEC.decode(buf).support() == expected && !buf.isReadable(), "decoder");
            } finally { buf.release(); }
        }
        pass("S2C codec valid, denied, malformed, truncated");
    }

    private static void screen(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(), 1, msg -> {});
    }

    private void declare(Minecraft mc, DoubleSession.Support support) throws Exception {
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.submit(() -> {
            var player = server.getPlayerList().getPlayer(id);
            require(ServerPlayNetworking.canSend(player, DoubleSession.Declaration.TYPE), "channel missing");
            ServerPlayNetworking.send(player, new DoubleSession.Declaration(support));
        }).get(10, TimeUnit.SECONDS);
    }

    private void noSlowRule(Minecraft mc, boolean enabled) throws Exception {
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.submit(() -> {
            var player = server.getPlayerList().getPlayer(id);
            require(ServerPlayNetworking.canSend(player, NoSlowPermission.TYPE), "No Slow channel missing");
            ServerPlayNetworking.send(player, new NoSlowPermission(enabled));
        }).get(10, TimeUnit.SECONDS);
    }

    private void transport(Minecraft mc) throws Exception {
        var value = DoubleSession.status("test.invalid", System.nanoTime());
        if (ticks == 30) {
            require(value == DoubleSession.Support.UNKNOWN, "unconfirmed until the server declares support");
            require(MirrorSession.eligible(mc), "selected game can share its own view");
            MirrorSession.host(mc, (java.net.Inet4Address)java.net.InetAddress.getByName("127.0.0.1"));
            require(MirrorSession.hosting(), "started loopback sharing");
            require(NoSlow.allowed(mc), "ordinary connection before server policy");
            noSlowRule(mc, false);
            declare(mc, DoubleSession.Support.UNSUPPORTED);
        } else if (ticks == 50) {
            require(value == DoubleSession.Support.UNSUPPORTED, "server denial over Fabric");
            require(!MirrorSession.hosting() && !MirrorSession.eligible(mc), "stop on denial");
            require(!NoSlow.allowed(mc) && NoSlowPermission.access(mc) == NoSlowPermission.Access.SERVER_DENIED,
                    "explicit No Slow opt-out");
            noSlowRule(mc, true);
            declare(mc, DoubleSession.Support.SUPPORTED);
        } else if (ticks == 70) {
            require(value == DoubleSession.Support.SUPPORTED, "server acceptance over Fabric");
            require(!MirrorSession.hosting() && MirrorSession.eligible(mc), "no auto-restart on permission");
            require(NoSlow.allowed(mc), "restore No Slow after policy change");
            pass("No Slow without handshake, explicit server opt-out, re-enable over Fabric");
            DoubleSession.save(new DoubleSession.Selection("test.invalid", false));
            require(!MirrorSession.eligible(mc), "disabled LAN on selected network server");
            declare(mc, DoubleSession.Support.SUPPORTED);
        } else if (ticks == 90) {
            DoubleSession.save(new DoubleSession.Selection("test.invalid", true));
            require(DoubleSession.status("test.invalid", System.nanoTime()) == DoubleSession.Support.UNKNOWN,
                    "disabled receiver should ignore reports");
            pass("Fabric memory channel from integrated server, denial, confirmation, opt-out");
            finish(mc, true);
        }
    }

    /** Same player and wall, with only the chams setting changed between frames. */
    private void occlusion(Minecraft mc) throws Exception {
        if (ticks == 30) {
            toggle("PlayerChams", true);
            spawn(mc);
        } else if (ticks == 95) {
            mc.options.hideGui = true;
            var server = mc.getSingleplayerServer();
            var uuid = mc.player.getUUID();
            server.submit(() -> {
                var level = server.overworld();
                var player = server.getPlayerList().getPlayer(uuid);
                var other = server.getPlayerList().getPlayerByName("ModuleTarget");
                player.teleportTo(level, -1999.5, -60, -2006.5, Set.of(), 0, 0, false);
                for (int dx = -2; dx <= 2; dx++) for (int dy = 0; dy < 6; dy++)
                    level.setBlockAndUpdate(new BlockPos(-2000 + dx, -60 + dy, -2003), Blocks.SEA_LANTERN.defaultBlockState());
                other.teleportTo(level, -1999.5, -59.25, -2001.5, Set.of(), 180, 0, false);
                other.setNoGravity(true);
            }).get(30, TimeUnit.SECONDS);
        } else if (ticks == 165) {
            require(mc.level.getBlockState(new BlockPos(-2000, -58, -2003)).is(Blocks.SEA_LANTERN), "wall");
            screen(mc, "chams-on");
        } else if (ticks == 175) {
            toggle("PlayerChams", false);
        } else if (ticks == 210) {
            screen(mc, "chams-off");
        } else if (ticks == 230) {
            pass("occlusion pair captured");
            finish(mc, true);
        }
    }

    private void tick(Minecraft mc) {
        if (finished) return;
        try {
            require(System.nanoTime() < deadline, "timeout " + ticks);
            if (!started && mc.screen instanceof AccessibilityOnboardingScreen) {
                mc.options.onboardingAccessibilityFinished();
                mc.setScreen(new TitleScreen());
            }
            if (!started && mc.screen instanceof TitleScreen && mc.getOverlay() == null) { start(mc); return; }
            if (!started || mc.player == null || mc.level == null || mc.getOverlay() != null || mc.screen != null) return;
            require(mc.getSingleplayerServer() != null && mc.getConnection().getConnection().isMemoryConnection(), "local only");
            ticks++;
            if ("wall".equals(System.getProperty("dash.module.run"))) {
                occlusion(mc);
                return;
            }
            if ("transport".equals(System.getProperty("dash.module.run"))) {
                transport(mc);
                return;
            }
            if (ticks == 30) {
                checkPayload(mc);
                verifyRegistry(mc);
            }
            if (ticks == 58) {
                require(new UseMovementChecks().tick(mc), "No Slow");
                pass("No Slow in-game modifyInput, 12 items, both hands, 4 filter combinations");
            }
            if (ticks == 65) {
                require(mc.getCameraEntity() == mc.player, "FreeCam return");
                for (var id : CATEGORIES.get("Render")) toggle(id, true);
                toggle("SwingAnimation", true);
                toggle("SkyShader", true);
                spawn(mc);
            }
            if (ticks > 65 && ticks < 117 && !sawPearl) {
                var paths = PearlTracer.class.getDeclaredField("paths");
                paths.setAccessible(true);
                var live = (Map<?, ?>)paths.get(null);
                sawPearl = live.values().stream().anyMatch(p -> ((PearlTracer.PearlPath) p).list.size() > 1);
            }
            if (ticks == 120) {
                require(sawPearl, "pearl never tracked");
                var batch = PlayerChams.class.getDeclaredField("batch");
                batch.setAccessible(true);
                require(batch.get(null) != null, "other player not submitted to PlayerChams");
                pass("moving pearl path and PlayerChams render batch");
                var chests = WardenESP.scanChests();
                require(chests.contains(CHEST) && chests.contains(CHEST.east(3)), "regular/trapped chest " + chests);
                require(WardenESP.getRemainingTime(CHEST) == 83000 && WardenESP.getRemainingTime(CHEST.east(3)) < 0, "timer");
                require(!WardenESP.inRegion(CHEST.above(40)) && WardenESP.inRegion(CHEST), "region");
                pass("normal and trapped chest, region, armor stand timer at matching X/Z, camera restored");
            }
            if (ticks >= 125 && ticks < 250) {
                int i = (ticks - 125) / 25;
                if ((ticks - 125) % 25 == 0) {
                    Atmosphere.setCommandMode(i == 0 ? 0 : i % 2 == 0 ? 4 : 5);
                    require(option("SkyShader","skyShader.mode").setValue(i), "sky " + i);
                    require(option("SwingAnimation","swing.mode").setValue(i), "swing " + i);
                    mc.player.swing(InteractionHand.MAIN_HAND);
                }
                if ((ticks - 125) % 25 == 20) {
                    var field = SkyShader.class.getDeclaredField("programs");
                    field.setAccessible(true);
                    require(((Object[])field.get(null))[i] != null, "sky not rendered " + i);
                    screen(mc, "mode-" + i);
                    pass("sky program " + i + " + swing " + i);
                }
            }
            if (ticks == 250) {
                require(option("SkyShader","skyShader.opacity").setValue(.7), "opacity");
                require(DashProfiles.manage(mc, "save", "Modules").startsWith("Збережено"), "save");
                require(option("SkyShader","skyShader.opacity").setValue(.4), "modify");
                toggle("ItemTracker", false);
                require(DashProfiles.manage(mc, "load", "Modules").startsWith("Завантажено"), "load");
                require(Math.abs(SkyShader.opacity(IRIS) - .7) < .001 && ItemTracker.isEnabled(), "profile round trip");
                pass("profile round trip");
                for (var id : CATEGORIES.get("Render")) toggle(id, false);
                toggle("SwingAnimation", false);
                toggle("SkyShader", false);
                Atmosphere.setCommandMode(0);
            }
            if (ticks == 285) {
                screen(mc, "disabled");
                toggle("ElytraSwap", true);
            }
            if (ticks == 287 || ticks == 299) {
                var g = new KeyEvent(71, 0, 0);
                DashBindInput.keyboard(mc, 1, g);
                DashBindInput.keyboard(mc, 0, g);
                require(ElytraSwap.blocksMovement(), "G did not start swap");
            }
            if (ticks == 296 || ticks == 308) {
                var chest = mc.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
                require(chest.is(ticks == 296 ? Items.ELYTRA : Items.IRON_CHESTPLATE)
                        && mc.player.inventoryMenu.getCarried().isEmpty() && !ElytraSwap.blocksMovement(),
                        "equipment and movement after G " + chest);
                pass("G swap " + chest);
            }
            if (ticks >= 310) testAura(mc);
        } catch (Throwable t) {
            System.err.println("MODULE_SMOKE FAIL tick " + ticks);
            t.printStackTrace();
            finish(mc, false);
        }
    }

    private static void hudScene(Minecraft mc) {
        var p = mc.player;
        var items = new net.minecraft.world.item.Item[]{Items.ENDER_PEARL, Items.GOLDEN_APPLE, Items.FIREWORK_ROCKET,
                Items.IRON_SWORD, Items.GOLDEN_CARROT, Items.ENCHANTED_GOLDEN_APPLE, Items.WIND_CHARGE, Items.COBWEB,
                Items.OBSIDIAN, Items.TOTEM_OF_UNDYING, Items.COOKED_BEEF, Items.SPLASH_POTION, Items.ARROW};
        for (int i=0; i<27; ++i) {
            var stack = new ItemStack(items[i%items.length]);
            stack.setCount(Math.min(stack.getMaxStackSize(), 1+(i*7)%63));
            p.getInventory().setItem(i+9,stack);
            if (i<3) p.getCooldowns().addCooldown(stack, 90 + 40*i);
        }
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,new ItemStack(Items.DIAMOND_HELMET));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,new ItemStack(Items.DIAMOND_CHESTPLATE));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,new ItemStack(Items.DIAMOND_LEGGINGS));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET,new ItemStack(Items.DIAMOND_BOOTS));
        for (var type : java.util.List.of(MobEffects.ABSORPTION, MobEffects.SPEED, MobEffects.STRENGTH,
                MobEffects.FIRE_RESISTANCE, MobEffects.RESISTANCE, MobEffects.REGENERATION))
            p.addEffect(new net.minecraft.world.effect.MobEffectInstance(type, 3200, 1));
        DashHudLayout.notify("Dash", "HUD");
        DashHudLayout.notify("FreeLook", "Alt");
        DashHudLayout.notify("Zoom", "C");
    }

    private static void hudChecks() {
        var target = DashHudLayout.Widget.TARGET;
        var fps = DashHudLayout.Widget.FPS;
        require(DashHud.docked(fps), "default FPS");
        DashHudLayout.move(fps, 29, 35, 700, 400);
        require(!DashHud.docked(fps), "detach FPS");
        DashHudLayout.reset(fps);
        require(DashHud.docked(fps), "restore FPS");
        DashHudLayout.move(target, 275, 110, 700, 400);
        var snapshot = new java.util.Properties();
        DashHudLayout.capture(snapshot);
        DashHudLayout.resetPositions();
        DashHudLayout.apply(snapshot);
        require(Math.abs(DashHudLayout.positionX(target,700,400)-275)<1 &&
                Math.abs(DashHudLayout.positionY(target,700,400)-110)<1, "fixed target save");
        DashHudLayout.reset(target);
        for (int width : new int[]{320,480,640,960,1280}) {
            int height = Math.max(240, width*9/16);
            for (var widget : DashHudLayout.Widget.values()) {
                float x = DashHudLayout.positionX(widget,width,height), y = DashHudLayout.positionY(widget,width,height);
                require(x>=-.01 && y>=-.01 && x+DashHudLayout.displayedWidth(widget,width,height)<=width+.1 &&
                        y+DashHudLayout.displayedHeight(widget,width,height)<=height+.1, "widget bounds " + width + " " + widget);
            }
        }
    }

    private static final String AURA = "KillAura (Crits)";
    private net.minecraft.world.entity.animal.pig.Pig fixture;
    private float initialHp;
    private ServerPlayer other;
    private float cardX, cardY;

    private void testAura(Minecraft mc) throws Exception {
        if (ticks == 310) {
            hudChecks();
            pass("HUD strip, detach/reset, fixed target persistence and 5 viewport sizes");
            require(option(AURA,"combat.style").options().equals(java.util.List.of("Advanced","Vulcan")), "rotations");
            require(option(AURA,"combat.priority").options().size()==4, "priorities");
            for (var k : java.util.List.of("targetHud","targetEsp","shieldDesync","spaceOnly","noCritsIfObsidian","npcBots","weaponOnly")) {
                var ctrl = option(AURA,"combat."+k);
                boolean old = ctrl.bool();
                require(ctrl.setValue(!old) && ctrl.bool()!=old && ctrl.setValue(old), k);
            }
            for (int style=0; style<4; ++style) require(option(AURA,"combat.priority").setValue(style), "priority");
            require(option(AURA,"combat.targets").setValue(4) && option(AURA,"combat.targetEsp").setValue(true)
                    && option(AURA,"combat.weaponOnly").setValue(true) && option(AURA,"combat.requireAim").setValue(true)
                    && option(AURA,"combat.fov").setValue(360), "setup");
            DashCombat.load();
            require(DashCombat.sortMode==DashCombat.Priority.SINGLE && DashCombat.targetEsp && DashCombat.weaponOnly, "reload settings");
            var server=mc.getSingleplayerServer();
            var id=mc.player.getUUID();
            server.submit(() -> {
                var level=server.overworld();
                var p=server.getPlayerList().getPlayer(id);
                p.teleportTo(level,12.5,-60,10.5,Set.of(),0,0,false);
                p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.IRON_SWORD));
                fixture=net.minecraft.world.entity.EntityType.PIG.create(level,net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                fixture.setNoAi(true);
                fixture.setPos(12.5,-60,12.8);
                fixture.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(200);
                fixture.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
                fixture.setHealth(200);
                fixture.setCustomName(Component.literal("DashTarget"));
                level.addFreshEntity(fixture);
                initialHp=fixture.getHealth();
            }).get(15,TimeUnit.SECONDS);
            mc.options.guiScale().set(2);
            mc.resizeDisplay();
        }
        if (ticks==332) {
            require(mc.level.getEntity(fixture.getId())!=null, "target in local world");
            mc.mouseHandler.grabMouse();
            toggle(AURA,true);
            hudScene(mc);
        }
        if (ticks==354 || ticks==392) {
            var target=DashCombat.currentTarget();
            require(target!=null && target.getId()==fixture.getId() && DashClientClient.hudTarget(mc)==target, "active target "
                    + target + " mouse="+mc.mouseHandler.isMouseGrabbed()+" player="+mc.player.position()+" target="+fixture.position());
            float actual=mc.getSingleplayerServer().submit(()->fixture.getHealth()).get(10,TimeUnit.SECONDS);
            require(actual<initialHp, "server confirmed damage " + actual+" "+initialHp);
            initialHp=actual;
            pass("AttackAura " + DashCombat.rotationStyle + " target and server damage hp="+actual);
            screen(mc, "hud-"+DashCombat.rotationStyle);
        }
        if (ticks==358) {
            require(option(AURA,"combat.style").setValue(1), "Vulcan");
            DashCombat.load();
            require(DashCombat.rotationStyle==DashCombat.RotationMode.VULCAN, "persisted Vulcan");
            mc.getSingleplayerServer().submit(()->fixture.setPos(13.3,-60,12.4)).get(10,TimeUnit.SECONDS);
            hudScene(mc);
            mc.options.guiScale().set(3);
            mc.resizeDisplay();
        }
        if (ticks==395) {
            toggle(AURA,false);
            require(DashCombat.currentTarget()==null && !com.dash.client.client.core.DashRotationController.owns(
                    com.dash.client.client.core.DashRotationController.Owner.KILL_AURA), "aura cleanup");
            toggle(AURA,true);
            require(option(AURA,"combat.targets").setValue(0), "empty target set");
        }
        if (ticks==406) {
            require(DashCombat.currentTarget()==null, "filter clears target");
            toggle(AURA,false);
            pass("AttackAura disable, filters and owner release");
            var server=mc.getSingleplayerServer();
            var id=mc.player.getUUID();
            server.submit(()->{
                var level=server.overworld();
                fixture.discard();
                var me=server.getPlayerList().getPlayer(id);
                me.teleportTo(level,12.5,-60,10.5,Set.of(),0,0,false);
                other.setGameMode(GameType.SURVIVAL);
                other.teleportTo(level,12.5,-60,13,Set.of(),180,0,false);
                other.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,new ItemStack(Items.NETHERITE_HELMET));
                other.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,new ItemStack(Items.NETHERITE_CHESTPLATE));
                other.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,new ItemStack(Items.NETHERITE_LEGGINGS));
                other.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET,new ItemStack(Items.NETHERITE_BOOTS));
                other.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.DIAMOND_SWORD));
                other.setItemInHand(InteractionHand.OFF_HAND,new ItemStack(Items.GOLDEN_APPLE));
                other.setHealth(17);
                var src=server.createCommandSourceStack().withSuppressedOutput();
                var commands=server.getCommands();
                for (String line:java.util.List.of("time set 12500","fill 2 -61 8 23 -61 24 stone_bricks",
                        "fill 2 -60 18 23 -58 18 stone_bricks","fill 2 -57 18 23 -57 18 dark_oak_slab",
                        "fill 3 -60 18 3 -52 18 spruce_log","fill 8 -60 18 8 -52 18 spruce_log",
                        "fill 16 -60 18 16 -52 18 spruce_log","fill 21 -60 18 21 -52 18 spruce_log",
                        "setblock 8 -51 18 lantern","setblock 16 -51 18 lantern",
                        "setblock 10 -60 15 sea_lantern","setblock 14 -60 15 sea_lantern"))
                    commands.performPrefixedCommand(src,line);
            }).get(15,TimeUnit.SECONDS);
            mc.options.guiScale().set(2);
            mc.resizeDisplay();
        }
        if (ticks==422) {
            require(option(AURA,"combat.targets").setValue(1),"player filter");
            require(option(AURA,"combat.crits").setValue(true),"only critical");
            toggle(AURA,true);
            hudScene(mc);
        }
        if (ticks==441 || ticks==466) {
            var target=mc.level.getEntity(other.getId());
            require(target!=null && target == DashCombat.currentTarget() && target==TargetActivity.current()
                    && TargetActivity.opacity()>.95f, "player selected and rendered "+target);
            int w=mc.getWindow().getGuiScaledWidth(), h=mc.getWindow().getGuiScaledHeight();
            float x=DashHudLayout.positionX(DashHudLayout.Widget.TARGET,w,h);
            float y=DashHudLayout.positionY(DashHudLayout.Widget.TARGET,w,h);
            if (ticks==441) {
                cardX=x; cardY=y;
                screen(mc,"hud-player");
                mc.getSingleplayerServer().submit(()->other.setPos(13.75,-60,12.4)).get(10,TimeUnit.SECONDS);
            } else {
                require(Math.abs(target.getX()-13.75)<.1 && x==cardX && y==cardY,"fixed player card");
                screen(mc,"hud-player-offset");
                pass("player portrait and fixed card after lateral movement");
                toggle(AURA,false);
            }
        }
        if (ticks==485) {
            finish(mc,true);
        }
    }

    private void finish(Minecraft mc, boolean ok) {
        finished = true;
        if (dummy != null) dummy.finishAndReleaseAll();
        if (ok) pass("ALL");
        mc.stop();
    }
}
