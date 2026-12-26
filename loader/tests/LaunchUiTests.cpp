// Exercise the production window procedure and its actual child buttons, without
// running startup discovery, downloading an update or opening a real launcher.
#include "../src/WinMain.cpp"
#include <fstream>
#include <iostream>

namespace {
void require(bool pass, const char* reason) {
    if (!pass) throw std::runtime_error(reason);
}

struct LaunchUiProbe {
    static inline HWND owner{};
    static inline std::wstring modal;
    static inline bool emptyCleanupDisabled{};

    static BOOL CALLBACK dismiss(HWND window, LPARAM) {
        if (window == owner || GetWindow(window, GW_OWNER) != owner) return TRUE;
        wchar_t type[64]{};
        GetClassNameW(window, type, 64);
        const bool cleanup = wcscmp(type, L"DashCleanupPreview") == 0;
        if (!cleanup && wcscmp(type, L"DashClientSettings") && wcscmp(type, L"#32770")) return TRUE;
        modal = windowText(window);
        if (cleanup) {
            HWND clean = GetDlgItem(window, IDYES);
            emptyCleanupDisabled = clean && !IsWindowEnabled(clean);
        }
        if (modal == L"Ручний запуск Fabric")
            PostMessageW(GetDlgItem(window, IDNO), BM_CLICK, 0, 0);
        else PostMessageW(window, WM_CLOSE, 0, 0);
        return FALSE;
    }
    static void CALLBACK closeDialog(HWND, UINT, UINT_PTR, DWORD) {
        EnumThreadWindows(GetCurrentThreadId(), dismiss, 0);
    }
    static void pump(Application& app) {
        const auto end = GetTickCount64() + 15000;
        while (app.busy_ && GetTickCount64() < end) {
            MSG msg{};
            while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
            if (app.busy_) MsgWaitForMultipleObjects(0, nullptr, FALSE, 50, QS_ALLINPUT);
        }
        require(!app.busy_, "UI worker did not complete");
    }
    static void checkPlacement(Application& app, int dpi) {
        RECT bounds{};
        GetWindowRect(owner, &bounds);
        SendMessageW(owner, WM_DPICHANGED, MAKELONG(dpi, dpi), reinterpret_cast<LPARAM>(&bounds));
        RECT client{};
        GetClientRect(owner, &client);
        std::vector<RECT> used;
        for (int id = ID_PRIMARY; id <= ID_REPORT; ++id) {
            HWND child = GetDlgItem(owner, id);
            require(child && GetDlgCtrlID(child) == id, "Missing or reused button ID");
            RECT box{}, intersection{};
            GetWindowRect(child, &box);
            MapWindowPoints(nullptr, owner, reinterpret_cast<POINT*>(&box), 2);
            require(IntersectRect(&intersection, &client, &box) && EqualRect(&intersection, &box),
                "Button outside client area");
            for (const auto& previous : used)
                require(!IntersectRect(&intersection, &box, &previous), "Overlapping button hitboxes");
            used.push_back(box);
            require(SendMessageW(child, WM_GETFONT, 0, 0) == reinterpret_cast<LRESULT>(app.buttonFont_),
                "Button uses stale DPI font");
            if (id == ID_REPORT) continue;
            POINT hit{(box.left + box.right) / 2, (box.top + box.bottom) / 2};
            require(ChildWindowFromPointEx(owner, hit, 0) == child, "Hitbox routes to a different control");
            ClientToScreen(owner, &hit);
            require(SendMessageW(owner, WM_NCHITTEST, 0, MAKELPARAM(hit.x, hit.y)) == HTCLIENT,
                "Caption steals button input");
        }
    }

    static void run(const fs::path& root) {
        Application app(GetModuleHandleW(nullptr), root / L"Data");
        require(app.createWindow(), "Cannot create production window");
        owner = app.window_;
        KillTimer(owner, 1);
        const UINT_PTR timer = SetTimer(nullptr, 0, 35, closeDialog);
        require(timer != 0, "Cannot schedule test dialog cancellation");
        app.bundle_.clear();
        // Hold the actual shared installation lock on the UI thread. The
        // background worker must skip a snapshot, not declare launch failure.
        const auto lockName = L"Local\\DashClient-" +
            fromUtf8(Core::sha256Bytes(toUtf8(app.paths_.root.native())));
        const auto held = CreateMutexW(nullptr, TRUE, lockName.c_str());
        require(held && GetLastError() != ERROR_ALREADY_EXISTS, "Cannot create test lock");
        app.receipt_.emplace();
        app.receipt_->pid = GetCurrentProcessId();
        app.state_ = State::Success;
        app.detail_ = L"verified";
        app.start(Job::Poll);
        pump(app);
        require(app.state_ == State::Success && app.detail_ == L"verified" &&
            app.receipt_ && !app.rescan_, "Busy poll overwrote running session");
        app.receipt_.reset();
        app.start(Job::Scan);
        pump(app);
        require(app.rescan_ && app.state_ == State::Discovering, "Busy scan did not defer");
        require(ReleaseMutex(held), "Could not release test lock");
        CloseHandle(held);
        app.rescan_ = false;
        app.start(Job::Poll);
        pump(app);
        require(app.state_ != State::Error, "Poll failed after releasing lock");
        app.processes_.clear();
        app.refreshState();
        app.controls();
        for (int dpi : {96, 120, 144, 168, 192}) checkPlacement(app, dpi);
        SendMessageW(app.settingsButton_, BM_CLICK, 0, 0);
        require(modal == L"Налаштування DashClient" && !app.busy_, "Settings did not exclusively open settings");
        modal.clear();
        SendMessageW(app.primary_, BM_CLICK, 0, 0);
        require(modal == ProfilePicker::title && !app.busy_, "Missing profile did not open the dedicated picker");
        modal.clear();
        SendMessageW(owner, WM_COMMAND, MAKEWPARAM(ID_SETTINGS, BN_CLICKED), reinterpret_cast<LPARAM>(app.primary_));
        require(modal.empty(), "A mismatched notification was dispatched");
        SendMessageW(app.cleanupButton_, BM_CLICK, 0, 0);
        pump(app);
        require(modal == L"Очистка DashClient" && emptyCleanupDisabled,
            "Empty cleanup preview must disable deletion");
        modal.clear();
        app.processes_.clear();
        app.controls();
        // Simulate a previously validated profile disappearing before launch.
        // The coordinator must reject it before network or launcher dispatch.
        auto& selected = app.selected_;
        selected.versionId = "Fabric 1.21.11";
        selected.directory = root / L"Fabric профіль";
        fs::create_directories(selected.directory);
        selected.recognized = selected.hasFabric = true;
        selected.minecraftVersion = "1.21.11";
        selected.fabricVersion = "0.20.1";
        selected.javaMajor = 21;
        app.settings_.instanceDir = selected.directory;
        app.settings_.metadataRoot = selected.directory;
        app.settings_.versionId = selected.versionId;
        // No valid game exists here. An unsupported launcher may only be
        // opened with explicit consent, which the probe declines.
        app.settings_.manualLaunch = false;
        app.settings_.launcherPath = root / L"TLauncher.exe";
        require(std::ofstream(app.settings_.launcherPath).good(), "Could not create launcher fixture");
        SendMessageW(app.primary_, BM_CLICK, 0, 0);
        require(modal == L"Ручний запуск Fabric" && !app.busy_, "Fallback launched without consent");
        modal.clear();
        app.settings_.launcherPath.clear();
        app.settings_.manualLaunch = true;
        // Use an isolated process snapshot. A developer's live Minecraft
        // session must neither block the test nor be managed by it.
        auto polled = std::make_unique<WorkerResult>();
        polled->job = Job::Poll;
        polled->removed = false;
        app.polling_ = app.busy_ = true;
        SendMessageW(app.primary_, BM_CLICK, 0, 0);
        SendMessageW(app.primary_, BM_CLICK, 0, 0);
        SendMessageW(app.settingsButton_, BM_CLICK, 0, 0);
        require(app.deferredCommand_ == ID_PRIMARY, "Polling changed the launch intent");
        SendMessageW(owner, WM_RESULT, 0, reinterpret_cast<LPARAM>(polled.release()));
        pump(app);
        if (!modal.empty() || app.deferredCommand_ || app.state_ != State::Error || !app.diagnostics_ || app.diagnostics_->step != LaunchStep::Profile) {
            std::cerr << "state=" << static_cast<int>(app.state_) << " processes=" << app.processes_.size()
                << " modal=" << toUtf8(modal) << " deferred=" << app.deferredCommand_
                << " step=" << (app.diagnostics_ ? static_cast<int>(app.diagnostics_->step) : -1) << " "
                << toUtf8(app.detail_) << '\n';
        }
        require(modal.empty() && app.deferredCommand_ == 0 && app.state_ == State::Error &&
            app.diagnostics_ && app.diagnostics_->step == LaunchStep::Profile, "Launch did not reach real profile verification");
        require((GetWindowLongPtrW(app.reportButton_, GWL_STYLE) & WS_VISIBLE) != 0,
            "Failure did not expose launch diagnostics");
        app.processes_.clear();
        app.controls();
        SendMessageW(app.primary_, WM_KEYDOWN, VK_SPACE, 0);
        SendMessageW(app.primary_, WM_KEYUP, VK_SPACE, 0);
        require(app.busy_ && !IsWindowEnabled(app.primary_), "Keyboard did not start exactly one launch");
        SendMessageW(app.primary_, BM_CLICK, 0, 0);
        require(app.busy_ && !app.deferredCommand_, "Duplicate launch scheduled");
        pump(app);
        require(app.state_ == State::Error && modal.empty(), "Unexpected success or settings after failed launch");
        KillTimer(nullptr, timer);
        DestroyWindow(owner);
    }
};
}

int wmain() {
    initializeDpi();
    INITCOMMONCONTROLSEX classes{sizeof(classes), ICC_STANDARD_CLASSES | ICC_LISTVIEW_CLASSES};
    InitCommonControlsEx(&classes);
    HRESULT com = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    int result = 1;
    try {
        const auto root = fs::temp_directory_path() / (L"DashLaunchUI-" + std::to_wstring(GetCurrentProcessId())
            + L"-" + std::to_wstring(GetTickCount64()));
        require(fs::create_directory(root), "Fixture must be new");
        LaunchUiProbe::run(root);
        fs::remove_all(root);
        std::cout << "PASS Launch/Settings, picker, cleanup, fallback consent, real HWND hitboxes at 100-200%, keyboard, polling, repeated clicks, diagnostics\n";
        result = 0;
    } catch (const std::exception& error) {
        std::cerr << "FAIL " << error.what() << '\n';
    }
    if (SUCCEEDED(com)) CoUninitialize();
    return result;
}
