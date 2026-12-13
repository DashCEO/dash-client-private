# Universal Windows platform support

The native Loader targets the Windows x64 baseline, rather than a particular CPU or graphics vendor. It does not select an RTX device, use CUDA, change Windows GPU preferences, install drivers, or request elevation. Minecraft's own graphics driver requirements still apply to the Runtime.

## Discovery and requirements

- User, roaming, local and program directories come from Windows Known Folders. Empty folders are ignored rather than becoming relative searches in the working directory.
- Known Minecraft, TLauncher and Legacy locations are inspected with bounded directory enumeration. Explicit user directories remain available. Registry App Paths and exact launcher Start Menu shortcuts add installed-launcher locations; only shortcut executable targets are read, never shortcut arguments or launcher account/token stores.
- Java candidates come from the explicit selection, `JAVA_HOME`, `PATH`, vendor directories, bounded launcher runtimes and vendor Java installation registry entries. Detection executes only `-XshowSettings:properties -version` on the selected Java executable, with a bounded output size, timeout and cancellation. Discovery has a 30-second total budget and a 64-candidate cap.
- JVM compatibility is the intersection of the selected Minecraft profile's `javaVersion` and the signed Runtime requirements. The platform layer has no fixed Java 25 upper bound. Unknown requirements fail clearly rather than selecting an arbitrary JVM. The current Dash Runtime itself continues to require its supported Minecraft version; discovering an older Fabric instance does not make that Runtime compatible with it.
- `javaw.exe` selection resolves to the sibling `java.exe` for a visible-output version probe. An incompatible explicit selection is reported by the coordinator, rather than silently replaced.

## Environment and resources

`inspectSystemEnvironment()` reads the actual Windows version/build, native architecture, process architecture, logical processor count, total RAM and currently available physical RAM. It uses `RtlGetVersion`, `GetNativeSystemInfo`, `GetActiveProcessorCount` and `GlobalMemoryStatusEx`; it does not modify system configuration. The product-type field distinguishes workstation and Server; workstation build 22000+ is displayed as Windows 11 despite its retained 10.0 kernel version. Supported native architecture is AMD64/x64, for both Intel and AMD CPUs. ARM64 and x86 are not reported as native x64.

`inspectStorageSpace()` calls `GetDiskFreeSpaceExW` on the nearest existing ancestor of the requested directory. This supports a not-yet-created cache, a separate game volume, spaces and Unicode paths. Available bytes reflect the current user's disk quota. Query failure is explicit.

`memoryBudget()` is a pure function used by preflight and tests. It reserves memory for Windows, other applications and native JVM allocations, rounds down to 256 MiB increments and caps only the **automatic recommendation** at 4096 MiB. The safe explicit-user maximum is computed separately from the current machine's total and available memory; a large machine can use a larger user-selected heap. Unknown/insufficient memory yields no usable automatic budget.

Legacy receives the chosen heap through its current documented-source setting `minecraft.xmx`, expressed in MiB. The adapter does not add a large `-Xms`. These values are written only to a new Dash-owned launch preference file. Existing launcher preferences are not overwritten.

The heap key was checked against the [Legacy MinecraftLauncher source](https://github.com/LegacyLauncher/archive/blob/3b2488ef21a74d8b0188d9eec91313ccb23bd23e/launcher/src/main/java/net/legacylauncher/minecraft/launcher/MinecraftLauncher.java): `minecraft.xmx=auto` invokes its memory allocation service; otherwise it reads the integer MiB value. The obsolete `minecraft.memory.ram2` key is not used.

## Validation scope

The native x64/AMD64 Windows architecture identifier covers both Intel and AMD x86-64 CPUs; no CPU manufacturer or GPU model is used as a launch condition. Microsoft Store/custom launchers can use the explicit manual-launch checkbox: Core installs into the selected instance and waits for authenticated Runtime IPC without requiring a regular launcher EXE. The manual launcher's actual JVM is checked in that receipt; no alternate JVM is silently launched for it.

Settings stores an optional explicit Java executable, RAM in MiB (`0` means machine-derived), and the manual-launch choice. The coordinator checks free space separately for LocalAppData and the selected game volume before a component installation. It reserves space for cache, staging and backups. Cleanup ownership rules and protected logs/configuration/Runtime files are unchanged.

`DisplayLayout.h` fits each application's window to its monitor work area. Main/Settings/Cleanup react to per-monitor DPI changes; their fonts and controls scale together. Captioned dialogs reserve the actual native border/caption size before fitting their client content. Pure layout tests cover 100 combinations of 800×560, 1366×728, 1920×1040 and 3840×2100 work areas at 100/125/150/200/300 percent, including captioned-window regression cases. These are layout-model tests, not a claim that Windows global DPI or physical monitors were changed during QA.

`PlatformTests.cpp` now includes:

- Low, ordinary, high, unknown and inconsistent RAM fixtures.
- JVM constraint combinations for Java 17, 21, 25, unknown constraints, an x86 JVM and a maximum-version mismatch.
- Actual `CreateProcessW` version probes against copied argument-capture fixtures identifying themselves as Java 17/21/25/x86; no game code is executed in those fixtures.
- A Cyrillic, space-containing alternate username/Known-Folder tree with a Java 17 Fabric profile.
- Missing Known Folders, future disk directories, Unicode conversion and Windows argument quoting.
- Existing exact-profile, Setup identity, unchanged-settings, generated-preference and native launch-argument checks.

The separate `dash_platform_tests --environment` mode probes the real host and installed JVMs without launching Minecraft. On the available Windows x64 host, build 26300, it detected actual Java 17, 21, 25 and older Java 8 installations. Java 8 is incompatible with the Java 17 minimum; Java 17 is incompatible with the current Runtime's Java 21 minimum.

These checks are not physical testing of every listed configuration. Separate Windows 10 and Windows 11 installations, AMD/Radeon and Intel integrated graphics machines, actual low-memory PCs, different Windows DPI settings and display resolutions require the documented cross-machine UI/game matrix. Fixture tests establish path/selection/resource logic, not GPU driver compatibility or equivalent FPS on those machines. No unavailable hardware is claimed to have passed.
