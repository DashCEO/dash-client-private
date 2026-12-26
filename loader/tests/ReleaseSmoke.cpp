#include <windows.h>
#include <dash/Core.h>
#include <dash/WindowsPath.h>
#include <dash/ReleaseTrust.h>
#include <nlohmann/json.hpp>
#include <fstream>
#include <iostream>

namespace fs = std::filesystem;
std::string read(const fs::path& p) {
    std::ifstream f(p, std::ios::binary);
    if (!f) throw std::runtime_error("Cannot open release input");
    return {std::istreambuf_iterator<char>(f), {}};
}
int wmain(int argc, wchar_t** argv) {
    try {
        if (argc != 3) throw std::runtime_error("Usage: dash_release_smoke <release-folder> <QA-root>");
        const auto option = std::wstring_view(argv[1]);
        if (option == L"--public-download" || option == L"--visuals-download") {
            fs::path root = fs::absolute(argv[2]) / (L"public-download-" + std::to_wstring(GetCurrentProcessId()));
            if (fs::exists(root)) throw std::runtime_error("QA fixture must be new");
            dash::Core core(dash::AppPaths::under(root, option == L"--visuals-download" ? dash::Edition::Visuals : dash::Edition::Client), dash::releaseTrustStore(), [](const auto& p) {
                std::cout << p.stage << " " << p.message << " " << p.completed << '/' << p.total << '\n';
            });
            auto release = core.discoverLatest();
            auto jar = core.fetchRuntime(release);
            if (dash::Core::sha256File(jar) != release.runtime.sha256) throw std::runtime_error("Final public artifact verification failed");
            std::cout << "PASS public GitHub Latest discovery, signature, Runtime download and SHA-256 " << release.version << '\n';
            return 0;
        }
        fs::path releaseDir = fs::absolute(argv[1]);
        fs::path root = fs::absolute(argv[2]) / (L"actual-release-" + std::to_wstring(GetCurrentProcessId()));
        if (fs::exists(root)) throw std::runtime_error("QA fixture must be new");
        fs::create_directories(root);
        auto edition = fs::exists(releaseDir / "DashVisualsLoader.exe") ? dash::Edition::Visuals : dash::Edition::Client;
        dash::Core core(dash::AppPaths::under(root / L"Loader", edition), dash::releaseTrustStore());
        auto release = core.verifyRelease(read(releaseDir / L"dash-release.json"), read(releaseDir / L"dash-release.sig.json"));
        if (fs::exists(releaseDir / L"dash-loader.json") || fs::exists(releaseDir / L"dash-loader.sig.json")) {
            const auto loader = core.verifyLoaderManifest(release, read(releaseDir / L"dash-loader.json"),
                                                        read(releaseDir / L"dash-loader.sig.json"));
            const auto exe = releaseDir / loader.file;
            if (fs::file_size(exe) != loader.size || dash::Core::sha256File(exe) != loader.sha256)
                throw std::runtime_error("Loader integrity check failed");
            if (core.fetchLoaderUpdate(release, release.version))
                throw std::runtime_error("Same-version Loader update requested");
            std::cout << "PASS Loader manifest signature, binding, size, SHA-256 and same-version check\n";
        }
        for (const auto& artifact : release.dependencies) {
            fs::path source = releaseDir / artifact.file;
            if (fs::file_size(source) != artifact.size || dash::Core::sha256File(source) != artifact.sha256)
                throw std::runtime_error("Dependency integrity check failed");
            auto destination = core.paths().cache / artifact.sha256 / artifact.file;
            dash::winpath::create_directories(destination.parent_path());
            fs::copy_file(dash::winpath::io(source), dash::winpath::io(destination));
        }
        auto instance = root / L"Minecraft-instance";
        fs::create_directories(instance / L"mods");
        auto jar = releaseDir / release.runtime.file;
        auto installed = core.installRuntime(release, jar, instance, false);
        if (!installed.verified || installed.sha256 != release.runtime.sha256) throw std::runtime_error("Real release installation failed");
        auto again = core.installRuntime(release, jar, instance, false);
        if (!again.verified || !core.previewCleanup().entries.empty()) throw std::runtime_error("Idempotency or cleanup scope failed");
        std::cout << "PASS actual signed release, real runtime/dependency JARs, install, verify, idempotency\n";
        std::wcout << root.wstring() << L"\n";
        return 0;
    } catch (const std::exception& e) { std::cerr << "FAIL " << e.what() << '\n'; return 1; }
}
