package com.faforever.client.modtest;

import com.faforever.client.fa.WineCommand;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "Set up Wine" (Linux/macOS): prepares the client's wine prefix the way the macOS launcher's first run does, each
 * step skipped when it is already done: create the prefix, Microsoft DirectPlay (bundled winetricks), the cnc-ddraw
 * override for TotalA.exe, and the DirectPlay lobby registration of each installed mod. Shows a live log (also saved
 * to the log directory) and can be cancelled.
 */
@Slf4j
final class WineSetupWindow {

  /** Registers one mod's DirectPlay lobby entry; returns the exit code. */
  interface DplayRegistrar {
    int register(String mod) throws IOException, InterruptedException;
  }

  private final Path prefix;
  private final List<String> mods;
  private final DplayRegistrar registrar;
  private final Path logFile;
  private final Runnable onFinished;
  private final Stage stage = new Stage();
  private final TextArea logArea = new TextArea();
  private final Label stepLabel = new Label("Ready.");
  private final Button cancel = new Button("Cancel");
  private final AtomicBoolean cancelled = new AtomicBoolean();
  private volatile Process current;
  private PrintWriter logWriter;
  private boolean running;

  WineSetupWindow(Window owner, Path prefix, List<String> mods, DplayRegistrar registrar, Path logFile,
                  Runnable onFinished) {
    this.prefix = prefix;
    this.mods = mods;
    this.registrar = registrar;
    this.logFile = logFile;
    this.onFinished = onFinished;
    stage.initOwner(owner);
    stage.setTitle("Set up Wine: " + prefix);
    logArea.setEditable(false);
    logArea.setWrapText(true);
    logArea.setStyle("-fx-font-family: monospace;");
    VBox.setVgrow(logArea, Priority.ALWAYS);
    stepLabel.setStyle("-fx-font-weight: bold;");
    cancel.setOnAction(e -> cancelOrClose());
    stage.setOnCloseRequest(e -> cancelled.set(true));
    HBox buttons = new HBox(cancel);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    VBox root = new VBox(8, stepLabel, logArea, buttons);
    root.setPadding(new Insets(12));
    stage.setScene(new Scene(root, 720, 480));
  }

  /** The bundled winetricks (-Dtaf.winetricks, set by the macOS launcher), else one on PATH or from Homebrew. */
  static Optional<Path> findWinetricks() {
    List<Path> candidates = new ArrayList<>();
    String bundled = System.getProperty("taf.winetricks");
    if (bundled != null && !bundled.isBlank()) {
      candidates.add(Path.of(bundled));
    }
    for (String dir : System.getenv().getOrDefault("PATH", "").split(":")) {
      if (!dir.isBlank()) {
        candidates.add(Path.of(dir, "winetricks"));
      }
    }
    candidates.add(Path.of("/opt/homebrew/bin/winetricks"));
    candidates.add(Path.of("/usr/local/bin/winetricks"));
    candidates.add(Path.of("/usr/bin/winetricks"));
    return candidates.stream().filter(Files::isExecutable).findFirst();
  }

  /** Whether a wineserver is up, i.e. wine programs (a game, dplaysvr.exe, ...) are still running. */
  static boolean wineRunning() {
    return ProcessHandle.allProcesses()
        .map(p -> p.info().command().orElse(""))
        .anyMatch(cmd -> cmd.endsWith("/wineserver") || cmd.endsWith("wineserver64"));
  }

  static boolean prefixExists(Path prefix) {
    return Files.isRegularFile(prefix.resolve("system.reg"));
  }

  /** Same test as the launcher: wine's builtin dplayx carries "Wine builtin DLL" at offset 0x40. */
  static boolean nativeDirectPlay(Path prefix) {
    Path dplayx = prefix.resolve("drive_c/windows/syswow64/dplayx.dll");
    if (!Files.isRegularFile(dplayx)) {
      return false;
    }
    try (InputStream in = Files.newInputStream(dplayx)) {
      byte[] header = in.readNBytes(80);
      return header.length >= 80 && !new String(header, 64, 16, StandardCharsets.US_ASCII).equals("Wine builtin DLL");
    } catch (IOException e) {
      return false;
    }
  }

  void show() {
    stage.show();
    stage.toFront();
    if (wineRunning() && !nativeDirectPlay(prefix)) {
      ButtonType stop = new ButtonType("Stop all Wine programs", ButtonBar.ButtonData.YES);
      ButtonType anyway = new ButtonType("Continue anyway", ButtonBar.ButtonData.NO);
      Alert ask = new Alert(Alert.AlertType.WARNING, "Wine programs are running (for example dplaysvr.exe from the "
          + "last game). winetricks waits until they all exit, so the setup would hang.\n\nStop them now? A running "
          + "game is ended too.", stop, anyway, ButtonType.CANCEL);
      ask.initOwner(stage);
      ButtonType answer = ask.showAndWait().orElse(ButtonType.CANCEL);
      if (answer == ButtonType.CANCEL) {
        stage.close();
        return;
      }
      start(answer == stop);
      return;
    }
    start(false);
  }

  private void start(boolean stopWineFirst) {
    running = true;
    try {
      Files.createDirectories(logFile.getParent());
      logWriter = new PrintWriter(Files.newBufferedWriter(logFile, StandardCharsets.UTF_8), true);
    } catch (IOException e) {
      log.warn("Wine setup: cannot write {}", logFile, e);
    }
    Thread thread = new Thread(() -> {
      boolean ok = false;
      try {
        ok = run(stopWineFirst);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (IOException | RuntimeException e) {
        line("ERROR: " + e.getMessage());
        log.warn("Wine setup failed", e);
      }
      boolean success = ok;
      line(cancelled.get() ? "Cancelled." : success ? "Done." : "Finished with problems; see above.");
      line("Log: " + logFile);
      if (logWriter != null) {
        logWriter.close();
      }
      Platform.runLater(() -> {
        running = false;
        step(cancelled.get() ? "Cancelled." : success ? "Wine is set up." : "Wine setup finished with problems.");
        cancel.setText("Close");
        onFinished.run();
      });
    }, "wine-setup");
    thread.setDaemon(true);
    thread.start();
  }

  private boolean run(boolean stopWineFirst) throws IOException, InterruptedException {
    List<String> wine = WineCommand.wine();
    Path wineBin = Path.of(wine.get(wine.size() - 1));
    Path wineserver = wineBin.resolveSibling("wineserver");
    boolean ok = true;
    line("Prefix: " + prefix);
    line("Wine: " + String.join(" ", wine));

    if (stopWineFirst) {
      step("Stopping wine programs…");
      exec(List.of(Files.isExecutable(wineserver) ? wineserver.toString() : "wineserver", "-k"), Map.of());
    }

    step("1/4 Wine prefix");
    if (prefixExists(prefix)) {
      line("✓ The prefix exists.");
    } else {
      line("Creating the prefix (wineboot -u)…");
      ok &= check(execWine(List.of("wineboot", "-u")) == 0 && prefixExists(prefix), "prefix created");
    }
    if (cancelled.get()) {
      return false;
    }

    step("2/4 Microsoft DirectPlay");
    if (nativeDirectPlay(prefix)) {
      line("✓ DirectPlay is already installed.");
    } else {
      Optional<Path> winetricks = findWinetricks();
      if (winetricks.isEmpty()) {
        line("✗ winetricks not found (install it, e.g. brew install winetricks cabextract, or your distribution's package).");
        ok = false;
      } else {
        line("Running " + winetricks.get() + " -q directplay…");
        String path = winetricks.get().getParent() + ":" + wineBin.getParent() + ":/opt/homebrew/bin:/usr/local/bin:"
            + System.getenv().getOrDefault("PATH", "/usr/bin:/bin");
        int exit = exec(List.of(winetricks.get().toString(), "-q", "directplay"), Map.of(
            "PATH", path,
            "WINE", wineBin.toString(),
            "WINESERVER", wineserver.toString()));
        ok &= check(exit == 0 && nativeDirectPlay(prefix), "DirectPlay installed");
      }
    }
    if (cancelled.get()) {
      return false;
    }

    step("3/4 cnc-ddraw override for TotalA.exe");
    if (CncDdraw.isOverrideSet(prefix)) {
      line("✓ ddraw=native,builtin is already set.");
    } else {
      int exit = execWine(List.of("reg", "add", "HKCU\\Software\\Wine\\AppDefaults\\TotalA.exe\\DllOverrides",
          "/v", "ddraw", "/t", "REG_SZ", "/d", "native,builtin", "/f"));
      ok &= check(exit == 0, "ddraw override set");
    }
    if (cancelled.get()) {
      return false;
    }

    step("4/4 DirectPlay lobby registration");
    if (mods.isEmpty()) {
      line("(no mod has an installation folder yet; use Set up… on a mod card, then run this again)");
    }
    for (String mod : mods) {
      if (cancelled.get()) {
        return false;
      }
      line("Registering " + mod + "…");
      ok &= check(registrar.register(mod) == 0, mod + " registered");
    }
    return ok;
  }

  private boolean check(boolean ok, String what) {
    line((ok ? "✓ " : "✗ ") + what + (ok ? "" : " — failed"));
    return ok;
  }

  private int execWine(List<String> arguments) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(WineCommand.wine());
    command.addAll(arguments);
    return exec(command, Map.of());
  }

  /** Runs a command with WINEPREFIX set, streaming its output into the log; returns the exit code. */
  private int exec(List<String> command, Map<String, String> env) throws IOException, InterruptedException {
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("WINEPREFIX", prefix.toString());
    builder.environment().put("WINEDEBUG", "-all");
    builder.environment().putAll(env);
    Process process = builder.start();
    current = process;
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
      String out;
      while ((out = reader.readLine()) != null) {
        // MoltenVK prints its device report on every wine start; keep the log readable
        if (!out.startsWith("[mvk-info]") && !out.startsWith("\t")) {
          line("  " + out);
        }
      }
    }
    int exit = process.waitFor();
    current = null;
    return exit;
  }

  private void step(String text) {
    Platform.runLater(() -> stepLabel.setText(text));
    if (!text.endsWith(".")) {
      line("== " + text);
    }
  }

  private void line(String text) {
    if (logWriter != null) {
      logWriter.println(text);
    }
    Platform.runLater(() -> logArea.appendText(text + "\n"));
  }

  private void cancelOrClose() {
    if (!running) {
      stage.close();
      return;
    }
    cancelled.set(true);
    Process process = current;
    if (process != null) {
      process.descendants().forEach(ProcessHandle::destroy);
      process.destroy();
    }
    step("Cancelling…");
  }

}
