package com.faforever.client.fa;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class HostPlatformTest {

  private static final Path EXE = Path.of("/opt/taf/natives/bin/gpgnet4ta.exe");
  private static final Path ELF = Path.of("/opt/taf/natives/bin/gpgnet4ta");

  @Test
  public void exeGoesThroughWineWhereRequired() {
    assertEquals(List.of("/opt/homebrew/bin/wine", EXE.toString()),
        HostPlatform.commandFor(EXE, true, List.of("/opt/homebrew/bin/wine")));
  }

  @Test
  public void nativeHelperNeverGoesThroughWine() {
    assertEquals(List.of(ELF.toString()), HostPlatform.commandFor(ELF, true, List.of("wine")));
  }

  @Test
  public void windowsStartsExeDirectly() {
    assertEquals(List.of(EXE.toString()), HostPlatform.commandFor(EXE, false, List.of("wine")));
  }

  @Test
  public void wineCommandIsSplitOnWhitespace() {
    assertEquals(List.of("FEXInterpreter", "/opt/wine/bin/wine"), WineCommand.parse("  FEXInterpreter   /opt/wine/bin/wine "));
    assertEquals(List.of("wine"), WineCommand.parse(" "));
  }
}
