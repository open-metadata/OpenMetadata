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
package org.openmetadata.it.factories;

/**
 * Sizes of the lineage {@link LineageFanoutLoader} seeds: one view feeding a wide, three-level
 * downstream, the shape of a customer asset whose lineage graph broke at scale (1,477 direct consumers, about 6,600
 * to depth 3, 23 Looker views that share one display name).
 *
 * <p>Every size is a {@code -Djpw.lineageSearch.*} system property. {@code jpw.lineageSearch.scale}
 * multiplies the bulk counts for the nightly's fast tier; the Looker copies stay at their real
 * count because the search-result cap is only visible above 20 of them.
 */
public record LineageFanoutSpec(
    int depth1Tables,
    int lookerCopies,
    int otherDataModels,
    int depth2Tables,
    int depth3Tables,
    int wideRootChildren,
    int fanInParents,
    int softDeleted,
    int pipelineCarried,
    int parallelWorkers,
    long seed) {

  public static final String PROPERTY_PREFIX = "jpw.lineageSearch.";

  /** The walk stops at this many nodes per level; the wide root is sized to cross it. */
  public static final int WALK_CAP_PER_LEVEL = 10_000;

  public LineageFanoutSpec {
    require(depth1Tables >= 4, "depth1Tables", depth1Tables);
    require(lookerCopies >= 1, "lookerCopies", lookerCopies);
    require(otherDataModels >= 0, "otherDataModels", otherDataModels);
    require(depth2Tables >= 1, "depth2Tables", depth2Tables);
    require(depth3Tables >= 1, "depth3Tables", depth3Tables);
    require(wideRootChildren >= 1, "wideRootChildren", wideRootChildren);
    require(fanInParents >= 1 && fanInParents <= depth2Tables, "fanInParents", fanInParents);
    require(softDeleted >= 0 && softDeleted < depth1Tables, "softDeleted", softDeleted);
    require(
        pipelineCarried >= 0 && pipelineCarried <= depth1Tables,
        "pipelineCarried",
        pipelineCarried);
    require(parallelWorkers >= 1, "parallelWorkers", parallelWorkers);
  }

  public static LineageFanoutSpec wideViewShape() {
    return new LineageFanoutSpec(1_443, 23, 8, 2_900, 2_100, 12_000, 2_000, 15, 100, 16, 40_931L);
  }

  public static LineageFanoutSpec fromSystemProperties() {
    final LineageFanoutSpec base = wideViewShape();
    final double scale = Double.parseDouble(System.getProperty(PROPERTY_PREFIX + "scale", "1"));
    return new LineageFanoutSpec(
        sized("depth1Tables", base.depth1Tables(), scale, 4),
        Integer.getInteger(PROPERTY_PREFIX + "lookerCopies", base.lookerCopies()),
        Integer.getInteger(PROPERTY_PREFIX + "otherDataModels", base.otherDataModels()),
        sized("depth2Tables", base.depth2Tables(), scale, 2),
        sized("depth3Tables", base.depth3Tables(), scale, 1),
        sized("wideRootChildren", base.wideRootChildren(), scale, 1),
        sized("fanInParents", base.fanInParents(), scale, 1),
        sized("softDeleted", base.softDeleted(), scale, 1),
        sized("pipelineCarried", base.pipelineCarried(), scale, 1),
        Integer.getInteger(PROPERTY_PREFIX + "workers", base.parallelWorkers()),
        Long.getLong(PROPERTY_PREFIX + "seed", base.seed()));
  }

  /**
   * Nodes one level below the root before soft deletes: tables, same-name tables, edge-case tables
   * and data models: 1,482 by default, 1,467 live after the soft deletes (the asset this mirrors has
   * 1,477).
   */
  public int depth1Total() {
    return depth1Tables
        + LineageFanoutPlan.SAME_NAME_SCHEMAS.size()
        + LineageFanoutPlan.EDGE_CASES.size()
        + lookerCopies
        + otherDataModels;
  }

  /** Whether the wide root crosses the per-level walk cap, so the cap checks mean something. */
  public boolean wideRootCrossesWalkCap() {
    return wideRootChildren > WALK_CAP_PER_LEVEL;
  }

  private static int sized(final String name, final int base, final double scale, final int min) {
    final Integer explicit = Integer.getInteger(PROPERTY_PREFIX + name);
    return explicit != null ? explicit : Math.max(min, (int) Math.round(base * scale));
  }

  private static void require(final boolean valid, final String name, final int value) {
    if (!valid) {
      throw new IllegalArgumentException(PROPERTY_PREFIX + name + " is out of range: " + value);
    }
  }
}
