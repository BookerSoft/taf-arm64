package com.faforever.client.modtest;

import com.faforever.client.fa.HostPlatform;
import com.faforever.client.fa.WineCommand;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * cnc-ddraw (github.com/FunkyFr3sh/cnc-ddraw) for Total Annihilation under wine: a ddraw.dll replacement that lives in
 * the game folder beside TotalA.exe, with ddraw.ini and its own "cnc-ddraw config.exe". Wine only loads it when ddraw
 * is overridden to native for TotalA.exe.
 */
@Slf4j
final class CncDdraw {

  static final String CONFIG_EXE = "cnc-ddraw config.exe";
  /** The names cnc-ddraw's config tool goes by: the release's own, and the hyphenated one some packs use. */
  static final List<String> CONFIG_EXES = List.of(CONFIG_EXE, "cnc-ddraw-config.exe");
  private static final String RELEASES_API = "https://api.github.com/repos/FunkyFr3sh/cnc-ddraw/releases/latest";
  private static final String ASSET_NAME = "cnc-ddraw.zip";
  private static final String OVERRIDE_KEY = "HKCU\\Software\\Wine\\AppDefaults\\TotalA.exe\\DllOverrides";
  private static final String OVERRIDE_SECTION = "[Software\\\\Wine\\\\AppDefaults\\\\TotalA.exe\\\\DllOverrides]";
  private static final String GLOBAL_SECTION = "[Software\\\\Wine\\\\DllOverrides]";

  private CncDdraw() {
  }

  /** Whether the ddraw.dll in {@code folder} is cnc-ddraw (its binary names the project). */
  /** True when this cnc-ddraw build has the Direct3D 11 renderer (renderer=direct3d11; TA Forever's patched build). */
  static boolean supportsDirect3d11(Path ddrawDll) {
    if (!Files.isRegularFile(ddrawDll)) {
      return false;
    }
    try {
      String text = new String(Files.readAllBytes(ddrawDll), StandardCharsets.ISO_8859_1);
      return text.contains("cnc-ddraw") && text.contains("direct3d11");
    } catch (IOException e) {
      return false;
    }
  }

  static boolean isCncDdraw(Path ddrawDll) {
    if (!Files.isRegularFile(ddrawDll)) {
      return false;
    }
    try {
      String text = new String(Files.readAllBytes(ddrawDll), StandardCharsets.ISO_8859_1);
      return text.contains("cnc-ddraw");
    } catch (IOException e) {
      return false;
    }
  }

  /** The config tool in {@code folder} under either of its names, or null. */
  static Path findConfig(Path folder) {
    return CONFIG_EXES.stream().map(folder::resolve).filter(Files::isRegularFile).findFirst().orElse(null);
  }

  static boolean isInstalled(Path folder) {
    return isCncDdraw(folder.resolve("ddraw.dll")) && findConfig(folder) != null;
  }

  /** Whether the prefix's user.reg makes TotalA.exe (or every program) load a native ddraw.dll. */
  static boolean isOverrideSet(Path winePrefix) {
    List<String> lines;
    try {
      lines = Files.readAllLines(winePrefix.resolve("user.reg"), StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      return false;
    }
    String section = null;
    for (String line : lines) {
      if (line.startsWith("[")) {
        section = line;
        continue;
      }
      if (section != null && (section.startsWith(OVERRIDE_SECTION) || section.startsWith(GLOBAL_SECTION))
          && line.startsWith("\"ddraw\"=\"native")) {
        return true;
      }
    }
    return false;
  }

  /** Sets ddraw=native,builtin for TotalA.exe with {@code wine reg add} (WINEPREFIX comes from the environment). */
  static void setOverride() throws IOException, InterruptedException {
    regAdd(OVERRIDE_KEY, "ddraw", "native,builtin");
  }

  private static void regAdd(String key, String name, String value) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(WineCommand.get());
    command.addAll(List.of("reg", "add", key, "/v", name, "/t", "REG_SZ", "/d", value, "/f"));
    Process process = new ProcessBuilder(command).redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    if (process.waitFor() != 0) {
      throw new IOException("wine reg add " + key + " exited with " + process.exitValue());
    }
  }

  /**
   * Puts cnc-ddraw into {@code folder} from the latest release (cached in {@code cacheDir}): a ddraw.dll that is not
   * cnc-ddraw is kept as ddraw.dll.orig, and an existing ddraw.ini is kept.
   */
  static void install(Path folder, Path cacheDir) throws IOException, InterruptedException {
    Path zip = download(cacheDir);
    Path ddraw = folder.resolve("ddraw.dll");
    if (Files.isRegularFile(ddraw) && !isCncDdraw(ddraw)) {
      Files.move(ddraw, folder.resolve("ddraw.dll.orig"), StandardCopyOption.REPLACE_EXISTING);
    }
    Path root = folder.toAbsolutePath().normalize();
    try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
      ZipEntry entry;
      while ((entry = in.getNextEntry()) != null) {
        Path target = root.resolve(entry.getName()).normalize();
        if (!target.startsWith(root)) {
          continue; // never write outside the game folder
        }
        if (entry.isDirectory()) {
          Files.createDirectories(target);
          continue;
        }
        boolean ini = target.getFileName().toString().equalsIgnoreCase("ddraw.ini");
        if (ini && Files.exists(target)) {
          continue; // keep the player's settings
        }
        Files.createDirectories(target.getParent());
        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        if (ini && HostPlatform.isMac()) {
          useBorderless(target);
        }
      }
    }
    log.info("cnc-ddraw installed into {}", folder);
  }

  /**
   * Borderless (windowed=true, fullscreen=true) for a new ddraw.ini on macOS. The fullscreen modes make cnc-ddraw call
   * ChangeDisplaySettings, which under wine's Mac driver switches the Mac's real display mode; in testing that left TA
   * on a black screen when a game started. Borderless never touches the display mode.
   */
  static void useBorderless(Path ini) throws IOException {
    CncDdrawIni settings = CncDdrawIni.read(ini);
    settings.set("ddraw", "windowed", "true");
    settings.set("ddraw", "fullscreen", "true");
    settings.set("ddraw", "toggle_borderless", "true");
    settings.set("ddraw", "toggle_upscaled", "false");
    settings.write(ini);
  }

  /** The release's default ddraw.ini (from the cached cnc-ddraw zip, downloading it if needed). */
  static byte[] defaultIni(Path cacheDir) throws IOException, InterruptedException {
    Path zip = download(cacheDir);
    try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
      ZipEntry entry;
      while ((entry = in.getNextEntry()) != null) {
        if (entry.getName().equalsIgnoreCase("ddraw.ini")) {
          return in.readAllBytes();
        }
      }
    }
    throw new IOException("No ddraw.ini in " + zip.getFileName());
  }

  static Path download(Path cacheDir) throws IOException, InterruptedException {
    Files.createDirectories(cacheDir);
    HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20)).build();
    String json;
    try {
      json = client.send(HttpRequest.newBuilder(URI.create(RELEASES_API))
              .header("Accept", "application/vnd.github+json").header("User-Agent", "taf-client").build(),
          HttpResponse.BodyHandlers.ofString()).body();
    } catch (IOException e) {
      Path cached = newestCached(cacheDir);
      if (cached != null) {
        return cached;
      }
      throw e;
    }
    String tag = find(json, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    String url = find(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]*/" + Pattern.quote(ASSET_NAME) + ")\"");
    if (url == null) {
      throw new IOException("No " + ASSET_NAME + " in the latest cnc-ddraw release");
    }
    Path zip = cacheDir.resolve("cnc-ddraw-" + (tag == null ? "latest" : tag.replaceAll("[^A-Za-z0-9._-]", "_")) + ".zip");
    if (!Files.isRegularFile(zip)) {
      Path part = cacheDir.resolve(zip.getFileName() + ".part");
      HttpResponse<Path> response = client.send(HttpRequest.newBuilder(URI.create(url))
          .header("User-Agent", "taf-client").build(), HttpResponse.BodyHandlers.ofFile(part));
      if (response.statusCode() != 200) {
        Files.deleteIfExists(part);
        throw new IOException("Downloading cnc-ddraw failed: HTTP " + response.statusCode());
      }
      Files.move(part, zip, StandardCopyOption.REPLACE_EXISTING);
    }
    return zip;
  }

  private static Path newestCached(Path cacheDir) throws IOException {
    try (var files = Files.list(cacheDir)) {
      return files.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
          .max((a, b) -> Long.compare(a.toFile().lastModified(), b.toFile().lastModified())).orElse(null);
    }
  }

  private static String find(String text, String regex) {
    Matcher matcher = Pattern.compile(regex).matcher(text);
    return matcher.find() ? matcher.group(1) : null;
  }

  /** Starts the config tool through wine from the game folder, its output going to {@code logFile}. */
  static Process openConfig(Path configExe, Path logFile) throws IOException {
    return new ProcessBuilder(HostPlatform.commandFor(configExe))
        .directory(configExe.getParent().toFile())
        .redirectErrorStream(true)
        .redirectOutput(logFile.toFile())
        .start();
  }
}
