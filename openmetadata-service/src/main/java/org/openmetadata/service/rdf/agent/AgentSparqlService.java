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

import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.AgentSparqlResponse;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfSparqlService;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.SparqlQueryLimits;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.rdf.storage.SparqlReadResult;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Executes agent-authored SELECT queries against the server-configured RDF dataset.
 *
 * <p>Readiness is checked before execution and again before returning, discarding the result if
 * the projection stopped being ready. This is a conservative readiness policy, not a snapshot
 * guarantee: a transition that starts and ends between the two checks is not detected.
 */
public final class AgentSparqlService {
  private final Supplier<RdfSparqlService> sparqlServiceSupplier;
  private final Function<AccessScope, RdfProjectionState> projectionStateResolver;
  private final SparqlQueryExecutionGuard executionGuard;
  private final AgentSparqlQueryValidator validator = new AgentSparqlQueryValidator();
  private final AgentSparqlResultMapper resultMapper = new AgentSparqlResultMapper();

  public AgentSparqlService(
      final Supplier<RdfSparqlService> sparqlServiceSupplier,
      final Supplier<RdfProjectionState> projectionStateSupplier,
      final SparqlQueryExecutionGuard executionGuard) {
    this(
        sparqlServiceSupplier,
        scope -> Objects.requireNonNull(projectionStateSupplier).get(),
        executionGuard);
  }

  public AgentSparqlService(
      final Supplier<RdfSparqlService> sparqlServiceSupplier,
      final Function<AccessScope, RdfProjectionState> projectionStateResolver,
      final SparqlQueryExecutionGuard executionGuard) {
    this.sparqlServiceSupplier = Objects.requireNonNull(sparqlServiceSupplier);
    this.projectionStateResolver = Objects.requireNonNull(projectionStateResolver);
    this.executionGuard = Objects.requireNonNull(executionGuard);
  }

  /**
   * The one way to wire this service to a repository, shared by the REST endpoint and the MCP
   * tools so both run the same readiness check, admission guard and SPARQL service.
   */
  public static AgentSparqlService forRepository(
      final Supplier<RdfRepository> repositorySupplier,
      final Supplier<RdfProjectionState> projectionStateSupplier) {
    return new AgentSparqlService(
        () -> sparqlServiceFor(repositorySupplier.get()),
        projectionStateSupplier,
        SparqlQueryExecutionGuard.shared());
  }

  public static AgentSparqlService forRepository(
      final Supplier<RdfRepository> repositorySupplier,
      final Function<AccessScope, RdfProjectionState> projectionStateResolver) {
    return new AgentSparqlService(
        () -> sparqlServiceFor(repositorySupplier.get()),
        projectionStateResolver,
        SparqlQueryExecutionGuard.shared());
  }

  private static RdfSparqlService sparqlServiceFor(final RdfRepository repository) {
    return new RdfSparqlService(repository, new SparqlFederationGuard(repository.getConfig()));
  }

  /**
   * @param effectiveUser the validated effective caller, resolved before the guard's thread handoff
   *     so per-user concurrency never keys on the impersonating bot
   * @param scope explicit caller access scope enforced via Fuseki Policy AST pushdown
   */
  public AgentSparqlResult execute(
      final String effectiveUser, final String sparql, final AccessScope scope) {
    Objects.requireNonNull(scope, "scope");
    try {
      return executeValidated(effectiveUser, validator.validate(sparql), scope);
    } catch (RuntimeException exception) {
      throw AgentSparqlFailures.classify(exception);
    }
  }

  private AgentSparqlResult executeValidated(
      final String effectiveUser, final AgentSparqlQueryPlan plan, final AccessScope scope) {
    final RdfSparqlService sparqlService = sparqlServiceSupplier.get();
    requireReadyProjection(scope);
    final SparqlReadResult read =
        executionGuard.execute(
            effectiveUser,
            ImpersonationContext.propagateResult(
                () -> sparqlService.selectJsonWithoutInference(plan.executableSparql(), scope)));
    final AgentSparqlResponse response = resultMapper.toResponse(read, plan);
    requireReadyProjection(scope);
    return new AgentSparqlResult(
        serializeBounded(response),
        response.getResults().getBindings().size(),
        response.getMetadata().getCompleteness());
  }

  private void requireReadyProjection(final AccessScope scope) {
    requireReadyProjection(() -> projectionStateResolver.apply(scope));
  }

  /**
   * The readiness rule for every non-admin graph read. Public so the MCP tools that do not run
   * through {@link #execute} apply the same check and raise the same failure.
   */
  public static void requireReadyProjection(
      final Supplier<RdfProjectionState> projectionStateSupplier) {
    final RdfProjectionState state = currentProjectionState(projectionStateSupplier);
    if (state != RdfProjectionState.READY) {
      throw AgentSparqlException.projectionNotReady(
          state, "RDF projection is not ready (" + state + ")", null);
    }
  }

  private static RdfProjectionState currentProjectionState(
      final Supplier<RdfProjectionState> projectionStateSupplier) {
    try {
      return projectionStateSupplier.get();
    } catch (RuntimeException exception) {
      throw AgentSparqlException.projectionNotReady(
          null, "RDF projection state could not be determined", exception);
    }
  }

  private static byte[] serializeBounded(final AgentSparqlResponse response) {
    final byte[] body;
    try {
      body = JsonUtils.getObjectMapper().writeValueAsBytes(response);
    } catch (JsonProcessingException exception) {
      throw new AgentSparqlException(
          AgentSparqlErrorCode.RDF_BACKEND_FAILURE, "Could not serialize SELECT result", exception);
    }
    if (body.length > SparqlQueryLimits.MAX_OUTPUT_BYTES) {
      throw new SparqlQueryLimits.OutputLimitExceededException();
    }
    return body;
  }
}
