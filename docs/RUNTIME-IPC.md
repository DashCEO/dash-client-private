# Loader ↔ Runtime initialization receipt

The native Loader installs a verified JAR into a selected Fabric instance and waits for an authenticated receipt from the newly started Minecraft JVM. `LoaderRuntimeBridge` registers after Dash's existing initialization and starts its background operation on Fabric `CLIENT_STARTED`, once the client window exists. It does not modify gameplay or Pause.

## Protocol v1

The current-user native session creates `<gameDirectory>/.dash-loader/launch-session.json` with schema `1`, application `DashClientLoader`, a 32-character lowercase hexadecimal `sessionId`, a 32-byte hexadecimal `secret`, `expiresUnix`, canonical `gameDirectory`, native `loaderPid`, and this exact pipe name:

```text
\\.\pipe\DashClient.Runtime.v1.<sessionId>
```

The Runtime reads only the intent in its own Fabric game directory, with a limit of 8 KiB. It rejects redirected intent locations, missing/duplicate/unsupported fields, wrong JSON types, expired sessions, lifetimes exceeding ten minutes, unavailable loader processes and a different game directory.

The server sends an ASCII LF-terminated JSON object with numeric schema `1` and a fresh 64-character lowercase hexadecimal `challenge`. The Runtime replies with one LF-terminated JSON object containing:

- `payload`: Base64 of UTF-8 JSON.
- `mac`: lowercase HMAC-SHA256, using the decoded intent secret, over the ASCII bytes `DashRuntime-v1\n<challenge>\n<payload>`.

Payload keys are exactly `schema`, `sessionId`, `pid`, `gameDirectory`, `minecraftVersion`, `fabricLoader`, `runtimeVersion`, `runtimeSha256`, `javaMajor`, `javaArchitecture` and `initialized`. The Runtime obtains these values from the current process, canonical Fabric game directory, actual Fabric mod metadata, JVM properties and the physical Dash JAR's SHA-256. A source-directory/development classpath is not accepted as an installed JAR. The native side validates the actual named-pipe peer process and receipt against its selected instance and installed release.

The decoded payload is limited to 6 KiB, and every pipe line to 8 KiB including LF. No command or file path supplied through this protocol is executed. There is no native acknowledgment frame; the Loader reaches Ready only after native verification succeeds.

## Lifecycle and failure behavior

Hashing and intent reads run on one bounded daemon worker. Windows named-pipe I/O uses `AsynchronousFileChannel` with one bounded daemon I/O executor. Each handshake has a ten-second deadline; a separate daemon watchdog requests cancellation after twenty seconds for the overall task. Pending pipe futures are canceled and the channel closes, including when a peer connects but sends nothing. Hashing checks cancellation between bounded reads. Minecraft's render thread does not wait for the handshake. Shutdown requests cancellation without performing pipe I/O on the render thread. Failed handshakes report a bounded reason without logging secret material or the raw intent. An absent intent is normal and does not prevent Dash from operating.

The native session removes its one-use intent after success or destruction. The temporary IPC secret is unrelated to Minecraft account credentials. Authentication remains with the selected launcher. This receipt confirms local Runtime initialization within the trusted local application environment; it is not an absolute defense against a compromised JVM or operating system.

## Actual validation — 2026-12-12

`validation/launch/run-protocol.ps1` compiled the production bridge with `--release 21` on Java 25. Its 22 assertions passed for intent identity/type/size/path/expiry checks, duplicate/trailing JSON rejection and an independently generated .NET HMAC golden vector. Real Windows current-user named-pipe transport between .NET `NamedPipeServerStream` and Java `AsynchronousFileChannel` passed a valid cross-language HMAC response, malformed-challenge rejection, cancellation of a blocked read and the production handshake's own ten-second timeout. The blocked-read tests verify real operating-system cancellation, rather than relying on thread interruption alone.

`validation/launch/run-minecraft-jar.ps1` then launched the physical **Dash Client 1.0.34** release JAR normally inside an isolated Minecraft **1.21.11**, Fabric Loader **0.19.5**, Java **25 x64** instance. The final asynchronous-I/O build was accepted by the native verifier for actual Java process **29192**, matching the installed JAR:

```text
c8532d316d0a6d7896f2c1df63db61d55ae5f4dc3713e5672e187557ddaa00cd
```

The Runtime logged its initialized receipt, native output reported `runtime-confirmed` and `verified:true`, the one-use intent was removed, and the test client exited with code 0 after an ordinary startup observation period. The installed JAR hash matched the release artifact, and its bytecode contains `AsynchronousFileChannel`. Test logs and receipt are retained locally under `validation/launch/`. Multiplayer was disabled, only cached genuine game dependencies/assets were used, and no launcher account/token store was read or copied.

The first fixture invocation encountered the old launch script's unsigned-script restriction. The fixture was made self-contained; neither that file nor Windows execution policy was changed. An immediate-window-close startup iteration produced a native FreeType `FT_Load_Glyph` crash while asynchronous font loading was still active. Its crash report and logs are preserved; font/rendering code was not changed as part of this bridge. The final fixture observes startup completion and checks the actual JVM exit code. External authentication warnings from the deliberately isolated test session are retained in its logs. These results do not substitute for the separate supported-launcher end-to-end checks.
