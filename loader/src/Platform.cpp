#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>

#include "dash/Platform.h"
#include <nlohmann/json.hpp>

#include <algorithm>
#include <array>
#include <chrono>
#include <cctype>
#include <cwctype>
#include <fstream>
#include <map>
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
    return path;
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
    if (!fs::is_directory(path, error) || error) return {};
    fs::path result = fs::weakly_canonical(path, error);
    return error ? fs::path{} : result;
}

std::vector<fs::path> childDirectories(const fs::path& base, std::size_t limit = 128) {
    std::vector<fs::path> result;
    std::error_code error;
    fs::directory_iterator it(base, fs::directory_options::skip_permission_denied, error), end;
    for (; !error && it != end && result.size() < limit; it.increment(error)) {
        DWORD attributes = GetFileAttributesW(it->path().c_str());
        if (attributes != INVALID_FILE_ATTRIBUTES && !(attributes & FILE_ATTRIBUTE_REPARSE_POINT)
                && it->is_directory(error)) result.push_back(it->path());
        error.clear();
    }
    std::sort(result.begin(), result.end());
    return result;
}

std::string readMetadata(const fs::path& path) {
    DWORD attributes = GetFileAttributesW(path.c_str());
    if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT)) return {};
    std::error_code error;
    auto size = fs::file_size(path, error);
    if (error || size > 2 * 1024 * 1024) return {};
    std::ifstream stream(path, std::ios::binary);
    if (!stream) return {};
    std::string result(static_cast<std::size_t>(size), '\0');
    if (!stream.read(result.data(), static_cast<std::streamsize>(size))) return {};
    return result;
}

// Version metadata only. Launcher account and token stores are never opened.
std::map<std::string, std::string> metadataStrings(const std::string& json) {
    std::map<std::string, std::string> result;
    if (json.empty()) return result;
    try {
        auto value = nlohmann::json::parse(json, [](int depth, auto, auto&) {
            if (depth > 32) throw std::runtime_error("Version metadata nesting limit");
            return true;
        });
        if (!value.is_object()) return result;
        for (auto key : {"id", "inheritsFrom", "mainClass"}) {
            if (value.contains(key) && value[key].is_string()) result[key] = value[key].get<std::string>();
        }
        if (value.contains("javaVersion") && value["javaVersion"].is_object()) {
            auto java = value["javaVersion"].find("majorVersion");
            if (java != value["javaVersion"].end() && java->is_number_integer()) {
                int major = java->get<int>();
                if (major > 0 && major < 1000) result["javaMajor"] = std::to_string(major);
            }
        }
    } catch (const std::exception&) {
        result.clear();
    }
    return result;
}

std::string versionFromFabricId(const std::string& id) {
    constexpr std::string_view prefix = "fabric-loader-";
    if (!id.starts_with(prefix)) return {};
    auto end = id.find('-', prefix.size());
    return end == std::string::npos ? std::string{} : id.substr(prefix.size(), end - prefix.size());
}

bool plainVersionToken(const std::string& value) {
    return !value.empty() && value.size() < 80 && value.find("..") == std::string::npos
        && std::all_of(value.begin(), value.end(), [](unsigned char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '.' || c == '-' || c == '_' || c == '+';
        });
}

void scanVersionDirectory(const fs::path& root, MinecraftInstance& instance) {
    for (const auto& path : childDirectories(root / L"versions")) {
        auto json = readMetadata(path / (path.filename().wstring() + L".json"));
        if (json.empty()) continue;
        auto strings = metadataStrings(json);
        auto id = strings["id"];
        auto mainClass = strings["mainClass"];
        bool fabric = mainClass.starts_with("net.fabricmc.loader.") || id.starts_with("fabric-loader-");
        std::string game = strings["inheritsFrom"];
        if (game.empty() && id.starts_with("1.")) game = id;
        if (!fabric || !plainVersionToken(game)) continue;
        auto loaderVersion = versionFromFabricId(id);
        bool preferredGame = game == "1.21.11";
        bool previousPreferred = instance.minecraftVersion == "1.21.11";
        bool newerForSameGame = game == instance.minecraftVersion
            && !loaderVersion.empty()
            && (instance.fabricVersion.empty() || fabricVersionAtLeast(loaderVersion, instance.fabricVersion));
        if (!instance.hasFabric || (preferredGame && !previousPreferred) || newerForSameGame) {
            instance.minecraftVersion = game;
            instance.fabricVersion = loaderVersion;
            instance.hasFabric = true;
            instance.javaMajor = 0;
            if (!strings["javaMajor"].empty()) instance.javaMajor = std::stoi(strings["javaMajor"]);
            else {
                auto inherited = metadataStrings(readMetadata(root / L"versions" / fromUtf8(game) / (fromUtf8(game) + L".json")));
                if (!inherited["javaMajor"].empty()) instance.javaMajor = std::stoi(inherited["javaMajor"]);
            }
        }
    }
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
    if (!CreateProcessW(executable.c_str(), command.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW,
            nullptr, executable.parent_path().c_str(), &startup, &process)) return {};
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
        if (WaitForSingleObject(processHandle.get(), 20) == WAIT_OBJECT_0) break;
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
    std::error_code error;
    fs::path path = candidate;
    if (fs::is_directory(path, error)) path /= L"bin/java.exe";
    if (!fs::is_regular_file(path, error) || error) return;
    path = fs::weakly_canonical(path, error);
    if (!error && std::none_of(result.begin(), result.end(), [&](const auto& prior) { return lower(prior.wstring()) == lower(path.wstring()); })) {
        result.push_back(path);
    }
}

void addNestedJava(std::vector<fs::path>& result, const fs::path& base, int depth) {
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

MinecraftInstance inspectMinecraftInstance(const fs::path& directory) {
    MinecraftInstance result;
    result.directory = canonicalDirectory(directory);
    if (result.directory.empty()) return result;
    result.label = result.directory.filename().wstring();
    result.source = L"Вибрана директорія";
    std::error_code error;
    bool versions = fs::is_directory(result.directory / L"versions", error);
    bool mods = fs::is_directory(result.directory / L"mods", error);
    bool options = fs::is_regular_file(result.directory / L"options.txt", error);
    bool libraries = fs::is_directory(result.directory / L"libraries", error);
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

std::vector<MinecraftInstance> findMinecraftInstances() {
    std::vector<MinecraftInstance> result;
    auto roaming = knownFolder(FOLDERID_RoamingAppData);
    auto local = knownFolder(FOLDERID_LocalAppData);
    auto profile = knownFolder(FOLDERID_Profile);
    std::vector<std::pair<fs::path, std::wstring>> roots{
        {roaming / L".minecraft", L"Minecraft / TLauncher"},
        {roaming / L".tlauncher/legacy/Minecraft", L"Legacy Launcher"},
        {profile / L".minecraft", L"Minecraft"},
        {roaming / L"LegacyLauncher/game", L"Legacy Launcher"},
        {local / L"Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/game", L"Minecraft Launcher"}
    };
    for (const auto& [path, source] : roots) {
        auto instance = inspectMinecraftInstance(path);
        if (!instance.recognized) continue;
        if (std::any_of(result.begin(), result.end(), [&](const auto& x) { return lower(x.directory.wstring()) == lower(instance.directory.wstring()); })) continue;
        instance.source = source;
        result.push_back(std::move(instance));
    }
    std::vector<fs::path> instanceRoots{roaming / L".minecraft/instances", roaming / L"TLauncher/instances", roaming / L"LegacyLauncher/instances"};
    for (const auto& root : instanceRoots) {
        for (const auto& child : childDirectories(root, 32)) {
            auto instance = inspectMinecraftInstance(child / L".minecraft");
            if (!instance.recognized) instance = inspectMinecraftInstance(child);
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
                                       const std::function<bool()>& cancelled) {
    std::vector<fs::path> files;
    auto configured = environment(L"JAVA_HOME");
    if (!configured.empty()) addJava(files, fs::path(configured));
    auto path = environment(L"PATH");
    std::wstringstream parts(path);
    std::wstring part;
    while (std::getline(parts, part, L';')) {
        if (!part.empty() && part.front() == L'"' && part.back() == L'"') part = part.substr(1, part.size() - 2);
        if (!part.empty()) addJava(files, fs::path(part) / L"java.exe");
    }
    auto programFiles = knownFolder(FOLDERID_ProgramFiles);
    for (const auto& vendor : {L"Java", L"Eclipse Adoptium", L"Microsoft", L"Amazon Corretto", L"BellSoft"}) {
        addNestedJava(files, programFiles / vendor, 1);
    }
    if (!instance.directory.empty()) addNestedJava(files, instance.directory / L"runtime", 3);
    auto roaming = knownFolder(FOLDERID_RoamingAppData);
    addNestedJava(files, roaming / L".minecraft/runtime", 3);
    std::vector<JavaRuntime> result;
    for (const auto& file : files) {
        if (cancelled && cancelled()) break;
        auto output = captureJavaVersion(file, cancelled);
        int major = javaMajor(output);
        if (!major) continue;
        bool x64 = output.find("sun.arch.data.model = 64") != std::string::npos;
        bool compatible = x64 && major >= minimumMajor && (maximumMajor <= 0 || major <= maximumMajor);
        result.push_back({file, major, x64, compatible, L"Java " + std::to_wstring(major) + (x64 ? L" x64" : L" x86")});
    }
    std::stable_sort(result.begin(), result.end(), [](const auto& a, const auto& b) {
        if (a.compatible != b.compatible) return a.compatible;
        return a.major < b.major;
    });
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
        roaming / L".tlauncher/legacy/Minecraft/LL.exe",
        local / L"Programs/Legacy Launcher/LegacyLauncher.exe",
        local / L"Programs/TLauncher/TLauncher.exe"
    };
    std::erase_if(candidates, [](const auto& path) { std::error_code error; return !fs::is_regular_file(path, error); });
    return candidates;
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
    if (launcher.empty() || !fs::is_regular_file(launcher, ec) || lower(launcher.extension().wstring()) != L".exe") {
        error = L"Виберіть EXE вашого Minecraft-лаунчера в налаштуваннях.";
        return false;
    }
    SHELLEXECUTEINFOW info{sizeof(info)};
    info.fMask = SEE_MASK_FLAG_NO_UI;
    info.lpVerb = L"open";
    info.lpFile = launcher.c_str();
    auto working = launcher.parent_path().wstring();
    info.lpDirectory = working.c_str();
    info.nShow = SW_SHOWNORMAL;
    if (!ShellExecuteExW(&info)) {
        error = L"Не вдалося відкрити лаунчер. Код Windows " + std::to_wstring(GetLastError()) + L".";
        return false;
    }
    return true;
}

void showFolder(const fs::path& directory) {
    std::error_code error;
    if (!fs::is_directory(directory, error)) return;
    ShellExecuteW(nullptr, L"open", directory.c_str(), nullptr, nullptr, SW_SHOWNORMAL);
}

} // namespace dash
