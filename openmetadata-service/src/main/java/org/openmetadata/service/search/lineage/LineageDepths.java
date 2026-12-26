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
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * The nodes one lineage walk reached from its root, each at the shallowest depth the walk reached
 * it. A node reached again deeper, through a second path, keeps its first depth, so every count
 * and page read from these depths holds each node once
 * (ADR:2026-12-22-impact-analysis-counts-each-asset-once-from-one-cached-walk).
 *
 * <p>Nodes are named by FQN, and two entities of different types can share one (a chart and a
 * dashboard of one name). Each node keeps the id of the entity the walk reached under its FQN, so
 * a page lists that entity and a node filter judges it, not another entity of the same name.
 */
public final class LineageDepths {

  /** Where the walk first reached a node, and which entity, of which type, it reached there. */
  record Reached(int depth, String id, String type) {}

  private final Map<String, Reached> reachedByFqn;
  private final String outOfStep;

  LineageDepths(Map<String, Reached> reachedByFqn, String outOfStep) {
    this.reachedByFqn = Collections.unmodifiableMap(new LinkedHashMap<>(reachedByFqn));
    this.outOfStep = outOfStep;
  }

  public int size() {
    return reachedByFqn.size();
  }

  /** The depth of {@code fqn}, or 0 when the walk did not reach it. */
  public int depthOf(String fqn) {
    Reached reached = reachedByFqn.get(fqn);
    return reached == null ? 0 : reached.depth();
  }

  /** The id of the entity the walk reached under {@code fqn}, or null when it read none. */
  public String idOf(String fqn) {
    Reached reached = reachedByFqn.get(fqn);
    return reached == null ? null : reached.id();
  }

  /** The type of the entity the walk reached under {@code fqn}, or null when it read none. */
  public String typeOf(String fqn) {
    Reached reached = reachedByFqn.get(fqn);
    return reached == null ? null : reached.type();
  }

  /**
   * A parent the walk left out because the search index has no document for it while its entity
   * exists, so a page cut from this walk would be silently short.
   */
  public Optional<String> outOfStep() {
    return Optional.ofNullable(outOfStep);
  }

  /** The nodes reached within {@code maxDepth} that {@code counted} holds (all when it is null). */
  public List<String> within(int maxDepth, Set<String> counted) {
    List<String> fqns = new ArrayList<>();
    reachedByFqn.forEach(
        (fqn, reached) -> {
          if (reached.depth() <= maxDepth && LineageVisibility.counts(counted, fqn)) {
            fqns.add(fqn);
          }
        });
    return fqns;
  }

  /** How many of {@code fqns} sit at each depth; a depth holding none of them is left out. */
  public Map<Integer, Integer> countByDepth(Collection<String> fqns) {
    Map<Integer, Integer> counts = new TreeMap<>();
    for (String fqn : fqns) {
      Reached reached = reachedByFqn.get(fqn);
      if (reached != null) {
        counts.merge(reached.depth(), 1, Integer::sum);
      }
    }
    return counts;
  }
}
