package com.faforever.client.fa;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * The command that runs Windows executables (TotalA.exe, talauncher.exe, replayer.exe, and on macOS also
 * gpgnet4ta.exe, maptool.exe and faf-uid.exe) on Linux and macOS.
 *
 * <p>Set {@code -Dtaf.wineCommand="..."} (in the launcher's .vmoptions) or the {@code TAF_WINE_COMMAND}
 * environment variable to override; whitespace separates the arguments. Otherwise:
 * <ul>
 *   <li>Linux: {@code wine}. On arm64, x86 wine works as-is when FEX (or box64) is registered with binfmt_misc;
 *   otherwise set e.g. {@code FEXInterpreter /opt/wine/bin/wine}.</li>
 *   <li>macOS: the first wine found in the usual Homebrew / Wine.app locations (an app started from Finder
 *   does not see the shell's PATH), else {@code wine}.</li>
 * </ul>
 * The wine prefix comes from the {@code WINEPREFIX} environment variable, as usual.
 */
public final class WineCommand {

  static final String PROPERTY = "taf.wineCommand";
  static final String ENV = "TAF_WINE_COMMAND";

  static final List<String> MAC_CANDIDATES = List.of(
      "/opt/homebrew/bin/wine",
      "/opt/homebrew/bin/wine64",
      "/usr/local/bin/wine",
      "/usr/local/bin/wine64",
      "/Applications/Wine Crossover.app/Contents/Resources/wine/bin/wine",
      "/Applications/Wine Crossover.app/Contents/Resources/wine/bin/wine64",
      "/Applications/Wine Stable.app/Contents/Resources/wine/bin/wine",
      "/Applications/Wine Stable.app/Contents/Resources/wine/bin/wine64"
  );

  private WineCommand() {
  }

  /**
   * The wine command with the player's launch settings ({@link WineLaunchSettings}: sync mode, Metal HUD, ...) put in
   * front as {@code /usr/bin/env NAME=value}, so every launch through here gets them.
   *
   * <p>macOS strips {@code DYLD_*} variables from the environment of system binaries such as /usr/bin/env (System
   * Integrity Protection), and the bundled wine finds its own FreeType through {@code DYLD_FALLBACK_LIBRARY_PATH},
   * which the app's launcher sets. So the client's {@code DYLD_*} variables are passed to env as arguments too.
   */
  public static List<String> get() {
    return withSettings(wine(), WineLaunchSettings.load().environment(HostPlatform.isMac()), System.getenv(),
        HostPlatform.runsExeThroughWine());
  }

  static List<String> withSettings(List<String> wine, java.util.Map<String, String> settings,
                                   java.util.Map<String, String> clientEnv, boolean throughWine) {
    if (!throughWine || settings.isEmpty()) {
      return wine;
    }
    List<String> command = new java.util.ArrayList<>();
    command.add("/usr/bin/env");
    clientEnv.entrySet().stream()
        .filter(e -> e.getKey().startsWith("DYLD_") && !settings.containsKey(e.getKey()))
        .sorted(java.util.Map.Entry.comparingByKey())
        .forEach(e -> command.add(e.getKey() + "=" + e.getValue()));
    settings.forEach((name, value) -> command.add(name + "=" + value));
    command.addAll(wine);
    return command;
  }

  /** The wine command itself (the wine binary, or the configured command), without launch settings. */
  public static List<String> wine() {
    String configured = System.getProperty(PROPERTY, System.getenv(ENV));
    if (configured != null && !configured.isBlank()) {
      return parse(configured);
    }
    if (HostPlatform.isMac()) {
      for (String candidate : MAC_CANDIDATES) {
        if (Files.isExecutable(Path.of(candidate))) {
          return List.of(candidate);
        }
      }
      // Wine app bundles under any name, e.g. /Applications/Wine-11.13 or "Wine Staging.app"
      Path found = findInApplications(Path.of("/Applications"));
      if (found != null) {
        return List.of(found.toString());
      }
    }
    return List.of("wine");
  }

  /**
   * The Windows form of an absolute host path, for values a Windows program stores and later hands back to Windows
   * APIs (e.g. the DirectPlay lobby registration's Path and CurrentDirectory). Wine maps drive Z: to the host root,
   * so {@code /Users/me/TA} becomes {@code Z:\Users\me\TA}. Relative paths and paths that already have a drive
   * letter are returned unchanged.
   */
  public static String toWindowsPath(Path path) {
    String s = path.toString();
    if (!s.startsWith("/")) {
      return s;
    }
    return "Z:" + s.replace('/', '\\');
  }

  static Path findInApplications(Path applications) {
    try (var entries = Files.newDirectoryStream(applications, "Wine*")) {
      for (Path app : entries) {
        for (String name : List.of("wine", "wine64")) {
          Path wine = app.resolve("Contents/Resources/wine/bin").resolve(name);
          if (Files.isExecutable(wine)) {
            return wine;
          }
        }
      }
    } catch (java.io.IOException | RuntimeException e) {
      // no /Applications or unreadable: fall back to plain "wine"
    }
    return null;
  }

  static List<String> parse(String configured) {
    if (configured == null || configured.isBlank()) {
      return List.of("wine");
    }
    String trimmed = configured.trim();
    // A path to a wine binary may contain spaces (e.g. ".../TA Forever.app/.../Wine Staging.app/.../wine")
    if (Files.isRegularFile(Path.of(trimmed))) {
      return List.of(trimmed);
    }
    return Arrays.asList(trimmed.split("\\s+"));
  }
}
