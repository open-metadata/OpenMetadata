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

package org.openmetadata.service.migration.utils.v220.lineage;

import java.util.Map;

/**
 * The number each lineage source is stored as. The numbers are the stored format and never change
 * (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row).
 */
final class SourceCodes {
  static final String MANUAL_SOURCE = "Manual";

  /** An edge the row calls Manual although no person drew it, or one with no source at all. */
  static final int UNATTRIBUTED = 0;

  static final int MANUAL = 1;

  private static final String ROLLUP_SOURCE = "ChildAssets";

  private static final Map<String, Integer> CODES =
      Map.ofEntries(
          Map.entry("ViewLineage", 2),
          Map.entry("QueryLineage", 3),
          Map.entry("PipelineLineage", 4),
          Map.entry("DashboardLineage", 5),
          Map.entry("DbtLineage", 6),
          Map.entry("SparkLineage", 7),
          Map.entry("OpenLineage", 8),
          Map.entry("ExternalTableLineage", 9),
          Map.entry("CrossDatabaseLineage", 10),
          Map.entry("DashboardChartLineage", 11),
          Map.entry("AILineage", 12));

  private SourceCodes() {}

  /** A rollup counts other edges between two services, domains or data products; it is no edge. */
  static boolean isRollup(final String source) {
    return ROLLUP_SOURCE.equals(source);
  }

  static int of(final String source, final boolean drawnByAPerson) {
    final int manual = drawnByAPerson ? MANUAL : UNATTRIBUTED;
    return CODES.getOrDefault(source, manual);
  }

  static int shownAs(final int code) {
    return code == UNATTRIBUTED ? MANUAL : code;
  }
}
