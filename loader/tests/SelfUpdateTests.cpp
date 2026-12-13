#include "dash/SelfUpdate.h"
#include "dash/WindowsPath.h"
#include <windows.h>
#include <fstream>
#include <iostream>

namespace {
using namespace dash;

void require(bool ok, const char* msg) {
    if (!ok) throw std::runtime_error(msg);
}

fs::path self() {
    std::wstring buf(32768, L'\0');
    auto n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    require(n && n < buf.size(), "GetModuleFileNameW");
    return winpath::absolute(buf.substr(0, n));
}

// Only exercise the updater on disposable copies of this test executable.
int fixture(const fs::path& data) {
    require(self().filename() == L"QA Лоадер.exe" && data.parent_path() == self().parent_path(), "fixture path");
    acknowledgeSelfUpdate();
    auto before = Core::sha256File(self());
    auto candidate = data / L"new.exe";
    require(CopyFileW(winpath::io(self()).c_str(), winpath::io(candidate).c_str(), TRUE), "copy candidate");
    { std::ofstream(winpath::io(candidate), std::ios::binary | std::ios::app) << "test revision"; }
    auto sha = Core::sha256File(candidate);
    require(sha != before, "test candidate identical");
    require(!applySelfUpdate(candidate, before, data), "already installed");
    auto rejected = [&](const fs::path& file, const std::string& hash) {
        bool failed = false;
        try { applySelfUpdate(file, hash, data); }
        catch (const CoreError&) { failed = true; }
        require(failed && Core::sha256File(self()) == before, "unsafe update accepted");
    };
    rejected(candidate, std::string(64, '0'));
    auto exe = winpath::io(self());
    auto attrs = GetFileAttributesW(exe.c_str());
    require(SetFileAttributesW(exe.c_str(), attrs | FILE_ATTRIBUTE_READONLY), "set test readonly");
    rejected(candidate, sha);
    require(SetFileAttributesW(exe.c_str(), attrs), "reset test readonly");
    auto alias = data / L"alias.exe";
    if (CreateHardLinkW(winpath::io(alias).c_str(), winpath::io(candidate).c_str(), nullptr)) {
        rejected(alias, sha);
        require(DeleteFileW(winpath::io(alias).c_str()), "remove test alias");
    }
    auto lock = CreateFileW(winpath::io(self()).c_str(), GENERIC_READ, FILE_SHARE_READ,
                            nullptr, OPEN_EXISTING, 0, nullptr);
    require(lock != INVALID_HANDLE_VALUE, "test lock");
    rejected(candidate, sha);
    CloseHandle(lock);
    if (data.filename() == L"rollback") rejected(candidate, sha);
    else require(applySelfUpdate(candidate, sha, data), "upgrade not performed");
    return 0;
}

void scenario(const fs::path& dir, bool rollback) {
    auto data = dir / (rollback ? L"rollback" : L"Мої дані");
    require(fs::create_directories(winpath::io(data)), "create fixture");
    auto loader = dir / L"QA Лоадер.exe";
    require(CopyFileW(winpath::io(self()).c_str(), winpath::io(loader).c_str(), TRUE), "copy loader");
    auto cmd = L"\"" + loader.native() + L"\" --fixture \"" + data.native() + L"\"";
    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    PROCESS_INFORMATION pi{};
    require(CreateProcessW(winpath::io(loader).c_str(), cmd.data(), nullptr, nullptr,
                           FALSE, 0, nullptr, nullptr, &startup, &pi), "start fixture");
    DWORD exitCode = 1;
    CloseHandle(pi.hThread);
    bool ok = WaitForSingleObject(pi.hProcess, 32000) == WAIT_OBJECT_0 &&
              GetExitCodeProcess(pi.hProcess, &exitCode) && exitCode == 0;
    CloseHandle(pi.hProcess);
    require(ok, "fixture failed");
    if (rollback) {
        require(winpath::exists(data / "started"), "did not exercise failed startup");
    } else {
        for (int i = 0; i < 100 && !winpath::exists(data / "ready"); ++i) Sleep(50);
        require(winpath::exists(data / "ready"), "updated program did not acknowledge data directory");
    }
    require(Core::sha256File(loader) == Core::sha256File(rollback ? self() : data / "new.exe"), "wrong EXE");
    for (const auto& entry : fs::directory_iterator(winpath::io(dir)))
        require(!entry.path().filename().native().starts_with(L".dash-u-"), "orphaned update file");
    // Only remove the exact fixture files created by this test invocation.
    auto name = winpath::io(loader);
    for (int i = 0; i < 40 && !DeleteFileW(name.c_str()); ++i) Sleep(50);
    require(!winpath::exists(loader), "test executable still in use");
    require(fs::remove(winpath::io(data / (rollback ? "started" : "ready"))), "remove test marker");
    require(fs::remove(winpath::io(data / "new.exe")), "remove test candidate");
    require(fs::remove(winpath::io(data)), "remove test data folder");
    require(fs::remove(winpath::io(dir)), "remove test directory");
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        using namespace dash;
        if (argc == 3 && !wcscmp(argv[1], L"--fixture")) return fixture(argv[2]);
        if (argc == 7 && !wcscmp(argv[1], L"--data-dir") && !wcscmp(argv[3], L"--dash-update-ready")) {
            fs::path data(argv[2]);
            require(self().filename() == L"QA Лоадер.exe" && data.parent_path() == self().parent_path(), "updated path");
            if (data.filename() == L"rollback") {
                std::ofstream(winpath::io(data / "started")) << "startup before UI";
                return 2;
            }
            require(data.filename() == L"Мої дані", "wrong update arguments");
            acknowledgeSelfUpdate();
            Sleep(1300);
            std::ofstream(winpath::io(data / "ready")) << "ack";
            return 0;
        }
        require(argc == 1, "invalid arguments");
        auto base = fs::temp_directory_path() / (L"Dash QA " + std::to_wstring(GetCurrentProcessId()) + L"-" +
                                               std::to_wstring(GetTickCount64()));
        require(fs::create_directory(base), "unique fixture directory");
        scenario(base / L"failed", true);
        auto deep = base / L"success" / std::wstring(118, L'д');
        scenario(deep / std::wstring(115, L'ф'), false);
        require(fs::remove(winpath::io(deep)) && fs::remove(base / L"success") && fs::remove(base), "remove test folders");
        std::cout << "Self-update checks passed\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << " (Windows " << GetLastError() << ")\n";
        return 1;
    }
}
