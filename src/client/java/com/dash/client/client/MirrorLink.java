package com.dash.client.client;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Single-use private LAN invitation. Display frames and fixed-size game input use separate keys. */
final class MirrorLink implements AutoCloseable {
    static final int MAX_FRAME = 1 << 20;
    private static final byte[] SCENE_RESET = {44, 1};
    private static final int INPUT_BYTES = 12;
    private static final long INPUT_TTL = TimeUnit.MILLISECONDS.toNanos(350);
    private static final int TAG = 16;
    private static final int HELLO_MS = 3000;
    private static final int TIMEOUT_MS = 10_000;
    private static final int MAGIC = 0x444D5231; // DMR1
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(5);
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final ArrayBlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(8);
    private record GameInput(byte[] data, long timestamp) {
        boolean fresh() { return System.nanoTime() - timestamp < INPUT_TTL; }
    }
    private record SessionKeys(SecretKeySpec display, SecretKeySpec input) {}
    private final ArrayBlockingQueue<GameInput> inputs = new ArrayBlockingQueue<>(8);
    private final boolean hosting;
    private final boolean scene;
    private final Thread worker;
    private volatile Thread reader;
    private volatile ServerSocket listener;
    private volatile Socket peer;
    private volatile long writingSince;
    private volatile String invitation, failure;
    private volatile boolean paired;

    static MirrorLink host(Inet4Address bind, int port) throws IOException {
        if (!privateAddress(bind) || port < 0 || port > 65535) throw new IOException("ADDRESS");
        return new MirrorLink(new InetSocketAddress(bind, port), null, false);
    }

    static MirrorLink hostScene(Inet4Address bind, int port) throws IOException {
        if (!privateAddress(bind) || port < 0 || port > 65535) throw new IOException("ADDRESS");
        return new MirrorLink(new InetSocketAddress(bind, port), null, true);
    }

    static MirrorLink join(String invite) throws IOException {
        return join(invite, false);
    }

    static MirrorLink joinScene(String invite) throws IOException {
        return join(invite, true);
    }

    private static MirrorLink join(String invite, boolean scene) throws IOException {
        if (invite == null || invite.length() > 100) throw new IOException("INVITE");
        String[] parts = invite.trim().split(":", -1);
        if (parts.length != 4 || !parts[0].equals(scene ? "lan2" : "dash1") || parts[3].length() != 43)
            throw new IOException("INVITE");
        String[] octets = parts[1].split("\\.", -1);
        if (octets.length != 4) throw new IOException("INVITE");
        byte[] address = new byte[4];
        for (int i = 0; i < 4; i++) address[i] = (byte)number(octets[i], 255);
        int port = number(parts[2], 65535);
        InetAddress host = InetAddress.getByAddress(address); // no name service or proxy resolution
        if (!privateAddress(host) || port == 0) throw new IOException("ADDRESS");
        byte[] key;
        try {
            key = Base64.getUrlDecoder().decode(parts[3]);
        } catch (IllegalArgumentException bad) {
            throw new IOException("INVITE");
        }
        if (key.length != 32 || !ENCODER.encodeToString(key).equals(parts[3])) throw new IOException("INVITE");
        return new MirrorLink(new InetSocketAddress(host, port), key, scene);
    }

    private static int number(String s, int max) throws IOException {
        if (s.isEmpty() || s.length() > 5 || s.length() > 1 && s.charAt(0) == '0') throw new IOException("INVITE");
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') throw new IOException("INVITE");
            n = n * 10 + c - '0';
        }
        if (n > max) throw new IOException("INVITE");
        return n;
    }

    private static boolean privateAddress(InetAddress address) {
        return address instanceof Inet4Address && (address.isLoopbackAddress() || address.isSiteLocalAddress());
    }

    private MirrorLink(InetSocketAddress address, byte[] key, boolean scene) {
        hosting = key == null;
        this.scene = scene;
        worker = Thread.ofPlatform().daemon().name(hosting ? "Dash mirror host" : "Dash mirror viewer")
                .unstarted(() -> run(address, key));
        worker.start();
    }

    String invite() { return failure == null && !paired ? invitation : null; }
    boolean connected() { return failure == null && paired; }
    String failure() { return failure; }

    boolean send(byte[] frame) {
        if (!hosting || !connected() || frame == null || frame.length == 0 || frame.length > MAX_FRAME
                || frames.remainingCapacity() == 0) return false;
        return frames.offer(frame.clone()) && connected();
    }

    boolean sendTerrain(byte[] column) {
        // Leave room for the next pose (including F8) and hotbar even on a slow LAN.
        // LanTerrain retries columns whose offer was refused.
        return scene && frames.remainingCapacity() > 2 && send(column);
    }

    static boolean isReset(byte[] frame) { return Arrays.equals(SCENE_RESET, frame); }

    boolean resetScene() {
        if (!hosting || !scene || !connected()) return false;
        // Only unsent snapshots can be discarded. The writer keeps its normal order.
        frames.clear();
        return send(SCENE_RESET);
    }

    byte[] poll() { return !hosting && connected() ? frames.poll() : null; }

    boolean sendInput(byte[] input) {
        if (hosting || !connected() || input == null || input.length != INPUT_BYTES) return false;
        return inputs.offer(new GameInput(input.clone(), System.nanoTime())) && connected();
    }

    byte[] pollInput() {
        if (!hosting || !connected()) return null;
        GameInput next;
        while ((next = inputs.poll()) != null) if (next.fresh()) return next.data();
        return null;
    }

    private void run(InetSocketAddress address, byte[] key) {
        try {
            if (failure != null) return;
            SecureRandom random = new SecureRandom();
            if (hosting) {
                key = new byte[32];
                random.nextBytes(key);
            }
            if (hosting) listen(address, key, random);
            else {
                try (Socket socket = new Socket(Proxy.NO_PROXY)) {
                    peer = socket;
                    if (failure != null) return;
                    socket.connect(address, HELLO_MS);
                    var session = authenticate(socket, key, random);
                    if (session == null) { end("AUTH"); return; }
                    Arrays.fill(key, (byte)0);
                    exchange(socket, session);
                }
            }
        } catch (GeneralSecurityException unavailable) {
            end("SECURITY");
        } catch (IOException | InterruptedException | RuntimeException stopped) {
            end(paired ? "DISCONNECTED" : hosting ? "BIND" : peer != null && peer.isConnected() ? "AUTH" : "CONNECT");
        } finally {
            if (key != null) Arrays.fill(key, (byte)0);
            end("DISCONNECTED");
        }
    }

    private void listen(InetSocketAddress address, byte[] key, SecureRandom random)
            throws IOException, GeneralSecurityException, InterruptedException {
        try (ServerSocket server = new ServerSocket()) {
            listener = server;
            if (failure != null) return;
            server.bind(address, 2);
            server.setSoTimeout(1000);
            long expires = System.nanoTime() + LIFETIME;
            invitation = (scene ? "lan2:" : "dash1:") + address.getAddress().getHostAddress() + ":" + server.getLocalPort()
                    + ":" + ENCODER.encodeToString(key);
            while (failure == null && System.nanoTime() - expires < 0) {
                Socket candidate;
                try {
                    candidate = server.accept();
                } catch (SocketTimeoutException idle) {
                    continue;
                }
                try (candidate) {
                    peer = candidate;
                    if (failure != null) return;
                    SessionKeys session = null;
                    if (privateAddress(candidate.getInetAddress())) {
                        try {
                            session = authenticate(candidate, key, random);
                        } catch (IOException incomplete) {
                            // An incomplete invite cannot consume the host's single pairing slot.
                        }
                    }
                    if (session != null && System.nanoTime() - expires < 0) {
                        release(server);
                        invitation = null;
                        Arrays.fill(key, (byte)0);
                        exchange(candidate, session);
                        return;
                    }
                }
                Thread.sleep(250); // bounded retry rate, including malformed connects
            }
            end("EXPIRED");
        }
    }

    private static byte[] derive(byte[] key, byte[] transcript, String role) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        mac.update(role.getBytes(StandardCharsets.US_ASCII));
        return mac.doFinal(transcript);
    }

    private void readUntil(Socket socket, byte[] dst, long deadline) throws IOException {
        int offset = 0;
        while (offset < dst.length) {
            long now = System.nanoTime();
            long since = writingSince;
            if (since != 0 && now - since > TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)) {
                end("BACKPRESSURE");
                throw new SocketTimeoutException();
            }
            long remaining = deadline - now;
            if (remaining <= 0) throw new SocketTimeoutException();
            socket.setSoTimeout((int) TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
            int got = socket.getInputStream().read(dst, offset, dst.length - offset);
            if (got < 0) throw new EOFException();
            offset += got;
        }
    }

    // A fresh nonce from each endpoint binds both proofs and the per-direction traffic keys.
    private SessionKeys authenticate(Socket socket, byte[] key, SecureRandom random)
            throws IOException, GeneralSecurityException {
        socket.setTcpNoDelay(true);
        byte[] hello = new byte[36], challenge = new byte[32], proof = new byte[32];
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HELLO_MS);
        var out = socket.getOutputStream();
        int expectedProtocol = scene ? 0x4C414E32 : MAGIC;
        if (hosting) {
            random.nextBytes(hello);
            ByteBuffer.wrap(hello).putInt(expectedProtocol);
            out.write(hello);
            readUntil(socket, challenge, deadline);
        } else {
            readUntil(socket, hello, deadline);
            if (ByteBuffer.wrap(hello).getInt() != expectedProtocol) return null;
            random.nextBytes(challenge);
            out.write(challenge);
        }
        byte[] transcript = ByteBuffer.allocate(68).put(hello).put(challenge).array();
        if (!hosting) out.write(derive(key, transcript, "viewer"));
        readUntil(socket, proof, deadline);
        if (!MessageDigest.isEqual(proof, derive(key, transcript, hosting ? "viewer" : "host"))) return null;
        if (hosting) out.write(derive(key, transcript, "host"));
        return new SessionKeys(new SecretKeySpec(derive(key, transcript, "display"), "AES"),
                new SecretKeySpec(derive(key, transcript, "game-input"), "AES"));
    }

    private void exchange(Socket socket, SessionKeys keys)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (failure != null) return;
        paired = true;
        reader = Thread.ofPlatform().daemon().name("Dash mirror reader").start(() -> {
            try {
                receive(socket, hosting ? keys.input() : keys.display());
            } catch (AEADBadTagException badFrame) {
                end("PROTOCOL");
            } catch (GeneralSecurityException unavailable) {
                end("SECURITY");
            } catch (IOException | InterruptedException | RuntimeException stopped) {
                end("DISCONNECTED");
            }
        });
        transmit(socket, hosting ? keys.display() : keys.input());
    }

    private static byte[] crypt(int mode, SecretKeySpec key, long sequence, byte[] data)
            throws GeneralSecurityException {
        if (sequence < 0) throw new GeneralSecurityException();
        byte[] nonce = ByteBuffer.allocate(12).putInt(MAGIC).putLong(sequence).array();
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(mode, key, new GCMParameterSpec(TAG * 8, nonce));
        int length = data.length + (mode == Cipher.ENCRYPT_MODE ? TAG : 0);
        aes.updateAAD(ByteBuffer.allocate(4).putInt(length).array());
        return aes.doFinal(data);
    }

    private void transmit(Socket socket, SecretKeySpec session)
            throws IOException, GeneralSecurityException, InterruptedException {
        var out = new DataOutputStream(socket.getOutputStream());
        long sequence = 0;
        byte[] heartbeat = new byte[0];
        while (failure == null) {
            byte[] frame;
            if (hosting) {
                frame = frames.poll(2, TimeUnit.SECONDS);
            } else {
                GameInput next = inputs.poll(2, TimeUnit.SECONDS);
                frame = next != null && next.fresh() ? next.data() : null;
            }
            byte[] body = crypt(Cipher.ENCRYPT_MODE, session, sequence++, frame == null ? heartbeat : frame);
            writingSince = System.nanoTime();
            out.writeInt(body.length);
            out.write(body);
            writingSince = 0;
        }
    }

    private void receive(Socket socket, SecretKeySpec session)
            throws IOException, GeneralSecurityException, InterruptedException {
        long sequence = 0;
        byte[] header = new byte[4];
        long window = System.nanoTime();
        int count = 0;
        while (failure == null) {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
            readUntil(socket, header, deadline);
            int size = ByteBuffer.wrap(header).getInt();
            if (size < TAG || size > MAX_FRAME + TAG || hosting && size != TAG && size != TAG + INPUT_BYTES) {
                end("PROTOCOL");
                return;
            }
            long now = System.nanoTime();
            if (now - window >= TimeUnit.SECONDS.toNanos(1)) {
                window = now;
                count = 0;
            }
            if (++count > (hosting ? 240 : 1024)) { end("PROTOCOL"); return; }
            byte[] body = new byte[size];
            readUntil(socket, body, deadline);
            byte[] frame = crypt(Cipher.DECRYPT_MODE, session, sequence++, body);
            if (frame.length == 0) continue; // authenticated heartbeat
            if (hosting) {
                // Slow ticks must not build up a delayed sequence of movement inputs.
                GameInput next = new GameInput(frame, System.nanoTime());
                if (!inputs.offer(next)) {
                    inputs.poll();
                    inputs.offer(next);
                }
            } else {
                if (scene && isReset(frame)) frames.clear();
                if (!frames.offer(frame, 5, TimeUnit.SECONDS)) {
                    end("BACKPRESSURE");
                    return;
                }
            }
        }
    }

    private static void release(Closeable resource) {
        if (resource != null) {
            try { resource.close(); } catch (IOException ignored) { }
        }
    }

    private void end(String reason) {
        synchronized (this) {
            if (failure != null) return;
            failure = reason;
            invitation = null;
        }
        release(listener);
        release(peer);
        if (worker != Thread.currentThread()) worker.interrupt();
        Thread receiving = reader;
        if (receiving != null && receiving != Thread.currentThread()) receiving.interrupt();
        frames.clear();
        inputs.clear();
    }

    @Override public void close() { end("CLOSED"); }
}
