package org.openmetadata.service.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.ai.AuditReport;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class AuditReportAccessTest {
  @Test
  void onlyTheRequesterOrAnAdministratorCanAccessASavedPack() {
    final User requester = user();
    final ResourceContextInterface resource =
        report(
            new AuditReport()
                .withRequestedBy(
                    new EntityReference().withId(requester.getId()).withType(Entity.USER)));
    assertDoesNotThrow(
        () -> AuditReportAccess.authorize(new SubjectContext(requester, null), resource));
    assertDoesNotThrow(
        () ->
            AuditReportAccess.authorize(
                new SubjectContext(user().withIsAdmin(true), null), resource));
    assertThrows(
        AuthorizationException.class,
        () -> AuditReportAccess.authorize(new SubjectContext(user(), null), resource));
  }

  @Test
  void legacyReportsWithoutARequesterAreAdministratorOnly() {
    final ResourceContextInterface resource = report(new AuditReport());
    assertThrows(
        AuthorizationException.class,
        () -> AuditReportAccess.authorize(new SubjectContext(user(), null), resource));
    assertDoesNotThrow(
        () ->
            AuditReportAccess.authorize(
                new SubjectContext(user().withIsAdmin(true), null), resource));
  }

  @Test
  void listingTheTypeDoesNotGrantAccessToOtherRequestersRows() {
    final SubjectContext requester = new SubjectContext(user(), null);
    assertTrue(
        RowDecisionGate.mayDiffer(
            requester, Entity.AUDIT_REPORT, List.of(MetadataOperation.VIEW_BASIC)));
    assertFalse(
        RowDecisionGate.mayDiffer(
            new SubjectContext(user().withIsAdmin(true), null),
            Entity.AUDIT_REPORT,
            List.of(MetadataOperation.VIEW_BASIC)));
    final ResourceContextInterface type = report(new AuditReport());
    when(type.isEntityTypeLevel()).thenReturn(true);
    assertDoesNotThrow(() -> AuditReportAccess.authorize(requester, type));

    // ListAccess must keep non-admin auditReport listings on per-row checks (even if policy rules
    // grant unconditional ViewBasic/ViewAll), while admins still short-circuit to AllRows.
    final CallerScope nonAdminScope =
        ListAccess.forCaller(requester, Entity.AUDIT_REPORT, List.of(MetadataOperation.VIEW_BASIC));
    assertFalse(nonAdminScope.exact());
    final CallerScope adminScope =
        ListAccess.forCaller(
            new SubjectContext(user().withIsAdmin(true), null),
            Entity.AUDIT_REPORT,
            List.of(MetadataOperation.VIEW_BASIC));
    assertTrue(adminScope.exact());
  }

  @Test
  void defaultAuthorizerListScopeKeepsUnconditionalViewAllCallerOnPerRowAuditReportChecks() {
    final User caller = user();
    final User otherUser = user();
    final CompiledRule allowAll =
        new CompiledRule(
            new Rule()
                .withName("allow-all")
                .withEffect(Rule.Effect.ALLOW)
                .withResources(List.of(Entity.ALL_RESOURCES))
                .withOperations(List.of(MetadataOperation.VIEW_ALL)));
    final SubjectContext.PolicyContext policy = mock(SubjectContext.PolicyContext.class);
    when(policy.getEntityType()).thenReturn(Entity.ROLE);
    when(policy.getEntityName()).thenReturn("BroadViewer");
    when(policy.getRules()).thenReturn(List.of(allowAll));

    final SubjectContext subject = mock(SubjectContext.class);
    when(subject.isAdmin()).thenReturn(false);
    when(subject.user()).thenReturn(caller);
    when(subject.getPolicies(any())).thenAnswer(invocation -> List.of(policy).iterator());

    final SecurityContext securityContext = mock(SecurityContext.class);
    final Principal principal = () -> caller.getName();
    when(securityContext.getUserPrincipal()).thenReturn(principal);

    try (MockedStatic<SubjectContext> subjectStatic = Mockito.mockStatic(SubjectContext.class)) {
      subjectStatic
          .when(() -> SubjectContext.getSubjectContext(caller.getName()))
          .thenReturn(subject);

      final DefaultAuthorizer authorizer = new DefaultAuthorizer();
      final CallerScope scope =
          authorizer.listScope(
              securityContext, Entity.AUDIT_REPORT, List.of(MetadataOperation.VIEW_BASIC));
      assertFalse(scope.exact(), "Non-admin auditReport listings must stay per-row checked");
    }

    // Per-row check retains only the caller's own report and rejects both another requester's
    // report and a legacy report without a requester.
    final AuditReport ownReport =
        new AuditReport()
            .withId(UUID.randomUUID())
            .withRequestedBy(new EntityReference().withId(caller.getId()).withType(Entity.USER));
    final AuditReport otherReport =
        new AuditReport()
            .withId(UUID.randomUUID())
            .withRequestedBy(new EntityReference().withId(otherUser.getId()).withType(Entity.USER));
    final AuditReport legacyReport = new AuditReport().withId(UUID.randomUUID());

    final List<AuditReport> visible =
        List.of(ownReport, otherReport, legacyReport).stream()
            .filter(
                candidate -> {
                  try {
                    AuditReportAccess.authorize(subject, report(candidate));
                    return true;
                  } catch (AuthorizationException denied) {
                    return false;
                  }
                })
            .toList();
    assertEquals(List.of(ownReport), visible);
  }

  private static ResourceContextInterface report(final AuditReport report) {
    final ResourceContextInterface resource = mock(ResourceContextInterface.class);
    when(resource.getResource()).thenReturn(Entity.AUDIT_REPORT);
    when(resource.getEntity()).thenAnswer(invocation -> report);
    return resource;
  }

  private static User user() {
    return new User()
        .withId(UUID.randomUUID())
        .withName("reader")
        .withIsAdmin(false)
        .withIsBot(false);
  }
}
