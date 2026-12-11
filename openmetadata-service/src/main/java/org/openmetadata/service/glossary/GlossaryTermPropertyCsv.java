package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The text of the {@code properties} column of the glossary CSV: {@code name:value} entries
 * separated by {@code ;}, and several values of one property separated by {@code |}. A name or a
 * value that holds one of the separators, a quote, a line break or an edge space is written
 * between double quotes with a quote doubled, so any value round-trips.
 */
public final class GlossaryTermPropertyCsv {
  private static final char ENTRY_SEPARATOR = ';';
  private static final char VALUE_SEPARATOR = '|';
  private static final char NAME_SEPARATOR = ':';
  private static final char QUOTE = '"';

  private final String text;
  private int position;

  private GlossaryTermPropertyCsv(final String text) {
    this.text = text;
  }

  /**
   * The values the cell names, by property name in cell order. A property written with no value
   * maps to an empty list, which clears it. Throws {@link IllegalArgumentException} for a cell
   * that does not follow the format.
   */
  public static Map<String, List<String>> parse(final String cell) {
    final Map<String, List<String>> values = new LinkedHashMap<>();
    if (!nullOrEmpty(cell) && !cell.isBlank()) {
      final GlossaryTermPropertyCsv parser = new GlossaryTermPropertyCsv(cell);
      parser.readEntries(values);
    }
    return values;
  }

  public static String format(final Map<String, List<String>> values) {
    final List<String> entries = new ArrayList<>();
    if (values != null) {
      values.forEach(
          (name, list) -> {
            if (!nullOrEmpty(list)) {
              entries.add(quoteIfNeeded(name) + NAME_SEPARATOR + formatValues(list));
            }
          });
    }
    return String.join(String.valueOf(ENTRY_SEPARATOR), entries);
  }

  private static String formatValues(final List<String> list) {
    return String.join(
        String.valueOf(VALUE_SEPARATOR), list.stream().map(value -> quoteIfNeeded(value)).toList());
  }

  private static String quoteIfNeeded(final String token) {
    return needsQuotes(token) ? QUOTE + token.replace("\"", "\"\"") + QUOTE : token;
  }

  private static boolean needsQuotes(final String token) {
    return token.isEmpty()
        || token.chars().anyMatch(GlossaryTermPropertyCsv::isSpecial)
        || !token.equals(token.strip());
  }

  private static boolean isSpecial(final int character) {
    return character == ENTRY_SEPARATOR
        || character == VALUE_SEPARATOR
        || character == QUOTE
        || character == '\n'
        || character == '\r';
  }

  private void readEntries(final Map<String, List<String>> values) {
    skipSpace();
    while (position < text.length()) {
      final String name = readToken(NAME_SEPARATOR);
      expect(NAME_SEPARATOR, name);
      if (values.putIfAbsent(name, readValues(name)) != null) {
        throw problem("Property '%s' appears more than once".formatted(name));
      }
      skipSpace();
      if (position < text.length()) {
        expect(ENTRY_SEPARATOR, name);
        skipSpace();
      }
    }
  }

  private List<String> readValues(final String name) {
    final List<String> list = new ArrayList<>();
    skipSpace();
    if (position < text.length() && text.charAt(position) != ENTRY_SEPARATOR) {
      list.add(readToken(VALUE_SEPARATOR));
      skipSpace();
      while (position < text.length() && text.charAt(position) == VALUE_SEPARATOR) {
        position++;
        skipSpace();
        list.add(readToken(VALUE_SEPARATOR));
        skipSpace();
      }
    }
    return list;
  }

  private String readToken(final char extraStop) {
    return position < text.length() && text.charAt(position) == QUOTE
        ? readQuoted()
        : readRaw(extraStop);
  }

  private String readRaw(final char extraStop) {
    final int start = position;
    while (position < text.length() && !isRawStop(text.charAt(position), extraStop)) {
      position++;
    }
    final String token = text.substring(start, position).strip();
    if (token.isEmpty()) {
      throw problem("An empty name or value at position %d".formatted(start + 1));
    }
    return token;
  }

  private boolean isRawStop(final char character, final char extraStop) {
    return character == ENTRY_SEPARATOR
        || character == VALUE_SEPARATOR
        || character == extraStop
        || character == QUOTE;
  }

  private String readQuoted() {
    final StringBuilder token = new StringBuilder();
    position++;
    boolean closed = false;
    while (!closed && position < text.length()) {
      final char character = text.charAt(position++);
      if (character != QUOTE) {
        token.append(character);
      } else if (position < text.length() && text.charAt(position) == QUOTE) {
        token.append(QUOTE);
        position++;
      } else {
        closed = true;
      }
    }
    if (!closed) {
      throw problem("A quoted name or value is not closed");
    }
    return token.toString();
  }

  private void expect(final char separator, final String after) {
    if (position >= text.length() || text.charAt(position) != separator) {
      throw problem(
          "Expected '%c' after '%s'; write each entry as name:value".formatted(separator, after));
    }
    position++;
  }

  private void skipSpace() {
    while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
      position++;
    }
  }

  private static IllegalArgumentException problem(final String reason) {
    return new IllegalArgumentException("Invalid properties cell: " + reason);
  }
}
