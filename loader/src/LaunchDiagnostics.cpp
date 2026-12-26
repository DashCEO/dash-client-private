#include "dash/LaunchDiagnostics.h"
#include <cwchar>
#include <sstream>

namespace dash {
namespace {
std::string version(const std::string& raw) {
    if (raw.empty()) return "unknown";
    return raw.size() <= 32 && raw.find_first_not_of("0123456789.") == std::string::npos
        ? raw : "<custom>";
}

std::string gameLocation(const std::filesystem::path& game) {
    if (game.empty()) return "unknown";
    // Keep only known launcher layout suffixes. Never serialize custom
    // folder names, even when the home directory is on a different drive.
    auto suffix = [&](std::initializer_list<const wchar_t*> reversed) {
        auto path = game;
        for (const auto* segment : reversed) {
            if (_wcsicmp(path.filename().c_str(), segment)) return false;
            path = path.parent_path();
        }
        return true;
    };
    if (suffix({L"game", L"Minecraft", L"legacy", L".tlauncher"}))
        return "<redacted>/.tlauncher/legacy/Minecraft/game";
    if (suffix({L"game", L"Minecraft", L"legacy_beta", L".tlauncher"}))
        return "<redacted>/.tlauncher/legacy_beta/Minecraft/game";
    if (suffix({L"game", L"LegacyLauncher"})) return "<redacted>/LegacyLauncher/game";
    if (suffix({L".minecraft"})) return "<redacted>/.minecraft";
    return "<custom>";
}

std::string reason(LaunchStep step) {
    switch (step) {
    case LaunchStep::Discovery: return "discovery or installation state";
    case LaunchStep::Profile: return "missing or ambiguous Fabric profile";
    case LaunchStep::AlreadyRunning: return "Minecraft is already running";
    case LaunchStep::Environment: return "Windows, architecture or RAM requirements";
    case LaunchStep::Manifest: return "release download, manifest or signature";
    case LaunchStep::Minecraft: return "unsupported Minecraft version";
    case LaunchStep::Fabric: return "incompatible Fabric Loader";
    case LaunchStep::Launcher: return "missing or unsupported launcher";
    case LaunchStep::Java: return "Java version, architecture or availability";
    case LaunchStep::Storage: return "storage capacity or access";
    case LaunchStep::Download: return "download or artifact verification";
    case LaunchStep::Install: return "installation or dependency check";
    case LaunchStep::Verify: return "local JAR verification or version mismatch";
    case LaunchStep::Session: return "runtime session preparation";
    case LaunchStep::Dispatch: return "launcher dispatch";
    case LaunchStep::Wait: return "no valid authenticated runtime confirmation";
    case LaunchStep::Confirmed: return "none";
    }
    return "unknown";
}
}

void LaunchDiagnostics::selection(const Settings& settings, const MinecraftInstance& profile) {
    const auto name = settings.launcherPath.filename().wstring();
    launcher_ = settings.manualLaunch ? "manual"
        : !_wcsicmp(name.c_str(), L"LL.exe") ? "Legacy"
        : !_wcsnicmp(name.c_str(), L"TLauncher", 9) ? "TLauncher"
        : !_wcsicmp(name.c_str(), L"MinecraftLauncher.exe") ? "Minecraft Launcher"
        : name.empty() ? "missing" : "other";
    const auto& game = profile.directory.empty() ? settings.instanceDir : profile.directory;
    const auto& root = profile.launcherGameRoot.empty() ? settings.metadataRoot : profile.launcherGameRoot;
    directory_ = gameLocation(game);
    layout_ = root.empty() || game.empty() ? "unknown"
        : !_wcsicmp(game.c_str(), root.c_str()) ? "same root" : "separate metadata root";
    minecraft_ = version(profile.minecraftVersion);
    fabric_ = version(profile.fabricVersion);
    const auto& id = profile.versionId.empty() ? settings.versionId : profile.versionId;
    profile_ = id.empty() ? "none" : id == "fabric-loader-" + fabric_ + "-" + minecraft_
        || id == "Fabric " + minecraft_ ? id : "<custom>";
}

void LaunchDiagnostics::java(const JavaRuntime& runtime) {
    const auto name = runtime.executable.filename();
    javaPath_ = name.empty() ? "unknown" : !_wcsicmp(name.c_str(), L"java.exe")
        ? "<redacted>/java.exe" : !_wcsicmp(name.c_str(), L"javaw.exe") ? "<redacted>/javaw.exe" : "<custom>";
    javaMajor_ = runtime.major;
    javaArch_ = runtime.x64 ? "x64" : "not confirmed x64";
}

void LaunchDiagnostics::release(const Release& value) {
    runtime_ = version(value.runtimeVersion());
    signatureVerified_ = true;
}

void LaunchDiagnostics::confirm(const RuntimeReceipt& receipt) {
    if (!receipt.initialized) return;
    actualFabric_ = version(receipt.fabricLoader);
    javaMajor_ = receipt.javaMajor;
    javaArch_ = receipt.javaArchitecture == "x64" ? "x64" : "unknown";
    step = LaunchStep::Confirmed;
}

std::string LaunchDiagnostics::report(const std::string& loaderVersion) const {
    auto field = [](const std::string& v) { return v.empty() ? "unknown" : v; };
    auto code = [](const auto& value) { return value ? std::to_string(*value) : "not observed"; };
    std::ostringstream out;
    out << (edition == Edition::Visuals ? "DashVisuals Loader " : "DashClient Loader ") << version(loaderVersion)
        << "\nLauncher: " << field(launcher_)
        << "\nGame directory: " << field(directory_) << " (" << field(layout_) << ")"
        << "\nRequested version ID: " << field(profile_)
        << "\nMinecraft: " << field(minecraft_)
        << "\nSelected Fabric: " << field(fabric_)
        << "\nConfirmed Fabric: " << field(actualFabric_)
        << "\nJava executable: " << field(javaPath_)
        << "\nJava: " << (javaMajor_ ? std::to_string(javaMajor_) : "unknown") << " " << field(javaArch_)
        << "\nRuntime: " << field(runtime_)
        << "\nRelease signature: " << (signatureVerified_ ? "verified" : "not verified")
        << "\nRuntime SHA-256: " << (hashVerified ? "verified" : "not verified")
        << "\nStatus: " << (step == LaunchStep::Confirmed ? "confirmed" : "failed")
        << "\nFailure: " << reason(step)
        << "\nLegacy bootstrap exit code: " << code(bootstrapExit)
        << "\nMinecraft exit code: " << code(gameExit) << "\n";
    return out.str();
}
}
