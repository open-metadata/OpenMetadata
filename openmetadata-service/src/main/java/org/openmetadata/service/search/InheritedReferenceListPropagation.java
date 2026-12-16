package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO.EntityIdFqnPair;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.PerRequestContextCleaner;

/**
 * Reconciles search reference lists in hierarchies where the nearest source may vary by child
 * (ADR:2026-12-16-inherited-owners-and-domains-in-search-follow-the-nearest-source). Each page of
 * descendants is read from the catalog with its inherited fields resolved and written with those
 * values. It runs on the {@link InheritedReferenceReconciler} thread, never on a request thread.
 */
final class InheritedReferenceListPropagation {
  // Children per catalog read and per update-by-query. Each child carries its whole owner and
  // domain lists in the script params (about 66 KB for 128 children with one of each), so the
  // page stays far below the engines' request limits when children carry many owners, and an
  // engine-side conflict retry redoes little. A judgment call, not a measured optimum.
  static final int PAGE_SIZE = 128;
  private static final Set<String> FIELDS = Set.of(FIELD_OWNERS, FIELD_DOMAINS);
  private static final List<String> SCHEMA_DESCENDANTS =
      List.of(Entity.TABLE, Entity.STORED_PROCEDURE, Entity.TEST_SUITE, Entity.TEST_CASE);
  private static final List<String> DRIVE_DESCENDANTS =
      List.of(Entity.DIRECTORY, Entity.FILE, Entity.SPREADSHEET, Entity.WORKSHEET);
  // Every level that can hold an owner or a domain its children inherit before a level above it
  // does. A change at such a level is reconciled on the same queue as the changes above it, so that
  // it runs after a reconcile that already read its children, and that reconcile's page cannot
  // leave a child with the value from before the change. A level left out is ordered against
  // nothing: its change is written at once, and a page that read the children earlier writes the
  // old value back.
  private static final Map<String, List<String>> DESCENDANTS =
      Map.ofEntries(
          Map.entry(
              Entity.DATABASE_SERVICE,
              List.of(
                  Entity.DATABASE,
                  Entity.DATABASE_SCHEMA,
                  Entity.TABLE,
                  Entity.STORED_PROCEDURE,
                  Entity.TEST_SUITE,
                  Entity.TEST_CASE)),
          Map.entry(
              Entity.DATABASE,
              List.of(
                  Entity.DATABASE_SCHEMA,
                  Entity.TABLE,
                  Entity.STORED_PROCEDURE,
                  Entity.TEST_SUITE,
                  Entity.TEST_CASE)),
          Map.entry(Entity.DATABASE_SCHEMA, SCHEMA_DESCENDANTS),
          Map.entry(Entity.TABLE, List.of(Entity.TEST_SUITE, Entity.TEST_CASE)),
          Map.entry(Entity.API_SERVICE, List.of(Entity.API_COLLECTION, Entity.API_ENDPOINT)),
          Map.entry(Entity.API_COLLECTION, List.of(Entity.API_ENDPOINT)),
          Map.entry(Entity.GLOSSARY, List.of(Entity.GLOSSARY_TERM)),
          Map.entry(Entity.GLOSSARY_TERM, List.of(Entity.GLOSSARY_TERM)),
          Map.entry(Entity.DRIVE_SERVICE, DRIVE_DESCENDANTS),
          Map.entry(Entity.DIRECTORY, DRIVE_DESCENDANTS),
          Map.entry(Entity.SPREADSHEET, List.of(Entity.WORKSHEET)));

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

  /**
   * Whether the reconcile of {@code fqn} has a descendant to write: one listing of a single row per
   * child type it reconciles, the query its first page runs. A parent with none, such as a table
   * without test suites or test cases, need not take a slot of the queue. A descendant added later
   * reads the parent's committed value when it is indexed.
   */
  static boolean hasDescendantsToWrite(
      SearchRepository search, String parentType, String fqn, Set<String> skipped) {
    return fqn != null
        && childTypes(search, parentType, skipped).stream()
            .anyMatch(
                childType ->
                    !Entity.getEntityRepository(childType)
                        .getDao()
                        .listDescendantsAfter(fqn, null, 1, true)
                        .isEmpty());
  }

  static void reconcile(
      SearchRepository search,
      String parentType,
      String fqn,
      Set<String> fields,
      Set<String> skipped)
      throws IOException {
    reconcile(search, parentType, Stream.ofNullable(fqn).toList(), fields, skipped, page -> {});
  }

  /**
   * As above, for the descendants of each parent in turn; {@code written} gets each page's
   * descendants once their documents are written.
   */
  static void reconcile(
      SearchRepository search,
      String parentType,
      List<String> fqns,
      Set<String> fields,
      Set<String> skipped,
      Consumer<List<EntityReference>> written)
      throws IOException {
    if (!fields.isEmpty()) {
      for (String fqn : fqns) {
        for (String childType : childTypes(search, parentType, skipped)) {
          IndexMapping mapping = search.getIndexMapping(childType);
          var childRepository = Entity.getEntityRepository(childType);
          var indices =
              search.getWriteFanoutTargets(mapping.getIndexName(search.getClusterAlias()));
          List<String> columns = columnIndices(search, childType, skipped);
          reconcilePages(
              search.getSearchClient(),
              new Scope(childType, childRepository, fqn, fields, indices, columns),
              written);
        }
      }
    }
  }

  private static List<String> childTypes(
      SearchRepository search, String parentType, Set<String> skipped) {
    return DESCENDANTS.getOrDefault(parentType, List.of()).stream()
        .filter(
            childType ->
                search.getIndexMapping(childType) != null
                    && !skipped.contains(childType)
                    && !search.isIndexDisabled(childType))
        .toList();
  }

  private record Scope(
      String childType,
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

  // Each page starts with a clean thread context, so no entity cached by an earlier page's read is
  // written; a server stop ends the walk at the next page. The cursor is the stored name hash the
  // listing orders by.
  private static void reconcilePages(
      SearchClient client, Scope scope, Consumer<List<EntityReference>> written)
      throws IOException {
    String cursor = null;
    List<EntityIdFqnPair> rows;
    do {
      if (Thread.currentThread().isInterrupted()) {
        throw new InterruptedIOException(
            "Stopped reconciling the " + scope.childType() + " descendants of " + scope.fqn());
      }
      PerRequestContextCleaner.clear();
      rows = scope.repository().getDao().listDescendantsAfter(scope.fqn(), cursor, PAGE_SIZE, true);
      if (!rows.isEmpty()) {
        List<UUID> ids = rows.stream().map(row -> row.id).toList();
        var fields = scope.repository().getOnlySupportedFields(String.join(",", scope.fields()));
        var entities = scope.repository().get(null, ids, fields, Include.ALL);
        writePage(client, scope, entities);
        written.accept(
            entities.stream()
                .map(
                    entity ->
                        new EntityReference().withId(entity.getId()).withType(scope.childType()))
                .toList());
        cursor = rows.getLast().nameHash;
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
