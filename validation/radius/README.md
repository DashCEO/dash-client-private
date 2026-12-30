# ItemRadius isolated Minecraft validation

The current fixture targets the imported ItemRadius implementation. The internal binding ID is still `RadiusVisualizer`. Historical measurements in RESULTS.md cover the earlier implementation only.

This separate test mod uses a newly created unpublished flat singleplayer world under `validation/radius/run/<id>/run`. Multiplayer is disabled. HTTP(S) is redirected to an unused loopback port in the test JVM. The fixture remains outside the production Dash JAR.

The fixture uses the same genuine Minecraft 1.21.11/Fabric client and production module implementation. A frame-tail mixin captures the rendered framebuffer. It does not replace the renderer with a mock.

## Execution

Run from the existing repository root, with Java 25 and the existing filled Gradle/Minecraft cache:

```powershell
$radiusFixture = Join-Path (Resolve-Path validation/radius).Path ('run/' + [Guid]::NewGuid().ToString('N'))
./gradlew.bat --offline --no-daemon "-Ddash.radius.fixture.dir=$radiusFixture" -I validation/radius/radius.init.gradle runRtxSafeClient
```

The full run writes `result.txt` and screenshots under `$radiusFixture`. Check that the Gradle/game process exits successfully **and** `result.txt` says `success=true`. The fixture's default, selection and interpolation assertions run inside a real local world with actual `ItemStack` and `LocalPlayer` objects.

An optional second invocation opens the same private instance in another JVM, verifies that production registration loaded persisted values, and exits from the title screen:

```powershell
./gradlew.bat --offline --no-daemon "-Ddash.radius.fixture.dir=$radiusFixture" "-Ddash.radius.verifyRestart=true" -I validation/radius/radius.init.gradle runRtxSafeClient
```

Check `restart-result.txt` for `success=true`. This is a real JVM restart check; a successful full-run config round-trip alone is not reported as restart coverage.

## Scenarios

- Four circular previews with the supplied item lore, source radii, colors and fill opacity.
- Both hands, main-hand priority, null, empty, unrelated and missing-lore stacks, plus independent visibility toggles.
- Eye and Sugar at simulated jump heights of 0, 0.45, 0.90 and 1.25 blocks. All four rings use the source plane at interpolated feet plus player height minus 1.4 blocks.
- Check north, south, west and east rim vertices against the player position. Project camera rays onto the preview plane at two viewing perspectives. Confirm that a bottom stone slab on the east edge leaves the plane unchanged. The horizontal vertex tolerance is 0.000001 blocks and the projected tolerance is 0.02 blocks. These measurements describe the local display only.
- One **Render → ItemRadius** entry, real category navigation, existing binding, controls for seven previews, and a Configs round-trip. The momentary skin scan requires a trap in inventory and is excluded from the toggle test.
- Ender Eye and Sugar with legacy scale values of 3 and 0.1, Ender Pearl exclusion, and a fixed two-block Phantom Membrane.
- World-space XZ distances from the emitted center to all 72 unique rim vertices, constant Y and player-relative center. The acceptance tolerance is `1e-7` blocks for rim geometry and `1e-5` for player interpolation.
- Five camera headings and FOV values. Actual window resize from 1280×720 to 1000×600.
- Colored world geometry with a controlled magenta color. The fixed items always render at full radius. Check per-item disable, module disable and Pause.
- Actual Pause → Remove DashClient → Cancel → Done buttons, no client interception of `save` or `resume` in the send callback, and persistent Pause after disconnecting and reopening the private world. The callbacks never send a chat message.
- Persisted scale, color, diagnostics and enabled state after a second JVM launch. Dash is active again.

The screenshot mask is evidence that geometry reaches the framebuffer. The actual radius is measured on the same world-space vertex array submitted to Minecraft. A screenshot alone cannot prove distance.

No test execution success is implied by the presence of these files. Preserve failed `result.txt`, screenshots and logs when diagnosing a failed run. This local test is not evidence of Windows 10/11 or Intel/AMD/GPU hardware coverage on machines that were not actually available.
