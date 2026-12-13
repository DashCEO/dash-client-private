# Radius validation, DashClient 1.0.36, 2026-12-13

The production build completed offline in 18 seconds with JDK 25. The SHA-256 of `build/libs/dash-client-1.0.36.jar` was `ed062ea1aad2e2fcce010fa34eb328201ede2bf8347018150592fd6c8ceeb68c`.

The separate test mod used Minecraft 1.21.11, Fabric Loader 0.19.5, the production Java module, Glintwein, and an unpublished flat world in `validation/radius/run/final1036`. Online multiplayer was disabled. These results do not cover a public game server or every graphics driver.

| Test | Observed result |
| --- | --- |
| Main game run | Gradle exit 0 in 41s, `success=true`, 655 assertions including per-tick checks |
| New JVM | Gradle exit 0 in 19s, `success=true`, 79 assertions including per-tick checks |
| Item detection | Real ItemStacks in both hands, both priorities, visibility toggles, null, empty and unrelated items checked. Ender Pearl produced no circle. The four default radii and colors matched the source. |
| Position | LocalPlayer interpolation at partial tick 0.25 preserved the source height offset. All measured rings used the player center. |
| Registration | One Radius entry in FT Helper, absent from Render. Existing keybind and all 20 interactive controls verified. |
| Configs | Saved and reloaded Eye scale 3 and Sugar scale 0.1. Both rings remained 10 blocks. Fire Charge scale 3 still produced a 30-block preview and Membrane scale 0.75 produced a 1.5-block ring. |
| Pause | Opened the removal confirmation and clicked Cancel, then Done. No local interception of `save` or `resume` callbacks. No command was sent. Reopening the private world in the same JVM left Dash paused and the ring absent. |
| Restart | Dash started active. Production registration restored the enabled module, diagnostic mode, saved color and Eye scale 1.25. The Eye preview still measured 10 blocks. |

## Measured geometry

Each row used the same 360 distinct rim points submitted to the game's triangle fan and outline. The observed minimum was **9.999999999999998** and maximum **10.000000000000002** blocks in every case. Maximum vertical deviation was **0.0**. World-space center was **(7.5, −59.600000047683714, −2.5)** throughout. These are local display distances around the player.

| Item and hand | Camera yaw / pitch | FOV | Resolution | Magenta pixels |
| --- | ---: | ---: | --- | ---: |
| Ender Eye, main | 0° / 35° | 70 | 1280×720 | 489,877 |
| Sugar, offhand | 90° / 58° | 90 | 1280×720 | 576,735 |
| Ender Eye, offhand | 180° / 20° | 100 | 1280×720 | 367,027 |
| Sugar, main | −90° / 35° | 55 | 1280×720 | 624,786 |
| Ender Eye, main | 45° / 48° | 80 | 1000×600 | 382,504 |

The magenta test color confirmed output in the framebuffer. Pixel counts depend on projection and resolution. The baseline, hidden item, Ender Pearl, disabled module, Pause and reopened-world captures had zero magenta pixels.

## Scope and evidence

The dev game has no managed release JAR, so the bridge warning on Pause is expected. The adjacent isolated helper suite also exercised the actual Remove and confirmation widgets with an unmanaged installation. It showed the refusal without queuing deletion (`validation/helper-client/run/new-pause1/result.txt`, 411 runtime assertions). These game tests do not establish that the C++ Loader can uninstall a managed JAR. That requires a separate Loader test.

The first fixture called the saving-screen helper before disconnecting its integrated server and stalled. Only that isolated test process was stopped. The fixture now calls Minecraft's normal world-disconnect method. An intermediate restart ended before producing a report and was repeated. All final runs produced fresh success reports.

Local evidence is excluded from source publication. See `validation/radius/run/final1036/result.txt`, `restart-result.txt`, and `screenshots/`, together with `validation/radius/gradle-production-1036.log`, `gradle-final1036.log`, and `gradle-final1036-restart.log`.
