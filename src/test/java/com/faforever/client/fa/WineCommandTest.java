package com.faforever.client.fa;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WineCommandTest {

  private static final List<String> WINE = List.of("/App/wine/bin/wine");

  @Test
  void noSettingsRunsWineDirectly() {
    assertEquals(WINE, WineCommand.withSettings(WINE, Map.of(), Map.of("DYLD_FALLBACK_LIBRARY_PATH", "/App/wine/lib"), true));
  }

  @Test
  void notThroughWineIgnoresSettings() {
    assertEquals(WINE, WineCommand.withSettings(WINE, Map.of("WINEMSYNC", "1"), Map.of(), false));
  }

  @Test
  void dyldVariablesArePassedToEnvAsArguments() {
    Map<String, String> settings = new LinkedHashMap<>();
    settings.put("WINEMSYNC", "1");
    Map<String, String> clientEnv = Map.of(
        "DYLD_FALLBACK_LIBRARY_PATH", "/App/wine/lib:/usr/lib",
        "HOME", "/Users/me");
    assertEquals(
        List.of("/usr/bin/env", "DYLD_FALLBACK_LIBRARY_PATH=/App/wine/lib:/usr/lib", "WINEMSYNC=1", "/App/wine/bin/wine"),
        WineCommand.withSettings(WINE, settings, clientEnv, true));
  }

  @Test
  void settingsWinOverTheClientsDyldVariables() {
    Map<String, String> settings = Map.of("DYLD_FALLBACK_LIBRARY_PATH", "/other");
    assertEquals(
        List.of("/usr/bin/env", "DYLD_FALLBACK_LIBRARY_PATH=/other", "/App/wine/bin/wine"),
        WineCommand.withSettings(WINE, settings, Map.of("DYLD_FALLBACK_LIBRARY_PATH", "/App/wine/lib"), true));
  }
}
