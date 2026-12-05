package dev.packupdater;

import java.nio.file.Path;

/** Shared entry point for the legacy and modern early-startup integrations. */
public final class UpdaterStartup {
    private static Path gameDirectory;
    private static String side = "client";
    private static boolean started;
    private static UpdateConfirmation.Decision launchDecision;

    private UpdaterStartup() {}

    @FunctionalInterface
    interface GuiChecker {
        boolean isGuiUsable(UpdaterConfig config);
    }

    @FunctionalInterface
    interface UpdateRunner {
        void run(UpdaterConfig config, String packUrl) throws Exception;
    }

    public static synchronized boolean hasStarted() {
        return started;
    }

    public static synchronized void run(Path directory, String distribution) {
        if (started) {
            return;
        }
        started = true;
        gameDirectory = directory;
        side = distribution;
        Path resolvedGameDir = UpdaterConfig.gameDirectory();
        UpdaterConfig config = UpdaterConfig.load(resolvedGameDir);
        runWith(
                resolvedGameDir,
                distribution,
                config,
                UpdateChecker.httpFetcher(UpdaterBootstrap.httpClient()),
                UpdaterBootstrap::useGui,
                UpdateConfirmation::promptForked,
                UpdaterBootstrap::runUpdate);
    }

    static synchronized void runWith(
            Path directory,
            String distribution,
            UpdaterConfig config,
            UpdateChecker.ResourceFetcher fetcher,
            GuiChecker guiChecker,
            UpdateConfirmation.Prompter prompter,
            UpdateRunner updateRunner) {
        if (config.skip) {
            PackUpdater.LOGGER.info("[PackUpdater] Skipping update check because '{}' is set.", UpdaterConfig.KEY_SKIP);
            return;
        }
        String packUrl = config.effectivePackUrl();
        if (packUrl.isEmpty()) {
            PackUpdater.LOGGER.warn("[PackUpdater] No pack URL configured, skipping update.");
            return;
        }
        if (launchDecision == UpdateConfirmation.Decision.SKIP) {
            PackUpdater.LOGGER.info("[PackUpdater] Update was already skipped during this launch.");
            return;
        }
        PackUpdater.LOGGER.info("[PackUpdater] Early update starting: directory={}, side={}", directory, distribution);
        try {
            if (!UpdateConfirmation.canAttemptPrompt(config, distribution)) {
                updateRunner.run(config, packUrl);
                return;
            }
            if (!UpdateConfirmation.shouldPrompt(config, distribution, guiChecker.isGuiUsable(config))) {
                PackUpdater.LOGGER.info(
                        "[PackUpdater] Graphical update confirmation is unavailable; running automatic update.");
                updateRunner.run(config, packUrl);
                return;
            }

            LoadingProgress.progress(0, 0);
            LoadingProgress.message("Checking for updates...");

            UpdateChecker.CheckResult check =
                    UpdateChecker.check(directory, config, packUrl, distribution, fetcher);
            if (!check.updateAvailable()) {
                PackUpdater.LOGGER.info(
                        "[PackUpdater] Modpack is already up to date ({}); continuing launch.", check.reason());
                return;
            }

            UpdateConfirmation.Decision decision = launchDecision;
            if (decision == null) {
                LoadingProgress.message(check.firstInstall()
                        ? "Modpack ready to install; waiting for confirmation..."
                        : "Update available; waiting for confirmation...");
                decision = prompter.prompt(check.packName(), check.packVersion(), check.firstInstall());
                launchDecision = decision;
            }

            switch (decision) {
                case UPDATE_NOW -> {
                    PackUpdater.LOGGER.info(
                            check.firstInstall()
                                    ? "[PackUpdater] Install confirmed by player; starting installer."
                                    : "[PackUpdater] Update confirmed by player; starting installer.");
                    updateRunner.run(config, packUrl);
                }
                case SKIP -> PackUpdater.LOGGER.info(
                        check.firstInstall()
                                ? "[PackUpdater] Install skipped by player; continuing Minecraft launch without modifying files."
                                : "[PackUpdater] Update skipped by player; continuing Minecraft launch without modifying files.");
                case GUI_UNAVAILABLE -> {
                    PackUpdater.LOGGER.info(
                            "[PackUpdater] Confirmation dialog unavailable; falling back to automatic update.");
                    updateRunner.run(config, packUrl);
                }
            }
        } catch (Exception e) {
            // Updating must not prevent the game from starting.
            PackUpdater.LOGGER.error("[PackUpdater] Update failed: {}", e.toString(), e);
        } finally {
            LoadingProgress.close();
        }
    }

    static synchronized void resetForTest() {
        started = false;
        launchDecision = null;
        gameDirectory = null;
        side = "client";
    }

    static Path gameDirectory() {
        return gameDirectory;
    }

    static String side() {
        return side;
    }
}
