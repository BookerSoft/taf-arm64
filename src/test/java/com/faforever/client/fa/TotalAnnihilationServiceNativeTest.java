package com.faforever.client.fa;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.preferences.AskAlwaysOrNever;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.preferences.TotalAnnihilationPrefs;
import com.faforever.client.remote.FafService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which programs a lobby game starts when the player chose ta-native. Nothing real is started. */
@DisabledOnOs(OS.WINDOWS)
public class TotalAnnihilationServiceNativeTest {

  private static final String MOD = "tavmod";

  @TempDir
  Path dir;

  private record Started(Path workingDirectory, List<String> command, Path nativeGame, Process process) {
    String program() {
      return command.stream().filter(s -> s.contains("talauncher") || s.contains("gpgnet4ta") || s.contains("replayer")
          || s.endsWith("ta-native")).findFirst().orElseThrow();
    }

    String option(String name) {
      return command.get(command.indexOf(name) + 1);
    }
  }

  /** What gpgnet4ta v2026.8.1, the last one with public source, knows of the options the client can pass. */
  private static final Set<String> NATIVE_BRIDGE_OPTIONS = Set.of("--lobbybindaddress", "--consoleport", "--gamemod",
      "--gameid", "--gamepath", "--gpgnet", "--logfile", "--launchserverport", "--democompilerurl", "--maxpacketsize",
      "--repairAsymmetricAlliances", "--verify", "--autolaunch", "--lockoptions", "--proactiveresend", "--irc",
      "--players", "--mean", "--deviation", "--numgames");

  private final List<Started> started = new ArrayList<>();
  private final List<ServerSocket> servers = new ArrayList<>();
  private final Semaphore keepalives = new Semaphore(0);
  private TotalAnnihilationService service;
  private TotalAnnihilationPrefs prefs;
  private Path game;

  @BeforeEach
  public void setUp() throws IOException {
    game = Files.createDirectories(dir.resolve("game"));
    for (String name : List.of("ta-native", "talauncher", "gpgnet4ta", "maptool", "TotalA.exe")) {
      assertTrue(Files.createFile(game.resolve(name)).toFile().setExecutable(true));
    }
    prefs = new TotalAnnihilationPrefs(MOD, game.resolve("ta-native"), "", AskAlwaysOrNever.NEVER);

    PreferencesService preferencesService = mock(PreferencesService.class, RETURNS_DEEP_STUBS);
    when(preferencesService.getTotalAnnihilation(MOD)).thenReturn(prefs);
    when(preferencesService.getFafDataDirectory()).thenReturn(dir.resolve("data"));
    when(preferencesService.getNewLogFile(anyString(), anyInt())).thenReturn(dir.resolve("a.log"));
    ClientProperties clientProperties = mock(ClientProperties.class, RETURNS_DEEP_STUBS);
    when(clientProperties.getApi().getBaseUrl()).thenReturn("https://api.example");
    FafService fafService = mock(FafService.class);
    when(fafService.getApiAccessToken()).thenReturn("SECRET");

    service = new TotalAnnihilationService(preferencesService, clientProperties, fafService, null, null, null) {
      @Override
      Path getNativeGpgnet4taDir() {
        return dir;
      }

      @Override
      void freePort47624(boolean openAnnihilation) {
        // would end this computer's running games
      }

      @Override
      Process launch(Path workingDirectory, List<String> command, Path nativeGame) throws IOException {
        // registering a game ends at once; the others stay up
        Process process = new ProcessBuilder(command.contains("--registerdplay") ? List.of("true") : List.of("sleep", "30")).start();
        started.add(new Started(workingDirectory, command, nativeGame, process));
        if (command.contains("--bindport")) {
          answerKeepalives(Integer.parseInt(command.get(command.indexOf("--bindport") + 1)));
        }
        return process;
      }
    };
  }

  private void answerKeepalives(int port) throws IOException {
    ServerSocket server = new ServerSocket(port, 5, InetAddress.getLoopbackAddress());
    servers.add(server);
    Thread thread = new Thread(() -> {
      try {
        while (true) {
          server.accept().close();
          keepalives.release();
        }
      } catch (IOException e) {
        // closed at the end of the test
      }
    });
    thread.setDaemon(true);
    thread.start();
  }

  /** Waits until the client has seen the newest launch server alive, after which it may use it again. */
  private void awaitHealthy() throws InterruptedException {
    keepalives.drainPermits();
    // the second one: the client has finished with the first by then
    assertTrue(keepalives.tryAcquire(2, 10, TimeUnit.SECONDS));
  }

  @AfterEach
  public void tearDown() throws IOException {
    for (ServerSocket server : servers) {
      server.close();
    }
    started.forEach(s -> s.process().destroy());
  }

  private void lobbyGame(boolean rated) throws IOException {
    service.startLaunchServer(MOD, 1, rated);
    service.startGame(MOD, 1, List.of(), 7237, null, "demo.example:15443/1", null, false, rated);
  }

  @Test
  public void unratedGameRunsWithoutWine() throws IOException {
    lobbyGame(false);

    assertEquals(3, started.size());
    Started server = started.get(0), register = started.get(1), bridge = started.get(2);
    assertEquals(game.resolve("talauncher").toString(), server.command().get(0));
    started.forEach(s -> assertEquals(game.resolve("ta-native"), s.nativeGame()));
    assertEquals(game, bridge.workingDirectory(), "gpgnet4ta starts maptool from its working directory");
    assertEquals(game.resolve("talauncher").toString(), register.command().get(0));
    assertEquals(game.toString(), register.option("--gamepath"));
    assertEquals("TotalA.exe", register.option("--gameexe"));
    assertEquals(game.resolve("gpgnet4ta").toString(), bridge.command().get(0));
    assertEquals(server.option("--bindport"), bridge.option("--launchserverport"));
    assertFalse(bridge.command().contains("SECRET"));
    bridge.command().stream().filter(s -> s.startsWith("--"))
        .forEach(s -> assertTrue(NATIVE_BRIDGE_OPTIONS.contains(s), s + " is unknown to the native gpgnet4ta"));
    assertFalse(bridge.command().contains("--israted"));
  }

  @Test
  public void ratedGameRunsTheOriginal() throws IOException {
    lobbyGame(true);

    assertEquals(3, started.size());
    assertTrue(started.get(0).program().endsWith("talauncher.exe"));
    started.forEach(s -> assertNull(s.nativeGame()));
    assertEquals("TotalA.exe", started.get(1).option("--gameexe"));
    assertEquals("Z:" + game.toString().replace('/', '\\'), started.get(1).option("--gamepath"));
    assertEquals("SECRET", started.get(2).option("--hashtoken"));
    assertTrue(started.get(2).command().contains("--israted"));
  }

  @Test
  public void originalProgramIsNotAffected() throws IOException {
    Files.delete(game.resolve("ta-native"));
    prefs.setInstalledExePath(game.resolve("TotalA.exe"));
    lobbyGame(false);

    assertTrue(started.get(0).program().endsWith("talauncher.exe"));
    assertEquals("TotalA.exe", started.get(1).option("--gameexe"));
  }

  @Test
  public void taNativeInTheFolderIsUsedWhenTotalAIsChosen() throws IOException {
    prefs.setInstalledExePath(game.resolve("TotalA.exe"));
    lobbyGame(false);

    started.forEach(s -> assertEquals(game.resolve("ta-native"), s.nativeGame()));
    assertEquals(game.resolve("talauncher").toString(), started.get(0).command().get(0));
  }

  @Test
  public void missingHelperIsAnErrorWhereTaNativeIsChosen() throws IOException {
    Files.delete(game.resolve("maptool"));
    assertThrows(IOException.class, () -> service.startLaunchServer(MOD, 1, false));
    assertEquals(0, started.size());
  }

  @Test
  public void missingHelperIsAnErrorInTheNativeClient() throws IOException {
    Files.delete(game.resolve("maptool"));
    prefs.setInstalledExePath(game.resolve("TotalA.exe"));
    System.setProperty("taf.dataDir", dir.resolve(".taforever-native").toString());
    try {
      assertThrows(IOException.class, () -> service.startLaunchServer(MOD, 1, false));
    } finally {
      System.clearProperty("taf.dataDir");
    }
    assertEquals(0, started.size());
  }

  @Test
  public void missingHelperFallsBackToTheOriginalWhereThatIsChosen() throws IOException {
    Files.delete(game.resolve("maptool"));
    prefs.setInstalledExePath(game.resolve("TotalA.exe"));
    lobbyGame(false);

    assertTrue(started.get(0).program().endsWith("talauncher.exe"));
    assertEquals("TotalA.exe", started.get(1).option("--gameexe"));
    started.forEach(s -> assertNull(s.nativeGame()));

    Files.delete(game.resolve("TotalA.exe"));
    assertThrows(IOException.class, () -> service.startLaunchServer(MOD, 2, false));
  }

  @Test
  public void launchServerIsReusedOnlyForTheSameKindOfGame() throws Exception {
    assertNotNull(service.startLaunchServer(MOD, 1, false));
    awaitHealthy();
    assertNull(service.startLaunchServer(MOD, 2, false));
    assertNotNull(service.startLaunchServer(MOD, 3, true));
    awaitHealthy();
    assertNull(service.startLaunchServer(MOD, 4, true));
    assertNotNull(service.startLaunchServer(MOD, 5, false));
    assertEquals(3, started.size());
  }

  @Test
  public void replayRunsTheOriginal() throws IOException {
    service.startLaunchServer(MOD, 1, com.faforever.client.fa.oa.OaLaunchServer.Mode.REPLAY_VIEWER);
    service.startReplay(MOD, "taf-live://host/1", 1, "Me");

    assertTrue(started.get(0).program().endsWith("talauncher.exe"));
    assertEquals("TotalA.exe", started.get(1).option("--gameexe"));
    assertTrue(started.get(2).program().endsWith("replayer.exe"));
  }

  @Test
  public void offlineGameStartsTaNativeAlone() throws IOException {
    prefs.setCommandLineOptions("");
    service.startGameOffline(MOD, List.of());

    assertEquals(1, started.size());
    assertEquals(List.of(game.resolve("ta-native").toString(), "--game", game.toString()), started.get(0).command());
  }
}
