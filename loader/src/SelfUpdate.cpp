#include "dash/SelfUpdate.h"
#include "dash/WindowsPath.h"
#include "core/RuntimeSecurity.h"
#include <shellapi.h>
#include <array>
#include <cwchar>
#include <optional>
#include <thread>

namespace dash {
namespace {
using runtime_security::Handle;
using runtime_security::failure;

struct FileIdentity {
    DWORD volume, high, low;
    bool operator==(const FileIdentity&) const = default;
};
std::optional<FileIdentity> startupIdentity;

fs::path imagePath() {
    std::wstring buffer(32768, L'\0');
    DWORD size = GetModuleFileNameW(nullptr, buffer.data(), static_cast<DWORD>(buffer.size()));
    if (!size || size >= buffer.size()) failure("Не вдалося визначити шлях Loader");
    buffer.resize(size);
    return winpath::absolute(buffer);
}

void rejectLinks(const fs::path& path) {
    if (!path.is_absolute()) throw CoreError("Потрібен повний шлях до Loader.");
    auto current = path.root_path();
    for (const auto& part : path.relative_path()) {
        if (part == L".." || part == L"." || part.native().find(L':') != std::wstring::npos)
            throw CoreError("Неприпустимий шлях оновлення Loader.");
        current /= part;
        DWORD attributes = GetFileAttributesW(winpath::io(current).c_str());
        if (attributes == INVALID_FILE_ATTRIBUTES) failure("Не вдалося перевірити шлях Loader");
        if (attributes & FILE_ATTRIBUTE_REPARSE_POINT)
            throw CoreError("Для оновлення перемістіть Loader у звичайну папку без посилань.");
    }
}

FileIdentity identity(HANDLE file) {
    BY_HANDLE_FILE_INFORMATION value{};
    if (!GetFileInformationByHandle(file, &value)) failure("Не вдалося перевірити ідентичність EXE");
    if (value.nNumberOfLinks != 1 || !(value.nFileIndexHigh || value.nFileIndexLow) ||
        (value.dwFileAttributes & (FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_DIRECTORY)))
        throw CoreError("Оновлення дозволено тільки для окремого файла Loader без посилань.");
    return {value.dwVolumeSerialNumber, value.nFileIndexHigh, value.nFileIndexLow};
}

Handle openImage(const fs::path& path, DWORD share = FILE_SHARE_READ, DWORD access = GENERIC_READ) {
    rejectLinks(path);
    HANDLE file = CreateFileW(winpath::io(path).c_str(), access, share, nullptr, OPEN_EXISTING,
                              FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (file == INVALID_HANDLE_VALUE) failure("Не вдалося відкрити EXE. Перевірте доступ до папки Loader");
    return Handle(file);
}

FileIdentity identifyPath(const fs::path& path) {
    auto file = openImage(path, FILE_SHARE_READ | FILE_SHARE_DELETE, FILE_READ_ATTRIBUTES);
    return identity(file.value);
}

// Pin the containing directory during the swap. All destinations are siblings
// of the running image, even when the downloaded file is on another volume.
Handle pinDirectory(const fs::path& path) {
    rejectLinks(path);
    HANDLE folder = CreateFileW(winpath::io(path).c_str(), FILE_READ_ATTRIBUTES,
        FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING,
        FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (folder == INVALID_HANDLE_VALUE) failure("Не вдалося відкрити папку Loader для оновлення");
    return Handle(folder);
}

fs::path handlePath(HANDLE file) {
    std::wstring name(32768, L'\0');
    DWORD n = GetFinalPathNameByHandleW(file, name.data(), static_cast<DWORD>(name.size()), FILE_NAME_NORMALIZED);
    if (!n || n >= name.size()) failure("Не вдалося визначити шлях відкритого EXE");
    name.resize(n);
    return winpath::normal(name);
}

// A rollback copy is never chosen by a caller. Cleanup uses the inherited
// DELETE handle of the old image, not a user-supplied filename.
bool rollbackLocation(HANDLE oldFile) {
    auto path = handlePath(oldFile);
    auto name = path.filename().native();
    auto own = openImage(imagePath(), FILE_SHARE_READ | FILE_SHARE_DELETE);
    return name.size() == 44 && name.starts_with(L".dash-u-") && name.ends_with(L".bak")
        && name.find_first_not_of(L"0123456789abcdef", 8) == 40
        && path.parent_path() == handlePath(own.value).parent_path()
        && identity(oldFile) != identity(own.value);
}

// The caller closes normally after receiving the ready signal. Windows cannot
// release the old image until the last mapped process has actually exited.
void finishBackup(HANDLE process, HANDLE file) noexcept {
    Handle owner(process), backup(file);
    if (WaitForSingleObject(owner.value, 30000) != WAIT_OBJECT_0) return;
    try {
        if (!rollbackLocation(backup.value)) return;
        FILE_DISPOSITION_INFO deletion{TRUE};
        SetFileInformationByHandle(backup.value, FileDispositionInfo, &deletion, sizeof(deletion));
    } catch (...) { /* Keep the backup if the path or identity cannot be confirmed. */ }
}

struct UpdateLock {
    Handle mutex;
    explicit UpdateLock(const fs::path& path) {
        auto name = path.native();
        CharLowerBuffW(name.data(), static_cast<DWORD>(name.size()));
        auto hash = Core::sha256Bytes(std::string(reinterpret_cast<const char*>(name.data()), name.size() * sizeof(wchar_t)));
        auto key = L"Local\\DashClient-Update-" + std::wstring(hash.begin(), hash.end());
        mutex.value = CreateMutexW(nullptr, FALSE, key.c_str());
        if (!mutex.value) failure("Не вдалося захистити операцію оновлення");
        auto status = WaitForSingleObject(mutex.value, 0);
        if (status != WAIT_OBJECT_0 && status != WAIT_ABANDONED)
            throw CoreError("Інший екземпляр Loader уже оновлює цей файл.");
    }
    ~UpdateLock() { ReleaseMutex(mutex.value); }
};

struct ChildHandles {
    std::vector<unsigned char> storage;
    LPPROC_THREAD_ATTRIBUTE_LIST list = nullptr;
    explicit ChildHandles(std::array<HANDLE, 3>& inherited) {
        SIZE_T bytes = 0;
        InitializeProcThreadAttributeList(nullptr, 1, 0, &bytes);
        if (!bytes) failure("Не вдалося підготувати запуск оновлення");
        storage.resize(bytes);
        list = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(storage.data());
        if (!InitializeProcThreadAttributeList(list, 1, 0, &bytes)) failure("Не вдалося створити канал оновлення");
        if (!UpdateProcThreadAttribute(list, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, inherited.data(),
                                       inherited.size() * sizeof(HANDLE), nullptr, nullptr)) {
            DeleteProcThreadAttributeList(list);
            failure("Не вдалося передати канал оновлення");
        }
    }
    ~ChildHandles() { DeleteProcThreadAttributeList(list); }
};

void relaunch(const fs::path& target, const fs::path& data, HANDLE oldImage) {
    SECURITY_ATTRIBUTES inheritable{sizeof(SECURITY_ATTRIBUTES), nullptr, TRUE};
    Handle ready(CreateEventW(&inheritable, TRUE, FALSE, nullptr)), parent, backup;
    if (!ready.value || !DuplicateHandle(GetCurrentProcess(), GetCurrentProcess(), GetCurrentProcess(),
            &parent.value, SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, TRUE, 0)
        || !DuplicateHandle(GetCurrentProcess(), oldImage, GetCurrentProcess(), &backup.value,
            FILE_READ_ATTRIBUTES | DELETE, TRUE, 0))
        failure("Не вдалося створити канал підтвердження Loader");
    std::array<HANDLE, 3> handles{ready.value, parent.value, backup.value};
    ChildHandles attributes(handles);
    STARTUPINFOEXW start{};
    start.StartupInfo.cb = sizeof(start);
    start.lpAttributeList = attributes.list;
    PROCESS_INFORMATION child{};
    std::wstring command = L"\"" + target.native() + L"\" --data-dir \"" + data.native() + L"\" --dash-update-ready";
    for (auto handle : handles) command += L" " + std::to_wstring(reinterpret_cast<UINT_PTR>(handle));
    if (!CreateProcessW(winpath::io(target).c_str(), command.data(), nullptr, nullptr, TRUE,
                        EXTENDED_STARTUPINFO_PRESENT, nullptr, nullptr, &start.StartupInfo, &child))
        failure("Windows не вдалося запустити новий Loader");
    Handle process(child.hProcess), thread(child.hThread);
    HANDLE wait[]{process.value, ready.value};
    if (WaitForMultipleObjects(2, wait, FALSE, 20000) != WAIT_OBJECT_0 + 1 ||
        WaitForSingleObject(process.value, 250) != WAIT_TIMEOUT)
        throw CoreError("Нова версія Loader не підтвердила запуск.");
}

void discardOwnStage(const fs::path& path, FileIdentity expected) noexcept {
    try {
        auto stage = openImage(path, 0, FILE_READ_ATTRIBUTES | DELETE);
        if (identity(stage.value) != expected) return;
        FILE_DISPOSITION_INFO disposition{TRUE};
        SetFileInformationByHandle(stage.value, FileDispositionInfo, &disposition, sizeof(disposition));
    } catch (...) { /* An occupied or replaced file must never be removed. */ }
}

bool restore(const fs::path& target, const fs::path& backup, FileIdentity staged) noexcept {
    try {
        if (identifyPath(backup) != *startupIdentity || identifyPath(target) != staged) return false;
        auto source = winpath::io(backup), destination = winpath::io(target);
        // A scanner may still briefly hold the failed image after the process exits.
        for (unsigned attempt = 0; attempt < 5; ++attempt) {
            if (attempt) {
                Sleep(100);
                if (identifyPath(backup) != *startupIdentity || identifyPath(target) != staged) return false;
            }
            if (MoveFileExW(source.c_str(), destination.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
                return identifyPath(target) == *startupIdentity;
        }
    } catch (...) { /* Leave the verified previous copy untouched. */ }
    return false;
}
} // namespace

void acknowledgeSelfUpdate() noexcept {
    try {
        startupIdentity = identifyPath(imagePath());
        int count = 0;
        auto args = CommandLineToArgvW(GetCommandLineW(), &count);
        if (!args) return;
        std::array<HANDLE, 3> inherited{};
        bool valid = count == 7 && !wcscmp(args[1], L"--data-dir") && !wcscmp(args[3], L"--dash-update-ready");
        for (int i = 0; valid && i < 3; ++i) {
            wchar_t* end = nullptr;
            auto raw = std::wcstoull(args[i + 4], &end, 10);
            auto handle = reinterpret_cast<HANDLE>(static_cast<UINT_PTR>(raw));
            DWORD flags = 0;
            valid = raw && *end == 0 && GetHandleInformation(handle, &flags) && (flags & HANDLE_FLAG_INHERIT);
            inherited[i] = handle;
        }
        LocalFree(args);
        if (!valid || !GetProcessId(inherited[1]) || !rollbackLocation(inherited[2])) return;
        for (auto handle : inherited) SetHandleInformation(handle, HANDLE_FLAG_INHERIT, 0);
        Handle ready(inherited[0]);
        if (SetEvent(ready.value)) std::thread(finishBackup, inherited[1], inherited[2]).detach();
    } catch (...) { /* A normal startup must not depend on access to update metadata. */ }
}

bool applySelfUpdate(const fs::path& verifiedExe, const std::string& expectedSha, const fs::path& dataRoot) {
    auto target = imagePath();
    auto data = winpath::absolute(dataRoot);
    while (data != data.root_path() && data.filename().empty()) data = data.parent_path();
    if (!dataRoot.is_absolute() || data == data.root_path() || data.native().find(L'"') != std::wstring::npos ||
        !runtime_security::hexString(expectedSha, 64) || _wcsicmp(target.extension().c_str(), L".exe"))
        throw CoreError("Некоректні параметри оновлення Loader.");
    UpdateLock update(target);
    auto folder = pinDirectory(target.parent_path());
    auto original = openImage(target, FILE_SHARE_READ | FILE_SHARE_DELETE);
    if (!startupIdentity || identity(original.value) != *startupIdentity)
        throw CoreError("Файл Loader змінився після запуску. Перезапустіть його з поточної папки.");
    if (Core::sha256File(target) == expectedSha) return false;
    if (GetFileAttributesW(winpath::io(target).c_str()) & FILE_ATTRIBUTE_READONLY)
        throw CoreError("Файл Loader доступний лише для читання. Перемістіть його в папку з правом запису.");
    auto source = openImage(verifiedExe);
    identity(source.value);
    if (Core::sha256File(verifiedExe) != expectedSha)
        throw CoreError("SHA-256 отриманого Loader не відповідає підписаному релізу.");

    auto random = runtime_security::randomHex(16);
    auto prefix = L".dash-u-" + std::wstring(random.begin(), random.end());
    auto stage = target.parent_path() / (prefix + L".tmp");
    auto backup = target.parent_path() / (prefix + L".bak");
    auto currentName = winpath::io(target), nextName = winpath::io(stage), oldName = winpath::io(backup);
    if (!CopyFileW(winpath::io(verifiedExe).c_str(), nextName.c_str(), TRUE))
        failure("Не вдалося записати оновлення. Перемістіть Loader у доступну для запису папку");
    auto stagedId = identifyPath(stage);
    bool replaced = false;
    try {
        if (Core::sha256File(stage) != expectedSha || identifyPath(target) != *startupIdentity ||
            identifyPath(stage) != stagedId || winpath::exists(backup))
            throw CoreError("Файл Loader змінився до встановлення оновлення.");
        if (!ReplaceFileW(currentName.c_str(), nextName.c_str(), oldName.c_str(), 0, nullptr, nullptr)) {
            auto error = GetLastError();
            // ReplaceFile can leave the old name at the rollback location on some filesystems.
            if (!winpath::exists(target) && winpath::exists(backup) && identifyPath(backup) == *startupIdentity &&
                !MoveFileExW(oldName.c_str(), currentName.c_str(), MOVEFILE_WRITE_THROUGH))
                throw CoreError("Не вдалося відновити ім’я Loader. Попередня копія у папці EXE: .dash-u-" + random + ".bak");
            throw CoreError("Не вдалося замінити Loader. Закрийте інші копії або виберіть папку з правом запису (Windows " +
                            std::to_string(error) + ").");
        }
        replaced = true;
        auto previous = openImage(backup, FILE_SHARE_READ | FILE_SHARE_DELETE, DELETE | FILE_READ_ATTRIBUTES);
        auto installed = openImage(target);
        if (identity(previous.value) != *startupIdentity || identity(installed.value) != stagedId ||
            Core::sha256File(target) != expectedSha)
            throw CoreError("Встановлений Loader не пройшов перевірку цілісності.");
        relaunch(target, data, previous.value);
        return true;
    } catch (...) {
        if (replaced) {
            if (!restore(target, backup, stagedId))
                throw CoreError("Не вдалося відновити попередній Loader. Резервна копія у папці EXE: " +
                                std::string(".dash-u-") + random + ".bak");
        } else discardOwnStage(stage, stagedId);
        throw;
    }
}
} // namespace dash
