package org.openmetadata.service.security;

import jakarta.ws.rs.core.SecurityContext;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.PolicyEvaluator;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

/**
 * The entry check of a request that answers with entities of one type and authorizes each entity it
 * returns on that entity. The check names no entity, so a rule that reads one cannot be decided
 * here: a conditional deny is left to the entities, and an allow under a condition, such as {@code
 * isOwner()}, admits the request. It turns away only a caller with an unconditional deny or with no
 * allow at all for the operation; what the caller receives is decided by the check on each entity
 * (ADR:2026-12-10-ai-context-search-admits-callers-whose-view-is-conditioned-on-the-item).
 *
 * <p>Only a request whose every returned entity is checked on that entity may use this; a request
 * that answers on this check alone must authorize the type as before.
 */
public final class EntityTypeAccess {
  private EntityTypeAccess() {}

  public static void authorizeSomeEntities(
      Authorizer authorizer,
      SecurityContext securityContext,
      String entityType,
      MetadataOperation operation) {
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, operation),
          ResourceContext.forEntityType(entityType));
    } catch (PolicyDeniedException e) {
      throw e;
    } catch (AuthorizationException e) {
      if (!hasConditionalAllow(securityContext, entityType, operation)) {
        throw e;
      }
    }
  }

  private static boolean hasConditionalAllow(
      SecurityContext securityContext, String entityType, MetadataOperation operation) {
    return PolicyEvaluator.hasConditionalAllow(
        DefaultAuthorizer.getSubjectContext(securityContext), entityType, operation);
  }
}
