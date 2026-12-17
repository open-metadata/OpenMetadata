package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import com.google.common.collect.Lists;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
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
import org.openmetadata.service.search.InheritedReferenceReconciler.Parent;
import org.openmetadata.service.search.InheritedReferenceReconciler.Reconcile;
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

  // Children that a reconciled level's own index write reaches, from the level itself, with a
  // write that retries the version conflicts a concurrent write causes rather than skipping them.
  // A page of a level above that read the level before its change writes them too; that write then
  // either makes the level's write retry or, landing later, finds the newer updatedAt and changes
  // nothing. A child written by neither its level's reconcile nor such a write keeps that page's
  // older value. A table's owner or domain change writes its column documents this way
  // (SearchRepository#writeColumnInheritedFields).
  private static final Map<String, Set<String>> WRITTEN_WITH_THE_PARENT =
      Map.of(Entity.TABLE, Set.of(Entity.TABLE_COLUMN));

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

  private final SearchRepository search;
  private final Function<String, EntityRepository<?>> repositories;

  /**
   * @param search the search repository whose indices the pages are written to
   * @param repositories the catalog repository of an entity type, where the descendants are read
   */
  InheritedReferenceListPropagation(
      final SearchRepository search, final Function<String, EntityRepository<?>> repositories) {
    this.search = search;
    this.repositories = repositories;
  }

  static boolean hasDescendants(final String parentType) {
    return DESCENDANTS.containsKey(parentType);
  }

  /**
   * Whether a page of some level above writes documents of this type: it has a level above that
   * reconciles it. A change of such an entity that leaves its {@code updatedAt}, such as a move
   * between domains, must be written again after a page that read it earlier.
   */
  static boolean isReconciled(final String entityType) {
    return DESCENDANTS.values().stream().anyMatch(children -> children.contains(entityType));
  }

  static boolean isWrittenWithTheParent(final String parentType, final String childAlias) {
    return WRITTEN_WITH_THE_PARENT.getOrDefault(parentType, Set.of()).contains(childAlias);
  }

  static boolean replacesCascade(
      final String parentType, final String childType, final String field) {
    return FIELDS.contains(field)
        && (DESCENDANTS.getOrDefault(parentType, List.of()).contains(childType)
            || (Entity.DASHBOARD.equals(parentType) && Entity.CHART.equals(childType))
            || (Entity.TEST_SUITE.equals(parentType) && Entity.TEST_CASE.equals(childType)));
  }

  static Set<String> referenceFields(final String parentType, final Set<String> changedFields) {
    return changedFields.stream()
        .filter(FIELDS::contains)
        .filter(field -> !FIELD_OWNERS.equals(field) || !Entity.DIRECTORY.equals(parentType))
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Whether the reconcile of {@code fqn} has a descendant to write: one listing of a single row per
   * child type it reconciles, the query its first page runs. A parent with none, such as a table
   * without test suites or test cases, need not take a slot of the queue. A descendant whose create
   * reads the parent after its commit is indexed with the committed value; one created concurrently,
   * that read the parent before the commit and is not listed yet, keeps the value it read until the
   * next change of either or a reindex.
   */
  boolean hasDescendantsToWrite(
      final String parentType, final String fqn, final Set<String> skipped) {
    return fqn != null
        && childTypes(parentType, skipped).stream()
            .anyMatch(
                childType ->
                    !repositories
                        .apply(childType)
                        .getDao()
                        .listDescendantsAfter(fqn, null, 1, true)
                        .isEmpty());
  }

  void reconcile(
      final String parentType,
      final String fqn,
      final Set<String> fields,
      final Set<String> skipped)
      throws IOException {
    reconcile(new Reconcile(parentType, fqn, fields, skipped, () -> {}), page -> {});
  }

  /**
   * As above: the descendants of each parent of {@code reconcile} in turn, {@code written} getting
   * each page's descendants once their documents are written; or, for a change of {@linkplain
   * Reconcile#ownDocumentsOnly() own documents only}, the documents of its parents, {@value
   * #PAGE_SIZE} at a time.
   */
  void reconcile(final Reconcile reconcile, final Consumer<List<EntityReference>> written)
      throws IOException {
    if (!reconcile.fields().isEmpty()) {
      if (reconcile.ownDocumentsOnly()) {
        writeOwnDocuments(reconcile);
      } else {
        for (final Parent parent : reconcile.parents()) {
          reconcileParent(reconcile, parent, written);
        }
      }
    }
  }

  private void writeOwnDocuments(final Reconcile reconcile) throws IOException {
    if (isIndexed(reconcile.parentType())) {
      final Scope scope = scopeOf(reconcile, reconcile.describe(), reconcile.parentType());
      for (final List<Parent> page : Lists.partition(reconcile.parents(), PAGE_SIZE)) {
        checkNotInterrupted(scope);
        PerRequestContextCleaner.clear();
        writeRows(
            search.getSearchClient(), scope, page.stream().map(Parent::id).toList(), rows -> {});
      }
    }
  }

  private void reconcileParent(
      final Reconcile reconcile, final Parent parent, final Consumer<List<EntityReference>> written)
      throws IOException {
    for (final String childType : childTypes(reconcile.parentType(), reconcile.skipped())) {
      reconcilePages(
          search.getSearchClient(), scopeOf(reconcile, parent.fqn(), childType), written);
    }
  }

  private Scope scopeOf(final Reconcile reconcile, final String fqn, final String childType) {
    final IndexMapping mapping = search.getIndexMapping(childType);
    return new Scope(
        childType,
        repositories.apply(childType),
        fqn,
        reconcile.fields(),
        search.getWriteFanoutTargets(mapping.getIndexName(search.getClusterAlias())),
        columnIndices(childType, reconcile.skipped()));
  }

  private List<String> childTypes(final String parentType, final Set<String> skipped) {
    return DESCENDANTS.getOrDefault(parentType, List.of()).stream()
        .filter(childType -> isIndexed(childType) && !skipped.contains(childType))
        .toList();
  }

  private boolean isIndexed(final String entityType) {
    return search.getIndexMapping(entityType) != null && !search.isIndexDisabled(entityType);
  }

  private record Scope(
      String childType,
      EntityRepository<?> repository,
      String fqn,
      Set<String> fields,
      List<String> indices,
      List<String> columnIndices) {}

  private List<String> columnIndices(final String childType, final Set<String> skipped) {
    final IndexMapping column = search.getIndexMapping(Entity.TABLE_COLUMN);
    final boolean projectsColumns =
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
      final SearchClient client, final Scope scope, final Consumer<List<EntityReference>> written)
      throws IOException {
    String cursor = null;
    List<EntityIdFqnPair> rows;
    do {
      rows = nextPage(scope, cursor);
      if (!rows.isEmpty()) {
        writeRows(client, scope, rows.stream().map(row -> row.id).toList(), written);
        cursor = rows.getLast().nameHash;
      }
    } while (rows.size() == PAGE_SIZE);
  }

  private static void checkNotInterrupted(final Scope scope) throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) {
      throw new InterruptedIOException(
          "Stopped reconciling the " + scope.childType() + " documents of " + scope.fqn());
    }
  }

  private static List<EntityIdFqnPair> nextPage(final Scope scope, final String cursor)
      throws InterruptedIOException {
    checkNotInterrupted(scope);
    PerRequestContextCleaner.clear();
    return scope.repository().getDao().listDescendantsAfter(scope.fqn(), cursor, PAGE_SIZE, true);
  }

  private static void writeRows(
      final SearchClient client,
      final Scope scope,
      final List<UUID> ids,
      final Consumer<List<EntityReference>> written)
      throws IOException {
    final var fields = scope.repository().getOnlySupportedFields(String.join(",", scope.fields()));
    final var entities = scope.repository().get(null, ids, fields, Include.ALL);
    writePage(client, scope, entities);
    written.accept(
        entities.stream()
            .map(entity -> new EntityReference().withId(entity.getId()).withType(scope.childType()))
            .toList());
  }

  private static void writePage(
      final SearchClient client,
      final Scope scope,
      final List<? extends EntityInterface<?>> entities)
      throws IOException {
    if (!entities.isEmpty()) {
      final Map<String, ChildReferences> children = new HashMap<>();
      for (final EntityInterface<?> entity : entities) {
        children.put(
            entity.getId().toString(),
            new ChildReferences(entity.getUpdatedAt(), references(entity, scope.fields())));
      }
      final List<String> ids = List.copyOf(children.keySet());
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
      final Map<String, ChildReferences> children,
      final String scriptId,
      final boolean includeOwnerNames) {
    return Pair.of(
        UPDATE_REFERENCES.formatted(scriptId),
        Map.of("children", children, "includeOwnerNames", includeOwnerNames));
  }

  private static Map<String, List<?>> references(
      final EntityInterface<?> entity, final Set<String> fields) {
    final Map<String, List<?>> references = new HashMap<>();
    if (fields.contains(FIELD_OWNERS)) {
      final List<EntityReference> owners = normalize(entity.getOwners());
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

  private static List<EntityReference> normalize(final List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(
            ref ->
                ref.getDisplayName() == null || ref.getDisplayName().isBlank()
                    ? JsonUtils.deepCopy(ref, EntityReference.class).withDisplayName(ref.getName())
                    : ref)
        .toList();
  }
}
