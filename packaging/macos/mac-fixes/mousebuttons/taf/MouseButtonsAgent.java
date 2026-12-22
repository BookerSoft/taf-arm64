package taf;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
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
 * mod test tab. It opens taf-input.exe --settings (mouse button mapping, Cmd+P = Pause) under the client's wine.
 * Loaded through META-INF/spring.factories when this jar sits in the client's lib folder (no -javaagent: the client
 * refuses unknown agents); the client itself is not modified.
 */
public final class MouseButtonsAgent implements ApplicationListener<ApplicationEvent> {
    private static volatile boolean started;
    private static final String BUTTON_ID = "tafMouseButtonsButton";
    private static final File HELPER = new File(System.getProperty("user.home"),
            ".taforever/mac-fixes/pausekey/taf-input.exe");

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

    /**
     * The mice macOS sees, as "Product (Transport);...": HID devices with usage page 1 (generic desktop), usage 2
     * (mouse), from ioreg. Empty if none or ioreg fails. Wine only sees one combined pointer, so the name has to come
     * from here.
     */
    static String detectMice() {
        try {
            Process p = new ProcessBuilder("/usr/sbin/ioreg", "-r", "-c", "IOHIDDevice", "-d", "1")
                    .redirectErrorStream(true).start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); return ""; }
            return parseMice(new String(out, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return "";
        }
    }

    static String parseMice(String ioreg) {
        Set<String> mice = new LinkedHashSet<>();
        for (String block : ioreg.split("\\+-o ")) {
            if (!block.matches("(?s).*\"PrimaryUsagePage\" = 1\\b.*") || !block.matches("(?s).*\"PrimaryUsage\" = 2\\b.*")) continue;
            String product = value(block, "Product");
            if (product == null || product.isBlank()) continue;
            String transport = value(block, "Transport");
            mice.add(transport == null || transport.isBlank() ? product : product + " (" + transport + ")");
        }
        return String.join(";", mice);
    }

    private static String value(String block, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\" = \"([^\"]*)\"").matcher(block);
        return m.find() ? m.group(1) : null;
    }

    private static void openSettings() {
        String wine = System.getProperty("taf.wineCommand");
        if (wine == null || !new File(wine).canExecute() || !HELPER.isFile()) {
            Alert a = new Alert(Alert.AlertType.WARNING,
                    "The mouse button helper isn't installed.\n\nExpected " + HELPER + "\nwith wine at " + wine);
            a.setHeaderText("Mouse buttons");
            a.show();
            return;
        }
        try {
            List<String> cmd = List.of(wine, HELPER.getAbsolutePath(), "--settings");
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(HELPER.getParentFile());
            Map<String, String> env = pb.environment();
            env.put("WINEMSYNC", "1");                 // the client starts wine with msync
            env.put("TAF_MICE", detectMice());         // shown at the top of the settings window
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
