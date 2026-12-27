package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionResult;

/** Local Teach lifecycle. Recording, normal Warden routing and saving are mutually exclusive. */
final class WardenTeach {
    private static WardenTeachStore store;
    private static WardenTeach session;
    private static boolean saving;
    private static boolean chooseNextTick;
    private static boolean finishNextTick;
    private static String draftNotice;
    private static boolean pendingSaveWarning;
    private static String status = "";
    private final int id;
    private final LocalPlayer owner;
    private final ClientLevel level;
    private final WardenStyle data;
    private final WardenObserver observer;
    private final long initialSamples;
    private final boolean resumed;
    private long lastCheckpoint;
    private int ticks;
    private boolean warned;
    private CompletableFuture<Void> checkpoint = CompletableFuture.completedFuture(null);

    private WardenTeach(Minecraft client, int id, WardenStyle data, boolean resumed) {
        this.id = id;
        this.owner = client.player;
        this.level = client.level;
        this.data = data;
        this.resumed = resumed;
        initialSamples = lastCheckpoint = data.samples();
        observer = new WardenObserver(owner, data);
    }

    static void register() {
        store = new WardenTeachStore(FabricLoader.getInstance().getConfigDir().resolve("dash-warden-teach"),
                Util.ioPool(), DashConfigSession::checkWrite);
        store.load();
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClientSide() && session != null && player == session.owner && world == session.level)
                session.observer.clicked(Minecraft.getInstance(), hit);
            return InteractionResult.PASS;
        });
    }

    static boolean active() { return session != null; }
    static boolean saving() { return saving; }
    static String status() { return status; }
    static List<Integer> styleIds() { return store == null ? List.of() : store.styleIds(); }
    static List<Integer> draftIds() { return store == null ? List.of() : store.draftIds(); }
    static int nextId() { return store.nextId(); }
    static WardenStyle style(int id) { return id <= 0 || store == null ? null : store.style(id); }

    static void recoverFirstDraft() {
        if (store == null || saving || active() || SaveMode.isPaused()) return;
        WardenStyle draft = store.legacyFirstDraft();
        if (draft != null) save(1, draft, true);
    }

    static boolean handle(String[] args) {
        if (!args[0].equalsIgnoreCase("ai") || args.length < 2) return false;
        if (args.length == 2 && args[1].equalsIgnoreCase("stop")) {
            if (!setActive(false)) {
                if (saving) say(status);
                else if (!draftIds().isEmpty() && !WardenModule.isRunning()) finishNextTick = true;
                else say(text("Teach не записує", "Teach не записывает", "Teach is not recording"));
            }
            return true;
        }
        if (!args[1].equalsIgnoreCase("teach")) return false;
        boolean warden = args.length == 3 && (args[2].equalsIgnoreCase("Warden") || args[2].equalsIgnoreCase("AutoWarden"))
                || args.length == 4 && args[2].equalsIgnoreCase("Auto") && args[3].equalsIgnoreCase("Warden");
        if (!warden) return false;
        if (active() || saving()) say(status);
        else setActive(true);
        return true;
    }

    static boolean setActive(boolean enabled) {
        if (saving) return false;
        finishNextTick = false;
        if (!enabled) {
            chooseNextTick = false;
            if (session == null) return false;
            session.end(true);
            return true;
        }
        Minecraft client = Minecraft.getInstance();
        if (!ready(client) || active() || chooseNextTick) return false;
        if (WardenModule.isRunning()) WardenModule.stop(client);
        if (styleIds().isEmpty() && draftIds().isEmpty()) begin(nextId(), false);
        else if (client.screen instanceof ChatScreen) chooseNextTick = true;
        else client.setScreen(new WardenTeachScreen(client.screen));
        return true;
    }

    private static boolean ready(Minecraft client) {
        return !SaveMode.isPaused() && client.player != null && client.level != null
                && client.getConnection() != null && client.player.isAlive() && !client.player.isSpectator();
    }

    static void begin(int id, boolean resumeDraft) {
        Minecraft client = Minecraft.getInstance();
        if (!ready(client) || active() || saving || id <= 0 || resumeDraft != draftIds().contains(id)) return;
        WardenStyle data = resumeDraft ? store.draft(id) : style(id);
        if (data == null && id != nextId()) return;
        if (WardenModule.isRunning()) WardenModule.stop(client);
        chooseNextTick = false;
        draftNotice = null;
        if (client.screen != null) client.setScreen(null);
        session = new WardenTeach(client, id, data == null ? new WardenStyle() : data, resumeDraft);
        status = "Teach" + id + text(" · запис", " · запись", " · recording");
        say(status + " · /ai stop");
        if (DashClientClient.wardenInputAssisted())
            say(text("Вимкни Aim Assist і Packet Fly для запису руху",
                    "Выключи Aim Assist и Packet Fly для записи движения",
                    "Turn off Aim Assist and Packet Fly to record movement"));
    }

    static void tick(Minecraft client) {
        if (draftNotice != null && ready(client) && client.screen == null && client.gui != null) {
            say(draftNotice);
            draftNotice = null;
        }
        if (finishNextTick) {
            finishNextTick = false;
            if (ready(client) && client.screen == null && !active() && !saving && !WardenModule.isRunning())
                client.setScreen(WardenTeachScreen.finishDraft());
        }
        if (pendingSaveWarning && client.player != null && client.gui != null) {
            pendingSaveWarning = false;
            say(status);
        }
        if (chooseNextTick) {
            chooseNextTick = false;
            if (ready(client) && client.screen == null) client.setScreen(new WardenTeachScreen(null));
        }
        WardenTeach current = session;
        if (current == null) return;
        if (!ready(client) || client.player != current.owner || client.level != current.level || WardenModule.isRunning()) {
            interrupt();
            return;
        }
        try {
            current.observer.tick(client);
            if (++current.ticks % 100 == 0 && current.data.samples() != current.lastCheckpoint && current.checkpoint.isDone()) {
                current.lastCheckpoint = current.data.samples();
                current.checkpoint = store.checkpoint(current.id, current.data);
                current.checkpoint.whenCompleteAsync((unused, error) -> {
                    if (error != null && session == current && !current.warned) {
                        current.warned = true;
                        say(text("Помилка запису чернетки", "Ошибка записи черновика", "Could not save draft"));
                        LogUtils.getLogger().warn("Auto Warden draft write failed", error);
                    }
                }, client);
            }
        } catch (RuntimeException error) {
            LogUtils.getLogger().warn("Auto Warden Teach interrupted", error);
            interrupt();
            say(text("Teach перервано", "Teach прерван", "Teach interrupted"));
        }
    }

    static void opened(Minecraft client, int id) {
        if (session != null) session.observer.opened(client, id);
    }

    static void correction() {
        if (session != null) session.observer.reset();
    }

    static void interrupt() {
        chooseNextTick = false;
        finishNextTick = false;
        if (session != null) session.end(false);
    }

    static void finishDraft(int id) {
        Minecraft client = Minecraft.getInstance();
        if (!ready(client) || !(client.screen instanceof WardenTeachScreen)
                || active() || saving || WardenModule.isRunning()) return;
        var draft = store.draft(id);
        if (draft == null || draft.empty()) return;
        draftNotice = null;
        client.setScreen(null);
        save(id, draft, true);
    }

    static void shutdown() {
        interrupt();
        store.flush();
    }

    private void end(boolean commit) {
        session = null;
        observer.reset();
        if (data.samples() == initialSamples && !(commit && resumed)) {
            status = "Teach" + id + text(" · немає нових прикладів", " · нет новых примеров", " · no new samples");
            if (commit) say(status);
            return;
        }
        save(id, data, commit);
    }

    private static void save(int slot, WardenStyle data, boolean commit) {
        String name = "Teach" + slot;
        saving = true;
        status = name + text(" · збереження…", " · сохранение…", " · saving…");
        var profile = commit ? store.finish(slot, data) : store.checkpoint(slot, data);
        var result = commit ? WardenSettings.selectAfterSave(slot, profile) : profile;
        result.whenCompleteAsync((unused, error) -> {
            saving = false;
            if (error != null) {
                LogUtils.getLogger().warn("Auto Warden Teach{} write failed", slot, error);
                status = name + (profile.isCompletedExceptionally()
                        ? text(" · не вдалося записати. Продовж чернетку через /ai teach Warden і повтори /ai stop",
                                " · ошибка записи. Продолжи черновик через /ai teach Warden и повтори /ai stop",
                                " · save failed. Resume the draft with /ai teach Warden and retry /ai stop")
                        : text(" · стиль збережено. Не вдалося записати вибір. Вибери стиль у меню ще раз",
                                " · стиль сохранён. Не удалось записать выбор. Выбери стиль в меню ещё раз",
                                " · style saved. Selection failed. Select the style again in the menu"));
                if (Minecraft.getInstance().player == null) pendingSaveWarning = true;
                else say(status);
            } else {
                status = name + (commit ? text(" · збережено й вибрано", " · сохранено и выбрано", " · saved and selected")
                        : text(" · чернетка", " · черновик", " · draft"));
                if (commit) say(status);
                else draftNotice = status + text(" · /ai stop — зберегти й вибрати, /ai teach Warden — продовжити",
                        " · /ai stop — сохранить и выбрать, /ai teach Warden — продолжить",
                        " · /ai stop to save and select, /ai teach Warden to resume");
            }
        }, Minecraft.getInstance());
    }

    private static void say(String message) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null && client.gui != null)
            client.gui.getChat().addMessage(Component.literal("[Auto Warden] " + message));
    }
}
