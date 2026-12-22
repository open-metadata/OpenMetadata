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

package org.openmetadata.service.search.lineage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The nodes one lineage walk reached from its root, each at the shallowest depth the walk reached
 * it. A node reached again deeper, through a second path, keeps its first depth, so every count
 * and page read from these depths holds each node once
 * (ADR:2026-12-22-impact-analysis-counts-each-asset-once-from-one-cached-walk).
 */
public final class LineageDepths {

  private final Map<String, Integer> depthByFqn;

  LineageDepths(Map<String, Integer> depthByFqn) {
    this.depthByFqn = Collections.unmodifiableMap(new LinkedHashMap<>(depthByFqn));
  }

  public int size() {
    return depthByFqn.size();
  }

  /** The depth of {@code fqn}, or 0 when the walk did not reach it. */
  public int depthOf(String fqn) {
    return depthByFqn.getOrDefault(fqn, 0);
  }

  /** The nodes reached within {@code maxDepth} that {@code counted} holds (all when it is null). */
  public List<String> within(int maxDepth, Set<String> counted) {
    List<String> fqns = new ArrayList<>();
    depthByFqn.forEach(
        (fqn, depth) -> {
          if (depth <= maxDepth && LineageVisibility.counts(counted, fqn)) {
            fqns.add(fqn);
          }
        });
    return fqns;
  }

  /** How many of {@code fqns} sit at each depth; a depth holding none of them is left out. */
  public Map<Integer, Integer> countByDepth(Collection<String> fqns) {
    Map<Integer, Integer> counts = new LinkedHashMap<>();
    for (String fqn : fqns) {
      Integer depth = depthByFqn.get(fqn);
      if (depth != null) {
        counts.merge(depth, 1, Integer::sum);
      }
    }
    return sortedByDepth(counts);
  }

  private static Map<Integer, Integer> sortedByDepth(Map<Integer, Integer> counts) {
    Map<Integer, Integer> sorted = new LinkedHashMap<>();
    counts.keySet().stream().sorted().forEach(depth -> sorted.put(depth, counts.get(depth)));
    return sorted;
  }
}
