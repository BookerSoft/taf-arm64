package com.faforever.client.fa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only view of a wine prefix's registry file (user.reg or system.reg). Keys are looked up as in regedit, e.g.
 * {@code Software\Wine\Mac Driver}, case-insensitively. String values come back unescaped, dword values as decimal
 * strings; other types (hex:, multi-line) are skipped. Changes go through {@code wine reg add}, never this class.
 */
public final class WineRegistryFile {

  private final Map<String, Map<String, String>> keys = new HashMap<>();

  private WineRegistryFile() {
  }

  public static WineRegistryFile read(Path file) {
    try {
      return parse(Files.readString(file, StandardCharsets.ISO_8859_1));
    } catch (IOException | RuntimeException e) {
      return new WineRegistryFile();
    }
  }

  public static WineRegistryFile parse(String text) {
    WineRegistryFile registry = new WineRegistryFile();
    Map<String, String> current = null;
    for (String rawLine : text.split("\r?\n")) {
      String line = rawLine.strip();
      if (line.startsWith("[")) {
        int end = closingBracket(line);
        if (end < 0) {
          current = null;
          continue;
        }
        String key = unescape(line.substring(1, end)).toLowerCase(Locale.ROOT);
        current = registry.keys.computeIfAbsent(key, k -> new HashMap<>());
        continue;
      }
      if (current == null || line.isEmpty() || line.startsWith(";") || line.startsWith("#")) {
        continue;
      }
      String name;
      int eq;
      if (line.startsWith("@=")) {
        name = "";
        eq = 1;
      } else if (line.startsWith("\"")) {
        int close = closingQuote(line, 1);
        if (close < 0 || close + 1 >= line.length() || line.charAt(close + 1) != '=') {
          continue;
        }
        name = unescape(line.substring(1, close));
        eq = close + 1;
      } else {
        continue;
      }
      String value = parseValue(line.substring(eq + 1));
      if (value != null) {
        current.put(name.toLowerCase(Locale.ROOT), value);
      }
    }
    return registry;
  }

  /** The value, or null when the key or value is not set (or not a string/dword). */
  public String get(String key, String name) {
    Map<String, String> values = keys.get(key.toLowerCase(Locale.ROOT));
    return values == null ? null : values.get(name.toLowerCase(Locale.ROOT));
  }

  public boolean hasKey(String key) {
    return keys.containsKey(key.toLowerCase(Locale.ROOT));
  }

  private static String parseValue(String data) {
    String typePrefix = "";
    String rest = data;
    if (rest.startsWith("str(")) {
      int colon = rest.indexOf(':');
      if (colon < 0) {
        return null;
      }
      typePrefix = "str";
      rest = rest.substring(colon + 1);
    }
    if (rest.startsWith("\"")) {
      int close = closingQuote(rest, 1);
      return close < 0 ? null : unescape(rest.substring(1, close));
    }
    if (typePrefix.isEmpty() && rest.startsWith("dword:")) {
      try {
        return String.valueOf(Long.parseLong(rest.substring(6).trim(), 16));
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return null;
  }

  private static int closingBracket(String line) {
    for (int i = 1; i < line.length(); i++) {
      char c = line.charAt(i);
      if (c == '\\') {
        i++;
      } else if (c == ']') {
        return i;
      }
    }
    return -1;
  }

  private static int closingQuote(String s, int from) {
    for (int i = from; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\') {
        i++;
      } else if (c == '"') {
        return i;
      }
    }
    return -1;
  }

  private static String unescape(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\' && i + 1 < s.length()) {
        char next = s.charAt(++i);
        switch (next) {
          case 'n' -> out.append('\n');
          case 'r' -> out.append('\r');
          case 't' -> out.append('\t');
          case '0' -> out.append('\0');
          default -> out.append(next);
        }
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }
}
