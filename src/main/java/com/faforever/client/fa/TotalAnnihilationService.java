package com.faforever.client.fa;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.fa.oa.OaCommands;
import com.faforever.client.fa.oa.OaInstallationService;
import com.faforever.client.fa.oa.OaLaunchServer;
import com.faforever.client.fa.oa.OaProfileInstaller;
import com.faforever.client.library.LibraryCommands;
import com.faforever.client.library.LibraryGameInfo;
import com.faforever.client.library.LibraryLaunchPlan;
import com.faforever.client.library.LibraryService;
import com.faforever.client.player.Player;
import com.faforever.client.preferences.MaxPacketSizeOption;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.preferences.TotalAnnihilationPrefs;
import com.faforever.client.remote.FafService;
import com.faforever.client.update.Version;
import com.faforever.client.util.LogRedactUtil;
import lombok.RequiredArgsConstructor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.net.Inet4Address;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Timer;
import java.util.TimerTask;
import java.util.stream.Collectors;

/**
 * Knows how to starts/stop Total Annihilation with proper parameters. Downloading maps, mods and updates as well as
 * notifying the server about whether the preferences is running or not is <strong>not</strong> this service's
 * responsibility.
 */
@Lazy
@Service
@RequiredArgsConstructor
public class TotalAnnihilationService {

  private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

  private final PreferencesService preferencesService;

  private final ClientProperties clientProperties;
  private final FafService fafService;
  private final OaInstallationService oaInstallationService;
  private final OaProfileInstaller oaProfileInstaller;
  private final LibraryService libraryService;

  private Process launchServerProcess;
  private boolean launchServerHasUac;
  private Path launchServerNativeGame; // the ta-native the running talauncher starts, or null for the original through wine
  private int launchServerPort; // the port the next game's gpgnet4ta is told to use: talauncher's, or the Open Annihilation launch server's
  private int talauncherPort; // the gpgnet4ta process listening on this port may have UAC and the only thing it can do is start TotalA.exe
  private int consolePort;      // the gpgnet4ta process listening on this port doesn't need root privileges to do any of its tasks (/quit, /map and all the non UAC stuff related to /launch)
  private OaLaunchServer oaLaunchServer;
  /** What the next Library mod game loads; set by GameService before the launch server is started. */
  private volatile LibraryLaunchPlan libraryPlan;

  /** Tells the next launch of the "oalibrary" pseudo-mod which mod, base game, expansions and map to load. */
  public void setLibraryPlan(LibraryLaunchPlan libraryPlan) {
    this.libraryPlan = libraryPlan;
  }

  /** A joiner's expansions: the host's, without those this player lacks (see {@link LibraryService#expansionsThisPlayerHas}). */
  public java.util.List<String> libraryJoinExpansions(java.util.List<String> hostExpansions) {
    return libraryService.expansionsThisPlayerHas(hostExpansions);
  }
  private Timer launchServerKeepAliveTimer;
  private KeepAliveTimerTask launchServerKeepAliveTimerTask;

  Path getNativeGpgnet4taDir() {
    String nativeDir = System.getProperty("nativeDir", "lib");
    return Paths.get(nativeDir).resolve("bin");
  }

  /**
   * User-writable root directory into which {@link com.faforever.client.update.HotfixService}
   * extracts CLIENT_BINARY hotfix zips. The published gpgnet4ta release archives contain
   * entries under {@code bin/} (gpgnet4ta.exe, talauncher.exe, Qt5Core.dll, …), so unzipping
   * into this root yields {@code <root>/bin/<binary>}. Used as the parallel of the bundled
   * {@code <install>/lib/} root, with {@code bin/} as the binaries subdir.
   */
  public Path getHotfixRoot() {
    return preferencesService.getFafDataDirectory().resolve("hotfix");
  }

  /**
   * User-writable subdirectory whose contents shadow the bundled {@link #getNativeGpgnet4taDir()}.
   * No admin elevation is required to write here even when the client itself lives under
   * Program Files.
   */
  public Path getHotfixBinDir() {
    return getHotfixRoot().resolve("bin");
  }

  /**
   * Resolves a native binary name to either the user-writable hotfix override copy
   * (if present) or the bundled copy. Always returns an absolute path.
   *
   * <p>Snapshot/dev builds always resolve to the bundled copy and ignore any override left
   * behind by a previous release-build run — hotfixes are authored against released versions,
   * so a leftover override could silently downgrade locally-built binaries to a stock release.
   */
  public Path resolveNativeBinary(String name) {
    if (!Version.isSnapshotBuild()) {
      Path override = getHotfixBinDir().resolve(name);
      if (java.nio.file.Files.isRegularFile(override)) {
        return override.toAbsolutePath();
      }
    }
    return getNativeGpgnet4taDir().resolve(name).toAbsolutePath();
  }

  /**
   * The ta-native a lobby game of this mod runs (see {@link NativeGame}), or null for the Windows program: always for
   * rated games, and when the native talauncher, gpgnet4ta or maptool is missing and TotalA.exe is the program chosen.
   */
  @Nullable
  private Path nativeGame(String modTechnical, boolean isRated) throws IOException {
    if (isOpenAnnihilation(modTechnical)) {
      return null;
    }
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    Path exe = gameExe(prefs);
    if (!NativeGame.isNative(exe)) {
      return null;
    }
    if (isRated) {
      logger.info("{} is not used for rated games: starting the original {} instead", exe, NativeGame.originalExe(exe));
      return null;
    }
    try {
      for (String helper : List.of("talauncher", "gpgnet4ta", "maptool")) {
        NativeGame.helper(helper, exe, getNativeGpgnet4taDir());
      }
    } catch (IOException e) {
      // Never silently through wine where the player wants ta-native: chosen as the mod's program, or by using the native client
      if (NativeGame.isNative(prefs.getInstalledExePath()) || System.getProperty(com.faforever.client.os.DataFolder.PROPERTY, "").endsWith("-native")
          || !Files.isRegularFile(exe.resolveSibling(NativeGame.originalExe(exe)))) {
        throw e;
      }
      logger.warn("{}. Starting {} instead", e.getMessage(), NativeGame.originalExe(exe));
      return null;
    }
    return exe;
  }

  /** File name of the Windows program for talauncher.exe to start. Rated games never run a recompiled one. */
  private static Path windowsExe(TotalAnnihilationPrefs prefs, boolean isRated) {
    Path exe = gameExe(prefs);
    return NativeGame.isNative(exe) || isRated ? NativeGame.originalExe(exe) : exe.getFileName();
  }

  /** @param nativeGame the ta-native to register, or null for the original program (through wine on Linux/macOS) */
  private List<String> getRegisterDplayCommand(String gameMod, Path gamePath, Path gameExe, String gameArgs, int gameId,
                                               @Nullable Path nativeGame) throws IOException {
    Path exePath = nativeGame != null ? NativeGame.helper("talauncher", nativeGame, getNativeGpgnet4taDir())
        : resolveNativeBinary("talauncher.exe");
    Path logFile = preferencesService.getNewLogFile("registerdplay", gameId);
    boolean wine = nativeGame == null && HostPlatform.runsExeThroughWine();

    List<String> command = new ArrayList<>();
    if (wine) {
      command.addAll(WineCommand.get());
    }

    command.addAll(List.of(
        exePath.toAbsolutePath().toString(),
        "--registerdplay",
        "--gamemod", gameMod,
        // Stored in the DirectPlay lobby registry and used by dplayx to start TotalA.exe, so under wine it must be a
        // Windows path (Z:\\...), not /Users/...
        "--gamepath", wine ? WineCommand.toWindowsPath(gamePath.toAbsolutePath()) : gamePath.toString(),
        "--gameexe", gameExe.toString(),
        "--logfile", logFile.toString()
    ));

    if (gameArgs != null && !gameArgs.isEmpty()) {
      command.add("--gameargs");
      command.add(gameArgs);
    }

    return command;
  }

  private List<String> getLaunchServerCommand(int port, boolean uac, int gameGUID, @Nullable Path nativeGame) throws IOException {
    Path exePath = nativeGame != null ? NativeGame.helper("talauncher", nativeGame, getNativeGpgnet4taDir())
        : resolveNativeBinary("talauncher.exe");
    Path logFile = preferencesService.getNewLogFile("talauncher", gameGUID);

    List<String> command = new ArrayList<>();
    if (nativeGame == null && HostPlatform.runsExeThroughWine()) {
      command.addAll(WineCommand.get());
    }

    command.addAll(List.of(
        exePath.toAbsolutePath().toString(),
        "--bindport", String.valueOf(port),
        "--logfile", logFile.toString()
    ));

    if (uac && nativeGame == null) {
      command.add("--uac");
    }

    return command;
  }

  private List<String> getGpgNet4TaCommand(
      String bindAddress, int consolePort, String gameMod, int gameId, Path gamePath, boolean autoLaunch, boolean lockOptions,
      boolean proactiveResend, int maxPacketSize, String gpgNetUrl, String demoCompilerUrl, @Nullable String ircUrl,
      Path logFile, int launchServerPort, boolean isRated, List<String> args, boolean openAnnihilation,
      @Nullable String oaNetworkVersion, @Nullable Path nativeGame
  ) throws IOException {
    Path exePath = nativeGame != null ? NativeGame.helper("gpgnet4ta", nativeGame, getNativeGpgnet4taDir())
        : resolveNativeBinary(HostPlatform.helperName("gpgnet4ta"));

    // native gpgnet4ta on Linux and for ta-native; gpgnet4ta.exe directly on Windows, through wine on macOS
    List<String> command = new ArrayList<>(HostPlatform.commandFor(exePath));
    command.addAll(List.of(
        "--lobbybindaddress", bindAddress,
        "--consoleport", String.valueOf(consolePort),
        "--gamemod", gameMod,
        "--gameid", String.valueOf(gameId),
        "--gamepath", gamePath.toString(),
        "--gpgnet", gpgNetUrl,
        "--logfile", logFile.toString(),
        "--launchserverport", String.valueOf(launchServerPort),
        "--maxpacketsize", String.valueOf(maxPacketSize)
    ));
    if (nativeGame != null) {
      // Built from gpgnet4ta's public source, which is older than the bundled one: it exits on options it does not know.
      // The native talauncher reports no game file hashes, so it needs no access token either.
      NativeGame.demoCompilerUrl(demoCompilerUrl, clientProperties.getReplay().isCompilerTls(),
              clientProperties.getReplay().getCompilerPlaintextFallbackPort())
          .ifPresent(url -> command.addAll(List.of("--democompilerurl", url)));
    } else {
      command.addAll(List.of(
          "--democompilerurl", demoCompilerUrl,
          "--democompilertls", String.valueOf(clientProperties.getReplay().isCompilerTls()),
          // if TLS won't connect, gpgnet4ta falls back to the plaintext port
          "--democompilerplainport", String.valueOf(clientProperties.getReplay().getCompilerPlaintextFallbackPort()),
          "--hashendpoint", clientProperties.getApi().getBaseUrl() + "/game/launch_codes",
          "--hashtoken", fafService.getApiAccessToken()));
    }

    if (preferencesService.getClientRemoteConfiguration().getRepairAsymmetricAlliances() != null &&
        preferencesService.getClientRemoteConfiguration().getRepairAsymmetricAlliances()) {
      command.add("--repairAsymmetricAlliances");
    }

    args = args.stream()
        .map(s -> s.startsWith("/") ? "--" + s.substring(1) : s)
        .collect(Collectors.toList());
    command.addAll(args);

    preferencesService.getClientRemoteConfiguration().getGameFilesWhitelist().stream()
        .filter(entry -> entry.getModTechnical().equals(gameMod))
        .filter(entry -> entry.getWhitelist() != null)
        .findFirst()
        .ifPresent(entry -> {
          command.add("--verify");
          command.add(entry.getWhitelist());
        });

    if (openAnnihilation) {
      command.addAll(List.of("--engine", "oa"));
      if (oaNetworkVersion != null) {
        // the multiplayer version the mod's TotalA.exe announces: gpgnet4ta presents an OA host to it as that version
        command.addAll(List.of("--oa-network-version", oaNetworkVersion));
      }
    }

    if (isRated) {
      command.add("--israted");
    }

    if (autoLaunch) {
      command.add("--autolaunch");
    }

    if (lockOptions) {
      command.add("--lockoptions");
    }

    if (proactiveResend) {
      command.add("--proactiveresend");
    }

    if (ircUrl != null && !ircUrl.isEmpty()) {
      command.add("--irc");
      command.add(ircUrl);
    }

    return command;
  }

  /**
   * The command that starts the game executable {@code gameExe} in its install folder: TotalA.exe or ta-native.exe
   * through wine on Linux/macOS (by file name, the process starts in the install folder), a native ta-native
   * directly by its full path.
   */
  private List<String> getTotalACommand(Path gameExe) {
    return getTotalACommand(gameExe, HostPlatform.runsExeThroughWine(), HostPlatform.runsExeThroughWine() ? WineCommand.get() : List.of());
  }

  static List<String> getTotalACommand(Path gameExe, boolean exeThroughWine, List<String> wine) {
    List<String> command = new ArrayList<>();
    if (GameExecutables.isNative(gameExe)) {
      command.add(gameExe.toAbsolutePath().toString());
      return command;
    }
    if (exeThroughWine) {
      command.addAll(wine);
    }
    command.add(gameExe.getFileName().toString());
    return command;
  }

  /** The game executable to start for a mod: ta-native (ta-native.exe on Windows) if the install has one, else TotalA.exe. */
  private static Path gameExe(TotalAnnihilationPrefs prefs) {
    return GameExecutables.resolve(prefs.getInstalledPath(), prefs.getInstalledExePath());
  }

  private List<String> getReplayCommand(String modTechnical, String replayUrlOrPath, String playerName,
                                        Path logFile, int launchServerPort, boolean openAnnihilation) {
    Path exePath = resolveNativeBinary("replayer.exe");

    List<String> command = new ArrayList<>();
    if (HostPlatform.runsExeThroughWine()) {
      command.addAll(WineCommand.get());
    }

    command.add(exePath.toAbsolutePath().toString());
    if (!openAnnihilation) {
      // Without --gamemod replayer.exe hosts under TA's standard DirectPlay application GUID, which is
      // the only one Open Annihilation answers to (OPEN_ANNIHILATION_INTEGRATION.md §11, M0.4)
      command.addAll(List.of("--gamemod", modTechnical));
    }
    command.addAll(List.of(
        "--demourl", replayUrlOrPath,
        "--logfile", logFile.toString(),
        "--playername", playerName,
        "--launchserverport", String.valueOf(launchServerPort)
    ));

    if (preferencesService.getPreferences().getSuppressReplayChatEnabled()) {
      command.add("--nochat");
    }

    return command;
  }

  private int getFreeTcpPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      socket.setReuseAddress(true);
      return socket.getLocalPort();
    }
  }

  public class KeepAliveTimerTask extends TimerTask {
    // server doesn't start until user accepts UAC ... we don't know how long that could be
    // so we won't give up trying unless we've previously had a successful connection to server
    private boolean connectedOnce;
    private int retries;

    public KeepAliveTimerTask() {
      connectedOnce = false;
      retries = 10;
    }

    @Override
    public void run() {
      if (launchServerProcess != null && launchServerProcess.isAlive()) {
        try (Socket socket = new Socket("127.0.0.1", talauncherPort)) {
          socket.setSoTimeout(300);
          socket.getOutputStream().write("/keepalive".getBytes());
          socket.getOutputStream().flush();
          retries = 10;
          connectedOnce = true;
        }
        catch (IOException e) {
          logger.warn("timeout connecting to launch server on port {}", talauncherPort);
          if (connectedOnce) {
            retries--;
          }
        }
      }
      else {
        logger.warn("launch server not alive ...");
        retries--;
      }

      if (retries <= 0) {
        logger.warn("cannot keepalive launch server on port {} ... giving up", talauncherPort);
        launchServerKeepAliveTimer.cancel();
        launchServerProcess.destroyForcibly();
        launchServerProcess = null;
        launchServerKeepAliveTimer = null;
        launchServerKeepAliveTimerTask = null;
      }
    }

  }

  public void sendToConsole(String command) {
    // Redact before logging: /set_hash_api_token carries the user's API access token.
    logger.info("Sending command '{}' to gpgnet4ta console port: {}",
        LogRedactUtil.redactConsoleCommand(command), this.consolePort);
    try (Socket socket = new Socket("127.0.0.1", this.consolePort)) {
      socket.getOutputStream().write(command.getBytes());
      socket.getOutputStream().flush();
    } catch (IOException e) {
      logger.warn("Unable to connect to gpgnet4ta console port");
    }
  }

  // The launch server listens on a tcp port for instructions to invoke TotalA.exe using DirectPlay API.
  // We use a launch server so that we don't have to keep asking over and over again for UAC if user has chosen to launch TA as admin.
  // Instead we start the launch server with UAC and we keep it alive for as long as Downlord's client is open.
  public Process startLaunchServer(String modTechnical, int gameGUID) throws IOException {
    return startLaunchServer(modTechnical, gameGUID, OaLaunchServer.Mode.GAME);
  }

  /** The launch server for a lobby game, which runs ta-native where the player chose it and the game is not rated. */
  public Process startLaunchServer(String modTechnical, int gameGUID, boolean isRated) throws IOException {
    Path nativeGame = nativeGame(modTechnical, isRated);
    if (nativeGame == null) {
      return startLaunchServer(modTechnical, gameGUID, OaLaunchServer.Mode.GAME);
    }
    stopOaLaunchServer();
    return startTalauncher(gameGUID, nativeGame);
  }

  /**
   * @return the talauncher process, or null when nothing needs supervising: it was already running and
   * healthy, or the mod runs on Open Annihilation, whose launch server lives inside this client
   */
  public Process startLaunchServer(String modTechnical, int gameGUID, OaLaunchServer.Mode oaMode) throws IOException {
    if (isOpenAnnihilation(modTechnical)) {
      startOaLaunchServer(modTechnical, oaMode);
      return null;
    }
    stopOaLaunchServer();
    return startTalauncher(gameGUID, null);
  }

  private Process startTalauncher(int gameGUID, @Nullable Path nativeGame) throws IOException {
    // isAlive: talauncher exits with a crashed game (seen under wine); without it the client kept reporting a
    // "healthy" launch server that no longer listened, and every Start in the lobby failed to launch the game.
    if (launchServerProcess != null && launchServerProcess.isAlive() &&
        launchServerKeepAliveTimerTask != null && launchServerKeepAliveTimerTask.retries == 10 &&
        Objects.equals(nativeGame, this.launchServerNativeGame) &&
        preferencesService.getPreferences().getRequireUacEnabled() == this.launchServerHasUac) {
      logger.info("[startLaunchServer] already started, is healthy and should have required UAC");
      // an Open Annihilation game in between pointed launchServerPort at its own launch server
      this.launchServerPort = this.talauncherPort;
      return null;
    }

    // A talauncher that is still up for the other kind of game (wine or native) gets no more keepalives, so it ends itself
    this.talauncherPort = getFreeTcpPort();
    List<String> startLaunchServerCommand = getLaunchServerCommand(this.talauncherPort,
        preferencesService.getPreferences().getRequireUacEnabled(), gameGUID, nativeGame);
    this.launchServerPort = this.talauncherPort;
    this.launchServerHasUac = preferencesService.getPreferences().getRequireUacEnabled();

    if (launchServerKeepAliveTimer != null) {
      launchServerKeepAliveTimer.cancel();
    }
    Timer keepAliveTimer = new Timer();
    launchServerKeepAliveTimer = keepAliveTimer;
    launchServerKeepAliveTimerTask = new KeepAliveTimerTask();
    launchServerKeepAliveTimer.scheduleAtFixedRate(launchServerKeepAliveTimerTask, 0, 1000);

    logger.info("[startLaunchServer] starting on port {}", this.launchServerPort);
    // Keep cwd at the bundled lib/bin so child processes spawned by relative name
    // (maptool.exe, etc.) are found there — the override dir only contains gpgnet4ta's own
    // bundle. Override binaries still find their own DLLs via Windows DLL-search-order step 1
    // (EXE's own directory).
    this.launchServerProcess = launch(getNativeGpgnet4taDir(), startLaunchServerCommand, nativeGame);
    this.launchServerNativeGame = nativeGame;
    // this process's own timer: by the time it ends, a newer launch server may have another one
    this.launchServerProcess.onExit().thenRun(keepAliveTimer::cancel);
    return this.launchServerProcess;
  }

  /**
   * Tells the Open Annihilation launch server (if one is running) which map the host's launch file names.
   * Does nothing for TotalA.exe mods.
   *
   * @param mapName the map as the TAF lobby announced it
   */
  public void configureOaHost(String modTechnical, String mapName) {
    if (oaLaunchServer != null && isOpenAnnihilation(modTechnical)) {
      oaLaunchServer.setHostMap(mapName);
    }
  }

  /**
   * Changes the map the hosted Library game's OA will be started with.
   *
   * @return false when OA is already running (its map can then only be changed in its battle room)
   */
  public boolean setLibraryHostMap(String mapKey) {
    OaLaunchServer server = oaLaunchServer;
    return server != null && server.setLibraryMapKey(mapKey);
  }

  /** Tells a hosted Library game's launch server whether the host chose fixed start positions (before OA starts). */
  public void setOaFixedPositions(boolean fixed) {
    OaLaunchServer server = oaLaunchServer;
    if (server != null) {
      server.setFixedPositions(fixed);
    }
  }

  /** Whether the game's Open Annihilation process is up (a second OA must not be started beside it). */
  public boolean isOaRunning() {
    OaLaunchServer server = oaLaunchServer;
    return server != null && server.isOaRunning();
  }

  public boolean isOpenAnnihilation(String modTechnical) {
    return preferencesService.isOpenAnnihilation(modTechnical);
  }

  private void startOaLaunchServer(String modTechnical, OaLaunchServer.Mode mode) throws IOException {
    stopOaLaunchServer();
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    Path oaExe = oaInstallationService.ensureExecutable(modTechnical).join();
    if (LibraryGameInfo.isLibraryMod(modTechnical)) {
      // A Library mod game uses the player's own OA install and user folder; it needs no TAF mod directory,
      // profile or sim-hash check (versions are not pinned).
      if (libraryPlan == null) {
        throw new IOException("No Library mod was chosen for this game");
      }
      oaLaunchServer = new OaLaunchServer(oaExe, prefs.getOaExtraArgs(),
          gameId -> preferencesService.getNewLogFile("oa", gameId), preferencesService.getFafLogDirectory(), libraryPlan,
          mode);
      this.launchServerPort = oaLaunchServer.start();
      return;
    }
    oaProfileInstaller.ensureInstalled(modTechnical, prefs.getInstalledPath());
    if (mode == OaLaunchServer.Mode.GAME) {
      String problem = oaInstallationService.checkProfile(modTechnical, oaExe, prefs.getInstalledPath());
      if (problem != null) {
        throw new IOException(problem);
      }
    }
    Path farkDir = preferencesService.getFafLogDirectory();
    oaLaunchServer = new OaLaunchServer(oaExe, prefs.getInstalledPath(), prefs.getOaExtraArgs(),
        gameId -> preferencesService.getNewLogFile("oa", gameId), farkDir, mode);
    this.launchServerPort = oaLaunchServer.start();
  }

  @PreDestroy
  void stopOaLaunchServer() {
    if (oaLaunchServer != null) {
      oaLaunchServer.close();
      oaLaunchServer = null;
    }
  }

  /**
   * Mod Test tab: starts the installed game on its own, without the lobby, talauncher or gpgnet4ta, in its install
   * folder and with its command line options (TotalA.exe through wine on Linux/macOS, or Open Annihilation).
   * The game's console output goes to {@code logFile}.
   */
  public Process startModTest(String modTechnical, Path logFile) throws IOException {
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    if (prefs.getInstalledExePath() == null) {
      throw new IOException("No installation folder is set for " + modTechnical);
    }
    List<String> command;
    if (isOpenAnnihilation(modTechnical)) {
      Path oaExe = oaInstallationService.ensureExecutable(modTechnical).join();
      oaProfileInstaller.ensureInstalled(modTechnical, prefs.getInstalledPath());
      command = OaCommands.offline(oaExe, prefs.getInstalledPath(), true, prefs.getOaExtraArgs());
    } else if (NativeGame.isNative(gameExe(prefs))) {
      command = NativeGame.offlineCommand(gameExe(prefs), prefs.getCommandLineOptions());
    } else {
      command = getTotalACommand(gameExe(prefs));
      String options = prefs.getCommandLineOptions();
      if (options != null && !options.isBlank()) {
        command.addAll(Arrays.asList(options.trim().split("\\s+")));
      }
    }
    ProcessBuilder processBuilder = new ProcessBuilder(command)
        .directory(prefs.getInstalledPath().toFile())
        .redirectErrorStream(true)
        .redirectOutput(logFile.toFile());
    logger.info("Mod test {}: {}", modTechnical, LogRedactUtil.redactCommand(command));
    return processBuilder.start();
  }

  /** Mod Test tab: writes the mod's DirectPlay lobby registration, as before each lobby launch. Returns the exit code. */
  public int registerDplay(String modTechnical) throws IOException, InterruptedException {
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    if (prefs.getInstalledExePath() == null) {
      throw new IOException("No installation folder is set for " + modTechnical);
    }
    return launch(getNativeGpgnet4taDir(), getRegisterDplayCommand(prefs.getBaseGameName(), prefs.getInstalledPath(),
        windowsExe(prefs, false), prefs.getCommandLineOptions(), 0, null)).waitFor();
  }

  public Process startGameOffline(String modTechnical, List<String> args) throws IOException {
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    if (isOpenAnnihilation(modTechnical)) {
      Path oaExe = oaInstallationService.ensureExecutable(modTechnical).join();
      oaProfileInstaller.ensureInstalled(modTechnical, prefs.getInstalledPath());
      return launch(prefs.getInstalledPath(), OaCommands.offline(oaExe, prefs.getInstalledPath(),
          true, prefs.getOaExtraArgs()));
    }
    if (NativeGame.isNative(gameExe(prefs))) {
      return launch(prefs.getInstalledPath(),
          NativeGame.offlineCommand(gameExe(prefs), prefs.getCommandLineOptions()), gameExe(prefs));
    }
    startLaunchServer(modTechnical, 0);

    List<String> startGameOfflineCommand = getTotalACommand(gameExe(prefs));
    startGameOfflineCommand.addAll(Arrays.asList(prefs.getCommandLineOptions().split(" ")));
    return launch(prefs.getInstalledPath(), startGameOfflineCommand);
  }

  public Process startGame(String modTechnical, int uid, @Nullable List<String> additionalArgs, int gpgPort,
                           Player currentPlayer, String demoCompilerUrl, @Nullable String ircUrl, boolean autoLaunch,
                           boolean isRated) throws IOException {
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    boolean openAnnihilation = isOpenAnnihilation(modTechnical);
    Path nativeGame = openAnnihilation ? null : nativeGame(modTechnical, isRated);
    this.freePort47624(openAnnihilation);
    this.consolePort = getFreeTcpPort();

    if (!openAnnihilation) {
      List<String> registerDplayCommand = getRegisterDplayCommand(prefs.getBaseGameName(), prefs.getInstalledPath(), windowsExe(prefs, isRated), prefs.getCommandLineOptions(), uid, nativeGame);
      try {
        this.launch(getNativeGpgnet4taDir(), registerDplayCommand, nativeGame).waitFor();
      } catch (InterruptedException e) {
        logger.warn("Interrupted exception waiting for dplay registration: {}", e.getMessage());
      }
    }

    String loopbackAddress = Inet4Address.getLoopbackAddress().getHostAddress();
    boolean proactiveResend = preferencesService.getPreferences().getProactiveResendEnabled();
    String gpgNetUrl = String.format("%s:%d", loopbackAddress, gpgPort);

    int maxPacketSize = 992;
    if (preferencesService.getPreferences().getMaxPacketSizeOption() == MaxPacketSizeOption.JUMBO) {
      maxPacketSize = 5561;
    }
    else if (preferencesService.getPreferences().getMaxPacketSizeOption() == MaxPacketSizeOption.TINY) {
      maxPacketSize = 498;
    }

    List<String> gpgnet4taCommand = getGpgNet4TaCommand(
        loopbackAddress, this.consolePort, prefs.getBaseGameName(), uid,
        LibraryGameInfo.isLibraryMod(modTechnical) ? libraryService.userFolder() : prefs.getInstalledPath(), autoLaunch,
        false, proactiveResend, maxPacketSize, gpgNetUrl, demoCompilerUrl, ircUrl,
        preferencesService.getNewLogFile("game", uid), this.launchServerPort, isRated, additionalArgs, openAnnihilation,
        openAnnihilation && !LibraryGameInfo.isLibraryMod(modTechnical)
            ? oaProfileInstaller.networkVersion(modTechnical).orElse(null) : null, nativeGame);

    if (nativeGame != null) {
      // gpgnet4ta looks for maptool in its working directory
      return launch(NativeGame.helper("maptool", nativeGame, getNativeGpgnet4taDir()).getParent(), gpgnet4taCommand, nativeGame);
    }
    return launch(getNativeGpgnet4taDir(), gpgnet4taCommand);
  }

  public Process startReplay(String modTechnical, String replayUrlOrPath, Integer replayId, String playerName) throws IOException {
    TotalAnnihilationPrefs prefs = preferencesService.getTotalAnnihilation(modTechnical);
    boolean openAnnihilation = isOpenAnnihilation(modTechnical);

    if (LibraryGameInfo.isLibraryMod(modTechnical) && isLocalDemo(replayUrlOrPath)) {
      // A Library mod's vault replay: OA plays it itself from the player's own install, no TotalA.exe fallback
      if (libraryPlan == null || libraryPlan.modFolder() == null) {
        throw new IOException("No Library mod was chosen for this replay");
      }
      Path oaExe = oaInstallationService.ensureExecutable(modTechnical).join();
      Path demo = Paths.get(replayUrlOrPath);
      String refusal = oaInstallationService.checkDemo(LibraryCommands.withBaseGameDir(
          LibraryCommands.checkDemo(oaExe, libraryPlan.modFolder(), libraryPlan.baseGame(), libraryPlan.expansions(), demo),
          prefs.getOaExtraArgs(), libraryPlan.baseGame()), oaExe);
      if (refusal != null) {
        throw new IOException("Open Annihilation cannot play this replay: " + refusal);
      }
      return launch(oaExe.toAbsolutePath().getParent(), LibraryCommands.withBaseGameDir(
          LibraryCommands.playDemo(oaExe, libraryPlan.modFolder(), libraryPlan.baseGame(), libraryPlan.expansions(), demo,
              prefs.getOaExtraArgs()), prefs.getOaExtraArgs(), libraryPlan.baseGame()));
    }

    if (openAnnihilation && isLocalDemo(replayUrlOrPath)) {
      // A vault/local .tad needs no replayer, no launch server and no DirectPlay: OA plays it itself.
      Path oaExe = oaInstallationService.ensureExecutable(modTechnical).join();
      Path demo = Paths.get(replayUrlOrPath);
      oaProfileInstaller.ensureInstalled(modTechnical, prefs.getInstalledPath());
      String refusal = oaInstallationService.checkDemo(oaExe, prefs.getInstalledPath(), demo);
      if (refusal == null) {
        return launch(prefs.getInstalledPath(), OaCommands.playDemo(oaExe, prefs.getInstalledPath(), demo,
            prefs.getOaExtraArgs()));
      }
      if (!Files.isRegularFile(prefs.getInstalledPath().resolve(windowsExe(prefs, false)))) {
        throw new IOException("Open Annihilation cannot play this replay: " + refusal);
      }
      // The mod install also holds a working TotalA.exe: let the Cavedog stack play it
      logger.warn("Open Annihilation refused replay {} ({}); falling back to TotalA.exe", replayId, refusal);
      openAnnihilation = false;
      startTalauncher(replayId, null);
    }

    this.freePort47624(openAnnihilation);

    // Open Annihilation live watch: replayer.exe hosts the stream, and the launch server that
    // startLaunchServer(.., REPLAY_VIEWER) set up starts OA with --replay-viewer when the replayer
    // asks for a /searchjoin. No DirectPlay registration is needed for OA.
    if (!openAnnihilation) {
      List<String> registerDplayCommand = getRegisterDplayCommand(
          prefs.getBaseGameName(), prefs.getInstalledPath(), windowsExe(prefs, false),
          prefs.getCommandLineOptions(), replayId, null);
      try {
        this.launch(getNativeGpgnet4taDir(), registerDplayCommand).waitFor();
      } catch (InterruptedException e) {
        logger.warn("Interrupted exception waiting for dplay registration: {}", e.getMessage());
      }
    }

    List<String> replayCommand = getReplayCommand(modTechnical, replayUrlOrPath, playerName,
        preferencesService.getNewLogFile("replay", replayId), this.launchServerPort, openAnnihilation);

    return launch(getNativeGpgnet4taDir(), replayCommand);
  }

  /** A path to an existing file, as opposed to a live-replay url. */
  public static boolean isLocalDemo(String replayFileOrUrl) {
    try {
      return Files.isRegularFile(Paths.get(replayFileOrUrl));
    } catch (InvalidPathException e) {
      return false; // a url such as taf-live://host:port/1234
    }
  }

  /**
   * Frees the enumeration port. Open Annihilation does not use DirectPlay, so there is no dplaysvr.exe
   * to kill on its behalf; stale gpgnet4ta processes still hold the port.
   */
  void freePort47624(boolean openAnnihilation) {
    try {
      if (com.faforever.client.os.OsPlatform.isLinux()) {
        for (String executable : openAnnihilation ? List.of("gpgnet4ta") : List.of("dplaysvr.exe", "gpgnet4ta")) {
          ProcessBuilder processBuilder = new ProcessBuilder();
          processBuilder.command(List.of("killall", executable));
          processBuilder.start().waitFor();
        }
      } else if (HostPlatform.isMac()) {
        // The helpers run as wine processes here; match on the command line rather than the process name
        for (String executable : openAnnihilation ? List.of("gpgnet4ta") : List.of("dplaysvr.exe", "gpgnet4ta")) {
          ProcessBuilder processBuilder = new ProcessBuilder();
          processBuilder.command(List.of("pkill", "-f", executable));
          processBuilder.start().waitFor();
        }
      } else if (com.faforever.client.os.OsPlatform.isWindows()) {
        for (String executable : List.of("gpgnet4ta.exe")) {
          ProcessBuilder processBuilder = new ProcessBuilder();
          processBuilder.command(List.of("taskkill", "/F", "/IM", executable));
          processBuilder.start().waitFor();
        }
      }
    } catch (InterruptedException e) {
      logger.warn("InterruptedException shutting process: {}", e.getMessage());
    } catch (IOException e) {
      logger.warn("IOException shutting down process: {}", e.getMessage());
    }
  }

  @NotNull
  private Process launch(Path launchWorkingDirectory, List<String> launchCommand) throws IOException {
    return launch(launchWorkingDirectory, launchCommand, null);
  }

  /** @param nativeGame the ta-native that this command is for or starts, or null for the original programs */
  @NotNull
  Process launch(Path launchWorkingDirectory, List<String> launchCommand, @Nullable Path nativeGame) throws IOException {
    ProcessBuilder processBuilder = new ProcessBuilder();
    if (nativeGame != null) {
      processBuilder.environment().put("TA_NATIVE", nativeGame.toAbsolutePath().toString());
      // ta-native inherits talauncher's output. Nobody reads it here, and a full pipe would freeze the game; it is in the log files.
      processBuilder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
    }
    processBuilder.directory(launchWorkingDirectory.toFile());
    processBuilder.command(launchCommand);

    // Redact before logging: the gpgnet4ta command line carries --hashtoken <api access token>.
    // The ProcessBuilder keeps the real command.
    logger.info("{}", LogRedactUtil.redactCommand(processBuilder.command()));
    Process process = processBuilder.start();

    return process;
  }
}
