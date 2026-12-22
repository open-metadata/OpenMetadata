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

package org.openmetadata.service.rdf.agent;

import java.util.List;
import org.openmetadata.schema.api.rdf.AgentSparqlBinding;
import org.openmetadata.schema.api.rdf.AgentSparqlCompleteness;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessBasis;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessReason;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessStatus;
import org.openmetadata.schema.api.rdf.AgentSparqlEffectiveLimits;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.AgentSparqlMetadata;
import org.openmetadata.schema.api.rdf.AgentSparqlResponse;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.SparqlQueryLimits;
import org.openmetadata.service.rdf.storage.SparqlReadResult;

/**
 * Turns a backend SPARQL JSON result into the typed agent response. Completeness is judged against
 * the submitted query: an explicit LIMIT is honored as-is, while a server-limited query executed
 * one row past the limit so an extra row proves truncation. A read whose access filter was not
 * exact may lack rows the caller can see: it is flagged, and is unknown unless the server limit cut
 * it
 * (ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows).
 */
final class AgentSparqlResultMapper {
  private static final int SERVER_ROW_LIMIT = SparqlQueryLimits.DEFAULT_RESULT_LIMIT;

  AgentSparqlResponse toResponse(final SparqlReadResult read, final AgentSparqlQueryPlan plan) {
    final AgentSparqlResponse response = parse(read.body());
    final List<AgentSparqlBinding> bindings = response.getResults().getBindings();
    final boolean truncated = plan.isServerLimited() && bindings.size() > SERVER_ROW_LIMIT;
    if (truncated) {
      response.getResults().setBindings(List.copyOf(bindings.subList(0, SERVER_ROW_LIMIT)));
    }
    return response.withMetadata(metadata(plan, completeness(truncated, read.exact())));
  }

  private static AgentSparqlResponse parse(final String sparqlJson) {
    final AgentSparqlResponse response;
    try {
      response = JsonUtils.readValue(sparqlJson, AgentSparqlResponse.class);
    } catch (JsonParsingException exception) {
      throw unreadableResult(exception);
    }
    if (response == null || response.getHead() == null || response.getResults() == null) {
      throw unreadableResult(null);
    }
    return response;
  }

  private static AgentSparqlMetadata metadata(
      final AgentSparqlQueryPlan plan, final AgentSparqlCompleteness completeness) {
    return new AgentSparqlMetadata()
        .withCompleteness(completeness)
        .withEffectiveLimits(
            new AgentSparqlEffectiveLimits()
                .withServerRowLimit(SERVER_ROW_LIMIT)
                .withExplicitQueryLimit(plan.explicitLimit())
                .withOutputBytesLimit(SparqlQueryLimits.MAX_OUTPUT_BYTES));
  }

  private static AgentSparqlCompleteness completeness(
      final boolean truncated, final boolean accessExact) {
    final AgentSparqlCompletenessStatus status;
    if (truncated) {
      status = AgentSparqlCompletenessStatus.TRUNCATED;
    } else if (accessExact) {
      status = AgentSparqlCompletenessStatus.COMPLETE;
    } else {
      status = AgentSparqlCompletenessStatus.UNKNOWN;
    }
    return new AgentSparqlCompleteness()
        .withStatus(status)
        .withRelativeTo(AgentSparqlCompletenessBasis.SUBMITTED_QUERY)
        .withReason(truncated ? AgentSparqlCompletenessReason.SERVER_ROW_LIMIT : null)
        .withAccessFilterExact(accessExact ? null : Boolean.FALSE);
  }

  private static AgentSparqlException unreadableResult(final Throwable cause) {
    return new AgentSparqlException(
        AgentSparqlErrorCode.RDF_BACKEND_FAILURE,
        "The RDF backend returned an unreadable SELECT result",
        cause);
  }
}
