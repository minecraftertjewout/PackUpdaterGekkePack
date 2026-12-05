package dev.packupdater;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckerTest {

    private static final String PACK_URL = "https://example.com/pack.toml";

    private static UpdaterConfig configWith(Path gameDir, String properties) throws Exception {
        Path configFile = gameDir.resolve("config/packupdater.properties");
        Files.createDirectories(configFile.getParent());
        Files.writeString(configFile, properties, StandardCharsets.UTF_8);
        return UpdaterConfig.load(gameDir);
    }

    private static String packToml(String version, String indexHash) {
        return "name = \"Example Pack\"\n"
                + "author = \"PackAuthor\"\n"
                + "version = \"" + version + "\"\n"
                + "pack-format = \"packwiz:1.1.0\"\n"
                + "\n"
                + "[index]\n"
                + "file = \"index.toml\"\n"
                + "hash-format = \"sha256\"\n"
                + "hash = \"" + indexHash + "\"\n";
    }

    @Test
    void detectsUpdateWhenPackwizManifestIsMissing(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.0.0", "deadbeef");
        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));

        assertTrue(result.updateAvailable());
        assertTrue(result.firstInstall(), "missing packwiz.json must be reported as first install");
        assertEquals("Example Pack", result.packName());
        assertEquals("1.0.0", result.packVersion());
    }

    @Test
    void detectsNoUpdateWhenPackHashAndLocalFilesMatch(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.0.0", "idxhash1");
        String packHash = UpdateChecker.hashHex("sha256", pack.getBytes(StandardCharsets.UTF_8));

        Path modFile = Files.createDirectories(gameDir.resolve("mods")).resolve("example.jar");
        Files.writeString(modFile, "mod-bytes", StandardCharsets.UTF_8);

        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"" + packHash + "\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"idxhash1\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {\n"
                        + "    \"mods/example.pw.toml\": {\n"
                        + "      \"cachedLocation\": \"mods/example.jar\",\n"
                        + "      \"isOptional\": false,\n"
                        + "      \"optionValue\": true,\n"
                        + "      \"onlyOtherSide\": false\n"
                        + "    }\n"
                        + "  }\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));
        assertFalse(result.updateAvailable(), result.reason());
        assertFalse(result.firstInstall());
    }

    @Test
    void detectsNoUpdateWhenOnlyPackMetadataChangedAndIndexMatches(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.0.1", "idxhash1");

        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"oldpackhash\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"idxhash1\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {}\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));
        assertFalse(result.updateAvailable(), result.reason());
        assertFalse(result.firstInstall());
    }

    @Test
    void detectsUpdateWhenIndexHashChanges(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.1.0", "newindexhash");

        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"oldpackhash\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"oldindexhash\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {}\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));
        assertTrue(result.updateAvailable());
        assertFalse(result.firstInstall(), "existing packwiz.json means update, not first install");
    }

    @Test
    void detectsUpdateWhenEnabledCachedFileIsMissingOnDisk(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.0.0", "idxhash1");
        String packHash = UpdateChecker.hashHex("sha256", pack.getBytes(StandardCharsets.UTF_8));

        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"" + packHash + "\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"idxhash1\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {\n"
                        + "    \"mods/missing.pw.toml\": {\n"
                        + "      \"cachedLocation\": \"mods/missing.jar\",\n"
                        + "      \"isOptional\": null,\n"
                        + "      \"optionValue\": true,\n"
                        + "      \"onlyOtherSide\": null\n"
                        + "    }\n"
                        + "  }\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));
        assertTrue(result.updateAvailable());
    }

    @Test
    void ignoresDisabledOptionalAndOtherSideFilesWhenCheckingLocalPresence(@TempDir Path gameDir)
            throws Exception {
        UpdaterConfig config = configWith(gameDir, "packupdater.url=" + PACK_URL + "\n");
        String pack = packToml("1.0.0", "idxhash1");
        String packHash = UpdateChecker.hashHex("sha256", pack.getBytes(StandardCharsets.UTF_8));

        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"" + packHash + "\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"idxhash1\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {\n"
                        + "    \"mods/disabled-opt.pw.toml\": {\n"
                        + "      \"cachedLocation\": null,\n"
                        + "      \"isOptional\": true,\n"
                        + "      \"optionValue\": false,\n"
                        + "      \"onlyOtherSide\": null\n"
                        + "    },\n"
                        + "    \"mods/server-only.pw.toml\": {\n"
                        + "      \"cachedLocation\": null,\n"
                        + "      \"isOptional\": null,\n"
                        + "      \"optionValue\": true,\n"
                        + "      \"onlyOtherSide\": true\n"
                        + "    }\n"
                        + "  }\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        UpdateChecker.CheckResult result = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> pack.getBytes(StandardCharsets.UTF_8));
        assertFalse(result.updateAvailable(), result.reason());
    }

    @Test
    void checksInProcessManifestForDirectEngine(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = configWith(
                gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.engine=direct\n");
        String index = "hash-format = \"sha256\"\n";
        String indexHash = UpdateChecker.hashHex("sha256", index.getBytes(StandardCharsets.UTF_8));
        String pack = packToml("1.0.0", indexHash);

        Path modFile = Files.createDirectories(gameDir.resolve("mods")).resolve("direct.jar");
        Files.writeString(modFile, "ok", StandardCharsets.UTF_8);

        Files.writeString(
                gameDir.resolve("packupdater-manifest.json"),
                "{\n"
                        + "  \"packUrl\": \"" + PACK_URL + "\",\n"
                        + "  \"side\": \"client\",\n"
                        + "  \"indexHash\": \"" + indexHash + "\",\n"
                        + "  \"files\": [\"mods/direct.jar\"]\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        Map<String, byte[]> remote = Map.of(
                PACK_URL, pack.getBytes(StandardCharsets.UTF_8),
                "https://example.com/index.toml", index.getBytes(StandardCharsets.UTF_8));

        UpdateChecker.CheckResult upToDate =
                UpdateChecker.check(gameDir, config, PACK_URL, "client", remote::get);
        assertFalse(upToDate.updateAvailable(), upToDate.reason());

        String changedPack = packToml("1.0.1", "different-index-hash");
        UpdateChecker.CheckResult outdated = UpdateChecker.check(
                gameDir, config, PACK_URL, "client", url -> changedPack.getBytes(StandardCharsets.UTF_8));
        assertTrue(outdated.updateAvailable());
    }
}
