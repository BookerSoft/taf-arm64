package com.faforever.client.legacy;

import com.faforever.client.fa.HostPlatform;
import com.faforever.client.os.OsUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;


@Lazy
@Service
@Profile({"linux", "mac"})
public class PosixUidService implements UidService {

  /**
   * Through wine, the first faf-uid.exe of a session also starts wineserver and may update the prefix (after a new
   * wine, or on a slow or freshly set-up Mac), which can take well over the usual 30 s.
   */
  static final Duration WINE_TIMEOUT = Duration.ofSeconds(120);

  @Override
  public String generate(String sessionId, Path logFile) throws IOException {
    String uidDir = System.getProperty("nativeDir", "lib");
    // Linux: native faf-uid. macOS has no native build, so faf-uid.exe runs through wine.
    Path uidPath = Paths.get(uidDir).resolve(HostPlatform.helperName("faf-uid"));
    List<String> command = new ArrayList<>(HostPlatform.commandFor(uidPath));
    command.add(sessionId);
    String[] cmd = command.toArray(new String[0]);
    return HostPlatform.runsExeThroughWine() ? OsUtils.execAndGetOutput(WINE_TIMEOUT, cmd) : OsUtils.execAndGetOutput(cmd);
  }
}
