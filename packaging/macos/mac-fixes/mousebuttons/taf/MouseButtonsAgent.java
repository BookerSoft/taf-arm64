package taf;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.layout.Pane;
import javafx.stage.Window;

import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;

/**
 * Spring listener for the TA Forever client (Mac): adds a "Mouse buttons…" button next to "Wine settings" on the
 * mod test tab. It opens a Mouse buttons window: the mice macOS sees, a live button test, the mapping (taf-input.ini),
 * Cmd+P = Pause, and the native Mac remapper (TA Mouse Remap.app) for buttons wine never gets.
 * Loaded through META-INF/spring.factories when this jar sits in the client's lib folder (no -javaagent: the client
 * refuses unknown agents); the client itself is not modified.
 */
public final class MouseButtonsAgent implements ApplicationListener<ApplicationEvent> {
    private static volatile boolean started;
    private static final String BUTTON_ID = "tafMouseButtonsButton";
    private static final File HELPER = new File(
            System.getProperty("taf.dataDir", System.getProperty("user.home") + "/.taforever"), "mac-fixes/pausekey/taf-input.exe");

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (started) return;
        synchronized (MouseButtonsAgent.class) { if (started) return; started = true; }
        System.err.println("taf-mousebuttons: loaded");
        Thread t = new Thread(MouseButtonsAgent::watch, "taf-mousebuttons-agent");
        t.setDaemon(true);
        t.start();
    }

    private static void watch() {
        while (true) {
            try {
                Thread.sleep(2000);
                Platform.runLater(MouseButtonsAgent::inject);
            } catch (IllegalStateException notStartedYet) {
                // JavaFX toolkit not up yet
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void inject() {
        for (Window w : new ArrayList<>(Window.getWindows())) {
            if (w.getScene() == null || w.getScene().getRoot() == null) continue;
            Node anchor = w.getScene().getRoot().lookup("#wineSettingsButton");
            if (anchor == null || !(anchor.getParent() instanceof Pane)) continue;
            Pane row = (Pane) anchor.getParent();
            if (row.lookup("#" + BUTTON_ID) != null) continue;
            Button b = new Button("Mouse buttons…");
            b.setId(BUTTON_ID);
            b.setMnemonicParsing(false);
            b.setOnAction(e -> openSettings());
            row.getChildren().add(row.getChildren().indexOf(anchor) + 1, b);
            System.err.println("taf-mousebuttons: added Mouse buttons button");
        }
    }

    // ------------------------------------------------------------------ Mouse buttons window (native JavaFX)

    private static final File PK_DIR = HELPER.getParentFile();
    private static final File INI = new File(PK_DIR, "taf-input.ini");
    private static final File STATUS = new File(PK_DIR, "mousemap.status");
    private static final String[] KEYS = { "middle", "x1", "x2", "x1_left", "x1_right", "x2_left", "x2_right" };
    private static final String[] LABELS = { "Middle click (wheel press)", "Back side button (4)", "Forward side button (5)",
            "Back (4) + left click", "Back (4) + right click", "Forward (5) + left click", "Forward (5) + right click" };
    private static final List<String> CHOICES = List.of("none", "pause", "escape", "enter", "space", "tab", "shift",
            "ctrl", "alt", "a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m", "n", "o", "p", "q", "r",
            "s", "t", "u", "v", "w", "x", "y", "z", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "f1", "f2",
            "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12", "home", "end", "pageup", "pagedown",
            "insert", "delete", "plus", "minus", "shift+x", "ctrl+b", "ctrl+c", "ctrl+1", "ctrl+2", "ctrl+3",
            "ctrl+4", "ctrl+5", "alt+1", "alt+2", "alt+3", "alt+4", "alt+5");
    private static final java.util.Set<String> KEY_NAMES = new java.util.HashSet<>(List.of("pause", "escape", "esc",
            "enter", "return", "space", "tab", "backspace", "delete", "insert", "home", "end", "pageup", "pagedown",
            "up", "down", "left", "right", "shift", "ctrl", "control", "alt", "win", "cmd", "plus", "minus",
            "numplus", "numminus", "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12"));
    private static javafx.stage.Stage stage;

    /** Resources/ of the running app: the launcher starts the client in Resources/app. */
    private static File remapperApp() {
        File res = new File(System.getProperty("user.dir")).getParentFile();
        return new File(res, "mac-fixes/TA Mouse Remap.app");
    }

    static boolean validCombo(String v) {
        String t = v == null ? "" : v.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.isEmpty() || t.equals("none")) return true;
        for (String part : t.split("\\+", -1)) {
            String k = part.trim();
            if (k.isEmpty()) continue;   // "ctrl++" -> ctrl+plus
            if (!KEY_NAMES.contains(k) && !(k.length() == 1 && Character.isLetterOrDigit(k.charAt(0)))) return false;
        }
        return true;
    }

    /** taf-input.ini as sections of key=value, in file order (the format GetPrivateProfileString reads). */
    static Map<String, Map<String, String>> readIni(File f) {
        Map<String, Map<String, String>> ini = new java.util.LinkedHashMap<>();
        Map<String, String> cur = null;
        try {
            for (String raw : java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
                if (line.startsWith("[") && line.endsWith("]")) {
                    cur = ini.computeIfAbsent(line.substring(1, line.length() - 1).trim().toLowerCase(java.util.Locale.ROOT),
                            k -> new java.util.LinkedHashMap<>());
                } else if (cur != null && line.contains("=")) {
                    int eq = line.indexOf('=');
                    cur.put(line.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT), line.substring(eq + 1).trim());
                }
            }
        } catch (java.io.IOException ignored) {
        }
        return ini;
    }

    static void writeIni(File f, Map<String, Map<String, String>> ini) throws java.io.IOException {
        StringBuilder b = new StringBuilder();
        ini.forEach((section, values) -> {
            b.append('[').append(section).append("]\r\n");
            values.forEach((k, v) -> b.append(k).append('=').append(v).append("\r\n"));
        });
        java.nio.file.Files.writeString(f.toPath(), b.toString(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> readStatus() {
        Map<String, String> m = new java.util.HashMap<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(STATUS.toPath(), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) m.put(line.substring(0, eq), line.substring(eq + 1));
            }
        } catch (java.io.IOException ignored) {
        }
        return m;
    }

    private static String remapperState() {
        Map<String, String> st = readStatus();
        long age;
        try { age = System.currentTimeMillis() / 1000 - Long.parseLong(st.getOrDefault("time", "0")); }
        catch (NumberFormatException e) { age = Long.MAX_VALUE; }
        if (age > 10) return "Mac remapper: not running.";
        if (!"1".equals(st.get("trusted")))
            return "Mac remapper: waiting for permission. Allow \"TA Mouse Remap\" under Privacy & Security > Accessibility.";
        if (!"1".equals(st.get("tap"))) return "Mac remapper: allowed, starting…";
        return "Mac remapper: running" + ("1".equals(st.get("enabled")) ? "" : " (turned off)")
                + ". Last button it saw: " + st.getOrDefault("last", "none") + ".";
    }

    private static void startRemapper() {
        File app = remapperApp();
        if (!app.isDirectory()) return;
        try {
            new ProcessBuilder("/usr/bin/open", "-g", "-j", app.getAbsolutePath(), "--args", "--ini", INI.getAbsolutePath(),
                    "--parent-pid", String.valueOf(ProcessHandle.current().pid()))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (java.io.IOException e) {
            System.err.println("taf-mousebuttons: could not start the remapper: " + e);
        }
    }

    private static String listMice() {
        File lister = new File(PK_DIR, "list-mice.sh");
        if (!lister.canExecute()) return "";
        try {
            Process p = new ProcessBuilder(lister.getAbsolutePath()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor(5, TimeUnit.SECONDS);
            return out;
        } catch (Exception e) {
            return "";
        }
    }

    private static void openSettings() {
        if (stage != null) { stage.show(); stage.toFront(); return; }
        javafx.scene.layout.VBox root = new javafx.scene.layout.VBox(10);
        root.setPadding(new javafx.geometry.Insets(14));

        String mice = listMice();
        javafx.scene.control.Label miceLabel = new javafx.scene.control.Label(mice.isEmpty()
                ? "Mouse: macOS lists no mouse (trackpad only?)" : "Mouse: " + mice.replace("\n", "; "));
        miceLabel.setWrapText(true);

        // Live test: JavaFX gets the buttons exactly as macOS hands them to apps.
        String[] testNames = { "Left", "Right", "Middle", "Back (4)", "Forward (5)" };
        javafx.scene.control.Label[] seen = new javafx.scene.control.Label[testNames.length];
        javafx.scene.layout.HBox seenRow = new javafx.scene.layout.HBox(14);
        for (int i = 0; i < testNames.length; i++) {
            seen[i] = new javafx.scene.control.Label(testNames[i] + ": -");
            seenRow.getChildren().add(seen[i]);
        }
        javafx.scene.control.Label testArea = new javafx.scene.control.Label("Press each mouse button here");
        testArea.setMinSize(520, 70);
        testArea.setAlignment(javafx.geometry.Pos.CENTER);
        testArea.setStyle("-fx-border-color: -fx-accent; -fx-border-width: 1; -fx-border-style: dashed;");
        javafx.scene.control.Label hint = new javafx.scene.control.Label(
                "A button that stays at \"-\" never reaches any app: the mouse lacks it, or macOS or the mouse's own "
                        + "software (Mission Control shortcuts, Logi Options+, ...) takes it first.");
        hint.setWrapText(true);
        testArea.setOnMousePressed(e -> {
            int i = switch (e.getButton()) {
                case PRIMARY -> 0; case SECONDARY -> 1; case MIDDLE -> 2; case BACK -> 3; case FORWARD -> 4; default -> -1;
            };
            if (i >= 0) { seen[i].setText(testNames[i] + ": OK"); testArea.setText("Got: " + testNames[i]); }
        });

        Map<String, Map<String, String>> ini = readIni(INI);
        Map<String, String> mouse = ini.getOrDefault("mouse", Map.of());
        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(10); grid.setVgap(6);
        List<javafx.scene.control.ComboBox<String>> combos = new ArrayList<>();
        for (int i = 0; i < KEYS.length; i++) {
            javafx.scene.control.ComboBox<String> c = new javafx.scene.control.ComboBox<>(
                    javafx.collections.FXCollections.observableArrayList(CHOICES));
            c.setEditable(true);
            c.setValue(mouse.getOrDefault(KEYS[i], "none"));
            c.setPrefWidth(200);
            combos.add(c);
            grid.addRow(i, new javafx.scene.control.Label(LABELS[i]), c);
        }

        javafx.scene.control.CheckBox nativeBox = new javafx.scene.control.CheckBox(
                "Remap on the Mac itself (for buttons wine doesn't get, e.g. the middle click)");
        nativeBox.setSelected("1".equals(ini.getOrDefault("native", Map.of()).get("enabled")));
        javafx.scene.control.CheckBox cmdP = new javafx.scene.control.CheckBox("Cmd+P = Pause");
        cmdP.setSelected(!"0".equals(ini.getOrDefault("keys", Map.of()).get("cmd_p_pause")));
        javafx.scene.control.Label state = new javafx.scene.control.Label(remapperState());
        state.setWrapText(true);
        Button access = new Button("Open Accessibility settings");
        access.setOnAction(e -> {
            try {
                new ProcessBuilder("/usr/bin/open",
                        "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility").start();
            } catch (java.io.IOException ignored) {
            }
        });
        javafx.scene.layout.HBox nativeRow = new javafx.scene.layout.HBox(10, access);
        javafx.animation.Timeline poll = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
                javafx.util.Duration.seconds(2), e -> state.setText(remapperState())));
        poll.setCycleCount(javafx.animation.Animation.INDEFINITE);
        poll.play();

        javafx.scene.control.Label saved = new javafx.scene.control.Label();
        Button save = new Button("Save");
        save.setDefaultButton(true);
        save.setOnAction(e -> {
            for (int i = 0; i < KEYS.length; i++) {
                String v = combos.get(i).getEditor().getText();
                if (!validCombo(v)) {
                    saved.setText("\"" + v + "\" isn't a key I know for " + LABELS[i] + ". Use names like s, pause, f5, ctrl+b.");
                    return;
                }
            }
            Map<String, Map<String, String>> out = readIni(INI);
            Map<String, String> m = out.computeIfAbsent("mouse", k -> new java.util.LinkedHashMap<>());
            for (int i = 0; i < KEYS.length; i++) {
                String v = combos.get(i).getEditor().getText().trim();
                m.put(KEYS[i], v.isEmpty() ? "none" : v);
            }
            out.computeIfAbsent("keys", k -> new java.util.LinkedHashMap<>()).put("cmd_p_pause", cmdP.isSelected() ? "1" : "0");
            out.computeIfAbsent("native", k -> new java.util.LinkedHashMap<>()).put("enabled", nativeBox.isSelected() ? "1" : "0");
            try {
                PK_DIR.mkdirs();
                writeIni(INI, out);
                if (nativeBox.isSelected()) startRemapper();
                saved.setText("Saved. Takes effect right away.");
            } catch (java.io.IOException ex) {
                saved.setText("Couldn't save: " + ex.getMessage());
            }
        });
        Button wineWindow = new Button("Wine helper window…");
        wineWindow.setOnAction(e -> openWineSettings());
        Button close = new Button("Close");
        close.setCancelButton(true);
        close.setOnAction(e -> stage.hide());
        javafx.scene.layout.HBox buttons = new javafx.scene.layout.HBox(10, save, wineWindow, close);

        root.getChildren().addAll(miceLabel, new javafx.scene.control.Separator(), testArea, seenRow, hint,
                new javafx.scene.control.Separator(),
                new javafx.scene.control.Label("Key each button sends in Total Annihilation (combos like ctrl+b work; \"none\" = normal button):"),
                grid, cmdP, new javafx.scene.control.Separator(), nativeBox, state, nativeRow, saved, buttons);
        stage = new javafx.stage.Stage();
        stage.setTitle("Mouse buttons");
        stage.setScene(new javafx.scene.Scene(new javafx.scene.control.ScrollPane(root), 600, 720));
        stage.setOnHidden(e -> { poll.stop(); stage = null; });
        stage.show();
    }

    /** The helper's own window inside wine (shows what wine itself receives). */
    private static void openWineSettings() {
        String wine = System.getProperty("taf.wineCommand");
        if (wine == null || !new File(wine).canExecute() || !HELPER.isFile()) {
            Alert a = new Alert(Alert.AlertType.WARNING,
                    "The mouse button helper isn't installed.\n\nExpected " + HELPER + "\nwith wine at " + wine);
            a.setHeaderText("Mouse buttons");
            a.show();
            return;
        }
        try {
            // the mice macOS sees, shown in the settings window (wine itself only knows its own virtual mouse)
            File lister = new File(HELPER.getParentFile(), "list-mice.sh");
            if (lister.canExecute()) {
                new ProcessBuilder(lister.getAbsolutePath())
                        .redirectOutput(new File(HELPER.getParentFile(), "mice.txt"))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start().waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            List<String> cmd = List.of(wine, HELPER.getAbsolutePath(), "--settings");
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(HELPER.getParentFile());
            Map<String, String> env = pb.environment();
            env.put("WINEMSYNC", "1");                 // the client starts wine with msync
            env.putIfAbsent("WINEDEBUG", "-all");
            pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.start();
        } catch (Exception ex) {
            Alert a = new Alert(Alert.AlertType.ERROR, "Couldn't open the mouse button settings:\n" + ex);
            a.setHeaderText("Mouse buttons");
            a.show();
        }
    }
}
