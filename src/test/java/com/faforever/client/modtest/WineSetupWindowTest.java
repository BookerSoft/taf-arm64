package com.faforever.client.modtest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WineSetupWindowTest {

  private static byte[] dll(String marker) {
    byte[] bytes = new byte[256];
    bytes[0] = 'M';
    bytes[1] = 'Z';
    if (marker != null) {
      byte[] m = marker.getBytes(StandardCharsets.US_ASCII);
      System.arraycopy(m, 0, bytes, 64, m.length);
    }
    return bytes;
  }

  @Test
  void detectsPrefixAndDirectPlayState(@TempDir Path prefix) throws Exception {
    assertFalse(WineSetupWindow.prefixExists(prefix));
    assertFalse(WineSetupWindow.nativeDirectPlay(prefix));

    Files.writeString(prefix.resolve("system.reg"), "WINE REGISTRY Version 2\n");
    Path syswow64 = Files.createDirectories(prefix.resolve("drive_c/windows/syswow64"));
    Files.write(syswow64.resolve("dplayx.dll"), dll("Wine builtin DLL"));
    assertTrue(WineSetupWindow.prefixExists(prefix));
    assertFalse(WineSetupWindow.nativeDirectPlay(prefix));

    Files.write(syswow64.resolve("dplayx.dll"), dll(null));
    assertTrue(WineSetupWindow.nativeDirectPlay(prefix));
  }
}
