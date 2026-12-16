#include "dash/LaunchCoordinator.h"
#include "dash/ReleaseTrust.h"
#include "dash/WindowsPath.h"
#include <windows.h>
#include <bcrypt.h>
#include <wincrypt.h>
#include <nlohmann/json.hpp>
#include <miniz.h>
#include <array>
#include <fstream>
#include <iostream>
#include <map>
#include <set>

namespace {
namespace fs = std::filesystem;
using Json = nlohmann::json;
void require(bool value, const char* message) { if (!value) throw std::runtime_error(message); }
void write(const fs::path& file, const std::string& value) {
    dash::winpath::create_directories(file.parent_path());
    std::ofstream out(dash::winpath::io(file), std::ios::binary | std::ios::trunc);
    out << value;
    require(out.good(), "cannot create coordinator fixture");
}
std::string read(const fs::path& path, std::uint64_t maximum = 262144) {
    require(dash::winpath::is_regular_file(path) && dash::winpath::file_size(path) <= maximum, "missing or oversized signed release metadata");
    std::ifstream in(dash::winpath::io(path), std::ios::binary);
    require(in.good(), "cannot read signed release metadata");
    return std::string(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
}
std::string hex(const unsigned char* value, std::size_t count) {
    constexpr char digits[] = "0123456789abcdef";
    std::string result;
    for (std::size_t i = 0; i < count; ++i) { result += digits[value[i] >> 4]; result += digits[value[i] & 15]; }
    return result;
}
class Signer {
public:
    Signer() {
        require(BCryptOpenAlgorithmProvider(&algorithm_, BCRYPT_ECDSA_P256_ALGORITHM, nullptr, 0) >= 0, "CNG unavailable");
        require(BCryptGenerateKeyPair(algorithm_, &key_, 256, 0) >= 0 && BCryptFinalizeKeyPair(key_, 0) >= 0, "cannot create coordinator test key");
        DWORD size = 0;
        require(BCryptExportKey(key_, nullptr, BCRYPT_ECCPUBLIC_BLOB, nullptr, 0, &size, 0) >= 0, "cannot inspect test public key");
        std::vector<unsigned char> blob(size);
        require(BCryptExportKey(key_, nullptr, BCRYPT_ECCPUBLIC_BLOB, blob.data(), size, &size, 0) >= 0, "cannot export test public key");
        trust = {{"coordinator-fixture", hex(blob.data() + sizeof(BCRYPT_ECCKEY_BLOB), 64)}};
    }
    ~Signer() { if (key_) BCryptDestroyKey(key_); if (algorithm_) BCryptCloseAlgorithmProvider(algorithm_, 0); }
    std::string sign(const std::string& manifest) {
        auto hash = dash::Core::sha256Bytes(manifest);
        std::array<unsigned char, 32> digest{};
        for (std::size_t i = 0; i < digest.size(); ++i) digest[i] = static_cast<unsigned char>(std::stoul(hash.substr(i * 2, 2), nullptr, 16));
        std::array<unsigned char, 64> signature{};
        DWORD length = 0;
        require(BCryptSignHash(key_, nullptr, digest.data(), static_cast<ULONG>(digest.size()), signature.data(), static_cast<ULONG>(signature.size()), &length, 0) >= 0
            && length == signature.size(), "cannot sign coordinator fixture");
        DWORD chars = 0;
        require(CryptBinaryToStringA(signature.data(), length, CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, nullptr, &chars), "cannot encode test signature");
        std::string encoded(chars, '\0');
        require(CryptBinaryToStringA(signature.data(), length, CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, encoded.data(), &chars), "cannot encode test signature");
        while (!encoded.empty() && encoded.back() == '\0') encoded.pop_back();
        return Json{{"schema", 1}, {"keyId", "coordinator-fixture"}, {"algorithm", "ECDSA-P256-SHA256"}, {"signature", encoded}}.dump();
    }
    dash::TrustStore trust;
private:
    BCRYPT_ALG_HANDLE algorithm_ = nullptr;
    BCRYPT_KEY_HANDLE key_ = nullptr;
};
void fixtureJar(const fs::path& file) {
    mz_zip_archive archive{};
    require(mz_zip_writer_init_heap(&archive, 0, 0) != 0, "cannot create coordinator fixture JAR");
    const std::string metadata = R"({"schemaVersion":1,"id":"dash-client","version":"1.0.34","depends":{"minecraft":"1.21.11","fabricloader":">=0.19.5","java":">=21"}})";
    bool added = mz_zip_writer_add_mem(&archive, "fabric.mod.json", metadata.data(), metadata.size(), MZ_BEST_SPEED) != 0;
    void* data = nullptr;
    size_t size = 0;
    bool finalized = added && mz_zip_writer_finalize_heap_archive(&archive, &data, &size);
    mz_zip_writer_end(&archive);
    require(finalized, "cannot finish coordinator fixture JAR");
    std::string bytes(static_cast<const char*>(data), size);
    mz_free(data);
    write(file, bytes);
}
dash::Release fixtureRelease(dash::Core& core, Signer& signer, const fs::path& jar) {
    std::string body = Json{{"schema", 1}, {"version", "1.0.34"}, {"releaseSequence", 1034},
        {"publishedAt", "2026-12-12T00:00:00Z"}, {"expiresAt", "2099-12-31T23:59:59Z"}, {"sourceCommit", std::string(40, 'a')},
        {"requirements", {{"minecraft", "1.21.11"}, {"fabricLoader", "0.19.5"}, {"javaMin", 21}, {"javaMax", 25}, {"architecture", "x64"}}},
        {"runtime", {{"role", "runtime"}, {"file", "dash-client-1.0.34.jar"},
            {"url", "https://github.com/DashCEO/dash-client-private/releases/download/v1.0.34/dash-client-1.0.34.jar"},
            {"size", dash::winpath::file_size(jar)}, {"sha256", dash::Core::sha256File(jar)}}}, {"dependencies", Json::array()}}.dump();
    return core.verifyRelease(body, signer.sign(body));
}
void seedVerifiedCache(dash::Core& core, const dash::Release& release, const fs::path& artifacts, bool runtimeRequired) {
    auto noLinks = [](const fs::path& path) {
        const auto absolute = dash::winpath::absolute(path);
        auto current = absolute.root_path();
        for (const auto& part : absolute.relative_path()) {
            current /= part;
            DWORD attributes = GetFileAttributesW(dash::winpath::io(current).c_str());
            if (attributes == INVALID_FILE_ATTRIBUTES) {
                DWORD error = GetLastError();
                require(error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND, "cannot inspect isolated cache path");
            } else require(!(attributes & FILE_ATTRIBUTE_REPARSE_POINT), "isolated cache cannot use reparse links");
        }
    };
    std::vector<dash::Artifact> files{release.runtime};
    files.insert(files.end(), release.dependencies.begin(), release.dependencies.end());
    for (const auto& file : files) {
        auto source = artifacts / dash::fromUtf8(file.file);
        if (!dash::winpath::exists(source)) {
            if (file.role == "runtime" && runtimeRequired) throw std::runtime_error("signed runtime JAR is absent from --artifacts folder");
            continue; // Core uses the signed HTTPS URL for uncached dependencies.
        }
        require(dash::winpath::is_regular_file(source) && dash::winpath::file_size(source) == file.size && dash::Core::sha256File(source) == file.sha256,
            "local artifact differs from the signed manifest");
        if (file.role == "runtime") dash::Core::inspectJar(source, "dash-client", release.runtimeVersion(), &release);
        auto destination = core.paths().cache / dash::fromUtf8(file.sha256) / dash::fromUtf8(file.file);
        noLinks(destination);
        dash::winpath::create_directories(destination.parent_path());
        noLinks(destination);
        if (dash::winpath::exists(destination)) require(dash::winpath::file_size(destination) == file.size && dash::Core::sha256File(destination) == file.sha256, "existing cache entry differs from signed artifact");
        else fs::copy_file(dash::winpath::io(source), dash::winpath::io(destination));
        require(dash::winpath::file_size(destination) == file.size && dash::Core::sha256File(destination) == file.sha256, "copied cache entry differs from signed artifact");
    }
}
dash::Settings profile(const fs::path& root, const std::string& minecraft = "1.21.11", const std::string& fabric = "0.19.5", int java = 21) {
    auto id = "fabric-loader-" + fabric + "-" + minecraft;
    write(root / "versions" / minecraft / (minecraft + ".json"), Json{{"id", minecraft}, {"javaVersion", {{"majorVersion", java}}}}.dump());
    write(root / "versions" / id / (id + ".json"), Json{{"id", id}, {"inheritsFrom", minecraft},
        {"mainClass", "net.fabricmc.loader.impl.launch.knot.KnotClient"},
        {"libraries", Json::array({Json{{"name", "net.fabricmc:fabric-loader:" + fabric}}})}}.dump());
    dash::Settings settings;
    settings.instanceDir = root;
    settings.metadataRoot = root;
    settings.versionId = id;
    settings.launcherPath = root / "intentionally-missing-launcher.exe";
    return settings;
}
void blocked(dash::Core& core, const dash::Settings& settings, const dash::Release& release, const std::string& expected, bool expectedProvider,
    const std::string& forbiddenStage = "downloading") {
    bool called = false;
    std::set<std::string> stages;
    std::string reason;
    try {
        dash::prepareAndLaunch(core, settings, [&](const dash::OperationProgress& p) { stages.insert(p.stage); }, {}, [&] { called = true; return release; }, std::chrono::milliseconds(100));
    } catch (const std::exception& error) { reason = error.what(); }
    require(!reason.empty(), "invalid launch preparation was accepted");
    require(expected.empty() || reason.find(expected) != std::string::npos, "launch preparation failed for an unexpected reason");
    require(called == expectedProvider, "release provider called at the wrong validation stage");
    require(!stages.contains(forbiddenStage) && !stages.contains("launching") && !stages.contains("running"), "invalid prerequisites reached installation or launch");
    require(!dash::winpath::exists(settings.instanceDir / L"mods/dash-client.jar") && !dash::winpath::exists(settings.instanceDir / L".dash-loader/launch-session.json"), "invalid preparation wrote runtime/session into the instance");
}
int unitTests() {
    require(dash::findRunningMinecraft().empty(), "close Minecraft before isolated coordinator prerequisite tests");
    auto fixture = fs::temp_directory_path() / (L"dash-coordinator-tests-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64()));
    dash::winpath::create_directories(fixture);
    Signer signer;
    dash::Core core(dash::AppPaths::under(fixture / "data"), signer.trust);
    auto jar = fixture / L"Збірки 漢字/dash-client-1.0.34.jar";
    fixtureJar(jar);
    auto release = fixtureRelease(core, signer, jar);

    auto legacy = profile(fixture / L"Легасі з пробілами", "1.21.11", "0.20.1");
    legacy.launcherPath = fixture / "Legacy/LL.exe";
    auto tl = profile(fixture / L"Гравець TLauncher");
    tl.launcherPath = fixture / "TL/TLauncher.exe";
    write(tl.launcherPath, "not executable");
    std::vector<dash::LaunchProfile> profiles{
        {dash::configuredProfile(tl), tl.launcherPath, false},
        {dash::configuredProfile(legacy), legacy.launcherPath, true}
    };
    auto preferred = dash::selectLaunchProfile(tl, profiles);
    require(preferred.launcherPath == legacy.launcherPath && preferred.instanceDir == legacy.instanceDir
        && preferred.metadataRoot == legacy.metadataRoot && preferred.versionId == legacy.versionId,
        "automatic Legacy choice mixed two profiles");
    tl.profilePinned = true;
    core.saveSettings(tl);
    require(core.loadSettings().profilePinned && dash::selectLaunchProfile(core.loadSettings(), profiles).launcherPath == tl.launcherPath,
        "explicit TLauncher choice lost after restart");
    tl.profilePinned = false;
    tl.manualLaunch = true;
    require(dash::selectLaunchProfile(tl, profiles).launcherPath == tl.launcherPath, "manual choice overridden");
    profiles.back().instance.fabricVersion = "0.19.4";
    require(dash::selectLaunchProfile({}, profiles).launcherPath == tl.launcherPath, "incompatible Legacy auto selected");
    tl.manualLaunch = false;
    blocked(core, tl, release, "ручного запуску", true);
    auto two = profiles;
    two.back().instance.fabricVersion = "0.20.1";
    two.front().automatic = true;
    require(dash::selectLaunchProfile({}, two).instanceDir.empty(), "indistinguishable profiles selected by list order");
    two.back().instance.family = dash::LauncherFamily::Legacy;
    require(dash::selectLaunchProfile({}, two).instanceDir == legacy.instanceDir, "a supported Legacy was not preferred");
    auto stale = tl;
    stale.profilePinned = true;
    stale.versionId = "deleted-profile";
    auto resolved = dash::selectLaunchProfile(stale, two);
    require(!resolved.profilePinned && resolved.instanceDir == legacy.instanceDir, "deleted pin overrode valid profile");
    auto other = profile(fixture / "same-profile-id", "1.21.11", "0.20.1");
    two.front().instance = dash::configuredProfile(other);
    two.front().instance.family = dash::LauncherFamily::Legacy;
    require(dash::selectLaunchProfile({}, two).instanceDir.empty(), "same label from different games was not ambiguous");
    require(dash::selectLaunchProfile(other, two).instanceDir == other.instanceDir,
        "saved directory ignored for equal profile labels");
    HANDLE competingLaunch = CreateMutexW(nullptr, FALSE, L"Local\\DashClient.PrepareAndLaunch.v1");
    require(competingLaunch != nullptr, "could not create simultaneous launch fixture");
    blocked(core, tl, release, "Loader", false);
    CloseHandle(competingLaunch);
    dash::LaunchDiagnostics diagnostic;
    auto known = profiles.back().instance;
    known.directory = fixture / "private-data/.tlauncher/legacy/Minecraft/game";
    diagnostic.selection(legacy, known);
    const auto legacyReport = diagnostic.report("1.0.43");
    require(legacyReport.find("<redacted>/.tlauncher/legacy/Minecraft/game") != std::string::npos
        && legacyReport.find("private-data") == std::string::npos
        && legacyReport.find("Release signature: not verified") != std::string::npos,
        "known game layout was lost, an unknown folder leaked or a signature success was assumed");
    profiles.front().instance.versionId = "private-data\nspoof";
    diagnostic.selection(tl, profiles.front().instance);
    diagnostic.java({fixture / "private-data/java.exe", 21, true, true, L"private-data"});
    diagnostic.release(release);
    diagnostic.step = dash::LaunchStep::Wait;
    diagnostic.hashVerified = true;
    diagnostic.bootstrapExit = 3;
    const auto report = diagnostic.report("1.0.43");
    require(report.find("private-data") == std::string::npos && report.find("spoof") == std::string::npos
        && report.find(dash::toUtf8(fixture.wstring())) == std::string::npos
        && report.find("TLauncher") != std::string::npos && report.find("Runtime SHA-256: verified") != std::string::npos
        && report.find("Release signature: verified") != std::string::npos
        && report.find("bootstrap exit code: 3") != std::string::npos
        && report.find("Minecraft exit code: not observed") != std::string::npos
        && report.find("Status: failed") != std::string::npos, "diagnostics leaked data or confused bootstrap with game");

    dash::Settings missing;
    missing.instanceDir = fixture / "missing";
    blocked(core, missing, release, "", false);
    auto noFabric = fixture / "no-fabric";
    write(noFabric / "versions/1.21.11/1.21.11.json", R"({"id":"1.21.11","javaVersion":{"majorVersion":21}})");
    missing.instanceDir = noFabric;
    blocked(core, missing, release, "Fabric", false);
    auto wrongMinecraft = profile(fixture / "wrong-minecraft", "1.20.1");
    blocked(core, wrongMinecraft, release, "1.20.1", true);
    auto oldFabric = profile(fixture / "old-fabric", "1.21.11", "0.19.4");
    blocked(core, oldFabric, release, "0.19.4", true);
    auto absentExact = profile(fixture / "absent-exact");
    absentExact.versionId = "does-not-exist";
    blocked(core, absentExact, release, "Fabric", false);
    auto ambiguous = profile(fixture / "ambiguous");
    profile(ambiguous.instanceDir, "1.21.11", "0.20.0");
    ambiguous.versionId.clear();
    blocked(core, ambiguous, release, "Fabric", false);
    auto forged = profile(fixture / "forged-provider");
    auto untrusted = release;
    untrusted.manifestBytes += " ";
    blocked(core, forged, untrusted, "signature verification failed", true);
    auto incompatibleJava = profile(fixture / "incompatible-java", "1.21.11", "0.19.5", 26);
    blocked(core, incompatibleJava, release, "Java x64", true);
    incompatibleJava.manualLaunch = true;
    blocked(core, incompatibleJava, release, "Java x64", true);
    bool providerCalled = false, cancelled = false;
    try { dash::prepareAndLaunch(core, forged, {}, [] { return true; }, [&] { providerCalled = true; return release; }); }
    catch (const std::exception&) { cancelled = true; }
    require(cancelled && !providerCalled, "cancelled preparation reached release or launch");

    // An absent launcher must fail before writing any mods. Explicit manual mode
    // can then complete a signed install and await real confirmation.
    // This fixture JAR contains metadata only and is never executed as Minecraft.
    auto deep = fixture / L"missing-launcher";
    while (deep.native().size() < 320) deep /= L"Окрема гра 漢字";
    auto launchFailure = profile(deep);
    write(launchFailure.instanceDir / "mods/third-party.jar", "unrelated mod bytes");
    auto unrelatedHash = dash::Core::sha256File(launchFailure.instanceDir / "mods/third-party.jar");
    seedVerifiedCache(core, release, jar.parent_path(), true);
    blocked(core, launchFailure, release, "лаунчер", true);
    launchFailure.manualLaunch = true;
    bool failed = false;
    std::set<std::string> stages;
    try { dash::prepareAndLaunch(core, launchFailure, [&](const auto& p) { stages.insert(p.stage); }, {}, [&] { return release; },
        std::chrono::milliseconds(80), {false, &diagnostic}); }
    catch (const std::exception&) { failed = true; }
    require(failed && stages.contains("installing") && stages.contains("manual") && !stages.contains("running")
        && diagnostic.step == dash::LaunchStep::Wait && diagnostic.hashVerified && !diagnostic.bootstrapExit,
        "manual launch did not require real confirmation or retained an old diagnostic");
    require(core.verifyInstalled(launchFailure.instanceDir).verified, "coordinator failed to install the verified fixture runtime");
    {
        const std::string id(32, 'a');
        const auto list = launchFailure.instanceDir / ".dash-loader" / ("fabric-" + id) / "mods.txt";
        core.ensureControl(launchFailure.instanceDir);
        auto plan = core.prepareFabricSession(launchFailure.instanceDir, release, id);
        const auto body = read(list);
        require(body.find("cache") != std::string::npos && body.find("third-party.jar\n") != std::string::npos
            && body.find("mods\\dash-client.jar") == std::string::npos, "incorrect Fabric mod candidate list");
        plan.reset();
        require(!dash::winpath::exists(list), "session mod list left behind");
    }
    for (bool missingJar : {false, true}) {
        auto installedJar = launchFailure.instanceDir / "mods/dash-client.jar";
        if (missingJar) require(fs::remove(dash::winpath::io(installedJar)), "could not remove the test JAR");
        else write(installedJar, "corrupt tracked fixture jar");
        stages.clear();
        try { dash::prepareAndLaunch(core, launchFailure, [&](const auto& p) { stages.insert(p.stage); }, {}, [&] { return release; }, std::chrono::milliseconds(80)); }
        catch (const std::exception&) { }
        require(stages.contains("installing") && stages.contains("launching") && !stages.contains("running"), "missing/corrupt tracked runtime short-circuited repair");
        require(core.verifyInstalled(launchFailure.instanceDir).verified, "coordinator did not repair the tracked runtime");
    }
    require(!dash::winpath::exists(launchFailure.instanceDir / ".dash-loader/launch-session.json"), "launch failure retained a secret intent");
    launchFailure.manualLaunch = true;
    launchFailure.launcherPath.clear();
    stages.clear(); failed = false;
    try { dash::prepareAndLaunch(core, launchFailure, [&](const auto& p) { stages.insert(p.stage); }, {}, [&] { return release; }, std::chrono::milliseconds(80)); }
    catch (const std::exception&) { failed = true; }
    require(failed && stages.contains("manual") && !stages.contains("installing") && !stages.contains("running"),
        "manual Store/custom launcher path reinstalled intact runtime or did not wait for actual Runtime");
    require(!dash::winpath::exists(launchFailure.instanceDir / ".dash-loader/launch-session.json"), "manual launch timeout retained a secret intent");
    require(dash::Core::sha256File(launchFailure.instanceDir / "mods/third-party.jar") == unrelatedHash, "coordinator changed an unrelated mod");
    require(dash::findRunningMinecraft().empty(), "prerequisite fixture tests unexpectedly launched a game");
    std::cout << "PASS coordinator missing game/Fabric/profile, ambiguous profile, wrong MC/Fabric/Java, signature revalidation, cancellation, signed cache/install, failed launch cleanup, unrelated mods\n";
    std::wcout << L"Fixture directory: " << fixture.native() << L"\n";
    return 0;
}
std::map<std::wstring, std::wstring> arguments(int argc, wchar_t** argv) {
    std::map<std::wstring, std::wstring> values;
    for (int i = 2; i < argc; i += 2) {
        require(i + 1 < argc && std::wstring(argv[i]).starts_with(L"--"), "expected --key value launch option");
        require(values.emplace(argv[i], argv[i + 1]).second, "duplicate launch option");
    }
    for (auto key : {L"--data", L"--manifest", L"--signature", L"--artifacts", L"--instance", L"--metadata-root", L"--profile", L"--launcher"})
        require(values.contains(key), "missing required actual-Legacy launch option");
    require(values.size() == 8 || (values.size() == 9 && values.contains(L"--timeout")), "unknown actual-Legacy launch option");
    return values;
}
// Read-only support probe. Do not print paths, account data, or custom names.
int localProfiles() {
    auto profiles = dash::findLaunchProfiles();
    const auto selected = dash::selectLaunchProfile({}, profiles);
    for (const auto& entry : profiles) {
        const auto& item = entry.instance;
        if (!item.hasFabric) continue;
        const auto family = item.family == dash::LauncherFamily::Legacy ? "Legacy"
            : item.family == dash::LauncherFamily::TLauncher ? "TLauncher"
            : item.family == dash::LauncherFamily::Minecraft ? "Minecraft"
            : item.family == dash::LauncherFamily::Shared ? "Shared" : "Custom";
        const auto mc = item.minecraftVersion.find_first_not_of("0123456789.") == std::string::npos
            ? item.minecraftVersion : "<custom>";
        const auto id = item.versionId == "Fabric " + mc || item.versionId == "fabric-loader-" + item.fabricVersion + "-" + mc
            ? item.versionId : "<custom>";
        std::cout << Json{{"family", family}, {"profile", id}, {"minecraft", mc},
            {"fabric", item.fabricVersion}, {"profileJava", item.javaMajor},
            {"compatible", dash::supportsCurrentRuntime(item)}, {"automatic", entry.automatic},
            {"selected", selected.instanceDir == item.directory && selected.versionId == item.versionId
                && selected.launcherPath == entry.launcherPath}}.dump() << '\n';
    }
    return 0;
}
int actualLegacy(int argc, wchar_t** argv) {
    auto options = arguments(argc, argv);
    auto progress = [](const dash::OperationProgress& p) { std::cout << p.stage << " " << p.message << std::endl; };
    dash::Core core(dash::AppPaths::under(fs::path(options.at(L"--data"))), dash::releaseTrustStore(), progress);
    auto release = core.verifyRelease(read(options.at(L"--manifest")), read(options.at(L"--signature"), 8192));
    seedVerifiedCache(core, release, fs::path(options.at(L"--artifacts")), true);
    dash::Settings settings;
    settings.instanceDir = fs::path(options.at(L"--instance"));
    settings.metadataRoot = fs::path(options.at(L"--metadata-root"));
    settings.versionId = dash::toUtf8(options.at(L"--profile"));
    settings.launcherPath = fs::path(options.at(L"--launcher"));
    auto selected = dash::configuredProfile(settings);
    require(selected.explicitGameDirectory && fs::equivalent(selected.launcherGameRoot, selected.directory), "actual Legacy harness requires the explicit game root to equal the metadata root");
    int timeout = options.contains(L"--timeout") ? std::stoi(options.at(L"--timeout")) : 180;
    require(timeout >= 10 && timeout <= 600, "launch timeout must be 10..600 seconds");
    std::cout << "Invoking production prepareAndLaunch with the real signed release; normal Legacy account selection may be required." << std::endl;
    auto outcome = dash::prepareAndLaunch(core, settings, progress, {}, [&] { return release; }, std::chrono::seconds(timeout));
    require(outcome.receipt.initialized && outcome.installed.verified && !outcome.manualFallback, "actual Legacy launch did not return a fully verified native launch outcome");
    std::cout << Json{{"verified", true}, {"installed", outcome.installed.verified}, {"pid", outcome.receipt.pid}, {"runtimeVersion", outcome.receipt.runtimeVersion},
        {"runtimeSha256", outcome.receipt.runtimeSha256}, {"profile", outcome.instance.versionId}, {"manualFallback", outcome.manualFallback}}.dump() << "\n";
    return 0;
}
int cachedSession(const fs::path& game, const fs::path& data, bool pauseOnly = false) {
    require(game.is_absolute() && data.is_absolute() && game.filename() == L"Minecraft-instance"
        && data.filename() == L"Loader" && data.parent_path() == game.parent_path()
        && game.parent_path().filename().native().starts_with(L"actual-release-")
        && fs::is_regular_file(game / "control-qa"), "isolated smoke fixture required");
    dash::Core core(dash::AppPaths::under(data), dash::releaseTrustStore());
    require(core.verifyInstalled(game).verified, "missing verified installation");
    core.ensureControl(game);
    Json current;
    for (const auto& file : fs::directory_iterator(data / "installations")) {
        if (file.path().extension() != ".json") continue;
        require(current.is_null(), "multiple installations in test directory");
        current = Json::parse(read(file.path(), 1024 * 1024)).at("current");
    }
    const auto release = core.verifyRelease(current.at("manifest").get<std::string>(), current.at("signature").get<std::string>());
    const auto& req = release.requirements;
    dash::RuntimeSession session({game, req.minecraft, req.fabricLoader, release.version,
        release.runtime.sha256, req.javaMin, req.javaMax});
    auto plan = core.prepareFabricSession(game, release, session.sessionId());
    std::cout << "READY " << session.sessionId() << std::endl;
    const auto receipt = session.wait(std::chrono::seconds(120));
    require(receipt.initialized, "missing receipt");
    plan.reset();
    std::cout << "RECEIPT " << receipt.pid << std::endl;
    const auto process = OpenProcess(SYNCHRONIZE, FALSE, receipt.pid);
    require(process != nullptr, "test JVM unavailable");
    bool paused = false, removed = false;
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(180);
    while (!(pauseOnly ? paused : removed) && std::chrono::steady_clock::now() < deadline && WaitForSingleObject(process, 100) == WAIT_TIMEOUT) {
        for (const auto& event : core.processRuntimeRequests()) {
            if (event.action == dash::RuntimeAction::Rejected) throw std::runtime_error(event.message);
            if (event.action == dash::RuntimeAction::Paused) {
                paused = true;
                std::cout << "PAUSED" << std::endl;
            }
            if (event.action == dash::RuntimeAction::Removed) {
                require(paused && !fs::exists(game / L"mods/dash-client.jar")
                    && WaitForSingleObject(process, 0) == WAIT_TIMEOUT, "removal must follow pause with live JVM");
                removed = true;
                std::cout << "REMOVED" << std::endl;
            }
        }
    }
    CloseHandle(process);
    if (pauseOnly) require(paused && !removed && core.verifyInstalled(game).verified, "pause changed installation");
    else require(removed, "missing live removal");
    return 0;
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 2 && std::wstring(argv[1]) == L"--profiles") return localProfiles();
        if (argc == 4 && std::wstring(argv[1]) == L"--session") return cachedSession(argv[2], argv[3]);
        if (argc == 4 && std::wstring(argv[1]) == L"--pause-only") return cachedSession(argv[2], argv[3], true);
        if (argc > 1 && std::wstring(argv[1]) == L"--legacy") return actualLegacy(argc, argv);
        require(argc == 1, "use no arguments for nonlaunch tests, or --legacy with explicit launch options");
        return unitTests();
    } catch (const std::exception& error) { std::cerr << "FAIL " << error.what() << "\n"; return 1; }
}
