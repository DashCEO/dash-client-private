#include "dash/LaunchCoordinator.h"
#include "dash/ReleaseTrust.h"
#include "dash/WindowsPath.h"
#include <miniz.h>
#include <fstream>
#include <iostream>
#include <stdexcept>

namespace {
namespace fs = std::filesystem;
namespace wp = dash::winpath;
constexpr char originalHash[] = "59982878600f87d3eaa65207f2f6333350ea95256ae58d0f7df6eac651af10ed";

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

void writeOtherMod(const fs::path& destination) {
    constexpr char metadata[] = R"({"schemaVersion":1,"id":"qa-other-mod","version":"1.0.0"})";
    mz_zip_archive zip{};
    require(mz_zip_writer_init_heap(&zip, 0, 0) != 0, "Cannot create test mod");
    void* bytes = nullptr;
    std::size_t size = 0;
    const bool ok = mz_zip_writer_add_mem(&zip, "fabric.mod.json", metadata, sizeof(metadata) - 1, MZ_BEST_SPEED)
        && mz_zip_writer_finalize_heap_archive(&zip, &bytes, &size);
    mz_zip_writer_end(&zip);
    std::ofstream output(wp::io(destination), std::ios::binary);
    if (ok) output.write(static_cast<const char*>(bytes), static_cast<std::streamsize>(size));
    mz_free(bytes);
    output.close();
    require(ok && output.good(), "Cannot write test mod");
}

void exercise(const fs::path& source, const std::string& version, const fs::path& recoveryDir, const fs::path& root) {
    dash::Core core(dash::AppPaths::under(root / L"Loader"), dash::releaseTrustStore());
    dash::MinecraftInstance profile;
    profile.directory = root / L"Fabric профіль 1.21.11";
    profile.versionId = "fabric-loader-0.19.5-1.21.11";
    profile.minecraftVersion = "1.21.11";
    profile.fabricVersion = "0.19.5";
    profile.javaMajor = 21;
    profile.recognized = profile.hasFabric = true;
    const auto mod = profile.directory / L"mods" / L"qa-other-mod.jar";
    const auto config = profile.directory / L"config" / L"dash-client.json";
    wp::create_directories(mod.parent_path());
    wp::create_directories(config.parent_path());
    writeOtherMod(mod);
    require((std::ofstream(wp::io(config)) << R"({"preserve":true})").good(), "Cannot write test config");
    const auto modHash = dash::Core::sha256File(mod);
    const auto configHash = dash::Core::sha256File(config);
    const auto modTime = fs::last_write_time(wp::io(mod));
    const auto configTime = fs::last_write_time(wp::io(config));

    const auto original = core.readSignedBundle(source, version, true);
    const auto prior = core.installRuntime(original, source / original.runtime.file, profile.directory, false);
    require(prior.verified && prior.version == version && prior.sha256 == original.runtime.sha256,
            "Could not establish managed source installation");
    core.ensureControl(profile.directory);
    const auto recovery = core.readSignedBundle(recoveryDir, "1.0.42", true);
    require(recovery.version == "1.0.42" && recovery.sequence == 43 && recovery.runtimeVersion() == "1.0.39"
            && recovery.runtime.sha256 == originalHash, "Unexpected recovery bundle");

    const auto priorTime = fs::last_write_time(wp::io(prior.runtimePath));
    require(!dash::recoverManagedRuntime(core, profile, recovery, true), "Recovery ran during gameplay");
    auto mismatch = profile;
    mismatch.minecraftVersion = "1.21.10";
    require(!dash::recoverManagedRuntime(core, mismatch, recovery, false), "Recovery accepted mismatched Minecraft");
    auto unexpected = prior;
    unexpected.sha256[0] = unexpected.sha256[0] == '0' ? '1' : '0';
    require(!recovery.canRecover(unexpected), "Recovery accepted an unexpected source hash");
    bool changed = false;
    try { core.installRuntime(recovery, recoveryDir / recovery.runtime.file, profile.directory, false, false, unexpected.sha256); }
    catch (const dash::CoreError&) { changed = true; }
    require(changed, "A concurrent installation change was not detected");
    auto altered = recovery;
    ++altered.sequence;
    require(!altered.isRecovery(), "Unexpected sequence enabled recovery");
    altered = recovery;
    altered.runtime.sha256[0] = '0';
    require(!altered.isRecovery(), "Unknown target hash enabled recovery");
    require(fs::last_write_time(wp::io(prior.runtimePath)) == priorTime
            && dash::Core::sha256File(prior.runtimePath) == prior.sha256, "Skipped recovery modified the source JAR");

    const auto result = dash::recoverManagedRuntime(core, profile, recovery, false);
    require(result && result->verified && result->version == "1.0.39" && result->sha256 == originalHash
            && result->runtimePath == prior.runtimePath, "Recovery did not replace the managed Runtime");
    require(dash::Core::inspectJar(result->runtimePath, "dash-client", "1.0.39") == "1.0.39"
            && dash::Core::sha256File(result->runtimePath) == originalHash, "Restored JAR differs from original 1.0.39");
    const auto restoredTime = fs::last_write_time(wp::io(result->runtimePath));
    dash::Core reopened(dash::AppPaths::under(root / L"Loader"), dash::releaseTrustStore());
    reopened.ensureControl(profile.directory);
    require(!dash::recoverManagedRuntime(reopened, profile, recovery, false), "Repeated recovery was not a no-op");
    bool rejected = false;
    try { reopened.readSignedBundle(source, version, true); }
    catch (const dash::CoreError&) { rejected = true; }
    require(rejected, "Previously signed older sequence accepted after recovery");
    const auto installed = reopened.verifyInstalled(profile.directory);
    require(installed.verified && installed.version == "1.0.39" && installed.sha256 == originalHash
            && fs::last_write_time(wp::io(installed.runtimePath)) == restoredTime, "Recovery was not persistent");
    require(dash::Core::sha256File(mod) == modHash && fs::last_write_time(wp::io(mod)) == modTime
            && dash::Core::sha256File(config) == configHash && fs::last_write_time(wp::io(config)) == configTime,
            "Unrelated mod or config was modified");
    std::cout << "PASS signed " << version << " -> 1.0.39, guard checks, identity, persistence, replay rejection, preservation\n";
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        require(argc == 5, "Usage: dash_recovery_smoke <signed-40-dir> <signed-41-dir> <signed-recovery-dir> <fresh-qa-root>");
        const auto root = fs::absolute(argv[4]).lexically_normal();
        require(fs::create_directories(wp::io(root)), "QA root must be new");
        const auto recovery = fs::absolute(argv[3]);
        exercise(fs::absolute(argv[1]), "1.0.40", recovery, root / L"from-40");
        exercise(fs::absolute(argv[2]), "1.0.41", recovery, root / L"from-41");
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "FAIL " << error.what() << '\n';
        return 1;
    }
}
