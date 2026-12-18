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

package org.openmetadata.service.rdf.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfInferenceRuleDAO;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfInferenceRuleDAO.RdfInferenceRuleRow;

class InferenceRuleRepositoryTest {
  private static final long LAST_MATERIALIZED_AT = 1_750_000_000_000L;
  private static final long LARGE_TRIPLE_COUNT = Integer.MAX_VALUE + 1L;
  private static final String BASE_URI = "https://metadata.example";
  private final RdfInferenceRuleDAO ruleDAO = mock(RdfInferenceRuleDAO.class);
  private final InferenceRuleRepository repository = new InferenceRuleRepository(ruleDAO, BASE_URI);

  @Test
  void readsStoredRulesInPriorityThenNameOrder() {
    when(ruleDAO.listActive())
        .thenReturn(List.of(row("z-rule", 10), row("a-rule", 10), row("later-rule", 500)));

    final List<InferenceRuleStatus> saved = repository.list();

    assertEquals(
        List.of("a-rule", "z-rule", "later-rule"),
        saved.stream().map(status -> status.getRule().getName()).toList());
    final InferenceRuleStatus first = saved.getFirst();
    assertEquals(URI.create(BASE_URI + "/graph/inferred/a-rule"), first.getGraphUri());
    assertEquals(LAST_MATERIALIZED_AT, first.getLastMaterializedAt());
    assertEquals(LARGE_TRIPLE_COUNT, first.getTripleCount());
  }

  @Test
  void readsAnEmptyCatalogWithoutSeedingRules() {
    when(ruleDAO.listActive()).thenReturn(List.of());

    assertEquals(List.of(), repository.list());
    verify(ruleDAO).listActive();
    verifyNoMoreInteractions(ruleDAO);
  }

  private static RdfInferenceRuleRow row(final String name, final int priority) {
    final InferenceRule rule = new InferenceRule().withName(name).withPriority(priority);
    return new RdfInferenceRuleRow(
        name,
        JsonUtils.pojoToJson(rule),
        false,
        false,
        LAST_MATERIALIZED_AT,
        LAST_MATERIALIZED_AT,
        LARGE_TRIPLE_COUNT,
        null,
        0);
  }
}
