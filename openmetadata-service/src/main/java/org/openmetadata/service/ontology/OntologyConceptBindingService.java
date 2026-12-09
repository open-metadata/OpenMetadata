package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.jdbi3.OntologyConceptBindingStore.SCAN_PAGE_SIZE;

import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.UpdateOntologyConceptBinding;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyAssetConceptLink;
import org.openmetadata.schema.type.OntologyAssetConceptLinks;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBoundColumn;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnBindingState;
import org.openmetadata.schema.type.OntologyConceptBindingsResponse;
import org.openmetadata.schema.type.OntologyHydratedAssetBinding;
import org.openmetadata.schema.type.OntologyHydratedColumnBinding;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore.Mutation;
import org.openmetadata.service.ontology.OntologyTableBindingChecks.Write;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;

@Slf4j
public final class OntologyConceptBindingService {
  public static final int MAX_PAGE_SIZE = 100;

  static final int SCAN_BUDGET_MULTIPLIER = 10;

  private static final int MAX_CURSOR_LENGTH = 256;
  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess targets;
  private final OntologyTableBindingChecks tableChecks;
  private final Consumer<EntityReference> bindingsChanged;

  public record Access(UriInfo uriInfo, SecurityContext securityContext) {}

  /**
   * How a changed write proves that it saw the bindings it replaces. It is asked under the ontology
   * lock, after the writer's rights on the concept and the asset are checked and before the checks
   * of a table binding, with the concept's current revision and the stored binding of the asset, if
   * any. It returns the revision the write commits or refuses the write.
   */
  @FunctionalInterface
  public interface RevisionGuard {
    long next(long current, BindingRow existing);
  }

  /** One binding to write and the guard that admits it. */
  private record Replacement(OntologyAssetBinding asset, RevisionGuard guard) {}

  public OntologyConceptBindingService(
      final OntologyConceptBindingStore store,
      final Authorizer authorizer,
      final Function<String, EntityRepository<?>> repositories) {
    this(store, authorizer, repositories, asset -> RdfUpdater.refreshEntities(List.of(asset)));
  }

  /**
   * @param bindingsChanged told of each asset whose bindings a committed write may have changed;
   *     the serving graph projects bindings as part of the bound asset
   */
  public OntologyConceptBindingService(
      final OntologyConceptBindingStore store,
      final Authorizer authorizer,
      final Function<String, EntityRepository<?>> repositories,
      final Consumer<EntityReference> bindingsChanged) {
    this.store = store;
    this.targets = new OntologyBindingAccess(authorizer, repositories);
    this.tableChecks = new OntologyTableBindingChecks(targets);
    this.bindingsChanged = bindingsChanged;
  }

  public OntologyConceptBindingsResponse get(
      final Access access, final UUID conceptId, final int limit, final String after) {
    final UUID start = decodeCursor(after);
    try (final var ignored = FreshReadScope.enter()) {
      final var concept = concept(access, conceptId, MetadataOperation.VIEW_BASIC);
      store.requireLiveOntology(concept);
      return page(access, concept, store.revision(conceptId), start, limit);
    }
  }

  /**
   * The concepts one asset is bound to, for the reader of the asset. A concept the reader cannot
   * view, or one whose ontology is archived, is left out rather than refused, so the answer never
   * discloses what the reader may not see.
   */
  public OntologyAssetConceptLinks linksForAsset(
      final Access access, final String assetType, final UUID assetId) {
    final var type = assetType(assetType);
    try (final var ignored = FreshReadScope.enter()) {
      final var asset =
          targets.authorized(access, type.value(), assetId, MetadataOperation.VIEW_BASIC);
      final Map<UUID, Optional<OntologyProperty>> properties = new HashMap<>();
      final List<OntologyAssetConceptLink> links = new ArrayList<>();
      // Rows are paged by concept id and filtered afterwards, so concepts the reader cannot see
      // never crowd visible links out of a fixed-size window.
      UUID after = null;
      List<BindingRow> rows;
      do {
        rows = store.forAssetAfter(assetId, after, MAX_PAGE_SIZE);
        for (final var row : rows) {
          if (row.assetType() == type) {
            link(access, asset, row, properties).ifPresent(links::add);
          }
          after = row.conceptId();
        }
      } while (rows.size() == MAX_PAGE_SIZE);
      return new OntologyAssetConceptLinks().withLinks(links);
    }
  }

  private Optional<OntologyAssetConceptLink> link(
      final Access access,
      final EntityInterface<?> asset,
      final BindingRow row,
      final Map<UUID, Optional<OntologyProperty>> properties) {
    final OntologyConcept concept;
    try {
      concept = concept(access, row.conceptId(), MetadataOperation.VIEW_BASIC);
      store.requireLiveOntology(concept);
    } catch (final AuthorizationException | EntityNotFoundException unavailable) {
      LOG.debug("Concept {} is unavailable to the current reader", row.conceptId());
      return Optional.empty();
    }
    final var hydration =
        new Hydration(
            access,
            concept,
            row.columns().isEmpty() ? Set.of() : store.ancestors(concept),
            properties);
    return Optional.of(
        new OntologyAssetConceptLink()
            .withConcept(concept.getEntityReference())
            .withOntology(concept.getOntology())
            .withColumns(
                row.columns().stream()
                    .map(column -> hydrateColumn(hydration, asset, column))
                    .toList()));
  }

  public OntologyConceptBindingsResponse put(
      final Access access, final UUID conceptId, final UpdateOntologyConceptBinding request) {
    if (request == null) {
      throw new BadRequestException("A binding update is required");
    }
    OntologyBindingRules.requireRevision(request.getExpectedRevision());
    final RevisionGuard sawExpectedRevision =
        (current, existing) ->
            OntologyBindingRules.nextRevision(current, request.getExpectedRevision());
    return firstPage(
        access, write(access, conceptId, new Replacement(request.getAsset(), sawExpectedRevision)));
  }

  /**
   * Adds or replaces the binding of one asset as {@code access} and keeps the concept's other
   * bindings. It is {@link #put} without the page it answers with, for a writer that names its own
   * guard. Called inside a transaction, it joins that transaction and the ontology lock it holds.
   */
  public void replace(
      final Access access,
      final UUID conceptId,
      final OntologyAssetBinding asset,
      final RevisionGuard guard) {
    write(access, conceptId, new Replacement(asset, guard));
  }

  private OntologyConcept write(
      final Access access, final UUID conceptId, final Replacement replacement) {
    OntologyBindingRules.validate(replacement.asset());
    final var concept = concept(access, conceptId, MetadataOperation.EDIT_ALL);
    update(
        access,
        concept,
        (lockedConcept, locked, current) ->
            replace(access, lockedConcept, locked, current, replacement));
    notifyChanged(concept, replacement.asset().getAssetType(), replacement.asset().getAssetId());
    return concept;
  }

  /**
   * Cleanup under the lock only removes rows of assets already deleted, whose projection is gone
   * with every edge into it, so only the written asset needs projecting again.
   */
  private void notifyChanged(
      final OntologyConcept concept, final OntologyBindingAssetType type, final UUID assetId) {
    PostCommitActionQueue.runOrDefer(
        () -> {
          OntologyTermSearch.bindingsChanged(concept.getEntityReference());
          bindingsChanged.accept(new EntityReference().withType(type.value()).withId(assetId));
        });
  }

  public OntologyConceptBindingsResponse remove(
      final Access access,
      final UUID conceptId,
      final String assetType,
      final UUID assetId,
      final Long expectedRevision) {
    OntologyBindingRules.requireRevision(expectedRevision);
    final var type = assetType(assetType);
    final var concept = concept(access, conceptId, MetadataOperation.EDIT_ALL);
    update(
        access,
        concept,
        (lockedConcept, locked, current) -> {
          concept(access, lockedConcept.getId(), MetadataOperation.EDIT_ALL);
          targets.authorized(access, type.value(), assetId, MetadataOperation.VIEW_BASIC);
          if (locked.find(lockedConcept.getId(), assetId) == null) {
            return current;
          }
          final long next = OntologyBindingRules.nextRevision(current, expectedRevision);
          prune(locked, lockedConcept.getId(), assetId);
          locked.remove(lockedConcept.getId(), assetId);
          return next;
        });
    notifyChanged(concept, type, assetId);
    return firstPage(access, concept);
  }

  /**
   * Writes under the ontology lock, and when the write moves the binding revision of the class asks
   * for the reconcile of its checks once the outermost transaction has committed.
   */
  private void update(final Access access, final OntologyConcept concept, final Mutation mutation) {
    final boolean[] moved = {false};
    store.update(
        concept,
        (lockedConcept, locked, current) -> {
          final long next = mutation.apply(lockedConcept, locked, current);
          moved[0] = next != current;
          return next;
        });
    if (moved[0]) {
      final UUID ontologyId = concept.getOntology().getId();
      final String user =
          access.securityContext() == null
              ? Entity.ADMIN_USER_NAME
              : access.securityContext().getUserPrincipal().getName();
      PostCommitActionQueue.runOrDefer(
          () ->
              OntologyCheckReconcileQueue.instance()
                  .afterBindingWrite(ontologyId, concept.getId(), user));
    }
  }

  private long replace(
      final Access access,
      final OntologyConcept concept,
      final OntologyConceptBindingStore locked,
      final long current,
      final Replacement replacement) {
    concept(access, concept.getId(), MetadataOperation.EDIT_ALL);
    final var asset = replacement.asset();
    final var target =
        targets.authorized(
            access, asset.getAssetType().value(), asset.getAssetId(), MetadataOperation.VIEW_BASIC);
    final var existing = locked.find(concept.getId(), asset.getAssetId());
    if (existing != null && OntologyBindingRules.sameBinding(existing, asset)) {
      return current;
    }
    final long next = replacement.guard().next(current, existing);
    final int retained = prune(locked, concept.getId(), asset.getAssetId());
    OntologyBindingRules.requireColumnCapacity(retained + listOrEmpty(asset.getColumns()).size());
    if (target instanceof Table table) {
      final var write = new Write(access, concept, locked, existing, asset, table);
      tableChecks.check(write);
      validateColumns(write);
    }
    locked.save(
        concept.getId(), asset, FullyQualifiedName.buildHash(target.getFullyQualifiedName()));
    return next;
  }

  /**
   * Deletes the rows whose assets are gone one page at a time, so a write holds one page however
   * many assets the concept binds, and returns the column assignments the surviving rows hold on
   * assets other than {@code written}. Pages are keyed by asset id, so deleting rows already
   * examined never moves the cursor.
   */
  private static int prune(
      final OntologyConceptBindingStore locked, final UUID conceptId, final UUID written) {
    int retained = 0;
    UUID after = null;
    List<BindingRow> rows;
    do {
      rows = locked.page(conceptId, after, SCAN_PAGE_SIZE);
      retained += retainLive(locked, conceptId, rows, written);
      after = rows.isEmpty() ? null : rows.getLast().assetId();
    } while (rows.size() == SCAN_PAGE_SIZE);
    return retained;
  }

  private static int retainLive(
      final OntologyConceptBindingStore locked,
      final UUID conceptId,
      final List<BindingRow> rows,
      final UUID written) {
    final var live = locked.liveAssets(rows).keySet();
    locked.remove(
        conceptId,
        rows.stream().map(BindingRow::assetId).filter(assetId -> !live.contains(assetId)).toList());
    return rows.stream()
        .filter(row -> live.contains(row.assetId()) && !row.assetId().equals(written))
        .mapToInt(row -> row.columns().size())
        .sum();
  }

  /**
   * Checks the column bindings this write adds or changes. One sent back exactly as stored is left
   * alone, so a column whose property or path no longer resolves stays until it is rebound.
   */
  private void validateColumns(final Write write) {
    final List<OntologyColumnBinding> retained =
        write.existing() == null ? List.of() : write.existing().columns();
    final var additions =
        listOrEmpty(write.asset().getColumns()).stream()
            .filter(binding -> !retained.contains(binding))
            .toList();
    final var ancestors = additions.isEmpty() ? Set.<String>of() : store.ancestors(write.concept());
    additions.forEach(binding -> validateColumn(write, binding, ancestors));
  }

  private void validateColumn(
      final Write write, final OntologyColumnBinding binding, final Set<String> ancestors) {
    final var property =
        (OntologyProperty)
            targets.authorized(
                write.access(),
                Entity.ONTOLOGY_PROPERTY,
                binding.getPropertyId(),
                MetadataOperation.VIEW_BASIC);
    if (!OntologyBindingRules.isApplicable(write.concept(), property, ancestors)
        || OntologyBindingRules.resolveColumn(write.table(), binding.getColumnPath()) == null) {
      throw new BadRequestException(
          "Bindings require an applicable same-ontology DATA or OBJECT property and an existing exact column path");
    }
    OntologyBindingRules.requireJoinFor(property, binding);
    if (binding.getJoin() != null) {
      tableChecks.checkJoin(write, binding.getJoin());
    }
  }

  private OntologyConceptBindingsResponse firstPage(
      final Access access, final OntologyConcept concept) {
    try (final var ignored = FreshReadScope.enter()) {
      return page(access, concept, store.revision(concept.getId()), null, MAX_PAGE_SIZE);
    }
  }

  /**
   * Walks rows in asset id order until one more visible asset than the page holds is found, so the
   * cursor then points at the last returned asset. Hidden and deleted rows take no slot but count
   * against the scan budget; when it runs out first, the cursor points at the last row examined and
   * the page is short, so a reader hidden from most of a large concept pays a bounded price per
   * request.
   */
  private OntologyConceptBindingsResponse page(
      final Access access,
      final OntologyConcept concept,
      final long revision,
      final UUID after,
      final int limit) {
    final List<Visible> visible = new ArrayList<>();
    final int budget = limit * SCAN_BUDGET_MULTIPLIER;
    int scanned = 0;
    boolean exhausted = false;
    UUID cursor = after;
    while (visible.size() <= limit && scanned < budget) {
      final int batchSize = Math.min(limit + 1, budget - scanned);
      final var batch = store.page(concept.getId(), cursor, batchSize);
      visible.addAll(visibleAssets(access, batch));
      scanned += batch.size();
      if (batch.size() < batchSize) {
        exhausted = true;
        break;
      }
      cursor = batch.getLast().assetId();
    }
    final boolean more = visible.size() > limit;
    final var assets = visible.subList(0, Math.min(limit, visible.size()));
    final UUID next = more ? assets.getLast().row().assetId() : exhausted ? null : cursor;
    final var ancestors =
        assets.stream().anyMatch(asset -> !asset.row().columns().isEmpty())
            ? store.ancestors(concept)
            : Set.<String>of();
    final var hydration = new Hydration(access, concept, ancestors, new HashMap<>());
    return new OntologyConceptBindingsResponse()
        .withRevision(revision)
        .withAssets(assets.stream().map(asset -> hydrateAsset(hydration, asset)).toList())
        .withAfter(next == null ? null : RestUtil.encodeCursor(next.toString()));
  }

  private List<Visible> visibleAssets(final Access access, final List<BindingRow> rows) {
    final var live = store.liveAssets(rows);
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    BindingRow.assetIdsByType(rows)
        .forEach(
            (type, ids) ->
                viewable.putAll(
                    targets.viewable(
                        access, type.value(), ids.stream().filter(live::containsKey).toList())));
    return rows.stream()
        .filter(row -> viewable.containsKey(row.assetId()))
        .map(
            row ->
                new Visible(
                    row, viewable.get(row.assetId()), live.get(row.assetId()).serviceType()))
        .toList();
  }

  private OntologyHydratedAssetBinding hydrateAsset(
      final Hydration hydration, final Visible visible) {
    return new OntologyHydratedAssetBinding()
        .withAssetType(visible.row().assetType())
        .withAssetId(visible.row().assetId())
        .withAsset(visible.entity().getEntityReference())
        .withServiceType(visible.serviceType())
        .withRole(visible.row().role())
        .withSubjectKey(visible.row().subjectKey())
        .withRowFilter(visible.row().rowFilter())
        .withColumns(
            visible.row().columns().stream()
                .map(column -> hydrateColumn(hydration, visible.entity(), column))
                .toList());
  }

  private OntologyHydratedColumnBinding hydrateColumn(
      final Hydration hydration,
      final EntityInterface<?> asset,
      final OntologyColumnBinding binding) {
    final var property =
        hydration
            .properties()
            .computeIfAbsent(
                binding.getPropertyId(),
                id ->
                    targets
                        .readable(hydration.access(), Entity.ONTOLOGY_PROPERTY, id)
                        .map(OntologyProperty.class::cast));
    final var column =
        asset instanceof Table table
            ? OntologyBindingRules.resolveColumn(table, binding.getColumnPath())
            : null;
    final boolean resolved =
        column != null
            && property
                .filter(
                    value ->
                        OntologyBindingRules.isApplicable(
                            hydration.concept(), value, hydration.ancestors()))
                .isPresent();
    return new OntologyHydratedColumnBinding()
        .withPropertyId(binding.getPropertyId())
        .withColumnPath(binding.getColumnPath())
        .withState(
            resolved ? OntologyColumnBindingState.RESOLVED : OntologyColumnBindingState.UNRESOLVED)
        .withProperty(property.map(OntologyProperty::getEntityReference).orElse(null))
        .withColumn(column == null ? null : columnMetadata(column))
        .withJoin(binding.getJoin())
        .withJoinTarget(joinTarget(hydration, binding));
  }

  private EntityReference joinTarget(
      final Hydration hydration, final OntologyColumnBinding binding) {
    return binding.getJoin() == null
        ? null
        : hydration
            .joinTargets()
            .computeIfAbsent(
                binding.getJoin().getTargetAssetId(),
                id ->
                    targets
                        .readable(hydration.access(), Entity.TABLE, id)
                        .map(EntityInterface::getEntityReference))
            .orElse(null);
  }

  private static OntologyBoundColumn columnMetadata(final Column column) {
    return new OntologyBoundColumn()
        .withName(column.getName())
        .withDisplayName(column.getDisplayName())
        .withFullyQualifiedName(column.getFullyQualifiedName())
        .withDescription(column.getDescription())
        .withDataType(column.getDataType())
        .withDataTypeDisplay(column.getDataTypeDisplay());
  }

  private OntologyConcept concept(
      final Access access, final UUID id, final MetadataOperation operation) {
    return (OntologyConcept) targets.authorized(access, Entity.ONTOLOGY_CONCEPT, id, operation);
  }

  static UUID decodeCursor(final String after) {
    if (after == null || after.isEmpty()) {
      return null;
    }
    if (after.length() > MAX_CURSOR_LENGTH) {
      throw new BadRequestException("Invalid ontology binding cursor");
    }
    try {
      return UUID.fromString(RestUtil.decodeCursor(after));
    } catch (final IllegalArgumentException invalid) {
      throw new BadRequestException("Invalid ontology binding cursor", invalid);
    }
  }

  private static OntologyBindingAssetType assetType(final String value) {
    try {
      return OntologyBindingAssetType.fromValue(value);
    } catch (final IllegalArgumentException invalid) {
      throw new BadRequestException("Unsupported ontology binding asset type", invalid);
    }
  }

  private record Visible(BindingRow row, EntityInterface<?> entity, String serviceType) {}

  private record Hydration(
      Access access,
      OntologyConcept concept,
      Set<String> ancestors,
      Map<UUID, Optional<OntologyProperty>> properties,
      Map<UUID, Optional<EntityReference>> joinTargets) {
    private Hydration(
        final Access access,
        final OntologyConcept concept,
        final Set<String> ancestors,
        final Map<UUID, Optional<OntologyProperty>> properties) {
      this(access, concept, ancestors, properties, new HashMap<>());
    }
  }
}
