package com.dash.client.client;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Loopback only. Neither a Minecraft login nor an external network is used. */
public final class MirrorLinkChecks {
    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void await(BooleanSupplier check, String reason) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!check.getAsBoolean()) {
            require(System.nanoTime() < end, reason);
            Thread.sleep(5);
        }
    }

    private static String invitation(MirrorLink host) throws InterruptedException {
        await(() -> host.invite() != null || host.failure() != null, "bind");
        require(host.failure() == null && host.invite().startsWith("dash1:127.0.0.1:"), "literal IPv4");
        return host.invite();
    }

    private static void reject(String text) throws Exception {
        try {
            MirrorLink.join(text).close();
            throw new AssertionError("invalid invitation accepted");
        } catch (IOException expected) {
            require(List.of("ADDRESS", "INVITE").contains(expected.getMessage()), "short error code");
        }
    }

    private static boolean running() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && thread.getName().startsWith("Dash mirror "));
    }

    public static void main(String[] args) throws Exception {
        var loopback = (Inet4Address) InetAddress.getByAddress(new byte[]{127,0,0,1});
        try (var host = MirrorLink.hostScene(loopback, 0)) {
            await(() -> host.invite() != null, "scene invitation");
            String code = host.invite();
            require(code.startsWith("lan2:"), "different scene protocol");
            reject(code);
            try (var scene = MirrorLink.joinScene(code)) {
                await(() -> scene.connected() && host.connected(), "scene pairing");
                require(host.invite() == null, "single use");
                require(host.send(new byte[]{41, 1, 2}), "scene frame");
                await(() -> Arrays.equals(scene.poll(), new byte[]{41, 1, 2}), "received scene");
                require(!scene.resetScene() && !scene.sendTerrain(new byte[]{42}), "only host can publish");
                for (int i = 0; i < 3; i++) require(host.sendTerrain(new byte[]{42,0}), "old world column");
                require(host.resetScene() && host.send(new byte[]{41,7}) && host.sendTerrain(new byte[]{42,7}),
                        "world reset, pose, column order");
                await(() -> MirrorLink.isReset(scene.poll()), "missing world boundary");
                for (byte kind : new byte[]{41,42}) {
                    var received = new byte[1][];
                    await(() -> (received[0] = scene.poll()) != null, "missing post-reset frame");
                    require(Arrays.equals(received[0], new byte[]{kind,7}), "stale data after world change");
                }
                byte[] terrain = new byte[MirrorLink.MAX_FRAME];
                boolean saturated = false;
                for (int i = 0; i < 128; i++) if (!host.sendTerrain(terrain)) { saturated = true; break; }
                require(saturated && host.send(new byte[]{41}) && host.send(new byte[]{43}),
                        "terrain must leave two slots free for pose and hotbar");
                System.out.println("PASS LAN reset order and reserved slots under terrain backpressure");
            }
        }
        for (byte[] wrongBind : List.of(new byte[4], new byte[]{(byte)192, 0, 2, 1})) {
            try {
                MirrorLink.host((Inet4Address)InetAddress.getByAddress(wrongBind), 0).close();
                throw new AssertionError("invalid bind accepted");
            } catch (IOException expected) {
                require("ADDRESS".equals(expected.getMessage()), "invalid bind code");
            }
        }
        reject(null);
        reject("");
        reject("x".repeat(101));
        try (var host = MirrorLink.host(loopback, 0)) {
            String code = invitation(host);
            int port = Integer.parseInt(code.split(":")[2]);
            for (String invalid : List.of("0.0.0.0", "hostname", "8.8.8.8", "192.0.2.1", "172.32.0.1",
                    "172.15.0.1", "192.169.0.1", "169.254.0.1", "224.0.0.1", "255.255.255.255", "10.1.1.256",
                    "127.1", "127.0.0.01", "127.0.0.-1", "::1", "localhost", "192.168.0.1:42"))
                reject(code.replace("127.0.0.1", invalid));
            for (String invalid : List.of("0", "01", "-1", "+1", "65536", "655360", ""))
                reject(code.replace(":" + port + ":", ":" + invalid + ":"));
            reject(code.substring(0, code.length() - 1));
            reject(code + "@");
            require(!host.send(new byte[]{1}) && host.poll() == null && host.pollInput() == null, "pending link");
            try (var busy = MirrorLink.host(loopback, port)) {
                await(() -> busy.failure() != null, "duplicate port timeout");
                require("BIND".equals(busy.failure()), "duplicate port");
            }
            try (var incomplete = new Socket(loopback, port)) {
                incomplete.setSoTimeout(2000);
                require(incomplete.getInputStream().read() != -1, "challenge");
            }
            int keyStart = code.lastIndexOf(':') + 1;
            String wrong = code.substring(0, keyStart) + (code.charAt(keyStart) == 'A' ? 'B' : 'A')
                    + code.substring(keyStart + 1);
            try (var invalid = MirrorLink.join(wrong)) {
                await(() -> invalid.failure() != null, "bad invitation timeout");
                require("AUTH".equals(invalid.failure()), "wrong invitation");
                require(!host.connected() && code.equals(host.invite()), "host reusable after malformed peer");
            }
            try (var viewer = MirrorLink.join("  " + code + "\n")) {
                await(() -> viewer.connected() && host.connected(), "pair");
                require(host.invite() == null && viewer.invite() == null, "invitation consumed");
                try (var second = MirrorLink.join(code)) {
                    await(() -> second.failure() != null, "second viewer refused");
                    require(!second.connected() && host.connected() && viewer.connected(), "only one viewer");
                }
                require(!viewer.send(new byte[]{1}) && host.poll() == null && !host.sendInput(new byte[12])
                        && viewer.pollInput() == null, "direction checks");
                require(!viewer.sendInput(null) && !viewer.sendInput(new byte[0]) && !viewer.sendInput(new byte[11])
                        && !viewer.sendInput(new byte[13]), "input limits");
                require(!host.send(null) && !host.send(new byte[0]) && !host.send(new byte[MirrorLink.MAX_FRAME+1]),
                        "frame limits");
                byte[] test = new byte[MirrorLink.MAX_FRAME];
                for (int i = 0; i < test.length; i++) test[i] = (byte)i;
                byte[] first = test.clone();
                byte[] movement = new byte[12];
                movement[0] = 9;
                byte[] expectedInput = movement.clone();
                require(host.send(test), "send");
                require(viewer.sendInput(movement), "game input");
                movement[0] = 5;
                require(viewer.sendInput(movement), "second game input");
                for (byte[] expected : List.of(expectedInput, movement)) {
                    byte[][] received = new byte[1][];
                    await(() -> (received[0] = host.pollInput()) != null, "wait for game input");
                    require(Arrays.equals(expected, received[0]), "game input FIFO or copy");
                }
                Arrays.fill(test, (byte)12);
                require(host.send(new byte[]{2}) && host.send(new byte[]{3}), "send queue");
                for (byte[] expected : List.of(first, new byte[]{2}, new byte[]{3})) {
                    byte[][] received = new byte[1][];
                    await(() -> (received[0] = viewer.poll()) != null, "wait for received frame");
                    require(Arrays.equals(expected, received[0]), "FIFO or copy");
                }
                for (int n = 0; n < 16; n++) {
                    movement[1] = (byte)n;
                    await(() -> viewer.sendInput(movement), "queued input");
                }
                Thread.sleep(100);
                int incoming = 0;
                byte[] newest = null;
                for (byte[] next = host.pollInput(); next != null; next = host.pollInput()) {
                    newest = next;
                    incoming++;
                }
                require(incoming <= 8 && Arrays.equals(newest, movement), "newest bounded inputs");
                require(viewer.sendInput(movement), "stale input");
                Thread.sleep(2300);
                require(host.connected() && viewer.connected() && viewer.poll() == null && host.pollInput() == null,
                        "idle heartbeat and expired input");
            }
            await(() -> host.failure() != null, "host peer EOF");
            require(!host.connected() && !host.send(new byte[]{1}), "closed writer");
        }
        var host = MirrorLink.host(loopback, 0);
        try (var viewer = MirrorLink.join(invitation(host))) {
            await(() -> viewer.connected() && host.connected(), "second pair");
            boolean backpressure = false;
            byte[] frame = new byte[MirrorLink.MAX_FRAME];
            for (int i = 0; i < 128; i++) {
                if (!host.send(frame)) { backpressure = true; break; }
            }
            require(backpressure && host.connected(), "bounded writer queue");
            host.close();
            await(() -> viewer.failure() != null, "viewer shutdown");
            require(!viewer.connected() && viewer.poll() == null && !viewer.sendInput(new byte[12]), "closed reader");
        } finally {
            host.close();
        }
        for (int i = 0; i < 8; i++) MirrorLink.host(loopback, 0).close();
        await(() -> !running(), "orphan daemon");
        System.out.println("PASS MirrorLink loopback, invite validation, single viewer, pairing retry, 1 MiB frame, FIFO, 12-byte game input, expired input, idle, disconnect, bounded queues and cleanup");
    }
}
