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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.rdf.translator.OkfSignalSupport.OM_NS;
import static org.openmetadata.service.rdf.translator.OkfStringSignalExtractor.COMMA_SPACE_SEPARATOR;
import static org.openmetadata.service.rdf.translator.OkfStringSignalExtractor.OTHERS_BUCKETS;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.TableProfile;

/** Extracts bounded categorical, uniqueness, sample-value, and structured-text column signals. */
final class OkfColumnSignalExtractor {
  private static final int MAX_EXHAUSTIVE_CATEGORIES = 25;
  private static final int MAX_NON_EXHAUSTIVE_CATEGORIES = 20;
  private static final int COMPACT_EXHAUSTIVE_COUNT = 10;
  private static final int COMPACT_VALUE_CAP = 80;
  private static final int DEFAULT_VALUE_CAP = 40;
  private static final int COMPACT_TOTAL_CAP = 700;
  private static final int DEFAULT_TOTAL_CAP = 500;
  private static final int MAX_SAMPLE_VALUES = 3;
  private static final int MAX_SAMPLE_VALUE_CHARS = 45;
  private static final int MAX_SAMPLE_JOINED_CHARS = 120;

  private static final Pattern YEAR_PATTERN = Pattern.compile("(?:19|20)\\d{2}");
  private static final Pattern ALPHA_LABEL_PATTERN =
      Pattern.compile("[A-Za-z][A-Za-z0-9 _-]{1,24}");
  private static final Pattern BOOLEAN_MAP_PATTERN =
      Pattern.compile(
          "^\\{\\s*['\"][^'\"]+['\"]\\s*:\\s*(?:True|False|true|false)"
              + "(?:\\s*,\\s*['\"][^'\"]+['\"]\\s*:\\s*(?:True|False|true|false))+\\s*\\}$");
  private static final Pattern MAP_KEY_PATTERN =
      Pattern.compile("['\"]([A-Za-z0-9_ -]+)['\"]\\s*:");

  private final OkfStringSignalExtractor stringExtractor = new OkfStringSignalExtractor();

  private record TopValuesOutcome(List<String> values, boolean exhaustive) {}

  void emitColumnSignals(
      final Table table,
      final Column column,
      final Resource columnResource,
      final List<Object> samples,
      final Set<String> fkColumns) {
    final TableProfile tableProfile = table.getProfile();
    final ColumnProfile columnProfile = column.getProfile();
    final boolean fullTableProfile = OkfSignalSupport.isFullTableProfile(tableProfile);
    final TopValuesOutcome topValues =
        emitTopValues(columnProfile, fullTableProfile, columnResource);
    if (topValues != null && topValues.exhaustive()) {
      emitMixedNumericTextOrder(column, topValues.values(), columnResource);
      emitStructuredMapColumn(column, topValues.values(), columnResource);
    }
    emitVerifiedUniqueness(column, tableProfile, columnProfile, fkColumns, columnResource);
    emitSampleValues(samples, columnResource);
    if (OkfSignalSupport.isStringType(column.getDataType())) {
      stringExtractor.emitStringSignals(column, fullTableProfile, samples, columnResource);
    }
  }

  private TopValuesOutcome emitTopValues(
      final ColumnProfile profile, final boolean fullTableProfile, final Resource subject) {
    TopValuesOutcome outcome = null;
    final CardinalityDistribution card =
        profile == null ? null : profile.getCardinalityDistribution();
    if (card != null
        && !Boolean.TRUE.equals(card.getAllValuesUnique())
        && !nullOrEmpty(card.getCategories())) {
      outcome = emitCategoriesFromDistribution(profile, card, fullTableProfile, subject);
    }
    return outcome;
  }

  private TopValuesOutcome emitCategoriesFromDistribution(
      final ColumnProfile profile,
      final CardinalityDistribution card,
      final boolean fullTableProfile,
      final Resource subject) {
    final List<String> rawCategories = card.getCategories();
    final boolean hasOthers = rawCategories.stream().anyMatch(OTHERS_BUCKETS::contains);
    final List<String> realCategories =
        rawCategories.stream()
            .filter(cat -> !nullOrEmpty(cat) && !OTHERS_BUCKETS.contains(cat))
            .map(String::trim)
            .filter(cat -> !cat.isEmpty())
            .toList();
    TopValuesOutcome outcome = null;
    if (!realCategories.isEmpty()) {
      final Long distinctCount = OkfSignalSupport.wholeNonNegativeLong(profile.getDistinctCount());
      final boolean exhaustive =
          fullTableProfile
              && !hasOthers
              && distinctCount != null
              && distinctCount > 0L
              && distinctCount <= MAX_EXHAUSTIVE_CATEGORIES
              && realCategories.size() >= distinctCount;
      final int valueLimit = exhaustive ? MAX_EXHAUSTIVE_CATEGORIES : MAX_NON_EXHAUSTIVE_CATEGORIES;
      final List<String> selected =
          realCategories.subList(0, Math.min(valueLimit, realCategories.size()));
      final Model model = subject.getModel();
      subject.addProperty(
          model.createProperty(OM_NS, "profileTopValues"), formatTopValues(selected, exhaustive));
      subject.addLiteral(model.createProperty(OM_NS, "isExhaustiveValues"), exhaustive);
      outcome = new TopValuesOutcome(selected, exhaustive);
    }
    return outcome;
  }

  private static String formatTopValues(final List<String> values, final boolean exhaustive) {
    final boolean compact = exhaustive && values.size() <= COMPACT_EXHAUSTIVE_COUNT;
    final int perValueCap = compact ? COMPACT_VALUE_CAP : DEFAULT_VALUE_CAP;
    final int totalCap = compact ? COMPACT_TOTAL_CAP : DEFAULT_TOTAL_CAP;
    final String joined =
        values.stream()
            .map(value -> "'" + OkfSignalSupport.truncate(value, perValueCap) + "'")
            .collect(Collectors.joining(COMMA_SPACE_SEPARATOR));
    return OkfSignalSupport.truncate(joined, totalCap);
  }

  private void emitMixedNumericTextOrder(
      final Column column, final List<String> values, final Resource subject) {
    if (values.size() >= 3 && values.size() <= 20) {
      final List<String> years =
          values.stream().filter(val -> YEAR_PATTERN.matcher(val).matches()).sorted().toList();
      final List<String> alphas =
          values.stream()
              .filter(val -> ALPHA_LABEL_PATTERN.matcher(val).matches())
              .sorted()
              .toList();
      if (years.size() >= 2 && !alphas.isEmpty() && (double) years.size() / values.size() >= 0.6d) {
        final String message =
            String.format(
                Locale.ROOT,
                "Mixes numeric year strings (%s) with alphabetic text value(s) (%s) — "
                    + "lexicographical MAX()/ORDER BY DESC puts '%s' above '%s'; "
                    + "when ordering/finding newest/latest/highest numerically, compare via "
                    + "CASE WHEN %s ~ '^[0-9]+$' THEN CAST(%s AS INTEGER) ELSE 0 END.",
                String.join(COMMA_SPACE_SEPARATOR, years),
                String.join(COMMA_SPACE_SEPARATOR, alphas),
                alphas.getLast(),
                years.getLast(),
                column.getName(),
                column.getName());
        subject.addProperty(
            subject.getModel().createProperty(OM_NS, "mixedNumericTextOrder"), message);
      }
    }
  }

  private void emitStructuredMapColumn(
      final Column column, final List<String> values, final Resource subject) {
    if (values.size() >= 2
        && values.size() <= 15
        && values.stream().allMatch(val -> BOOLEAN_MAP_PATTERN.matcher(val).matches())) {
      final Set<String> keys = extractMapKeys(values);
      if (!keys.isEmpty()) {
        final String firstKey = keys.iterator().next();
        final String descHint = formatDescriptionHint(column.getDescription());
        final String message =
            String.format(
                Locale.ROOT,
                "Structured boolean map text column%s with keys [%s] (example: %s) — "
                    + "filter a true key with substring match e.g. "
                    + "POSITION('''%s'': True' IN %s) > 0 (or %s LIKE '%%''%s'': True%%').",
                descHint,
                String.join(COMMA_SPACE_SEPARATOR, keys),
                values.getFirst(),
                firstKey,
                column.getName(),
                column.getName(),
                firstKey);
        subject.addProperty(
            subject.getModel().createProperty(OM_NS, "structuredMapColumn"), message);
      }
    }
  }

  private static Set<String> extractMapKeys(final List<String> values) {
    final Set<String> keys = new TreeSet<>();
    for (final String value : values) {
      final Matcher matcher = MAP_KEY_PATTERN.matcher(value);
      while (matcher.find()) {
        keys.add(matcher.group(1));
      }
    }
    return keys;
  }

  private static String formatDescriptionHint(final String description) {
    final String cleaned = OkfSignalSupport.cleanWhitespace(description);
    return cleaned.isEmpty() ? "" : " (" + OkfSignalSupport.truncate(cleaned, 140) + ")";
  }

  /**
   * Emits {@code om:isUnique true} only when an unsampled full-table profile proves zero nulls and
   * {@code distinctCount == rowCount}
   * (ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph).
   */
  private void emitVerifiedUniqueness(
      final Column column,
      final TableProfile tableProfile,
      final ColumnProfile columnProfile,
      final Set<String> fkColumns,
      final Resource subject) {
    if (OkfSignalSupport.isFullTableProfile(tableProfile)
        && columnProfile != null
        && isKeyCandidate(column, fkColumns)) {
      final Long rowCount = OkfSignalSupport.wholeNonNegativeLong(tableProfile.getRowCount());
      final Long distinctCount =
          OkfSignalSupport.wholeNonNegativeLong(columnProfile.getDistinctCount());
      final Long nullCount = OkfSignalSupport.wholeNonNegativeLong(columnProfile.getNullCount());
      final Long valuesCount =
          OkfSignalSupport.wholeNonNegativeLong(columnProfile.getValuesCount());
      final boolean nonNullFull =
          (nullCount != null && nullCount == 0L)
              || (valuesCount != null && rowCount != null && valuesCount.equals(rowCount));
      final boolean allDistinct =
          rowCount != null
              && rowCount > 0L
              && nonNullFull
              && (rowCount.equals(distinctCount)
                  || (columnProfile.getCardinalityDistribution() != null
                      && Boolean.TRUE.equals(
                          columnProfile.getCardinalityDistribution().getAllValuesUnique())));
      if (allDistinct) {
        subject.addLiteral(subject.getModel().createProperty(OM_NS, "isUnique"), true);
      }
    }
  }

  private static boolean isKeyCandidate(final Column column, final Set<String> fkColumns) {
    final ColumnConstraint constraint = column.getConstraint();
    final String lowerName =
        column.getName() == null ? "" : column.getName().toLowerCase(Locale.ROOT);
    return constraint == ColumnConstraint.PRIMARY_KEY
        || constraint == ColumnConstraint.UNIQUE
        || constraint == ColumnConstraint.NOT_NULL_UNIQUE
        || fkColumns.contains(lowerName);
  }

  private void emitSampleValues(final List<Object> samples, final Resource subject) {
    if (!nullOrEmpty(samples)) {
      final List<String> unique = new ArrayList<>();
      for (final Object raw : samples) {
        final String cleaned = OkfSignalSupport.cleanWhitespace(raw);
        if (!cleaned.isEmpty()) {
          final String clipped = OkfSignalSupport.truncate(cleaned, MAX_SAMPLE_VALUE_CHARS);
          if (!unique.contains(clipped)) {
            unique.add(clipped);
            if (unique.size() >= MAX_SAMPLE_VALUES) {
              break;
            }
          }
        }
      }
      if (!unique.isEmpty()) {
        final String joined =
            OkfSignalSupport.truncate(String.join(" | ", unique), MAX_SAMPLE_JOINED_CHARS);
        subject.addProperty(
            subject.getModel().createProperty(OM_NS, "profileSampleValues"), joined);
      }
    }
  }
}
