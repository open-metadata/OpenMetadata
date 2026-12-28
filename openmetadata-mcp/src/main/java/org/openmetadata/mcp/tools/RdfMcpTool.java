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

package org.openmetadata.mcp.tools;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.agent.AgentSparqlException;
import org.openmetadata.service.rdf.agent.AgentSparqlService;
import org.openmetadata.service.resources.rdf.RdfQueryResourceContext;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.OperationContext;

/** Shared authorization, RDF readiness and execution guards for graph tools. */
public abstract class RdfMcpTool<T> implements TypedMcpTool<T> {

  /**
   * The {@code warning} of a graph answer read under an access filter that was not exact
   * (ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows).
   */
  static final String ACCESS_FILTER_INEXACT_WARNING =
      "This answer may be incomplete for you: the access filter could not list your access"
          + " exactly (for example the members of a large team), so some results you can view may"
          + " be missing. It never includes results you cannot view.";

  private final Supplier<RdfRepository> repositorySupplier;
  protected final Function<AccessScope, RdfProjectionState> projectionStateResolver;

  protected RdfMcpTool() {
    this(RdfRepository::getInstanceOrNull);
  }

  protected RdfMcpTool(Supplier<RdfRepository> repositorySupplier) {
    this(repositorySupplier, RdfProjectionStateResolver::resolveConfiguredForScope);
  }

  protected RdfMcpTool(
      Supplier<RdfRepository> repositorySupplier,
      Supplier<RdfProjectionState> projectionStateSupplier) {
    this(repositorySupplier, scope -> projectionStateSupplier.get());
    Objects.requireNonNull(projectionStateSupplier);
  }

  protected RdfMcpTool(
      Supplier<RdfRepository> repositorySupplier,
      Function<AccessScope, RdfProjectionState> projectionStateResolver) {
    this.repositorySupplier = Objects.requireNonNull(repositorySupplier);
    this.projectionStateResolver = Objects.requireNonNull(projectionStateResolver);
  }

  protected final RdfRepository repository() {
    RdfRepository repository = repositoryOrNull();
    if (repository == null) {
      throw new RdfNotEnabledException();
    }
    return repository;
  }

  /** Returns null if this deployment has no enabled RDF repository. */
  protected final RdfRepository repositoryOrNull() {
    RdfRepository repository = repositorySupplier.get();
    return repository == null || !repository.isEnabled() ? null : repository;
  }

  /**
   * Requires a ready projection for the resolved non-admin caller.
   *
   * @deprecated Use {@link #guardedGraphRead} to check readiness around the scoped read.
   */
  @Deprecated
  protected final void requireReadyProjectionForNonAdmin(
      final CatalogSecurityContext securityContext) {
    requireReadyProjection(callerScope(securityContext));
  }

  /**
   * Resolves the authenticated caller's administrator status.
   *
   * @deprecated Use {@link #callerScope} and carry that scope through the graph read.
   */
  @Deprecated
  protected static boolean isAdministrator(final CatalogSecurityContext securityContext) {
    return !callerScope(securityContext).requiresUserPolicyPushdown();
  }

  private void requireReadyProjection(final AccessScope scope) {
    if (scope.requiresUserPolicyPushdown()) {
      try {
        AgentSparqlService.requireReadyProjection(() -> projectionStateResolver.apply(scope));
      } catch (AgentSparqlException failure) {
        throw AgentSparqlToolErrors.toToolException(failure);
      }
    }
  }

  protected static AccessScope callerScope(final CatalogSecurityContext securityContext) {
    if (securityContext == null
        || securityContext.getUserPrincipal() == null
        || McpToolParameters.isBlank(securityContext.getUserPrincipal().getName())) {
      throw new AuthorizationException("An authenticated principal is required");
    }
    return AccessScope.forSecurityContext(securityContext);
  }

  @Override
  public final T execute(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params)
      throws IOException {
    authorize(authorizer, securityContext, params);
    return executeAuthorized(authorizer, securityContext, params);
  }

  /**
   * Requires the explicit {@code ExecuteSparqlQuery} grant on the {@code rdf} resource, the same
   * check as {@code POST /v1/rdf/sparql/agent}. Admins pass through the authorizer's short-circuit.
   * Runs before {@link #repository()}, so an unauthorized caller learns nothing about whether RDF
   * is enabled.
   */
  protected void authorize(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params) {
    authorizeSparql(authorizer, securityContext);
  }

  public static void authorizeSparql(
      final Authorizer authorizer, final CatalogSecurityContext securityContext) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.RDF, MetadataOperation.EXECUTE_SPARQL_QUERY),
        RdfQueryResourceContext.INSTANCE);
  }

  /**
   * Runs a triplestore read under the shared execution guard (runtime deadline and caller
   * cancellation;
   * ADR:2026-12-27-sparql-execution-guard-enforces-deadlines-without-concurrency-caps).
   *
   * <p>Only {@code SparqlQueryTool} was guarded originally, leaving the expensive surfaces open:
   * {@code EntityNeighborhoodTool} emits up to fourteen UNION branches of unbounded {@code ?s ?p ?o}
   * at depth 3, and a {@code DESCRIBE} can walk an arbitrary subgraph.
   */
  protected final <R> R guardedRead(
      final CatalogSecurityContext securityContext, final Supplier<R> read) {
    return SparqlQueryExecutionGuard.shared()
        .execute(guardKey(securityContext), ImpersonationContext.propagateResult(read));
  }

  /** Keys guard execution by principal, with a shared fallback for direct guarded reads. */
  private static String guardKey(final CatalogSecurityContext securityContext) {
    return securityContext == null || securityContext.getUserPrincipal() == null
        ? "anonymous"
        : securityContext.getUserPrincipal().getName();
  }

  /** Checks non-admin projection readiness around the read, as the agent SPARQL service does. */
  protected final <R> R guardedGraphRead(
      final CatalogSecurityContext securityContext,
      final AccessScope scope,
      final Supplier<R> read) {
    requireReadyProjection(scope);
    R result = guardedRead(securityContext, read);
    requireReadyProjection(scope);
    return result;
  }

  /** The answer's {@code warning}: null when every read behind it had an exact access filter. */
  protected static String accessWarning(final boolean accessExact) {
    return accessExact ? null : ACCESS_FILTER_INEXACT_WARNING;
  }

  /** Gives composed tools the caller's authorizer for downstream operations. */
  protected T executeAuthorized(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params)
      throws IOException {
    return executeAuthorized(securityContext, params);
  }

  /** Runs after {@link #authorize}. */
  protected T executeAuthorized(
      final CatalogSecurityContext securityContext, final Map<String, Object> params)
      throws IOException {
    throw new UnsupportedOperationException(getClass().getSimpleName() + " has no RDF operation.");
  }

  @Override
  public final T execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext securityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException(
        getClass().getSimpleName() + " does not enforce write limits.");
  }
}
