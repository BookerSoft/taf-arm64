package com.faforever.client.fa;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Games that run without wine: the game folder holds {@code ta-native} (TotalA.exe recompiled for this computer), which
 * {@link GameExecutables} prefers to TotalA.exe. It lies beside the TotalA.exe it was made from, and is started
 * by native builds of talauncher and gpgnet4ta.
 *
 * <p>ta-native is not the original program, so it is never used for rated games, whose game files the original
 * talauncher reports and gpgnet4ta verifies. Those, and replays (replayer.exe needs wine's DirectPlay), run the
 * TotalA.exe in the same folder.
 */
public final class NativeGame {

  private static final String BUNDLE = "ta-native"; // folder of the helpers that come with the client

  private NativeGame() {
  }

  /** Whether a mod's program is ta-native. */
  public static boolean isNative(Path installedExe) {
    return installedExe != null && installedExe.getFileName() != null
        && installedExe.getFileName().toString().equalsIgnoreCase(GameExecutables.TA_NATIVE);
  }

  /** File name of the original program: the installed one, or the TotalA.exe beside a ta-native (or ta-native.exe). */
  static Path originalExe(Path installedExe) {
    if (!isNative(installedExe) && !installedExe.getFileName().toString().equalsIgnoreCase(GameExecutables.TA_NATIVE_EXE)) {
      return installedExe.getFileName();
    }
    return GameExecutables.find(installedExe.getParent(), List.of(GameExecutables.TOTALA_EXE)).map(Path::getFileName)
        .orElse(Path.of(GameExecutables.TOTALA_EXE));
  }

  /**
   * A native helper ({@code talauncher}, {@code gpgnet4ta}, {@code maptool}): the one that came with the client in
   * {@code <natives>/bin/ta-native/}, which runs on any Mac, or else the one beside ta-native.
   */
  static Path helper(String name, Path installedExe, Path bundledBinDir) throws IOException {
    List<Path> places = List.of(bundledBinDir.resolve(BUNDLE).resolve(name), installedExe.resolveSibling(name));
    for (Path place : places) {
      if (Files.isRegularFile(place) && Files.isExecutable(place)) {
        return place.toAbsolutePath();
      }
    }
    throw new IOException("Starting " + installedExe.getFileName() + " needs " + name + ", which is in none of these places: "
        + places.stream().map(p -> p.toAbsolutePath().toString()).collect(Collectors.joining(", ")));
  }

  /**
   * The demo compiler address for the native gpgnet4ta, which cannot do TLS: the plaintext port, as the bundled
   * gpgnet4ta uses when TLS fails. Empty (no live replay from this player) when that port is switched off.
   *
   * @param url {@code host:port/gameid}, the port being the TLS one if {@code tls}
   */
  static Optional<String> demoCompilerUrl(String url, boolean tls, int plaintextPort) {
    if (!tls) {
      return Optional.of(url);
    }
    return plaintextPort == 0 ? Optional.empty() : Optional.of(url.replaceFirst(":\\d+/", ":" + plaintextPort + "/"));
  }

  /** Starts the game on its own, without the lobby. */
  static List<String> offlineCommand(Path installedExe, String options) {
    List<String> command = new ArrayList<>(List.of(installedExe.toAbsolutePath().toString(),
        "--game", installedExe.toAbsolutePath().getParent().toString()));
    if (options != null) {
      Stream<String> words = Arrays.stream(options.trim().split("\\s+")).filter(s -> !s.isEmpty());
      command.addAll(words.collect(Collectors.toList()));
    }
    return command;
  }
}
