package org.openmetadata.service.resources.dqtests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.dqtests.TestCaseRowAuthorization.ScanPosition;
import org.openmetadata.service.resources.dqtests.TestCaseRowAuthorization.VisiblePage;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;

class TestCaseRowAuthorizationTest {
  private static final String EXCLUDED = "excluded";
  private static final String FIRST = "first";
  private static final String SECOND = "second";
  private final SecurityContext caller = mock(SecurityContext.class);
  private final TestCaseRowAuthorization rows = scopedRows();

  @Test
  void continuesAcrossAnEmptyCandidateBatch() {
    final ResultList<String> first = new ResultList<>(List.of(EXCLUDED, EXCLUDED), null, "2", 4);
    final ResultList<String> last = new ResultList<>(List.of(EXCLUDED, SECOND), null, null, 4);
    final VisiblePage<String> empty =
        rows.readablePage(caller, ScanPosition.start(0), 1, Function.identity(), first);
    assertEquals(new VisiblePage<>(List.of(), 0, new ScanPosition(2, 0, 0)), empty);
    assertEquals(
        new VisiblePage<>(List.of(SECOND), 1, null),
        rows.readablePage(caller, empty.next(), 1, Function.identity(), last));
  }

  @Test
  void resumesAtTheFirstUnreadReadableRow() {
    final ResultList<String> candidates =
        new ResultList<>(List.of(FIRST, EXCLUDED, SECOND), null, null, 3);
    assertEquals(
        new VisiblePage<>(List.of(FIRST), 2, new ScanPosition(2, 1, 1)),
        rows.readablePage(caller, ScanPosition.start(0), 1, Function.identity(), candidates));
  }

  @Test
  void carriesForwardAnOffsetBeyondTheFirstScan() {
    final ResultList<String> candidates = new ResultList<>(List.of(FIRST, EXCLUDED), null, "2", 4);
    assertEquals(
        new VisiblePage<>(List.of(), 1, new ScanPosition(2, 1, 2)),
        rows.readablePage(caller, ScanPosition.start(2), 1, Function.identity(), candidates));
  }

  @Test
  void countOnlyUsesTheFirstCandidateBatch() {
    assertEquals(
        new VisiblePage<>(List.of(), 1, null),
        rows.readablePage(
            caller,
            ScanPosition.start(0),
            0,
            Function.identity(),
            new ResultList<>(List.of(FIRST, EXCLUDED), null, "2", 4)));
  }

  private TestCaseRowAuthorization scopedRows() {
    final Authorizer authorizer = mock(Authorizer.class);
    final List<AuthRequest> allowed = requestsFor(FIRST);
    final List<AuthRequest> excluded = requestsFor(EXCLUDED);
    doThrow(new PolicyDeniedException("Outside the caller's scope"))
        .when(authorizer)
        .authorizeRequests(caller, excluded, AuthorizationLogic.ANY);
    return new TestCaseRowAuthorization(
        authorizer, allowed, name -> EXCLUDED.equals(name) ? excluded : allowed);
  }

  private static List<AuthRequest> requestsFor(final String name) {
    return List.of(
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.VIEW_ALL),
            TestCaseResourceContext.builder().name(name).build()));
  }
}
