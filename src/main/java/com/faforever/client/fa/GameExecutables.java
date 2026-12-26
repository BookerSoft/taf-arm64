package com.faforever.client.fa;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The file names a Total Annihilation install's game executable can have, and how to find it in a folder.
 *
 * <ul>
 *   <li>Linux/macOS: {@code ta-native} (a native build, started directly), then {@code TotalA.exe} (through wine).</li>
 *   <li>Windows: {@code ta-native.exe}, then {@code TotalA.exe}.</li>
 * </ul>
 * Names are matched case-insensitively, since Windows installs copied to a Mac or Linux often have
 * {@code TOTALA.EXE} or {@code totala.exe}.
 */
public final class GameExecutables {

  public static final String TOTALA_EXE = "TotalA.exe";
  public static final String TA_NATIVE = "ta-native";
  public static final String TA_NATIVE_EXE = "ta-native.exe";

  private GameExecutables() {
  }

  /** The game executable names this host accepts, best first. */
  public static List<String> names() {
    return names(com.faforever.client.os.OsPlatform.isWindows());
  }

  static List<String> names(boolean windows) {
    return windows ? List.of(TA_NATIVE_EXE, TOTALA_EXE) : List.of(TA_NATIVE, TOTALA_EXE);
  }

  /** Whether {@code fileName} is one of the game executable names this host accepts. */
  public static boolean isGameExecutableName(String fileName) {
    return isGameExecutableName(fileName, names());
  }

  static boolean isGameExecutableName(String fileName, List<String> names) {
    return fileName != null && names.stream().anyMatch(n -> n.equalsIgnoreCase(fileName));
  }

  /** The game executable in {@code folder} (the first of {@link #names()} that is there), if any. */
  public static Optional<Path> find(Path folder) {
    return find(folder, names());
  }

  public static Optional<Path> find(Path folder, List<String> names) {
    if (folder == null || !Files.isDirectory(folder)) {
      return Optional.empty();
    }
    List<Path> files;
    try (Stream<Path> list = Files.list(folder)) {
      files = list.filter(Files::isRegularFile).toList();
    } catch (IOException | RuntimeException e) {
      return Optional.empty();
    }
    for (String name : names) {
      for (Path file : files) {
        if (file.getFileName().toString().equalsIgnoreCase(name)) {
          return Optional.of(file);
        }
      }
    }
    return Optional.empty();
  }

  /** Whether {@code folder} holds a game executable. */
  public static boolean existsIn(Path folder) {
    return find(folder).isPresent();
  }

  /**
   * The executable to start for an install: the best one found in {@code installFolder}, else {@code stored}
   * (the path saved in the preferences).
   */
  public static Path resolve(Path installFolder, Path stored) {
    return find(installFolder).orElse(stored);
  }

  /** Whether {@code executable} is a native build (ta-native), which is started directly and never through wine. */
  public static boolean isNative(Path executable) {
    return executable != null
        && !executable.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe");
  }
}
