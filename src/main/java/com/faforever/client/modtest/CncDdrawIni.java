package com.faforever.client.modtest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A minimal editor for cnc-ddraw's ddraw.ini that changes nothing it is not asked to: comments, blank lines, order,
 * unknown keys, other sections and the file's line endings stay as they are. Setting a key rewrites only the value
 * part of its line; a key that is not in the section yet is added after the section's last key.
 */
final class CncDdrawIni {

  /** Each line without its terminator; the terminators separately, so the file is written back byte for byte. */
  private final List<String> lines = new ArrayList<>();
  private final List<String> endings = new ArrayList<>();
  private final String newline;

  private CncDdrawIni(String text) {
    int start = 0;
    int crlf = 0;
    int lf = 0;
    while (start < text.length()) {
      int nl = text.indexOf('\n', start);
      if (nl < 0) {
        lines.add(text.substring(start));
        endings.add("");
        break;
      }
      boolean cr = nl > start && text.charAt(nl - 1) == '\r';
      lines.add(text.substring(start, cr ? nl - 1 : nl));
      endings.add(cr ? "\r\n" : "\n");
      if (cr) {
        crlf++;
      } else {
        lf++;
      }
      start = nl + 1;
    }
    newline = crlf >= lf && crlf > 0 ? "\r\n" : (lf > 0 ? "\n" : "\r\n");
  }

  static CncDdrawIni parse(String text) {
    return new CncDdrawIni(text);
  }

  /** ISO-8859-1 maps every byte to one char and back, so whatever the file holds survives a round trip. */
  static CncDdrawIni read(Path file) throws IOException {
    return parse(Files.exists(file) ? Files.readString(file, StandardCharsets.ISO_8859_1) : "");
  }

  void write(Path file) throws IOException {
    Files.writeString(file, toString(), StandardCharsets.ISO_8859_1);
  }

  @Override
  public String toString() {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) {
      out.append(lines.get(i)).append(endings.get(i));
    }
    return out.toString();
  }

  private static String sectionName(String line) {
    String trimmed = line.trim();
    if (trimmed.startsWith("[") && trimmed.indexOf(']') > 0) {
      return trimmed.substring(1, trimmed.indexOf(']')).trim();
    }
    return null;
  }

  private static boolean isComment(String line) {
    String trimmed = line.trim();
    return trimmed.startsWith(";") || trimmed.startsWith("#");
  }

  /** Index of the key's line in the section, or -1. Keys and section names compare case-insensitively. */
  private int find(String section, String key) {
    String current = null;
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      String name = sectionName(line);
      if (name != null) {
        current = name;
        continue;
      }
      if (current == null || !current.equalsIgnoreCase(section) || isComment(line)) {
        continue;
      }
      int eq = line.indexOf('=');
      if (eq > 0 && line.substring(0, eq).trim().equalsIgnoreCase(key)) {
        return i;
      }
    }
    return -1;
  }

  /** The key's value in the section (trimmed), or null when it is not set. */
  String get(String section, String key) {
    int i = find(section, key);
    if (i < 0) {
      return null;
    }
    String line = lines.get(i);
    return line.substring(line.indexOf('=') + 1).trim();
  }

  boolean hasSection(String section) {
    return lines.stream().map(CncDdrawIni::sectionName).anyMatch(section::equalsIgnoreCase);
  }

  /** All keys set in the section, in file order (lower-case key → value). */
  Map<String, String> section(String section) {
    Map<String, String> values = new LinkedHashMap<>();
    String current = null;
    for (String line : lines) {
      String name = sectionName(line);
      if (name != null) {
        current = name;
        continue;
      }
      int eq = line.indexOf('=');
      if (current != null && current.equalsIgnoreCase(section) && !isComment(line) && eq > 0) {
        values.putIfAbsent(line.substring(0, eq).trim().toLowerCase(Locale.ROOT), line.substring(eq + 1).trim());
      }
    }
    return values;
  }

  /** Sets the key; returns whether the file text changed. */
  boolean set(String section, String key, String value) {
    int i = find(section, key);
    if (i >= 0) {
      String line = lines.get(i);
      int eq = line.indexOf('=');
      String rest = line.substring(eq + 1);
      // keep the spacing around the old value ("key = value" stays "key = new")
      int lead = 0;
      while (lead < rest.length() && Character.isWhitespace(rest.charAt(lead))) {
        lead++;
      }
      int trail = rest.length();
      while (trail > lead && Character.isWhitespace(rest.charAt(trail - 1))) {
        trail--;
      }
      String updated = line.substring(0, eq + 1) + rest.substring(0, lead) + value + rest.substring(trail);
      if (updated.equals(line)) {
        return false;
      }
      lines.set(i, updated);
      return true;
    }
    // Not set yet: add it after the last key of the section, or create the section at the end
    int sectionStart = -1;
    int lastKey = -1;
    String current = null;
    for (int j = 0; j < lines.size(); j++) {
      String line = lines.get(j);
      String name = sectionName(line);
      if (name != null) {
        current = name;
        if (name.equalsIgnoreCase(section) && sectionStart < 0) {
          sectionStart = j;
        }
        continue;
      }
      if (current != null && current.equalsIgnoreCase(section) && !isComment(line) && line.indexOf('=') > 0) {
        lastKey = j;
      }
    }
    if (sectionStart < 0) {
      if (!lines.isEmpty() && endings.get(endings.size() - 1).isEmpty()) {
        endings.set(endings.size() - 1, newline);
      }
      lines.add("[" + section + "]");
      endings.add(newline);
      lines.add(key + "=" + value);
      endings.add(newline);
      return true;
    }
    int at = (lastKey >= 0 ? lastKey : sectionStart) + 1;
    if (endings.get(at - 1).isEmpty()) {
      endings.set(at - 1, newline);
    }
    lines.add(at, key + "=" + value);
    endings.add(at, at < lines.size() - 1 ? newline : "");
    return true;
  }
}
