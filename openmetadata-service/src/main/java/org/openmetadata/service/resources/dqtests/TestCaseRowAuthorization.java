package org.openmetadata.service.resources.dqtests;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getOffset;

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
  }

  record ScanPosition(int rowOffset, int readableBefore, int requestedOffset) {
    ScanPosition {
      if (rowOffset < 0
          || readableBefore < 0
          || readableBefore > rowOffset
          || requestedOffset < readableBefore) {
        throw new IllegalArgumentException("Invalid incident paging cursor");
      }
    }

    static ScanPosition start(final int requestedOffset) {
      return new ScanPosition(0, 0, requestedOffset);
    }
  }

  record VisiblePage<R>(List<R> data, int total, ScanPosition next) {}

  /** The contexts a test case's results and incidents are authorized on. */
  record TestCaseContexts(
      ResourceContextInterface testCase, ResourceContextInterface testedEntity) {
    static TestCaseContexts of(final String testCaseFQN) {
      final TestCase testCase =
          Entity.getEntityByName(Entity.TEST_CASE, testCaseFQN, "", Include.ALL);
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
      final Authorizer authorizer,
      final List<AuthRequest> unscopedRequests,
      final Function<String, List<AuthRequest>> requestsForTestCase) {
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
   * Apply the caller's offset to readable rows within one candidate batch. A continuation starts
   * at the first unread readable row or at the next candidate batch. Even an empty page can have
   * a continuation. The total is a lower bound until the candidate listing is exhausted.
   */
  <R> VisiblePage<R> readablePage(
      final SecurityContext securityContext,
      final ScanPosition start,
      final int limit,
      final Function<R, String> testCaseFqn,
      final ResultList<R> batch) {
    final Predicate<R> canRead = readableRows(securityContext, testCaseFqn);
    final List<R> data = new ArrayList<>();
    final long endOffset = (long) start.requestedOffset() + limit;
    int total = start.readableBefore();
    int rowOffset = start.rowOffset();
    ScanPosition next = null;
    for (final R row : batch.getData()) {
      if (canRead.test(row)) {
        if (total >= start.requestedOffset() && total < endOffset) {
          data.add(row);
        } else if (limit > 0 && total >= endOffset && next == null) {
          next = new ScanPosition(rowOffset, total, total);
        }
        total++;
      }
      rowOffset++;
    }
    if (limit > 0 && next == null && batch.getPaging().getAfter() != null) {
      next =
          new ScanPosition(
              getOffset(batch.getPaging().getAfter()),
              total,
              Math.max(start.requestedOffset(), total));
    }
    return new VisiblePage<>(List.copyOf(data), total, next);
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
