package com.dash.client.client.render;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Seeds Iris before its first config read. No linkage to Minecraft or optional mod classes at preLaunch. */
public final class ShaderPackDefaults implements PreLaunchEntrypoint {
    private static final Logger LOG = LoggerFactory.getLogger("Dash/Shaders");
    static final String PACK = "ComplementaryReimagined_r5.8.1.zip";
    private static final String PACK_SHA256 = "3f1cd389e717b2e62f58edff222059b9c60de71b14bb49b517eb58318ce35b15";

    // External Iris options. Never edit the shader ZIP. Use the pack's medium shadow/lighting
    // budget, volumetric clouds and reflective water. Dash owns the optional surface ripples.
    private static final String OPTIONS = """
            SHADOW_QUALITY=1
            shadowDistance=128.0
            WATER_REFLECT_QUALITY=2
            BLOCK_REFLECT_QUALITY=1
            LIGHTSHAFT_QUALI_DEFINE=1
            SSAO_QUALI_DEFINE=2
            FXAA_DEFINE=1
            DETAIL_QUALITY=2
            CLOUD_QUALITY=2
            CLOUD_STYLE_DEFINE=3
            WATER_STYLE_DEFINE=3
            ANISOTROPIC_FILTER=0
            COLORED_LIGHTING=0
            WORLD_SPACE_REFLECTIONS=-1
            ENTITY_SHADOW=-1
            RAIN_PUDDLES=0
            """;

    @Override
    public void onPreLaunch() {
        FabricLoader loader = FabricLoader.getInstance();
        if (loader.getEnvironmentType() != EnvType.CLIENT || !loader.isModLoaded("iris")
                || !loader.isModLoaded("sodium") || loader.isModLoaded("vulkanmod")) return;
        try {
            if (seed(loader.getGameDir(), loader.getConfigDir())) {
                LOG.info("Selected Complementary Reimagined by Complementary Development for the first Iris launch.");
            }
        } catch (IOException | SecurityException failure) {
            LOG.warn("Could not initialise shader defaults. Keeping the current Iris configuration.", failure);
        }
    }

    static boolean seed(Path game, Path config) throws IOException {
        Path shaders = game.resolve("shaderpacks");
        Path zip = shaders.resolve(PACK);
        Path properties = config.resolve("iris.properties");
        if (!Files.notExists(properties, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(shaders, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(config)
                || !Files.isRegularFile(zip, LinkOption.NOFOLLOW_LINKS)
                || Files.size(zip) != 546925) return false;
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(zip, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[32768];
                int count;
                while ((count = input.read(buffer)) >= 0) hash.update(buffer, 0, count);
            }
            if (!PACK_SHA256.equals(HexFormat.of().formatHex(hash.digest()))) {
                LOG.warn("Unexpected shader pack digest. Skipping automatic selection.");
                return false;
            }
        } catch (NoSuchAlgorithmException failure) {
            throw new IOException("SHA-256 unavailable", failure);
        }
        Files.createDirectories(config);
        if (!Files.isDirectory(config, LinkOption.NOFOLLOW_LINKS)) return false;
        createSettings(shaders.resolve(PACK + ".txt"), OPTIONS);
        return createSettings(properties, "enableShaders=true\nshaderPack=" + PACK + "\nmaxShadowRenderDistance=8\n");
    }

    private static boolean createSettings(Path file, String value) throws IOException {
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return false;
        Path temporary = Files.createTempFile(file.getParent(), ".dash-iris-", ".tmp");
        try {
            Files.writeString(temporary, value, StandardCharsets.US_ASCII);
            // No REPLACE_EXISTING: a concurrent write from another instance always wins.
            Files.move(temporary, file);
            return true;
        } catch (FileAlreadyExistsException alreadyConfigured) {
            return false;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static boolean installed() {
        return FabricLoader.getInstance().isModLoaded("iris");
    }

    /** Called once per world frame. Query the actual pipeline, not just the presence of Iris. */
    public static boolean active() {
        MethodHandle probe = IrisApi.active;
        if (probe == null) return false;
        try {
            return (boolean) probe.invokeExact();
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            IrisApi.active = null;
            LOG.warn("Iris did not report an active pipeline. Using the Dash sky.", failure);
            return false;
        }
    }

    private static final class IrisApi {
        private static MethodHandle active = resolve();
        private static MethodHandle resolve() {
            if (!installed()) return null;
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Object instance = api.getMethod("getInstance").invoke(null);
                return MethodHandles.publicLookup().findVirtual(api, "isShaderPackInUse",
                        MethodType.methodType(boolean.class)).bindTo(instance);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
                LOG.warn("Iris shader pack API unavailable. Using Dash's own sky.", failure);
                return null;
            }
        }
    }
}
