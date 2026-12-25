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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.factories.LineageFanoutPlan.PlannedEdge;

class LineageFanoutPlanTest {

  private static final LineageFanoutPlan.Names NAMES =
      new LineageFanoutPlan.Names("svc", "db", "looker", "airflow");

  private static final LineageFanoutPlan WIDE =
      LineageFanoutPlan.of(LineageFanoutSpec.wideViewShape(), NAMES);

  @Test
  void defaultShapeHasTheMirroredAssetsDirectConsumerCount() {
    final LineageFanoutSpec spec = LineageFanoutSpec.wideViewShape();
    assertThat(spec.depth1Total()).isEqualTo(1_482);
    assertThat(WIDE.liveDepth1()).hasSize(1_467);
    final List<Set<String>> levels = WIDE.downstreamByDepth(WIDE.root(), 3);
    assertThat(levels.stream().mapToInt(Set::size).sum()).isBetween(6_000, 7_000);
  }

  @Test
  void lookerCopiesShareOneDisplayNameAndSitOneLevelDown() {
    assertThat(WIDE.lookerCopies()).hasSize(23);
    assertThat(
            WIDE.lookerCopies().stream()
                .map(fqn -> WIDE.dataModels().get(fqn).displayName())
                .distinct())
        .containsExactly(LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME);
    assertThat(WIDE.liveDepth1()).containsAll(WIDE.lookerCopies());
    assertThat(WIDE.governanceOf(WIDE.lookerCopyWithDomain()).domain())
        .isEqualTo(LineageFanoutPlan.Domain.BUSINESS_APPLICATION);
  }

  @Test
  void samePlanForTheSameInputs() {
    final LineageFanoutPlan again = LineageFanoutPlan.of(LineageFanoutSpec.wideViewShape(), NAMES);
    assertThat(again.tables().keySet()).containsExactlyElementsOf(WIDE.tables().keySet());
    assertThat(again.edges()).containsExactlyElementsOf(WIDE.edges());
    assertThat(again.softDeleted()).containsExactlyElementsOf(WIDE.softDeleted());
  }

  @Test
  void softDeletesAreOrdinaryDepth1TablesAndLeaveTheWalk() {
    assertThat(WIDE.softDeleted()).hasSize(15).doesNotContainAnyElementsOf(WIDE.sameNameTables());
    assertThat(WIDE.softDeleted()).doesNotContainAnyElementsOf(WIDE.edgeCaseTables());
    final Set<String> reachable =
        WIDE.downstreamByDepth(WIDE.root(), 3).stream()
            .flatMap(Set::stream)
            .collect(Collectors.toSet());
    assertThat(reachable).doesNotContainAnyElementsOf(WIDE.softDeleted());
  }

  @Test
  void wideRootHitSitsPastTheWalkCap() {
    assertThat(WIDE.wideChildren().indexOf(WIDE.wideHit()))
        .isGreaterThanOrEqualTo(LineageFanoutSpec.WALK_CAP_PER_LEVEL);
    assertThat(WIDE.governanceOf(WIDE.wideHit()).term()).isEqualTo(LineageFanoutPlan.WIDE_HIT_TERM);
    assertThat(
            WIDE.wideChildren().stream()
                .filter(
                    fqn -> LineageFanoutPlan.WIDE_HIT_TERM.equals(WIDE.governanceOf(fqn).term())))
        .containsExactly(WIDE.wideHit());
  }

  @Test
  void fanInRootIsThreeLevelsBelowTheMainRoot() {
    assertThat(WIDE.downstreamByDepth(WIDE.root(), 3).get(2)).contains(WIDE.fanInRoot());
    assertThat(WIDE.edges().stream().filter(edge -> edge.toFqn().equals(WIDE.fanInRoot())))
        .hasSize(2_000);
  }

  @Test
  void carriedEdgesAndHiddenNodesAreWhereTheChecksLook() {
    assertThat(
            WIDE.edges().stream().filter(PlannedEdge::carried).map(PlannedEdge::fromFqn).distinct())
        .containsExactly(WIDE.root());
    assertThat(WIDE.edges().stream().filter(PlannedEdge::carried)).hasSize(100);
    assertThat(WIDE.liveDepth1().stream().filter(WIDE::hiddenFromRestricted)).isNotEmpty();
    assertThat(WIDE.dataModels().keySet().stream().filter(WIDE::hiddenFromRestricted)).isEmpty();
  }

  /** The server rejects a column mapping that names a column the table does not have. */
  @Test
  void everyMappedColumnExistsOnBothEnds() {
    for (final PlannedEdge edge : WIDE.edges()) {
      if (!edge.heavy()) {
        continue;
      }
      final Set<String> from = columnNames(edge.fromFqn());
      final Set<String> to = columnNames(edge.toFqn());
      assertThat(WIDE.mappedColumnNames(edge)).allMatch(from::contains).allMatch(to::contains);
    }
  }

  @Test
  void edgeCasesAreDirectConsumersUnderTheirDisplayNames() {
    assertThat(WIDE.liveDepth1()).containsAll(WIDE.edgeCaseTables());
    assertThat(WIDE.edgeCaseTables().stream().map(fqn -> WIDE.tables().get(fqn).displayName()))
        .contains("STRASSE_ß_dim", "İstanbul_Görünüm", "rpt*Weird?Name");
  }

  @Test
  void fastTierScaleStillPlansEveryShape() {
    System.setProperty(LineageFanoutSpec.PROPERTY_PREFIX + "scale", "0.05");
    try {
      final LineageFanoutSpec small = LineageFanoutSpec.fromSystemProperties();
      final LineageFanoutPlan plan = LineageFanoutPlan.of(small, NAMES);
      assertThat(small.wideRootCrossesWalkCap()).isFalse();
      assertThat(plan.lookerCopies()).hasSize(23);
      assertThat(plan.liveDepth1()).hasSize(small.depth1Total() - small.softDeleted());
      assertThat(plan.tables().size()).isLessThan(2_000);
    } finally {
      System.clearProperty(LineageFanoutSpec.PROPERTY_PREFIX + "scale");
    }
  }

  @Test
  void rejectsSizesTheChecksCannotWorkWith() {
    assertThatThrownBy(() -> new LineageFanoutSpec(1_443, 23, 8, 100, 10, 10, 200, 15, 100, 4, 1L))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("fanInParents");
  }

  private static Set<String> columnNames(final String fqn) {
    return WIDE.tables().get(fqn).columns().stream()
        .map(LineageFanoutPlan.Column::name)
        .collect(Collectors.toSet());
  }
}
