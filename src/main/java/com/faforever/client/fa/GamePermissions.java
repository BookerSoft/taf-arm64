package com.faforever.client.fa;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Makes an existing game folder usable through wine on macOS and Linux ("I already have X" in the install dialog).
 * Copies from other machines, archives and Windows drives often arrive with files the user cannot write (TA writes its
 * logs, ini files and registry overrides into its own folder), directories that cannot be listed, or, on macOS, the
 * com.apple.quarantine attribute. This gives the owner read and write access (and search access on directories),
 * marks .exe and .dll files executable, and removes the quarantine attribute. It never changes ownership, never follows
 * symlinks and stays inside the folder.
 */
@Slf4j
public final class GamePermissions {

  public static final String QUARANTINE = "com.apple.quarantine";
  public static final int MAX_ENTRIES = 50_000;

  /** What a run did; {@code error} is the first problem met, or null. */
  public record Result(int visited, int permissionsChanged, int quarantineRemoved, int failures, boolean posix,
                       boolean writable, boolean truncated, boolean cancelled, String fileSystem, String error) {

    /** One line for the install dialog. */
    public String summary() {
      if (cancelled) {
        return "Permissions check cancelled.";
      }
      StringBuilder text = new StringBuilder();
      if (!posix) {
        text.append("Drive (").append(fileSystem).append(") doesn't use permissions; folder is ")
            .append(writable ? "writable." : "NOT writable.");
      } else if (permissionsChanged == 0) {
        text.append("Permissions OK (").append(visited).append(" items checked).");
      } else {
        text.append("Fixed permissions on ").append(permissionsChanged).append(permissionsChanged == 1 ? " item." : " items.");
      }
      if (quarantineRemoved > 0) {
        text.append(" Removed the download quarantine from ").append(quarantineRemoved)
            .append(quarantineRemoved == 1 ? " file." : " files.");
      }
      if (posix && !writable) {
        text.append(" The folder is still NOT writable.");
      }
      if (failures > 0) {
        text.append(" Can't change ").append(failures).append(failures == 1 ? " item" : " items")
            .append(error != null ? ": " + error : ".");
      }
      if (truncated) {
        text.append(" Stopped after ").append(MAX_ENTRIES).append(" items.");
      }
      return text.toString();
    }
  }

  private GamePermissions() {
  }

  public static Result fix(Path folder, boolean removeQuarantine, BooleanSupplier cancelled) throws IOException {
    Path root = folder.toAbsolutePath().normalize();
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(root)) {
      throw new IOException("Not a folder: " + root);
    }
    FileStore store = Files.getFileStore(root);
    boolean posix = store.supportsFileAttributeView("posix") && supportsPermissions(store);
    // The JDK's xattr view on macOS only sees "user."-style names, not com.apple.quarantine, so macOS's own tools do it
    Walker walker = new Walker(root, posix, cancelled);
    Files.walkFileTree(root, walker);
    if (removeQuarantine && !walker.cancelledRun) {
      walker.quarantined = removeQuarantineWithTools(root);
    }
    boolean writable = Files.isWritable(root);
    Result result = new Result(walker.visited, walker.changed, walker.quarantined, walker.failures, posix, writable,
        walker.truncated, walker.cancelledRun, store.type(), walker.firstError);
    log.info("[GamePermissions] {}: {}", root, result);
    return result;
  }

  /** macOS mounts some drives (HFS+/exFAT with "noowners", msdos) where chmod is accepted but means nothing. */
  private static boolean supportsPermissions(FileStore store) {
    String type = store.type().toLowerCase(Locale.ROOT);
    return !(type.contains("msdos") || type.contains("fat") || type.contains("ntfs") || type.contains("fuseblk"));
  }

  /** Counts the quarantined items (find -xattrname, not following symlinks), then removes the attribute (xattr -dr). */
  private static int removeQuarantineWithTools(Path root) {
    try {
      Process find = new ProcessBuilder("find", root.toString(), "-xattrname", QUARANTINE)
          .redirectError(ProcessBuilder.Redirect.DISCARD).start();
      int count = (int) new String(find.getInputStream().readAllBytes()).lines().filter(l -> !l.isBlank()).count();
      find.waitFor(5, TimeUnit.MINUTES);
      if (count == 0) {
        return 0;
      }
      Process xattr = new ProcessBuilder("xattr", "-dr", QUARANTINE, root.toString())
          .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      if (!xattr.waitFor(5, TimeUnit.MINUTES)) {
        xattr.destroy();
      }
      return count;
    } catch (IOException e) {
      log.warn("[GamePermissions] removing the quarantine failed: {}", e.getMessage());
      return 0;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 0;
    }
  }

  static boolean wantsExecute(Path file) {
    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
    return name.endsWith(".exe") || name.endsWith(".dll");
  }

  private static final class Walker extends SimpleFileVisitor<Path> {
    private final Path root;
    private final boolean posix;
    private final BooleanSupplier cancelled;
    int visited;
    int changed;
    int quarantined;
    int failures;
    boolean truncated;
    boolean cancelledRun;
    String firstError;

    Walker(Path root, boolean posix, BooleanSupplier cancelled) {
      this.root = root;
      this.posix = posix;
      this.cancelled = cancelled;
    }

    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
      if (!dir.startsWith(root)) {
        return FileVisitResult.SKIP_SUBTREE;
      }
      // Before the walk lists it: a directory without u+rx cannot be read
      return handle(dir, attrs, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
          PosixFilePermission.OWNER_EXECUTE));
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
      if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
        return next();
      }
      Set<PosixFilePermission> wanted = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
      if (wantsExecute(file)) {
        wanted.add(PosixFilePermission.OWNER_EXECUTE);
      }
      return handle(file, attrs, wanted);
    }

    @Override
    public FileVisitResult visitFileFailed(Path file, IOException e) {
      fail(file, e);
      return next();
    }

    private FileVisitResult handle(Path path, BasicFileAttributes attrs, Set<PosixFilePermission> wanted) {
      visited++;
      if (posix) {
        try {
          Set<PosixFilePermission> current = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
          if (!current.containsAll(wanted)) {
            Set<PosixFilePermission> updated = EnumSet.noneOf(PosixFilePermission.class);
            updated.addAll(current);
            updated.addAll(wanted);
            Files.setPosixFilePermissions(path, updated);
            changed++;
          }
        } catch (IOException | SecurityException e) {
          fail(path, e);
        }
      }
      return next();
    }

    private void fail(Path path, Exception e) {
      failures++;
      if (firstError == null) {
        firstError = root.relativize(path) + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
      }
    }

    private FileVisitResult next() {
      if (cancelled.getAsBoolean()) {
        cancelledRun = true;
        return FileVisitResult.TERMINATE;
      }
      if (visited >= MAX_ENTRIES) {
        truncated = true;
        return FileVisitResult.TERMINATE;
      }
      return FileVisitResult.CONTINUE;
    }
  }

}
