# Actual RadiusVisualizer validation — 2026-12-13

The separate radius test mod ran against genuine Minecraft **1.21.11**, Fabric Loader **0.19.5**, Java **25 x64**, LWJGL and Dash's existing Glintwein renderer. It created only its own unpublished flat singleplayer world and private configuration directory. No user game, public server or launcher account store was used.

| Check | Observed result |
| --- | --- |
| Standalone test source compilation | `javac --release 21`, passed against actual Minecraft/Fabric classpath and the production module. |
| Full real-client run | `BUILD SUCCESSFUL in 39s`, game/Gradle exit **0**, `success=true`, **496 runtime assertions**. |
| Actual JVM restart | Second independent JVM: `BUILD SUCCESSFUL in 20s`, exit **0**, `success=true`, **78 assertions**. Production registration restored the first JVM's persisted Eye radius scale **1.25**, color **0x8852a7f9** and disabled state. |
| Source mappings | Actual main/offhand ItemStacks for Eye/Sugar/Fire Charge/Membrane selected production previews with **10/10/10/2** radii, original fill/outline colors and original cross-hand priority. |
| Edge cases | Null/empty stacks, irrelevant vanilla items and disabled per-item visibility produced no preview. |
| Player position | Actual LocalPlayer previous/current XYZ interpolated at partial tick **0.25**; source relative height preserved. |
| Existing integration | Render category, registered actual keybind, **21 live controls**, and existing Configs save/load all passed. Every control was changed and restored through its real GUI adapter. |
| Actual rendering | Framebuffer captures contained colored world geometry for main hand, offhand and membrane; visual inspection confirmed a filled ring centered on the player, with a smaller membrane ring. |
| Pause / resume | Pause retained the local game connection; ring disappeared. Existing `/resume` restored the module and rendered geometry. |
| Resize / disconnect | Rendered after actual resize **1280×720 → 1000×600**; actual local-world disconnect completed without an exception. |

Measured changed magenta pixels, relative to the stable same-size baseline:

| Frame | Pixels |
| --- | ---: |
| Baseline | 0 |
| Main hand | 233,734 |
| Offhand | 238,835 |
| Per-item visibility disabled | 0 |
| Phantom Membrane | 58,447 |
| Paused | 0 |
| Resumed | 80,757 |
| Module disabled | 0 |

The resized frame contained **82,511** selected pixels; its coordinates cannot be compared directly with the differently sized baseline. For visual captures the test uses a deliberate magenta color and reduced scale to fit the third-person camera. Default source radii/colors were asserted first, before changing these test-only settings. The ring is a local player-relative display, not a server placement prediction or server-zone confirmation.

Local evidence remains under `validation/radius/`: `gradle-run.log`, `result.txt`, `gradle-restart-final.log`, `restart-result.txt`, the private `run/` directory and ten screenshots. These runtime files are excluded from source publication.

The first restart command was rejected by Gradle because PowerShell split an unquoted `-D` argument. Its `gradle-restart.log` is retained; the documented command now quotes that argument. An initial standalone compiler attempt lacked original-user NTFS access to cached dependencies; rerunning with the permitted original-user context passed. Neither issue required production-code changes.

The fixture requests a 60 FPS cap; screenshots showed 50 FPS (main) and 53 FPS (membrane) during a cold local run with capture overhead. These are observations, **not** a controlled before/after performance benchmark. No claim is made that all hardware has identical performance, or that unavailable Windows/GPU configurations were tested.
