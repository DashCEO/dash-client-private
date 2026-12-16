#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <shellapi.h>
#include "dash/Platform.h"
#include "dash/WindowsPath.h"

#include <filesystem>
#include <algorithm>
#include <array>
#include <cstring>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <chrono>
#include <thread>

namespace fs = std::filesystem;

namespace {
void require(bool value, const char* message) {
    if (!value) throw std::runtime_error(message);
}

void write(const fs::path& path, const std::string& content) {
    dash::winpath::create_directories(path.parent_path());
    std::ofstream file(dash::winpath::io(path), std::ios::binary);
    file << content;
    if (!file) throw std::runtime_error("Cannot prepare fixture");
}

void markFixtureAsInstaller(const fs::path& executable) {
    std::vector<unsigned char> resource;
    auto word = [&](WORD value) { resource.push_back(static_cast<unsigned char>(value)); resource.push_back(static_cast<unsigned char>(value >> 8)); };
    auto align = [&] { while (resource.size() % 4) resource.push_back(0); };
    auto text = [&](const wchar_t* value) { do { word(static_cast<WORD>(*value)); } while (*value++); };
    auto begin = [&](const wchar_t* key, WORD valueLength, WORD type) {
        align();
        auto start = resource.size();
        word(0); word(valueLength); word(type); text(key); align();
        return start;
    };
    auto finish = [&](std::size_t start) {
        WORD length = static_cast<WORD>(resource.size() - start);
        resource[start] = static_cast<unsigned char>(length);
        resource[start + 1] = static_cast<unsigned char>(length >> 8);
    };
    auto root = begin(L"VS_VERSION_INFO", sizeof(VS_FIXEDFILEINFO), 0);
    VS_FIXEDFILEINFO fixed{};
    fixed.dwSignature = 0xfeef04bd;
    fixed.dwStrucVersion = 0x00010000;
    fixed.dwFileType = VFT_APP;
    auto bytes = reinterpret_cast<const unsigned char*>(&fixed);
    resource.insert(resource.end(), bytes, bytes + sizeof(fixed));
    auto info = begin(L"StringFileInfo", 0, 1);
    auto table = begin(L"040904B0", 0, 1);
    auto description = begin(L"FileDescription", 35, 1);
    const wchar_t* label = L"Legacy Launcher Stable Setup";
    // Patch the actual UTF-16 value length rather than relying on the display-name length.
    WORD count = static_cast<WORD>(wcslen(label) + 1);
    resource[description + 2] = static_cast<unsigned char>(count);
    resource[description + 3] = static_cast<unsigned char>(count >> 8);
    text(label);
    finish(description); finish(table); finish(info); finish(root);
    HANDLE update = BeginUpdateResourceW(executable.c_str(), FALSE);
    require(update != nullptr, "Cannot prepare own fixture version resource");
    bool changed = UpdateResourceW(update, RT_VERSION, MAKEINTRESOURCEW(1), MAKELANGID(LANG_NEUTRAL, SUBLANG_NEUTRAL),
        resource.data(), static_cast<DWORD>(resource.size())) != FALSE;
    require(EndUpdateResourceW(update, changed ? FALSE : TRUE) != FALSE && changed, "Cannot write own fixture version resource");
}
}

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 2 && std::wstring(argv[1]) == L"--profiles") {
            for (const auto& entry : dash::findLaunchProfiles()) {
                const auto& p = entry.instance;
                if (!p.hasFabric) continue;
                std::cout << dash::toUtf8(entry.launcherPath.filename().wstring())
                          << " MC=" << p.minecraftVersion << " Fabric=" << p.fabricVersion
                          << " JavaMajor=" << p.javaMajor << " automatic=" << entry.automatic
                          << " splitRoot=" << (p.directory != p.launcherGameRoot) << '\n';
            }
            return 0;
        }
        if (argc == 2 && std::wstring(argv[1]) == L"--environment") {
            const auto machine = dash::inspectSystemEnvironment();
            std::wcout << machine.windowsName << L" kernel " << machine.windowsMajor << L'.' << machine.windowsMinor << L" build " << machine.windowsBuild
                << L" native=" << machine.architecture << L" supported=" << machine.supportedWindows
                << L" totalMiB=" << machine.totalMemoryBytes / (1024 * 1024) << L" availableMiB=" << machine.availableMemoryBytes / (1024 * 1024) << L'\n';
            const auto budget = dash::memoryBudget(machine.totalMemoryBytes, machine.availableMemoryBytes);
            std::wcout << L"Heap recommendationMiB=" << budget.recommendedMiB << L" safeMaximumMiB=" << budget.maximumMiB << L'\n';
            const auto runtimes = dash::findJavaRuntimes({}, 17);
            for (const auto& runtime : runtimes) std::wcout << L"Actual JVM " << runtime.description << L" compatible17=" << runtime.compatible
                << L" compatible21to25=" << dash::javaVersionCompatible(runtime.major, runtime.x64, 21, 25) << L'\n';
            require(!machine.windowsName.empty() && machine.supportedWindows && machine.nativeX64 && machine.processX64 && !runtimes.empty(), "Actual host environment check failed");
            return 0;
        }
        // A copied test binary acts only as an argument-capture JVM fixture; no Java/JAR/game code runs.
        if (argc > 1 && std::wstring(argv[1]) == L"-XshowSettings:properties") {
            std::array<wchar_t, 32768> image{};
            GetModuleFileNameW(nullptr, image.data(), static_cast<DWORD>(image.size()));
            const auto family = fs::path(image.data()).parent_path().parent_path().filename().wstring();
            const int major = family == L"java17" ? 17 : family == L"java21" || family == L"java32" ? 21 : 25;
            std::cout << "    java.version = " << major << ".0.4\n    sun.arch.data.model = " << (family == L"java32" ? 32 : 64)
                      << "\n    os.arch = " << (family == L"javaArm" ? "aarch64" : family == L"java32" ? "x86" : "amd64") << "\n";
            if (family == L"javaBroken") return 1;
            return 0;
        }
        for (int i = 1; i < argc; ++i) if (std::wstring(argv[i]) == L"-jar") {
            std::ofstream capture(dash::winpath::io(fs::current_path() / L"captured-arguments.txt"), std::ios::binary);
            for (int j = 1; j < argc; ++j) capture << dash::toUtf8(argv[j]) << '\n';
            return capture ? 0 : 2;
        }
        require(argc == 2, "Pass a dedicated absolute test directory");
        fs::path root(argv[1]);
        require(root.is_absolute() && root != root.root_path(), "Test directory must be absolute");
        fs::path fixture = root / (L"platform-" + std::to_wstring(GetCurrentProcessId()));
        require(!fs::exists(fixture), "Fixture already exists");
        fs::create_directories(fixture);

        constexpr std::uint64_t MiB = 1024 * 1024, GiB = MiB * 1024;
        auto small = dash::memoryBudget(2 * GiB, 768 * MiB);
        require(!small.sufficient && small.maximumMiB < 512, "Insufficient memory was treated as a usable game heap");
        auto ordinary = dash::memoryBudget(8 * GiB, 5 * GiB);
        require(ordinary.sufficient && ordinary.recommendedMiB == 2048 && ordinary.maximumMiB < 5 * 1024, "Ordinary machine RAM recommendation is excessive");
        auto powerful = dash::memoryBudget(64 * GiB, 48 * GiB);
        require(powerful.recommendedMiB == 4096 && powerful.maximumMiB > powerful.recommendedMiB, "Automatic cap incorrectly limits explicit user RAM");
        require(!dash::memoryBudget(0, 0).sufficient && dash::memoryBudget(4 * GiB, 100 * GiB).maximumMiB <= 3072,
            "Unknown or inconsistent memory input was not bounded");
        require(dash::javaVersionCompatible(17, true, 17) && !dash::javaVersionCompatible(17, true, 21), "Java17 metadata constraint failed");
        require(dash::javaVersionCompatible(21, true, 21) && dash::javaVersionCompatible(25, true, 21, 25), "Java21/25 compatibility failed");
        require(!dash::javaVersionCompatible(26, true, 21, 25) && !dash::javaVersionCompatible(21, false, 21)
            && !dash::javaVersionCompatible(21, true, 0) && !dash::javaVersionCompatible(21, true, 25, 21), "Unknown, wrong architecture or contradictory Java constraint accepted");
        auto disk = dash::inspectStorageSpace(fixture / L"not created/Україна/instance");
        require(disk.known && disk.directory == fixture && disk.totalBytes > 0 && disk.availableBytes <= disk.totalBytes,
            "Disk space for a future directory did not use its actual existing volume");
        require(!dash::inspectStorageSpace({}).known, "Empty disk path was silently queried against cwd");
        require(dash::windowsDisplayName(10, 0, 19045, true) == L"Windows 10"
            && dash::windowsDisplayName(10, 0, 22631, true) == L"Windows 11"
            && dash::windowsDisplayName(10, 0, 26100, false) == L"Windows Server"
            && !dash::windowsDisplayName(0, 0, 0, true).empty(), "Windows workstation and server names were confused with kernel version");
        auto machine = dash::inspectSystemEnvironment();
        require(!machine.windowsName.empty() && machine.windowsMajor >= 10 && machine.windowsBuild && machine.nativeX64 && machine.processX64
            && machine.totalMemoryBytes > 0 && machine.availableMemoryBytes <= machine.totalMemoryBytes && machine.logicalProcessors > 0,
            "Actual Windows x64 environment detection failed");

        dash::DiscoveryRoots custom;
        custom.profile = fixture / L"users/Олена Користувач";
        while (custom.profile.native().size() < 330) custom.profile /= L"Інша тека з пробілами";
        custom.roaming = custom.profile / L"AppData/Roaming";
        custom.local = custom.profile / L"AppData/Local";
        const auto customGame = custom.roaming / L".minecraft";
        write(customGame / L"versions/1.20.1/1.20.1.json", R"({"id":"1.20.1","javaVersion":{"majorVersion":17}})");
        write(customGame / L"versions/fabric-loader-0.19.5-1.20.1/fabric-loader-0.19.5-1.20.1.json",
            R"({"id":"fabric-loader-0.19.5-1.20.1","inheritsFrom":"1.20.1","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.19.5"}]})");
        auto alternateUser = dash::findMinecraftInstances(custom);
        auto deepDisk = dash::inspectStorageSpace(customGame / L"mods/ще нема");
        require(deepDisk.known && deepDisk.directory == customGame, "Deep instance free-space query failed");
        require(alternateUser.size() == 1 && alternateUser.front().directory == customGame && alternateUser.front().javaMajor == 17,
            "Different username / Cyrillic / space-containing KnownFolder roots were not respected");
        require(dash::findMinecraftInstances(dash::DiscoveryRoots{}).empty(), "Absent KnownFolders triggered relative filesystem scans");

        require(!dash::inspectMinecraftInstance(fixture / L"missing").recognized, "Missing instance accepted");
        auto standard = fixture / L"minecraft";
        write(standard / L"versions/1.21.11/1.21.11.json", R"({"id":"1.21.11","javaVersion":{"majorVersion":21}})");
        write(standard / L"versions/fabric-loader-0.19.5-1.21.11/fabric-loader-0.19.5-1.21.11.json",
            R"({"id":"fabric-loader-0.19.5-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.19.5"}]})");
        auto found = dash::inspectMinecraftInstance(standard);
        require(found.recognized && found.hasFabric, "Fabric instance not detected");
        require(found.minecraftVersion == "1.21.11" && found.fabricVersion == "0.19.5", "Wrong selected versions");
        require(found.javaMajor == 21, "Inherited Java requirement was lost");
        require(found.versionId == "fabric-loader-0.19.5-1.21.11" && found.launcherGameRoot == standard,
            "Exact profile identity or metadata root was lost");
        write(standard / L"versions/fabric-loader-0.19.4-1.21.11/fabric-loader-0.19.4-1.21.11.json",
            R"({"id":"fabric-loader-0.19.4-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.19.4"}]})");
        write(standard / L"versions/fabric-loader-0.20.0-1.21.11/fabric-loader-0.20.0-1.21.11.json",
            R"({"id":"fabric-loader-0.20.0-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.20.0"}]})");
        require(dash::inspectMinecraftInstance(standard).fabricVersion == "0.20.0", "Newest compatible Fabric profile was not preferred");
        auto catalog = dash::enumerateMinecraftProfiles(standard, standard);
        require(catalog.size() == 3 && catalog.front().explicitGameDirectory && catalog.front().fabricVersion == dash::inspectMinecraftInstance(standard).fabricVersion,
            "Inspection and profile catalog selected different Fabric versions");
        auto deepAscii = fixture;
        while (deepAscii.native().size() < 340) deepAscii /= L"deep game folder";
        auto mixedGame = fixture / L"漢字 Україна";
        for (const auto& root : {standard, deepAscii, customGame, mixedGame}) write(root / L"versions/Fabric 1.21.11/Fabric 1.21.11.json",
            R"({"id":"Fabric 1.21.11","jar":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","javaVersion":{"majorVersion":21},"libraries":[{"name":"net.fabricmc:fabric-loader:0.20.1"}]})");
        catalog = dash::enumerateMinecraftProfiles(standard, standard);
        auto flattened = std::find_if(catalog.begin(), catalog.end(), [](const auto& profile) { return profile.versionId == "Fabric 1.21.11"; });
        require(flattened != catalog.end() && flattened->fabricVersion == "0.20.1" && flattened->minecraftVersion == "1.21.11",
            "Flattened Legacy profile or space-containing ID was not recognized");

        auto instance = standard / L"instances/OwnInstance";
        fs::create_directories(instance / L"mods");
        require(dash::inspectMinecraftInstance(instance).hasFabric, "Bounded shared version metadata not detected");
        auto malformed = fixture / L"malformed";
        write(malformed / L"versions/broken/broken.json", "{not-json");
        require(!dash::inspectMinecraftInstance(malformed).hasFabric, "Malformed JSON accepted as Fabric");
        auto traversal = fixture / L"traversal";
        write(traversal / L"versions/custom/custom.json",
            R"({"id":"custom","inheritsFrom":"../../private","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"})");
        require(!dash::inspectMinecraftInstance(traversal).hasFabric, "Path traversal version accepted");

        auto inheritance = fixture / L"chained metadata";
        write(inheritance / L"versions/1.21.11/1.21.11.json", R"({"id":"1.21.11","javaVersion":{"majorVersion":21}})");
        write(inheritance / L"versions/Base Fabric/Base Fabric.json",
            R"({"id":"Base Fabric","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.20.1"}]})");
        write(inheritance / L"versions/Shared/Shared.json", R"({"id":"Shared","inheritsFrom":"Base Fabric","javaVersion":{"majorVersion":17}})");
        write(inheritance / L"versions/Loop/Loop.json", R"({"id":"Loop","inheritsFrom":"Loop"})");
        write(inheritance / L"versions/BadJava/BadJava.json", R"({"id":"BadJava","inheritsFrom":"Base Fabric","javaVersion":{"majorVersion":21.75}})");
        write(inheritance / L"versions/BadJavaType/BadJavaType.json", R"({"id":"BadJavaType","inheritsFrom":"Base Fabric","javaVersion":"21"})");
        write(inheritance / L"versions/1.20.4/1.20.4.json", "{");
        write(inheritance / L"versions/BrokenParent/BrokenParent.json",
            R"({"id":"BrokenParent","inheritsFrom":"1.20.4","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.20.1"}]})");
        write(inheritance / L"versions/Conflict/Conflict.json",
            R"({"id":"Conflict","inheritsFrom":"Base Fabric","libraries":[{"name":"net.fabricmc:intermediary:1.20.1"}]})");
        write(inheritance / L"versions/fabric-loader-0.99.9-1.21.11/fabric-loader-0.99.9-1.21.11.json",
            R"({"id":"fabric-loader-0.99.9-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.minecraft.client.main.Main"})");
        write(inheritance / L"versions/fabric-loader-0.99.8-1.21.11/fabric-loader-0.99.8-1.21.11.json",
            R"({"id":"fabric-loader-0.99.8-1.21.11","inheritsFrom":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.19.2"}]})");
        const auto inherited = dash::enumerateMinecraftProfiles(inheritance, instance);
        require(inherited.size() == 3 && inherited[1].versionId == "Shared" && inherited[1].minecraftVersion == "1.21.11"
            && inherited[1].javaMajor == 21 && inherited[1].fabricVersion == "0.20.1" && inherited[1].directory == instance
            && inherited.back().fabricVersion == "0.19.2", "Inherited metadata or actual Maven version was ignored");

        require(dash::fabricVersionAtLeast("0.19.5", "0.19.5"), "Exact Fabric version rejected");
        require(dash::fabricVersionAtLeast("0.20.0", "0.19.5"), "Newer Fabric version rejected");
        require(!dash::fabricVersionAtLeast("0.19.4", "0.19.5"), "Older Fabric version accepted");
        require(!dash::fabricVersionAtLeast("unknown", "0.19.5"), "Unknown Fabric version accepted");
        require(!dash::fabricVersionAtLeast("0.19.5-malformed", "0.19.5"), "Nonrelease Fabric version accepted");
        require(dash::fromUtf8(dash::toUtf8(L"Dash — Україна")) == L"Dash — Україна", "Unicode conversion failed");
        require(dash::escapeJavaPropertyValue(L"C:\\Space Dir\\java.exe") == "C\\:\\\\Space\\ Dir\\\\java.exe",
            "Java Properties path escaping failed");
        require(dash::escapeJavaPropertyValue(L"\u0423\U0001f600") == "\\u0423\\ud83d\\ude00", "Java Properties Unicode escaping failed");
        for (const auto& argument : {L"", L"simple", L"C:\\directory with spaces\\", L"C:\\with\"quote\\", L"Україна (test)"}) {
            auto command = L"fixture.exe " + dash::quoteWindowsArgument(argument);
            int parsedCount = 0;
            auto parsed = CommandLineToArgvW(command.c_str(), &parsedCount);
            bool valid = parsed && parsedCount == 2 && std::wstring(parsed[1]) == argument;
            if (parsed) LocalFree(parsed);
            require(valid, "Windows argument quote round-trip failed");
        }

        auto package = fixture / L"Legacy package with spaces";
        write(package / L"launcher/bootstrap.jar", "fixture-not-executed");
        write(package / L"launcher/launcher.jar", "fixture-not-executed");
        fs::create_directories(package / L"launcher/libraries");
        std::array<wchar_t, 32768> executable{};
        require(GetModuleFileNameW(nullptr, executable.data(), static_cast<DWORD>(executable.size())) != 0, "Test executable path unavailable");
        fs::copy_file(executable.data(), package / L"LL.exe");
        dash::DiscoveryRoots dual;
        dual.roaming = fixture / L"dual launcher" / L"Roaming";
        const auto legacyRoot = dual.roaming / L".tlauncher/legacy/Minecraft/game";
        const auto tlRoot = dual.roaming / L".minecraft";
        const auto ll = legacyRoot.parent_path() / L"LL.exe";
        const auto tl = tlRoot / L"TLauncher.exe";
        write(legacyRoot / L"versions/Fabric 1.21.11/Fabric 1.21.11.json",
            R"({"id":"Fabric 1.21.11","jar":"1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","javaVersion":{"majorVersion":21},"libraries":[{"name":"net.fabricmc:fabric-loader:0.20.1"}]})");
        write(tlRoot / L"versions/Fabric 1.21.11/Fabric 1.21.11.json",
            R"({"id":"Fabric 1.21.11","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","javaVersion":{"majorVersion":21.0},"libraries":[{"name":"net.fabricmc:intermediary:1.21.11"},{"name":"net.fabricmc:fabric-loader:0.19.5"}]})");
        write(tlRoot / L"versions/Fabric 1.21.11/TLauncherAdditional.json", R"({"jar":"1.21.11"})");
        fs::copy_file(executable.data(), tl);
        fs::copy_file(executable.data(), ll);
        auto roots = dash::findMinecraftInstances(dual);
        auto dualProfiles = dash::findLaunchProfiles(roots, {tl, ll});
        require(dualProfiles.size() == 2 && !dualProfiles.front().automatic && !dualProfiles.back().automatic,
            "Missing Legacy bootstrap was treated as a working package");
        write(ll.parent_path() / L"launcher/bootstrap.jar", "fixture");
        write(ll.parent_path() / L"launcher/bin/legacy.jar", "fixture");
        fs::create_directories(ll.parent_path() / L"launcher/libraries");
        dualProfiles = dash::findLaunchProfiles(roots, {tl, ll});
        require(dualProfiles.size() == 2 && dualProfiles.front().automatic && dualProfiles.front().launcherPath == ll
            && dualProfiles.front().instance.directory == legacyRoot && dualProfiles.front().instance.fabricVersion == "0.20.1"
            && !dualProfiles.back().automatic && dualProfiles.back().launcherPath == tl
            && dualProfiles.back().instance.directory == tlRoot && dualProfiles.back().instance.fabricVersion == "0.19.5"
            && dualProfiles.back().instance.javaMajor == 21,
            "Equal Legacy and TLauncher labels were mixed or launch priority was wrong");
        require(!dash::canAutoLaunch(ll, inherited[1]) && !dash::canAutoLaunch(tl, *flattened),
            "Split directory or undocumented TLauncher CLI marked automatic");
        write(tlRoot / L"versions/Fabric 1.21.11/TLauncherAdditional.json", R"({"jar":"1.20.1"})");
        require(dash::enumerateMinecraftProfiles(tlRoot, tlRoot).empty(), "Conflicting TLauncher metadata was accepted");
        write(tlRoot / L"versions/Fabric 1.21.11/TLauncherAdditional.json", "{");
        require(dash::enumerateMinecraftProfiles(tlRoot, tlRoot).empty(), "Corrupt TLauncher metadata was accepted");
        fs::create_directories(package / L"java fixture/bin");
        fs::copy_file(executable.data(), package / L"java fixture/bin/java.exe");
        for (const wchar_t* name : {L"java17", L"java21", L"java25", L"java32", L"javaArm", L"javaBroken"}) {
            auto directory = (std::wstring(name) == L"java21" ? custom.profile : fixture) / name / L"bin";
            dash::winpath::create_directories(directory);
            fs::copy_file(executable.data(), dash::winpath::io(directory / L"java.exe"));
            auto probe = dash::inspectJavaRuntime(directory / L"java.exe", 17, 25);
            std::wstring family(name);
            require(probe.major == (family == L"java17" ? 17 : family == L"java25" || family == L"javaArm" ? 25 : family == L"javaBroken" ? 0 : 21),
                "Java version probe accepted unsuccessful process or returned wrong major");
            require(probe.compatible == (family != L"java32" && family != L"javaArm" && family != L"javaBroken"),
                "Java architecture probe accepted x86 or ARM, or rejected x64");
        }
        dash::LaunchRequest request;
        request.launcherPath = package / L"LL.exe";
        request.instance = *flattened;
        request.java.executable = package / L"java fixture/bin/java.exe";
        request.memoryMiB = 512;
        request.javaMinimum = 21;
        request.javaMaximum = 25;
        auto noJava = request;
        noJava.java.executable.clear();
        require(!dash::launchFabricInstance(noJava).dispatched, "Missing Java launched");
        auto excessMemory = request;
        excessMemory.memoryMiB = UINT32_MAX;
        require(!dash::launchFabricInstance(excessMemory).dispatched, "Excessive explicit heap allocation was accepted");
        auto ambiguous = request;
        ambiguous.instance.explicitGameDirectory = false;
        require(dash::launchFabricInstance(ambiguous).manualRequired, "Unknown Legacy subfolder mode was guessed");
        fs::create_directories(standard / L"home/OwnGame");
        ambiguous.instance.explicitGameDirectory = true;
        ambiguous.instance.directory = standard / L"home/OwnGame";
        require(dash::launchFabricInstance(ambiguous).manualRequired, "Different explicit game directory was silently mapped to metadata root");
        auto setup = request;
        fs::copy_file(executable.data(), package / L"LegacyLauncher.exe");
        setup.launcherPath = package / L"LegacyLauncher.exe";
        auto rejectedSetup = dash::launchFabricInstance(setup);
        require(!rejectedSetup.dispatched && !rejectedSetup.manualRequired, "Known Legacy Setup could enter manual fallback");
        for (const wchar_t* name : {L"GameSetup.exe", L"LauncherInstaller.exe"}) {
            auto path = package / name;
            fs::copy_file(executable.data(), path);
            setup.launcherPath = path;
            auto rejected = dash::launchFabricInstance(setup);
            require(!rejected.dispatched && !rejected.manualRequired, "Setup filename could enter manual fallback");
        }
        auto renamedInstaller = package / L"RenamedTool.exe";
        fs::copy_file(executable.data(), renamedInstaller);
        markFixtureAsInstaller(renamedInstaller);
        require(dash::isKnownLauncherInstaller(renamedInstaller), "Renamed Setup version identity was ignored");
        setup.launcherPath = renamedInstaller;
        auto rejectedRenamed = dash::launchFabricInstance(setup);
        require(!rejectedRenamed.dispatched && !rejectedRenamed.manualRequired, "Renamed Setup could enter manual fallback");
        auto unknown = package / L"OtherLauncher.exe";
        fs::copy_file(executable.data(), unknown);
        setup.launcherPath = unknown;
        require(dash::launchFabricInstance(setup).manualRequired, "Ordinary unsupported launcher lost explicit manual handoff");
        auto badProfile = request;
        badProfile.instance.versionId = "missing-version";
        require(!dash::launchFabricInstance(badProfile).dispatched, "Missing exact profile launched");
        write(standard / L"versions/OldFabric/OldFabric.json",
            R"({"id":"OldFabric","jar":"1.20.1","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient","libraries":[{"name":"net.fabricmc:fabric-loader:0.20.1"}]})");
        badProfile.instance.versionId = "OldFabric";
        require(!dash::launchFabricInstance(badProfile).dispatched, "Wrong Minecraft version launched");
        auto testDispatch = [&](const fs::path& selectedGame) {
            auto selected = dash::enumerateMinecraftProfiles(selectedGame, selectedGame);
            auto exact = std::find_if(selected.begin(), selected.end(), [](const auto& p) { return p.versionId == "Fabric 1.21.11"; });
            require(exact != selected.end() && exact->directory == selectedGame, "Selected game path changed in catalog");
            request.instance = *exact;
            request.settingsPath.clear();
            request.java.executable = selectedGame == customGame ? custom.profile / L"java21/bin/java.exe" : package / L"java fixture/bin/java.exe";
            request.bootstrapFallback = fixture / (selectedGame == customGame ? L"custom bootstrap" : L"temporary launch folder");
            fs::create_directories(request.bootstrapFallback);
            request.fabricSessionId = std::string(32, 'a');
            const auto folder = ".dash-loader/fabric-" + request.fabricSessionId;
            write(selectedGame / folder / "mods.txt", "fixture");
            auto launched = dash::launchFabricInstance(request);
            if (launched.manualRequired) {
                require((selectedGame == customGame || selectedGame == mixedGame)
                    && !launched.dispatched && !launched.processId && launched.commandLine.empty()
                    && launched.message.find(L"кодовій сторінці") != std::wstring::npos,
                    "Unexpected manual launch or unsafe launch after argument encoding failure");
                std::wcout << L"Native code page cannot preserve path; verified manual handoff.\n";
                return;
            }
            if (!launched.dispatched) std::cerr << "Dispatch diagnostic: " << dash::toUtf8(launched.message) << "\n";
            require(launched.dispatched && !launched.manualRequired && launched.processId != 0, "Argument-capture JVM fixture was not dispatched");
            require(launched.bootstrapProcess && GetProcessId(launched.bootstrapProcess.get()) == launched.processId,
                "Bootstrap process handle did not survive dispatch");
            require(launched.commandLine.find(L"--username") == std::wstring::npos && launched.commandLine.find(L"--usertype") == std::wstring::npos,
                "Launch invented account parameters");
            fs::path capture;
            for (int attempt = 0; attempt < 100 && capture.empty(); ++attempt) {
                auto bootstrapRoot = selectedGame == customGame || selectedGame == deepAscii ? request.bootstrapFallback : selectedGame / L".dash-loader";
                for (const auto& child : fs::directory_iterator(dash::winpath::io(bootstrapRoot)))
                    if (child.is_directory() && dash::winpath::is_regular_file(child.path() / L"captured-arguments.txt")) capture = child.path() / L"captured-arguments.txt";
                if (capture.empty()) std::this_thread::sleep_for(std::chrono::milliseconds(20));
            }
            require(!capture.empty(), "Argument-capture fixture output absent");
            std::ifstream input(capture, std::ios::binary);
            std::string captured((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
            require(captured.find("--version\nFabric 1.21.11\n") != std::string::npos, "Exact selected profile was not passed intact");
            require(captured.find("--javaargs\n-Ddash.rtxFpsCap=840 -Dfabric.modsFolder=" + folder
                + " -Dfabric.addMods=@" + folder + "/mods.txt\n") != std::string::npos, "missing Fabric session arguments");
            auto assertPath = [&](const std::string& key, const fs::path& expected) {
                auto pos = captured.find(key + "\n");
                require(pos != std::string::npos, "Missing launch path");
                pos += key.size() + 1;
                auto actual = dash::fromUtf8(captured.substr(pos, captured.find('\n', pos) - pos));
                require(fs::equivalent(dash::winpath::io(actual), dash::winpath::io(expected)), "Launcher path points to the wrong file or directory");
            };
            assertPath("--directory", selectedGame);
            assertPath("--settings", launched.settingsPath);
            assertPath("--java-executable", request.java.executable);
            auto line = launched.commandLine;
            int bytes = WideCharToMultiByte(CP_ACP, 0, line.c_str(), -1, nullptr, 0, nullptr, nullptr);
            require(bytes > 0, "Native command encoding failed");
            std::string encoded(bytes, '\0');
            std::wstring roundTrip(line.size() + 1, L'\0');
            require(WideCharToMultiByte(CP_ACP, 0, line.c_str(), -1, encoded.data(), bytes, nullptr, nullptr) == bytes
                && MultiByteToWideChar(CP_ACP, 0, encoded.data(), -1, roundTrip.data(), static_cast<int>(roundTrip.size())) > 0
                && line == roundTrip.c_str(), "Native Java command conversion corrupts a path");
            require(captured.find("\\\\?\\") == std::string::npos, "Extended path escaped into launcher arguments");
            require(captured.find("--java-executable\n") != std::string::npos && captured.find("--launch\n") != std::string::npos,
                "Automatic launch or verified Java was omitted");
            // This file belongs to the synthetic capture fixture; no launcher or account code ever opened it.
            std::ifstream preferencesFile(dash::winpath::io(launched.settingsPath), std::ios::binary);
            std::string preferences((std::istreambuf_iterator<char>(preferencesFile)), std::istreambuf_iterator<char>());
            require(preferences.find("firstRun=") == std::string::npos,
                "Generated preferences triggered Legacy's first-run welcome wizard");
            for (const char* key : {"minecraft.versions.old_beta", "minecraft.versions.old_alpha", "minecraft.versions.launcher",
                                   "gui.alerton.release", "gui.alerton.snapshot", "gui.alerton.modified"}) {
                require(preferences.find(std::string(key) + "=false\r\n") != std::string::npos,
                    "Missing editor checkbox defaults could trigger repeated settings-save confirmation");
            }
            require(preferences.find("minecraft.versions.sub.remote=false\r\n") != std::string::npos
                && preferences.find("minecraft.versions.only-installed=true\r\n") != std::string::npos,
                "Exact installed-profile launch still depends on remote version-picker refresh");
            require(preferences.find("minecraft.jre.type=custom\r\n") != std::string::npos
                && preferences.find("minecraft.jre.custom.path=" + dash::escapeJavaPropertyValue(dash::winpath::canonical(request.java.executable).wstring()) + "\r\n") != std::string::npos,
                "Current Legacy JavaManagerConfig keys were not set to verified Java");
            require(preferences.find("minecraft.xmx=512\r\n") != std::string::npos,
                "Verified user heap was not passed through the modern Legacy memory key");
            require(preferences.find("login.account") == std::string::npos && preferences.find("auth") == std::string::npos,
                "Own generated preferences manufactured account data");
            preferencesFile.close();
            request.settingsPath = launched.settingsPath;
            require(!dash::launchFabricInstance(request).dispatched, "Existing settings file was overwritten");
            std::wcout << L"Native CreateProcess argument-capture tests passed (no Minecraft executed).\n";
        };
        if (dash::findRunningMinecraft().empty()) {
            testDispatch(standard);
            testDispatch(deepAscii);
            testDispatch(customGame);
            testDispatch(mixedGame);
        } else std::wcout << L"Argument-capture dispatch skipped: real Minecraft is currently running.\n";
        std::wcout << L"Platform tests passed; fixtures at " << fixture.wstring() << L"\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
