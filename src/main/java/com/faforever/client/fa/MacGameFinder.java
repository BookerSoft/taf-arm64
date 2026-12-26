package com.faforever.client.fa;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * On macOS Total Annihilation usually lives inside an app bundle (a wine wrapper such as
 * {@code TafClient.app/Contents/Resources/prefix/drive_c/TAF/other}). This finds the folder holding
 * {@code TotalA.exe} inside such bundles, so the install dialog can fill it in for "I already have X".
 */
@Slf4j
public final class MacGameFinder {

  private static final int MAX_DEPTH_IN_APP = 10;
  /** Folders inside a wrapper that never hold the game but are large (wine itself, Windows system dirs). */
  private static final Set<String> SKIP_DIRS = Set.of(
      "frameworks", "lib", "lib64", "share", "include", "bin", "windows", "system32", "syswow64",
      "programdata", "users", "_codesignature", "plugins", "macos", "dosdevices", "maps", "music", "docs");
  private static final List<String> REQUIRED_DLLS = List.of("playx.dll", "draw.dll", "musi.dll");

  private MacGameFinder() {
  }

  /**
   * @return the folder containing TotalA.exe that best matches the mod, searching app bundles in the usual places
   */
  public static Optional<Path> findInstallFolder(String technicalName, String displayName) {
    if (!HostPlatform.isMac()) {
      return Optional.empty();
    }
    List<Path> candidates = findCandidates(searchRoots());
    if (!BASE_GAME_MODS.contains(technicalName)) {
      // a mod needs its own copy: only take a folder that is named after it, never plain TA's
      candidates = candidates.stream().filter(folder -> mentions(folder, technicalName, displayName)).toList();
    }
    return pickBest(candidates, technicalName, displayName);
  }

  /** Plain Total Annihilation (tacc) and "other" (custom) run from any TA folder. */
  private static final Set<String> BASE_GAME_MODS = Set.of("tacc", "other");

  private static boolean mentions(Path folder, String technicalName, String displayName) {
    String path = folder.toString().toLowerCase(Locale.ROOT);
    return (technicalName != null && path.contains(technicalName.toLowerCase(Locale.ROOT)))
        || (displayName != null && !displayName.isBlank() && path.contains(displayName.toLowerCase(Locale.ROOT)));
  }

  /** If {@code picked} is an app bundle, the folder holding TotalA.exe inside it; otherwise {@code picked}. */
  public static Path resolveAppBundle(Path picked, String technicalName, String displayName) {
    if (picked == null || !isAppBundle(picked)) {
      return picked;
    }
    List<Path> found = new ArrayList<>();
    collectInApp(picked, found);
    return pickBest(found, technicalName, displayName).orElse(picked);
  }

  static List<Path> searchRoots() {
    Path home = Path.of(System.getProperty("user.home"));
    List<Path> roots = new ArrayList<>(List.of(Path.of("/Applications"), home.resolve("Applications"),
        home.resolve("Desktop"), home.resolve("Downloads"), home.resolve("Games"), home.resolve("games"), home));
    // one level of sub folders on the Desktop, e.g. ~/Desktop/Files/Total Annihilation.app
    try (Stream<Path> desktop = Files.list(home.resolve("Desktop"))) {
      desktop.filter(Files::isDirectory).filter(p -> !isAppBundle(p)).forEach(roots::add);
    } catch (IOException ignored) {
    }
    return roots;
  }

  static List<Path> findCandidates(List<Path> roots) {
    List<Path> found = new ArrayList<>();
    for (Path root : roots) {
      if (!Files.isDirectory(root)) {
        continue;
      }
      try (Stream<Path> entries = Files.list(root)) {
        entries.filter(MacGameFinder::isAppBundle).forEach(app -> collectInApp(app, found));
      } catch (IOException e) {
        log.debug("Could not list {}", root, e);
      }
    }
    return found.stream().distinct().toList();
  }

  private static void collectInApp(Path app, List<Path> found) {
    try {
      Files.walkFileTree(app, EnumSet.noneOf(FileVisitOption.class), MAX_DEPTH_IN_APP, new SimpleFileVisitor<>() {
        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
          String name = dir.getFileName() == null ? "" : dir.getFileName().toString().toLowerCase(Locale.ROOT);
          return !dir.equals(app) && SKIP_DIRS.contains(name) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
          if (attrs.isRegularFile() && GameExecutables.isGameExecutableName(file.getFileName().toString())) {
            found.add(file.getParent());
          }
          return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
          return FileVisitResult.CONTINUE;
        }
      });
    } catch (IOException e) {
      log.debug("Could not search {}", app, e);
    }
  }

  static Optional<Path> pickBest(List<Path> candidates, String technicalName, String displayName) {
    return candidates.stream().max(Comparator.comparingInt(folder -> score(folder, technicalName, displayName)));
  }

  private static int score(Path folder, String technicalName, String displayName) {
    String path = folder.toString().toLowerCase(Locale.ROOT);
    String last = folder.getFileName() == null ? "" : folder.getFileName().toString().toLowerCase(Locale.ROOT);
    int score = 0;
    if (technicalName != null && last.equals(technicalName.toLowerCase(Locale.ROOT))) {
      score += 100;
    } else if (technicalName != null && path.contains(technicalName.toLowerCase(Locale.ROOT))) {
      score += 40;
    }
    if (displayName != null && !displayName.isBlank() && path.contains(displayName.toLowerCase(Locale.ROOT))) {
      score += 40;
    }
    if (hasRequiredDlls(folder)) {
      score += 20;
    }
    if (Files.isWritable(folder)) {
      score += 5;
    }
    return score;
  }

  private static boolean hasRequiredDlls(Path folder) {
    try (Stream<Path> files = Files.list(folder)) {
      List<String> names = files.map(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)).toList();
      return REQUIRED_DLLS.stream().allMatch(dll -> names.stream().anyMatch(n -> n.endsWith(dll)));
    } catch (IOException e) {
      return false;
    }
  }

  private static boolean isAppBundle(Path path) {
    return path.getFileName() != null && path.getFileName().toString().endsWith(".app") && Files.isDirectory(path);
  }
}
