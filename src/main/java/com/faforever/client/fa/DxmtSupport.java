package com.faforever.client.fa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Whether a wine build can run Direct3D 10/11 on Metal through DXMT (github.com/3Shain/dxmt), which is what cnc-ddraw's
 * renderer=direct3d11 needs to reach Metal on macOS. DXMT needs its DLLs in the wine (d3d11.dll and winemetal.dll for
 * 32-bit programs, winemetal.so) and a Mac driver that exports its Metal view functions: DXMT's winemetal looks up
 * {@code macdrv_functions} in winemac.so. CrossOver 24+ (and wines built from its source) export it; plain Gcenx/Heroic
 * "DXMT" builds ship the DLLs without it, and DXMT then logs "no exported symbols needed by DXMT".
 */
public final class DxmtSupport {

  public enum Status {
    READY("DXMT ready: Direct3D 11 runs on Metal with this wine (use cnc-ddraw's Direct3D 11 renderer)."),
    NO_METAL_EXPORTS("DXMT's files are in this wine, but its Mac driver lacks the Metal functions DXMT needs, so "
        + "Direct3D 11 can't reach Metal (it needs a CrossOver 24+ based wine)."),
    NOT_PRESENT("No DXMT in this wine: Direct3D 11 is translated by wine's own wined3d (OpenGL)."),
    UNKNOWN("Could not tell whether this wine has DXMT.");

    private final String text;

    Status(String text) {
      this.text = text;
    }

    public String text() {
      return text;
    }
  }

  private DxmtSupport() {
  }

  /** Checks the wine whose {@code bin/wine} (or {@code lib/wine/<arch>/wine} loader) is {@code wine}. */
  public static Status detect(Path wine) {
    Path libWine = libWine(wine);
    if (libWine == null) {
      return Status.UNKNOWN;
    }
    // CrossOver keeps DXMT beside wine in lib/dxmt instead of inside lib/wine
    boolean dlls = hasDxmtDlls(libWine) || hasDxmtDlls(libWine.resolveSibling("dxmt"));
    if (!dlls) {
      return Status.NOT_PRESENT;
    }
    Path winemac = libWine.resolve("x86_64-unix/winemac.so");
    try {
      String text = new String(Files.readAllBytes(winemac), StandardCharsets.ISO_8859_1);
      return text.contains("macdrv_functions") ? Status.READY : Status.NO_METAL_EXPORTS;
    } catch (IOException e) {
      return Status.UNKNOWN;
    }
  }

  private static boolean hasDxmtDlls(Path dir) {
    return Files.isRegularFile(dir.resolve("i386-windows/winemetal.dll"))
        && Files.isRegularFile(dir.resolve("i386-windows/d3d11.dll"))
        && Files.isRegularFile(dir.resolve("x86_64-unix/winemetal.so"));
  }

  /** {@code <wine>/lib/wine}, from {@code <wine>/bin/wine} or a loader inside {@code lib/wine/<arch>/}. */
  static Path libWine(Path wine) {
    if (wine == null) {
      return null;
    }
    Path dir = wine.toAbsolutePath().getParent();
    for (int i = 0; i < 4 && dir != null; i++, dir = dir.getParent()) {
      Path candidate = dir.resolve("lib/wine");
      if (Files.isDirectory(candidate.resolve("x86_64-unix"))) {
        return candidate;
      }
      if (dir.getFileName() != null && dir.getFileName().toString().equals("wine")
          && Files.isDirectory(dir.resolve("x86_64-unix"))) {
        return dir;
      }
    }
    return null;
  }
}
