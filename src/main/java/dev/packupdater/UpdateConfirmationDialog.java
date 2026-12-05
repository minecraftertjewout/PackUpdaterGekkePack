package dev.packupdater;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.awt.image.BufferedImage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.plaf.basic.BasicButtonUI;

/**
 * Purple-themed Swing confirmation dialog asking the player whether to install available modpack
 * updates before launching Minecraft.
 *
 * <p>Designed to run in its own short-lived child JVM (matching {@link GuiProbe} and the
 * PackWiz installer) so that parent-JVM headless flags (e.g. Rinku) or GLFW/AppKit main-thread
 * constraints cannot break or hang startup. Kept self-contained in a single class file with no
 * inner classes so it can be extracted cleanly from a NeoForge module layer.
 */
public final class UpdateConfirmationDialog implements WindowListener {

    public static final String VERDICT_UPDATE = "PACKUPDATER_CONFIRM_UPDATE";
    public static final String VERDICT_SKIP = "PACKUPDATER_CONFIRM_SKIP";
    public static final String VERDICT_FAIL_PREFIX = "PACKUPDATER_CONFIRM_FAIL";

    static final Color BACKGROUND = new Color(26, 23, 38);
    static final Color SURFACE = new Color(39, 34, 55);
    static final Color BORDER = new Color(74, 62, 107);
    static final Color ACCENT = new Color(189, 161, 255);
    static final Color ACCENT_HOVER = new Color(208, 186, 255);
    static final Color SECONDARY_BG = new Color(53, 45, 77);
    static final Color SECONDARY_HOVER = new Color(70, 59, 102);
    static final Color TEXT = new Color(241, 236, 255);
    static final Color MUTED = new Color(185, 175, 207);

    private final CountDownLatch latch = new CountDownLatch(1);
    private final AtomicReference<String> verdict = new AtomicReference<>(VERDICT_SKIP);
    private JFrame frame;

    private UpdateConfirmationDialog() {}

    public static void main(String[] args) {
        String packName = args.length > 0 ? args[0] : "";
        String packVersion = args.length > 1 ? args[1] : "";
        boolean firstInstall = args.length > 2 && Boolean.parseBoolean(args[2]);
        System.out.println(prompt(packName, packVersion, firstInstall));
        System.exit(0);
    }

    /**
     * Displays the confirmation dialog and blocks until the player chooses Update Now or Skip (or
     * closes the window). Returns a single-line verdict string.
     */
    public static String prompt(String packName, String packVersion) {
        return prompt(packName, packVersion, false);
    }

    /**
     * Displays the confirmation dialog for either an initial pack installation or an update and
     * blocks until the player confirms or skips. Returns a single-line verdict string.
     */
    public static String prompt(String packName, String packVersion, boolean firstInstall) {
        UpdateConfirmationDialog dialog = new UpdateConfirmationDialog();
        return dialog.showAndWait(packName, packVersion, firstInstall);
    }

    static String windowTitle(String packName, boolean firstInstall) {
        String safeName = packName == null ? "" : packName.trim();
        String suffix = firstInstall ? "Install Modpack" : "Modpack Update Available!";
        return safeName.isEmpty() ? suffix : safeName + " \u2014 " + suffix;
    }

    static String headingText(boolean firstInstall) {
        return firstInstall ? "Install Modpack?" : "Modpack Update Available!";
    }

    static String primaryMessage(boolean firstInstall) {
        return firstInstall
                ? "This modpack has not been installed yet."
                : "A new version of your modpack is available.";
    }

    static String secondaryMessage(boolean firstInstall) {
        return firstInstall
                ? "Would you like to install the modpack before launching Minecraft?"
                : "Would you like to install the updates before launching Minecraft?";
    }

    static String confirmButtonText(boolean firstInstall) {
        return firstInstall ? "Install Now" : "Update Now";
    }

    private String showAndWait(String packName, String packVersion, boolean firstInstall) {
        try {
            EventQueue.invokeAndWait(() -> buildAndShow(packName, packVersion, firstInstall));
            latch.await();
            return verdict.get();
        } catch (Throwable t) {
            Throwable root = t.getCause() != null ? t.getCause() : t;
            String message = root.getMessage();
            if (message == null || message.isBlank()) {
                message = root.getClass().getName();
            }
            message = message.replace('\n', ' ').replace('\r', ' ');
            return VERDICT_FAIL_PREFIX + " " + root.getClass().getName() + " " + message;
        } finally {
            disposeFrame();
        }
    }

    private void buildAndShow(String packName, String packVersion, boolean firstInstall) {
        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Exception ignored) {
            // Fall back to default Swing L&F if cross-platform L&F is unavailable.
        }

        String safeName = packName == null ? "" : packName.trim();
        String safeVersion = packVersion == null ? "" : packVersion.trim();

        JFrame window = new JFrame(windowTitle(safeName, firstInstall));
        this.frame = window;
        window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        window.addWindowListener(this);
        window.setResizable(false);
        window.setAlwaysOnTop(true);

        BufferedImage icon = createBadgeIcon(64, firstInstall);
        window.setIconImage(icon);

        JPanel root = new JPanel(new BorderLayout(0, 18));
        root.setBackground(BACKGROUND);
        root.setBorder(BorderFactory.createEmptyBorder(24, 26, 22, 26));

        // Header
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);

        JLabel logoLabel = new JLabel(new ImageIcon(createBadgeIcon(52, firstInstall)));
        logoLabel.setPreferredSize(new Dimension(52, 52));
        header.add(logoLabel, BorderLayout.WEST);

        JPanel titleBox = new JPanel();
        titleBox.setOpaque(false);
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));

        JLabel brandLabel = new JLabel("PACKUPDATER");
        brandLabel.setForeground(ACCENT);
        brandLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        titleBox.add(brandLabel);
        titleBox.add(Box.createVerticalStrut(3));

        JLabel headingLabel = new JLabel(headingText(firstInstall));
        headingLabel.setForeground(TEXT);
        headingLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
        titleBox.add(headingLabel);

        if (!safeName.isEmpty()) {
            titleBox.add(Box.createVerticalStrut(3));
            String packDetail = safeVersion.isEmpty() ? safeName : safeName + " (" + safeVersion + ")";
            JLabel packLabel = new JLabel(packDetail);
            packLabel.setForeground(MUTED);
            packLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            titleBox.add(packLabel);
        }

        header.add(titleBox, BorderLayout.CENTER);
        root.add(header, BorderLayout.NORTH);

        // Message card
        JPanel card = new JPanel();
        card.setBackground(SURFACE);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER, 1),
                BorderFactory.createEmptyBorder(16, 18, 16, 18)));

        JLabel line1 = new JLabel(primaryMessage(firstInstall));
        line1.setForeground(TEXT);
        line1.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        card.add(line1);
        card.add(Box.createVerticalStrut(8));

        JLabel line2 = new JLabel(secondaryMessage(firstInstall));
        line2.setForeground(MUTED);
        line2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        card.add(line2);

        root.add(card, BorderLayout.CENTER);

        // Buttons
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        JButton skipButton = createStyledButton("Skip", SECONDARY_BG, SECONDARY_HOVER, TEXT, false);
        skipButton.setName("skipButton");
        skipButton.addActionListener(e -> finish(VERDICT_SKIP));

        JButton updateButton =
                createStyledButton(confirmButtonText(firstInstall), ACCENT, ACCENT_HOVER, BACKGROUND, true);
        updateButton.setName("updateNowButton");
        updateButton.addActionListener(e -> finish(VERDICT_UPDATE));

        footer.add(skipButton);
        footer.add(updateButton);
        root.add(footer, BorderLayout.SOUTH);

        window.setContentPane(root);
        window.getRootPane().setDefaultButton(updateButton);
        window.getRootPane().registerKeyboardAction(
                e -> finish(VERDICT_SKIP),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        window.pack();
        Dimension size = window.getSize();
        if (size.width < 500) {
            window.setSize(500, size.height);
        }
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        window.toFront();
        window.requestFocus();
    }

    private static JButton createStyledButton(
            String text, Color normalBg, Color hoverBg, Color fg, boolean bold) {
        JButton button = new JButton(text);
        button.setUI(new BasicButtonUI());
        button.setOpaque(true);
        button.setBackground(normalBg);
        button.setForeground(fg);
        button.setFocusPainted(false);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setFont(new Font(Font.SANS_SERIF, bold ? Font.BOLD : Font.PLAIN, 13));
        button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(bold ? ACCENT : BORDER, 1),
                BorderFactory.createEmptyBorder(9, 18, 9, 18)));
        button.getModel().addChangeListener(e ->
                button.setBackground(button.getModel().isRollover() ? hoverBg : normalBg));
        return button;
    }

    private static BufferedImage createBadgeIcon(int size, boolean firstInstall) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int pad = Math.max(2, size / 16);
        int box = size - pad * 2;
        int arc = Math.max(8, size / 4);

        g.setPaint(new GradientPaint(0, 0, SURFACE, size, size, new Color(81, 65, 118)));
        g.fillRoundRect(pad, pad, box, box, arc, arc);

        g.setColor(ACCENT);
        g.setStroke(new BasicStroke(Math.max(1.5f, size / 24f)));
        g.drawRoundRect(pad, pad, box, box, arc, arc);

        float cx = size / 2f;
        float top = size * 0.27f;
        float bottom = size * 0.72f;
        float wing = size * 0.19f;
        float stroke = Math.max(2.5f, size / 11f);
        g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(Math.round(cx), Math.round(bottom), Math.round(cx), Math.round(top));
        if (firstInstall) {
            // Downward install arrow
            g.drawLine(Math.round(cx - wing), Math.round(bottom - wing), Math.round(cx), Math.round(bottom));
            g.drawLine(Math.round(cx + wing), Math.round(bottom - wing), Math.round(cx), Math.round(bottom));
        } else {
            // Upward update arrow
            g.drawLine(Math.round(cx - wing), Math.round(top + wing), Math.round(cx), Math.round(top));
            g.drawLine(Math.round(cx + wing), Math.round(top + wing), Math.round(cx), Math.round(top));
        }

        g.dispose();
        return img;
    }

    private void finish(String chosen) {
        verdict.set(chosen);
        latch.countDown();
    }

    private void disposeFrame() {
        JFrame window = this.frame;
        if (window != null) {
            try {
                EventQueue.invokeLater(window::dispose);
            } catch (Throwable ignored) {
                // Best-effort cleanup on exit.
            }
        }
    }

    @Override
    public void windowClosing(WindowEvent e) {
        finish(VERDICT_SKIP);
    }

    @Override
    public void windowOpened(WindowEvent e) {}

    @Override
    public void windowClosed(WindowEvent e) {
        latch.countDown();
    }

    @Override
    public void windowIconified(WindowEvent e) {}

    @Override
    public void windowDeiconified(WindowEvent e) {}

    @Override
    public void windowActivated(WindowEvent e) {}

    @Override
    public void windowDeactivated(WindowEvent e) {}
}
