package dev.packupdater;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Coordinates when and how the update confirmation dialog is displayed.
 *
 * <p>Runs {@link UpdateConfirmationDialog} in a short-lived child JVM (matching {@link GuiProbe}
 * and the PackWiz installer) so that parent-JVM headless flags or GLFW/AppKit event-loop rules
 * never crash or hang startup. If a child JVM cannot be started (e.g. Android/Pojav) or fails to
 * open a window, it degrades cleanly to {@link Decision#GUI_UNAVAILABLE} so PackUpdater falls back
 * to its existing automatic update path.
 */
public final class UpdateConfirmation {

    private static final int MAX_CAPTURE = 64 * 1024;

    private UpdateConfirmation() {}

    /** Result of asking the player whether to install an available update. */
    public enum Decision {
        UPDATE_NOW,
        SKIP,
        GUI_UNAVAILABLE
    }

    @FunctionalInterface
    interface Prompter {
        Decision prompt(String packName, String packVersion, boolean firstInstall);
    }

    /**
     * Whether configuration and platform settings allow attempting a confirmation dialog before
     * probing or opening a window.
     */
    static boolean canAttemptPrompt(UpdaterConfig config, String side) {
        if (config == null || !config.confirmUpdate || config.skip) {
            return false;
        }
        if (config.serverSide || "server".equalsIgnoreCase(side)) {
            return false;
        }
        if (!config.gui || config.engine == UpdaterConfig.Engine.DIRECT) {
            return false;
        }
        return !(config.compat == UpdaterConfig.Compat.AUTO
                && config.fallback == UpdaterConfig.Fallback.ALWAYS);
    }

    /**
     * Pure decision helper combining configuration, platform flags, and whether a forked GUI can
     * actually open on this system.
     */
    public static boolean shouldPrompt(UpdaterConfig config, String side, boolean guiUsable) {
        return canAttemptPrompt(config, side) && guiUsable;
    }

    public static Decision promptForked(String packName, String packVersion) {
        return promptForked(packName, packVersion, false);
    }

    public static Decision promptForked(String packName, String packVersion, boolean firstInstall) {
        Path dialogDir;
        try {
            dialogDir = extractDialogClass();
        } catch (IOException e) {
            PackUpdater.LOGGER.warn(
                    "[PackUpdater] Could not prepare confirmation dialog ({}); falling back to automatic update.",
                    e.toString());
            return Decision.GUI_UNAVAILABLE;
        }

        try {
            String javaBin = Path.of(System.getProperty("java.home", ""), "bin", "java").toString();
            List<String> command = new ArrayList<>();
            command.add(javaBin);
            command.add("-Djava.awt.headless=false");
            command.add("-cp");
            command.add(dialogDir.toString());
            command.add(UpdateConfirmationDialog.class.getName());
            command.add(packName == null ? "" : packName);
            command.add(packVersion == null ? "" : packVersion);
            command.add(Boolean.toString(firstInstall));

            Process process;
            try {
                process = new ProcessBuilder(command).redirectErrorStream(true).start();
            } catch (Exception e) {
                PackUpdater.LOGGER.warn(
                        "[PackUpdater] Cannot launch confirmation dialog in a child JVM ({}); "
                                + "falling back to automatic update.",
                        e.getMessage());
                return Decision.GUI_UNAVAILABLE;
            }

            StringBuilder captured = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (captured.length() < MAX_CAPTURE) {
                        captured.append(line).append('\n');
                    }
                }
                int exitCode = process.waitFor();
                Decision decision = parseVerdict(exitCode, captured.toString());
                if (decision == Decision.GUI_UNAVAILABLE) {
                    PackUpdater.LOGGER.warn(
                            "[PackUpdater] Confirmation dialog failed (exit={}); falling back to automatic update. Output: {}",
                            exitCode,
                            summarise(captured.toString()));
                }
                return decision;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                PackUpdater.LOGGER.warn(
                        "[PackUpdater] Interrupted while waiting for update confirmation; skipping update.");
                return Decision.SKIP;
            } catch (IOException e) {
                PackUpdater.LOGGER.warn(
                        "[PackUpdater] Error reading confirmation dialog output ({}); falling back to automatic update.",
                        e.toString());
                return Decision.GUI_UNAVAILABLE;
            }
        } finally {
            deleteQuietly(dialogDir);
        }
    }

    static Decision parseVerdict(int exitCode, String output) {
        if (output == null || output.isBlank()) {
            return Decision.GUI_UNAVAILABLE;
        }
        String found = null;
        for (String rawLine : output.split("\\R")) {
            String line = rawLine.trim();
            if (line.equals(UpdateConfirmationDialog.VERDICT_UPDATE)) {
                found = UpdateConfirmationDialog.VERDICT_UPDATE;
            } else if (line.equals(UpdateConfirmationDialog.VERDICT_SKIP)) {
                found = UpdateConfirmationDialog.VERDICT_SKIP;
            } else if (line.startsWith(UpdateConfirmationDialog.VERDICT_FAIL_PREFIX)) {
                return Decision.GUI_UNAVAILABLE;
            }
        }
        if (exitCode != 0 || GuiCapability.looksLikeGuiFailure(output)) {
            return Decision.GUI_UNAVAILABLE;
        }
        if (UpdateConfirmationDialog.VERDICT_UPDATE.equals(found)) {
            return Decision.UPDATE_NOW;
        }
        if (UpdateConfirmationDialog.VERDICT_SKIP.equals(found)) {
            return Decision.SKIP;
        }
        return Decision.GUI_UNAVAILABLE;
    }

    static Path extractDialogClass() throws IOException {
        String resource = "/" + UpdateConfirmationDialog.class.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (var in = UpdateConfirmation.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("confirmation dialog class not found on classpath: " + resource);
            }
            bytes = in.readAllBytes();
        }
        Path dir = Files.createTempDirectory("packupdater-confirm");
        Path classFile = dir.resolve(UpdateConfirmationDialog.class.getName().replace('.', '/') + ".class");
        Files.createDirectories(classFile.getParent());
        Files.write(classFile, bytes);
        return dir;
    }

    private static String summarise(String output) {
        if (output == null || output.isBlank()) {
            return "no output";
        }
        String singleLine = output.replace('\n', ' ').replace('\r', ' ').trim();
        return singleLine.length() > 240 ? singleLine.substring(0, 240) + "..." : singleLine;
    }

    static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp directory.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of temp directory.
        }
    }
}
