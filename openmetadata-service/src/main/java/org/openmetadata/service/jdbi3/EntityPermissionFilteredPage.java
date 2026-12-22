package org.openmetadata.service.jdbi3;

import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.jdbi3.EntityDAO.PermissionKey;
import org.openmetadata.service.jdbi3.EntityDAO.PermissionScan;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/**
 * Registry pages carry an exact readable total, including requests with a cursor or a zero limit.
 * When SQL selects a superset, a readable row anywhere in it contributes to that total. Each
 * request therefore authorizes every candidate, retaining one batch and the requested page keys
 * (ADR:2026-12-10-registry-list-totals-count-authorized-rows).
 */
public final class EntityPermissionFilteredPage<T extends EntityInterface<?>> {
  private static final int BATCH_SIZE = 256;
  private final EntityRepository<T> repository;
  private final ListFilter filter;
  private final int limit;
  private final Function<List<EntityReference>, Set<UUID>> visible;

  public EntityPermissionFilteredPage(
      EntityRepository<T> repository,
      ListFilter filter,
      int limit,
      Function<List<EntityReference>, Set<UUID>> visible) {
    this.repository = repository;
    this.filter = filter;
    this.limit = limit;
    this.visible = visible;
  }

  public ResultList<T> read(UriInfo uri, Fields fields, String before, String after) {
    final boolean backwards = before != null;
    final String cursor = backwards ? before : after;
    final String decoded = cursor == null ? "" : RestUtil.decodeCursor(cursor);
    final Map<String, String> pivot = repository.parseCursorMap(decoded);
    final Window window = new Window(limit, backwards);
    scan(
        window,
        new PermissionScan(
            FullyQualifiedName.unquoteName(pivot.get("name")),
            pivot.get("id"),
            backwards,
            BATCH_SIZE));
    final var rows = hydrate(uri, fields, window.keys);
    String previous = null;
    String next = null;
    if (!rows.isEmpty()) {
      previous = window.before() ? repository.getCursorValue(rows.getFirst(), filter) : null;
      next = window.after() ? repository.getCursorValue(rows.getLast(), filter) : null;
    } else if (limit > 0 && window.total > 0 && cursor != null) {
      previous = backwards ? null : decoded;
      next = backwards ? decoded : null;
    }
    return new ResultList<>(rows, previous, next, window.total);
  }

  private void scan(Window window, PermissionScan scan) {
    PermissionKey last = new PermissionKey("", "", false);
    final var dao = repository.getDao();
    final String table = dao.getTableName();
    final String condition = filter.getConditionForEntity(table);
    List<PermissionKey> batch;
    do {
      batch = dao.listPermissionKeys(table, condition, filter.getQueryParams(), scan, last);
      if (!batch.isEmpty()) {
        retainVisible(window, batch);
        last = batch.getLast();
      }
    } while (batch.size() == BATCH_SIZE);
  }

  private void retainVisible(Window window, List<PermissionKey> batch) {
    final String type = repository.getEntityType();
    final Set<UUID> permitted =
        visible.apply(
            batch.stream()
                .map(key -> new EntityReference().withType(type).withId(UUID.fromString(key.id())))
                .toList());
    batch.stream()
        .filter(key -> permitted.contains(UUID.fromString(key.id())))
        .forEach(window::accept);
  }

  private List<T> hydrate(UriInfo uri, Fields fields, Deque<PermissionKey> keys) {
    final List<UUID> ids = keys.stream().map(key -> UUID.fromString(key.id())).toList();
    final Map<UUID, T> byId = new HashMap<>();
    if (!ids.isEmpty()) {
      final List<T> rows = repository.find(ids, filter.getInclude());
      repository.setFieldsInBulk(fields, rows, filter);
      rows.forEach(row -> byId.put(row.getId(), repository.withHref(uri, row)));
    }
    return ids.stream()
        .map(byId::get)
        .filter(Objects::nonNull)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private static final class Window {
    private final int limit;
    private final boolean backwards;
    private final Deque<PermissionKey> keys = new ArrayDeque<>();
    private int total;
    private int inRange;

    Window(int limit, boolean backwards) {
      this.limit = limit;
      this.backwards = backwards;
    }

    void accept(PermissionKey key) {
      total++;
      if (key.inPageRange()) {
        inRange++;
        if (backwards && limit > 0 && keys.size() == limit) {
          keys.removeFirst();
        }
        if (keys.size() < limit) {
          keys.addLast(key);
        }
      }
    }

    boolean before() {
      return backwards ? inRange > limit : total > inRange;
    }

    boolean after() {
      return backwards ? total > inRange : inRange > limit;
    }
  }
}
