package com.faforever.client.os;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class DataFolderTest {

  private final String before = System.getProperty(DataFolder.PROPERTY);

  @AfterEach
  public void tearDown() {
    if (before == null) {
      System.clearProperty(DataFolder.PROPERTY);
    } else {
      System.setProperty(DataFolder.PROPERTY, before);
    }
  }

  @Test
  public void regularFolder() {
    System.clearProperty(DataFolder.PROPERTY);
    assertEquals(Path.of(System.getProperty("user.home"), ".taforever"), DataFolder.get());
  }

  @Test
  public void ownFolder() {
    System.setProperty(DataFolder.PROPERTY, "/some/where/.taforever-native");
    assertEquals(Path.of("/some/where/.taforever-native"), DataFolder.get());
  }
}
