package com.faforever.client.modtest;

import com.faforever.client.fa.WineRegistryFile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WineSettingsWindowTest {

  private static WineRegistryFile reg(String text) {
    return WineRegistryFile.parse(text);
  }

  @Test
  void windowsVersionPrefersUserVersionThenProductName() {
    assertEquals("winxp", WineSettingsWindow.windowsVersion(reg("[Software\\\\Wine]\n\"Version\"=\"winxp\"\n"), reg("")));
    WineRegistryFile xp = reg("[Software\\\\Microsoft\\\\Windows NT\\\\CurrentVersion]\n\"ProductName\"=\"Microsoft Windows XP\"\n");
    assertEquals("winxp", WineSettingsWindow.windowsVersion(reg(""), xp));
    WineRegistryFile win11 = reg("[Software\\\\Microsoft\\\\Windows NT\\\\CurrentVersion]\n"
        + "\"ProductName\"=\"Windows 10 Pro\"\n\"CurrentBuildNumber\"=\"22000\"\n");
    assertEquals("win11", WineSettingsWindow.windowsVersion(reg(""), win11));
    assertEquals("win10", WineSettingsWindow.windowsVersion(reg(""), reg("")));
  }

  @Test
  void dpiPrefersControlPanelThenWineFonts() {
    assertEquals(96, WineSettingsWindow.dpi(reg("")));
    assertEquals(96, WineSettingsWindow.dpi(reg("[Software\\\\Wine\\\\Fonts]\n\"LogPixels\"=dword:00000060\n")));
    assertEquals(144, WineSettingsWindow.dpi(reg("[Control Panel\\\\Desktop]\n\"LogPixels\"=dword:00000090\n"
        + "[Software\\\\Wine\\\\Fonts]\n\"LogPixels\"=dword:00000060\n")));
  }

  @Test
  void yesNoValues() {
    assertTrue(WineSettingsWindow.yes("y", false));
    assertTrue(WineSettingsWindow.yes("True", false));
    assertFalse(WineSettingsWindow.yes("n", true));
    assertTrue(WineSettingsWindow.yes(null, true));
  }

  @Test
  void regWriteArguments() {
    assertEquals(List.of("reg", "add", "HKCU\\Software\\Wine\\Mac Driver", "/v", "RetinaMode", "/t", "REG_SZ", "/d", "y", "/f"),
        new WineSettingsWindow.RegWrite(WineSettingsWindow.MAC_DRIVER, "RetinaMode", "REG_SZ", "y").arguments());
    assertEquals(List.of("reg", "delete", "HKCU\\Software\\Wine\\Direct3D", "/v", "renderer", "/f"),
        new WineSettingsWindow.RegWrite(WineSettingsWindow.DIRECT3D, "renderer", "REG_SZ", null).arguments());
  }
}
