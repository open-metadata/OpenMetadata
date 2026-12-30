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

package org.openmetadata.service.projection;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rows an UPDATE or DELETE will change, selected with the statement's own predicate before it
 * runs. Locking them in id order serializes the selection with the statement and with any other
 * writer, so the selected rows are exactly the ones the statement changes.
 */
record RowSelection(String table, boolean delete, String predicate) {
  private static final Pattern TARGET =
      Pattern.compile(
          "^\\s*(UPDATE|DELETE\\s+FROM)\\s+([A-Za-z_][A-Za-z0-9_]*)(?:\\s|$)",
          Pattern.CASE_INSENSITIVE);

  static RowSelection of(final String sql) {
    final Matcher target = TARGET.matcher(sql);
    if (!target.find()) {
      throw new IllegalArgumentException("Not a single-table UPDATE or DELETE: " + sql);
    }
    final boolean delete = target.group(1).toUpperCase(Locale.ROOT).startsWith("DELETE");
    return new RowSelection(target.group(2), delete, topLevelWhere(sql, target.end()));
  }

  /** A locking query for {@code columns} of the rows the statement changes. */
  String query(final String columns, final String order) {
    return "SELECT "
        + columns
        + " FROM "
        + table
        + (predicate.isEmpty() ? "" : " WHERE " + predicate)
        + " ORDER BY "
        + order
        + " FOR UPDATE";
  }

  /**
   * The predicate after the statement's own WHERE, skipping any WHERE inside parentheses or quotes
   * (a subquery or a literal in the SET clause); empty when the statement changes every row.
   */
  static String topLevelWhere(final String sql, final int from) {
    int depth = 0;
    boolean quoted = false;
    for (int i = from; i < sql.length(); i++) {
      final char c = sql.charAt(i);
      if (c == '\'') {
        quoted = !quoted;
      } else if (!quoted && c == '(') {
        depth++;
      } else if (!quoted && c == ')') {
        depth--;
      } else if (!quoted && depth == 0 && isKeyword(sql, i, "WHERE")) {
        return sql.substring(i + 5).strip();
      }
    }
    return "";
  }

  private static boolean isKeyword(final String sql, final int at, final String keyword) {
    return sql.regionMatches(true, at, keyword, 0, keyword.length())
        && (at == 0 || !isWordCharacter(sql.charAt(at - 1)))
        && (at + keyword.length() == sql.length()
            || !isWordCharacter(sql.charAt(at + keyword.length())));
  }

  private static boolean isWordCharacter(final char c) {
    return Character.isLetterOrDigit(c) || c == '_';
  }
}
