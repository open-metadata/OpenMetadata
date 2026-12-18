package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_CASE_RESULT;
import static org.openmetadata.service.search.SearchIndexRetryQueue.failureReason;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TestCaseRepository;

/** Refreshes the domain copies on historical results after their test cases change domain. */
@Slf4j
final class TestCaseResultDomains {
  private static final String OPERATION = "refreshTestCaseResultDomains";
  private static final String TEST_CASE_ID = TEST_CASE + ".id";
  private static final int CASES_PER_BATCH = 250;
  private static final Set<String> SOURCES =
      Set.of(
          TEST_CASE,
          Entity.TABLE,
          Entity.DATABASE_SCHEMA,
          Entity.DATABASE,
          Entity.DATABASE_SERVICE);
  private static final String REPLACE_DOMAINS =
      """
      if (params.domains.equals(ctx._source.domains)
          && params.domains.equals(ctx._source.testCase.domains)) {
        ctx.op = 'noop';
      } else {
        ctx._source.domains = params.domains;
        ctx._source.testCase.domains = params.domains;
      }
      """;

  private TestCaseResultDomains() {}

  static void afterChange(final SearchRepository search, final EntityReference source) {
    if (SOURCES.contains(source.getType())) {
      search.deferIfFlushScopeActive(
          () -> refreshOrRetry(search, source),
          OPERATION,
          source.getId().toString(),
          source.getFullyQualifiedName(),
          source.getType());
    }
  }

  private static void refreshOrRetry(final SearchRepository search, final EntityReference source) {
    try {
      final List<String> indices =
          search.getWriteIndexNames(search.getIndexMapping(TEST_CASE_RESULT));
      if (TEST_CASE.equals(source.getType())) {
        refreshBatch(
            search,
            indices,
            List.of(Entity.getEntity(TEST_CASE, source.getId(), FIELD_DOMAINS, Include.ALL)));
      } else {
        refreshDescendants(search, indices, source);
      }
    } catch (IOException | RuntimeException e) {
      final ChangeDescription domainsChanged =
          new ChangeDescription()
              .withFieldsUpdated(List.of(new FieldChange().withName(FIELD_DOMAINS)));
      SearchIndexRetryQueue.enqueueWithPropagation(
          source, domainsChanged, failureReason(OPERATION, e));
      LOG.warn(
          "Could not refresh the test result domains for {} {}",
          source.getType(),
          source.getId(),
          e);
    }
  }

  private static void refreshDescendants(
      final SearchRepository search, final List<String> indices, final EntityReference source)
      throws IOException {
    final TestCaseRepository cases = (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
    final ListFilter filter = new ListFilter(Include.ALL);
    filter.addQueryParam("parent", sourceFqn(source));
    String after = null;
    do {
      final ResultList<TestCase> page =
          cases.listAfterKeyset(
              filter, CASES_PER_BATCH, after, 0, false, cases.getFields(FIELD_DOMAINS));
      refreshBatch(search, indices, page.getData());
      after = page.getPaging().getAfter();
    } while (after != null);
  }

  private static String sourceFqn(final EntityReference source) {
    return nullOrEmpty(source.getFullyQualifiedName())
        ? Entity.getEntityReference(source, Include.ALL).getFullyQualifiedName()
        : source.getFullyQualifiedName();
  }

  private static void refreshBatch(
      final SearchRepository search, final List<String> indices, final List<TestCase> cases)
      throws IOException {
    // Load the effective domains from the test case because a descendant can override its parent.
    final Map<List<EntityReference>, List<String>> idsByDomains = new LinkedHashMap<>();
    for (final TestCase testCase : cases) {
      idsByDomains
          .computeIfAbsent(listOrEmpty(testCase.getDomains()), ignored -> new ArrayList<>())
          .add(testCase.getId().toString());
    }
    for (final Map.Entry<List<EntityReference>, List<String>> entry : idsByDomains.entrySet()) {
      search
          .getSearchClient()
          .updateChildren(
              indices,
              TEST_CASE_ID,
              entry.getValue(),
              new ImmutablePair<>(REPLACE_DOMAINS, Map.of(FIELD_DOMAINS, entry.getKey())));
    }
  }
}
