# FTHelper validation — 2026-12-12

## Actual environment

- Minecraft 1.21.11, Fabric Loader 0.19.5, Fabric API 0.141.6+1.21.11.
- Java 25, LWJGL 3.3.3, Sodium 0.8.14+mc1.21.11, Glintwein 0.1.2+mc1.21.11.
- Windows x64, NVIDIA GeForce RTX 5070, OpenGL 3.3 NVIDIA.
- A separate background test client, private game/config directory, newly created unpublished creative flat world and synthetic item definitions. The user's existing Minecraft process was not controlled.

No public server, account token or authorization bypass was used. Network requests were directed to an unavailable local test proxy; resulting offline public-key/profile fetch warnings are retained in the private test log.

## Direct production checks

`CooldownTrackerTest` passed **23 assertions**: use attempts without fabricated timers; required literal message/source/duration confirmation; invalid duration rejection; expiry; authoritative server updates and clear; unknown items; bounded memory; complete session reset.

`HelperConfigTest` passed **26 assertions**: configuration/profile round-trip; bounds and schema rejection; no invented defaults; documented geometry with an explicit center; footprint-only data; name-only item rejection; required matching item/Lore evidence; mode exclusions; formatting and Cyrillic normalization.

These tests call the actual production implementations. Test geometry values are synthetic and are not installed as FunTime defaults.

## Actual in-game scenario

The final isolated scenario completed successfully with 455 runtime assertions, including repeated lifecycle guards:

| Check | Observed result |
| --- | --- |
| Item recognition | Actual held custom-name + Lore ItemStack matched a registered test definition. |
| ClickGUI | 35 real helper controls; a toggle modified real live settings; original trap-preview keybind identity retained. |
| Configuration | On-disk reload and the existing Configs save/load restored helper values. |
| Box | Filled world box and outlines appeared: 3,039 new magenta pixels in the fixed scene region. |
| Circle | Filled world circle/cylindrical outlines appeared: 149,323 new magenta pixels. |
| Unknown | No guessed geometry: zero new magenta pixels; HUD reported Unknown. |
| Cooldown packet | Integrated server sent a real Minecraft cooldown packet; vanilla cooldown state and helper timer both appeared. |
| Observed cage | After a simulated manual-use event, the integrated server placed new four-sided walls around a previously visible fixture player; the client confirmed the enclosure and a screenshot contained green rendering. |
| Pause | Existing Pause kept the local connection alive, cleared helper session data and rendered zero geometry pixels. |
| Resume | Existing `/resume` restored observation and geometry: 3,140 new magenta pixels. |
| Resize | Actual test window changed from 1280×720 to 1000×600 and continued rendering. |
| Disable | HUD, timers, pending attempts and geometry cleared. |
| Disconnect | Real local connection disconnected, helper cleared, the integrated world saved and the client exited normally. |

Final scenario evidence is retained locally under `validation/helper-client/result.txt`, `run-verified.log` and `screenshots/`. The final game task reported **BUILD SUCCESSFUL in 48s**. Test-mod classes are not part of the distributed JAR.

Earlier fixture iterations are also retained: one had a test screen-transition stall; another invoked Minecraft's progress disconnect from inside an END_CLIENT_TICK callback, entering a nested shutdown/render loop and producing a shutdown-watchdog report when closed. The harness was corrected to use a normal connection disconnect. A subsequent launch initially encountered the old fixture's locked files; after that fixture closed, the final scenario above passed cleanly. These are documented test-harness failures, not omitted results.

## Source isolation

Only seven pre-existing Java files are adapted for this helper integration: `DashClientClient`, `DashHudLayout`, `DashModuleBindings`, `DashModuleSettings`, `DashProfiles`, the helper-specific empty text placeholder in `DashDashboardScreen`, and the additive cooldown observer in `ClientPacketListenerMixin`.

New production classes are `helper/FTHelper`, `ItemDetector`, `CooldownTracker`, `RadiusVisualizer`, `ItemRegistry`, `ItemData`, `HelperConfig`, plus the `HelperHUD` bridge to the existing HUD implementation. Legacy helper source is retained without duplicate event registration.

Combat, movement, rotation, PauseManager, existing render engines and unrelated modules remain unchanged relative to the source snapshot used for this integration. No new library dependency is added.

## Limits of this evidence

This is not a benchmark or a claim of unchanged FPS on every PC. Live FunTime item metadata, enabled mechanics, cooldown messages, projectile physics and zone measurements were not tested against its public servers. Unknown values remain Unknown until verified evidence is supplied. The final ordinary release build and artifact hash are recorded separately by the release workflow.
