package dev.packupdater;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateConfirmationTest {

    private static final String PACK_URL = "https://example.com/pack.toml";

    @AfterEach
    void cleanup() {
        System.clearProperty(UpdaterConfig.KEY_CONFIRM_UPDATE);
        UpdaterStartup.resetForTest();
    }

    private static UpdaterConfig loadConfig(Path gameDir, String content) throws Exception {
        Path configFile = gameDir.resolve("config/packupdater.properties");
        Files.createDirectories(configFile.getParent());
        Files.writeString(configFile, content, StandardCharsets.UTF_8);
        return UpdaterConfig.load(gameDir);
    }

    private static String packToml(String version, String indexHash) {
        return "name = \"Test Pack\"\n"
                + "author = \"Tester\"\n"
                + "version = \"" + version + "\"\n"
                + "pack-format = \"packwiz:1.1.0\"\n"
                + "\n"
                + "[index]\n"
                + "file = \"index.toml\"\n"
                + "hash-format = \"sha256\"\n"
                + "hash = \"" + indexHash + "\"\n";
    }

    private static void writeUpToDateManifest(Path gameDir, String packTomlContent, String indexHash) throws Exception {
        String packHash = UpdateChecker.hashHex("sha256", packTomlContent.getBytes(StandardCharsets.UTF_8));
        Path mod = Files.createDirectories(gameDir.resolve("mods")).resolve("existing.jar");
        Files.writeString(mod, "existing-mod-bytes", StandardCharsets.UTF_8);
        Files.writeString(
                gameDir.resolve("packwiz.json"),
                "{\n"
                        + "  \"packFileHash\": {\"type\": \"sha256\", \"value\": \"" + packHash + "\"},\n"
                        + "  \"indexFileHash\": {\"type\": \"sha256\", \"value\": \"" + indexHash + "\"},\n"
                        + "  \"cachedSide\": \"CLIENT\",\n"
                        + "  \"cachedFiles\": {\n"
                        + "    \"mods/existing.pw.toml\": {\n"
                        + "      \"cachedLocation\": \"mods/existing.jar\",\n"
                        + "      \"isOptional\": false,\n"
                        + "      \"optionValue\": true,\n"
                        + "      \"onlyOtherSide\": false\n"
                        + "    }\n"
                        + "  }\n"
                        + "}\n",
                StandardCharsets.UTF_8);
    }

    @Test
    void configurationParsesTrueAndFalseAndJvmOverride(@TempDir Path gameDir) throws Exception {
        UpdaterConfig enabled = loadConfig(gameDir, "packupdater.confirm-update=true\n");
        assertTrue(enabled.confirmUpdate);

        UpdaterConfig disabled = loadConfig(gameDir, "packupdater.confirm-update=false\n");
        assertFalse(disabled.confirmUpdate);

        System.setProperty(UpdaterConfig.KEY_CONFIRM_UPDATE, "true");
        assertTrue(loadConfig(gameDir, "packupdater.confirm-update=false\n").confirmUpdate,
                "JVM system property must take precedence over file");
    }

    @Test
    void missingConfigurationPropertyDefaultsToFalse(@TempDir Path gameDir) throws Exception {
        UpdaterConfig legacy = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\n");
        assertFalse(legacy.confirmUpdate,
                "existing installations without packupdater.confirm-update must retain automatic updates");

        UpdaterConfig blank = loadConfig(gameDir, "packupdater.confirm-update=   \n");
        assertFalse(blank.confirmUpdate, "blank value must fall back to false");
    }

    @Test
    void confirmationDisabledRunsUpdateImmediatelyWithoutCheckingOrPrompting(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=false\n");
        AtomicInteger fetches = new AtomicInteger();
        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> {
                    fetches.incrementAndGet();
                    return new byte[0];
                },
                cfg -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.SKIP;
                },
                (cfg, url) -> updates.incrementAndGet());

        assertEquals(0, fetches.get());
        assertEquals(0, prompts.get());
        assertEquals(1, updates.get());
    }

    @Test
    void confirmationEnabledWithNoUpdateAvailableSkipsDialogAndInstaller(@TempDir Path gameDir) throws Exception {
        UpdaterConfig config = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\n");
        String pack = packToml("1.0.0", "idx1");
        writeUpToDateManifest(gameDir, pack, "idx1");

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> pack.getBytes(StandardCharsets.UTF_8),
                cfg -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.UPDATE_NOW;
                },
                (cfg, url) -> updates.incrementAndGet());

        assertEquals(0, prompts.get(), "dialog must not appear when no updates are available");
        assertEquals(0, updates.get(), "installer must not run when already up to date");
    }

    @Test
    void confirmationEnabledOnFirstBootPromptsWithFirstInstallAndRunsInstaller(@TempDir Path gameDir)
            throws Exception {
        UpdaterConfig config = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\n");
        String pack = packToml("1.0.0", "idx1");

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> pack.getBytes(StandardCharsets.UTF_8),
                cfg -> true,
                (name, ver, firstInstall) -> {
                    assertEquals("Test Pack", name);
                    assertEquals("1.0.0", ver);
                    assertTrue(firstInstall, "first boot without manifest must pass firstInstall=true");
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.UPDATE_NOW;
                },
                (cfg, url) -> updates.incrementAndGet());

        assertEquals(1, prompts.get());
        assertEquals(1, updates.get());
    }

    @Test
    void confirmationEnabledWithUpdateAvailableAndPlayerSelectsUpdateNowRunsInstaller(@TempDir Path gameDir)
            throws Exception {
        UpdaterConfig config = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\n");
        String oldPack = packToml("1.0.0", "oldidx");
        writeUpToDateManifest(gameDir, oldPack, "oldidx");
        String pack = packToml("2.0.0", "idx2");

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> pack.getBytes(StandardCharsets.UTF_8),
                cfg -> true,
                (name, ver, firstInstall) -> {
                    assertEquals("Test Pack", name);
                    assertEquals("2.0.0", ver);
                    assertFalse(firstInstall, "existing manifest must pass firstInstall=false");
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.UPDATE_NOW;
                },
                (cfg, url) -> updates.incrementAndGet());

        assertEquals(1, prompts.get());
        assertEquals(1, updates.get());
    }

    @Test
    void playerSelectingSkipLeavesAllFilesUntouchedAndDoesNotRepeatInSameLaunch(@TempDir Path gameDir)
            throws Exception {
        UpdaterConfig config = loadConfig(gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\n");
        String oldPack = packToml("1.0.0", "oldidx");
        writeUpToDateManifest(gameDir, oldPack, "oldidx");

        Path existingMod = gameDir.resolve("mods/existing.jar");
        Path manifestFile = gameDir.resolve("packwiz.json");
        String manifestBefore = Files.readString(manifestFile, StandardCharsets.UTF_8);
        String modBefore = Files.readString(existingMod, StandardCharsets.UTF_8);

        String newPack = packToml("2.0.0", "newidx");
        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> newPack.getBytes(StandardCharsets.UTF_8),
                cfg -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.SKIP;
                },
                (cfg, url) -> updates.incrementAndGet());

        // Simulate a repeated invocation during the same launch.
        UpdaterStartup.runWith(
                gameDir,
                "client",
                config,
                url -> newPack.getBytes(StandardCharsets.UTF_8),
                cfg -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.UPDATE_NOW;
                },
                (cfg, url) -> updates.incrementAndGet());

        assertEquals(1, prompts.get(), "confirmation dialog must not be shown repeatedly in one launch");
        assertEquals(0, updates.get(), "installer must not run when player selects Skip");
        assertTrue(Files.exists(existingMod));
        assertEquals(modBefore, Files.readString(existingMod, StandardCharsets.UTF_8));
        assertEquals(manifestBefore, Files.readString(manifestFile, StandardCharsets.UTF_8));
    }

    @Test
    void guiUnavailableFallsBackToAutomaticUpdateWithoutDialog(@TempDir Path gameDir) throws Exception {
        UpdaterConfig guiOff = loadConfig(
                gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\npackupdater.gui=false\n");
        UpdaterConfig headless = loadConfig(
                gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\npackupdater.gui=true\n");
        UpdaterConfig forcedFallback = loadConfig(
                gameDir,
                "packupdater.url=" + PACK_URL
                        + "\npackupdater.confirm-update=true\npackupdater.compat=auto\npackupdater.fallback=always\n");

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        for (UpdaterConfig cfg : new UpdaterConfig[] {guiOff, headless, forcedFallback}) {
            UpdaterStartup.resetForTest();
            UpdaterStartup.runWith(
                    gameDir,
                    "client",
                    cfg,
                    url -> packToml("2.0.0", "idx").getBytes(StandardCharsets.UTF_8),
                    c -> false,
                    (name, ver, firstInstall) -> {
                        prompts.incrementAndGet();
                        return UpdateConfirmation.Decision.SKIP;
                    },
                    (c, url) -> updates.incrementAndGet());
        }

        assertEquals(0, prompts.get());
        assertEquals(3, updates.get());
    }

    @Test
    void dedicatedServerNeverDisplaysConfirmationDialog(@TempDir Path gameDir) throws Exception {
        UpdaterConfig serverFlag = loadConfig(
                gameDir,
                "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\npackupdater.server-side=true\n");
        UpdaterConfig clientFlagOnServerDist = loadConfig(
                gameDir, "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\n");

        assertFalse(UpdateConfirmation.shouldPrompt(serverFlag, "client", true));
        assertFalse(UpdateConfirmation.shouldPrompt(clientFlagOnServerDist, "server", true));

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                serverFlag,
                url -> packToml("2.0.0", "idx").getBytes(StandardCharsets.UTF_8),
                c -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.SKIP;
                },
                (c, url) -> updates.incrementAndGet());

        UpdaterStartup.resetForTest();
        UpdaterStartup.runWith(
                gameDir,
                "server",
                clientFlagOnServerDist,
                url -> packToml("2.0.0", "idx").getBytes(StandardCharsets.UTF_8),
                c -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.SKIP;
                },
                (c, url) -> updates.incrementAndGet());

        assertEquals(0, prompts.get());
        assertEquals(2, updates.get());
    }

    @Test
    void androidAndDirectFallbackDoesNotCrashAndRunsSilentUpdate(@TempDir Path gameDir) throws Exception {
        // Case 1: explicit engine=direct (Android launcher / Pojav)
        UpdaterConfig direct = loadConfig(
                gameDir,
                "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\npackupdater.engine=direct\n");
        assertFalse(UpdateConfirmation.shouldPrompt(direct, "client", true));

        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();

        UpdaterStartup.runWith(
                gameDir,
                "client",
                direct,
                url -> packToml("2.0.0", "idx").getBytes(StandardCharsets.UTF_8),
                c -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.SKIP;
                },
                (c, url) -> updates.incrementAndGet());

        assertEquals(0, prompts.get());
        assertEquals(1, updates.get());

        // Case 2: engine=auto where child GUI cannot open (returns GUI_UNAVAILABLE)
        UpdaterStartup.resetForTest();
        UpdaterConfig auto = loadConfig(
                gameDir,
                "packupdater.url=" + PACK_URL + "\npackupdater.confirm-update=true\npackupdater.engine=auto\n");
        UpdaterStartup.runWith(
                gameDir,
                "client",
                auto,
                url -> packToml("2.0.0", "idx").getBytes(StandardCharsets.UTF_8),
                c -> true,
                (name, ver, firstInstall) -> {
                    prompts.incrementAndGet();
                    return UpdateConfirmation.Decision.GUI_UNAVAILABLE;
                },
                (c, url) -> updates.incrementAndGet());

        assertEquals(1, prompts.get());
        assertEquals(2, updates.get());
    }

    @Test
    void dialogWordingUsesInstallOnFirstLaunchAndUpdateOnSubsequentLaunches() {
        String installTitle = UpdateConfirmationDialog.windowTitle("Test Pack", true);
        String installHeading = UpdateConfirmationDialog.headingText(true);
        String installLine1 = UpdateConfirmationDialog.primaryMessage(true);
        String installLine2 = UpdateConfirmationDialog.secondaryMessage(true);
        String installButton = UpdateConfirmationDialog.confirmButtonText(true);

        assertTrue(installTitle.contains("Install"));
        assertFalse(installTitle.toLowerCase().contains("update"));
        assertTrue(installHeading.contains("Install"));
        assertFalse(installHeading.toLowerCase().contains("update"));
        assertFalse(installLine1.toLowerCase().contains("update"));
        assertTrue(installLine2.contains("install"));
        assertFalse(installLine2.toLowerCase().contains("update"));
        assertEquals("Install Now", installButton);

        assertEquals("Test Pack \u2014 Modpack Update Available!",
                UpdateConfirmationDialog.windowTitle("Test Pack", false));
        assertEquals("Modpack Update Available!", UpdateConfirmationDialog.headingText(false));
        assertEquals("Update Now", UpdateConfirmationDialog.confirmButtonText(false));
    }

    @Test
    void verdictParsingHandlesButtonsFailuresAndHeadlessErrors() {
        assertEquals(
                UpdateConfirmation.Decision.UPDATE_NOW,
                UpdateConfirmation.parseVerdict(0, UpdateConfirmationDialog.VERDICT_UPDATE + "\n"));
        assertEquals(
                UpdateConfirmation.Decision.SKIP,
                UpdateConfirmation.parseVerdict(0, UpdateConfirmationDialog.VERDICT_SKIP + "\n"));
        assertEquals(
                UpdateConfirmation.Decision.GUI_UNAVAILABLE,
                UpdateConfirmation.parseVerdict(0, UpdateConfirmationDialog.VERDICT_FAIL_PREFIX + " java.awt.AWTError\n"));
        assertEquals(
                UpdateConfirmation.Decision.GUI_UNAVAILABLE,
                UpdateConfirmation.parseVerdict(1, UpdateConfirmationDialog.VERDICT_UPDATE + "\n"));
        assertEquals(
                UpdateConfirmation.Decision.GUI_UNAVAILABLE,
                UpdateConfirmation.parseVerdict(0, ""));
        assertEquals(
                UpdateConfirmation.Decision.GUI_UNAVAILABLE,
                UpdateConfirmation.parseVerdict(0, "java.awt.HeadlessException: No X11 DISPLAY\n"));
    }

    @Test
    void confirmationDialogClassExtractsCleanlyForIsolatedLaunch() throws Exception {
        Path extracted = UpdateConfirmation.extractDialogClass();
        try {
            Path classFile = extracted.resolve(
                    UpdateConfirmationDialog.class.getName().replace('.', '/') + ".class");
            assertTrue(Files.isRegularFile(classFile), "dialog class must be extractable from the module/classpath");
            assertEquals(0, UpdateConfirmationDialog.class.getDeclaredClasses().length,
                    "dialog must remain a single class file so extracted launch needs no extra inner classes");
        } finally {
            UpdateConfirmation.deleteQuietly(extracted);
        }
    }
}
