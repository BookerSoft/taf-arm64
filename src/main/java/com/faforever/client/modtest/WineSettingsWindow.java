package com.faforever.client.modtest;

import com.faforever.client.fa.HostPlatform;
import com.faforever.client.fa.WineCommand;
import com.faforever.client.fa.WineLaunchSettings;
import com.faforever.client.fa.WineRegistryFile;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Wine settings for the client's prefix, after Rum's bottle configuration (github.com/lunguini/rum: ConfigView and
 * GraphicsSettingsView). Prefix options are registry values written with {@code wine reg add} / {@code winecfg -v};
 * launch options are environment variables the client sets on every wine launch ({@link WineLaunchSettings}).
 * Only options that apply to Total Annihilation (a 32-bit DirectDraw game) are offered.
 */
@Slf4j
final class WineSettingsWindow {

  record Choice(String value, String label) {
    @Override
    public String toString() {
      return label;
    }
  }

  static final String MAC_DRIVER = "Software\\Wine\\Mac Driver";
  static final String DIRECT3D = "Software\\Wine\\Direct3D";
  static final String EXPLORER = "Software\\Wine\\Explorer";
  static final String EXPLORER_DESKTOPS = "Software\\Wine\\Explorer\\Desktops";
  static final String DESKTOP = "Control Panel\\Desktop";

  static final List<Choice> WINDOWS_VERSIONS = List.of(new Choice("winxp", "Windows XP"),
      new Choice("win7", "Windows 7"), new Choice("win8", "Windows 8"), new Choice("win81", "Windows 8.1"),
      new Choice("win10", "Windows 10"), new Choice("win11", "Windows 11"));
  static final List<Choice> RENDERERS = List.of(new Choice("", "Default (OpenGL)"), new Choice("gl", "OpenGL"),
      new Choice("vulkan", "Vulkan"), new Choice("gdi", "GDI (no 3D)"));
  static final List<Integer> DPIS = List.of(96, 120, 144, 192);
  static final List<String> DESKTOP_SIZES = List.of("800x600", "1024x768", "1280x720", "1280x800", "1440x900",
      "1600x900", "1920x1080", "2560x1440");

  private final Path prefix;
  private final Consumer<String> status;
  private final Stage stage = new Stage();
  private final VBox content = new VBox(10);
  private final Set<String> dirty = new LinkedHashSet<>();
  private boolean loading;

  private ComboBox<Choice> windowsVersion;
  private CheckBox retina;
  private ComboBox<Choice> dpi;
  private CheckBox virtualDesktop;
  private ComboBox<String> desktopSize;
  private ComboBox<Choice> renderer;
  private CheckBox captureDisplays;
  private CheckBox verticalSync;
  private ComboBox<Choice> sync;
  private CheckBox metalHud;
  private CheckBox dxmtLog;
  private CheckBox metalFx;
  private CheckBox dxmtShaderCache;

  // what was read, to write only real changes
  String loadedVersion;
  boolean loadedVirtualDesktop;
  String loadedDesktopSize;

  WineSettingsWindow(Window owner, Path prefix, Consumer<String> status) {
    this.prefix = prefix;
    this.status = status;
    stage.initOwner(owner);
    stage.setTitle("Wine settings: " + prefix);
    content.setPadding(new Insets(12));
    stage.setScene(new Scene(content, 620, 620));
  }

  void show() {
    rebuild();
    stage.show();
    stage.toFront();
  }

  // ------------------------------------------------------------------ reading the prefix

  /** The prefix's Windows version (winecfg's name for it), from HKCU\Software\Wine or HKLM's ProductName. */
  static String windowsVersion(WineRegistryFile user, WineRegistryFile system) {
    String version = user.get("Software\\Wine", "Version");
    if (version != null && !version.isBlank()) {
      return version.toLowerCase(Locale.ROOT);
    }
    String product = system.get("Software\\Microsoft\\Windows NT\\CurrentVersion", "ProductName");
    String build = system.get("Software\\Microsoft\\Windows NT\\CurrentVersion", "CurrentBuildNumber");
    if (product == null) {
      return "win10";
    }
    String p = product.toLowerCase(Locale.ROOT);
    if (p.contains("xp")) {
      return "winxp";
    }
    if (p.contains("windows 7")) {
      return "win7";
    }
    if (p.contains("8.1")) {
      return "win81";
    }
    if (p.contains("windows 8")) {
      return "win8";
    }
    if (p.contains("windows 10") && build != null && build.matches("\\d+") && Integer.parseInt(build) >= 22000) {
      return "win11";
    }
    return p.contains("windows 11") ? "win11" : "win10";
  }

  /** DPI as wine reads it: HKCU\Control Panel\Desktop, then the older HKCU\Software\Wine\Fonts; 96 by default. */
  static int dpi(WineRegistryFile user) {
    for (String key : List.of(DESKTOP, "Software\\Wine\\Fonts")) {
      String value = user.get(key, "LogPixels");
      if (value != null && value.matches("\\d+")) {
        return Integer.parseInt(value);
      }
    }
    return 96;
  }

  static boolean yes(String value, boolean def) {
    if (value == null || value.isBlank()) {
      return def;
    }
    char c = Character.toLowerCase(value.trim().charAt(0));
    return c == 'y' || c == 't' || c == '1';
  }

  private void rebuild() {
    content.getChildren().clear();
    WineRegistryFile user = WineRegistryFile.read(prefix.resolve("user.reg"));
    WineRegistryFile system = WineRegistryFile.read(prefix.resolve("system.reg"));
    WineLaunchSettings launch = WineLaunchSettings.load();
    dirty.clear();
    loading = true;
    boolean mac = HostPlatform.isMac();

    // --- Wine (Rum: "Wine" section)
    GridPane wine = grid();
    loadedVersion = windowsVersion(user, system);
    windowsVersion = choiceCombo("version", WINDOWS_VERSIONS, loadedVersion);
    row(wine, "Windows version", windowsVersion, "TA itself runs on any of these; the prefix was set up as "
        + "Windows XP. Some tools (and the Visual C++ installers) need Windows 7 or later.");
    if (mac) {
      retina = check("retina", yes(user.get(MAC_DRIVER, "RetinaMode"), false));
      row(wine, "Retina mode", retina, "Render at the display's full resolution. Leave this ON for TA: in testing "
          + "on macOS, TA crashed 10-20 s after its loading screen with Retina mode off.");
    }
    int currentDpi = dpi(user);
    List<Choice> dpis = new ArrayList<>();
    DPIS.forEach(d -> dpis.add(new Choice(String.valueOf(d), d + " DPI (" + (d * 100 / 96) + "%)")));
    if (!DPIS.contains(currentDpi)) {
      dpis.add(new Choice(String.valueOf(currentDpi), currentDpi + " DPI"));
    }
    dpi = choiceCombo("dpi", dpis, String.valueOf(currentDpi));
    row(wine, "Screen resolution (DPI)", dpi, "Scales Windows dialogs and fonts.");
    sync = choiceCombo("sync", List.of(new Choice("NONE", "None"), new Choice("ESYNC", "ESync"),
        new Choice("MSYNC", "MSync")), launch.sync().name());
    row(wine, "Enhanced sync", sync, "Faster thread synchronisation (WINEESYNC / WINEMSYNC). Applies from the next "
        + "launch. Warning: in testing on macOS, TA crashed a few minutes in with MSync on; None is the safe "
        + "choice.");

    // --- Graphics (Rum: "Graphics" section)
    GridPane graphics = grid();
    String currentRenderer = user.get(DIRECT3D, "renderer");
    renderer = choiceCombo("renderer", RENDERERS, currentRenderer == null ? "" : currentRenderer.toLowerCase(Locale.ROOT));
    row(graphics, "Wine Direct3D renderer", renderer, "Used by wine's own DirectDraw/Direct3D. With cnc-ddraw, the "
        + "game draws through cnc-ddraw's renderer instead (see cnc-ddraw config).");
    String desktopName = user.get(EXPLORER, "Desktop");
    loadedVirtualDesktop = desktopName != null && !desktopName.isBlank();
    String size = loadedVirtualDesktop ? user.get(EXPLORER_DESKTOPS, desktopName) : null;
    loadedDesktopSize = size == null ? "1024x768" : size;
    virtualDesktop = check("desktop", loadedVirtualDesktop);
    desktopSize = new ComboBox<>();
    desktopSize.getItems().addAll(DESKTOP_SIZES);
    if (!desktopSize.getItems().contains(loadedDesktopSize)) {
      desktopSize.getItems().add(loadedDesktopSize);
    }
    desktopSize.setValue(loadedDesktopSize);
    desktopSize.valueProperty().addListener((o, a, b) -> touch("desktop"));
    desktopSize.disableProperty().bind(virtualDesktop.selectedProperty().not());
    row(graphics, "Emulate a virtual desktop", new HBox(10, virtualDesktop, desktopSize),
        "Run every wine window inside one desktop window of this size.");
    if (mac) {
      captureDisplays = check("capture", yes(user.get(MAC_DRIVER, "CaptureDisplaysForFullscreen"), false));
      row(graphics, "Capture displays for full screen", captureDisplays,
          "Let full-screen games change the Mac's display mode (Mac Driver CaptureDisplaysForFullscreen).");
      verticalSync = check("vsync", yes(user.get(MAC_DRIVER, "AllowVerticalSync"), true));
      row(graphics, "Allow vertical sync", verticalSync, "Mac Driver AllowVerticalSync.");
    }
    Label notOffered = new Label("TA draws with DirectDraw through cnc-ddraw. Only cnc-ddraw's Direct3D 11 renderer "
        + "uses a Direct3D translation layer (DXMT, below); DXVK, D3DMetal and DXR are not offered. "
        + (mac ? "Advertise AVX to Rosetta is left out too: with it, wine's Mac driver fails to start and TA crashes." : ""));
    notOffered.setWrapText(true);
    notOffered.setStyle("-fx-opacity: 0.7;");

    // --- Metal (Rum: "Metal" section)
    VBox sections = new VBox(12, header("Wine"), wine, header("Graphics"), graphics, notOffered);
    if (mac) {
      GridPane metal = grid();
      metalHud = check("metalHud", launch.metalHud());
      row(metal, "Metal HUD", metalHud, "Show Apple's Metal performance overlay in games (MTL_HUD_ENABLED). "
          + "Applies from the next launch.");
      Label dxmtStatus = new Label("Direct3D 11 / DXMT: " + dxmtStatus().text());
      dxmtStatus.setWrapText(true);
      dxmtStatus.setStyle("-fx-opacity: 0.8;");
      dxmtLog = check("dxmtLog", launch.dxmtLog());
      row(metal, "DXMT log", dxmtLog, "Write DXMT's log to " + WineLaunchSettings.dxmtLogDir()
          + " (DXMT_LOG_LEVEL/DXMT_LOG_PATH). Files there mean Direct3D 11 really ran on Metal.");
      metalFx = check("metalFx", launch.metalFx());
      row(metal, "MetalFX upscaling", metalFx, "Upscale DXMT's output with MetalFX "
          + "(DXMT_METALFX_SPATIAL_SWAPCHAIN). Only with cnc-ddraw's Direct3D 11 renderer and a DXMT-ready wine.");
      dxmtShaderCache = check("dxmtShaderCache", launch.dxmtShaderCache());
      row(metal, "Keep DXMT shader cache", dxmtShaderCache, "Store DXMT's compiled shaders in "
          + WineLaunchSettings.dxmtShaderCacheDir() + " (DXMT_SHADER_CACHE_PATH).");
      sections.getChildren().addAll(header("Metal"), dxmtStatus, metal);
    }
    ScrollPane scroll = new ScrollPane(sections);
    scroll.setFitToWidth(true);
    VBox.setVgrow(scroll, Priority.ALWAYS);

    Button winecfg = new Button("Open winecfg");
    winecfg.setOnAction(e -> runWine(List.of("winecfg"), "winecfg"));
    Button kill = new Button("Stop all wine programs");
    kill.setOnAction(e -> stopWine());
    Button save = new Button("Save");
    save.setDefaultButton(true);
    save.setOnAction(e -> save());
    Button cancel = new Button("Cancel");
    cancel.setCancelButton(true);
    cancel.setOnAction(e -> stage.close());
    Region spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    HBox buttons = new HBox(8, winecfg, kill, spacer, cancel, save);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    content.getChildren().addAll(scroll, buttons);
    loading = false;
  }

  private static Label header(String text) {
    Label label = new Label(text);
    label.setStyle("-fx-font-weight: bold; -fx-font-size: 1.1em;");
    return label;
  }

  private GridPane grid() {
    GridPane grid = new GridPane();
    grid.setHgap(16);
    grid.setVgap(10);
    grid.setPadding(new Insets(4, 4, 4, 12));
    return grid;
  }

  private void row(GridPane grid, String label, Node control, String hint) {
    Label l = new Label(label);
    if (hint != null) {
      l.setTooltip(new Tooltip(hint));
      Tooltip.install(control, new Tooltip(hint));
    }
    int r = grid.getRowCount();
    grid.add(l, 0, r);
    grid.add(control, 1, r);
  }

  private CheckBox check(String key, boolean selected) {
    CheckBox box = new CheckBox();
    box.setSelected(selected);
    box.selectedProperty().addListener((o, a, b) -> touch(key));
    return box;
  }

  private ComboBox<Choice> choiceCombo(String key, List<Choice> choices, String value) {
    ComboBox<Choice> box = new ComboBox<>();
    box.getItems().addAll(choices);
    Choice selected = choices.stream().filter(c -> c.value().equalsIgnoreCase(value)).findFirst().orElse(null);
    if (selected == null) {
      selected = new Choice(value, value);
      box.getItems().add(selected);
    }
    box.setValue(selected);
    box.valueProperty().addListener((o, a, b) -> touch(key));
    return box;
  }

  private void touch(String key) {
    if (!loading) {
      dirty.add(key);
    }
  }

  // ------------------------------------------------------------------ writing

  /** One registry change: {@code wine reg add} (value non-null) or {@code wine reg delete} (value null). */
  record RegWrite(String key, String name, String type, String value) {
    List<String> arguments() {
      String hive = "HKCU\\" + key;
      return value == null
          ? List.of("reg", "delete", hive, "/v", name, "/f")
          : List.of("reg", "add", hive, "/v", name, "/t", type, "/d", value, "/f");
    }
  }

  /** The registry changes the edited controls stand for (only those the player touched). */
  List<RegWrite> registryWrites() {
    List<RegWrite> writes = new ArrayList<>();
    if (dirty.contains("retina") && retina != null) {
      writes.add(new RegWrite(MAC_DRIVER, "RetinaMode", "REG_SZ", retina.isSelected() ? "y" : "n"));
    }
    if (dirty.contains("dpi")) {
      writes.add(new RegWrite(DESKTOP, "LogPixels", "REG_DWORD", dpi.getValue().value()));
    }
    if (dirty.contains("renderer")) {
      String value = renderer.getValue().value();
      writes.add(new RegWrite(DIRECT3D, "renderer", "REG_SZ", value.isEmpty() ? null : value));
    }
    if (dirty.contains("desktop")) {
      if (virtualDesktop.isSelected()) {
        writes.add(new RegWrite(EXPLORER, "Desktop", "REG_SZ", "Default"));
        writes.add(new RegWrite(EXPLORER_DESKTOPS, "Default", "REG_SZ", desktopSize.getValue()));
      } else if (loadedVirtualDesktop) {
        writes.add(new RegWrite(EXPLORER, "Desktop", "REG_SZ", null));
      }
    }
    if (dirty.contains("capture") && captureDisplays != null) {
      writes.add(new RegWrite(MAC_DRIVER, "CaptureDisplaysForFullscreen", "REG_SZ", captureDisplays.isSelected() ? "y" : "n"));
    }
    if (dirty.contains("vsync") && verticalSync != null) {
      writes.add(new RegWrite(MAC_DRIVER, "AllowVerticalSync", "REG_SZ", verticalSync.isSelected() ? "y" : "n"));
    }
    return writes;
  }

  private void save() {
    List<RegWrite> writes = registryWrites();
    String version = dirty.contains("version") ? windowsVersion.getValue().value() : null;
    if (version != null && version.equalsIgnoreCase(loadedVersion)) {
      version = null;
    }
    boolean launchChanged = dirty.contains("sync") || dirty.contains("metalHud") || dirty.contains("dxmtLog")
        || dirty.contains("metalFx") || dirty.contains("dxmtShaderCache");
    WineLaunchSettings saved = WineLaunchSettings.load();
    WineLaunchSettings launch = new WineLaunchSettings(
        WineLaunchSettings.Sync.valueOf(sync.getValue().value()),
        metalHud != null ? metalHud.isSelected() : saved.metalHud(),
        false,
        dxmtLog != null ? dxmtLog.isSelected() : saved.dxmtLog(),
        metalFx != null ? metalFx.isSelected() : saved.metalFx(),
        dxmtShaderCache != null ? dxmtShaderCache.isSelected() : saved.dxmtShaderCache());
    String newVersion = version;
    stage.getScene().getRoot().setDisable(true);
    Thread thread = new Thread(() -> {
      List<String> done = new ArrayList<>();
      String error = null;
      try {
        if (launchChanged) {
          launch.save();
          done.add("launch options");
        }
        if (!writes.isEmpty() || newVersion != null) {
          backupRegistry();
          for (RegWrite write : writes) {
            int exit = wine(write.arguments());
            // deleting a value that is not there fails harmlessly
            if (exit != 0 && write.value() != null) {
              throw new IOException("wine " + String.join(" ", write.arguments()) + " exited with " + exit);
            }
            done.add(write.name());
          }
          if (newVersion != null) {
            int exit = wine(List.of("winecfg", "-v", newVersion));
            if (exit != 0) {
              throw new IOException("winecfg -v " + newVersion + " exited with " + exit);
            }
            wine(List.of("reg", "add", "HKCU\\Software\\Wine", "/v", "Version", "/t", "REG_SZ", "/d", newVersion, "/f"));
            done.add("Windows version");
          }
        }
      } catch (IOException e) {
        error = e.getMessage();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        error = "interrupted";
      }
      String failed = error;
      Platform.runLater(() -> {
        stage.getScene().getRoot().setDisable(false);
        if (failed != null) {
          new Alert(Alert.AlertType.ERROR, "Saving the wine settings failed: " + failed).showAndWait();
          return;
        }
        log.info("[WineSettings] saved to {}: {}", prefix, done.isEmpty() ? "nothing changed" : done);
        status.accept(done.isEmpty() ? "Wine settings: nothing changed."
            : "Wine settings saved (" + String.join(", ", done) + "). Takes effect for the next game you start.");
        stage.close();
      });
    }, "wine-settings-save");
    thread.setDaemon(true);
    thread.start();
  }

  /** Keeps user.reg and system.reg as *.bak before the first change in this window. */
  private void backupRegistry() throws IOException {
    for (String name : List.of("user.reg", "system.reg")) {
      Path file = prefix.resolve(name);
      if (Files.isRegularFile(file)) {
        Files.copy(file, prefix.resolve(name + ".bak"), StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private int wine(List<String> arguments) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(WineCommand.wine());
    command.addAll(arguments);
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD);
    builder.environment().put("WINEPREFIX", prefix.toString());
    builder.environment().putIfAbsent("WINEDEBUG", "-all");
    return builder.start().waitFor();
  }

  private void runWine(List<String> arguments, String what) {
    try {
      List<String> command = new ArrayList<>(WineCommand.get());
      command.addAll(arguments);
      ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD);
      builder.environment().put("WINEPREFIX", prefix.toString());
      builder.start();
      status.accept("Started " + what + ".");
    } catch (IOException e) {
      status.accept("Could not start " + what + ": " + e.getMessage());
    }
  }

  /** wineserver -k: ends every wine program in the prefix (a running game included), after asking. */
  private void stopWine() {
    Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Stop every wine program in " + prefix + "?\n\n"
        + "A running game, dplaysvr.exe and the client's helpers are ended. The client starts what it needs again.",
        ButtonType.YES, ButtonType.NO);
    confirm.initOwner(stage);
    if (confirm.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) {
      return;
    }
    List<String> wine = WineCommand.wine();
    Path wineserver = Path.of(wine.get(wine.size() - 1)).resolveSibling("wineserver");
    try {
      ProcessBuilder builder = new ProcessBuilder(Files.isExecutable(wineserver) ? wineserver.toString() : "wineserver", "-k")
          .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
      builder.environment().put("WINEPREFIX", prefix.toString());
      builder.start();
      status.accept("Stopped the wine programs in " + prefix + ".");
    } catch (IOException e) {
      status.accept("Could not run wineserver -k: " + e.getMessage());
    }
  }

  /** DXMT support of the wine the client runs (the last word of the configured wine command is the binary). */
  private static com.faforever.client.fa.DxmtSupport.Status dxmtStatus() {
    List<String> wine = WineCommand.wine();
    return com.faforever.client.fa.DxmtSupport.detect(Path.of(wine.get(wine.size() - 1)));
  }
}
