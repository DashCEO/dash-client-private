#pragma once
#include "dash/Core.h"
#include "dash/Platform.h"
#include "dash/RuntimeSession.h"
#include <optional>

namespace dash {
// No raw paths, launcher output, command lines, secrets or exception strings
// are part of the report. Only known names and structured version data enter it.
enum class LaunchStep {
    Discovery, Profile, AlreadyRunning, Environment, Manifest, Minecraft,
    Fabric, Launcher, Java, Storage, Download, Install, Verify, Session,
    Dispatch, Wait, Confirmed
};

class LaunchDiagnostics {
public:
    LaunchStep step = LaunchStep::Discovery;
    std::optional<std::uint32_t> bootstrapExit;
    std::optional<std::uint32_t> gameExit;
    bool hashVerified = false;
    Edition edition = Edition::Client;
    void selection(const Settings& settings, const MinecraftInstance& profile);
    void java(const JavaRuntime& runtime);
    void release(const Release& version);
    void confirm(const RuntimeReceipt& receipt);
    std::string report(const std::string& loaderVersion) const;
private:
    bool signatureVerified_ = false;
    std::string launcher_, directory_, layout_, profile_, minecraft_, fabric_;
    std::string javaPath_, javaArch_, runtime_, actualFabric_;
    int javaMajor_ = 0;
};
}
