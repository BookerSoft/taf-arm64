package com.faforever.client.fa.oa;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Maps the host OS/architecture onto the release asset names used by Open Annihilation
 * ({@code open-annihilation-vX.Y.Z-<platform>.zip}).
 */
public final class OaPlatform {

  private OaPlatform() {
  }

  public static String current() {
    return of(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
  }

  public static String of(String osName, String osArch) {
    String os = osName.toLowerCase(Locale.ROOT);
    String arch = osArch.toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      // windows-arm64 is "experimental" upstream and is not picked automatically
      return arch.equals("x86") || arch.equals("i386") ? "windows-x86" : "windows-x64";
    }
    if (os.contains("mac") || os.contains("darwin")) {
      return "macos-universal";
    }
    if (arch.contains("aarch64") || arch.equals("arm64")) {
      return "linux-arm64";
    }
    if (arch.startsWith("arm")) {
      return "linux-armhf";
    }
    return "linux-x86_64";
  }

  public static boolean isWindows() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
  }

  public static boolean isMac() {
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    return os.contains("mac") || os.contains("darwin");
  }

  /** Where the macOS installer (.pkg) puts Open Annihilation. */
  public static final Path MAC_APP = Path.of("/Applications/Open Annihilation.app");

  /**
   * The executable to run for a path the user picked. On macOS the file chooser hands back the app bundle
   * ({@code Open Annihilation.app}), which is a folder: use the binary in its {@code Contents/MacOS}.
   */
  public static Path resolveExecutable(Path picked) {
    if (picked == null || picked.getFileName() == null || !picked.getFileName().toString().endsWith(".app") || !Files.isDirectory(picked)) {
      return picked;
    }
    Path macOs = picked.resolve("Contents").resolve("MacOS");
    Path preferred = macOs.resolve("open-annihilation");
    if (Files.isRegularFile(preferred)) {
      return preferred;
    }
    try (Stream<Path> files = Files.list(macOs)) {
      Optional<Path> only = files.filter(Files::isRegularFile).filter(Files::isExecutable).findFirst();
      return only.orElse(picked);
    } catch (IOException e) {
      return picked;
    }
  }

  /** The installed macOS app's executable, if Open Annihilation was installed with its .pkg. */
  public static Optional<Path> installedMacApp() {
    if (!isMac() || !Files.isDirectory(MAC_APP)) {
      return Optional.empty();
    }
    Path exe = resolveExecutable(MAC_APP);
    return Files.isRegularFile(exe) ? Optional.of(exe) : Optional.empty();
  }

  /** File name of the OA executable inside a release zip. */
  public static String executableName(String platform) {
    if (platform.startsWith("windows")) {
      return "open-annihilation.exe";
    }
    return "open-annihilation";
  }
}
