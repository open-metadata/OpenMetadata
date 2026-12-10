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
 * Pages of test definitions as the caller may read them
 * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies). The query
 * applies the caller's list scope. When that scope does not decide every row, each row is checked
 * as reading it by name checks it, and what a page says depends only on the rows the caller may
 * read: rows are read until one past the page is readable or the list ends, the next cursor points
 * at the last row returned, and the total is left out
 * (ADR:2026-12-10-ai-context-search-admits-callers-whose-view-is-conditioned-on-the-item).
 */
final class ReadableTestDefinitions {
  private static final List<MetadataOperation> READ = List.of(VIEW_BASIC);

  /** Rows read per query while a page is filled; a page holds at most 50. */
  private static final int ROWS_PER_READ = 100;

  /** Rows scanned for one page before the call is refused rather than answered short. */
  static final int MAX_ROWS_SCANNED = 10_000;

  static final String INVALID_CURSOR = "Invalid paging cursor";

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

  /** Up to {@code limit} readable rows after {@code after}, a cursor this tool returned. */
  ResultList<TestDefinition> page(int limit, String after) {
    return scope.exact()
        ? read(limit, ListCursors.unseal(after))
        : readablePage(limit, checkedPosition(after));
  }

  /**
   * Where a checked listing starts: its first row for no cursor or a blank one. When cursors are
   * sealed here, a plain cursor is refused.
   */
  private static String checkedPosition(String after) {
    String position = after == null || after.isBlank() ? null : after;
    if (position != null && ListCursors.sealsCursors() && !ListCursors.isSealed(position)) {
      throw new IllegalArgumentException(INVALID_CURSOR);
    }
    return ListCursors.unseal(position);
  }

  private ResultList<TestDefinition> read(int limit, String after) {
    return repository.listAfter(null, repository.getFields("*"), filter, limit, after);
  }

  private ResultList<TestDefinition> readablePage(int limit, String after) {
    Readable readable = new Readable(limit);
    ResultList<TestDefinition> last = readable.add(read(ROWS_PER_READ, after));
    while (readable.needsAnotherRead(last)) {
      last = readable.add(read(ROWS_PER_READ, last.getPaging().getAfter()));
    }
    return readable.page();
  }

  private String cursorOf(TestDefinition row) {
    return RestUtil.encodeCursor(repository.getCursorValue(row, filter));
  }

  private List<TestDefinition> readableRows(List<TestDefinition> rows) {
    return new ViewPermissionFilter(authorizer)
        .retainPermitted(securityContext, Entity.TEST_DEFINITION, repository, rows, READ);
  }

  /** The readable rows gathered for one page: one more than it holds, to know if more follow. */
  private final class Readable {
    private final int limit;
    private final List<TestDefinition> rows = new ArrayList<>();
    private int scanned;

    private Readable(int limit) {
      this.limit = limit;
    }

    private ResultList<TestDefinition> add(ResultList<TestDefinition> read) {
      rows.addAll(readableRows(read.getData()));
      scanned += read.getData().size();
      return read;
    }

    /** Whether the page lacks a row past its end and the list goes on; refused past the cap. */
    private boolean needsAnotherRead(ResultList<TestDefinition> last) {
      boolean needed = rows.size() <= limit && last.getPaging().getAfter() != null;
      if (needed && scanned >= MAX_ROWS_SCANNED) {
        throw new IllegalArgumentException(
            "Too many test definitions to page through; narrow the listing by entityType or"
                + " testPlatform");
      }
      return needed;
    }

    /**
     * The page: its rows, and a next cursor at its last row when a readable row follows. It has no
     * cursor back, which this tool does not page by.
     */
    private ResultList<TestDefinition> page() {
      boolean hasMore = rows.size() > limit;
      List<TestDefinition> returned = hasMore ? rows.subList(0, limit) : rows;
      String onward = hasMore ? cursorOf(returned.getLast()) : null;
      ResultList<TestDefinition> page = new ResultList<>(new ArrayList<>(returned));
      page.setPaging(new Paging().withAfter(ListCursors.seal(onward)));
      return page;
    }
  }
}
