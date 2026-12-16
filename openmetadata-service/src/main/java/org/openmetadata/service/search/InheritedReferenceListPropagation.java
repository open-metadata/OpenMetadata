package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO.EntityIdFqnPair;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.FullyQualifiedName;

/** Reconciles search reference lists in hierarchies where the nearest source may vary by child. */
final class InheritedReferenceListPropagation {
  static final int PAGE_SIZE = 128;
  private static final Set<String> FIELDS = Set.of(FIELD_OWNERS, FIELD_DOMAINS);
  private static final List<String> SCHEMA_DESCENDANTS =
      List.of(Entity.TABLE, Entity.STORED_PROCEDURE, Entity.TEST_SUITE, Entity.TEST_CASE);
  private static final List<String> DRIVE_DESCENDANTS =
      List.of(Entity.DIRECTORY, Entity.FILE, Entity.SPREADSHEET, Entity.WORKSHEET);
  private static final Map<String, List<String>> DESCENDANTS =
      Map.of(
          Entity.DATABASE_SERVICE,
          List.of(
              Entity.DATABASE,
              Entity.DATABASE_SCHEMA,
              Entity.TABLE,
              Entity.STORED_PROCEDURE,
              Entity.TEST_SUITE,
              Entity.TEST_CASE),
          Entity.DATABASE,
          List.of(
              Entity.DATABASE_SCHEMA,
              Entity.TABLE,
              Entity.STORED_PROCEDURE,
              Entity.TEST_SUITE,
              Entity.TEST_CASE),
          Entity.DATABASE_SCHEMA,
          SCHEMA_DESCENDANTS,
          Entity.API_SERVICE,
          List.of(Entity.API_COLLECTION, Entity.API_ENDPOINT),
          Entity.GLOSSARY,
          List.of(Entity.GLOSSARY_TERM),
          Entity.GLOSSARY_TERM,
          List.of(Entity.GLOSSARY_TERM),
          Entity.DRIVE_SERVICE,
          DRIVE_DESCENDANTS,
          Entity.DIRECTORY,
          DRIVE_DESCENDANTS);

  private static final String UPDATE_REFERENCES =
      """
      def child = params.children[%s];
      boolean changed = false;
      if (child != null && (child.updatedAt == null || ctx._source.updatedAt == null ||
          ctx._source.updatedAt <= child.updatedAt)) {
        for (def field : child.fields.entrySet()) {
          if ((params.includeOwnerNames || (field.getKey() != 'ownerName' &&
              field.getKey() != 'ownerDisplayName')) && ctx._source[field.getKey()] != field.getValue()) {
            ctx._source[field.getKey()] = field.getValue();
            changed = true;
          }
        }
      }
      if (!changed) { ctx.op = 'noop'; }
      """;

  private InheritedReferenceListPropagation() {}

  static boolean hasDescendants(String parentType) {
    return DESCENDANTS.containsKey(parentType);
  }

  static boolean replacesCascade(String parentType, String childType, String field) {
    return FIELDS.contains(field)
        && (DESCENDANTS.getOrDefault(parentType, List.of()).contains(childType)
            || (Entity.DASHBOARD.equals(parentType) && Entity.CHART.equals(childType))
            || (Entity.TEST_SUITE.equals(parentType) && Entity.TEST_CASE.equals(childType)));
  }

  static Set<String> referenceFields(String parentType, Set<String> changedFields) {
    return changedFields.stream()
        .filter(FIELDS::contains)
        .filter(field -> !FIELD_OWNERS.equals(field) || !Entity.DIRECTORY.equals(parentType))
        .collect(Collectors.toUnmodifiableSet());
  }

  static void reconcile(
      SearchRepository search,
      String parentType,
      String fqn,
      Set<String> fields,
      Set<String> skipped)
      throws IOException {
    if (fqn != null && !fields.isEmpty()) {
      for (String childType : DESCENDANTS.getOrDefault(parentType, List.of())) {
        IndexMapping mapping = search.getIndexMapping(childType);
        if (mapping != null && !skipped.contains(childType) && !search.isIndexDisabled(childType)) {
          var childRepository = Entity.getEntityRepository(childType);
          var indices =
              search.getWriteFanoutTargets(mapping.getIndexName(search.getClusterAlias()));
          List<String> columns = columnIndices(search, childType, skipped);
          reconcilePages(
              search.getSearchClient(), new Scope(childRepository, fqn, fields, indices, columns));
        }
      }
    }
  }

  private record Scope(
      EntityRepository<?> repository,
      String fqn,
      Set<String> fields,
      List<String> indices,
      List<String> columnIndices) {}

  private static List<String> columnIndices(
      SearchRepository search, String childType, Set<String> skipped) {
    IndexMapping column = search.getIndexMapping(Entity.TABLE_COLUMN);
    boolean projectsColumns =
        Entity.TABLE.equals(childType)
            && column != null
            && !skipped.contains(Entity.TABLE_COLUMN)
            && !search.isIndexDisabled(Entity.TABLE_COLUMN);
    return projectsColumns
        ? search.getWriteFanoutTargets(column.getIndexName(search.getClusterAlias()))
        : List.of();
  }

  private static void reconcilePages(SearchClient client, Scope scope) throws IOException {
    String cursor = null;
    List<EntityIdFqnPair> rows;
    do {
      rows = scope.repository().getDao().listDescendantsAfter(scope.fqn(), cursor, PAGE_SIZE, true);
      if (!rows.isEmpty()) {
        List<UUID> ids = rows.stream().map(row -> row.id).toList();
        var fields = scope.repository().getOnlySupportedFields(String.join(",", scope.fields()));
        var entities = scope.repository().get(null, ids, fields, Include.ALL);
        writePage(client, scope, entities);
        cursor = FullyQualifiedName.buildHash(rows.getLast().fqn);
      }
    } while (rows.size() == PAGE_SIZE);
  }

  private static void writePage(
      SearchClient client, Scope scope, List<? extends EntityInterface<?>> entities)
      throws IOException {
    if (!entities.isEmpty()) {
      Map<String, ChildReferences> children = new HashMap<>();
      for (EntityInterface<?> entity : entities) {
        children.put(
            entity.getId().toString(),
            new ChildReferences(entity.getUpdatedAt(), references(entity, scope.fields())));
      }
      List<String> ids = List.copyOf(children.keySet());
      client.updateChildren(scope.indices(), "_id", ids, updates(children, "ctx._id", true));
      if (!scope.columnIndices().isEmpty()) {
        client.updateChildren(
            scope.columnIndices(),
            "table.id",
            ids,
            updates(children, "ctx._source.table?.id", false));
      }
    }
  }

  private record ChildReferences(Long updatedAt, Map<String, List<?>> fields) {}

  private static Pair<String, Map<String, Object>> updates(
      Map<String, ChildReferences> children, String scriptId, boolean includeOwnerNames) {
    return Pair.of(
        UPDATE_REFERENCES.formatted(scriptId),
        Map.of("children", children, "includeOwnerNames", includeOwnerNames));
  }

  private static Map<String, List<?>> references(EntityInterface<?> entity, Set<String> fields) {
    Map<String, List<?>> references = new HashMap<>();
    if (fields.contains(FIELD_OWNERS)) {
      List<EntityReference> owners = normalize(entity.getOwners());
      references.put(FIELD_OWNERS, owners);
      references.put("ownerName", owners.stream().map(EntityReference::getName).toList());
      references.put(
          "ownerDisplayName", owners.stream().map(EntityReference::getDisplayName).toList());
    }
    if (fields.contains(FIELD_DOMAINS)) {
      references.put(FIELD_DOMAINS, normalize(entity.getDomains()));
    }
    return references;
  }

  private static List<EntityReference> normalize(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(
            ref ->
                ref.getDisplayName() == null || ref.getDisplayName().isBlank()
                    ? JsonUtils.deepCopy(ref, EntityReference.class).withDisplayName(ref.getName())
                    : ref)
        .toList();
  }
}
