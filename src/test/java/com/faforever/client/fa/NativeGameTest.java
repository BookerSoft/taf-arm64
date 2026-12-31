package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NativeGameTest {

  @TempDir
  Path dir;

  private Path program(String path) throws IOException {
    Path file = dir.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "#!/bin/sh\n");
    assertTrue(file.toFile().setExecutable(true));
    return file;
  }

  @Test
  public void onlyTaNativeIsNative() {
    assertTrue(NativeGame.isNative(Path.of("/games/ta/ta-native")));
    assertFalse(NativeGame.isNative(Path.of("/games/ta-native/TotalA.exe")));
    assertFalse(NativeGame.isNative(Path.of("/games/ta/ta-native.exe")));
    assertFalse(NativeGame.isNative(null));
  }

  @Test
  public void originalProgramStandsInForTaNative() {
    assertEquals(Path.of("TotalA.exe"), NativeGame.originalExe(Path.of("/games/ta/ta-native")));
    assertEquals(Path.of("ProTA.exe"), NativeGame.originalExe(Path.of("/games/ta/ProTA.exe")));
  }

  @Test
  public void helperBesideTheGameComesFirst() throws IOException {
    Path bundled = program("app/bin/ta-native/talauncher");
    Path game = dir.resolve("game/ta-native");
    assertEquals(bundled, NativeGame.helper("talauncher", game, dir.resolve("app/bin")));
    Path own = program("game/talauncher");
    assertEquals(own, NativeGame.helper("talauncher", game, dir.resolve("app/bin")));
  }

  @Test
  public void missingHelperIsNamed() {
    IOException e = assertThrows(IOException.class,
        () -> NativeGame.helper("gpgnet4ta", dir.resolve("game/ta-native"), dir.resolve("app/bin")));
    assertTrue(e.getMessage().contains("gpgnet4ta"));
  }

  @Test
  public void replayGoesToThePlaintextPort() {
    assertEquals(Optional.of("replay.example:15000/7"), NativeGame.demoCompilerUrl("replay.example:15443/7", true, 15000));
    assertEquals(Optional.of("replay.example:15000/7"), NativeGame.demoCompilerUrl("replay.example:15000/7", false, 0));
    assertEquals(Optional.empty(), NativeGame.demoCompilerUrl("replay.example:15443/7", true, 0));
  }

  @Test
  public void offlineCommandKeepsTheOptions() {
    assertEquals(List.of("/games/my ta/ta-native", "--game", "/games/my ta", "-c", "ProTA.ini"),
        NativeGame.offlineCommand(Path.of("/games/my ta/ta-native"), " -c  ProTA.ini "));
    assertEquals(List.of("/games/ta/ta-native", "--game", "/games/ta"),
        NativeGame.offlineCommand(Path.of("/games/ta/ta-native"), ""));
  }
}
