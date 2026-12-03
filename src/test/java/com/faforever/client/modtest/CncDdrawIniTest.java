package com.faforever.client.modtest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CncDdrawIniTest {

  private static final String SAMPLE = """
      ; cnc-ddraw - https://github.com/FunkyFr3sh/cnc-ddraw\r
      [ddraw]\r
      ; Stretch to custom resolution, 0 = defaults to the size game requests\r
      width=0\r
      fullscreen=true\r
      windowed = false\r
      shader=Shaders\\interpolation\\catmull-rom-bilinear.glsl\r
      \r
      ; Total Annihilation\r
      [TotalA]\r
      singlecpu=false\r
      """;

  @Test
  void unchangedFileIsByteIdentical(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("ddraw.ini");
    byte[] original = (SAMPLE + "odd bytes: éÿ").getBytes(StandardCharsets.ISO_8859_1);
    Files.write(file, original);

    CncDdrawIni.read(file).write(file);

    assertArrayEquals(original, Files.readAllBytes(file));
  }

  @Test
  void editChangesOnlyThatLine() {
    CncDdrawIni ini = CncDdrawIni.parse(SAMPLE);

    assertTrue(ini.set("ddraw", "fullscreen", "false"));

    assertEquals(SAMPLE.replace("fullscreen=true\r", "fullscreen=false\r"), ini.toString());
  }

  @Test
  void keepsSpacingAroundValue() {
    CncDdrawIni ini = CncDdrawIni.parse(SAMPLE);

    ini.set("DDRAW", "Windowed", "true");

    assertEquals(SAMPLE.replace("windowed = false\r", "windowed = true\r"), ini.toString());
  }

  @Test
  void settingTheSameValueChangesNothing() {
    CncDdrawIni ini = CncDdrawIni.parse(SAMPLE);

    assertFalse(ini.set("ddraw", "width", "0"));
    assertEquals(SAMPLE, ini.toString());
  }

  @Test
  void readsSectionsSeparately() {
    CncDdrawIni ini = CncDdrawIni.parse(SAMPLE);

    assertEquals("Shaders\\interpolation\\catmull-rom-bilinear.glsl", ini.get("ddraw", "shader"));
    assertEquals("false", ini.get("TotalA", "singlecpu"));
    assertNull(ini.get("ddraw", "singlecpu"));
    assertTrue(ini.hasSection("totala"));
  }

  @Test
  void newKeyGoesAfterLastKeyOfSectionWithFileLineEndings() {
    CncDdrawIni ini = CncDdrawIni.parse(SAMPLE);

    ini.set("ddraw", "vsync", "true");

    assertEquals(SAMPLE.replace("catmull-rom-bilinear.glsl\r\n", "catmull-rom-bilinear.glsl\r\nvsync=true\r\n"),
        ini.toString());
    assertNull(ini.get("TotalA", "vsync"));
  }

  @Test
  void sameValueTreatsBooleansAndHexAlike() {
    assertTrue(CncDdrawSettingsWindow.sameValue("0x0D", "13"));
    assertTrue(CncDdrawSettingsWindow.sameValue("yes", "true"));
    assertTrue(CncDdrawSettingsWindow.sameValue("FALSE", "false"));
    assertFalse(CncDdrawSettingsWindow.sameValue("opengl", "auto"));
  }

  @Test
  void borderlessSetsPresentationKeys(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    java.nio.file.Path ini = dir.resolve("ddraw.ini");
    java.nio.file.Files.writeString(ini, "[ddraw]\r\nfullscreen=false\r\nwindowed=false\r\ntoggle_borderless=false\r\n"
        + "toggle_upscaled=true\r\nrenderer=opengl\r\n");
    CncDdraw.useBorderless(ini);
    CncDdrawIni settings = CncDdrawIni.read(ini);
    org.junit.jupiter.api.Assertions.assertEquals("true", settings.get("ddraw", "windowed"));
    org.junit.jupiter.api.Assertions.assertEquals("true", settings.get("ddraw", "fullscreen"));
    org.junit.jupiter.api.Assertions.assertEquals("true", settings.get("ddraw", "toggle_borderless"));
    org.junit.jupiter.api.Assertions.assertEquals("false", settings.get("ddraw", "toggle_upscaled"));
    org.junit.jupiter.api.Assertions.assertEquals("opengl", settings.get("ddraw", "renderer"));
  }

  @Test
  void direct3d11RendererIsDetectedAndMapped(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    java.nio.file.Path plain = java.nio.file.Files.writeString(dir.resolve("plain.dll"), "MZ cnc-ddraw opengl direct3d9");
    java.nio.file.Path d3d11 = java.nio.file.Files.writeString(dir.resolve("d3d11.dll"), "MZ cnc-ddraw direct3d11");
    org.junit.jupiter.api.Assertions.assertFalse(CncDdraw.supportsDirect3d11(plain));
    org.junit.jupiter.api.Assertions.assertTrue(CncDdraw.supportsDirect3d11(d3d11));
    org.junit.jupiter.api.Assertions.assertEquals("direct3d11", CncDdrawSettingsWindow.rendererValue("Direct3D 11"));
    org.junit.jupiter.api.Assertions.assertEquals("direct3d11",
        CncDdrawSettingsWindow.rendererValue(CncDdrawSettingsWindow.DIRECT3D_11_NEEDS_DXMT));
    org.junit.jupiter.api.Assertions.assertEquals("opengl", CncDdrawSettingsWindow.rendererValue("OpenGL"));
    org.junit.jupiter.api.Assertions.assertEquals("auto", CncDdrawSettingsWindow.rendererValue("Automatic"));
  }
}
