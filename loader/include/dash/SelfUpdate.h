#pragma once
#include "dash/Core.h"

namespace dash {
// Call once after the main window is usable, before scheduling update discovery.
void acknowledgeSelfUpdate() noexcept;

// The caller must first authenticate the release and approve its sequence.
// Only the current process image is replaceable. True means the replacement
// acknowledged startup, so this instance should close through the normal UI.
bool applySelfUpdate(const fs::path& verifiedExe, const std::string& expectedSha,
                     const fs::path& dataRoot);
}
