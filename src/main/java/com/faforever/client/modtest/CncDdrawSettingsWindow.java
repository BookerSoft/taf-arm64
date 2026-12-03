package com.faforever.client.modtest;

import com.faforever.client.fa.HostPlatform;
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
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * cnc-ddraw's settings for one game folder, for Linux and macOS where its own "cnc-ddraw config.exe" does not run
 * under wine. Mirrors that tool (github.com/FunkyFr3sh/cnc-ddraw, config/ConfigFormUnit.cpp): the same four pages,
 * labels, choices and the same mapping onto the [ddraw] section of ddraw.ini. Unlike the tool, only the settings
 * the player changes are written, and the rest of the file is left exactly as it was.
 */
@Slf4j
final class CncDdrawSettingsWindow {

  static final String SECTION = "ddraw";
  private static final String UPSCALE_HINT = "Upscaling must be enabled for this setting to work.\n\n";
  private static final String SHADER_HINT = "Some of the shaders only work when upscaling is enabled.\n\n";
  private static final String ENABLE_UPSCALE_HINT = "To enable upscaling, set your presentation to either 'Borderless'\n"
      + "or 'Fullscreen Upscaled'. For the 'Windowed' presentation,\nyou must resize or maximize the window.";

  private static final List<String> PRESENTATIONS = List.of("Fullscreen", "Fullscreen Upscaled", "Borderless", "Windowed");
  private static final List<String> RENDERERS = List.of("Automatic", "Direct3D 9", "OpenGL", "GDI");
  static final String DIRECT3D_11 = "Direct3D 11";
  /** Shown instead when the wine in use can't run DXMT (Direct3D 11 then has nothing to present on). */
  static final String DIRECT3D_11_NEEDS_DXMT = "Direct3D 11 (needs a DXMT-ready wine)";
  private static final List<String> D3D9_FILTERS = List.of("Nearest neighbor", "Bilinear", "Bicubic (Catmull-Rom)", "Lanczos");
  private static final List<String> BUILTIN_SHADERS = List.of("Nearest neighbor", "Bilinear", "Bicubic", "Lanczos", "xBR-lv2");
  private static final List<String> GAME_SPEEDS = List.of("No limit", "Sync with monitor refresh rate",
      "Emulate 60hz refresh rate monitor", "1000 ticks per second", "500 ticks per second", "250 ticks per second",
      "125 ticks per second", "60 ticks per second", "30 ticks per second", "25 ticks per second", "15 ticks per second");
  private static final List<Integer> GAME_SPEED_VALUES = List.of(-1, -2, 0, 1000, 500, 250, 125, 60, 30, 25, 15);

  private final Path folder;
  private final Path iniFile;
  private final Path cacheDir;
  private final Consumer<String> status;
  private final Stage stage = new Stage();
  private final VBox content = new VBox(10);

  private CncDdrawIni ini;
  /** Which settings the player touched since loading; only these are written. */
  private final Set<String> dirty = new LinkedHashSet<>();
  private boolean loading;

  // the tool keeps these to restore a non-default value when a switch is turned back on
  private int maxfps;
  private int savesettings;
  private int resolutions;
  private int minfps;

  private ComboBox<String> presentation;
  private CheckBox maintas;
  private CheckBox vsync;
  private CheckBox adjmouse;
  private CheckBox lockCursor;
  private ComboBox<String> renderer;
  private Label shaderLabel;
  private ComboBox<String> shader;
  private ComboBox<String> d3d9Filter;
  private CheckBox maxfpsChk;
  private CheckBox border;
  private CheckBox boxing;
  private CheckBox savesettingsChk;
  private final Map<String, HotkeyField> hotkeys = new LinkedHashMap<>();
  private ComboBox<String> gameSpeed;
  private CheckBox noactivateapp;
  private CheckBox resolutionsChk;
  private CheckBox minfpsChk;
  private CheckBox fixPerformance;
  private CheckBox nonexclusive;

  CncDdrawSettingsWindow(Window owner, Path folder, Path cacheDir, Consumer<String> status) {
    this.folder = folder;
    this.iniFile = folder.resolve("ddraw.ini");
    this.cacheDir = cacheDir;
    this.status = status;
    stage.initOwner(owner);
    stage.initModality(Modality.NONE);
    stage.setTitle("cnc-ddraw config: " + folder);
    content.setPadding(new Insets(12));
    stage.setScene(new Scene(content, 640, 520));
  }

  void show() {
    rebuild();
    stage.show();
    stage.toFront();
  }

  private void rebuild() {
    content.getChildren().clear();
    if (!CncDdraw.isCncDdraw(folder.resolve("ddraw.dll")) || !Files.isRegularFile(iniFile)) {
      Label missing = new Label("cnc-ddraw is not installed in " + folder + ".\n\n"
          + "Install the latest release from github.com/FunkyFr3sh/cnc-ddraw into this folder? A ddraw.dll that is not "
          + "cnc-ddraw is kept as ddraw.dll.orig.");
      missing.setWrapText(true);
      Button install = new Button("Install cnc-ddraw");
      Button close = new Button("Cancel");
      close.setOnAction(e -> stage.close());
      install.setOnAction(e -> {
        install.setDisable(true);
        Thread thread = new Thread(() -> {
          String message;
          try {
            CncDdraw.install(folder, cacheDir);
            message = "Installed cnc-ddraw into " + folder;
          } catch (IOException | RuntimeException ex) {
            message = "Installing cnc-ddraw failed: " + ex.getMessage();
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            message = "Installing cnc-ddraw was interrupted";
          }
          String result = message;
          javafx.application.Platform.runLater(() -> {
            status.accept(result);
            rebuild();
          });
        }, "cnc-ddraw-install");
        thread.setDaemon(true);
        thread.start();
      });
      content.getChildren().addAll(missing, new HBox(8, install, close));
      return;
    }
    try {
      ini = CncDdrawIni.read(iniFile);
    } catch (IOException e) {
      content.getChildren().add(new Label("Cannot read " + iniFile + ": " + e.getMessage()));
      return;
    }
    dirty.clear();
    loading = true;

    TabPane tabs = new TabPane();
    tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
    tabs.getTabs().add(new Tab("Display Settings", displayPage()));
    tabs.getTabs().add(new Tab("Advanced Settings", advancedPage()));
    if (!bool("hide_compat_tab", false)) {
      tabs.getTabs().add(new Tab("Compatibility Settings", compatibilityPage()));
    }
    tabs.getTabs().add(new Tab("Hotkey Settings", hotkeyPage()));
    VBox.setVgrow(tabs, Priority.ALWAYS);

    content.getChildren().add(tabs);
    if (HostPlatform.isMac()) {
      Label mac = new Label(CncDdraw.supportsDirect3d11(folder.resolve("ddraw.dll"))
          ? "On macOS: Direct3D 11 reaches Metal when the wine has working DXMT (see Wine settings); otherwise "
            + "OpenGL is the most reliable choice under wine."
          : "On macOS, the OpenGL renderer is the most reliable choice under wine.");
      mac.setWrapText(true);
      mac.setStyle("-fx-opacity: 0.8;");
      content.getChildren().add(mac);
    }
    String gameSection = gameSectionNote();
    if (gameSection != null) {
      Label note = new Label(gameSection);
      note.setWrapText(true);
      note.setStyle("-fx-opacity: 0.8;");
      content.getChildren().add(note);
    }

    Button save = new Button("Save");
    save.setDefaultButton(true);
    save.setOnAction(e -> save());
    Button reset = new Button("Restore default settings");
    reset.setVisible(bool("allow_reset", true));
    reset.setOnAction(e -> restoreDefaults());
    Button cancel = new Button("Cancel");
    cancel.setCancelButton(true);
    cancel.setOnAction(e -> stage.close());
    Region spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    HBox buttons = new HBox(8, reset, spacer, cancel, save);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    content.getChildren().add(buttons);
    loading = false;
  }

  /** cnc-ddraw applies a [TotalA] section (named after the game's exe) over [ddraw]; say which keys it overrides. */
  private String gameSectionNote() {
    try (Stream<Path> files = Files.list(folder)) {
      List<String> exes = files.map(f -> f.getFileName().toString())
          .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".exe") && !n.toLowerCase(Locale.ROOT).startsWith("cnc-ddraw"))
          .map(n -> n.substring(0, n.length() - 4))
          .toList();
      List<String> notes = new ArrayList<>();
      for (String exe : exes) {
        if (ini.hasSection(exe)) {
          Map<String, String> values = ini.section(exe);
          if (!values.isEmpty()) {
            List<String> pairs = values.entrySet().stream().map(en -> en.getKey() + "=" + en.getValue()).toList();
            notes.add("[" + exe + "] overrides for " + exe + ".exe: " + String.join(", ", pairs));
          }
        }
      }
      return notes.isEmpty() ? null : String.join("\n", notes);
    } catch (IOException e) {
      return null;
    }
  }

  // ------------------------------------------------------------------ reading, as GetBool/ReadInteger in the tool

  private String raw(String key) {
    return ini.get(SECTION, key);
  }

  private boolean bool(String key, boolean def) {
    String value = raw(key);
    if (value == null) {
      return def;
    }
    String v = value.toLowerCase(Locale.ROOT);
    return v.equals("true") || v.equals("yes") || v.equals("1");
  }

  private int integer(String key, int def) {
    String value = raw(key);
    if (value == null || value.isBlank()) {
      return def;
    }
    try {
      return Integer.decode(value.trim());
    } catch (NumberFormatException e) {
      return def;
    }
  }

  // ------------------------------------------------------------------ pages

  private GridPane grid() {
    GridPane grid = new GridPane();
    grid.setHgap(16);
    grid.setVgap(10);
    grid.setPadding(new Insets(14));
    return grid;
  }

  private void row(GridPane grid, String label, Node control, String hint) {
    Label l = new Label(label);
    if (hint != null) {
      Tooltip tip = new Tooltip(hint);
      l.setTooltip(tip);
      if (control instanceof javafx.scene.control.Control c) {
        c.setTooltip(new Tooltip(hint));
      }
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

  private ComboBox<String> combo(String key, List<String> items, int index) {
    ComboBox<String> box = new ComboBox<>();
    box.getItems().addAll(items);
    box.getSelectionModel().select(Math.max(0, Math.min(index, items.size() - 1)));
    box.valueProperty().addListener((o, a, b) -> touch(key));
    return box;
  }

  private void touch(String key) {
    if (!loading) {
      dirty.add(key);
    }
  }

  private Node displayPage() {
    GridPane grid = grid();
    boolean windowed = bool("windowed", false);
    boolean fullscreen = bool("fullscreen", false);
    int index = windowed && fullscreen ? 2 : windowed ? 3 : fullscreen ? 1 : 0;
    presentation = combo("presentation", PRESENTATIONS, index);
    row(grid, "Presentation", presentation, null);
    maintas = check("maintas", bool("maintas", false));
    row(grid, "Maintain aspect ratio", maintas, UPSCALE_HINT + ENABLE_UPSCALE_HINT);
    vsync = check("vsync", bool("vsync", false));
    row(grid, "Enable VSync", vsync, null);
    adjmouse = check("adjmouse", bool("adjmouse", true));
    row(grid, "Adjust mouse sensitivity", adjmouse, UPSCALE_HINT + ENABLE_UPSCALE_HINT);
    lockCursor = check("devmode", !bool("devmode", false));
    row(grid, "Lock cursor to window / screen", lockCursor, null);
    return grid;
  }

  private Node advancedPage() {
    GridPane grid = grid();
    String current = raw("renderer") == null ? "auto" : raw("renderer").toLowerCase(Locale.ROOT);
    List<String> renderers = new ArrayList<>(RENDERERS);
    int index;
    boolean d3d11 = CncDdraw.supportsDirect3d11(folder.resolve("ddraw.dll")) || current.equals("direct3d11");
    if (d3d11) {
      renderers.add(dxmtReady() ? DIRECT3D_11 : DIRECT3D_11_NEEDS_DXMT);
    }
    if (current.equals("direct3d11")) {
      index = renderers.size() - 1;
    } else if (current.equals("direct3d9on12")) {
      renderers.add("Direct3D 12 (9On12)");
      index = renderers.size() - 1;
    } else if (current.equals("openglcore")) {
      renderers.add("OpenGL Core");
      index = renderers.size() - 1;
    } else if (current.startsWith("d")) {
      index = 1;
    } else if (current.startsWith("o")) {
      index = 2;
    } else if (current.startsWith("s") || current.startsWith("g")) {
      index = 3;
    } else {
      index = 0;
    }
    renderer = combo("renderer", renderers, index);
    row(grid, "Renderer", renderer, null);

    List<String> shaders = new ArrayList<>(findShaders());
    if (shaders.isEmpty()) {
      shaders.addAll(BUILTIN_SHADERS);
    }
    String currentShader = raw("shader") == null ? "Bicubic" : raw("shader");
    if (!shaders.contains(currentShader)) {
      shaders.add(currentShader);
    }
    shader = combo("shader", shaders, shaders.indexOf(currentShader));
    shader.setMaxWidth(340);
    int filter = integer("d3d9_filter", 2);
    d3d9Filter = combo("d3d9_filter", D3D9_FILTERS, filter >= 0 && filter <= 3 ? filter : 2);
    shaderLabel = new Label();
    HBox shaderBox = new HBox(shader, d3d9Filter);
    Tooltip shaderTip = new Tooltip(SHADER_HINT + ENABLE_UPSCALE_HINT);
    shaderLabel.setTooltip(shaderTip);
    shader.setTooltip(new Tooltip(SHADER_HINT + ENABLE_UPSCALE_HINT));
    d3d9Filter.setTooltip(new Tooltip(SHADER_HINT + ENABLE_UPSCALE_HINT));
    int r = grid.getRowCount();
    grid.add(shaderLabel, 0, r);
    grid.add(shaderBox, 1, r);
    updateShaderControls();
    renderer.valueProperty().addListener((o, a, b) -> updateShaderControls());
    // As in the tool: picking an OpenGL shader switches the renderer to OpenGL (unless it is OpenGL Core)
    shader.valueProperty().addListener((o, a, b) -> {
      if (!loading && !"OpenGL Core".equals(renderer.getValue())) {
        renderer.getSelectionModel().select(2);
      }
    });

    maxfps = integer("maxfps", -1);
    maxfpsChk = check("maxfps", maxfps != 0);
    row(grid, "Limit frame rate", maxfpsChk, null);
    border = check("border", bool("border", true));
    row(grid, "Show window borders in windowed mode", border, null);
    boxing = check("boxing", bool("boxing", false));
    row(grid, "Enable windowboxing / integer scaling", boxing, UPSCALE_HINT + ENABLE_UPSCALE_HINT);
    savesettings = integer("savesettings", 1);
    savesettingsChk = check("savesettings", savesettings != 0);
    row(grid, "Remember window position and size", savesettingsChk, null);
    return grid;
  }

  private void updateShaderControls() {
    String value = renderer.getValue() == null ? "" : renderer.getValue();
    boolean direct3d = value.contains("Direct3D");
    shaderLabel.setText(direct3d ? "Direct3D shader" : "OpenGL shader");
    shader.setVisible(!direct3d);
    shader.setManaged(!direct3d);
    d3d9Filter.setVisible(direct3d);
    d3d9Filter.setManaged(direct3d);
    shader.setDisable(value.contains("GDI"));
    d3d9Filter.setDisable(value.contains("GDI"));
  }

  /** The tool lists Shaders\**\*.glsl relative to the game folder, with backslashes. */
  private List<String> findShaders() {
    Path shaders = folder.resolve("Shaders");
    if (!Files.isDirectory(shaders)) {
      return List.of();
    }
    try (Stream<Path> files = Files.walk(shaders)) {
      return files.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".glsl"))
          .map(f -> folder.relativize(f).toString().replace('/', '\\'))
          .sorted()
          .toList();
    } catch (IOException e) {
      return List.of();
    }
  }

  private Node compatibilityPage() {
    GridPane grid = grid();
    int ticks = integer("maxgameticks", 0);
    List<String> speeds = new ArrayList<>(GAME_SPEEDS);
    int index = GAME_SPEED_VALUES.indexOf(ticks);
    if (index < 0) {
      speeds.add(String.valueOf(ticks));
      index = speeds.size() - 1;
    }
    gameSpeed = combo("maxgameticks", speeds, index);
    row(grid, "Limit game speed", gameSpeed, null);
    noactivateapp = check("noactivateapp", bool("noactivateapp", false));
    row(grid, "Fix broken Alt+Tab", noactivateapp, null);
    resolutions = integer("resolutions", 0);
    resolutionsChk = check("resolutions", resolutions == 2);
    row(grid, "Unlock additional screen resolutions", resolutionsChk, null);
    minfps = integer("minfps", 0);
    minfpsChk = check("minfps", minfps != 0);
    row(grid, "Force high FPS / Fix stuttering on Freesync/G-Sync", minfpsChk, null);
    fixPerformance = check("singlecpu", !bool("singlecpu", true));
    row(grid, "Fix bad performance and sound issues", fixPerformance, null);
    nonexclusive = check("nonexclusive", bool("nonexclusive", true));
    row(grid, "Fix invisible videos / UI elements", nonexclusive, null);
    return grid;
  }

  private Node hotkeyPage() {
    GridPane grid = grid();
    hotkeyRow(grid, "Toggle windowed mode", "Alt +", "keytogglefullscreen", 0x0D);
    hotkeyRow(grid, "Maximize window", "Alt +", "keytogglemaximize", 0x22);
    hotkeyRow(grid, "Unlock cursor 1", "Ctrl +", "keyunlockcursor1", 0x09);
    hotkeyRow(grid, "Unlock cursor 2", "R Alt +", "keyunlockcursor2", 0xA3);
    hotkeyRow(grid, "Screenshot", "", "keyscreenshot", 0x2C);
    Label hint = new Label("Click a field and press the key to use. Delete or Backspace clears it.");
    hint.setStyle("-fx-opacity: 0.7;");
    grid.add(hint, 0, grid.getRowCount(), 3, 1);
    return grid;
  }

  private void hotkeyRow(GridPane grid, String label, String modifier, String key, int def) {
    HotkeyField field = new HotkeyField(integer(key, def) & 0xFF, () -> touch(key));
    hotkeys.put(key, field);
    int r = grid.getRowCount();
    grid.add(new Label(label), 0, r);
    grid.add(new Label(modifier), 1, r);
    grid.add(field.field, 2, r);
  }

  // ------------------------------------------------------------------ saving, as SaveSettings in the tool

  private void save() {
    Map<String, String> writes = new LinkedHashMap<>();
    if (dirty.contains("presentation")) {
      switch (presentation.getSelectionModel().getSelectedIndex()) {
        case 0 -> writes.putAll(Map.of("windowed", "false", "fullscreen", "false", "toggle_borderless", "false", "toggle_upscaled", "false"));
        case 1 -> writes.putAll(Map.of("windowed", "false", "fullscreen", "true", "toggle_borderless", "false", "toggle_upscaled", "true"));
        case 2 -> writes.putAll(Map.of("windowed", "true", "fullscreen", "true", "toggle_borderless", "true", "toggle_upscaled", "false"));
        case 3 -> writes.putAll(Map.of("windowed", "true", "fullscreen", "false"));
        default -> { }
      }
    }
    writeBool(writes, "maintas", maintas.isSelected());
    writeBool(writes, "vsync", vsync.isSelected());
    writeBool(writes, "adjmouse", adjmouse.isSelected());
    if (dirty.contains("devmode")) {
      writes.put("devmode", lockCursor.isSelected() ? "false" : "true");
    }
    if (dirty.contains("renderer")) {
      String value = renderer.getValue();
      writes.put("renderer", rendererValue(value));
    }
    if (dirty.contains("shader")) {
      writes.put("shader", shader.getValue());
    }
    if (dirty.contains("d3d9_filter")) {
      writes.put("d3d9_filter", String.valueOf(d3d9Filter.getSelectionModel().getSelectedIndex()));
    }
    if (dirty.contains("maxfps")) {
      writes.put("maxfps", String.valueOf(maxfpsChk.isSelected() ? (maxfps == 0 ? -1 : maxfps) : 0));
    }
    writeBool(writes, "boxing", boxing.isSelected());
    writeBool(writes, "border", border.isSelected());
    if (dirty.contains("savesettings")) {
      writes.put("savesettings", String.valueOf(savesettingsChk.isSelected() ? (savesettings == 0 ? 1 : savesettings) : 0));
      if (savesettings != 0 && !savesettingsChk.isSelected()) {
        writes.putAll(Map.of("width", "0", "height", "0", "posX", "-32000", "posY", "-32000"));
      }
    }
    hotkeys.forEach((key, field) -> {
      if (dirty.contains(key)) {
        writes.put(key, String.format("0x%02X", field.vk));
      }
    });
    if (gameSpeed != null) {
      if (dirty.contains("maxgameticks")) {
        int index = gameSpeed.getSelectionModel().getSelectedIndex();
        writes.put("maxgameticks", index < GAME_SPEED_VALUES.size()
            ? String.valueOf(GAME_SPEED_VALUES.get(index)) : gameSpeed.getValue());
      }
      writeBool(writes, "noactivateapp", noactivateapp.isSelected());
      if (dirty.contains("resolutions")) {
        writes.put("resolutions", String.valueOf(resolutionsChk.isSelected() ? 2 : (resolutions != 2 ? resolutions : 0)));
      }
      if (dirty.contains("minfps")) {
        writes.put("minfps", String.valueOf(minfpsChk.isSelected() ? (minfps == 0 ? -1 : minfps) : 0));
      }
      if (dirty.contains("singlecpu")) {
        writes.put("singlecpu", fixPerformance.isSelected() ? "false" : "true");
      }
      writeBool(writes, "nonexclusive", nonexclusive.isSelected());
    }

    int changed = 0;
    for (Map.Entry<String, String> write : writes.entrySet()) {
      String old = raw(write.getKey());
      if (old != null && sameValue(old, write.getValue())) {
        continue;
      }
      if (ini.set(SECTION, write.getKey(), write.getValue())) {
        changed++;
      }
    }
    try {
      if (changed > 0) {
        ini.write(iniFile);
      }
      status.accept(changed == 0 ? "cnc-ddraw: nothing changed in " + iniFile
          : "cnc-ddraw: saved " + changed + " setting" + (changed == 1 ? "" : "s") + " to " + iniFile);
      stage.close();
    } catch (IOException e) {
      new Alert(Alert.AlertType.ERROR, "Cannot write " + iniFile + ": " + e.getMessage()).showAndWait();
    }
  }

  private void writeBool(Map<String, String> writes, String key, boolean value) {
    if (dirty.contains(key)) {
      writes.put(key, value ? "true" : "false");
    }
  }

  /** "true"/"yes"/"1", or 0x0D/13, count as the same value, so a no-op edit leaves the line alone. */
  static boolean sameValue(String old, String value) {
    String a = old.trim().toLowerCase(Locale.ROOT);
    String b = value.trim().toLowerCase(Locale.ROOT);
    if (a.equals(b)) {
      return true;
    }
    Set<String> truthy = Set.of("true", "yes", "1");
    Set<String> falsy = Set.of("false", "no", "0");
    if ((truthy.contains(a) && truthy.contains(b)) || (falsy.contains(a) && falsy.contains(b))) {
      return true;
    }
    try {
      return Integer.decode(a).equals(Integer.decode(b));
    } catch (NumberFormatException e) {
      return false;
    }
  }

  /**
   * As "Restore default settings" in the tool, which deletes ddraw.ini so cnc-ddraw writes its defaults: here the
   * release's ddraw.ini replaces it, and the old one is kept as ddraw.ini.bak.
   */
  private void restoreDefaults() {
    Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Restore default settings?\n\n"
        + "ddraw.ini is replaced with cnc-ddraw's default one; the current file is kept as ddraw.ini.bak.",
        ButtonType.YES, ButtonType.NO);
    confirm.initOwner(stage);
    if (confirm.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) {
      return;
    }
    try {
      byte[] defaults = CncDdraw.defaultIni(cacheDir);
      Files.copy(iniFile, folder.resolve("ddraw.ini.bak"), StandardCopyOption.REPLACE_EXISTING);
      Files.write(iniFile, defaults);
      status.accept("cnc-ddraw: restored the default ddraw.ini (old one in ddraw.ini.bak)");
      rebuild();
    } catch (IOException | RuntimeException e) {
      new Alert(Alert.AlertType.ERROR, "Restoring the defaults failed: " + e.getMessage()).showAndWait();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ------------------------------------------------------------------ hotkeys (Windows virtual-key codes)

  private static final class HotkeyField {
    final TextField field = new TextField();
    int vk;

    HotkeyField(int vk, Runnable onChange) {
      this.vk = vk;
      field.setEditable(false);
      field.setPrefColumnCount(10);
      field.setText(VirtualKeys.name(vk));
      field.setOnKeyPressed(e -> {
        e.consume();
        int code = e.getCode() == KeyCode.BACK_SPACE || e.getCode() == KeyCode.DELETE ? 0 : VirtualKeys.fromKeyCode(e.getCode());
        if (code < 0) {
          return;
        }
        this.vk = code;
        field.setText(VirtualKeys.name(code));
        onChange.run();
      });
    }
  }

  /** ddraw.ini's renderer value for a label in the Renderer list. */
  static String rendererValue(String label) {
    if (label == null) {
      return "auto";
    }
    return switch (label) {
      case "Direct3D 9" -> "direct3d9";
      case DIRECT3D_11, DIRECT3D_11_NEEDS_DXMT -> "direct3d11";
      case "OpenGL" -> "opengl";
      case "GDI" -> "gdi";
      case "OpenGL Core" -> "openglcore";
      case "Direct3D 12 (9On12)" -> "direct3d9on12";
      default -> "auto";
    };
  }

  /** Whether the wine the client runs can present Direct3D 11 on Metal (see Wine settings' DXMT status). */
  private static boolean dxmtReady() {
    if (!HostPlatform.isMac()) {
      return true;
    }
    List<String> wine = com.faforever.client.fa.WineCommand.wine();
    return com.faforever.client.fa.DxmtSupport.detect(Path.of(wine.get(wine.size() - 1)))
        == com.faforever.client.fa.DxmtSupport.Status.READY;
  }
}
