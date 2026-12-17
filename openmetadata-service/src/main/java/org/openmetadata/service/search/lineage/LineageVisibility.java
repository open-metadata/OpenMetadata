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

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.SearchLineageResult;

/**
 * The lineage nodes one caller may see, by direction, which entity-count pages and lineage counts
 * are cut to. A direction is decided by walking it from the root: the nodes the root reaches there
 * through nodes the caller can view. A direction where the walk met no node the caller may not see,
 * and was not cut by its limits, is counted as it is, so a caller who sees everything gets the pages
 * and counts an admin gets.
 */
public final class LineageVisibility {
  /** For a caller who sees every node: pages and counts are taken as they are. */
  public static final LineageVisibility EVERYTHING =
      new LineageVisibility(new EnumMap<>(LineageDirection.class), Set.of(), null);

  /** A depth-based graph page and the visibility used to count its neighbours. */
  public record Graph(SearchLineageResult result, LineageVisibility visibility) {}

  private final Map<LineageDirection, Set<String>> reachable;
  private final Set<LineageDirection> partial;
  private final Set<String> graphNodes;

  private LineageVisibility(
      Map<LineageDirection, Set<String>> reachable,
      Collection<LineageDirection> partial,
      Set<String> graphNodes) {
    this.reachable = reachable;
    this.partial = partial.isEmpty() ? Set.of() : EnumSet.copyOf(partial);
    this.graphNodes = graphNodes;
  }

  /**
   * This visibility with {@code direction} walked: {@code reachableNodes} are the nodes there the
   * caller may see, and {@code hidesNodes} says whether the walk met any other.
   */
  public LineageVisibility with(
      LineageDirection direction, Set<String> reachableNodes, boolean hidesNodes) {
    Map<LineageDirection, Set<String>> nodes = new EnumMap<>(LineageDirection.class);
    nodes.putAll(reachable);
    nodes.put(direction, Set.copyOf(reachableNodes));
    Set<LineageDirection> hiding = EnumSet.noneOf(LineageDirection.class);
    hiding.addAll(partial);
    if (hidesNodes) {
      hiding.add(direction);
    }
    return new LineageVisibility(nodes, hiding, graphNodes);
  }

  static LineageVisibility forGraph(Set<String> reachableNodes) {
    return new LineageVisibility(Map.of(), Set.of(), Set.copyOf(reachableNodes));
  }

  /** The reachable nodes of a depth-based graph, or null when no graph visibility was needed. */
  Set<String> graphNodes() {
    return graphNodes;
  }

  /**
   * The nodes counted and paged in {@code direction}, or null when every node there is: the caller
   * sees them all, or the direction was not walked because nothing in it is counted.
   */
  public Set<String> countedIn(LineageDirection direction) {
    return direction != null && partial.contains(direction) ? reachable.get(direction) : null;
  }

  /** The nodes the caller may see in a walked {@code direction}; null when it was not walked. */
  public Set<String> reachableIn(LineageDirection direction) {
    return direction == null ? null : reachable.get(direction);
  }

  /** Whether pages and counts are taken as they are, in every direction. */
  public boolean isEverything() {
    return partial.isEmpty() && graphNodes == null;
  }

  /** Whether {@code fqn} is counted when {@code counted} is {@link #countedIn} a direction. */
  public static boolean counts(Set<String> counted, String fqn) {
    return counted == null || counted.contains(fqn);
  }
}
