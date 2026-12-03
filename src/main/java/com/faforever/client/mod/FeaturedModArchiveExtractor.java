package com.faforever.client.mod;

import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream;
import net.sf.sevenzipjbinding.simple.ISimpleInArchiveItem;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.function.Function;

/**
 * Extracts featured-mod install packages.
 *
 * <p>Uses 7-Zip-JBinding where its native library is available (it reads every format 7-Zip does). The
 * {@code sevenzipjbinding-all-platforms} jar only ships natives for x86/x86-64 Linux, x86-64 macOS and x86/x64
 * Windows, so on arm64 (and anywhere else the native fails to load) this falls back to pure-Java Apache
 * commons-compress, which handles 7z, zip, and tar (optionally gzip/bzip2/xz compressed).
 */
public final class FeaturedModArchiveExtractor {

  private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

  private static final byte[] SEVEN_Z_SIGNATURE = {'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C};
  private static final byte[] ZIP_SIGNATURE = {'P', 'K'};

  private static volatile Boolean nativeSevenZipAvailable;

  private FeaturedModArchiveExtractor() {
  }

  /**
   * Extracts every file whose archive path (with {@code /} separators) {@code destinationFor} maps to a
   * non-null destination. Existing files at the destination are replaced.
   */
  public static void extract(Path archive, Function<String, Path> destinationFor) throws IOException {
    if (isNativeSevenZipAvailable()) {
      extractWithSevenZipJBinding(archive, destinationFor);
    } else {
      extractWithCommonsCompress(archive, destinationFor);
    }
  }

  static boolean isNativeSevenZipAvailable() {
    Boolean available = nativeSevenZipAvailable;
    if (available == null) {
      synchronized (FeaturedModArchiveExtractor.class) {
        available = nativeSevenZipAvailable;
        if (available == null) {
          try {
            SevenZip.initSevenZipFromPlatformJAR();
            available = true;
          } catch (Throwable t) {
            logger.info("7-Zip-JBinding native library unavailable on {}/{} ({}); using pure-Java extraction",
                System.getProperty("os.name"), System.getProperty("os.arch"), t.toString());
            available = false;
          }
          nativeSevenZipAvailable = available;
        }
      }
    }
    return available;
  }

  private static void extractWithSevenZipJBinding(Path archive, Function<String, Path> destinationFor) throws IOException {
    try (RandomAccessFile randomAccessFile = new RandomAccessFile(archive.toFile(), "r");
         RandomAccessFileInStream inStream = new RandomAccessFileInStream(randomAccessFile);
         IInArchive inArchive = SevenZip.openInArchive(null, inStream)) {
      for (ISimpleInArchiveItem item : inArchive.getSimpleInterface().getArchiveItems()) {
        if (item.isFolder()) {
          continue;
        }
        String entryName = item.getPath().replace('\\', '/');
        Path dest = destinationFor.apply(entryName);
        if (dest == null) {
          continue;
        }
        logger.info("[extract] {}:{} to {}", archive, entryName, dest);
        prepareDestination(dest);
        IOException[] writeError = new IOException[1];
        ExtractOperationResult result;
        try (OutputStream out = new FileOutputStream(dest.toFile())) {
          result = item.extractSlow(data -> {
            try {
              out.write(data);
            } catch (IOException e) {
              writeError[0] = e;
              return 0;
            }
            return data.length;
          });
        }
        if (writeError[0] != null) {
          throw writeError[0];
        }
        if (result != ExtractOperationResult.OK) {
          throw new IOException(String.format("Error extracting %s from %s: %s", entryName, archive, result));
        }
      }
    }
  }

  static void extractWithCommonsCompress(Path archive, Function<String, Path> destinationFor) throws IOException {
    byte[] header = new byte[SEVEN_Z_SIGNATURE.length];
    int headerLength;
    try (InputStream in = Files.newInputStream(archive)) {
      headerLength = in.readNBytes(header, 0, header.length);
    }

    if (startsWith(header, headerLength, SEVEN_Z_SIGNATURE)) {
      try (SevenZFile sevenZFile = new SevenZFile(archive.toFile())) {
        SevenZArchiveEntry entry;
        while ((entry = sevenZFile.getNextEntry()) != null) {
          if (entry.isDirectory()) {
            continue;
          }
          writeEntry(archive, entry.getName(), sevenZFile.getInputStream(entry), destinationFor);
        }
      }
    } else if (startsWith(header, headerLength, ZIP_SIGNATURE)) {
      try (ZipFile zipFile = new ZipFile(archive.toFile())) {
        for (ZipArchiveEntry entry : Collections.list(zipFile.getEntries())) {
          if (entry.isDirectory()) {
            continue;
          }
          try (InputStream in = zipFile.getInputStream(entry)) {
            writeEntry(archive, entry.getName(), in, destinationFor);
          }
        }
      }
    } else {
      extractStreamArchive(archive, destinationFor);
    }
  }

  /** tar, tar.gz, tar.bz2, tar.xz, ... (anything commons-compress can autodetect as a stream). */
  private static void extractStreamArchive(Path archive, Function<String, Path> destinationFor) throws IOException {
    InputStream raw = new BufferedInputStream(Files.newInputStream(archive));
    try {
      InputStream decompressed;
      try {
        decompressed = new BufferedInputStream(new CompressorStreamFactory().createCompressorInputStream(raw));
      } catch (Exception notCompressed) {
        decompressed = raw;
      }
      try (ArchiveInputStream archiveIn = new ArchiveStreamFactory().createArchiveInputStream(decompressed)) {
        ArchiveEntry entry;
        while ((entry = archiveIn.getNextEntry()) != null) {
          if (entry.isDirectory() || !archiveIn.canReadEntryData(entry)) {
            continue;
          }
          writeEntry(archive, entry.getName(), archiveIn, destinationFor);
        }
      } catch (org.apache.commons.compress.archivers.ArchiveException e) {
        throw new IOException("Unsupported archive format for " + archive
            + " (7-Zip-JBinding is not available on this platform, and the pure-Java fallback reads 7z, zip and tar only)", e);
      }
    } finally {
      raw.close();
    }
  }

  private static void writeEntry(Path archive, String rawName, InputStream in, Function<String, Path> destinationFor) throws IOException {
    String entryName = rawName.replace('\\', '/');
    Path dest = destinationFor.apply(entryName);
    if (dest == null) {
      return;
    }
    logger.info("[extract] {}:{} to {}", archive, entryName, dest);
    prepareDestination(dest);
    try (OutputStream out = Files.newOutputStream(dest)) {
      in.transferTo(out);
    }
  }

  private static void prepareDestination(Path dest) throws IOException {
    Path parent = dest.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.deleteIfExists(dest);
  }

  private static boolean startsWith(byte[] data, int length, byte[] prefix) {
    if (length < prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (data[i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }
}
