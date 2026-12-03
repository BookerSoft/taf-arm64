package com.faforever.client.os;

import java.util.Locale;

/**
 * Pure-Java OS checks.
 *
 * <p>Replaces {@code com.faforever.client.os.OsPlatform.isXxx()}: BridJ's {@code Platform} class loads its native library in its
 * static initializer, and BridJ 0.7.0 ships no arm64 library (its "darwin_universal" dylib is x86 only, and
 * there is no linux arm64 one), so merely asking "is this Linux?" crashed the client on Apple Silicon and
 * arm64 Linux with {@code UnsatisfiedLinkError: org.bridj.Platform.sizeOf_ptrdiff_t()}.
 */
public final class OsPlatform {

  private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

  private OsPlatform() {
  }

  public static boolean isWindows() {
    return OS_NAME.startsWith("windows");
  }

  public static boolean isWindows7() {
    return OS_NAME.equals("windows 7");
  }

  public static boolean isLinux() {
    return OS_NAME.startsWith("linux");
  }

  public static boolean isMacOSX() {
    return OS_NAME.startsWith("mac") || OS_NAME.startsWith("darwin");
  }
}
