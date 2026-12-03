package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GamePermissionsTest {

  @Test
  void fixesReadOnlyFilesLockedFoldersAndQuarantine(@TempDir Path dir) throws Exception {
    assumeTrue(Files.getFileStore(dir).supportsFileAttributeView("posix"));
    Path game = Files.createDirectories(dir.resolve("TA"));
    Path exe = Files.writeString(game.resolve("TotalA.exe"), "MZ");
    Path ini = Files.writeString(game.resolve("ProTA.ini"), "x");
    Path maps = Files.createDirectories(game.resolve("maps"));
    Path map = Files.writeString(maps.resolve("map.ufo"), "y");
    Path outside = Files.writeString(dir.resolve("outside.txt"), "z");
    Files.createSymbolicLink(game.resolve("link"), outside);
    boolean mac = System.getProperty("os.name").toLowerCase().contains("mac");
    if (mac) {
      new ProcessBuilder("xattr", "-w", GamePermissions.QUARANTINE, "0081;00000000;Test;", ini.toString()).start().waitFor();
    }
    // (set while the file is still writable)
    Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("r--r--r--"));
    Files.setPosixFilePermissions(ini, PosixFilePermissions.fromString("r--------"));
    Files.setPosixFilePermissions(map, PosixFilePermissions.fromString("r--------"));
    Files.setPosixFilePermissions(outside, PosixFilePermissions.fromString("r--------"));
    Files.setPosixFilePermissions(maps, PosixFilePermissions.fromString("r--------"));
    GamePermissions.Result result = GamePermissions.fix(game, mac, () -> false);

    assertTrue(Files.getPosixFilePermissions(exe).contains(PosixFilePermission.OWNER_WRITE));
    assertTrue(Files.getPosixFilePermissions(exe).contains(PosixFilePermission.OWNER_EXECUTE));
    assertTrue(Files.getPosixFilePermissions(ini).contains(PosixFilePermission.OWNER_WRITE));
    assertFalse(Files.getPosixFilePermissions(ini).contains(PosixFilePermission.OWNER_EXECUTE));
    assertTrue(Files.getPosixFilePermissions(maps).contains(PosixFilePermission.OWNER_EXECUTE));
    assertTrue(Files.getPosixFilePermissions(map).contains(PosixFilePermission.OWNER_WRITE), "file in a locked folder");
    // the symlink target outside the folder is left alone
    assertFalse(Files.getPosixFilePermissions(outside).contains(PosixFilePermission.OWNER_WRITE));
    assertEquals(4, result.permissionsChanged());
    assertEquals(0, result.failures());
    assertTrue(result.writable());
    if (mac) {
      Process check = new ProcessBuilder("xattr", ini.toString()).start();
      String names = new String(check.getInputStream().readAllBytes());
      check.waitFor();
      assertFalse(names.contains(GamePermissions.QUARANTINE), names);
      assertEquals(1, result.quarantineRemoved());
    }
    assertTrue(result.summary().startsWith("Fixed permissions on 4 items."), result.summary());

    GamePermissions.Result again = GamePermissions.fix(game, mac, () -> false);
    assertEquals(0, again.permissionsChanged());
    assertTrue(again.summary().startsWith("Permissions OK"), again.summary());
  }

  @Test
  void stopsWhenCancelled(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("a.txt"), "a");
    GamePermissions.Result result = GamePermissions.fix(dir, false, () -> true);
    assertTrue(result.cancelled());
  }
}
