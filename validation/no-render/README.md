# No Render smoke tests

Run the vanilla graphics test from the project root with the cached Gradle toolchain.

```powershell
.\gradlew.bat --offline -PdashGameJava21 -I validation/no-render/no-render.init.gradle runRtxSafeClient
```

To test a release against the original Iris and Sodium jars, build the separate test mod.

```powershell
.\gradlew.bat --offline -I validation/no-render/no-render.init.gradle remapJar remapNoRenderSmoke
```

Use a fresh game directory per run. Pass the same absolute path as `--gameDir` and `-Ddash.noRender.test=<path>`, and launch Fabric 0.19.5 for Minecraft 1.21.11 on Java 21 with `--disableMultiplayer`. Place the release, Fabric API 0.141.6 and `build/no-render-qa/no-render-qa.jar` in the test directory's `mods` folder. The test creates an integrated world, changes local settings, takes screenshots and exits automatically.

| Run | Extra mods and settings |
| --- | --- |
| Plain | None |
| Iris disabled | Iris 1.10.8 and Sodium 0.8.14, with `enableShaders=false` in `config/iris.properties` |
| Iris active | Both mods, `shaderpacks/ComplementaryReimagined_r5.8.1.zip`, fresh config, and `-Ddash.noRender.iris=true` |

Expect `NO_RENDER SUCCESS cases=31` and a normal exit. The active run records the minimum and maximum values uploaded to OpenGL for `darknessFactor`, `blindness`, `maxBlindnessDarkness` and `darknessLightFactor`, in that order. It checks the Iris model-view matrix for nausea distortion. The tests also check each toggle, the master switch, mixed selections, gameplay attributes and effect identity. Only the test mod includes the probes.
