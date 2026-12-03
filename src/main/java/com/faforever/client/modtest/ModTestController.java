package com.faforever.client.modtest;

import com.faforever.client.fa.HostPlatform;
import com.faforever.client.fa.TotalAnnihilationService;
import com.faforever.client.fa.WineCommand;
import com.faforever.client.fa.oa.OaInstallationService;
import com.faforever.client.fa.oa.OaInstallationService.InstalledOa;
import com.faforever.client.fa.oa.OaPolicy;
import com.faforever.client.fx.AbstractViewController;
import com.faforever.client.fx.JavaFxUtil;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.main.event.NavigateEvent;
import com.faforever.client.mod.FeaturedMod;
import com.faforever.client.mod.ModService;
import com.faforever.client.notification.ImmediateNotification;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.Severity;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.preferences.TotalAnnihilationPrefs;
import com.faforever.client.ui.preferences.event.GameDirectoryChooseEvent;
import com.faforever.client.update.ClientConfiguration.OaMod;
import com.google.common.eventbus.EventBus;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * "Mod Test" tab: for each featured mod, checks what a local launch needs (install, DLLs, wine, DirectPlay, Open
 * Annihilation) and starts the game on its own, without the lobby, so a mod can be tried without hosting.
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@Slf4j
@RequiredArgsConstructor
public class ModTestController extends AbstractViewController<Node> {

  private static final List<String> REQUIRED_DLLS = List.of("playx.dll", "draw.dll", "musi.dll");
  private static final String WINE_BUILTIN_MARKER = "Wine builtin DLL";

  private final ModService modService;
  private final PreferencesService preferencesService;
  private final TotalAnnihilationService totalAnnihilationService;
  private final OaInstallationService oaInstallationService;
  private final PlatformService platformService;
  private final EventBus eventBus;
  private final NotificationService notificationService;

  public VBox modTestRoot;
  public VBox rowsBox;
  public Label statusLabel;
  public Button recheckButton;
  public Button wineSettingsButton;
  public Button wineSetupButton;
  /** The cards from the last check, for Set up Wine's lobby registrations. */
  private volatile List<ModReport> lastReports = List.of();

  /** The last Mod Test log per mod, for "Open log". */
  private final Map<String, Path> lastLogs = new ConcurrentHashMap<>();
  private boolean checkedOnce;

  record Check(boolean ok, String text) {
  }

  record ModReport(String technicalName, String displayName, String engine, List<Check> checks, Path folder) {
  }

  @Override
  public Node getRoot() {
    return modTestRoot;
  }

  @Override
  protected void onDisplay(NavigateEvent navigateEvent) {
    if (!checkedOnce) {
      checkedOnce = true;
      recheck();
    }
  }

  /** Called by FXMLLoader: the wine settings only exist where games run through wine. */
  public void initialize() {
    boolean wine = HostPlatform.runsExeThroughWine();
    wineSettingsButton.setVisible(wine);
    wineSettingsButton.setManaged(wine);
    wineSetupButton.setVisible(wine);
    wineSetupButton.setManaged(wine);
  }

  /** Runs the prefix setup (DirectPlay, ddraw override, lobby registrations), then checks the mods again. */
  public void onWineSetup(ActionEvent event) {
    List<String> mods = lastReports.stream()
        .filter(r -> r.folder() != null && !r.engine().startsWith("Open"))
        .map(ModReport::technicalName)
        .toList();
    new WineSetupWindow(modTestRoot.getScene().getWindow(), winePrefix(), mods, totalAnnihilationService::registerDplay,
        preferencesService.getNewLogFile("winesetup", 0), this::recheck).show();
  }

  public void onWineSettings(ActionEvent event) {
    new WineSettingsWindow(modTestRoot.getScene().getWindow(), winePrefix(), message -> statusLabel.setText(message)).show();
  }

  public void onRecheck(ActionEvent event) {
    recheck();
  }

  private void recheck() {
    recheckButton.setDisable(true);
    statusLabel.setText("Checking…");
    modService.getFeaturedMods()
        .thenApplyAsync(mods -> mods.stream()
            .filter(FeaturedMod::isVisible)
            .map(mod -> check(mod.getTechnicalName(), mod.getDisplayName()))
            .toList())
        .whenComplete((reports, throwable) -> JavaFxUtil.runLater(() -> {
          recheckButton.setDisable(false);
          rowsBox.getChildren().clear();
          if (throwable != null) {
            log.warn("Mod Test: could not load the featured mods", throwable);
            statusLabel.setText("Could not load the game mods from the server: " + throwable.getMessage());
            return;
          }
          long problems = reports.stream().filter(r -> r.checks().stream().anyMatch(c -> !c.ok())).count();
          statusLabel.setText(reports.size() + " mods checked; " + (problems == 0 ? "all ready." : problems + " with problems."));
          lastReports = reports;
          reports.forEach(report -> rowsBox.getChildren().add(row(report)));
        }));
  }

  // ------------------------------------------------------------------ checks (off the FX thread)

  ModReport check(String mod, String displayName) {
    List<Check> checks = new ArrayList<>();
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(mod);
    Path exe = prefs.getInstalledExePath();
    Path folder = exe == null ? null : prefs.getInstalledPath();
    boolean oa = totalAnnihilationService.isOpenAnnihilation(mod);

    if (exe == null) {
      checks.add(new Check(false, "No installation folder set (use Set up…)"));
    } else if (!oa && !Files.isRegularFile(exe)) {
      checks.add(new Check(false, "Game executable missing: " + exe));
    } else if (!oa) {
      checks.add(new Check(true, "Game executable: " + exe));
    } else {
      checks.add(Files.isDirectory(folder)
          ? new Check(true, "Mod folder: " + folder)
          : new Check(false, "Mod folder missing: " + folder));
    }

    if (oa) {
      checks.addAll(checkOa(mod));
    } else {
      if (folder != null && Files.isDirectory(folder)) {
        checks.add(checkDlls(folder));
      }
      if (HostPlatform.runsExeThroughWine()) {
        checks.add(checkWine());
        checks.add(checkNativeDplay());
        checks.add(checkDplayRegistration(mod, folder));
        if (folder != null) {
          checks.add(checkCncDdraw(folder));
        }
      }
    }
    return new ModReport(mod, displayName == null ? mod : displayName, oa ? "Open Annihilation" : "Cavedog TA", checks, folder);
  }

  private Check checkDlls(Path folder) {
    List<String> present = new ArrayList<>();
    try (Stream<Path> files = Files.list(folder)) {
      files.forEach(f -> present.add(f.getFileName().toString().toLowerCase(Locale.ROOT)));
    } catch (IOException e) {
      return new Check(false, "Cannot read " + folder + ": " + e.getMessage());
    }
    List<String> missing = REQUIRED_DLLS.stream().filter(dll -> !present.contains(dll)).toList();
    return missing.isEmpty()
        ? new Check(true, "Required DLLs present (" + String.join(", ", REQUIRED_DLLS) + ")")
        : new Check(false, "Missing in the game folder: " + String.join(", ", missing));
  }

  private Check checkWine() {
    List<String> wine = WineCommand.wine();
    String first = wine.isEmpty() ? "wine" : wine.get(0);
    Path resolved = null;
    if (first.contains("/")) {
      resolved = Path.of(first);
    } else {
      String pathEnv = System.getenv().getOrDefault("PATH", "");
      for (String dir : pathEnv.split(":")) {
        Path candidate = Path.of(dir, first);
        if (Files.isExecutable(candidate)) {
          resolved = candidate;
          break;
        }
      }
    }
    return resolved != null && Files.isExecutable(resolved)
        ? new Check(true, "Wine: " + resolved)
        : new Check(false, "Wine not found (" + first + ")");
  }

  static Path winePrefix() {
    String prefix = System.getenv("WINEPREFIX");
    if (prefix != null && !prefix.isBlank()) {
      return Path.of(prefix);
    }
    return Path.of(System.getProperty("user.home"), HostPlatform.isMac() ? ".wine-taf" : ".wine");
  }

  private Check checkNativeDplay() {
    Path prefix = winePrefix();
    Path dplayx = prefix.resolve("drive_c/windows/syswow64/dplayx.dll");
    if (!Files.isRegularFile(dplayx)) {
      dplayx = prefix.resolve("drive_c/windows/system32/dplayx.dll");
    }
    if (!Files.isRegularFile(dplayx)) {
      return new Check(false, "No dplayx.dll in the wine prefix " + prefix);
    }
    try (InputStream in = Files.newInputStream(dplayx)) {
      byte[] header = in.readNBytes(80);
      boolean builtin = header.length >= 80
          && new String(header, 64, 16, StandardCharsets.US_ASCII).equals(WINE_BUILTIN_MARKER);
      return builtin
          ? new Check(false, "DirectPlay is wine's builtin in " + prefix + " (run: winetricks directplay)")
          : new Check(true, "Native DirectPlay installed in " + prefix);
    } catch (IOException e) {
      return new Check(false, "Cannot read " + dplayx + ": " + e.getMessage());
    }
  }

  /** Looks for the mod's "Total Annihilation Forever (MOD)" lobby registration in the prefix's system.reg. */
  private Check checkDplayRegistration(String mod, Path folder) {
    Path systemReg = winePrefix().resolve("system.reg");
    String key = "\\\\DirectPlay\\\\Applications\\\\Total Annihilation Forever (" + mod.toUpperCase(Locale.ROOT) + ")]";
    List<String> lines;
    try {
      lines = Files.readAllLines(systemReg, StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      return new Check(false, "Cannot read " + systemReg + ": " + e.getMessage());
    }
    String registeredPath = null;
    boolean found = false;
    for (String line : lines) {
      if (!found) {
        found = line.startsWith("[") && line.toUpperCase(Locale.ROOT).contains(key.toUpperCase(Locale.ROOT));
        continue;
      }
      if (line.isBlank() || line.startsWith("[")) {
        break;
      }
      if (line.startsWith("\"Path\"=\"")) {
        registeredPath = line.substring(8, line.length() - 1).replace("\\\\", "\\");
      }
    }
    if (!found) {
      return new Check(false, "No DirectPlay registration yet (use Register DirectPlay)");
    }
    if (folder != null && registeredPath != null
        && !registeredPath.equalsIgnoreCase(WineCommand.toWindowsPath(folder.toAbsolutePath()))) {
      return new Check(false, "DirectPlay registration points to " + registeredPath + ", not this folder (use Register DirectPlay)");
    }
    return new Check(true, "DirectPlay registration: " + registeredPath);
  }

  private Check checkCncDdraw(Path folder) {
    boolean dll = CncDdraw.isCncDdraw(folder.resolve("ddraw.dll"));
    boolean config = CncDdraw.findConfig(folder) != null;
    boolean override = CncDdraw.isOverrideSet(winePrefix());
    if (dll && config && override) {
      return new Check(true, "cnc-ddraw installed, and wine loads it for TotalA.exe (ddraw=native,builtin)");
    }
    List<String> problems = new ArrayList<>();
    if (!dll) {
      problems.add(Files.exists(folder.resolve("ddraw.dll")) ? "ddraw.dll is not cnc-ddraw" : "no ddraw.dll");
    }
    if (!config) {
      problems.add("no " + String.join(" or ", CncDdraw.CONFIG_EXES));
    }
    if (!override) {
      problems.add("wine override ddraw=native not set");
    }
    return new Check(false, "cnc-ddraw: " + String.join(", ", problems) + " (use cnc-ddraw config)");
  }

  private List<Check> checkOa(String mod) {
    List<Check> checks = new ArrayList<>();
    InstalledOa installed = oaInstallationService.findInstalled(mod);
    if (installed.exe() == null) {
      checks.add(new Check(false, "Open Annihilation is not installed (use Set up…)"));
      return checks;
    }
    checks.add(new Check(true, "Open Annihilation: " + installed.exe()));
    checks.add(installed.version() == null
        ? new Check(false, "Could not read the Open Annihilation version")
        : new Check(true, "Version " + installed.version()));
    OaMod policy = OaPolicy.forMod(preferencesService.getClientRemoteConfiguration(), mod).orElse(null);
    if (policy == null) {
      checks.add(new Check(false, "The server does not offer Open Annihilation for this mod"));
    } else if (installed.version() != null) {
      checks.add(OaPolicy.isVersionAllowed(policy, installed.version())
          ? new Check(true, "The server allows this version")
          : new Check(false, "The server does not allow version " + installed.version()));
    }
    return checks;
  }

  // ------------------------------------------------------------------ UI

  private Node row(ModReport report) {
    Label title = new Label(report.displayName() + "  (" + report.technicalName() + ")");
    title.setStyle("-fx-font-weight: bold; -fx-font-size: 1.15em;");
    Label engine = new Label(report.engine());
    engine.setStyle("-fx-opacity: 0.7;");
    HBox header = new HBox(10, title, engine);
    header.setAlignment(Pos.BASELINE_LEFT);

    VBox checks = new VBox(2);
    for (Check check : report.checks()) {
      Label label = new Label((check.ok() ? "✓  " : "✗  ") + check.text());
      label.setWrapText(true);
      label.setStyle(check.ok() ? "-fx-text-fill: #5cb85c;" : "-fx-text-fill: #e0605a;");
      checks.getChildren().add(label);
    }

    String mod = report.technicalName();
    Button launch = new Button("Launch offline");
    launch.setOnAction(e -> launch(mod, report.displayName()));
    launch.setDisable(report.folder() == null);
    Button register = new Button("Register DirectPlay");
    register.setOnAction(e -> register(mod, register));
    register.setDisable(report.folder() == null || !HostPlatform.runsExeThroughWine()
        || report.engine().startsWith("Open"));
    Button setUp = new Button("Set up…");
    setUp.setOnAction(e -> eventBus.post(new GameDirectoryChooseEvent(mod)));
    Button openFolder = new Button("Open folder");
    openFolder.setDisable(report.folder() == null);
    openFolder.setOnAction(e -> platformService.reveal(report.folder()));
    Button openLog = new Button("Open log");
    openLog.setOnAction(e -> openLog(mod));
    HBox actions = new HBox(8, launch, register, setUp, openFolder, openLog);
    Button cncConfig = new Button("cnc-ddraw config");
    cncConfig.setDisable(report.folder() == null || report.engine().startsWith("Open"));
    // On Linux/macOS cnc-ddraw's own config tool does not run under wine, so the client edits ddraw.ini itself
    cncConfig.setOnAction(e -> {
      if (HostPlatform.runsExeThroughWine()) {
        openCncDdrawSettings(mod, report.folder());
      } else {
        cncDdrawConfig(mod, report.folder(), cncConfig);
      }
    });
    actions.getChildren().add(cncConfig);
    actions.setAlignment(Pos.CENTER_LEFT);

    VBox box = new VBox(6, header, checks, actions);
    box.setStyle("-fx-padding: 10; -fx-border-color: rgba(128,128,128,0.35); -fx-border-radius: 4;");
    return box;
  }

  private void launch(String mod, String displayName) {
    statusLabel.setText("Starting " + displayName + "…");
    CompletableFuture.runAsync(() -> {
      Path logFile = preferencesService.getNewLogFile("modtest_" + mod, 0);
      lastLogs.put(mod, logFile);
      try {
        Process process = totalAnnihilationService.startModTest(mod, logFile);
        JavaFxUtil.runLater(() -> statusLabel.setText(displayName + " started; output goes to " + logFile));
        process.onExit().thenAccept(p -> JavaFxUtil.runLater(
            () -> statusLabel.setText(displayName + " exited with code " + p.exitValue() + " (log: " + logFile + ")")));
      } catch (IOException | RuntimeException e) {
        log.warn("Mod Test: could not start {}", mod, e);
        JavaFxUtil.runLater(() -> statusLabel.setText("Could not start " + displayName + ": " + e.getMessage()));
      }
    });
  }

  private void register(String mod, Button button) {
    button.setDisable(true);
    statusLabel.setText("Registering DirectPlay for " + mod + "…");
    CompletableFuture.supplyAsync(() -> {
      try {
        int exit = totalAnnihilationService.registerDplay(mod);
        // wine writes the registry to system.reg a few seconds after its last process exits
        TimeUnit.SECONDS.sleep(4);
        return "DirectPlay registration for " + mod + " finished (exit code " + exit + ").";
      } catch (IOException e) {
        return "DirectPlay registration for " + mod + " failed: " + e.getMessage();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return "DirectPlay registration for " + mod + " was interrupted.";
      }
    }).thenAccept(message -> JavaFxUtil.runLater(() -> {
      button.setDisable(false);
      recheck();
      statusLabel.setText(message);
    }));
  }

  /**
   * Opens cnc-ddraw's config tool through wine from the mod folder. Installs cnc-ddraw first only when the folder has
   * no config tool, and sets the prefix overrides it needs.
   */
  private void cncDdrawConfig(String mod, Path folder, Button button) {
    button.setDisable(true);
    statusLabel.setText("Opening cnc-ddraw config for " + mod + "…");
    CompletableFuture.runAsync(() -> {
      Path logFile = preferencesService.getNewLogFile("cncddraw_" + mod, 0);
      try {
        StringBuilder done = new StringBuilder();
        if (CncDdraw.findConfig(folder) == null) {
          CncDdraw.install(folder, preferencesService.getCacheDirectory().resolve("cnc-ddraw"));
          done.append("installed cnc-ddraw into ").append(folder).append("; ");
        }
        if (!CncDdraw.isOverrideSet(winePrefix())) {
          CncDdraw.setOverride();
          done.append("set ddraw=native,builtin for TotalA.exe; ");
        }
        Path configExe = CncDdraw.findConfig(folder);
        Process config = CncDdraw.openConfig(configExe, logFile);
        String opened = done + "opened " + configExe.getFileName() + " from " + folder + ".";
        JavaFxUtil.runLater(() -> statusLabel.setText(opened));
        config.onExit().thenAccept(p -> {
          if (p.exitValue() != 0) {
            reportCncDdrawFailure(mod, configExe.getFileName() + " exited with code " + p.exitValue(), logFile);
          }
        });
      } catch (IOException | RuntimeException e) {
        log.warn("Mod Test: cnc-ddraw config failed for {}", mod, e);
        reportCncDdrawFailure(mod, e.getMessage(), logFile);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        JavaFxUtil.runLater(() -> button.setDisable(false));
      }
    });
  }

  private void reportCncDdrawFailure(String mod, String problem, Path logFile) {
    JavaFxUtil.runLater(() -> {
      statusLabel.setText("cnc-ddraw config for " + mod + " failed: " + problem);
      notificationService.addNotification(new ImmediateNotification("cnc-ddraw config",
          "cnc-ddraw config for " + mod + " failed: " + problem + "\n\nLog: " + logFile, Severity.ERROR));
    });
  }

  /** Linux/macOS: the client's own cnc-ddraw settings page for the mod folder (see {@link CncDdrawSettingsWindow}). */
  private void openCncDdrawSettings(String mod, Path folder) {
    new CncDdrawSettingsWindow(modTestRoot.getScene().getWindow(), folder,
        preferencesService.getCacheDirectory().resolve("cnc-ddraw"), message -> statusLabel.setText(message)).show();
    if (!CncDdraw.isOverrideSet(winePrefix())) {
      CompletableFuture.runAsync(() -> {
        try {
          CncDdraw.setOverride();
          JavaFxUtil.runLater(() -> statusLabel.setText("Set ddraw=native,builtin for TotalA.exe, so wine loads cnc-ddraw."));
        } catch (IOException e) {
          log.warn("Mod Test: could not set the ddraw override", e);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      });
    }
  }

  private void openLog(String mod) {
    Path log = lastLogs.get(mod);
    if (log == null || !Files.exists(log)) {
      try (Stream<Path> files = Files.list(preferencesService.getFafLogDirectory())) {
        log = files.filter(f -> f.getFileName().toString().startsWith("modtest_" + mod))
            .max((a, b) -> Long.compare(a.toFile().lastModified(), b.toFile().lastModified()))
            .orElse(null);
      } catch (IOException e) {
        log = null;
      }
    }
    if (log == null) {
      statusLabel.setText("No Mod Test log for " + mod + " yet; it is written when you use Launch offline.");
      return;
    }
    platformService.reveal(log);
  }
}
