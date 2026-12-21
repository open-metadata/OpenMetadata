/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.security;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Permission.Access.ALLOW;
import static org.openmetadata.service.exception.CatalogExceptionMessage.notAdmin;

import io.micrometer.core.instrument.Timer;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.PolicyEvaluator;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@Slf4j
public class DefaultAuthorizer implements Authorizer {
  private static final DefaultAuthorizer DIRECT_READ_AUTHORIZER = new DefaultAuthorizer();

  @Override
  public void init(OpenMetadataApplicationConfig config) {
    AuthorizerConfiguration current = SecurityConfigurationManager.getCurrentAuthzConfig();
    AuthorizerConfiguration inEffect =
        current == null ? config.getAuthorizerConfiguration() : current;
    LOG.info("Initializing DefaultAuthorizer with config {}", inEffect);
    logDeprecationWarnings(inEffect);
  }

  private void logDeprecationWarnings(AuthorizerConfiguration config) {
    if (config == null) {
      return;
    }
    // adminPrincipals and principalDomain both ship with non-empty defaults and still drive
    // behaviour until their replacements are set, so warn only once the replacement exists and
    // the deprecated setting has become redundant. Otherwise every untouched deployment is told
    // to remove configuration it still relies on.
    if (!nullOrEmpty(config.getAdminEmails()) && !nullOrEmpty(config.getAdminPrincipals())) {
      LOG.warn(
          "DEPRECATED: 'adminPrincipals' is deprecated and 'adminEmails' is already configured. "
              + "Move any remaining principals to 'adminEmails'; this will be removed in a "
              + "future version.");
    }

    if ((!nullOrEmpty(config.getAllowedEmailDomains()) || !nullOrEmpty(config.getBotDomain()))
        && !nullOrEmpty(config.getPrincipalDomain())) {
      LOG.warn(
          "DEPRECATED: 'principalDomain' is deprecated. Use 'botDomain' for bots and "
              + "'allowedEmailDomains' for domain restrictions; this will be removed in a "
              + "future version.");
    }

    if (!nullOrEmpty(config.getAllowedDomains())) {
      LOG.warn(
          "DEPRECATED: 'allowedDomains' configuration is deprecated. "
              + "Use 'allowedEmailDomains' instead. This will be removed in a future version.");
    }

    if (Boolean.TRUE.equals(config.getEnforcePrincipalDomain())) {
      LOG.warn(
          "DEPRECATED: 'enforcePrincipalDomain' configuration is deprecated. "
              + "Restrict logins with 'allowedEmailDomains' instead. "
              + "This will be removed in a future version.");
    }

    if (!nullOrEmpty(config.getBotPrincipals())) {
      LOG.warn(
          "DEPRECATED: 'botPrincipals' configuration is deprecated and no longer used. "
              + "Bots are identified by their user entity; use 'botDomain' for bot email "
              + "construction. This will be removed in a future version.");
    }
  }

  @Override
  public List<ResourcePermission> listPermissions(SecurityContext securityContext, String user) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    subjectContext = changeSubjectContext(user, subjectContext);
    return subjectContext.isAdmin()
        ? PolicyEvaluator.getResourcePermissions(
            ALLOW) // Admin has permissions to do all operations.
        : PolicyEvaluator.listPermission(subjectContext);
  }

  @Override
  public ResourcePermission getPermission(
      SecurityContext securityContext, String user, String resourceType) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    subjectContext = changeSubjectContext(user, subjectContext);
    return subjectContext.isAdmin()
        ? PolicyEvaluator.getResourcePermission(
            resourceType, ALLOW) // Admin has permissions to do all operations.
        : PolicyEvaluator.getPermission(subjectContext, resourceType);
  }

  @Override
  public ResourcePermission getPermission(
      SecurityContext securityContext, String user, ResourceContextInterface resourceContext) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    subjectContext = changeSubjectContext(user, subjectContext);
    return subjectContext.isAdmin()
        ? PolicyEvaluator.getResourcePermission(
            resourceContext.getResource(), ALLOW) // Admin all permissions
        : PolicyEvaluator.getPermission(subjectContext, resourceContext);
  }

  @Override
  public void authorize(
      SecurityContext securityContext,
      OperationContext operationContext,
      ResourceContextInterface resourceContext) {
    Timer.Sample authSample = RequestLatencyContext.startAuthOperation();
    try {
      authorizeSubject(getSubjectContext(securityContext), operationContext, resourceContext);
    } finally {
      RequestLatencyContext.endAuthOperation(authSample);
    }
  }

  /** Authorize a resolved user on read paths that do not carry the JAX-RS security context. */
  public static void authorizeUser(
      String userName,
      OperationContext operationContext,
      ResourceContextInterface resourceContext) {
    DIRECT_READ_AUTHORIZER.authorizeSubject(
        subjectContextForUserName(userName), operationContext, resourceContext);
  }

  @Override
  public void authorizeActor(
      final ChangeActor actor,
      final OperationContext operationContext,
      final ResourceContextInterface resourceContext) {
    authorizeSubject(actorSubjectContext(actor), operationContext, resourceContext);
  }

  // The impersonation was validated when the request came in; the write only records it. An author
  // that no longer resolves to a user is refused, never let through.
  private static SubjectContext actorSubjectContext(final ChangeActor actor) {
    try {
      return SubjectContext.getSubjectContext(actor.userName(), actor.impersonatedBy());
    } catch (EntityNotFoundException e) {
      throw new AuthorizationException(notAdmin(actor.userName()));
    }
  }

  private void authorizeSubject(
      SubjectContext subjectContext,
      OperationContext operationContext,
      ResourceContextInterface resourceContext) {
    AuditReportAccess.authorize(subjectContext, resourceContext);
    if (!subjectContext.isAdmin()) {
      // A reviewer needs no Allow rule on the entity it reviews, but an explicit Deny still refuses
      // it (ADR:2026-12-01-an-explicit-deny-applies-to-reviewers).
      PolicyEvaluator.hasPermission(
          subjectContext,
          resourceContext,
          operationContext,
          isReviewer(resourceContext, subjectContext));
    }
  }

  /** Compiled from the same policies {@link #authorize} reads, deciding each row as it does. */
  @Override
  public CallerScope listScope(
      SecurityContext securityContext, String entityType, List<MetadataOperation> operations) {
    return ListAccess.forCaller(getSubjectContext(securityContext), entityType, operations);
  }

  public void authorizeRequests(
      SecurityContext securityContext, List<AuthRequest> requests, AuthorizationLogic logic) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (subjectContext.isAdmin()) {
      return;
    }

    if (logic == AuthorizationLogic.ANY) {
      // Every request is evaluated, not stopped at the first allow: an explicit Deny on any one of
      // them refuses the whole thing, and that must hold whatever order the requests arrive in -
      // otherwise [allowed, denied] would pass while [denied, allowed] is refused.
      boolean anySuccess = false;
      PolicyDeniedException denied = null;
      for (AuthRequest req : requests) {
        try {
          // A reviewer needs no Allow rule on the entity it reviews, but an explicit Deny still
          // refuses it (ADR:2026-12-01-an-explicit-deny-applies-to-reviewers); the same rule the
          // single-request path applies in authorizeSubject.
          PolicyEvaluator.hasPermission(
              subjectContext,
              req.resourceContext(),
              req.operationContext(),
              isReviewer(req.resourceContext(), subjectContext));
          anySuccess = true;
        } catch (PolicyDeniedException e) {
          denied = e;
        } catch (AuthorizationException ignored) {
        }
      }
      if (denied != null) {
        throw denied;
      }
      if (!anySuccess) {
        throw new AuthorizationException("User does not have ANY of the required permissions.");
      }
    } else { // ALL
      for (AuthRequest req : requests) {
        PolicyEvaluator.hasPermission(
            subjectContext,
            req.resourceContext(),
            req.operationContext(),
            isReviewer(req.resourceContext(), subjectContext));
      }
    }
  }

  @Override
  public void authorizeAdmin(SecurityContext securityContext) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (subjectContext.isAdmin()) {
      return;
    }
    throw new AuthorizationException(notAdmin(securityContext.getUserPrincipal().getName()));
  }

  @Override
  public void authorizeAdmin(String adminName) {
    SubjectContext subjectContext = subjectContextForUserName(adminName);
    if (subjectContext.isAdmin()) {
      return;
    }
    throw new AuthorizationException(notAdmin(adminName));
  }

  @Override
  public void authorizeAdminOrBot(SecurityContext securityContext) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (subjectContext.isAdmin() || subjectContext.isBot()) {
      return;
    }
    throw new AuthorizationException(notAdmin(securityContext.getUserPrincipal().getName()));
  }

  @Override
  public boolean shouldMaskPasswords(SecurityContext securityContext) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    return !subjectContext.isBot();
  }

  /** In 1.2, evaluate policies here instead of just checking the subject */
  @Override
  public boolean authorizePII(SecurityContext securityContext, List<EntityReference> owners) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    return subjectContext.isAdmin() || subjectContext.isBot() || subjectContext.isOwner(owners);
  }

  /**
   * Resolves the effective subject for the request and, when the caller is a bot acting through
   * impersonation, checks that impersonation before the subject is handed out.
   *
   * <p>The check lives here rather than in the individual guards because every authorization entry
   * point and every resource that filters on the effective subject funnels through this method.
   */
  public static SubjectContext getSubjectContext(SecurityContext securityContext) {
    return validateImpersonation(resolveSubjectContext(securityContext));
  }

  /**
   * Resolves the effective subject from a username, for the call sites that only have the effective
   * user name rather than the {@link SecurityContext}. The impersonating bot is not carried by the
   * name, so it is read from the request's {@link ImpersonationContext}.
   *
   * <p>Deliberately not an overload of {@code getSubjectContext}: that name is statically imported
   * and stubbed with untyped {@code any()} matchers across the codebase, where a second overload
   * makes the call ambiguous.
   */
  private static SubjectContext subjectContextForUserName(String userName) {
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();
    if (impersonatedBy == null) {
      return SubjectContext.getSubjectContext(userName);
    }
    return validateImpersonation(SubjectContext.getSubjectContext(userName, impersonatedBy));
  }

  private static SubjectContext validateImpersonation(SubjectContext subjectContext) {
    if (subjectContext.impersonatedBy() != null) {
      checkImpersonationAuthorization(subjectContext);
    }
    return subjectContext;
  }

  private static SubjectContext resolveSubjectContext(SecurityContext securityContext) {
    if (securityContext == null || securityContext.getUserPrincipal() == null) {
      throw new AuthenticationException("No principal in security context");
    }

    if (securityContext instanceof CatalogSecurityContext catalogSecurityContext) {
      String userName = SecurityUtil.getUserName(securityContext);
      String impersonatedBy = catalogSecurityContext.impersonatedUser();
      String activePersona = catalogSecurityContext.activePersona();
      if (activePersona != null) {
        return SubjectContext.getSubjectContext(userName, impersonatedBy, activePersona);
      }
      if (impersonatedBy != null) {
        return SubjectContext.getSubjectContext(userName, impersonatedBy);
      }
    } else {
      // Jersey may have wrapped the SecurityContext, try ThreadLocal fallback
      String impersonatedBy = ImpersonationContext.getImpersonatedBy();
      String activePersona = ActivePersonaContext.getActivePersona();
      if (activePersona != null) {
        String userName = SecurityUtil.getUserName(securityContext);
        return SubjectContext.getSubjectContext(userName, impersonatedBy, activePersona);
      }
      if (impersonatedBy != null) {
        String userName = SecurityUtil.getUserName(securityContext);
        return SubjectContext.getSubjectContext(userName, impersonatedBy);
      }
    }

    return SubjectContext.getSubjectContext(SecurityUtil.getUserName(securityContext));
  }

  private SubjectContext changeSubjectContext(String user, SubjectContext loggedInUser) {
    // Asking for some other user's permissions is admin only operation
    if (user != null && !loggedInUser.user().getName().equals(user)) {
      if (!loggedInUser.isAdmin()) {
        throw new AuthorizationException(notAdmin(loggedInUser.user().getName()));
      }
      LOG.debug("Changing subject context from logged-in user to {}", user);
      return SubjectContext.getSubjectContext(user);
    }
    return loggedInUser;
  }

  // Reviewers vote on an assigned review through the task; changing ontology content, capturing a
  // release and activating one need the matching edit right whether or not the user is listed.
  public static final Set<String> EDIT_RIGHT_REQUIRED_RESOURCES =
      Set.of(
          Entity.ONTOLOGY,
          Entity.ONTOLOGY_CONCEPT,
          Entity.ONTOLOGY_PROPERTY,
          Entity.ONTOLOGY_RELEASE,
          Entity.ONTOLOGY_AXIOM,
          Entity.ONTOLOGY_SHAPE,
          Entity.ONTOLOGY_CHANGE_SET);

  private boolean requiresEditRight(String resource) {
    return resource != null && EDIT_RIGHT_REQUIRED_RESOURCES.contains(resource);
  }

  private boolean isReviewer(
      ResourceContextInterface resourceContext, SubjectContext subjectContext) {
    // On CREATE the entity is caller-supplied and not yet persisted, so its fields (e.g. reviewers)
    // cannot be trusted to grant authorization. Only evaluate against already persisted entities.
    if (resourceContext instanceof CreateResourceContext
        || requiresEditRight(resourceContext.getResource())
        || resourceContext.getEntity() == null) {
      return false;
    }
    // Match a user reviewer by id, never by name: a reviewer can be a team, and a user whose name
    // equals a reviewer team's name would otherwise skip policy checks
    // (ADR:2026-11-03-a-reviewer-is-matched-by-user-id).
    UUID userId = subjectContext.user().getId();
    List<EntityReference> reviewers = resourceContext.getEntity().getReviewers();
    return userId != null
        && !nullOrEmpty(reviewers)
        && reviewers.stream()
            .anyMatch(e -> Entity.USER.equals(e.getType()) && userId.equals(e.getId()));
  }

  private static void checkImpersonationAuthorization(SubjectContext subjectContext) {
    ImpersonationAuthorizer.authorize(subjectContext.impersonatedBy(), subjectContext.user());
  }
}
