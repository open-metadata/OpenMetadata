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

import java.util.Comparator;
import org.openmetadata.schema.type.TableProfile;

/**
 * What a stored table profile states about the table: its row count when that is an exact
 * non-negative whole number, when it was taken, and whether its column metrics were computed on a
 * sample. Sampling is read from the profile's own sample fields, never from the table's current
 * profiler settings, which may have changed since.
 */
record TableProfileFacts(Long rowCount, long profiledAt, boolean sampled) {
  private static final double FULL_PERCENTAGE = 100d;
  private static final Comparator<TableProfileFacts> RECENCY =
      Comparator.comparingLong(TableProfileFacts::profiledAt)
          .thenComparing(
              TableProfileFacts::rowCount, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(TableProfileFacts::sampled);

  /**
   * The later of two profiles of one table. Equal timestamps, which differing operations can
   * produce, are broken by the larger row count (absent is smallest), then by sampled over whole,
   * so the outcome never depends on the order rows are read in.
   */
  static TableProfileFacts latest(final TableProfileFacts first, final TableProfileFacts second) {
    return RECENCY.compare(second, first) > 0 ? second : first;
  }

  /** Null when the profile carries no timestamp, since such a profile cannot be placed in time. */
  static TableProfileFacts from(final TableProfile profile) {
    if (profile == null || profile.getTimestamp() == null) {
      return null;
    }
    final Long rowCount = exactRowCount(profile.getRowCount());
    return new TableProfileFacts(rowCount, profile.getTimestamp(), sampled(profile));
  }

  private static Long exactRowCount(final Number rowCount) {
    if (rowCount == null) {
      return null;
    }
    final double value = rowCount.doubleValue();
    final boolean wholeAndNonNegative = value >= 0 && value == Math.rint(value);
    return wholeAndNonNegative && value < Long.MAX_VALUE ? (long) value : null;
  }

  private static boolean sampled(final TableProfile profile) {
    final Number sample = profile.getProfileSample();
    if (sample == null) {
      return false;
    }
    if (profile.getProfileSampleType() == TableProfile.ProfileSampleType.ROWS) {
      final Number rowCount = profile.getRowCount();
      return rowCount == null || sample.doubleValue() < rowCount.doubleValue();
    }
    return sample.doubleValue() < FULL_PERCENTAGE;
  }
}
