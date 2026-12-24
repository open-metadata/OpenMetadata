package org.openmetadata.service.lineage.metrics;

import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;
import java.time.Duration;
import java.util.Set;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.lineage.metrics.LineageMetrics.Caller;
import org.openmetadata.service.resources.lineage.LineageImpactResource;
import org.openmetadata.service.resources.lineage.LineageResource;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Times every request to the lineage endpoints, so none of them has to do it. */
@Provider
public final class LineageRequestFilter implements ContainerRequestFilter, ContainerResponseFilter {
  private static final String STARTED = "lineage.request.started";
  private static final Set<String> WRITES =
      Set.of(HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE);

  @Context private ResourceInfo resource;

  @Override
  public void filter(final ContainerRequestContext request) {
    final Class<?> matched = resource.getResourceClass();
    if (matched != null && isLineage(matched)) {
      request.setProperty(STARTED, System.nanoTime());
    }
  }

  @Override
  public void filter(
      final ContainerRequestContext request, final ContainerResponseContext response) {
    if (request.getProperty(STARTED) instanceof Long started) {
      final Duration took = Duration.ofNanos(System.nanoTime() - started);
      final String endpoint = resource.getResourceMethod().getName();
      final Caller caller = caller(request.getSecurityContext());
      if (WRITES.contains(request.getMethod())) {
        LineageMetrics.recordWrite(endpoint, caller, response.getStatus(), took, edgesIn(response));
      } else {
        LineageMetrics.recordRead(endpoint, caller, response.getStatus(), took);
      }
    }
  }

  private static boolean isLineage(final Class<?> resource) {
    return LineageResource.class.isAssignableFrom(resource)
        || LineageImpactResource.class.isAssignableFrom(resource);
  }

  private static int edgesIn(final ContainerResponseContext response) {
    return response.getEntity() instanceof BulkOperationResult batch
        ? Math.max(1, batch.getNumberOfRowsProcessed())
        : 1;
  }

  private static Caller caller(final SecurityContext security) {
    Caller caller = Caller.PERSON;
    if (security != null && security.getUserPrincipal() != null) {
      try {
        final SubjectContext subject = getSubjectContext(security);
        final Caller person = subject.isAdmin() ? Caller.ADMIN : Caller.PERSON;
        caller = subject.isBot() ? Caller.CONNECTOR : person;
      } catch (EntityNotFoundException e) {
        caller = Caller.PERSON;
      }
    }
    return caller;
  }
}
