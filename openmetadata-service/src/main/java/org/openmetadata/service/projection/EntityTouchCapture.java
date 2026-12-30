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

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Query;
import org.jdbi.v3.sqlobject.Handler;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.jdbi.BindUUID;

/**
 * Writes to tables an entity's projection reads besides its own row: usage counts in its search
 * document and concept bindings in its RDF graph. Each records that the entity changed, without a
 * locator, so the entity is projected again from its current state.
 */
final class EntityTouchCapture implements CaptureDecorator {
  /** Writes that bind the entity's type and id. */
  private static final Map<String, Bound> BOUND =
      Map.of(
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UsageDAO#insertOrReplaceCount",
          new Bound("entityType", "id"),
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UsageDAO#insertOrUpdateCount",
          new Bound("entityType", "id"));

  private static final String BINDING_UPSERT =
      "org.openmetadata.service.jdbi3.OntologyConceptBindingDAO#upsert";

  /** Deletes whose rows name the entity; they are selected with the statement's own predicate. */
  private static final Map<String, Selected> SELECTED =
      Map.of(
          "org.openmetadata.service.jdbi3.OntologyConceptBindingDAO#delete",
          new Selected("assetType", "assetId"),
          "org.openmetadata.service.jdbi3.OntologyConceptBindingDAO#deleteAssets",
          new Selected("assetType", "assetId"),
          "org.openmetadata.service.jdbi3.OntologyConceptBindingDAO#deleteConcept",
          new Selected("assetType", "assetId"));

  private final ProjectionJournal journal;
  private final ConnectionType dialect;

  EntityTouchCapture(final ProjectionJournal journal, final ConnectionType dialect) {
    this.journal = Objects.requireNonNull(journal);
    this.dialect = Objects.requireNonNull(dialect);
  }

  static boolean covers(final Method method) {
    final String key = CaptureWritePolicy.key(method);
    return BOUND.containsKey(key) || SELECTED.containsKey(key) || BINDING_UPSERT.equals(key);
  }

  @Override
  public Handler decorateHandler(final Handler base, final Class<?> type, final Method method) {
    if (method.isDefault() || !covers(method)) {
      return base;
    }
    final String key = CaptureWritePolicy.key(method);
    if (BINDING_UPSERT.equals(key)) {
      return after(
          base,
          arguments -> {
            final StoredBinding binding = (StoredBinding) arguments[0];
            return touch(binding.assetType(), UUID.fromString(binding.assetId()));
          });
    }
    final Bound bound = BOUND.get(key);
    if (bound != null) {
      final int typeIndex = parameter(method, bound.typeBinding());
      final int idIndex = parameter(method, bound.idBinding());
      return after(
          base,
          arguments ->
              touch((String) arguments[typeIndex], UUID.fromString(arguments[idIndex].toString())));
    }
    final Optional<String> sql =
        CapturePlans.get(this, method, "statement", () -> statement(method));
    if (sql.isEmpty()) {
      return base;
    }
    final Selected selected = SELECTED.get(key);
    final String query =
        CapturePlans.get(
            this,
            method,
            "query",
            () ->
                RowSelection.of(sql.get())
                    .query(
                        selected.typeColumn() + ", " + selected.idColumn(),
                        selected.typeColumn() + ", " + selected.idColumn()));
    final SqlObjectBindings bindings = SqlObjectBindings.of(method);
    return (target, arguments, supplier) ->
        CaptureTransaction.executeBuffered(
            supplier.getHandle(),
            handle -> {
              final List<EntityMutation> facts =
                  select(handle, query, bindings, arguments, selected);
              final Object result = base.invoke(target, arguments, supplier);
              journal.captureDeferred(handle, facts);
              return result;
            });
  }

  private Handler after(final Handler base, final Function<Object[], EntityMutation> fact) {
    return (target, arguments, supplier) ->
        CaptureTransaction.executeBuffered(
            supplier.getHandle(),
            handle -> {
              final Object result = base.invoke(target, arguments, supplier);
              journal.captureDeferred(handle, List.of(fact.apply(arguments)));
              return result;
            });
  }

  private static List<EntityMutation> select(
      final Handle handle,
      final String sql,
      final SqlObjectBindings bindings,
      final Object[] arguments,
      final Selected selected) {
    final Query query = handle.createQuery(sql);
    bindings.apply(query, arguments);
    final List<EntityMutation> facts = new ArrayList<>();
    query
        .map(
            (row, context) ->
                touch(
                    row.getString(selected.typeColumn()),
                    UUID.fromString(row.getString(selected.idColumn()))))
        .forEach(facts::add);
    return facts;
  }

  private static EntityMutation touch(final String entityType, final UUID entityId) {
    return new EntityMutation(1, entityType, entityId, EntityMutation.Operation.UPSERT, null, null);
  }

  private Optional<String> statement(final Method method) {
    final ConnectionAwareSqlUpdate[] declared =
        method.getAnnotationsByType(ConnectionAwareSqlUpdate.class);
    if (declared.length != 0) {
      return Arrays.stream(declared)
          .filter(annotation -> annotation.connectionType() == dialect)
          .map(ConnectionAwareSqlUpdate::value)
          .findFirst();
    }
    final SqlUpdate update = method.getAnnotation(SqlUpdate.class);
    return update == null ? Optional.empty() : Optional.of(update.value());
  }

  private static int parameter(final Method method, final String name) {
    final Parameter[] parameters = method.getParameters();
    for (int i = 0; i < parameters.length; i++) {
      final Bind bind = parameters[i].getAnnotation(Bind.class);
      final BindUUID uuid = parameters[i].getAnnotation(BindUUID.class);
      if ((bind != null && bind.value().equals(name))
          || (uuid != null && uuid.value().equals(name))) {
        return i;
      }
    }
    throw new IllegalArgumentException(method + " binds no :" + name);
  }

  private record Bound(String typeBinding, String idBinding) {}

  private record Selected(String typeColumn, String idColumn) {}
}
