package org.dicoogle.deid.ocr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A region of an image that holds PHI, as returned by {@code POST /regions} ({@code PhiRegion} /
 * {@code RectangleRegion} in the specification). Only rectangles exist in version 1.2.0.
 */
public record PhiRegion(String type, int x, int y, int width, int height) {

  public static PhiRegion rect(int x, int y, int width, int height) {
    return new PhiRegion("rect", x, y, width, height);
  }

  /**
   * Parses the JSON array returned by {@code /regions}. The format is a flat array of flat objects,
   * so a small parser avoids tying the plugin to one Jackson major version. Unknown region types
   * are rejected, since silently skipping one would leave PHI visible.
   */
  public static List<PhiRegion> parseArray(String json) {
    List<PhiRegion> out = new ArrayList<>();
    for (Map<String, String> obj : new FlatJson(json).array()) {
      String type = obj.getOrDefault("type", "rect");
      if (!"rect".equals(type)) {
        throw new IllegalArgumentException("Unsupported PHI region type: " + type);
      }
      out.add(
          new PhiRegion(type, num(obj, "x"), num(obj, "y"), num(obj, "width"), num(obj, "height")));
    }
    return out;
  }

  private static int num(Map<String, String> obj, String key) {
    String v = obj.get(key);
    if (v == null) {
      throw new IllegalArgumentException("PHI region without '" + key + "'");
    }
    return (int) Math.round(Double.parseDouble(v));
  }

  /** Minimal parser for {@code [ {"k": "v" | number, ...}, ... ]}. */
  private static final class FlatJson {
    private final String s;
    private int i;

    FlatJson(String s) {
      this.s = s;
    }

    List<Map<String, String>> array() {
      List<Map<String, String>> out = new ArrayList<>();
      expect('[');
      if (peek() == ']') {
        i++;
        return out;
      }
      while (true) {
        out.add(object());
        char c = next();
        if (c == ']') {
          return out;
        }
        if (c != ',') {
          throw error("',' or ']'");
        }
      }
    }

    private Map<String, String> object() {
      Map<String, String> obj = new HashMap<>();
      expect('{');
      if (peek() == '}') {
        i++;
        return obj;
      }
      while (true) {
        String key = string();
        expect(':');
        String value = peek() == '"' ? string() : literal();
        obj.put(key, value);
        char c = next();
        if (c == '}') {
          return obj;
        }
        if (c != ',') {
          throw error("',' or '}'");
        }
      }
    }

    private String string() {
      expect('"');
      StringBuilder sb = new StringBuilder();
      while (i < s.length()) {
        char c = s.charAt(i++);
        if (c == '"') {
          return sb.toString();
        }
        if (c == '\\' && i < s.length()) {
          char e = s.charAt(i++);
          switch (e) {
            case 'n' -> sb.append('\n');
            case 't' -> sb.append('\t');
            case 'r' -> sb.append('\r');
            case 'b' -> sb.append('\b');
            case 'f' -> sb.append('\f');
            case 'u' -> {
              sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
              i += 4;
            }
            default -> sb.append(e);
          }
        } else {
          sb.append(c);
        }
      }
      throw error("closing '\"'");
    }

    private String literal() {
      skipWs();
      int start = i;
      while (i < s.length() && ",}] \t\r\n".indexOf(s.charAt(i)) < 0) {
        i++;
      }
      if (start == i) {
        throw error("a value");
      }
      return s.substring(start, i);
    }

    private void expect(char c) {
      if (next() != c) {
        throw error("'" + c + "'");
      }
    }

    private char next() {
      skipWs();
      if (i >= s.length()) {
        throw error("more input");
      }
      return s.charAt(i++);
    }

    private char peek() {
      skipWs();
      return i < s.length() ? s.charAt(i) : '\0';
    }

    private void skipWs() {
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
        i++;
      }
    }

    private IllegalArgumentException error(String expected) {
      return new IllegalArgumentException(
          "Invalid regions JSON: expected " + expected + " at " + i);
    }
  }
}
