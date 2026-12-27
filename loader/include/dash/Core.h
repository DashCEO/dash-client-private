#pragma once

#include <cstdint>
#include <filesystem>
#include <functional>
#include <map>
#include <memory>
#include <optional>
#include <stdexcept>
#include <string>
#include <vector>

namespace dash {

namespace fs = std::filesystem;

class CoreError : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

// Expected transient overlap with the other edition's installation.
class InstallationBusy final : public CoreError {
public:
    using CoreError::CoreError;
};

enum class Edition { Client, Visuals };

// Only built-in, pinned dependencies can be added to an isolated Fabric session.
struct GraphicsPlan {
    bool addIris = false;
    bool addSodium = false;
    bool prepared = false;
};

struct AppPaths {
    fs::path root;
    fs::path downloads;
    fs::path cache;
    fs::path staging;
    fs::path backups;
    fs::path logs;
    fs::path manifests;

    Edition edition = Edition::Client;
    fs::path dataRoot() const {
        return edition == Edition::Visuals ? root.parent_path() : root;
    }
    fs::path pin() const {
        // Preserve the high-water mark recorded by the 1.0.46 updater.
        return edition == Edition::Visuals ? dataRoot() / L"trusted-visuals-state.json"
                                           : root / L"trusted-release-state.json";
    }
    static AppPaths under(const fs::path& root, Edition edition = Edition::Client);
};

struct OperationProgress {
    std::string stage;
    std::string message;
    std::uint64_t completed = 0;
    std::uint64_t total = 0;
};

using ProgressCallback = std::function<void(const OperationProgress&)>;
using Cancellation = std::function<bool()>;

struct Artifact {
    std::string role;
    std::string file;
    std::string url;
    std::string sha256;
    std::uint64_t size = 0;
    bool optional = false;
};

struct Requirements {
    std::string minecraft;
    std::string fabricLoader;
    int javaMin = 0;
    int javaMax = 0;
    std::string architecture;
};

struct LoaderUpdate {
    fs::path executable;
    std::string sha256;
};

struct InstalledRuntime;
struct Release {
    std::string version;
    std::uint64_t sequence = 0;
    Requirements requirements;
    Artifact runtime;
    std::vector<Artifact> dependencies;
    std::string manifestBytes;
    std::string signatureBytes;
    std::string manifestSha256;

    Edition edition = Edition::Client;

    // Schema 1 ties the download name and update check to the Loader tag.
    // The original Fabric runtime retains its own version and byte identity.
    bool isRecovery() const;
    std::string runtimeVersion() const;
    bool canRecover(const InstalledRuntime& installed) const;
};

struct TrustedKey {
    std::string id;
    // P-256 affine x followed by y, 64 bytes encoded as 128 hexadecimal digits.
    std::string publicKeyHex;
};

using TrustStore = std::vector<TrustedKey>;

struct InstalledRuntime {
    fs::path instanceDir;
    fs::path runtimePath;
    std::string version;
    std::string sha256;
    bool present = false;
    bool verified = false;
    bool canRollback = false;
    Edition edition = Edition::Client;
    std::string message;
};

enum class RuntimeAction { Paused, Waiting, Removed, Rejected };

struct RuntimeActionResult {
    fs::path instanceDir;
    RuntimeAction action;
    std::string message;
    std::uint32_t pid = 0;
};

struct Settings {
    fs::path instanceDir;
    fs::path launcherPath;
    std::string language = "uk";
    fs::path metadataRoot;
    std::string versionId;
    fs::path javaPath;
    std::uint32_t memoryMiB = 0; // 0: derive a conservative budget from this machine.
    bool manualLaunch = false; // Store/custom launcher: install, then await a normal Fabric launch.
    bool profilePinned = false; // Explicit user choice; older automatic selections can be re-evaluated.
};

struct CleanupEntry {
    fs::path path;
    std::string category;
    std::uint64_t bytes = 0;
    std::string sha256;
    std::string ownershipId;
    std::uint32_t volumeSerial = 0;
    std::uint32_t fileIndexHigh = 0;
    std::uint32_t fileIndexLow = 0;
};

struct CleanupPlan {
    std::vector<CleanupEntry> entries;
    std::uint64_t totalBytes = 0;
};

struct CleanupResult {
    std::uint64_t deletedFiles = 0;
    std::uint64_t deletedBytes = 0;
    std::vector<std::string> skipped;
};

// Holds only the verified cached Runtime and the single-use Fabric input
// list open during launch. The installation in mods is never held here.
class FabricSessionFiles {
public:
    ~FabricSessionFiles();
    FabricSessionFiles(const FabricSessionFiles&) = delete;
    FabricSessionFiles& operator=(const FabricSessionFiles&) = delete;
private:
    friend class Core;
    struct State;
    FabricSessionFiles();
    std::unique_ptr<State> state_;
};

class Core {
public:
    Core(AppPaths paths, TrustStore trustedKeys,
         ProgressCallback progress = {}, Cancellation cancellation = {});

    const AppPaths& paths() const noexcept;
    Settings loadSettings() const;
    void saveSettings(const Settings& settings);

    Release discoverLatest();
    Artifact verifyLoaderManifest(const Release& release, const std::string& body,
                                  const std::string& signature) const;
    std::optional<LoaderUpdate> fetchLoaderUpdate(const Release& release, const std::string& runningVersion);
    Release readSignedBundle(const fs::path& directory, const std::string& loaderVersion, bool prepareInstall);
    // A detached signature authenticates the exact manifest bytes before JSON is read.
    Release verifyRelease(const std::string& manifestBytes,
                          const std::string& signatureBytes) const;
    fs::path fetchRuntime(const Release& release);
    InstalledRuntime installRuntime(const Release& release, const fs::path& cachedJar,
                                    const fs::path& instanceDir, bool gameRunning, bool explicitReinstall = false,
                                    const std::string& expectedCurrentHash = {});
    InstalledRuntime verifyInstalled(const fs::path& instanceDir) const;
    InstalledRuntime rollback(const fs::path& instanceDir, bool gameRunning);
    void ensureControl(const fs::path& instanceDir);
    GraphicsPlan prepareGraphics(const fs::path& instanceDir, bool isolated);
    std::unique_ptr<FabricSessionFiles> prepareFabricSession(const fs::path& instanceDir,
        const Release& release, const std::string& sessionId, GraphicsPlan graphics = {});
    std::vector<RuntimeActionResult> processRuntimeRequests();
    bool isUninstalled(const fs::path& instanceDir) const;
    void checkInstallIntent(const fs::path& instanceDir, bool explicitReinstall) const;
    CleanupPlan previewCleanup() const;
    CleanupResult clean(const CleanupPlan& confirmedPlan);

    static std::string sha256File(const fs::path& path);
    static std::string sha256Bytes(const std::string& bytes);
    static std::string inspectJar(const fs::path& path, const std::string& expectedModId,
                                  const std::string& expectedVersion = {}, const Release* release = nullptr);

private:
    AppPaths paths_;
    TrustStore trustedKeys_;
    ProgressCallback progress_;
    Cancellation cancellation_;

    void report(const std::string& stage, const std::string& message,
                std::uint64_t completed = 0, std::uint64_t total = 0) const;
    void checkCancelled() const;
    void rememberRelease(const Release& release);
    fs::path fetchArtifact(const Artifact& artifact);
    Release verifyReleaseImpl(const std::string& manifestBytes,
                              const std::string& signatureBytes, bool allowExpired) const;
};

} // namespace dash
