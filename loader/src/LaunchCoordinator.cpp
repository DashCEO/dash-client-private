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

LaunchOutcome prepareAndLaunch(Core& core, const Settings& settings, ProgressCallback progress,
    Cancellation cancel, ReleaseProvider provider, std::chrono::milliseconds waitTimeout) {
    auto stage = [&](const char* name, const std::string& text) {
        if (cancel && cancel()) throw CoreError("Запуск скасовано.");
        if (progress) progress({name, text, 0, 0});
    };
    stage("fabric", "Визначаю точний Fabric-профіль і директорію гри.");
    LaunchOutcome outcome;
    outcome.instance = configuredProfile(settings);
    if (!outcome.instance.recognized) throw CoreError("Minecraft не знайдено. Виберіть директорію гри у налаштуваннях.");
    if (!outcome.instance.hasFabric || outcome.instance.versionId.empty())
        throw CoreError("Fabric-профіль не встановлено. Встановіть Fabric для Minecraft 1.21.11 у вибрану директорію та оберіть його в Loader.");
    if (!findRunningMinecraft().empty())
        throw CoreError("Minecraft уже запущено. Для завантаження або оновлення DashClient закрийте гру й перезапустіть її через вибраний Fabric-профіль.");
    stage("runtime", "Перевіряю підписаний реліз DashClient.");
    auto release = provider ? provider() : core.discoverLatest();
    release = core.verifyRelease(release.manifestBytes, release.signatureBytes);
    if (outcome.instance.minecraftVersion != release.requirements.minecraft)
        throw CoreError("Неправильна версія Minecraft: " + outcome.instance.minecraftVersion + ". Потрібна " + release.requirements.minecraft + ".");
    if (!fabricVersionAtLeast(outcome.instance.fabricVersion, release.requirements.fabricLoader))
        throw CoreError("Fabric Loader " + outcome.instance.fabricVersion + " несумісний. Потрібен " + release.requirements.fabricLoader + " або новіший.");
    auto runtimes = findJavaRuntimes(outcome.instance, std::max(release.requirements.javaMin, outcome.instance.javaMajor), release.requirements.javaMax, cancel);
    auto java = std::find_if(runtimes.begin(), runtimes.end(), [](const auto& value) { return value.compatible; });
    if (java == runtimes.end()) throw CoreError("Сумісна Java x64 не знайдена. Перевірте Java у вашому лаунчері.");
    outcome.java = *java;
    stage("runtime", "Перевіряю Runtime у вибраному instance.");
    try { outcome.installed = core.verifyInstalled(outcome.instance.directory); }
    catch (const CoreError&) {
        // A tracked missing/corrupt JAR needs the normal repair transaction.
        // installRuntime still verifies ownership, metadata and signatures.
        outcome.installed = {};
        stage("runtime", "Локальний Runtime потребує перевіреного відновлення.");
    }
    // Keep a verified newer install rather than silently downgrading it.
    if (outcome.installed.verified && outcome.installed.version != release.version
            && fabricVersionAtLeast(outcome.installed.version, release.version))
        throw CoreError("У цьому instance встановлено новіший перевірений Runtime. Перевірте канал оновлень перед запуском.");
    if (!outcome.installed.verified || outcome.installed.sha256 != release.runtime.sha256) {
        stage("downloading", "Завантажую й перевіряю Runtime DashClient.");
        auto jar = core.fetchRuntime(release);
        stage("installing", "Встановлюю DashClient у " + toUtf8((outcome.instance.directory / L"mods").wstring()));
        outcome.installed = core.installRuntime(release, jar, outcome.instance.directory, !findRunningMinecraft().empty());
    }
    outcome.installed = core.verifyInstalled(outcome.instance.directory);
    if (!outcome.installed.verified || outcome.installed.sha256 != release.runtime.sha256)
        throw CoreError("Перевірка встановленого Runtime не пройдена; запуск зупинено.");
    if (!findRunningMinecraft().empty()) throw CoreError("Minecraft запущено під час підготовки. Закрийте його та повторіть запуск.");
    RuntimeExpectation expected{outcome.instance.directory, release.requirements.minecraft, release.requirements.fabricLoader,
        release.version, release.runtime.sha256, release.requirements.javaMin, release.requirements.javaMax};
    RuntimeSession session(expected);
    stage("launching", "Запускаю Fabric-профіль " + outcome.instance.versionId + ".");
    LaunchRequest request{settings.launcherPath, outcome.instance, outcome.java, {}};
    auto launched = launchFabricInstance(request);
    if (!launched.dispatched) {
        if (!launched.manualRequired) throw CoreError(toUtf8(launched.message));
        std::wstring error;
        if (!openMinecraftLauncher(settings.launcherPath, error)) throw CoreError(toUtf8(error));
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
    stage("running", "DashClient підтвердив завантаження у перевіреному процесі Minecraft.");
    return outcome;
}
}
