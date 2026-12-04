/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds the header row of an uploaded CSV and maps its columns onto the headers an import expects.
 *
 * <p>A file that went through a spreadsheet rarely keeps OpenMetadata's exact header text: Excel
 * renames "entityType" to "Entity Type", drops the required-field "*", and a table created without
 * headers adds a "Column1..ColumnN" row above the real one. Headers are compared on their letters
 * and digits only, with a few common aliases, and the best-matching of the first rows is the header.
 * An optional prefixed header may be given without its prefix ("Description" for
 * "column.description"); a required one, which identifies the layout's rows, must be named in full,
 * so another layout's file ("name" in a schema export) is not read as this one.
 */
public final class CsvHeaderMatcher {
  static final int HEADER_SEARCH_ROWS = 5;
  public static final int ABSENT = -1;

  private static final Map<String, String> ALIASES =
      Map.of(
          "fqn", "fullyqualifiedname",
          "qualifiedname", "fullyqualifiedname",
          "glossaryterm", "glossaryterms",
          "certificationtag", "certification");

  private CsvHeaderMatcher() {}

  /**
   * @param headerRowIndex the row holding the headers, or {@link #ABSENT} when no row matched
   * @param sourceColumns for each expected header, the uploaded column holding it, or {@link
   *     #ABSENT}
   */
  public record Match(int headerRowIndex, List<Integer> sourceColumns) {
    public Match {
      sourceColumns = List.copyOf(sourceColumns);
    }

    public boolean isFound() {
      return headerRowIndex != ABSENT;
    }

    public boolean hasColumn(int expectedIndex) {
      return sourceColumns.get(expectedIndex) != ABSENT;
    }

    public int sourceColumn(int expectedIndex) {
      return sourceColumns.get(expectedIndex);
    }

    /** The named columns of the header row that no expected header claimed: not imported. */
    public List<String> unclaimedHeaders(List<String> headerRow) {
      Set<Integer> claimed = new HashSet<>(sourceColumns);
      List<String> unclaimed = new ArrayList<>();
      for (int column = 0; column < headerRow.size(); column++) {
        String header = headerRow.get(column);
        if (!claimed.contains(column) && header != null && !header.isBlank()) {
          unclaimed.add(header.strip());
        }
      }
      return unclaimed;
    }

    public boolean isExact(int sourceColumnCount) {
      boolean inOrder = headerRowIndex == 0 && sourceColumnCount == sourceColumns.size();
      for (int i = 0; inOrder && i < sourceColumns.size(); i++) {
        inOrder = sourceColumns.get(i) == i;
      }
      return inOrder;
    }
  }

  public static Match match(List<List<String>> leadingRows, List<String> expectedHeaders) {
    Match best = new Match(ABSENT, absentColumns(expectedHeaders.size()));
    int bestScore = 0;
    int rowsToSearch = Math.min(HEADER_SEARCH_ROWS, leadingRows.size());
    for (int rowIndex = 0; rowIndex < rowsToSearch; rowIndex++) {
      List<Integer> columns = matchRow(leadingRows.get(rowIndex), expectedHeaders);
      int score = (int) columns.stream().filter(column -> column != ABSENT).count();
      if (score > bestScore) {
        bestScore = score;
        best = new Match(rowIndex, columns);
      }
    }
    return best;
  }

  static String normalize(String header) {
    String lower = header == null ? "" : header.toLowerCase(Locale.ROOT);
    StringBuilder normalized = new StringBuilder(lower.length());
    for (int i = 0; i < lower.length(); i++) {
      char character = lower.charAt(i);
      if ((character >= 'a' && character <= 'z') || (character >= '0' && character <= '9')) {
        normalized.append(character);
      }
    }
    return normalized.toString();
  }

  private static List<Integer> matchRow(List<String> row, List<String> expectedHeaders) {
    List<String> uploaded = row.stream().map(CsvHeaderMatcher::normalize).toList();
    List<Expected> expected = expectedHeaders.stream().map(Expected::of).toList();
    List<Integer> columns = absentColumns(expected.size());
    Set<Integer> used = new HashSet<>();
    for (HeaderComparison comparison : HeaderComparison.values()) {
      for (int expectedIndex = 0; expectedIndex < expected.size(); expectedIndex++) {
        if (columns.get(expectedIndex) == ABSENT) {
          int source = findColumn(uploaded, expected.get(expectedIndex), comparison, used);
          columns.set(expectedIndex, source);
          used.add(source);
        }
      }
    }
    return columns;
  }

  private static int findColumn(
      List<String> uploaded, Expected expected, HeaderComparison comparison, Set<Integer> used) {
    int found = ABSENT;
    for (int column = 0; found == ABSENT && column < uploaded.size(); column++) {
      if (!used.contains(column) && comparison.matches(uploaded.get(column), expected)) {
        found = column;
      }
    }
    return found;
  }

  private static List<Integer> absentColumns(int size) {
    Integer[] columns = new Integer[size];
    Arrays.fill(columns, ABSENT);
    return new ArrayList<>(Arrays.asList(columns));
  }

  /**
   * An expected header, normalized whole and after its last '.': "column.description" is also
   * "description". A required header, marked "*", has no shorter form.
   */
  private record Expected(String whole, String unprefixed) {
    static Expected of(String header) {
      String name = header == null ? "" : header.strip();
      String whole = normalize(name);
      return new Expected(
          whole, name.endsWith("*") ? whole : normalize(name.substring(name.lastIndexOf('.') + 1)));
    }
  }

  /** Tried in order, so an exact match always wins over a looser one for the same column. */
  private enum HeaderComparison {
    EXACT {
      @Override
      boolean matches(String uploaded, Expected expected) {
        return !uploaded.isEmpty() && uploaded.equals(expected.whole());
      }
    },
    ALIAS {
      @Override
      boolean matches(String uploaded, Expected expected) {
        return expected.whole().equals(ALIASES.get(uploaded));
      }
    },
    PLURAL {
      @Override
      boolean matches(String uploaded, Expected expected) {
        return !uploaded.isEmpty() && singular(uploaded).equals(singular(expected.whole()));
      }
    },
    UNPREFIXED {
      @Override
      boolean matches(String uploaded, Expected expected) {
        return !uploaded.isEmpty()
            && !expected.unprefixed().equals(expected.whole())
            && singular(uploaded).equals(singular(expected.unprefixed()));
      }
    };

    abstract boolean matches(String uploaded, Expected expected);

    private static String singular(String header) {
      return header.endsWith("s") ? header.substring(0, header.length() - 1) : header;
    }
  }
}
