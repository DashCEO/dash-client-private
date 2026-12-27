#include "dash/LaunchCoordinator.h"
#include "dash/WindowsPath.h"
#include <windows.h>
#include <algorithm>

namespace dash {
Settings selectLaunchProfile(const Settings& saved, const std::vector<LaunchProfile>& profiles) {
    auto matches = [&](const LaunchProfile& p) {
        return !saved.instanceDir.empty() && CompareStringOrdinal(saved.instanceDir.c_str(), -1,
                p.instance.directory.c_str(), -1, TRUE) == CSTR_EQUAL &&
            (saved.metadataRoot.empty() || CompareStringOrdinal(saved.metadataRoot.c_str(), -1,
                p.instance.launcherGameRoot.c_str(), -1, TRUE) == CSTR_EQUAL);
    };
    // A valid explicit custom profile may live outside the known folders.
    // A missing or incompatible pin must not prevent a usable fallback.
    if (!saved.instanceDir.empty() && (saved.profilePinned || saved.manualLaunch ||
        std::none_of(profiles.begin(), profiles.end(), matches))) {
        try {
            auto selected = configuredProfile(saved);
            std::error_code error;
            if (supportsCurrentRuntime(selected) && (saved.manualLaunch ||
                (saved.launcherPath.is_absolute() && !_wcsicmp(saved.launcherPath.extension().c_str(), L".exe")
                    && winpath::is_regular_file(saved.launcherPath, error)
                    && !isKnownLauncherInstaller(saved.launcherPath)))) {
                auto result = saved;
                result.versionId = selected.versionId;
                return result;
            }
        } catch (const CoreError&) {}
    }
    const LaunchProfile* best = nullptr;
    int bestRank = 0;
    bool ambiguous = false;
    for (const auto& p : profiles) {
        if (!supportsCurrentRuntime(p.instance)) continue;
        const bool legacy = p.automatic && p.instance.family == LauncherFamily::Legacy;
        const int rank = (legacy ? 16 : p.automatic ? 8 : 0) + (p.launcherPath.empty() ? 0 : 4)
            + (matches(p) ? (p.instance.versionId == saved.versionId ? 3 : 2) : 1);
        if (rank > bestRank) { best = &p; bestRank = rank; ambiguous = false; }
        else if (rank == bestRank) ambiguous = true;
    }
    if (!best) return saved;
    auto result = saved;
    result.profilePinned = false;
    result.manualLaunch = false;
    if (ambiguous) {
        result.instanceDir.clear();
        result.metadataRoot.clear();
        result.versionId.clear();
        result.launcherPath.clear();
        return result;
    }
    result.instanceDir = best->instance.directory;
    result.metadataRoot = best->instance.launcherGameRoot.empty() ? result.instanceDir : best->instance.launcherGameRoot;
    result.versionId = best->instance.versionId;
    result.launcherPath = best->launcherPath;
    return result;
}

MinecraftInstance configuredProfile(const Settings& settings) {
    auto root = settings.metadataRoot.empty() ? settings.instanceDir : settings.metadataRoot;
    auto profiles = enumerateMinecraftProfiles(root, settings.instanceDir);
    if (!settings.versionId.empty()) {
        auto found = std::find_if(profiles.begin(), profiles.end(), [&](const auto& p) { return p.versionId == settings.versionId; });
        if (found == profiles.end()) throw CoreError("Вибраний точний Fabric-профіль не знайдено у вказаній директорії versions.");
        return *found;
    }
    if (profiles.size() == 1) return profiles.front();
    if (profiles.size() > 1) throw CoreError("Знайдено кілька профілів Fabric. Виберіть потрібний профіль для запуску.");
    auto missing = inspectMinecraftInstance(root);
    missing.directory = settings.instanceDir.empty() ? root : settings.instanceDir;
    return missing;
}

static void checkInstallSpace(const Core& core, const Release& release, const fs::path& instanceDir) {
    // Cache + staging + backup can coexist. Reserve separately on both volumes;
    // do not assume Minecraft and LocalAppData are on the same drive.
    std::uint64_t bytes = release.runtime.size;
    for (const auto& dependency : release.dependencies) {
        if (dependency.size > UINT64_MAX - bytes) throw CoreError("Некоректний розмір компонентів релізу.");
        bytes += dependency.size;
    }
    if (bytes > (UINT64_MAX - 64ULL * 1024 * 1024) / 4) throw CoreError("Некоректний обсяг установки.");
    const auto required = bytes * 4 + 64ULL * 1024 * 1024;
    for (const auto& directory : {core.paths().root, instanceDir}) {
        const auto disk = inspectStorageSpace(directory);
        if (!disk.known) throw CoreError("Не вдалося визначити вільне місце на диску: " + toUtf8(directory.wstring()));
        if (disk.availableBytes < required) throw CoreError("Недостатньо місця для перевіреної установки та резервної копії: " + toUtf8(directory.wstring()));
    }
}

std::optional<InstalledRuntime> recoverManagedRuntime(Core& core, const MinecraftInstance& instance,
    const Release& input, bool gameRunning) {
    if (gameRunning || !input.isRecovery() || !instance.recognized || !instance.hasFabric ||
        instance.versionId.empty() || instance.directory.empty()) return std::nullopt;
    const auto release = core.verifyRelease(input.manifestBytes, input.signatureBytes);
    if (!release.isRecovery() || instance.minecraftVersion != release.requirements.minecraft
        || !fabricVersionAtLeast(instance.fabricVersion, release.requirements.fabricLoader)
        || core.isUninstalled(instance.directory)) return std::nullopt;
    core.checkInstallIntent(instance.directory, false);
    const auto installed = core.verifyInstalled(instance.directory);
    if (!release.canRecover(installed)) return std::nullopt;
    checkInstallSpace(core, release, instance.directory);
    const auto jar = core.fetchRuntime(release);
    const auto updated = core.installRuntime(release, jar, instance.directory,
        !findRunningMinecraft().empty(), false, installed.sha256);
    if (!updated.verified || updated.version != release.runtimeVersion() || updated.sha256 != release.runtime.sha256)
        throw CoreError("Не вдалося підтвердити відновлення DashClient 1.0.39.");
    return updated;
}

static LaunchOutcome prepare(Core& core, const Settings& settings, const ProgressCallback& progress,
    const Cancellation& cancel, const ReleaseProvider& provider, std::chrono::milliseconds waitTimeout,
    bool reinstallOnly, LaunchOptions options = {}) {
    LaunchDiagnostics local;
    auto& diagnostics = options.diagnostics ? *options.diagnostics : local;
    diagnostics = {};
    diagnostics.edition = core.paths().edition;
    const std::string product = diagnostics.edition == Edition::Visuals ? "DashVisuals" : "DashClient";
    diagnostics.selection(settings, {});
    // The UI guard covers repeat clicks. A second Loader window must not be
    // able to start a concurrent install or issue a second session either.
    std::unique_ptr<void, decltype(&CloseHandle)> guard(
        CreateMutexW(nullptr, FALSE, L"Local\\DashClient.PrepareAndLaunch.v1"), &CloseHandle);
    if (!guard || GetLastError() == ERROR_ALREADY_EXISTS)
        throw CoreError("Інший Loader уже готує запуск або Windows не дозволила перевірити стан запуску.");
    diagnostics.step = LaunchStep::Profile;
    auto stage = [&](const char* name, const std::string& text) {
        if (cancel && cancel()) throw CoreError("Запуск скасовано.");
        if (progress) progress({name, text, 0, 0});
    };
    stage("fabric", "Визначаю точний Fabric-профіль і директорію гри.");
    LaunchOutcome outcome;
    outcome.instance = configuredProfile(settings);
    diagnostics.selection(settings, outcome.instance);
    if (!outcome.instance.recognized) throw CoreError("Minecraft не знайдено. Виберіть директорію гри у налаштуваннях.");
    // Only the UI worker consumes the queue. Recheck here without losing any
    // new notifications between the user's click and release discovery.
    diagnostics.step = LaunchStep::Discovery;
    core.checkInstallIntent(outcome.instance.directory, reinstallOnly);
    diagnostics.step = LaunchStep::Profile;
    if (!outcome.instance.hasFabric || outcome.instance.versionId.empty())
        throw CoreError("Fabric-профіль не встановлено. Встановіть Fabric для Minecraft 1.21.11 у вибрану директорію та оберіть його в Loader.");
    diagnostics.step = LaunchStep::AlreadyRunning;
    if (!findRunningMinecraft().empty())
        throw CoreError("Minecraft уже запущено. Для завантаження або оновлення " + product + " закрийте гру й перезапустіть її через вибраний Fabric-профіль.");
    diagnostics.step = LaunchStep::Environment;
    const auto system = inspectSystemEnvironment();
    if (!system.supportedWindows || !system.nativeX64 || !system.processX64)
        throw CoreError("Потрібна Windows 10/11 x64. Ця збірка Loader та Runtime не підтримує іншу архітектуру.");
    const auto memory = memoryBudget(system.totalMemoryBytes, system.availableMemoryBytes);
    if (!memory.sufficient) throw CoreError("Недостатньо доступної RAM для Minecraft. Закрийте зайві програми та повторіть запуск.");
    const bool automatic = !settings.manualLaunch && canAutoLaunch(settings.launcherPath, outcome.instance);
    if (automatic && settings.memoryMiB && settings.memoryMiB > memory.maximumMiB)
        throw CoreError("Вибране виділення RAM перевищує доступний безпечний бюджет. Зменште RAM у налаштуваннях або оберіть 0 (автоматично).");
    diagnostics.step = LaunchStep::Manifest;
    stage("runtime", "Перевіряю підписаний реліз " + product + ".");
    auto release = provider ? provider() : core.discoverLatest();
    release = core.verifyRelease(release.manifestBytes, release.signatureBytes);
    diagnostics.release(release);
    diagnostics.step = LaunchStep::Minecraft;
    if (outcome.instance.minecraftVersion != release.requirements.minecraft)
        throw CoreError("Неправильна версія Minecraft: " + outcome.instance.minecraftVersion + ". Потрібна " + release.requirements.minecraft + ".");
    diagnostics.step = LaunchStep::Fabric;
    if (!fabricVersionAtLeast(outcome.instance.fabricVersion, release.requirements.fabricLoader))
        throw CoreError("Fabric Loader " + outcome.instance.fabricVersion + " несумісний. Потрібен " + release.requirements.fabricLoader + " або новіший.");
    stage("fabric-found", "Fabric " + outcome.instance.fabricVersion + " · Minecraft " + outcome.instance.minecraftVersion);
    diagnostics.step = LaunchStep::Java;
    stage("java", "Перевіряю версію та архітектуру Java для вибраного профілю.");
    const int minimumJava = std::max(release.requirements.javaMin, outcome.instance.javaMajor);
    if (release.requirements.javaMax > 0 && minimumJava > release.requirements.javaMax)
        throw CoreError("Вимоги Java x64 вибраного профілю суперечать вимогам підписаного Runtime.");
    diagnostics.step = LaunchStep::Launcher;
    if (!reinstallOnly && !settings.manualLaunch && !automatic) {
        std::error_code ec;
        if (!settings.launcherPath.is_absolute() || !winpath::is_regular_file(settings.launcherPath, ec)
            || _wcsicmp(settings.launcherPath.extension().c_str(), L".exe") || isKnownLauncherInstaller(settings.launcherPath))
            throw CoreError("Виберіть встановлений лаунчер у налаштуваннях або вкажіть ручний запуск.");
        if (!options.manualFallbackAccepted)
            throw CoreError("Цей профіль потребує підтвердження ручного запуску через лаунчер.");
    }
    diagnostics.step = LaunchStep::Java;
    if (automatic && !settings.javaPath.empty()) {
        auto explicitJava = inspectJavaRuntime(settings.javaPath, minimumJava, release.requirements.javaMax, cancel);
        diagnostics.java(explicitJava);
        if (!explicitJava.compatible) throw CoreError("Вибрана Java несумісна або недоступна. Перевірте версію й архітектуру x64 або залиште поле Java порожнім для автоматичного пошуку.");
        outcome.java = explicitJava;
    } else {
        auto runtimes = findJavaRuntimes(outcome.instance, minimumJava, release.requirements.javaMax, cancel);
        auto java = std::find_if(runtimes.begin(), runtimes.end(), [](const auto& value) { return value.compatible; });
        if (java == runtimes.end() && automatic) {
            if (!runtimes.empty()) diagnostics.java(runtimes.front());
            throw CoreError("Сумісна Java x64 не знайдена. Перевірте Java у вашому лаунчері.");
        }
        if (java != runtimes.end()) outcome.java = *java;
    }
    if (automatic) diagnostics.java(outcome.java);
    diagnostics.step = LaunchStep::Verify;
    stage("runtime", "Перевіряю Runtime у вибраному instance.");
    try { outcome.installed = core.verifyInstalled(outcome.instance.directory); }
    catch (const CoreError&) {
        // A tracked missing/corrupt JAR needs the normal repair transaction.
        // installRuntime still verifies ownership, metadata and signatures.
        outcome.installed = {};
        stage("runtime", "Локальний Runtime потребує перевіреного відновлення.");
    }
    const auto runtimeVersion = release.runtimeVersion();
    const bool recovery = release.canRecover(outcome.installed);
    if (!recovery && outcome.installed.verified && outcome.installed.edition == release.edition
            && outcome.installed.version != runtimeVersion
            && fabricVersionAtLeast(outcome.installed.version, runtimeVersion))
        throw CoreError("У цьому instance встановлено новіший перевірений Runtime. Перевірте канал оновлень перед запуском.");
    if (!outcome.installed.verified || outcome.installed.sha256 != release.runtime.sha256) {
        diagnostics.step = LaunchStep::Storage;
        checkInstallSpace(core, release, outcome.instance.directory);
        diagnostics.step = LaunchStep::Download;
        stage("downloading", "Завантажую й перевіряю Runtime " + product + ".");
        auto jar = core.fetchRuntime(release);
        diagnostics.step = LaunchStep::Install;
        stage("installing", "Встановлюю " + product + " у " + toUtf8((outcome.instance.directory / (release.edition == Edition::Visuals ? L".dash-visuals/mods" : L"mods")).wstring()));
        outcome.installed = core.installRuntime(release, jar, outcome.instance.directory, !findRunningMinecraft().empty(),
            reinstallOnly, recovery ? outcome.installed.sha256 : std::string{});
    }
    diagnostics.step = LaunchStep::Verify;
    outcome.installed = core.verifyInstalled(outcome.instance.directory);
    if (!outcome.installed.verified || outcome.installed.version != runtimeVersion
        || outcome.installed.sha256 != release.runtime.sha256)
        throw CoreError("Перевірка встановленого Runtime не пройдена; запуск зупинено.");
    diagnostics.hashVerified = true;
    diagnostics.step = LaunchStep::Session;
    core.ensureControl(outcome.instance.directory);
    GraphicsPlan graphics;
    const char* firstShaderRuntime = release.edition == Edition::Visuals ? "1.0.53" : "1.0.52";
    if (release.requirements.minecraft == "1.21.11" && fabricVersionAtLeast(runtimeVersion, firstShaderRuntime)) {
        if (!findRunningMinecraft().empty())
            throw CoreError("Minecraft уже запущено. Закрийте гру перед встановленням графічних компонентів.");
        diagnostics.step = LaunchStep::Download;
        stage("runtime", "Перевіряю сумісність графічних модів профілю.");
        graphics = core.prepareGraphics(outcome.instance.directory, automatic);
        diagnostics.step = LaunchStep::Session;
    }
    if (reinstallOnly) return outcome;
    if (!findRunningMinecraft().empty()) throw CoreError("Minecraft запущено під час підготовки. Закрийте його та повторіть запуск.");
    RuntimeExpectation expected{outcome.instance.directory, release.requirements.minecraft, release.requirements.fabricLoader,
        runtimeVersion, release.runtime.sha256, minimumJava, release.requirements.javaMax, outcome.instance.fabricVersion};
    expected.edition = release.edition;
    RuntimeSession session(expected);
    stage("launching", "Запускаю Fabric-профіль " + outcome.instance.versionId + ".");
    LaunchRequest request{settings.launcherPath, outcome.instance, outcome.java, {},
        settings.memoryMiB ? settings.memoryMiB : memory.recommendedMiB, minimumJava, release.requirements.javaMax,
        core.paths().root / L"temp", {}};
    request.visuals = release.edition == Edition::Visuals;
    std::unique_ptr<FabricSessionFiles> fabricFiles;
    if (automatic && fabricVersionAtLeast(runtimeVersion, "1.0.38")) {
        stage("launching", "Fabric відкриє перевірений Runtime з кешу Loader. Файл у mods залишиться доступним для видалення після паузи.");
        fabricFiles = core.prepareFabricSession(outcome.instance.directory, release, session.sessionId(), graphics);
        request.fabricSessionId = session.sessionId();
    }
    diagnostics.step = LaunchStep::Dispatch;
    LaunchResult launched;
    if (automatic) {
        launched = launchFabricInstance(request);
        if (!launched.dispatched) throw CoreError(toUtf8(launched.message));
        stage("waiting", "Minecraft запускається. Очікую ініціалізації " + product + ". За потреби завершіть звичайний вхід у Legacy.");
    } else {
        std::wstring error;
        if (!settings.manualLaunch && !openMinecraftLauncher(settings.launcherPath, error)) throw CoreError(toUtf8(error));
        outcome.manualFallback = true;
        if (request.visuals) {
            stage("manual", "Профіль " + outcome.instance.versionId + ". Додайте до JVM цього профілю -Dfabric.modsFolder=.dash-visuals/mods і запустіть гру.");
        } else stage("manual", "У лаунчері запустіть " + outcome.instance.versionId + " з Java x64 "
            + std::to_string(minimumJava) + "+ у вказаній нижче папці. Очікую підтвердження DashClient.");
    }
    diagnostics.step = LaunchStep::Wait;
    auto observeBootstrapExit = [&] {
        DWORD code = 0;
        if (launched.bootstrapProcess && WaitForSingleObject(launched.bootstrapProcess.get(), 0) == WAIT_OBJECT_0
            && GetExitCodeProcess(launched.bootstrapProcess.get(), &code)) diagnostics.bootstrapExit = code;
        return cancel && cancel();
    };
    try {
        outcome.receipt = session.wait(waitTimeout, observeBootstrapExit);
    } catch (const CoreError&) {
        observeBootstrapExit();
        if (cancel && cancel()) throw;
        throw CoreError("Немає підтвердження " + product + ". Перевірте профіль " + outcome.instance.versionId
            + ", папку гри й Java x64. Для підтримки збережіть звіт.");
    }
    if (!outcome.receipt.initialized) throw CoreError("Runtime не підтвердив ініціалізацію.");
    diagnostics.confirm(outcome.receipt);
    if (outcome.manualFallback) {
        outcome.java.executable.clear();
        outcome.java.major = outcome.receipt.javaMajor;
        outcome.java.x64 = outcome.java.compatible = outcome.receipt.javaArchitecture == "x64";
        outcome.java.description = L"Java " + std::to_wstring(outcome.java.major) + L" x64 (підтверджено Runtime)";
    }
    stage("running", product + " підтвердив завантаження у перевіреному процесі Minecraft.");
    return outcome;
}

LaunchOutcome prepareAndLaunch(Core& core, const Settings& settings, ProgressCallback progress,
    Cancellation cancel, ReleaseProvider provider, std::chrono::milliseconds waitTimeout, LaunchOptions options) {
    return prepare(core, settings, progress, cancel, provider, waitTimeout, false, options);
}

LaunchOutcome reinstallDashClient(Core& core, const Settings& settings, ProgressCallback progress,
    Cancellation cancel, ReleaseProvider provider) {
    return prepare(core, settings, progress, cancel, provider, std::chrono::milliseconds::zero(), true);
}
}
