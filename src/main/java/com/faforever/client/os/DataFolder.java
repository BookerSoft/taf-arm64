package com.faforever.client.os;

import java.nio.file.Path;

/**
 * The folder for settings, logs, cache and replays on Linux and macOS: {@code ~/.taforever}, or the one given with
 * {@code -Dtaf.dataDir}. A client with another purpose (such as the Mac app for ta-native) can so keep its own.
 */
public final class DataFolder {

  public static final String PROPERTY = "taf.dataDir";

  private DataFolder() {
  }

  public static Path get() {
    String chosen = System.getProperty(PROPERTY);
    return chosen == null || chosen.isBlank()
        ? Path.of(System.getProperty("user.home"), ".taforever")
        : Path.of(chosen).toAbsolutePath();
  }
}
