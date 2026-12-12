#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include "dash/Platform.h"

#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>

namespace fs = std::filesystem;

namespace {
void require(bool value, const char* message) {
    if (!value) throw std::runtime_error(message);
}

void write(const fs::path& path, const std::string& content) {
    fs::create_directories(path.parent_path());
    std::ofstream file(path, std::ios::binary);
    file << content;
    if (!file) throw std::runtime_error("Cannot prepare fixture");
}
}

int wmain(int argc, wchar_t** argv) {
    try {
        require(argc == 2, "Pass a dedicated absolute test directory");
        fs::path root(argv[1]);
        require(root.is_absolute() && root != root.root_path(), "Test directory must be absolute");
        fs::path fixture = root / (L"platform-" + std::to_wstring(GetCurrentProcessId()));
        require(!fs::exists(fixture), "Fixture already exists");
        fs::create_directories(fixture);

        require(!dash::inspectMinecraftInstance(fixture / L"missing").recognized, "Missing instance accepted");
        auto standard = fixture / L"minecraft";
        write(standard / L"versions/1.21.11/1.21.11.json", R"({"id":"1.21.11","javaVersion":{"majorVersion":21}})");
        write(standard / L"versions/fabric-loader-0.19.5-1.21.11/fabric-loader-0.19.5-1.21.11.json",
            R"({"id":"fabric-loader-0.19.5-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"})");
        auto found = dash::inspectMinecraftInstance(standard);
        require(found.recognized && found.hasFabric, "Fabric instance not detected");
        require(found.minecraftVersion == "1.21.11" && found.fabricVersion == "0.19.5", "Wrong selected versions");
        require(found.javaMajor == 21, "Inherited Java requirement was lost");
        write(standard / L"versions/fabric-loader-0.19.4-1.21.11/fabric-loader-0.19.4-1.21.11.json",
            R"({"id":"fabric-loader-0.19.4-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"})");
        write(standard / L"versions/fabric-loader-0.20.0-1.21.11/fabric-loader-0.20.0-1.21.11.json",
            R"({"id":"fabric-loader-0.20.0-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"})");
        require(dash::inspectMinecraftInstance(standard).fabricVersion == "0.20.0", "Newest compatible Fabric profile was not preferred");

        auto instance = standard / L"instances/OwnInstance";
        fs::create_directories(instance / L"mods");
        require(dash::inspectMinecraftInstance(instance).hasFabric, "Bounded shared version metadata not detected");
        auto malformed = fixture / L"malformed";
        write(malformed / L"versions/broken/broken.json", "{not-json");
        require(!dash::inspectMinecraftInstance(malformed).hasFabric, "Malformed JSON accepted as Fabric");
        auto traversal = fixture / L"traversal";
        write(traversal / L"versions/custom/custom.json",
            R"({"id":"fabric-loader-0.19.5-any","inheritsFrom":"../../private","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"})");
        require(!dash::inspectMinecraftInstance(traversal).hasFabric, "Path traversal version accepted");

        require(dash::fabricVersionAtLeast("0.19.5", "0.19.5"), "Exact Fabric version rejected");
        require(dash::fabricVersionAtLeast("0.20.0", "0.19.5"), "Newer Fabric version rejected");
        require(!dash::fabricVersionAtLeast("0.19.4", "0.19.5"), "Older Fabric version accepted");
        require(!dash::fabricVersionAtLeast("unknown", "0.19.5"), "Unknown Fabric version accepted");
        require(!dash::fabricVersionAtLeast("0.19.5-malformed", "0.19.5"), "Nonrelease Fabric version accepted");
        require(dash::fromUtf8(dash::toUtf8(L"Dash — Україна")) == L"Dash — Україна", "Unicode conversion failed");
        std::wcout << L"Platform tests passed; fixtures at " << fixture.wstring() << L"\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
