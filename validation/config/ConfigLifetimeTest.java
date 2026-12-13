package com.dash.client.client;

import com.dash.client.client.helper.HelperConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/** Run in a separate test JVM with the validation/helper classpath. No Minecraft instance required. */
public final class ConfigLifetimeTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        var stateField = PauseManager.class.getDeclaredField("STATE");
        stateField.setAccessible(true);
        var state = (AtomicReference<PauseManager.State>) stateField.get(null);
        Path test = Files.createTempDirectory("dash-config-session-");
        Path root = Files.createDirectory(test.resolve("config"));
        DashConfigSession.capture(root);
        require(DashConfigSession.canSave(), "Normal operation blocked");
        state.set(PauseManager.State.PAUSED);
        Path target = DashConfigSession.fileForSave("dash-hud-layout.properties");
        require(target != null && target.getParent().equals(root), "Valid root rejected");
        var data = new Properties();
        data.put("layout", "saved");
        InventoryBindSupport.save(target, data, "Test");
        require(InventoryBindSupport.load(target).equals(data), "Paused save failed");
        HelperConfig.apply(HelperConfig.defaults(true));
        Path helper = root.resolve("dash-helper.json");
        for (int i = 0; i < 100 && !Files.isRegularFile(helper); i++) Thread.sleep(20);
        require(HelperConfig.decode(Files.readString(helper)).enabled(), "Pending helper write lost");
        Files.move(root, test.resolve("prior"));
        require(!DashConfigSession.canSave() && DashConfigSession.fileForSave("dash-helper.json") == null, "Missing directory accepted");
        DashConfigSession.saveOnExit("fixture", () -> { throw new AssertionError("Shutdown wrote after removal"); });
        try {
            InventoryBindSupport.save(target, data, "Test");
            throw new AssertionError("Missing directory accepted by writer");
        } catch (IOException expected) { require(Files.notExists(root), "Recreated missing directory"); }
        Files.createDirectory(root);
        Files.writeString(target, "other");
        Path foreign = Files.writeString(root.resolve("draft.tmp"), "foreign");
        DashConfigSession.discardTemporary(foreign);
        require(Files.readString(foreign).equals("foreign"), "Removed temporary file under replacement root");
        var playlistSave = Playlist.class.getDeclaredMethod("saveOrReport");
        playlistSave.setAccessible(true);
        require(!(boolean) playlistSave.invoke(null), "Playlist write accepted after pause");
        require(!DashConfigSession.canSave(), "New directory accepted under stale path");
        try {
            InventoryBindSupport.save(target, data, "Test");
            throw new AssertionError("Replaced directory accepted");
        } catch (IOException expected) { require(Files.readString(target).equals("other"), "Replacement changed"); }
        state.set(PauseManager.State.ACTIVE);
        require(DashConfigSession.canSave(), "Active session blocked");
        HelperConfig.stopWorker();
        System.out.println("PASS active, paused, queued helper save, missing and replaced config roots");
    }
}
