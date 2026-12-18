package org.openmetadata.service.resources.dqtests;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;

/**
 * Keeps the rows of a test case result or incident listing that their item endpoint would return.
 * Such a listing is authorized with no test case in scope, which a condition on the test case, such
 * as hasDomain(), cannot refuse, so each row is checked as its item endpoint checks it
 * (ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read).
 */
final class TestCaseRowAuthorization {
  private static final int MAX_CACHED_DECISIONS = 1_000;

  private record Grant(String resource, List<MetadataOperation> operations) {}

  record PageWindow(int offset, int limit) {
    PageWindow {
      if (offset < 0 || limit < 0) {
        throw new IllegalArgumentException("The page offset and limit must be non-negative");
      }
    }

    long endOffset() {
      return (long) offset + limit;
    }
  }

  record VisiblePage<R>(List<R> data, int total) {}

  /** The contexts a test case's results and incidents are authorized on. */
  record TestCaseContexts(
      ResourceContextInterface testCase, ResourceContextInterface testedEntity) {
    static TestCaseContexts of(String testCaseFQN) {
      TestCase testCase = Entity.getEntityByName(Entity.TEST_CASE, testCaseFQN, "", Include.ALL);
      return new TestCaseContexts(
          TestCaseResourceContext.builder().name(testCase.getFullyQualifiedName()).build(),
          TestCaseResourceContext.builder()
              .entityLink(MessageParser.EntityLink.parse(testCase.getEntityLink()))
              .build());
    }
  }

  private final ViewPermissionFilter viewPermissionFilter;
  private final List<Grant> grants;
  private final Function<String, List<AuthRequest>> requestsForTestCase;

  /**
   * @param unscopedRequests the item endpoint's requests with no resource, read only for the
   *     resources and operations a row can be granted on
   * @param requestsForTestCase the item endpoint's requests for the test case a row belongs to
   */
  TestCaseRowAuthorization(
      Authorizer authorizer,
      List<AuthRequest> unscopedRequests,
      Function<String, List<AuthRequest>> requestsForTestCase) {
    this.viewPermissionFilter = new ViewPermissionFilter(authorizer);
    this.grants =
        unscopedRequests.stream()
            .map(AuthRequest::operationContext)
            .map(
                operation ->
                    new Grant(operation.getResource(), List.copyOf(operation.getOperations(null))))
            .toList();
    this.requestsForTestCase = requestsForTestCase;
  }

  /**
   * Apply the caller's offset to readable rows. The first batch provides the bounded count, and
   * later batches are read when needed to fill the page or confirm that another readable row
   * exists. The count is a lower bound if the scan stops before exhausting the listing.
   */
  <R> VisiblePage<R> readablePage(
      final SecurityContext securityContext,
      final PageWindow window,
      final Function<R, String> testCaseFqn,
      final Function<String, ResultList<R>> readBatch) {
    final Predicate<R> canRead = readableRows(securityContext, testCaseFqn);
    final List<R> data = new ArrayList<>();
    int total = 0;
    String cursor = null;
    do {
      final ResultList<R> batch = readBatch.apply(cursor);
      total = collectReadableRows(batch.getData(), window, canRead, data, total);
      cursor = batch.getPaging().getAfter();
    } while (cursor != null && window.limit() > 0 && total <= window.endOffset());
    return new VisiblePage<>(List.copyOf(data), total);
  }

  private static <R> int collectReadableRows(
      final List<R> rows,
      final PageWindow window,
      final Predicate<R> canRead,
      final List<R> data,
      final int previouslyReadable) {
    int total = previouslyReadable;
    for (final R row : rows) {
      if (canRead.test(row)) {
        if (total >= window.offset() && total < window.endOffset()) {
          data.add(row);
        }
        total++;
      }
    }
    return total;
  }

  private <R> Predicate<R> readableRows(
      final SecurityContext securityContext, final Function<R, String> testCaseFqn) {
    final Cache<String, Boolean> decisions =
        Caffeine.newBuilder().maximumSize(MAX_CACHED_DECISIONS).build();
    return row -> {
      final String fqn = testCaseFqn.apply(row);
      return !nullOrEmpty(fqn)
          && Boolean.TRUE.equals(decisions.get(fqn, key -> canRead(securityContext, key)));
    };
  }

  private boolean canRead(final SecurityContext securityContext, final String testCaseFqn) {
    return !nullOrEmpty(testCaseFqn)
        && viewPermissionFilter.isPermittedAny(
            securityContext, () -> requestsForTestCase.apply(testCaseFqn));
  }

  /** The row if its item endpoint would return it, otherwise null. */
  <R> R readableOrNull(
      final SecurityContext securityContext, final R row, final Function<R, String> testCaseFqn) {
    return row != null
            && (!rowsMayDiffer(securityContext) || canRead(securityContext, testCaseFqn.apply(row)))
        ? row
        : null;
  }

  /**
   * Whether some row could be refused. {@code AuthorizationLogic.ANY} refuses a row on an explicit
   * deny of any one of its grants, so a grant that may be refused is enough to check the rows.
   */
  boolean rowsMayDiffer(final SecurityContext securityContext) {
    final SubjectContext subject = getSubjectContext(securityContext);
    return grants.stream()
        .anyMatch(
            grant -> RowDecisionGate.mayDiffer(subject, grant.resource(), grant.operations()));
  }
}
