/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.projection;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Query;
import org.jdbi.v3.core.statement.Update;
import org.jdbi.v3.sqlobject.Handler;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.FqnPrefixRewrite;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.projection.EntityLocatorQuery.Source;
import org.openmetadata.service.util.JsonStorageUtils;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;

/**
 * Captures standard EntityDAO row writes on their actual SQL handle, including autocommit callers.
 * Registration is deliberately explicit until the remaining persistence families are covered.
 */
public final class EntityMutationCapture implements CaptureDecorator {
  private static final int CAPTURE_BATCH_SIZE = EntityLocatorQuery.PAGE_SIZE;
  private static final Map<String, Shape> SHAPES =
      Map.of(
          "insert",
          Shape.INSERT,
          "insertMany",
          Shape.INSERT_BATCH,
          "update",
          Shape.UPDATE,
          "updateMany",
          Shape.UPDATE_BATCH,
          "updateWithVersion",
          Shape.CONDITIONAL_UPDATE,
          "updateIfMatches",
          Shape.CONDITIONAL_UPDATE,
          "delete",
          Shape.DELETE,
          "deleteByIds",
          Shape.DELETE_BATCH);
  private static final String SAME_NAME_PREDICATE = " AND <nameHashColumn> = :nameHashColumnValue";

  /** Inserts declared on an entity DAO's own interface; each binds the row's id and json. */
  private static final Set<String> ROW_INSERTS =
      Set.of(
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#insertTask",
          "org.openmetadata.service.jdbi3.FeedDAOs$AnnouncementDAO#insertAnnouncement",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskFormSchemaDAO#insertTaskFormSchema");

  /**
   * Updates and deletes declared on an entity DAO's own interface, each on that DAO's table. The
   * rows they change are selected with their own predicate before they run.
   */
  private static final Set<String> ROW_CHANGES =
      Set.of(
          "org.openmetadata.service.jdbi3.AccessControlDAOs$PersonaDAO#unsetOtherDefaultPersonas",
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UserDAO#updateLastActivityTime",
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UserDAO#updateLastLoginTime",
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UserDAO#updateLastActivityTimeBulk",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$AuditReportDAO#claimQueued",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$AuditReportDAO#completeRunning",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$AuditReportDAO#failRunning",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$AuditReportDAO#requeueStaleRunning",
          "org.openmetadata.service.jdbi3.ClassificationTagDAOs$TagDAO#patchRecognizers",
          "org.openmetadata.service.jdbi3.DataAssetServiceDAOs$DatabaseDAO#removeDatabase",
          "org.openmetadata.service.jdbi3.DataAssetServiceDAOs$DatabaseSchemaDAO#removeBrokenDatabaseSchemas",
          "org.openmetadata.service.jdbi3.EntityDataDAOs$TableDAO#removeBrokenTables",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#updateTask",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#updateAboutFqnHash",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#repointAboutFqnHash",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#deleteAll",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#deleteByCreatorAndType",
          "org.openmetadata.service.jdbi3.KnowledgeAssetDAOs$ContextFileDAO#updateWithVersionAndTimestamp",
          "org.openmetadata.service.jdbi3.KnowledgeAssetDAOs$KnowledgePageDAO#updateWithVersionAndTimestamp",
          "org.openmetadata.service.jdbi3.KnowledgeAssetDAOs$KnowledgePageDAO#updateFullyQualifiedName",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$ContextMemoryDAO#updatePreservingUsage",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$ContextMemoryDAO#updateWithVersionAndTimestamp",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$ContextMemoryDAO#recordUsage",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$ContextMemoryDAO#recordOutcomes",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$DocStoreDAO#deleteEmailTemplates");

  private final ProjectionJournal journal;
  private final EntityLocatorQuery locators;
  private final ConnectionType dialect;
  private final Function<Class<?>, String> entityTypes;

  public EntityMutationCapture(
      final ProjectionJournal journal,
      final ConnectionType dialect,
      final Function<Class<?>, String> entityTypes) {
    this.journal = Objects.requireNonNull(journal);
    this.dialect = Objects.requireNonNull(dialect);
    this.entityTypes = Objects.requireNonNull(entityTypes);
    this.locators = new EntityLocatorQuery(dialect);
  }

  @Override
  public Handler decorateHandler(final Handler base, final Class<?> type, final Method method) {
    if (!EntityDAO.class.isAssignableFrom(type) || method.isDefault()) {
      return base;
    }
    if (method.getDeclaringClass() != EntityDAO.class) {
      final String key = CaptureWritePolicy.key(method);
      final Optional<String> sql =
          CapturePlans.get(this, method, "statement", () -> statement(method));
      if (sql.isPresent() && ROW_INSERTS.contains(key)) {
        return captureRowInsert(base, method);
      }
      if (sql.isPresent() && ROW_CHANGES.contains(key)) {
        return captureRowChanges(base, method, sql.get());
      }
      // A statement declared only for the other database fails on its own when called here.
      return sql.isEmpty() && (ROW_INSERTS.contains(key) || ROW_CHANGES.contains(key))
          ? base
          : CaptureWritePolicy.unsupportedWriteOrRead(base, method);
    }
    if (method.getName().equals("updateFqnInternal")) {
      return captureFqnRewrite(base);
    }
    final Shape shape = SHAPES.get(method.getName());
    if (shape == null) {
      return CaptureWritePolicy.unsupportedWriteOrRead(base, method);
    }
    return switch (shape) {
      case UPDATE, CONDITIONAL_UPDATE -> pointUpdate(base, method);
        // One statement applies all or nothing, so these need no savepoint of their own.
      case INSERT, DELETE -> capture(base, shape, CaptureTransaction::executeBuffered);
        // A batch can fail after some of its statements applied; its savepoint undoes them.
      case INSERT_BATCH, UPDATE_BATCH, DELETE_BATCH -> capture(
          base, shape, CaptureTransaction::execute);
    };
  }

  private Handler capture(
      final Handler base, final Shape shape, final CaptureTransaction.Boundary boundary) {
    return (target, arguments, supplier) ->
        boundary.run(
            supplier.getHandle(),
            handle -> {
              final List<EntityMutation> facts =
                  prepare(handle, (EntityDAO<?>) target, shape, arguments);
              final Object result = base.invoke(target, arguments, supplier);
              captureInPages(handle, facts);
              return result;
            });
  }

  /**
   * Most updates keep the entity's name. Adding the unchanged name hash to the statement's own
   * predicate proves that without reading the row first. Only a rename, a missing row or a failed
   * compare-and-swap falls back to the locked before-image read and the original statement.
   */
  private Handler pointUpdate(final Handler base, final Method method) {
    final String sameNameSql =
        CapturePlans.get(this, method, "sameName", () -> declaredSql(method) + SAME_NAME_PREDICATE);
    final SqlObjectBindings bindings = SqlObjectBindings.of(method);
    return (target, arguments, supplier) ->
        CaptureTransaction.executeBuffered(
            supplier.getHandle(),
            handle -> {
              final Source source = source((EntityDAO<?>) target);
              final Upsert upsert = upsert(arguments[3], arguments[4]);
              if (updatedWithSameName(handle, bindings, sameNameSql, arguments)) {
                journal.captureDeferred(
                    handle,
                    facts(source, List.of(upsert), Map.of(upsert.storageId(), upsert.fqn())));
                return method.getReturnType() == void.class ? null : 1;
              }
              final List<EntityMutation> facts =
                  prepareUpserts(handle, source, List.of(upsert), true);
              final Object result = base.invoke(target, arguments, supplier);
              if (!Integer.valueOf(0).equals(result)) {
                journal.captureDeferred(handle, facts);
              }
              return result;
            });
  }

  private Handler captureRowInsert(final Handler base, final Method method) {
    final int id = boundParameter(method, "id");
    final int json = boundParameter(method, "json");
    return (target, arguments, supplier) ->
        CaptureTransaction.executeBuffered(
            supplier.getHandle(),
            handle -> {
              final Object result = base.invoke(target, arguments, supplier);
              final Upsert upsert = upsert(arguments[id], arguments[json]);
              journal.captureDeferred(
                  handle, facts(source((EntityDAO<?>) target), List.of(upsert), Map.of()));
              return result;
            });
  }

  private Handler captureRowChanges(final Handler base, final Method method, final String sql) {
    final RowSelection selection =
        CapturePlans.get(this, method, "selection", () -> RowSelection.of(sql));
    final SqlObjectBindings bindings = SqlObjectBindings.of(method);
    final String query =
        CapturePlans.get(
            this,
            method,
            "query",
            () ->
                selection.query(
                    "id, " + EntityLocatorQuery.fqnExpression(dialect) + " AS fqn", "id"));
    return (target, arguments, supplier) ->
        CaptureTransaction.executeBuffered(
            supplier.getHandle(),
            handle -> {
              final Source source = source((EntityDAO<?>) target);
              if (!selection.table().equals(source.table())) {
                throw new IllegalStateException(
                    method + " changes " + selection.table() + ", not " + source.table());
              }
              final Query selected = handle.createQuery(query);
              bindings.apply(selected, arguments);
              final Map<UUID, String> before = new LinkedHashMap<>();
              selected
                  .map(
                      (row, context) ->
                          new SelectedRow(
                              UUID.fromString(row.getString("id")), row.getString("fqn")))
                  .forEach(row -> before.put(row.id(), row.fqn()));
              final Object result = base.invoke(target, arguments, supplier);
              captureInPages(handle, changedRows(handle, source, selection.delete(), before));
              return result;
            });
  }

  private List<EntityMutation> changedRows(
      final Handle handle,
      final Source source,
      final boolean delete,
      final Map<UUID, String> before) {
    final List<UUID> ids = List.copyOf(before.keySet());
    final Map<UUID, String> after = new LinkedHashMap<>();
    if (!delete) {
      for (int offset = 0; offset < ids.size(); offset += CAPTURE_BATCH_SIZE) {
        after.putAll(
            locators.readIds(
                handle,
                source,
                ids.subList(offset, Math.min(ids.size(), offset + CAPTURE_BATCH_SIZE)).stream()
                    .map(UUID::toString)
                    .toList(),
                false));
      }
    }
    final List<EntityMutation> facts = new ArrayList<>();
    for (final UUID id : ids) {
      final boolean present = after.containsKey(id);
      facts.add(
          new EntityMutation(
              1,
              source.type(),
              id,
              present ? EntityMutation.Operation.UPSERT : EntityMutation.Operation.DELETE,
              before.get(id),
              present ? after.get(id) : null));
    }
    return facts;
  }

  private static int boundParameter(final Method method, final String name) {
    final Parameter[] parameters = method.getParameters();
    for (int i = 0; i < parameters.length; i++) {
      final Bind bind = parameters[i].getAnnotation(Bind.class);
      final BindUUID uuid = parameters[i].getAnnotation(BindUUID.class);
      final BindJson json = parameters[i].getAnnotation(BindJson.class);
      if ((bind != null && bind.value().equals(name))
          || (uuid != null && uuid.value().equals(name))
          || (json != null && json.value().equals(name))) {
        return i;
      }
    }
    throw new IllegalArgumentException(method + " binds no :" + name);
  }

  private Optional<String> statement(final Method method) {
    final Optional<String> declared =
        Arrays.stream(method.getAnnotationsByType(ConnectionAwareSqlUpdate.class))
            .filter(annotation -> annotation.connectionType() == dialect)
            .map(ConnectionAwareSqlUpdate::value)
            .findFirst();
    if (declared.isPresent()
        || method.getAnnotationsByType(ConnectionAwareSqlUpdate.class).length != 0) {
      return declared;
    }
    final SqlUpdate update = method.getAnnotation(SqlUpdate.class);
    return update == null ? Optional.empty() : Optional.of(update.value());
  }

  private static boolean updatedWithSameName(
      final Handle handle,
      final SqlObjectBindings bindings,
      final String sql,
      final Object[] arguments) {
    final Update update = handle.createUpdate(sql);
    bindings.apply(update, arguments);
    return update.execute() > 0;
  }

  private String declaredSql(final Method method) {
    return Arrays.stream(method.getAnnotationsByType(ConnectionAwareSqlUpdate.class))
        .filter(annotation -> annotation.connectionType() == dialect)
        .map(ConnectionAwareSqlUpdate::value)
        .findFirst()
        .orElseThrow(
            () -> new IllegalStateException("No " + dialect + " statement declared for " + method));
  }

  private void captureInPages(final Handle handle, final List<EntityMutation> facts) {
    for (int offset = 0; offset < facts.size(); offset += CAPTURE_BATCH_SIZE) {
      journal.captureDeferred(
          handle, facts.subList(offset, Math.min(facts.size(), offset + CAPTURE_BATCH_SIZE)));
    }
  }

  private Source source(final EntityDAO<?> dao) {
    return new Source(dao.getTableName(), entityTypes.apply(dao.getEntityClass()));
  }

  /**
   * Runs the DAO's own single-statement rewrite and records one prefix fact. Every row the statement
   * changes is under the new prefix at commit, so expansion enumerates them from committed state;
   * the request transaction does no per-descendant work beyond the uncaptured baseline.
   */
  private Handler captureFqnRewrite(final Handler base) {
    return (target, arguments, supplier) -> {
      final EntityDAO<?> dao = (EntityDAO<?>) target;
      if (!dao.getTableName().equals(arguments[0])) {
        throw new IllegalArgumentException("FQN rewrite table does not match its entity DAO");
      }
      final FqnPrefixRewrite rewrite = (FqnPrefixRewrite) arguments[1];
      final EntityPrefixMutation fact =
          new EntityPrefixMutation(
              1, entityTypes.apply(dao.getEntityClass()), rewrite.oldPrefix(), rewrite.newPrefix());
      return CaptureTransaction.execute(
          supplier.getHandle(),
          handle -> {
            final Object result = base.invoke(target, arguments, supplier);
            journal.captureDeferred(handle, List.of(fact));
            return result;
          });
    };
  }

  private List<EntityMutation> prepare(
      final Handle handle, final EntityDAO<?> dao, final Shape shape, final Object[] arguments) {
    final Source source = source(dao);
    return switch (shape) {
      case INSERT -> prepareUpserts(handle, source, List.of(upsert(null, arguments[3])), false);
      case UPDATE, CONDITIONAL_UPDATE -> prepareUpserts(
          handle, source, List.of(upsert(arguments[3], arguments[4])), true);
      case INSERT_BATCH -> prepareBatch(handle, source, (List<?>) arguments[3], null);
      case UPDATE_BATCH -> prepareBatch(
          handle, source, (List<?>) arguments[4], (List<?>) arguments[3]);
      case DELETE -> prepareDeletes(handle, source, List.of(arguments[1].toString()));
      case DELETE_BATCH -> prepareDeletes(
          handle, source, batchIds(arguments).stream().map(Object::toString).toList());
    };
  }

  /** The ids a batch delete binds; its other arguments are names rendered into the statement. */
  private static List<?> batchIds(final Object[] arguments) {
    return Arrays.stream(arguments)
        .filter(List.class::isInstance)
        .map(argument -> (List<?>) argument)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("A batch delete binds a list of ids"));
  }

  private List<EntityMutation> prepareBatch(
      final Handle handle, final Source source, final List<?> json, final List<?> ids) {
    final List<EntityMutation> facts = new ArrayList<>();
    for (int offset = 0; offset < json.size(); offset += CAPTURE_BATCH_SIZE) {
      final List<Upsert> page = new ArrayList<>();
      for (int i = offset; i < Math.min(json.size(), offset + CAPTURE_BATCH_SIZE); i++) {
        page.add(upsert(ids == null ? null : ids.get(i), json.get(i)));
      }
      facts.addAll(prepareUpserts(handle, source, page, ids != null));
    }
    return facts;
  }

  private static Upsert upsert(final Object id, final Object json) {
    final Locator entity =
        JsonUtils.readValue(JsonStorageUtils.sanitizeNulCharacters((String) json), Locator.class);
    final String fqn =
        entity.fullyQualifiedName() == null ? entity.name() : entity.fullyQualifiedName();
    return new Upsert(id == null ? entity.id() : UUID.fromString(id.toString()), entity.id(), fqn);
  }

  private List<EntityMutation> prepareUpserts(
      final Handle handle, final Source source, final List<Upsert> upserts, final boolean update) {
    final Map<UUID, String> before =
        update
            ? loadBefore(
                handle,
                source,
                upserts.stream().map(upsert -> upsert.storageId().toString()).toList())
            : Map.of();
    return facts(source, upserts, before);
  }

  private static List<EntityMutation> facts(
      final Source source, final List<Upsert> upserts, final Map<UUID, String> before) {
    final List<EntityMutation> facts = new ArrayList<>();
    for (final Upsert upsert : upserts) {
      facts.add(
          new EntityMutation(
              1,
              source.type(),
              upsert.storageId(),
              EntityMutation.Operation.UPSERT,
              before.get(upsert.storageId()),
              upsert.fqn()));
      if (!upsert.storageId().equals(upsert.payloadId())) {
        facts.add(
            new EntityMutation(
                1,
                source.type(),
                upsert.payloadId(),
                EntityMutation.Operation.UPSERT,
                null,
                upsert.fqn()));
      }
    }
    return facts;
  }

  private List<EntityMutation> prepareDeletes(
      final Handle handle, final Source source, final List<String> ids) {
    final List<EntityMutation> facts = new ArrayList<>();
    for (int offset = 0; offset < ids.size(); offset += CAPTURE_BATCH_SIZE) {
      final List<String> page =
          ids.subList(offset, Math.min(ids.size(), offset + CAPTURE_BATCH_SIZE));
      final Map<UUID, String> before = loadBefore(handle, source, page);
      // At READ COMMITTED, a missing row can be inserted between this read and the delete.
      // Retain every requested identity even when the preimage read found no row to lock.
      final List<EntityMutation> pageFacts =
          page.stream()
              .map(UUID::fromString)
              .distinct()
              .map(
                  id ->
                      new EntityMutation(
                          1,
                          source.type(),
                          id,
                          EntityMutation.Operation.DELETE,
                          before.get(id),
                          null))
              .toList();
      facts.addAll(pageFacts);
    }
    return facts;
  }

  private Map<UUID, String> loadBefore(
      final Handle handle, final Source source, final List<String> ids) {
    // Serialize the preimage read with the mutation. A concurrent rename must not erase a locator.
    return locators.readIds(handle, source, ids, true);
  }

  private enum Shape {
    INSERT,
    UPDATE,
    CONDITIONAL_UPDATE,
    DELETE,
    INSERT_BATCH,
    UPDATE_BATCH,
    DELETE_BATCH
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record Locator(UUID id, String name, String fullyQualifiedName) {}

  private record Upsert(UUID storageId, UUID payloadId, String fqn) {}

  private record SelectedRow(UUID id, String fqn) {}
}
