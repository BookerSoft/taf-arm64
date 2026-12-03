package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DxmtSupportTest {

  private static Path wine(Path root, boolean dxmtDlls, String winemacContent) throws Exception {
    Path bin = Files.createDirectories(root.resolve("wine/bin"));
    Path lib = root.resolve("wine/lib/wine");
    Files.createDirectories(lib.resolve("i386-windows"));
    Files.createDirectories(lib.resolve("x86_64-unix"));
    Files.writeString(lib.resolve("x86_64-unix/winemac.so"), winemacContent);
    if (dxmtDlls) {
      Files.writeString(lib.resolve("i386-windows/d3d11.dll"), "MZ");
      Files.writeString(lib.resolve("i386-windows/winemetal.dll"), "MZ");
      Files.writeString(lib.resolve("x86_64-unix/winemetal.so"), "x");
    }
    return Files.writeString(bin.resolve("wine"), "#!");
  }

  @Test
  void readyNeedsDllsAndMacDriverExports(@TempDir Path dir) throws Exception {
    assertEquals(DxmtSupport.Status.READY,
        DxmtSupport.detect(wine(dir.resolve("cx"), true, "....macdrv_functions....")));
    assertEquals(DxmtSupport.Status.NO_METAL_EXPORTS,
        DxmtSupport.detect(wine(dir.resolve("heroic"), true, "....macdrv_get_cocoa_view....")));
    assertEquals(DxmtSupport.Status.NOT_PRESENT,
        DxmtSupport.detect(wine(dir.resolve("plain"), false, "....")));
    // CrossOver layout: DXMT in lib/dxmt next to lib/wine
    Path cx = wine(dir.resolve("crossover"), false, "....macdrv_functions....");
    Path dxmt = dir.resolve("crossover/wine/lib/dxmt");
    Files.createDirectories(dxmt.resolve("i386-windows"));
    Files.createDirectories(dxmt.resolve("x86_64-unix"));
    Files.writeString(dxmt.resolve("i386-windows/d3d11.dll"), "MZ");
    Files.writeString(dxmt.resolve("i386-windows/winemetal.dll"), "MZ");
    Files.writeString(dxmt.resolve("x86_64-unix/winemetal.so"), "x");
    assertEquals(DxmtSupport.Status.READY, DxmtSupport.detect(cx));
    assertEquals(DxmtSupport.Status.UNKNOWN, DxmtSupport.detect(dir.resolve("nowhere/wine")));
  }
}
