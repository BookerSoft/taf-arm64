package com.faforever.client.fa;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Wine options that take effect as environment variables on every wine launch the client makes (the game, gpgnet4ta,
 * talauncher, maptool, faf-uid, the replayer), as Rum/Whisky apply their bottle settings. Kept in
 * ~/.taforever/wine-launch.properties; {@link WineCommand#get()} prepends them with {@code /usr/bin/env}.
 */
public record WineLaunchSettings(Sync sync, boolean metalHud, boolean advertiseAvx, boolean dxmtLog, boolean metalFx,
                                 boolean dxmtShaderCache) {

  public enum Sync { NONE, ESYNC, MSYNC }

  public static final WineLaunchSettings DEFAULTS = new WineLaunchSettings(Sync.NONE, false, false, false, false, false);

  public WineLaunchSettings(Sync sync, boolean metalHud, boolean advertiseAvx) {
    this(sync, metalHud, advertiseAvx, false, false, false);
  }

  /** Where DXMT writes its logs (DXMT_LOG_PATH) when {@link #dxmtLog()} is on; files there mean D3D11 ran on Metal. */
  public static Path dxmtLogDir() {
    return Path.of(System.getProperty("user.home"), ".taforever", "logs", "dxmt");
  }

  /** DXMT's shader cache (DXMT_SHADER_CACHE_PATH) when {@link #dxmtShaderCache()} is on. */
  public static Path dxmtShaderCacheDir() {
    return Path.of(System.getProperty("user.home"), ".taforever", "cache", "dxmt");
  }

  static Path file() {
    return Path.of(System.getProperty("user.home"), ".taforever", "wine-launch.properties");
  }

  public static WineLaunchSettings load() {
    return load(file());
  }

  static WineLaunchSettings load(Path file) {
    if (!Files.isRegularFile(file)) {
      return DEFAULTS;
    }
    Properties properties = new Properties();
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      properties.load(reader);
    } catch (IOException | IllegalArgumentException e) {
      return DEFAULTS;
    }
    Sync sync;
    try {
      sync = Sync.valueOf(properties.getProperty("sync", "NONE").trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      sync = Sync.NONE;
    }
    return new WineLaunchSettings(sync,
        Boolean.parseBoolean(properties.getProperty("metalHud", "false").trim()),
        Boolean.parseBoolean(properties.getProperty("advertiseAvx", "false").trim()),
        Boolean.parseBoolean(properties.getProperty("dxmtLog", "false").trim()),
        Boolean.parseBoolean(properties.getProperty("metalFx", "false").trim()),
        Boolean.parseBoolean(properties.getProperty("dxmtShaderCache", "false").trim()));
  }

  public void save() throws IOException {
    save(file());
  }

  void save(Path file) throws IOException {
    Properties properties = new Properties();
    properties.setProperty("sync", sync.name().toLowerCase(Locale.ROOT));
    properties.setProperty("metalHud", String.valueOf(metalHud));
    properties.setProperty("advertiseAvx", String.valueOf(advertiseAvx));
    properties.setProperty("dxmtLog", String.valueOf(dxmtLog));
    properties.setProperty("metalFx", String.valueOf(metalFx));
    properties.setProperty("dxmtShaderCache", String.valueOf(dxmtShaderCache));
    Files.createDirectories(file.getParent());
    try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      properties.store(writer, "Wine launch settings (TA Forever client, Mod Test > Wine settings)");
    }
  }

  /** The environment variables these settings stand for, in a stable order. Metal and DXMT only apply on macOS. */
  public Map<String, String> environment(boolean mac) {
    Map<String, String> env = new LinkedHashMap<>();
    switch (sync) {
      case ESYNC -> env.put("WINEESYNC", "1");
      case MSYNC -> env.put("WINEMSYNC", "1");
      default -> { }
    }
    if (mac && metalHud) {
      env.put("MTL_HUD_ENABLED", "1");
    }
    // DXMT (Direct3D 10/11 on Metal; variables as read by DXMT v0.80's d3d11.dll/winemetal). They only matter with a
    // wine that has working DXMT and cnc-ddraw renderer=direct3d11; other wines ignore them.
    if (mac && dxmtLog) {
      createDirectory(dxmtLogDir());
      env.put("DXMT_LOG_LEVEL", "info");
      env.put("DXMT_LOG_PATH", dxmtLogDir().toString());
    }
    if (mac && metalFx) {
      env.put("DXMT_METALFX_SPATIAL_SWAPCHAIN", "1");
    }
    if (mac && dxmtShaderCache) {
      createDirectory(dxmtShaderCacheDir());
      env.put("DXMT_SHADER_CACHE_PATH", dxmtShaderCacheDir().toString());
    }
    // advertiseAvx is kept in the file but never applied: with ROSETTA_ADVERTISE_AVX=1 the bundled wine's Mac driver
    // fails to start ("Failed to start Cocoa app main loop") and TotalA.exe crashes at start-up.
    return env;
  }

  private static void createDirectory(Path dir) {
    try {
      Files.createDirectories(dir);
    } catch (IOException ignored) {
      // DXMT then logs nowhere; the game still starts
    }
  }
}
