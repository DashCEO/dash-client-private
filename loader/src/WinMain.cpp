#include <windows.h>
#include <windowsx.h>
#include <d2d1.h>
#include <dwrite.h>
#include <dwmapi.h>
#include <commdlg.h>
#include <commctrl.h>
#include <shellapi.h>
#include <shlobj.h>
#include <uxtheme.h>

#include "dash/Core.h"
#include "dash/Platform.h"
#include "dash/ReleaseTrust.h"
#include "dash/LaunchCoordinator.h"
#include "dash/DisplayLayout.h"
#include "dash/SelfUpdate.h"
#include "dash/WindowsPath.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cwchar>
#include <filesystem>
#include <array>
#include <cmath>
#include <functional>
#include <iomanip>
#include <memory>
#include <map>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#if defined(DASH_VISUALS)
#define DASH_PRODUCT L"DashVisuals"
constexpr dash::Edition LoaderEdition = dash::Edition::Visuals;
#else
#define DASH_PRODUCT L"DashClient"
constexpr dash::Edition LoaderEdition = dash::Edition::Client;
#endif

namespace {
using namespace dash;
namespace fs = std::filesystem;
constexpr UINT WM_PROGRESS = WM_APP + 1;
constexpr UINT WM_RESULT = WM_APP + 2;
constexpr int ID_PRIMARY = 101;
constexpr int ID_SETTINGS = 102;
constexpr int ID_CLEANUP = 103;
constexpr int ID_MINIMIZE = 104;
constexpr int ID_CLOSE = 105;
constexpr int ID_REPORT = 106;
constexpr int ID_PATH = 201;
constexpr int ID_PATH_PICK = 202;
constexpr int ID_LAUNCHER = 203;
constexpr int ID_LAUNCHER_PICK = 204;
constexpr int ID_INSTANCE_LIST = 205;
constexpr int ID_SETTINGS_SAVE = 206;
constexpr int ID_SETTINGS_CANCEL = 207;
constexpr int ID_VERIFY = 208;
constexpr int ID_ROLLBACK = 209;
constexpr int ID_LOGS = 210;
constexpr int ID_GAME_PATH = 211;
constexpr int ID_GAME_PATH_PICK = 212;
constexpr int ID_JAVA_PATH = 213;
constexpr int ID_JAVA_PICK = 214;
constexpr int ID_MEMORY = 215;
constexpr int ID_MANUAL = 216;
constexpr int ID_PIN_PROFILE = 217;

UINT systemDpi() {
    using Function = UINT(WINAPI*)();
    auto function = reinterpret_cast<Function>(GetProcAddress(GetModuleHandleW(L"user32.dll"), "GetDpiForSystem"));
    if (function) { auto dpi = function(); if (dpi) return dpi; }
    HDC dc = GetDC(nullptr);
    UINT dpi = dc ? static_cast<UINT>(GetDeviceCaps(dc, LOGPIXELSX)) : 96;
    if (dc) ReleaseDC(nullptr, dc);
    return dpi ? dpi : 96;
}
UINT windowDpi(HWND window) {
    using Function = UINT(WINAPI*)(HWND);
    auto function = reinterpret_cast<Function>(GetProcAddress(GetModuleHandleW(L"user32.dll"), "GetDpiForWindow"));
    auto dpi = function ? function(window) : 0;
    return dpi ? dpi : systemDpi();
}
void initializeDpi() {
    using Function = BOOL(WINAPI*)(DPI_AWARENESS_CONTEXT);
    auto function = reinterpret_cast<Function>(GetProcAddress(GetModuleHandleW(L"user32.dll"), "SetProcessDpiAwarenessContext"));
    if (function && (function(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)
            || function(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE))) return;
    SetProcessDPIAware(); // This process only; never changes Windows display settings.
}
struct WindowPlacement { RECT bounds; float dpi; };
WindowPlacement placeWindow(int width, int height, UINT dpi, HWND nearby, const RECT* suggested = nullptr, bool captioned = false) {
    RECT anchor{};
    if (suggested) anchor = *suggested;
    else if (nearby) GetWindowRect(nearby, &anchor);
    MONITORINFO monitor{}; monitor.cbSize = sizeof(monitor);
    RECT work{};
    if (GetMonitorInfoW(MonitorFromRect(&anchor, MONITOR_DEFAULTTONEAREST), &monitor)) work = monitor.rcWork;
    else SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
    int availableWidth = std::max(1L, work.right - work.left - 16);
    int availableHeight = std::max(1L, work.bottom - work.top - 16);
    auto fit = fitDisplay(width, height, availableWidth, availableHeight, dpi);
    if (captioned) {
        RECT chrome{};
        using Adjust = BOOL(WINAPI*)(LPRECT, DWORD, BOOL, DWORD, UINT);
        auto adjust = reinterpret_cast<Adjust>(GetProcAddress(GetModuleHandleW(L"user32.dll"), "AdjustWindowRectExForDpi"));
        constexpr DWORD style = WS_POPUP | WS_CAPTION | WS_SYSMENU, extended = WS_EX_DLGMODALFRAME;
        if (adjust) adjust(&chrome, style, FALSE, extended, dpi);
        else AdjustWindowRectEx(&chrome, style, FALSE, extended);
        fit = fitDialogDisplay(width, height, availableWidth, availableHeight, dpi,
            chrome.right - chrome.left, chrome.bottom - chrome.top);
    }
    LONG left = suggested ? suggested->left : work.left + (work.right - work.left - fit.width) / 2;
    LONG top = suggested ? suggested->top : work.top + (work.bottom - work.top - fit.height) / 2;
    left = std::clamp(left, work.left, std::max(work.left, work.right - fit.width));
    top = std::clamp(top, work.top, std::max(work.top, work.bottom - fit.height));
    return {{left, top, left + fit.width, top + fit.height}, fit.dpi};
}
struct DialogSizing {
    float layoutDpi = 96;
    std::vector<std::pair<HWND, RECT>> childLayout;
    int scaled(int value) const { return static_cast<int>(std::lround(value * layoutDpi / 96)); }
    void remember(HWND child, int x, int y, int width, int height) { childLayout.push_back({child, {x, y, x + width, y + height}}); }
    void rescale(HWND window, int width, int height, UINT dpi, const RECT* suggested, HFONT& font, int fontSize) {
        auto fit = placeWindow(width, height, dpi, window, suggested, true);
        layoutDpi = fit.dpi;
        HFONT replacement = CreateFontW(-scaled(fontSize), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
        for (const auto& [child, box] : childLayout) {
            MoveWindow(child, scaled(box.left), scaled(box.top), scaled(box.right - box.left), scaled(box.bottom - box.top), TRUE);
            SendMessageW(child, WM_SETFONT, reinterpret_cast<WPARAM>(replacement), TRUE);
        }
        if (font) DeleteObject(font);
        font = replacement;
        const auto& box = fit.bounds;
        SetWindowPos(window, nullptr, box.left, box.top, box.right - box.left, box.bottom - box.top, SWP_NOZORDER | SWP_NOACTIVATE);
        InvalidateRect(window, nullptr, TRUE);
    }
};

template <typename T> class ComPtr {
public:
    ~ComPtr() { reset(); }
    T* get() const noexcept { return pointer_; }
    T** put() noexcept { reset(); return &pointer_; }
    T* operator->() const noexcept { return pointer_; }
    explicit operator bool() const noexcept { return pointer_ != nullptr; }
    void reset() noexcept { if (pointer_) pointer_->Release(); pointer_ = nullptr; }
private:
    T* pointer_ = nullptr;
};

enum class State { Discovering, Missing, Found, FabricChecking, FabricFound, JavaChecking, RuntimeChecking, UpdatingLoader, Downloading, Installing, Starting, Waiting, Success, Paused, Removing, Removed, Rejected, Error };
enum class Job { Scan, Check, Download, Install, Verify, Launch, Reinstall, Rollback, CleanupPreview, Cleanup, Poll };

struct WorkerResult {
    bool contended = false;
    bool restarted = false;
    bool offlineBundle = false;
    bool recovered = false;
    Job job = Job::Scan;
    std::wstring error;
    Settings settings;
    std::vector<LaunchProfile> profiles;
    std::optional<LaunchDiagnostics> diagnostics;
    MinecraftInstance selected;
    std::vector<MinecraftProcess> processes;
    std::vector<JavaRuntime> runtimes;
    std::optional<Release> release;
    fs::path cachedJar;
    std::optional<InstalledRuntime> installed;
    std::optional<LaunchOutcome> launched;
    std::optional<CleanupPlan> cleanup;
    std::optional<CleanupResult> cleaned;
    std::wstring updateWarning;
    std::vector<RuntimeActionResult> actions;
    std::optional<RuntimeActionResult> currentAction;
    std::optional<bool> removed;
    std::wstring otherNotice;

    void inspectControl(Core& core) {
        for (const auto& update : actions) {
            std::error_code ec;
            if (!settings.instanceDir.empty() && fs::equivalent(winpath::io(settings.instanceDir), winpath::io(update.instanceDir), ec)) {
                if (!currentAction || update.action != RuntimeAction::Paused) currentAction = update;
            } else if (update.action == RuntimeAction::Removed || update.action == RuntimeAction::Rejected) {
                otherNotice += update.instanceDir.wstring() + L"\n" + fromUtf8(update.message) + L"\n";
            }
        }
        removed = !settings.instanceDir.empty() && winpath::is_directory(settings.instanceDir)
            && core.isUninstalled(settings.instanceDir);
    }

    bool holdInstance() const {
        if (currentAction) return true;
        return removed.value_or(false) && job != Job::Reinstall;
    }
};

std::wstring formatBytes(std::uint64_t bytes) {
    std::wostringstream stream;
    if (bytes < 1024) stream << bytes << L" Б";
    else if (bytes < 1024 * 1024) stream << std::fixed << std::setprecision(1) << static_cast<double>(bytes) / 1024 << L" КБ";
    else stream << std::fixed << std::setprecision(1) << static_cast<double>(bytes) / (1024 * 1024) << L" МБ";
    return stream.str();
}

std::wstring windowText(HWND window) {
    int count = GetWindowTextLengthW(window);
    std::wstring value(static_cast<std::size_t>(count + 1), L'\0');
    GetWindowTextW(window, value.data(), count + 1);
    value.resize(static_cast<std::size_t>(count));
    return value;
}

std::wstring chooseDirectory(HWND parent) {
    BROWSEINFOW info{};
    info.hwndOwner = parent;
    info.lpszTitle = L"Виберіть директорію Minecraft Fabric instance";
    info.ulFlags = BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE;
    PIDLIST_ABSOLUTE item = SHBrowseForFolderW(&info);
    if (!item) return {};
    std::vector<wchar_t> value(32768, L'\0');
    bool ok = SHGetPathFromIDListEx(item, value.data(), static_cast<DWORD>(value.size()), GPFIDL_DEFAULT);
    CoTaskMemFree(item);
    return ok ? std::wstring(value.data()) : L"";
}

std::wstring chooseLauncher(HWND parent, const wchar_t* title = L"Виберіть EXE вашого Minecraft-лаунчера") {
    std::vector<wchar_t> name(32768, L'\0');
    OPENFILENAMEW info{};
    info.lStructSize = sizeof(info);
    info.hwndOwner = parent;
    info.lpstrFile = name.data();
    info.nMaxFile = static_cast<DWORD>(name.size());
    info.lpstrFilter = L"Windows executable (*.exe)\0*.exe\0";
    info.lpstrTitle = title;
    info.Flags = OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR;
    return GetOpenFileNameW(&info) ? name.data() : L"";
}

struct SettingsDialog : DialogSizing {
    HWND window = nullptr;
    HWND parent = nullptr;
    HWND instancePath = nullptr;
    HWND gamePath = nullptr;
    HWND javaPath = nullptr;
    HWND memory = nullptr;
    HWND manual = nullptr;
    HWND pinProfile = nullptr;
    std::vector<LaunchProfile> catalog;
    HWND launcherPath = nullptr;
    HWND list = nullptr;
    HFONT font = nullptr;
    HBRUSH background = nullptr;
    Settings settings;
    bool accepted = false;

    HWND add(const wchar_t* kind, const wchar_t* text, DWORD style, int x, int y, int w, int h, int id) {
        HWND child = CreateWindowExW(0, kind, text, WS_CHILD | WS_VISIBLE | style,
            scaled(x), scaled(y), scaled(w), scaled(h), window, reinterpret_cast<HMENU>(static_cast<INT_PTR>(id)), nullptr, nullptr);
        SendMessageW(child, WM_SETFONT, reinterpret_cast<WPARAM>(font), TRUE);
        remember(child, x, y, w, h);
        return child;
    }

    void createControls() {
        font = CreateFontW(-scaled(16), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
        background = CreateSolidBrush(RGB(22, 26, 25));
        add(L"STATIC", L"Точний Fabric-профіль", 0, 24, 12, 560, 22, 0);
        list = add(L"COMBOBOX", L"", WS_TABSTOP | CBS_DROPDOWNLIST | WS_VSCROLL, 24, 36, 560, 180, ID_INSTANCE_LIST);
        for (const auto& profile : catalog) {
            const auto& item = profile.instance;
            auto label = profile.launcherPath.filename().wstring() + L" · " + fromUtf8(item.versionId)
                + L" · Fabric " + fromUtf8(item.fabricVersion) + L" — " + item.directory.wstring();
            SendMessageW(list, CB_ADDSTRING, 0, reinterpret_cast<LPARAM>(label.c_str()));
        }
        add(L"STATIC", L"Корінь Minecraft із папкою versions", 0, 24, 74, 560, 22, 0);
        instancePath = add(L"EDIT", (settings.metadataRoot.empty() ? settings.instanceDir : settings.metadataRoot).c_str(), ES_AUTOHSCROLL | WS_BORDER | WS_TABSTOP, 24, 98, 448, 29, ID_PATH);
        add(L"BUTTON", L"Вибрати…", WS_TABSTOP, 482, 98, 102, 29, ID_PATH_PICK);
        add(L"STATIC", L"Точна директорія гри (mods, options, saves)", 0, 24, 136, 560, 22, 0);
        gamePath = add(L"EDIT", settings.instanceDir.c_str(), ES_AUTOHSCROLL | WS_BORDER | WS_TABSTOP, 24, 160, 448, 29, ID_GAME_PATH);
        add(L"BUTTON", L"Вибрати…", WS_TABSTOP, 482, 160, 102, 29, ID_GAME_PATH_PICK);
        add(L"STATIC", L"Встановлений Minecraft Launcher / TLauncher / Legacy", 0, 24, 198, 560, 22, 0);
        launcherPath = add(L"EDIT", settings.launcherPath.c_str(), ES_AUTOHSCROLL | WS_BORDER | WS_TABSTOP, 24, 222, 448, 29, ID_LAUNCHER);
        add(L"BUTTON", L"Вибрати…", WS_TABSTOP, 482, 222, 102, 29, ID_LAUNCHER_PICK);
        add(L"STATIC", L"Java x64 — порожнє поле: автоматичний пошук", 0, 24, 260, 560, 22, 0);
        javaPath = add(L"EDIT", settings.javaPath.c_str(), ES_AUTOHSCROLL | WS_BORDER | WS_TABSTOP, 24, 284, 448, 29, ID_JAVA_PATH);
        add(L"BUTTON", L"Вибрати…", WS_TABSTOP, 482, 284, 102, 29, ID_JAVA_PICK);
        add(L"STATIC", L"RAM для Minecraft у MiB — 0: автоматично", 0, 24, 322, 560, 22, 0);
        memory = add(L"EDIT", std::to_wstring(settings.memoryMiB).c_str(), ES_NUMBER | WS_BORDER | WS_TABSTOP, 24, 346, 126, 29, ID_MEMORY);
        const auto system = inspectSystemEnvironment();
        const auto budget = memoryBudget(system.totalMemoryBytes, system.availableMemoryBytes);
        auto memoryHint = L"Авто: " + std::to_wstring(budget.recommendedMiB) + L" MiB; доступний бюджет: " + std::to_wstring(budget.maximumMiB) + L" MiB";
        add(L"STATIC", memoryHint.c_str(), 0, 166, 350, 418, 24, 0);
        const auto disk = inspectStorageSpace(settings.instanceDir.empty() ? localDataRoot() : settings.instanceDir);
        auto environment = system.windowsName + L" build " + std::to_wstring(system.windowsBuild) + L" · " + system.architecture
            + L"\nRAM: " + formatBytes(system.availableMemoryBytes) + L" / " + formatBytes(system.totalMemoryBytes)
            + L" · диск: " + (disk.known ? formatBytes(disk.availableBytes) : std::wstring(L"невідомо"));
        add(L"STATIC", environment.c_str(), 0, 24, 384, 560, 42, 0);
        manual = add(L"BUTTON", L"Запускати Fabric вручну (Store / інший лаунчер)", WS_TABSTOP | BS_AUTOCHECKBOX, 24, 433, 560, 22, ID_MANUAL);
        SetWindowTheme(manual, L"", L""); // Let this dark dialog supply readable checkbox text colors.
        SendMessageW(manual, BM_SETCHECK, settings.manualLaunch ? BST_CHECKED : BST_UNCHECKED, 0);
        pinProfile = add(L"BUTTON", L"Закріпити профіль замість автовибору Legacy", WS_TABSTOP | BS_AUTOCHECKBOX, 24, 457, 560, 22, ID_PIN_PROFILE);
        SetWindowTheme(pinProfile, L"", L"");
        SendMessageW(pinProfile, BM_SETCHECK, settings.profilePinned ? BST_CHECKED : BST_UNCHECKED, 0);
        add(L"BUTTON", L"Перевірити файли", WS_TABSTOP, 24, 486, 174, 30, ID_VERIFY);
        add(L"BUTTON", L"Попередня версія", WS_TABSTOP, 210, 486, 174, 30, ID_ROLLBACK);
        add(L"BUTTON", L"Журнал", WS_TABSTOP, 396, 486, 188, 30, ID_LOGS);
        add(L"BUTTON", L"Зберегти", WS_TABSTOP | BS_DEFPUSHBUTTON, 340, 542, 118, 32, ID_SETTINGS_SAVE);
        add(L"BUTTON", L"Скасувати", WS_TABSTOP, 468, 542, 116, 32, ID_SETTINGS_CANCEL);
        for (std::size_t i = 0; i < catalog.size(); ++i) {
            const auto& profile = catalog[i];
            if (profile.instance.directory == settings.instanceDir && profile.instance.versionId == settings.versionId
                && profile.launcherPath == settings.launcherPath && profile.instance.launcherGameRoot == settings.metadataRoot) {
                SendMessageW(list, CB_SETCURSEL, i, 0); break;
            }
        }
    }

    void refreshProfiles() {
        auto before = settings.versionId;
        LRESULT chosen = SendMessageW(list, CB_GETCURSEL, 0, 0);
        if (chosen >= 0 && static_cast<std::size_t>(chosen) < catalog.size()) before = catalog[chosen].instance.versionId;
        catalog.clear();
        try {
            for (const auto& item : enumerateMinecraftProfiles(windowText(instancePath), windowText(gamePath)))
                catalog.push_back({item, windowText(launcherPath), false});
        } catch (const std::exception&) { catalog.clear(); }
        SendMessageW(list, CB_RESETCONTENT, 0, 0);
        for (std::size_t i=0; i<catalog.size(); ++i) {
            auto label = fromUtf8(catalog[i].instance.versionId) + L" — " + catalog[i].instance.directory.wstring();
            SendMessageW(list, CB_ADDSTRING, 0, reinterpret_cast<LPARAM>(label.c_str()));
            if (catalog[i].instance.versionId == before || catalog.size() == 1) SendMessageW(list, CB_SETCURSEL, i, 0);
        }
    }

    static LRESULT CALLBACK procedure(HWND hwnd, UINT msg, WPARAM wparam, LPARAM lparam) {
        auto self = reinterpret_cast<SettingsDialog*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
        if (msg == WM_NCCREATE) {
            self = static_cast<SettingsDialog*>(reinterpret_cast<CREATESTRUCTW*>(lparam)->lpCreateParams);
            self->window = hwnd;
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
        }
        if (!self) return DefWindowProcW(hwnd, msg, wparam, lparam);
        switch (msg) {
        case WM_CREATE: self->createControls(); return 0;
        case WM_DPICHANGED:
            self->rescale(hwnd, 610, 588, HIWORD(wparam), reinterpret_cast<RECT*>(lparam), self->font, 16);
            return 0;
        case WM_ERASEBKGND: {
            RECT area{}; GetClientRect(hwnd, &area);
            FillRect(reinterpret_cast<HDC>(wparam), &area, self->background);
            return 1;
        }
        case WM_CTLCOLORSTATIC:
        case WM_CTLCOLORBTN:
        case WM_CTLCOLOREDIT:
        case WM_CTLCOLORLISTBOX: {
            HDC dc = reinterpret_cast<HDC>(wparam);
            SetTextColor(dc, RGB(228, 234, 230));
            SetBkColor(dc, RGB(22, 26, 25));
            return reinterpret_cast<LRESULT>(self->background);
        }
        case WM_COMMAND:
            if (LOWORD(wparam) == ID_PATH_PICK) {
                auto value = chooseDirectory(hwnd);
                if (!value.empty()) {
                    SetWindowTextW(self->instancePath, value.c_str());
                    SetWindowTextW(self->gamePath, value.c_str());
                    self->refreshProfiles();
                }
            } else if (LOWORD(wparam) == ID_GAME_PATH_PICK) {
                auto value = chooseDirectory(hwnd);
                if (!value.empty()) { SetWindowTextW(self->gamePath, value.c_str()); self->refreshProfiles(); }
            } else if ((LOWORD(wparam) == ID_PATH || LOWORD(wparam) == ID_GAME_PATH) && HIWORD(wparam) == EN_KILLFOCUS) {
                self->refreshProfiles();
            } else if (LOWORD(wparam) == ID_LAUNCHER_PICK) {
                auto value = chooseLauncher(hwnd);
                if (!value.empty()) SetWindowTextW(self->launcherPath, value.c_str());
            } else if (LOWORD(wparam) == ID_JAVA_PICK) {
                auto value = chooseLauncher(hwnd, L"Виберіть java.exe сумісної Java x64");
                if (!value.empty()) SetWindowTextW(self->javaPath, value.c_str());
            } else if (LOWORD(wparam) == ID_INSTANCE_LIST && HIWORD(wparam) == CBN_SELCHANGE) {
                LRESULT index = SendMessageW(self->list, CB_GETCURSEL, 0, 0);
                if (index >= 0 && static_cast<std::size_t>(index) < self->catalog.size()) {
                    const auto& profile = self->catalog[index];
                    const auto& selected = profile.instance;
                    auto root = selected.launcherGameRoot.empty() ? selected.directory : selected.launcherGameRoot;
                    SetWindowTextW(self->instancePath, root.c_str());
                    SetWindowTextW(self->gamePath, selected.directory.c_str());
                    SetWindowTextW(self->launcherPath, profile.launcherPath.c_str());
                    self->settings.versionId = selected.versionId;
                    SendMessageW(self->pinProfile, BM_SETCHECK, BST_CHECKED, 0);
                }
            } else if (LOWORD(wparam) == ID_SETTINGS_SAVE) {
                try {
                auto selected = inspectMinecraftInstance(windowText(self->instancePath));
                if (!selected.recognized) {
                    MessageBoxW(hwnd, L"Вибрана директорія не схожа на Minecraft instance. Виберіть папку з versions, mods або options.txt.", DASH_PRODUCT, MB_OK | MB_ICONWARNING);
                    return 0;
                }
                auto launcher = fs::path(windowText(self->launcherPath));
                std::error_code error;
                const bool manual = SendMessageW(self->manual, BM_GETCHECK, 0, 0) == BST_CHECKED;
                if ((!manual && launcher.empty())
                    || (!launcher.empty() && (!launcher.is_absolute() || !winpath::is_regular_file(launcher, error)
                        || _wcsicmp(launcher.extension().c_str(), L".exe") != 0 || isKnownLauncherInstaller(launcher)))) {
                    MessageBoxW(hwnd, L"Виберіть встановлений EXE лаунчера або ввімкніть ручний запуск і залиште поле порожнім.", DASH_PRODUCT, MB_OK | MB_ICONWARNING);
                    return 0;
                }
                auto game = fs::path(windowText(self->gamePath));
                if (game.empty()) game = selected.directory;
                if (!winpath::is_directory(game)) {
                    MessageBoxW(hwnd, L"Виберіть наявну фактичну директорію гри.", DASH_PRODUCT, MB_OK | MB_ICONWARNING); return 0;
                }
                const auto java = fs::path(windowText(self->javaPath));
                if (!java.empty() && (!java.is_absolute() || !winpath::is_regular_file(java))) {
                    MessageBoxW(hwnd, L"Виберіть наявний java.exe або залиште поле порожнім для автоматичного пошуку.", DASH_PRODUCT, MB_OK | MB_ICONWARNING); return 0;
                }
                const auto ram = windowText(self->memory);
                if (ram.empty() || ram.size() > 7 || ram.find_first_not_of(L"0123456789") != std::wstring::npos || std::stoull(ram) > 1048576) {
                    MessageBoxW(hwnd, L"Вкажіть RAM у MiB або 0 для автоматичного бюджету.", DASH_PRODUCT, MB_OK | MB_ICONWARNING); return 0;
                }
                self->settings.instanceDir = winpath::canonical(game);
                self->settings.metadataRoot = selected.directory;
                self->settings.versionId.clear();
                auto index = SendMessageW(self->list, CB_GETCURSEL, 0, 0);
                if (index >= 0 && static_cast<std::size_t>(index) < self->catalog.size()) self->settings.versionId = self->catalog[index].instance.versionId;
                const auto exact = configuredProfile(self->settings);
                if (!supportsCurrentRuntime(exact)) {
                    MessageBoxW(hwnd, L"Оберіть Fabric 0.19.5 або новіший для Minecraft 1.21.11.", DASH_PRODUCT, MB_OK | MB_ICONWARNING);
                    return 0;
                }
                self->settings.versionId = exact.versionId;
                self->settings.launcherPath = launcher;
                self->settings.javaPath = java;
                self->settings.memoryMiB = static_cast<std::uint32_t>(std::stoul(ram));
                self->settings.manualLaunch = manual;
                self->settings.profilePinned = SendMessageW(self->pinProfile, BM_GETCHECK, 0, 0) == BST_CHECKED;
                self->accepted = true;
                DestroyWindow(hwnd);
                } catch (const std::exception&) {
                    MessageBoxW(hwnd, L"Перевірте папки гри й оберіть точний Fabric-профіль у списку.", DASH_PRODUCT, MB_OK | MB_ICONWARNING);
                }
            } else if (LOWORD(wparam) == ID_SETTINGS_CANCEL || LOWORD(wparam) == IDCANCEL) {
                DestroyWindow(hwnd);
            } else if (LOWORD(wparam) == ID_VERIFY || LOWORD(wparam) == ID_ROLLBACK || LOWORD(wparam) == ID_LOGS) {
                PostMessageW(self->parent, WM_COMMAND, LOWORD(wparam), 0);
                DestroyWindow(hwnd);
            }
            return 0;
        case WM_CLOSE: DestroyWindow(hwnd); return 0;
        case WM_DESTROY:
            if (self->font) DeleteObject(self->font);
            if (self->background) DeleteObject(self->background);
            self->window = nullptr;
            return 0;
        }
        return DefWindowProcW(hwnd, msg, wparam, lparam);
    }

    static bool show(HWND parent, Settings& settings, const std::vector<LaunchProfile>& profiles) {
        WNDCLASSEXW wc{}; wc.cbSize = sizeof(wc);
        wc.lpfnWndProc = procedure;
        wc.hInstance = GetModuleHandleW(nullptr);
        wc.lpszClassName = DASH_PRODUCT L"Settings";
        wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
        RegisterClassExW(&wc);
        SettingsDialog dialog;
        dialog.parent = parent;
        dialog.settings = settings;
        dialog.catalog = profiles;
        auto fit = placeWindow(610, 588, windowDpi(parent), parent, nullptr, true);
        dialog.layoutDpi = fit.dpi;
        HWND window = CreateWindowExW(WS_EX_DLGMODALFRAME, wc.lpszClassName,
            L"Налаштування " DASH_PRODUCT,
            WS_POPUP | WS_CAPTION | WS_SYSMENU, fit.bounds.left, fit.bounds.top,
            fit.bounds.right - fit.bounds.left, fit.bounds.bottom - fit.bounds.top,
            parent, nullptr, wc.hInstance, &dialog);
        if (!window) return false;
        BOOL dark = TRUE;
        DwmSetWindowAttribute(window, 20, &dark, sizeof(dark));
        EnableWindow(parent, FALSE);
        ShowWindow(window, SW_SHOW);
        MSG message{};
        while (dialog.window && GetMessageW(&message, nullptr, 0, 0) > 0) {
            if (!IsDialogMessageW(window, &message)) {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
        EnableWindow(parent, TRUE);
        SetForegroundWindow(parent);
        if (dialog.accepted) settings = dialog.settings;
        return dialog.accepted;
    }
};

struct CleanupDialog : DialogSizing {
    HWND window = nullptr;
    HWND parent = nullptr;
    HWND list = nullptr;
    HFONT font = nullptr;
    HBRUSH background = nullptr;
    const CleanupPlan* plan = nullptr;
    bool accepted = false;

    void createControls() {
        background = CreateSolidBrush(RGB(22, 26, 25));
        font = CreateFontW(-scaled(15), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
        auto child = [&](const wchar_t* kind, const wchar_t* label, DWORD style, int x, int y, int w, int h, int id) {
            HWND handle = CreateWindowExW(0, kind, label, WS_CHILD | WS_VISIBLE | style,
                scaled(x), scaled(y), scaled(w), scaled(h),
                window, reinterpret_cast<HMENU>(static_cast<INT_PTR>(id)), nullptr, nullptr);
            SendMessageW(handle, WM_SETFONT, reinterpret_cast<WPARAM>(font), TRUE);
            remember(handle, x, y, w, h);
            return handle;
        };
        child(L"STATIC", L"Тимчасові файли " DASH_PRODUCT, 0, 20, 15, 790, 26, 0);
        list = child(WC_LISTVIEWW, L"", WS_TABSTOP | WS_BORDER | LVS_REPORT | LVS_SINGLESEL, 20, 53, 790, 303, 1);
        ListView_SetExtendedListViewStyle(list, LVS_EX_FULLROWSELECT | LVS_EX_DOUBLEBUFFER | LVS_EX_LABELTIP);
        ListView_SetBkColor(list, RGB(18, 23, 21));
        ListView_SetTextBkColor(list, RGB(18, 23, 21));
        ListView_SetTextColor(list, RGB(228, 234, 230));
        const wchar_t* headers[] = {L"Повний шлях", L"Категорія", L"Розмір, байтів"};
        int widths[] = {505, 155, 125};
        for (int i = 0; i < 3; ++i) {
            LVCOLUMNW column{};
            column.mask = LVCF_TEXT | LVCF_WIDTH | LVCF_FMT;
            column.fmt = i == 2 ? LVCFMT_RIGHT : LVCFMT_LEFT;
            column.cx = scaled(widths[i]);
            column.pszText = const_cast<LPWSTR>(headers[i]);
            ListView_InsertColumn(list, i, &column);
        }
        int index = 0;
        for (const auto& entry : plan->entries) {
            auto path = entry.path.wstring();
            auto category = entry.category == "download" ? std::wstring(L"Завантаження")
                : entry.category == "staging" ? std::wstring(L"Встановлення") : std::wstring(L"Тимчасові");
            auto size = std::to_wstring(entry.bytes);
            LVITEMW item{};
            item.mask = LVIF_TEXT;
            item.iItem = index;
            item.pszText = path.data();
            ListView_InsertItem(list, &item);
            ListView_SetItemText(list, index, 1, category.data());
            ListView_SetItemText(list, index, 2, size.data());
            ++index;
        }
        auto summary = L"Файлів: " + std::to_wstring(plan->entries.size()) + L"   •   Разом: "
            + std::to_wstring(plan->totalBytes) + L" байтів (" + formatBytes(plan->totalBytes) + L")";
        if (plan->entries.empty()) summary += L"\nТимчасових файлів для очищення немає.";
        child(L"STATIC", summary.c_str(), 0, 20, 368, 790, 44, 0);
        HWND clean = child(L"BUTTON", L"Очистити", WS_TABSTOP, 558, 429, 120, 34, IDYES);
        child(L"BUTTON", L"Скасувати", WS_TABSTOP | BS_DEFPUSHBUTTON, 690, 429, 120, 34, IDCANCEL);
        EnableWindow(clean, !plan->entries.empty());
    }

    static LRESULT CALLBACK procedure(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
        auto self = reinterpret_cast<CleanupDialog*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
        if (msg == WM_NCCREATE) {
            self = static_cast<CleanupDialog*>(reinterpret_cast<CREATESTRUCTW*>(lp)->lpCreateParams);
            self->window = hwnd;
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
        }
        if (!self) return DefWindowProcW(hwnd, msg, wp, lp);
        switch (msg) {
        case WM_CREATE: self->createControls(); return 0;
        case WM_DPICHANGED:
            self->rescale(hwnd, 834, 478, HIWORD(wp), reinterpret_cast<RECT*>(lp), self->font, 15);
            ListView_SetColumnWidth(self->list, 0, self->scaled(505));
            ListView_SetColumnWidth(self->list, 1, self->scaled(155));
            ListView_SetColumnWidth(self->list, 2, self->scaled(125));
            return 0;
        case WM_ERASEBKGND: {
            RECT area{}; GetClientRect(hwnd, &area);
            FillRect(reinterpret_cast<HDC>(wp), &area, self->background);
            return 1;
        }
        case WM_CTLCOLORSTATIC: {
            auto dc = reinterpret_cast<HDC>(wp);
            SetTextColor(dc, RGB(228, 234, 230));
            SetBkColor(dc, RGB(22, 26, 25));
            return reinterpret_cast<LRESULT>(self->background);
        }
        case WM_COMMAND:
            if (LOWORD(wp) == IDYES && !self->plan->entries.empty()) {
                self->accepted = true;
                DestroyWindow(hwnd);
            } else if (LOWORD(wp) == IDCANCEL) DestroyWindow(hwnd);
            return 0;
        case WM_CLOSE: DestroyWindow(hwnd); return 0;
        case WM_DESTROY:
            if (self->font) DeleteObject(self->font);
            if (self->background) DeleteObject(self->background);
            self->window = nullptr;
            return 0;
        }
        return DefWindowProcW(hwnd, msg, wp, lp);
    }

    static bool show(HWND parent, const CleanupPlan& plan) {
        WNDCLASSEXW wc{}; wc.cbSize = sizeof(wc);
        wc.lpfnWndProc = procedure;
        wc.hInstance = GetModuleHandleW(nullptr);
        wc.lpszClassName = L"DashCleanupPreview";
        wc.hbrBackground = reinterpret_cast<HBRUSH>(COLOR_WINDOW + 1);
        wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
        RegisterClassExW(&wc);
        CleanupDialog dialog;
        dialog.parent = parent;
        dialog.plan = &plan;
        RECT parentRect{};
        GetWindowRect(parent, &parentRect);
        auto fit = placeWindow(834, 478, windowDpi(parent), parent, nullptr, true);
        dialog.layoutDpi = fit.dpi;
        HWND window = CreateWindowExW(WS_EX_DLGMODALFRAME, wc.lpszClassName, L"Очистка " DASH_PRODUCT,
            WS_POPUP | WS_CAPTION | WS_SYSMENU, fit.bounds.left, fit.bounds.top,
            fit.bounds.right - fit.bounds.left, fit.bounds.bottom - fit.bounds.top,
            parent, nullptr, wc.hInstance, &dialog);
        if (!window) return false;
        EnableWindow(parent, FALSE);
        ShowWindow(window, SW_SHOW);
        MSG message{};
        while (dialog.window && GetMessageW(&message, nullptr, 0, 0) > 0) {
            if (!IsDialogMessageW(window, &message)) {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
        EnableWindow(parent, TRUE);
        SetForegroundWindow(parent);
        return dialog.accepted;
    }
};

// Launch has its own short profile chooser. It cannot edit JVM, cleanup, rollback or
// other settings. A command link always represents one complete profile/launcher pair.
struct ProfilePicker {
    static constexpr wchar_t title[] = L"Вибір профілю Fabric";
    static std::optional<LaunchProfile> show(HWND owner, std::vector<LaunchProfile> catalog) {
        constexpr int browse = 610, back = 611, next = 612, first = 700;
        constexpr size_t perPage = 4;
        size_t offset = 0;
        for (;;) {
            std::erase_if(catalog, [](const auto& p) { return !supportsCurrentRuntime(p.instance); });
            std::array<std::wstring, perPage> labels;
            std::vector<TASKDIALOG_BUTTON> buttons;
            const auto count = std::min(perPage, catalog.size() - offset);
            for (size_t i = 0; i < count; ++i) {
                const auto& p = catalog[offset + i];
                auto launcher = p.launcherPath.empty() ? L"Ручний запуск" : p.launcherPath.filename().wstring();
                labels[i] = launcher + L" · " + fromUtf8(p.instance.versionId) + L" · Fabric "
                    + fromUtf8(p.instance.fabricVersion) + L"\n" + p.instance.directory.wstring();
                buttons.push_back({first + static_cast<int>(i), labels[i].c_str()});
            }
            if (offset) buttons.push_back({back, L"Попередні профілі"});
            if (offset + count < catalog.size()) buttons.push_back({next, L"Інші профілі"});
            buttons.push_back({browse, L"Вибрати папку Minecraft…"});
            TASKDIALOGCONFIG config{};
            config.cbSize = sizeof(config);
            config.hwndParent = owner;
            config.dwFlags = TDF_ALLOW_DIALOG_CANCELLATION | TDF_USE_COMMAND_LINKS | TDF_POSITION_RELATIVE_TO_WINDOW;
            config.dwCommonButtons = TDCBF_CANCEL_BUTTON;
            config.pszWindowTitle = title;
            config.pszMainInstruction = count ? L"Який профіль використати?" : L"Сумісний профіль не знайдено";
            config.pszContent = count ? DASH_PRODUCT L" буде встановлено в папку mods вибраної гри."
                : L"Потрібні Minecraft 1.21.11 і Fabric Loader 0.19.5 або новіший. Виберіть директорію гри з папкою versions.";
            config.cButtons = static_cast<UINT>(buttons.size());
            config.pButtons = buttons.data();
            config.nDefaultButton = IDCANCEL;
            int chosen = IDCANCEL;
            if (FAILED(TaskDialogIndirect(&config, &chosen, nullptr, nullptr)))
                throw CoreError("Не вдалося відкрити вибір профілю Fabric.");
            if (chosen >= first && chosen < first + static_cast<int>(count)) return catalog[offset + chosen - first];
            if (chosen == next && offset + count < catalog.size()) offset += perPage;
            else if (chosen == back && offset >= perPage) offset -= perPage;
            else if (chosen == browse) {
                const auto directory = chooseDirectory(owner);
                if (directory.empty()) continue;
                auto custom = findLaunchProfiles({inspectMinecraftInstance(directory)}, findMinecraftLaunchers());
                if (std::none_of(custom.begin(), custom.end(), [](const auto& p) { return supportsCurrentRuntime(p.instance); })) {
                    MessageBoxW(owner, L"У цій папці потрібні Minecraft 1.21.11 і Fabric Loader 0.19.5 або новіший.",
                        title, MB_ICONWARNING | MB_OK);
                    continue;
                }
                catalog = std::move(custom);
                offset = 0;
            } else return std::nullopt;
        }
    }
};

class Application {
    friend struct LaunchUiProbe;
public:
    explicit Application(HINSTANCE instance, fs::path dataRoot) : instance_(instance), paths_(AppPaths::under(dataRoot, LoaderEdition)) {
        std::wstring executable(32768, L'\0');
        auto length = GetModuleFileNameW(instance, executable.data(), static_cast<DWORD>(executable.size()));
        if (!length || length >= executable.size()) throw CoreError("Не вдалося визначити каталог Loader.");
        executable.resize(length);
        auto bundle = winpath::normal(executable).parent_path() / (LoaderEdition == Edition::Visuals ? L"SignedVisuals" : L"SignedRuntime");
        if (winpath::is_directory(bundle)) bundle_ = bundle;
    }
    ~Application() { cancelled_.store(true); if (worker_.joinable()) worker_.join(); if (buttonFont_) DeleteObject(buttonFont_); }

    bool createWindow() {
        WNDCLASSEXW wc{}; wc.cbSize = sizeof(wc);
        wc.lpfnWndProc = procedure;
        wc.hInstance = instance_;
        wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
        wc.hIcon = LoadIconW(instance_, MAKEINTRESOURCEW(1));
        if (!wc.hIcon) wc.hIcon = LoadIconW(nullptr, IDI_APPLICATION);
        wc.hIconSm = wc.hIcon;
        wc.lpszClassName = DASH_PRODUCT L"LoaderWindow";
        if (!RegisterClassExW(&wc) && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) return false;
        auto placement = placeWindow(820, 588, systemDpi(), nullptr);
        dpi_ = placement.dpi;
        const auto& bounds = placement.bounds;
        window_ = CreateWindowExW(WS_EX_APPWINDOW, wc.lpszClassName, DASH_PRODUCT L" Loader",
            WS_POPUP | WS_MINIMIZEBOX | WS_CLIPCHILDREN, bounds.left, bounds.top, bounds.right - bounds.left, bounds.bottom - bounds.top,
            nullptr, nullptr, instance_, this);
        return window_ != nullptr;
    }

    int run(int show) {
        if (!createWindow()) return 1;
        ShowWindow(window_, show);
        UpdateWindow(window_);
        acknowledgeSelfUpdate();
        start(Job::Scan);
        MSG message{};
        while (GetMessageW(&message, nullptr, 0, 0) > 0) {
            if (!IsDialogMessageW(window_, &message)) {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
        return static_cast<int>(message.wParam);
    }

private:
    HINSTANCE instance_;
    HWND window_ = nullptr;
    HWND primary_ = nullptr, settingsButton_ = nullptr, cleanupButton_ = nullptr, minButton_ = nullptr, closeButton_ = nullptr;
    HWND reportButton_ = nullptr;
    std::optional<LaunchDiagnostics> diagnostics_;
    std::unique_ptr<void, decltype(&CloseHandle)> confirmedProcess_{nullptr, &CloseHandle};
    HFONT buttonFont_ = nullptr;
    AppPaths paths_;
    fs::path bundle_;
    Settings settings_;
    MinecraftInstance selected_;
    std::vector<LaunchProfile> profiles_;
    std::vector<JavaRuntime> runtimes_;
    std::vector<MinecraftProcess> processes_;
    std::optional<Release> release_;
    fs::path cachedJar_;
    std::optional<InstalledRuntime> installed_;
    State state_ = State::RuntimeChecking;
    std::wstring detail_ = L"Знаходимо Minecraft та перевіряємо середовище.";
    OperationProgress progress_;
    std::atomic<bool> cancelled_{false};
    std::thread worker_;
    bool busy_ = false, closing_ = false;
    bool polling_ = false, removed_ = false, rescan_ = false;
    DWORD pausedPid_ = 0;
    std::optional<RuntimeActionResult> blocked_;
    std::wstring lastOtherNotice_;
    WPARAM deferredCommand_ = 0;
    float dpi_ = 96;
    float animation_ = 0;
    ComPtr<ID2D1Factory> factory_;
    ComPtr<IDWriteFactory> textFactory_;
    ComPtr<ID2D1HwndRenderTarget> target_;
    ComPtr<ID2D1SolidColorBrush> brush_;
    ComPtr<IDWriteTextFormat> normal_, small_, heading_;

    static LRESULT CALLBACK procedure(HWND window, UINT message, WPARAM wparam, LPARAM lparam) {
        auto self = reinterpret_cast<Application*>(GetWindowLongPtrW(window, GWLP_USERDATA));
        if (message == WM_NCCREATE) {
            self = static_cast<Application*>(reinterpret_cast<CREATESTRUCTW*>(lparam)->lpCreateParams);
            self->window_ = window;
            SetWindowLongPtrW(window, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
        }
        if (!self) return DefWindowProcW(window, message, wparam, lparam);
        try {
            return self->dispatch(message, wparam, lparam);
        } catch (const std::exception& error) {
            auto detail = fromUtf8(error.what());
            MessageBoxW(window, detail.c_str(), DASH_PRODUCT L" Loader", MB_OK | MB_ICONERROR);
            return 0;
        }
    }

    int pixels(float value) const { return static_cast<int>(value * dpi_ / 96); }
    float width() const { RECT r{}; GetClientRect(window_, &r); return (r.right - r.left) * 96.0f / dpi_; }
    float height() const { RECT r{}; GetClientRect(window_, &r); return (r.bottom - r.top) * 96.0f / dpi_; }

    HWND button(const wchar_t* label, int id) {
        HWND value = CreateWindowExW(0, L"BUTTON", label, WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_OWNERDRAW,
            0, 0, 1, 1, window_, reinterpret_cast<HMENU>(static_cast<INT_PTR>(id)), instance_, nullptr);
        SendMessageW(value, WM_SETFONT, reinterpret_cast<WPARAM>(buttonFont_), TRUE);
        return value;
    }

    void createControls() {
        buttonFont_ = CreateFontW(-pixels(14), 0, 0, 0, FW_MEDIUM, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
        settingsButton_ = button(L"Налаштування", ID_SETTINGS);
        minButton_ = button(L"—", ID_MINIMIZE);
        closeButton_ = button(L"×", ID_CLOSE);
        cleanupButton_ = button(L"Очистка", ID_CLEANUP);
        reportButton_ = button(L"Створити діагностичний звіт", ID_REPORT);
        ShowWindow(reportButton_, SW_HIDE);
        primary_ = button(L"Перевірка…", ID_PRIMARY);
        controls();
        layout();
        SetTimer(window_, 1, 33, nullptr);
    }

    void layout() {
        float w = width(), h = height();
        MoveWindow(settingsButton_, pixels(w - 220), pixels(18), pixels(116), pixels(32), TRUE);
        MoveWindow(minButton_, pixels(w - 92), pixels(18), pixels(32), pixels(32), TRUE);
        MoveWindow(closeButton_, pixels(w - 54), pixels(18), pixels(32), pixels(32), TRUE);
        MoveWindow(cleanupButton_, pixels(28), pixels(h - 74), pixels(122), pixels(42), TRUE);
        MoveWindow(reportButton_, pixels(166), pixels(h - 74), pixels(250), pixels(42), TRUE);
        MoveWindow(primary_, pixels(w - 304), pixels(h - 76), pixels(276), pixels(46), TRUE);
    }

    void makeGraphics() {
        if (!factory_) {
            if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory_.put()))) throw CoreError("Direct2D initialization failed");
            if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                    reinterpret_cast<IUnknown**>(textFactory_.put())))) throw CoreError("DirectWrite initialization failed");
            if (FAILED(textFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_NORMAL, DWRITE_FONT_STYLE_NORMAL,
                    DWRITE_FONT_STRETCH_NORMAL, 15, L"uk-UA", normal_.put()))
                || FAILED(textFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_NORMAL, DWRITE_FONT_STYLE_NORMAL,
                    DWRITE_FONT_STRETCH_NORMAL, 12, L"uk-UA", small_.put()))
                || FAILED(textFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_FONT_STYLE_NORMAL,
                    DWRITE_FONT_STRETCH_NORMAL, 25, L"uk-UA", heading_.put()))) throw CoreError("Text initialization failed");
        }
        if (!target_) {
            RECT rectangle{};
            GetClientRect(window_, &rectangle);
            auto properties = D2D1::RenderTargetProperties();
            properties.dpiX = dpi_;
            properties.dpiY = dpi_;
            if (FAILED(factory_->CreateHwndRenderTarget(properties, D2D1::HwndRenderTargetProperties(window_,
                    D2D1::SizeU(rectangle.right, rectangle.bottom)), target_.put()))) throw CoreError("Cannot create the render target");
            if (FAILED(target_->CreateSolidColorBrush(D2D1::ColorF(1, 1, 1), brush_.put()))) throw CoreError("Cannot create the UI brush");
        }
    }

    void text(const std::wstring& value, IDWriteTextFormat* format, D2D1_RECT_F rect, D2D1_COLOR_F color, bool center = false) {
        format->SetTextAlignment(center ? DWRITE_TEXT_ALIGNMENT_CENTER : DWRITE_TEXT_ALIGNMENT_LEADING);
        brush_->SetColor(color);
        target_->DrawTextW(value.c_str(), static_cast<UINT32>(value.size()), format, rect, brush_.get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
    }

    std::wstring stateTitle() const {
        switch (state_) {
        case State::Discovering: return L"Пошук лаунчера";
        case State::Missing: return L"Minecraft не знайдено";
        case State::Found: return L"Minecraft знайдено";
        case State::FabricChecking: return L"Пошук Fabric";
        case State::FabricFound: return L"Fabric 1.21.11 знайдено";
        case State::JavaChecking: return L"Перевірка Java";
        case State::RuntimeChecking: return L"Перевірка " DASH_PRODUCT;
        case State::Downloading: return L"Завантаження Runtime";
        case State::UpdatingLoader: return L"Оновлення " DASH_PRODUCT L" Loader";
        case State::Installing: return L"Встановлення " DASH_PRODUCT;
        case State::Starting: return L"Запуск Minecraft";
        case State::Waiting: return L"Очікування ініціалізації";
        case State::Success: return DASH_PRODUCT L" успішно запущено";
        case State::Paused: return DASH_PRODUCT L" призупинено";
        case State::Removing: return L"Очікування видалення";
        case State::Removed: return DASH_PRODUCT L" видалено";
        case State::Rejected: return L"Запит відхилено";
        case State::Error: return L"Помилка запуску";
        }
        return L"Перевірка " DASH_PRODUCT;
    }

    void paint() {
        PAINTSTRUCT paint{};
        BeginPaint(window_, &paint);
        try {
            makeGraphics();
            target_->BeginDraw();
            target_->Clear(D2D1::ColorF(0x0d1114));
            auto w = width(), h = height();
            brush_->SetColor(D2D1::ColorF(0x30383e));
            target_->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(0.5f, 0.5f, w - .5f, h - .5f), 14, 14), brush_.get());
            brush_->SetColor(D2D1::ColorF(0x242c30));
            target_->DrawLine(D2D1::Point2F(22, 68), D2D1::Point2F(w - 22, 68), brush_.get());
            text(DASH_PRODUCT, normal_.get(), D2D1::RectF(54, 24, 270, 48), D2D1::ColorF(.90f, .95f, .92f));
            brush_->SetColor(D2D1::ColorF(LoaderEdition == Edition::Visuals ? 0x262445 : 0x172b24));
            target_->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(157, 22, 264, 46), 6, 6), brush_.get());
            text(L"LOADER " + fromUtf8(DASH_LOADER_VERSION), small_.get(), D2D1::RectF(157, 26, 264, 46), D2D1::ColorF(LoaderEdition == Edition::Visuals ? 0xc2bafa : 0x88ceb0), true);
            brush_->SetColor(D2D1::ColorF(.36f, .80f, .58f));
            target_->DrawLine(D2D1::Point2F(28, 28), D2D1::Point2F(43, 28), brush_.get(), 3);
            target_->DrawLine(D2D1::Point2F(43, 28), D2D1::Point2F(43, 41), brush_.get(), 3);
            target_->DrawLine(D2D1::Point2F(43, 41), D2D1::Point2F(28, 41), brush_.get(), 3);
            float center = w / 2;
            float top = 125;
            const auto panel = D2D1::RoundedRect(D2D1::RectF(center - 66, top - 8, center + 66, top + 102), 24, 24);
            brush_->SetColor(D2D1::ColorF(0x14221e));
            target_->FillRoundedRectangle(panel, brush_.get());
            brush_->SetColor(D2D1::ColorF(0x1f3b31));
            target_->DrawRoundedRectangle(panel, brush_.get());
            brush_->SetColor(D2D1::ColorF(0x59bd8e));
            target_->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(center - 43, top + 12, center + 43, top + 68), 6, 6), brush_.get(), 2);
            target_->DrawLine(D2D1::Point2F(center, top + 69), D2D1::Point2F(center, top + 84), brush_.get(), 2);
            target_->DrawLine(D2D1::Point2F(center - 21, top + 84), D2D1::Point2F(center + 21, top + 84), brush_.get(), 2);
            brush_->SetColor(D2D1::ColorF(.18f, .38f, .26f));
            target_->FillRectangle(D2D1::RectF(center - 14, top + 29, center + 14, top + 52), brush_.get());
            brush_->SetColor(D2D1::ColorF(.35f, .71f, .43f));
            target_->FillRectangle(D2D1::RectF(center - 14, top + 27, center + 14, top + 34), brush_.get());
            text(stateTitle(), heading_.get(), D2D1::RectF(40, 251, w - 40, 292),
                state_ == State::Error ? D2D1::ColorF(.92f, .55f, .49f) : D2D1::ColorF(.92f, .96f, .93f), true);
            text(detail_, normal_.get(), D2D1::RectF(65, 299, w - 65, 398), D2D1::ColorF(0xaebdb9), true);
            const auto installation = selected_.directory.empty() ? L"" : selected_.directory.wstring();
            text(installation, small_.get(), D2D1::RectF(38, h - 159, w - 38, h - 126), D2D1::ColorF(0x8b9c9f), true);
            if (!runtimes_.empty()) {
                auto java = std::find_if(runtimes_.begin(), runtimes_.end(), [](const auto& value) { return value.compatible; });
                std::wstring runtime = java == runtimes_.end() ? L"Java: сумісний runtime не знайдено" : java->description;
                if (installed_ && installed_->verified) runtime += L"   ·   Dash " + fromUtf8(installed_->version);
                text(runtime, small_.get(), D2D1::RectF(38, h - 124, w - 38, h - 102), D2D1::ColorF(0x8db6a5), true);
            }
            if (busy_ && !polling_) {
                float left = 170, right = w - 170, y = h - 184;
                brush_->SetColor(D2D1::ColorF(.11f, .19f, .15f));
                target_->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(left, y, right, y + 4), 2, 2), brush_.get());
                float amount = progress_.total ? std::clamp(static_cast<float>(progress_.completed) / progress_.total, 0.f, 1.f) : .22f;
                float start = progress_.total ? left : left + (right - left) * (1 - amount)
                    * (.5f - .5f * std::cos(animation_ * 6.2831853f));
                brush_->SetColor(D2D1::ColorF(.34f, .77f, .53f));
                target_->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(start, y, std::min(right, start + (right - left) * amount), y + 4), 2, 2), brush_.get());
            }
            brush_->SetColor(D2D1::ColorF(0x242c30));
            target_->DrawLine(D2D1::Point2F(22, h - 93), D2D1::Point2F(w - 22, h - 93), brush_.get());
            if (target_->EndDraw() == D2DERR_RECREATE_TARGET) { brush_.reset(); target_.reset(); }
        } catch (...) {
            FillRect(paint.hdc, &paint.rcPaint, reinterpret_cast<HBRUSH>(GetStockObject(BLACK_BRUSH)));
        }
        EndPaint(window_, &paint);
    }

    static constexpr int buttonCount = ID_REPORT - ID_PRIMARY + 1;
    std::array<float, buttonCount> hover_{};

    void updateHover() {
        POINT mouse{};
        const HWND over = IsWindowEnabled(window_) && !IsIconic(window_) && GetCursorPos(&mouse)
            ? WindowFromPoint(mouse) : nullptr;
        for (int index = 0; index < buttonCount; ++index) {
            auto child = GetDlgItem(window_, ID_PRIMARY + index);
            auto& amount = hover_[index];
            const float target = child == over && IsWindowEnabled(child) ? 1.f : 0.f;
            if (amount == target) continue;
            amount = std::abs(amount - target) < .035f ? target : amount + .38f * (target - amount);
            InvalidateRect(child, nullptr, FALSE);
        }
    }

    void drawButton(DRAWITEMSTRUCT* item) {
        if (item->CtlID < ID_PRIMARY || item->CtlID > ID_REPORT) return;
        RECT rectangle = item->rcItem;
        bool enabled = (item->itemState & ODS_DISABLED) == 0;
        bool pressed = (item->itemState & ODS_SELECTED) != 0;
        bool primary = item->CtlID == ID_PRIMARY;
        int light = enabled ? static_cast<int>(hover_[item->CtlID - ID_PRIMARY] * 15) : 0;
        COLORREF background = primary ? (enabled ? RGB(36 + light, 132 + light, 88 + light) : RGB(28, 51, 44))
            : RGB(25 + light, 31 + light, 35 + light);
        if (item->CtlID == ID_CLOSE && light) background = RGB(25 + light * 6, 31 + light, 35 + light);
        if (pressed && enabled) background = primary ? RGB(24, 100, 66) : RGB(20, 26, 30);
        SetDCBrushColor(item->hDC, RGB(13, 17, 20));
        FillRect(item->hDC, &rectangle, static_cast<HBRUSH>(GetStockObject(DC_BRUSH)));
        HBRUSH fill = CreateSolidBrush(background);
        HPEN border = CreatePen(PS_SOLID, 1, primary && enabled ? RGB(76, 175, 126) : RGB(43 + light, 53 + light, 59 + light));
        HGDIOBJ oldBrush = SelectObject(item->hDC, fill), oldPen = SelectObject(item->hDC, border);
        RoundRect(item->hDC, rectangle.left, rectangle.top, rectangle.right, rectangle.bottom, pixels(16), pixels(16));
        SelectObject(item->hDC, oldBrush); SelectObject(item->hDC, oldPen);
        DeleteObject(fill); DeleteObject(border);
        SetBkMode(item->hDC, TRANSPARENT);
        SetTextColor(item->hDC, enabled ? RGB(244, 249, 247) : RGB(157, 182, 173));
        auto oldFont = SelectObject(item->hDC, buttonFont_);
        auto label = windowText(item->hwndItem);
        DrawTextW(item->hDC, label.c_str(), static_cast<int>(label.size()), &rectangle, DT_CENTER | DT_VCENTER | DT_SINGLELINE);
        SelectObject(item->hDC, oldFont);
        if (item->itemState & ODS_FOCUS) { InflateRect(&rectangle, -4, -4); DrawFocusRect(item->hDC, &rectangle); }
    }

    bool primaryAvailable() const {
        return !blocked_ && !pausedPid_ && processes_.empty() && (!receipt_ || !stillRunning(receipt_->pid));
    }

    const wchar_t* primaryLabel() const {
        if (busy_ && !polling_) {
            switch (state_) {
                case State::Downloading: return L"Завантаження…";
                case State::UpdatingLoader: return L"Оновлення Loader…";
                case State::Installing: return L"Встановлення…";
                case State::Starting: return L"Minecraft запускається…";
                case State::Waiting: return L"Очікуємо " DASH_PRODUCT L"…";
                default: return L"Перевірка…";
            }
        }
        if (state_ == State::Success) return DASH_PRODUCT L" запущено";
        if (state_ == State::Paused) return DASH_PRODUCT L" призупинено";
        if (!processes_.empty()) return L"Minecraft уже запущено";
        return removed_ ? L"Встановити " DASH_PRODUCT L" знову" : L"Запустити " DASH_PRODUCT;
    }

    void controls() {
        if (windowText(primary_) != primaryLabel()) SetWindowTextW(primary_, primaryLabel());
        bool idle = !busy_ || polling_;
        EnableWindow(primary_, idle && primaryAvailable());
        EnableWindow(settingsButton_, idle);
        EnableWindow(cleanupButton_, idle);
        ShowWindow(reportButton_, diagnostics_ && state_ == State::Error ? SW_SHOWNA : SW_HIDE);
        EnableWindow(reportButton_, idle);
        InvalidateRect(window_, nullptr, FALSE);
    }

    void start(Job job, std::optional<CleanupPlan> cleanup = std::nullopt, bool manualAccepted = false) {
        if (busy_) return;
        if (worker_.joinable()) worker_.join();
        busy_ = true;
        polling_ = job == Job::Poll;
        cancelled_.store(false);
        if (!polling_) {
            progress_ = {};
            state_ = job == Job::Download ? State::Downloading : State::RuntimeChecking;
            detail_ = L"Зачекайте, триває перевірка.";
            if (job == Job::Scan) state_ = State::Discovering;
            if (job == Job::Launch) {
                diagnostics_.reset();
                confirmedProcess_.reset();
                state_ = State::FabricChecking;
            }
            controls();
        }
        Settings settings = settings_;
        auto latest = polling_ ? std::nullopt : release_;
        auto cached = cachedJar_;
        worker_ = std::thread([this, job, settings, latest, cached, cleanup, manualAccepted]() {
            auto result = std::make_unique<WorkerResult>();
            result->job = job;
            result->settings = settings;
            if (job == Job::Launch) result->diagnostics.emplace();
            try {
                Core core(paths_, releaseTrustStore(), [this](const OperationProgress& progress) {
                    auto pointer = std::make_unique<OperationProgress>(progress);
                    if (PostMessageW(window_, WM_PROGRESS, 0, reinterpret_cast<LPARAM>(pointer.get()))) pointer.release();
                }, [this] { return cancelled_.load(); });
                // Check all managed instances, including ones no longer selected. No network
                // requests or automatic repairs may precede a queued removal at startup.
                result->actions = core.processRuntimeRequests();
                if (job == Job::Scan) {
                    result->settings = core.loadSettings();
                    result->profiles = findLaunchProfiles();
                    const auto& game = result->settings.instanceDir;
                    if (game.empty() || !winpath::is_directory(game) || !core.isUninstalled(game))
                        result->settings = selectLaunchProfile(result->settings, result->profiles);
                }
                result->inspectControl(core);
                result->processes = findRunningMinecraft();
                auto runJob = [&] {
                    if (job == Job::Poll) return;
                    bool exactProfile = true;
                    try { result->selected = configuredProfile(result->settings); }
                    catch (const CoreError&) {
                        exactProfile = false;
                        result->selected = inspectMinecraftInstance(result->settings.metadataRoot.empty() ? result->settings.instanceDir : result->settings.metadataRoot);
                        result->selected.directory = result->settings.instanceDir;
                        // No arbitrary fallback version when an exact selection disappeared.
                        result->selected.versionId.clear();
                    }
                    if (result->holdInstance() && job != Job::Cleanup && job != Job::CleanupPreview &&
                        job != Job::Scan && job != Job::Check) return;
                    auto provider = [&] {
                        // A paired signed build can precede its public rollout. A
                        // later public release always wins, even beside an old bundle.
                        std::optional<Release> online;
                        try { online = core.discoverLatest(); }
                        catch (const CoreError&) {
                            if (bundle_.empty() || cancelled_.load()) throw;
                        }
                        if (online && (bundle_.empty() || fabricVersionAtLeast(online->version, DASH_LOADER_VERSION)))
                            return *online;
                        auto release = core.readSignedBundle(bundle_, DASH_LOADER_VERSION,
                            job == Job::Launch || job == Job::Reinstall ||
                            (exactProfile && result->installed && result->installed->verified &&
                             (result->installed->version == "1.0.40" || result->installed->version == "1.0.41")));
                        result->offlineBundle = true;
                        return release;
                    };
                    if (job == Job::Scan || job == Job::Check) {
                        if (result->selected.recognized && !result->holdInstance()) {
                            try { result->installed = core.verifyInstalled(result->selected.directory); }
                            catch (const CoreError&) { result->installed = InstalledRuntime{}; }
                        }
                        try {
                            result->release = provider();
                        } catch (const std::exception& error) {
                            if (!bundle_.empty() || job == Job::Check || !result->installed || !result->installed->verified) throw;
                            result->updateWarning = fromUtf8(error.what());
                        }
                        if (result->release && !result->offlineBundle) {
                            auto next = core.fetchLoaderUpdate(*result->release, DASH_LOADER_VERSION);
                            if (next && !cancelled_.load()) {
                                result->restarted = applySelfUpdate(next->executable, next->sha256, paths_.dataRoot());
                                if (result->restarted) return;
                            }
                        }
                        if (result->holdInstance()) return;
                        if (exactProfile && result->release && result->installed && result->processes.empty()
                            && result->release->canRecover(*result->installed)) {
                            auto updated = recoverManagedRuntime(core, result->selected, *result->release, false);
                            if (updated) {
                                result->installed = *updated;
                                result->recovered = true;
                            }
                        }
                        // A missing or incompatible JVM must not prevent the Loader itself updating.
                        int minimum = result->selected.javaMajor > 0 ? result->selected.javaMajor : 8;
                        if (!result->settings.manualLaunch && !result->settings.javaPath.empty()
                            && canAutoLaunch(result->settings.launcherPath, result->selected))
                            result->runtimes = {inspectJavaRuntime(result->settings.javaPath, minimum, 0, [this] { return cancelled_.load(); })};
                        else result->runtimes = findJavaRuntimes(result->selected, minimum, 0, [this] { return cancelled_.load(); });
                    }
                    if ((job == Job::Scan || job == Job::Check) && result->release) {
                        int required = std::max(result->release->requirements.javaMin, result->selected.javaMajor);
                        int maximum = result->release->requirements.javaMax;
                        for (auto& java : result->runtimes)
                            java.compatible = java.x64 && java.major >= required && (maximum <= 0 || java.major <= maximum);
                    }
                    if (job == Job::Launch || job == Job::Reinstall) {
                        auto notify = [this](const OperationProgress& progress) {
                            auto pointer = std::make_unique<OperationProgress>(progress);
                            if (PostMessageW(window_, WM_PROGRESS, 0, reinterpret_cast<LPARAM>(pointer.get()))) pointer.release();
                        };
                        auto cancel = [this] { return cancelled_.load(); };
                        auto prepared = job == Job::Reinstall
                            ? reinstallDashClient(core, result->settings, notify, cancel, provider)
                            : prepareAndLaunch(core, result->settings, notify, cancel, provider,
                                std::chrono::minutes(3), {manualAccepted, &*result->diagnostics});
                        result->selected = prepared.instance;
                        result->installed = prepared.installed;
                        result->runtimes = {prepared.java};
                        if (job == Job::Launch) result->launched = std::move(prepared);
                        else result->removed = false;
                        try { core.saveSettings(result->settings); }
                        catch (const std::exception&) { result->updateWarning = L"Не вдалося зберегти вибір профілю."; }
                    } else if (job == Job::Download) {
                        if (!latest) throw CoreError("Перевірте наявність оновлень.");
                        result->cachedJar = core.fetchRuntime(*latest);
                    } else if (job == Job::Install) {
                        if (!latest) throw CoreError("Спочатку перевірте реліз.");
                        if (!result->processes.empty()) throw CoreError("Закрийте Minecraft перед встановленням.");
                        if (!result->selected.recognized || !result->selected.hasFabric)
                            throw CoreError("Виберіть Minecraft Fabric instance.");
                        if (result->selected.minecraftVersion != latest->requirements.minecraft)
                            throw CoreError("Версія Minecraft не відповідає вимогам Runtime.");
                        if (!fabricVersionAtLeast(result->selected.fabricVersion, latest->requirements.fabricLoader))
                            throw CoreError("Версія Fabric Loader не відповідає вимогам Runtime.");
                        auto java = findJavaRuntimes(result->selected, std::max(latest->requirements.javaMin, result->selected.javaMajor),
                            latest->requirements.javaMax, [this] { return cancelled_.load(); });
                        result->runtimes = java;
                        if (std::none_of(java.begin(), java.end(), [](const auto& value) { return value.compatible; }))
                            throw CoreError("Сумісний Java x64 runtime не знайдено. Перевірте Java у вашому лаунчері.");
                        result->cachedJar = cached.empty() ? core.fetchRuntime(*latest) : cached;
                        result->installed = core.installRuntime(*latest, result->cachedJar, result->selected.directory, !findRunningMinecraft().empty());
                    } else if (job == Job::Verify) {
                        if (!result->selected.recognized) throw CoreError("Виберіть Minecraft instance.");
                        result->installed = core.verifyInstalled(result->selected.directory);

                    } else if (job == Job::Rollback) {
                        if (!result->selected.recognized) throw CoreError("Виберіть Minecraft instance.");
                        result->installed = core.rollback(result->selected.directory, !findRunningMinecraft().empty());
                    } else if (job == Job::CleanupPreview) {
                        result->cleanup = core.previewCleanup();
                    } else if (job == Job::Cleanup) {
                        if (!cleanup) throw CoreError("План очищення відсутній.");
                        result->cleaned = core.clean(*cleanup);
                    }
                };
                runJob();
            } catch (const InstallationBusy& error) {
                if (job == Job::Poll || job == Job::Scan) result->contended = true;
                else result->error = fromUtf8(error.what());
            } catch (const std::exception& error) {
                result->error = fromUtf8(error.what());
            } catch (...) {
                result->error = L"Непередбачена помилка. Перевірте журнал " DASH_PRODUCT L".";
            }
            if (PostMessageW(window_, WM_RESULT, 0, reinterpret_cast<LPARAM>(result.get()))) result.release();
        });
    }

    void cleanupPreview(const CleanupPlan& plan) {
        if (!CleanupDialog::show(window_, plan)) return;
        std::wstring message = L"Файлів: " + std::to_wstring(plan.entries.size()) + L"\nРазом: "
            + std::to_wstring(plan.totalBytes) + L" байтів (" + formatBytes(plan.totalBytes) + L")";
        TASKDIALOG_BUTTON buttons[]{{IDYES, L"Очистити"}, {IDCANCEL, L"Скасувати"}};
        TASKDIALOGCONFIG config{};
        config.cbSize = sizeof(config);
        config.hwndParent = window_;
        config.dwFlags = TDF_ALLOW_DIALOG_CANCELLATION | TDF_SIZE_TO_CONTENT | TDF_POSITION_RELATIVE_TO_WINDOW;
        config.pszWindowTitle = L"Очистка " DASH_PRODUCT;
        config.pszMainInstruction = L"Очистити тимчасові файли " DASH_PRODUCT L"?";
        config.pszContent = message.c_str();
        config.cButtons = 2;
        config.pButtons = buttons;
        config.nDefaultButton = IDCANCEL;
        int chosen = IDCANCEL;
        if (SUCCEEDED(TaskDialogIndirect(&config, &chosen, nullptr, nullptr)) && chosen == IDYES) start(Job::Cleanup, plan);
    }

    static bool stillRunning(DWORD pid) {
        HANDLE process = OpenProcess(SYNCHRONIZE, FALSE, pid);
        if (!process) return false;
        bool alive = WaitForSingleObject(process, 0) == WAIT_TIMEOUT;
        CloseHandle(process);
        return alive;
    }

    bool applyControl(const WorkerResult& result) {
        const auto previouslyRemoved = removed_;
        const auto previouslyPaused = pausedPid_;
        const auto previousBlock = std::move(blocked_);
        blocked_.reset();
        if (result.removed) removed_ = *result.removed;
        if (result.currentAction) {
            const auto& action = *result.currentAction;
            if (action.action == RuntimeAction::Waiting || action.action == RuntimeAction::Rejected)
                blocked_ = action;
            if (action.pid) pausedPid_ = action.pid;
        }
        if (pausedPid_ && !stillRunning(pausedPid_)) pausedPid_ = 0;
        if (removed_) {
            receipt_.reset();
            installed_.reset();
            cachedJar_.clear();
        }
        return previouslyRemoved != removed_ || previouslyPaused != pausedPid_ ||
            previousBlock.has_value() != blocked_.has_value() ||
            (blocked_ && (previousBlock->action != blocked_->action || previousBlock->message != blocked_->message));
    }

    void completed(std::unique_ptr<WorkerResult> result) {
        if (worker_.joinable()) worker_.join();
        busy_ = polling_ = false;
        if (closing_ || result->restarted) { DestroyWindow(window_); return; }
        // Keep the authenticated session until we have a complete snapshot.
        // Preserve a consumed control message even if reading the journal raced.
        if (result->contended) {
            if (result->currentAction) {
                if (result->currentAction->action == RuntimeAction::Removed) result->removed = true;
                applyControl(*result);
                refreshState();
                controls();
            }
            rescan_ = result->job == Job::Scan;
            return;
        }
        const auto pending = deferredCommand_;
        deferredCommand_ = 0;
        const bool controlChanged = result->removed && applyControl(*result);
        const bool confirmedExit = confirmedProcess_ && WaitForSingleObject(confirmedProcess_.get(), 0) == WAIT_OBJECT_0;
        if (confirmedExit) {
            DWORD code = 0;
            if (diagnostics_ && GetExitCodeProcess(confirmedProcess_.get(), &code)) diagnostics_->gameExit = code;
            confirmedProcess_.reset();
            receipt_.reset();
        }
        const bool processChanged = confirmedExit || processes_.empty() != result->processes.empty()
            || (receipt_ && !stillRunning(receipt_->pid));
        if (result->removed) processes_ = result->processes;
        if (result->job == Job::Scan) {
            settings_ = result->settings;
            profiles_ = std::move(result->profiles);
            selected_ = result->selected;
        }
        if (result->diagnostics && (result->launched || !result->error.empty())) diagnostics_ = std::move(result->diagnostics);
        if (result->otherNotice != lastOtherNotice_) {
            lastOtherNotice_ = result->otherNotice;
            if (!lastOtherNotice_.empty())
                MessageBoxW(window_, lastOtherNotice_.c_str(), DASH_PRODUCT L" · Інший профіль", MB_OK | MB_ICONINFORMATION);
        }
        if (result->job == Job::Poll) {
            if (!result->error.empty()) {
                state_ = State::Error;
                detail_ = result->error.substr(0, 400);
                controls();
            } else if (controlChanged || processChanged) {
                refreshState();
                controls();
            }
            if (processChanged && processes_.empty() && !pending && !removed_ && !blocked_ && !pausedPid_
                && result->error.empty() && release_ && installed_ && release_->canRecover(*installed_)) {
                start(Job::Check);
                return;
            }
            // A click on Launch while polling must never turn into consent to reinstall.
            if (pending && (LOWORD(pending) != ID_PRIMARY || (!controlChanged && result->error.empty())))
                SendMessageW(window_, WM_COMMAND, pending, 0);
            return;
        }
        if (!result->error.empty()) {
            if (result->installed) installed_ = result->installed;
            state_ = State::Error;
            detail_ = result->error;
            if (detail_.size() > 400) detail_.resize(400);
            controls();
            return;
        }
        settings_ = result->settings;
        selected_ = result->selected;
        if (result->job == Job::Scan || result->job == Job::Check || !result->runtimes.empty()) runtimes_ = result->runtimes;
        if (result->release) { release_ = result->release; cachedJar_.clear(); }
        if (!result->cachedJar.empty()) cachedJar_ = result->cachedJar;
        if (result->installed) installed_ = result->installed;
        refreshState();
        if (result->job == Job::Download) detail_ = L"Runtime перевірено. Натисніть «Встановити " DASH_PRODUCT L"».";
        if (result->job == Job::Check && result->release && !result->holdInstance())
            detail_ = L"Доступна версія " + fromUtf8(release_->runtimeVersion()) + L". Маніфест релізу перевірено.";
        if (result->offlineBundle && result->release && state_ == State::Found && processes_.empty())
            detail_ = L"Використано перевірений локальний комплект " + fromUtf8(release_->runtimeVersion()) + L".";
        if (result->recovered) detail_ = DASH_PRODUCT L" 1.0.39 відновлено автоматично. Можна запускати гру.";
        if (result->job == Job::Reinstall && result->installed && result->installed->verified)
            detail_ = DASH_PRODUCT L" встановлено повторно. Перевірку JAR пройдено. Тепер можна запустити гру.";
        if (!result->updateWarning.empty() && !result->launched) {
            if (result->job == Job::Reinstall) detail_ += L"\n" + result->updateWarning;
            else detail_ = L"Локальний Runtime перевірено. Перевірка нової версії зараз недоступна.";
        }
        if (result->job == Job::Cleanup) {
            cachedJar_.clear();
            auto text = L"Видалено " + std::to_wstring(result->cleaned->deletedFiles) + L" файл(ів), " + formatBytes(result->cleaned->deletedBytes) + L".";
            if (!result->cleaned->skipped.empty()) text += L"\nПропущено: " + std::to_wstring(result->cleaned->skipped.size()) + L". Причини наведені в журналі.";
            MessageBoxW(window_, text.c_str(), L"Очищення завершено", MB_OK | MB_ICONINFORMATION);
        }
        controls();
        if (result->launched) {
            receipt_ = result->launched->receipt;
            confirmedProcess_.reset(OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE, receipt_->pid));
            state_ = State::Success;
            detail_ = L"Minecraft " + fromUtf8(receipt_->minecraftVersion) + L" · Fabric " + fromUtf8(receipt_->fabricLoader)
                + L" · Dash " + fromUtf8(receipt_->runtimeVersion) + L" · PID " + std::to_wstring(receipt_->pid);
            if (!result->updateWarning.empty()) detail_ += L"\n" + result->updateWarning;
            controls();
        }
        if (result->cleanup) cleanupPreview(*result->cleanup);
    }

    void refreshState() {
        if (blocked_) {
            state_ = blocked_->action == RuntimeAction::Waiting ? State::Removing : State::Rejected;
            detail_ = fromUtf8(blocked_->message);
            return;
        }
        if (removed_) {
            state_ = State::Removed;
            if (pausedPid_) {
                detail_ = L"JAR видалено з mods. Dash призупинено до виходу з гри. Не видаляйте спільну папку config, її використовують інші моди.";
            } else if (!processes_.empty()) {
                detail_ = L"JAR видалено з mods. Залиште папку config для інших модів. Повторне встановлення доступне після закриття гри.";
            } else {
                detail_ = L"JAR вилучено з вибраного профілю. Інші моди та налаштування збережено.";
            }
            return;
        }
        if (pausedPid_) {
            state_ = State::Paused;
            detail_ = L"Функції вимкнено до перезапуску Minecraft. Мод залишається встановленим.";
            return;
        }
        if (receipt_) {
            if (stillRunning(receipt_->pid)) { state_ = State::Success; return; }
            receipt_.reset();
        }
        if (!processes_.empty()) {
            state_ = State::Found;
            detail_ = L"Minecraft уже працює. Для підготовки " DASH_PRODUCT L" закрийте гру та запустіть вибраний Fabric-профіль цією кнопкою.";
        } else if (!selected_.recognized) {
            const bool ambiguous = std::any_of(profiles_.begin(), profiles_.end(),
                [](const auto& p) { return supportsCurrentRuntime(p.instance); });
            state_ = ambiguous ? State::Found : State::Missing;
            detail_ = ambiguous ? L"Знайдено кілька сумісних профілів. Виберіть один під час запуску."
                : L"Натисніть «Запустити " DASH_PRODUCT L"», щоб вибрати профіль і папку гри.";
        } else if (!selected_.hasFabric || selected_.versionId.empty()) {
            state_ = State::Found;
            detail_ = L"Виберіть точний профіль Fabric для Minecraft 1.21.11 під час запуску.";
        } else if (!supportsCurrentRuntime(selected_)) {
            state_ = State::Found;
            detail_ = L"Для " DASH_PRODUCT L" потрібні Minecraft 1.21.11, Fabric 0.19.5 або новіший і Java 21–25 x64.";
        } else {
            state_ = State::Found;
            detail_ = (settings_.manualLaunch ? L"Ручний запуск" : settings_.launcherPath.filename().wstring())
                + L" · " + fromUtf8(selected_.versionId) + L" · Fabric " + fromUtf8(selected_.fabricVersion);
        }
    }

    void openSettings() {
        if (busy_) return;
        auto updated = settings_;
        if (!SettingsDialog::show(window_, updated, profiles_)) return;
        try {
            const auto exact = configuredProfile(updated);
            Core(paths_, releaseTrustStore()).saveSettings(updated);
            if (settings_.instanceDir != updated.instanceDir) {
                removed_ = false;
                pausedPid_ = 0;
                blocked_.reset();
            }
            settings_ = updated;
            selected_ = exact;
            diagnostics_.reset();
            confirmedProcess_.reset();
            receipt_.reset();
            installed_.reset();
            release_.reset();
            cachedJar_.clear();
            start(Job::Check);
        } catch (const std::exception& error) {
            state_ = State::Error;
            detail_ = fromUtf8(error.what());
            controls();
        }
    }

    void launchSelected() {
        const bool fallback = !settings_.manualLaunch && !canAutoLaunch(settings_.launcherPath, selected_);
        if (fallback || (LoaderEdition == Edition::Visuals && settings_.manualLaunch)) {
            auto prompt = L"Автозапуск цього профілю недоступний. Підготувати " DASH_PRODUCT L" і відкрити "
                + settings_.launcherPath.filename().wstring() + L"?\n\nЗапустіть профіль вручну у вказаній папці. "
                L"Loader чекатиме підтвердження від мода.\n\n" + fromUtf8(selected_.versionId)
                + L"\n" + selected_.directory.wstring();
            if (LoaderEdition == Edition::Visuals) {
                if (settings_.manualLaunch) prompt = L"Підготувати DashVisuals для ручного запуску?\n" + selected_.directory.wstring();
                prompt += L"\n\nДля окремого профілю DashVisuals використайте аргумент JVM:\n-Dfabric.modsFolder=.dash-visuals/mods\nНе додавайте його до загальних параметрів Java.";
            }
            if (MessageBoxW(window_, prompt.c_str(), L"Ручний запуск Fabric", MB_YESNO | MB_DEFBUTTON2 | MB_ICONINFORMATION) != IDYES) {
                refreshState();
                controls();
                return;
            }
        }
        start(Job::Launch, std::nullopt, fallback);
    }

    void primary() {
        if (busy_ || !primaryAvailable()) return;
        receipt_.reset();
        std::error_code ec;
        if (!supportsCurrentRuntime(selected_)
            || (!removed_ && !settings_.manualLaunch && (settings_.launcherPath.empty()
                || !winpath::is_regular_file(settings_.launcherPath, ec) || isKnownLauncherInstaller(settings_.launcherPath)))) {
            auto pick = ProfilePicker::show(window_, profiles_);
            if (!pick) return;
            auto updated = settings_;
            updated.instanceDir = pick->instance.directory;
            updated.metadataRoot = pick->instance.launcherGameRoot.empty() ? updated.instanceDir : pick->instance.launcherGameRoot;
            updated.versionId = pick->instance.versionId;
            updated.launcherPath = pick->launcherPath;
            updated.manualLaunch = pick->launcherPath.empty();
            updated.profilePinned = true;
            const bool changed = settings_.instanceDir != updated.instanceDir;
            selected_ = configuredProfile(updated);
            settings_ = std::move(updated);
            installed_.reset();
            cachedJar_.clear();
            diagnostics_.reset();
            if (changed) {
                // A launch request never implies consent to undo removal on another instance.
                removed_ = Core(paths_, releaseTrustStore()).isUninstalled(selected_.directory);
                if (removed_) { refreshState(); controls(); return; }
            }
        }
        if (removed_) start(Job::Reinstall);
        else launchSelected();
    }

    void exportReport() {
        if (!diagnostics_ || busy_) return;
        const auto report = diagnostics_->report(DASH_LOADER_VERSION);
        auto preview = fromUtf8(report) + L"\nЗберегти цей звіт локально? Дані автоматично не надсилаються.";
        if (MessageBoxW(window_, preview.c_str(), L"Діагностика запуску", MB_YESNO | MB_ICONINFORMATION) != IDYES) return;
        wchar_t file[32768] = DASH_PRODUCT L"-Launch.txt";
        OPENFILENAMEW dialog{};
        dialog.lStructSize = sizeof(dialog);
        dialog.hwndOwner = window_;
        dialog.lpstrFilter = L"Текстовий файл (*.txt)\0*.txt\0";
        dialog.lpstrFile = file;
        dialog.nMaxFile = 32768;
        dialog.lpstrDefExt = L"txt";
        dialog.Flags = OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR | OFN_DONTADDTORECENT;
        if (!GetSaveFileNameW(&dialog)) return;
        HANDLE output = CreateFileW(file, GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (output == INVALID_HANDLE_VALUE) {
            MessageBoxW(window_, L"Виберіть нове ім’я файлу та папку з доступом для запису.", DASH_PRODUCT, MB_OK | MB_ICONWARNING);
            return;
        }
        DWORD count = 0;
        const bool saved = WriteFile(output, report.data(), static_cast<DWORD>(report.size()), &count, nullptr) && count == report.size();
        CloseHandle(output);
        MessageBoxW(window_, saved ? L"Звіт збережено." : L"Не вдалося записати звіт повністю.", DASH_PRODUCT,
            MB_OK | (saved ? MB_ICONINFORMATION : MB_ICONWARNING));
    }

    LRESULT dispatch(UINT message, WPARAM wparam, LPARAM lparam) {
        switch (message) {
        case WM_CREATE: createControls(); return 0;
        case WM_PAINT: paint(); return 0;
        case WM_ERASEBKGND: return 1;
        case WM_DRAWITEM: drawButton(reinterpret_cast<DRAWITEMSTRUCT*>(lparam)); return TRUE;
        case WM_NCHITTEST: {
            POINT point{GET_X_LPARAM(lparam), GET_Y_LPARAM(lparam)};
            ScreenToClient(window_, &point);
            if (point.y < pixels(66) && point.x < pixels(width() - 228)) return HTCAPTION;
            return HTCLIENT;
        }
        case WM_SIZE:
            if (target_) target_->Resize(D2D1::SizeU(LOWORD(lparam), HIWORD(lparam)));
            layout();
            InvalidateRect(window_, nullptr, FALSE);
            return 0;
        case WM_DPICHANGED: {
            auto placement = placeWindow(820, 588, HIWORD(wparam), window_, reinterpret_cast<RECT*>(lparam));
            dpi_ = placement.dpi;
            HFONT replacement = CreateFontW(-pixels(14), 0, 0, 0, FW_MEDIUM, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
            if (replacement) {
                const auto old = buttonFont_;
                buttonFont_ = replacement;
                for (int i = 0; i < buttonCount; ++i)
                    SendDlgItemMessageW(window_, ID_PRIMARY + i, WM_SETFONT, reinterpret_cast<WPARAM>(buttonFont_), TRUE);
                if (old) DeleteObject(old);
            }
            if (target_) target_->SetDpi(dpi_, dpi_);
            const auto& bounds = placement.bounds;
            SetWindowPos(window_, nullptr, bounds.left, bounds.top, bounds.right - bounds.left,
                bounds.bottom - bounds.top, SWP_NOZORDER | SWP_NOACTIVATE);
            layout();
            return 0;
        }
        case WM_TIMER:
            if (wparam != 1) return 0;
            updateHover();
            animation_ += .018f;
            if (animation_ > 1) animation_ = 0;
            if (busy_ && !polling_) InvalidateRect(window_, nullptr, FALSE);
            else if (!busy_ && IsWindowEnabled(window_) && ++idleTicks_ >= 45) {
                idleTicks_ = 0;
                const auto next = rescan_ ? Job::Scan : Job::Poll;
                rescan_ = false;
                start(next);
            }
            return 0;
        case WM_COMMAND:
            if (HIWORD(wparam) != BN_CLICKED) return 0;
            if (lparam && (GetDlgItem(window_, LOWORD(wparam)) != reinterpret_cast<HWND>(lparam)
                || !IsWindowEnabled(reinterpret_cast<HWND>(lparam)))) return 0;
            if ((polling_ || deferredCommand_) && LOWORD(wparam) != ID_MINIMIZE && LOWORD(wparam) != ID_CLOSE) {
                if (!deferredCommand_) deferredCommand_ = wparam;
                return 0;
            }
            switch (LOWORD(wparam)) {
            case ID_PRIMARY: primary(); break;
            case ID_SETTINGS: openSettings(); break;
            case ID_REPORT: exportReport(); break;
            case ID_CLEANUP: start(Job::CleanupPreview); break;
            case ID_MINIMIZE: ShowWindow(window_, SW_MINIMIZE); break;
            case ID_CLOSE: SendMessageW(window_, WM_CLOSE, 0, 0); break;
            case ID_VERIFY: start(Job::Check); break;
            case ID_ROLLBACK:
                if (MessageBoxW(window_, L"Повернути попередню перевірену версію " DASH_PRODUCT L"?", L"Відкат Runtime", MB_OKCANCEL | MB_ICONQUESTION) == IDOK)
                    start(Job::Rollback);
                break;
            case ID_LOGS: showFolder(paths_.logs); break;
            }
            return 0;
        case WM_PROGRESS: {
            std::unique_ptr<OperationProgress> update(reinterpret_cast<OperationProgress*>(lparam));
            const auto previous = state_;
            progress_ = *update;
            if (update->stage == "fabric") state_ = State::FabricChecking;
            else if (update->stage == "fabric-found") state_ = State::FabricFound;
            else if (update->stage == "java") state_ = State::JavaChecking;
            else if (update->stage == "loader" || (update->stage == "downloading" && update->message == (LoaderEdition == Edition::Visuals ? "DashVisualsLoader.exe" : "DashClientLoader.exe")))
                state_ = State::UpdatingLoader;
            else if (update->stage == "downloading") state_ = State::Downloading;
            else if (update->stage == "installing") state_ = State::Installing;
            else if (update->stage == "launching") state_ = State::Starting;
            else if (update->stage == "waiting" || update->stage == "manual") state_ = State::Waiting;
            else if (update->stage != "running") state_ = State::RuntimeChecking;
            if (update->stage == "downloading" && update->total) {
                detail_ = fromUtf8(update->message) + L"\n" + formatBytes(update->completed) + L" / "
                    + formatBytes(update->total) + L"   ·   " + std::to_wstring(update->completed * 100 / update->total) + L"%";
            } else if (update->stage == "checking" && update->message.starts_with("Checking"))
                detail_ = L"Перевіряємо підписаний реліз " DASH_PRODUCT L".";
            else if (update->stage == "checking" && update->message.starts_with("GitHub API"))
                detail_ = L"Перевіряємо резервне посилання на останній реліз.";
            else if (update->stage == "verifying") detail_ = L"Перевіряємо підпис і SHA-256 клієнта.";
            else if (update->stage == "installing" && update->message.starts_with("Installing "))
                detail_ = L"Встановлюємо " + fromUtf8(update->message.substr(11));
            else detail_ = fromUtf8(update->message);
            // The animation timer repaints progress updates at 30 Hz. Re-evaluate
            // control availability and labels only as the stage changes.
            if (state_ != previous) controls();
            return 0;
        }
        case WM_RESULT: completed(std::unique_ptr<WorkerResult>(reinterpret_cast<WorkerResult*>(lparam))); return 0;
        case WM_CLOSE:
            if (busy_) {
                closing_ = true;
                cancelled_.store(true);
                detail_ = L"Завершуємо поточну операцію…";
                controls();
            } else DestroyWindow(window_);
            return 0;
        case WM_DESTROY:
            KillTimer(window_, 1);
            PostQuitMessage(0);
            return 0;
        }
        return DefWindowProcW(window_, message, wparam, lparam);
    }
    int idleTicks_ = 0;
    std::optional<RuntimeReceipt> receipt_;
};
} // namespace

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show) {
    initializeDpi();
    INITCOMMONCONTROLSEX common{sizeof(common), ICC_STANDARD_CLASSES | ICC_LISTVIEW_CLASSES};
    InitCommonControlsEx(&common);
    HRESULT initialized = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    int result = 1;
    try {
        auto dataRoot = dash::localDataRoot();
        int count = 0;
        LPWSTR* args = CommandLineToArgvW(GetCommandLineW(), &count);
        if (args) {
            for (int i = 1; i < count; ++i) {
                if (std::wstring_view(args[i]) == L"--data-dir" && i + 1 < count) {
                    fs::path path(args[++i]);
                    if (!path.is_absolute() || path == path.root_path()) {
                        LocalFree(args);
                        throw std::runtime_error("The data directory must be an absolute, dedicated DashClient folder.");
                    }
                    dataRoot = path.lexically_normal();
                }
            }
            LocalFree(args);
        }
        Application application(instance, dataRoot);
        result = application.run(show);
    } catch (const std::exception& error) {
        auto message = dash::fromUtf8(error.what());
        MessageBoxW(nullptr, message.c_str(), DASH_PRODUCT L" Loader", MB_OK | MB_ICONERROR);
    }
    if (SUCCEEDED(initialized)) CoUninitialize();
    return result;
}
