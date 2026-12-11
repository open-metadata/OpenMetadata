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

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfInferenceRuleDAO;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfInferenceRuleDAO.RdfInferenceRuleRow;

/** Stored rule definitions and materialization status for inference explanations. */
public final class InferenceRuleRepository implements InferenceDirtyMarker {
  private static final int DEFAULT_PRIORITY = 100;
  private static final String INFERRED_GRAPH_PATH = "graph/inferred/";
  private static final Comparator<InferenceRuleStatus> RULE_ORDER =
      Comparator.comparingInt(InferenceRuleRepository::priority)
          .thenComparing(status -> status.getRule().getName());

  private final RdfInferenceRuleDAO ruleDAO;
  private final String inferredGraphBaseUri;

  public InferenceRuleRepository(final RdfInferenceRuleDAO ruleDAO, final String rdfBaseUri) {
    this.ruleDAO = Objects.requireNonNull(ruleDAO);
    this.inferredGraphBaseUri = inferredGraphPrefix(rdfBaseUri);
  }

  /** The IRI prefix shared by every rule's materialized graph. */
  public static String inferredGraphPrefix(final String rdfBaseUri) {
    return normalizeBaseUri(rdfBaseUri) + INFERRED_GRAPH_PATH;
  }

  public List<InferenceRuleStatus> list() {
    return ruleDAO.listActive().stream().map(this::toStatus).sorted(RULE_ORDER).toList();
  }

  @Override
  public void markAllDirty() {
    ruleDAO.markAllDirty();
  }

  private InferenceRuleStatus toStatus(final RdfInferenceRuleRow row) {
    final InferenceRuleStatus status =
        new InferenceRuleStatus()
            .withRule(JsonUtils.readValue(row.json(), InferenceRule.class))
            .withGraphUri(URI.create(graphUri(row.name())))
            .withSystemRule(row.systemRule())
            .withDirty(row.dirty())
            .withTripleCount(row.lastTripleCount());
    Optional.ofNullable(row.lastMaterializedAt()).ifPresent(status::setLastMaterializedAt);
    Optional.ofNullable(row.lastError()).ifPresent(status::setLastError);
    return status;
  }

  private String graphUri(final String ruleName) {
    return inferredGraphBaseUri + ruleName;
  }

  private static int priority(final InferenceRuleStatus status) {
    final Integer configuredPriority = status.getRule().getPriority();
    return configuredPriority == null ? DEFAULT_PRIORITY : configuredPriority;
  }

  private static String normalizeBaseUri(final String rdfBaseUri) {
    final String requiredBaseUri = Objects.requireNonNull(rdfBaseUri, "rdfBaseUri");
    return requiredBaseUri.endsWith("/") ? requiredBaseUri : requiredBaseUri + "/";
  }
}
