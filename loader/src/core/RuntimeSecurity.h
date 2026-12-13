#pragma once

#include "dash/Core.h"
#include <windows.h>
#include <aclapi.h>
#include <sddl.h>
#include <bcrypt.h>
#include <algorithm>
#include <array>

// One set of ACL and message authentication primitives for the launch
// handshake and the durable, per-installation Runtime control channel.
namespace dash::runtime_security {
struct Handle {
    HANDLE value = INVALID_HANDLE_VALUE;
    explicit Handle(HANDLE v = INVALID_HANDLE_VALUE) : value(v) {}
    ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); }
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
};

[[noreturn]] inline void failure(const char* text) {
    throw CoreError(std::string(text) + " (Windows " + std::to_string(GetLastError()) + ").");
}
inline bool hexString(const std::string& value, std::size_t length) {
    return value.size() == length && std::all_of(value.begin(), value.end(), [](unsigned char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'); });
}
inline std::string hex(const unsigned char* bytes, std::size_t length) {
    constexpr char digits[] = "0123456789abcdef";
    std::string result;
    result.reserve(length * 2);
    for (std::size_t i = 0; i < length; ++i) { result += digits[bytes[i] >> 4]; result += digits[bytes[i] & 15]; }
    return result;
}
inline std::string randomHex(std::size_t length) {
    std::array<unsigned char, 32> bytes{};
    if (length > bytes.size() || BCryptGenRandom(nullptr, bytes.data(), static_cast<ULONG>(length), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0) throw CoreError("Secure runtime-session random generator failed.");
    auto result = hex(bytes.data(), length);
    SecureZeroMemory(bytes.data(), bytes.size());
    return result;
}
inline std::vector<unsigned char> userSid(HANDLE process = GetCurrentProcess()) {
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
inline void requirePrivate(HANDLE handle, const std::vector<unsigned char>& sid) {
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
inline std::string hmac(const std::string& secret, const std::string& value) {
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
inline bool constantEqual(const std::string& left, const std::string& right) {
    if (left.size() != right.size()) return false;
    unsigned difference = 0;
    for (std::size_t i = 0; i < left.size(); ++i) difference |= static_cast<unsigned char>(left[i]) ^ static_cast<unsigned char>(right[i]);
    return difference == 0;
}
} // namespace dash::runtime_security
