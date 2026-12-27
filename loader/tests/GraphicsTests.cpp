#include <windows.h>
#include <dash/Core.h>
#include <dash/ReleaseTrust.h>
#include <dash/WindowsPath.h>
#include <GraphicsIndex.h>
#include <nlohmann/json.hpp>
#include <miniz.h>
#include <fstream>
#include <iostream>

namespace fs = std::filesystem;
namespace wp = dash::winpath;
using Json = nlohmann::json;
using dash::Core;

namespace {
void check(bool condition, const char* why) {
    if (!condition) throw std::runtime_error(why);
}
void writeFile(const fs::path& file, const std::string& text) {
    wp::create_directories(file.parent_path());
    std::ofstream out(wp::io(file), std::ios::binary);
    out << text;
    check(out.good(), "fixture write failed");
}
void mod(const fs::path& path, const std::string& id, const std::string& version) {
    const auto text = Json{{"schemaVersion", 1}, {"id", id}, {"version", version}}.dump();
    mz_zip_archive zip{};
    check(mz_zip_writer_init_heap(&zip, 0, 0) != 0, "ZIP init failed");
    void* data = nullptr;
    size_t size = 0;
    bool ok = mz_zip_writer_add_mem(&zip, "fabric.mod.json", text.data(), text.size(), MZ_BEST_SPEED)
        && mz_zip_writer_finalize_heap_archive(&zip, &data, &size);
    mz_zip_writer_end(&zip);
    check(ok, "ZIP fixture failed");
    std::string bytes(static_cast<char*>(data), size);
    mz_free(data);
    writeFile(path, bytes);
}
struct Catalog {
    Json data = Json::parse(dash::graphics::Catalog);
    const Json& get(const std::string& id) const {
        for (const auto& item : data) if (item.at("id") == id) return item;
        throw std::runtime_error("missing catalog entry");
    }
    fs::path file(const std::string& id) const {
        return get(id).at("file").get<std::string>();
    }
    void verify(const std::string& id, const fs::path& path) const {
        const auto& item = get(id);
        check(wp::file_size(path) == item.at("size").get<uint64_t>() &&
              Core::sha256File(path) == item.at("sha256").get<std::string>(),
              "installed file digest mismatch");
        if (id != "shaderpack") Core::inspectJar(path, id, item.at("version").get<std::string>());
    }
};

void offline(const fs::path& root, Core& core, const Catalog& catalog) {
    for (const auto& name : {"iris", "sodium", "shaderpack", "fabric-api"}) {
        const auto& entry = catalog.get(name);
        check(entry.at("url").get<std::string>().starts_with("https://cdn.modrinth.com/data/"),
              "non-Modrinth URL");
        check(entry.at("sha256").get<std::string>().size() == 64, "missing pin");
    }
    auto game = root / L"game";
    auto config = game / L"config/iris.properties";
    auto zip = game / L"shaderpacks" / catalog.file("shaderpack");
    const std::string preference = "enableShaders=false\nshaderPack=My.zip\n";
    writeFile(config, preference);
    mod(game / L"mods/one.jar", "iris", catalog.get("iris").at("version").get<std::string>());
    mod(game / L"mods/two.jar", "sodium", catalog.get("sodium").at("version").get<std::string>());
    auto plan = core.prepareGraphics(game, true);
    check(plan.prepared && !plan.addIris && !plan.addSodium, "renamed graphics mod not detected");
    check(Core::sha256File(config) == Core::sha256Bytes(preference) && !wp::exists(zip), "custom pack overwritten");
    mod(game / L"mods/three.jar", "iris", "1.0.0");
    check(!core.prepareGraphics(game, false).prepared, "duplicate Iris was accepted");

    auto other = root / L"other";
    mod(other / L"mods/random.jar", "sodium", "0.5.0");
    check(!core.prepareGraphics(other, false).prepared, "incompatible Sodium was accepted");
    auto vulkan = root / L"vulkan";
    mod(vulkan / L"mods/renderer.jar", "vulkanmod", "1.0.0");
    check(!core.prepareGraphics(vulkan, false).prepared, "Vulkan conflict");
    auto malformed = root / L"broken";
    writeFile(malformed / L"mods/broken.jar", "broken");
    check(!core.prepareGraphics(malformed, true).prepared, "invalid mod caused competing download");

    auto bad = root / L"tampered";
    auto file = bad / L"shaderpacks" / catalog.file("shaderpack");
    writeFile(file, "corrupt");
    bool rejected = false;
    try { core.prepareGraphics(bad, true); } catch (const dash::CoreError&) { rejected = true; }
    check(rejected && Core::sha256File(file) == Core::sha256Bytes("corrupt"), "corrupt ZIP accepted or overwritten");
    Core visuals(dash::AppPaths::under(root / L"Visuals", dash::Edition::Visuals), dash::releaseTrustStore());
    rejected = false;
    try { visuals.prepareGraphics(bad, true); } catch (const dash::CoreError&) { rejected = true; }
    check(rejected && Core::sha256File(file) == Core::sha256Bytes("corrupt"), "DashVisuals accepted corrupt ZIP");
    // The main profile contains conflicting Iris copies. Only the private
    // Visuals folder should influence a DashVisuals launch.
    auto privateMods = game / L".dash-visuals/mods";
    mod(privateMods / L"visual-iris.jar", "iris", catalog.get("iris").at("version").get<std::string>());
    mod(privateMods / L"visual-sodium.jar", "sodium", catalog.get("sodium").at("version").get<std::string>());
    auto separate = visuals.prepareGraphics(game, true);
    check(separate.prepared && !separate.addIris && !separate.addSodium, "wrong edition graphics scan");
    check(Core::sha256File(config) == Core::sha256Bytes(preference) && !wp::exists(zip), "Visuals changed Iris preferences");
    mod(privateMods / L"conflict.jar", "vulkanmod", "1.0.0");
    check(!visuals.prepareGraphics(game, false).prepared, "Visuals ignored a renderer conflict");
    std::cout << "PASS version conflicts, malformed JAR, disabled/custom config, duplicate, tampered ZIP, DashVisuals\n";
}

// Opt-in real Modrinth download. Never depend on an end user's Minecraft folders or a network for CTest.
void online(const fs::path& root, Core& core, const Catalog& catalog) {
    auto game = root / L"Fabric тест 1.21.11";
    wp::create_directories(game / L"mods");
    const auto jar = game / L"mods" / L"example.jar";
    mod(jar, "example", "1.0.0");
    auto checksum = Core::sha256File(jar);
    const auto pack = game / L"shaderpacks" / catalog.file("shaderpack");
    auto cached = [&](const std::string& id) {
        return core.paths().cache / catalog.get(id).at("sha256").get<std::string>() / catalog.file(id);
    };
    for (int i = 0; i < 2; ++i) {
        auto plan = core.prepareGraphics(game, true);
        check(plan.prepared && plan.addIris && plan.addSodium, "failed to plan Fabric session");
        catalog.verify("shaderpack", pack);
        for (auto id : {"sodium", "iris"}) {
            check(!wp::exists(game / L"mods" / catalog.file(id)), "leaked isolated mod to mods/");
            catalog.verify(id, cached(id));
        }
    }
    auto manual = root / L"manual";
    wp::create_directories(manual / L"mods");
    for (int i = 0; i < 2; ++i) {
        auto plan = core.prepareGraphics(manual, false);
        check(plan.prepared && !plan.addIris && !plan.addSodium, "manual launch incomplete");
        catalog.verify("shaderpack", manual / L"shaderpacks" / catalog.file("shaderpack"));
        for (auto id : {"sodium", "iris"}) catalog.verify(id, manual / L"mods" / catalog.file(id));
    }
    wp::create_directories(root / L"partial/mods");
    fs::copy_file(cached("iris"), root / L"partial/mods/renamed.jar");
    auto partial = core.prepareGraphics(root / L"partial", true);
    check(partial.prepared && partial.addSodium && !partial.addIris, "missing component not isolated");
    writeFile(cached("iris"), "test cache damage");
    check(core.prepareGraphics(game, true).prepared, "cache repair failed");
    catalog.verify("iris", cached("iris"));
    check(checksum == Core::sha256File(jar), "unrelated mod modified");
    Core visuals(dash::AppPaths::under(root / L"Visuals", dash::Edition::Visuals), dash::releaseTrustStore());
    auto visMods = game / L".dash-visuals/mods";
    wp::create_directories(visMods);
    auto visPlan = visuals.prepareGraphics(game, true);
    check(visPlan.prepared && visPlan.addIris && visPlan.addSodium, "Visuals isolated renderer plan");
    for (int i = 0; i < 2; ++i) {
        auto manualPlan = visuals.prepareGraphics(game, false);
        check(manualPlan.prepared && !manualPlan.addIris && !manualPlan.addSodium, "Visuals manual launch incomplete");
        for (auto id : {"sodium", "iris"}) {
            catalog.verify(id, visMods / catalog.file(id));
            check(!wp::exists(game / L"mods" / catalog.file(id)), "Visuals modified the main mods directory");
        }
        catalog.verify("shaderpack", pack);
        check(!wp::exists(game / L".dash-visuals/shaderpacks") && checksum == Core::sha256File(jar), "shared game layout");
    }
    std::cout << "PASS independent Visuals manual and automatic graphics, shared shader pack, main mods preserved\n";
    std::cout << "PASS Modrinth SHA-256, Fabric IDs, cache repair, isolated/manual reinstall, renamed Iris, UTF-16 paths\n";
}
// Exercise the same signed-bundle installation and Fabric addMods path as the windowed
// loader. Only operate in an unused QA root. A parent test can launch the JVM while
// keeping our stdin open, then release the session by sending a newline.
void session(const fs::path& root, const fs::path& bundle, const fs::path& fixture) {
    check(!wp::exists(root), "session must use an unused QA directory");
    const auto game = root / L"game";
    wp::create_directories(game / L"mods");
    const bool visuals = wp::exists(bundle / L"DashVisualsLoader.exe");
    const auto installDir = visuals ? game / L".dash-visuals" : game;
    Core core(dash::AppPaths::under(root / L"Loader", visuals ? dash::Edition::Visuals : dash::Edition::Client),
              dash::releaseTrustStore());
    auto release = core.readSignedBundle(bundle, DASH_GRAPHICS_TEST_VERSION, true);
    auto jar = core.fetchRuntime(release);
    auto installed = core.installRuntime(release, jar, game, false);
    check(installed.verified && installed.sha256 == release.runtime.sha256, "runtime not installed");
    core.ensureControl(game);
    Core::inspectJar(fixture, visuals ? "dash-visuals-test" : "dash-atmosphere-test");
    fs::copy_file(fixture, installDir / L"mods/test.jar");
    if (visuals) mod(game / L"mods/full-client-only.jar", "dash-client", "1.0.52");
    auto plan = core.prepareGraphics(game, true);
    check(plan.addIris && plan.addSodium && plan.prepared, "failed to install pinned renderers");
    Catalog catalog;
    catalog.verify("shaderpack", game / L"shaderpacks" / catalog.file("shaderpack"));
    const std::string sessionId = "4199471093d41435c241a60e7911d95c";
    const auto list = installDir / L".dash-loader" / ("fabric-" + sessionId) / L"mods.txt";
    {
        auto files = core.prepareFabricSession(game, release, sessionId, plan);
        std::ifstream stream(wp::io(list), std::ios::binary);
        std::string body((std::istreambuf_iterator<char>(stream)), {});
        stream.close();
        check(body.find("full-client-only.jar") == std::string::npos, "full edition leaked into Visuals");
        for (const auto& name : {catalog.file("iris"), catalog.file("sodium"), fs::path(release.runtime.file),
                fs::path("test.jar")}) {
            auto pos = body.find(name.string());
            check(pos != std::string::npos && body.find(name.string(), pos + 1) == std::string::npos,
                  "wrong Fabric dependency count");
        }
        std::cout << "SESSION-READY fabric-" << sessionId << std::endl;
        std::string command;
        check(static_cast<bool>(std::getline(std::cin, command)) && command == "stop", "parent disconnected");
    }
    check(!wp::exists(list) && core.verifyInstalled(game).verified, "session cleanup or installed Runtime");
    std::cout << "PASS signed bundle, session integrity, session cleanup and installed Runtime\n";
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 5 && std::wstring_view(argv[1]) == L"--session") {
            session(fs::absolute(argv[2]).lexically_normal(), fs::absolute(argv[3]).lexically_normal(),
                    fs::absolute(argv[4]).lexically_normal());
            return 0;
        }
        if (argc != 3) throw std::runtime_error("Use --online or --offline and a QA root");
        std::wstring_view option(argv[1]);
        check(option == L"--online" || option == L"--offline", "unexpected option");
        fs::path root = fs::absolute(argv[2]) / (L"fresh-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64()));
        check(!wp::exists(root), "fixture must be fresh");
        Core core(dash::AppPaths::under(root / L"Loader"), dash::releaseTrustStore());
        Catalog catalog;
        offline(root, core, catalog);
        if (option == L"--online") online(root, core, catalog);
        std::wcout << root.wstring() << L"\n";
        return 0;
    } catch (const std::exception& ex) {
        std::cerr << "FAIL " << ex.what() << '\n';
        return 1;
    }
}
