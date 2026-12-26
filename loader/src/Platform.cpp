#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>

#include "dash/Platform.h"
#include "dash/WindowsPath.h"
#include <nlohmann/json.hpp>

#include <algorithm>
#include <array>
#include <chrono>
#include <cctype>
#include <cwctype>
#include <cwchar>
#include <fstream>
#include <map>
#include <limits>
#include <optional>
#include <set>
#include <sstream>
#include <string_view>
#include <stdexcept>
#include <thread>

namespace dash {
namespace {
namespace fs = std::filesystem;

class Handle {
public:
    explicit Handle(HANDLE value = nullptr) : value_(value) {}
    ~Handle() { if (value_ && value_ != INVALID_HANDLE_VALUE) CloseHandle(value_); }
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
    HANDLE get() const { return value_; }
    HANDLE release() { HANDLE value = value_; value_ = nullptr; return value; }
private:
    HANDLE value_;
};

std::wstring lower(std::wstring value) {
    std::transform(value.begin(), value.end(), value.begin(), [](wchar_t c) { return std::towlower(c); });
    return value;
}

fs::path knownFolder(REFKNOWNFOLDERID id) {
    PWSTR value = nullptr;
    if (FAILED(SHGetKnownFolderPath(id, KF_FLAG_DEFAULT, nullptr, &value))) return {};
    fs::path path(value);
    CoTaskMemFree(value);
    return winpath::normal(path);
}

std::wstring environment(const wchar_t* name) {
    DWORD size = GetEnvironmentVariableW(name, nullptr, 0);
    if (!size || size > 32768) return {};
    std::wstring value(size, L'\0');
    DWORD written = GetEnvironmentVariableW(name, value.data(), size);
    if (!written || written >= size) return {};
    value.resize(written);
    return value;
}

fs::path canonicalDirectory(const fs::path& path) {
    std::error_code error;
    if (!winpath::is_directory(path, error) || error) return {};
    fs::path result = winpath::canonical(path, error);
    return error ? fs::path{} : result;
}

// lpCurrentDirectory has a separate Windows length limit. Passing the extended
// namespace here breaks older Java launchers and can fail with ERROR_DIRECTORY.
// This restriction does not apply to an absolute application path or arguments.
fs::path processDirectory(const fs::path& directory, std::size_t reserve = 0) {
    if (directory.empty()) return {};
    if (directory.native().size() + reserve < MAX_PATH - 1) return directory;
    std::array<wchar_t, MAX_PATH> alias{};
    auto length = GetShortPathNameW(winpath::io(directory).c_str(), alias.data(), static_cast<DWORD>(alias.size()));
    if (length && length < alias.size()) {
        auto shortName = winpath::normal(alias.data());
        if (shortName.native().size() + reserve < MAX_PATH - 1) return shortName;
    }
    return {};
}

// java.exe on Windows can narrow arguments to the native code page even
// with a Unicode CreateProcessW call and a UTF-8 Java file.encoding.
bool javaArgumentExact(const std::wstring& value) {
    if (value.empty() || value.size() >= 32767) return false;
    const auto size = static_cast<int>(value.size());
    int bytes = WideCharToMultiByte(CP_ACP, 0, value.data(), size, nullptr, 0, nullptr, nullptr);
    if (bytes <= 0) return false;
    std::string encoded(bytes, '\0');
    if (WideCharToMultiByte(CP_ACP, 0, value.data(), size, encoded.data(), bytes, nullptr, nullptr) != bytes) return false;
    std::wstring decoded(size, L'\0');
    return MultiByteToWideChar(CP_ACP, 0, encoded.data(), bytes, decoded.data(), size) == size && decoded == value;
}

fs::path javaArgumentPath(const fs::path& path) {
    if (javaArgumentExact(path.native())) return path;
    auto source = winpath::io(path);
    DWORD required = GetShortPathNameW(source.c_str(), nullptr, 0);
    if (!required || required > 32768) return {};
    std::wstring name(required, L'\0');
    DWORD length = GetShortPathNameW(source.c_str(), name.data(), required);
    if (!length || length >= required) return {};
    name.resize(length);
    auto alias = winpath::normal(name);
    std::error_code error;
    if (!alias.is_absolute() || !javaArgumentExact(alias.native())
        || !fs::equivalent(source, winpath::io(alias), error) || error) return {};
    return alias;
}

std::vector<fs::path> childDirectories(const fs::path& base, std::size_t limit = 128) {
    std::vector<fs::path> result;
    std::error_code error;
    fs::directory_iterator it(winpath::io(base), fs::directory_options::skip_permission_denied, error), end;
    for (; !error && it != end && result.size() < limit; it.increment(error)) {
        DWORD attributes = GetFileAttributesW(winpath::io(it->path()).c_str());
        if (attributes != INVALID_FILE_ATTRIBUTES && !(attributes & FILE_ATTRIBUTE_REPARSE_POINT)
                && it->is_directory(error)) result.push_back(winpath::normal(it->path()));
        error.clear();
    }
    std::sort(result.begin(), result.end());
    return result;
}

std::string readMetadata(const fs::path& path) {
    DWORD attributes = GetFileAttributesW(winpath::io(path).c_str());
    if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT)) return {};
    std::error_code error;
    auto size = winpath::file_size(path, error);
    if (error || size > 2 * 1024 * 1024) return {};
    std::ifstream stream(winpath::io(path), std::ios::binary);
    if (!stream) return {};
    std::string result(static_cast<std::size_t>(size), '\0');
    if (!stream.read(result.data(), static_cast<std::streamsize>(size))) return {};
    return result;
}

// Version metadata only. Launcher account and token stores are never opened.
std::map<std::string, std::string> metadataStrings(const std::string& json, bool* valid = nullptr) {
    if (valid) *valid = false;
    std::map<std::string, std::string> result;
    if (json.empty()) return result;
    try {
        auto value = nlohmann::json::parse(json, [](int depth, auto, auto&) {
            if (depth > 32) throw std::runtime_error("Version metadata nesting limit");
            return true;
        });
        if (!value.is_object()) return result;
        for (auto key : {"id", "inheritsFrom", "jar", "clientVersion", "mainClass"}) {
            if (!value.contains(key) || value[key].is_null()) continue;
            if (!value[key].is_string()) return {};
            result[key] = value[key].get<std::string>();
        }
        if (value.contains("javaVersion") && !value["javaVersion"].is_null()) {
            if (!value["javaVersion"].is_object()) return {};
            auto java = value["javaVersion"].find("majorVersion");
            if (java != value["javaVersion"].end()) {
                // TLauncher writes Java majorVersion as 21.0. Reject fractional
                // requirements instead of dropping them or rounding down.
                if (!java->is_number() || *java <= 0 || *java >= 1000) return {};
                auto major = java->get<int>();
                if (java->get<double>() != major) return {};
                result["javaMajor"] = std::to_string(major);
            }
        }
        if (value.contains("libraries") && !value["libraries"].is_null()) {
            if (!value["libraries"].is_array()) return {};
            for (const auto& library : value["libraries"]) {
                if (!library.is_object() || !library.contains("name") || !library["name"].is_string()) continue;
                auto name = library["name"].get<std::string>();
                for (auto [prefix, key] : {std::pair{"net.fabricmc:fabric-loader:", "fabricLoader"},
                                           std::pair{"net.fabricmc:intermediary:", "intermediary"}}) {
                    if (!name.starts_with(prefix)) continue;
                    auto version = name.substr(std::string_view(prefix).size());
                    if (version.empty() || (result.contains(key) && result[key] != version)) return {};
                    result[key] = version;
                }
            }
        }
        if (valid) *valid = true;
    } catch (const std::exception&) {
        result.clear();
    }
    return result;
}

bool plainVersionToken(const std::string& value) {
    return !value.empty() && value.size() < 80 && value.find("..") == std::string::npos
        && std::all_of(value.begin(), value.end(), [](unsigned char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '.' || c == '-' || c == '_' || c == '+';
        });
}

bool safeProfileId(const std::string& value) {
    if (value.empty() || value.size() > 240 || value == "." || value == ".." || value.front() == '-') return false;
    if (value.back() == ' ' || value.back() == '.') return false;
    if (value.find_first_of("<>:\"/\\|?*\r\n\t") != std::string::npos) return false;
    return std::none_of(value.begin(), value.end(), [](unsigned char c) { return c < 32; });
}

using Metadata = std::map<std::string, std::string>;

// Resolve only files indexed under versions/. Never turn a profile's
// inheritsFrom, jar or library string into a path for an arbitrary read.
bool resolveFabric(std::map<std::string, Metadata>& catalog, MinecraftInstance& instance) {
    auto id = instance.versionId;
    std::string mainClass, minecraft, loader;
    std::set<std::string> seen;
    auto agree = [](std::string& current, const std::string& next) {
        if (next.empty()) return true;
        if (current.empty()) current = next;
        return current == next;
    };
    for (;;) {
        if (seen.size() >= 12 || !seen.insert(id).second) return false;
        auto it = catalog.find(id);
        if (it == catalog.end()) {
            // Fabric installers may leave downloading vanilla metadata to the launcher.
            if (!plainVersionToken(id) || !agree(minecraft, id)) return false;
            break;
        }
        auto& fields = it->second;
        if (fields["id"] != id) return false;
        if (mainClass.empty()) mainClass = fields["mainClass"];
        if (!fields["javaMajor"].empty())
            instance.javaMajor = std::max(instance.javaMajor, std::stoi(fields["javaMajor"]));
        if (!agree(loader, fields["fabricLoader"]) || !agree(minecraft, fields["intermediary"])
            || !agree(minecraft, fields["clientVersion"]) || !agree(minecraft, fields["jar"])) return false;

        if (fields["inheritsFrom"].empty()) {
            // The inherited base release ID is authoritative. A flattened
            // profile (Legacy/TLauncher) has an alias instead of a base ID.
            if (id != instance.versionId && !id.empty() && std::isdigit(static_cast<unsigned char>(id[0]))
                && !agree(minecraft, id)) return false;
            break;
        }
        id = fields["inheritsFrom"];
        if (!safeProfileId(id)) return false;
    }
    if (mainClass != "net.fabricmc.loader.impl.launch.knot.KnotClient"
        && mainClass != "net.fabricmc.loader.launch.knot.KnotClient") return false;
    if (!fabricVersionAtLeast(loader, "0.0.0")) return false;
    // TLauncher often has only intermediary in the main JSON. Verify the
    // sibling game version as well when the extra metadata supplies one.
    auto extra = instance.profileJson.parent_path() / L"TLauncherAdditional.json";
    if (GetFileAttributesW(winpath::io(extra).c_str()) != INVALID_FILE_ATTRIBUTES) {
        bool valid = false;
        auto supplemental = metadataStrings(readMetadata(extra), &valid);
        if (!valid || !agree(minecraft, supplemental["jar"]) || !agree(minecraft, supplemental["clientVersion"])
            || !agree(minecraft, supplemental["intermediary"]) || !agree(loader, supplemental["fabricLoader"])) return false;
        if (!supplemental["javaMajor"].empty())
            instance.javaMajor = std::max(instance.javaMajor, std::stoi(supplemental["javaMajor"]));
        instance.family = LauncherFamily::TLauncher;
    }
    if (!plainVersionToken(minecraft)) return false;
    auto base = catalog.find(minecraft);
    if (base != catalog.end() && !base->second["javaMajor"].empty())
        instance.javaMajor = std::max(instance.javaMajor, std::stoi(base->second["javaMajor"]));
    instance.fabricVersion = std::move(loader);
    instance.minecraftVersion = std::move(minecraft);
    return true;
}

void scanVersionDirectory(const fs::path& root, MinecraftInstance& instance) {
    auto profiles = enumerateMinecraftProfiles(root, instance.directory);
    if (profiles.empty()) return;
    auto best = std::move(profiles.front());
    best.explicitGameDirectory = false;
    best.source = instance.source;
    best.label = instance.label;
    instance = std::move(best);
}

std::string captureJavaVersion(const fs::path& executable, const std::function<bool()>& cancelled) {
    SECURITY_ATTRIBUTES attributes{sizeof(attributes), nullptr, TRUE};
    HANDLE readHandle = nullptr, writeHandle = nullptr;
    if (!CreatePipe(&readHandle, &writeHandle, &attributes, 0)) return {};
    Handle reader(readHandle), writer(writeHandle);
    if (!SetHandleInformation(reader.get(), HANDLE_FLAG_INHERIT, 0)) return {};
    Handle input(CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, &attributes, OPEN_EXISTING, 0, nullptr));
    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    startup.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
    startup.wShowWindow = SW_HIDE;
    startup.hStdInput = input.get();
    startup.hStdOutput = writer.get();
    startup.hStdError = writer.get();
    PROCESS_INFORMATION process{};
    std::wstring command = L"\"" + executable.wstring() + L"\" -XshowSettings:properties -version";
    auto working = processDirectory(executable.parent_path());
    if (working.empty()) working = knownFolder(FOLDERID_System);
    if (command.size() >= 32767 || working.empty()
        || !CreateProcessW(winpath::io(executable).c_str(), command.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW,
            nullptr, working.c_str(), &startup, &process)) return {};
    Handle processHandle(process.hProcess), threadHandle(process.hThread);
    CloseHandle(writer.release());
    std::string result;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(6);
    for (;;) {
        DWORD available = 0;
        if (PeekNamedPipe(reader.get(), nullptr, 0, nullptr, &available, nullptr) && available) {
            std::array<char, 4096> buffer{};
            DWORD read = 0;
            DWORD count = std::min<DWORD>(available, static_cast<DWORD>(buffer.size()));
            if (ReadFile(reader.get(), buffer.data(), count, &read, nullptr) && read) {
                result.append(buffer.data(), read);
                if (result.size() > 64 * 1024) {
                    TerminateProcess(processHandle.get(), ERROR_BUFFER_OVERFLOW); // Only our fixed version-probe child.
                    WaitForSingleObject(processHandle.get(), 1000);
                    return {};
                }
            }
            continue;
        }
        if (WaitForSingleObject(processHandle.get(), 20) == WAIT_OBJECT_0) {
            // A fast probe can exit between the previous Peek and Wait. Drain its final output before returning.
            DWORD pending = 0;
            if (PeekNamedPipe(reader.get(), nullptr, 0, nullptr, &pending, nullptr) && pending) continue;
            DWORD exitCode = 0;
            if (!GetExitCodeProcess(processHandle.get(), &exitCode) || exitCode != 0) return {};
            break;
        }
        if ((cancelled && cancelled()) || std::chrono::steady_clock::now() >= deadline) {
            TerminateProcess(processHandle.get(), ERROR_TIMEOUT); // Only our fixed version-probe child.
            WaitForSingleObject(processHandle.get(), 1000);
            return {};
        }
    }
    return result;
}

int javaMajor(const std::string& output) {
    std::size_t pos = output.find("java.version = ");
    if (pos != std::string::npos) pos += 15;
    else {
        pos = output.find("version \"");
        if (pos == std::string::npos) return 0;
        pos += 9;
    }
    if (output.compare(pos, 2, "1.") == 0) pos += 2;
    int major = 0;
    while (pos < output.size() && output[pos] >= '0' && output[pos] <= '9') {
        major = major * 10 + output[pos++] - '0';
        if (major > 1000) return 0;
    }
    return major;
}

void addJava(std::vector<fs::path>& result, const fs::path& candidate) {
    if (candidate.empty() || result.size() >= 64) return;
    std::error_code error;
    fs::path path = candidate;
    if (winpath::is_directory(path, error)) path /= L"bin/java.exe";
    if (lower(path.filename().wstring()) == L"javaw.exe") path = path.parent_path() / L"java.exe";
    if (lower(path.filename().wstring()) != L"java.exe") return;
    if (!winpath::is_regular_file(path, error) || error) return;
    path = winpath::canonical(path, error);
    if (!error && std::none_of(result.begin(), result.end(), [&](const auto& prior) { return lower(prior.wstring()) == lower(path.wstring()); })) {
        result.push_back(path);
    }
}

std::wstring registryString(HKEY root, const std::wstring& key, const wchar_t* value, REGSAM view) {
    HKEY opened = nullptr;
    if (RegOpenKeyExW(root, key.c_str(), 0, KEY_QUERY_VALUE | view, &opened) != ERROR_SUCCESS) return {};
    DWORD kind = 0, bytes = 0;
    auto status = RegQueryValueExW(opened, value, nullptr, &kind, nullptr, &bytes);
    if (status != ERROR_SUCCESS || (kind != REG_SZ && kind != REG_EXPAND_SZ) || !bytes || bytes > 65536) {
        RegCloseKey(opened); return {};
    }
    std::wstring text(bytes / sizeof(wchar_t) + 1, L'\0');
    status = RegQueryValueExW(opened, value, nullptr, &kind, reinterpret_cast<BYTE*>(text.data()), &bytes);
    RegCloseKey(opened);
    if (status != ERROR_SUCCESS) return {};
    text.resize(wcsnlen(text.c_str(), text.size()));
    if (kind == REG_EXPAND_SZ) {
        DWORD size = ExpandEnvironmentStringsW(text.c_str(), nullptr, 0);
        if (!size || size > 32768) return {};
        std::wstring expanded(size, L'\0');
        if (!ExpandEnvironmentStringsW(text.c_str(), expanded.data(), size)) return {};
        expanded.resize(wcsnlen(expanded.c_str(), expanded.size()));
        return expanded;
    }
    return text;
}

void registryJava(std::vector<fs::path>& files) {
    // Only vendor Java installation paths are queried, never launcher/account stores.
    for (auto root : {HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE}) for (REGSAM view : {KEY_WOW64_64KEY, KEY_WOW64_32KEY}) {
        for (const wchar_t* name : {L"SOFTWARE\\JavaSoft\\JDK", L"SOFTWARE\\JavaSoft\\JRE",
                L"SOFTWARE\\JavaSoft\\Java Development Kit", L"SOFTWARE\\JavaSoft\\Java Runtime Environment",
                L"SOFTWARE\\AdoptOpenJDK\\JDK", L"SOFTWARE\\Eclipse Adoptium\\JDK"}) {
            const std::wstring base(name);
            auto direct = registryString(root, base, L"JavaHome", view);
            if (!direct.empty()) addJava(files, direct);
            HKEY opened = nullptr;
            if (RegOpenKeyExW(root, base.c_str(), 0, KEY_ENUMERATE_SUB_KEYS | view, &opened) != ERROR_SUCCESS) continue;
            for (DWORD index = 0; index < 64; ++index) {
                std::array<wchar_t, 256> child{}; DWORD chars = static_cast<DWORD>(child.size());
                auto status = RegEnumKeyExW(opened, index, child.data(), &chars, nullptr, nullptr, nullptr, nullptr);
                if (status == ERROR_NO_MORE_ITEMS) break;
                if (status != ERROR_SUCCESS) continue;
                auto path = registryString(root, base + L"\\" + child.data(), L"JavaHome", view);
                if (path.empty()) path = registryString(root, base + L"\\" + child.data() + L"\\hotspot\\MSI", L"Path", view);
                if (!path.empty()) addJava(files, path);
            }
            RegCloseKey(opened);
        }
    }
}

fs::path shortcutTarget(const fs::path& shortcut) {
    std::error_code error;
    if (!winpath::is_regular_file(shortcut, error)) return {};
    const HRESULT initialized = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    struct ComBalance { HRESULT value; ~ComBalance() { if (SUCCEEDED(value)) CoUninitialize(); } } balance{initialized};
    IShellLinkW* link = nullptr;
    if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&link)))) return {};
    IPersistFile* file = nullptr;
    fs::path target;
    if (SUCCEEDED(link->QueryInterface(IID_PPV_ARGS(&file)))) {
        if (SUCCEEDED(file->Load(winpath::io(shortcut).c_str(), STGM_READ))) {
            std::array<wchar_t, 32768> value{};
            if (SUCCEEDED(link->GetPath(value.data(), static_cast<int>(value.size()), nullptr, SLGP_RAWPATH))) target = value.data();
        }
        file->Release();
    }
    link->Release();
    return winpath::normal(target); // Deliberately never query shortcut arguments; those can contain account information.
}

void addNestedJava(std::vector<fs::path>& result, const fs::path& base, int depth) {
    if (base.empty() || result.size() >= 64) return;
    addJava(result, base);
    if (depth == 0) return;
    for (const auto& child : childDirectories(base, 24)) addNestedJava(result, child, depth - 1);
}

BOOL CALLBACK collectMinecraftWindow(HWND window, LPARAM parameter) {
    if (!IsWindowVisible(window)) return TRUE;
    int length = GetWindowTextLengthW(window);
    if (!length || length > 4096) return TRUE;
    std::wstring title(static_cast<std::size_t>(length + 1), L'\0');
    GetWindowTextW(window, title.data(), length + 1);
    title.resize(static_cast<std::size_t>(length));
    auto normalized = lower(title);
    wchar_t className[128]{};
    GetClassNameW(window, className, 128);
    bool gameWindow = normalized.find(L"minecraft") != std::wstring::npos || lower(className) == L"glfw30";
    if (!gameWindow || normalized.find(L"launcher") != std::wstring::npos) return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(window, &pid);
    Handle process(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid));
    if (!process.get()) {
        auto& result = *reinterpret_cast<std::vector<MinecraftProcess>*>(parameter);
        result.push_back({pid, title, {}});
        return TRUE;
    }
    std::wstring filename(32768, L'\0');
    DWORD size = static_cast<DWORD>(filename.size());
    if (!QueryFullProcessImageNameW(process.get(), 0, filename.data(), &size)) {
        auto& result = *reinterpret_cast<std::vector<MinecraftProcess>*>(parameter);
        if (std::none_of(result.begin(), result.end(), [&](const auto& x) { return x.processId == pid; }))
            result.push_back({pid, title, {}});
        return TRUE;
    }
    filename.resize(size);
    fs::path executable(filename);
    auto name = lower(executable.filename().wstring());
    if (name != L"java.exe" && name != L"javaw.exe") return TRUE;
    auto& result = *reinterpret_cast<std::vector<MinecraftProcess>*>(parameter);
    if (std::none_of(result.begin(), result.end(), [&](const auto& x) { return x.processId == pid; })) {
        result.push_back({pid, title, executable});
    }
    return TRUE;
}

} // namespace

std::wstring fromUtf8(const std::string& value) {
    if (value.empty()) return {};
    int length = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0);
    if (!length) return L"Некоректний текст";
    std::wstring result(length, L'\0');
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), length);
    return result;
}

std::string toUtf8(const std::wstring& value) {
    if (value.empty()) return {};
    int length = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0, nullptr, nullptr);
    if (!length) throw std::runtime_error("Invalid Unicode path");
    std::string result(length, '\0');
    WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), length, nullptr, nullptr);
    return result;
}

fs::path localDataRoot() {
    auto base = knownFolder(FOLDERID_LocalAppData);
    if (base.empty()) throw std::runtime_error("LocalAppData is unavailable");
    return base / L"DashClient";
}

DiscoveryRoots systemDiscoveryRoots() {
    return {knownFolder(FOLDERID_RoamingAppData), knownFolder(FOLDERID_LocalAppData), knownFolder(FOLDERID_Profile),
            knownFolder(FOLDERID_ProgramFiles), knownFolder(FOLDERID_ProgramFilesX86)};
}

std::wstring windowsDisplayName(std::uint32_t major, std::uint32_t minor, std::uint32_t build, bool workstation) {
    if (!major) return L"Windows (unknown version)";
    if (!workstation) return L"Windows Server";
    // Windows 11 retains kernel version 10.0; Server builds must not be classified as workstation releases.
    if (major == 10) return build >= 22000 ? L"Windows 11" : L"Windows 10";
    return L"Windows " + std::to_wstring(major) + L"." + std::to_wstring(minor);
}

SystemEnvironment inspectSystemEnvironment() {
    SystemEnvironment result;
    // RtlGetVersion reports the actual version without application-manifest version virtualization.
    using VersionFunction = LONG(WINAPI*)(OSVERSIONINFOW*);
    auto module = GetModuleHandleW(L"ntdll.dll");
    auto version = module ? reinterpret_cast<VersionFunction>(GetProcAddress(module, "RtlGetVersion")) : nullptr;
    OSVERSIONINFOEXW info{}; info.dwOSVersionInfoSize = sizeof(info);
    if (version && version(reinterpret_cast<OSVERSIONINFOW*>(&info)) >= 0) {
        result.windowsMajor = info.dwMajorVersion; result.windowsMinor = info.dwMinorVersion; result.windowsBuild = info.dwBuildNumber;
        result.windowsName = windowsDisplayName(info.dwMajorVersion, info.dwMinorVersion, info.dwBuildNumber,
            info.wProductType == VER_NT_WORKSTATION);
        result.supportedWindows = info.dwPlatformId == VER_PLATFORM_WIN32_NT && info.dwMajorVersion >= 10 && info.dwBuildNumber >= 10240;
    }
    SYSTEM_INFO system{}; GetNativeSystemInfo(&system);
    result.nativeX64 = system.wProcessorArchitecture == PROCESSOR_ARCHITECTURE_AMD64;
    switch (system.wProcessorArchitecture) {
        case PROCESSOR_ARCHITECTURE_AMD64: result.architecture = L"x64"; break;
        case PROCESSOR_ARCHITECTURE_ARM64: result.architecture = L"ARM64"; break;
        case PROCESSOR_ARCHITECTURE_INTEL: result.architecture = L"x86"; break;
        default: result.architecture = L"Unknown"; break;
    }
    result.processX64 = result.nativeX64 && sizeof(void*) == 8;
    result.logicalProcessors = GetActiveProcessorCount(ALL_PROCESSOR_GROUPS);
    if (!result.logicalProcessors) result.logicalProcessors = system.dwNumberOfProcessors;
    MEMORYSTATUSEX memory{}; memory.dwLength = sizeof(memory);
    if (GlobalMemoryStatusEx(&memory)) { result.totalMemoryBytes = memory.ullTotalPhys; result.availableMemoryBytes = memory.ullAvailPhys; }
    return result;
}

StorageSpace inspectStorageSpace(const fs::path& directory) {
    StorageSpace result;
    if (directory.empty()) { result.errorCode = ERROR_INVALID_PARAMETER; return result; }
    std::error_code error;
    auto ancestor = winpath::absolute(directory, error);
    if (error) { result.errorCode = static_cast<unsigned long>(error.value()); return result; }
    while (!ancestor.empty()) {
        auto attributes = GetFileAttributesW(winpath::io(ancestor).c_str());
        if (attributes != INVALID_FILE_ATTRIBUTES) {
            if (!(attributes & FILE_ATTRIBUTE_DIRECTORY)) ancestor = ancestor.parent_path();
            break;
        }
        DWORD status = GetLastError();
        if (status != ERROR_FILE_NOT_FOUND && status != ERROR_PATH_NOT_FOUND) { result.errorCode = status; return result; }
        auto parent = ancestor.parent_path();
        if (parent == ancestor) break;
        ancestor = parent;
    }
    if (ancestor.empty()) { result.errorCode = ERROR_PATH_NOT_FOUND; return result; }
    ULARGE_INTEGER available{}, total{}, free{};
    if (!GetDiskFreeSpaceExW(winpath::io(ancestor).c_str(), &available, &total, &free)) { result.errorCode = GetLastError(); return result; }
    result.directory = ancestor; result.availableBytes = available.QuadPart; result.totalBytes = total.QuadPart; result.known = true;
    return result;
}

MemoryBudget memoryBudget(std::uint64_t totalBytes, std::uint64_t availableBytes) {
    constexpr std::uint64_t MiB = 1024 * 1024;
    MemoryBudget result;
    if (!totalBytes || !availableBytes) return result;
    auto total = totalBytes / MiB, available = std::min(availableBytes, totalBytes) / MiB;
    // Leave physical memory for Windows, native allocations, Java stacks and other applications.
    auto totalReserve = std::max<std::uint64_t>(1024, total / 4);
    auto availableReserve = std::max<std::uint64_t>(512, available / 4);
    if (total <= totalReserve || available <= availableReserve) return result;
    auto maximum = std::min(total - totalReserve, available - availableReserve);
    maximum = (maximum / 256) * 256;
    result.maximumMiB = static_cast<std::uint32_t>(std::min<std::uint64_t>(maximum, std::numeric_limits<std::uint32_t>::max()));
    auto recommendation = std::min<std::uint64_t>({maximum, std::max<std::uint64_t>(512, total / 4), 4096});
    result.recommendedMiB = static_cast<std::uint32_t>((recommendation / 256) * 256);
    result.sufficient = result.recommendedMiB >= 512;
    return result;
}

bool javaVersionCompatible(int actualMajor, bool x64, int minimumMajor, int maximumMajor) {
    return x64 && actualMajor > 0 && minimumMajor > 0 && actualMajor >= minimumMajor
        && (maximumMajor <= 0 || (maximumMajor >= minimumMajor && actualMajor <= maximumMajor));
}

MinecraftInstance inspectMinecraftInstance(const fs::path& directory) {
    MinecraftInstance result;
    result.directory = canonicalDirectory(directory);
    if (result.directory.empty()) return result;
    result.label = result.directory.filename().wstring();
    result.source = L"Вибрана директорія";
    std::error_code error;
    bool versions = winpath::is_directory(result.directory / L"versions", error);
    bool mods = winpath::is_directory(result.directory / L"mods", error);
    bool options = winpath::is_regular_file(result.directory / L"options.txt", error);
    bool libraries = winpath::is_directory(result.directory / L"libraries", error);
    result.recognized = versions || mods || options || libraries;
    scanVersionDirectory(result.directory, result);
    if (!versions && result.recognized) {
        scanVersionDirectory(result.directory.parent_path(), result);
        if (!result.hasFabric) scanVersionDirectory(result.directory.parent_path().parent_path(), result);
    }
    if (result.minecraftVersion.empty() && versions) {
        for (const auto& p : childDirectories(result.directory / L"versions")) {
            auto data = metadataStrings(readMetadata(p / (p.filename().wstring() + L".json")));
            if (data["id"] == "1.21.11") {
                result.minecraftVersion = "1.21.11";
                if (!data["javaMajor"].empty()) result.javaMajor = std::stoi(data["javaMajor"]);
                break;
            }
        }
    }
    return result;
}

std::vector<MinecraftInstance> enumerateMinecraftProfiles(const fs::path& launcherGameRoot,
                                                        const fs::path& explicitGameDirectory) {
    std::vector<MinecraftInstance> result;
    auto root = canonicalDirectory(launcherGameRoot);
    auto game = explicitGameDirectory.empty() ? root : canonicalDirectory(explicitGameDirectory);
    if (root.empty() || game.empty()) return result;
    std::map<std::string, Metadata> catalog;
    for (const auto& path : childDirectories(root / L"versions")) {
        auto profileJson = path / (path.filename().wstring() + L".json");
        auto metadata = metadataStrings(readMetadata(profileJson));
        auto id = metadata["id"];
        if (!safeProfileId(id) || fromUtf8(id) != path.filename().wstring()) {
            // A corrupt parent is different from an absent vanilla release
            // that the launcher can fetch on demand.
            if (GetFileAttributesW(winpath::io(profileJson).c_str()) != INVALID_FILE_ATTRIBUTES)
                catalog.try_emplace(toUtf8(path.filename().wstring()));
            continue;
        }
        catalog.emplace(id, std::move(metadata));
    }
    for (auto& [id, fields] : catalog) {
        if (fields["inheritsFrom"].empty() && fields["fabricLoader"].empty()) continue;
        MinecraftInstance instance;
        instance.directory = game;
        instance.launcherGameRoot = root;
        instance.versionsDirectory = root / L"versions";
        instance.versionId = id;
        instance.label = fromUtf8(id);
        instance.profileJson = instance.versionsDirectory / instance.label / (instance.label + L".json");
        if (!resolveFabric(catalog, instance)) continue;
        instance.source = L"Fabric — точний профіль";
        instance.hasFabric = true;
        instance.recognized = true;
        instance.explicitGameDirectory = !explicitGameDirectory.empty();
        result.push_back(std::move(instance));
    }
    std::stable_sort(result.begin(), result.end(), [](const auto& a, const auto& b) {
        if ((a.minecraftVersion == "1.21.11") != (b.minecraftVersion == "1.21.11")) return a.minecraftVersion == "1.21.11";
        bool newer = fabricVersionAtLeast(a.fabricVersion, b.fabricVersion);
        bool older = fabricVersionAtLeast(b.fabricVersion, a.fabricVersion);
        if (newer != older) return newer;
        return a.versionId < b.versionId;
    });
    return result;
}

std::vector<MinecraftInstance> findMinecraftInstances() {
    auto result = findMinecraftInstances(systemDiscoveryRoots());
    auto append = [&](const fs::path& path, const wchar_t* source, LauncherFamily family = LauncherFamily::Unknown) {
        if (path.empty()) return;
        auto instance = inspectMinecraftInstance(path);
        if (!instance.recognized || std::any_of(result.begin(), result.end(), [&](const auto& x) { return lower(x.directory.wstring()) == lower(instance.directory.wstring()); })) return;
        instance.source = source;
        if (instance.family == LauncherFamily::Unknown) instance.family = family;
        result.push_back(std::move(instance));
    };
    for (auto variable : {L"DASH_MINECRAFT_HOME", L"MINECRAFT_HOME"}) append(environment(variable), L"Каталог користувача з environment");
    for (const auto& launcher : findMinecraftLaunchers()) {
        if (lower(launcher.filename().wstring()) == L"ll.exe") {
            append(launcher.parent_path() / L"game", L"Legacy — встановлений пакет", LauncherFamily::Legacy);
            append(launcher.parent_path(), L"Legacy — корінь установленого пакета", LauncherFamily::Legacy);
        } else if (lower(launcher.filename().wstring()) == L"tlauncher.exe") {
            append(launcher.parent_path(), L"TLauncher", LauncherFamily::TLauncher);
        }
    }
    return result;
}

std::vector<MinecraftInstance> findMinecraftInstances(const DiscoveryRoots& locations) {
    std::vector<MinecraftInstance> result;
    const auto& roaming = locations.roaming;
    const auto& local = locations.local;
    const auto& profile = locations.profile;
    struct Root { fs::path path; std::wstring source; LauncherFamily family; };
    std::vector<Root> roots{
        {roaming / L".minecraft", L"Minecraft / TLauncher", LauncherFamily::Shared},
        {roaming / L".tlauncher/legacy/Minecraft/game", L"Legacy Launcher", LauncherFamily::Legacy},
        {roaming / L".tlauncher/legacy/Minecraft", L"Legacy Launcher — root", LauncherFamily::Legacy},
        {roaming / L".tlauncher/legacy_beta/Minecraft/game", L"Legacy Launcher Beta", LauncherFamily::Legacy},
        {profile / L".minecraft", L"Minecraft", LauncherFamily::Shared},
        {roaming / L"LegacyLauncher/game", L"Legacy Launcher", LauncherFamily::Legacy},
        {local / L"Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/game", L"Minecraft Launcher", LauncherFamily::Minecraft}
    };
    for (const auto& [path, source, family] : roots) {
        if (!path.is_absolute()) continue; // Missing KnownFolder must not turn into a cwd-relative scan.
        auto instance = inspectMinecraftInstance(path);
        if (!instance.recognized) continue;
        if (std::any_of(result.begin(), result.end(), [&](const auto& x) { return lower(x.directory.wstring()) == lower(instance.directory.wstring()); })) continue;
        instance.source = source;
        instance.family = family;
        result.push_back(std::move(instance));
    }
    std::vector<Root> instanceRoots{
        {roaming / L".minecraft/instances", L"Minecraft / TLauncher", LauncherFamily::Shared},
        {roaming / L"TLauncher/instances", L"TLauncher", LauncherFamily::TLauncher},
        {roaming / L"LegacyLauncher/instances", L"Legacy Launcher", LauncherFamily::Legacy},
        {roaming / L".tlauncher/legacy/Minecraft/game/instances", L"Legacy Launcher", LauncherFamily::Legacy},
        {roaming / L".tlauncher/legacy/Minecraft/game/home", L"Legacy Launcher", LauncherFamily::Legacy}
    };
    for (const auto& [root, source, family] : instanceRoots) {
        if (!root.is_absolute()) continue;
        for (const auto& child : childDirectories(root, 32)) {
            auto instance = inspectMinecraftInstance(child / L".minecraft");
            if (!instance.recognized) instance = inspectMinecraftInstance(child);
            instance.source = source;
            instance.family = family;
            if (instance.recognized && std::none_of(result.begin(), result.end(), [&](const auto& x) { return lower(x.directory.wstring()) == lower(instance.directory.wstring()); })) result.push_back(std::move(instance));
        }
    }
    std::stable_sort(result.begin(), result.end(), [](const auto& a, const auto& b) {
        return a.hasFabric && a.minecraftVersion == "1.21.11" && !(b.hasFabric && b.minecraftVersion == "1.21.11");
    });
    return result;
}

std::vector<MinecraftProcess> findRunningMinecraft() {
    std::vector<MinecraftProcess> result;
    EnumWindows(collectMinecraftWindow, reinterpret_cast<LPARAM>(&result));
    return result;
}

std::vector<JavaRuntime> findJavaRuntimes(const MinecraftInstance& instance, int minimumMajor, int maximumMajor,
                                       const std::function<bool()>& cancelled, const fs::path& preferred) {
    minimumMajor = std::max(minimumMajor, instance.javaMajor);
    std::vector<fs::path> files;
    addJava(files, preferred);
    const auto preferredExecutable = files.empty() ? fs::path{} : files.front();
    auto configured = environment(L"JAVA_HOME");
    if (!configured.empty()) addJava(files, fs::path(configured));
    auto path = environment(L"PATH");
    std::wstringstream parts(path);
    std::wstring part;
    while (std::getline(parts, part, L';')) {
        if (!part.empty() && part.front() == L'"' && part.back() == L'"') part = part.substr(1, part.size() - 2);
        if (!part.empty() && fs::path(part).is_absolute()) addJava(files, fs::path(part) / L"java.exe");
    }
    auto locations = systemDiscoveryRoots();
    for (const auto& base : {locations.programFiles, locations.programFilesX86}) {
        if (base.empty()) continue;
        for (const auto& vendor : {L"Java", L"Eclipse Adoptium", L"Microsoft", L"Amazon Corretto", L"BellSoft", L"Zulu", L"Semeru"})
            addNestedJava(files, base / vendor, 1);
    }
    if (!instance.directory.empty()) addNestedJava(files, instance.directory / L"runtime", 3);
    if (!instance.launcherGameRoot.empty() && instance.launcherGameRoot != instance.directory) addNestedJava(files, instance.launcherGameRoot / L"runtime", 3);
    if (!locations.roaming.empty()) {
        addNestedJava(files, locations.roaming / L".minecraft/runtime", 3);
        addNestedJava(files, locations.roaming / L".tlauncher/legacy/Minecraft/jre", 3);
        addNestedJava(files, locations.roaming / L".tlauncher/legacy_beta/Minecraft/jre", 3);
        addNestedJava(files, locations.roaming / L".tlauncher/jvms", 3);
    }
    if (!locations.local.empty()) {
        addNestedJava(files, locations.local / L"Programs/Eclipse Adoptium", 2);
        addNestedJava(files, locations.local / L"Programs/Microsoft", 2);
        addNestedJava(files, locations.local / L"Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/runtime", 3);
    }
    registryJava(files);
    std::vector<JavaRuntime> result;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(30);
    for (const auto& file : files) {
        auto stop = [&] { return (cancelled && cancelled()) || std::chrono::steady_clock::now() >= deadline; };
        if (stop()) break;
        auto runtime = inspectJavaRuntime(file, minimumMajor, maximumMajor, stop);
        if (runtime.major) result.push_back(std::move(runtime));
    }
    std::stable_sort(result.begin(), result.end(), [&](const auto& a, const auto& b) {
        if (a.compatible != b.compatible) return a.compatible;
        if (!preferredExecutable.empty()) {
            bool first = lower(a.executable.wstring()) == lower(preferredExecutable.wstring());
            bool second = lower(b.executable.wstring()) == lower(preferredExecutable.wstring());
            if (first != second) return first;
        }
        return a.major < b.major;
    });
    return result;
}

JavaRuntime inspectJavaRuntime(const fs::path& executable, int minimumMajor, int maximumMajor,
                               const std::function<bool()>& cancelled) {
    JavaRuntime result;
    std::error_code error;
    auto file = executable;
    if (lower(file.filename().wstring()) == L"javaw.exe") file = file.parent_path() / L"java.exe";
    if (lower(file.filename().wstring()) != L"java.exe" || !winpath::is_regular_file(file, error)) return result;
    file = winpath::canonical(file, error);
    if (error || lower(file.filename().wstring()) != L"java.exe") return result;
    auto output = captureJavaVersion(file, cancelled);
    result.executable = file; result.major = javaMajor(output);
    std::istringstream properties(output);
    std::string key, equals, value;
    bool model64 = false, x64 = false;
    for (std::string line; std::getline(properties, line);) {
        std::istringstream field(line);
        if (!(field >> key >> equals >> value) || equals != "=") continue;
        if (key == "sun.arch.data.model") model64 = value == "64";
        if (key == "os.arch") x64 = value == "amd64" || value == "x86_64" || value == "x64";
    }
    result.x64 = model64 && x64;
    result.compatible = javaVersionCompatible(result.major, result.x64, minimumMajor, maximumMajor);
    result.description = L"Java " + std::to_wstring(result.major) + (result.x64 ? L" x64" : L" non-x64 / unknown");
    return result;
}

std::vector<fs::path> findMinecraftLaunchers() {
    auto roaming = knownFolder(FOLDERID_RoamingAppData);
    auto local = knownFolder(FOLDERID_LocalAppData);
    auto programFiles = knownFolder(FOLDERID_ProgramFiles);
    auto programFilesX86 = knownFolder(FOLDERID_ProgramFilesX86);
    std::vector<fs::path> candidates{
        programFilesX86 / L"Minecraft Launcher/MinecraftLauncher.exe",
        programFiles / L"Minecraft Launcher/MinecraftLauncher.exe",
        roaming / L".minecraft/TLauncher.exe",
        roaming / L".tlauncher/TLauncher.exe",
        programFiles / L"TLauncher/TLauncher.exe",
        programFilesX86 / L"TLauncher/TLauncher.exe",
        roaming / L".tlauncher/legacy/Minecraft/LL.exe",
        roaming / L".tlauncher/legacy_beta/Minecraft/LL.exe",
        roaming / L"LegacyLauncher/LL.exe",
        local / L"Programs/Legacy Launcher/LL.exe",
        local / L"Programs/Legacy Launcher/LegacyLauncher.exe",
        local / L"Programs/TLauncher/TLauncher.exe"
    };
    for (auto registryRoot : {HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE}) for (REGSAM view : {KEY_WOW64_64KEY, KEY_WOW64_32KEY}) {
        for (const wchar_t* name : {L"MinecraftLauncher.exe", L"TLauncher.exe", L"LL.exe"}) {
            auto value = registryString(registryRoot, std::wstring(L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\") + name, nullptr, view);
            if (!value.empty()) candidates.emplace_back(value);
        }
    }
    for (const auto& base : {knownFolder(FOLDERID_Programs), knownFolder(FOLDERID_CommonPrograms),
                             knownFolder(FOLDERID_Desktop), knownFolder(FOLDERID_PublicDesktop)}) {
        if (base.empty()) continue;
        for (const wchar_t* name : {L"Minecraft Launcher", L"TLauncher", L"Legacy Launcher"}) {
            auto direct = shortcutTarget(base / (std::wstring(name) + L".lnk"));
            if (!direct.empty()) candidates.push_back(direct);
            auto grouped = shortcutTarget(base / name / (std::wstring(name) + L".lnk"));
            if (!grouped.empty()) candidates.push_back(grouped);
        }
    }
    std::vector<fs::path> verified;
    for (const auto& path : candidates) {
        std::error_code error;
        if (!path.is_absolute() || !winpath::is_regular_file(path, error) || isKnownLauncherInstaller(path)) continue;
        auto canonical = winpath::canonical(path, error);
        if (!error && std::none_of(verified.begin(), verified.end(), [&](const auto& old) { return lower(old.wstring()) == lower(canonical.wstring()); })) verified.push_back(canonical);
    }
    return verified;
}

namespace {
struct LegacyPackage {
    fs::path bootstrap, target, libraries;
};

std::optional<LegacyPackage> installedLegacy(const fs::path& launcher) {
    if (!launcher.is_absolute() || lower(launcher.filename().wstring()) != L"ll.exe") return std::nullopt;
    std::error_code error;
    if (!winpath::is_regular_file(launcher, error) || isKnownLauncherInstaller(launcher)) return std::nullopt;
    const auto root = launcher.parent_path() / L"launcher";
    LegacyPackage package{root / L"bootstrap.jar", root / L"launcher.jar", root / L"libraries"};
    if (!winpath::is_regular_file(package.target, error)) package.target = root / L"bin/legacy.jar";
    if (!winpath::is_regular_file(package.bootstrap, error) || !winpath::is_regular_file(package.target, error)
        || !winpath::is_directory(package.libraries, error)) return std::nullopt;
    return package;
}

bool samePath(const fs::path& a, const fs::path& b) {
    return CompareStringOrdinal(a.c_str(), -1, b.c_str(), -1, TRUE) == CSTR_EQUAL;
}
} // namespace

bool supportsCurrentRuntime(const MinecraftInstance& instance) {
    // Discovery uses this release's supported range. The signed manifest is
    // authoritative and is checked again immediately before installation.
    return instance.recognized && instance.hasFabric && safeProfileId(instance.versionId)
        && instance.minecraftVersion == "1.21.11" && fabricVersionAtLeast(instance.fabricVersion, "0.19.5")
        && instance.javaMajor <= 25;
}

bool canAutoLaunch(const fs::path& launcher, const MinecraftInstance& instance) {
    if (!supportsCurrentRuntime(instance) || !instance.explicitGameDirectory ||
        instance.family == LauncherFamily::TLauncher || instance.family == LauncherFamily::Minecraft) return false;
    auto package = installedLegacy(launcher);
    if (!package) return false;
    const auto root = canonicalDirectory(instance.launcherGameRoot);
    const auto game = canonicalDirectory(instance.directory);
    // --directory is the launcher metadata root. Never redirect a separately
    // configured mods folder back into it just to force automatic dispatch.
    return !root.empty() && !game.empty() && samePath(root, game)
        && !javaArgumentPath(game).empty() && !javaArgumentPath(package->bootstrap).empty()
        && !javaArgumentPath(package->target).empty() && !javaArgumentPath(package->libraries).empty()
        && javaArgumentExact(fromUtf8(instance.versionId));
}

std::vector<LaunchProfile> findLaunchProfiles(const std::vector<MinecraftInstance>& roots,
                                              const std::vector<fs::path>& launchers) {
    std::vector<LaunchProfile> result;
    for (const auto& found : roots) {
        const auto root = found.launcherGameRoot.empty() ? found.directory : found.launcherGameRoot;
        auto profiles = enumerateMinecraftProfiles(root, found.directory);
        if (profiles.empty()) {
            // Keep unconfigured directories visible, never promote stale metadata.
            auto missing = found;
            missing.hasFabric = false;
            missing.versionId.clear();
            missing.fabricVersion.clear();
            profiles.push_back(std::move(missing));
        }
        for (auto& instance : profiles) {
            instance.source = found.source;
            if (instance.family == LauncherFamily::Unknown) instance.family = found.family;
            LaunchProfile selected{std::move(instance), {}, false};
            const auto family = selected.instance.family;
            int best = 0;
            for (const auto& exe : launchers) {
                const auto name = lower(exe.filename().wstring());
                bool legacy = family == LauncherFamily::Legacy && name == L"ll.exe";
                bool tl = (family == LauncherFamily::TLauncher || family == LauncherFamily::Shared) && name == L"tlauncher.exe";
                bool minecraft = (family == LauncherFamily::Minecraft || family == LauncherFamily::Shared) && name == L"minecraftlauncher.exe";
                if (!legacy && !tl && !minecraft) continue;
                std::error_code error;
                if (!exe.is_absolute() || !winpath::is_regular_file(exe, error) || isKnownLauncherInstaller(exe)) continue;
                const bool automatic = legacy && canAutoLaunch(exe, selected.instance);
                const bool local = samePath(exe.parent_path(), root) || (legacy && samePath(exe.parent_path() / L"game", root));
                const int score = (automatic ? 8 : 0) + (local ? 4 : 0) + (tl ? 2 : 1);
                if (score <= best) continue;
                best = score;
                selected.launcherPath = exe;
                selected.automatic = automatic;
            }
            if (std::none_of(result.begin(), result.end(), [&](const auto& p) {
                return samePath(selected.instance.directory, p.instance.directory)
                    && samePath(selected.instance.launcherGameRoot, p.instance.launcherGameRoot)
                    && samePath(selected.launcherPath, p.launcherPath)
                    && selected.instance.versionId == p.instance.versionId;
            })) result.push_back(std::move(selected));
        }
    }
    std::stable_sort(result.begin(), result.end(), [](const auto& a, const auto& b) {
        if (a.automatic != b.automatic) return a.automatic;
        if (supportsCurrentRuntime(a.instance) != supportsCurrentRuntime(b.instance))
            return supportsCurrentRuntime(a.instance);
        return !a.launcherPath.empty() && b.launcherPath.empty();
    });
    return result;
}

std::vector<LaunchProfile> findLaunchProfiles() {
    return findLaunchProfiles(findMinecraftInstances(), findMinecraftLaunchers());
}

bool fabricVersionAtLeast(const std::string& actual, const std::string& minimum) {
    auto parse = [](const std::string& version) -> std::optional<std::array<unsigned, 3>> {
        if (version.empty() || version.size() > 32) return std::nullopt;
        std::array<unsigned, 3> parts{};
        std::size_t position = 0;
        for (std::size_t i = 0; i < parts.size(); ++i) {
            std::size_t begin = position;
            while (position < version.size() && version[position] >= '0' && version[position] <= '9') {
                parts[i] = parts[i] * 10 + static_cast<unsigned>(version[position++] - '0');
                if (parts[i] > 100000) return std::nullopt;
            }
            if (position == begin) return std::nullopt;
            if (i + 1 < parts.size() && (position >= version.size() || version[position++] != '.')) return std::nullopt;
        }
        if (position != version.size()) return std::nullopt;
        return parts;
    };
    auto installed = parse(actual), required = parse(minimum);
    return installed && required && *installed >= *required;
}

bool openMinecraftLauncher(const fs::path& launcher, std::wstring& error) {
    std::error_code ec;
    if (launcher.empty() || !winpath::is_regular_file(launcher, ec) || lower(launcher.extension().wstring()) != L".exe"
        || isKnownLauncherInstaller(launcher)) {
        error = L"Виберіть EXE вашого Minecraft-лаунчера в налаштуваннях.";
        return false;
    }
    auto working = processDirectory(winpath::absolute(launcher).parent_path());
    if (working.empty()) working = knownFolder(FOLDERID_System);
    SHELLEXECUTEINFOW info{};
    info.cbSize = sizeof(info);
    info.fMask = SEE_MASK_FLAG_NO_UI;
    info.lpVerb = L"open";
    const auto executable = winpath::io(launcher);
    info.lpFile = executable.c_str();
    info.lpDirectory = working.c_str();
    info.nShow = SW_SHOWNORMAL;
    if (!ShellExecuteExW(&info)) {
        error = L"Не вдалося відкрити лаунчер. Код Windows " + std::to_wstring(GetLastError()) + L".";
        return false;
    }
    return true;
}

bool isKnownLauncherInstaller(const fs::path& executable) {
    const auto name = lower(executable.filename().wstring());
    auto installerText = [](const std::wstring& text) {
        const auto value = lower(text);
        return value.find(L"setup") != std::wstring::npos || value.find(L"installer") != std::wstring::npos
            || value.find(L"installation wizard") != std::wstring::npos || value.find(L"install wizard") != std::wstring::npos;
    };
    // The public LegacyLauncher.exe download is Setup; the installed package entry point is LL.exe.
    if (name == L"legacylauncher.exe" || name.find(L"setup") != std::wstring::npos
        || name.find(L"installer") != std::wstring::npos || name.find(L"uninstall") != std::wstring::npos) return true;

    struct VersionLibrary {
        HMODULE handle = LoadLibraryExW(L"version.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        ~VersionLibrary() { if (handle) FreeLibrary(handle); }
    } library;
    if (!library.handle) return false;
    using SizeFunction = DWORD(WINAPI*)(LPCWSTR, LPDWORD);
    using InfoFunction = BOOL(WINAPI*)(LPCWSTR, DWORD, DWORD, LPVOID);
    using QueryFunction = BOOL(WINAPI*)(LPCVOID, LPCWSTR, LPVOID*, PUINT);
    auto sizeFunction = reinterpret_cast<SizeFunction>(GetProcAddress(library.handle, "GetFileVersionInfoSizeW"));
    auto infoFunction = reinterpret_cast<InfoFunction>(GetProcAddress(library.handle, "GetFileVersionInfoW"));
    auto queryFunction = reinterpret_cast<QueryFunction>(GetProcAddress(library.handle, "VerQueryValueW"));
    if (!sizeFunction || !infoFunction || !queryFunction) return false;
    DWORD unused = 0;
    DWORD size = sizeFunction(winpath::io(executable).c_str(), &unused);
    if (!size || size > 2 * 1024 * 1024) return false;
    std::vector<unsigned char> data(size);
    if (!infoFunction(winpath::io(executable).c_str(), 0, size, data.data())) return false;
    struct Translation { WORD language; WORD codepage; };
    std::vector<Translation> translations;
    void* raw = nullptr;
    UINT length = 0;
    if (queryFunction(data.data(), L"\\VarFileInfo\\Translation", &raw, &length) && raw && length >= sizeof(Translation)) {
        auto entries = static_cast<const Translation*>(raw);
        for (std::size_t i = 0; i < std::min<std::size_t>(length / sizeof(Translation), 16); ++i) translations.push_back(entries[i]);
    }
    translations.push_back({0x0409, 0x04b0});
    translations.push_back({0x0409, 0x04e4});
    for (const auto& translation : translations) {
        wchar_t table[9]{};
        swprintf(table, 9, L"%04x%04x", translation.language, translation.codepage);
        for (const wchar_t* field : {L"FileDescription", L"ProductName"}) {
            auto key = std::wstring(L"\\StringFileInfo\\") + table + L"\\" + field;
            raw = nullptr;
            length = 0;
            if (queryFunction(data.data(), key.c_str(), &raw, &length) && raw && length && length <= 4096) {
                const auto text = static_cast<const wchar_t*>(raw);
                const auto count = text[length - 1] == L'\0' ? length - 1 : length;
                if (installerText(std::wstring(text, count))) return true;
            }
        }
    }
    return false;
}

std::wstring quoteWindowsArgument(const std::wstring& argument) {
    // CommandLineToArgvW / Microsoft CRT quoting, including trailing backslashes.
    if (!argument.empty() && argument.find_first_of(L" \t\n\v\"") == std::wstring::npos) return argument;
    std::wstring quoted(1, L'"');
    std::size_t backslashes = 0;
    for (wchar_t ch : argument) {
        if (ch == L'\\') { ++backslashes; continue; }
        if (ch == L'"') quoted.append(backslashes * 2 + 1, L'\\');
        else quoted.append(backslashes, L'\\');
        quoted.push_back(ch);
        backslashes = 0;
    }
    quoted.append(backslashes * 2, L'\\');
    quoted.push_back(L'"');
    return quoted;
}

std::string escapeJavaPropertyValue(const std::wstring& value) {
    // Java Properties uses backslash escapes and UTF-16 \uXXXX sequences independently of file encoding.
    constexpr char hex[] = "0123456789abcdef";
    std::string result;
    for (wchar_t ch : value) {
        switch (ch) {
        case L'\\': result += "\\\\"; break;
        case L'\t': result += "\\t"; break;
        case L'\r': result += "\\r"; break;
        case L'\n': result += "\\n"; break;
        case L'\f': result += "\\f"; break;
        case L' ': case L'=': case L':': case L'#': case L'!':
            result.push_back('\\'); result.push_back(static_cast<char>(ch)); break;
        default:
            if (ch < 0x20 || ch > 0x7e) {
                auto code = static_cast<unsigned short>(ch);
                result += "\\u";
                result.push_back(hex[(code >> 12) & 15]); result.push_back(hex[(code >> 8) & 15]);
                result.push_back(hex[(code >> 4) & 15]); result.push_back(hex[code & 15]);
            } else result.push_back(static_cast<char>(ch));
        }
    }
    return result;
}

LaunchResult launchFabricInstance(const LaunchRequest& request) {
    LaunchResult result;
    try {
        std::error_code error;
        auto launcher = winpath::canonical(request.launcherPath, error);
        if (error || !winpath::is_regular_file(launcher, error)) {
            result.message = L"Виберіть встановлений Minecraft-лаунчер, а не інсталятор.";
            return result;
        }
        if (lower(launcher.extension().wstring()) != L".exe" || isKnownLauncherInstaller(launcher)) {
            result.message = L"Вибраний файл є інсталятором або не є встановленим EXE лаунчера. Його не буде запущено. Виберіть встановлений LL.exe.";
            return result; // No manual fallback may execute Setup.
        }
        auto package = installedLegacy(launcher);
        if (!package) {
            result.manualRequired = true;
            result.message = L"Автоматичний запуск цього лаунчера не підтримується. Потрібен встановлений Legacy Launcher (LL.exe з launcher/bootstrap.jar), не Setup. Інші лаунчери можна відкрити вручну.";
            return result;
        }
        const auto& [bootstrap, target, libraries] = *package;
        auto root = canonicalDirectory(request.instance.launcherGameRoot);
        auto game = canonicalDirectory(request.instance.directory);
        if (!request.instance.explicitGameDirectory || root.empty() || game.empty() || lower(root.wstring()) != lower(game.wstring())) {
            result.manualRequired = true;
            result.message = L"Потрібна явна директорія гри. Режими підпапок Legacy не можна вгадувати: автоматичний запуск використовує власний профіль без поділу на підпапки.";
            return result;
        }
        auto profiles = enumerateMinecraftProfiles(root, game);
        auto profile = std::find_if(profiles.begin(), profiles.end(), [&](const auto& value) { return value.versionId == request.instance.versionId; });
        if (profile == profiles.end() || !supportsCurrentRuntime(*profile)
            || profile->fabricVersion != request.instance.fabricVersion
            || profile->minecraftVersion != request.instance.minecraftVersion) {
            result.message = L"Точний сумісний профіль Fabric 1.21.11 / Loader 0.19.5+ відсутній або змінений. Підготуйте його перед запуском.";
            return result;
        }
        auto java = winpath::canonical(request.java.executable, error);
        if (error || !winpath::is_regular_file(java, error) || lower(java.filename().wstring()) != L"java.exe") {
            result.message = L"Сумісний Java x64 runtime не вибрано.";
            return result;
        }
        const int minimumJava = std::max(profile->javaMajor, request.javaMinimum);
        if (minimumJava <= 0) {
            result.message = L"Вимоги Java невідомі: потрібні javaVersion у метаданих Minecraft або підписані вимоги Runtime.";
            return result;
        }
        auto checkedJava = inspectJavaRuntime(java, minimumJava, request.javaMaximum);
        if (!checkedJava.compatible) {
            result.message = L"Вибрана Java не пройшла перевірку x64 та вимог Minecraft/Runtime (мінімум Java " + std::to_wstring(minimumJava) + L").";
            return result;
        }
        const auto machine = inspectSystemEnvironment();
        if (!machine.supportedWindows || !machine.nativeX64 || !machine.processX64) {
            result.message = L"DashClient Loader потребує Windows 10/11 x64 і native x64 середовище."; return result;
        }
        const auto budget = memoryBudget(machine.totalMemoryBytes, machine.availableMemoryBytes);
        const auto heapMiB = request.memoryMiB ? request.memoryMiB : budget.recommendedMiB;
        if (!budget.sufficient || heapMiB < 512 || heapMiB > budget.maximumMiB) {
            result.message = L"Недостатньо вільної RAM для вибраного heap Java. Закрийте зайві програми або зменште RAM у Loader."; return result;
        }
        if (!findRunningMinecraft().empty()) {
            result.message = L"Minecraft уже запущено. Закрийте гру перед запуском точного профілю.";
            return result;
        }
        auto manualEncoding = [&] {
            result.manualRequired = true;
            result.message = L"Java не може точно передати шлях або профіль у кодовій сторінці Windows. Запустіть вибраний Fabric-профіль вручну.";
            return result;
        };
        const auto gameArg = javaArgumentPath(root);
        const auto javaArg = javaArgumentPath(java);
        const auto jarArg = javaArgumentPath(bootstrap);
        const auto targetArg = javaArgumentPath(target);
        const auto librariesArg = javaArgumentPath(libraries);
        const auto versionArg = fromUtf8(profile->versionId);
        if (gameArg.empty() || javaArg.empty() || jarArg.empty() || targetArg.empty() || librariesArg.empty()
            || !javaArgumentExact(versionArg)) return manualEncoding();
        auto ownDirectory = root / (request.visuals ? L".dash-visuals/.dash-loader" : L".dash-loader");
        fs::create_directory(winpath::io(ownDirectory), error);
        if (error) { result.message = L"Не вдалося створити службову директорію DashClient."; return result; }
        DWORD attributes = GetFileAttributesW(winpath::io(ownDirectory).c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT)) {
            result.message = L"Службова директорія DashClient не може бути посиланням.";
            return result;
        }
        auto settings = request.settingsPath.empty()
            ? ownDirectory / (L"legacy-launch-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64()) + L".properties")
            : winpath::normal(request.settingsPath);
        auto parent = canonicalDirectory(settings.parent_path());
        if (!settings.is_absolute() || parent.empty() || lower(parent.wstring()) != lower(canonicalDirectory(ownDirectory).wstring())
            || !settings.filename().wstring().starts_with(L"legacy-launch-") || settings.extension() != L".properties") {
            result.message = L"Файл конфігурації запуску має бути новим legacy-launch-*.properties усередині .dash-loader.";
            return result;
        }
        Handle file(CreateFileW(winpath::io(settings).c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr));
        if (file.get() == INVALID_HANDLE_VALUE) {
            result.message = L"Конфігурацію запуску не створено: файл уже існує або недоступний. Наявні налаштування не перезаписано.";
            return result;
        }
        const std::string preferences = "# DashClient managed launch settings v1\r\nsettings.version=3\r\n"
            "minecraft.gamedir.separate=none\r\ngui.logger.fullcommand=false\r\n"
            "minecraft.versions.sub.remote=false\r\nminecraft.versions.only-installed=true\r\n"
            "minecraft.versions.old_beta=false\r\nminecraft.versions.old_alpha=false\r\nminecraft.versions.launcher=false\r\n"
            "gui.alerton.release=false\r\ngui.alerton.snapshot=false\r\ngui.alerton.modified=false\r\n"
            "minecraft.jre.type=custom\r\nminecraft.jre.custom.path=" + escapeJavaPropertyValue(java.wstring())
            + "\r\nminecraft.xmx=" + std::to_string(heapMiB) + "\r\n";
        DWORD written = 0;
        if (!WriteFile(file.get(), preferences.data(), static_cast<DWORD>(preferences.size()), &written, nullptr)
            || written != preferences.size() || !FlushFileBuffers(file.get())) {
            result.message = L"Не вдалося записати конфігурацію запуску.";
            return result;
        }
        CloseHandle(file.release());
        result.settingsPath = settings;
        auto bootstrapName = L"bootstrap-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64());
        auto bootstrapDirectory = ownDirectory / bootstrapName;
        // Keep --directory, --settings and the launch receipt in the selected instance.
        // Only the isolated bootstrap working directory can move to a shorter location.
        if (bootstrapDirectory.native().size() >= MAX_PATH - 1) {
            auto parent = request.bootstrapFallback.empty() ? localDataRoot() / L"temp" : request.bootstrapFallback;
            auto shortParent = processDirectory(canonicalDirectory(parent), bootstrapName.size() + 1);
            if (shortParent.empty())
                shortParent = processDirectory(canonicalDirectory(fs::temp_directory_path()), bootstrapName.size() + 1);
            if (!shortParent.is_absolute()) {
                result.message = L"Windows не підтримує таку довгу робочу папку. Виберіть коротшу тимчасову директорію.";
                return result;
            }
            bootstrapDirectory = shortParent / bootstrapName;
        }
        if (!fs::create_directory(winpath::io(bootstrapDirectory), error) || error) {
            result.message = L"Не вдалося створити нову ізольовану директорію Bootstrap. Наявні файли не змінено.";
            return result;
        }
        const auto directoryArg = javaArgumentPath(bootstrapDirectory);
        const auto settingsArg = javaArgumentPath(settings);
        if (directoryArg.empty() || settingsArg.empty()) return manualEncoding();
        std::wstring javaArgs = L"-Ddash.rtxFpsCap=840";
        if (!request.fabricSessionId.empty()) {
            if (request.fabricSessionId.size() != 32 || request.fabricSessionId.find_first_not_of("0123456789abcdef") != std::string::npos)
                throw std::runtime_error("Invalid Fabric session identifier");
            // Legacy splits --javaargs on spaces. Keep only relative ASCII
            // names here. Fabric reads the original absolute paths as UTF-8.
            auto folder = (request.visuals ? L".dash-visuals/.dash-loader/fabric-" : L".dash-loader/fabric-") + fromUtf8(request.fabricSessionId);
            if (!winpath::is_regular_file(root / folder / L"mods.txt"))
                throw std::runtime_error("The Fabric session list is unavailable");
            javaArgs += L" -Dfabric.modsFolder=" + folder + L" -Dfabric.addMods=@" + folder + L"/mods.txt";
        }
        // A private bootstrap working folder avoids external tl.args overriding the exact selected profile.
        std::vector<std::wstring> args{
            L"-Dtlauncher.bootstrap.dir=" + directoryArg.wstring(),
            L"-Xmx64M", L"-jar", jarArg.wstring(),
            L"--targetJar", targetArg.wstring(), L"--targetLibFolder", librariesArg.wstring(),
            L"--packageMode", L"windows", L"--",
            L"--directory", gameArg.wstring(), L"--settings", settingsArg.wstring(),
            L"--version", versionArg, L"--java-executable", javaArg.wstring(),
            L"--javaargs", javaArgs, L"--launch"
        };
        std::wstring command = quoteWindowsArgument(javaArg.wstring());
        for (const auto& arg : args) command += L" " + quoteWindowsArgument(arg);
        if (command.size() >= 32767) { result.message = L"Шляхи запуску перевищують ліміт Windows."; return result; }
        result.commandLine = command; // Contains paths/version only; never credentials or session data.
        STARTUPINFOW startup{};
        startup.cb = sizeof(startup);
        PROCESS_INFORMATION process{};
        if (!CreateProcessW(winpath::io(java).c_str(), command.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW,
                            nullptr, bootstrapDirectory.c_str(), &startup, &process)) {
            result.message = L"Не вдалося запустити Legacy Bootstrap. Код Windows " + std::to_wstring(GetLastError()) + L".";
            return result;
        }
        Handle processHandle(process.hProcess), threadHandle(process.hThread);
        result.processId = process.dwProcessId;
        result.bootstrapProcess = std::shared_ptr<void>(processHandle.release(), [](void* handle) { CloseHandle(handle); });
        result.dispatched = true;
        result.message = L"Запитано запуск точного Fabric-профілю. Очікуємо підтвердження DashClient Runtime; якщо Legacy попросить, виберіть свій наявний обліковий запис.";
    } catch (const std::exception& error) {
        result.message = L"Помилка підготовки запуску: " + fromUtf8(error.what());
    }
    return result;
}

void showFolder(const fs::path& directory) {
    std::error_code error;
    if (!winpath::is_directory(directory, error)) return;
    ShellExecuteW(nullptr, L"open", winpath::io(directory).c_str(), nullptr, nullptr, SW_SHOWNORMAL);
}

} // namespace dash
