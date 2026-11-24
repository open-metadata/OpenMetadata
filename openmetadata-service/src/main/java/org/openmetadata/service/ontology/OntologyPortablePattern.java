/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.ontology;

import java.util.BitSet;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The regular expressions that an engine can match as SHACL does
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). SHACL reads a pattern as the
 * {@code matches} function of XPath does with no flag. Engines differ in what they add to a
 * common core, so a pattern is taken only when it stays inside it:
 *
 * <ul>
 *   <li>it starts with {@code ^} and ends with {@code $}, and holds no other anchor;
 *   <li>a character is an ASCII letter, a digit, a space, {@code .}, or a backslash before an
 *       ASCII punctuation character;
 *   <li>a character class holds letters, digits, spaces and ranges of them, and may be negated;
 *   <li>a group has no prefix such as {@code (?:}, and holds every alternation;
 *   <li>a quantifier is {@code ?}, {@code *}, {@code +}, {@code {n}}, {@code {n,}} or {@code
 *       {n,m}}, and nothing follows it that would make it lazy or possessive.
 * </ul>
 *
 * An alternation outside a group is refused because {@code ^a|b$} anchors one branch each on an
 * engine that searches and both on an engine that matches the whole value.
 *
 * <p>Postgres is the one engine that was run against every construct of the core. It reads one of
 * them in another way: its {@code .} matches a line feed and a carriage return, and the one of
 * XPath matches neither. So a pattern is written for Postgres with the class of every character
 * but those two in place of each {@code .}. The rest it reads as XPath does. {@code $} matches at
 * the very end only, a range in a class goes by code point whatever the collation, a negated
 * class matches a line break, and a backslash before a punctuation character is that character.
 */
final class OntologyPortablePattern {
  private static final Pattern COUNT = Pattern.compile("0|[1-9][0-9]{0,2}");
  private static final String ANY_BUT_A_LINE_BREAK = "[^\\n\\r]";
  private static final String QUANTIFIERS = "?*+{";
  private static final int MOST_REPEATS = 255;
  private static final char LAST_ASCII = '~';
  private final String body;

  /** Where the body holds a {@code .} that stands for a character. */
  private final BitSet wildcards = new BitSet();

  private int at;

  private OntologyPortablePattern(final String body) {
    this.body = body;
  }

  /**
   * The pattern as Postgres matches it the way XPath matches {@code pattern}, or empty when the
   * pattern leaves the common core.
   */
  static Optional<String> forPostgres(final String pattern) {
    final int end = pattern.length() - 1;
    if (end < 1 || pattern.charAt(0) != '^' || pattern.charAt(end) != '$') {
      return Optional.empty();
    }
    final OntologyPortablePattern parser = new OntologyPortablePattern(pattern.substring(1, end));
    final boolean portable = parser.sequence() && parser.at == parser.body.length();
    return portable ? Optional.of("^" + parser.withoutWildcards() + "$") : Optional.empty();
  }

  private String withoutWildcards() {
    final StringBuilder written = new StringBuilder();
    for (int index = 0; index < body.length(); index++) {
      written.append(
          wildcards.get(index) ? ANY_BUT_A_LINE_BREAK : body.substring(index, index + 1));
    }
    return written.toString();
  }

  private boolean more() {
    return at < body.length();
  }

  /** Atoms, each with at most one quantifier, up to the end of an alternative. */
  private boolean sequence() {
    while (more() && body.charAt(at) != '|' && body.charAt(at) != ')') {
      if (!atom() || !quantifier()) {
        return false;
      }
    }
    return true;
  }

  private boolean atom() {
    final char next = body.charAt(at);
    if (isPlain(next) || next == '.') {
      wildcards.set(at, next == '.');
      at++;
      return true;
    }
    return switch (next) {
      case '\\' -> escaped();
      case '[' -> characterClass();
      case '(' -> group();
      default -> false;
    };
  }

  private static boolean isPlain(final char character) {
    return character == ' ' || character <= LAST_ASCII && Character.isLetterOrDigit(character);
  }

  /** A backslash before a punctuation character, which is read as that character. */
  private boolean escaped() {
    final boolean punctuation =
        at + 1 < body.length()
            && body.charAt(at + 1) > ' '
            && body.charAt(at + 1) <= LAST_ASCII
            && !Character.isLetterOrDigit(body.charAt(at + 1));
    at += 2;
    return punctuation;
  }

  private boolean characterClass() {
    at++;
    at += more() && body.charAt(at) == '^' ? 1 : 0;
    final int first = at;
    while (more() && body.charAt(at) != ']') {
      if (!member()) {
        return false;
      }
    }
    return at > first && more() && body.charAt(at++) == ']';
  }

  /** One plain character of a class, or a range of two digits or of two letters of one case. */
  private boolean member() {
    final char low = body.charAt(at++);
    if (!isPlain(low)) {
      return false;
    }
    if (!more() || body.charAt(at) != '-') {
      return true;
    }
    final char high = at + 1 < body.length() ? body.charAt(at + 1) : ' ';
    at += 2;
    return isPlain(high)
        && low <= high
        && Character.getType(low) == Character.getType(high)
        && low != ' ';
  }

  private boolean group() {
    at++;
    if (more() && body.charAt(at) == '?') {
      return false;
    }
    boolean another = true;
    while (another) {
      final int start = at;
      if (!sequence() || at == start) {
        return false;
      }
      another = more() && body.charAt(at) == '|';
      at += another ? 1 : 0;
    }
    return more() && body.charAt(at++) == ')';
  }

  /** At most one quantifier, with nothing after it that changes how it repeats. */
  private boolean quantifier() {
    if (!more() || QUANTIFIERS.indexOf(body.charAt(at)) < 0) {
      return true;
    }
    if (body.charAt(at) != '{') {
      at++;
    } else if (!counted()) {
      return false;
    }
    return !more() || QUANTIFIERS.indexOf(body.charAt(at)) < 0;
  }

  private boolean counted() {
    final int close = body.indexOf('}', at);
    if (close < 0) {
      return false;
    }
    final String[] bounds = body.substring(at + 1, close).split(",", -1);
    at = close + 1;
    if (bounds.length > 2 || !isCount(bounds[0])) {
      return false;
    }
    return bounds.length == 1
        || bounds[1].isEmpty()
        || isCount(bounds[1]) && Integer.parseInt(bounds[0]) <= Integer.parseInt(bounds[1]);
  }

  private static boolean isCount(final String digits) {
    return COUNT.matcher(digits).matches() && Integer.parseInt(digits) <= MOST_REPEATS;
  }
}
