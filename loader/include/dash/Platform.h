#pragma once

#include <cstdint>
#include <filesystem>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace dash {

struct SystemEnvironment {
    std::uint32_t windowsMajor = 0, windowsMinor = 0, windowsBuild = 0;
    std::wstring architecture, windowsName = L"Windows (unknown version)";
    bool nativeX64 = false, processX64 = false, supportedWindows = false;
    std::uint64_t totalMemoryBytes = 0, availableMemoryBytes = 0;
    std::uint32_t logicalProcessors = 0;
};

struct StorageSpace {
    std::filesystem::path directory;
    std::uint64_t availableBytes = 0, totalBytes = 0;
    bool known = false;
    unsigned long errorCode = 0;
};

struct MemoryBudget {
    std::uint32_t recommendedMiB = 0, maximumMiB = 0;
    bool sufficient = false;
};

struct DiscoveryRoots {
    std::filesystem::path roaming, local, profile, programFiles, programFilesX86;
};

SystemEnvironment inspectSystemEnvironment();
std::wstring windowsDisplayName(std::uint32_t major, std::uint32_t minor, std::uint32_t build, bool workstation);
StorageSpace inspectStorageSpace(const std::filesystem::path& directory);
MemoryBudget memoryBudget(std::uint64_t totalBytes, std::uint64_t availableBytes);
DiscoveryRoots systemDiscoveryRoots();
bool javaVersionCompatible(int actualMajor, bool x64, int minimumMajor, int maximumMajor = 0);

enum class LauncherFamily { Unknown, Legacy, TLauncher, Minecraft, Shared };

struct MinecraftInstance {
    std::filesystem::path directory;
    std::wstring label;
    std::wstring source;
    std::string minecraftVersion;
    std::string fabricVersion;
    int javaMajor = 0;
    bool hasFabric = false;
    bool recognized = false;
    // Actual Minecraft working directory; never infer this from a Legacy subfolder preference.
    std::filesystem::path launcherGameRoot;
    std::filesystem::path versionsDirectory;
    std::filesystem::path profileJson;
    std::string versionId;
    bool explicitGameDirectory = false;
    LauncherFamily family = LauncherFamily::Unknown;
};

// A directory and profile are selected together with their launcher. A manual
// profile may have no known executable (e.g. Store or a custom installation).
struct LaunchProfile {
    MinecraftInstance instance;
    std::filesystem::path launcherPath;
    bool automatic = false;
};

struct JavaRuntime {
    std::filesystem::path executable;
    int major = 0;
    bool x64 = false;
    bool compatible = false;
    std::wstring description;
};

struct MinecraftProcess {
    unsigned long processId = 0;
    std::wstring windowTitle;
    std::filesystem::path executable;
};

struct LaunchRequest {
    std::filesystem::path launcherPath;
    MinecraftInstance instance;
    JavaRuntime java;
    // Dedicated DashClient configuration; never an existing third-party launcher settings file.
    std::filesystem::path settingsPath;
    std::uint32_t memoryMiB = 0; // zero selects the current machine's conservative recommendation
    int javaMinimum = 0, javaMaximum = 0; // signed Runtime bounds supplied by the coordinator
    // CreateProcessW requires a short current directory even on long-path-aware systems.
    std::filesystem::path bootstrapFallback;
    // Empty means normal Fabric discovery (e.g. an older Runtime).
    std::string fabricSessionId;
    bool visuals = false;
};

struct LaunchResult {
    bool dispatched = false;
    bool manualRequired = false;
    unsigned long processId = 0;
    std::filesystem::path settingsPath;
    std::wstring commandLine;
    std::wstring message;
    std::shared_ptr<void> bootstrapProcess; // Bootstrap only, never the game's exit code.
};

std::filesystem::path localDataRoot();
MinecraftInstance inspectMinecraftInstance(const std::filesystem::path& directory);
std::vector<MinecraftInstance> enumerateMinecraftProfiles(const std::filesystem::path& launcherGameRoot,
    const std::filesystem::path& explicitGameDirectory = {});
std::vector<MinecraftInstance> findMinecraftInstances();
std::vector<MinecraftInstance> findMinecraftInstances(const DiscoveryRoots& roots);
std::vector<MinecraftProcess> findRunningMinecraft();
std::vector<JavaRuntime> findJavaRuntimes(const MinecraftInstance& instance, int minimumMajor, int maximumMajor = 0,
                                       const std::function<bool()>& cancelled = {},
                                       const std::filesystem::path& preferred = {});
JavaRuntime inspectJavaRuntime(const std::filesystem::path& executable, int minimumMajor, int maximumMajor = 0,
                               const std::function<bool()>& cancelled = {});
std::vector<std::filesystem::path> findMinecraftLaunchers();
bool supportsCurrentRuntime(const MinecraftInstance& instance);
bool canAutoLaunch(const std::filesystem::path& launcher, const MinecraftInstance& instance);
std::vector<LaunchProfile> findLaunchProfiles();
std::vector<LaunchProfile> findLaunchProfiles(const std::vector<MinecraftInstance>& roots,
                                              const std::vector<std::filesystem::path>& launchers);
bool fabricVersionAtLeast(const std::string& actual, const std::string& minimum);
bool openMinecraftLauncher(const std::filesystem::path& launcher, std::wstring& error);
bool isKnownLauncherInstaller(const std::filesystem::path& executable);
LaunchResult launchFabricInstance(const LaunchRequest& request);
std::wstring quoteWindowsArgument(const std::wstring& argument);
std::string escapeJavaPropertyValue(const std::wstring& value);
void showFolder(const std::filesystem::path& directory);
std::wstring fromUtf8(const std::string& value);
std::string toUtf8(const std::wstring& value);

} // namespace dash
