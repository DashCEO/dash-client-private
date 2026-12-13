# Pause, removal and graphics regression checks

Use throwaway offline instances. Keep all worlds, local argument files, logs, cached libraries, release signatures and launcher settings outside Git.

## Config and native tests

Use JDK 25 for the Gradle build. The config test targets Java 21. Build the C++ Release targets including tests in `loader/build-mingw`. Run CTest before starting Minecraft so the running-game guard can be tested.

```powershell
./gradlew.bat --offline --no-daemon build -I validation/helper/classpath.init.gradle helperValidationClasspath
./validation/config/run.ps1
./validation/helper/run.ps1
ctest --test-dir loader/build-mingw --output-on-failure
```

The config fixture creates a new temporary root, saves with the original directory, then moves it and creates a replacement. It checks pending writes, shutdown, Playlist and preservation of unrelated data in the replacement. The [Radius test](../radius/README.md) also enters ClickGUI and checks the OpenGL context, icon atlas, pixel unpack buffer and four unpack parameters on reload. Run it to generate the singleplayer world for the next steps.

## Signed runtime and world tests on Windows

Use the existing offline `minecraft-jar.args` and `minecraft-jar-instance/options.txt` from the local launch validation fixture. The template uses Fabric 0.19.5, an offline test identity, token 0 and disabled multiplayer. It must point at the isolated instance. Never copy arguments from an authenticated session. To test 0.20.1 specify the local Fabric Loader JAR. Set the following PowerShell variables to the signed bundle directory, JDK 21 java.exe, generated world under `validation/radius/run/<id>/run/saves/radius-*` and Fabric JAR respectively.

```powershell
$qa = @{ Bundle=$bundlePath; Java=$javaPath; World=$worldPath; FabricJar=$fabricPath; Duration=300 }
./validation/launch/run-cached.ps1 @qa -Scenario remove -FocusCycles -Restart
./validation/launch/run-cached.ps1 @qa -Scenario removeKeep -FocusCycles
./validation/launch/run-cached.ps1 @qa -Scenario pause -FocusCycles
./validation/launch/run-cached.ps1 @qa -Scenario noDash -FocusCycles
./validation/launch/run-cached.ps1 @qa -Scenario remove -Restart
```

Each invocation installs into a new temporary folder. The native test executable uses the Loader core to verify the signed release and handle requests. A fixture-only Fabric mod opens the copied world and invokes the production pause and confirmation callbacks. The noDash control starts without Dash. Pause keeps the installation. Both removal cases check that the JAR is gone. Except for removeKeep, the probe moves its own config folder intact to `preserved-config` and verifies that its original path stays absent through shutdown. Restart launches a fresh JVM without the session cache and checks that the same world loads without Dash.

For five minutes after the action, the probe samples the player, world, pause state and current OpenGL context. FocusCycles minimizes and restores the test window with GLFW and counts observed focus changes. It does not simulate a physical keyboard shortcut, fullscreen mode, third-party overlays or a multiplayer session. Record the counters, Java exit code and restart marker. A clean result cannot rule out a native driver or overlay crash in another environment.
