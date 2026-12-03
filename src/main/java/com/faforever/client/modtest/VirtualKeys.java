package com.faforever.client.modtest;

import javafx.scene.input.KeyCode;

import java.util.HashMap;
import java.util.Map;

/** Windows virtual-key codes (as cnc-ddraw's ddraw.ini stores hotkeys) to and from JavaFX key codes and names. */
final class VirtualKeys {

  private static final Map<KeyCode, Integer> FROM_FX = new HashMap<>();
  private static final Map<Integer, String> NAMES = new HashMap<>();

  private VirtualKeys() {
  }

  private static void put(KeyCode code, int vk, String name) {
    if (code != null) {
      FROM_FX.put(code, vk);
    }
    NAMES.putIfAbsent(vk, name);
  }

  static {
    put(KeyCode.BACK_SPACE, 0x08, "Backspace");
    put(KeyCode.TAB, 0x09, "Tab");
    put(KeyCode.ENTER, 0x0D, "Enter");
    put(KeyCode.SHIFT, 0x10, "Shift");
    put(KeyCode.CONTROL, 0x11, "Ctrl");
    put(KeyCode.ALT, 0x12, "Alt");
    put(KeyCode.PAUSE, 0x13, "Pause_");
    put(KeyCode.CAPS, 0x14, "Caps Lock");
    put(KeyCode.ESCAPE, 0x1B, "Esc");
    put(KeyCode.SPACE, 0x20, "Space");
    put(KeyCode.PAGE_UP, 0x21, "Page Up");
    put(KeyCode.PAGE_DOWN, 0x22, "Page Down");
    put(KeyCode.END, 0x23, "End");
    put(KeyCode.HOME, 0x24, "Home");
    put(KeyCode.LEFT, 0x25, "Left");
    put(KeyCode.UP, 0x26, "Up");
    put(KeyCode.RIGHT, 0x27, "Right");
    put(KeyCode.DOWN, 0x28, "Down");
    put(KeyCode.PRINTSCREEN, 0x2C, "PrtScn");
    put(KeyCode.INSERT, 0x2D, "Insert");
    put(KeyCode.DELETE, 0x2E, "Delete");
    for (int i = 0; i <= 9; i++) {
      put(KeyCode.valueOf("DIGIT" + i), 0x30 + i, String.valueOf(i));
      put(KeyCode.valueOf("NUMPAD" + i), 0x60 + i, "Num " + i);
    }
    for (char c = 'A'; c <= 'Z'; c++) {
      put(KeyCode.valueOf(String.valueOf(c)), c, String.valueOf(c));
    }
    put(KeyCode.MULTIPLY, 0x6A, "Num *");
    put(KeyCode.ADD, 0x6B, "Num +");
    put(KeyCode.SUBTRACT, 0x6D, "Num -");
    put(KeyCode.DECIMAL, 0x6E, "Num Del");
    put(KeyCode.DIVIDE, 0x6F, "Num /");
    for (int i = 1; i <= 24; i++) {
      put(KeyCode.valueOf("F" + i), 0x6F + i, "F" + i);
    }
    put(KeyCode.NUM_LOCK, 0x90, "Num Lock");
    put(KeyCode.SCROLL_LOCK, 0x91, "Scroll Lock");
    put(null, 0xA0, "Shift");
    put(null, 0xA1, "Shift");
    put(null, 0xA2, "Ctrl");
    put(null, 0xA3, "R Ctrl");
    put(null, 0xA4, "Alt");
    put(null, 0xA5, "R Alt");
    put(KeyCode.SEMICOLON, 0xBA, ";");
    put(KeyCode.EQUALS, 0xBB, "=");
    put(KeyCode.COMMA, 0xBC, ",");
    put(KeyCode.MINUS, 0xBD, "-");
    put(KeyCode.PERIOD, 0xBE, ".");
    put(KeyCode.SLASH, 0xBF, "/");
    put(KeyCode.BACK_QUOTE, 0xC0, "`");
    put(KeyCode.OPEN_BRACKET, 0xDB, "[");
    put(KeyCode.BACK_SLASH, 0xDC, "\\");
    put(KeyCode.CLOSE_BRACKET, 0xDD, "]");
    put(KeyCode.QUOTE, 0xDE, "'");
  }

  /** The virtual-key code for a JavaFX key, or -1 when it has none. */
  static int fromKeyCode(KeyCode code) {
    return FROM_FX.getOrDefault(code, -1);
  }

  static String name(int vk) {
    if (vk == 0) {
      return "";
    }
    return NAMES.getOrDefault(vk, String.format("0x%02X", vk));
  }
}
