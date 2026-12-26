#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <winioctl.h>
#include <bcrypt.h>
#include <wincrypt.h>
#include "dash/Core.h"
#include "dash/WindowsPath.h"
#include "dash/ReleaseTrust.h"
#include "dash/DisplayLayout.h"
#include <nlohmann/json.hpp>
#include <miniz.h>
#include <array>
#include <cstring>
#include <fstream>
#include <functional>
#include <iostream>
#include <stdexcept>

namespace {
using Json = nlohmann::json;
namespace fs = std::filesystem;
namespace wp = dash::winpath;

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}
void rejects(const std::function<void()>& operation, const char* message) {
    bool rejected = false;
    try { operation(); } catch (const std::exception&) { rejected = true; }
    require(rejected, message);
}
void write(const fs::path& file, const std::string& text) {
    wp::create_directories(file.parent_path());
    std::ofstream output(wp::io(file), std::ios::binary | std::ios::trunc);
    output << text;
    require(output.good(), "test fixture write failed");
}
void linkTestDirectory(const fs::path& target, const fs::path& link) {
    std::error_code ec;
    fs::create_directory_symlink(target, link, ec);
    if (!ec) return;
    // A stock Windows user may lack the symbolic-link privilege. An NTFS
    // junction exercises the same directory reparse guard without elevation.
    struct MountPoint {
        DWORD tag = IO_REPARSE_TAG_MOUNT_POINT;
        WORD length{}, reserved{}, targetOffset{}, targetLength{}, labelOffset{}, labelLength{};
        wchar_t names[2048]{};
    } data;
    const auto label = target.native(), path = L"\\??\\" + label;
    require(path.size() + label.size() + 2 <= std::size(data.names), "test directory link too long");
    data.targetLength = static_cast<WORD>(path.size() * sizeof(wchar_t));
    data.labelOffset = data.targetLength + sizeof(wchar_t);
    data.labelLength = static_cast<WORD>(label.size() * sizeof(wchar_t));
    data.length = static_cast<WORD>(8 + data.labelOffset + data.labelLength + sizeof(wchar_t));
    std::memcpy(data.names, path.c_str(), data.targetLength);
    std::memcpy(data.names + path.size() + 1, label.c_str(), data.labelLength);
    require(fs::create_directory(link), "cannot create junction fixture");
    auto handle = CreateFileW(link.c_str(), GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS, nullptr);
    require(handle != INVALID_HANDLE_VALUE, "cannot open junction fixture");
    DWORD written{};
    auto ok = DeviceIoControl(handle, FSCTL_SET_REPARSE_POINT, &data, 8 + data.length,
        nullptr, 0, &written, nullptr);
    CloseHandle(handle);
    require(ok, "directory reparse fixture unavailable");
    std::cout << "Directory reparse test uses an NTFS junction\n";
}
std::string hex(const unsigned char* data, std::size_t count) {
    constexpr char chars[] = "0123456789abcdef";
    std::string out;
    for (std::size_t i = 0; i < count; ++i) { out += chars[data[i] >> 4]; out += chars[data[i] & 15]; }
    return out;
}
std::vector<unsigned char> unhex(const std::string& data) {
    std::vector<unsigned char> out;
    for (std::size_t i = 0; i < data.size(); i += 2) out.push_back(static_cast<unsigned char>(std::stoul(data.substr(i, 2), nullptr, 16)));
    return out;
}
class Signer {
public:
    Signer() {
        require(BCryptOpenAlgorithmProvider(&algorithm_, BCRYPT_ECDSA_P256_ALGORITHM, nullptr, 0) >= 0, "CNG unavailable");
        require(BCryptGenerateKeyPair(algorithm_, &key_, 256, 0) >= 0, "keypair generation failed");
        require(BCryptFinalizeKeyPair(key_, 0) >= 0, "keypair finalization failed");
        DWORD bytes = 0;
        require(BCryptExportKey(key_, nullptr, BCRYPT_ECCPUBLIC_BLOB, nullptr, 0, &bytes, 0) >= 0, "key export failed");
        std::vector<unsigned char> blob(bytes);
        require(BCryptExportKey(key_, nullptr, BCRYPT_ECCPUBLIC_BLOB, blob.data(), bytes, &bytes, 0) >= 0, "public key export failed");
        trust = {{"test-key", hex(blob.data() + sizeof(BCRYPT_ECCKEY_BLOB), 64)}};
    }
    ~Signer() { if (key_) BCryptDestroyKey(key_); if (algorithm_) BCryptCloseAlgorithmProvider(algorithm_, 0); }
    std::string signature(const std::string& manifest) const {
        auto digest = unhex(dash::Core::sha256Bytes(manifest));
        std::array<unsigned char, 64> raw{};
        DWORD bytes = 0;
        require(BCryptSignHash(key_, nullptr, digest.data(), static_cast<ULONG>(digest.size()), raw.data(),
            static_cast<ULONG>(raw.size()), &bytes, 0) >= 0 && bytes == raw.size(), "signing failed");
        DWORD length = 0;
        require(CryptBinaryToStringA(raw.data(), static_cast<DWORD>(raw.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, nullptr, &length), "base64 failed");
        std::string encoded(length, '\0');
        require(CryptBinaryToStringA(raw.data(), static_cast<DWORD>(raw.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, encoded.data(), &length), "base64 failed");
        while (!encoded.empty() && encoded.back() == '\0') encoded.pop_back();
        return Json{{"schema", 1}, {"keyId", "test-key"}, {"algorithm", "ECDSA-P256-SHA256"}, {"signature", encoded}}.dump();
    }
    dash::TrustStore trust;
private:
    BCRYPT_ALG_HANDLE algorithm_ = nullptr;
    BCRYPT_KEY_HANDLE key_ = nullptr;
};

void jar(const fs::path& file, const std::string& version, const std::string& mod = "dash-client", bool visuals = false) {
    mz_zip_archive archive{};
    require(mz_zip_writer_init_heap(&archive, 0, 0) != 0, "cannot create test jar");
    std::string metadata = Json{{"schemaVersion", 1}, {"id", mod}, {"version", version},
        {"depends", {{"minecraft", "1.21.11"}, {"fabricloader", ">=0.19.5"}, {"java", ">=21"}}}}.dump();
    if (visuals) {
        auto info = Json::parse(metadata);
        info["custom"]["dash:edition"] = "visuals";
        metadata = info.dump();
    }
    bool added = mz_zip_writer_add_mem(&archive, "fabric.mod.json", metadata.data(), metadata.size(), MZ_BEST_SPEED) != 0;
    void* data = nullptr;
    size_t size = 0;
    bool finalized = added && mz_zip_writer_finalize_heap_archive(&archive, &data, &size);
    mz_zip_writer_end(&archive);
    require(finalized, "cannot finalize test jar");
    std::string bytes(static_cast<const char*>(data), size);
    mz_free(data);
    write(file, bytes);
}

Json manifest(const fs::path& jarPath, const std::string& version, int sequence) {
    return Json{
        {"schema", 1}, {"version", version}, {"releaseSequence", sequence},
        {"publishedAt", "2026-12-12T00:00:00Z"}, {"expiresAt", "2099-12-31T23:59:59Z"},
        {"sourceCommit", std::string(40, 'a')},
        {"requirements", {{"minecraft", "1.21.11"}, {"fabricLoader", "0.19.5"}, {"javaMin", 21}, {"javaMax", 25}, {"architecture", "x64"}}},
        {"runtime", {{"role", "runtime"}, {"file", "dash-client-" + version + ".jar"},
            {"url", "https://github.com/DashCEO/dash-client-private/releases/download/v" + version + "/dash-client-" + version + ".jar"},
            {"size", wp::file_size(jarPath)}, {"sha256", dash::Core::sha256File(jarPath)}}},
        {"dependencies", Json::array()}
    };
}

void shortPathCleanupRegression(const fs::path& temporary) {
    auto fixture = temporary / "long-cleanup-ownership-directory";
    dash::Core longCore(dash::AppPaths::under(fixture), {});
    auto ownedFile = longCore.paths().downloads / "owned-temporary-download.part";
    const std::string contents = "owned temporary bytes";
    write(ownedFile, contents);
    write(longCore.paths().logs / "keep.log", "diagnostics stay");
    write(longCore.paths().root / "temporary-ownership.json", Json{{"schema", 1}, {"files", {
        {"downloads/owned-temporary-download.part", {{"id", "short-path-test"}, {"category", "download"}}},
        {"logs/keep.log", {{"id", "forged"}, {"category", "download"}}}
    }}}.dump());
    DWORD count = GetShortPathNameW(fixture.c_str(), nullptr, 0);
    require(count && count <= 32768, "cannot query short-path fixture");
    std::wstring shortPath(count, L'\0');
    DWORD used = GetShortPathNameW(fixture.c_str(), shortPath.data(), count);
    require(used && used < count, "cannot read short-path fixture");
    shortPath.resize(used);
    auto fullPath = fs::absolute(fixture).lexically_normal().native();
    if (_wcsicmp(fullPath.c_str(), shortPath.c_str()) == 0) {
        std::cout << "SKIP 8.3 alias regression: volume has no short-name alias\n";
        return;
    }
    dash::Core shortCore(dash::AppPaths::under(shortPath), {});
    auto plan = shortCore.previewCleanup();
    require(plan.entries.size() == 1 && plan.totalBytes == contents.size(), "short-path cleanup skipped owned file or included protected file");
    auto cleaned = shortCore.clean(plan);
    require(cleaned.deletedFiles == 1 && cleaned.deletedBytes == contents.size() && !fs::exists(ownedFile)
        && fs::exists(longCore.paths().logs / "keep.log"), "short-path cleanup identity verification failed");
    std::cout << "PASS short-path ownership preview and exact-handle cleanup\n";
}

Json readFixture(const fs::path& path) {
    std::ifstream stream(wp::io(path), std::ios::binary);
    return Json::parse(stream);
}

std::uint64_t processStart(HANDLE process) {
    FILETIME created{}, exit{}, kernel{}, user{};
    require(GetProcessTimes(process, &created, &exit, &kernel, &user), "cannot read test process time");
    return ((std::uint64_t(created.dwHighDateTime) << 32) | created.dwLowDateTime) / 10000ULL - 11644473600000ULL;
}

// A real short-lived child allows testing the exact Windows process exit
// boundary. No installed game, Java process or profile is touched.
struct TestProcess {
    PROCESS_INFORMATION process{};
    HANDLE done = nullptr;
    TestProcess() {
        WCHAR executable[32768]{};
        require(GetModuleFileNameW(nullptr, executable, 32768) > 0, "cannot resolve test binary");
        auto name = L"Local\\DashCoreTest-" + std::to_wstring(GetCurrentProcessId());
        done = CreateEventW(nullptr, TRUE, FALSE, name.c_str());
        require(done && GetLastError() != ERROR_ALREADY_EXISTS, "cannot create test process signal");
        std::wstring args = L"\""+ std::wstring(executable) + L"\" --control-child " + name;
        STARTUPINFOW startup{};
        startup.cb = sizeof(startup);
        require(CreateProcessW(executable, args.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW,
            nullptr, nullptr, &startup, &process), "cannot start test process");
        CloseHandle(process.hThread);
    }
    void finish() {
        SetEvent(done);
        require(WaitForSingleObject(process.hProcess, 15000) == WAIT_OBJECT_0, "child did not exit");
        DWORD code = 1;
        require(GetExitCodeProcess(process.hProcess, &code) && !code, "test process failed");
    }
    ~TestProcess() { SetEvent(done); CloseHandle(done); CloseHandle(process.hProcess); }
};

Json commandFixture(const Json& grant, const std::string& action, DWORD pid, std::uint64_t start) {
    std::string payload = "1\n" + action + "\n" + grant.at("installationId").get<std::string>() + "\n"
        + grant.at("runtimeSha256").get<std::string>() + "\n" + std::to_string(pid) + "\n" + std::to_string(start);
    auto key = unhex(grant.at("secret").get<std::string>());
    BCRYPT_ALG_HANDLE algorithm{};
    require(BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, BCRYPT_ALG_HANDLE_HMAC_FLAG) >= 0,
        "cannot start test HMAC");
    std::array<unsigned char, 32> digest{};
    auto status = BCryptHash(algorithm, key.data(), static_cast<ULONG>(key.size()),
        reinterpret_cast<PUCHAR>(payload.data()), static_cast<ULONG>(payload.size()), digest.data(), 32);
    BCryptCloseAlgorithmProvider(algorithm, 0);
    require(status >= 0, "cannot create test HMAC");
    return Json{{"schema", 1}, {"action", action}, {"installationId", grant.at("installationId")},
        {"runtimeSha256", grant.at("runtimeSha256")}, {"pid", pid}, {"startedMs", start},
        {"mac", hex(digest.data(), digest.size())}};
}

void editionIsolationTests(const fs::path& root, Signer& signer, const fs::path& clientJar) {
    const auto shared = root / "editions";
    const auto game = shared / "instance";
    const auto active = game / "mods" / "dash-client.jar";
    const auto other = game / "mods" / "independent.jar";
    const auto visualJar = shared / "dash-visuals-1.0.33.jar";
    dash::Core full(dash::AppPaths::under(shared / "data"), signer.trust);
    dash::Core visual(dash::AppPaths::under(shared / "data", dash::Edition::Visuals), signer.trust);
    require(full.paths().pin() != visual.paths().pin() && full.paths().cache != visual.paths().cache,
            "edition update state must be separate");
    require(dash::AppPaths::under(visual.paths().dataRoot(), dash::Edition::Visuals).root == visual.paths().root,
            "updater restart nested the private Visuals data directory");
    jar(visualJar, "1.0.33", "dash-visuals", true);
    jar(other, "1.0.33", "independent");
    const auto original = dash::Core::sha256File(other);
    auto f = manifest(clientJar, "1.0.33", 1033).dump();
    auto v = manifest(visualJar, "1.0.33", 1);
    v["edition"] = "visuals";
    v["runtime"]["file"] = "dash-visuals-1.0.33.jar";
    v["runtime"]["url"] = "https://github.com/DashCEO/dash-client-private/releases/download/visuals-v1.0.33/dash-visuals-1.0.33.jar";
    const auto a = full.verifyRelease(f, signer.signature(f));
    const auto b = visual.verifyRelease(v.dump(), signer.signature(v.dump()));
    rejects([&]{ full.verifyRelease(b.manifestBytes, b.signatureBytes); }, "client accepted visuals");
    rejects([&]{ visual.verifyRelease(a.manifestBytes, a.signatureBytes); }, "visuals accepted client");
    rejects([&]{ dash::Core::inspectJar(clientJar, "dash-client", a.version, &b); }, "missing visual marker accepted");
    rejects([&]{ dash::Core::inspectJar(visualJar, "dash-client", b.version, &a); }, "wrong visual marker accepted");
    require(full.installRuntime(a, clientJar, game, false).verified, "initial client install");
    rejects([&]{ visual.installRuntime(b, visualJar, game, true); }, "switched during game");
    require(dash::Core::sha256File(active) == a.runtime.sha256, "active client changed");
    require(visual.installRuntime(b, visualJar, game, false).verified, "install visuals next to client");
    const auto privateDir = game / ".dash-visuals";
    const auto visualActive = privateDir / "mods" / "dash-visuals.jar";
    auto requireBoth = [&] {
        require(full.verifyInstalled(game).verified && visual.verifyInstalled(game).verified, "independent installs not verified");
        require(dash::Core::sha256File(active) == a.runtime.sha256 && dash::Core::sha256File(visualActive) == b.runtime.sha256,
                "installation changed another edition");
        require(dash::Core::sha256File(other) == original, "unrelated mod overwritten");
    };
    requireBoth();
    auto remove = [&](dash::Core& target, dash::Core& opposite, const fs::path& dir) {
        TestProcess child;
        auto cmd = commandFixture(readFixture(dir / "control.json"), "remove", child.process.dwProcessId, processStart(child.process.hProcess));
        child.finish();
        write(dir / "remove.json", cmd.dump());
        require(opposite.processRuntimeRequests().empty(), "other loader consumed removal");
        auto events = target.processRuntimeRequests();
        if (!events.empty() && events[0].action != dash::RuntimeAction::Removed) std::cerr << events[0].message << "\n";
        require(events.size() == 1 && events[0].instanceDir == fs::canonical(game) &&
            events[0].action == dash::RuntimeAction::Removed && opposite.verifyInstalled(game).verified, "removal crossed products");
    };
    remove(visual, full, privateDir / ".dash-loader");
    require(!fs::exists(visualActive) && visual.installRuntime(b, visualJar, game, false, true).verified, "visuals reinstall");
    requireBoth();
    remove(full, visual, game / ".dash-loader");
    require(!fs::exists(active) && full.installRuntime(a, clientJar, game, false, true).verified, "full reinstall");
    requireBoth();
    write(active, "externally changed");
    require(visual.installRuntime(b, visualJar, game, false).verified, "unverified client prevented Visuals installation");
    auto files = visual.prepareFabricSession(game, b, std::string(32, 'a'));
    auto list = privateDir / ".dash-loader" / ("fabric-" + std::string(32, 'a')) / "mods.txt";
    std::ifstream in(list);
    std::string paths{std::istreambuf_iterator<char>(in), {}};
    require(paths.find("dash-visuals-") != std::string::npos && paths.find("dash-client.jar") == std::string::npos,
            "Fabric list mixed the two mods");
    require(dash::Core::sha256File(active) == dash::Core::sha256Bytes("externally changed"), "unowned file overwritten");
    std::cout << "PASS editions: coexistence, closed game, isolated removal and reinstall, foreign JAR, separate Fabric list\n";
}


void controlTests(const fs::path& temporary, const Signer& signer, const fs::path& jarFile) {
    using Action = dash::RuntimeAction;
    auto paths = dash::AppPaths::under(temporary / "control-data");
    const auto& keys = signer.trust;
    dash::Core core(paths, keys);
    auto api = temporary / "fixtures" / "fabric-api.jar";
    jar(api, "1.2.3", "fabric-api");
    auto apiHash = dash::Core::sha256File(api);
    auto cache = paths.cache / apiHash / "fabric-api.jar";
    fs::create_directories(cache.parent_path());
    fs::copy_file(api, cache);
    auto releaseData = manifest(jarFile, "1.0.33", 1033);
    releaseData["dependencies"].push_back(Json{{"file", "fabric-api.jar"}, {"role", "fabric-api"},
        {"url", "https://maven.fabricmc.net/test/fabric-api.jar"}, {"sha256", apiHash}, {"size", fs::file_size(api)}});
    auto release = core.verifyRelease(releaseData.dump(), signer.signature(releaseData.dump()));
    auto game = temporary / L"instance \u0413\u0440\u0430";
    auto other = temporary / "other instance";
    auto mailbox = game / ".dash-loader";
    auto pending = mailbox / "remove.json";
    auto own = game / "mods" / "dash-client.jar";
    fs::create_directories(other / "mods");
    fs::create_directories(game / "mods");
    fs::copy_file(jarFile, other / "mods" / "dash-client.jar");
    rejects([&] { core.ensureControl(other); }, "unmanaged file adopted");
    auto unrelated = game / "mods" / "unrelated.jar";
    auto config = game / "config" / "dash-client.json";
    auto log = game / "logs" / "latest.log";
    for (auto path : {unrelated, config, log}) write(path, "untouched");
    auto unchanged = [&] {
        for (auto path : {unrelated, config, log})
            require(dash::Core::sha256File(path) == dash::Core::sha256Bytes("untouched"), "unrelated file affected");
        require(dash::Core::sha256File(other / "mods" / "dash-client.jar") == release.runtime.sha256, "wrong instance modified");
    };
    core.installRuntime(release, jarFile, game, false);
    auto dependency = game / "mods" / "fabric-api.jar";
    require(dash::Core::sha256File(dependency) == apiHash, "dependency fixture failed");
    auto grant = readFixture(mailbox / "control.json");
    auto registry = fs::directory_iterator(paths.root / "installations")->path();
    core.ensureControl(game);
    require(readFixture(mailbox / "control.json") == grant, "grant changed during idempotent initialization");
    dash::Settings settings{};
    settings.instanceDir = other;
    core.saveSettings(settings);
    TestProcess child;
    auto pid = child.process.dwProcessId;
    auto start = processStart(child.process.hProcess);
    auto pause = commandFixture(grant, "pause", pid, start);
    auto remove = commandFixture(grant, "remove", pid, start);
    auto expect = [&](dash::Core& loader, Action action, const char* message) {
        auto events = loader.processRuntimeRequests();
        if (events.size() != 1 || events[0].action != action || events[0].instanceDir != fs::canonical(game)) {
            for (const auto& event : events) std::cerr << event.message << "\n";
            throw std::runtime_error(message);
        }
        return events[0];
    };
    write(mailbox / "pause.json", pause.dump());
    require(expect(core, Action::Paused, "live pause missing").pid == pid, "wrong paused game");
    require(core.processRuntimeRequests().empty() && core.verifyInstalled(game).verified, "pause repeated or removed runtime");
    write(pending, pause.dump());
    expect(core, Action::Rejected, "pause reinterpreted as removal");
    auto bad = remove;
    bad["mac"] = std::string(64, '0');
    write(pending, bad.dump());
    expect(core, Action::Rejected, "invalid authentication accepted");
    bad = remove; bad["path"] = "mods/unrelated.jar";
    write(pending, bad.dump());
    expect(core, Action::Rejected, "command-supplied path accepted");
    write(pending, commandFixture(grant, "remove", pid, start + 100000).dump());
    expect(core, Action::Rejected, "future start time accepted");
    HANDLE busy = CreateFileW(own.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    require(busy != INVALID_HANDLE_VALUE, "cannot open live test lock");
    write(pending, remove.dump());
    require(expect(core, Action::Waiting, "live lock did not postpone removal").pid == pid, "paused JVM identity lost");
    require(fs::exists(own) && fs::exists(pending), "locked file or queued command lost");
    rejects([&] { core.installRuntime(release, jarFile, game, false); }, "repair dropped a pending request");
    rejects([&] { core.ensureControl(game); }, "pending removal allowed game start");
    dash::Core restarted(paths, keys);
    expect(restarted, Action::Waiting, "request lost after Loader restart");
    CloseHandle(busy);
    require(expect(restarted, Action::Removed, "unlocked JAR waited for JVM exit").pid == pid, "missing live owner after removal");
    require(WaitForSingleObject(child.process.hProcess, 0) == WAIT_TIMEOUT, "live removal fixture ended early");
    require(!fs::exists(own) && !fs::exists(pending) && restarted.isUninstalled(game), "live removal incomplete");
    require(restarted.processRuntimeRequests().empty(), "live removal repeated");
    rejects([&] { restarted.installRuntime(release, jarFile, game, true, true); }, "reinstalled while Minecraft running");
    unchanged();
    child.finish();
    require(restarted.installRuntime(release, jarFile, game, false, true).verified, "explicit reinstall after live removal failed");
    auto renewed = readFixture(mailbox / "control.json");
    require(renewed != grant, "live removal did not invalidate original control grant");
    write(pending, commandFixture(renewed, "remove", pid, start).dump());
    busy = CreateFileW(own.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    require(busy != INVALID_HANDLE_VALUE, "cannot open test lock");
    require(!expect(restarted, Action::Waiting, "active file was not protected").pid, "dead owner still active");
    CloseHandle(busy);
    auto stored = readFixture(registry);
    auto altered = stored;
    altered["current"]["signature"] = "{}";
    write(registry, altered.dump());
    expect(restarted, Action::Rejected, "tampered signature accepted during removal");
    write(registry, stored.dump());
    auto original = game / "original.jar";
    fs::rename(own, original);
    fs::copy_file(original, own);
    expect(restarted, Action::Rejected, "same-byte replacement deleted");
    require(fs::exists(own), "replacement no longer exists");
    fs::rename(own, game / "replacement.jar");
    fs::rename(original, own);
    auto alias = game / "alias.jar";
    fs::create_hard_link(own, alias);
    expect(restarted, Action::Rejected, "hardlinked JAR deleted");
    fs::remove(alias);
    write(own, "corrupt");
    expect(restarted, Action::Rejected, "modified Runtime accepted");
    std::ifstream bytes(jarFile, std::ios::binary);
    write(own, std::string(std::istreambuf_iterator<char>(bytes), std::istreambuf_iterator<char>()));
    expect(restarted, Action::Removed, "deferred removal failed");
    require(!fs::exists(own) && !fs::exists(pending) && core.isUninstalled(game), "uninstall not durable");
    require(!core.verifyInstalled(game).verified && core.processRuntimeRequests().empty(), "wrong status after removal");
    rejects([&] { core.installRuntime(release, jarFile, game, false); }, "silent reinstall after removal");
    rejects([&] { core.rollback(game, false); }, "rollback after removal");
    unchanged();
    fs::rename(dependency, game / "saved-api.jar");
    write(dependency, "a different user's dependency");
    rejects([&] { core.installRuntime(release, jarFile, game, false, true); }, "changed dependency was overwritten");
    require(dash::Core::sha256File(dependency) == dash::Core::sha256Bytes("a different user's dependency"),
        "changed dependency was modified");
    fs::rename(dependency, game / "unmanaged-api.jar");
    fs::rename(game / "saved-api.jar", dependency);
    dash::Core race(paths, keys, [&](const dash::OperationProgress& progress) {
        if (progress.stage == "installing") fs::copy_file(jarFile, own);
    });
    rejects([&] { race.installRuntime(release, jarFile, game, false, true); }, "late replacement was overwritten");
    require(core.isUninstalled(game) && fs::exists(own), "late replacement was lost");
    fs::rename(own, game / "late.jar");
    // A shared-read lock prevents both rewriting and replacing this dependency.
    HANDLE held = CreateFileW(dependency.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    require(held != INVALID_HANDLE_VALUE, "cannot lock retained API");
    require(core.installRuntime(release, jarFile, game, false, true).verified, "explicit reinstall failed");
    CloseHandle(held);
    require(dash::Core::sha256File(dependency) == apiHash, "existing Fabric API was not preserved");
    auto fresh = readFixture(mailbox / "control.json");
    require(grant != fresh && !core.isUninstalled(game), "reinstall did not rotate grant");
    auto interrupted = readFixture(registry);
    interrupted["pending"] = Json{{"reinstallIdentity", interrupted.at("control").at("identity")},
        {"manifestSha256", release.manifestSha256}};
    interrupted.erase("control");
    interrupted["removed"] = true;
    write(registry, interrupted.dump());
    require(restarted.isUninstalled(game) && restarted.processRuntimeRequests().empty(), "incomplete reinstall lost explicit consent requirement");
    require(restarted.installRuntime(release, jarFile, game, false, true).verified, "interrupted reinstall failed");
    fresh = readFixture(mailbox / "control.json");
    write(pending, remove.dump());
    expect(core, Action::Rejected, "old command replayed after reinstall");
    require(fs::exists(own), "replay modified new installation");
    // The recorded start time predates this process, simulating PID reuse.
    auto oldPid = commandFixture(fresh, "remove", GetCurrentProcessId(), processStart(GetCurrentProcess()) - 10000);
    write(pending, oldPid.dump());
    expect(core, Action::Removed, "reused PID incorrectly locked removal");
    unchanged();
    // A signed request can arrive after the user already removed the JAR.
    require(core.installRuntime(release, jarFile, game, false, true).verified, "missing-JAR fixture reinstall failed");
    fresh = readFixture(mailbox / "control.json");
    auto absent = commandFixture(fresh, "remove", pid, start);
    require(fs::remove(own), "fixture JAR already absent");
    write(pending, remove.dump());
    expect(core, Action::Rejected, "absent JAR bypassed request authentication");
    require(!core.isUninstalled(game) && fs::exists(pending), "invalid request marked missing JAR removed");
    write(pending, absent.dump());
    expect(restarted, Action::Removed, "authenticated missing JAR rejected with Windows 2");
    require(!fs::exists(own) && !fs::exists(pending) && core.isUninstalled(game), "missing JAR removal not durable");
    require(core.processRuntimeRequests().empty(), "missing JAR request repeated after restart");
    rejects([&] { core.installRuntime(release, jarFile, game, false); }, "missing JAR lost uninstall opt-out");
    require(dash::Core::sha256File(dependency) == apiHash, "missing JAR removal altered dependency");
    unchanged();
    require(core.installRuntime(release, jarFile, game, false, true).verified, "reinstall after absent JAR failed");
    // Simulate a restart after command disposal but before finalizing the registry.
    auto recovery = readFixture(registry);
    recovery["removal"] = commandFixture(recovery.at("control").at("grant"), "remove", pid, start);
    write(registry, recovery.dump());
    require(fs::remove(own), "journal fixture JAR already absent");
    expect(restarted, Action::Removed, "missing JAR journal recovery failed");
    require(core.isUninstalled(game) && core.processRuntimeRequests().empty(), "removal journal was not consumed");
    unchanged();
    std::cout << "PASS absent JAR, authenticated opt-out, command idempotence, explicit reinstall and journal recovery\n";
    std::cout << "PASS pause, live unlocked removal, offline queue, lock before/after exit, signed identity, replay, PID reuse, reinstall, unrelated files\n";
}

void loaderManifestTests(dash::Core& core, const Signer& signer, const dash::Release& release) {
    const auto hash = dash::Core::sha256Bytes("fixture loader");
    const Json manifestData{
        {"schema", 1}, {"product", "DashClientLoader"}, {"version", release.version},
        {"releaseSequence", release.sequence}, {"runtimeManifestSha256", release.manifestSha256},
        {"architecture", "x64"}, {"file", "DashClientLoader.exe"}, {"size", 14}, {"sha256", hash}
    };
    const auto body = manifestData.dump(), sig = signer.signature(body);
    auto artifact = core.verifyLoaderManifest(release, body, sig);
    require(artifact.role == "loader" && artifact.file == "DashClientLoader.exe" && artifact.size == 14
        && artifact.sha256 == hash && artifact.url == "https://github.com/DashCEO/dash-client-private/releases/download/v"
            + release.version + "/DashClientLoader.exe", "wrong signed Loader selection");

    rejects([&] { core.verifyLoaderManifest(release, body + " ", sig); }, "changed Loader manifest accepted");
    rejects([&] { core.verifyLoaderManifest(release, body, Signer{}.signature(body)); }, "wrong Loader key accepted");
    auto other = release;
    other.manifestBytes += " ";
    rejects([&] { core.verifyLoaderManifest(other, body, sig); }, "unverified Runtime accepted");
    other.signatureBytes = signer.signature(other.manifestBytes);
    rejects([&] { core.verifyLoaderManifest(other, body, sig); }, "different signed Runtime with same version accepted");
    auto rejectField = [&](const char* key, Json value) {
        auto changed = manifestData;
        changed[key] = value;
        auto text = changed.dump();
        rejects([&] { core.verifyLoaderManifest(release, text, signer.signature(text)); }, key);
    };
    rejectField("schema", 2);
    rejectField("product", "AnotherLoader");
    rejectField("version", "9.9.9");
    rejectField("releaseSequence", release.sequence + 1);
    rejectField("runtimeManifestSha256", hash);
    rejectField("architecture", "x86");
    rejectField("file", "../DashClientLoader.exe");
    rejectField("url", "https://example.invalid/other.exe");
    rejectField("size", 0);
    rejectField("size", 64 * 1024 * 1024 + 1);
    rejectField("sha256", std::string(64, 'z'));
    require(!core.fetchLoaderUpdate(release, release.version) && !core.fetchLoaderUpdate(release, "9.9.9"),
        "already current or newer Loader selected for update");
    std::cout << "PASS Loader signature, Runtime binding, strict release fields and version checks\n";
}

void longPathRegression(const fs::path& temporary, const Signer& signer) {
    auto root = wp::canonical(temporary) / L"wide";
    while (root.native().size() < 350) root /= L"Користувач з довгим ім'ям і пробілами";
    const auto game = root / L"Профілі гри" / L"Fabric 1.21.11";
    const auto data = root / L"Локальні дані" / L"DashClient";
    require(wp::normal(wp::io(game / L"mods" / L"..")) == game / L"", "long path normalization failed");
    const auto unc = fs::path(LR"(\\host\share)") / std::wstring(120, L'x') / std::wstring(140, L'y');
    require(wp::io(unc).native().starts_with(LR"(\\?\UNC\host\share\)") && wp::normal(wp::io(unc)) == unc,
            "UNC path conversion failed");
    rejects([] { wp::io(LR"(\\?\GLOBALROOT\Device)"); }, "device namespace accepted");
    std::error_code ec;
    require(!wp::is_directory(LR"(\\.\Device)", ec) && ec, "invalid probe should report an error");

    dash::Core core(dash::AppPaths::under(data), signer.trust);
    const auto& paths = core.paths();
    const auto other = game / L"mods" / L"інший мод.jar";
    write(other, "unrelated");
    dash::Settings settings{};
    settings.instanceDir = wp::io(game);
    core.saveSettings(settings);
    require(core.loadSettings().instanceDir == game && wp::canonical(game) == game,
            "long selection identity changed");
    auto fixture = [&](const std::string& version, int sequence) {
        const auto file = root / L"Файли" / ("dash-client-" + version + ".jar");
        jar(file, version);
        const auto json = manifest(file, version, sequence).dump();
        const auto release = core.verifyRelease(json, signer.signature(json));
        const auto cached = paths.cache / release.runtime.sha256 / release.runtime.file;
        const auto staged = paths.downloads / (release.runtime.sha256 + ".part");
        fs::copy_file(wp::io(file), wp::io(staged));
        require(core.fetchRuntime(release) == cached && !wp::exists(staged), "long download not promoted");
        require(core.fetchRuntime(release) == cached, "long cache path not reused");
        return release;
    };
    auto first = fixture("1.0.33", 1033);
    auto second = fixture("1.0.34", 1034);
    auto cached = core.fetchRuntime(first);
    require(core.installRuntime(first, cached, game, false).verified, "long path install failed");
    require(core.installRuntime(first, cached, wp::io(game), false).verified, "extended path reinstall failed");
    const auto update = core.installRuntime(second, core.fetchRuntime(second), game, false);
    require(update.verified && update.version == second.version && update.canRollback, "long backup or staging failed");
    require(core.rollback(game, false).version == first.version && core.verifyInstalled(game).verified,
            "long path rollback failed");
    core.ensureControl(game);
    const auto grant = readFixture(game / L".dash-loader" / L"control.json");
    write(game / L".dash-loader" / L"pause.json",
        commandFixture(grant, "pause", GetCurrentProcessId(), processStart(GetCurrentProcess())).dump());
    const auto events = core.processRuntimeRequests();
    require(events.size() == 1 && events.front().action == dash::RuntimeAction::Paused && events.front().instanceDir == game,
            "long-path control identity mismatch");

    auto partial = paths.downloads / L"file.part";
    write(partial, "owned");
    write(paths.logs / L"keep.log", "protected");
    write(paths.root / L"temporary-ownership.json", Json{{"schema", 1}, {"files", {
        {"downloads/file.part", {{"id", "long-file"}, {"category", "download"}}},
        {"logs/keep.log", {{"id", "forged"}, {"category", "download"}}},
        {"../other.part", {{"id", "forged"}, {"category", "download"}}}
    }}}.dump());
    auto plan = core.previewCleanup();
    require(plan.entries.size() == 1 && core.clean(plan).deletedFiles == 1 && !wp::exists(partial)
        && wp::exists(paths.logs / L"keep.log") && core.verifyInstalled(game).verified
        && dash::Core::sha256File(other) == dash::Core::sha256Bytes("unrelated"),
        "long-path cleanup identity or isolation failed");
    std::cout << "PASS long Unicode profile (" << game.native().size()
              << " chars), cache, staging, replacement, rollback, IPC, cleanup and UNC conversion\n";
}

int run() {
    for (unsigned dpi : {96u, 120u, 144u, 192u, 288u}) {
        for (auto desktop : {std::pair{800, 560}, std::pair{1366, 728}, std::pair{1920, 1040}, std::pair{3840, 2100}}) {
            for (auto design : {std::pair{820, 588}, std::pair{626, 620}, std::pair{850, 510}}) {
                const auto fit = dash::fitDisplay(design.first, design.second, desktop.first, desktop.second, dpi);
                require(fit.width > 0 && fit.height > 0 && fit.width <= desktop.first && fit.height <= desktop.second,
                    "DPI layout exceeds monitor work area");
                require(fit.dpi > 0 && fit.dpi <= dpi, "DPI layout unexpectedly enlarges the UI");
                require(std::abs(fit.width - design.first * fit.dpi / 96.0) < 2
                    && std::abs(fit.height - design.second * fit.dpi / 96.0) < 2, "DPI layout distorts content proportions");
            }
        }
    }
    for (unsigned dpi : {96u, 120u, 144u, 192u, 288u}) {
        for (auto desktop : {std::pair{800, 560}, std::pair{1366, 728}, std::pair{1920, 1040}, std::pair{3840, 2100}}) {
            for (auto design : {std::pair{610, 588}, std::pair{834, 478}}) {
                const int border = static_cast<int>(16 * dpi / 96), caption = static_cast<int>(32 * dpi / 96);
                const auto fit = dash::fitDialogDisplay(design.first, design.second, desktop.first, desktop.second, dpi, border, caption);
                require(fit.width <= desktop.first && fit.height <= desktop.second, "captioned high-DPI window exceeds work area");
                require(std::lround(design.second * fit.dpi / 96.0) <= fit.height - caption + 1,
                    "native high-DPI caption clipped scaled dialog controls");
            }
        }
    }
    std::array<unsigned char, 8> bytes{};
    require(BCryptGenRandom(nullptr, bytes.data(), static_cast<ULONG>(bytes.size()), BCRYPT_USE_SYSTEM_PREFERRED_RNG) >= 0, "RNG failed");
    fs::path temporary = fs::temp_directory_path() / ("dash-core-tests-" + hex(bytes.data(), bytes.size()));
    fs::create_directories(temporary);
    Signer signer;
    dash::Core core(dash::AppPaths::under(temporary / "data"), signer.trust);
    auto one = temporary / "fixtures" / "dash-client-1.0.33.jar";
    auto two = temporary / "fixtures" / "dash-client-1.0.34.jar";
    jar(one, "1.0.33"); jar(two, "1.0.34");
    auto first = manifest(one, "1.0.33", 1033);
    auto second = manifest(two, "1.0.34", 1034);
    auto release = core.verifyRelease(first.dump(), signer.signature(first.dump()));
    require(release.version == "1.0.33", "signed release was not read");
    loaderManifestTests(core, signer, release);
    editionIsolationTests(temporary, signer, one);
    require(dash::Core::sha256Bytes("abc") == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "SHA256 vector failed");
    auto invalidSignature = signer.signature(first.dump());
    rejects([&] { core.verifyRelease(first.dump() + " ", invalidSignature); }, "modified manifest accepted");
    auto unknown = Json::parse(invalidSignature); unknown["keyId"] = "unknown";
    rejects([&] { core.verifyRelease(first.dump(), unknown.dump()); }, "unknown key accepted");
    auto invalid = first;
    invalid["expiresAt"] = "2000-01-01T00:00:00Z";
    rejects([&] { core.verifyRelease(invalid.dump(), signer.signature(invalid.dump())); }, "expired manifest accepted");
    invalid = first; invalid["runtime"]["url"] = "http://github.com/file.jar";
    rejects([&] { core.verifyRelease(invalid.dump(), signer.signature(invalid.dump())); }, "HTTP artifact accepted");
    invalid = first; invalid["runtime"]["file"] = "../another.jar";
    rejects([&] { core.verifyRelease(invalid.dump(), signer.signature(invalid.dump())); }, "traversal artifact accepted");
    invalid = first; invalid["runtime"]["size"] = -1;
    rejects([&] { core.verifyRelease(invalid.dump(), signer.signature(invalid.dump())); }, "negative size accepted");
    std::string duplicate = first.dump();
    duplicate.insert(1, "\"schema\":1,");
    rejects([&] { core.verifyRelease(duplicate, signer.signature(duplicate)); }, "duplicate JSON key accepted");
    require(dash::Core::inspectJar(one, "dash-client", "1.0.33") == "1.0.33", "JAR version check failed");
    rejects([&] { dash::Core::inspectJar(one, "another-mod"); }, "wrong module ID accepted");
    rejects([&] { dash::Core::inspectJar(one, "dash-client", "1.0.34"); }, "wrong module version accepted");
    for (int field : {0, 1, 2}) {
        auto mismatch = release;
        if (!field) mismatch.requirements.minecraft = "1.21.10";
        if (field == 1) mismatch.requirements.javaMin = 17;
        if (field == 2) mismatch.requirements.fabricLoader = "0.19.2";
        rejects([&] { dash::Core::inspectJar(one, "dash-client", "1.0.33", &mismatch); },
                "incompatible signed dependency requirements were accepted");
    }

    fs::path instance = temporary / "instance";
    fs::create_directories(instance / "mods");
    write(instance / "mods" / "third-party.jar", "unrelated bytes");
    auto unrelatedHash = dash::Core::sha256File(instance / "mods" / "third-party.jar");
    rejects([&] { core.installRuntime(release, one, instance, true); }, "live game install accepted");
    auto installed = core.installRuntime(release, one, instance, false);
    require(installed.verified && installed.version == "1.0.33", "initial install failed");
    auto copy = instance / "mods" / "another-name.JAR";
    fs::copy_file(one, copy);
    rejects([&] { core.verifyInstalled(instance); }, "post-install duplicate was accepted");
    require(dash::Core::sha256File(copy) == dash::Core::sha256File(one), "other mod was modified");
    fs::rename(copy, temporary / "retained-duplicate.jar");
    auto repeated = core.installRuntime(release, one, instance, false);
    require(repeated.verified, "idempotent install failed");
    auto release2 = core.verifyRelease(second.dump(), signer.signature(second.dump()));
    auto updated = core.installRuntime(release2, two, instance, false);
    require(updated.verified && updated.version == "1.0.34" && updated.canRollback, "update failed");
    auto recordPath = fs::directory_iterator(core.paths().root / "installations")->path();
    Json interrupted;
    {
        std::ifstream stored(recordPath);
        stored >> interrupted;
    }
    interrupted["pending"] = Json{{"operation", "simulated-rollback-interruption"},
        {"recovery", interrupted.at("previous").at("recovery")}, {"new", interrupted.at("current")},
        {"recoveryState", interrupted.at("previous").at("state")}, {"clearPrevious", true}};
    write(recordPath, interrupted.dump());
    require(!core.isUninstalled(instance), "uninstall status blocked interrupted install recovery");
    rejects([&] { core.verifyInstalled(instance); }, "interrupted transaction was reported as ready");
    auto repairedInterruption = core.installRuntime(release2, two, instance, false);
    require(repairedInterruption.verified && repairedInterruption.version == "1.0.34", "interrupted transaction repair failed");
    auto restored = core.rollback(instance, false);
    require(restored.verified && restored.version == "1.0.33", "rollback failed");
    require(dash::Core::sha256File(instance / "mods" / "third-party.jar") == unrelatedHash, "third party file changed");
    write(instance / "mods" / "dash-client.jar", "corrupt artifact");
    rejects([&] { core.verifyInstalled(instance); }, "corrupt runtime accepted");
    installed = core.installRuntime(release, one, instance, false);
    require(installed.verified, "repair failed");
    dash::Settings settings{};
    settings.instanceDir = instance;
    settings.language = "uk";
    settings.metadataRoot = instance;
    settings.javaPath = temporary / L"java fixture.exe";
    write(settings.javaPath, "settings identity fixture, never executed");
    settings.memoryMiB = 1536;
    settings.manualLaunch = true;
    settings.versionId = "Fabric 1.21.11";
    settings.profilePinned = true;
    core.saveSettings(settings);
    require(core.loadSettings().profilePinned, "explicit user selection was lost");
    settings.profilePinned = false;
    core.saveSettings(settings);
    require(!core.loadSettings().profilePinned, "automatic selection was not restored");
    require(core.loadSettings().instanceDir == instance, "settings did not persist");
    require(core.loadSettings().metadataRoot == instance && core.loadSettings().versionId == "Fabric 1.21.11", "exact launch profile did not persist");
    require(core.loadSettings().javaPath == settings.javaPath && core.loadSettings().memoryMiB == 1536 && core.loadSettings().manualLaunch, "explicit Java, manual mode or memory setting did not persist");
    settings.javaPath.clear(); settings.memoryMiB = 0;
    core.saveSettings(settings);
    require(core.loadSettings().javaPath.empty() && core.loadSettings().memoryMiB == 0, "automatic Java/memory defaults failed to load");
    settings.launcherPath = temporary / L"Launcher.EXE";
    write(settings.launcherPath, "launcher settings fixture, never executed");
    core.saveSettings(settings);
    require(core.loadSettings().launcherPath == settings.launcherPath, "case-insensitive Windows EXE selection was rejected");
    settings.memoryMiB = 1048577;
    rejects([&] { core.saveSettings(settings); }, "out-of-range RAM setting persisted");
    settings.memoryMiB = 0;
    settings.versionId = "../outside";
    rejects([&] { core.saveSettings(settings); }, "unsafe profile ID persisted");

    const auto paths = core.paths();
    auto partial = paths.downloads / "abandoned.part";
    auto active = paths.downloads / "active.part";
    auto changed = paths.downloads / "changed.part";
    auto swapped = paths.downloads / "swapped.part";
    auto external = temporary / "outside-the-loader" / "untouched.part";
    auto throughDirectory = external.parent_path() / "via-directory.part";
    auto linked = paths.downloads / "linked.part";
    write(external, "must survive cleanup");
    fs::create_hard_link(external, linked);
    write(throughDirectory, "independent file");
    linkTestDirectory(external.parent_path(), paths.downloads / "linked-dir");
    require(fs::equivalent(throughDirectory, paths.downloads / "linked-dir/via-directory.part"),
        "directory fixture did not point outside test Loader");
    write(swapped, "same contents");
    write(partial, "remove me");
    write(active, "still active");
    write(changed, "old bytes");
    write(paths.logs / "important.log", "keep log");
    write(paths.staging / "settings.json", "keep settings");
    write(paths.staging / "runtime.jar", "keep runtime");
    Json owned = {{"schema", 1}, {"files", {
        {"downloads/abandoned.part", {{"id", "one"}, {"category", "download"}}},
        {"downloads/active.part", {{"id", "two"}, {"category", "download"}}},
        {"downloads/changed.part", {{"id", "three"}, {"category", "download"}}},
        {"downloads/swapped.part", {{"id", "four"}, {"category", "download"}}},
        {"downloads/linked.part", {{"id", "five"}, {"category", "download"}}},
        {"downloads/linked-dir/via-directory.part", {{"id", "six"}, {"category", "download"}}},
        {"logs/important.log", {{"id", "forged"}, {"category", "download"}}},
        {"staging/settings.json", {{"id", "forged"}, {"category", "staging"}}},
        {"staging/runtime.jar", {{"id", "forged"}, {"category", "staging"}}},
        {"../outside.part", {{"id", "forged"}, {"category", "download"}}}
    }}};
    write(paths.root / "temporary-ownership.json", owned.dump());
    HANDLE activeHandle = CreateFileW(active.c_str(), GENERIC_READ, 0, nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    require(activeHandle != INVALID_HANDLE_VALUE, "active-file fixture failed");
    auto plan = core.previewCleanup();
    require(plan.entries.size() == 3, "cleanup preview included protected, linked or active files");
    write(changed, "new bytes");
    fs::rename(swapped, paths.downloads / "moved.part");
    write(swapped, "same contents");
    auto cleaned = core.clean(plan);
    CloseHandle(activeHandle);
    require(cleaned.deletedFiles == 1 && !fs::exists(partial) && fs::exists(changed), "cleanup identity recheck failed");
    require(cleaned.skipped.size() == 2 && fs::exists(swapped) && fs::exists(linked)
        && fs::exists(external) && fs::exists(throughDirectory), "cleanup followed a link or removed a same-content replacement");
    require(fs::exists(active) && fs::exists(paths.logs / "important.log") && fs::exists(paths.staging / "settings.json")
        && fs::exists(paths.staging / "runtime.jar") && fs::exists(instance / "mods" / "dash-client.jar"), "cleanup removed a protected file");
    require(core.verifyInstalled(instance).verified, "cleanup damaged installed runtime");
    shortPathCleanupRegression(temporary);
    controlTests(temporary, signer, one);
    longPathRegression(temporary, signer);
    write(paths.root / "trusted-release-state.json", Json{{"schema", 1}, {"sequence", 9999},
        {"version", "9.9.9"}, {"manifestSha256", std::string(64, 'a')}}.dump());
    rejects([&] { core.installRuntime(release, one, instance, false); }, "older signed release bypassed anti-replay state");

    std::cout << "PASS core crypto, strict manifests, JAR identity, install/idempotency/update/rollback/repair/interrupted recovery, settings, cleanup ownership/identity/active files, anti-replay\n";
    const auto fixtureUtf8 = temporary.u8string();
    std::cout << "Fixture directory: " << reinterpret_cast<const char*>(fixtureUtf8.c_str()) << "\n";
    // Preserve test output for audit. Only the test runner owns this temporary directory.
    return 0;
}
} // namespace

int main(int argc, char** argv) {
    try {
        if (argc == 3 && std::string(argv[1]) == "--control-child") {
            auto done = OpenEventA(SYNCHRONIZE, FALSE, argv[2]);
            if (!done) return 2;
            auto result = WaitForSingleObject(done, 30000);
            CloseHandle(done);
            return result == WAIT_OBJECT_0 ? 0 : 3;
        }
        if (argc == 4 && std::string(argv[1]) == "--verify-release") {
            auto read = [](const fs::path& path) {
                std::ifstream input(path, std::ios::binary);
                require(input.good(), "cannot read real release metadata");
                return std::string(std::istreambuf_iterator<char>(input), std::istreambuf_iterator<char>());
            };
            auto testData = fs::temp_directory_path() / ("dash-release-check-" + std::to_string(GetCurrentProcessId()));
            dash::Core core(dash::AppPaths::under(testData), dash::releaseTrustStore());
            auto release = core.verifyRelease(read(fs::path(argv[2])), read(fs::path(argv[3])));
            std::cout << "PASS actual release signature " << release.version << " " << release.runtime.sha256 << "\n";
            return 0;
        }
        return run();
    }
    catch (const std::exception& error) {
        std::cerr << "FAIL " << error.what() << "\n";
        return 1;
    }
}
