# Rotation and No Slow integration test

This development-only Fabric mod runs in a new flat world under `validation/rotation/run/<id>/run`. The init script refuses an existing directory for a first run. The fixture checks for an unpublished integrated server using an in-memory connection before touching any game state. The two window mixins come from the existing radius QA fixture. They keep the test window in the background and keep its focus checks active. Multiplayer is disabled. HTTP(S) proxies in this test JVM point to the loopback discard endpoint.

Use a populated Gradle/Minecraft cache and the project's Java 25 toolchain. Run the unit suite from the repository root in PowerShell.

```powershell
.\gradlew.bat --offline -I validation/rotation/unit.init.gradle rotationUnit
```

Then run the in-game tests and the restart check.

```powershell
$fixture = Join-Path (Resolve-Path validation/rotation).Path ('run/' + [Guid]::NewGuid().ToString('N'))
function Invoke-DashRotationCheck([switch]$Restart) {
    $argsForGradle = @('--offline', '--no-daemon', "-Ddash.rotation.fixture.dir=$fixture",
                       '-I', 'validation/rotation/rotation.init.gradle')
    $report = 'result.txt'
    if ($Restart) {
        $argsForGradle += '-Ddash.rotation.verifyRestart=true'
        $report = 'restart-result.txt'
    }
    & ./gradlew.bat @argsForGradle runRtxSafeClient
    if ($LASTEXITCODE) { throw "Gradle failed ($LASTEXITCODE)" }
    $lines = Get-Content -LiteralPath (Join-Path $fixture $report) -ErrorAction Stop
    $lines
    if ($lines[0] -ne 'success=true') { throw "$report failed" }
}
Invoke-DashRotationCheck
Invoke-DashRotationCheck -Restart
```

A passing check requires successful process exit and a fresh successful report. The restart runs in a separate JVM and stops at the title screen. Preserve the full output directory for failures. Select a new ID when repeating the first run.

## Measurements

In 1.0.41 KillAura and Trigger Bot animate only the local third-person avatar. The fixture compares real player yaw and pitch with the animated avatar pose, tests an actual crosshair hit and walks past an offset mob in both directions with W held. Any off-axis attack, sideways drift, change to the player's view or loss of forward input fails the test. The separate Aim Assist module retains its explicit visible turn. Rotation Debug controls and drawing are restricted to the Fabric development environment.

- Registry uniqueness, keybind, ClickGUI control callbacks and Configs persistence with non-default settings.
- Actual transformed `LocalPlayer.modifyInput` on an apple, potion and shield. Calls `startUsingItem` and `stopUsingItem` in both hands for all eight setting combinations. Checks the vanilla per-item component, the unchanged base input factor, zero input, repeat application and release.
- The integrated server spawns a stationary pig and replaces it with a second entity while KillAura owns the view. Trigger Bot, KillAura and Aim Assist are toggled with their dashboard actions. The test checks priority, all six styles, no valid target, a manual turn, and release on disable. A vanilla teleport from that server exercises the correction listener. After disabling KillAura, both Free and Legit must change the visible view under Aim Assist ownership. Disabling Aim Assist must leave the view stable.
- A wall built by the integrated server blocks forward motion. The Sprint module must start sprinting during movement, release sprint on disable, regain it when re-enabled and stay stopped against the wall with forward input held. KeyMapping input is used to verify collision, backing away, strafing, jump and landing. These are simulated game inputs. They do not test the physical keyboard, mouse hardware or OS focus switching.
- The first contact can be minor while the player is still moving. Sprint must stop on the tick following a full collision and stay off while blocked. The final open-ground walk checks input and displacement every tick for 120 ticks with all three modules enabled and then disabled one at a time. It also probes offhand use while moving.
- Debug history is checked for capacity and per-tick application counts. Pause, a local disconnect and reopening the private world verify state isolation.

The test exercises local rotation and input behavior. It does not establish a cause for earlier stalls or measure performance under real server latency. There are no public-server tests, interactions with launcher accounts or edits to the user's Minecraft directory.
