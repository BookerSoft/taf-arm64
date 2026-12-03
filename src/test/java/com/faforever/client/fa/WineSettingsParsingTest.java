package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WineSettingsParsingTest {

  private static final String USER_REG = """
      WINE REGISTRY Version 2
      ;; All keys relative to \\\\User\\\\S-1-5-21-0-0-0-1000

      #arch=win64

      [Control Panel\\\\Desktop] 1782426417
      #time=1dd04f1bba7203e
      "LogPixels"=dword:00000078
      "Wallpaper"=""

      [Software\\\\Wine] 1782426417
      "Version"="winxp"

      [Software\\\\Wine\\\\AppDefaults\\\\TotalA.exe\\\\DllOverrides] 1796160760
      "ddraw"="native,builtin"

      [Software\\\\Wine\\\\Fonts] 1796158530
      "Codepages"="1252,437"
      "LogPixels"=dword:00000060

      [Software\\\\Wine\\\\Mac Driver] 1796160760
      "RetinaMode"="y"
      "Quoted \\"name\\""="a \\"b\\" c:\\\\path"

      [Software\\\\Microsoft\\\\Windows\\\\CurrentVersion\\\\Explorer\\\\Shell Folders] 1782426417
      "Desktop"=str(2):"%USERPROFILE%\\\\Desktop"
      "Binary"=hex:01,02,\\
        03,04
      """;

  @Test
  void readsStringsDwordsAndExpandableStrings() {
    WineRegistryFile reg = WineRegistryFile.parse(USER_REG);

    assertEquals("winxp", reg.get("Software\\Wine", "Version"));
    assertEquals("120", reg.get("control panel\\desktop", "logpixels"));
    assertEquals("native,builtin", reg.get("Software\\Wine\\AppDefaults\\TotalA.exe\\DllOverrides", "ddraw"));
    assertEquals("y", reg.get("Software\\Wine\\Mac Driver", "RetinaMode"));
    assertEquals("a \"b\" c:\\path", reg.get("Software\\Wine\\Mac Driver", "Quoted \"name\""));
    assertEquals("%USERPROFILE%\\Desktop",
        reg.get("Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders", "Desktop"));
    assertEquals("", reg.get("Control Panel\\Desktop", "Wallpaper"));
  }

  @Test
  void skipsBinaryAndMissingValues() {
    WineRegistryFile reg = WineRegistryFile.parse(USER_REG);

    assertNull(reg.get("Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders", "Binary"));
    assertNull(reg.get("Software\\Wine\\Direct3D", "renderer"));
    assertFalse(reg.hasKey("Software\\Wine\\Direct3D"));
    assertTrue(reg.hasKey("software\\wine\\fonts"));
  }

  @Test
  void launchSettingsRoundTripAndEnvironment(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("wine-launch.properties");
    assertEquals(WineLaunchSettings.DEFAULTS, WineLaunchSettings.load(file));
    assertTrue(WineLaunchSettings.DEFAULTS.environment(true).isEmpty());

    WineLaunchSettings settings = new WineLaunchSettings(WineLaunchSettings.Sync.MSYNC, true, false);
    settings.save(file);

    assertEquals(settings, WineLaunchSettings.load(file));
    assertEquals(Map.of("WINEMSYNC", "1", "MTL_HUD_ENABLED", "1"), settings.environment(true));
    assertEquals(Map.of("WINEMSYNC", "1"), settings.environment(false));

    // ROSETTA_ADVERTISE_AVX crashes TA under the bundled wine, so an old "advertiseAvx=true" is never applied
    assertEquals(Map.of(), new WineLaunchSettings(WineLaunchSettings.Sync.NONE, false, true).environment(true));

    // DXMT options: saved, loaded, and applied on macOS only
    WineLaunchSettings dxmt = new WineLaunchSettings(WineLaunchSettings.Sync.NONE, false, false, true, true, true);
    dxmt.save(file);
    assertEquals(dxmt, WineLaunchSettings.load(file));
    Map<String, String> env = dxmt.environment(true);
    assertEquals("info", env.get("DXMT_LOG_LEVEL"));
    assertEquals(WineLaunchSettings.dxmtLogDir().toString(), env.get("DXMT_LOG_PATH"));
    assertEquals("1", env.get("DXMT_METALFX_SPATIAL_SWAPCHAIN"));
    assertEquals(WineLaunchSettings.dxmtShaderCacheDir().toString(), env.get("DXMT_SHADER_CACHE_PATH"));
    assertEquals(Map.of(), dxmt.environment(false));
  }
}
