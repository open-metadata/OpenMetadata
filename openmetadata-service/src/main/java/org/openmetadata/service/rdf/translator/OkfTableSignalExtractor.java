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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.TableProfile;

/** Extracts bounded table-level OKF signals: row count, temporal range, and dual-grain entity. */
final class OkfTableSignalExtractor {
  private static final double MIN_POPULATED_TEMPORAL_SHARE = 0.50d;
  private static final double MIN_TEXT_DATE_MATCH_SHARE = 0.90d;

  private static final Set<String> BIO_DATE_HINTS = Set.of("birth", "dob", "died", "death", "grad");
  private static final Set<String> TEXT_DATE_TOKENS =
      Set.of(
          "date", "month", "yearmonth", "ym", "period", "releasedate", "created", "creationdate");

  private final OkfDualGrainExtractor dualGrainExtractor = new OkfDualGrainExtractor();

  private record TemporalSpan(
      String columnName, String min, String max, int priority, double fill) {}

  private record TemporalBuckets(
      List<TemporalSpan> nativeSpans, List<TemporalSpan> textSpans, List<TemporalSpan> yearSpans) {}

  void emitTableSignals(
      final Table table,
      final Resource tableResource,
      final Map<String, List<Object>> samplesByColumn) {
    final Model model = tableResource.getModel();
    final TableProfile profile = table.getProfile();
    final Long rowCount =
        profile == null ? null : OkfSignalSupport.wholeNonNegativeLong(profile.getRowCount());
    if (rowCount != null) {
      tableResource.addProperty(
          model.createProperty(OM_NS, "rowCount"), model.createTypedLiteral(rowCount));
    }
    if (rowCount == null || rowCount > 0) {
      emitTemporalSpan(table, rowCount, samplesByColumn, tableResource);
    }
    if (rowCount != null && OkfSignalSupport.isFullTableProfile(profile)) {
      dualGrainExtractor.emitDualGrainEntity(table, rowCount, tableResource);
    }
  }

  private void emitTemporalSpan(
      final Table table,
      final Long rowCount,
      final Map<String, List<Object>> samplesByColumn,
      final Resource tableResource) {
    final TemporalSpan span = findPrimaryTemporalSpan(table, rowCount, samplesByColumn);
    if (span != null) {
      final Model model = tableResource.getModel();
      tableResource.addProperty(
          model.createProperty(OM_NS, "temporalDateColumn"), span.columnName());
      tableResource.addProperty(model.createProperty(OM_NS, "temporalMin"), span.min());
      tableResource.addProperty(model.createProperty(OM_NS, "temporalMax"), span.max());
    }
  }

  private TemporalSpan findPrimaryTemporalSpan(
      final Table table, final Long rowCount, final Map<String, List<Object>> samplesByColumn) {
    final TemporalBuckets buckets =
        new TemporalBuckets(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    for (final Column column : listOrEmpty(table.getColumns())) {
      classifyTemporalCandidate(column, rowCount, samplesByColumn, buckets);
    }
    final TemporalSpan selected;
    if (!buckets.nativeSpans().isEmpty()) {
      selected = bestTemporalSpan(buckets.nativeSpans());
    } else if (!buckets.textSpans().isEmpty()) {
      selected = bestTemporalSpan(buckets.textSpans());
    } else {
      selected = buckets.yearSpans().isEmpty() ? null : bestTemporalSpan(buckets.yearSpans());
    }
    return selected;
  }

  private void classifyTemporalCandidate(
      final Column column,
      final Long rowCount,
      final Map<String, List<Object>> samplesByColumn,
      final TemporalBuckets buckets) {
    final String name = column.getName();
    if (!nullOrEmpty(name) && !isBiographicalDate(name)) {
      final String lower = name.toLowerCase(Locale.ROOT);
      final String display =
          column.getDataTypeDisplay() == null
              ? ""
              : column.getDataTypeDisplay().toLowerCase(Locale.ROOT);
      if (OkfSignalSupport.isDateType(column.getDataType())
          || display.contains("date")
          || display.contains("timestamp")) {
        addIfPresent(
            buckets.nativeSpans(), extractNativeDateSpan(column, rowCount, samplesByColumn));
      } else if (OkfSignalSupport.isStringType(column.getDataType())
          && isTextDateColumn(lower, name)) {
        addIfPresent(buckets.textSpans(), extractTextDateSpan(column, rowCount, samplesByColumn));
      } else if (OkfSignalSupport.isIntegerType(column.getDataType())
          && (lower.equals("year") || lower.endsWith("_year"))) {
        addIfPresent(buckets.yearSpans(), extractYearSpan(column, rowCount));
      }
    }
  }

  private TemporalSpan extractNativeDateSpan(
      final Column column, final Long rowCount, final Map<String, List<Object>> samplesByColumn) {
    final ColumnProfile profile = column.getProfile();
    String min = profile == null ? null : OkfSignalSupport.formatTemporalBound(profile.getMin());
    String max = profile == null ? null : OkfSignalSupport.formatTemporalBound(profile.getMax());
    if (min == null || max == null) {
      final List<String> formattedSamples = formattedDateSamples(column, samplesByColumn);
      if (!formattedSamples.isEmpty()) {
        min = formattedSamples.getFirst();
        max = formattedSamples.getLast();
      }
    }
    return min != null && max != null
        ? new TemporalSpan(
            column.getName(),
            min,
            max,
            nativeDatePriority(column.getName().toLowerCase(Locale.ROOT)),
            fillRate(profile, rowCount))
        : null;
  }

  private List<String> formattedDateSamples(
      final Column column, final Map<String, List<Object>> samplesByColumn) {
    final List<Object> raw =
        samplesByColumn.getOrDefault(column.getName().toLowerCase(Locale.ROOT), List.of());
    return raw.stream()
        .map(OkfSignalSupport::formatTemporalBound)
        .filter(value -> !nullOrEmpty(value))
        .sorted()
        .toList();
  }

  private TemporalSpan extractTextDateSpan(
      final Column column, final Long rowCount, final Map<String, List<Object>> samplesByColumn) {
    final ColumnProfile profile = column.getProfile();
    final String profileMin =
        profile == null ? null : OkfSignalSupport.formatTemporalBound(profile.getMin());
    final String profileMax =
        profile == null ? null : OkfSignalSupport.formatTemporalBound(profile.getMax());
    final TemporalSpan result;
    if (isTemporalPair(profileMin, profileMax)) {
      result =
          new TemporalSpan(
              column.getName(),
              profileMin,
              profileMax,
              column.getName().equalsIgnoreCase("date") ? 0 : 1,
              fillRate(profile, rowCount));
    } else {
      result = extractTextDateSpanFromSamples(column, samplesByColumn);
    }
    return result;
  }

  private TemporalSpan extractTextDateSpanFromSamples(
      final Column column, final Map<String, List<Object>> samplesByColumn) {
    final List<String> values =
        samplesByColumn.getOrDefault(column.getName().toLowerCase(Locale.ROOT), List.of()).stream()
            .map(OkfSignalSupport::cleanWhitespace)
            .filter(value -> !value.isEmpty())
            .toList();
    final List<String> isoMatches =
        values.stream()
            .filter(OkfSignalSupport::isIsoDateString)
            .map(OkfSignalSupport::formatTemporalBound)
            .sorted()
            .toList();
    final List<String> ymMatches =
        values.stream().filter(OkfSignalSupport::isYearMonthString).sorted().toList();
    final int priority = column.getName().equalsIgnoreCase("date") ? 0 : 1;
    final TemporalSpan result;
    if (!values.isEmpty()
        && (double) isoMatches.size() / values.size() >= MIN_TEXT_DATE_MATCH_SHARE) {
      result =
          new TemporalSpan(
              column.getName(), isoMatches.getFirst(), isoMatches.getLast(), priority, 1.0d);
    } else if (!values.isEmpty()
        && (double) ymMatches.size() / values.size() >= MIN_TEXT_DATE_MATCH_SHARE) {
      result =
          new TemporalSpan(
              column.getName(), ymMatches.getFirst(), ymMatches.getLast(), priority, 1.0d);
    } else {
      result = null;
    }
    return result;
  }

  private TemporalSpan extractYearSpan(final Column column, final Long rowCount) {
    final ColumnProfile profile = column.getProfile();
    final Double minVal = profile == null ? null : OkfSignalSupport.asDouble(profile.getMin());
    final Double maxVal = profile == null ? null : OkfSignalSupport.asDouble(profile.getMax());
    final TemporalSpan result;
    if (minVal != null
        && maxVal != null
        && minVal >= 1900.0d
        && maxVal <= 2100.0d
        && minVal <= maxVal) {
      result =
          new TemporalSpan(
              column.getName(),
              Long.toString(Math.round(minVal)),
              Long.toString(Math.round(maxVal)),
              column.getName().equalsIgnoreCase("year") ? 0 : 1,
              fillRate(profile, rowCount));
    } else {
      result = null;
    }
    return result;
  }

  private static TemporalSpan bestTemporalSpan(final List<TemporalSpan> spans) {
    return spans.stream()
        .min(
            Comparator.comparingInt(
                    (TemporalSpan span) -> span.fill() >= MIN_POPULATED_TEMPORAL_SHARE ? 0 : 1)
                .thenComparingInt(TemporalSpan::priority)
                .thenComparingDouble(span -> -span.fill())
                .thenComparing(TemporalSpan::columnName))
        .orElse(null);
  }

  private static boolean isTemporalPair(final String min, final String max) {
    return (OkfSignalSupport.isIsoDateString(min) && OkfSignalSupport.isIsoDateString(max))
        || (OkfSignalSupport.isYearMonthString(min) && OkfSignalSupport.isYearMonthString(max));
  }

  private static double fillRate(final ColumnProfile profile, final Long rowCount) {
    final double rate;
    if (profile != null && profile.getNullProportion() != null) {
      rate = Math.max(0.0d, 1.0d - profile.getNullProportion());
    } else if (profile != null
        && profile.getValuesCount() != null
        && rowCount != null
        && rowCount > 0) {
      rate = Math.min(1.0d, profile.getValuesCount() / rowCount);
    } else {
      rate = 1.0d;
    }
    return rate;
  }

  private static int nativeDatePriority(final String lowerName) {
    final int priority;
    if ("date".equals(lowerName)) {
      priority = 0;
    } else if (lowerName.contains("created")
        || lowerName.contains("creation")
        || lowerName.contains("trans")
        || lowerName.contains("event")
        || lowerName.contains("order")) {
      priority = 1;
    } else if (lowerName.contains("updated")
        || lowerName.contains("last")
        || lowerName.contains("closed")
        || lowerName.contains("edited")) {
      priority = 3;
    } else {
      priority = 2;
    }
    return priority;
  }

  private static boolean isBiographicalDate(final String columnName) {
    final String lower = columnName.toLowerCase(Locale.ROOT);
    return BIO_DATE_HINTS.stream().anyMatch(lower::contains);
  }

  private static boolean isTextDateColumn(final String lowerName, final String rawName) {
    return "date".equals(lowerName)
        || lowerName.endsWith("date")
        || OkfSignalSupport.tokenizeName(rawName).stream().anyMatch(TEXT_DATE_TOKENS::contains);
  }

  private static void addIfPresent(final List<TemporalSpan> list, final TemporalSpan span) {
    if (span != null) {
      list.add(span);
    }
  }
}
