#pragma once

#include <filesystem>
#include <functional>
#include <string>
#include <vector>

namespace dash {

struct MinecraftInstance {
    std::filesystem::path directory;
    std::wstring label;
    std::wstring source;
    std::string minecraftVersion;
    std::string fabricVersion;
    int javaMajor = 0;
    bool hasFabric = false;
    bool recognized = false;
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

std::filesystem::path localDataRoot();
MinecraftInstance inspectMinecraftInstance(const std::filesystem::path& directory);
std::vector<MinecraftInstance> findMinecraftInstances();
std::vector<MinecraftProcess> findRunningMinecraft();
std::vector<JavaRuntime> findJavaRuntimes(const MinecraftInstance& instance, int minimumMajor, int maximumMajor = 0,
                                       const std::function<bool()>& cancelled = {});
std::vector<std::filesystem::path> findMinecraftLaunchers();
bool fabricVersionAtLeast(const std::string& actual, const std::string& minimum);
bool openMinecraftLauncher(const std::filesystem::path& launcher, std::wstring& error);
void showFolder(const std::filesystem::path& directory);
std::wstring fromUtf8(const std::string& value);
std::string toUtf8(const std::wstring& value);

} // namespace dash
