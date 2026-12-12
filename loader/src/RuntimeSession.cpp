#include "dash/RuntimeSession.h"

#include <windows.h>
#include <aclapi.h>
#include <sddl.h>
#include <bcrypt.h>
#include <wincrypt.h>
#include <nlohmann/json.hpp>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cwctype>
#include <set>
#include <thread>

namespace dash {
namespace {
using Json = nlohmann::json;
constexpr DWORD LineLimit = 8192;
constexpr auto PeerTimeout = std::chrono::seconds(10);
using Clock = std::chrono::steady_clock;

struct Handle {
    HANDLE value = INVALID_HANDLE_VALUE;
    explicit Handle(HANDLE v = INVALID_HANDLE_VALUE) : value(v) {}
    ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); }
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
};

[[noreturn]] void failure(const char* text) {
    throw CoreError(std::string(text) + " (Windows " + std::to_string(GetLastError()) + ").");
}
std::wstring wide(const std::string& value) {
    int count = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0);
    if (!count || value.find('\0') != std::string::npos) throw CoreError("Invalid runtime UTF-8 text.");
    std::wstring result(count, L'\0');
    if (!MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), count)) failure("Cannot decode runtime text");
    return result;
}
std::string utf8(const std::wstring& value) {
    int count = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), nullptr, 0, nullptr, nullptr);
    if (!count) throw CoreError("Invalid runtime Windows path.");
    std::string result(count, '\0');
    if (!WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value.data(), static_cast<int>(value.size()), result.data(), count, nullptr, nullptr)) failure("Cannot encode runtime path");
    return result;
}
bool hexString(const std::string& value, std::size_t length) {
    return value.size() == length && std::all_of(value.begin(), value.end(), [](unsigned char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'); });
}
std::string hex(const unsigned char* bytes, std::size_t length) {
    constexpr char digits[] = "0123456789abcdef";
    std::string result;
    result.reserve(length * 2);
    for (std::size_t i = 0; i < length; ++i) { result += digits[bytes[i] >> 4]; result += digits[bytes[i] & 15]; }
    return result;
}
std::string randomHex(std::size_t length) {
    std::array<unsigned char, 32> bytes{};
    if (length > bytes.size() || BCryptGenRandom(nullptr, bytes.data(), static_cast<ULONG>(length), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0) throw CoreError("Secure runtime-session random generator failed.");
    auto result = hex(bytes.data(), length);
    SecureZeroMemory(bytes.data(), bytes.size());
    return result;
}
std::vector<unsigned char> userSid(HANDLE process = GetCurrentProcess()) {
    Handle token;
    if (!OpenProcessToken(process, TOKEN_QUERY, &token.value)) failure("Cannot inspect runtime process user");
    DWORD count = 0;
    GetTokenInformation(token.value, TokenUser, nullptr, 0, &count);
    if (!count || count > 65536) throw CoreError("Invalid runtime process token.");
    std::vector<unsigned char> data(count);
    if (!GetTokenInformation(token.value, TokenUser, data.data(), count, &count)) failure("Cannot inspect runtime process token");
    auto sid = reinterpret_cast<TOKEN_USER*>(data.data())->User.Sid;
    std::vector<unsigned char> result(GetLengthSid(sid));
    if (!CopySid(static_cast<DWORD>(result.size()), result.data(), sid)) failure("Cannot copy runtime user identity");
    return result;
}
struct PrivateSecurity {
    std::vector<unsigned char> sid = userSid();
    PSECURITY_DESCRIPTOR descriptor = nullptr;
    SECURITY_ATTRIBUTES attributes{sizeof(SECURITY_ATTRIBUTES), nullptr, FALSE};
    PrivateSecurity() {
        LPWSTR text = nullptr;
        if (!ConvertSidToStringSidW(sid.data(), &text)) failure("Cannot encode runtime user identity");
        std::wstring sddl = L"O:" + std::wstring(text) + L"D:P(A;;FA;;;SY)(A;;FA;;;" + std::wstring(text) + L")";
        LocalFree(text);
        if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl.c_str(), SDDL_REVISION_1, &descriptor, nullptr)) failure("Cannot create private runtime permissions");
        attributes.lpSecurityDescriptor = descriptor;
    }
    ~PrivateSecurity() { if (descriptor) LocalFree(descriptor); }
};
void noReparse(const fs::path& path) {
    fs::path current;
    for (const auto& component : fs::absolute(path).lexically_normal()) {
        current /= component;
        DWORD attributes = GetFileAttributesW(current.c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES) {
            DWORD error = GetLastError();
            if (error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND) continue;
            failure("Cannot inspect runtime session path");
        }
        if (attributes & FILE_ATTRIBUTE_REPARSE_POINT) throw CoreError("Runtime sessions cannot use linked or reparse paths.");
    }
}
std::wstring finalPath(HANDLE handle) {
    DWORD count = GetFinalPathNameByHandleW(handle, nullptr, 0, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (!count || count > 32768) failure("Cannot canonicalize runtime session path");
    std::wstring result(count, L'\0');
    DWORD used = GetFinalPathNameByHandleW(handle, result.data(), count, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (!used || used >= count) failure("Cannot canonicalize runtime session path");
    result.resize(used);
    if (result.rfind(L"\\\\?\\UNC\\", 0) == 0) result = L"\\\\" + result.substr(8);
    else if (result.rfind(L"\\\\?\\", 0) == 0) result.erase(0, 4);
    return fs::path(result).lexically_normal().native();
}
fs::path canonicalDirectory(const fs::path& path) {
    noReparse(path);
    Handle directory(CreateFileW(path.c_str(), FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
    if (directory.value == INVALID_HANDLE_VALUE) failure("Cannot open runtime game directory");
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(directory.value, &info) || !(info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)
        || (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT)) throw CoreError("Invalid runtime game directory.");
    auto result = fs::path(finalPath(directory.value));
    noReparse(path);
    return result;
}
void requirePrivate(HANDLE handle, const std::vector<unsigned char>& sid) {
    PSID owner = nullptr;
    PACL dacl = nullptr;
    PSECURITY_DESCRIPTOR descriptor = nullptr;
    DWORD error = GetSecurityInfo(handle, SE_FILE_OBJECT, OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION, &owner, nullptr, &dacl, nullptr, &descriptor);
    if (error != ERROR_SUCCESS) { SetLastError(error); failure("Cannot inspect private runtime permissions"); }
    struct Release { PSECURITY_DESCRIPTOR value; ~Release() { LocalFree(value); } } release{descriptor};
    SECURITY_DESCRIPTOR_CONTROL control{};
    DWORD revision = 0;
    if (!owner || !EqualSid(owner, const_cast<unsigned char*>(sid.data())) || !dacl || !IsValidAcl(dacl)
        || !GetSecurityDescriptorControl(descriptor, &control, &revision) || !(control & SE_DACL_PROTECTED))
        throw CoreError("Runtime session permissions are not private to the current user.");
    std::array<unsigned char, SECURITY_MAX_SID_SIZE> systemSid{};
    DWORD systemBytes = static_cast<DWORD>(systemSid.size());
    if (!CreateWellKnownSid(WinLocalSystemSid, nullptr, systemSid.data(), &systemBytes)) failure("Cannot inspect SYSTEM identity");
    bool userAllowed = false;
    for (DWORD index = 0; index < dacl->AceCount; ++index) {
        void* raw = nullptr;
        if (!GetAce(dacl, index, &raw)) failure("Cannot inspect runtime permissions");
        auto ace = static_cast<ACCESS_ALLOWED_ACE*>(raw);
        if (ace->Header.AceType != ACCESS_ALLOWED_ACE_TYPE || (ace->Header.AceFlags & INHERITED_ACE)) throw CoreError("Unexpected runtime session permission entry.");
        auto allowedSid = reinterpret_cast<PSID>(&ace->SidStart);
        if (EqualSid(allowedSid, const_cast<unsigned char*>(sid.data()))) userAllowed = true;
        else if (!EqualSid(allowedSid, systemSid.data())) throw CoreError("Runtime session is accessible to an unrelated user.");
    }
    if (!userAllowed) throw CoreError("Runtime session has no current-user permission.");
}
Json parse(const std::string& value) {
    if (value.empty() || value.size() > LineLimit || value.find('\0') != std::string::npos) throw CoreError("Invalid runtime receipt size.");
    std::vector<std::set<std::string>> objects;
    try {
        return Json::parse(value, [&objects](int depth, Json::parse_event_t event, Json& entry) {
            if (depth > 8) throw CoreError("Runtime receipt nesting limit exceeded.");
            if (event == Json::parse_event_t::object_start) objects.emplace_back();
            if (event == Json::parse_event_t::key && (objects.empty() || !objects.back().insert(entry.get<std::string>()).second)) throw CoreError("Duplicate runtime receipt field.");
            if (event == Json::parse_event_t::object_end) objects.pop_back();
            return true;
        });
    } catch (const CoreError&) { throw; }
    catch (const Json::exception&) { throw CoreError("Invalid runtime receipt JSON."); }
}
void fields(const Json& value, std::initializer_list<const char*> names) {
    if (!value.is_object() || value.size() != names.size()) throw CoreError("Unexpected runtime receipt fields.");
    for (auto name : names) if (!value.contains(name)) throw CoreError("Missing runtime receipt field.");
}
std::string text(const Json& value, const char* key, std::size_t max = 256) {
    if (!value.contains(key) || !value[key].is_string()) throw CoreError("Missing runtime receipt text.");
    auto result = value[key].get<std::string>();
    if (result.empty() || result.size() > max || result.find('\0') != std::string::npos) throw CoreError("Invalid runtime receipt text.");
    wide(result);
    return result;
}
std::uint64_t number(const Json& value, const char* key, std::uint64_t max) {
    if (!value.contains(key) || !value[key].is_number_unsigned()) throw CoreError("Invalid runtime receipt number.");
    auto result = value[key].get<std::uint64_t>();
    if (result > max) throw CoreError("Runtime receipt number exceeds its bound.");
    return result;
}
std::array<unsigned, 3> version(const std::string& value) {
    std::array<unsigned, 3> result{};
    std::size_t start = 0;
    for (std::size_t index = 0; index < result.size(); ++index) {
        auto end = value.find('.', start);
        if ((index < 2) != (end != std::string::npos)) throw CoreError("Invalid Fabric version in runtime receipt.");
        if (end == std::string::npos) end = value.size();
        if (end <= start || end - start > 6) throw CoreError("Invalid Fabric version in runtime receipt.");
        for (std::size_t pos = start; pos < end; ++pos) {
            if (value[pos] < '0' || value[pos] > '9') throw CoreError("Invalid Fabric version in runtime receipt.");
            result[index] = result[index] * 10 + value[pos] - '0';
        }
        start = end + 1;
    }
    return result;
}
std::uint64_t unixTime() {
    return static_cast<std::uint64_t>(std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count());
}
std::uint64_t fileTime(const FILETIME& time) { return (static_cast<std::uint64_t>(time.dwHighDateTime) << 32) | time.dwLowDateTime; }
bool alive(DWORD pid) {
    Handle process(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, pid));
    return process.value != INVALID_HANDLE_VALUE && process.value && WaitForSingleObject(process.value, 0) == WAIT_TIMEOUT;
}
void verifyPeer(HANDLE pipe, DWORD reportedPid, std::uint64_t earliest, const std::vector<unsigned char>& expectedSid) {
    ULONG actualPid = 0;
    if (!GetNamedPipeClientProcessId(pipe, &actualPid) || !actualPid || actualPid != reportedPid) throw CoreError("Runtime receipt process identity mismatch.");
    Handle process(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, actualPid));
    if (!process.value || process.value == INVALID_HANDLE_VALUE || WaitForSingleObject(process.value, 0) != WAIT_TIMEOUT) throw CoreError("Runtime receipt process has exited.");
    auto actualSid = userSid(process.value);
    if (!EqualSid(actualSid.data(), const_cast<unsigned char*>(expectedSid.data()))) throw CoreError("Runtime process belongs to another user.");
    std::wstring image(32768, L'\0');
    DWORD chars = static_cast<DWORD>(image.size());
    if (!QueryFullProcessImageNameW(process.value, 0, image.data(), &chars)) failure("Cannot inspect runtime process image");
    image.resize(chars);
    auto executable = fs::path(image).filename().native();
    if (_wcsicmp(executable.c_str(), L"java.exe") != 0 && _wcsicmp(executable.c_str(), L"javaw.exe") != 0) throw CoreError("Runtime receipt did not originate from a Java executable.");
    USHORT processMachine = 0, nativeMachine = 0;
    if (!IsWow64Process2(process.value, &processMachine, &nativeMachine)
        || !((processMachine == IMAGE_FILE_MACHINE_UNKNOWN && nativeMachine == IMAGE_FILE_MACHINE_AMD64) || processMachine == IMAGE_FILE_MACHINE_AMD64))
        throw CoreError("Runtime receipt did not originate from an x64 JVM.");
    FILETIME created{}, exited{}, kernel{}, user{};
    if (!GetProcessTimes(process.value, &created, &exited, &kernel, &user) || fileTime(created) < earliest)
        throw CoreError("Runtime process predates this launch session.");
}
std::string hmac(const std::string& secret, const std::string& value) {
    std::array<unsigned char, 32> key{}, digest{};
    for (std::size_t i = 0; i < key.size(); ++i) {
        auto nibble = [](char c) { return c <= '9' ? c - '0' : c - 'a' + 10; };
        key[i] = static_cast<unsigned char>((nibble(secret[i * 2]) << 4) | nibble(secret[i * 2 + 1]));
    }
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    BCRYPT_HASH_HANDLE hash = nullptr;
    NTSTATUS status = BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, BCRYPT_ALG_HANDLE_HMAC_FLAG);
    if (status >= 0) status = BCryptCreateHash(algorithm, &hash, nullptr, 0, key.data(), static_cast<ULONG>(key.size()), 0);
    if (status >= 0) status = BCryptHashData(hash, reinterpret_cast<PUCHAR>(const_cast<char*>(value.data())), static_cast<ULONG>(value.size()), 0);
    if (status >= 0) status = BCryptFinishHash(hash, digest.data(), static_cast<ULONG>(digest.size()), 0);
    if (hash) BCryptDestroyHash(hash);
    if (algorithm) BCryptCloseAlgorithmProvider(algorithm, 0);
    SecureZeroMemory(key.data(), key.size());
    if (status < 0) throw CoreError("Runtime HMAC verification failed.");
    return hex(digest.data(), digest.size());
}
bool constantEqual(const std::string& left, const std::string& right) {
    if (left.size() != right.size()) return false;
    unsigned difference = 0;
    for (std::size_t i = 0; i < left.size(); ++i) difference |= static_cast<unsigned char>(left[i]) ^ static_cast<unsigned char>(right[i]);
    return difference == 0;
}
std::string decodeBase64(const std::string& value) {
    if (value.empty() || value.size() > LineLimit || value.size() % 4 != 0
        || value.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=") != std::string::npos)
        throw CoreError("Invalid base64 runtime receipt.");
    DWORD count = 0;
    if (!CryptStringToBinaryA(value.data(), static_cast<DWORD>(value.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_STRICT, nullptr, &count, nullptr, nullptr)
        || !count || count > 6144) throw CoreError("Invalid base64 runtime receipt size.");
    std::string result(count, '\0');
    if (!CryptStringToBinaryA(value.data(), static_cast<DWORD>(value.size()), CRYPT_STRING_BASE64 | CRYPT_STRING_STRICT,
        reinterpret_cast<BYTE*>(result.data()), &count, nullptr, nullptr)) throw CoreError("Cannot decode runtime receipt.");
    result.resize(count);
    return result;
}
void checkWait(Clock::time_point deadline, const Cancellation& cancellation) {
    if (cancellation && cancellation()) throw CoreError("Runtime initialization wait cancelled.");
    if (Clock::now() >= deadline) throw CoreError("Runtime initialization was not confirmed before timeout.");
}
DWORD finishIo(HANDLE handle, OVERLAPPED& overlapped, Clock::time_point deadline, const Cancellation& cancellation) {
    try {
        for (;;) {
            checkWait(deadline, cancellation);
            DWORD status = WaitForSingleObject(overlapped.hEvent, 50);
            if (status == WAIT_OBJECT_0) break;
            if (status != WAIT_TIMEOUT) failure("Runtime pipe wait failed");
        }
        DWORD bytes = 0;
        if (!GetOverlappedResult(handle, &overlapped, &bytes, FALSE)) failure("Runtime pipe operation failed");
        return bytes;
    } catch (...) {
        CancelIoEx(handle, &overlapped);
        // OVERLAPPED and its event must outlive the cancelled kernel operation.
        WaitForSingleObject(overlapped.hEvent, INFINITE);
        throw;
    }
}
void writeLine(HANDLE pipe, const std::string& line, Clock::time_point deadline, const Cancellation& cancellation) {
    if (line.empty() || line.size() > LineLimit) throw CoreError("Runtime challenge exceeds protocol size.");
    Handle event(CreateEventW(nullptr, TRUE, FALSE, nullptr));
    if (!event.value) failure("Cannot create runtime pipe event");
    OVERLAPPED operation{}; operation.hEvent = event.value;
    DWORD bytes = 0;
    if (!WriteFile(pipe, line.data(), static_cast<DWORD>(line.size()), &bytes, &operation)) {
        if (GetLastError() != ERROR_IO_PENDING) failure("Cannot write runtime challenge");
        bytes = finishIo(pipe, operation, deadline, cancellation);
    }
    if (bytes != line.size()) throw CoreError("Runtime challenge was truncated.");
}
std::string readLine(HANDLE pipe, Clock::time_point deadline, const Cancellation& cancellation) {
    std::string result;
    std::array<char, 1024> buffer{};
    for (;;) {
        checkWait(deadline, cancellation);
        Handle event(CreateEventW(nullptr, TRUE, FALSE, nullptr));
        if (!event.value) failure("Cannot create runtime pipe event");
        OVERLAPPED operation{}; operation.hEvent = event.value;
        DWORD count = 0;
        if (!ReadFile(pipe, buffer.data(), static_cast<DWORD>(buffer.size()), &count, &operation)) {
            if (GetLastError() != ERROR_IO_PENDING) failure("Cannot read runtime receipt");
            count = finishIo(pipe, operation, deadline, cancellation);
        }
        if (!count || result.size() + count > LineLimit) throw CoreError("Runtime receipt is empty or exceeds protocol size.");
        result.append(buffer.data(), count);
        auto newline = result.find('\n');
        if (newline != std::string::npos) {
            if (newline + 1 != result.size()) throw CoreError("Runtime receipt contains extra protocol data.");
            result.pop_back();
            return result;
        }
    }
}
} // namespace

struct RuntimeSession::Impl {
    RuntimeExpectation expected;
    PrivateSecurity security;
    Handle pipe;
    fs::path intent;
    std::string id = randomHex(16);
    std::string secret = randomHex(32);
    std::string intentHash;
    std::uint64_t earliest = 0;
    std::uint64_t expires = unixTime() + 600;
    std::atomic_flag waited = ATOMIC_FLAG_INIT;

    explicit Impl(RuntimeExpectation expectation) : expected(std::move(expectation)) {
        if (!hexString(expected.runtimeSha256, 64) || expected.runtimeVersion.empty() || expected.minecraftVersion.empty()
            || expected.javaMin < 1 || expected.javaMax < expected.javaMin || expected.javaMax > 99)
            throw CoreError("Invalid expected runtime identity.");
        version(expected.fabricLoaderMin);
        expected.gameDirectory = canonicalDirectory(expected.gameDirectory);
        auto directory = expected.gameDirectory / L".dash-loader";
        noReparse(directory);
        if (!CreateDirectoryW(directory.c_str(), &security.attributes) && GetLastError() != ERROR_ALREADY_EXISTS) failure("Cannot create private runtime session directory");
        Handle directoryHandle(CreateFileW(directory.c_str(), READ_CONTROL | FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE,
            nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
        if (directoryHandle.value == INVALID_HANDLE_VALUE) failure("Cannot inspect private runtime session directory");
        requirePrivate(directoryHandle.value, security.sid);
        noReparse(directory);
        intent = directory / L"launch-session.json";
        removeStaleIntent();
        std::wstring name = L"\\\\.\\pipe\\DashClient.Runtime.v1." + wide(id);
        pipe.value = CreateNamedPipeW(name.c_str(), PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE,
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS, 1, LineLimit, LineLimit, 1000, &security.attributes);
        if (pipe.value == INVALID_HANDLE_VALUE) failure("Cannot create private runtime initialization pipe");
        FILETIME created{};
        GetSystemTimeAsFileTime(&created);
        earliest = fileTime(created);
        std::string bytes = Json{{"schema", 1}, {"application", "DashClientLoader"}, {"sessionId", id}, {"secret", secret},
            {"pipeName", utf8(name)}, {"gameDirectory", utf8(expected.gameDirectory.native())}, {"expiresUnix", expires},
            {"loaderPid", GetCurrentProcessId()}}.dump();
        Handle file(CreateFileW(intent.c_str(), GENERIC_WRITE | READ_CONTROL, 0, &security.attributes, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr));
        if (file.value == INVALID_HANDLE_VALUE) failure("Cannot create private runtime launch intent");
        try {
            requirePrivate(file.value, security.sid);
            DWORD written = 0;
            if (!WriteFile(file.value, bytes.data(), static_cast<DWORD>(bytes.size()), &written, nullptr) || written != bytes.size() || !FlushFileBuffers(file.value)) failure("Cannot commit runtime launch intent");
            intentHash = Core::sha256Bytes(bytes);
        } catch (...) {
            CloseHandle(file.value); file.value = INVALID_HANDLE_VALUE;
            DeleteFileW(intent.c_str());
            throw;
        }
        SecureZeroMemory(bytes.data(), bytes.size());
    }
    ~Impl() {
        removeOwnIntent();
        SecureZeroMemory(secret.data(), secret.size());
    }
    void removeStaleIntent() {
        DWORD attributes = GetFileAttributesW(intent.c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES && GetLastError() == ERROR_FILE_NOT_FOUND) return;
        noReparse(intent);
        Handle file(CreateFileW(intent.c_str(), GENERIC_READ | DELETE | READ_CONTROL, 0, nullptr, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
        if (file.value == INVALID_HANDLE_VALUE) throw CoreError("Another runtime launch session is active or its intent is unavailable.");
        requirePrivate(file.value, security.sid);
        BY_HANDLE_FILE_INFORMATION info{};
        if (!GetFileInformationByHandle(file.value, &info) || info.nNumberOfLinks != 1 || info.nFileSizeHigh || info.nFileSizeLow > LineLimit) throw CoreError("Existing runtime intent is not owned session metadata.");
        std::string bytes(info.nFileSizeLow, '\0');
        DWORD count = 0;
        if (!ReadFile(file.value, bytes.data(), static_cast<DWORD>(bytes.size()), &count, nullptr) || count != bytes.size()) failure("Cannot inspect existing runtime session");
        auto old = parse(bytes);
        if (number(old, "schema", 1) != 1 || text(old, "application") != "DashClientLoader" || !hexString(text(old, "sessionId"), 32)
            || !hexString(text(old, "secret"), 64) || text(old, "pipeName") != "\\\\.\\pipe\\DashClient.Runtime.v1." + text(old, "sessionId"))
            throw CoreError("Existing runtime intent is not owned session metadata.");
        auto expiresAt = number(old, "expiresUnix", UINT64_MAX);
        auto owner = static_cast<DWORD>(number(old, "loaderPid", MAXDWORD));
        if (expiresAt > unixTime() && alive(owner)) throw CoreError("Another runtime launch session is already active.");
        FILE_DISPOSITION_INFO disposition{TRUE};
        if (!SetFileInformationByHandle(file.value, FileDispositionInfo, &disposition, sizeof(disposition))) failure("Cannot revoke expired runtime launch intent");
        SecureZeroMemory(bytes.data(), bytes.size());
    }
    void removeOwnIntent() noexcept {
        if (intentHash.empty()) return;
        try {
            noReparse(intent);
            Handle file(CreateFileW(intent.c_str(), GENERIC_READ | DELETE | READ_CONTROL, 0, nullptr, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
            if (file.value == INVALID_HANDLE_VALUE) return;
            requirePrivate(file.value, security.sid);
            BY_HANDLE_FILE_INFORMATION info{};
            if (!GetFileInformationByHandle(file.value, &info) || info.nNumberOfLinks != 1 || info.nFileSizeHigh || info.nFileSizeLow > LineLimit) return;
            std::string bytes(info.nFileSizeLow, '\0');
            DWORD read = 0;
            if (!ReadFile(file.value, bytes.data(), static_cast<DWORD>(bytes.size()), &read, nullptr) || read != bytes.size()) return;
            bool own = constantEqual(Core::sha256Bytes(bytes), intentHash);
            SecureZeroMemory(bytes.data(), bytes.size());
            if (own) {
                FILE_DISPOSITION_INFO disposition{TRUE};
                SetFileInformationByHandle(file.value, FileDispositionInfo, &disposition, sizeof(disposition));
            }
        } catch (...) {}
    }
    RuntimeReceipt receipt(const std::string& line, const std::string& challenge) {
        auto envelope = parse(line);
        fields(envelope, {"payload", "mac"});
        auto payload64 = text(envelope, "payload", LineLimit);
        auto mac = text(envelope, "mac");
        if (!hexString(mac, 64) || !constantEqual(mac, hmac(secret, "DashRuntime-v1\n" + challenge + "\n" + payload64))) throw CoreError("Runtime receipt authentication failed.");
        auto payload = parse(decodeBase64(payload64));
        fields(payload, {"schema", "sessionId", "pid", "gameDirectory", "minecraftVersion", "fabricLoader", "runtimeVersion", "runtimeSha256", "javaMajor", "javaArchitecture", "initialized"});
        if (number(payload, "schema", 1) != 1 || text(payload, "sessionId") != id
            || !payload["initialized"].is_boolean() || !payload["initialized"].get<bool>()) throw CoreError("Runtime has not confirmed initialized state.");
        RuntimeReceipt result;
        result.pid = static_cast<DWORD>(number(payload, "pid", MAXDWORD));
        if (!result.pid) throw CoreError("Runtime reported an invalid PID.");
        verifyPeer(pipe.value, result.pid, earliest, security.sid);
        result.gameDirectory = canonicalDirectory(fs::path(wide(text(payload, "gameDirectory", 4096))));
        result.minecraftVersion = text(payload, "minecraftVersion");
        result.fabricLoader = text(payload, "fabricLoader");
        result.runtimeVersion = text(payload, "runtimeVersion");
        result.runtimeSha256 = text(payload, "runtimeSha256");
        result.javaMajor = static_cast<int>(number(payload, "javaMajor", 99));
        result.javaArchitecture = text(payload, "javaArchitecture");
        result.initialized = true;
        if (_wcsicmp(result.gameDirectory.c_str(), expected.gameDirectory.c_str()) != 0 || result.minecraftVersion != expected.minecraftVersion
            || version(result.fabricLoader) < version(expected.fabricLoaderMin) || result.runtimeVersion != expected.runtimeVersion
            || result.runtimeSha256 != expected.runtimeSha256 || result.javaMajor < expected.javaMin || result.javaMajor > expected.javaMax
            || result.javaArchitecture != "x64") throw CoreError("Runtime initialization identity or compatibility does not match this launch.");
        return result;
    }
};

RuntimeSession::RuntimeSession(RuntimeExpectation expectation) : impl_(std::make_unique<Impl>(std::move(expectation))) {}
RuntimeSession::~RuntimeSession() = default;
const fs::path& RuntimeSession::intentPath() const noexcept { return impl_->intent; }
const std::string& RuntimeSession::sessionId() const noexcept { return impl_->id; }
RuntimeReceipt RuntimeSession::wait(std::chrono::milliseconds timeout, Cancellation cancellation, ProgressCallback progress) {
    if (impl_->waited.test_and_set()) throw CoreError("Runtime launch session has already been consumed.");
    if (timeout <= std::chrono::milliseconds::zero()) throw CoreError("Runtime wait timeout must be positive.");
    auto secondsLeft = impl_->expires > unixTime() ? impl_->expires - unixTime() : 0;
    auto deadline = Clock::now() + std::min(timeout, std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::seconds(secondsLeft)));
    if (progress) progress({"runtime-wait", "Waiting for verified DashClient initialization.", 0, 0});
    for (;;) {
        checkWait(deadline, cancellation);
        Handle event(CreateEventW(nullptr, TRUE, FALSE, nullptr));
        if (!event.value) failure("Cannot create runtime connection event");
        OVERLAPPED operation{}; operation.hEvent = event.value;
        BOOL connected = ConnectNamedPipe(impl_->pipe.value, &operation);
        if (!connected) {
            DWORD error = GetLastError();
            if (error == ERROR_IO_PENDING) finishIo(impl_->pipe.value, operation, deadline, cancellation);
            else if (error != ERROR_PIPE_CONNECTED) failure("Cannot await runtime initialization");
        }
        try {
            auto peerDeadline = std::min(deadline, Clock::now() + PeerTimeout);
            auto challenge = randomHex(32);
            writeLine(impl_->pipe.value, Json{{"schema", 1}, {"challenge", challenge}}.dump() + "\n", peerDeadline, cancellation);
            auto result = impl_->receipt(readLine(impl_->pipe.value, peerDeadline, cancellation), challenge);
            DisconnectNamedPipe(impl_->pipe.value);
            impl_->removeOwnIntent();
            if (progress) progress({"runtime-confirmed", "DashClient initialization verified.", 1, 1});
            return result;
        } catch (const std::exception& error) {
            DisconnectNamedPipe(impl_->pipe.value);
            checkWait(deadline, cancellation);
            if (progress) progress({"runtime-rejected", std::string("Rejected runtime initialization: ") + error.what(), 0, 0});
        }
    }
}
} // namespace dash
