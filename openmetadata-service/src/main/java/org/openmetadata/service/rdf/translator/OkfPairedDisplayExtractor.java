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

package org.openmetadata.service.rdf.translator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.rdf.translator.OkfSignalSupport.OM_NS;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TableData;

/** Detects numeric duration columns paired with a verified formatted display sibling column. */
final class OkfPairedDisplayExtractor {
  private static final double MIN_PAIRED_DURATION_MATCH_RATE = 0.70d;
  private static final int MIN_PAIRED_DURATION_ROWS = 3;
  private static final Pattern RELATIVE_GAP_PATTERN = Pattern.compile("^\\+\\d+(?::\\d+)?\\.\\d+$");

  private static final Set<String> DURATION_NUMERIC_NAMES =
      Set.of(
          "milliseconds",
          "millisecond",
          "ms",
          "seconds",
          "second",
          "sec",
          "secs",
          "duration_ms",
          "duration_s",
          "duration_sec",
          "elapsed_ms",
          "elapsed_sec",
          "elapsed_seconds",
          "runtime_ms",
          "runtime_sec",
          "time_ms",
          "lap_ms");

  private static final Set<String> DURATION_NUMERIC_TOKENS =
      Set.of("milliseconds", "millisecond", "duration_ms", "elapsed_ms");

  private static final Set<String> DURATION_DISPLAY_NAMES =
      Set.of(
          "duration",
          "time",
          "lap_time",
          "laptime",
          "formatted_duration",
          "formatted_time",
          "elapsed",
          "elapsed_time",
          "runtime",
          "pit_duration");

  void emitPairedDisplayColumn(
      final Table table,
      final Column numericColumn,
      final TableData sampleData,
      final Resource subject) {
    if (sampleData != null
        && !nullOrEmpty(sampleData.getColumns())
        && !nullOrEmpty(sampleData.getRows())
        && isNumericDurationColumn(numericColumn)) {
      final String displayColumn = findVerifiedDisplaySibling(table, numericColumn, sampleData);
      if (displayColumn != null) {
        final String message =
            String.format(
                Locale.ROOT,
                "sort/compare numerically by %s, project formatted display column %s when units are unspecified",
                numericColumn.getName(),
                displayColumn);
        subject.addProperty(
            subject.getModel().createProperty(OM_NS, "pairedDisplayColumn"), message);
      }
    }
  }

  private static boolean isNumericDurationColumn(final Column column) {
    final String name = column.getName();
    return !nullOrEmpty(name)
        && (DURATION_NUMERIC_NAMES.contains(name.toLowerCase(Locale.ROOT))
            || OkfSignalSupport.tokenizeName(name).stream()
                .anyMatch(DURATION_NUMERIC_TOKENS::contains));
  }

  private static String findVerifiedDisplaySibling(
      final Table table, final Column numericColumn, final TableData sampleData) {
    final List<Column> candidates =
        listOrEmpty(table.getColumns()).stream()
            .filter(OkfPairedDisplayExtractor::isDisplayDurationCandidate)
            .sorted(
                Comparator.comparingInt(
                        (Column col) -> {
                          final String lower = col.getName().toLowerCase(Locale.ROOT);
                          return lower.contains("duration") || lower.contains("elapsed") ? 0 : 1;
                        })
                    .thenComparing(Column::getName))
            .toList();
    final int numIdx = columnIndex(sampleData.getColumns(), numericColumn.getName());
    final double unitMultiplier = durationMultiplierMs(numericColumn.getName());
    String matched = null;
    if (numIdx >= 0) {
      for (final Column candidate : candidates) {
        final int dispIdx = columnIndex(sampleData.getColumns(), candidate.getName());
        if (dispIdx >= 0
            && verifyDurationAgreement(sampleData.getRows(), numIdx, dispIdx, unitMultiplier)) {
          matched = candidate.getName();
          break;
        }
      }
    }
    return matched;
  }

  private static boolean isDisplayDurationCandidate(final Column column) {
    return !nullOrEmpty(column.getName())
        && OkfSignalSupport.isStringType(column.getDataType())
        && DURATION_DISPLAY_NAMES.contains(column.getName().toLowerCase(Locale.ROOT));
  }

  private static double durationMultiplierMs(final String columnName) {
    final String lower = columnName.toLowerCase(Locale.ROOT);
    return lower.contains("second") && !lower.contains("milli") ? 1000.0d : 1.0d;
  }

  private static boolean verifyDurationAgreement(
      final List<List<Object>> rows,
      final int numIdx,
      final int dispIdx,
      final double unitMultiplier) {
    int checked = 0;
    int matches = 0;
    for (final List<Object> row : rows) {
      if (row != null && numIdx < row.size() && dispIdx < row.size()) {
        final Double numeric = OkfSignalSupport.asDouble(row.get(numIdx));
        final String display = OkfSignalSupport.cleanWhitespace(row.get(dispIdx));
        if (numeric != null && !display.isEmpty()) {
          checked++;
          if (durationRowMatches(numeric * unitMultiplier, display)) {
            matches++;
          }
        }
      }
    }
    return checked >= MIN_PAIRED_DURATION_ROWS
        && (double) matches / checked >= MIN_PAIRED_DURATION_MATCH_RATE;
  }

  private static boolean durationRowMatches(final double numMs, final String display) {
    final boolean result;
    if (RELATIVE_GAP_PATTERN.matcher(display).matches()) {
      result = true;
    } else {
      final Double parsedMs = OkfSignalSupport.parseFormattedDurationMs(display);
      result =
          parsedMs != null
              && Math.abs(parsedMs - numMs) <= Math.max(50.0d, Math.abs(numMs) * 0.02d);
    }
    return result;
  }

  private static int columnIndex(final List<String> columns, final String targetName) {
    int found = -1;
    for (int index = 0; index < columns.size(); index++) {
      if (targetName.equalsIgnoreCase(columns.get(index))) {
        found = index;
        break;
      }
    }
    return found;
  }
}
