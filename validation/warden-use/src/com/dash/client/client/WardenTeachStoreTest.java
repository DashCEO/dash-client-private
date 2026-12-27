package com.dash.client.client;

import static com.dash.client.client.WardenStyle.Metric.YAW;
import static com.dash.client.client.WardenStyle.Scene.OPEN;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Pure Java checks against real files. The queue lets the test control completion order. */
public final class WardenTeachStoreTest {
    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("Dash Teach перевірка ");
        try {
            testUpgrade(root);
            testLifecycle(root);
            testFailureRecovery(root);
            testBackgroundWrites(root);
            testInvalidFiles(root);
            System.out.println("WARDEN_TEACH_STORE PASS · recovery, backup, draft, commit, reload, queue, write failure, damaged file");
        } finally {
            try (var entries = Files.list(root)) {
                for (Path entry : entries.toList()) Files.deleteIfExists(entry);
            }
            Files.deleteIfExists(root);
        }
    }

    private static void testUpgrade(Path root) throws IOException {
        Path lesson = root.resolve("Teach1.properties");
        Path backup = root.resolve("Teach1.properties.bak");
        String original = "id=1\nformat=1\ndraft.OPEN.YAW=5,7.75\ndraft.CHEST.BRAKE=2,0.25\n";
        Files.writeString(lesson, original);
        var legacy = reopen(root);
        var draft = legacy.legacyFirstDraft();
        check(draft != null && draft.samples() == 7 && yaw(draft) == 7.75, "recognize old draft");
        Files.writeString(backup, "prior backup");
        expectFailure(legacy.finish(1, draft));
        check(Files.readString(backup).equals("prior backup") && Files.readString(lesson).equals(original)
                && legacy.style(1) == null && legacy.draft(1).samples() == 7, "protect backup and draft on failure");
        Files.delete(backup);
        legacy.finish(1, draft).join();
        var restored = reopen(root);
        check(Files.readString(backup).equals(original) && restored.legacyFirstDraft() == null
                && restored.draft(1) == null && restored.style(1).samples() == 7
                && yaw(restored.style(1)) == 7.75, "one-time migration and exact backup");
        restored.checkpoint(1, sample(11)).join();
        check(reopen(root).legacyFirstDraft() == null && reopen(root).style(1).samples() == 7,
                "never promote unfinished extension");
        Files.delete(lesson);
        Files.delete(backup);
        reopen(root).checkpoint(1, sample(12)).join();
        check(reopen(root).legacyFirstDraft() == null && reopen(root).draft(1).samples() == 1,
                "new interrupted first lesson must stay a draft");
        Files.writeString(lesson, original);
        Path second = root.resolve("Teach2.properties");
        Files.writeString(second, original.replace("id=1", "id=2"));
        check(reopen(root).legacyFirstDraft() == null, "ambiguous old slots left alone");
        Files.delete(second);
        Files.delete(lesson);
    }

    private static void testBackgroundWrites(Path root) {
        try (var io = Executors.newFixedThreadPool(2)) {
            var store = new WardenTeachStore(root, io);
            store.load();
            var data = store.style(3);
            for (int i = 0; i < 6; i++) {
                data.add(WardenStyle.Scene.STAIRS, WardenStyle.Metric.JUMP, 1.25);
                store.checkpoint(3, data);
            }
            data.add(WardenStyle.Scene.CHEST, WardenStyle.Metric.BRAKE, .25);
            var write = store.finish(3, data);
            store.flush();
            check(write.isDone(), "shutdown waits for all queued writes");
            write.join();
        }
        var restored = reopen(root);
        var style = restored.style(3);
        check(restored.draft(3) == null && yaw(style) == 4, "extension preserves prior contexts");
        check(style.count(WardenStyle.Scene.STAIRS, WardenStyle.Metric.JUMP) == 6
                && style.mean(WardenStyle.Scene.CHEST, WardenStyle.Metric.BRAKE, -1) == .25,
                "latest snapshot persisted without counting older snapshots twice");
    }

    private static void testLifecycle(Path root) {
        var tasks = new ArrayDeque<Runnable>();
        var store = new WardenTeachStore(root, tasks::add);
        store.load();
        check(store.nextId() == 1 && store.styleIds().isEmpty() && store.draftIds().isEmpty(), "clean start");
        WardenStyle data = sample(10);
        var first = store.checkpoint(1, data);
        data.add(OPEN, YAW, 20);
        check(!first.isDone() && store.style(1) == null && store.nextId() == 2, "pending checkpoint");
        check(yaw(store.draft(1)) == 10, "copy at enqueue");
        tasks.remove().run();
        first.join();
        var interrupted = reopen(root);
        check(interrupted.style(1) == null && interrupted.draftIds().equals(List.of(1)), "draft only");
        check(yaw(interrupted.draft(1)) == 10, "draft after restart");

        var commit = store.finish(1, data);
        var second = store.checkpoint(1, sample(30));
        check(tasks.size() == 1 && !commit.isDone() && !second.isDone(), "serialized queue");
        tasks.remove().run();
        commit.join();
        check(yaw(store.style(1)) == 15 && yaw(store.draft(1)) == 30, "newer draft survives older save");
        check(reopen(root).draft(1) == null, "commit removes preceding draft on disk");
        tasks.remove().run();
        second.join();
        store.flush();
        var resumed = reopen(root);
        check(yaw(resumed.style(1)) == 15 && yaw(resumed.draft(1)) == 30, "independent saved and draft values");
        resumed.style(1).add(OPEN, YAW, 5);
        resumed.draft(1).add(OPEN, YAW, 5);
        check(yaw(resumed.style(1)) == 15 && yaw(resumed.draft(1)) == 30, "copy on read");
        resumed.finish(1, resumed.draft(1)).join();
        resumed.finish(3, sample(4)).join();
        resumed.finish(2, sample(5)).join();
        var finalState = reopen(root);
        check(finalState.styleIds().equals(List.of(1, 2, 3)) && finalState.draftIds().isEmpty()
                && finalState.nextId() == 4 && yaw(finalState.style(1)) == 30, "resume and ordered style IDs");
    }

    private static void testFailureRecovery(Path root) {
        var deny = new AtomicBoolean();
        var store = new WardenTeachStore(root, Runnable::run, () -> {
            if (deny.get()) throw new IOException("Test write guard");
        });
        store.load();
        store.checkpoint(1, sample(11)).join();
        deny.set(true);
        expectFailure(store.finish(1, sample(12)));
        check(yaw(store.style(1)) == 30 && yaw(store.draft(1)) == 12, "unsaved data available for retry");
        check(yaw(reopen(root).draft(1)) == 11 && yaw(reopen(root).style(1)) == 30, "previous snapshot intact");
        deny.set(false);
        store.finish(1, store.draft(1)).join();
        store.flush();
        check(reopen(root).draft(1) == null && yaw(reopen(root).style(1)) == 12, "successful retry");
        expectFailure(store.finish(0, sample(1)));
        expectFailure(store.checkpoint(1, new WardenStyle()));
        check(yaw(store.style(1)) == 12, "invalid requests preserve saved state");
    }

    private static void testInvalidFiles(Path root) throws IOException {
        var stale = reopen(root);
        var fresh = reopen(root);
        fresh.finish(1, sample(22)).join();
        expectFailure(stale.finish(1, sample(14)));
        check(yaw(reopen(root).style(1)) == 22, "external update preserved");
        Path damaged = root.resolve("Teach2.properties");
        Files.writeString(damaged, "format=99");
        var store = reopen(root);
        check(store.styleIds().equals(List.of(1, 3)) && store.nextId() == 4, "damaged slot reserved");
        expectFailure(store.checkpoint(2, sample(23)));
        check(Files.readString(damaged).equals("format=99"), "damaged file untouched");
        try (var files = Files.list(root)) {
            check(files.noneMatch(file -> file.toString().endsWith(".tmp")), "no staging file left");
        }
    }

    private static WardenTeachStore reopen(Path root) {
        var store = new WardenTeachStore(root, Runnable::run);
        store.load();
        return store;
    }

    private static WardenStyle sample(int value) {
        var style = new WardenStyle();
        style.add(OPEN, YAW, value);
        return style;
    }

    private static double yaw(WardenStyle style) {
        return style.mean(OPEN, YAW, -1);
    }

    private static void expectFailure(CompletableFuture<Void> result) {
        try { result.join(); }
        catch (CompletionException expected) { return; }
        throw new AssertionError("Write unexpectedly succeeded");
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
