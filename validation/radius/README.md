# RadiusVisualizer isolated Minecraft validation

This is a separate test mod. It is not included in the production Dash JAR. It uses a newly created unpublished flat singleplayer world and its own `validation/radius/run` game directory. Multiplayer is disabled; HTTP(S) is redirected to an unused loopback port in the test JVM. The normal game, launcher account stores and user worlds are not read or modified.

The fixture uses the same genuine Minecraft 1.21.11/Fabric client and production module implementation. A frame-tail mixin captures the rendered framebuffer. It does not replace the renderer with a mock.

## Execution

Run from the existing repository root, with Java 25 and the existing filled Gradle/Minecraft cache:

```powershell
$radiusFixture = (Resolve-Path validation/radius).Path
./gradlew.bat --offline --no-daemon "-Ddash.radius.fixture.dir=$radiusFixture" -I validation/radius/radius.init.gradle runRtxSafeClient
```

The full run writes `result.txt` and screenshots. Check that the Gradle/game process exits successfully **and** `result.txt` says `success=true`. The fixture's default/selection/interpolation assertions run inside a real local world with actual `ItemStack`/`LocalPlayer` objects.

An optional second invocation opens the same private instance in another JVM, verifies that production registration loaded persisted values, and exits from the title screen:

```powershell
./gradlew.bat --offline --no-daemon "-Ddash.radius.fixture.dir=$radiusFixture" "-Ddash.radius.verifyRestart=true" -I validation/radius/radius.init.gradle runRtxSafeClient
```

Check `restart-result.txt` for `success=true`. This is a real JVM restart check; a successful full-run config round-trip alone is not reported as restart coverage.

## Scenarios

- All four provided vanilla item mappings, source radii, outline colors and fill colors.
- Each supported item in main hand and offhand; null/empty/unrelated stacks.
- Original item precedence across both hands and each independent item visibility toggle.
- Exact player-relative interpolation and source height offset. This does not claim server placement or an actual server effect radius.
- Existing Render category, actual module keybind, all 21 interactive controls and Configs save/load.
- Actual colored geometry with a controlled magenta test color; per-item disable, module disable, Pause, `/resume`.
- Actual window resize from 1280×720 to 1000×600 and local-world disconnect.
- Persisted scale/color/disabled state after a second JVM launch.

For render evidence only, scale is reduced so the circle fits the third-person test camera. Original 10/10/10/2 radii are separately asserted from the production preview path before changing the test settings.

No test execution success is implied by the presence of these files. Preserve failed `result.txt`, screenshots and logs when diagnosing a failed run. This local test is not evidence of Windows 10/11 or Intel/AMD/GPU hardware coverage on machines that were not actually available.
