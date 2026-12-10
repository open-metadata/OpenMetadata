package org.openmetadata.mcp.tools;

import static org.openmetadata.schema.type.MetadataOperation.VIEW_BASIC;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TestDefinitionRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.EntityTypeAccess;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.util.ListCursors;
import org.openmetadata.service.util.RestUtil;

/**
 * Pages of test definitions as the caller may read them, read as the REST listing reads them
 * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies). The query applies the caller's
 * list scope. When that scope does not decide every row, each row is checked as reading it by name
 * checks it, the page is refilled from the pages that follow, its total is left out and its cursors
 * are sealed: a cursor names the row it points at, which may be one the caller may not read.
 */
final class ReadableTestDefinitions {
  private static final List<MetadataOperation> READ = List.of(VIEW_BASIC);

  /** Pages read to fill one page, the first included, as the REST listing reads them. */
  private static final int MAX_PAGE_READS = 5;

  /** Rows scanned for one page before it comes back short, as the REST listing scans them. */
  private static final int MAX_ROWS_SCANNED = 1000;

  private final TestDefinitionRepository repository;
  private final Authorizer authorizer;
  private final CatalogSecurityContext securityContext;
  private final CallerScope scope;
  private final ListFilter filter;

  ReadableTestDefinitions(
      Authorizer authorizer, CatalogSecurityContext securityContext, ListFilter filter) {
    this.repository = (TestDefinitionRepository) Entity.getEntityRepository(Entity.TEST_DEFINITION);
    this.authorizer = authorizer;
    this.securityContext = securityContext;
    this.scope = authorizer.listScope(securityContext, Entity.TEST_DEFINITION, READ);
    this.filter = filter.withAccessScope(scope);
  }

  /**
   * Refuses a caller who may read no test definition. A scope that allows some row authorizes the
   * listing itself; otherwise the check on the type admits a caller whose view depends on the row,
   * whose rows are then each checked.
   */
  void authorize() {
    if (!scope.authorizesListing(READ)) {
      EntityTypeAccess.authorizeSomeEntities(
          authorizer, securityContext, Entity.TEST_DEFINITION, VIEW_BASIC);
    }
  }

  /** Up to {@code limit} readable rows after {@code after}, a plain or a sealed cursor. */
  ResultList<TestDefinition> page(int limit, String after) {
    String plainAfter = ListCursors.unseal(after);
    return scope.exact() ? read(limit, plainAfter) : readablePage(limit, plainAfter);
  }

  private ResultList<TestDefinition> read(int limit, String after) {
    return repository.listAfter(null, repository.getFields("*"), filter, limit, after);
  }

  private ResultList<TestDefinition> readablePage(int limit, String after) {
    ResultList<TestDefinition> first = read(limit, after);
    Refill refill = new Refill(limit);
    ResultList<TestDefinition> last = refill.add(first);
    while (refill.wantsMore(last)) {
      last = refill.add(read(limit, last.getPaging().getAfter()));
    }
    return sealedPage(refill.kept(), first, last, limit);
  }

  /**
   * The kept rows with sealed cursors. A page trimmed to {@code limit} continues after its last
   * row; a first page keeps no cursor back, so a client does not offer a page that would be empty.
   */
  private ResultList<TestDefinition> sealedPage(
      List<TestDefinition> kept,
      ResultList<TestDefinition> first,
      ResultList<TestDefinition> last,
      int limit) {
    List<TestDefinition> rows = kept.size() > limit ? kept.subList(0, limit) : kept;
    String onward = kept.size() > limit ? cursorOf(rows.getLast()) : last.getPaging().getAfter();
    String back = first.getPaging().getBefore();
    String before = back == null || rows.isEmpty() ? back : cursorOf(rows.getFirst());
    ResultList<TestDefinition> page = new ResultList<>(new ArrayList<>(rows));
    page.setPaging(
        new Paging().withBefore(ListCursors.seal(before)).withAfter(ListCursors.seal(onward)));
    return page;
  }

  private String cursorOf(TestDefinition row) {
    return RestUtil.encodeCursor(repository.getCursorValue(row, filter));
  }

  private List<TestDefinition> readable(List<TestDefinition> rows) {
    return new ViewPermissionFilter(authorizer)
        .retainPermitted(securityContext, Entity.TEST_DEFINITION, repository, rows, READ);
  }

  /** The readable rows gathered across the pages read for one page, and what reading them cost. */
  private final class Refill {
    private final int limit;
    private final List<TestDefinition> kept = new ArrayList<>();
    private int reads;
    private int scanned;

    private Refill(int limit) {
      this.limit = limit;
    }

    private ResultList<TestDefinition> add(ResultList<TestDefinition> read) {
      kept.addAll(readable(read.getData()));
      reads++;
      scanned += read.getData().size();
      return read;
    }

    private boolean wantsMore(ResultList<TestDefinition> last) {
      return kept.size() < limit
          && last.getPaging().getAfter() != null
          && reads < MAX_PAGE_READS
          && scanned < MAX_ROWS_SCANNED;
    }

    private List<TestDefinition> kept() {
      return kept;
    }
  }
}
