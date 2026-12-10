/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.SuggestionPayload;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * A suggestion task of type {@code TableConstraint} proposes one primary key, unique or foreign key
 * constraint for the table it is about. Its {@code suggestedValue} is that {@link TableConstraint}
 * written as JSON, and its field path is {@code tableConstraints}.
 *
 * <p>A task is refused when it is filed, and again when it is approved with the resolver's payload
 * laid over it, unless it names a table, a supported constraint type, columns of that table and, for
 * a foreign key, referred columns of existing tables. Approving also refuses a second primary key
 * (ADR:2026-11-26-a-suggestion-task-can-carry-a-table-constraint). A resolution cannot change a
 * task's suggestion type to or from {@code TableConstraint}.
 *
 * <p>Apart from a key that a configured workflow writes, which makes approving the task refused, its
 * payload holds only the keys that {@link SuggestionPayload} declares, so no other key can decide
 * what approving the task needs or does.
 */
public final class TableConstraintSuggestion {
  public static final String TYPE = "TableConstraint";
  public static final String FIELD_PATH = "tableConstraints";
  private static final String SUGGESTION_TYPE = "suggestionType";
  private static final String TABLE_FIELDS = "columns,tableConstraints";
  private static final Set<ConstraintType> SUPPORTED =
      EnumSet.of(ConstraintType.PRIMARY_KEY, ConstraintType.UNIQUE, ConstraintType.FOREIGN_KEY);

  private static final Set<String> DECLARED_KEYS = declaredKeys();

  private TableConstraintSuggestion() {}

  /** The property names of the generated {@link SuggestionPayload}, which follow its schema. */
  private static Set<String> declaredKeys() {
    var mapper = JsonUtils.getObjectMapper();
    return mapper
        .getSerializationConfig()
        .introspect(mapper.constructType(SuggestionPayload.class))
        .findProperties()
        .stream()
        .map(BeanPropertyDefinition::getName)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  /**
   * Refuses a payload that has a top-level key {@link SuggestionPayload} does not declare. Keys are
   * compared exactly, so {@code SuggestedValue} is not {@code suggestedValue}.
   */
  public static void requireDeclaredKeys(JsonNode payload) {
    requireDeclaredKeys(payload, "A table constraint suggestion");
  }

  /** The same refusal for a suggestion type that names itself in the message. */
  static void requireDeclaredKeys(JsonNode payload, String subject) {
    Set<String> undeclared = new TreeSet<>();
    payload
        .fieldNames()
        .forEachRemaining(
            key -> {
              if (!DECLARED_KEYS.contains(key)) {
                undeclared.add(key);
              }
            });
    if (!undeclared.isEmpty()) {
      throw BadRequestException.of(
          "%s carries only the keys of the suggestion payload (%s); not allowed: %s"
              .formatted(subject, String.join(", ", DECLARED_KEYS), String.join(", ", undeclared)));
    }
  }

  /** Refuses a payload of a table constraint suggestion that has a key the schema does not declare. */
  public static void requireDeclaredKeys(Task task) {
    if (isKeyRestricted(task)) {
      requireDeclaredKeys(JsonUtils.valueToTree(task.getPayload()), subjectOf(task));
    }
  }

  /** A suggestion type whose payload holds only the declared keys and keeps its type. */
  static boolean isKeyRestricted(Task task) {
    return isTableConstraint(task) || TestCaseSuggestion.isTestCase(task);
  }

  private static boolean isRestricted(String suggestionType) {
    return TYPE.equals(suggestionType) || TestCaseSuggestion.TYPE.equals(suggestionType);
  }

  private static String subjectOf(Task task) {
    return TestCaseSuggestion.isTestCase(task)
        ? "A test case suggestion"
        : "A table constraint suggestion";
  }

  /**
   * Refuses a resolution that would write a key the suggestion payload does not declare into a
   * table constraint suggestion, whatever the resolution is: a key of the request's payload, or the
   * form's value field when the request carries a new value. A key the task already stores is not
   * the resolution's, so it does not refuse a resolution that adds no key.
   */
  public static void requireNoNewKeys(Task task, Object requestPayload, String newValue) {
    if (!isKeyRestricted(task)) {
      return;
    }
    ObjectNode added = JsonUtils.getObjectNode();
    if (requestPayload != null) {
      JsonUtils.valueToTree(requestPayload)
          .fields()
          .forEachRemaining(e -> added.set(e.getKey(), e.getValue()));
    }
    String valueField = TaskFormExecutionResolver.resolve(task).valueField();
    if (newValue != null && valueField != null) {
      added.put(valueField, newValue);
    }
    requireDeclaredKeys(added, subjectOf(task));
  }

  public static boolean isTableConstraint(Task task) {
    return task != null
        && task.getType() == TaskEntityType.Suggestion
        && TYPE.equals(suggestionTypeOf(task.getPayload()));
  }

  private static String suggestionTypeOf(Object payload) {
    return payload == null ? "" : JsonUtils.valueToTree(payload).path(SUGGESTION_TYPE).asText("");
  }

  /**
   * Refuses a resolution whose payload changes the task's suggestion type to or from {@code
   * TableConstraint}. Approving is authorized for the task's current type, so a changed type would
   * write a table constraint on the right to edit a description.
   */
  public static void requireSameSuggestionType(Task task, Object requestPayload) {
    if (task == null || task.getType() != TaskEntityType.Suggestion || requestPayload == null) {
      return;
    }
    String stored = suggestionTypeOf(task.getPayload());
    String requested = suggestionTypeOf(requestPayload);
    boolean changed = !requested.isEmpty() && !requested.equals(stored);
    if (changed && (isRestricted(stored) || isRestricted(requested))) {
      throw BadRequestException.of(
          "A resolution cannot change the suggestion type of a task to or from %s: the task is '%s', the resolution says '%s'"
              .formatted(isRestricted(stored) ? stored : requested, stored, requested));
    }
  }

  /** Refuses filing a table constraint suggestion that names no valid constraint of its table. */
  public static void require(Task task) {
    if (isTableConstraint(task)) {
      requireDeclaredKeys(task);
      validate(task, JsonUtils.valueToTree(task.getPayload()));
    }
  }

  /**
   * Refuses approving a table constraint suggestion, with the resolver's payload laid over the
   * task's, when it is no longer valid or when the table already has another primary key.
   */
  public static void requireToApply(Task task, Object requestPayload, String newValue) {
    if (isTableConstraint(task)) {
      JsonNode merged =
          JsonUtils.valueToTree(
              TaskWorkflowHandler.mergeResolutionPayload(task, requestPayload, newValue));
      requireDeclaredKeys(merged);
      Table table = loadTable(task);
      TableConstraint constraint = validate(task, merged, table);
      toAdd(table, constraint)
          .ifPresent(
              added ->
                  tableRepository()
                      .validateTableConstraints(tableWith(table, added), Collections.emptySet()));
    }
  }

  /**
   * The constraint to add to the table: empty when an equal constraint, of the same type, columns
   * and referred columns, is already there.
   *
   * @throws BadRequestException for a primary key when the table has a different one
   */
  public static Optional<TableConstraint> toAdd(Table table, TableConstraint constraint) {
    List<TableConstraint> existing = listOrEmpty(table.getTableConstraints());
    if (existing.stream().anyMatch(present -> sameConstraint(present, constraint))) {
      return Optional.empty();
    }
    if (constraint.getConstraintType() == ConstraintType.PRIMARY_KEY) {
      existing.stream()
          .filter(present -> present.getConstraintType() == ConstraintType.PRIMARY_KEY)
          .findFirst()
          .ifPresent(
              present -> {
                throw BadRequestException.of(
                    "Table '%s' already has a primary key on columns %s; a table has one primary key"
                        .formatted(table.getFullyQualifiedName(), present.getColumns()));
              });
    }
    return Optional.of(constraint);
  }

  private static TableRepository tableRepository() {
    return (TableRepository) Entity.getEntityRepository(Entity.TABLE);
  }

  /** What the table repository validates on a write: the table's constraints with one added. */
  private static Table tableWith(Table table, TableConstraint added) {
    return new Table()
        .withName(table.getName())
        .withFullyQualifiedName(table.getFullyQualifiedName())
        .withColumns(table.getColumns())
        .withTableConstraints(withConstraint(table, added));
  }

  /** The table's constraints with {@code constraint} added. */
  public static List<TableConstraint> withConstraint(Table table, TableConstraint constraint) {
    List<TableConstraint> constraints = new ArrayList<>(listOrEmpty(table.getTableConstraints()));
    constraints.add(constraint);
    return constraints;
  }

  /**
   * The comment an approval leaves: the constraint the resolution adds, from the task's payload
   * with the resolution's laid over it, or the equal constraint the table already has. A new value
   * is not named, because it never changes the constraint.
   */
  public static String resolutionComment(Task task, Object requestPayload, String newValue) {
    JsonNode merged =
        JsonUtils.valueToTree(
            TaskWorkflowHandler.mergeResolutionPayload(task, requestPayload, newValue));
    TableConstraint constraint = constraintOf(merged);
    boolean added = toAdd(loadTable(task), constraint).isPresent();
    String prefix = added ? "Added table constraint" : "Table already has constraint";
    return "%s: %s".formatted(prefix, describe(constraint));
  }

  private static String describe(TableConstraint constraint) {
    String description =
        "%s on %s".formatted(constraint.getConstraintType(), listOrEmpty(constraint.getColumns()));
    List<String> referred = listOrEmpty(constraint.getReferredColumns());
    return referred.isEmpty() ? description : "%s referring to %s".formatted(description, referred);
  }

  /** The constraint a task's {@code suggestedValue} carries. */
  public static TableConstraint constraintOf(JsonNode payload) {
    String suggestedValue = payload.path("suggestedValue").asText("");
    try {
      TableConstraint constraint = JsonUtils.readValue(suggestedValue, TableConstraint.class);
      if (constraint == null || constraint.getConstraintType() == null) {
        throw BadRequestException.of(
            "Suggested value is not a table constraint: it has no constraintType");
      }
      return constraint;
    } catch (BadRequestException e) {
      throw e;
    } catch (RuntimeException e) {
      throw BadRequestException.of(
          "Suggested value is not a table constraint: %s".formatted(suggestedValue));
    }
  }

  private static void validate(Task task, JsonNode payload) {
    validate(task, payload, loadTable(task));
  }

  private static TableConstraint validate(Task task, JsonNode payload, Table table) {
    String fieldPath = payload.path(TaskFieldTarget.FIELD_PATH).asText(null);
    if (!FIELD_PATH.equals(fieldPath)) {
      throw BadRequestException.of(
          "Field path of a table constraint suggestion must be '%s', not '%s'"
              .formatted(FIELD_PATH, fieldPath));
    }
    TableConstraint constraint = constraintOf(payload);
    if (!SUPPORTED.contains(constraint.getConstraintType())) {
      throw BadRequestException.of(
          "Table constraint type %s cannot be suggested; use PRIMARY_KEY, UNIQUE or FOREIGN_KEY"
              .formatted(constraint.getConstraintType()));
    }
    requireColumns(table, constraint);
    requireReferredColumns(constraint);
    return constraint;
  }

  private static Table loadTable(Task task) {
    if (task.getAbout() == null || !Entity.TABLE.equals(task.getAbout().getType())) {
      throw BadRequestException.of(
          "A table constraint suggestion must be about a table, not %s"
              .formatted(task.getAbout() == null ? "nothing" : task.getAbout().getType()));
    }
    return Entity.getEntity(task.getAbout(), TABLE_FIELDS, Include.NON_DELETED);
  }

  private static void requireColumns(Table table, TableConstraint constraint) {
    if (nullOrEmpty(constraint.getColumns())) {
      throw BadRequestException.of("A table constraint needs at least one column");
    }
    for (String name : constraint.getColumns()) {
      if (!hasColumn(table, name)) {
        throw BadRequestException.of(
            "Column '%s' is not a column of table '%s'"
                .formatted(name, table.getFullyQualifiedName()));
      }
    }
  }

  private static void requireReferredColumns(TableConstraint constraint) {
    List<String> referred = listOrEmpty(constraint.getReferredColumns());
    if (constraint.getConstraintType() != ConstraintType.FOREIGN_KEY) {
      if (!referred.isEmpty()) {
        throw BadRequestException.of(
            "Only a foreign key has referredColumns, not %s"
                .formatted(constraint.getConstraintType()));
      }
      return;
    }
    if (referred.size() != constraint.getColumns().size()) {
      throw BadRequestException.of(
          "A foreign key needs one referred column for each of its %d columns, not %d"
              .formatted(constraint.getColumns().size(), referred.size()));
    }
    referred.forEach(TableConstraintSuggestion::requireReferredColumn);
  }

  private static void requireReferredColumn(String columnFqn) {
    Table referredTable;
    String columnName;
    try {
      referredTable =
          Entity.getEntityByName(
              Entity.TABLE,
              FullyQualifiedName.getTableFQN(columnFqn),
              "columns",
              Include.NON_DELETED);
      columnName = FullyQualifiedName.getColumnName(columnFqn);
    } catch (EntityNotFoundException | IllegalArgumentException e) {
      throw unresolved(columnFqn);
    }
    if (!hasColumn(referredTable, columnName)) {
      throw unresolved(columnFqn);
    }
  }

  private static BadRequestException unresolved(String columnFqn) {
    return BadRequestException.of(
        "Referred column '%s' does not resolve to a column of an existing table"
            .formatted(columnFqn));
  }

  private static boolean hasColumn(Table table, String name) {
    return listOrEmpty(table.getColumns()).stream()
        .filter(Objects::nonNull)
        .map(Column::getName)
        .anyMatch(name::equals);
  }

  private static boolean sameConstraint(TableConstraint present, TableConstraint suggested) {
    return present.getConstraintType() == suggested.getConstraintType()
        && listOrEmpty(present.getColumns()).equals(listOrEmpty(suggested.getColumns()))
        && listOrEmpty(present.getReferredColumns())
            .equals(listOrEmpty(suggested.getReferredColumns()));
  }
}
