#include "dash/RuntimeSession.h"
#include "dash/WindowsPath.h"
#include <windows.h>
#include <aclapi.h>
#include <nlohmann/json.hpp>
#include <array>
#include <fstream>
#include <iostream>
#include <thread>

namespace {
namespace fs = std::filesystem;
using Json = nlohmann::json;
void require(bool condition, const char* message) { if (!condition) throw std::runtime_error(message); }
template<class F> void rejects(F&& operation, const char* message) {
    bool failed = false;
    try { operation(); } catch (const std::exception&) { failed = true; }
    require(failed, message);
}
std::wstring quote(const std::wstring& value) {
    std::wstring out = L"\"";
    unsigned slashes = 0;
    for (wchar_t c : value) {
        if (c == L'\\') { ++slashes; continue; }
        out.append(c == L'\"' ? slashes * 2 + 1 : slashes, L'\\');
        slashes = 0;
        out += c;
    }
    out.append(slashes * 2, L'\\');
    return out + L"\"";
}
struct Child {
    HANDLE process = nullptr;
    Child(const fs::path& executable, const fs::path& source, const fs::path& intent, const std::wstring& mode) {
        // Production obtains the instance path from Fabric, not from java.exe's
        // ANSI argv. Transport the test locator losslessly across any host ACP.
        constexpr auto digits = L"0123456789abcdef";
        std::wstring locator;
        for (const auto byte : intent.u8string()) {
            locator.push_back(digits[byte >> 4]);
            locator.push_back(digits[byte & 15]);
        }
        std::wstring command = quote(executable.native()) + L" " + quote(source.native()) + L" " + locator + L" " + quote(mode);
        STARTUPINFOW start{}; start.cb = sizeof(start);
        PROCESS_INFORMATION info{};
        require(CreateProcessW(executable.c_str(), command.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &start, &info), "cannot launch actual Java receipt fixture");
        CloseHandle(info.hThread);
        process = info.hProcess;
    }
    ~Child() {
        if (process) {
            if (WaitForSingleObject(process, 5000) == WAIT_TIMEOUT) { TerminateProcess(process, 99); WaitForSingleObject(process, 2000); }
            CloseHandle(process);
        }
    }
    void succeeded() {
        require(WaitForSingleObject(process, 5000) == WAIT_OBJECT_0, "Java fixture did not finish");
        DWORD code = 1;
        require(GetExitCodeProcess(process, &code) && code == 0, "Java receipt fixture failed");
    }
};
void write(const fs::path& path, const std::string& data) {
    std::ofstream output(path, std::ios::binary | std::ios::trunc);
    output << data;
    require(output.good(), "cannot write runtime-session fixture");
}
const char* JavaFixture = R"JAVA(
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
class RuntimeReceiptFixture {
  static String field(String json,String key) {
    var matcher=Pattern.compile("\""+key+"\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
    if(!matcher.find()) throw new IllegalArgumentException(key);
    return matcher.group(1).replace("\\\\","\\").replace("\\\"","\"");
  }
  static String q(String s) { return "\""+s.replace("\\","\\\\").replace("\"","\\\"")+"\""; }
  static String response(String intent,String challenge,String mode) throws Exception {
    long pid=ProcessHandle.current().pid()+(mode.equals("wrongpid")?1:0);
    String dir=field(intent,"gameDirectory")+(mode.equals("wrongdir")?"\\wrong-directory":"");
    String fabric=mode.equals("wrongfabric")?"0.1.0":mode.equals("otherprofile")?"0.20.1":"0.19.5";
    String runtime=mode.equals("wrongversion")?"1.0.0":"1.0.34";
    String game=mode.equals("wrongmc")?"1.20.1":"1.21.11";
    String hash=(mode.equals("wronghash")?"b":"a").repeat(64);
    int java=mode.equals("wrongjava")?8:Runtime.version().feature();
    boolean initialized=!mode.equals("uninitialized");
    String payload="{\"schema\":1,\"sessionId\":"+q(field(intent,"sessionId"))+",\"pid\":"+pid+",\"gameDirectory\":"+q(dir)
      +",\"minecraftVersion\":"+q(game)+",\"fabricLoader\":"+q(fabric)+",\"runtimeVersion\":"+q(runtime)+",\"runtimeSha256\":"+q(hash)
      +",\"javaMajor\":"+java+",\"javaArchitecture\":"+q(mode.equals("wrongarch")?"x86":"x64")+",\"initialized\":"+initialized+"}";
    String encoded=Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    var mac=Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(HexFormat.of().parseHex(field(intent,"secret")),"HmacSHA256"));
    String digest=HexFormat.of().formatHex(mac.doFinal(("DashRuntime-v1\n"+challenge+"\n"+encoded).getBytes(StandardCharsets.US_ASCII)));
    if(mode.equals("wrongmac")) digest="0".repeat(64);
    return "{\"payload\":"+q(encoded)+",\"mac\":"+q(digest)+"}\n";
  }
  static RandomAccessFile connect(String name) throws Exception {
    for(int i=0;i<100;i++) { try { return new RandomAccessFile(name,"rw"); } catch(FileNotFoundException ex) { Thread.sleep(30); } }
    throw new IOException("pipe unavailable");
  }
  public static void main(String[] args) throws Exception {
    Path locator=Path.of(new String(HexFormat.of().parseHex(args[0]),StandardCharsets.UTF_8));
    if(args[1].equals("predates")) for(int i=0;i<100&&!Files.exists(locator);i++) Thread.sleep(30);
    String intent=Files.readString(locator,StandardCharsets.UTF_8);
    String mode=args[1], previous=null;
    int attempts=mode.equals("valid")?1:mode.equals("replay")?3:2;
    for(int n=0;n<attempts;n++) {
      try(var file=connect(field(intent,"pipeName"))) {
        String challenge=field(file.readLine(),"challenge");
        String message;
        if(mode.equals("replay")&&n==1) message=previous;
        else message=n==0&&mode.equals("oversized")?"x".repeat(8193)+"\n":response(intent,challenge,n==attempts-1?"valid":mode.equals("replay")?"wrongpid":mode);
        if(mode.equals("replay")&&n==0) previous=message;
        file.write(message.getBytes(StandardCharsets.UTF_8));
        Thread.sleep(n==attempts-1?300:100);
      }
      Thread.sleep(60);
    }
  }
}
)JAVA";

fs::path javaExecutable(int argc, wchar_t** argv) {
    if (argc == 3 && std::wstring(argv[1]) == L"--java") return argv[2];
    for (auto key : {L"JAVA_HOME_21_X64", L"JAVA_HOME_25_X64", L"JAVA_HOME"}) {
        std::array<wchar_t, 32768> value{};
        DWORD length = GetEnvironmentVariableW(key, value.data(), static_cast<DWORD>(value.size()));
        if (length && length < value.size() && fs::is_regular_file(fs::path(value.data()) / "bin" / "java.exe")) return fs::path(value.data()) / "bin" / "java.exe";
    }
    for (auto candidate : {L"C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.4.101-hotspot\\bin\\java.exe",
        L"C:\\Program Files\\Eclipse Adoptium\\jdk-21.0.12.101-hotspot\\bin\\java.exe"}) if (fs::is_regular_file(candidate)) return candidate;
    throw std::runtime_error("Actual Java17+ x64 is required for runtime-session integration tests; use --java path.");
}
void permissions(const fs::path& intent) {
    PSID owner = nullptr;
    PACL dacl = nullptr;
    PSECURITY_DESCRIPTOR descriptor = nullptr;
    auto path = dash::winpath::io(intent).native();
    require(GetNamedSecurityInfoW(path.data(), SE_FILE_OBJECT, OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
        &owner, nullptr, &dacl, nullptr, &descriptor) == ERROR_SUCCESS, "cannot inspect launch-intent ACL");
    struct Release { PSECURITY_DESCRIPTOR value; ~Release() { LocalFree(value); } } release{descriptor};
    require(dacl && dacl->AceCount == 2, "launch intent has unexpected ACL principals");
    SECURITY_DESCRIPTOR_CONTROL control{}; DWORD revision = 0;
    require(GetSecurityDescriptorControl(descriptor, &control, &revision) && (control & SE_DACL_PROTECTED), "launch intent inherits broad permissions");
    std::array<unsigned char, SECURITY_MAX_SID_SIZE> system{}; DWORD bytes = static_cast<DWORD>(system.size());
    require(CreateWellKnownSid(WinLocalSystemSid, nullptr, system.data(), &bytes), "cannot inspect SYSTEM identity");
    bool foundOwner = false, foundSystem = false;
    for (DWORD i = 0; i < dacl->AceCount; ++i) {
        void* raw = nullptr; require(GetAce(dacl, i, &raw), "cannot inspect intent ACE");
        auto ace = static_cast<ACCESS_ALLOWED_ACE*>(raw);
        require(ace->Header.AceType == ACCESS_ALLOWED_ACE_TYPE && !(ace->Header.AceFlags & INHERITED_ACE), "launch intent has an inherited/unsupported ACE");
        auto sid = reinterpret_cast<PSID>(&ace->SidStart);
        if (EqualSid(sid, owner)) foundOwner = true;
        else if (EqualSid(sid, system.data())) foundSystem = true;
        else throw std::runtime_error("launch intent grants another user access");
    }
    require(foundOwner && foundSystem, "launch intent ACL omits owner or SYSTEM");
}
dash::RuntimeExpectation expectation(const fs::path& instance) {
    return {instance, "1.21.11", "0.19.5", "1.0.34", std::string(64, 'a'), 17, 25, "0.19.5"};
}

int run(int argc, wchar_t** argv) {
    auto java = javaExecutable(argc, argv);
    auto fixture = fs::temp_directory_path() / (L"dash-session-tests-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64()));
    fs::create_directories(fixture);
    auto source = fixture / L"RuntimeReceiptFixture.java";
    write(source, JavaFixture);
    for (const auto& mode : {L"valid", L"visuals", L"wrongmac", L"wrongdir", L"wrongpid", L"wrongversion", L"wrongmc", L"wrongfabric", L"otherprofile", L"wronghash", L"wrongjava", L"wrongarch", L"uninitialized", L"oversized", L"replay"}) {
        auto instance = fixture / mode;
        if (std::wstring(mode) == L"valid") {
            while (instance.native().size() < 340) instance /= L"Тестова тека з пробілами 漢字";
        }
        dash::winpath::create_directories(instance / L"wrong-directory");
        auto expected = expectation(instance);
        const bool visuals = std::wstring(mode) == L"visuals";
        if (visuals) {
            dash::winpath::create_directories(instance / L".dash-visuals");
            expected.edition = dash::Edition::Visuals;
        }
        dash::RuntimeSession session(expected);
        if (visuals) {
            dash::RuntimeSession client(expectation(instance));
            require(session.intentPath().parent_path().parent_path().filename() == L".dash-visuals" &&
                    client.intentPath() != session.intentPath(), "separate launch tickets required");
        }
        require(session.intentPath() == dash::winpath::normal(session.intentPath()), "extended path passed to Java");
        permissions(session.intentPath());
        rejects([&] { dash::RuntimeSession duplicate(expected); }, "parallel active intent was replaced");
        unsigned rejected = 0;
        bool replayAuthenticatedFailure = false;
        Child child(java, source, session.intentPath(), visuals ? L"valid" : mode);
        auto receipt = session.wait(std::chrono::seconds(20), [&] {
            if (WaitForSingleObject(child.process, 0) == WAIT_OBJECT_0) {
                DWORD code = 1;
                GetExitCodeProcess(child.process, &code);
                throw std::runtime_error("Java fixture exited before handshake, code " + std::to_string(code));
            }
            return false;
        }, [&](const dash::OperationProgress& update) {
            if (update.stage == "runtime-rejected") {
                ++rejected;
                if (update.message.find("authentication failed") != std::string::npos) replayAuthenticatedFailure = true;
            }
        });
        require(receipt.initialized && receipt.runtimeVersion == "1.0.34" && receipt.pid, "valid actual-Java receipt was not accepted");
        require(receipt.gameDirectory == dash::winpath::canonical(instance), "Java receipt did not preserve the instance directory");
        require((visuals || std::wstring(mode) == L"valid") ? rejected == 0 : rejected >= 1, "invalid receipt was accepted without rejection");
        if (std::wstring(mode) == L"replay") require(rejected == 2 && replayAuthenticatedFailure, "old challenge response was accepted for a new connection");
        rejects([&] { session.wait(std::chrono::milliseconds(10)); }, "one-use launch session was reusable");
        require(!dash::winpath::exists(session.intentPath()), "successful session retained its secret intent");
        child.succeeded();
        std::wcout << L"PASS authenticated actual-Java runtime mode " << mode << L"\n";
    }
    {
        auto instance = fixture / L"preexisting-jvm";
        fs::create_directories(instance);
        Child child(java, source, instance / L".dash-loader" / L"launch-session.json", L"predates");
        std::this_thread::sleep_for(std::chrono::milliseconds(80));
        dash::RuntimeSession session(expectation(instance));
        bool predates = false;
        rejects([&] {
            session.wait(std::chrono::seconds(4), {}, [&](const dash::OperationProgress& update) {
                if (update.stage == "runtime-rejected" && update.message.find("predates this launch") != std::string::npos) predates = true;
            });
        }, "preexisting Java process was accepted for a new launch session");
        require(predates, "preexisting Java process identity was not checked");
        child.succeeded();
        std::cout << "PASS preexisting actual-Java process rejected by creation time\n";
    }
    auto timeoutInstance = fixture / L"timeout";
    fs::create_directories(timeoutInstance);
    fs::path intent;
    {
        dash::RuntimeSession session(expectation(timeoutInstance));
        intent = session.intentPath();
        auto start = std::chrono::steady_clock::now();
        rejects([&] { session.wait(std::chrono::milliseconds(120)); }, "runtime timeout was ignored");
        require(std::chrono::steady_clock::now() - start < std::chrono::seconds(2), "runtime timeout blocked indefinitely");
    }
    require(!fs::exists(intent), "failed session retained secret intent after destruction");
    {
        dash::RuntimeSession session(expectation(timeoutInstance));
        auto start = std::chrono::steady_clock::now();
        rejects([&] { session.wait(std::chrono::seconds(5), [&] { return std::chrono::steady_clock::now() - start > std::chrono::milliseconds(80); }); }, "runtime cancellation was ignored");
        require(std::chrono::steady_clock::now() - start < std::chrono::seconds(2), "runtime cancellation blocked indefinitely");
    }
    std::cout << "PASS session ACL, active-session exclusion, initialized state, HMAC, fresh challenges/replay, identity/versions/PID, timeout, cancellation, one-use receipt, secret cleanup\n";
    std::wcout << L"Fixture directory: " << fixture.native() << L"\n";
    return 0;
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 5 && std::wstring(argv[1]) == L"--listen") {
            dash::RuntimeExpectation expected{fs::path(argv[2]), "1.21.11", "0.19.5", fs::path(argv[3]).string(), fs::path(argv[4]).string(), 21, 25};
            dash::RuntimeSession session(std::move(expected));
            std::wcout << L"LISTEN intent " << session.intentPath().native() << std::endl;
            auto receipt = session.wait(std::chrono::seconds(180), {}, [](const dash::OperationProgress& update) { std::cout << update.stage << " " << update.message << std::endl; });
            std::cout << Json{{"verified", true}, {"pid", receipt.pid}, {"runtimeVersion", receipt.runtimeVersion}, {"runtimeSha256", receipt.runtimeSha256}}.dump() << "\n";
            return 0;
        }
        return run(argc, argv);
    } catch (const std::exception& error) { std::cerr << "FAIL " << error.what() << "\n"; return 1; }
}
