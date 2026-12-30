package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_CASE_RESULT;
import static org.openmetadata.service.jdbi3.TestCaseResultRepository.TESTCASE_RESULT_EXTENSION;
import static org.openmetadata.service.search.SearchIndexRetryQueue.failureReason;

import com.fasterxml.jackson.core.type.TypeReference;
import com.google.common.collect.Lists;
import java.io.IOException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.TestCaseResultTimeSeriesDAO.ResultId;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.search.indexes.TestCaseResultIndex;

/**
 * Reconciles the domains copied onto results when the tested table or test case changes.
 */
@Slf4j
final class TestCaseResultDomains {
  private static final String OPERATION = "refreshTestCaseResultDomains";
  private static final TypeReference<List<EntityReference>> DOMAIN_REFS = new TypeReference<>() {};
  private static final int CASES_PER_BATCH = 250;
  private static final int RESULTS_PER_BATCH = 500;
  private static final Set<String> SOURCES =
      Set.of(
          TEST_CASE,
          Entity.TABLE,
          Entity.DATABASE_SCHEMA,
          Entity.DATABASE,
          Entity.DATABASE_SERVICE);
  private static final String REPLACE_SCOPE =
      """
      def testCase = ctx._source.testCase;
      def scope = testCase instanceof Map && testCase.id != null ? params.byCase[testCase.id] : null;
      if (scope == null) {
        ctx.op = 'noop';
      } else {
        boolean changed = false;
        if (!scope.table.equals(ctx._source.domains)
            || !scope.testCase.equals(testCase.domains)
            || !scope.entityFQN.equals(testCase.entityFQN)
            || !scope.entityLink.equals(testCase.entityLink)) {
          ctx._source.domains = scope.table;
          testCase.domains = scope.testCase;
          testCase.entityFQN = scope.entityFQN;
          testCase.entityLink = scope.entityLink;
          changed = true;
        }
        for (def key : params.parentFields) {
          def value = scope.parents[key];
          def previous = ctx._source[key];
          if (value == null ? previous != null : !value.equals(previous)) {
            if (value == null) {
              ctx._source.remove(key);
            } else {
              ctx._source[key] = value;
            }
            changed = true;
          }
        }
        if (!changed) {
          ctx.op = 'noop';
        }
      }
      """;

  private TestCaseResultDomains() {}

  private record Scope(
      List<EntityReference> table,
      List<EntityReference> testCase,
      String testCaseFqn,
      String entityFQN,
      String entityLink,
      Map<String, Object> parents) {
    boolean matches(Map<String, Object> document, Map<String, Object> embeddedCase) {
      return sameDomainScope(table, document.get(FIELD_DOMAINS))
          && sameDomainScope(testCase, embeddedCase.get(FIELD_DOMAINS))
          && entityFQN.equals(embeddedCase.get("entityFQN"))
          && entityLink.equals(embeddedCase.get("entityLink"));
    }

    private static boolean sameDomainScope(List<EntityReference> current, Object indexed) {
      final List<EntityReference> written = sorted(JsonUtils.convertValue(indexed, DOMAIN_REFS));
      return current.size() == written.size()
          && IntStream.range(0, current.size())
              .allMatch(
                  i ->
                      current.get(i).getId().equals(written.get(i).getId())
                          && Objects.equals(
                              current.get(i).getFullyQualifiedName(),
                              written.get(i).getFullyQualifiedName()));
    }
  }

  static boolean isSource(final String type) {
    return SOURCES.contains(type);
  }

  static void afterChange(final SearchRepository search, final EntityReference source) {
    if (isSource(source.getType())) {
      search.deferIfFlushScopeActive(
          () -> {
            if (isAncestor(source)) {
              enqueue(List.of(source), OPERATION + ": pending ancestor domain change");
            } else {
              refreshOrRetry(search, source);
            }
          },
          OPERATION,
          source.getId().toString(),
          source.getFullyQualifiedName(),
          source.getType());
    }
  }

  static void afterDomainChange(final SearchRepository search, final List<EntityReference> assets) {
    final List<EntityReference> sources =
        assets.stream().filter(asset -> isSource(asset.getType())).toList();
    for (final List<EntityReference> batch : Lists.partition(sources, CASES_PER_BATCH)) {
      final EntityReference first = batch.getFirst();
      search.deferIfFlushScopeActive(
          () -> enqueue(batch, OPERATION + ": pending domain change"),
          OPERATION,
          first.getId().toString(),
          first.getFullyQualifiedName(),
          first.getType());
    }
  }

  private static void refreshOrRetry(final SearchRepository search, final EntityReference source) {
    try {
      refresh(search, source);
    } catch (IOException | RuntimeException e) {
      retry(source, e);
    }
  }

  private static void retry(final EntityReference source, final Exception failure) {
    enqueue(List.of(source), failureReason(OPERATION, failure));
    LOG.warn(
        "Could not refresh the test result domains for {} {}",
        source.getType(),
        source.getId(),
        failure);
  }

  private static void enqueue(final List<EntityReference> sources, final String reason) {
    try {
      TestCaseResultScopeRefreshJob.enqueue(sources);
    } catch (RuntimeException e) {
      final ChangeDescription domainsChanged =
          new ChangeDescription()
              .withFieldsUpdated(List.of(new FieldChange().withName(FIELD_DOMAINS)));
      sources.forEach(
          source -> SearchIndexRetryQueue.enqueueWithPropagation(source, domainsChanged, reason));
      LOG.warn("Could not queue result scope refresh for {} sources", sources.size(), e);
    }
  }

  private static boolean isAncestor(final EntityReference source) {
    return !TEST_CASE.equals(source.getType()) && !Entity.TABLE.equals(source.getType());
  }

  static void replay(final SearchRepository search, final EntityReference source)
      throws IOException {
    if (isAncestor(source)) {
      TestCaseResultScopeRefreshJob.enqueue(List.of(source));
    } else {
      refresh(search, source);
    }
  }

  static void refresh(final SearchRepository search, final EntityReference source)
      throws IOException {
    final TestCaseRepository cases = (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
    final List<String> indices = writeTargets(search);
    if (TEST_CASE.equals(source.getType())) {
      refreshIndices(search, indices);
      reconcile(search, cases, List.of(source.getId()), indices);
    } else {
      final String fqn = sourceFqn(source);
      if (!nullOrEmpty(fqn)) {
        // A test case keeps its own FQN when moved to a different table.
        final ListFilter filter =
            new ListFilter(Include.ALL)
                .addQueryParam("entityFQN", fqn)
                .addQueryParam("includeAllTests", true);
        reconcileCases(search, cases, filter, indices);
      }
    }
  }

  /** Reconcile after all backfill writes, before the staged copy starts serving searches. */
  static void beforePromotion(final SearchRepository search, final String stagedIndex)
      throws IOException {
    final TestCaseRepository cases = (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
    reconcileCases(search, cases, new ListFilter(Include.ALL), List.of(stagedIndex));
  }

  /**
   * A result write may finish after a move's update-by-query. Verify the projection after the
   * write and repair this result if the move has already committed.
   */
  static void afterResultWrite(
      final SearchRepository search, final String resultId, final Map<String, Object> document) {
    final Map<String, Object> embeddedCase = JsonUtils.getMap(document.get(TEST_CASE));
    final String caseId = embeddedCase.get("id").toString();
    final UUID testCaseId = UUID.fromString(caseId);
    try {
      final List<UUID> ids = List.of(testCaseId);
      final TestCaseRepository cases = (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
      final Scope scope = currentScopes(cases, ids, false).get(caseId);
      if (scope != null && !scope.matches(document, embeddedCase)) {
        final Map<String, Scope> current = currentScopes(cases, ids, true);
        final List<String> indices = writeTargets(search);
        refreshIndices(search, indices);
        write(search, indices, List.of(resultId), current);
        if (!current.equals(currentScopes(cases, ids, true))) {
          throw new IOException("Test result scope changed during indexing");
        }
      }
    } catch (IOException | RuntimeException e) {
      // The result was written already. Replay the case's access propagation from the database.
      retry(
          new EntityReference()
              .withType(TEST_CASE)
              .withId(testCaseId)
              .withFullyQualifiedName((String) embeddedCase.get("fullyQualifiedName")),
          e);
    }
  }

  private static void reconcileCases(
      final SearchRepository search,
      final TestCaseRepository cases,
      final ListFilter filter,
      final List<String> indices)
      throws IOException {
    String after = null;
    do {
      final ResultList<TestCase> page =
          cases.listAfterKeyset(filter, CASES_PER_BATCH, after, 0, false, cases.getFields(""));
      if (after == null && !page.getData().isEmpty()) {
        refreshIndices(search, indices);
      }
      reconcile(search, cases, page.getData().stream().map(TestCase::getId).toList(), indices);
      after = page.getPaging().getAfter();
    } while (after != null);
  }

  private static String sourceFqn(final EntityReference source) {
    String fqn = source.getFullyQualifiedName();
    if (nullOrEmpty(fqn)) {
      try {
        fqn = Entity.getEntityReference(source, Include.ALL).getFullyQualifiedName();
      } catch (EntityNotFoundException e) {
        LOG.debug("Result scope source {} was deleted before refresh", source.getId());
      }
    }
    return fqn;
  }

  private static void reconcile(
      final SearchRepository search,
      final TestCaseRepository cases,
      final List<UUID> ids,
      final List<String> indices)
      throws IOException {
    if (!ids.isEmpty()) {
      final Map<String, Scope> scopes = currentScopes(cases, ids, true);
      writeHistory(search, indices, scopes);
      // A newer change can finish propagating before this update-by-query finishes.
      final Map<String, Scope> current = currentScopes(cases, ids, true);
      if (!current.equals(scopes)) {
        writeHistory(search, indices, current);
        if (!current.equals(currentScopes(cases, ids, true))) {
          throw new IOException("Test result domains changed during propagation");
        }
      }
    }
  }

  private static Map<String, Scope> currentScopes(
      final TestCaseRepository cases, final List<UUID> ids, final boolean includeParents) {
    final String fields = includeParents ? FIELD_DOMAINS + ",testSuite,testSuites" : FIELD_DOMAINS;
    final List<TestCase> loaded = cases.get(null, ids, cases.getFields(fields), Include.ALL);
    final Map<String, Table> tables = cases.getLinkedTablesForResults(loaded, includeParents);
    final Map<String, Scope> byCase = new LinkedHashMap<>();
    for (final TestCase testCase : loaded) {
      final EntityLink link = EntityLink.parse(testCase.getEntityLink());
      final Table table = tables.get(link.getEntityFQN());
      if (table != null) {
        byCase.put(
            testCase.getId().toString(),
            new Scope(
                sorted(table.getDomains()),
                sorted(testCase.getDomains()),
                testCase.getFullyQualifiedName(),
                link.getFullyQualifiedFieldValue(),
                testCase.getEntityLink(),
                includeParents ? TestCaseResultIndex.parentFields(table, testCase) : Map.of()));
      }
    }
    return byCase;
  }

  private static List<EntityReference> sorted(final List<EntityReference> domains) {
    return listOrEmpty(domains).stream()
        .sorted(Comparator.comparing(EntityReference::getId))
        .toList();
  }

  private static List<String> writeTargets(final SearchRepository search) {
    return search.getWriteIndexNames(search.getIndexMapping(TEST_CASE_RESULT));
  }

  private static void refreshIndices(final SearchRepository search, final List<String> indices)
      throws IOException {
    // A staged copy disables scheduled refresh while it is being filled.
    for (final String index : indices) {
      search.getSearchClient().refreshIndex(index);
    }
  }

  private static void write(
      final SearchRepository search,
      final List<String> indices,
      final List<String> ids,
      final Map<String, Scope> scopes)
      throws IOException {
    if (!scopes.isEmpty() && !ids.isEmpty() && !indices.isEmpty()) {
      final Set<String> parentFields = scopes.values().iterator().next().parents().keySet();
      final Map<String, Object> parameters = Map.of("byCase", scopes, "parentFields", parentFields);
      final var updates = new ImmutablePair<>(REPLACE_SCOPE, parameters);
      search.getSearchClient().updateChildren(indices, "_id", ids, updates);
    }
  }

  private static void writeHistory(
      final SearchRepository search, final List<String> indices, final Map<String, Scope> scopes)
      throws IOException {
    if (!scopes.isEmpty() && !indices.isEmpty()) {
      final var dao = Entity.getCollectionDAO().testCaseResultTimeSeriesDao();
      final List<String> caseFqns = scopes.values().stream().map(Scope::testCaseFqn).toList();
      String afterHash = "";
      long afterTimestamp = 0;
      List<ResultId> page;
      do {
        page =
            dao.listResultIds(
                caseFqns, TESTCASE_RESULT_EXTENSION, afterHash, afterTimestamp, RESULTS_PER_BATCH);
        if (!page.isEmpty()) {
          write(search, indices, page.stream().map(ResultId::id).toList(), scopes);
          final ResultId last = page.getLast();
          afterHash = last.caseHash();
          afterTimestamp = last.timestamp();
        }
      } while (page.size() == RESULTS_PER_BATCH);
    }
  }
}
