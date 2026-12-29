package org.openmetadata.service.apps;

import java.util.List;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

public record AppTrigger(List<AuthRequest> authRequests, Runnable action) {
  public AppTrigger {
    authRequests = List.copyOf(authRequests);
  }

  /** Only the app can supply a concrete target. Payload keys alone never confer permission. */
  public boolean checksServiceTrigger() {
    return authRequests.stream()
        .anyMatch(
            request ->
                request.resourceContext() instanceof ResourceContext<?> resource
                    && !resource.isTypeLevel()
                    && Entity.getServiceEntityTypes().contains(resource.getResource())
                    && resource.getResource().equals(request.operationContext().getResource())
                    && request
                        .operationContext()
                        .getOperations(resource)
                        .contains(MetadataOperation.TRIGGER)
                    && resource.getEntity() != null);
  }

  public void run() {
    action.run();
  }
}
