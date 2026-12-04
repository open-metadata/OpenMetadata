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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Picks the delimiter of an uploaded CSV from its first records. DuckDB's own sniffer reads a narrow
 * file ("FQN;Description") as one comma-separated column, which is the very file a user writes to
 * change one field, so the delimiter is chosen here and passed to DuckDB.
 *
 * <p>The delimiter is the candidate that splits the most of the first records into the same number
 * of fields, more than one; quoted text, line breaks included, is skipped. With no such candidate
 * the file is read as comma-separated.
 */
public final class CsvDelimiter {
  static final char[] CANDIDATES = {',', ';', '\t', '|'};
  static final int RECORDS_SAMPLED = 20;
  private static final char QUOTE = '"';

  private CsvDelimiter() {}

  public static char detect(String head) {
    char best = ',';
    int bestScore = 0;
    int bestFields = 1;
    for (char candidate : CANDIDATES) {
      List<Integer> counts = fieldCounts(head, candidate);
      int fields = mostCommon(counts);
      int score = fields > 1 ? (int) counts.stream().filter(count -> count == fields).count() : 0;
      if (score > bestScore || (score == bestScore && score > 0 && fields > bestFields)) {
        best = candidate;
        bestScore = score;
        bestFields = fields;
      }
    }
    return best;
  }

  /** Fields per complete record, for at most {@link #RECORDS_SAMPLED} records. */
  static List<Integer> fieldCounts(String text, char delimiter) {
    List<Integer> counts = new ArrayList<>();
    boolean quoted = false;
    int fields = 1;
    for (int i = 0; i < text.length() && counts.size() < RECORDS_SAMPLED; i++) {
      char character = text.charAt(i);
      if (character == QUOTE) {
        quoted = !quoted;
      } else if (!quoted && character == delimiter) {
        fields++;
      } else if (!quoted && character == '\n') {
        counts.add(fields);
        fields = 1;
      }
    }
    if (counts.isEmpty()) {
      counts.add(fields);
    }
    return counts;
  }

  private static int mostCommon(List<Integer> counts) {
    Map<Integer, Integer> frequency = new HashMap<>();
    counts.forEach(count -> frequency.merge(count, 1, Integer::sum));
    int mostCommon = 1;
    int highest = 0;
    for (Map.Entry<Integer, Integer> entry : frequency.entrySet()) {
      boolean better =
          entry.getValue() > highest
              || (entry.getValue() == highest && entry.getKey() > mostCommon);
      if (better) {
        mostCommon = entry.getKey();
        highest = entry.getValue();
      }
    }
    return mostCommon;
  }
}
