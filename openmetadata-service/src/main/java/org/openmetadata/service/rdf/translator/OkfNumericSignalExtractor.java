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

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.Histogram;

/** Extracts bounded numeric OKF signals: zero-divisor risk and non-positive measure anomalies. */
final class OkfNumericSignalExtractor {
  private static final long MIN_MEASURE_ROWS = 50L;
  private static final double MIN_NON_POSITIVE_RATE = 0.01d;
  private static final double MAX_GENERAL_NON_POSITIVE_RATE = 0.10d;
  private static final double MIN_GENERAL_POSITIVE_RATE = 0.90d;
  private static final double MAX_PHYSICAL_NON_POSITIVE_RATE = 0.60d;
  private static final double MIN_PHYSICAL_POSITIVE_RATE = 0.40d;

  private static final Pattern COORD_SUFFIX = Pattern.compile("_[xy]\\d+$");
  private static final Pattern BUCKET_RANGE_PATTERN =
      Pattern.compile("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s+to\\s+([+-]?\\d+(?:\\.\\d+)?)\\s*$");
  private static final Pattern BUCKET_AND_UP_PATTERN =
      Pattern.compile("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s+and\\s+up\\s*$");

  private static final Set<String> SIGNED_OR_NON_MEASURE_TOKENS =
      Set.of(
          "id",
          "uuid",
          "guid",
          "key",
          "code",
          "year",
          "month",
          "day",
          "date",
          "time",
          "lat",
          "lon",
          "lng",
          "latitude",
          "longitude",
          "coord",
          "alt",
          "altitude",
          "elevation",
          "score",
          "diff",
          "delta",
          "change",
          "margin",
          "balance",
          "remaining",
          "profit",
          "net",
          "gain",
          "loss",
          "temp",
          "temperature",
          "rank",
          "pos",
          "position",
          "grid",
          "order",
          "index",
          "idx",
          "flag",
          "number",
          "num",
          "zip",
          "postal",
          "round",
          "lap",
          "stop",
          "stage",
          "season",
          "age",
          "grade",
          "account",
          "bounty",
          "bountyamount",
          "points",
          "goal",
          "goals",
          "votes",
          "upvotes",
          "downvotes",
          "views",
          "reputation",
          "percent",
          "pct",
          "rate",
          "ratio",
          "proportion",
          "share",
          "mana",
          "cmc",
          "power",
          "toughness",
          "loyalty");

  private static final Set<String> POSITIVE_MEASURE_TOKENS =
      Set.of(
          "consumption",
          "amount",
          "price",
          "cost",
          "revenue",
          "sales",
          "spend",
          "spending",
          "volume",
          "quantity",
          "qty",
          "fee",
          "fees",
          "payment",
          "salary",
          "wage",
          "budget",
          "spent",
          "duration",
          "milliseconds",
          "seconds",
          "distance",
          "area",
          "weight",
          "height",
          "total_cost",
          "unit_price",
          "subtotal",
          "charge",
          "charges");

  private static final Set<String> PHYSICAL_POSITIVE_MEASURE_TOKENS =
      Set.of(
          "height",
          "weight",
          "bmi",
          "length",
          "width",
          "depth",
          "diameter",
          "radius",
          "mass",
          "area",
          "volume",
          "distance");

  private record SignCounts(long total, long positive, long zero, long negative) {}

  void emitNumericSignals(
      final Column column,
      final Resource columnResource,
      final List<Object> samples,
      final Set<String> fkColumns) {
    if (OkfSignalSupport.isNumericType(column.getDataType())) {
      emitZeroRisk(column.getProfile(), samples, columnResource);
      emitNonPositiveAnomaly(column, fkColumns, columnResource);
    }
  }

  private void emitZeroRisk(
      final ColumnProfile profile, final List<Object> samples, final Resource subject) {
    final Double min = profile == null ? null : OkfSignalSupport.asDouble(profile.getMin());
    final Double max = profile == null ? null : OkfSignalSupport.asDouble(profile.getMax());
    final boolean boundsIncludeZero = min != null && max != null && min <= 0.0d && max >= 0.0d;
    final boolean sampleHasZero =
        !boundsIncludeZero
            && listOrEmpty(samples).stream()
                .map(OkfSignalSupport::asDouble)
                .anyMatch(val -> val != null && val == 0.0d);
    if (boundsIncludeZero || sampleHasZero) {
      subject.addLiteral(subject.getModel().createProperty(OM_NS, "profileZeroRisk"), true);
    }
  }

  /**
   * Flags mostly-positive measures with negative/zero anomalies at >= 1.0% prevalence
   * (ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph).
   */
  private void emitNonPositiveAnomaly(
      final Column column, final Set<String> fkColumns, final Resource subject) {
    final ColumnProfile profile = column.getProfile();
    if (isPositiveMeasureCandidate(column, fkColumns) && hasMinimumMeasureSpread(profile)) {
      final SignCounts counts = extractSignCounts(profile);
      if (counts != null) {
        final String message = buildNonPositiveMessage(column.getName(), counts);
        if (message != null) {
          subject.addProperty(
              subject.getModel().createProperty(OM_NS, "nonPositiveAnomaly"), message);
        }
      }
    }
  }

  private static boolean isPositiveMeasureCandidate(
      final Column column, final Set<String> fkColumns) {
    final String name = column.getName();
    boolean candidate = false;
    if (!nullOrEmpty(name)) {
      final String lower = name.toLowerCase(Locale.ROOT);
      final Set<String> tokens = OkfSignalSupport.tokenizeName(name);
      candidate =
          column.getConstraint() != ColumnConstraint.PRIMARY_KEY
              && !fkColumns.contains(lower)
              && !lower.endsWith("_id")
              && !lower.endsWith("id")
              && !lower.startsWith("is_")
              && !lower.startsWith("has_")
              && !lower.startsWith("has")
              && !COORD_SUFFIX.matcher(lower).find()
              && tokens.stream().noneMatch(SIGNED_OR_NON_MEASURE_TOKENS::contains);
    }
    return candidate;
  }

  private static boolean hasMinimumMeasureSpread(final ColumnProfile profile) {
    final Long distinct =
        profile == null ? null : OkfSignalSupport.wholeNonNegativeLong(profile.getDistinctCount());
    final Double min = profile == null ? null : OkfSignalSupport.asDouble(profile.getMin());
    final Double max = profile == null ? null : OkfSignalSupport.asDouble(profile.getMax());
    return distinct != null
        && distinct > 2L
        && min != null
        && max != null
        && min <= 0.0d
        && max > 0.0d;
  }

  private static SignCounts extractSignCounts(final ColumnProfile profile) {
    SignCounts counts = signCountsFromCardinality(profile.getCardinalityDistribution());
    if (counts == null) {
      counts = signCountsFromHistogram(profile.getHistogram());
    }
    return counts != null && counts.total() >= MIN_MEASURE_ROWS ? counts : null;
  }

  private static SignCounts signCountsFromCardinality(final CardinalityDistribution card) {
    SignCounts result = null;
    if (card != null
        && !nullOrEmpty(card.getCategories())
        && !nullOrEmpty(card.getCounts())
        && card.getCategories().size() == card.getCounts().size()) {
      long positive = 0L;
      long zero = 0L;
      long negative = 0L;
      boolean allNumeric = true;
      for (int index = 0; index < card.getCategories().size(); index++) {
        final Double parsed = OkfSignalSupport.asDouble(card.getCategories().get(index));
        final Integer count = card.getCounts().get(index);
        if (parsed == null || count == null || count < 0) {
          allNumeric = false;
          break;
        }
        if (parsed > 0.0d) {
          positive += count;
        } else if (parsed < 0.0d) {
          negative += count;
        } else {
          zero += count;
        }
      }
      if (allNumeric) {
        result = new SignCounts(positive + zero + negative, positive, zero, negative);
      }
    }
    return result;
  }

  private static SignCounts signCountsFromHistogram(final Histogram histogram) {
    SignCounts result = null;
    if (histogram != null
        && !nullOrEmpty(histogram.getBoundaries())
        && !nullOrEmpty(histogram.getFrequencies())) {
      final List<Object> boundaries = histogram.getBoundaries();
      final List<Object> frequencies = histogram.getFrequencies();
      if (boundaries.size() == frequencies.size()) {
        result = signCountsFromLabeledBuckets(boundaries, frequencies);
      } else if (boundaries.size() == frequencies.size() + 1) {
        result = signCountsFromEdgeBoundaries(boundaries, frequencies);
      }
    }
    return result;
  }

  private static SignCounts signCountsFromLabeledBuckets(
      final List<Object> boundaries, final List<Object> frequencies) {
    long total = 0L;
    long positive = 0L;
    long zero = 0L;
    long negative = 0L;
    for (int index = 0; index < frequencies.size(); index++) {
      final Long freq = OkfSignalSupport.wholeNonNegativeLong(asNumber(frequencies.get(index)));
      final String label = OkfSignalSupport.cleanWhitespace(boundaries.get(index));
      if (freq != null && freq > 0L) {
        total += freq;
        final Matcher range = BUCKET_RANGE_PATTERN.matcher(label);
        final Matcher andUp = BUCKET_AND_UP_PATTERN.matcher(label);
        if (range.matches()) {
          final double low = Double.parseDouble(range.group(1));
          final double high = Double.parseDouble(range.group(2));
          if (low == 0.0d && high == 0.0d) {
            zero += freq;
          } else if (high <= 0.0d) {
            negative += freq;
          } else if (low > 0.0d) {
            positive += freq;
          }
        } else if (andUp.matches() && Double.parseDouble(andUp.group(1)) > 0.0d) {
          positive += freq;
        }
      }
    }
    return total > 0L ? new SignCounts(total, positive, zero, negative) : null;
  }

  private static SignCounts signCountsFromEdgeBoundaries(
      final List<Object> boundaries, final List<Object> frequencies) {
    long total = 0L;
    long positive = 0L;
    long zero = 0L;
    long negative = 0L;
    for (int index = 0; index < frequencies.size(); index++) {
      final Long freq = OkfSignalSupport.wholeNonNegativeLong(asNumber(frequencies.get(index)));
      final Double low = OkfSignalSupport.asDouble(boundaries.get(index));
      final Double high = OkfSignalSupport.asDouble(boundaries.get(index + 1));
      if (freq != null && freq > 0L && low != null && high != null) {
        total += freq;
        if (low == 0.0d && high == 0.0d) {
          zero += freq;
        } else if (high <= 0.0d) {
          negative += freq;
        } else if (low > 0.0d) {
          positive += freq;
        }
      }
    }
    return total > 0L ? new SignCounts(total, positive, zero, negative) : null;
  }

  private static Number asNumber(final Object value) {
    return OkfSignalSupport.asDouble(value);
  }

  private static String buildNonPositiveMessage(final String columnName, final SignCounts counts) {
    final long nonPositive = counts.zero() + counts.negative();
    final double posRate = (double) counts.positive() / counts.total();
    final double nonPosRate = (double) nonPositive / counts.total();
    final Set<String> tokens = OkfSignalSupport.tokenizeName(columnName);
    final boolean isPhysical = tokens.stream().anyMatch(PHYSICAL_POSITIVE_MEASURE_TOKENS::contains);
    final boolean isPositiveMeasure = tokens.stream().anyMatch(POSITIVE_MEASURE_TOKENS::contains);
    final boolean qualifies =
        isPhysical
            ? posRate >= MIN_PHYSICAL_POSITIVE_RATE
                && nonPosRate >= MIN_NON_POSITIVE_RATE
                && nonPosRate <= MAX_PHYSICAL_NON_POSITIVE_RATE
            : posRate >= MIN_GENERAL_POSITIVE_RATE
                && nonPosRate >= MIN_NON_POSITIVE_RATE
                && nonPosRate <= MAX_GENERAL_NON_POSITIVE_RATE
                && (counts.negative() > 0L || isPositiveMeasure);
    final String message;
    if (qualifies) {
      final String desc = formatSignDescription(counts.negative(), counts.zero());
      message =
          isPhysical
              ? String.format(
                  Locale.ROOT,
                  "contains %s sentinel values out of %d non-null rows (0/negative means "
                      + "unmeasured/not recorded alongside NULL); filter > 0 for measured "
                      + "averages/mins, and check (%s IS NULL OR %s <= 0) for unrecorded/missing",
                  desc,
                  counts.total(),
                  columnName,
                  columnName)
              : String.format(
                  Locale.ROOT,
                  "contains %s values out of %d rows; filter > 0 for active/positive activity queries",
                  desc,
                  counts.total());
    } else {
      message = null;
    }
    return message;
  }

  private static String formatSignDescription(final long negative, final long zero) {
    final String result;
    if (negative > 0L && zero > 0L) {
      result = negative + " negative and " + zero + " zero";
    } else if (negative > 0L) {
      result = negative + " negative";
    } else {
      result = zero + " zero";
    }
    return result;
  }
}
