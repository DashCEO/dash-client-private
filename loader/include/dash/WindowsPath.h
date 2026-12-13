#pragma once

#include <cstdint>
#include <cwchar>
#include <filesystem>
#include <string>
#include <system_error>

// Keep DOS/UNC names in the application (including signed receipts, paths
// exposed to Java, installation hashes and settings). Use the extended NT
// path syntax only at the Win32/filesystem boundary. This works without a
// machine-wide LongPathsEnabled policy and preserves existing profile IDs.
namespace dash::winpath {
namespace fs = std::filesystem;

inline bool drivePath(const std::wstring& name) {
    return name.size() >= 3 && name[1] == L':' && name[2] == L'\\'
        && ((name[0] >= L'A' && name[0] <= L'Z') || (name[0] >= L'a' && name[0] <= L'z'));
}

inline fs::path normal(fs::path path) {
    path.make_preferred();
    const auto& name = path.native();
    if (name.find(L'\0') == std::wstring::npos && !name.starts_with(LR"(\\.\)") && !name.starts_with(LR"(\??\)")) {
        if (!name.starts_with(LR"(\\?\)")) return path;
        if (name.size() > 8 && _wcsnicmp(name.c_str() + 4, L"UNC\\", 4) == 0
                && name[8] != L'\\' && name.compare(8, 2, L".\\") && name.compare(8, 2, L"?\\"))
            return fs::path(L"\\\\" + name.substr(8));
        if (drivePath(name.substr(4))) return fs::path(name.substr(4));
    }
    throw fs::filesystem_error("Invalid Windows file path", path, std::make_error_code(std::errc::invalid_argument));
}

inline fs::path absolute(const fs::path& path) {
    auto value = normal(path);
    if (!value.is_absolute()) value = fs::absolute(value);
    return value.lexically_normal();
}

inline fs::path absolute(const fs::path& path, std::error_code& ec) {
    ec.clear();
    try { return winpath::absolute(path); }
    catch (const fs::filesystem_error& e) { ec = e.code(); return {}; }
}

inline fs::path io(const fs::path& path) {
    if (path.empty()) return {};
    // The extended namespace treats /, . and .. literally. Normalize BEFORE
    // prefixing, including relative inputs whose current directory is long.
    auto value = winpath::absolute(path);
    const auto& name = value.native();
    if (name.size() < 240) return value;
    if (drivePath(name)) return fs::path(L"\\\\?\\" + name);
    if (name.starts_with(L"\\\\")) return fs::path(L"\\\\?\\UNC\\" + name.substr(2));
    throw fs::filesystem_error("Expected an absolute drive or UNC path", path,
                               std::make_error_code(std::errc::invalid_argument));
}

inline bool exists(const fs::path& path) { return fs::exists(io(path)); }
inline bool is_regular_file(const fs::path& path) { return fs::is_regular_file(io(path)); }
inline bool is_directory(const fs::path& path) { return fs::is_directory(io(path)); }
inline std::uintmax_t file_size(const fs::path& path) { return fs::file_size(io(path)); }
inline bool create_directories(const fs::path& path) { return fs::create_directories(io(path)); }
inline fs::path canonical(const fs::path& path) { return normal(fs::canonical(io(path))); }

// Keep probes of optional launcher or JVM locations non-throwing on invalid
// input, including errors raised while converting the Windows path itself.
template <typename Result, typename Operation>
inline Result probe(const fs::path& path, std::error_code& ec, Result failure, Operation op) {
    try { return op(io(path), ec); }
    catch (const fs::filesystem_error& e) { ec = e.code(); return failure; }
}

inline bool exists(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, false, [](const auto& p, auto& e) { return fs::exists(p, e); });
}
inline bool is_regular_file(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, false, [](const auto& p, auto& e) { return fs::is_regular_file(p, e); });
}
inline bool is_directory(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, false, [](const auto& p, auto& e) { return fs::is_directory(p, e); });
}
inline std::uintmax_t file_size(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, std::uintmax_t(-1), [](const auto& p, auto& e) { return fs::file_size(p, e); });
}
inline bool create_directories(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, false, [](const auto& p, auto& e) { return fs::create_directories(p, e); });
}
inline fs::path canonical(const fs::path& path, std::error_code& ec) {
    return probe(path, ec, fs::path{}, [](const auto& p, auto& e) { return normal(fs::canonical(p, e)); });
}
} // namespace dash::winpath
