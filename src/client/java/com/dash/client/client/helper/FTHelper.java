package com.dash.client.client.helper;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import com.dash.client.client.SaveMode;

/** Passive item information, verified cooldowns and world previews. All game state stays on the client thread. */
public final class FTHelper {
    private static final CooldownTracker COOLDOWNS = new CooldownTracker();
    private static final RadiusVisualizer RADII = new RadiusVisualizer();
    private static final Map<String, String> groupNames = new LinkedHashMap<>();
    private static boolean registered;
    private static ClientLevel level;
    private static long registryRevision = -1;
    private static long lastUseTick = Long.MIN_VALUE;
    private static ItemStack mainSnapshot = ItemStack.EMPTY;
    private static ItemStack offSnapshot = ItemStack.EMPTY;
    private static ItemData main = ItemData.empty();
    private static ItemData off = ItemData.empty();
    private static List<String> hud = List.of();
    private static long nextScan;
    private static long sessionTick;

    private FTHelper() {}
    public static boolean isEnabled() { return HelperConfig.get().enabled(); }
    public static void toggle() {
        if (SaveMode.isPaused()) return;
        HelperConfig.set("enabled", !isEnabled());
        if (!isEnabled()) clear();
    }
    public static ItemData mainHand() { return main; }
    public static ItemData offHand() { return off; }
    public static List<String> lines() { return hud; }

    public static void register() {
        if (registered) return;
        registered = true;
        HelperConfig.loadAsync();
        ClientTickEvents.END_CLIENT_TICK.register(FTHelper::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> clear());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            clear(); HelperConfig.stopWorker();
        });
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            if (active(Minecraft.getInstance())) RADII.render(Minecraft.getInstance());
        });
        UseItemCallback.EVENT.register((player, world, hand) -> {
            Minecraft client = Minecraft.getInstance();
            if (player == client.player && world == client.level) observeUse(client, hand);
            return InteractionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            Minecraft client = Minecraft.getInstance();
            if (player == client.player && world == client.level) observeUse(client, hand);
            return InteractionResult.PASS;
        });
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> observeMessage(message.getString()));
        ClientSendMessageEvents.ALLOW_COMMAND.register(FTHelper::command);
    }

    private static boolean active(Minecraft client) {
        return isEnabled() && !SaveMode.isPaused() && client.player != null && client.level != null
                && client.getConnection() != null && client.getConnection().getConnection().isConnected();
    }

    private static long nowTick(Minecraft client) {
        return sessionTick;
    }

    private static void tick(Minecraft client) {
        sessionTick++;
        if (!active(client)) { if (level != null) clear(); return; }
        if (level != client.level) { clear(); level = client.level; }
        long now = nowTick(client);
        if (now >= nextScan) {
            nextScan = now + 2;
            ItemRegistry.setMode(HelperConfig.get().mode());
            long revision = ItemRegistry.revision();
            ItemStack mainStack = client.player.getMainHandItem(), offStack = client.player.getOffhandItem();
            if (revision != registryRevision || !ItemStack.isSameItemSameComponents(mainStack, mainSnapshot)) {
                mainSnapshot = mainStack.copyWithCount(1); main = ItemDetector.inspect(mainStack);
            }
            if (revision != registryRevision || !ItemStack.isSameItemSameComponents(offStack, offSnapshot)) {
                offSnapshot = offStack.copyWithCount(1); off = ItemDetector.inspect(offStack);
            }
            registryRevision = revision;
            rememberGroup(client, mainStack, main);
            rememberGroup(client, offStack, off);
            RADII.update(client, main, off, now);
            updateHud(client, now);
        }
    }

    private static void rememberGroup(Minecraft client, ItemStack stack, ItemData data) {
        if (stack.isEmpty() || !data.recognized()) return;
        String group = client.player.getCooldowns().getCooldownGroup(stack).toString();
        if (groupNames.size() >= 64 && !groupNames.containsKey(group)) groupNames.remove(groupNames.keySet().iterator().next());
        groupNames.put(group, data.name());
    }

    private static void observeUse(Minecraft client, InteractionHand hand) {
        if (!active(client) || client.screen != null || client.player.isSpectator()) return;
        if (level != client.level) { clear(); level = client.level; }
        long now = nowTick(client);
        if (lastUseTick == now) return;
        ItemStack stack = client.player.getItemInHand(hand);
        ItemData data = ItemDetector.inspect(stack);
        if (!data.recognized() || data.availability().startsWith("Disabled")) return;
        String group = client.player.getCooldowns().getCooldownGroup(stack).toString();
        rememberGroup(client, stack, data);
        COOLDOWNS.observeUse(group, data.name(), data.kind().name(), now);
        RADII.observeUse(client, data, now);
        lastUseTick = now;
    }

    public static void onServerCooldown(Identifier group, int ticks) {
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) { client.execute(() -> onServerCooldown(group, ticks)); return; }
        if (!active(client) || !HelperConfig.get().cooldowns()) return;
        if (level != client.level) { clear(); level = client.level; }
        String key = group.toString();
        if (!groupNames.containsKey(key)) {
            var inventory = client.player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (!stack.isEmpty() && client.player.getCooldowns().getCooldownGroup(stack).equals(group)) {
                    rememberGroup(client, stack, ItemDetector.inspect(stack));
                    if (groupNames.containsKey(key)) break;
                }
            }
        }
        String name = groupNames.get(key);
        if (name != null) {
            COOLDOWNS.confirmServer(key, name, ticks, nowTick(client));
            updateHud(client, nowTick(client));
        }
    }

    private static void observeMessage(String message) {
        Minecraft client = Minecraft.getInstance();
        if (!active(client) || !HelperConfig.get().cooldowns()) return;
        var pending = COOLDOWNS.pending(nowTick(client));
        if (pending == null) return;
        var mechanic = switch (pending.kind()) {
            case "TRAP" -> HelperConfig.get().trap();
            case "SLAB" -> HelperConfig.get().slab();
            default -> null;
        };
        if (mechanic != null && COOLDOWNS.confirmMessage(ItemRegistry.normalize(message),
                ItemRegistry.normalize(mechanic.confirmationMessage()), mechanic.cooldownSeconds(), mechanic.source(), nowTick(client))) {
            updateHud(client, nowTick(client));
        }
    }

    private static void updateHud(Minecraft client, long now) {
        var c = HelperConfig.get();
        List<String> lines = new ArrayList<>(10);
        if (c.detector()) {
            appendItem(client, lines, main, client.player.getMainHandItem(), now);
            if (!off.equals(main)) appendItem(client, lines, off, client.player.getOffhandItem(), now);
        }
        if (c.cooldowns() && c.times()) {
            for (var timer : COOLDOWNS.active(now)) {
                lines.add((c.names() ? timer.name() + " · " : "") + String.format(Locale.ROOT, "%.1f s", CooldownTracker.remainingSeconds(timer, now)));
                if (lines.size() >= 8) break;
            }
            var pending = COOLDOWNS.pending(now);
            if (pending != null) lines.add(text("Очікується підтвердження", "Ожидается подтверждение", "Waiting for confirmation"));
        }
        if (c.radius() && (main.recognized() || off.recognized()) && !RADII.visible()) {
            lines.add(text("Зона невідома — додайте перевірені дані", "Зона неизвестна — добавьте проверенные данные",
                    "Unknown zone — add verified geometry"));
        }
        if (RADII.captured()) lines.add(text("Помічено нову клітку навколо гравця", "Замечена новая клетка вокруг игрока", "New enclosure observed around a player"));
        hud = List.copyOf(lines);
    }

    private static void appendItem(Minecraft client, List<String> rows, ItemData item, ItemStack stack, long now) {
        if (stack.isEmpty()) return;
        if (!item.recognized()) {
            if (HelperConfig.get().names()) rows.add(item.name() + " · " + text("Невідомо", "Неизвестно", "Unknown"));
            return;
        }
        String status = item.availability().startsWith("Disabled")
                ? text("Недоступно", "Недоступно", "Unavailable") : "";
        String group = client.player.getCooldowns().getCooldownGroup(stack).toString();
        if (status.isEmpty() && HelperConfig.get().ready() && !COOLDOWNS.active(group, now)) {
            status = client.player.getCooldowns().isOnCooldown(stack)
                    ? text("Перезарядка · час невідомий", "Перезарядка · время неизвестно", "Cooldown · duration unknown")
                    : text("Готовий (дані клієнта)", "Готов (данные клиента)", "Ready (client state)");
        }
        if (HelperConfig.get().names() || !status.isBlank()) rows.add((HelperConfig.get().names() ? item.name() : "") + (status.isBlank() ? "" : " · " + status));
    }

    private static boolean command(String command) {
        String value = command.strip();
        if (!value.equals("dashhelper") && !value.startsWith("dashhelper ")) return true;
        Minecraft client = Minecraft.getInstance();
        if (!active(client)) {
            message(client, text("Увімкніть FTHelper у світі.", "Включите FTHelper в мире.", "Enable FTHelper in a world."));
            return false;
        }
        if (value.equals("dashhelper reload")) {
            HelperConfig.reloadRegistry();
            message(client, text("Перезавантаження локального реєстру.", "Перезагрузка локального реестра.", "Reloading local item registry."));
        } else if (value.equals("dashhelper inspect")) {
            if (!HelperConfig.get().diagnostics()) {
                message(client, text("Увімкніть діагностику предметів у FTHelper.", "Включите диагностику предметов в FTHelper.", "Enable item diagnostics in FTHelper."));
                return false;
            }
            for (var item : List.of(ItemDetector.inspect(client.player.getMainHandItem()), ItemDetector.inspect(client.player.getOffhandItem()))) {
                if (item.itemId().equals("minecraft:air")) continue;
                message(client, item.name() + " [" + item.itemId() + "] " + item.confidence());
                int shown = 0;
                for (var property : item.properties()) {
                    message(client, property.label() + " = " + property.value() + " [" + property.source() + "]");
                    if (++shown >= 16) break;
                }
            }
        } else message(client, "/dashhelper inspect · /dashhelper reload");
        return false;
    }

    private static void message(Minecraft client, String message) {
        if (client.player != null) client.player.displayClientMessage(Component.literal(message), false);
    }

    public static void pause() {
        clear();
    }

    public static void clear() {
        level = null; main = off = ItemData.empty(); mainSnapshot = offSnapshot = ItemStack.EMPTY;
        registryRevision = -1; nextScan = 0; lastUseTick = Long.MIN_VALUE;
        groupNames.clear(); COOLDOWNS.clear(); RADII.clear(); hud = List.of();
    }
}
