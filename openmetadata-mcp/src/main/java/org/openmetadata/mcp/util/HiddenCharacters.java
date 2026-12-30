package org.openmetadata.mcp.util;

import java.util.regex.Pattern;

/**
 * Removes the characters that hide text from the person reading it while a model still reads it:
 * bidirectional overrides and isolates, which make text display in another order than it is read,
 * and Unicode tag characters, which can spell a whole instruction invisibly. Zero-width spaces and
 * joiners, the byte order mark and direction marks stay: Persian and Indic text, emoji and CSV
 * headers use them, and names that carry them must still match.
 * ADR:2026-12-15-mcp-tool-results-drop-hidden-characters
 */
public final class HiddenCharacters {
  private static final Pattern HIDDEN =
      Pattern.compile("[\\u202A-\\u202E\\u2066-\\u2069\\x{E0001}\\x{E0020}-\\x{E007F}]");

  private HiddenCharacters() {}

  public static String strip(String text) {
    return text == null ? null : HIDDEN.matcher(text).replaceAll("");
  }
}
