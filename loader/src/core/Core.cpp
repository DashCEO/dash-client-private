#include "dash/Core.h"
#include "dash/WindowsPath.h"
#include "GraphicsIndex.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <winhttp.h>
#include <bcrypt.h>
#include <wincrypt.h>
#include "RuntimeSecurity.h"
#include <nlohmann/json.hpp>
#include <miniz.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cstring>
#include <cwctype>
#include <cstdio>
#include <fstream>
#include <iomanip>
#include <memory>
#include <optional>
#include <regex>
#include <set>
#include <sstream>

namespace dash {

bool Release::isRecovery() const {
    return edition == Edition::Client && version == "1.0.42" && sequence == 43 && runtime.size == 52372300
        && runtime.sha256 == "59982878600f87d3eaa65207f2f6333350ea95256ae58d0f7df6eac651af10ed";
}

std::string Release::runtimeVersion() const {
    return isRecovery() ? "1.0.39" : version;
}

bool Release::canRecover(const InstalledRuntime& installed) const {
    if (!isRecovery() || !installed.verified) return false;
    return (installed.version == "1.0.40"
            && installed.sha256 == "6773a6ccc198a25eeaee53a2f8cae870e2cde52f6f7766be8157d4cda4a29d02")
        || (installed.version == "1.0.41"
            && installed.sha256 == "d8309d44d0d45b9bf5edaaf279aafe81c34c4e8c91e5850cd2f8e389eaec23eb");
}

namespace {

using Json = nlohmann::json;
constexpr std::uint64_t MetadataLimit = 256 * 1024;
constexpr std::uint64_t ArtifactLimit = 256ULL * 1024 * 1024;
constexpr std::size_t IoChunk = 64 * 1024;
constexpr char Repository[] = "DashCEO/dash-client-private";
constexpr char ReleaseApi[] = "https://api.github.com/repos/DashCEO/dash-client-private/releases/latest";

struct WinHandle {
    HANDLE value = INVALID_HANDLE_VALUE;
    WinHandle() = default;
    explicit WinHandle(HANDLE handle) : value(handle) {}
    ~WinHandle() { if (value != INVALID_HANDLE_VALUE && value != nullptr) CloseHandle(value); }
    WinHandle(const WinHandle&) = delete;
    WinHandle& operator=(const WinHandle&) = delete;
};

struct HttpHandle {
    HINTERNET value = nullptr;
    explicit HttpHandle(HINTERNET handle = nullptr) : value(handle) {}
    ~HttpHandle() { if (value) WinHttpCloseHandle(value); }
    HttpHandle(const HttpHandle&) = delete;
    HttpHandle& operator=(const HttpHandle&) = delete;
};

std::wstring wide(const std::string& value) {
    if (value.empty()) return {};
    int count = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0);
    if (!count) throw CoreError("Invalid UTF-8 text.");
    std::wstring result(count, L'\0');
    if (!MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), count))
        throw CoreError("Cannot convert UTF-8 text.");
    return result;
}

std::string utf8(const std::wstring& value) {
    if (value.empty()) return {};
    int count = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0, nullptr, nullptr);
    if (!count) throw CoreError("Invalid Windows path.");
    std::string result(count, '\0');
    if (!WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), count, nullptr, nullptr))
        throw CoreError("Cannot convert Windows path.");
    return result;
}

[[noreturn]] void winError(const std::string& operation) {
    throw CoreError(operation + " (Windows " + std::to_string(GetLastError()) + ").");
}

void noReparse(const fs::path& path) {
    fs::path absolute = winpath::absolute(path);
    fs::path current = absolute.root_path();
    for (const auto& part : absolute.relative_path()) {
        current /= part;
        DWORD attributes = GetFileAttributesW(winpath::io(current).c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES) {
            DWORD error = GetLastError();
            if (error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND) continue;
            winError("Cannot inspect path");
        }
        if (attributes & FILE_ATTRIBUTE_REPARSE_POINT) throw CoreError("Links and reparse points are not allowed for installation or cleanup.");
    }
}

bool sameComponent(const fs::path& left, const fs::path& right) {
    return _wcsicmp(left.c_str(), right.c_str()) == 0;
}

bool beneath(const fs::path& root, const fs::path& candidate) {
    auto a = winpath::absolute(root);
    auto b = winpath::absolute(candidate);
    auto it = b.begin();
    for (const auto& part : a) {
        if (it == b.end() || !sameComponent(part, *it)) return false;
        ++it;
    }
    return it != b.end();
}

fs::path ownedPath(const fs::path& root, const fs::path& relative) {
    if (relative.empty() || relative.is_absolute() || relative.has_root_name())
        throw CoreError("Invalid owned file path.");
    for (const auto& part : relative) {
        if (part == L".." || part == L"." || part.native().find(L':') != std::wstring::npos)
            throw CoreError("Owned file path escapes its directory.");
    }
    fs::path result = (root / relative).lexically_normal();
    if (!beneath(root, result)) throw CoreError("Owned file path escapes its directory.");
    noReparse(result);
    return result;
}

std::string readBounded(const fs::path& path, std::uint64_t limit) {
    noReparse(path);
    if (!winpath::is_regular_file(path) || winpath::file_size(path) > limit) throw CoreError("Missing or oversized metadata file.");
    std::ifstream stream(winpath::io(path), std::ios::binary);
    if (!stream) throw CoreError("Cannot open metadata file.");
    std::string data(static_cast<std::size_t>(winpath::file_size(path)), '\0');
    stream.read(data.data(), static_cast<std::streamsize>(data.size()));
    if (stream.gcount() != static_cast<std::streamsize>(data.size()) || stream.bad())
        throw CoreError("Cannot read metadata file.");
    return data;
}

Json parseJson(const std::string& data, std::uint64_t limit = MetadataLimit) {
    if (data.empty() || data.size() > limit) throw CoreError("Missing or oversized JSON.");
    std::vector<std::set<std::string>> objects;
    try {
        return Json::parse(data, [&objects](int depth, Json::parse_event_t event, Json& value) {
            if (depth > 32) throw CoreError("JSON nesting limit exceeded.");
            if (event == Json::parse_event_t::object_start) objects.emplace_back();
            if (event == Json::parse_event_t::key && (objects.empty() || !objects.back().insert(value.get<std::string>()).second))
                throw CoreError("JSON contains duplicate keys.");
            if (event == Json::parse_event_t::object_end) objects.pop_back();
            return true;
        });
    } catch (const CoreError&) { throw; }
    catch (const Json::exception&) { throw CoreError("Invalid JSON metadata."); }
}

void fields(const Json& object, std::initializer_list<const char*> allowed) {
    if (!object.is_object()) throw CoreError("Expected a JSON object.");
    for (auto it = object.begin(); it != object.end(); ++it) {
        if (std::none_of(allowed.begin(), allowed.end(), [&](const char* key) { return it.key() == key; }))
            throw CoreError("Unexpected metadata field: " + it.key());
    }
}

std::string textField(const Json& object, const char* name, std::size_t limit = 256) {
    if (!object.contains(name) || !object[name].is_string()) throw CoreError(std::string("Missing text field: ") + name);
    auto value = object[name].get<std::string>();
    if (value.empty() || value.size() > limit || value.find('\0') != std::string::npos)
        throw CoreError(std::string("Invalid text field: ") + name);
    wide(value);
    return value;
}

std::uint64_t integerField(const Json& object, const char* name, std::uint64_t maximum) {
    if (!object.contains(name) || !object[name].is_number_integer()) throw CoreError(std::string("Missing integer field: ") + name);
    if (object[name].is_number_integer() && !object[name].is_number_unsigned() && object[name].get<std::int64_t>() < 0)
        throw CoreError("Negative integer in metadata.");
    auto value = object[name].get<std::uint64_t>();
    if (value > maximum) throw CoreError("Integer metadata exceeds its limit.");
    return value;
}

std::array<unsigned, 3> versionParts(const std::string& version) {
    static const std::regex pattern(R"((0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5}))");
    std::smatch match;
    if (!std::regex_match(version, match, pattern)) throw CoreError("Release version must have X.Y.Z format.");
    return {static_cast<unsigned>(std::stoul(match[1])), static_cast<unsigned>(std::stoul(match[2])), static_cast<unsigned>(std::stoul(match[3]))};
}

bool validHash(const std::string& value) {
    return value.size() == 64 && std::all_of(value.begin(), value.end(), [](char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
    });
}

std::vector<unsigned char> unhex(const std::string& value) {
    if (value.size() % 2) throw CoreError("Invalid hexadecimal key.");
    std::vector<unsigned char> out;
    auto digit = [](char c) -> unsigned {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        throw CoreError("Invalid hexadecimal key.");
    };
    for (std::size_t i = 0; i < value.size(); i += 2) out.push_back(static_cast<unsigned char>(digit(value[i]) * 16 + digit(value[i + 1])));
    return out;
}

std::string hex(const unsigned char* data, std::size_t size) {
    static const char digits[] = "0123456789abcdef";
    std::string result(size * 2, '0');
    for (std::size_t i = 0; i < size; ++i) {
        result[i * 2] = digits[data[i] >> 4];
        result[i * 2 + 1] = digits[data[i] & 15];
    }
    return result;
}

class Hash {
public:
    Hash() {
        if (BCryptOpenAlgorithmProvider(&algorithm_, BCRYPT_SHA256_ALGORITHM, nullptr, 0) < 0)
            throw CoreError("Cannot initialize SHA-256.");
        DWORD size = 0, count = 0;
        if (BCryptGetProperty(algorithm_, BCRYPT_OBJECT_LENGTH, reinterpret_cast<PUCHAR>(&size), sizeof(size), &count, 0) < 0) {
            BCryptCloseAlgorithmProvider(algorithm_, 0);
            throw CoreError("Cannot initialize SHA-256 object.");
        }
        object_.resize(size);
        if (BCryptCreateHash(algorithm_, &hash_, object_.data(), size, nullptr, 0, 0) < 0) {
            BCryptCloseAlgorithmProvider(algorithm_, 0);
            throw CoreError("Cannot create SHA-256 state.");
        }
    }
    ~Hash() { if (hash_) BCryptDestroyHash(hash_); if (algorithm_) BCryptCloseAlgorithmProvider(algorithm_, 0); }
    void add(const void* data, std::size_t bytes) {
        if (BCryptHashData(hash_, static_cast<PUCHAR>(const_cast<void*>(data)), static_cast<ULONG>(bytes), 0) < 0)
            throw CoreError("SHA-256 update failed.");
    }
    std::string finish() {
        std::array<unsigned char, 32> digest{};
        if (BCryptFinishHash(hash_, digest.data(), static_cast<ULONG>(digest.size()), 0) < 0) throw CoreError("SHA-256 failed.");
        return hex(digest.data(), digest.size());
    }
private:
    BCRYPT_ALG_HANDLE algorithm_ = nullptr;
    BCRYPT_HASH_HANDLE hash_ = nullptr;
    std::vector<unsigned char> object_;
};

std::string hashHandle(HANDLE file) {
    LARGE_INTEGER zero{};
    if (!SetFilePointerEx(file, zero, nullptr, FILE_BEGIN)) winError("Cannot seek file");
    Hash hash;
    std::array<unsigned char, IoChunk> chunk{};
    DWORD read = 0;
    do {
        if (!ReadFile(file, chunk.data(), static_cast<DWORD>(chunk.size()), &read, nullptr)) winError("Cannot hash file");
        if (read) hash.add(chunk.data(), read);
    } while (read);
    return hash.finish();
}

std::string randomId() {
    std::array<unsigned char, 16> bytes{};
    if (BCryptGenRandom(nullptr, bytes.data(), static_cast<ULONG>(bytes.size()), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0)
        throw CoreError("Cannot generate an operation ID.");
    return hex(bytes.data(), bytes.size());
}

class Lock {
public:
    explicit Lock(const fs::path& root) {
        std::wstring name = L"Local\\DashClient-" + wide(Core::sha256Bytes(utf8(winpath::absolute(root).native())));
        mutex_ = CreateMutexW(nullptr, FALSE, name.c_str());
        if (!mutex_) winError("Cannot create installation lock");
        DWORD wait = WaitForSingleObject(mutex_, 0);
        if (wait != WAIT_OBJECT_0 && wait != WAIT_ABANDONED) {
            const auto error = GetLastError();
            CloseHandle(mutex_);
            mutex_ = nullptr;
            if (wait == WAIT_TIMEOUT)
                throw InstallationBusy("Інший лоадер працює з інсталяцією. Повторіть дію після завершення.");
            SetLastError(error);
            winError("Cannot acquire installation lock");
        }
    }
    ~Lock() { if (mutex_) { ReleaseMutex(mutex_); CloseHandle(mutex_); } }
private:
    HANDLE mutex_ = nullptr;
};

void writeAtomic(const fs::path& path, const std::string& data, SECURITY_ATTRIBUTES* security = nullptr) {
    noReparse(path);
    winpath::create_directories(path.parent_path());
    fs::path temp = path.parent_path() / (L".dash-state-" + wide(randomId()) + L".tmp");
    WinHandle file(CreateFileW(winpath::io(temp).c_str(), GENERIC_WRITE, 0, security, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr));
    if (file.value == INVALID_HANDLE_VALUE) winError("Cannot create metadata staging file");
    try {
        std::size_t offset = 0;
        while (offset < data.size()) {
            DWORD written = 0;
            DWORD bytes = static_cast<DWORD>(std::min<std::size_t>(IoChunk, data.size() - offset));
            if (!WriteFile(file.value, data.data() + offset, bytes, &written, nullptr) || written != bytes)
                winError("Cannot write metadata");
            offset += written;
        }
        if (!FlushFileBuffers(file.value)) winError("Cannot flush metadata");
        CloseHandle(file.value);
        file.value = INVALID_HANDLE_VALUE;
        noReparse(path);
        if (!MoveFileExW(winpath::io(temp).c_str(), winpath::io(path).c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
            winError("Cannot commit metadata");
    } catch (...) {
        if (file.value != INVALID_HANDLE_VALUE) { CloseHandle(file.value); file.value = INVALID_HANDLE_VALUE; }
        DeleteFileW(winpath::io(temp).c_str());
        throw;
    }
}

Json readOrEmpty(const fs::path& path) {
    if (!winpath::exists(path)) return Json::object();
    return parseJson(readBounded(path, MetadataLimit));
}

void saveInstallation(const fs::path& path, const Json& record) {
    runtime_security::PrivateSecurity security;
    writeAtomic(path, record.dump(2), &security.attributes);
}

std::string pathKey(const fs::path& path) {
    std::wstring normalized = winpath::absolute(path).native();
    std::transform(normalized.begin(), normalized.end(), normalized.begin(), [](wchar_t c) { return static_cast<wchar_t>(towlower(c)); });
    return Core::sha256Bytes(utf8(normalized));
}

void log(const AppPaths& paths, const std::string& event) {
    try {
        noReparse(paths.logs / L"loader.log");
        std::ofstream stream(winpath::io(paths.logs / L"loader.log"), std::ios::app);
        auto seconds = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
        stream << seconds << " " << event << "\n";
    } catch (...) {}
}

bool allowedTemporary(const AppPaths& paths, const fs::path& path, const std::string& category) {
    if (category == "download") return beneath(paths.downloads, path) && path.extension() == L".part";
    bool temporaryExtension = path.extension() == L".part" || path.extension() == L".tmp";
    if (!temporaryExtension) return false;
    if (category == "staging") return beneath(paths.staging, path);
    if (category == "loader-temp") return beneath(paths.root / L"temp", path);
    return false;
}

void verifyHandlePath(HANDLE file, const fs::path& expected) {
    noReparse(expected);
    DWORD count = GetFinalPathNameByHandleW(file, nullptr, 0, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (!count || count > 32768) winError("Cannot resolve opened file identity");
    std::wstring finalPath(count, L'\0');
    DWORD used = GetFinalPathNameByHandleW(file, finalPath.data(), count, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (!used || used >= count) winError("Cannot resolve opened file identity");
    finalPath.resize(used);
    finalPath = winpath::normal(finalPath).native();
    // GetFinalPathNameByHandle expands DOS 8.3 aliases. Expand the expected
    // ownership path too, otherwise e.g. RUNNER~1 in TEMP is a false mismatch.
    // This does not resolve links: the checks before and after still reject
    // every reparse component, and the actual opened handle remains decisive.
    auto absolute = winpath::io(expected);
    DWORD longCount = GetLongPathNameW(absolute.c_str(), nullptr, 0);
    if (!longCount || longCount > 32768) winError("Cannot resolve owned file path");
    std::wstring longExpected(longCount, L'\0');
    DWORD longUsed = GetLongPathNameW(absolute.c_str(), longExpected.data(), longCount);
    if (!longUsed || longUsed >= longCount) winError("Cannot resolve owned file path");
    longExpected.resize(longUsed);
    longExpected = winpath::normal(longExpected).native();
    if (_wcsicmp(finalPath.c_str(), longExpected.c_str()) != 0)
        throw CoreError("Opened file resolves outside its expected ownership path.");
    BY_HANDLE_FILE_INFORMATION identity{};
    if (!GetFileInformationByHandle(file, &identity) || identity.nNumberOfLinks != 1)
        throw CoreError("Linked files cannot be modified by DashClient Loader.");
    noReparse(expected);
}

void ownTemp(const AppPaths& paths, const fs::path& path, const std::string& category, const std::string& id) {
    noReparse(path);
    if (!allowedTemporary(paths, path, category)) throw CoreError("Invalid temporary-file ownership.");
    auto state = readOrEmpty(paths.root / L"temporary-ownership.json");
    if (!state.empty() && (!state.contains("schema") || state["schema"] != 1 || !state.contains("files") || !state["files"].is_object()))
        throw CoreError("Invalid temporary-file registry.");
    if (state.empty()) state = Json{{"schema", 1}, {"files", Json::object()}};
    auto relative = utf8(path.lexically_relative(paths.root).generic_wstring());
    state["files"][relative] = Json{{"id", id}, {"category", category}};
    writeAtomic(paths.root / L"temporary-ownership.json", state.dump(2));
}

void disownTemp(const AppPaths& paths, const fs::path& path) {
    auto state = readOrEmpty(paths.root / L"temporary-ownership.json");
    if (state.empty()) return;
    auto relative = utf8(path.lexically_relative(paths.root).generic_wstring());
    state.at("files").erase(relative);
    writeAtomic(paths.root / L"temporary-ownership.json", state.dump(2));
}

struct Url {
    std::wstring host;
    std::wstring target;
    INTERNET_PORT port = 0;
};

Url parseUrl(const std::string& value) {
    auto input = wide(value);
    URL_COMPONENTS parts{};
    parts.dwStructSize = sizeof(parts);
    parts.dwSchemeLength = static_cast<DWORD>(-1);
    parts.dwHostNameLength = static_cast<DWORD>(-1);
    parts.dwUrlPathLength = static_cast<DWORD>(-1);
    parts.dwExtraInfoLength = static_cast<DWORD>(-1);
    parts.dwUserNameLength = static_cast<DWORD>(-1);
    parts.dwPasswordLength = static_cast<DWORD>(-1);
    if (!WinHttpCrackUrl(input.c_str(), static_cast<DWORD>(input.size()), 0, &parts)
        || parts.nScheme != INTERNET_SCHEME_HTTPS || parts.nPort != INTERNET_DEFAULT_HTTPS_PORT
        || parts.dwUserNameLength || parts.dwPasswordLength) throw CoreError("Only authenticated HTTPS sources on port 443 are accepted.");
    Url url{std::wstring(parts.lpszHostName, parts.dwHostNameLength), std::wstring(parts.lpszUrlPath, parts.dwUrlPathLength), parts.nPort};
    if (parts.dwExtraInfoLength) url.target.append(parts.lpszExtraInfo, parts.dwExtraInfoLength);
    static const std::set<std::wstring> allowed = {L"github.com", L"api.github.com", L"release-assets.githubusercontent.com", L"objects.githubusercontent.com", L"maven.fabricmc.net", L"cdn.modrinth.com"};
    std::wstring lowercase = url.host;
    std::transform(lowercase.begin(), lowercase.end(), lowercase.begin(), towlower);
    if (!allowed.contains(lowercase) || url.target.find(L'#') != std::wstring::npos)
        throw CoreError("Download source is outside the trusted host allowlist.");
    return url;
}

struct Response {
    std::unique_ptr<HttpHandle> session;
    std::unique_ptr<HttpHandle> connection;
    std::unique_ptr<HttpHandle> request;
    DWORD status = 0;
    std::string finalUrl;
};

class HttpTransportError : public CoreError {
public:
    explicit HttpTransportError(DWORD code)
        : CoreError("HTTPS transport failed (Windows " + std::to_string(code) + ")."), code_(code) {}
    DWORD code() const noexcept { return code_; }
private:
    DWORD code_;
};

std::optional<std::wstring> httpHeader(HINTERNET request, DWORD header) {
    DWORD size = 0;
    if (!WinHttpQueryHeaders(request, header, WINHTTP_HEADER_NAME_BY_INDEX, nullptr, &size, WINHTTP_NO_HEADER_INDEX)
        && GetLastError() != ERROR_INSUFFICIENT_BUFFER) return std::nullopt;
    std::wstring value(size / sizeof(wchar_t), L'\0');
    if (!WinHttpQueryHeaders(request, header, WINHTTP_HEADER_NAME_BY_INDEX, value.data(), &size, WINHTTP_NO_HEADER_INDEX)) return std::nullopt;
    value.resize(size / sizeof(wchar_t));
    while (!value.empty() && value.back() == L'\0') value.pop_back();
    return value;
}

Response requestOnce(const std::string& initialUrl, const std::wstring& extraHeaders) {
    std::string currentUrl = initialUrl;
    for (int redirects = 0; redirects < 6; ++redirects) {
        auto url = parseUrl(currentUrl);
        Response out;
        out.session = std::make_unique<HttpHandle>(WinHttpOpen(L"DashClientLoader/1.0", WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
            WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0));
        if (!out.session->value) winError("Cannot initialize HTTPS");
        if (!WinHttpSetTimeouts(out.session->value, 10000, 10000, 15000, 30000)) winError("Cannot configure HTTPS timeouts");
        out.connection = std::make_unique<HttpHandle>(WinHttpConnect(out.session->value, url.host.c_str(), url.port, 0));
        if (!out.connection->value) winError("Cannot connect to update server");
        out.request = std::make_unique<HttpHandle>(WinHttpOpenRequest(out.connection->value, L"GET", url.target.c_str(), nullptr,
            WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES, WINHTTP_FLAG_SECURE));
        if (!out.request->value) winError("Cannot prepare update request");
        DWORD redirectPolicy = WINHTTP_OPTION_REDIRECT_POLICY_NEVER;
        if (!WinHttpSetOption(out.request->value, WINHTTP_OPTION_REDIRECT_POLICY, &redirectPolicy, sizeof(redirectPolicy)))
            winError("Cannot constrain HTTPS redirects");
        // GitHub release metadata is JSON. Use octet-stream only for asset hosts.
        std::wstring headers = _wcsicmp(url.host.c_str(), L"api.github.com") == 0
            ? L"Accept: application/vnd.github+json\r\nX-GitHub-Api-Version: 2022-11-28\r\n"
            : L"Accept: application/octet-stream\r\n";
        headers += extraHeaders;
        if (!WinHttpSendRequest(out.request->value, headers.c_str(), static_cast<DWORD>(headers.size()), WINHTTP_NO_REQUEST_DATA, 0, 0, 0)
            || !WinHttpReceiveResponse(out.request->value, nullptr)) throw HttpTransportError(GetLastError());
        DWORD size = sizeof(out.status);
        if (!WinHttpQueryHeaders(out.request->value, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            WINHTTP_HEADER_NAME_BY_INDEX, &out.status, &size, WINHTTP_NO_HEADER_INDEX)) winError("Cannot read HTTP status");
        if (out.status == 301 || out.status == 302 || out.status == 303 || out.status == 307 || out.status == 308) {
            auto target = httpHeader(out.request->value, WINHTTP_QUERY_LOCATION);
            if (!target || target->empty()) throw CoreError("Invalid update redirect.");
            if (target->front() == L'/') {
                currentUrl = "https://" + utf8(url.host) + utf8(*target);
            } else {
                currentUrl = utf8(*target);
            }
            parseUrl(currentUrl);
            continue;
        }
        out.finalUrl = currentUrl;
        return out;
    }
    throw CoreError("Too many update redirects.");
}

Response request(const std::string& url, const std::wstring& headers = {}) {
    for (int attempt = 0; attempt < 3; ++attempt) {
        try {
            auto response = requestOnce(url, headers);
            if (response.status < 500 || response.status > 599 || attempt == 2) return response;
        } catch (const HttpTransportError& error) {
            bool transient = error.code() == ERROR_WINHTTP_TIMEOUT || error.code() == ERROR_WINHTTP_NAME_NOT_RESOLVED
                || error.code() == ERROR_WINHTTP_CANNOT_CONNECT || error.code() == ERROR_WINHTTP_CONNECTION_ERROR;
            if (!transient || attempt == 2) throw;
        }
        Sleep(static_cast<DWORD>(250 * (attempt + 1)));
    }
    throw CoreError("HTTPS retry limit reached.");
}

std::string getBytes(const std::string& url, std::uint64_t limit) {
    auto response = request(url);
    if (response.status != 200) throw CoreError("Update server returned HTTP " + std::to_string(response.status) + ".");
    std::string result;
    std::array<char, IoChunk> chunk{};
    DWORD count = 0;
    do {
        if (!WinHttpReadData(response.request->value, chunk.data(), static_cast<DWORD>(chunk.size()), &count))
            winError("Cannot receive update metadata");
        if (result.size() + count > limit) throw CoreError("Update metadata exceeds its limit.");
        result.append(chunk.data(), count);
    } while (count);
    return result;
}

bool expired(const std::string& utc) {
    static const std::regex pattern(R"((\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})Z)");
    std::smatch m;
    if (!std::regex_match(utc, m, pattern)) throw CoreError("Manifest expiry must use UTC ISO-8601.");
    SYSTEMTIME time{};
    time.wYear = static_cast<WORD>(std::stoi(m[1]));
    time.wMonth = static_cast<WORD>(std::stoi(m[2]));
    time.wDay = static_cast<WORD>(std::stoi(m[3]));
    time.wHour = static_cast<WORD>(std::stoi(m[4]));
    time.wMinute = static_cast<WORD>(std::stoi(m[5]));
    time.wSecond = static_cast<WORD>(std::stoi(m[6]));
    FILETIME limit{}, now{};
    if (!SystemTimeToFileTime(&time, &limit)) throw CoreError("Invalid manifest expiry date.");
    GetSystemTimeAsFileTime(&now);
    return CompareFileTime(&limit, &now) <= 0;
}

void verifySignature(const std::string& body, const std::string& envelope, const TrustStore& trust) {
    auto sig = parseJson(envelope, 8192);
    fields(sig, {"schema", "keyId", "algorithm", "signature"});
    if (integerField(sig, "schema", 1) != 1 || textField(sig, "algorithm") != "ECDSA-P256-SHA256")
        throw CoreError("Unsupported signature format.");
    auto id = textField(sig, "keyId", 80);
    auto key = std::find_if(trust.begin(), trust.end(), [&](const TrustedKey& candidate) { return candidate.id == id; });
    if (key == trust.end()) throw CoreError("Release is not signed by a trusted DashClient key.");
    auto affine = unhex(key->publicKeyHex);
    if (affine.size() != 64) throw CoreError("Invalid trusted public key.");
    auto encoded = textField(sig, "signature", 128);
    DWORD bytes = 0;
    if (!CryptStringToBinaryA(encoded.c_str(), static_cast<DWORD>(encoded.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_STRICT, nullptr, &bytes, nullptr, nullptr) || bytes != 64)
        throw CoreError("Invalid release signature encoding.");
    std::vector<unsigned char> signature(bytes);
    if (!CryptStringToBinaryA(encoded.c_str(), static_cast<DWORD>(encoded.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_STRICT, signature.data(), &bytes, nullptr, nullptr))
        throw CoreError("Invalid release signature.");
    BCRYPT_ECCKEY_BLOB header{BCRYPT_ECDSA_PUBLIC_P256_MAGIC, 32};
    std::vector<unsigned char> blob(sizeof(header) + affine.size());
    std::memcpy(blob.data(), &header, sizeof(header));
    std::memcpy(blob.data() + sizeof(header), affine.data(), affine.size());
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    BCRYPT_KEY_HANDLE publicKey = nullptr;
    if (BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_ECDSA_P256_ALGORITHM, nullptr, 0) < 0)
        throw CoreError("Cannot initialize release signature verification.");
    NTSTATUS status = BCryptImportKeyPair(algorithm, nullptr, BCRYPT_ECCPUBLIC_BLOB, &publicKey, blob.data(), static_cast<ULONG>(blob.size()), 0);
    if (status >= 0) {
        auto digest = unhex(Core::sha256Bytes(body));
        status = BCryptVerifySignature(publicKey, nullptr, digest.data(), static_cast<ULONG>(digest.size()),
            signature.data(), static_cast<ULONG>(signature.size()), 0);
    }
    if (publicKey) BCryptDestroyKey(publicKey);
    BCryptCloseAlgorithmProvider(algorithm, 0);
    if (status < 0) throw CoreError("Release signature verification failed.");
}

std::string tagPrefix(Edition edition) {
    return edition == Edition::Visuals ? "visuals-v" : "v";
}

std::string assetBase(Edition edition, const std::string& version) {
    return "https://github.com/" + std::string(Repository) + "/releases/download/" + tagPrefix(edition) + version + "/";
}

Artifact parseArtifact(const Json& value, const std::string& version, Edition edition) {
    fields(value, {"role", "file", "url", "sha256", "size", "optional"});
    Artifact artifact;
    artifact.role = textField(value, "role", 24);
    artifact.file = textField(value, "file", 170);
    artifact.url = textField(value, "url", 2048);
    artifact.sha256 = textField(value, "sha256", 64);
    artifact.size = integerField(value, "size", ArtifactLimit);
    if (value.contains("optional")) {
        if (!value["optional"].is_boolean()) throw CoreError("Invalid optional dependency flag.");
        artifact.optional = value["optional"].get<bool>();
    }
    static const std::regex filename(R"([A-Za-z0-9][A-Za-z0-9._+-]{0,160}\.jar)");
    if (!std::regex_match(artifact.file, filename) || !artifact.size || !validHash(artifact.sha256))
        throw CoreError("Invalid artifact identity.");
    std::string stem = artifact.file.substr(0, artifact.file.find('.'));
    std::transform(stem.begin(), stem.end(), stem.begin(), toupper);
    if (stem == "CON" || stem == "NUL" || stem == "PRN" || stem == "AUX"
        || std::regex_match(stem, std::regex(R"((COM|LPT)[1-9])"))) throw CoreError("Invalid artifact filename.");
    parseUrl(artifact.url);
    if (artifact.role == "runtime") {
        auto file = (edition == Edition::Visuals ? "dash-visuals-" : "dash-client-") + version + ".jar";
        auto url = assetBase(edition, version) + file;
        if (artifact.file != file || artifact.url != url || artifact.optional) throw CoreError("Runtime identity does not match its release.");
    } else if (artifact.role != "fabric-api" && artifact.role != "sodium") {
        throw CoreError("Unknown dependency role.");
    }
    return artifact;
}

void rejectForeignRuntime(const fs::path& jar, Edition edition) {
    const auto foreign = edition == Edition::Visuals ? "dash-client" : "dash-visuals";
    try { Core::inspectJar(jar, foreign); }
    catch (const CoreError&) { return; }
    throw CoreError(std::string("Unexpected ") + foreign + " in this product's mod directory. Keep it in its own folder.");
}

std::string roleModId(const std::string& role, const Release& release) {
    if (role == "runtime") return release.edition == Edition::Visuals && release.version != "1.0.46"
        ? "dash-visuals" : "dash-client";
    return role;
}

std::uint64_t pinnedSequence(const AppPaths& paths) {
    auto saved = readOrEmpty(paths.pin());
    if (saved.empty()) return 0;
    fields(saved, {"schema", "sequence", "version", "manifestSha256"});
    if (integerField(saved, "schema", 1) != 1 || !validHash(textField(saved, "manifestSha256", 64)))
        throw CoreError("Invalid trusted update state.");
    versionParts(textField(saved, "version"));
    return integerField(saved, "sequence", UINT64_MAX);
}

fs::path installationRecord(const AppPaths& paths, const fs::path& instance) {
    return paths.root / L"installations" / (wide(pathKey(instance)) + L".json");
}

fs::path canonicalInstance(const fs::path& instance, bool checkMods = true) {
    noReparse(instance);
    if (!winpath::is_directory(instance)) throw CoreError("Selected Minecraft directory does not exist.");
    auto canonical = winpath::canonical(instance);
    if (canonical == canonical.root_path()) throw CoreError("Select a Minecraft instance, not a drive root.");
    if (checkMods) noReparse(canonical / L"mods");
    return canonical;
}

// The public Core API takes Minecraft's actual game directory. The Visuals
// installation is outside Fabric's default scan, including on manual launches.
fs::path productDirectory(const fs::path& selected, Edition edition) {
    auto game = canonicalInstance(selected, edition == Edition::Client);
    if (sameComponent(game.filename(), L".dash-visuals"))
        throw CoreError("Select the Minecraft game directory, not its private Visuals folder.");
    if (edition == Edition::Client) return game;
    auto own = ownedPath(game, L".dash-visuals");
    noReparse(own / L"mods");
    return own;
}

fs::path runtimeRelative(Edition edition) {
    return edition == Edition::Visuals ? L"mods/dash-visuals.jar" : L"mods/dash-client.jar";
}

void atomicCopy(const fs::path& source, const fs::path& destination, const std::string& hash, std::uint64_t bytes,
                bool replace = true, const std::function<void(HANDLE, const fs::path&)>& beforeCommit = {}) {
    noReparse(source);
    noReparse(destination);
    if (!winpath::is_regular_file(source) || winpath::file_size(source) != bytes || Core::sha256File(source) != hash)
        throw CoreError("Source artifact failed its final integrity check.");
    winpath::create_directories(destination.parent_path());
    fs::path temp = destination.parent_path() / (L".dash-install-" + wide(randomId()) + L".part");
    try {
        if (!CopyFileW(winpath::io(source).c_str(), winpath::io(temp).c_str(), TRUE)) winError("Cannot stage installed component");
        WinHandle staged(CreateFileW(winpath::io(temp).c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr));
        if (staged.value == INVALID_HANDLE_VALUE) winError("Cannot lock staged component");
        LARGE_INTEGER length{};
        if (!GetFileSizeEx(staged.value, &length) || static_cast<std::uint64_t>(length.QuadPart) != bytes || hashHandle(staged.value) != hash)
            throw CoreError("Staged component failed integrity verification.");
        if (!FlushFileBuffers(staged.value)) winError("Cannot flush installed component");
        if (beforeCommit) beforeCommit(staged.value, temp);
        CloseHandle(staged.value);
        staged.value = INVALID_HANDLE_VALUE;
        noReparse(destination);
        if (!MoveFileExW(winpath::io(temp).c_str(), winpath::io(destination).c_str(), (replace ? MOVEFILE_REPLACE_EXISTING : 0) | MOVEFILE_WRITE_THROUGH))
            winError("Cannot replace installed component; close Minecraft and try again");
    } catch (...) {
        DeleteFileW(winpath::io(temp).c_str());
        throw;
    }
}

bool availableExclusive(const fs::path& path) {
    WinHandle handle(CreateFileW(winpath::io(path).c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT | FILE_ATTRIBUTE_NORMAL, nullptr));
    return handle.value != INVALID_HANDLE_VALUE;
}

} // namespace

AppPaths AppPaths::under(const fs::path& path, Edition edition) {
    auto root = winpath::absolute(path);
    if (root == root.root_path()) throw CoreError("DashClient data directory cannot be a drive root.");
    noReparse(root);
    // The existing Visuals cache now also owns its settings, registry and backups.
    auto channel = edition == Edition::Visuals ? root / L"visuals" : root;
    return {channel, channel / L"downloads", channel / L"cache", channel / L"staging", channel / L"backups",
            channel / L"logs", channel / L"manifests", edition};
}

Core::Core(AppPaths paths, TrustStore trustedKeys, ProgressCallback progress, Cancellation cancellation)
    : paths_(std::move(paths)), trustedKeys_(std::move(trustedKeys)), progress_(std::move(progress)), cancellation_(std::move(cancellation)) {
    for (const auto& path : {paths_.root, paths_.downloads, paths_.cache, paths_.staging, paths_.backups, paths_.logs, paths_.manifests, paths_.root / L"temp", paths_.root / L"installations"}) {
        noReparse(path);
        winpath::create_directories(path);
    }
}

const AppPaths& Core::paths() const noexcept { return paths_; }

void Core::report(const std::string& stage, const std::string& message, std::uint64_t completed, std::uint64_t total) const {
    if (progress_) progress_({stage, message, completed, total});
}

void Core::checkCancelled() const {
    if (cancellation_ && cancellation_()) throw CoreError("Operation cancelled.");
}

Settings Core::loadSettings() const {
    Lock lock(paths_.root);
    auto data = readOrEmpty(paths_.root / L"settings.json");
    if (data.empty()) return {};
    fields(data, {"schema", "instanceDir", "launcherPath", "language", "metadataRoot", "versionId", "javaPath", "memoryMiB", "manualLaunch"});
    if (integerField(data, "schema", 1) != 1) throw CoreError("Unsupported loader settings version.");
    Settings settings;
    if (data.contains("instanceDir") && data["instanceDir"].is_string()) settings.instanceDir = winpath::normal(wide(data["instanceDir"].get<std::string>()));
    if (data.contains("launcherPath") && data["launcherPath"].is_string()) settings.launcherPath = winpath::normal(wide(data["launcherPath"].get<std::string>()));
    if (data.contains("language")) settings.language = textField(data, "language", 8);
    if (data.contains("metadataRoot") && data["metadataRoot"].is_string()) settings.metadataRoot = winpath::normal(wide(data["metadataRoot"].get<std::string>()));
    if (data.contains("versionId") && data["versionId"].is_string()) settings.versionId = data["versionId"].get<std::string>();
    if (data.contains("javaPath") && data["javaPath"] != "") settings.javaPath = winpath::normal(wide(textField(data, "javaPath", 32768)));
    if (data.contains("memoryMiB")) settings.memoryMiB = static_cast<std::uint32_t>(integerField(data, "memoryMiB", 1048576));
    if (data.contains("manualLaunch")) {
        if (!data["manualLaunch"].is_boolean()) throw CoreError("Invalid manual-launch setting.");
        settings.manualLaunch = data["manualLaunch"].get<bool>();
    }
    // Keep settings.json readable by earlier Loaders, even after rollback.
    // A changed settings document cannot inherit another installation's pin.
    const auto pin = paths_.root / L"profile-selection.json";
    if (winpath::exists(pin)) {
        try {
            auto saved = readOrEmpty(pin);
            settings.profilePinned = saved.is_object() && saved.contains("pinnedSettings")
                && saved.at("pinnedSettings") == sha256Bytes(data.dump());
        } catch (const CoreError&) { settings.profilePinned = false; }
    }
    if (settings.language != "uk" && settings.language != "ru" && settings.language != "en") settings.language = "uk";
    return settings;
}

void Core::saveSettings(const Settings& settings) {
    Lock lock(paths_.root);
    if (!settings.instanceDir.empty()) productDirectory(settings.instanceDir, paths_.edition);
    if (!settings.metadataRoot.empty()) canonicalInstance(settings.metadataRoot, paths_.edition == Edition::Client);
    if (settings.memoryMiB > 1048576) throw CoreError("Invalid Java memory allocation.");
    if (!settings.javaPath.empty()) {
        noReparse(settings.javaPath);
        if (!settings.javaPath.is_absolute() || !winpath::is_regular_file(settings.javaPath))
            throw CoreError("Select an existing absolute Java executable path or use automatic detection.");
    }
    if (settings.versionId.size() > 160 || settings.versionId.find_first_of("/\\:\r\n") != std::string::npos
            || settings.versionId.find("..") != std::string::npos) throw CoreError("Invalid exact Minecraft profile ID.");
    if (!settings.launcherPath.empty()) {
        noReparse(settings.launcherPath);
        if (!winpath::is_regular_file(settings.launcherPath) || _wcsicmp(settings.launcherPath.extension().c_str(), L".exe") != 0)
            throw CoreError("Select an existing launcher EXE.");
    }
    if (settings.language != "uk" && settings.language != "ru" && settings.language != "en") throw CoreError("Unsupported interface language.");
    auto encodePath = [](const fs::path& path) { return utf8(winpath::normal(path).native()); };
    const Json data{{"schema", 1}, {"instanceDir", encodePath(settings.instanceDir)},
        {"launcherPath", encodePath(settings.launcherPath)}, {"language", settings.language},
        {"metadataRoot", encodePath(settings.metadataRoot)}, {"versionId", settings.versionId},
        {"javaPath", encodePath(settings.javaPath)}, {"memoryMiB", settings.memoryMiB}, {"manualLaunch", settings.manualLaunch}};
    writeAtomic(paths_.root / L"settings.json", data.dump(2));
    writeAtomic(paths_.root / L"profile-selection.json",
                Json{{"pinnedSettings", settings.profilePinned ? sha256Bytes(data.dump()) : ""}}.dump());
}

Release Core::verifyRelease(const std::string& manifestBytes, const std::string& signatureBytes) const {
    auto release = verifyReleaseImpl(manifestBytes, signatureBytes, false);
    // Only the journal reader may validate the opposite edition, never the update path.
    if (release.edition != paths_.edition) throw CoreError("Signed release belongs to the other Dash edition.");
    if (release.edition == Edition::Visuals && release.version == "1.0.46")
        throw CoreError("DashVisuals requires an independent Runtime starting with version 1.0.47.");
    return release;
}

Release Core::verifyReleaseImpl(const std::string& manifestBytes, const std::string& signatureBytes, bool allowExpired) const {
    if (manifestBytes.size() > MetadataLimit) throw CoreError("Manifest exceeds its size limit.");
    verifySignature(manifestBytes, signatureBytes, trustedKeys_);
    auto manifest = parseJson(manifestBytes);
    fields(manifest, {"schema", "version", "releaseSequence", "publishedAt", "expiresAt", "sourceCommit", "requirements", "runtime", "dependencies", "edition"});
    if (integerField(manifest, "schema", 1) != 1) throw CoreError("Unsupported release manifest.");
    Release release;
    if (manifest.contains("edition")) {
        if (textField(manifest, "edition", 16) != "visuals") throw CoreError("Invalid signed edition.");
        release.edition = Edition::Visuals;
    }
    release.version = textField(manifest, "version", 32);
    versionParts(release.version);
    release.sequence = integerField(manifest, "releaseSequence", UINT64_MAX);
    if (!release.sequence) throw CoreError("Missing release sequence.");
    bool stale = expired(textField(manifest, "expiresAt", 32));
    if (stale && !allowExpired) throw CoreError("Release manifest has expired. Check your clock and update metadata.");
    textField(manifest, "publishedAt", 32);
    auto sourceCommit = textField(manifest, "sourceCommit", 40);
    if (!std::regex_match(sourceCommit, std::regex("[0-9a-f]{40}"))) throw CoreError("Manifest source commit is invalid.");
    auto requirements = manifest.at("requirements");
    fields(requirements, {"minecraft", "fabricLoader", "javaMin", "javaMax", "architecture"});
    release.requirements = {textField(requirements, "minecraft", 32), textField(requirements, "fabricLoader", 32),
        static_cast<int>(integerField(requirements, "javaMin", 100)), static_cast<int>(integerField(requirements, "javaMax", 100)),
        textField(requirements, "architecture", 8)};
    if (release.requirements.javaMin < 8 || release.requirements.javaMax < release.requirements.javaMin
        || release.requirements.architecture != "x64") throw CoreError("Invalid Java compatibility requirements.");
    release.runtime = parseArtifact(manifest.at("runtime"), release.version, release.edition);
    if (release.runtime.role != "runtime") throw CoreError("Missing runtime artifact.");
    std::set<std::string> roles{"runtime"}, filenames{release.runtime.file};
    if (manifest.contains("dependencies")) {
        if (!manifest["dependencies"].is_array() || manifest["dependencies"].size() > 8) throw CoreError("Invalid dependency list.");
        for (const auto& item : manifest["dependencies"]) {
            auto artifact = parseArtifact(item, release.version, release.edition);
            if (!roles.insert(artifact.role).second || !filenames.insert(artifact.file).second) throw CoreError("Duplicate release artifact.");
            release.dependencies.push_back(std::move(artifact));
        }
    }
    release.manifestBytes = manifestBytes;
    release.signatureBytes = signatureBytes;
    release.manifestSha256 = sha256Bytes(manifestBytes);
    return release;
}

// Loader metadata is detached so existing clients can continue to validate
// the strict v1 Runtime schema. Both signatures must refer to the same release.
Artifact Core::verifyLoaderManifest(const Release& input, const std::string& body,
                                    const std::string& signature) const {
    const auto release = verifyRelease(input.manifestBytes, input.signatureBytes);
    if (body.size() > 16384 || signature.size() > 8192)
        throw CoreError("Loader metadata exceeds the allowed size.");
    verifySignature(body, signature, trustedKeys_);
    const auto manifest = parseJson(body, 16384);
    fields(manifest, {"schema", "product", "version", "releaseSequence", "runtimeManifestSha256",
                      "architecture", "file", "size", "sha256"});
    std::string product = release.edition == Edition::Visuals ? "DashVisualsLoader" : "DashClientLoader";
    if (integerField(manifest, "schema", 1) != 1 ||
        textField(manifest, "product", 64) != product ||
        textField(manifest, "version", 32) != release.version ||
        integerField(manifest, "releaseSequence", UINT64_MAX) != release.sequence ||
        textField(manifest, "runtimeManifestSha256", 64) != release.manifestSha256 ||
        textField(manifest, "architecture", 8) != "x64" ||
        textField(manifest, "file", 64) != product + ".exe")
        throw CoreError("The signed Loader does not match this Runtime release.");
    Artifact artifact;
    artifact.role = "loader";
    artifact.file = product + ".exe";
    artifact.size = integerField(manifest, "size", 64ULL * 1024 * 1024);
    artifact.sha256 = textField(manifest, "sha256", 64);
    if (!artifact.size || !validHash(artifact.sha256)) throw CoreError("Invalid signed Loader artifact.");
    artifact.url = assetBase(release.edition, release.version) + artifact.file;
    return artifact;
}

std::optional<LoaderUpdate> Core::fetchLoaderUpdate(const Release& input, const std::string& runningVersion) {
    Lock lock(paths_.root);
    const auto release = verifyRelease(input.manifestBytes, input.signatureBytes);
    if (versionParts(release.version) <= versionParts(runningVersion)) return std::nullopt;
    // discoverLatest pinned the authenticated Runtime first. Refuse to mix two
    // releases if another Loader has advanced the local update state meanwhile.
    auto pin = readOrEmpty(paths_.pin());
    if (release.sequence != pinnedSequence(paths_) ||
        textField(pin, "manifestSha256", 64) != release.manifestSha256)
        throw CoreError("The active release changed. Please check again.");
    checkCancelled();
    report("loader", "Перевіряю підпис DashClient Loader " + release.version + ".");
    const auto base = assetBase(release.edition, release.version);
    auto body = getBytes(base + "dash-loader.json", 16384);
    checkCancelled();
    auto signature = getBytes(base + "dash-loader.sig.json", 8192);
    auto artifact = verifyLoaderManifest(release, body, signature);
    auto path = fetchArtifact(artifact);
    checkCancelled();
    if (sha256File(path) != artifact.sha256) throw CoreError("Loader SHA-256 mismatch.");
    report("loader", "Встановлюю перевірене оновлення. Loader перезапуститься.");
    return LoaderUpdate{path, artifact.sha256};
}

Release Core::discoverLatest() {
    Lock lock(paths_.root);
    checkCancelled();
    report("checking", "Checking the latest signed DashClient release.");
    Json metadata;
    std::string tag;
    if (paths_.edition == Edition::Visuals) {
        // Visuals releases are never Latest. Only consider stable visuals-v* tags.
        constexpr std::size_t pageLimit = 2 * 1024 * 1024;
        for (unsigned page = 1; page <= 10 && tag.empty(); ++page) {
            checkCancelled();
            auto list = parseJson(getBytes("https://api.github.com/repos/" + std::string(Repository)
                + "/releases?per_page=10&page=" + std::to_string(page), pageLimit), pageLimit);
            if (!list.is_array()) throw CoreError("Invalid GitHub release list.");
            for (const auto& item : list) {
                if (!item.is_object() || item.value("draft", true) || item.value("prerelease", true)) continue;
                const auto name = item.value("tag_name", "");
                if (!name.starts_with(tagPrefix(Edition::Visuals))) continue;
                tag = name;
                metadata = item;
                break;
            }
            if (list.size() < 10) break;
        }
        if (tag.empty()) throw CoreError("No stable DashVisuals release is available.");
    } else try {
        metadata = parseJson(getBytes(ReleaseApi, MetadataLimit));
        if (!metadata.is_object() || metadata.value("draft", true) || metadata.value("prerelease", true))
            throw CoreError("No stable DashClient release is available.");
        tag = textField(metadata, "tag_name", 40);
    } catch (const std::exception&) {
        checkCancelled();
        report("checking", "GitHub API unavailable. Checking the public stable-release redirect.");
        auto page = request("https://github.com/" + std::string(Repository) + "/releases/latest");
        std::string prefix = "https://github.com/" + std::string(Repository) + "/releases/tag/";
        if (page.status != 200 || page.finalUrl.rfind(prefix, 0) != 0)
            throw CoreError("Cannot identify a stable release. Your verified local installation remains available.");
        tag = page.finalUrl.substr(prefix.size());
        metadata = nullptr;
    }
    const auto prefix = tagPrefix(paths_.edition);
    if (!tag.starts_with(prefix)) throw CoreError("Invalid GitHub release tag.");
    std::string version = tag.substr(prefix.size());
    versionParts(version);
    std::string base = "https://github.com/" + std::string(Repository) + "/releases/download/" + tag + "/";
    Json assets = metadata.is_null() ? Json::array() : metadata.at("assets");
    if (!assets.is_array()) throw CoreError("GitHub did not return release assets.");
    auto assetUrl = [&](const std::string& file) {
        if (metadata.is_null()) return base + file;
        std::vector<std::string> found;
        for (const auto& asset : assets) {
            if (asset.is_object() && asset.value("name", "") == file && asset.value("state", "") == "uploaded")
                found.push_back(textField(asset, "browser_download_url", 2048));
        }
        if (found.size() != 1 || found[0] != base + file) throw CoreError("Release is missing its signed manifest.");
        return found[0];
    };
    auto manifest = getBytes(assetUrl("dash-release.json"), MetadataLimit);
    auto signature = getBytes(assetUrl("dash-release.sig.json"), 8192);
    auto release = verifyRelease(manifest, signature);
    if (release.version != version) throw CoreError("Signed manifest version does not match GitHub release.");
    rememberRelease(release);
    return release;
}

// For a paired local distribution, use the same trust anchor, artifact checks
// and anti-rollback state as GitHub. An incomplete bundle must fail closed.
Release Core::readSignedBundle(const fs::path& directory, const std::string& loaderVersion, bool prepareInstall) {
    Lock lock(paths_.root);
    checkCancelled();
    report("checking", "Перевіряю підпис локальної збірки DashClient.");
    auto release = verifyRelease(readBounded(ownedPath(directory, L"dash-release.json"), MetadataLimit),
                                 readBounded(ownedPath(directory, L"dash-release.sig.json"), 8192));
    if (release.version != loaderVersion || release.sequence < pinnedSequence(paths_))
        throw CoreError("Версія локального комплекту несумісна з Loader або старіша за перевірений реліз.");
    auto stage = [&](const Artifact& artifact) {
        checkCancelled();
        auto source = ownedPath(directory, wide(artifact.file));
        auto cache = ownedPath(paths_.cache, fs::path(wide(artifact.sha256)) / wide(artifact.file));
        if (!winpath::is_regular_file(source) || winpath::file_size(source) != artifact.size || sha256File(source) != artifact.sha256)
            throw CoreError("Перевірка SHA-256 локального компонента не пройдена.");
        if (prepareInstall && (!winpath::is_regular_file(cache) || winpath::file_size(cache) != artifact.size || sha256File(cache) != artifact.sha256))
            atomicCopy(source, cache, artifact.sha256, artifact.size);
    };
    stage(release.runtime);
    for (const auto& artifact : release.dependencies) stage(artifact);
    if (prepareInstall) rememberRelease(release);
    return release;
}

void Core::rememberRelease(const Release& release) {
    auto previous = readOrEmpty(paths_.pin());
    if (release.sequence < pinnedSequence(paths_)) throw CoreError("Rejected an older release manifest.");
    if (!previous.empty() && release.sequence == previous.at("sequence").get<std::uint64_t>()
        && release.manifestSha256 != previous.at("manifestSha256").get<std::string>())
        throw CoreError("A release sequence was reused with different metadata.");
    writeAtomic(paths_.manifests / (wide(release.manifestSha256) + L".json"), release.manifestBytes);
    writeAtomic(paths_.manifests / (wide(release.manifestSha256) + L".sig.json"), release.signatureBytes);
    writeAtomic(paths_.pin(), Json{{"schema", 1}, {"sequence", release.sequence},
        {"version", release.version}, {"manifestSha256", release.manifestSha256}}.dump(2));
    log(paths_, "verified signed release " + release.version);
}

std::string Core::sha256Bytes(const std::string& bytes) {
    Hash hash;
    hash.add(bytes.data(), bytes.size());
    return hash.finish();
}

std::string Core::sha256File(const fs::path& path) {
    noReparse(path);
    WinHandle file(CreateFileW(winpath::io(path).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
    if (file.value == INVALID_HANDLE_VALUE) winError("Cannot hash file");
    return hashHandle(file.value);
}

namespace {
// Only the constraints used in our signed release set. Arbitrary third-party
// Fabric constraints are deliberately left to Fabric, not guessed here.
void validateDependencies(const Json& metadata, const std::string& id, const Release& release) {
    if (id != "dash-client" && id != "dash-visuals" && id != "fabric-api") return;
    if (!metadata.contains("depends") || !metadata["depends"].is_object())
        throw CoreError("Missing Fabric dependency metadata in " + id);
    const auto& deps = metadata.at("depends");
    const auto& req = release.requirements;
    const auto mc = textField(deps, "minecraft", 100);
    const auto game = versionParts(req.minecraft);
    bool matches = mc == req.minecraft || mc == "=" + req.minecraft;
    if (mc.starts_with('~')) {
        auto min = versionParts(mc.substr(1));
        matches = game[0] == min[0] && game[1] == min[1] && game >= min;
    } else if (mc.starts_with(">=") && mc.ends_with('-')) {
        // Fabric API uses a stable-release interval e.g. >=1.21.11- <1.21.12-.
        auto split = mc.find("- <");
        if (split != std::string::npos)
            matches = game >= versionParts(mc.substr(2, split - 2))
                && game < versionParts(mc.substr(split + 3, mc.size() - split - 4));
    }
    if (!matches) throw CoreError("Minecraft version conflicts with " + id + " metadata.");
    const auto loader = textField(deps, "fabricloader", 48);
    if (!loader.starts_with(">=") || versionParts(req.fabricLoader) < versionParts(loader.substr(2)))
        throw CoreError("Fabric Loader requirement conflicts with " + id + " metadata.");
    const auto java = textField(deps, "java", 12);
    if (!std::regex_match(java, std::regex(">=[1-9][0-9]?")) || std::stoi(java.substr(2)) > req.javaMin)
        throw CoreError("Java requirement conflicts with " + id + " metadata.");
    if (deps.contains("fabric-api") && (deps.at("fabric-api") != "*" ||
        std::none_of(release.dependencies.begin(), release.dependencies.end(),
            [](const Artifact& a) { return a.role == "fabric-api" && !a.optional; })))
        throw CoreError("Missing or unsupported required Fabric API in the signed release.");
}
} // namespace

static Json readFabricMetadata(const fs::path& path) {
    noReparse(path);
    FILE* input = nullptr;
    if (_wfopen_s(&input, winpath::io(path).c_str(), L"rb") != 0 || !input) throw CoreError("Cannot read JAR.");
    mz_zip_archive archive{};
    bool opened = mz_zip_reader_init_cfile(&archive, input, 0, 0) != 0;
    if (!opened) { fclose(input); throw CoreError("Invalid JAR archive."); }
    try {
        if (archive.m_total_files > 30000) throw CoreError("JAR contains too many entries.");
        int metadataIndex = -1;
        for (mz_uint i = 0; i < archive.m_total_files; ++i) {
            mz_zip_archive_file_stat info{};
            if (!mz_zip_reader_file_stat(&archive, i, &info)) throw CoreError("Cannot inspect JAR entries.");
            if (std::string(info.m_filename) == "fabric.mod.json") {
                if (metadataIndex != -1 || info.m_uncomp_size > 64 * 1024 || info.m_is_encrypted)
                    throw CoreError("Invalid or duplicate Fabric metadata.");
                metadataIndex = static_cast<int>(i);
            }
        }
        if (metadataIndex < 0) throw CoreError("JAR does not contain Fabric metadata.");
        size_t count = 0;
        void* data = mz_zip_reader_extract_to_heap(&archive, static_cast<mz_uint>(metadataIndex), &count, 0);
        if (!data) throw CoreError("Cannot read Fabric metadata.");
        std::string bytes(static_cast<const char*>(data), count);
        mz_free(data);
        auto metadata = parseJson(bytes, 64 * 1024);
        mz_zip_reader_end(&archive);
        fclose(input);
        return metadata;
    } catch (...) {
        mz_zip_reader_end(&archive);
        fclose(input);
        throw;
    }
}

std::string Core::inspectJar(const fs::path& path, const std::string& expectedModId, const std::string& expectedVersion, const Release* release) {
    auto metadata = readFabricMetadata(path);
    if (textField(metadata, "id", 100) != expectedModId) throw CoreError("JAR module ID does not match the signed artifact.");
    std::string version = textField(metadata, "version", 100);
    if (!expectedVersion.empty() && version != expectedVersion) throw CoreError("JAR version does not match the signed release.");
    if (release && (expectedModId == "dash-client" || expectedModId == "dash-visuals")) {
        if (expectedModId != roleModId("runtime", *release))
            throw CoreError("Unexpected Fabric product ID.");
        const bool visuals = metadata.contains("custom") && metadata["custom"].is_object()
            && metadata["custom"].contains("dash:edition");
        if ((visuals && metadata["custom"]["dash:edition"] != "visuals") ||
            visuals != (release->edition == Edition::Visuals))
            throw CoreError("Fabric edition does not match the signed manifest.");
    }
    if (release) validateDependencies(metadata, expectedModId, *release);
    return version;
}

fs::path Core::fetchArtifact(const Artifact& artifact) {
    checkCancelled();
    fs::path directory = paths_.cache / wide(artifact.sha256);
    fs::path target = directory / wide(artifact.file);
    noReparse(target);
    winpath::create_directories(directory);
    if (winpath::is_regular_file(target) && winpath::file_size(target) == artifact.size && sha256File(target) == artifact.sha256)
        return target;
    fs::path partial = paths_.downloads / (wide(artifact.sha256) + L".part");
    ownTemp(paths_, partial, "download", artifact.sha256);
    noReparse(partial);
    std::uint64_t offset = winpath::is_regular_file(partial) ? winpath::file_size(partial) : 0;
    if (offset > artifact.size) { DeleteFileW(winpath::io(partial).c_str()); offset = 0; }
    if (offset == artifact.size) {
        if (sha256File(partial) == artifact.sha256) {
            if (!MoveFileExW(winpath::io(partial).c_str(), winpath::io(target).c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) winError("Cannot commit downloaded runtime");
            disownTemp(paths_, partial);
            return target;
        }
        DeleteFileW(winpath::io(partial).c_str());
        offset = 0;
    }
    std::wstring headers;
    if (offset) headers = L"Range: bytes=" + std::to_wstring(offset) + L"-\r\n";
    auto response = request(artifact.url, headers);
    if (offset && response.status == 206) {
        auto range = httpHeader(response.request->value, WINHTTP_QUERY_CONTENT_RANGE);
        std::wstring expected = L"bytes " + std::to_wstring(offset) + L"-" + std::to_wstring(artifact.size - 1) + L"/" + std::to_wstring(artifact.size);
        if (!range || *range != expected) throw CoreError("Download server returned an invalid resume range.");
    } else if (response.status == 200) {
        offset = 0;
    } else {
        throw CoreError("Download server returned HTTP " + std::to_string(response.status) + ".");
    }
    WinHandle output(CreateFileW(winpath::io(partial).c_str(), GENERIC_WRITE, 0, nullptr, offset ? OPEN_EXISTING : CREATE_ALWAYS,
        FILE_ATTRIBUTE_NORMAL, nullptr));
    if (output.value == INVALID_HANDLE_VALUE) winError("Cannot open partial download");
    LARGE_INTEGER position{}; position.QuadPart = static_cast<LONGLONG>(offset);
    if (!SetFilePointerEx(output.value, position, nullptr, FILE_BEGIN)) winError("Cannot resume partial download");
    std::array<unsigned char, IoChunk> chunk{};
    std::uint64_t total = offset;
    DWORD count = 0;
    do {
        checkCancelled();
        if (!WinHttpReadData(response.request->value, chunk.data(), static_cast<DWORD>(chunk.size()), &count)) winError("Runtime download was interrupted; retry to resume");
        if (total + count > artifact.size) throw CoreError("Downloaded component exceeds its signed size.");
        DWORD written = 0;
        if (count && (!WriteFile(output.value, chunk.data(), count, &written, nullptr) || written != count)) winError("Cannot save downloaded component");
        total += count;
        report("downloading", artifact.file, total, artifact.size);
    } while (count);
    if (!FlushFileBuffers(output.value)) winError("Cannot flush downloaded component");
    CloseHandle(output.value); output.value = INVALID_HANDLE_VALUE;
    if (total != artifact.size || sha256File(partial) != artifact.sha256) throw CoreError("Downloaded component failed SHA-256 or size verification.");
    if (!MoveFileExW(winpath::io(partial).c_str(), winpath::io(target).c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) winError("Cannot commit downloaded component");
    disownTemp(paths_, partial);
    return target;
}

fs::path Core::fetchRuntime(const Release& input) {
    Lock lock(paths_.root);
    auto release = verifyRelease(input.manifestBytes, input.signatureBytes);
    if (release.manifestSha256 != input.manifestSha256) throw CoreError("Release changed after verification.");
    report("verifying", "Verifying the signed runtime.");
    auto path = fetchArtifact(release.runtime);
    inspectJar(path, roleModId("runtime", release), release.runtimeVersion(), &release);
    return path;
}

namespace {

std::vector<Artifact> allArtifacts(const Release& release) {
    std::vector<Artifact> artifacts{release.runtime};
    artifacts.insert(artifacts.end(), release.dependencies.begin(), release.dependencies.end());
    return artifacts;
}

Json signedState(const Release& release, const Json& files) {
    return Json{{"manifest", release.manifestBytes}, {"signature", release.signatureBytes},
        {"manifestSha256", release.manifestSha256}, {"files", files}, {"version", release.runtimeVersion()}};
}

std::string installedFilename(const Artifact& artifact) {
    if (artifact.role != "runtime") return artifact.file;
    // Only the old Visuals release occupied the shared DashClient slot.
    return artifact.file.starts_with("dash-visuals-") && artifact.file != "dash-visuals-1.0.46.jar"
        ? "dash-visuals.jar" : "dash-client.jar";
}

bool tracked(const Json& state, const std::string& name, const std::string& hash) {
    if (!state.is_object() || !state.contains("files") || !state["files"].is_array()) return false;
    for (const auto& row : state["files"]) {
        if (row.value("file", "") == name && row.value("sha256", "") == hash) return true;
    }
    return false;
}

void validateStoredShape(const Json& state, const Release& release) {
    if (!state.is_object() || !state.contains("files") || !state["files"].is_array()) throw CoreError("Installation registry is invalid.");
    auto artifacts = allArtifacts(release);
    if (state["files"].size() != artifacts.size()) throw CoreError("Installation registry does not match its signed release.");
    std::set<std::string> seen;
    for (const auto& entry : state["files"]) {
        fields(entry, {"role", "file", "sha256", "size"});
        auto role = textField(entry, "role", 24);
        auto match = std::find_if(artifacts.begin(), artifacts.end(), [&](const Artifact& a) { return a.role == role; });
        auto filename = textField(entry, "file", 170);
        auto hash = textField(entry, "sha256", 64);
        auto size = integerField(entry, "size", ArtifactLimit);
        if (match == artifacts.end() || !seen.insert(role).second || filename != installedFilename(*match)
            || hash != match->sha256 || size != match->size) throw CoreError("Installation registry was modified.");
    }
}

void validateStoredFiles(const fs::path& instance, const Json& state, const Release& release) {
    validateStoredShape(state, release);
    for (const auto& entry : state["files"]) {
        auto file = ownedPath(instance / L"mods", wide(textField(entry, "file", 170)));
        if (!winpath::is_regular_file(file) || winpath::file_size(file) != integerField(entry, "size", ArtifactLimit)
            || Core::sha256File(file) != textField(entry, "sha256", 64))
            throw CoreError("Installed component is missing or modified. Use Install to repair it.");
    }
}

bool trackedName(const Json& state, const std::string& name) {
    if (!state.is_object() || !state.contains("files") || !state["files"].is_array()) return false;
    return std::any_of(state["files"].begin(), state["files"].end(), [&](const Json& row) {
        return row.value("file", "") == name;
    });
}

std::set<std::string> stateNames(const Json& state) {
    std::set<std::string> result;
    if (!state.is_null()) {
        for (const auto& row : state.at("files")) result.insert(textField(row, "file", 170));
    }
    return result;
}

void validateRecoveryRows(const AppPaths& paths, const fs::path& instance, const Json& rows,
                          const Json& oldState, const Json& newState, bool rollbackOnly) {
    if (!rows.is_array() || rows.size() > 24) throw CoreError("Invalid installation recovery journal.");
    auto expected = stateNames(oldState);
    auto newer = stateNames(newState);
    expected.insert(newer.begin(), newer.end());
    std::set<std::string> seen;
    for (const auto& row : rows) {
        auto name = textField(row, "file", 170);
        if (!expected.contains(name) || !seen.insert(name).second || !row.at("existed").is_boolean())
            throw CoreError("Recovery journal refers to an unowned component.");
        if (row.at("existed").get<bool>()) {
            auto backup = ownedPath(paths.backups, wide(textField(row, "backup", 2048)));
            if (!beneath(paths.backups / wide(pathKey(instance)), backup)
                || backup.filename() != fs::path(wide(name))) throw CoreError("Recovery backup belongs to another component.");
            auto hash = textField(row, "hash", 64);
            if (!validHash(hash)) throw CoreError("Invalid recovery backup hash.");
            integerField(row, "size", ArtifactLimit);
            if (rollbackOnly && !tracked(oldState, name, hash)) throw CoreError("Rollback bytes do not match the signed previous release.");
        } else {
            auto hash = textField(row, "newHash", 64);
            if (!validHash(hash) || !tracked(newState, name, hash))
                throw CoreError("Recovery deletion does not match the signed new release.");
        }
    }
    if (seen != expected) throw CoreError("Recovery journal is incomplete.");
}

void checkedDelete(const fs::path& file, const std::string& hash) {
    noReparse(file);
    WinHandle handle(CreateFileW(winpath::io(file).c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
    if (handle.value == INVALID_HANDLE_VALUE) winError("Component is active; close Minecraft before changing it");
    if (hashHandle(handle.value) != hash) throw CoreError("Component changed during installation.");
    FILE_DISPOSITION_INFO info{TRUE};
    if (!SetFileInformationByHandle(handle.value, FileDispositionInfo, &info, sizeof(info))) winError("Cannot remove previous owned component");
}

// Never take a deletion target from Runtime. The registry fixes the instance,
// signed release and installation generation. The command only carries intent.
struct PrivateMailbox {
    runtime_security::PrivateSecurity security;
    WinHandle directory;

    explicit PrivateMailbox(const fs::path& instance) {
        auto path = ownedPath(instance, L".dash-loader");
        if (!CreateDirectoryW(winpath::io(path).c_str(), &security.attributes) && GetLastError() != ERROR_ALREADY_EXISTS)
            winError("Cannot create Runtime control directory");
        directory.value = CreateFileW(winpath::io(path).c_str(), READ_CONTROL | FILE_READ_ATTRIBUTES,
            FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
        if (directory.value == INVALID_HANDLE_VALUE) winError("Cannot inspect Runtime control directory");
        runtime_security::requirePrivate(directory.value, security.sid);
        noReparse(path);
    }
};

bool hasRemoval(const Json& record, const fs::path& instance) {
    return record.contains("removal") || winpath::exists(ownedPath(instance, L".dash-loader/remove.json"));
}

void requireAvailable(const Json& record, const fs::path& instance, Edition edition, bool explicitReinstall = false) {
    if (hasRemoval(record, instance)) throw CoreError("Finish the queued DashClient removal before launching or updating.");
    if (record.value("removed", false)) {
        if (!explicitReinstall) throw CoreError("DashClient was removed. Select Reinstall to install it again.");
        if (winpath::exists(ownedPath(instance, runtimeRelative(edition))) && record.at("pending").is_null())
            throw CoreError("A file now occupies the removed DashClient path. It will not be overwritten.");
    }
}

Json fileIdentity(HANDLE jar, const fs::path& path) {
    verifyHandlePath(jar, path);
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(jar, &info) || info.nNumberOfLinks != 1
        || (info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT))
        || !(info.nFileIndexHigh || info.nFileIndexLow))
        throw CoreError("Cannot establish unique DashClient JAR identity.");
    return Json{{"volume", info.dwVolumeSerialNumber}, {"indexHigh", info.nFileIndexHigh},
        {"indexLow", info.nFileIndexLow}, {"createdHigh", info.ftCreationTime.dwHighDateTime},
        {"createdLow", info.ftCreationTime.dwLowDateTime}};
}

void bindControl(Json& record, const fs::path& instance, const Release& release) {
    auto jar = ownedPath(instance, runtimeRelative(release.edition));
    WinHandle file(CreateFileW(winpath::io(jar).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
    if (file.value == INVALID_HANDLE_VALUE) winError("Cannot verify Runtime control ownership");
    auto identity = fileIdentity(file.value, jar);
    if (hashHandle(file.value) != release.runtime.sha256) throw CoreError("Installed Runtime failed ownership verification.");
    record["control"] = Json{{"identity", identity}, {"grant", {
        {"schema", 1}, {"installationId", randomId()}, {"runtimeSha256", release.runtime.sha256},
        {"secret", runtime_security::randomHex(32)}}}};
}

void publishControl(const Json& record, const fs::path& instance) {
    PrivateMailbox mailbox(instance);
    auto path = ownedPath(instance, L".dash-loader/control.json");
    writeAtomic(path, record.at("control").at("grant").dump(), &mailbox.security.attributes);
}

void validateGrant(const Json& grant, const Release& release) {
    fields(grant, {"schema", "installationId", "runtimeSha256", "secret"});
    if (integerField(grant, "schema", 1) != 1 || textField(grant, "runtimeSha256") != release.runtime.sha256
        || !runtime_security::hexString(textField(grant, "installationId"), 32)
        || !validHash(textField(grant, "secret"))) throw CoreError("Invalid installation control grant.");
}

// Keep the command handle locked until acknowledgement, so a newer request
// can never accidentally be consumed using the previous command's filename.
Json readCommand(WinHandle& file, const fs::path& path) {
    file.value = CreateFileW(winpath::io(path).c_str(), GENERIC_READ | DELETE, 0, nullptr,
        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (file.value == INVALID_HANDLE_VALUE) winError("Cannot inspect pending Runtime command");
    verifyHandlePath(file.value, path);
    LARGE_INTEGER size{};
    if (!GetFileSizeEx(file.value, &size) || size.QuadPart <= 0 || size.QuadPart > 4096)
        throw CoreError("Invalid Runtime command size.");
    std::string bytes(static_cast<std::size_t>(size.QuadPart), '\0');
    DWORD read = 0;
    if (!ReadFile(file.value, bytes.data(), static_cast<DWORD>(bytes.size()), &read, nullptr) || read != bytes.size())
        throw CoreError("Cannot read Runtime command.");
    return parseJson(bytes, 4096);
}

void disposeHandle(HANDLE handle) {
    FILE_DISPOSITION_INFO disposition{TRUE};
    if (!SetFileInformationByHandle(handle, FileDispositionInfo, &disposition, sizeof(disposition)))
        winError("Cannot finalize DashClient removal");
}

void authenticateCommand(const Json& request, const Json& grant, const std::string& action) {
    fields(request, {"schema", "action", "installationId", "runtimeSha256", "pid", "startedMs", "mac"});
    auto pid = integerField(request, "pid", MAXDWORD);
    auto start = integerField(request, "startedMs", UINT64_MAX);
    auto mac = textField(request, "mac", 64);
    if (!pid || !start || !validHash(mac) || integerField(request, "schema", 1) != 1
        || textField(request, "action") != action || textField(request, "installationId") != textField(grant, "installationId")
        || textField(request, "runtimeSha256") != textField(grant, "runtimeSha256"))
        throw CoreError("Command belongs to another Runtime or installation.");
    auto payload = "1\n" + action + "\n" + textField(grant, "installationId") + "\n"
        + textField(grant, "runtimeSha256") + "\n" + std::to_string(pid) + "\n" + std::to_string(start);
    if (!runtime_security::constantEqual(mac, runtime_security::hmac(textField(grant, "secret"), payload)))
        throw CoreError("Runtime command authentication failed.");
}

bool processFinished(const Json& request) {
    auto pid = static_cast<DWORD>(integerField(request, "pid", MAXDWORD));
    WinHandle process(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, pid));
    if (!process.value) {
        if (GetLastError() == ERROR_INVALID_PARAMETER) return true; // PID no longer exists
        winError("Cannot verify Minecraft process completion");
    }
    FILETIME created{}, exited{}, kernel{}, user{};
    if (!GetProcessTimes(process.value, &created, &exited, &kernel, &user)) winError("Cannot verify Minecraft start time");
    constexpr std::uint64_t epochOffset = 11644473600000ULL;
    auto startedMs = ((static_cast<std::uint64_t>(created.dwHighDateTime) << 32) | created.dwLowDateTime)
        / 10000ULL - epochOffset;
    auto expected = integerField(request, "startedMs", UINT64_MAX);
    if (startedMs > expected) return true; // PID now belongs to a newer process
    if (startedMs < expected) throw CoreError("Minecraft start time mismatch.");
    DWORD status = WaitForSingleObject(process.value, 0);
    if (status == WAIT_TIMEOUT) return false;
    if (status != WAIT_OBJECT_0) winError("Cannot verify Minecraft process state");
    return true;
}

Json loadInstallation(const AppPaths& paths, const fs::path& instance, bool allowPending = false) {
    auto record = readOrEmpty(installationRecord(paths, instance));
    if (record.empty()) return record;
    fields(record, {"schema", "instance", "current", "previous", "pending", "control", "removal", "removed"});
    if (integerField(record, "schema", 1) != 1 || textField(record, "instance", 32768) != utf8(instance.native()))
        throw CoreError("Installation registry belongs to another instance.");
    if (!record.contains("current") || (!record["current"].is_object() && !record["current"].is_null())
        || (record.contains("removed") && !record["removed"].is_boolean()))
        throw CoreError("Malformed installation state.");
    if (record.contains("pending") && !record["pending"].is_null() && !record["pending"].is_object())
        throw CoreError("Malformed installation journal.");
    if (!allowPending && record.contains("pending") && !record["pending"].is_null())
        throw CoreError("An installation was interrupted. Use Repair before launching this instance.");
    return record;
}

} // namespace

bool Core::isUninstalled(const fs::path& selected) const {
    Lock lock(paths_.root);
    // Reading the explicit opt-out must not prevent normal installation recovery.
    return loadInstallation(paths_, productDirectory(selected, paths_.edition), true).value("removed", false);
}

void Core::checkInstallIntent(const fs::path& selected, bool explicitReinstall) const {
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    auto record = loadInstallation(paths_, instance, true);
    if (record.value("removed", false) != explicitReinstall)
        throw CoreError(explicitReinstall ? "Стан інсталяції змінився. Перевірте вибраний профіль."
                                         : "DashClient видалено. Для повернення натисніть «Встановити DashClient знову».");
    requireAvailable(record, instance, paths_.edition, explicitReinstall);
}

void Core::ensureControl(const fs::path& selected) {
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    Lock instanceLock(instance);
    auto record = loadInstallation(paths_, instance);
    requireAvailable(record, instance, paths_.edition);
    if (record.empty()) throw CoreError("Cannot issue a control grant for an unmanaged instance.");
    const auto& state = record.at("current");
    auto release = verifyReleaseImpl(textField(state, "manifest", MetadataLimit), textField(state, "signature", 8192), true);
    if (release.edition != paths_.edition) throw CoreError("Cannot issue control for another product.");
    validateStoredFiles(instance, state, release);
    if (!record.contains("control")) {
        // Migrate a previously installed, signed release. Never adopt an arbitrary JAR.
        bindControl(record, instance, release);
        saveInstallation(installationRecord(paths_, instance), record);
    } else {
        const auto& control = record.at("control");
        validateGrant(control.at("grant"), release);
        auto jar = ownedPath(instance, runtimeRelative(paths_.edition));
        WinHandle file(CreateFileW(winpath::io(jar).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
            OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
        if (file.value == INVALID_HANDLE_VALUE || fileIdentity(file.value, jar) != control.at("identity"))
            throw CoreError("The managed DashClient JAR was replaced outside Loader.");
    }
    publishControl(record, instance);
}

namespace {
struct GraphicsFile {
    Artifact asset;
    std::string version;
};

const GraphicsFile& graphicsFile(const std::string& id) {
    static const auto catalog = [] {
        std::vector<GraphicsFile> entries;
        for (const auto& row : parseJson(graphics::Catalog)) {
            Artifact a;
            a.role = textField(row, "id", 32);
            a.file = textField(row, "file", 150);
            a.url = textField(row, "url", 1024);
            a.sha256 = textField(row, "sha256", 64);
            a.size = integerField(row, "size", ArtifactLimit);
            static const std::regex name(R"([a-zA-Z0-9][a-zA-Z0-9_.+-]*\.(jar|zip))");
            if (!a.size || !validHash(a.sha256) || !std::regex_match(a.file, name) ||
                    !a.url.starts_with("https://cdn.modrinth.com/data/"))
                throw CoreError("Invalid graphics catalog.");
            entries.push_back({a, textField(row, "version", 96)});
        }
        return entries;
    }();
    for (const auto& file : catalog) if (file.asset.role == id) return file;
    throw CoreError("Missing graphics component.");
}

struct RenderMods {
    std::string iris, sodium;
    bool conflict = false;

    void inspect(const fs::path& file) {
        auto metadata = readFabricMetadata(file);
        auto id = textField(metadata, "id", 100);
        if (id == "iris" || id == "sodium") {
            auto& found = id == "iris" ? iris : sodium;
            if (!found.empty()) conflict = true;
            found = textField(metadata, "version", 100);
        } else if (id == "vulkanmod" || id == "optifabric" || id == "canvas" ||
                id == "embeddium" || id == "colormatic" || id == "immersive_portals" || id == "batchedentityrendering") {
            conflict = true;
        }
        // A bundle can already provide a graphics mod via Fabric's provides list.
        if (auto it = metadata.find("provides"); it != metadata.end() && it->is_array())
            for (const auto& item : *it) if (item == "iris" || item == "sodium") conflict = true;
    }
};

RenderMods renderMods(const fs::path& mods) {
    RenderMods result;
    if (!winpath::exists(mods)) return result;
    for (const auto& entry : fs::directory_iterator(winpath::io(mods))) {
        auto name = entry.path().filename().native();
        if (name.empty() || name.front() == L'.' || !name.ends_with(L".jar") || !entry.is_regular_file()) continue;
        auto attributes = GetFileAttributesW(entry.path().c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES) winError("Cannot inspect renderer");
        if (attributes & FILE_ATTRIBUTE_HIDDEN) continue;
        // An unrecognised or malformed archive is not permission to install a competing renderer.
        try {
            result.inspect(ownedPath(mods, name));
        } catch (const CoreError&) {
            result.conflict = true;
        }
        if (result.conflict) break;
    }
    return result;
}
} // namespace

GraphicsPlan Core::prepareGraphics(const fs::path& selected, bool isolated) {
    checkCancelled();
    Lock lock(paths_.root);
    // Iris reads shaderpacks/ and its own preferences from gameDir. Fabric reads
    // mods from the active edition only, even when both products share gameDir.
    const auto instance = productDirectory(selected, paths_.edition);
    const auto game = paths_.edition == Edition::Visuals ? instance.parent_path() : instance;
    Lock instanceLock(game);
    std::optional<Lock> privateLock;
    if (paths_.edition == Edition::Visuals) privateLock.emplace(instance);
    auto mods = ownedPath(instance, L"mods");
    auto existing = renderMods(mods);
    const auto& iris = graphicsFile("iris");
    const auto& sodium = graphicsFile("sodium");
    const auto& shader = graphicsFile("shaderpack");
    auto skip = [this](const std::string& reason) {
        report("runtime", reason);
        return GraphicsPlan{};
    };
    // Use installed mods by their Fabric identity. Never rename, replace or duplicate them.
    if (existing.conflict || (!existing.iris.empty() && existing.iris != iris.version)
            || (!existing.sodium.empty() && existing.sodium != sodium.version &&
                existing.sodium != "0.8.15+mc1.21.11"))
        return skip("Збережено наявний графічний рушій. Автоматичне встановлення Iris пропущено.");

    const bool needIris = existing.iris.empty();
    const bool needSodium = existing.sodium.empty();
    const auto irisPath = ownedPath(mods, wide(iris.asset.file));
    const auto sodiumPath = ownedPath(mods, wide(sodium.asset.file));
    const auto packPath = ownedPath(game, fs::path(L"shaderpacks") / wide(shader.asset.file));
    const auto config = ownedPath(game, L"config/iris.properties");
    if ((needIris && winpath::exists(irisPath)) || (needSodium && winpath::exists(sodiumPath)))
        return skip("Файли з такими іменами вже існують. Ігровий профіль не змінено.");
    // User choices belong to Iris. If they switched packs or disabled shaders, keep loading
    // the renderer for its settings/key bindings without reinstalling the default pack.
    const bool useDefault = !winpath::exists(config) ||
        readBounded(config, 64 * 1024).find(shader.asset.file) != std::string::npos;
    const bool packPresent = winpath::exists(packPath);
    if (useDefault && packPresent && (!winpath::is_regular_file(packPath) ||
            winpath::file_size(packPath) != shader.asset.size || sha256File(packPath) != shader.asset.sha256))
        throw CoreError("Контрольна сума Complementary Reimagined не збігається. Перемістіть змінений ZIP із shaderpacks і повторіть запуск.");

    report("runtime", "Перевіряю Iris, Sodium і Complementary Reimagined від Complementary Development.");
    auto obtain = [this](const GraphicsFile& spec) {
        auto local = fetchArtifact(spec.asset);
        if (spec.asset.role != "shaderpack") inspectJar(local, spec.asset.role, spec.version);
        return local;
    };
    // Stage and verify *all* files before exposing any of them to the game.
    fs::path irisFile, sodiumFile, shaderFile;
    if (useDefault && !packPresent) shaderFile = obtain(shader);
    if (needSodium) sodiumFile = obtain(sodium);
    if (needIris) irisFile = obtain(iris);
    checkCancelled();
    auto current = renderMods(mods);
    if (current.conflict || current.iris != existing.iris || current.sodium != existing.sodium)
        throw CoreError("Склад графічних модів змінився під час завантаження.");
    if (useDefault && !packPresent) atomicCopy(shaderFile, packPath, shader.asset.sha256, shader.asset.size, false);
    if (isolated) return {needIris, needSodium, true};

    // Manual launchers cannot receive Fabric's session list. Only add missing official files.
    bool createdSodium = false;
    try {
        if (needSodium) {
            atomicCopy(sodiumFile, sodiumPath, sodium.asset.sha256, sodium.asset.size, false);
            createdSodium = true;
        }
        if (needIris) atomicCopy(irisFile, irisPath, iris.asset.sha256, iris.asset.size, false);
    } catch (...) {
        if (createdSodium) checkedDelete(sodiumPath, sodium.asset.sha256);
        throw;
    }
    return {false, false, true};
}

struct FabricSessionFiles::State {
    WinHandle runtime, list, directory;
    WinHandle iris, sodium;
    fs::path folder;
    std::string listHash;

    ~State() {
        // Only the one-use argument list belongs to this launch. Never
        // traverse the directory or touch another mod during disposal.
        if (folder.empty()) return;
        try {
            if (list.value != INVALID_HANDLE_VALUE) {
                CloseHandle(list.value);
                list.value = INVALID_HANDLE_VALUE;
            }
            if (!listHash.empty()) checkedDelete(ownedPath(folder, L"mods.txt"), listHash);
            if (directory.value != INVALID_HANDLE_VALUE) {
                verifyHandlePath(directory.value, folder);
                FILE_DISPOSITION_INFO dispose{TRUE};
                SetFileInformationByHandle(directory.value, FileDispositionInfo, &dispose, sizeof(dispose));
            }
        } catch (...) { /* Leave occupied or changed session metadata alone. */ }
    }
};

FabricSessionFiles::FabricSessionFiles() : state_(std::make_unique<State>()) {}
FabricSessionFiles::~FabricSessionFiles() = default;

std::unique_ptr<FabricSessionFiles> Core::prepareFabricSession(const fs::path& selected,
        const Release& input, const std::string& sessionId, GraphicsPlan graphicsPlan) {
    if (!runtime_security::hexString(sessionId, 32)) throw CoreError("Invalid Fabric session identifier.");
    checkCancelled();
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    Lock instanceLock(instance);
    auto record = loadInstallation(paths_, instance);
    requireAvailable(record, instance, paths_.edition);
    auto release = verifyReleaseImpl(input.manifestBytes, input.signatureBytes, true);
    if (release.edition != paths_.edition) throw CoreError("Cannot launch a different edition.");
    validateStoredShape(record.at("current"), release);
    const auto& control = record.at("control");
    validateGrant(control.at("grant"), release);
    auto installed = ownedPath(instance, runtimeRelative(paths_.edition));
    WinHandle source(CreateFileW(winpath::io(installed).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
    if (source.value == INVALID_HANDLE_VALUE || fileIdentity(source.value, installed) != control.at("identity")
        || hashHandle(source.value) != release.runtime.sha256)
        throw CoreError("The selected installation changed before launch.");

    // The installation and the file used by Fabric must be independent:
    // no hard links, no open handle to the installed JAR after this function.
    auto cached = ownedPath(paths_.cache, fs::path(wide(release.runtime.sha256)) / wide(release.runtime.file));
    if (!winpath::exists(cached)) atomicCopy(installed, cached, release.runtime.sha256, release.runtime.size, false);
    auto files = std::unique_ptr<FabricSessionFiles>(new FabricSessionFiles);
    auto& state = *files->state_;
    state.runtime.value = CreateFileW(winpath::io(cached).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr);
    if (state.runtime.value == INVALID_HANDLE_VALUE || fileIdentity(state.runtime.value, cached) == control.at("identity")
        || winpath::file_size(cached) != release.runtime.size || hashHandle(state.runtime.value) != release.runtime.sha256)
        throw CoreError("Runtime у кеші не відповідає підписаному JAR. Перевірте інсталяцію.");

    // Match Fabric DirectoryModCandidateFinder: one level, visible regular
    // .jar files only. Other mods keep their original paths and contents.
    std::string body = utf8(cached.native()) + "\n";
    const auto mods = installed.parent_path();
    for (const auto& entry : fs::directory_iterator(winpath::io(mods))) {
        const auto name = entry.path().filename().native();
        if (name.empty() || name.front() == L'.' || !name.ends_with(L".jar") || !entry.is_regular_file()) continue;
        DWORD attributes = GetFileAttributesW(entry.path().c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES) winError("Cannot inspect a Fabric mod");
        if (attributes & FILE_ATTRIBUTE_HIDDEN) continue;
        const auto path = mods / name;
        if (sameComponent(path, installed)) continue;
        if (name.find_first_of(L"\n\r") != std::wstring::npos)
            throw CoreError("Invalid line break in a mod path.");
        body += utf8(path.native()) + "\n";
    }
    if (graphicsPlan.prepared && (graphicsPlan.addIris || graphicsPlan.addSodium)) {
        auto current = renderMods(mods);
        if (current.conflict || graphicsPlan.addIris != current.iris.empty()
                || graphicsPlan.addSodium != current.sodium.empty())
            throw CoreError("Перелік графічних модів змінився. Повторіть запуск.");
        auto append = [&](const std::string& id, WinHandle& handle) {
            const auto& spec = graphicsFile(id).asset;
            auto path = ownedPath(paths_.cache, fs::path(wide(spec.sha256)) / wide(spec.file));
            handle.value = CreateFileW(winpath::io(path).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr);
            if (handle.value == INVALID_HANDLE_VALUE || winpath::file_size(path) != spec.size
                    || hashHandle(handle.value) != spec.sha256)
                throw CoreError("Файл Iris або Sodium у кеші змінився. Повторіть перевірку.");
            verifyHandlePath(handle.value, path);
            body += utf8(path.native()) + "\n";
        };
        if (graphicsPlan.addSodium) append("sodium", state.sodium);
        if (graphicsPlan.addIris) append("iris", state.iris);
    }
    if (body.size() > 4 * 1024 * 1024) throw CoreError("Fabric mod list is too large.");
    PrivateMailbox mailbox(instance);
    auto folder = ownedPath(instance, fs::path(L".dash-loader") / (L"fabric-" + wide(sessionId)));
    if (!CreateDirectoryW(winpath::io(folder).c_str(), &mailbox.security.attributes))
        winError("Cannot create a fresh Fabric session directory");
    state.folder = folder;
    state.directory.value = CreateFileW(winpath::io(folder).c_str(), FILE_READ_ATTRIBUTES | DELETE,
        FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING,
        FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (state.directory.value == INVALID_HANDLE_VALUE) winError("Cannot pin Fabric session directory");
    verifyHandlePath(state.directory.value, folder);
    auto list = ownedPath(folder, L"mods.txt");
    {
        WinHandle output(CreateFileW(winpath::io(list).c_str(), GENERIC_WRITE, 0, &mailbox.security.attributes,
            CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr));
        DWORD written = 0;
        if (output.value == INVALID_HANDLE_VALUE || !WriteFile(output.value, body.data(), static_cast<DWORD>(body.size()),
                &written, nullptr) || written != body.size() || !FlushFileBuffers(output.value))
            winError("Cannot write Fabric mod list");
    }
    state.listHash = sha256Bytes(body);
    state.list.value = CreateFileW(winpath::io(list).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (state.list.value == INVALID_HANDLE_VALUE || hashHandle(state.list.value) != state.listHash)
        throw CoreError("Fabric mod list changed before startup.");
    verifyHandlePath(state.list.value, list);
    return files;
}

std::vector<RuntimeActionResult> Core::processRuntimeRequests() {
    Lock lock(paths_.root);
    std::vector<RuntimeActionResult> results;
    auto registry = ownedPath(paths_.root, L"installations");
    if (!winpath::exists(registry)) return results;
    for (const auto& entry : fs::directory_iterator(winpath::io(registry))) {
        if (entry.path().extension() != L".json" || !validHash(utf8(entry.path().stem().native()))) continue;
        fs::path instance;
        try {
            auto record = parseJson(readBounded(entry.path(), MetadataLimit));
            auto stored = fs::path(wide(textField(record, "instance", 32768)));
            if (!stored.is_absolute() || !sameComponent(winpath::normal(entry.path()), installationRecord(paths_, stored)))
                throw CoreError("Control record does not match the registered instance.");
            if (sameComponent(stored.filename(), L".dash-visuals") != (paths_.edition == Edition::Visuals))
                throw CoreError("Invalid product directory in installation registry.");
            instance = stored;
            auto pausePath = ownedPath(instance, L".dash-loader/pause.json");
            auto removePath = ownedPath(instance, L".dash-loader/remove.json");
            bool pause = winpath::exists(pausePath), remove = winpath::exists(removePath);
            if (!pause && !remove && !record.contains("removal")) continue;
            if (canonicalInstance(instance) != instance) throw CoreError("The registered game directory changed.");
            Lock instanceLock(instance);
            record = loadInstallation(paths_, instance);
            if (!record.contains("control") || record.value("removed", false)) throw CoreError("No active DashClient installation owns this request.");
            PrivateMailbox mailbox(instance);
            const auto& control = record.at("control");
            const auto& grant = control.at("grant");
            const auto& state = record.at("current");
            auto release = verifyReleaseImpl(textField(state, "manifest", MetadataLimit), textField(state, "signature", 8192), true);
            // Before 1.0.47 Visuals used the original Client slot. Complete only
            // its authenticated outstanding requests, under the original grant.
            const bool sharedLegacy = paths_.edition == Edition::Client && release.edition == Edition::Visuals
                && release.version == "1.0.46";
            if (release.edition != paths_.edition && !sharedLegacy)
                throw CoreError("This request belongs to another product.");
            validateStoredShape(state, release);
            validateGrant(grant, release);
            if (pause) {
                WinHandle file;
                auto request = readCommand(file, pausePath);
                authenticateCommand(request, grant, "pause");
                auto pid = processFinished(request) ? 0u : request.at("pid").get<std::uint32_t>();
                disposeHandle(file.value);
                if (pid) results.push_back({paths_.edition == Edition::Visuals ? instance.parent_path() : instance, RuntimeAction::Paused, "DashClient призупинено до завершення гри.", pid});
                log(paths_, "Runtime paused");
            }
            if (!remove && !record.contains("removal")) continue;
            WinHandle command;
            auto request = remove ? readCommand(command, removePath) : record.at("removal");
            authenticateCommand(request, grant, "remove");
            if (record.contains("removal") && request != record.at("removal"))
                throw CoreError("Removal transaction does not match the queued command.");
            // Validate the requesting process including its creation time, even
            // when the installed JAR is free. Only an exclusive handle proves
            // that the actual file, rather than a running PID, is available.
            const auto livePid = processFinished(request) ? 0u : request.at("pid").get<std::uint32_t>();

            const auto jar = ownedPath(instance, runtimeRelative(paths_.edition));
            const auto nativeJar = winpath::io(jar);
            bool alreadyAbsent = false;
            {
                WinHandle file(CreateFileW(nativeJar.c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING,
                    FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
                if (file.value == INVALID_HANDLE_VALUE) {
                    auto error = GetLastError();
                    if (error == ERROR_SHARING_VIOLATION || error == ERROR_LOCK_VIOLATION || error == ERROR_USER_MAPPED_FILE) {
                        results.push_back({paths_.edition == Edition::Visuals ? instance.parent_path() : instance, RuntimeAction::Waiting,
                            "JAR зайнятий іншою програмою. Loader повторить видалення, щойно файл звільниться.", livePid});
                        continue;
                    }
                    // The authenticated request can outlive the installed file. A
                    // missing JAR still records an explicit opt-out, never a repair.
                    if (error != ERROR_FILE_NOT_FOUND && error != ERROR_PATH_NOT_FOUND)
                        winError("Cannot lock installed Runtime for removal");
                    alreadyAbsent = true;
                } else if (fileIdentity(file.value, jar) != control.at("identity") || hashHandle(file.value) != release.runtime.sha256) {
                    throw CoreError("The original signed DashClient JAR is missing, changed or replaced.");
                }
                record["removal"] = request;
                saveInstallation(entry.path(), record);
                if (!alreadyAbsent) {
                    verifyHandlePath(file.value, jar);
                    disposeHandle(file.value);
                }
            }
            noReparse(jar);
            if (winpath::exists(jar)) throw CoreError("DashClient removal could not be verified.");
            if (remove) disposeHandle(command.value);
            record.erase("removal");
            record.erase("control");
            record["removed"] = true;
            saveInstallation(entry.path(), record);
            results.push_back({paths_.edition == Edition::Visuals ? instance.parent_path() : instance, RuntimeAction::Removed,
                livePid ? "JAR видалено з mods. Завантажені класи залишаться в пам’яті до виходу з Minecraft."
                        : "DashClient видалено з вибраного інстансу Minecraft.", livePid});
            log(paths_, alreadyAbsent ? "completed authenticated removal of already absent Runtime"
                      : livePid ? "removed verified, unlocked installation JAR during paused session"
                                 : "removed verified Runtime after process exit");
        } catch (const std::exception& error) {
            results.push_back({paths_.edition == Edition::Visuals ? instance.parent_path() : instance, RuntimeAction::Rejected, std::string("Не вдалося обробити запит DashClient. ") + error.what()});
        }
    }
    return results;
}

InstalledRuntime Core::verifyInstalled(const fs::path& selected) const {
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    InstalledRuntime result;
    result.instanceDir = paths_.edition == Edition::Visuals ? instance.parent_path() : instance;
    result.edition = paths_.edition;
    result.runtimePath = instance / runtimeRelative(paths_.edition);
    result.present = winpath::is_regular_file(result.runtimePath);
    auto record = loadInstallation(paths_, instance);
    if (record.value("removed", false)) {
        result.message = "DashClient was removed. Select Reinstall to install it again.";
        return result;
    }
    requireAvailable(record, instance, paths_.edition);
    if (record.empty()) {
        result.message = result.present ? "An unmanaged DashClient JAR is present. Verify or select a clean instance." : "DashClient is not installed in this instance.";
        return result;
    }
    auto state = record.at("current");
    auto release = verifyReleaseImpl(textField(state, "manifest", MetadataLimit), textField(state, "signature", 8192), true);
    if (release.edition != paths_.edition) throw CoreError("An older shared installation requires migration.");
    validateStoredFiles(instance, state, release);
    // Files may have been added after a successful install. Check for extra
    // copies by Fabric ID even when the managed bytes have not changed.
    const auto artifacts = allArtifacts(release);
    for (const auto& artifact : artifacts) {
        auto component = ownedPath(instance / L"mods", wide(installedFilename(artifact)));
        inspectJar(component, roleModId(artifact.role, release), artifact.role == "runtime" ? release.runtimeVersion() : "", &release);
    }
    for (const auto& entry : fs::directory_iterator(winpath::io(instance / L"mods"))) {
        checkCancelled();
        const auto filename = entry.path().filename().wstring();
        if (_wcsicmp(entry.path().extension().c_str(), L".jar") != 0 || !entry.is_regular_file()) continue;
        if (std::any_of(artifacts.begin(), artifacts.end(), [&](const Artifact& a) {
                return !_wcsicmp(filename.c_str(), wide(installedFilename(a)).c_str());
            })) continue;
        noReparse(entry.path());
        rejectForeignRuntime(entry.path(), paths_.edition);
        for (const auto& a : artifacts) {
            try { inspectJar(entry.path(), roleModId(a.role, release)); }
            catch (const CoreError&) { continue; }
            throw CoreError("Duplicate Fabric mod " + roleModId(a.role, release) + " in the selected instance. Keep only one copy.");
        }
    }
    result.edition = release.edition;
    result.version = release.runtimeVersion();
    result.sha256 = release.runtime.sha256;
    result.verified = true;
    result.canRollback = record.contains("previous") && !record["previous"].is_null();
    if (result.canRollback) {
        const auto& prior = record.at("previous").at("state");
        result.canRollback = verifyReleaseImpl(textField(prior, "manifest", MetadataLimit),
            textField(prior, "signature", 8192), true).edition == paths_.edition;
    }
    result.message = "The installed DashClient runtime and its signed manifest are verified.";
    return result;
}

InstalledRuntime Core::installRuntime(const Release& input, const fs::path& cachedJar, const fs::path& selected,
                                      bool gameRunning, bool explicitReinstall, const std::string& expectedCurrentHash) {
    if (gameRunning) throw CoreError("Close Minecraft before installing or updating DashClient.");
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    Lock instanceLock(instance);
    checkCancelled();
    auto release = verifyRelease(input.manifestBytes, input.signatureBytes);
    if (release.manifestSha256 != input.manifestSha256 || release.sequence < pinnedSequence(paths_))
        throw CoreError("A stale or modified release was rejected.");
    auto trustedState = readOrEmpty(paths_.pin());
    if (!trustedState.empty() && release.sequence == trustedState.at("sequence").get<std::uint64_t>()
        && release.manifestSha256 != trustedState.at("manifestSha256").get<std::string>())
        throw CoreError("A release sequence was reused with different metadata.");
    if (!winpath::is_regular_file(cachedJar) || winpath::file_size(cachedJar) != release.runtime.size || sha256File(cachedJar) != release.runtime.sha256)
        throw CoreError("Runtime cache failed its final integrity check.");
    inspectJar(cachedJar, roleModId("runtime", release), release.runtimeVersion(), &release);
    auto recordPath = installationRecord(paths_, instance);
    auto record = loadInstallation(paths_, instance, true);
    requireAvailable(record, instance, paths_.edition, explicitReinstall);
    // Recheck the signed source and on-disk bytes under both installation locks.
    // A download must never become an implicit install after an intervening change.
    if (!expectedCurrentHash.empty()) {
        if (explicitReinstall || !record.contains("current") || record.at("current").is_null()
            || (record.contains("pending") && !record.at("pending").is_null()))
            throw CoreError("Installation changed while downloading the recovery release.");
    }
    const bool reinstall = record.value("removed", false);
    Json old;
    bool oldUsable = false;
    if (!record.empty()) {
        if (record.contains("current") && !record["current"].is_null()) {
            old = record["current"];
            auto previousRelease = verifyReleaseImpl(textField(old, "manifest", MetadataLimit), textField(old, "signature", 8192), true);
            validateStoredShape(old, previousRelease);
        }
        // Recover a previously interrupted transaction from immutable, hash-checked backups.
        if (!reinstall && record.contains("pending") && !record["pending"].is_null()) {
            const auto pending = record.at("pending");
            const auto files = pending.at("recovery");
            auto interruptedNew = pending.at("new");
            auto interruptedRelease = verifyReleaseImpl(textField(interruptedNew, "manifest", MetadataLimit),
                textField(interruptedNew, "signature", 8192), true);
            validateStoredShape(interruptedNew, interruptedRelease);
            auto recoveryState = pending.at("recoveryState");
            if (!recoveryState.is_null()) {
                auto recoveryRelease = verifyReleaseImpl(textField(recoveryState, "manifest", MetadataLimit),
                    textField(recoveryState, "signature", 8192), true);
                validateStoredShape(recoveryState, recoveryRelease);
            }
            validateRecoveryRows(paths_, instance, files, recoveryState, interruptedNew, false);
            for (const auto& row : files) {
                auto target = ownedPath(instance / L"mods", wide(textField(row, "file", 170)));
                bool existed = row.at("existed").get<bool>();
                if (existed) {
                    auto backup = ownedPath(paths_.backups, wide(textField(row, "backup", 2048)));
                    auto hash = textField(row, "hash", 64);
                    auto bytes = integerField(row, "size", ArtifactLimit);
                    atomicCopy(backup, target, hash, bytes);
                } else if (winpath::exists(target)) {
                    checkedDelete(target, textField(row, "newHash", 64));
                }
            }
            record["current"] = recoveryState;
            record.erase("control"); // A restored JAR has a new file identity.
            if (pending.value("clearPrevious", false)) record["previous"] = nullptr;
            record["pending"] = nullptr;
            saveInstallation(recordPath, record);
            log(paths_, "recovered interrupted runtime installation");
        }
        if (record.contains("current") && !record["current"].is_null()) {
            old = record["current"];
            auto previousRelease = verifyReleaseImpl(textField(old, "manifest", MetadataLimit), textField(old, "signature", 8192), true);
            validateStoredShape(old, previousRelease);
            try { validateStoredFiles(instance, old, previousRelease); oldUsable = true; }
            catch (const CoreError&) { oldUsable = false; }
            if (previousRelease.edition != release.edition) {
                // Only DashClient may reclaim its original slot from the signed,
                // pre-isolation Visuals build. Never replace an unknown file.
                if (release.edition != Edition::Client || previousRelease.version != "1.0.46")
                    throw CoreError("Installation record belongs to another product.");
                const auto path = ownedPath(instance, runtimeRelative(Edition::Client));
                if (winpath::exists(path)) {
                    if (!oldUsable) throw CoreError("Unverified legacy installation. The existing JAR was preserved.");
                    if (record.contains("control")) {
                        WinHandle active(CreateFileW(winpath::io(path).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                            OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
                        if (active.value == INVALID_HANDLE_VALUE || fileIdentity(active.value, path) != record.at("control").at("identity"))
                            throw CoreError("Legacy JAR identity changed. The file was preserved.");
                    }
                }
            }
            InstalledRuntime source;
            source.verified = oldUsable;
            source.version = previousRelease.runtimeVersion();
            source.sha256 = previousRelease.runtime.sha256;
            if (!expectedCurrentHash.empty() &&
                (source.sha256 != expectedCurrentHash || !release.canRecover(source)))
                throw CoreError("The installed Runtime is not eligible for this recovery release.");
            if (release.isRecovery() && !reinstall && versionParts(source.version) > versionParts(release.runtimeVersion())
                && !release.canRecover(source))
                throw CoreError("Cannot replace an unverified or unrelated newer Runtime.");
        }
    }
    winpath::create_directories(instance / L"mods");
    noReparse(instance / L"mods");
    std::vector<Artifact> artifacts = allArtifacts(release);
    std::map<std::string, fs::path> sources{{"runtime", cachedJar}};
    for (const auto& artifact : release.dependencies) {
        checkCancelled();
        auto target = ownedPath(instance / L"mods", wide(artifact.file));
        if (reinstall && winpath::exists(target)) {
            if (winpath::file_size(target) != artifact.size || sha256File(target) != artifact.sha256)
                throw CoreError("Reinstall cannot overwrite an existing, different dependency.");
            sources[artifact.role] = target;
        } else {
            sources[artifact.role] = fetchArtifact(artifact);
        }
        inspectJar(sources[artifact.role], roleModId(artifact.role, release), {}, &release);
    }

    // Exact known module identities are checked in the selected mods directory only.
    for (const auto& entry : fs::directory_iterator(winpath::io(instance / L"mods"))) {
        if (!entry.is_regular_file() || _wcsicmp(entry.path().extension().c_str(), L".jar") != 0) continue;
        noReparse(entry.path());
        rejectForeignRuntime(entry.path(), paths_.edition);
        for (const auto& artifact : artifacts) {
            bool sameId = false;
            try { inspectJar(entry.path(), roleModId(artifact.role, release)); sameId = true; }
            catch (const CoreError&) {}
            if (!sameId) continue;
            auto filename = utf8(entry.path().filename().native());
            auto expected = installedFilename(artifact);
            auto currentHash = sha256File(entry.path());
            if (filename != expected) {
                if (reinstall || old.is_null() || !tracked(old, filename, currentHash))
                    throw CoreError("Another " + artifact.role + " JAR is already installed. Select a dedicated instance or resolve this duplicate in its launcher.");
            } else if (!old.is_null() && trackedName(old, filename)) {
                continue;
            } else if (currentHash != artifact.sha256) {
                throw CoreError("The destination contains an unowned component with a different hash.");
            }
        }
    }
    Json files = Json::array();
    for (const auto& artifact : artifacts) {
        files.push_back(Json{{"role", artifact.role}, {"file", installedFilename(artifact)}, {"sha256", artifact.sha256}, {"size", artifact.size}});
    }
    Json next = signedState(release, files);
    if (reinstall) {
        // Explicit reinstallation is additive only. Never restore old backups,
        // replace an existing dependency, or clobber a late-arriving JAR.
        PrivateMailbox mailbox(instance);
        const auto target = ownedPath(instance, runtimeRelative(paths_.edition));
        for (const auto& dependency : release.dependencies) {
            auto destination = ownedPath(instance / L"mods", wide(dependency.file));
            if (sources.at(dependency.role) == destination) continue;
            checkCancelled();
            requireAvailable(record, instance, paths_.edition, true);
            atomicCopy(sources.at(dependency.role), destination, dependency.sha256, dependency.size, false);
        }
        checkCancelled();
        report("installing", "Installing " + release.runtime.file);
        requireAvailable(record, instance, paths_.edition, true);
        if (!winpath::exists(target)) {
            atomicCopy(cachedJar, target, release.runtime.sha256, release.runtime.size, false,
                [&](HANDLE staged, const fs::path& path) {
                    record["pending"] = Json{{"reinstallIdentity", fileIdentity(staged, path)},
                        {"manifestSha256", release.manifestSha256}};
                    saveInstallation(recordPath, record);
                });
        }
        const auto& pending = record.at("pending");
        if (textField(pending, "manifestSha256") != release.manifestSha256)
            throw CoreError("Interrupted reinstallation belongs to another release.");
        validateStoredFiles(instance, next, release);
        bindControl(record, instance, release);
        const auto& installed = record.at("control").at("identity");
        // An NTFS rename may inherit the previous creation time. The volume
        // and file index must match the staged file across this one rename.
        for (auto key : {"volume", "indexHigh", "indexLow"}) {
            if (installed.at(key) != pending.at("reinstallIdentity").at(key))
                throw CoreError("A different JAR appeared during reinstallation.");
        }
        record["pending"] = nullptr;
        record["current"] = next;
        record["previous"] = nullptr;
        record.erase("removed");
        saveInstallation(recordPath, record);
        publishControl(record, instance);
        log(paths_, "explicitly reinstalled runtime " + release.runtimeVersion());
        return verifyInstalled(selected);
    }
    if (!old.is_null() && old.value("manifestSha256", "") == release.manifestSha256) {
        bool intact = true;
        try { validateStoredFiles(instance, old, release); } catch (const CoreError&) { intact = false; }
        if (intact) {
            ensureControl(selected);
            return verifyInstalled(selected);
        }
    }

    // Prepare a complete rollback set before the first modification to mods.
    std::map<std::string, std::string> newHashes;
    for (const auto& row : files) newHashes[row.at("file").get<std::string>()] = row.at("sha256").get<std::string>();
    std::set<std::string> affected;
    for (const auto& [name, unused] : newHashes) affected.insert(name);
    if (!old.is_null() && old.contains("files")) {
        for (const auto& row : old["files"]) affected.insert(textField(row, "file", 170));
    }
    std::string operation = randomId();
    fs::path backupDirectory = paths_.backups / wide(pathKey(instance)) / wide(operation);
    winpath::create_directories(backupDirectory);
    Json recovery = Json::array();
    for (const auto& name : affected) {
        auto target = ownedPath(instance / L"mods", wide(name));
        Json row{{"file", name}, {"existed", winpath::exists(target)}};
        if (winpath::exists(target)) {
            auto hash = sha256File(target);
            if (!old.is_null() && !trackedName(old, name) && (!newHashes.contains(name) || newHashes[name] != hash))
                throw CoreError("A previously installed component changed. Restore it through its original launcher before updating.");
            if (old.is_null() && (!newHashes.contains(name) || newHashes[name] != hash))
                throw CoreError("Installation would overwrite an unowned file.");
            if (!availableExclusive(target)) throw CoreError("An installed component is in use. Close Minecraft.");
            auto backup = ownedPath(backupDirectory, wide(name));
            auto bytes = winpath::file_size(target);
            atomicCopy(target, backup, hash, bytes);
            row["hash"] = hash;
            row["size"] = bytes;
            row["backup"] = utf8(backup.lexically_relative(paths_.backups).generic_wstring());
        } else {
            row["newHash"] = newHashes.at(name);
        }
        recovery.push_back(row);
    }
    if (record.empty()) record = Json{{"schema", 1}, {"instance", utf8(instance.native())}, {"current", nullptr}, {"previous", nullptr}};
    requireAvailable(record, instance, paths_.edition, explicitReinstall);
    PrivateMailbox mailbox(instance);
    auto recoveryRecord = record;
    record["pending"] = Json{{"operation", operation}, {"recovery", recovery}, {"new", next},
        {"recoveryState", old}, {"clearPrevious", false}};
    saveInstallation(recordPath, record);
    try {
        for (const auto& artifact : artifacts) {
            checkCancelled();
            report("installing", "Installing " + artifact.file);
            requireAvailable(record, instance, paths_.edition, explicitReinstall);
            atomicCopy(sources.at(artifact.role), ownedPath(instance / L"mods", wide(installedFilename(artifact))), artifact.sha256, artifact.size);
        }
        if (!old.is_null() && old.contains("files")) {
            for (const auto& row : old["files"]) {
                auto name = textField(row, "file", 170);
                if (!newHashes.contains(name)) checkedDelete(ownedPath(instance / L"mods", wide(name)), textField(row, "sha256", 64));
            }
        }
        validateStoredFiles(instance, next, release);
        if (oldUsable) {
            record["previous"] = Json{{"state", old}, {"recovery", recovery}};
        } else if (record.contains("previous")) {
            record["previous"] = nullptr;
        }
        record["current"] = next;
        record["pending"] = nullptr;
        record.erase("removed");
        bindControl(record, instance, release);
        saveInstallation(recordPath, record);
        log(paths_, "installed runtime " + release.runtimeVersion());
    } catch (...) {
        bool recovered = true;
        for (const auto& row : recovery) {
            try {
                auto target = ownedPath(instance / L"mods", wide(textField(row, "file", 170)));
                if (row.at("existed").get<bool>()) {
                    atomicCopy(ownedPath(paths_.backups, wide(textField(row, "backup", 2048))), target,
                        textField(row, "hash", 64), integerField(row, "size", ArtifactLimit));
                } else if (winpath::exists(target)) {
                    checkedDelete(target, textField(row, "newHash", 64));
                }
            } catch (...) { recovered = false; }
        }
        if (recovered) {
            recoveryRecord.erase("control");
            recoveryRecord["pending"] = nullptr;
            saveInstallation(recordPath, recoveryRecord);
        }
        log(paths_, recovered ? "installation failed; previous files restored" : "installation interrupted; recovery journal retained");
        throw;
    }
    publishControl(record, instance);
    return verifyInstalled(selected);
}

InstalledRuntime Core::rollback(const fs::path& selected, bool gameRunning) {
    if (gameRunning) throw CoreError("Close Minecraft before rolling back DashClient.");
    Lock lock(paths_.root);
    auto instance = productDirectory(selected, paths_.edition);
    Lock instanceLock(instance);
    auto record = loadInstallation(paths_, instance);
    requireAvailable(record, instance, paths_.edition);
    if (record.empty() || !record.contains("previous") || record["previous"].is_null()) throw CoreError("No previous verified runtime is available.");
    auto current = record.at("current");
    auto currentRelease = verifyReleaseImpl(textField(current, "manifest", MetadataLimit), textField(current, "signature", 8192), true);
    validateStoredFiles(instance, current, currentRelease);
    auto previous = record.at("previous").at("state");
    auto previousRelease = verifyReleaseImpl(textField(previous, "manifest", MetadataLimit), textField(previous, "signature", 8192), true);
    if (currentRelease.edition != paths_.edition || previousRelease.edition != paths_.edition)
        throw CoreError("Cannot restore a different product into this installation.");
    validateStoredShape(previous, previousRelease);
    auto recovery = record.at("previous").at("recovery");
    validateRecoveryRows(paths_, instance, recovery, previous, current, true);
    // Verify every backup before changing any installed file.
    for (const auto& row : recovery) {
        auto destination = ownedPath(instance / L"mods", wide(textField(row, "file", 170)));
        if (winpath::exists(destination) && !availableExclusive(destination)) throw CoreError("An installed component is in use.");
        if (row.at("existed").get<bool>()) {
            auto source = ownedPath(paths_.backups, wide(textField(row, "backup", 2048)));
            if (!winpath::is_regular_file(source) || winpath::file_size(source) != integerField(row, "size", ArtifactLimit)
                || sha256File(source) != textField(row, "hash", 64)) throw CoreError("Rollback backup failed integrity verification.");
        }
    }
    requireAvailable(record, instance, paths_.edition);
    PrivateMailbox mailbox(instance);
    record["pending"] = Json{{"operation", randomId()}, {"recovery", recovery}, {"new", current},
        {"recoveryState", previous}, {"clearPrevious", true}};
    saveInstallation(installationRecord(paths_, instance), record);
    for (const auto& row : recovery) {
        auto destination = ownedPath(instance / L"mods", wide(textField(row, "file", 170)));
        if (row.at("existed").get<bool>()) {
            atomicCopy(ownedPath(paths_.backups, wide(textField(row, "backup", 2048))), destination,
                textField(row, "hash", 64), integerField(row, "size", ArtifactLimit));
        } else if (winpath::exists(destination)) {
            checkedDelete(destination, textField(row, "newHash", 64));
        }
    }
    validateStoredFiles(instance, previous, previousRelease);
    record["current"] = previous;
    record["previous"] = nullptr;
    record["pending"] = nullptr;
    bindControl(record, instance, previousRelease);
    saveInstallation(installationRecord(paths_, instance), record);
    publishControl(record, instance);
    log(paths_, "restored previous verified runtime " + previousRelease.version);
    return verifyInstalled(selected);
}

CleanupPlan Core::previewCleanup() const {
    Lock lock(paths_.root);
    CleanupPlan plan;
    auto registry = readOrEmpty(paths_.root / L"temporary-ownership.json");
    if (registry.empty()) return plan;
    if (registry.value("schema", 0) != 1 || !registry.contains("files") || !registry["files"].is_object())
        throw CoreError("Invalid temporary-file ownership registry.");
    for (auto it = registry["files"].begin(); it != registry["files"].end(); ++it) {
        try {
            auto path = ownedPath(paths_.root, wide(it.key()));
            auto category = textField(it.value(), "category", 24);
            auto id = textField(it.value(), "id", 80);
            if (!allowedTemporary(paths_, path, category) || !winpath::is_regular_file(path)) continue;
            WinHandle handle(CreateFileW(winpath::io(path).c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING,
                FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
            if (handle.value == INVALID_HANDLE_VALUE) continue;
            verifyHandlePath(handle.value, path);
            BY_HANDLE_FILE_INFORMATION identity{};
            LARGE_INTEGER length{};
            if (!GetFileInformationByHandle(handle.value, &identity) || !GetFileSizeEx(handle.value, &length)) continue;
            std::uint64_t bytes = static_cast<std::uint64_t>(length.QuadPart);
            auto hash = hashHandle(handle.value);
            plan.entries.push_back({path, category, bytes, hash, id, identity.dwVolumeSerialNumber,
                identity.nFileIndexHigh, identity.nFileIndexLow});
            plan.totalBytes += bytes;
        } catch (const std::exception&) {
            // Invalid, linked, active, and out-of-scope files are never selected for deletion.
        }
    }
    return plan;
}

CleanupResult Core::clean(const CleanupPlan& confirmedPlan) {
    Lock lock(paths_.root);
    CleanupResult result;
    auto registry = readOrEmpty(paths_.root / L"temporary-ownership.json");
    if (registry.empty()) return result;
    if (registry.value("schema", 0) != 1 || !registry.contains("files") || !registry["files"].is_object())
        throw CoreError("Invalid temporary-file ownership registry.");
    for (const auto& entry : confirmedPlan.entries) {
        checkCancelled();
        try {
            auto relative = entry.path.lexically_relative(paths_.root);
            auto path = ownedPath(paths_.root, relative);
            std::string key = utf8(relative.generic_wstring());
            if (!allowedTemporary(paths_, path, entry.category) || !registry["files"].contains(key))
                throw CoreError("File ownership is not confirmed.");
            auto row = registry["files"][key];
            if (textField(row, "id", 80) != entry.ownershipId || textField(row, "category", 24) != entry.category)
                throw CoreError("File ownership changed after preview.");
            WinHandle file(CreateFileW(winpath::io(path).c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING,
                FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr));
            if (file.value == INVALID_HANDLE_VALUE) throw CoreError("File is active or unavailable.");
            verifyHandlePath(file.value, path);
            BY_HANDLE_FILE_INFORMATION identity{};
            if (!GetFileInformationByHandle(file.value, &identity)
                || identity.dwVolumeSerialNumber != entry.volumeSerial
                || identity.nFileIndexHigh != entry.fileIndexHigh || identity.nFileIndexLow != entry.fileIndexLow)
                throw CoreError("File identity changed after cleanup preview.");
            FILE_ATTRIBUTE_TAG_INFO attributes{};
            LARGE_INTEGER bytes{};
            if (!GetFileInformationByHandleEx(file.value, FileAttributeTagInfo, &attributes, sizeof(attributes))
                || attributes.FileAttributes & (FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_DIRECTORY)
                || !GetFileSizeEx(file.value, &bytes) || static_cast<std::uint64_t>(bytes.QuadPart) != entry.bytes
                || hashHandle(file.value) != entry.sha256) throw CoreError("File changed after cleanup preview.");
            FILE_DISPOSITION_INFO disposition{TRUE};
            if (!SetFileInformationByHandle(file.value, FileDispositionInfo, &disposition, sizeof(disposition)))
                throw CoreError("Windows refused file deletion.");
            CloseHandle(file.value); file.value = INVALID_HANDLE_VALUE;
            registry["files"].erase(key);
            ++result.deletedFiles;
            result.deletedBytes += entry.bytes;
        } catch (const std::exception& error) {
            result.skipped.push_back(utf8(entry.path.filename().native()) + ": " + error.what());
        }
    }
    writeAtomic(paths_.root / L"temporary-ownership.json", registry.dump(2));
    log(paths_, "cleanup removed " + std::to_string(result.deletedFiles) + " owned temporary files");
    return result;
}

} // namespace dash

