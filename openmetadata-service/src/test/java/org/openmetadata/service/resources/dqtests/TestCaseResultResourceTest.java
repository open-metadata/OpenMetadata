package org.openmetadata.service.resources.dqtests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseResultRepository;
import org.openmetadata.service.resources.dqtests.TestCaseResultResource.ResultSearch;
import org.openmetadata.service.resources.dqtests.TestCaseRowAuthorization.PageWindow;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.util.EntityUtil;

class TestCaseResultResourceTest {
  private static final String FOREIGN_FQN = "svc.db.sch.foreign_tbl.tc";
  private static final String OWN_FQN = "svc.db.sch.own_tbl.tc";

  @Test
  void listReadableResultsHydratesFieldsOnlyForReturnedPage() throws IOException {
    final TestCaseResult foreign = new TestCaseResult().withTestCaseFQN(FOREIGN_FQN);
    final TestCaseResult own = new TestCaseResult().withTestCaseFQN(OWN_FQN);
    final ResultList<TestCaseResult> candidates = new ResultList<>(List.of(foreign, own), 0, 10, 2);
    final TestCaseResultRepository repository = mock(TestCaseResultRepository.class);
    when(repository.listFromSearchWithOffset(
            eq(EntityUtil.Fields.EMPTY_FIELDS), any(), anyInt(), eq(0), any(), any(), any(), any()))
        .thenReturn(candidates);
    when(repository.listLatestFromSearch(
            eq(EntityUtil.Fields.EMPTY_FIELDS),
            any(),
            eq(TestCaseResultRepository.LATEST_PER_TEST_CASE),
            any(),
            anyInt(),
            eq(0),
            any(),
            any(),
            any()))
        .thenReturn(candidates);

    final SecurityContext caller = securityContext("alice");
    final Authorizer authorizer = mock(Authorizer.class);
    final List<AuthRequest> allowed = requestsFor(OWN_FQN);
    final List<AuthRequest> denied = requestsFor(FOREIGN_FQN);
    doThrow(new PolicyDeniedException("Outside domain"))
        .when(authorizer)
        .authorizeRequests(caller, denied, AuthorizationLogic.ANY);

    final TestCaseRowAuthorization rows =
        new TestCaseRowAuthorization(
            authorizer, allowed, fqn -> FOREIGN_FQN.equals(fqn) ? denied : allowed);
    final SubjectContext subject = mock(SubjectContext.class);
    final TestCaseResultResource resource =
        new TestCaseResultResource(authorizer, repository, rows, ignored -> subject);

    final EntityUtil.Fields requestedFields = new EntityUtil.Fields(Set.of(Entity.TEST_CASE));
    final ResultList<TestCaseResult> flat =
        resource.listReadableResults(
            caller,
            new ResultSearch(requestedFields, new SearchListFilter(), false, null, null),
            new PageWindow(0, 1));
    assertEquals(List.of(own), flat.getData());
    assertEquals(1, flat.getPaging().getTotal());

    final ResultList<TestCaseResult> latest =
        resource.listReadableResults(
            caller,
            new ResultSearch(requestedFields, new SearchListFilter(), true, null, null),
            new PageWindow(0, 1));
    assertEquals(List.of(own), latest.getData());
    assertEquals(1, latest.getPaging().getTotal());

    final ResultList<TestCaseResult> countOnly =
        resource.listReadableResults(
            caller,
            new ResultSearch(requestedFields, new SearchListFilter(), false, null, null),
            new PageWindow(0, 0));
    assertEquals(List.of(), countOnly.getData());
    assertEquals(1, countOnly.getPaging().getTotal());

    verify(repository, times(2)).populateFields(List.of(own), requestedFields);
    verify(repository).populateFields(List.of(), requestedFields);
  }

  private static List<AuthRequest> requestsFor(final String name) {
    return List.of(
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.VIEW_ALL),
            TestCaseResourceContext.builder().name(name).build()));
  }

  private static SecurityContext securityContext(final String user) {
    final SecurityContext context = mock(SecurityContext.class);
    final Principal principal = () -> user;
    when(context.getUserPrincipal()).thenReturn(principal);
    return context;
  }
}
