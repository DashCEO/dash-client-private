#pragma once
#include "dash/Core.h"
#include "dash/Platform.h"
#include "dash/RuntimeSession.h"
#include <optional>

namespace dash {
// A provider permits a previously signed offline release to use the same complete
// installation/launch path as online discovery. Core re-verifies it before use.
using ReleaseProvider = std::function<Release()>;
struct LaunchOutcome {
    MinecraftInstance instance;
    JavaRuntime java;
    InstalledRuntime installed;
    RuntimeReceipt receipt;
    bool manualFallback = false;
};
MinecraftInstance configuredProfile(const Settings& settings);
std::optional<InstalledRuntime> recoverManagedRuntime(Core& core, const MinecraftInstance& instance,
    const Release& release, bool gameRunning);
// Explicit reinstall is a separate user action. It never starts a launcher or opens a session.
LaunchOutcome reinstallDashClient(Core& core, const Settings& settings,
    ProgressCallback progress = {}, Cancellation cancel = {}, ReleaseProvider releaseProvider = {});
LaunchOutcome prepareAndLaunch(Core& core, const Settings& settings,
    ProgressCallback progress = {}, Cancellation cancel = {}, ReleaseProvider releaseProvider = {},
    std::chrono::milliseconds waitTimeout = std::chrono::minutes(3));
}
