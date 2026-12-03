package com.faforever.client.fa;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which flavour of the bundled helper tools (gpgnet4ta, maptool, faf-uid) this host uses, and how Windows
 * executables are started.
 *
 * <ul>
 *   <li>Linux: native ELF helpers; Windows .exe files (TotalA, talauncher, replayer) run through wine.
 *   On arm64 the x86-64 helpers run under FEX/box64 via binfmt_misc.</li>
 *   <li>macOS: there are no Mac builds of the helpers, so the Windows .exe builds are bundled and every one
 *   of them runs through wine (e.g. wine-crossover, which uses Rosetta 2 on Apple Silicon).</li>
 *   <li>Windows: .exe helpers, started directly.</li>
 * </ul>
 */
public final class HostPlatform {

  private HostPlatform() {
  }

  public static boolean isLinux() {
    return com.faforever.client.os.OsPlatform.isLinux();
  }

  public static boolean isMac() {
    return com.faforever.client.os.OsPlatform.isMacOSX();
  }

  /** True where the helper tools are native ELF binaries without an .exe suffix. */
  public static boolean hasNativeHelpers() {
    return isLinux();
  }

  /** True where Windows executables have to be started through wine. */
  public static boolean runsExeThroughWine() {
    return isLinux() || isMac();
  }

  /** File name of a bundled helper tool on this host, e.g. {@code gpgnet4ta} or {@code gpgnet4ta.exe}. */
  public static String helperName(String baseName) {
    return hasNativeHelpers() ? baseName : baseName + ".exe";
  }

  /** The command prefix that starts {@code executable}: wine plus the path for a .exe on Linux/macOS. */
  public static List<String> commandFor(Path executable) {
    return commandFor(executable, runsExeThroughWine(), WineCommand.get());
  }

  static List<String> commandFor(Path executable, boolean exeThroughWine, List<String> wine) {
    List<String> command = new ArrayList<>();
    String name = executable.getFileName().toString().toLowerCase(Locale.ROOT);
    if (exeThroughWine && name.endsWith(".exe")) {
      command.addAll(wine);
    }
    command.add(executable.toAbsolutePath().toString());
    return command;
  }
}
