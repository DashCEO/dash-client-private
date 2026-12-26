#pragma once

#include "dash/Core.h"
#include <chrono>
#include <memory>

namespace dash {

struct RuntimeExpectation {
    fs::path gameDirectory;
    std::string minecraftVersion;
    std::string fabricLoaderMin;
    std::string runtimeVersion;
    std::string runtimeSha256;
    int javaMin = 21;
    int javaMax = 25;
    std::string selectedFabricVersion{};
    Edition edition = Edition::Client;
};

struct RuntimeReceipt {
    std::uint32_t pid = 0;
    fs::path gameDirectory;
    std::string minecraftVersion;
    std::string fabricLoader;
    std::string runtimeVersion;
    std::string runtimeSha256;
    int javaMajor = 0;
    std::string javaArchitecture;
    bool initialized = false;
};

// One-use authenticated initialization receipt from a normally launched Fabric
// runtime. This never attaches to, injects into, or reads memory from a JVM.
class RuntimeSession {
public:
    explicit RuntimeSession(RuntimeExpectation expectation);
    ~RuntimeSession();
    RuntimeSession(const RuntimeSession&) = delete;
    RuntimeSession& operator=(const RuntimeSession&) = delete;
    RuntimeSession(RuntimeSession&&) = delete;
    RuntimeSession& operator=(RuntimeSession&&) = delete;

    const fs::path& intentPath() const noexcept;
    const std::string& sessionId() const noexcept;
    RuntimeReceipt wait(std::chrono::milliseconds timeout,
        Cancellation cancellation = {}, ProgressCallback progress = {});

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace dash
