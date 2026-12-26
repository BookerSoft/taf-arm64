package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameExecutablesTest {

  @TempDir
  Path dir;

  @Test
  void namesPerOs() {
    assertEquals(List.of("ta-native", "TotalA.exe"), GameExecutables.names(false));
    assertEquals(List.of("ta-native.exe", "TotalA.exe"), GameExecutables.names(true));
  }

  @Test
  void prefersTaNativeOverTotalA() throws Exception {
    Files.createFile(dir.resolve("TotalA.exe"));
    Files.createFile(dir.resolve("ta-native"));
    Files.createFile(dir.resolve("ta-native.exe"));
    assertEquals(dir.resolve("ta-native"), GameExecutables.find(dir, GameExecutables.names(false)).orElseThrow());
    assertEquals(dir.resolve("ta-native.exe"), GameExecutables.find(dir, GameExecutables.names(true)).orElseThrow());
  }

  @Test
  void fallsBackToTotalACaseInsensitive() throws Exception {
    Files.createFile(dir.resolve("TOTALA.EXE"));
    assertEquals(dir.resolve("TOTALA.EXE"), GameExecutables.find(dir, GameExecutables.names(false)).orElseThrow());
  }

  @Test
  void linuxIgnoresTaNativeExeAndWindowsIgnoresTaNative() throws Exception {
    Files.createFile(dir.resolve("ta-native.exe"));
    assertEquals(Optional.empty(), GameExecutables.find(dir, GameExecutables.names(false)));
    Files.delete(dir.resolve("ta-native.exe"));
    Files.createFile(dir.resolve("ta-native"));
    assertEquals(Optional.empty(), GameExecutables.find(dir, GameExecutables.names(true)));
  }

  @Test
  void emptyOrMissingFolder() {
    assertEquals(Optional.empty(), GameExecutables.find(dir, GameExecutables.names(false)));
    assertEquals(Optional.empty(), GameExecutables.find(dir.resolve("nope"), GameExecutables.names(false)));
    assertEquals(Optional.empty(), GameExecutables.find(null, GameExecutables.names(false)));
  }

  @Test
  void nameMatchAndNative() {
    assertTrue(GameExecutables.isGameExecutableName("TA-Native", GameExecutables.names(false)));
    assertTrue(GameExecutables.isGameExecutableName("totala.exe", GameExecutables.names(true)));
    assertFalse(GameExecutables.isGameExecutableName("ta-native", GameExecutables.names(true)));
    assertTrue(GameExecutables.isNative(Path.of("/g/ta-native")));
    assertFalse(GameExecutables.isNative(Path.of("/g/ta-native.exe")));
    assertFalse(GameExecutables.isNative(Path.of("/g/TotalA.exe")));
  }

  @Test
  void commandRunsNativeDirectlyAndExeThroughWine() {
    List<String> wine = List.of("/usr/bin/wine");
    assertEquals(List.of(Path.of("/g/ta-native").toAbsolutePath().toString()),
        TotalAnnihilationService.getTotalACommand(Path.of("/g/ta-native"), true, wine));
    assertEquals(List.of("/usr/bin/wine", "TotalA.exe"),
        TotalAnnihilationService.getTotalACommand(Path.of("/g/TotalA.exe"), true, wine));
    assertEquals(List.of("/usr/bin/wine", "ta-native.exe"),
        TotalAnnihilationService.getTotalACommand(Path.of("/g/ta-native.exe"), true, wine));
    assertEquals(List.of("ta-native.exe"),
        TotalAnnihilationService.getTotalACommand(Path.of("C:/g/ta-native.exe"), false, wine));
  }
}
