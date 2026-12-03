package com.faforever.client.mod;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Covers the pure-Java path used where 7-Zip-JBinding has no native library (arm64). */
public class FeaturedModArchiveExtractorTest {

  private static final Map<String, String> FILES = new LinkedHashMap<>();

  static {
    FILES.put("TAESC/TotalA.exe", "exe");
    FILES.put("TAESC/maps/Some Map.ufo", "map");
    FILES.put("Other/readme.txt", "skip me");
  }

  @TempDir
  Path tmp;

  private Function<String, Path> onlyUnder(Path target, String regex) {
    Pattern pattern = Pattern.compile(regex);
    return name -> {
      Matcher m = pattern.matcher(name);
      return m.find() ? target.resolve(m.group(1)) : null;
    };
  }

  private void assertExtracted(Path target) throws IOException {
    assertEquals("exe", Files.readString(target.resolve("TotalA.exe")));
    assertEquals("map", Files.readString(target.resolve("maps/Some Map.ufo")));
    assertFalse(Files.exists(target.resolve("readme.txt")));
  }

  @Test
  public void extracts7zWithLzma2() throws IOException {
    Path archive = tmp.resolve("pkg.7z");
    try (SevenZOutputFile out = new SevenZOutputFile(archive.toFile())) {
      out.setContentCompression(SevenZMethod.LZMA2);
      for (Map.Entry<String, String> f : FILES.entrySet()) {
        SevenZArchiveEntry entry = new SevenZArchiveEntry();
        entry.setName(f.getKey().replace('/', '\\'));  // Windows-made archives use backslashes
        out.putArchiveEntry(entry);
        out.write(f.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeArchiveEntry();
      }
    }
    Path target = tmp.resolve("out7z");
    FeaturedModArchiveExtractor.extractWithCommonsCompress(archive, onlyUnder(target, "^TAESC/(.*)"));
    assertExtracted(target);
  }

  @Test
  public void extractsZip() throws IOException {
    Path archive = tmp.resolve("pkg.zip");
    try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive))) {
      for (Map.Entry<String, String> f : FILES.entrySet()) {
        out.putNextEntry(new ZipEntry(f.getKey()));
        out.write(f.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    Path target = tmp.resolve("outzip");
    FeaturedModArchiveExtractor.extractWithCommonsCompress(archive, onlyUnder(target, "^TAESC/(.*)"));
    assertExtracted(target);
  }

  @Test
  public void extractsTarGz() throws IOException {
    Path archive = tmp.resolve("pkg.tar.gz");
    try (OutputStream file = Files.newOutputStream(archive);
         TarArchiveOutputStream out = new TarArchiveOutputStream(new GzipCompressorOutputStream(file))) {
      for (Map.Entry<String, String> f : FILES.entrySet()) {
        byte[] data = f.getValue().getBytes(StandardCharsets.UTF_8);
        TarArchiveEntry entry = new TarArchiveEntry(f.getKey());
        entry.setSize(data.length);
        out.putArchiveEntry(entry);
        out.write(data);
        out.closeArchiveEntry();
      }
    }
    Path target = tmp.resolve("outtar");
    FeaturedModArchiveExtractor.extractWithCommonsCompress(archive, onlyUnder(target, "^TAESC/(.*)"));
    assertExtracted(target);
  }

  @Test
  public void overwritesExistingFiles() throws IOException {
    Path target = tmp.resolve("outzip");
    Files.createDirectories(target);
    Files.writeString(target.resolve("TotalA.exe"), "old");
    extractsZip();
  }
}
