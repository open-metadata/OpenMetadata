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

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.service.util.FullyQualifiedName;

/** Shared type checks, tokenization, sample extraction, and profile gates for OKF projection. */
final class OkfSignalSupport {
  static final String OM_NS = "https://open-metadata.org/ontology/";
  private static final double FULL_SAMPLE_PERCENT = 100.0d;
  private static final Pattern CAMEL_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
  private static final Pattern NON_ALNUM = Pattern.compile("[^a-zA-Z0-9]+");
  private static final Pattern ISO_DATE_PREFIX =
      Pattern.compile("^(?:19|20)\\d{2}-[01]\\d-[0-3]\\d.*");
  private static final Pattern YYYYMM_PATTERN =
      Pattern.compile("^(?:19|20)\\d{2}(?:0[1-9]|1[0-2])$");
  private static final DateTimeFormatter ISO_DATE_FORMAT =
      DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC);

  private static final Set<ColumnDataType> NUMERIC_TYPES =
      Set.of(
          ColumnDataType.NUMBER,
          ColumnDataType.TINYINT,
          ColumnDataType.SMALLINT,
          ColumnDataType.INT,
          ColumnDataType.BIGINT,
          ColumnDataType.FLOAT,
          ColumnDataType.DOUBLE,
          ColumnDataType.DECIMAL,
          ColumnDataType.NUMERIC,
          ColumnDataType.MONEY);

  private static final Set<ColumnDataType> INTEGER_TYPES =
      Set.of(
          ColumnDataType.TINYINT,
          ColumnDataType.SMALLINT,
          ColumnDataType.INT,
          ColumnDataType.BIGINT);

  private static final Set<ColumnDataType> STRING_TYPES =
      Set.of(
          ColumnDataType.CHAR,
          ColumnDataType.VARCHAR,
          ColumnDataType.STRING,
          ColumnDataType.TEXT,
          ColumnDataType.CLOB,
          ColumnDataType.MEDIUMTEXT,
          ColumnDataType.NTEXT);

  private static final Set<ColumnDataType> DATE_TYPES =
      Set.of(
          ColumnDataType.DATE,
          ColumnDataType.DATETIME,
          ColumnDataType.TIMESTAMP,
          ColumnDataType.TIMESTAMPZ);

  private OkfSignalSupport() {}

  /**
   * Unsampled full-table profiles only
   * (ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph). {@code TableProfile} defaults
   * {@code profileSampleType} to {@code PERCENTAGE} with a {@code null} {@code profileSample} when
   * no sampling is configured; any {@code ROWS} sample type or percentage below 100 treats the
   * profile as sampled.
   */
  static boolean isFullTableProfile(final TableProfile profile) {
    return profile != null
        && profile.getProfileSampleType() != TableProfile.ProfileSampleType.ROWS
        && (profile.getProfileSample() == null
            || profile.getProfileSample() >= FULL_SAMPLE_PERCENT);
  }

  static boolean isNumericType(final ColumnDataType type) {
    return type != null && NUMERIC_TYPES.contains(type);
  }

  static boolean isIntegerType(final ColumnDataType type) {
    return type != null && INTEGER_TYPES.contains(type);
  }

  static boolean isStringType(final ColumnDataType type) {
    return type == null || STRING_TYPES.contains(type);
  }

  static boolean isDateType(final ColumnDataType type) {
    return type != null && DATE_TYPES.contains(type);
  }

  static Set<String> tokenizeName(final String name) {
    final Set<String> tokens = new LinkedHashSet<>();
    if (!nullOrEmpty(name)) {
      final String spaced = CAMEL_BOUNDARY.matcher(name).replaceAll("$1 $2");
      for (final String token : NON_ALNUM.split(spaced.toLowerCase(Locale.ROOT))) {
        if (!token.isEmpty()) {
          tokens.add(token);
        }
      }
    }
    return tokens;
  }

  static Map<String, List<Object>> samplesByColumn(final TableData sampleData) {
    final Map<String, List<Object>> byColumn = new HashMap<>();
    if (sampleData != null
        && !nullOrEmpty(sampleData.getColumns())
        && !nullOrEmpty(sampleData.getRows())) {
      final List<String> columns = sampleData.getColumns();
      for (final String column : columns) {
        if (!nullOrEmpty(column)) {
          byColumn.put(column.toLowerCase(Locale.ROOT), new ArrayList<>());
        }
      }
      collectSampleRows(columns, sampleData.getRows(), byColumn);
    }
    return byColumn;
  }

  private static void collectSampleRows(
      final List<String> columns,
      final List<List<Object>> rows,
      final Map<String, List<Object>> byColumn) {
    for (final List<Object> row : rows) {
      if (row != null) {
        final int limit = Math.min(columns.size(), row.size());
        for (int index = 0; index < limit; index++) {
          final String columnName = columns.get(index);
          final Object value = row.get(index);
          if (!nullOrEmpty(columnName) && value != null) {
            byColumn.get(columnName.toLowerCase(Locale.ROOT)).add(value);
          }
        }
      }
    }
  }

  static Set<String> foreignKeyColumns(final Table table) {
    final Set<String> fkColumns = new LinkedHashSet<>();
    for (final TableConstraint constraint : listOrEmpty(table.getTableConstraints())) {
      if (constraint.getConstraintType() == TableConstraint.ConstraintType.FOREIGN_KEY) {
        for (final String col : listOrEmpty(constraint.getColumns())) {
          if (!nullOrEmpty(col)) {
            fkColumns.add(col.toLowerCase(Locale.ROOT));
          }
        }
      }
    }
    return fkColumns;
  }

  static String columnFqn(final String tableFqn, final Column column) {
    return !nullOrEmpty(column.getFullyQualifiedName())
        ? column.getFullyQualifiedName()
        : FullyQualifiedName.add(tableFqn, column.getName());
  }

  static Double asDouble(final Object value) {
    Double result = null;
    if (value instanceof Number number) {
      final double parsed = number.doubleValue();
      result = Double.isFinite(parsed) ? parsed : null;
    } else if (value instanceof String text && !text.isBlank()) {
      result = parseDoubleQuietly(text.trim());
    }
    return result;
  }

  private static Double parseDoubleQuietly(final String text) {
    Double result = null;
    try {
      final double parsed = Double.parseDouble(text);
      result = Double.isFinite(parsed) ? parsed : null;
    } catch (NumberFormatException ignored) {
      // Non-numeric strings naturally return null.
    }
    return result;
  }

  static Long wholeNonNegativeLong(final Number value) {
    Long result = null;
    if (value != null) {
      final double number = value.doubleValue();
      if (Double.isFinite(number) && number >= 0 && number == Math.rint(number)) {
        result = (long) number;
      }
    }
    return result;
  }

  static String cleanWhitespace(final Object value) {
    return value == null ? "" : value.toString().replace('\n', ' ').replace("\r", "").trim();
  }

  static String truncate(final String text, final int maxLength) {
    return text.length() <= maxLength ? text : text.substring(0, maxLength);
  }

  static String formatTemporalBound(final Object raw) {
    final String formatted;
    if (raw == null) {
      formatted = null;
    } else if (raw instanceof Number number) {
      formatted = formatEpochOrYear(number.longValue());
    } else {
      formatted = trimMidnightSuffix(raw.toString().trim());
    }
    return formatted;
  }

  private static String formatEpochOrYear(final long value) {
    final String formatted;
    if (value >= 1900L && value <= 2100L) {
      formatted = Long.toString(value);
    } else {
      final Instant instant =
          Math.abs(value) >= 100_000_000_000L
              ? Instant.ofEpochMilli(value)
              : Instant.ofEpochSecond(value);
      formatted = ISO_DATE_FORMAT.format(instant);
    }
    return formatted;
  }

  private static String trimMidnightSuffix(final String text) {
    final String result;
    if (text.isEmpty()) {
      result = null;
    } else if (text.endsWith("T00:00:00")
        || text.endsWith(" 00:00:00")
        || text.endsWith("T00:00:00+00:00")
        || text.endsWith(" 00:00:00+00:00")
        || text.endsWith("T00:00:00Z")) {
      result = truncate(text, 10);
    } else {
      result = truncate(text, 32);
    }
    return result;
  }

  static boolean isIsoDateString(final String value) {
    return !nullOrEmpty(value) && ISO_DATE_PREFIX.matcher(value.trim()).matches();
  }

  static boolean isYearMonthString(final String value) {
    return !nullOrEmpty(value) && YYYYMM_PATTERN.matcher(value.trim()).matches();
  }

  /** Parses H:MM:SS.sss, M:SS.sss, or SS.sss duration strings into milliseconds. */
  static Double parseFormattedDurationMs(final String raw) {
    Double result = null;
    if (!nullOrEmpty(raw)) {
      final String trimmed = raw.trim();
      if (!trimmed.isEmpty() && !trimmed.startsWith("+")) {
        result = parseColonDuration(trimmed.split(":"));
      }
    }
    return result;
  }

  private static Double parseColonDuration(final String[] parts) {
    Double result = null;
    try {
      result =
          switch (parts.length) {
            case 1 -> Double.parseDouble(parts[0]) * 1000.0d;
            case 2 -> (Integer.parseInt(parts[0]) * 60.0d + Double.parseDouble(parts[1])) * 1000.0d;
            case 3 -> (Integer.parseInt(parts[0]) * 3600.0d
                    + Integer.parseInt(parts[1]) * 60.0d
                    + Double.parseDouble(parts[2]))
                * 1000.0d;
            default -> null;
          };
    } catch (NumberFormatException ignored) {
      // Unparseable display strings simply return null.
    }
    return result;
  }
}
