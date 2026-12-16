#include "dash/LaunchCoordinator.h"
#include <algorithm>

namespace dash {
MinecraftInstance configuredProfile(const Settings& settings) {
    auto root = settings.metadataRoot.empty() ? settings.instanceDir : settings.metadataRoot;
    auto profiles = enumerateMinecraftProfiles(root, settings.instanceDir);
    if (!settings.versionId.empty()) {
        auto found = std::find_if(profiles.begin(), profiles.end(), [&](const auto& p) { return p.versionId == settings.versionId; });
        if (found == profiles.end()) throw CoreError("Вибраний точний Fabric-профіль не знайдено у вказаній директорії versions.");
        return *found;
    }
    if (profiles.size() == 1) return profiles.front();
    if (profiles.size() > 1) throw CoreError("Оберіть точний Fabric-профіль у налаштуваннях DashClient Loader.");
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
    bool reinstallOnly) {
    auto stage = [&](const char* name, const std::string& text) {
        if (cancel && cancel()) throw CoreError("Запуск скасовано.");
        if (progress) progress({name, text, 0, 0});
    };
    stage("fabric", "Визначаю точний Fabric-профіль і директорію гри.");
    LaunchOutcome outcome;
    outcome.instance = configuredProfile(settings);
    if (!outcome.instance.recognized) throw CoreError("Minecraft не знайдено. Виберіть директорію гри у налаштуваннях.");
    // Only the UI worker consumes the queue. Recheck here without losing any
    // new notifications between the user's click and release discovery.
    core.checkInstallIntent(outcome.instance.directory, reinstallOnly);
    if (!outcome.instance.hasFabric || outcome.instance.versionId.empty())
        throw CoreError("Fabric-профіль не встановлено. Встановіть Fabric для Minecraft 1.21.11 у вибрану директорію та оберіть його в Loader.");
    if (!findRunningMinecraft().empty())
        throw CoreError("Minecraft уже запущено. Для завантаження або оновлення DashClient закрийте гру й перезапустіть її через вибраний Fabric-профіль.");
    const auto system = inspectSystemEnvironment();
    if (!system.supportedWindows || !system.nativeX64 || !system.processX64)
        throw CoreError("Потрібна Windows 10/11 x64. Ця збірка Loader та Runtime не підтримує іншу архітектуру.");
    const auto memory = memoryBudget(system.totalMemoryBytes, system.availableMemoryBytes);
    if (!memory.sufficient) throw CoreError("Недостатньо доступної RAM для Minecraft. Закрийте зайві програми та повторіть запуск.");
    if (!settings.manualLaunch && settings.memoryMiB && settings.memoryMiB > memory.maximumMiB)
        throw CoreError("Вибране виділення RAM перевищує доступний безпечний бюджет. Зменште RAM у налаштуваннях або оберіть 0 (автоматично).");
    stage("runtime", "Перевіряю підписаний реліз DashClient.");
    auto release = provider ? provider() : core.discoverLatest();
    release = core.verifyRelease(release.manifestBytes, release.signatureBytes);
    if (outcome.instance.minecraftVersion != release.requirements.minecraft)
        throw CoreError("Неправильна версія Minecraft: " + outcome.instance.minecraftVersion + ". Потрібна " + release.requirements.minecraft + ".");
    if (!fabricVersionAtLeast(outcome.instance.fabricVersion, release.requirements.fabricLoader))
        throw CoreError("Fabric Loader " + outcome.instance.fabricVersion + " несумісний. Потрібен " + release.requirements.fabricLoader + " або новіший.");
    const int minimumJava = std::max(release.requirements.javaMin, outcome.instance.javaMajor);
    if (release.requirements.javaMax > 0 && minimumJava > release.requirements.javaMax)
        throw CoreError("Вимоги Java x64 вибраного профілю суперечать вимогам підписаного Runtime.");
    if (!settings.manualLaunch && !settings.javaPath.empty()) {
        auto explicitJava = inspectJavaRuntime(settings.javaPath, minimumJava, release.requirements.javaMax, cancel);
        if (!explicitJava.compatible) throw CoreError("Вибрана Java несумісна або недоступна. Перевірте версію й архітектуру x64 або залиште поле Java порожнім для автоматичного пошуку.");
    }
    auto runtimes = findJavaRuntimes(outcome.instance, minimumJava, release.requirements.javaMax, cancel, settings.javaPath);
    auto java = std::find_if(runtimes.begin(), runtimes.end(), [](const auto& value) { return value.compatible; });
    if (java == runtimes.end() && !settings.manualLaunch) throw CoreError("Сумісна Java x64 не знайдена. Перевірте Java у вашому лаунчері.");
    if (java != runtimes.end()) outcome.java = *java;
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
    if (!recovery && outcome.installed.verified && outcome.installed.version != runtimeVersion
            && fabricVersionAtLeast(outcome.installed.version, runtimeVersion))
        throw CoreError("У цьому instance встановлено новіший перевірений Runtime. Перевірте канал оновлень перед запуском.");
    if (!outcome.installed.verified || outcome.installed.sha256 != release.runtime.sha256) {
        checkInstallSpace(core, release, outcome.instance.directory);
        stage("downloading", "Завантажую й перевіряю Runtime DashClient.");
        auto jar = core.fetchRuntime(release);
        stage("installing", "Встановлюю DashClient у " + toUtf8((outcome.instance.directory / L"mods").wstring()));
        outcome.installed = core.installRuntime(release, jar, outcome.instance.directory, !findRunningMinecraft().empty(),
            reinstallOnly, recovery ? outcome.installed.sha256 : std::string{});
    }
    outcome.installed = core.verifyInstalled(outcome.instance.directory);
    if (!outcome.installed.verified || outcome.installed.sha256 != release.runtime.sha256)
        throw CoreError("Перевірка встановленого Runtime не пройдена; запуск зупинено.");
    core.ensureControl(outcome.instance.directory);
    if (reinstallOnly) return outcome;
    if (!findRunningMinecraft().empty()) throw CoreError("Minecraft запущено під час підготовки. Закрийте його та повторіть запуск.");
    RuntimeExpectation expected{outcome.instance.directory, release.requirements.minecraft, release.requirements.fabricLoader,
        runtimeVersion, release.runtime.sha256, minimumJava, release.requirements.javaMax};
    RuntimeSession session(expected);
    stage("launching", "Запускаю Fabric-профіль " + outcome.instance.versionId + ".");
    LaunchRequest request{settings.launcherPath, outcome.instance, outcome.java, {},
        settings.memoryMiB ? settings.memoryMiB : memory.recommendedMiB, minimumJava, release.requirements.javaMax,
        core.paths().root / L"temp", {}};
    std::unique_ptr<FabricSessionFiles> fabricFiles;
    if (!settings.manualLaunch && fabricVersionAtLeast(runtimeVersion, "1.0.38")) {
        stage("launching", "Fabric відкриє перевірений Runtime з кешу Loader. Файл у mods залишиться доступним для видалення після паузи.");
        fabricFiles = core.prepareFabricSession(outcome.instance.directory, release, session.sessionId());
        request.fabricSessionId = session.sessionId();
    }
    LaunchResult launched;
    if (settings.manualLaunch) {
        launched.manualRequired = true;
        launched.message = L"Ручний режим: запустіть підготовлений Fabric-профіль у своєму лаунчері з сумісною Java x64. Підтвердження отримаємо лише від завантаженого Runtime.";
    } else launched = launchFabricInstance(request);
    if (!launched.dispatched) {
        fabricFiles.reset();
        if (!launched.manualRequired) throw CoreError(toUtf8(launched.message));
        std::wstring error;
        if (!settings.manualLaunch && !openMinecraftLauncher(settings.launcherPath, error)) throw CoreError(toUtf8(error));
        outcome.manualFallback = true;
        stage("manual", toUtf8(launched.message) + " Оберіть " + outcome.instance.versionId
            + " і директорію " + toUtf8(outcome.instance.directory.wstring()) + ". Очікую підтвердження від DashClient.");
    } else stage("waiting", "Minecraft запускається. Очікую ініціалізації DashClient; за потреби завершіть звичайний вхід у лаунчері.");
    outcome.receipt = session.wait(waitTimeout, cancel, [&, manual = outcome.manualFallback](const auto& update) {
        if (progress) {
            auto text = update;
            text.stage = manual ? "manual" : "waiting";
            if (manual) text.message = toUtf8(launched.message) + " Очікую справжнє підтвердження DashClient.";
            progress(text);
        }
    });
    if (!outcome.receipt.initialized) throw CoreError("Runtime не підтвердив ініціалізацію.");
    if (outcome.manualFallback) {
        outcome.java.major = outcome.receipt.javaMajor;
        outcome.java.x64 = outcome.java.compatible = outcome.receipt.javaArchitecture == "x64";
        outcome.java.description = L"Java " + std::to_wstring(outcome.java.major) + L" x64 (підтверджено Runtime)";
    }
    stage("running", "DashClient підтвердив завантаження у перевіреному процесі Minecraft.");
    return outcome;
}

LaunchOutcome prepareAndLaunch(Core& core, const Settings& settings, ProgressCallback progress,
    Cancellation cancel, ReleaseProvider provider, std::chrono::milliseconds waitTimeout) {
    return prepare(core, settings, progress, cancel, provider, waitTimeout, false);
}

LaunchOutcome reinstallDashClient(Core& core, const Settings& settings, ProgressCallback progress,
    Cancellation cancel, ReleaseProvider provider) {
    return prepare(core, settings, progress, cancel, provider, std::chrono::milliseconds::zero(), true);
}
}
