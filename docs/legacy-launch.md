# Verified Fabric launch through Legacy Launcher

The Loader dispatches the exact selected Fabric profile through an **existing Legacy Launcher installation**. Opening a launcher window is not evidence that Minecraft or DashClient started. `LaunchResult.dispatched` means only that Windows created the Legacy bootstrap process. The application must wait for its authenticated Runtime acknowledgement before displaying a connected/ready state.

## Supported layout and commands

The installed Windows package contains `LL.exe`, `launcher/bootstrap.jar`, `launcher/launcher.jar` (or the older `launcher/bin/legacy.jar`) and `launcher/libraries/`. A downloaded `LegacyLauncher.exe` whose description is “Setup” is an installer, not this installed launcher. Installer filenames and PE `FileDescription`/`ProductName` identities are rejected with `dispatched=false` **and** `manualRequired=false`, so neither automatic dispatch nor manual fallback can execute them. Tests cover a renamed fixture EXE carrying a Setup version resource. Arbitrary ordinary wrappers, TLauncher and the official launcher do not receive guessed command-line switches: the API returns `manualRequired` for their unsupported layouts.

Legacy documents `--directory`, `--version`, `--java-executable`, `--settings` and `--launch`. The last option requests its normal delayed game launch. Arguments following `--` belong to the launcher rather than the bootstrap. See the [official argument documentation](https://docs.llaun.ch/en/launcher/arguments) and [portable-client documentation](https://docs.llaun.ch/en/launcher/portable).

The native `LL.exe` wrapper in the referenced source passes its explicit command line directly to Java and loads `stubLauncher.args` only when no command-line arguments are present. Passing `LL.exe --directory ...` therefore does not supply a valid JVM startup command. Furthermore, `BootstrapStarter` appends external `tl.args` to its command line. To avoid duplicate flags or a different selected profile, DashClient launches the already-installed bootstrap through the verified Java executable, with a fresh private working directory and absolute paths:

```text
java.exe "-Dtlauncher.bootstrap.dir=<root>/.dash-loader/bootstrap-<unique>"
  -Xmx64M -jar <installed>/launcher/bootstrap.jar
  --targetJar <installed>/launcher/launcher.jar
  --targetLibFolder <installed>/launcher/libraries --packageMode windows --
  --directory <exact-root>
  --settings <exact-root>/.dash-loader/legacy-launch-<unique>.properties
  --version "<exact-profile-ID>"
  --java-executable <verified-java.exe>
  --javaargs -Ddash.rtxFpsCap=840 --launch
```

This is ordinary Java/bootstrap startup, not attachment to another JVM. Windows `CreateProcessW` receives the executable separately from a correctly quoted Unicode command line; no shell is involved. The source references are pinned to archive commit `3b2488ef21a74d8b0188d9eec91313ccb23bd23e`:

- [Native wrapper](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/packages/portable/baseResources/src/Launch4LL.cpp)
- [BootstrapStarter argument handling](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/bootstrap/src/main/java/net/legacylauncher/bootstrap/BootstrapStarter.java)
- [Launcher argument parser](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/configuration/ArgumentParser.java)

The archive is [reference-only source](https://docs.llaun.ch/en/launcher/source). No Legacy source or binaries are copied into DashClient; the adapter independently calls the documented installed application.

## Exact profile and game directory

`MinecraftInstance` records the actual game directory separately from `launcherGameRoot`, `versionsDirectory`, `profileJson` and `versionId`. `enumerateMinecraftProfiles(root, explicitGameDirectory)` returns every valid Fabric profile rather than silently collapsing them to the newest profile. The selected exact ID must be persisted by the UI and resolved again immediately before launch.

The catalog supports normal Fabric metadata with `inheritsFrom`, and flattened Legacy metadata with `jar` (or an explicit `clientVersion`). It reads the Fabric loader version from the standard `net.fabricmc:fabric-loader:<version>` library when the profile has a display ID such as `Fabric 1.21.11`. Profile IDs must match their own metadata-directory name. Traversal paths, malformed metadata and incompatible Minecraft versions are rejected.

Legacy supports three game-directory modes: root, `root/home/<family>` and `root/home/<version>`. Consequently, selecting a metadata root does not establish which directory stores mods. See the [official subfolder documentation](https://docs.llaun.ch/en/launcher/subfolders). The automatic adapter requires an explicit game directory equal to the metadata root and creates a **new dedicated** configuration with:

```properties
settings.version=3
minecraft.gamedir.separate=none
gui.logger.fullcommand=false
minecraft.versions.sub.remote=false
minecraft.versions.only-installed=true
minecraft.versions.old_beta=false
minecraft.versions.old_alpha=false
minecraft.versions.launcher=false
gui.alerton.release=false
gui.alerton.snapshot=false
gui.alerton.modified=false
minecraft.jre.type=custom
minecraft.jre.custom.path=<Java-Properties-escaped verified Java path>
```

The installed-profile catalog is deliberately local-only for this exact launch. [VersionManager](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/managers/VersionManager.java) otherwise refreshes remote version lists, and [VersionComboBox](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/ui/login/VersionComboBox.java) can wait for that refresh and then require another user launch attempt. This setting does not replace Legacy's normal game-library/resource downloads or its authentication. The modern Java keys are necessary because the current [JavaManagerConfig](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/managers/JavaManagerConfig.java) selects its custom JVM through `minecraft.jre.type` and `minecraft.jre.custom.path`; the documented `--java-executable` flag alone still maps to the older `minecraft.cmd` key in the referenced argument parser. Backslashes, separators, spaces and UTF-16 characters in the selected Java path are escaped for Java Properties.

These settings are confirmed by [ConfigurationDefaults](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/configuration/ConfigurationDefaults.java) and [MinecraftLauncher.getGameDir](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/minecraft/launcher/MinecraftLauncher.java). The six explicit `false` values address a concrete editor normalization mismatch: [SettingsPanel.anyChanges](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/ui/settings/SettingsPanel.java) compares raw settings against the displayed controls, while [EditorCheckBox](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/ui/editor/EditorCheckBox.java) converts missing settings to `false`; the default configuration omits these keys. Seeding their existing displayed defaults avoids that mismatch without disabling validation. `firstRun` is deliberately absent: [LegacyLauncher.handleFirstRun](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/LegacyLauncher.java) otherwise opens a blocking welcome wizard and may offer folder migration. A different explicit game directory or an unknown existing subfolder mode produces a manual-required result; it does not install or launch into a guessed folder. Existing launcher settings are not rewritten. Existing dedicated files are not overwritten: creation uses `CREATE_NEW`.

## Accounts, Java and verification

No username, account type, UUID, password or access token is manufactured or passed. DashClient does not read or copy third-party account files. Legacy remains responsible for selecting and authenticating its existing accounts. Source-only inspection confirms that `ProfileManager` normally locates its account store under `MinecraftUtil.getWorkingDirectory()`, which follows the configured Minecraft root; changing the bootstrap working directory does not itself relocate this store. A different Minecraft root, or a fresh launcher preference file with no selected-account preference, may require the user to select or sign into an account in Legacy normally.

- [ProfileManager account-store location](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/managers/ProfileManager.java)
- [MinecraftUtil configured working directory](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/util/MinecraftUtil.java)

Before dispatch, the adapter re-reads the selected profile, requires Minecraft `1.21.11` and Fabric Loader `0.19.5` or newer, probes the selected actual Java executable, requires x64 Java within the supported `21–25` range and honors a higher profile Java minimum. It rejects dispatch while Minecraft is already running. The release/install layer must still verify the signed manifest and Runtime hash independently; launch metadata does not replace those checks.

Own launch preference files and bootstrap folders remain under the selected instance's `.dash-loader` directory. The adapter does not delete game data, third-party files or diagnostic logs. Its returned command contains paths and version identifiers, without credentials. Actual connection status comes exclusively from the Runtime bridge.

## Verification scope

`PlatformTests.cpp` covers exact profile identity, flattened Legacy metadata, multiple profiles, inherited Java requirements, malformed/path-traversal metadata, incompatible Minecraft, missing Java, unsupported wrappers, ambiguous game directories, existing-file protection and Unicode command-line quoting. A copied test executable acts as an argument-capture JVM fixture so the native `CreateProcessW` path and exact flags can be checked without executing Java, JARs or Minecraft. The targeted Release build and these tests passed with exit code 0 on 2026-12-12. The fixture exposed a fast Java-probe race, which was fixed by draining pending output after process exit. This fixture does not establish that a real launcher authenticated, Minecraft opened or Runtime connected; those require the separate real-launch test and Runtime acknowledgement.

Read-only inspection of the user's installed package found the supported `LL.exe`/bootstrap/`launcher.jar` layout and the flattened profile `Fabric 1.21.11` with `jar=1.21.11`, Java 21 and Fabric Loader 0.20.1. Local launcher argument, account and session files were not read. An attempted local argument-file inspection was rejected by automatic approval review because such files can contain sensitive data; implementation proceeded using official source documentation and standard version metadata instead.
